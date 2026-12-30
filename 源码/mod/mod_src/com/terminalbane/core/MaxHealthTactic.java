package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1274 · 通用做法生命实现 MAX_HEALTH + Epic Core API 上限解锁】降上限攻击策略。
 *
 * <p>外部生命实现 策略链最后一步：血被钉在上限（写 0 又被顶回满）时，**不写血，改降 maxHealth**——
 * 对手的钉血逻辑守着血量字段，却没守属性上限。Epic Core API 则反其道：默认把属性上限解锁到
 * {@code Double.MAX_VALUE}。本类取攻击向的一半：把目标 MAX_HEALTH 属性 base 压到极低，
 * 让"钉在上限"的对手上限本身归零，血自然无处可钉。
 *
 * <p>对比加强：我方 {@link EntityPressure} 已压 ATTACK_DAMAGE/MOVEMENT_SPEED（每 16 tick），
 * 但**没压 MAX_HEALTH**——本类补这一维，且用 VarHandle/反射直写 base 值绕过 setBaseValue 覆写。
 *
 * <p>安全边界：只服务端、非真玩家；独立 try/catch；开关 {@link BaneConfig#maxHealthTactic}。
 */
public final class MaxHealthTactic {

    public static final AtomicLong LOWERED = new AtomicLong();
    public static final AtomicLong UNLOCKED_SELF = new AtomicLong();

    /** 目标 MAX_HEALTH 属性压到的值。 */
    private static final float TARGET_CAP = 1.0F;

    private MaxHealthTactic() {
    }

    /** 把目标 MAX_HEALTH 属性 base 值压到极低（绕 setBaseValue 覆写，反射直写 currentValue/baseValue）。 */
    public static boolean lowerCap(LivingEntity e) {
        if (!BaneConfig.maxHealthTactic || e == null || e.level() == null || e.level().isClientSide()) {
            return false;
        }
        if (e instanceof net.minecraft.world.entity.player.Player p && BaneCore.isRealPlayer(p)) {
            return false;
        }
        boolean any = false;
        try {
            AttributeInstance attr = e.getAttribute(Attributes.MAX_HEALTH);
            if (attr == null) {
                return false;
            }
            // 1.20.1: AttributeInstance.baseValue 是 double；兼容 dev/srg 名，反射直写绕 setBaseValue 覆写
            for (String n : new String[]{"baseValue", "f_22327_"}) {
                Field f = findField(attr.getClass(), n);
                if (f != null && f.getType() == double.class) {
                    f.setAccessible(true);
                    f.setDouble(attr, TARGET_CAP);
                    any = true;
                    break;
                }
            }
            if (any) {
                LOWERED.incrementAndGet();
            }
        } catch (Throwable t) {
            SilentWatch.count("MaxHealthTactic.lower", t);
        }
        return any;
    }

    /**
     * 我方防御向：把属性上限锁从原版默认放开到更高（通用做法ECA 解锁 Double.MAX_VALUE），
     * 让对手"压我们 MAX_HEALTH 到 0"的招失效。给持剑者/靶子用，按需调用。
     */
    public static void unlockSelfCap(LivingEntity e) {
        if (!BaneConfig.maxHealthTactic || e == null) {
            return;
        }
        try {
            AttributeInstance attr = e.getAttribute(Attributes.MAX_HEALTH);
            if (attr == null) {
                return;
            }
            // 原版 AttributeInstance 的 maxValue 是 final double；用 UnsafeKit 抬高
            Field f = findField(attr.getClass(), "maxValue");
            if (f == null) {
                f = findField(attr.getClass(), "f_22328_");
            }
            if (f != null && f.getType() == double.class) {
                f.setAccessible(true);
                try {
                    f.setDouble(attr, Double.MAX_VALUE / 4.0D);
                    UNLOCKED_SELF.incrementAndGet();
                } catch (Throwable finalField) {
                    // final 字段普通 set 失败 ⇒ 用 UnsafeKit 的对象写接口兜底（自动装箱 Double）
                    if (UnsafeKit.setObjectField(attr, f, Double.valueOf(Double.MAX_VALUE / 4.0D))) {
                        UNLOCKED_SELF.incrementAndGet();
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("MaxHealthTactic.unlock", t);
        }
    }

    private static Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                return k.getDeclaredField(name);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static String line() {
        return "上限策略=降" + LOWERED.get() + "/解锁" + UNLOCKED_SELF.get();
    }
}
