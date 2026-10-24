package com.terminalbane.core;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * **剑自带判定**（第31轮修49）。
 * <p>
 * 为什么需要：对手可以让**原版的准星选中判定**根本选不到它 ——
 * 例如 `isPickable()=false`、判定箱为 0、或者它把自己的 `hurt()` 取消掉。
 * 那样你按左键时原版算出来"没打中任何实体"，客户端连攻击包都不会发 ⇒ **剑打不中她**（实测）。
 * <p>
 * 做法：**不依赖原版的命中结果**。玩家**挥剑**（`LivingEntity.swing`，客户端左键时服务端一定会收到）
 * 时，我们自己在服务端**按视线扇形 + 半径**找最近的"可处决实体"，直接走 {@link BaneCore#execute}
 * （它会自己处理"血量写 0 / die / 强制移除 / 进压制名单"）。
 * <p>
 * 判定全是**状态**：手里是不是我方剑、是不是服务端玩家、距离 / 夹角 / 是否真玩家 —— 不看任何名字。
 */
public final class SwordSweep {

    /** 同一次连点里最多每 150ms 找一次目标（防止长按狂刷）。 */
    private static final long COOLDOWN_MS = 150L;
    private static long lastSweep;

    private SwordSweep() {
    }

    /** 由 {@code SwordSweepMixin} 在每次挥剑时调用。 */
    public static void onSwing(LivingEntity self, InteractionHand hand) {
        try {
            if (hand != InteractionHand.MAIN_HAND) {
                return;
            }
            if (self instanceof ServerPlayer sp) {
                sweepNow(sp);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * **立刻做一次"自带判定"**（服务端）。
     * <p>两个入口都用它：① 挥剑（左键，{@link #onSwing}）；② 右键斩杀发现半径扫描一个都没命中时的兜底。
     *
     * @return 是否真的处决到了一个目标
     */
    public static boolean sweepNow(ServerPlayer sp) {
        try {
            // 【2026-10-20】安全/研究档：不自动选目标、不拆边界容器；研究档要的是普通剑基线。
            if (BaneConfig.safeMode || BaneConfig.labMode || !BaneConfig.combatMaster) {
                return false;
            }
            if (!BaneConfig.swordSweep || sp == null) {
                return false;
            }
            // 【CR86a · 2026-10-24】左键攻击方式不是“全链处决”时，自带判定**不得**再跑处决链。
            //   实机（09:02 局）：切成 HEALTH_PIN 后左键仍出现 killTrace 全链（拆甲/破壁/真伤/die/移除）——
            //   就是这里：挥剑触发的自带判定直接调 BaneCore.execute，完全绕过了 leftClickMode。
            if (!BaneConfig.leftClickKill) {
                return false;
            }
            if (!sp.getMainHandItem().is(com.terminalbane.TerminalBaneMod.BANE_SWORD.get())) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastSweep < COOLDOWN_MS) {
                return false;
            }
            Entity target = pick(sp);
            if (target == null) {
                return false;
            }
            lastSweep = now;
            // 第31轮修49：留一行日志 —— 用来确认"自带判定"到底有没有抓到她（排查"打不中"用）
            LAST_HIT_LOG = now;
            org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                    "[TerminalBane] 剑自带判定命中：{} @ {}, {}, {}（距离 {}）",
                    target.getClass().getName(),
                    String.format("%.1f", target.getX()),
                    String.format("%.1f", target.getY()),
                    String.format("%.1f", target.getZ()),
                    String.format("%.2f", Math.sqrt(target.distanceToSqr(sp))));
            // 【接手轮 · 2026-10-17】反境界两条破法：命中**他们的**实体 ⇒ 当场拆支柱
            //   （上一版只挂在「总攻」链上，而那条链那局一次都没触发 ⇒ 白搭。这里每次命中都走。）
            try {
                if (com.terminalbane.core.BoundaryNames.isTheirClass(target.getClass().getName())) {
                    com.terminalbane.core.BoundaryPurge.dismantle(target);
                }
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.count("SwordSweep", t);
            }
            // 只改血 / 只改血·钉死：命中判定照旧，但**只写血**
            if (BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_ONLY) {
                HealthOnlyAttack.strike(target, sp);
                return true;
            }
            if (BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_PIN) {
                HealthOnlyAttack.strikePin(target, sp);
                return true;
            }
            return BaneCore.execute(target, sp);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 上次命中的时刻（供诊断显示）。 */
    private static volatile long LAST_HIT_LOG;

    /** 上次"自带判定"出手的时刻（供诊断显示）。 */
    public static long lastHitAt() {
        return LAST_HIT_LOG;
    }

    /**
     * 自己找目标：**视线方向 ±60° 的圆锥 + 半径内最近的那个"可处决生物"**。
     * <p>排除：自己、真玩家、已移除 / 已死、非生物（方块/掉落物等）。
     */
    private static Entity pick(ServerPlayer sp) {
        try {
            if (!(sp.level() instanceof ServerLevel level)) {
                return null;
            }
            Vec3 eye = sp.getEyePosition();
            Vec3 look = sp.getLookAngle();
            double lenLook = Math.sqrt(look.x * look.x + look.y * look.y + look.z * look.z);
            if (lenLook < 1.0E-4D) {
                return null;
            }
            double lx = look.x / lenLook;
            double ly = look.y / lenLook;
            double lz = look.z / lenLook;

            double range = Math.max(2.0D, BaneConfig.sweepRange);
            double bestD = Double.MAX_VALUE;
            Entity best = null;
            for (Entity e : StoragePurger.copyAll(level.getEntities().getAll())) { // 【修242 b5】快照化：防遍历期改容器（CME/被吞）
                if (e == null || e == sp || e.isRemoved()) {
                    continue;
                }
                if (BaneCore.isRealPlayer(e)) {
                    continue; // 真玩家永不自动命中
                }
                if (!(e instanceof LivingEntity le) || !le.isAlive()) {
                    continue;
                }
                double dx = e.getX() - eye.x;
                double dy = (e.getY() + e.getBbHeight() * 0.5D) - eye.y;
                double dz = e.getZ() - eye.z;
                double d2 = dx * dx + dy * dy + dz * dz;
                if (d2 > range * range) {
                    continue;
                }
                double d = Math.sqrt(d2);
                if (d < 1.0E-3D) {
                    continue;
                }
                double dot = (dx * lx + dy * ly + dz * lz) / d;
                if (dot < 0.5D) {
                    continue; // 不在视线 ±60° 的圆锥里
                }
                if (d2 < bestD) {
                    bestD = d2;
                    best = e;
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }
}