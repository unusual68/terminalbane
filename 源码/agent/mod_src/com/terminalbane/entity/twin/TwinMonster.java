package com.terminalbane.entity.twin;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.Level;

/**
 * 【修926】**孪生类 · Monster**（攻击用，从不实例化）。
 *
 * <p>用途：把目标实例的 klass 指针换成这个类 —— 于是它的自定义 `hurt/getHealth/die/isDeadOrDying`
 * 全部失效，只剩这里定义的行为：
 * <ul>
 *   <li>{@code die()} ⇒ 直接 `setRemoved(KILLED)`（不给复活/免死逻辑任何机会）；</li>
 *   <li>{@code isDeadOrDying()} ⇒ true；</li>
 *   <li>{@code hurt()} ⇒ 透传原版（保留伤害动画/音效）。</li>
 * </ul>
 *
 * <p>布局安全：本类**不声明任何实例字段**，字段布局严格是 {@code Monster} 的子集 ⇒
 * 把任何 `Monster` 系实例的 klass 换过来都不会字段错位。
 */
public class TwinMonster extends Monster {

    private TwinMonster(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        throw new UnsupportedOperationException("twin class: never instantiated");
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        try {
            return super.hurt(source, amount);
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void die(DamageSource source) {
        try {
            setRemoved(Entity.RemovalReason.KILLED);
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    @Override
    public boolean isDeadOrDying() {
        return true;
    }

    @Override
    public boolean isAlive() {
        return false;
    }
}
