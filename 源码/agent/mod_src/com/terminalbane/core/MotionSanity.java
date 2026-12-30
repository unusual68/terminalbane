package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修735】**运动量守卫**：挡住“把速度写到百万级 ⇒ 实体移动时碰撞/区块遍历爆炸 ⇒ 服务端 tick 停 100+ 秒”。
 *
 * <h2>为什么（2026-11-17 12:49 局实证）</h2>
 * 本局 12:49:18 起，`EntityKillerHelp` 的传送写入被 `[修734 傀儡锚定]` 连续拦下 22 次
 * （`setPos → (-1000004.5,-1000059.0,-999990.5)`）。同一时刻起服务端 tick 停摆 32→122 秒；
 * 3 份线程快照都停在：
 * `AnnihilationBeast.tick → Mob.tick → LivingEntity.travel → Entity.move → getBlockCollisions → BlockCollisions`。
 * 即：位置写入被拦之后，对手改用**速度**让实体自己“飞”过去；原版 {@code travel()} 会按这个速度
 * 逐轴做碰撞采样，位移越大遍历的区块越多，最终把服务端拖死。
 *
 * <p>判据：速度分量非有限，或长度平方 > {@link #MAX_SPEED}^2 ⇒ 判坏。
 * 我方实体正常移动速度远小于这个上限（玩家冲刺 ~0.3 格/tick），撞飞/击退也够不到 16。
 * 只对我们自己的实体生效（{@link #isProtected}），不碰对手实体。
 */
public final class MotionSanity {

    /** 单 tick 允许的最大速度（方块/tick；16 已是原版疾跑的上百倍）。 */
    public static final double MAX_SPEED = GuardLimits.MAX_SPEED;

    /** 被拦下的异常速度写入次数。 */
    public static final AtomicLong BLOCKED = new AtomicLong();
    /** 由服务端看护清零的次数。 */
    public static final AtomicLong CLEARED = new AtomicLong();

    private MotionSanity() {
    }

    /** 这个速度能不能用（纯逻辑在 {@link GuardLimits#speedBad}）。 */
    public static boolean bad(double x, double y, double z) {
        return GuardLimits.speedBad(x, y, z);
    }

    /** 是不是需要保护的我方实体（按类名前缀 + 来源判定；不 new、不缓存引用）。 */
    public static boolean isProtected(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            String n = e.getClass().getName();
            if (!(n.startsWith("com.terminalbane.entity.AnnihilationBeast")
                    || n.startsWith("com.terminalbane.entity.SwordWarden")
                    || n.startsWith("com.terminalbane.core.OwnedFakePlayer"))) {
                return false;
            }
            return ClassOrigin.isSelfClass(e.getClass());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 服务端看护：速度已被写坏就清零（在 {@link Reentry} 里做，避免被我们自己的写入闸误拦）。
     *
     * @return true = 这次真的清了
     */
    public static boolean clamp(Entity e) {
        try {
            if (!isProtected(e)) {
                return false;
            }
            Vec3 d = e.getDeltaMovement();
            if (d == null || bad(d.x, d.y, d.z)) {
                Reentry.enter();
                try {
                    e.setDeltaMovement(Vec3.ZERO);
                } finally {
                    Reentry.exit();
                }
                CLEARED.incrementAndGet();
                GuardEvents.reportThrottled("motion:" + e.getId(),
                        "[修735 运动守] 我方实体速度被写坏（" + (d == null ? "null" : (d.x + "," + d.y + "," + d.z))
                                + "）⇒ 已清零（否则 travel() 的碰撞遍历会把服务端 tick 拖死）｜累计 "
                                + CLEARED.get() + " 次");
                return true;
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("MotionSanity.clamp", t);
            return false;
        }
    }

    /** 混入入口调用：这次 setDeltaMovement 要不要拦。 */
    public static boolean blocked(Object entity, double x, double y, double z) {
        try {
            if (!(entity instanceof Entity e) || !isProtected(e) || Reentry.inside()) {
                return false;
            }
            if (!bad(x, y, z)) {
                return false;
            }
            long n = BLOCKED.incrementAndGet();
            GuardEvents.reportThrottled("motionGate:" + e.getId(),
                    "[修735 运动守] 拦下第三方把我方实体速度写成 (" + x + "," + y + "," + z
                            + ") ⇒ 不清零就会在 travel() 里遍历百万格碰撞｜累计 " + n + " 次");
            return true;
        } catch (Throwable t) {
            SilentWatch.note("MotionSanity.blocked", t);
            return false;
        }
    }

    /** 自证行。 */
    public static String line() {
        return "运动守=拦" + BLOCKED.get() + "/清" + CLEARED.get();
    }
}
