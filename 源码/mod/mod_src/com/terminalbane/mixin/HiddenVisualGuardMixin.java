package com.terminalbane.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.terminalbane.client.ClientPickGuard;
import com.terminalbane.client.EntityPurgeClient;
import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SilentWatch;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【20261222 · P0-1/P1-8】统一隐藏态视觉闸。
 *
 * <p>解决“服务端已经 ERASED，客户端模型/碰撞箱还在”的最后一层：渲染与 F3+B 命中盒直接拿实体引用，
 * 不经过实体表查询过滤器。这里在 {@code EntityRenderDispatcher.render} 与 {@code renderHitbox} 的 HEAD
 * 用统一隐藏判据（{@link EntityPurgeClient#ghostHidden}：状态隐藏/中和会话/记名幽灵；
 * {@link ClientPickGuard#invisible}：已摘除/服务端无此实体）取消绘制。</p>
 *
 * <p>玩家（含假玩家/第三方玩家子类）永久豁免；配置开关沿用 {@code ghostRenderHide}/{@code pickInvisibleGuard}，
 * 不新增开关。不换类指针、不改渲染器映射，失败方向放行。</p>
 */
@Mixin(value = EntityRenderDispatcher.class, remap = false)
public class HiddenVisualGuardMixin {

    @Inject(method = "m_114384_(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void terminalbane$hideHiddenRender(Entity entity, double x, double y, double z,
                                               float yaw, float partialTick, PoseStack poseStack,
                                               MultiBufferSource buffer, int packedLight,
                                               CallbackInfo ci) {
        if (!MixinGate.allow("HiddenVisualGuardMixin#terminalbane$hideHiddenRender")) {
            return;
        }
        AppliedMark.hit("HiddenVisualGuardMixin#terminalbane$hideHiddenRender");
        try {
            if (entity == null || entity instanceof Player) {
                return;
            }
            // 【20261225】改血死亡动画：在 EntityRenderDispatcher.render 进入任何渲染器之前强制动画字段
            //   （覆盖不经过 RenderLivingEvent 的自定义 EntityRenderer，纯渲染/未 tick 也能闪红+倒地）。
            try {
                com.terminalbane.client.ClientDeathFx.applyPreRender(entity);
            } catch (Throwable ignored) {
                SilentWatch.note("mixin:HiddenVisualGuardMixin#deathFxPre", ignored);
            }
            // 动画窗口内（最多约 1.2 秒）不被“幽灵/已摘除/服务端无此实体”等隐藏门吞掉；
            // 窗口结束后恢复原判据（ModRenderFilter 的模组生物屏蔽在更前面，仍优先）。
            if (com.terminalbane.client.ClientDeathFx.isActive(entity)) {
                return;
            }
            // 【20261227 热修】渲染/命中盒隐藏只认 ghostHidden（状态/幽灵/类型压制）；不再因拾取闸
            //   （pickInvisibleGuard / ClientPickGuard）而取消绘制——"看不见就打不到"只应过滤拾取/交互，
            //   不应把画面里真实存在的实体整个藏掉。
            if (EntityPurgeClient.ghostHidden(entity)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            SilentWatch.note("mixin:HiddenVisualGuardMixin#render", ignored);
        }
    }

    @Inject(method = "m_114441_(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/world/entity/Entity;F)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void terminalbane$hideHiddenHitbox(PoseStack poseStack, VertexConsumer consumer,
                                                      Entity entity, float partialTick, CallbackInfo ci) {
        if (!MixinGate.allow("HiddenVisualGuardMixin#terminalbane$hideHiddenHitbox")) {
            return;
        }
        AppliedMark.hit("HiddenVisualGuardMixin#terminalbane$hideHiddenHitbox");
        try {
            if (entity == null || entity instanceof Player) {
                return;
            }
            // 【20261227 热修】渲染/命中盒隐藏只认 ghostHidden（状态/幽灵/类型压制）；不再因拾取闸
            //   （pickInvisibleGuard / ClientPickGuard）而取消绘制——"看不见就打不到"只应过滤拾取/交互，
            //   不应把画面里真实存在的实体整个藏掉。
            if (EntityPurgeClient.ghostHidden(entity)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            SilentWatch.note("mixin:HiddenVisualGuardMixin#hitbox", ignored);
        }
    }
}
