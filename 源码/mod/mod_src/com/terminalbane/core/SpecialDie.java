package com.terminalbane.core;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修737 · 通用做法：ForceKill】用 {@code findSpecial} 直调父类 {@code die()}。
 *
 * <p><b>为什么值得学</b>：{@code findSpecial} 生成的句柄是 **invokespecial** 语义 ——
 * 它调用的是 {@code LivingEntity.die} 本身，**绕过子类对 die 的覆写**。对"把 die 覆写成空实现"
 * 这类目标，普通 {@code target.die(src)} 会落到覆写里什么都不做；本类不会。
 *
 * <p><b>定位</b>：只做**兜底**，不做主路径。TB 的主路径是封印（覆写被改成就等于不存在），
 * 但在安全模式 / 对练靶 / 封不掉的类上，这一手仍能生效。失败（找不到方法/非法访问）就返回 false，
 * 由调用方继续走别的收尾手段。
 */
public final class SpecialDie {

    private static volatile MethodHandle DIE;
    private static volatile boolean failed;
    public static final AtomicLong CALLS = new AtomicLong();
    public static final AtomicLong OK = new AtomicLong();

    private SpecialDie() {
    }

    public static boolean tryDie(LivingEntity target, DamageSource source) {
        if (!BaneConfig.specialDie || target == null) {
            return false;
        }
        if (BaneCore.isRealPlayer(target) || CallbackGuard.isProtected(target)) {
            return false;
        }
        try {
            MethodHandle h = handle();
            if (h == null) {
                return false;
            }
            CALLS.incrementAndGet();
            h.invoke(target, source);
            OK.incrementAndGet();
            return true;
        } catch (Throwable t) {
            SilentWatch.count("SpecialDie#tryDie", t);
            return false;
        }
    }

    private static MethodHandle handle() {
        MethodHandle h = DIE;
        if (h != null || failed) {
            return h;
        }
        synchronized (SpecialDie.class) {
            if (DIE != null || failed) {
                return DIE;
            }
            try {
                Method die = findDieMethod();
                if (die == null) {
                    failed = true;
                    return null;
                }
                MethodHandles.Lookup lk = MethodHandles.privateLookupIn(LivingEntity.class, MethodHandles.lookup());
                MethodType mt = MethodType.methodType(void.class, DamageSource.class);
                DIE = lk.findSpecial(LivingEntity.class, die.getName(), mt, LivingEntity.class);
                return DIE;
            } catch (Throwable t) {
                SilentWatch.count("SpecialDie#handle", t);
                failed = true;
                return null;
            }
        }
    }

    /** 按**形状**找 die：void + 单个 DamageSource 参数（不写死 SRG/mojmap 名）。 */
    private static Method findDieMethod() {
        for (Method m : LivingEntity.class.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length != 1 || p[0] != DamageSource.class) {
                continue;
            }
            String n = m.getName();
            if ("m_6667_".equals(n) || "die".equals(n)) {
                return m;
            }
        }
        for (Method m : LivingEntity.class.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() == void.class) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 1 && p[0] == DamageSource.class) {
                    return m;
                }
            }
        }
        return null;
    }

    public static String summary() {
        return "findSpecial 直调 die：尝试 " + CALLS.get() + " / 成功 " + OK.get()
                + (failed ? "（本局不可用）" : "") + (BaneConfig.specialDie ? "" : "（已关）");
    }
}
