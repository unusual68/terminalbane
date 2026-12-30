package com.terminalbane.core;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修707】**命令面可见性**：证明“我们以为在”的对象，在 {@code @e} / {@code /forge entity list}
 * 走的同一条口子上也真的在。
 *
 * <h2>为什么（与本仓库修703/704 的盲区直接相关）</h2>
 * {@link ReadSurfaceAudit#inLevel} 验的是 {@code visibleEntityStorage.byId}；
 * 而命令走的链是 {@code ServerLevel.getEntities() → LevelEntityGetterAdapter → entityGetter}
 * 加 **段状态**（{@code EntitySection.getStatus()}：HIDDEN 的段不会出现在 AABB/类型查询里）。
 * 于是存在一种“表里在、命令里没有”的组合：
 * <ul>
 *   <li>{@code entityGetter} 被换成 {@code PlayerOnlyEntityGetter} 且写不回去（修703 的 GIVEN_UP 档）；</li>
 *   <li>实体在 byId 里，但所在段的 Visibility 不是 TICKING（或段已被换/丢了）。</li>
 * </ul>
 * 用户最早的两条反馈就是 “say @e 还在、/forge entity list 没了” 与相反——
 * 所以修复的**终态**必须用命令面来验收，而不是只看我们自己的判据。
 *
 * <p>只读为主；{@link #ensureTicking} 是唯一写操作（补 tick 表，幂等）。
 */
public final class CommandSurface {

    /** 检查次数（自证）。 */
    public static final AtomicLong CHECKS = new AtomicLong();
    /** 命令面（getEntities().getAll()）里找不到的次数。 */
    public static final AtomicLong CMD_MISS = new AtomicLong();
    /** tick 表里找不到的次数。 */
    public static final AtomicLong TICK_MISS = new AtomicLong();
    /** 补 tick 成功 / 失败。 */
    public static final AtomicLong TICK_FIXED = new AtomicLong();
    public static final AtomicLong TICK_FAIL = new AtomicLong();
    /** 段取不到 / 状态非 TICKING 的次数（只在“该位置本应 tick”时计）。 */
    public static final AtomicLong SECTION_MISS = new AtomicLong();
    /** 【修708】段状态修复成功 / 失败次数。 */
    public static final AtomicLong SECTION_FIXED = new AtomicLong();
    public static final AtomicLong SECTION_FAIL = new AtomicLong();
    /** 【修723】命令面自愈成功/失败。 */
    public static final AtomicLong REPAIR_OK = new AtomicLong();
    public static final AtomicLong REPAIR_FAIL = new AtomicLong();
    /** 【修727】选择器（@e AABB+段）缺失次数。 */
    public static final AtomicLong SELECTOR_MISS = new AtomicLong();

    /** 选择器同源查询用的世界包围盒（@e 无坐标参数时的近似上界）。 */
    private static final AABB WORLD = new AABB(-3.0E7D, -1.0E7D, -3.0E7D, 3.0E7D, 1.0E7D, 3.0E7D);

    private CommandSurface() {
    }

    /** 命令面：{@code level.getEntities().getAll()} 里有没有**同一个实例**。 */
    public static boolean commandVisible(ServerLevel level, Entity e) {
        if (level == null || e == null) {
            return false;
        }
        CHECKS.incrementAndGet();
        try {
            LevelEntityGetter<Entity> getter = level.getEntities();
            if (getter == null) {
                CMD_MISS.incrementAndGet();
                return false;
            }
            Iterable<Entity> all = getter.getAll();
            if (all == null) {
                CMD_MISS.incrementAndGet();
                return false;
            }
            for (Entity x : all) {
                if (x == e) {
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("CommandSurface.commandVisible", t);
        }
        CMD_MISS.incrementAndGet();
        return false;
    }

    /** tick 表：{@code EntityTickList.contains}（表里有、tick 表没有 ⇒ 不跑 tick，但命令还看得见）。 */
    public static boolean ticking(ServerLevel level, Entity e) {
        if (level == null || e == null) {
            return false;
        }
        try {
            Object t = tickList(level);
            if (t instanceof EntityTickList) {
                return ((EntityTickList) t).contains(e);
            }
        } catch (Throwable t) {
            SilentWatch.note("CommandSurface.ticking", t);
        }
        TICK_MISS.incrementAndGet();
        return false;
    }

    /** 【修732】只读版 tick 表检查：不递增 TICK_MISS，供在场不变量采样用。 */
    public static boolean tickingReadOnly(ServerLevel level, Entity e) {
        if (level == null || e == null) {
            return false;
        }
        try {
            Object t = tickList(level);
            if (t instanceof EntityTickList) {
                return ((EntityTickList) t).contains(e);
            }
        } catch (Throwable t) {
            SilentWatch.note("CommandSurface.tickingReadOnly", t);
        }
        return false;
    }

    /** 所在段的 Visibility（TICKING/TRACKED/HIDDEN/…）；取不到返回 "?"。 */
    public static String sectionStatus(ServerLevel level, Entity e) {
        try {
            Object st = storage(level);
            if (!(st instanceof EntitySectionStorage) || e == null) {
                SECTION_MISS.incrementAndGet();
                return "?";
            }
            EntitySection<?> sec = ((EntitySectionStorage<?>) st).getSection(SectionPos.asLong(e.blockPosition()));
            if (sec == null) {
                SECTION_MISS.incrementAndGet();
                return "无段";
            }
            Object status = sec.getStatus();
            String s = status == null ? "?" : String.valueOf(status);
            if (!"TICKING".equals(s) && shouldTick(level, e)) {
                SECTION_MISS.incrementAndGet();   // 只有“本应 tick 却不是 TICKING”才算异常
            }
            return s;
        } catch (Throwable t) {
            SilentWatch.note("CommandSurface.sectionStatus", t);
            return "?";
        }
    }

    /** 终态是否健康：命令面可见；该位置本应 tick 时，还要在 tick 表且段 TICKING。 */
    public static boolean healthy(ServerLevel level, Entity e) {
        // 【修727】命令面 getAll 只是“表里有”；@e/选择器走的是 AABB+段。两者都必须健康。
        if (!commandVisible(level, e)) {
            return false;
        }
        if (!selectorVisible(level, e)) {
            SELECTOR_MISS.incrementAndGet();
            return false;
        }
        if (!shouldTick(level, e)) {
            return true;   // 区块本就不该 tick：不在 tick 表/段非 TICKING 都属正常
        }
        return "TICKING".equals(sectionStatus(level, e)) && ticking(level, e);
    }

    /** 该位置“应不应该 tick”（原版判据：PersistentEntitySectionManager.canPositionTick）。 */
    public static boolean shouldTick(ServerLevel level, Entity e) {
        try {
            Object mgr = manager(level);
            if (mgr instanceof PersistentEntitySectionManager && e != null) {
                return ((PersistentEntitySectionManager) mgr).canPositionTick(e.blockPosition());
            }
        } catch (Throwable t) {
            SilentWatch.note("CommandSurface.shouldTick", t);
        }
        return false;
    }

    /**
     * 【修708】**段状态修复**：只处理“位置本应 tick、段却不是 TICKING”的病态。
     *
     * <p>做法是走原版入口 {@code PersistentEntitySectionManager.updateChunkStatus(ChunkPos, Visibility.TICKING)}
     * —— 它会重算该区块各段的 Visibility，并经由 {@code LevelCallback.onTickingStart/onTrackingStart}
     * 把实体重新纳入（见 wiki 的 LevelCallback 条目与 {@code ServerLevel.EntityCallbacks}）。
     * 不直接写 {@code EntitySection.updateChunkStatus}：那会绕过 tick 表/追踪簿记。
     *
     * <p>“位置本不该 tick”（未加载区块）时**不动**，返回 false。
     */
    public static boolean repairSection(ServerLevel level, Entity e) {
        try {
            if (level == null || e == null) {
                return false;
            }
            if (!shouldTick(level, e)) {
                return false;
            }
            if ("TICKING".equals(sectionStatus(level, e))) {
                return true;
            }
            Object mgr = manager(level);
            if (!(mgr instanceof PersistentEntitySectionManager)) {
                SECTION_FAIL.incrementAndGet();
                return false;
            }
            ((PersistentEntitySectionManager) mgr)
                    .updateChunkStatus(new ChunkPos(e.blockPosition()), Visibility.TICKING);
            boolean ok = "TICKING".equals(sectionStatus(level, e));
            if (ok) {
                SECTION_FIXED.incrementAndGet();
            } else {
                SECTION_FAIL.incrementAndGet();
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("CommandSurface.repairSection", t);
            SECTION_FAIL.incrementAndGet();
            return false;
        }
    }

    /**
     * 【修708】选择器同源：走 {@code level.getEntities().get(EntityTypeTest, AABB, AbortableIterationConsumer)}
     * —— @e（无参数/仅类型）走的就是这条（见 wiki 的 EntitySelector / 实体注册表条目）。
     */
    public static boolean selectorVisible(ServerLevel level, Entity e) {
        if (level == null || e == null) {
            return false;
        }
        try {
            final boolean[] found = {false};
            level.getEntities().get(EntityTypeTest.forClass(Entity.class), WORLD,
                    (AbortableIterationConsumer<Entity>) x -> {
                        if (x == e) {
                            found[0] = true;
                            return AbortableIterationConsumer.Continuation.ABORT;
                        }
                        return AbortableIterationConsumer.Continuation.CONTINUE;
                    });
            return found[0];
        } catch (Throwable t) {
            SilentWatch.note("CommandSurface.selectorVisible", t);
            return false;
        }
    }

    /**
     * 【修708】/forge entity list 同源：它按 {@code ForgeRegistries.ENTITY_TYPES.getKey(e.getType())} 分组；
     * 取不到键 ⇒ 该实体不会出现在列表里（见 wiki 的实体注册表条目）。
     */
    public static boolean forgeListed(Entity e) {
        try {
            return e != null && e.getType() != null && ForgeRegistries.ENTITY_TYPES.getKey(e.getType()) != null;
        } catch (Throwable t) {
            SilentWatch.note("CommandSurface.forgeListed", t);
            return false;
        }
    }

    /** 类型键（日志用；取不到写 ?）。 */
    public static String typeKey(Entity e) {
        try {
            Object key = e == null || e.getType() == null ? null : ForgeRegistries.ENTITY_TYPES.getKey(e.getType());
            return key == null ? "?" : String.valueOf(key);
        } catch (Throwable t) {
            return "?";
        }
    }

    /**
     * 【修723】让 {@code @e}/{@code /forge entity list} 与碰撞盒所在段同时健康：
     * 先判命令面，不健康就把同一实例直插启动快照原件，再补 tick/段，最后复验。
     */
    public static boolean ensureVisible(ServerLevel level, Entity e) {
        try {
            // 【修723】先把 level.entityManager 字段写回启动快照原件，再判命令面。
            ReadSurfaceAudit.trusted(level);
            if (healthy(level, e)) {
                return true;
            }
            boolean inserted = ReadSurfaceAudit.insertDirectOriginal(level, e);
            ensureTicking(level, e);
            if (shouldTick(level, e)) {
                repairSection(level, e);
            }
            boolean ok = healthy(level, e);
            if (ok) {
                REPAIR_OK.incrementAndGet();
            } else {
                REPAIR_FAIL.incrementAndGet();
                GuardEvents.reportThrottled("commandSurface:" + safeId(e),
                        "[修707 命令面] 归零兽命令面自愈失败（已直插=" + inserted + "）｜" + line(level, e));
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("CommandSurface.ensureVisible", t);
            REPAIR_FAIL.incrementAndGet();
            return false;
        }
    }

    /** 补 tick 表（幂等；写后读回自证）。 */
    public static boolean ensureTicking(ServerLevel level, Entity e) {
        try {
            if (level == null || e == null) {
                return false;
            }
            Object t = tickList(level);
            if (!(t instanceof EntityTickList)) {
                return false;
            }
            EntityTickList tick = (EntityTickList) t;
            if (tick.contains(e)) {
                return true;
            }
            tick.add(e);
            if (tick.contains(e)) {
                TICK_FIXED.incrementAndGet();
                return true;
            }
            TICK_FAIL.incrementAndGet();
            return false;
        } catch (Throwable t) {
            SilentWatch.note("CommandSurface.ensureTicking", t);
            TICK_FAIL.incrementAndGet();
            return false;
        }
    }

    /** 一行取证：{@code 命令=/选择器=/注册=/段=/tick=/预期=}。 */
    public static String line(ServerLevel level, Entity e) {
        boolean cmd = commandVisible(level, e);
        boolean sel = selectorVisible(level, e);
        boolean reg = forgeListed(e);
        String sec = sectionStatus(level, e);
        boolean tick = ticking(level, e);
        boolean want = shouldTick(level, e);
        return "命令=" + (cmd ? "in" : "OUT")
                + "/选择器=" + (sel ? "in" : "OUT")
                + "/注册=" + (reg ? "ok" : "MISS")
                + "/段=" + sec
                + "/tick=" + (tick ? "in" : "OUT")
                + "/预期=" + (want ? "tick" : "不tick");
    }

    /** 累计（账本/日志用）。 */
    public static String summary() {
        return "命令缺" + CMD_MISS.get() + "/tick补" + TICK_FIXED.get() + "成" + TICK_FAIL.get() + "败"
                + "/段缺" + SECTION_MISS.get() + "/段补" + SECTION_FIXED.get() + "成" + SECTION_FAIL.get() + "败"
                + "/命令面修" + REPAIR_OK.get() + "成" + REPAIR_FAIL.get() + "败"
                + "/选择器缺" + SELECTOR_MISS.get();
    }

    // ------------------------------------------------------------------ 反射取口

    private static Object tickList(ServerLevel level) {
        Object original = ReadSurfaceAudit.originalTickList(level);
        if (original != null) {
            return original;
        }
        return read(level, "f_143243_", "entityTickList");
    }

    private static Object manager(ServerLevel level) {
        // 【修723】判据/修复都走启动快照原件：字段被换成 RejectingManager 时，原版管理器仍是真世界表。
        Object original = ReadSurfaceAudit.originalManager(level);
        if (original != null) {
            return original;
        }
        return read(level, "f_143244_", "entityManager");
    }

    private static Object storage(ServerLevel level) {
        Object mgr = manager(level);
        return mgr == null ? null : read(mgr, "f_157495_", "sectionStorage");
    }

    private static int safeId(Entity e) {
        try {
            return e == null ? -1 : RawIdentity.rawId(e);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static Object read(Object owner, String... names) {
        try {
            if (owner == null) {
                return null;
            }
            for (String n : names) {
                for (Class<?> c = owner.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    try {
                        Field f = c.getDeclaredField(n);
                        f.setAccessible(true);
                        return f.get(owner);
                    } catch (NoSuchFieldException ignored) {
                        /* 换下一个候选名/上一层 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("CommandSurface.read", t);
        }
        return null;
    }
}
