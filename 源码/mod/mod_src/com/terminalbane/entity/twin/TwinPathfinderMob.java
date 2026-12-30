package com.terminalbane.entity.twin;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.level.Level;

/** 【修926】**孪生类 · PathfinderMob**（不声明实例字段，布局 = 父类子集）。 */
public class TwinPathfinderMob extends PathfinderMob {

    private TwinPathfinderMob(EntityType<? extends PathfinderMob> type, Level level) {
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
