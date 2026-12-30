package com.terminalbane.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.terminalbane.client.ClientDeathFx;
import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SilentWatch;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【20261225】死亡动画根因修复（只作用于客户端渲染，不改任何第三方 Renderer 类）。
 *
 * <p><b>背景</b>：部分第三方 Renderer 在 {@code setupRotations} 里把 deathTime 清零/压低（并回血），
 * 或让 {@code getOverlayCoords} 恒返回无 overlay；还有的覆写不调 super。ClientDeathFx 在 RenderLivingEvent.Pre /
 * 渲染前写好的 deathTime/hurtTime，在 {@code LivingEntityRenderer.render} 真正绘制前被擦掉 ⇒ 不倒地、不闪红。
 *
 * <p><b>本 mixin 做什么</b>（在 {@code LivingEntityRenderer.m_7392_} 内，对所有 LivingEntityRenderer 子类通用）：
 * <ol>
 *   <li>在 {@code setupRotations} 调用之后（模型绘制/overlay 之前）调
 *       {@link ClientDeathFx#applyAfterSetupRotations}：若目标 renderer 把 deathTime 清零/压低，按原版公式
 *       补上缺失的 Z 轴死亡翻转并恢复 deathTime。对不篡改 deathTime 的 renderer（Iron Golem/某实体模组 等）差值=0，
 *       不会重复旋转；不调 super 的自定义 Renderer 也能补上；Renderer 先做 Y 轴朝向、本 mixin 再补 Z 轴，顺序正确。</li>
 *   <li>把 render 内的 {@code getOverlayCoords} 调用重定向：目标处于 ClientDeathFx 活动窗口且 hurtTime/deathTime>0 时
 *       返回受伤/死亡红 overlay。因为直接替换调用点，自定义 getOverlayCoords 在静态方法 HEAD 上 cancel 成
 *       NO_OVERLAY 的 mixin 根本不会被调到（不依赖优先级）。非活动目标原样调用 {@code LivingEntityRenderer.getOverlayCoords}。</li>
 * </ol>
 *
 * <p>只用 SRG 名（remap = false），与其它本包 mixin 一致；两个注入点 require=0（目标方法被第三方重写也不崩启动）。
 */
@Mixin(value = LivingEntityRenderer.class, remap = false)
public class ClientDeathPoseMixin {

    @Inject(
            method = "m_7392_(Lnet/minecraft/world/entity/LivingEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;m_7523_(Lnet/minecraft/world/entity/LivingEntity;Lcom/mojang/blaze3d/vertex/PoseStack;FFF)V",
                    shift = At.Shift.AFTER
            ),
            remap = false, require = 0)
    private void terminalbane$deathPoseAfterSetupRotations(LivingEntity entity, float entityYaw, float partialTicks,
                                                           PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                                                           CallbackInfo ci) {
        if (!MixinGate.allow("ClientDeathPoseMixin#terminalbane$deathPoseAfterSetupRotations")) {
            return;
        }
        AppliedMark.hit("ClientDeathPoseMixin#terminalbane$deathPoseAfterSetupRotations");
        try {
            ClientDeathFx.applyAfterSetupRotations(entity, poseStack, partialTicks);
        } catch (Throwable t) {
            SilentWatch.note("mixin:ClientDeathPoseMixin#pose", t);
        }
    }

    @Redirect(
            method = "m_7392_(Lnet/minecraft/world/entity/LivingEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;m_115338_(Lnet/minecraft/world/entity/LivingEntity;F)I"
            ),
            remap = false, require = 0)
    private int terminalbane$deathOverlay(LivingEntity entity, float whiteOverlay) {
        if (MixinGate.allow("ClientDeathPoseMixin#terminalbane$deathOverlay")) {
            try {
                AppliedMark.hit("ClientDeathPoseMixin#terminalbane$deathOverlay");
                if (entity != null && ClientDeathFx.isActive(entity)
                        && (entity.deathTime > 0 || entity.hurtTime > 0)) {
                    // 活动窗口内强制受伤/死亡红 overlay（覆盖第三方 getOverlayCoords 恒返回无 overlay 的情况）。
                    return OverlayTexture.pack(OverlayTexture.u(whiteOverlay), OverlayTexture.v(true));
                }
            } catch (Throwable t) {
                SilentWatch.note("mixin:ClientDeathPoseMixin#overlay", t);
            }
        }
        return LivingEntityRenderer.getOverlayCoords(entity, whiteOverlay);
    }
}
