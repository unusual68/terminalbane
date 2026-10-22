/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.entity;

import com.hnhn.hmb.happy_moon_beach.init.Entities;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.level.Level;
import net.minecraftforge.network.PlayMessages;
import org.jetbrains.annotations.NotNull;

public final class RainbowLightningEntity
extends LightningBolt {
    private int life;
    public int flashes;

    public RainbowLightningEntity(PlayMessages.SpawnEntity spawnEntity, Level level) {
        this((EntityType<RainbowLightningEntity>)((EntityType)Entities.RAINBOW_LIGHTNING.get()), level);
    }

    public RainbowLightningEntity(EntityType<RainbowLightningEntity> entityType, Level level) {
        super(entityType, level);
        this.f_19811_ = true;
        this.life = 4;
        this.flashes = 24;
        this.f_20859_ = this.f_19796_.m_188505_();
    }

    public final void m_8119_() {
        if (this.life == 4 && this.m_9236_().m_5776_()) {
            Level level = this.m_9236_();
            double d = this.m_20185_();
            double d2 = this.m_20186_();
            double d3 = this.m_20189_();
            level.m_7785_(d, d2, d3, SoundEvents.f_12090_, this.m_5720_(), 10000.0f, 0.8f + this.f_19796_.m_188501_() * 0.2f, false);
            level.m_7785_(d, d2, d3, SoundEvents.f_12089_, this.m_5720_(), 2.0f, 0.5f + this.f_19796_.m_188501_() * 0.2f, false);
        }
        --this.life;
        if (this.life < 0) {
            if (this.flashes == 0) {
                this.m_146870_();
            } else {
                --this.flashes;
                this.f_20859_ = this.f_19796_.m_188505_();
            }
        }
    }

    @NotNull
    public final SoundSource m_5720_() {
        return SoundSource.WEATHER;
    }

    public final float getDamage() {
        return 0.0f;
    }

    public final boolean m_6783_(double d) {
        return true;
    }

    public final void m_8097_() {
    }
}

