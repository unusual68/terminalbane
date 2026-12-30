package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【CR88n · 2026-10-27】<b>在案类型「渲染哑火」的可靠通道</b> —— 直接拦住渲染调用本身。
 *
 * <h3>为什么不再靠换渲染器（旧实现为什么是死的）</h3>
 * 旧实现 {@link com.terminalbane.client.InCaseRendererMute} 想用「反射造一个空 EntityRenderer 换进
 * EntityRenderDispatcher.renderers 表」来让模型不画。实机日志（10-27 11:07–11:09 latest_game.log）
 * 每 10 秒一条、连续十几条：
 * <pre>
 * 【修303 渲染器哑火】在案类型命中 1 个（类名0/注册名1）⇒ 已换成空渲染器 0 个
 *     （1 个拿不到 Context，走隐身旁路 0 个）
 * </pre>
 * 根因：{@code EntityRenderer} 的构造器要解引用 {@code context.entityRenderDispatcher} 与
 * {@code context.font}（见 mappings.tsrg：{@code <init>(EntityRendererProvider$Context)}），
 * 而 mcreator 生成的渲染器**不保存 Context 字段** ⇒ 反射取不到 ⇒ {@code ctx == null} ⇒
 * 造不出空渲染器（返回 null）。而兜底的「setInvisible 隐身旁路」日志同样是 0 —— 两条腿都断了。
 *
 * <h3>本类怎么做</h3>
 * 在 {@code EntityRenderDispatcher.render}（SRG {@code m_114384_}）的 HEAD 直接 cancel：
 * 判据只用「实体类名 ∈ 在案类型集合」，不碰渲染器表、不需要 Context、不受对手换渲染器影响。
 * 目标实体连 {@code render()} 都进不去 ⇒ 模型、名牌、影子、粒子附着一律不画。
 *
 * <h3>判据与开关</h3>
 * <ul>
 *   <li>判据：{@link com.terminalbane.core.TypePurge#inCaseTypes()} 的类名集合（已带缓存）。</li>
 *   <li>开关：{@code rendererMute}（与旧实现同一个键，默认开）+ {@code clientHooks} 总闸。</li>
 *   <li>只跳过**在案**类型；出案后下一秒自动恢复绘制，不需要任何还原动作（无残留状态）。</li>
 * </ul>
 *
 * <p>诚实边界：本 mixin 只覆盖「走 EntityRenderDispatcher 的实体渲染」。
 * 若对手完全绕过 dispatcher 自己往 RenderLevelStageEvent 里画，需要修302 那条链负责。
 */
@Mixin(value = net.minecraft.client.renderer.entity.EntityRenderDispatcher.class, remap = false)
public class InCaseRenderMuteMixin {

    @Inject(method = "m_114384_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$muteInCaseRender(net.minecraft.world.entity.Entity entity,
                                                 double x, double y, double z, float yRot, float partialTick,
                                                 com.mojang.blaze3d.vertex.PoseStack poseStack,
                                                 net.minecraft.client.renderer.MultiBufferSource buffers,
                                                 int packedLight, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("InCaseRenderMuteMixin#terminalbane$muteInCaseRender")) {
            return;
        }
        try {
            com.terminalbane.core.AppliedMark.hit("InCaseRenderMuteMixin#terminalbane$muteInCaseRender");
            if (com.terminalbane.client.InCaseRendererMute.shouldMuteRender(entity)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：渲染线程绝不能被判据异常打断（throw 会把整帧绘制炸掉）； 判据本身已全程 try/catch 且只做 Set */ com.terminalbane.core.SilentWatch.note("mixin:InCaseRenderMuteMixin#1", ignored);}
    }
}
