package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修734】**出界坐标看护**：给“自己不会因为世界外坐标而停 tick”之外的实体
 * （剑御傀儡 / 假玩家）一个服务端 tick 兜底。
 *
 * <h2>为什么必须是服务端 tick 驱动（2026-11-17 03:07 局实证）</h2>
 * 对手把归零兽写到 {@code (-999999,-999999,-999999)} 后，原版 {@code ServerLevel.tick} 只 tick
 * “该位置可以 tick”的实体（{@code PersistentEntitySectionManager.canPositionTick}）。一旦落在地图外，
 * **实体自己的 tick() 不再执行** —— 写在 tick 里的锚点回传/回血全部停摆。
 * 剑御傀儡同样有 {@code CompanionAnchor.anchorTick}，假玩家同样有 {@code PlayerAnchor}，
 * 但它们都依赖各自的 tick；本类改用**服务端 tick**（{@code GuardTicker}，与实体是否 tick 无关）。
 *
 * <p>口径：只修**同一个实例**的坐标（{@link RawEntity#forcePos} 会写后读回自证）；
 * 不 new、不换 UUID、不移动“正常的远距离位置”（只认非有限/地图外/-999 哨兵）。
 * 每个实体的“上次可用坐标”在这里记住；坏掉时按它拉回，没有记录才退到世界出生点。
 */
public final class PoseWatch {

    /** 修复次数（自证）。 */
    public static final AtomicLong REPAIRED = new AtomicLong();
    /** 修不回去的次数（读回不一致 / 没有可用兜底）。 */
    public static final AtomicLong FAILED = new AtomicLong();
    /** 当前在册实体数。 */
    public static final AtomicLong TRACKED = new AtomicLong();
    /** 最近一次动作（自证行）。 */
    private static volatile String last = "-";

    /** 上限：只服务少量我方实体，防泄漏。 */
    private static final int MAX = 128;

    /** 实体 → 上次可用坐标（按对象引用，不用 equals：第三方可重写 equals）。 */
    private static final Map<Entity, double[]> LAST = new IdentityHashMap<Entity, double[]>();

    private PoseWatch() {
    }

    /** 记一次“可用坐标”；只在坐标可用时更新（坏坐标永远不能成为锚）。 */
    public static void note(Entity e) {
        try {
            if (e == null) {
                return;
            }
            double[] p = RawEntity.pos(e);
            if (p == null || !PoseSanity.sane(p[0], p[1], p[2])) {
                return;
            }
            synchronized (LAST) {
                if (LAST.size() > MAX && !LAST.containsKey(e)) {
                    LAST.clear();   // 极简清理：我方实体数量本来就很少
                }
                LAST.put(e, p);
                TRACKED.set(LAST.size());
            }
        } catch (Throwable t) {
            SilentWatch.note("PoseWatch.note", t);
        }
    }

    /**
     * 如果坐标已经不可用，按“上次可用坐标 → 世界出生点”拉回。
     *
     * @return true = 这次真的修了
     */
    public static boolean repairIfBad(Entity e) {
        try {
            if (e == null || e.level() == null || e.level().isClientSide()) {
                return false;
            }
            double[] p = RawEntity.pos(e);
            if (p != null && PoseSanity.sane(p[0], p[1], p[2])) {
                note(e);
                return false;
            }
            double[] fb = null;
            synchronized (LAST) {
                double[] a = LAST.get(e);
                if (a != null && PoseSanity.sane(a[0], a[1], a[2])) {
                    fb = a;
                }
            }
            if (fb == null) {
                try {
                    var sp = e.level().getSharedSpawnPos();
                    fb = new double[]{sp.getX() + 0.5D, sp.getY(), sp.getZ() + 0.5D};
                } catch (Throwable ignored) {
                    /* 允许：取不到出生点就如实失败，不伪造 */
                }
            }
            if (fb == null || !PoseSanity.sane(fb[0], fb[1], fb[2])) {
                FAILED.incrementAndGet();
                last = "无可用兜底 " + describe(e) + " " + (p == null ? "?" : PoseSanity.fmt(p[0], p[1], p[2]));
                return false;
            }
            boolean ok = RawEntity.forcePos(e, fb[0], fb[1], fb[2]);
            if (ok) {
                REPAIRED.incrementAndGet();
                last = describe(e) + " " + PoseSanity.fmt(p[0], p[1], p[2])
                        + " ⇒ " + PoseSanity.fmt(fb[0], fb[1], fb[2]);
                GuardEvents.reportThrottled("pose734:" + e.getId(),
                        "[修734 出界自愈] " + describe(e) + " 坐标被写到地图外（"
                                + PoseSanity.why(p[0], p[1], p[2]) + "）⇒ 已按上次可用坐标拉回 "
                                + PoseSanity.fmt(fb[0], fb[1], fb[2]) + "（同一实例，不 new/不换 UUID）");
            } else {
                FAILED.incrementAndGet();
                last = "写回失败 " + describe(e);
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("PoseWatch.repairIfBad", t);
            FAILED.incrementAndGet();
            return false;
        }
    }

    /** 批量看护（服务端 tick 用；传入的集合由调用方按引用维护）。 */
    public static int repairAll(Iterable<? extends Entity> entities) {
        int n = 0;
        if (entities == null) {
            return 0;
        }
        List<Entity> snapshot = new ArrayList<Entity>();
        for (Entity e : entities) {
            if (e != null) {
                snapshot.add(e);
            }
        }
        for (Entity e : snapshot) {
            if (repairIfBad(e)) {
                n++;
            }
        }
        return n;
    }

    /** 自证行。 */
    public static String line() {
        return "出界自愈=修" + REPAIRED.get() + "/败" + FAILED.get() + "/看" + TRACKED.get()
                + ("-".equals(last) ? "" : "（" + last + "）");
    }

    private static String describe(Entity e) {
        try {
            return e.getClass().getSimpleName() + " id=" + e.getId();
        } catch (Throwable t) {
            return "实体";
        }
    }

    /** 停服清理（防跨局引用泄漏）。 */
    public static void clear() {
        synchronized (LAST) {
            LAST.clear();
            TRACKED.set(0L);
        }
    }
}
