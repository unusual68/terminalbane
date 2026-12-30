package com.terminalbane.core;

import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.EntityAccess;

import java.util.Iterator;
import java.util.function.Consumer;

/**
 * 【20261222 · 建议 7.2】过滤式读面：让已处决/中和/判定为幽灵的目标对第三方查询不可见。
 *
 * <p>只包一层过滤，不删原表、不换类指针、不永久改任何共享集合。原查询仍由调用方自己持有的
 * {@code EntityLookup}/{@code LevelEntityGetter}/{@code EntitySectionStorage} 完成。</p>
 *
 * <p><b>TB 内部旁路</b>：用调用栈识别。命中隐藏候选时才走 {@code StackWalker}（正常实体零成本）；
 * 栈上第一个非基础设施帧是 {@code com.terminalbane.*} 时放行，让清场/复核/统计仍能看见残影，
 * 其他调用方（原版 tick、对手 mod、/say/@e 选择器）一律过滤。</p>
 */
public final class EntityReadFilter {

    private EntityReadFilter() {
    }

    private static final StackWalker WALKER =
            StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final ThreadLocal<int[]> BYPASS = ThreadLocal.withInitial(() -> new int[1]);

    /** TB 内部临时旁路（如 EntityLookup 插入闸门自己查重时）。 */
    public static void enterBypass() {
        BYPASS.get()[0]++;
    }

    public static void exitBypass() {
        int[] d = BYPASS.get();
        if (d[0] > 0) {
            d[0]--;
        }
        if (d[0] == 0) {
            BYPASS.remove();
        }
    }

    /** 是否属于“状态上应隐藏”的目标（不含按名字的幽灵名单）。 */
    public static boolean isStateHidden(Entity e) {
        if (e == null || e instanceof Player) {
            return false;
        }
        try {
            if (BaneCore.isRealPlayer(e) || ClassOrigin.isSelfClass(e.getClass())) {
                return false;
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityReadFilter.self", t);
        }
        try {
            if (KillStateTable.isErased(e)) {
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityReadFilter.killState", t);
        }
        try {
            if (NeutralizeSession.isErasedEntity(e)) {
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityReadFilter.session", t);
        }
        try {
            return ExtinctionStore.isExtinctQuiet(e);
        } catch (Throwable t) {
            SilentWatch.note("EntityReadFilter.extinction", t);
            return false;
        }
    }

    /** 完整隐藏判据：状态目标 + 记名幽灵。 */
    public static boolean isHiddenTarget(Entity e) {
        if (e == null || e instanceof Player) {
            return false;
        }
        if (isStateHidden(e)) {
            return true;
        }
        try {
            return GhostRegistry.isRememberedGhost(e.getUUID());
        } catch (Throwable t) {
            SilentWatch.note("EntityReadFilter.ghost", t);
            return false;
        }
    }

    /** 第三方读面用：隐藏候选 + 调用栈不是 TB 自己 ⇒ true。 */
    public static boolean shouldHide(Entity e) {
        if (BYPASS.get()[0] > 0) {
            return false;
        }
        // 所有表都为空时直接放行，避免每个 tick 做多次查表。
        try {
            if (KillStateTable.quickEmpty() && NeutralizeSession.quickEmpty()
                    && GhostRegistry.quickEmpty() && !ExtinctionStore.hasAnyType()) {
                return false;
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityReadFilter.fastEmpty", t);
        }
        if (!isHiddenTarget(e)) {
            return false;
        }
        try {
            return !calledByTerminalBane();
        } catch (Throwable t) {
            SilentWatch.note("EntityReadFilter.stack", t);
            return true;
        }
    }

    private static boolean calledByTerminalBane() {
        return WALKER.walk(frames -> frames
                .filter(f -> !isInfrastructure(f.getClassName()))
                .findFirst()
                .map(f -> f.getClassName().startsWith("com.terminalbane."))
                .orElse(false));
    }

    private static boolean isInfrastructure(String cn) {
        return cn == null
                || cn.startsWith("com.terminalbane.mixin.")
                || cn.startsWith("com.terminalbane.core.EntityReadFilter")
                || cn.startsWith("net.minecraft.")
                || cn.startsWith("net.minecraftforge.")
                || cn.startsWith("com.mojang.")
                || cn.startsWith("java.")
                || cn.startsWith("jdk.")
                || cn.startsWith("sun.")
                || cn.startsWith("it.unimi.")
                || cn.startsWith("org.slf4j.")
                || cn.startsWith("org.spongepowered.")
                || cn.startsWith("org.lwjgl.")
                || cn.startsWith("io.netty.")
                || cn.startsWith("com.google.")
                || cn.startsWith("org.apache.");
    }

    /** 过滤一个迭代器来源（EntityLookup#getAll）。 */
    public static <T extends EntityAccess> Iterable<T> filterAll(Iterable<T> source) {
        if (source == null) {
            return null;
        }
        return () -> new Iterator<T>() {
            private final Iterator<T> it = source.iterator();
            private T next;
            private boolean ready;

            @Override
            public boolean hasNext() {
                if (ready) {
                    return true;
                }
                while (it.hasNext()) {
                    T candidate = it.next();
                    if (candidate instanceof Entity e && shouldHide(e)) {
                        continue;
                    }
                    next = candidate;
                    ready = true;
                    return true;
                }
                return false;
            }

            @Override
            public T next() {
                if (!hasNext()) {
                    throw new java.util.NoSuchElementException();
                }
                T out = next;
                next = null;
                ready = false;
                return out;
            }
        };
    }

    /** 原始 Iterable 入口（给 mixin 擦除后的返回值用）。 */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static Iterable filterAllRaw(Iterable source) {
        return filterAll(source);
    }

    /** 过滤 Consumer 版 AABB 查询。 */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static Consumer filterConsumer(Consumer source) {
        if (source == null) {
            return null;
        }
        return (Object o) -> {
            if (o instanceof Entity e && shouldHide(e)) {
                return;
            }
            source.accept(o);
        };
    }

    /** 过滤 AbortableIterationConsumer 版查询。 */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static AbortableIterationConsumer filterAbortable(AbortableIterationConsumer source) {
        if (source == null) {
            return null;
        }
        return (Object o) -> {
            if (o instanceof Entity e && shouldHide(e)) {
                return AbortableIterationConsumer.Continuation.CONTINUE;
            }
            return source.accept(o);
        };
    }
}
