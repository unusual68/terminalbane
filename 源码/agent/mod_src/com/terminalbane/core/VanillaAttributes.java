package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;

/**
 * 【CR85e · roadmap 4.3 / 修344-W13 补强】**玩家属性的原版基线从引擎自己取**，不再"第一次看到就采信"。
 *
 * <p><b>要治的病</b>：{@code GuardTicker.checkAttr} 原来把**第一次观测值**当基线。对手只要在守护第一次跑之前
 * 把 {@code ATTACK_DAMAGE} 写成 2048，基线就被污染成 2048 ⇒ 之后守护反而认为"2048 是正常的"，
 * 5 秒一次的对账永远输（这是"改地基"式绕过，不是数值调优问题）。
 *
 * <p><b>做法</b>：基线取 {@code EntityType.PLAYER.getDefaultAttributes()}（引擎注册的**玩家默认属性表**），
 * 缺项再退到 {@link Attribute#getDefaultValue()}；结果按属性缓存（属性对象是单例）。
 * 这样基线**不来自对手、也不来自本局数据**，且不需要在源码里手抄数字（抄错会真的把玩家属性写成错的）。
 *
 * <p>诚实边界：只回答"原版玩家这个属性的 base 应该是多少"。合法改基线的模组/命令会被判定为偏差 ——
 * 所以自动写回仍由 {@code BaneConfig.attrBaselineFix} 控制（关掉=只告警）。
 */
public final class VanillaAttributes {

    private static final Map<Attribute, Double> CACHE = new ConcurrentHashMap<Attribute, Double>();

    private VanillaAttributes() {
    }

    /**
     * 原版玩家该属性的 base 值。
     *
     * @return 取不到时返回 {@link Double#NaN}（调用方必须当"不知道"处理，别拿它写回）
     */
    public static double playerBaseline(Attribute attribute) {
        if (attribute == null) {
            return Double.NaN;
        }
        Double cached = CACHE.get(attribute);
        if (cached != null) {
            return cached.doubleValue();
        }
        double v = Double.NaN;
        try {
            // 1.20.1 的入口是 DefaultAttributes.getSupplier(EntityType)（EntityType 自己没有这个方法）
            if (DefaultAttributes.hasSupplier(EntityType.PLAYER)) {
                AttributeSupplier sup = DefaultAttributes.getSupplier(EntityType.PLAYER);
                if (sup != null && sup.hasAttribute(attribute)) {
                    v = sup.getValue(attribute);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("VanillaAttributes.playerTable", t);
        }
        if (Double.isNaN(v)) {
            try {
                v = attribute.getDefaultValue();
            } catch (Throwable t) {
                SilentWatch.note("VanillaAttributes.attributeDefault", t);
            }
        }
        if (!Double.isNaN(v)) {
            CACHE.put(attribute, Double.valueOf(v));
        }
        return v;
    }

    /** 偏差判据（相对容差 + 绝对下限，避免 0.1 这类小值被浮点噪声判成偏差）。 */
    public static boolean differs(double actual, double baseline) {
        if (Double.isNaN(actual) || Double.isNaN(baseline)) {
            return false; // 不知道就不动手：宁可不修，也不拿猜测值写回
        }
        double tol = Math.max(1.0E-6D, Math.abs(baseline) * 1.0E-6D);
        return Math.abs(actual - baseline) > tol;
    }

    /** 一行台账（写进告警用）。 */
    public static String describe(Attribute attribute, double actual) {
        double base = playerBaseline(attribute);
        return attribute.getDescriptionId() + " 实际=" + actual + " 原版=" + base;
    }
}
