package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.TrustedClock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 【修1110】「卡死现场」取证 + 客户端饥饿夹取。
 *
 * <p>为什么要有它：12-05 16:43 局玩家一进世界就动不了，日志里能看到的只有每 15 秒一次的
 * 「【解冻】位置长时间未变」，**看不出卡在哪一层**（输入没进来 / 玩家没 tick / travel 被覆盖 /
 * 被服务端拉回）。移动体检（{@code moveDiag}）那局是关着的 ⇒ 一条证据都没有。
 * <p>本类**无条件**运行（不受 {@code moveDiag} 开关控制），只在「位置 5 秒没变」时才落一条，
 * 每 10 秒最多一条，前 20 条必打、之后每 60 秒一条 ⇒ 不刷屏，但一定留得下现场。
 *
 * <p>判读法（下一局直接看这一行）：
 * <pre>
 *   tickCount 增量 = 0  ⇒ 玩家**没被 tick**（本类会同时补 tick，见 PlayerTickKeepaliveClient）
 *   tickCount 增量 > 0 且 move 增量 = 0 ⇒ tick 在跑但 travel/move 没被调用（被对手覆盖）
 *   move 增量 > 0 且位置不变 ⇒ move 被吃掉（碰撞/包围盒/服务端拉回）
 *   输入轴全 0 且按键全 false ⇒ 键盘没进来（界面占着/失焦）
 * </pre>
 */
public final class StuckForensics {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    private static final long STUCK_MS = 5000L;
    private static final long LOG_GAP_MS = 10000L;
    private static final int TAIL_GAP_MS = 60000;

    private static boolean seeded;
    private static double sx;
    private static double sy;
    private static double sz;
    private static long stillSince;
    private static long lastLogAt;
    private static int lines;

    private static int baseTickCount = Integer.MIN_VALUE;
    private static long baseGameTime = Long.MIN_VALUE;
    private static int baseMove = -1;

    private static int foodClamps;
    private static long lastFoodLogAt;
    /** 【修1111】「静立」跳过次数：tick/世界/move 都在推进 + 无输入 ⇒ 玩家只是没动，不是卡死。 */
    private static int idleSkips;
    private static long lastIdleLogAt;

    private StuckForensics() {
    }

    /** 客户端 tick 开始：记录基线（tickCount / 世界时间 / move 计数）。 */
    public static void tickStart() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                seeded = false;
                baseTickCount = Integer.MIN_VALUE;
                baseGameTime = Long.MIN_VALUE;
                baseMove = -1;
                return;
            }
            baseTickCount = mc.player.tickCount;
            baseGameTime = mc.level == null ? Long.MIN_VALUE : mc.level.getGameTime();
            baseMove = PosTrace.moveCount();
        } catch (Throwable ignored) {
        }
    }

    /** 客户端 tick 结束：判位置 + 夹饥饿 + 落现场。 */
    public static void tickEnd() {
        try {
            if (!BaneConfig.tickForensics) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                seeded = false;
                return;
            }
            LocalPlayer p = mc.player;

            // ---- ① 客户端饥饿值夹取：第三方把 foodLevel 写成 Integer.MAX_VALUE（本局实测 2147483647）
            try {
                int fl = p.getFoodData().getFoodLevel();
                if (fl > 20) {
                    p.getFoodData().setFoodLevel(20);
                    foodClamps++;
                    long nowF = TrustedClock.monoMillis();
                    if (foodClamps <= 3 || nowF - lastFoodLogAt >= 30000L) {
                        lastFoodLogAt = nowF;
                        LOG.warn("[修1110 饥饿夹取] 客户端饥饿被写成 {}（合法上限 20）⇒ 已夹回 20｜累计 {} 次", fl, foodClamps);
                    }
                }
            } catch (Throwable ignored) {
            }

            // ---- ② 位置静止判定
            long now = TrustedClock.monoMillis();
            if (!seeded) {
                seeded = true;
                sx = p.getX();
                sy = p.getY();
                sz = p.getZ();
                stillSince = now;
                return;
            }
            double moved = Math.abs(p.getX() - sx) + Math.abs(p.getY() - sy) + Math.abs(p.getZ() - sz);
            if (moved > 0.05D) {
                sx = p.getX();
                sy = p.getY();
                sz = p.getZ();
                stillSince = now;
                return;
            }
            if (now - stillSince < STUCK_MS) {
                return;
            }
            // 【修1111】静止 ≠ 卡死（12-06 23:46 局实证）：
            //   玩家在创造物品栏里翻东西 / 单纯站着不动，位置 5→75 秒不变，
            //   但 玩家tick / 世界tick / move 调用 三条链都在正常推进，输入轴与按键全 0
            //   ⇒ 本类此前每 10 秒打一条「卡死现场」，把真正的现场淹了。
            //   现在：三条链都推进 + 无输入 ⇒ 判「静立」，不打 WARN，只把静止起点往前推。
            //   真卡死（tick 不涨 / move 不涨 / 有输入但位置不变）仍然照打。
            if (idleInput(p, mc) && chainAlive(p, mc)) {
                stillSince = now;
                idleSkips++;
                if (idleSkips == 1 || now - lastIdleLogAt >= 300000L) {
                    lastIdleLogAt = now;
                    LOG.info("[修1111 静立] 位置 {} 秒未变，但 tick/move 正常且无输入 ⇒ 判定「只是没动」，"
                            + "不计卡死（累计跳过 {} 次；真卡死仍会打 WARN）", STUCK_MS / 1000L, idleSkips);
                }
                return;
            }
            long gap = lines < 20 ? LOG_GAP_MS : TAIL_GAP_MS;
            if (now - lastLogAt < gap) {
                return;
            }
            lastLogAt = now;
            lines++;

            dump(mc, p, now);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修1111】输入轴/按键是否全为 0（读不到 ⇒ 保守当作"有输入"，宁可多报也不漏报）。
     *
     * <p>【修1127 · 2026-12-09】Shift **不是移动输入**：12-09 17:06 局实证——玩家潜行站着不动
     * （fwd=0/side=0/跳=false，只有 Shift=true），修1111 旧判据把 shiftKeyDown/keyShift 当成
     * "有输入" ⇒ 判不了静立 ⇒ 修1110 随即打出「卡死现场」WARN，与修1111「只是没动」自相矛盾。
     * 潜行只改变姿态/速度，不产生位移；把它从"有输入"集合里拿掉，与 `chainAlive` 三条链
     * 联合判定即可：真卡死（tick/move 不涨，或有 WASD/跳跃输入但位置不变）仍照常打 WARN。
     */
    private static boolean idleInput(LocalPlayer p, Minecraft mc) {
        try {
            boolean axes = Math.abs(p.input.forwardImpulse) < 1.0E-4F
                    && Math.abs(p.input.leftImpulse) < 1.0E-4F
                    && !p.input.jumping;   // 【修1127】不再要求 !shiftKeyDown：潜行≠移动
            boolean keys = !mc.options.keyUp.isDown() && !mc.options.keyDown.isDown()
                    && !mc.options.keyLeft.isDown() && !mc.options.keyRight.isDown()
                    && !mc.options.keyJump.isDown();   // 【修1127】不再要求 !keyShift
            return axes && keys;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1111】三条链是否都在推进：玩家 tickCount / 世界 gameTime / PosTrace.move 调用。 */
    private static boolean chainAlive(LocalPlayer p, Minecraft mc) {
        try {
            int tcDelta = (baseTickCount == Integer.MIN_VALUE) ? -1 : (p.tickCount - baseTickCount);
            long gtDelta = (baseGameTime == Long.MIN_VALUE || mc.level == null) ? -1L
                    : (mc.level.getGameTime() - baseGameTime);
            int mvDelta = (baseMove < 0) ? -1 : (PosTrace.moveCount() - baseMove);
            return tcDelta > 0 && gtDelta > 0L && mvDelta > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void dump(Minecraft mc, LocalPlayer p, long now) {
        try {
            int tcDelta = (baseTickCount == Integer.MIN_VALUE) ? -1 : (p.tickCount - baseTickCount);
            long gtDelta = (baseGameTime == Long.MIN_VALUE || mc.level == null) ? -1 : (mc.level.getGameTime() - baseGameTime);
            int mvDelta = (baseMove < 0) ? -1 : (PosTrace.moveCount() - baseMove);

            StringBuilder b = new StringBuilder("[修1110 卡死现场] ");
            b.append("静=").append((now - stillSince) / 1000L).append("s")
                    .append(" 位置=(").append(f(p.getX())).append(',').append(f(p.getY())).append(',').append(f(p.getZ())).append(')')
                    .append(" | 玩家tick+=").append(tcDelta)
                    .append(" 世界tick+=").append(gtDelta)
                    .append(" move调用+=").append(mvDelta)
                    .append(" | 类=").append(p.getClass().getName())
                    .append(" 实例=").append(Integer.toHexString(System.identityHashCode(p)));
            try {
                b.append(" 输入[fwd=").append(p.input.forwardImpulse)
                        .append(",side=").append(p.input.leftImpulse)
                        .append(",跳=").append(p.input.jumping)
                        .append(",潜=").append(p.input.shiftKeyDown).append(']');
            } catch (Throwable ignored) {
                b.append(" 输入[读不到]");
            }
            try {
                b.append(" 按键[W=").append(mc.options.keyUp.isDown())
                        .append(",S=").append(mc.options.keyDown.isDown())
                        .append(",A=").append(mc.options.keyLeft.isDown())
                        .append(",D=").append(mc.options.keyRight.isDown())
                        .append(",空格=").append(mc.options.keyJump.isDown())
                        .append(",Shift=").append(mc.options.keyShift.isDown()).append(']');
            } catch (Throwable ignored) {
            }
            b.append(" 屏=").append(mc.screen == null ? "无" : mc.screen.getClass().getSimpleName())
                    .append(" 鼠标抓取=").append(mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed())
                    .append(" 窗口激活=").append(mc.isWindowActive())
                    .append(" FPS=").append(mc.getFps());
            LOG.warn(b.toString());

            StringBuilder d = new StringBuilder("[修1110 卡死现场·细节] ");
            d.append("Δ=").append(p.getDeltaMovement())
                    .append(" 落地=").append(p.onGround())
                    .append(" 卡方块=").append(p.isInWall())
                    .append(" 乘客=").append(p.isPassenger())
                    .append(" 无物理=").append(p.noPhysics)
                    .append(" 飞行=").append(p.getAbilities().flying)
                    .append(" 血=").append(p.getHealth())
                    .append(" 饥饿=").append(p.getFoodData().getFoodLevel())
                    .append(" 死亡计时=").append(p.deathTime)
                    .append(" 受伤计时=").append(p.hurtTime)
                    .append(" 存活=").append(p.isAlive())
                    .append(" 已移除=").append(p.isRemoved())
                    .append(" 旁观=").append(p.isSpectator())
                    .append(" 包围盒Y=").append(f(p.getBoundingBox().minY)).append("..").append(f(p.getBoundingBox().maxY))
                    .append(" 补tick累计=").append(PlayerTickKeepaliveClient.rescued());
            LOG.warn(d.toString());
        } catch (Throwable ignored) {
        }
    }

    private static String f(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }
}
