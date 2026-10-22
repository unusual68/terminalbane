/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.init;

import com.hnhn.hmb.happy_moon_beach.client.renderer.RainbowLightningRenderer;
import com.hnhn.hmb.happy_moon_beach.init.Entities;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid="hmb", bus=Mod.EventBusSubscriber.Bus.MOD, value={Dist.CLIENT})
public final class Renderers {
    @SubscribeEvent
    public static void registerEntityRenderers(EntityRenderersEvent.RegisterRenderers registerRenderers) {
        registerRenderers.registerEntityRenderer((EntityType)Entities.RAINBOW_LIGHTNING.get(), RainbowLightningRenderer::new);
    }
}

