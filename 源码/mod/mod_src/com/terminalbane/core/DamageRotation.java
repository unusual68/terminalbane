package com.terminalbane.core;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageSources;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修737 · 通用做法：burst】伤害轮换：一次处决里换几种伤害类型连着打。
 *
 * <p><b>为什么值得学</b>（外部模组 原话，代码可证）：目标的免伤是**分层独立**判定的 ——
 * 伤害类型免疫、无敌帧、{@code hurt()} 里的自定义逻辑、单类型抗性各自成立。
 * 同一发打不穿，换几种伤害类型连着打、每段前清一次 {@code invulnerableTime}，总有几种能穿过去。
 *
 * <p><b>与 TB 现有底牌的关系</b>：{@link DeathCard} 是一发**全穿透**（bypass 护甲/无敌/抗性），
 * 本类不是替代而是补一层"类型轮换"：当目标对某一种类型有免疫/取消（LivingDamageEvent 被吃掉）时，
 * 后续类型仍然可能命中。第一发仍是 {@code genericKill()}，保证与旧路径行为一致。
 *
 * <p><b>纪律</b>：每段之间检查目标是否已死/已移除，命中即停；整段 try/catch，
 * 任何一段异常都不影响下一段；只由处决链调用（不是每 tick）。
 */
public final class DamageRotation {

    public static final AtomicLong ROUNDS = new AtomicLong();
    public static final AtomicLong HITS = new AtomicLong();

    private DamageRotation() {
    }

    /**
     * 对目标轮流打若干伤害类型。
     *
     * @return true = 至少有一发让 {@code hurt()} 放行
     */
    public static boolean strike(LivingEntity target, Entity caster, float amount) {
        if (!BaneConfig.damageRotation) {
            return false;
        }
        if (target == null || amount <= 0.0F) {
            return false;
        }
        boolean any = false;
        DamageSources ds;
        try {
            ds = target.damageSources();
        } catch (Throwable t) {
            SilentWatch.count("DamageRotation#sources", t);
            return false;
        }
        for (int i = 0; i < 6; i++) {
            if (!alive(target)) {
                break;
            }
            DamageSource src;
            try {
                src = pick(ds, caster, i);
            } catch (Throwable t) {
                continue;
            }
            if (src == null) {
                continue;
            }
            any |= fire(target, src, amount);
        }
        // 【修1130 · 参考通用 hurtWithEveryLoadedType】
        //   原 6 种是原版固定类型；对手会遍历 DAMAGE_TYPE 注册表（含第三方 mod 注册的类型）各打一次，
        //   专治"只对某一类伤害免疫 / 取消 LivingDamageEvent"的目标。这里补一段全类型遍历。
        //   纪律：默认由 BaneConfig.allDamageTypes 控制；有上限防病态注册表拖慢 tick；每段前清无敌帧；
        //   每发都查 alive，命中即继续（不提前停，凑满"每种类型各一次"）；任何异常吞掉不影响主链。
        if (BaneConfig.allDamageTypes) {
            any |= strikeEveryLoadedType(target, caster, amount);
        }
        return any;
    }

    /** 单发：清无敌帧 → hurt → 计数。异常吞掉。 */
    private static boolean fire(LivingEntity target, DamageSource src, float amount) {
        try {
            target.invulnerableTime = 0;
            ROUNDS.incrementAndGet();
            if (target.hurt(src, amount)) {
                HITS.incrementAndGet();
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.count("DamageRotation#hurt", t);
        }
        return false;
    }

    /**
     * 【修1130】遍历 DamageType 注册表，对每种类型构造 DamageSource 各打一发。
     * <p>用 {@code DamageSources.apply(type)} 走原版工厂（1.20.1 的公开 API），避免反射 new；
     * 拿不到注册表 / 工厂就静默放弃，退回原 6 种行为。
     */
    private static boolean strikeEveryLoadedType(LivingEntity target, Entity caster, float amount) {
        boolean any = false;
        try {
            Object ra = target.level() == null ? null : target.level().registryAccess();
            if (ra == null) {
                return false;
            }
            // 反射取 DAMAGE_TYPE 注册表：先试 registryOrThrow(ResourceKey)，再试常见 SRG/官方名。
            // 全部失败就返回 false，退回原 6 种行为（编译期不绑定具体 SRG 名，抗映射变更）。
            Object reg = resolveDamageTypeRegistry(ra);
            if (reg == null) {
                return false;
            }
            Iterable<?> holders = callIterable(reg, "holders", "m_175886_");
            if (holders == null) {
                return false;
            }
            Object ds = target.damageSources();
            int budget = Math.max(1, Math.min(BaneConfig.allDamageTypesCap, 512));
            for (Object holder : holders) {
                if (budget-- <= 0 || !alive(target)) {
                    break;
                }
                try {
                    Object src = callOn(ds, holder, "apply", "m_252987_"); // DamageSources.apply(Holder<DamageType>)
                    if (src instanceof DamageSource damageSource) {
                        any |= fire(target, damageSource, amount);
                    }
                } catch (Throwable t) {
                    SilentWatch.count("DamageRotation#everyType", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("DamageRotation#everyTypeOuter", t);
        }
        return any;
    }

    /** 反射解析 DAMAGE_TYPE 注册表（兼容 official/SRG 名）。 */
    private static Object resolveDamageTypeRegistry(Object ra) {
        // 1) 尝试 Registries.DAMAGE_TYPE 静态字段（official 名 DAMAGE_TYPE，SRG 常带 f_ 前缀）
        Object key = null;
        try {
            Class<?> regs = Class.forName("net.minecraft.core.registries.Registries");
            for (String n : new String[]{"DAMAGE_TYPE", "f_279617_"}) {
                try {
                    java.lang.reflect.Field f = regs.getDeclaredField(n);
                    f.setAccessible(true);
                    key = f.get(null);
                    break;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        // 2) registryOrThrow(ResourceKey) / registry(ResourceKey)
        if (key != null) {
            Object r = callOn(ra, key, "registryOrThrow", "m_277810_");
            if (r != null) {
                return r;
            }
            r = callOn(ra, key, "registry", "m_277813_");
            if (r != null) {
                return r;
            }
        }
        // 3) 兜底：从 damageSources 已持有字段里找 Registry 类型（不依赖 ResourceKey 名）
        return null;
    }

    private static Iterable<?> callIterable(Object o, String... names) {
        Object r = callOn(o, null, names);
        return r instanceof Iterable<?> it ? it : null;
    }

    private static Object callOn(Object o, Object arg, String... names) {
        if (o == null) {
            return null;
        }
        for (String n : names) {
            try {
                java.lang.reflect.Method m;
                if (arg == null) {
                    m = findNoArg(o.getClass(), n);
                    if (m == null) {
                        continue;
                    }
                    m.setAccessible(true);
                    return m.invoke(o);
                }
                for (java.lang.reflect.Method cand : o.getClass().getMethods()) {
                    if (cand.getName().equals(n) && cand.getParameterCount() == 1) {
                        cand.setAccessible(true);
                        return cand.invoke(o, arg);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static java.lang.reflect.Method findNoArg(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (java.lang.reflect.Method m : k.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == 0) {
                    return m;
                }
            }
        }
        return null;
    }

    private static DamageSource pick(DamageSources ds, Entity caster, int i) {
        switch (i) {
            case 0:
                return ds.genericKill();
            case 1:
                if (caster instanceof Player p) {
                    return ds.playerAttack(p);
                }
                if (caster instanceof LivingEntity le) {
                    return ds.mobAttack(le);
                }
                return ds.generic();
            case 2:
                return ds.magic();
            case 3:
                return ds.indirectMagic(caster, caster);
            case 4:
                if (caster instanceof LivingEntity le) {
                    return ds.mobAttack(le);
                }
                return ds.generic();
            default:
                return ds.generic();
        }
    }

    private static boolean alive(LivingEntity target) {
        try {
            return !target.isRemoved() && target.getHealth() > 0.0F;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String summary() {
        return "伤害轮换：打出 " + ROUNDS.get() + " 段 / 放行 " + HITS.get() + " 段"
                + (BaneConfig.damageRotation ? "" : "（已关）")
                + (BaneConfig.allDamageTypes ? " / 全类型开(≤" + BaneConfig.allDamageTypesCap + ")" : "");
    }
}
