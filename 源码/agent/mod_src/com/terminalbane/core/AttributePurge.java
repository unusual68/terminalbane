package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1091】**属性层清剿**：把「属性实例」当成第二个字段表来写。
 *
 * <h2>为什么字段回溯管不到这里</h2>
 * {@link EntityPressure} 只写 {@code setBaseValue(0)}，但 1.20.1 的属性取值是
 * {@code (base + ΣADDITION) × (1+ΣMULTIPLY_BASE) × Π(1+MULTIPLY_TOTAL)}。
 * 对手挂一个 {@code +1000 attack_damage} 的 ADDITION modifier，base=0 照样打 1000；
 * 挂一个 {@code +30 armor} 的 modifier，护甲照样满。modifier 存在
 * {@code AttributeInstance.modifiers} 里，既不是实体字段，也不进血量，字段回溯完全看不见。
 *
 * <h2>三层动作</h2>
 * <ol>
 *   <li><b>清 modifier</b>：遍历目标全部属性实例，逐个 {@code removeModifier(uuid)}；</li>
 *   <li><b>危险属性归零</b>：攻击/护甲/韧性/击退/移速/攻速/飞行/跟随距离的 base 写 0；</li>
 *   <li><b>最大生命归零</b>：{@code MAX_HEALTH=0} ⇒ 它任何 {@code setHealth(x)} 都被
 *       {@code clamp(0,0)} 夹回 0 ⇒ 直接进死亡流程。这是对手打我们的原招
 *       （见 {@link AttributeWard} 类注释），现在原样还给它。</li>
 * </ol>
 *
 * <h2>边界</h2>
 * 只由 {@link EntityPressure} 对 {@link OpponentLedger#isOpponent} 为真的非玩家调用；
 * 每轮最多清 {@link #MOD_CAP} 个 modifier（防止一次几百个同步包打爆 tick）；
 * 全部异常吞掉，绝不影响世界 tick。真玩家永不进入本类。
 */
public final class AttributePurge {

    /** 每轮最多清多少个 modifier（每个移除都会触发一次属性同步包）。 */
    private static final int MOD_CAP = 48;

    private static final AtomicLong MODIFIERS = new AtomicLong();
    private static final AtomicLong ZEROED = new AtomicLong();
    private static final AtomicLong MAXHP = new AtomicLong();
    private static final AtomicLong PASSES = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();

    private AttributePurge() {
    }

    /** 对单个目标做一轮清剿（幂等；无 modifier 时只做数值比对，开销可忽略）。 */
    public static void purge(LivingEntity le) {
        if ((!BaneConfig.attributePurge && !BaneConfig.attributeMaxHealthZero) || le == null) {
            return;
        }
        PASSES.incrementAndGet();
        int cleared = 0;
        List<AttributeInstance> all = instances(le);
        for (int i = 0; i < all.size(); i++) {
            AttributeInstance ai = all.get(i);
            if (ai == null) {
                continue;
            }
            try {
                if (cleared < MOD_CAP) {
                    cleared += dropModifiers(ai);
                }
                Attribute attr = ai.getAttribute();
                if (attr != null && isDangerous(attr) && setBase(ai, 0.0D)) {
                    ZEROED.incrementAndGet();
                }
            } catch (Throwable t) {
                FAILED.incrementAndGet();
                SilentWatch.count("AttributePurge.purge", t);
            }
        }
        if (cleared > 0) {
            MODIFIERS.addAndGet(cleared);
        }
        // 最大生命最后做：它会让目标立刻进死亡流程，前面那些写入就没意义了。
        if (BaneConfig.attributeMaxHealthZero) {
            try {
                AttributeInstance mh = le.getAttribute(Attributes.MAX_HEALTH);
                if (mh != null) {
                    if (setBase(mh, 0.0D)) {
                        MAXHP.incrementAndGet();
                    }
                    // 【修1093·审查】不能依赖 setBase 的幂等短路：base 第一次写成 0 之后
                    //   永远返回 false，对手把血回满就再也没人压。这里每轮都按当前血量补刀。
                    try {
                        // 【修1105】就绪门（修422 纪律补齐）：写血 0 ⇒ die→loot 崩溃链；
                        //   MAX_HEALTH base=0 本身不掉战利品，照常写。
                        if (le.getHealth() > 0.0F && com.terminalbane.core.ReadyGate.lethalOk()) {
                            le.setHealth(0.0F);
                        } else if (le.getHealth() > 0.0F) {
                            com.terminalbane.core.ReadyGate.noteBlocked();
                        }
                    } catch (Throwable ignored) {
                        /* 允许：对手覆写了 setHealth，交给下面的终态回放 */
                    }
                    // 【修1093·审查】maxHealth=0 后对手仍宣称活着（override isDeadOrDying）
                    //   ⇒ 击杀链断在"血 0 但不死"。用终态回放闭合，别再等下一轮重试。
                    try {
                        if (!le.isDeadOrDying() && BaneConfig.terminalReplay
                                && com.terminalbane.core.ReadyGate.lethalOk()) {
                            TerminalReplay.kill(le);
                        }
                    } catch (Throwable ignored) {
                        /* 允许：回放失败下一轮再来 */
                    }
                }
            } catch (Throwable t) {
                FAILED.incrementAndGet();
                SilentWatch.count("AttributePurge.maxHealth", t);
            }
        }
    }

    /**
     * 取目标的全部属性实例。
     * <p>先走官方 {@code getSyncableAttributes()}（覆盖原版属性），再反射补 {@code AttributeMap}
     * 里没同步的实例（mod 自定义属性常常不在 syncable 集合里）。按对象身份去重。
     */
    private static List<AttributeInstance> instances(LivingEntity le) {
        List<AttributeInstance> out = new ArrayList<AttributeInstance>();
        Set<AttributeInstance> seen =
                Collections.newSetFromMap(new IdentityHashMap<AttributeInstance, Boolean>());
        try {
            Collection<AttributeInstance> sync = le.getAttributes().getSyncableAttributes();
            if (sync != null) {
                for (AttributeInstance ai : sync) {
                    if (ai != null && seen.add(ai)) {
                        out.add(ai);
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：拿不到 syncable 就只靠反射那一路 */
        }
        try {
            Object map = le.getAttributes();
            for (Field f : map.getClass().getDeclaredFields()) {
                if (!Map.class.isAssignableFrom(f.getType())) {
                    continue;
                }
                f.setAccessible(true);
                Object v = f.get(map);
                if (!(v instanceof Map<?, ?> m)) {
                    continue;
                }
                for (Object o : m.values()) {
                    if (o instanceof AttributeInstance ai && seen.add(ai)) {
                        out.add(ai);
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：反射失败就只处理 syncable 那部分 */
        }
        return out;
    }

    /** 清掉一个属性实例上的全部 modifier；返回实际移除数。 */
    private static int dropModifiers(AttributeInstance ai) {
        Set<AttributeModifier> mods;
        try {
            mods = ai.getModifiers();
        } catch (Throwable t) {
            return 0;
        }
        if (mods == null || mods.isEmpty()) {
            return 0;
        }
        int n = 0;
        for (AttributeModifier m : new ArrayList<AttributeModifier>(mods)) {
            if (m == null) {
                continue;
            }
            try {
                // 1.20.1 的 removeModifier 返回 void（不是 boolean），只能按"调用成功"计数。
                UUID id = m.getId();
                if (id != null) {
                    ai.removeModifier(id);
                    n++;
                }
            } catch (Throwable ignored) {
                try {
                    ai.removeModifier(m);
                    n++;
                } catch (Throwable ignored2) {
                    /* 允许：这一个删不掉，下一轮再来 */
                }
            }
        }
        return n;
    }

    /** 哪些属性的 base 应该压到 0（保留 MAX_HEALTH 单独处理，避免和死亡流程抢时序）。 */
    private static boolean isDangerous(Attribute attr) {
        return attr == Attributes.ATTACK_DAMAGE
                || attr == Attributes.ARMOR
                || attr == Attributes.ARMOR_TOUGHNESS
                || attr == Attributes.MOVEMENT_SPEED
                || attr == Attributes.FLYING_SPEED
                || attr == Attributes.ATTACK_SPEED
                || attr == Attributes.ATTACK_KNOCKBACK
                || attr == Attributes.KNOCKBACK_RESISTANCE
                || attr == Attributes.FOLLOW_RANGE;
    }

    private static boolean setBase(AttributeInstance ai, double v) {
        try {
            if (Math.abs(ai.getBaseValue() - v) < 1.0E-6D) {
                return false;
            }
            ai.setBaseValue(v);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 一行摘要（桥/体检页用）。 */
    public static String summary() {
        return "属性清剿=mod " + MODIFIERS.get() + "/base " + ZEROED.get()
                + "/maxhp " + MAXHP.get() + "/轮 " + PASSES.get();
    }

    /** 失败计数（体检页排查用）。 */
    public static long failed() {
        return FAILED.get();
    }
}
