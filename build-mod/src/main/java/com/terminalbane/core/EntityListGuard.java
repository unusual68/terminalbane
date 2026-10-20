package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * 实体列表守护（第31轮修11 · **通用**）。
 * <p>
 * 守护每个 {@link ServerLevel} 的**实体管理器**引用（类型名含 {@code EntitySectionManager} 的字段）：
 * 记住第一次见到的「健康引用」，之后被换成别的对象 → 用 {@link UnsafeKit#setObjectField} 写回。
 * <p>
 * 与 {@link TickGuard}（把玩家塞回 tick 表）互补：这里是「整个实体表被换」的兜底。
 */
public final class EntityListGuard {

    /** level → [健康引用]。 */
    private static final java.util.Map<Object, Object[]> CACHE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static java.lang.reflect.Field mgrField;
    private static boolean resolved;
    private static long counter;

    /** 第31轮修21：反射是否解析成功（供「启动自检」判断）。 */
    public static boolean ready() {
        return resolved && mgrField != null;
    }

    private EntityListGuard() {
    }

    public static void tick(MinecraftServer server) {
        try {
            if (!BaneConfig.entityListGuard || server == null) {
                return;
            }
            if (++counter % 40 != 0) {
                return;
            }
            if (!resolved) {
                // 【接手轮 · 复核 P2-8】只有**真解析到**才置「已解析」。
                //   原来先置 true 再查：查不到就永久返回 null、**无重试路径**（与字体守护那个坑同型）。
                mgrField = findFieldByTypeName(ServerLevel.class, "EntitySectionManager");
                if (mgrField != null) {
                    resolved = true;
                }
            }
            if (mgrField == null) {
                return;
            }
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    Object current = mgrField.get(level);
                    Object[] cache = CACHE.get(level);
                    if (cache == null) {
                        CACHE.put(level, new Object[]{current});
                        continue;
                    }
                    Object healthy = cache[0];
                    if (current != healthy && healthy != null) {
                        if (UnsafeKit.setObjectField(level, mgrField, healthy)) {
                            GuardEvents.reportThrottled("entitymgr",
                                    "实体列表守护：实体管理器被换，已写回");
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 在类（含父类）里找「类型名包含 namePart」的字段。 */
    private static java.lang.reflect.Field findFieldByTypeName(Class<?> type, String namePart) {
        try {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (f.getType().getName().contains(namePart)) {
                        f.setAccessible(true);
                        return f;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------ 【修454】客户端半边
    /** 客户端写回次数。 */
    public static final java.util.concurrent.atomic.AtomicLong CLIENT_WRITEBACK =
            new java.util.concurrent.atomic.AtomicLong();
    /** 客户端实体管理器字段（`ClientLevel` 上是 `TransientEntitySectionManager`，类型名同样含 EntitySectionManager）。 */
    private static java.lang.reflect.Field clientMgrField;
    private static boolean clientResolved;
    private static long clientCounter;

    /**
     * 【修454】**客户端半边**：守护 {@code ClientLevel} 的实体管理器引用。
     *
     * <p>为什么必须补：服务端那份有 {@link #tick(MinecraftServer)} 守着，客户端这份**没人管** ——
     * 对手只要在客户端把 `ClientLevel` 的实体管理器（`TransientEntitySectionManager`）换成自己的代理，
     * 客户端就会“实体表里没有它、但屏幕上还在”，而我们只清服务端 ⇒ 看不出效果。
     *
     * <p>本方法**只能在客户端 tick 线程**调用（由 {@link ClientHalf} 负责）。
     */
    public static void tickClient() {
        try {
            if (!BaneConfig.entityListGuard) {
                return;
            }
            if (++clientCounter % 40 != 0) {
                return;
            }
            if (!clientResolved) {
                // 【接手轮 · 复核 P2-8】同上：失败不置位，留着重试
                try {
                    clientMgrField = findFieldByTypeName(
                            net.minecraft.client.multiplayer.ClientLevel.class, "EntitySectionManager");
                    if (clientMgrField != null) {
                        clientResolved = true;
                    }
                } catch (Throwable ignored) {
                    /* 允许：解析失败留待下轮重试，不影响本 tick */
                }
            }
            if (clientMgrField == null) {
                return;
            }
            net.minecraft.client.Minecraft mc = null;
            try {
                mc = net.minecraft.client.Minecraft.getInstance();
            } catch (Throwable ignored) {
            }
            if (mc == null) {
                return;
            }
            Object level = null;
            try {
                level = mc.level;
            } catch (Throwable ignored) {
            }
            if (level == null) {
                return;
            }
            Object current = clientMgrField.get(level);
            Object[] cache = CACHE.get(level);
            if (cache == null) {
                CACHE.put(level, new Object[]{current});
                return;
            }
            Object healthy = cache[0];
            if (current != healthy && healthy != null) {
                if (UnsafeKit.setObjectField(level, clientMgrField, healthy)) {
                    CLIENT_WRITEBACK.incrementAndGet();
                    GuardEvents.reportThrottled("entitymgrClient",
                            "实体列表守护(客户端)：ClientLevel 的实体管理器被换，已写回");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段（客户端半边）。 */
    public static String clientLine() {
        return "实体表守护(客户端)=" + CLIENT_WRITEBACK.get();
    }
}