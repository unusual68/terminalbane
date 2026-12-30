package com.terminalbane.core;

/**
 * 【修734】**坐标可用性**（纯逻辑，不依赖 Minecraft 类，便于离线真值表测试）。
 *
 * <h2>为什么要有这一层（2026-11-17 03:07 局实证）</h2>
 * 对手的武器/辅助链把归零兽写到 {@code (-999999, -999999, -999999)}：
 * <ul>
 *   <li>旧的 {@code RawEntity.posFinite} 只把 {@code -999} 当哨兵 ⇒ {@code -999999} 判“合法”；</li>
 *   <li>{@code repairIdentity/quickRawRepair/ensurePresent} 全都据此判“坐标没坏” ⇒ 一次都不写回；</li>
 *   <li>坐标落在世界外 ⇒ {@code canPositionTick=false} ⇒ 实体**不再 tick**（自愈逻辑一起停）；
 *       段也永远是 HIDDEN ⇒ {@code /say @e}、选择器、渲染、碰撞箱全部消失；</li>
 *   <li>同一实例随后反复被直插实体表，形成“命令=in / 选择器=OUT / 段=HIDDEN”的自愈死循环。</li>
 * </ul>
 *
 * <p>判据 = 有限 + 不在地图外 + 不是 {-999,-999,-999} 哨兵。世界边界取原版上限
 * （±3.0E7），纵向留足自定义维度余量（-2048..4096）；任何真实实体都不可能在 -999999 的 Y 上。
 *
 * <p><b>纪律</b>：只回答“这个三元组能不能用”，不做任何修复；修复仍由 {@link RawEntity#forcePos}
 * 与各实体的自愈链完成。
 */
public final class PoseSanity {

    /** 原版世界边界（方块）。超出这个范围一定是被写坏的哨兵/溢出值。 */
    public static final double WORLD_LIMIT = 3.0E7D;
    /** 纵向余量下界（原版最低 -64；自定义维度再低也不可能到 -2048 以下）。 */
    public static final double MIN_Y = -2048.0D;
    /** 纵向余量上界（原版最高 320；留到 4096 足够覆盖模组维度）。 */
    public static final double MAX_Y = 4096.0D;

    private PoseSanity() {
    }

    /** 这个坐标能不能用。 */
    public static boolean sane(double x, double y, double z) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return false;
        }
        if (Math.abs(x) > WORLD_LIMIT || Math.abs(z) > WORLD_LIMIT) {
            return false;
        }
        if (y < MIN_Y || y > MAX_Y) {
            return false;
        }
        // 原版“实体已不在世界里”的 -999 哨兵（旧判据已有，保留）。
        return !(Math.abs(x + 999.0D) < 0.01D
                && Math.abs(y + 999.0D) < 0.01D
                && Math.abs(z + 999.0D) < 0.01D);
    }

    /** 一行诊断：坏在哪一项（日志/账本用）。 */
    public static String why(double x, double y, double z) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return "非有限值";
        }
        if (Math.abs(x) > WORLD_LIMIT || Math.abs(z) > WORLD_LIMIT) {
            return "超出世界边界";
        }
        if (y < MIN_Y || y > MAX_Y) {
            return "超出纵向范围";
        }
        if (Math.abs(x + 999.0D) < 0.01D && Math.abs(y + 999.0D) < 0.01D
                && Math.abs(z + 999.0D) < 0.01D) {
            return "-999 哨兵";
        }
        return "可用";
    }

    /** 便于日志：{@code (x,y,z)} 保留一位小数。 */
    public static String fmt(double x, double y, double z) {
        return "(" + one(x) + "," + one(y) + "," + one(z) + ")";
    }

    private static String one(double v) {
        return Double.isFinite(v) ? String.format("%.1f", v) : String.valueOf(v);
    }
}
