package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import net.minecraft.client.renderer.texture.TextureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修626-CS12 · 2026-10-12】**冻结动画纹理**（治"客户端 1–2 FPS"）。
 *
 * <p><b>定因（低帧快照实证）</b>：20:48 / 21:23 两次 0–2 FPS 的 Render thread 栈都是
 * <pre>
 *   glTexSubImage2D(GL11C) ← GlStateManager._texSubImage2D ← NativeImage.upload
 *     ← SpriteContents$AnimatedTexture.tick ← TextureAtlasSprite$1.tick
 *     ← TextureAtlas.cycleAnimationFrames ← TextureManager.tick ← Minecraft.tick
 * </pre>
 * 即**动画纹理每帧上传**卡在 GL 转译层（本机 = MobileGlues 1.3.4 / Adreno 613）。
 * 而动画精灵数量不少：本 mod 与多个第三方模组（外加原版水/岩浆/火焰/传送门…）。
 *
 * <p><b>做法</b>：在 {@code TextureManager.tick()} 头部直接 return ⇒ 动画帧不再推进/上传。
 * 视觉代价：水/岩浆/火焰/传送门/模组动画贴图**变成静止帧**（首次加载的那一帧照常显示）。
 * 纹理**加载**不受影响（走 loadTexture，与 tick 无关）。
 *
 * <p><b>开关</b>：{@link BaneConfig#freezeAnimatedTextures}（默认 false = 保持原样；
 * 想在低帧时换帧率就打开它）。只影响客户端观感，不影响任何攻防逻辑。
 */
@Mixin(value = TextureManager.class, remap = false)
public class AnimatedTextureFreezeMixin {

    @Inject(method = "m_7673_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeAnimatedTextures(CallbackInfo ci) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("AnimatedTextureFreezeMixin#freeze")) {
                return;
            }
            if (BaneConfig.freezeAnimatedTextures || com.terminalbane.core.ClientVisualFreeze.active()) {
                com.terminalbane.core.AppliedMark.hit("AnimatedTextureFreezeMixin#freeze");
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：冻结失败就照常动画，绝不影响游戏 */ com.terminalbane.core.SilentWatch.note("mixin:AnimatedTextureFreezeMixin#1", ignored);}
    }
}
