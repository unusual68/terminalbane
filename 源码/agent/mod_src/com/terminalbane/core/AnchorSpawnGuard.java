package com.terminalbane.core;

import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修687】<b>固定生成点闸</b>——挡住"不看鼠标位置、永远空投到原点柱"的第三方召唤。
 *
 * <h2>为什么需要它（反编译实证，详见 {@code docs/74-反编译-对手模组生物蛋与帕姆.md}）</h2>
 * 对手模组的生物蛋（{@code 第三方生物蛋} → {@code ItemBaseSpawn}）右键时调用：
 * <pre>
 *   entityType.spawn(serverLevel, stack, player, new BlockPos(0, 70 + yOffset, 0), SPAWN_EGG, ...)
 * </pre>
 * 也就是说：<b>不管你把鼠标指在哪，召唤物永远出现在 (0, 70+yOffset, 0)</b>（帕姆 yOffset=-3 ⇒ (0,67,0)）。
 * 正常生成蛋/召唤物都落在玩家眼前几格内；"固定坐标空投"是这类对手独有的行为。
 *
 * <h2>判据（四条同时成立才拦）</h2>
 * <ol>
 *   <li><b>第三方类</b>：不是原版 / Forge / Mojang / 我们自己（不针对任何具体 mod 名）；</li>
 *   <li><b>落点在原点柱</b>：{@code |x|<=4、|z|<=4、40<=y<=100}（覆盖 70+yOffset 的常见带宽）；</li>
 *   <li><b>附近没有玩家</b>：8 格内有人 ⇒ 就是他自己放的，放行（正常玩法不受影响）；</li>
 *   <li>总闸 {@link BaneConfig#anchorSpawnGuard} 开着。</li>
 * </ol>
 *
 * <p>只拦"加入世界"这一步（{@code ServerLevel.addFreshEntity} / {@code levelAdd}）；
 * 不碰实体本身、不 new、不换 UUID。被拦下的会记账（10 秒节流一行）。</p>
 */
public final class AnchorSpawnGuard {

    /** 原点柱中心（世界原点）。 */
    public static final double X = 0.0D;
    public static final double Z = 0.0D;
    /** 落点半径（格）。 */
    public static final double RADIUS = 4.0D;
    /** 高度带宽：70 + yOffset（帕姆 -3 ⇒ 67；留足余量）。 */
    public static final double Y_MIN = 40.0D;
    public static final double Y_MAX = 100.0D;
    /** 这个距离内有玩家 ⇒ 视为"玩家自己放的"，放行。 */
    public static final double PLAYER_NEAR = 8.0D;

    private static volatile long blocked;

    private AnchorSpawnGuard() {
    }

    /** 由 {@code EntityAddGuardMixin} 在实体加入世界之前调用（服务端线程）。 */
    public static boolean shouldBlock(Entity entity) {
        try {
            if (entity == null || !BaneConfig.anchorSpawnGuard) {
                return false;
            }
            if (FakeHolderSpawner.isOurs(entity)) {
                return false;
            }
            String cls = entity.getClass().getName();
            if (cls.startsWith("net.minecraft.") || cls.startsWith("net.minecraftforge.")
                    || cls.startsWith("com.mojang.") || cls.startsWith("com.terminalbane.")) {
                return false;
            }
            double x = entity.getX();
            double y = entity.getY();
            double z = entity.getZ();
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                return false;
            }
            if (Math.abs(x - X) > RADIUS || Math.abs(z - Z) > RADIUS) {
                return false;
            }
            if (y < Y_MIN || y > Y_MAX) {
                return false;
            }
            return !playerNear(entity);
        } catch (Throwable t) {
            SilentWatch.note("AnchorSpawnGuard.shouldBlock", t);
            return false;
        }
    }

    /** 8 格内有真人 ⇒ 这是"在眼前放的"，不算空投。 */
    private static boolean playerNear(Entity entity) {
        try {
            net.minecraft.world.level.Level level = entity.level();
            if (level == null) {
                return true;   // 判不了就保守放行（宁可漏拦，不可误伤正常玩法）
            }
            List<? extends Player> players = level.players();
            for (Player p : players) {
                if (p != null && p.distanceToSqr(entity) <= PLAYER_NEAR * PLAYER_NEAR) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("AnchorSpawnGuard.playerNear", t);
            return true;
        }
    }

    /** 拦下之后的统一记账（节流：同一类 10 秒一行）。 */
    public static void noteBlocked(Entity entity) {
        blocked++;
        String cls = entity == null ? "?" : entity.getClass().getName();
        GuardEvents.reportThrottled("anchorspawn687:" + cls,
                "【修687 固定生成点闸】第三方实体被空投到原点柱 ⇒ 拒绝加入世界｜类=" + cls
                        + "｜坐标=" + (entity == null ? "?" : ((int) entity.getX()) + "," + (int) entity.getY()
                        + "," + (int) entity.getZ())
                        + "（正常生成蛋落在玩家眼前，不会走这条；累计 " + blocked + " 次）");
    }

    /** 自证行片段。 */
    public static String line() {
        return "原点空投闸=拦" + blocked;
    }

    /** 离线回归用：纯判据（不碰世界）。 */
    public static boolean looksLikeAnchorDrop(boolean thirdPartyClass, boolean finite,
                                              double x, double y, double z, boolean playerNear) {
        return thirdPartyClass && finite
                && Math.abs(x - X) <= RADIUS && Math.abs(z - Z) <= RADIUS
                && y >= Y_MIN && y <= Y_MAX && !playerNear;
    }
}
