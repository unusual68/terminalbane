package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修925】**降级换类攻击**：把目标实例的 klass 指针逐级换成它的**父类**，
 * 让它自己覆写的 `hurt/getHealth/die/remove/isDeadOrDying` 全部"不存在"，
 * 从而落回原版实现 —— 再由处决链正常打死。
 *
 * <p>为什么这是攻击而不是防御：ds/某状态模组 那类目标的所有抗性都写在**自己的方法体**里；
 * 换类之后它一个都不跑，剩下的原版行为我们完全打得动。
 *
 * <p>安全阀（缺一不可）：
 * <ol>
 *   <li>必须同继承链（父类字段是子类前缀）——绝不换成无关类，防字段错位崩服；</li>
 *   <li>只降到 `net.minecraft.*` 为止（到原版基类就停，别降到 `Object`）；</li>
 *   <li>每次降级后做一次"健康检查"（读血 + isRemoved 不抛异常），失败立刻换回原类；</li>
 *   <li>Player 类目标默认不碰（除非 `attackRealPlayers` 且非裸靶）。</li>
 * </ol>
 * 全程可逆：{@link #restore(Entity, Class)} 把 klass 换回去。
 */
public final class ClassDowngrade {

    private static final java.util.concurrent.atomic.AtomicLong DOWNGRADED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong ROLLED_BACK =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    /**
     * 【修1092】上一次降级的结局。以前只有 boolean，调用方分不清
     * 「JVM 写不了 klass」和「父类是抽象类、这条路根本不存在」——
     * 前者只能放弃，后者应该立刻转孪生替换/终态回放，而不是静默 break。
     */
    public enum Outcome {
        /** 还没试过。 */
        NONE,
        /** 降级成功。 */
        SUCCESS,
        /** 最近的父类是抽象类（Unsafe.allocateInstance 抛）⇒ 这条路不通。 */
        ABSTRACT_TARGET,
        /** 没有父类可降（已经到 Object）。 */
        NO_PARENT,
        /** 写 klass 指针失败（JVM 不支持/压缩指针异常）。 */
        SWAP_FAILED
    }

    private static volatile Outcome lastOutcome = Outcome.NONE;

    /** 上一次降级的结局（供 ResistProfile 分流）。 */
    public static Outcome lastOutcome() {
        return lastOutcome;
    }

    private ClassDowngrade() {
    }

    /** 能不能对它做降级（只读判据）。 */
    public static boolean eligible(Entity target) {
        try {
            if (target == null || target.isRemoved() || !BaneConfig.classDowngrade) {
                return false;
            }
            // 【修939】★永远不换 Player 的 klass★
            //   血案推演：attackRealPlayers=true 时原判据会放行 ⇒ 把 `ServerPlayer` 降级成 `Player`，
            //   而 connection/advancement 等字段只存在于 ServerPlayer —— 玩家当场"掉线但还在世界里"。
            //   打玩家用伤害/写血/移除闸那套，绝不用换类。
            if (target instanceof Player && !EntityRole.isBare(target)) {
                return false;
            }
            if (EntityRole.isOurs(target)) {
                return false;
            }
            Class<?> c = target.getClass();
            // 【修1093·审查】我方孪生类永不降级。TwinMonster/TwinLivingEntity 的父类就是
            //   原版 Monster/LivingEntity，而 EntityRole.isOurs 对它们返回 false
            //   （ClassOrigin.isSelfClass ⇒ THIRD_PARTY）—— 旧判据拦不住，下一轮 ResistProfile
            //   会把刚换上去的孪生类降回原版 ⇒ isDeadOrDying 恢复读活值 ⇒ 目标当场复活。
            if (c.getName().startsWith("com.terminalbane.")) {
                return false;
            }
            // 已经是原版类 ⇒ 没必要（也没有"更低"的可用层）
            return !c.getName().startsWith("net.minecraft.") && c.getSuperclass() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 逐级降级到最近的 `net.minecraft.*` 父类（最多 {@code maxLevels} 级）。
     *
     * @return 成功降级返回 true（此时目标已是原版类的实例，可直接走原版 hurt/die）
     */
    public static boolean tryDowngrade(Entity target, int maxLevels) {
        try {
            if (!eligible(target)) {
                return false;
            }
            Class<?> original = target.getClass();
            Class<?> cur = original;
            int level = 0;
            lastOutcome = Outcome.NONE;
            while (level < Math.max(1, maxLevels)) {
                Class<?> parent = cur.getSuperclass();
                if (parent == null || parent == Object.class) {
                    lastOutcome = Outcome.NO_PARENT;
                    break;
                }
                // 只降到原版基类为止：一旦 parent 是原版类，就把它作为最后一跳
                boolean parentIsVanilla = parent.getName().startsWith("net.minecraft.");
                if (!KlassPtr.swap(target, parent)) {
                    // 【修1092】区分「抽象父类」与「写指针失败」：
                    //   抽象类根本 allocateInstance 不出来，这条路不存在，调用方应改走孪生/终态回放。
                    lastOutcome = java.lang.reflect.Modifier.isAbstract(parent.getModifiers())
                            ? Outcome.ABSTRACT_TARGET : Outcome.SWAP_FAILED;
                    break;   // klass 写不进去（JVM 不支持/压缩指针关闭）⇒ 放弃
                }
                if (target.getClass() != parent) {
                    // 【修1093·审查】写了但没生效：必须落结局，否则调用方读到的是上一轮的
                    //   SUCCESS/NONE，分流会走错（该转终态回放的目标被静默放过）。
                    lastOutcome = Outcome.SWAP_FAILED;
                    restore(target, cur);
                    break;
                }
                level++;
                cur = parent;
                if (!healthy(target)) {
                    // 健康检查失败 ⇒ 换回原类并报错（防字段错位崩服）
                    restore(target, original);
                    ROLLED_BACK.incrementAndGet();
                    GuardEvents.reportThrottled("downgradeFail:" + target.getUUID(),
                            "[修925 降级换类] 降级后健康检查失败 ⇒ 已换回原类｜"
                                    + original.getSimpleName());
                    return false;
                }
                if (parentIsVanilla) {
                    break;   // 到原版基类就停
                }
            }
            if (level <= 0) {
                return false;
            }
            lastOutcome = Outcome.SUCCESS;
            // 【修936】登记回滚保险：5 秒内没被移除就换回原类
            try {
                com.terminalbane.core.SwapRollback.register(target, original, "downgrade");
            } catch (Throwable ignored) {
                /* 允许 */
            }
            DOWNGRADED.incrementAndGet();
            last = original.getSimpleName() + "→" + cur.getSimpleName() + "(" + level + "级)";
            GuardEvents.reportThrottled("downgrade:" + target.getUUID(),
                    "[修925 降级换类] " + last + "｜hp=" + health(target)
                            + "｜目标=" + target.getName().getString()
                            + " ⇒ 其自定义 hurt/die 已不存在，走原版实现");
            try {
                ActionLedger.cause("修925 降级换类", cur.getSimpleName(), target.getName().getString());
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("ClassDowngrade.tryDowngrade", t);
            return false;
        }
    }

    /** 把 klass 换回指定类（回滚用）。 */
    public static boolean restore(Entity target, Class<?> cls) {
        try {
            if (target == null || cls == null) {
                return false;
            }
            return KlassPtr.swapRestore(target, cls);
        } catch (Throwable t) {
            SilentWatch.note("ClassDowngrade.restore", t);
            return false;
        }
    }

    /** 降级后的"健康检查"：读血/读移除态不抛异常就算正常。 */
    private static boolean healthy(Entity target) {
        try {
            if (target instanceof LivingEntity le) {
                float h = le.getHealth();
                if (!Float.isFinite(h)) {
                    return false;
                }
            }
            target.isRemoved();
            target.getUUID();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static float health(Entity target) {
        try {
            return target instanceof LivingEntity le ? le.getHealth() : -1.0F;
        } catch (Throwable t) {
            return -1.0F;
        }
    }

    public static String line() {
        return "降级换类=成功" + DOWNGRADED.get() + "/回滚" + ROLLED_BACK.get() + "（末次 " + last + "）";
    }
}
