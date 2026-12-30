package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * 位置追踪器 v3（第31轮修25）：**不再过滤"是谁"**，把"写位置/移动"全打出来并标出身份。
 * <p>
 * 为什么要 v3：v2 只记「写入目标 == {@code mc.player}」的调用，结果一条都没记到，
 * 而同一个 mixin 里 {@code move()} 的钩子却正常触发 ⇒ 强烈怀疑
 * **被 tick 的玩家实体与 {@code mc.player} 不是同一个对象**（也正好解释"包围盒 0.00..0.00"）。
 * <p>
 * v3 记录（带总量上限，防刷屏）：
 * <ul>
 *   <li>所有 {@code Player} 的 setPos / setPosRaw / absMoveTo / setBoundingBox 调用，
 *       打印「是不是 mc.player」+ 类名@hash + 坐标 + 包围盒 + 调用栈；</li>
 *   <li>所有 {@code Player} 的 {@code move()} 入参（移动向量）+ 它是谁。</li>
 * </ul>
 */
public final class PosTrace {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger("TerminalBane-PosTrace");
    private static final int MAX_LINES = 200;
    private static final long WRITE_THROTTLE_MS = 300L;
    private static int lines;
    private static long lastPacketLog;
    private static long lastMoveLog;
    private static long lastWriteLog;
    private static int anySetPosLogged;
    private static int boxHeals;
    private static int posFixes;
    /** 【修1110】本地玩家 move() 被调用次数（给「卡死现场」判"是没 tick 还是 move 被吃掉"）。 */
    private static int moves;
    private static double moveStartX;
    private static double moveStartY;
    private static double moveStartZ;
    private static boolean moveStartValid;

    private PosTrace() {
    }

    private static String f(double v) {
        return String.format(java.util.Locale.ROOT, "%.3f", v);
    }

    private static Object mcPlayer() {
        try {
            Minecraft mc = Minecraft.getInstance();
            return mc == null ? null : mc.player;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String id(Object self) {
        try {
            Object p = mcPlayer();
            String who = (p != null && self == p) ? "mc.player ✓" : (p == null ? "mc.player=null" : "≠mc.player ✗");
            return self.getClass().getName() + '@' + Integer.toHexString(System.identityHashCode(self))
                    + " [" + who + ']';
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String stack(int max) {
        StringBuilder sb = new StringBuilder();
        StackTraceElement[] st = com.terminalbane.core.BaneModRegistry.snapshotStack();
        int shown = 0;
        for (StackTraceElement e : st) {
            String c = e.getClassName();
            if (c.startsWith("com.terminalbane.client.PosTrace") || c.startsWith("java.lang.Thread")) {
                continue;
            }
            sb.append("\n    ← ").append(c).append('.').append(e.getMethodName()).append(':').append(e.getLineNumber());
            if (++shown >= max) {
                break;
            }
        }
        return sb.toString();
    }

    /** 服务端位置包到达 / 处理完。 */
    public static void markPacket(String tag) {
        try {
            if (!BaneConfig.posTrace || lines > MAX_LINES) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastPacketLog < 1000L) {
                return;
            }
            lastPacketLog = now;
            LocalPlayer p = Minecraft.getInstance().player;
            if (p == null) {
                return;
            }
            lines++;
            LOG.info("[位置追踪] {} → 客户端 y={} 落地={} 下坠={} 包围盒Y={}..{} Δ={}",
                    tag, f(p.getY()), p.onGround(), f(p.fallDistance),
                    f(p.getBoundingBox().minY), f(p.getBoundingBox().maxY), p.getDeltaMovement());
        } catch (Throwable ignored) {
        }
    }

    /** 任何写位置入口（what=方法名）。v3：**只要目标是 Player 就记**，并标出身份。 */
    public static void onWrite(String what, Object self, double newY) {
        try {
            if (!BaneConfig.posTrace || lines > MAX_LINES) {
                return;
            }
            if (!(self instanceof net.minecraft.world.entity.player.Player)) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastWriteLog < WRITE_THROTTLE_MS) {
                return;
            }
            lastWriteLog = now;
            lines++;
            double oldY = ((net.minecraft.world.entity.Entity) self).getY();
            LOG.info("[位置追踪] 写位置·{} {}：y {} → {}（Δ={}）{}",
                    what, id(self), f(oldY), f(newY), f(newY - oldY), stack(5));
        } catch (Throwable ignored) {
        }
    }

    /** setBoundingBox：只要目标是 Player 就记。 */
    public static void onSetBox(Object self, Object box) {
        try {
            if (!BaneConfig.posTrace || lines > MAX_LINES) {
                return;
            }
            if (!(self instanceof net.minecraft.world.entity.player.Player)) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastWriteLog < WRITE_THROTTLE_MS) {
                return;
            }
            lastWriteLog = now;
            lines++;
            LOG.info("[位置追踪] 写包围盒·setBoundingBox {}：{} {}", id(self), box, stack(5));
        } catch (Throwable ignored) {
        }
    }

    /** move() 入参（移动向量 + MoverType）+ 身份。 */
    public static void onMoveHead(Object self, Object movement, Object moverType) {
        try {
            if (!BaneConfig.posTrace || lines > MAX_LINES) {
                return;
            }
            if (!(self instanceof net.minecraft.world.entity.player.Player)) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastMoveLog < 1000L) {
                return;
            }
            lastMoveLog = now;
            lines++;
            net.minecraft.world.entity.Entity e = (net.minecraft.world.entity.Entity) self;
            LOG.info("[位置追踪] move 入参 {}：类型={} 移动向量={} 位置=({},{},{}) 包围盒Y={}..{} 落地={}",
                    id(self), moverType, movement, f(e.getX()), f(e.getY()), f(e.getZ()),
                    f(e.getBoundingBox().minY), f(e.getBoundingBox().maxY), e.onGround());
        } catch (Throwable ignored) {
        }
    }

    /** 【修1110】本地玩家 move() 被调用次数（只计数，不受 posTrace 开关影响）。 */
    public static int moveCount() {
        return moves;
    }

    /** move() 入口：记下起始坐标（只对本地玩家）。 */
    public static void beginMove(Object self) {
        try {
            if (!isLocalPlayerObj(self)) {
                return;
            }
            moves++;
            moveStartX = ((net.minecraft.world.entity.Entity) self).getX();
            moveStartY = ((net.minecraft.world.entity.Entity) self).getY();
            moveStartZ = ((net.minecraft.world.entity.Entity) self).getZ();
            moveStartValid = true;
        } catch (Throwable ignored) {
        }
    }

    /**
     * move() 出口（第31轮修28）：本地玩家"该动却没动"时，**就地**把缺失的位移补上。
     * <p>
     * 为什么在 move() 内部补（而不是客户端 tick 末尾）：tick 末尾补会跟渲染插值（xo→x）打架，
     * 表现为「一顿一顿/抖动」；在 move() 内部补，插值、onGround、fallDistance 的时序跟原版一致。
     * 位移用**逐轴退化**（整向量 → 只走水平 → 单轴），等价于原版碰撞裁剪。
     */
    public static void endMove(Object self, Object movement) {
        try {
            if (!BaneConfig.fixPlayerPos || !moveStartValid || !isLocalPlayerObj(self)) {
                return;
            }
            net.minecraft.world.entity.Entity e = (net.minecraft.world.entity.Entity) self;
            double moved = Math.abs(e.getX() - moveStartX) + Math.abs(e.getY() - moveStartY)
                    + Math.abs(e.getZ() - moveStartZ);
            if (moved > 1.0E-5D) {
                return; // 原版自己动了 → 不需要补
            }
            if (!(movement instanceof net.minecraft.world.phys.Vec3)) {
                return;
            }
            net.minecraft.world.phys.Vec3 d = (net.minecraft.world.phys.Vec3) movement;
            if (d.lengthSqr() < 1.0E-8D) {
                return;
            }
            double x = e.getX();
            double y = e.getY();
            double z = e.getZ();
            double nx = x + d.x;
            double ny = y + d.y;
            double nz = z + d.z;
            double ax = x;
            double ay = y;
            double az = z;
            boolean applied = false;
            if (canFit(e, nx, ny, nz)) {
                ax = nx;
                ay = ny;
                az = nz;
                applied = true;
            } else if (canFit(e, nx, y, nz)) {   // 贴地走路：只走水平
                ax = nx;
                az = nz;
                applied = true;
            } else if (canFit(e, nx, y, z)) {
                ax = nx;
                applied = true;
            } else if (canFit(e, x, y, nz)) {
                az = nz;
                applied = true;
            }
            if (!applied) {
                return;
            }
            ((net.minecraft.client.player.LocalPlayer) e).setPosRaw(ax, ay, az); // final ⇒ 不会被改坏的 setPos 影响
            ((net.minecraft.client.player.LocalPlayer) e).setBoundingBox(
                    new net.minecraft.world.phys.AABB(ax - 0.3D, ay, az - 0.3D, ax + 0.3D, ay + 1.8D, az + 0.3D));
            // 【第32轮修167】降噪：首屏日志 10 → 5 条
            if (posFixes++ < 5) {
                LOG.warn("[位置追踪] move 内补位移：({},{},{}) → ({},{},{}) 向量={}",
                        f(x), f(y), f(z), f(ax), f(ay), f(az), d);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isLocalPlayerObj(Object self) {
        try {
            Minecraft mc = Minecraft.getInstance();
            return mc != null && mc.player != null && self == mc.player;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 目标位置放得下实体的包围盒吗。 */
    private static boolean canFit(net.minecraft.world.entity.Entity e, double x, double y, double z) {
        try {
            net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(
                    x - 0.3D, y, z - 0.3D, x + 0.3D, y + 1.8D, z + 0.3D);
            return e.level().noCollision(e, box);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 第31轮修25/26：**客户端玩家自愈**（客户端每 tick 调一次）。
     * <p>
     * 实测：客户端玩家的 {@code getBoundingBox()} 一直是零尺寸、位置永不变化，
     * 但 {@code move()} 的入参向量是非零的，而且 **`Entity.setPos` 的钩子从不为客户端触发**
     * （服务端同一条路径却会触发；vanilla 的 {@code LocalPlayer} 并不重写 {@code setPos}）
     * ⇒ 运行时的 LocalPlayer 被某个 javaagent 改过，`setPos` 被"换成"了不干活的实现。
     * <p>
     * 这里用**两个 final 方法**绕过去：{@code setPosRaw(DDD)} 与 {@code setBoundingBox(AABB)}
     * （final ⇒ 子类无法重写，实测在客户端可用）：
     * <ul>
     *   <li>① 包围盒零尺寸 → 重建；</li>
     *   <li>② 「本 tick 该动却没动」（位移≈0 但速度明显）→ 我们按速度自己推进（先做无碰撞检查）。</li>
     * </ul>
     */
    public static void healBoundingBox() {
        try {
            if (!BaneConfig.fixPlayerBox) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            LocalPlayer p = mc.player;
            // ① 零尺寸包围盒 → 用 final 方法重建
            if (p.getBoundingBox().getSize() < 0.01D) {
                rawSet(p, p.getX(), p.getY(), p.getZ());
                if (boxHeals++ < 5) {
                    LOG.warn("[位置追踪] 包围盒零尺寸 → 已用 rawSet 重建：新包围盒Y={}..{} 尺寸={}",
                            f(p.getBoundingBox().minY), f(p.getBoundingBox().maxY),
                            f(p.getBoundingBox().getSize()));
                }
            }
            // ② 位置补写已挪进 Entity.move 内部（修28，避免与渲染插值打架）
        } catch (Throwable ignored) {
        }
    }

    /** 用 final 方法直接写位置 + 重建包围盒（不受被子类重写的 setPos 影响）。 */
    private static void rawSet(LocalPlayer p, double x, double y, double z) {
        try {
            p.setPosRaw(x, y, z);                       // final ⇒ 无法被子类重写
            p.setBoundingBox(new net.minecraft.world.phys.AABB(
                    x - 0.3D, y, z - 0.3D, x + 0.3D, y + 1.8D, z + 0.3D)); // final
            p.setOldPosAndRot();                        // 防止插值/渲染抖动
        } catch (Throwable ignored) {
        }
    }
}