package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修919】**客户端换类血闸（行为钩子）**：替换原来"点名 DeathLocalPlayer"的 mixin。
 *
 * <p>判据：客户端实例的**实际类不是 {@code LocalPlayer}**（说明它被换成了死亡假类）⇒
 * 取消它的 {@code tick()}，避免"客户端 0 血出死亡界面、服务端还是满血"的错觉。
 * 正常 `LocalPlayer` 一行不碰。
 */
@Mixin(value = LocalPlayer.class, remap = false)
public class SwappedLocalPlayerHealthMixin {

    @Inject(method = "m_8119_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardSwappedTick(CallbackInfo ci) {
        AppliedMark.hit("SwappedLocalPlayerHealthMixin#terminalbane$guardSwappedHealth");
        if (!MixinGate.allow("SwappedLocalPlayerHealthMixin#terminalbane$guardSwappedHealth")) {
            return;
        }
        try {
            LocalPlayer self = (LocalPlayer) (Object) this;
            // 客户端实例被换成死亡假类 ⇒ 取消它的 tick（死亡界面/假血都由它驱动）
            if (self.getClass() != LocalPlayer.class) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:SwappedLocalPlayerHealthMixin#1", ignored);}
    }
}
