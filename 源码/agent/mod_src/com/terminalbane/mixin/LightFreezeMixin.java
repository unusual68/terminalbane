package com.terminalbane.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 【修960】时停视觉冻结：冻结光照更新，避免时停里区块亮度跳变。 */
@Mixin(value = LevelLightEngine.class, remap = false)
public class LightFreezeMixin {

    @Inject(method = "m_7174_(Lnet/minecraft/core/BlockPos;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$checkBlock(BlockPos pos, CallbackInfo ci) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("LightFreezeMixin#terminalbane$checkBlock")) return;
            if (com.terminalbane.core.ClientVisualFreeze.active()) {
                com.terminalbane.core.AppliedMark.hit("LightFreezeMixin#terminalbane$checkBlock");
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:LightFreezeMixin#1", ignored);}
    }
}
