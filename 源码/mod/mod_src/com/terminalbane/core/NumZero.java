package com.terminalbane.core;

import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * 【修1096】**按原类型取零值**：往对手的容器里写 0 时，绝不能换运行时类型。
 *
 * <p>本局（12-03 14:56:27）崩因铁证：
 * <pre>
 * Caused by: java.lang.ClassCastException: class java.lang.Double cannot be cast to class java.lang.Float
 *     at com.example.mod.entities.base.BossEntity.m_6153_(BossEntity.java:472)   ← tickDeath()
 *     at net.minecraft.world.entity.LivingEntity.m_6075_(LivingEntity.java:411)
 *     ...
 *     at com.example.mod.entities.外部模组.ThirdParty.m_8119_(ThirdParty.java:199)
 * </pre>
 *
 * <p>链路：14:55:49 总攻走 {@link PanelHealthBreaker#strike} 的通用血表路径，把
 * {@code HealthManager.healthValues} 里原本的 {@code Float} 血量改写成 {@code Double 0.0}
 * ⇒ 14:56:21 用户按「清黑名单」解除压制 ⇒ 该实体重新 tick ⇒ {@code tickDeath()} 读血表时
 * {@code (Float) map.get(this)} 直接抛 CCE ⇒ {@code Ticking entity} ⇒ 服务端 tick 崩、存档退出。
 *
 * <p>与修1093 是同一族缺陷（NBT 的 byte/short/int 不可互改），当时只查了 NBT，没查这里的
 * {@code Number} 分支。本类把「同类型零值」收敛成一个入口，{@link PanelHealthBreaker} 与
 * {@link HeapHunter} 共用，避免第三处再写错。
 */
public final class NumZero {

    private NumZero() {
    }

    /**
     * 返回与原值**运行时类型相同**的 0。
     *
     * @param old 容器里读到的原值
     * @return 同类型零值；{@code null} = 该类型不在白名单（原子类/自定义 Number 等），
     *         <b>调用方必须跳过，不要 replace、不要 remove</b>——换类型会种下 CCE，
     *         而 remove 可能让对手走"查不到就按满血"的默认分支，反而更打不死。
     */
    public static Object zeroLike(Object old) {
        if (old instanceof Float) {
            return Float.valueOf(0.0F);
        }
        if (old instanceof Double) {
            return Double.valueOf(0.0D);
        }
        if (old instanceof Integer) {
            return Integer.valueOf(0);
        }
        if (old instanceof Long) {
            return Long.valueOf(0L);
        }
        if (old instanceof Short) {
            return Short.valueOf((short) 0);
        }
        if (old instanceof Byte) {
            return Byte.valueOf((byte) 0);
        }
        if (old instanceof BigDecimal) {
            return BigDecimal.ZERO;
        }
        if (old instanceof BigInteger) {
            return BigInteger.ZERO;
        }
        return null;
    }

    /** 人类可读的类型名（日志用，避免再出现"0.0 看不出 Float 还是 Double"）。 */
    public static String typeName(Object v) {
        return v == null ? "null" : v.getClass().getSimpleName();
    }
}
