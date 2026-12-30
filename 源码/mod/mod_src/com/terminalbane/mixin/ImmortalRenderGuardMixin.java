package com.terminalbane.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.ImmortalClass;
import com.terminalbane.core.MixinGate;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修1038 / 20261222 规则合规】已收容实体的客户端渲染硬闸。
 *
 * <p>只按**通用会话/状态**判定：实体已进入 {@code NeutralizeSession}（已抹除或检测到自愈行为）
 * 或处于 {@code KillStateTable} 已抹除状态时，在 {@code EntityRenderDispatcher.render} HEAD 取消，
 * 避免服务端已收容的实体继续以幽灵模型/碰撞箱留在客户端。不点名任何第三方类。
 *
 * <p>`remap = false` + SRG 方法名与本工程其它 vanilla mixin 一致。
 */
@Mixin(value = EntityRenderDispatcher.class, remap = false)
public class ImmortalRenderGuardMixin {

    @Inject(method = "m_114384_(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void terminalbane$guardImmortal(Entity entity, double x, double y, double z,
                                            float yaw, float partialTick, PoseStack poseStack,
                                            MultiBufferSource buffer, int packedLight,
                                            CallbackInfo ci) {
        AppliedMark.hit("ImmortalRenderGuardMixin#terminalbane$guardImmortal");
        if (!MixinGate.allow("ImmortalRenderGuardMixin#terminalbane$guardImmortal")) {
            return;
        }
        try {
            boolean sessionHide = false;
            try {
                sessionHide = entity != null
                        && com.terminalbane.core.NeutralizeSession.shouldHide(entity);
            } catch (Throwable ignored) {
                /* 允许：会话判定失败按非会话目标处理 */
            }
            if (entity != null && (ImmortalClass.isImmortalName(entity.getClass().getName())
                    || sessionHide)) {
                // 【修1114】配置开关：immortalRenderHide=false ⇒ 放行（想"看得见"时用；不影响服务端收容）
                // 已进入中和会话/已 ERASED 的实体不应再出现在画面里（服务端已不存在）。
                boolean erased = false;
                try {
                    erased = com.terminalbane.core.KillStateTable.isErased(entity);
                } catch (Throwable ignored) {
                    /* 允许：判据异常按未 ERASED 处理 */
                }
                // 【20261227 热修】immortalRenderHide=false 时，仅真正已抹除（状态表 ERASED）的目标才隐藏渲染；
                //   中和会话/or 自愈类在未抹除前放行——否则用户把开关关掉也照样“看不见”。
                if (!com.terminalbane.core.BaneConfig.immortalRenderHide && !erased) {
                    GuardEvents.reportThrottled("immortalRenderVisible1114",
                            "【修1114】immortalRenderHide=false ⇒ 不死类渲染放行：" + entity.getClass().getName());
                    return;
                }
                ci.cancel();
                // 【修1114】渲染线程兜底摘除：客户端 tick 停摆时 purgeImmortalCopies 一次都不跑，
                // 只剩本闸每帧 cancel（12-06 局 10 秒 500+ 次）。摘掉后自然不再进入渲染枚举。
                com.terminalbane.core.ClientGhostDrop.dropFromRenderThread(entity);
                GuardEvents.reportThrottled("immortalRenderGuard1038",
                        "【修1038】已收容实体客户端渲染已屏蔽：" + entity.getClass().getName());
            }
        } catch (Throwable ignored) { /* 允许：判据异常时放行原版渲染（宁可不屏蔽，也不制造新崩溃） */ com.terminalbane.core.SilentWatch.note("mixin:ImmortalRenderGuardMixin#1", ignored);}
    }
}
