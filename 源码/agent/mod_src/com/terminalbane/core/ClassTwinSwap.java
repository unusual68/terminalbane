package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;

/**
 * 【修926】**孪生类替换攻击**：把目标 klass 换成"我们的孪生类"（{@code entity/twin/*}）。
 *
 * <p>与 {@link ClassDowngrade}（换成父类）的区别：
 * <ul>
 *   <li>降级换类 ⇒ 落回**原版**实现，靠原版 hurt/die 打死；</li>
 *   <li>孪生替换 ⇒ 落回**我们写的**实现：{@code die()} 直接 `setRemoved(KILLED)`、
 *       {@code isDeadOrDying()} 恒 true ⇒ 一击必死，**不给它任何复活/免死逻辑的机会**。</li>
 * </ul>
 *
 * <p>布局安全：孪生类**不声明任何实例字段**，字段布局是目标基类的严格子集。
 * 安全阀：只对非 Player、非我方目标；换完做健康检查；失败立刻换回原类。
 */
public final class ClassTwinSwap {

    private static final java.util.concurrent.atomic.AtomicLong SWAPPED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong FAILED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private ClassTwinSwap() {
    }

    /** 挑一个布局兼容的孪生类（没有就返回 null）。 */
    public static Class<?> twinFor(Entity target) {
        try {
            if (target instanceof Monster) {
                return com.terminalbane.entity.twin.TwinMonster.class;
            }
            if (target instanceof PathfinderMob) {
                return com.terminalbane.entity.twin.TwinPathfinderMob.class;
            }
            if (target instanceof Mob) {
                return com.terminalbane.entity.twin.TwinMob.class;
            }
            // 【修1092】非 Mob 的活体（直接 extends LivingEntity 的 boss）也有孪生类了。
            //   必须放在最后：Monster/PathfinderMob/Mob 都是 LivingEntity 的子类。
            if (target instanceof LivingEntity) {
                return com.terminalbane.entity.twin.TwinLivingEntity.class;
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return null;
    }

    public static boolean eligible(Entity target) {
        try {
            if (target == null || target.isRemoved() || !BaneConfig.classTwinSwap) {
                return false;
            }
            // 【修939】同上：Player 永不换类（改用伤害/写血/移除闸）
            if (target instanceof Player && !EntityRole.isBare(target)) {
                return false;
            }
            if (EntityRole.isOurs(target)) {
                return false;
            }
            // 【修1283】隐藏类（动态生成实体等）不做孪生换类：见 KlassPtr.swap0 注释（实机 GC 崩）。
            try {
                if (KlassPtr.isHiddenType(target.getClass())) {
                    GuardEvents.reportThrottled("twinHidden:" + target.getUUID(),
                            "[修1283 孪生替换] 跳过隐藏类（防 GC 崩溃）｜class=" + target.getClass().getName());
                    return false;
                }
            } catch (Throwable ignored) {
                /* 允许：判定失败交给 KlassPtr 的硬拒绝 */
            }
            // 【修1283】已被摘除/不在世界容器里 ⇒ 换类没有意义且会制造孤立对象
            //   （实机 02:40:24 先 修1140 除链 摘表，随后仍换类，8 秒后 GC 崩）。
            try {
                if (!BaneCore.stillInLevel(target)) {
                    GuardEvents.reportThrottled("twinGone:" + target.getUUID(),
                            "[修1283 孪生替换] 跳过：目标已不在世界容器｜class=" + target.getClass().getName());
                    return false;
                }
            } catch (Throwable ignored) {
                /* 允许：判定异常按可换处理（stillInLevel 自身异常返回 true） */
            }
            // 【修926b】★禁换类家族必须一起挡★（2026-11-28 实机：篡改型生物被换成 TwinPathfinderMob 后
            //   CombatPolicy 把它判成"我方类"⇒ 之后每一刀都 DENY ⇒ 变成打不死也摘不掉的壳。
            //   修426 只挡住了 AllReturn 那条路，孪生替换这条没挡。
            try {
                if (com.terminalbane.core.AllReturn.forbidden(target.getClass())) {
                    GuardEvents.reportThrottled("twinForbid:" + target.getUUID(),
                            "[修926b 孪生替换] 拒绝：目标类属禁换类家族（换完会被当自家类永久拒打）｜class="
                                    + target.getClass().getName());
                    return false;
                }
            } catch (Throwable ignored) {
                /* 允许：判定失败按可换处理（后面还有健康检查与回滚） */
            }
            return twinFor(target) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 换成孪生类；成功返回 true（此时目标已"必死"）。 */
    public static boolean trySwap(Entity target) {
        try {
            if (!eligible(target)) {
                return false;
            }
            Class<?> original = target.getClass();
            Class<?> twin = twinFor(target);
            if (twin == null || twin == original) {
                return false;
            }
            if (!KlassPtr.swap(target, twin) || target.getClass() != twin) {
                FAILED.incrementAndGet();
                return false;
            }
            // 健康检查：读血/读状态不抛
            try {
                if (target instanceof LivingEntity le) {
                    float h = le.getHealth();
                    if (!Float.isFinite(h)) {
                        throw new IllegalStateException("health NaN");
                    }
                }
                target.isRemoved();
            } catch (Throwable t) {
                KlassPtr.swapRestore(target, original);
                FAILED.incrementAndGet();
                GuardEvents.reportThrottled("twinBad:" + target.getUUID(),
                        "[修926 孪生替换] 换后健康检查失败 ⇒ 已换回原类｜" + original.getSimpleName());
                return false;
            }
            // 【修936】登记回滚保险：5 秒内没被移除就换回原类
            try {
                com.terminalbane.core.SwapRollback.register(target, original, "twin");
            } catch (Throwable ignored) {
                /* 允许 */
            }
            SWAPPED.incrementAndGet();
            last = original.getSimpleName() + "→" + twin.getSimpleName();
            GuardEvents.reportThrottled("twin:" + target.getUUID(),
                    "[修926 孪生替换] " + last + "｜目标=" + target.getName().getString()
                            + " ⇒ 其 die/isDeadOrDying 已由我方实现接管（必死）");
            try {
                ActionLedger.cause("修926 孪生替换", twin.getSimpleName(), target.getName().getString());
            } catch (Throwable ignored) {
                /* 允许 */
            }
            // 【修938】★换完就摘★：孪生类的 die 只有在"有人调用它"时才生效；
            //   实机（23:23 局）换完没调 die（kill() 被 isInvulnerableTo 挡了）⇒ 怪带着错误的类继续活着。
            try {
                target.setRemoved(net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                if (target.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                    StoragePurger.purge(sl, target);
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("ClassTwinSwap.trySwap", t);
            return false;
        }
    }

    /**
     * 【修926b】是不是"孪生替换留下的壳"：类名在 {@code com.terminalbane.entity.twin.*}。
     * <p>壳不是自家实体，是**被打坏的目标**：必须允许继续攻击/摘除，否则就永久卡在"我方类 ⇒ DENY"。
     */
    public static boolean isHusk(Entity e) {
        try {
            String n = e == null ? "" : e.getClass().getName();
            return n.startsWith("com.terminalbane.entity.twin.");
        } catch (Throwable t) {
            return false;
        }
    }

    public static String line() {
        return "孪生替换=成功" + SWAPPED.get() + "/失败" + FAILED.get() + "（末次 " + last + "）";
    }
}
