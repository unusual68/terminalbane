package com.terminalbane.core;

/**
 * 【修735】**属性写入下限**（纯逻辑）。
 *
 * <p>2026-11-17 12:48 局：外部模组 的 `EntityKillerHelp` 在攻击链里
 * `getAttribute(MAX_HEALTH).setBaseValue(0.0)`；base=0 后 `setHealth(x)` 被
 * `clamp(0, getMaxHealth())` 永远夹回 0，我方回血一次都不可能成功。
 *
 * <p>这里只回答“这次 base 写入该不该拦”，不碰 Minecraft 对象；登记/日志在 {@link AttributeWard}。
 */
public final class WriteFloor {

    /** 任何被守护实体的 MAX_HEALTH base 下限。 */
    public static final double MIN_BASE = 1.0D;

    private WriteFloor() {
    }

    /** 这次值是否低于下限（含 NaN/Infinity）。 */
    public static boolean tooLow(double value) {
        return !Double.isFinite(value) || value < MIN_BASE;
    }

    /**
     * 该不该拦这次 base 写入。
     *
     * @param guarded 该属性实例是否已登记为“我方实体”
     * @param reentry 是否在我方修复/初始化作用域内
     */
    public static boolean blockBaseWrite(boolean guarded, boolean reentry, double value) {
        if (!guarded || reentry) {
            return false;
        }
        return tooLow(value);
    }
}
