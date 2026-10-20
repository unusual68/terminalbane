package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.PositionGuard;
import com.terminalbane.core.TickGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 「移动体检」诊断（第31轮修19）——用来定位"动不了"到底卡在哪一层。
 * <p>
 * 每 20 tick（1 秒）打一行日志，把**能区分原因**的状态全列出来：
 * <ul>
 *   <li><b>客户端</b>：本地玩家坐标 / onGround / fallDistance / deltaMovement / 是否卡在方块里 /
 *       是否骑乘 / <b>输入轴（forwardImpulse、leftImpulse、jumping、shift）</b> / 当前打开的界面 /
 *       鼠标是否被抓取 / 窗口是否激活 / FPS；</li>
 *   <li><b>服务端</b>：该玩家的坐标 / onGround / 移动速度属性 / 是否被坐标守护拉回过（次数）/
 *       是否被 tick 表守护塞回过（次数）。</li>
 * </ul>
 * 判读法：
 * <pre>
 *   A. 你按着方向键，但 forwardImpulse/leftImpulse 全是 0 → **输入没进来**（启动器/输入层问题，
 *      不是 mod：看「屏=」是不是被某个界面占着，以及「鼠标抓取/窗口激活」）；
 *   B. 输入轴有值，但客户端坐标不动 → **客户端被卡住**（inWall/乘客/noPhysics/界面）；
 *   C. 客户端在动、服务端坐标不动（或反复回到同一点）→ **服务端侧被卡**（看拉回/塞回计数、
 *      tick 表是否在表里）；
 *   D. 两边都不动且 FPS 极低 → 不是"动不了"而是**卡顿**。
 * </pre>
 * 开关：{@link BaneConfig#moveDiag}（默认开；查完可在【系统】页关掉）。
 */
public final class MoveDiag {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** 打印间隔（tick）。 */
    private static final int INTERVAL = 20;
    /** 最多打多少行（避免刷屏；之后每 60 秒补一条）。 */
    private static final int MAX_LINES = 90;

    private static int clientTick;
    private static int serverTick;
    private static int lines;
    private static long lastExtra;

    private MoveDiag() {
    }

    /** 客户端每 tick 调用。 */
    public static void tickClient() {
        try {
            if (!BaneConfig.moveDiag) {
                return;
            }
            if (++clientTick % INTERVAL != 0) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            LocalPlayer p = mc.player;
            StringBuilder b = new StringBuilder("[移动体检·客] ");
            if (p == null) {
                b.append("玩家=null 屏=").append(screenName(mc)).append(" 窗口激活=").append(mc.isWindowActive());
            } else {
                b.append("坐标=").append(fmt(p.getX())).append(',').append(fmt(p.getY())).append(',')
                        .append(fmt(p.getZ()))
                        .append(" 落地=").append(p.onGround())
                        .append(" 下坠=").append(fmt(p.fallDistance))
                        .append(" Δ=").append(vec(p.getDeltaMovement()))
                        .append(" 卡方块=").append(p.isInWall())
                        .append(" 乘客=").append(p.isPassenger())
                        .append(" 无物理=").append(p.noPhysics)
                        .append(" 无敌=").append(p.isInvulnerable());
                try {
                    b.append(" 输入[fwd=").append(p.input.forwardImpulse)
                            .append(",side=").append(p.input.leftImpulse)
                            .append(",跳=").append(p.input.jumping)
                            .append(",潜=").append(p.input.shiftKeyDown).append(']');
                } catch (Throwable ignored) {
                }
                // 第31轮修23：原始按键状态（区分"按键没传到游戏"和"按键到了但人被钉住"）
                try {
                    b.append(" 按键[W=").append(mc.options.keyUp.isDown())
                            .append(",S=").append(mc.options.keyDown.isDown())
                            .append(",A=").append(mc.options.keyLeft.isDown())
                            .append(",D=").append(mc.options.keyRight.isDown())
                            .append(",空格=").append(mc.options.keyJump.isDown())
                            .append(",Shift=").append(mc.options.keyShift.isDown()).append(']');
                } catch (Throwable ignored) {
                }
                b.append(" 屏=").append(screenName(mc))
                        .append(" 鼠标抓取=").append(mc.mouseHandler.isMouseGrabbed())
                        .append(" 窗口激活=").append(mc.isWindowActive())
                        .append(" FPS=").append(mc.getFps());
            }
            LOG.info(b.toString());
            // 第31轮修22：细节行（维度 / 移除 / 能力 / 姿态 / 脚下与身体所在方块）
            try {
                if (p != null) {
                    StringBuilder d = new StringBuilder("[移动体检·客2] ");
                    d.append("维度=").append(p.level().dimension().location())
                            .append(" 被移除=").append(p.isRemoved())
                            .append(" 存活=").append(p.isAlive())
                            .append(" 死亡计时=").append(p.deathTime)
                            .append(" 受伤计时=").append(p.hurtTime)
                            .append(" 在床上=").append(p.isSleeping())
                            .append(" 旁观=").append(p.isSpectator())
                            .append(" 飞行=").append(p.getAbilities().flying)
                            .append(" 可飞=").append(p.getAbilities().mayfly)
                            .append(" 姿态=").append(p.getPose())
                            .append(" 脚下=").append(blockAt(p.level(), p.blockPosition().below()))
                            .append(" 身体处=").append(blockAt(p.level(), p.blockPosition()))
                            .append(" 包围盒Y=").append(fmt(p.getBoundingBox().minY)).append("..")
                            .append(fmt(p.getBoundingBox().maxY));
                    LOG.info(d.toString());
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /** 服务端每 tick 调用。 */
    public static void tickServer(MinecraftServer server) {
        try {
            if (!BaneConfig.moveDiag || server == null) {
                return;
            }
            if (++serverTick % INTERVAL != 0) {
                return;
            }
            for (net.minecraft.server.level.ServerPlayer sp : server.getPlayerList().getPlayers()) {
                StringBuilder b = new StringBuilder("[移动体检·服] 坐标=");
                b.append(fmt(sp.getX())).append(',').append(fmt(sp.getY())).append(',').append(fmt(sp.getZ()))
                        .append(" 落地=").append(sp.onGround())
                        .append(" 下坠=").append(fmt(sp.fallDistance))
                        .append(" Δ=").append(vec(sp.getDeltaMovement()))
                        .append(" 乘客=").append(sp.isPassenger())
                        .append(" 飞行=").append(sp.getAbilities().flying);
                try {
                    b.append(" 移速=").append(fmt(sp.getAttributeValue(Attributes.MOVEMENT_SPEED)));
                } catch (Throwable ignored) {
                }
                b.append(" | 坐标守护拉回=").append(PositionGuard.revertCount())
                        .append(" tick表塞回=").append(TickGuard.addCount())
                        .append(" tick表内=").append(inTickList(sp));
                LOG.info(b.toString());
                // 第31轮修22：细节行（维度 / 移除 / 生存 / 姿态 / 脚下与身体所在方块）
                try {
                    StringBuilder d = new StringBuilder("[移动体检·服2] ");
                    d.append("维度=").append(sp.level().dimension().location())
                            .append(" 被移除=").append(sp.isRemoved())
                            .append(" 存活=").append(sp.isAlive())
                            .append(" 死亡计时=").append(sp.deathTime)
                            .append(" 受伤计时=").append(sp.hurtTime)
                            .append(" 在床上=").append(sp.isSleeping())
                            .append(" 旁观=").append(sp.isSpectator())
                            .append(" 姿态=").append(sp.getPose())
                            .append(" 脚下=").append(blockAt(sp.level(), sp.blockPosition().below()))
                            .append(" 身体处=").append(blockAt(sp.level(), sp.blockPosition()))
                            .append(" 包围盒Y=").append(fmt(sp.getBoundingBox().minY)).append("..")
                            .append(fmt(sp.getBoundingBox().maxY));
                    LOG.info(d.toString());
                } catch (Throwable ignored) {
                }
            }
            if (++lines > MAX_LINES && TrustedClock.monoMillis() - lastExtra > 60_000L) {
                lastExtra = TrustedClock.monoMillis();
                LOG.info("[移动体检] （诊断行已超过 {} 条，之后每分钟补一条：可在【系统】页关掉「移动体检」）", MAX_LINES);
            }
        } catch (Throwable ignored) {
        }
    }
/** 第31轮修22：某坐标上的方块名（诊断用；空气显示 air）。 */
    private static String blockAt(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos) {
        try {
            net.minecraft.world.level.block.state.BlockState st = level.getBlockState(pos);
            if (st.isAir()) {
                return "air";
            }
            return st.getBlock().getName().getString() + "@" + pos.getY();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 第31轮修20：该玩家在不在服务端 tick 表里（null/? = 解析不到）。 */
    private static String inTickList(net.minecraft.server.level.ServerPlayer sp) {
        try {
            Boolean b = TickGuard.inServerTickList((net.minecraft.server.level.ServerLevel) sp.level(), sp);
            return b == null ? "?" : (b ? "是" : "否");
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String screenName(Minecraft mc) {
        try {
            return mc.screen == null ? "无(在游戏里)" : mc.screen.getClass().getSimpleName();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    private static String vec(net.minecraft.world.phys.Vec3 v) {
        if (v == null) {
            return "null";
        }
        return "(" + fmt(v.x) + "," + fmt(v.y) + "," + fmt(v.z) + ")";
    }
}