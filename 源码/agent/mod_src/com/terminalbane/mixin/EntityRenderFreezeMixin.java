package com.terminalbane.mixin;

import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** 【修960】时停视觉冻结：被冻实体的渲染插值归零，避免“停住后还在滑”。 */
@Mixin(value = EntityRenderDispatcher.class, remap = false)
public class EntityRenderFreezeMixin {

    @ModifyVariable(method = "m_114384_(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"), argsOnly = true, ordinal = 1, remap = false)
    private float terminalbane$partialTick(float partialTick, Entity entity) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("EntityRenderFreezeMixin#terminalbane$partialTick")) return partialTick;
            if (com.terminalbane.core.ClientVisualFreeze.active()
                    && com.terminalbane.core.TimeStall.isFrozen(entity)) {
                com.terminalbane.core.AppliedMark.hit("EntityRenderFreezeMixin#terminalbane$partialTick");
                return 0.0F;
            }
        } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:EntityRenderFreezeMixin#1", ignored);}
        return partialTick;
    }
}
