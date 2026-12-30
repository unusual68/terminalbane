package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

/**
 * 【修700】我方受保护实体的**非法坐标写前闸**。
 *
 * <p>11-12 14:26 局实证：归零兽被 ItemStars 打后，服务端日志反复打
 * “检测到缺失 ... pos=(NaN, NaN, NaN)”——对手先把目标位移成 NaN，再摘实体表；
 * 只回插实体表而不修坐标，实体就在表里但永远渲染/查询不到。
 *
 * <p>本闸只保护两类目标：
 * <ul>
 *   <li>归零兽（com.terminalbane.entity.AnnihilationBeast）；</li>
 *   <li>FakeHolderSpawner 在册的真·假玩家 / 外观假人。</li>
 * </ul>
 * 非法坐标 = 非有限值，或 -999 哨兵。普通实体、玩家正常传送一律不碰。
 */
public final class NanPosGuard {

    private static final String BEAST = "com.terminalbane.entity.AnnihilationBeast";
    private static volatile long lastLogMs;
    /** 【修704】近 10 秒被拦次数（汇总行用）。 */
    private static final java.util.concurrent.atomic.AtomicLong BLOCKED_N = new java.util.concurrent.atomic.AtomicLong();

    private NanPosGuard() {
    }

    /** @return true = 这次坐标写必须取消。 */
    public static boolean blocked(Entity e, double x, double y, double z, String where) {
        try {
            if (e == null) {
                return false;
            }
            boolean nonFinite = !(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z));
            boolean target = BEAST.equals(e.getClass().getName());
            // 【修1299】玩家的坐标永远不允许 NaN/Inf：第三方模组 VanillaEvent 直接写坏坐标时，
            //   不能因为"此刻没持剑/没被登记"就放行，否则客户端移动包被原版判非法直接踢人。
            if (!target && nonFinite && e instanceof net.minecraft.world.entity.player.Player) {
                target = true;
            }
            if (!target) {
                java.util.UUID id = e.getUUID();
                target = id != null && (FakeHolderSpawner.isSpawned(id)
                        || FakeHolderSpawner.isSpawnedVisual(id));
            }
            // 【2026-12-14】剑御靶子/傀儡 + 持剑真玩家：attack 的 nan_teleport 把坐标写 NaN，
            //   会让实体 tick/渲染/碰撞异常。纳入非法坐标防护。
            if (!target) {
                target = com.terminalbane.core.HolderWard.puppetLock(e)
                        || com.terminalbane.core.HolderWard.dummySwordWardActive(e)
                        || (e instanceof net.minecraft.world.entity.player.Player
                            && com.terminalbane.core.HolderWard.swordWardActive(e));
            }
            if (!target) {
                return false;
            }
            if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                    && !(Math.abs(x + 999.0D) < 0.01D
                    && Math.abs(y + 999.0D) < 0.01D
                    && Math.abs(z + 999.0D) < 0.01D)) {
                return false;
            }
            BLOCKED_N.incrementAndGet();
            long now = TrustedClock.monoMillis();
            // 【修704】2 秒 → 10 秒并带累计数：这类行在 01:58 局刷了几百条（日志 1.2MB 的一份子）。
            if (now - lastLogMs >= 10000L) {
                lastLogMs = now;
                String msg = "[修700] 拦非法坐标写：where=" + where
                        + "｜实体=" + e.getClass().getSimpleName() + " id=" + e.getId()
                        + "｜新坐标=(" + x + "," + y + "," + z + ")"
                        + "｜近10s累计=" + BLOCKED_N.getAndSet(0L);
                GuardEvents.reportThrottled("nanpos:" + e.getId(), msg);
                try {
                    com.terminalbane.TerminalBaneMod.LOGGER.warn(msg);
                } catch (Throwable ignored) {
                    /* 允许：日志失败不影响拦截 */
                }
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("NanPosGuard.blocked", t);
            return false;
        }
    }
}
