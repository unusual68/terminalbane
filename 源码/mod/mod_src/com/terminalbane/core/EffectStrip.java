package com.terminalbane.core;

import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1091】**效果层剥离**：把对手的「抗性/吸收/再生」三件套按 tick 剥掉。
 *
 * <h2>为什么字段回溯管不到</h2>
 * 药水效果存在 {@code LivingEntity.activeEffects: Map<MobEffect, MobEffectInstance>} 里。
 * 它既不是血量、也不是 {@code SynchedEntityData} 的某一项，字段回溯七类全都扫不到。
 * 对手只要常驻 {@code resistance 4 + absorption 20 心 + regeneration}，
 * 我们的伤害链就算把数值写进去，也会先被抗性砍 80%、再被吸收吃掉。
 *
 * <h2>做法</h2>
 * 正常路径 {@code removeEffect(effect)}（会走原版同步包，客户端图标一起消失）；
 * 如果对手把 {@code removeEffect} 覆写成空操作，就直接拿 {@code activeEffects}
 * 的 map 按 entry 删除（只删 BENEFICIAL，保留它身上的负面效果——那些对我们有利）。
 *
 * <p>频率由 {@link EntityPressure} 的 16 tick 循环驱动；另外 {@link SettlementTakeover}
 * 在「对手打我方」的瞬间会立即剥一次——保证它还手的那一下不带抗性。
 */
public final class EffectStrip {

    private static final AtomicLong REMOVED = new AtomicLong();
    private static final AtomicLong HARD = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();

    private EffectStrip() {
    }

    /** 剥离目标身上的全部 BENEFICIAL 效果；返回移除数量。 */
    public static int strip(LivingEntity le) {
        if (!BaneConfig.effectStrip || le == null) {
            return 0;
        }
        int n = 0;
        try {
            Collection<MobEffectInstance> live = le.getActiveEffects();
            if (live == null || live.isEmpty()) {
                return 0;
            }
            for (MobEffectInstance inst : new ArrayList<MobEffectInstance>(live)) {
                if (inst == null) {
                    continue;
                }
                MobEffect eff = inst.getEffect();
                if (eff == null || eff.getCategory() != MobEffectCategory.BENEFICIAL) {
                    continue;
                }
                try {
                    // 【修1093·审查】按返回值计数：此前无条件 n++，
                    //   removeEffect 被覆写成"返回 false 但什么都不做"时计数虚高，
                    //   后面的硬清又加一遍 ⇒ 摘要里的"效果剥离"数字没有参考价值。
                    if (le.removeEffect(eff)) {
                        n++;
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个失败，交给下面的硬清 */
                }
            }
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.count("EffectStrip.strip", t);
        }
        // removeEffect 被覆写 / 集合是只读快照时，走 map 硬删。
        try {
            if (!le.getActiveEffects().isEmpty() && hasBeneficial(le.getActiveEffects())) {
                int hard = hardClear(le);
                if (hard > 0) {
                    HARD.incrementAndGet();
                    n += hard;
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        if (n > 0) {
            REMOVED.addAndGet(n);
        }
        return n;
    }

    private static boolean hasBeneficial(Collection<MobEffectInstance> live) {
        for (MobEffectInstance inst : live) {
            if (inst != null && inst.getEffect() != null
                    && inst.getEffect().getCategory() == MobEffectCategory.BENEFICIAL) {
                return true;
            }
        }
        return false;
    }

    /** 直接操作 activeEffects map：绕过被覆写的 removeEffect。 */
    private static int hardClear(LivingEntity le) {
        Map<?, ?> m = effectMap(le);
        if (m == null) {
            return 0;
        }
        int n = 0;
        try {
            Iterator<?> it = m.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<?, ?> en = (Map.Entry<?, ?>) it.next();
                Object k = en == null ? null : en.getKey();
                if (k instanceof MobEffect eff && eff.getCategory() == MobEffectCategory.BENEFICIAL) {
                    it.remove();
                    n++;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：并发修改就下一轮 */
        }
        return n;
    }

    /** 找 activeEffects 字段（开发期 mojmap 名 / 运行期 SRG 名都试一遍）。 */
    private static Map<?, ?> effectMap(LivingEntity le) {
        Class<?> c = le.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (!Map.class.isAssignableFrom(f.getType())) {
                    continue;
                }
                String name = f.getName();
                if (!"activeEffects".equals(name) && !"f_20823_".equals(name)) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(le);
                    if (v instanceof Map<?, ?> m) {
                        return m;
                    }
                } catch (Throwable ignored) {
                    /* 继续往上找 */
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    /** 一行摘要。 */
    public static String summary() {
        return "效果剥离=" + REMOVED.get() + "/硬清 " + HARD.get();
    }

    public static long failed() {
        return FAILED.get();
    }
}
