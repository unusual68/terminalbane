package com.terminalbane.core;

/**
 * 【修735】**纯逻辑阈值**（不依赖任何 Minecraft 类，便于离线真值表与变异测试）。
 *
 * <p>两类“会被对手写成巨大值/非法值”的物理量：
 * <ul>
 *   <li><b>速度</b>：{@link #speedBad} —— 非有限或单 tick 位移超过 {@link #MAX_SPEED}；</li>
 *   <li><b>包围盒</b>：{@link #boxSizeOk} / {@link #boxBoundsOk} —— 非有限、零体积、巨大、地图外。</li>
 * </ul>
 * 阈值来自 2026-11-17 12:49 局的线程快照：服务端 tick 停 122 秒，三份快照都停在
 * {@code AnnihilationBeast.tick → travel → Entity.move → BlockCollisions}。
 */
public final class GuardLimits {

    /** 单 tick 允许的最大速度（方块/tick）。 */
    public static final double MAX_SPEED = 16.0D;
    /** 包围盒单边最大尺寸（原版最大的末影龙约 16×8）。 */
    public static final double MAX_BOX = 64.0D;
    /** 世界边界（方块）。 */
    public static final double WORLD_LIMIT = 3.0E7D;
    /** 最小非零体积（与原 boxSane 一致）。 */
    public static final double MIN_BOX = 1.0E-4D;

    private GuardLimits() {
    }

    /** 速度是否不可用（非有限 或 超过上限）。 */
    public static boolean speedBad(double x, double y, double z) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return true;
        }
        return x * x + y * y + z * z > MAX_SPEED * MAX_SPEED;
    }

    /** 包围盒尺寸是否可用：有限、非零体积、不超过 {@link #MAX_BOX}。 */
    public static boolean boxSizeOk(double w, double h, double d) {
        if (!Double.isFinite(w) || !Double.isFinite(h) || !Double.isFinite(d)) {
            return false;
        }
        if (!(w > MIN_BOX && h > MIN_BOX && d > MIN_BOX)) {
            return false;
        }
        return w <= MAX_BOX && h <= MAX_BOX && d <= MAX_BOX;
    }

    /** 包围盒位置是否在世界内（x/z 边界 + y 纵向余量）。 */
    public static boolean boxBoundsOk(double minX, double maxX, double minY, double maxY,
                                      double minZ, double maxZ) {
        return Math.abs(minX) <= WORLD_LIMIT && Math.abs(maxX) <= WORLD_LIMIT
                && Math.abs(minZ) <= WORLD_LIMIT && Math.abs(maxZ) <= WORLD_LIMIT
                && minY >= -2048.0D && maxY <= 4096.0D;
    }
}
