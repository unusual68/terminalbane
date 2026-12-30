package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【某状态模组 可学点 2/5】**服务端几何校验**（距离 / 朝向 / 遮挡）。
 *
 * <p>动机来自 某状态模组-1.1.3 的 {@code TruthAttackHandler}：它不信任客户端"我打中了"，
 * 在服务端校验 {@code range²=36}、{@code facing dot≥0.7}、{@code origin offset²≤1}，
 * 再用手写 OBB 做命中。我们的 {@link SwordSweep} 是"自带判定"，同样需要一套
 * 可测试、可复用的几何判据，而不是散落的魔数。
 *
 * <p>本类只做纯数学，不依赖 Minecraft；方块遮挡由调用方用 {@code level.clip} 得到距离后
 * 交给 {@link #clearPath(double, double)}。计数进 {@link #line()}。
 */
public final class AttackGeometry {

    /** 某状态模组 的默认值：±60°（dot 0.5）；我们沿用同一量级。 */
    public static final double DEFAULT_MIN_DOT = 0.5D;
    /** 命中点与目标中心允许的误差平方（0.5 格）：方块射线撞在目标表面时不算墙。 */
    public static final double PATH_EPS_SQ = 0.25D;

    public static final AtomicLong CHECKS = new AtomicLong();
    public static final AtomicLong REJECT_RANGE = new AtomicLong();
    public static final AtomicLong REJECT_ANGLE = new AtomicLong();
    public static final AtomicLong REJECT_PATH = new AtomicLong();

    private AttackGeometry() {
    }

    public static double distanceSq(double dx, double dy, double dz) {
        return dx * dx + dy * dy + dz * dz;
    }

    /** 视线单位向量与"眼睛→目标"单位向量的点积；距离过近/零向量返回 -1。 */
    public static double facingDot(double dx, double dy, double dz,
                                   double lx, double ly, double lz) {
        double d2 = distanceSq(dx, dy, dz);
        double l2 = distanceSq(lx, ly, lz);
        if (d2 < 1.0E-6D || l2 < 1.0E-6D) {
            return -1.0D;
        }
        return (dx * lx + dy * ly + dz * lz) / Math.sqrt(d2 * l2);
    }

    public static boolean withinRange(double d2, double range) {
        CHECKS.incrementAndGet();
        if (!Double.isFinite(d2) || !Double.isFinite(range) || range <= 0.0D) {
            REJECT_RANGE.incrementAndGet();
            return false;
        }
        if (d2 > range * range) {
            REJECT_RANGE.incrementAndGet();
            return false;
        }
        return true;
    }

    public static boolean facing(double dot, double minDot) {
        if (!Double.isFinite(dot) || dot < minDot) {
            REJECT_ANGLE.incrementAndGet();
            return false;
        }
        return true;
    }

    /**
     * 方块射线是否挡在目标前面。
     *
     * @param blockHitD2 眼睛到方块撞点的距离平方（没有撞到方块传 {@code <=0}）
     * @param targetD2   眼睛到目标中心的距离平方
     * @return true ⇒ 路径清晰，可以打
     */
    public static boolean clearPath(double blockHitD2, double targetD2) {
        if (!Double.isFinite(blockHitD2) || blockHitD2 <= 0.0D) {
            return true;
        }
        if (!Double.isFinite(targetD2)) {
            REJECT_PATH.incrementAndGet();
            return false;
        }
        // 撞点必须落在目标中心之前（留 0.5 格表面容差）
        if (blockHitD2 + PATH_EPS_SQ < targetD2) {
            REJECT_PATH.incrementAndGet();
            return false;
        }
        return true;
    }

    /** 一次完整判定：距离 → 朝向 → 遮挡。调用方在拿到方块距离后使用。 */
    public static boolean valid(double d2, double range, double dot, double minDot,
                                double blockHitD2) {
        return withinRange(d2, range) && facing(dot, minDot) && clearPath(blockHitD2, d2);
    }

    public static void resetForTest() {
        CHECKS.set(0L);
        REJECT_RANGE.set(0L);
        REJECT_ANGLE.set(0L);
        REJECT_PATH.set(0L);
    }

    public static String line() {
        return "几何校验=查" + CHECKS.get() + "/距" + REJECT_RANGE.get()
                + "/角" + REJECT_ANGLE.get() + "/挡" + REJECT_PATH.get();
    }
}
