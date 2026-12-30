package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.ClassSwapGuard;
import com.terminalbane.core.EntityRole;
import com.terminalbane.core.MixinGate;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修919】**换类 tick 闸（行为钩子）**：替换掉原来"点名对手 DeathServerPlayer"的 mixin。
 *
 * <p>判据与厂商无关：只要这个 `ServerPlayer` 实例**处在换类窗口内**（{@link ClassSwapGuard}
 * 检测到类/实例被替换的 500ms 内），就取消它的 `tick()` —— 对手正是靠这个 tick 把
 * `removalReason=DISCARDED` 与死亡态再写一遍。
 *
 * <p>我方假人、真玩家正常类不受影响（窗口外一律放行）。
 */
@Mixin(value = ServerPlayer.class, remap = false)
public class SwappedServerPlayerTickGuardMixin {

    @Inject(method = "m_8119_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardSwappedTick(CallbackInfo ci) {
        AppliedMark.hit("SwappedServerPlayerTickGuardMixin#terminalbane$guardSwappedTick");
        if (!MixinGate.allow("SwappedServerPlayerTickGuardMixin#terminalbane$guardSwappedTick")) {
            return;
        }
        try {
            ServerPlayer self = (ServerPlayer) (Object) this;
            if (EntityRole.isOurs(self)) {
                return;
            }
            if (ClassSwapGuard.inSwapWindow(self)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:SwappedServerPlayerTickGuardMixin#1", ignored);}
    }
}
