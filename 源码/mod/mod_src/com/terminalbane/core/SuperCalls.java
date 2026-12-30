package com.terminalbane.core;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261224-2 · 通用父类直调】绕开子类对健康/判死/移除方法的覆写。
 *
 * <p><b>要治的病</b>：第三方实体常把 {@code getHealth/isAlive/isDeadOrDying/setHealth/tickDeath/remove}
 * 整体覆写成常量/空操作（实机：混沌凋零 {@code getHealth()=1024}、{@code remove()} 空、{@code isRemoved()=false}），
 * 仅靠类字节改写/入口闸可能被第三方 agent/CFT 还原；一旦覆写生效，血写 0、{@code tickDeath}、{@code remove}
 * 全部被吞，实体永远站着。
 *
 * <p><b>做法（行为/签名判据，不写任何 mod 类名）</b>：用 {@code MethodHandles.privateLookupIn} +
 * {@code findSpecial} 取得父类原版实现的 {@code invokespecial} 句柄，直接对目标实例调用：
 * <ul>
 *   <li>{@code Entity.remove(RemovalReason)} / {@code Entity.setRemoved(RemovalReason)}：绕过子类空覆写；</li>
 *   <li>{@code LivingEntity.tickDeath()}：调用原版死亡计时收尾（内部若再虚调 remove，仍由上面的直调兜底）；</li>
 *   <li>{@code LivingEntity.getHealth()/setHealth(float)}：只读/写原版 DATA_HEALTH，<b>不触发</b>子类
 *       getter 里的自愈/反作弊逻辑（实机混沌凋零 getHealth → cwDefence 会重建实体表并卡服 6 秒）；</li>
 *   <li>{@code Entity.isRemoved()}：判断“真的 removed”而不是子类谎报的 false。</li>
 * </ul>
 * 只用于**我方已锁定/已进入改血或处决链**的目标；真玩家保护仍由调用方负责。
 * 失败（非法访问/映射变化/Android 限制）时全部返回 false/NaN，调用方继续走既有兜底，绝不外抛。
 */
public final class SuperCalls {

    private static volatile MethodHandle H_REMOVE;
    private static volatile MethodHandle H_SET_REMOVED;
    private static volatile MethodHandle H_IS_REMOVED;
    private static volatile MethodHandle H_TICK_DEATH;
    private static volatile MethodHandle H_GET_HEALTH;
    private static volatile MethodHandle H_SET_HEALTH;
    private static volatile boolean INIT;
    private static volatile boolean READY;

    public static final AtomicLong DIRECT_REMOVES = new AtomicLong();
    public static final AtomicLong DIRECT_TICKDEATHS = new AtomicLong();
    public static final AtomicLong DIRECT_GETS = new AtomicLong();
    public static final AtomicLong DIRECT_SETS = new AtomicLong();
    public static final AtomicLong FAILS = new AtomicLong();

    private SuperCalls() {
    }

    private static void init() {
        if (INIT) {
            return;
        }
        synchronized (SuperCalls.class) {
            if (INIT) {
                return;
            }
            try {
                MethodHandles.Lookup lkE = MethodHandles.privateLookupIn(Entity.class, MethodHandles.lookup());
                H_REMOVE = special(lkE, Entity.class, "m_142687_", "remove",
                        MethodType.methodType(void.class, Entity.RemovalReason.class));
                H_SET_REMOVED = special(lkE, Entity.class, "m_142467_", "setRemoved",
                        MethodType.methodType(void.class, Entity.RemovalReason.class));
                H_IS_REMOVED = special(lkE, Entity.class, "m_213877_", "isRemoved",
                        MethodType.methodType(boolean.class));
                MethodHandles.Lookup lkL = MethodHandles.privateLookupIn(LivingEntity.class, MethodHandles.lookup());
                H_TICK_DEATH = special(lkL, LivingEntity.class, "m_6153_", "tickDeath",
                        MethodType.methodType(void.class));
                H_GET_HEALTH = special(lkL, LivingEntity.class, "m_21223_", "getHealth",
                        MethodType.methodType(float.class));
                H_SET_HEALTH = special(lkL, LivingEntity.class, "m_21153_", "setHealth",
                        MethodType.methodType(void.class, float.class));
                READY = H_REMOVE != null || H_SET_REMOVED != null || H_GET_HEALTH != null;
            } catch (Throwable t) {
                SilentWatch.count("SuperCalls.init", t);
                READY = false;
            } finally {
                INIT = true;
            }
        }
    }

    private static MethodHandle special(MethodHandles.Lookup lk, Class<?> owner, String srg, String moj, MethodType mt) {
        try {
            Method m = declared(owner, srg, moj, mt);
            if (m == null) {
                return null;
            }
            return lk.findSpecial(owner, m.getName(), mt, owner);
        } catch (Throwable t) {
            SilentWatch.count("SuperCalls.special", t);
            return null;
        }
    }

    private static Method declared(Class<?> owner, String srg, String moj, MethodType mt) {
        try {
            Class<?>[] ps = mt.parameterArray();
            Method m = owner.getDeclaredMethod(srg, ps);
            if (!Modifier.isStatic(m.getModifiers())) {
                return m;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?>[] ps = mt.parameterArray();
            Method m = owner.getDeclaredMethod(moj, ps);
            if (!Modifier.isStatic(m.getModifiers())) {
                return m;
            }
        } catch (Throwable ignored) {
        }
        for (Method m : owner.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() == mt.returnType()
                    && java.util.Arrays.equals(m.getParameterTypes(), mt.parameterArray())) {
                if (srg.equals(m.getName()) || moj.equals(m.getName())) {
                    return m;
                }
            }
        }
        return null;
    }

    private static boolean ready() {
        init();
        return READY;
    }

    /** 直调原版 {@code Entity.remove(reason)}（绕过子类空覆写）。 */
    public static boolean directRemove(Entity e, Entity.RemovalReason reason) {
        if (e == null || reason == null || !ready() || H_REMOVE == null) {
            return false;
        }
        try {
            H_REMOVE.invoke(e, reason);
            DIRECT_REMOVES.incrementAndGet();
            return true;
        } catch (Throwable t) {
            FAILS.incrementAndGet();
            SilentWatch.count("SuperCalls.remove", t);
            return false;
        }
    }

    /**
     * 直调原版 {@code Entity.setRemoved(reason)}（绕过子类空覆写/子类 override；**非虚分派、不递归**）。
     *
     * <p>【20261226 · task-4】{@code reason == null} 是合法入参：原版用它清移除态（unsetRemoved），
     * 以前这里拒绝 null 会让 {@code ServerPlayerRemovalSuperMixin} 的放行路径把 null 吃掉；
     * 现在只要求实体非空。句柄是 {@code Lookup.findSpecial(Entity.class, "m_142467_")}，
     * 即使 receiver 是 ServerPlayer 也只进 Entity 自己的实现，不会再次落到 ServerPlayer 的同名软覆写。
     */
    public static boolean directSetRemoved(Entity e, Entity.RemovalReason reason) {
        if (e == null || !ready() || H_SET_REMOVED == null) {
            return false;
        }
        try {
            H_SET_REMOVED.invoke(e, reason);
            return true;
        } catch (Throwable t) {
            FAILS.incrementAndGet();
            SilentWatch.count("SuperCalls.setRemoved", t);
            return false;
        }
    }

    /** remove + setRemoved 双直调；返回是否至少一路成功。 */
    public static boolean forceRemove(Entity e, Entity.RemovalReason reason) {
        boolean a = directRemove(e, reason);
        boolean b = directSetRemoved(e, reason);
        return a || b;
    }

    /** 直调原版 {@code LivingEntity.tickDeath()}。 */
    public static boolean directTickDeath(LivingEntity e) {
        if (e == null || !ready() || H_TICK_DEATH == null) {
            return false;
        }
        try {
            H_TICK_DEATH.invoke(e);
            DIRECT_TICKDEATHS.incrementAndGet();
            return true;
        } catch (Throwable t) {
            FAILS.incrementAndGet();
            SilentWatch.count("SuperCalls.tickDeath", t);
            return false;
        }
    }

    /** 原版真实 removed（不读子类谎报的 isRemoved；不可用返回 false 由调用方回退）。 */
    public static boolean directIsRemoved(Entity e) {
        if (e == null || !ready() || H_IS_REMOVED == null) {
            return false;
        }
        try {
            return ((Boolean) H_IS_REMOVED.invoke(e)).booleanValue();
        } catch (Throwable t) {
            FAILS.incrementAndGet();
            return false;
        }
    }

    /** 直调原版 getHealth（只读 DATA_HEALTH；不触发子类 getHealth 里的自愈/反作弊）。不可用返回 NaN。 */
    public static float directGetHealth(LivingEntity e) {
        if (e == null || !ready() || H_GET_HEALTH == null) {
            return Float.NaN;
        }
        try {
            DIRECT_GETS.incrementAndGet();
            return ((Float) H_GET_HEALTH.invoke(e)).floatValue();
        } catch (Throwable t) {
            FAILS.incrementAndGet();
            SilentWatch.count("SuperCalls.getHealth", t);
            return Float.NaN;
        }
    }

    /** 直调原版 setHealth（写 DATA_HEALTH；绕过子类空 setter）。 */
    public static boolean directSetHealth(LivingEntity e, float value) {
        if (e == null || !ready() || H_SET_HEALTH == null) {
            return false;
        }
        try {
            H_SET_HEALTH.invoke(e, value);
            DIRECT_SETS.incrementAndGet();
            return true;
        } catch (Throwable t) {
            FAILS.incrementAndGet();
            SilentWatch.count("SuperCalls.setHealth", t);
            return false;
        }
    }

    /** 只读/带锁目标的安全读数：优先原版 DATA_HEALTH，避免触发子类 getter 反作弊；不可用回退虚调。 */
    public static float safeHealth(LivingEntity e, boolean preferDirect) {
        if (e == null) {
            return Float.NaN;
        }
        if (preferDirect) {
            float v = directGetHealth(e);
            if (!Float.isNaN(v)) {
                return v;
            }
        }
        return e.getHealth();
    }

    public static String line() {
        return "父类直调=移除" + DIRECT_REMOVES.get() + "/deathTick" + DIRECT_TICKDEATHS.get()
                + "/读" + DIRECT_GETS.get() + "/写" + DIRECT_SETS.get() + "/败" + FAILS.get()
                + (READY ? "" : "（本局不可用）");
    }
}
