package com.terminalbane.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.terminalbane.client.ModRenderFilter;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修1116】模组生物渲染硬闸（{@code hideModMobRender}）。
 *
 * <p>选点与 {@link ImmortalRenderGuardMixin} 相同：{@code EntityRenderDispatcher.render} HEAD
 * ⇒ 原方法不执行，任何下游渲染器（含对手自己的 RETURN 强画注入）都不会被调用。
 *
 * <p>判据全部收在 {@link ModRenderFilter}：玩家与我方实体永不隐藏；只隐藏注册命名空间
 * 非 {@code minecraft}/{@code terminalbane} 或类来源在 {@code /mods/} 下的生物。
 *
 * <p>{@code require = 0}：注入点找不到时静默跳过，不制造启动崩溃；此时
 * {@code EntityPurgeClient} 的 {@code RenderLivingEvent} 双保险仍会生效。
 */
@Mixin(value = EntityRenderDispatcher.class, remap = false)
public class ModMobRenderGuardMixin {

    @Inject(method = "m_114384_(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void terminalbane$hideModMob(Entity entity, double x, double y, double z,
                                         float yaw, float partialTick, PoseStack poseStack,
                                         MultiBufferSource buffer, int packedLight,
                                         CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ModMobRenderGuardMixin#terminalbane$hideModMob")) {
            return;
        }
        try {
            if (!BaneConfig.hideModMobRender) {
                return;
            }
            if (ModRenderFilter.hidden(entity)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            /* 允许：判据异常时放行原版渲染（宁可不屏蔽，也不制造新崩溃） */
        }
    }
}
