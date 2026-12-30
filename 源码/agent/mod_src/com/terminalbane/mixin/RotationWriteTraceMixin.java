package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SilentWatch;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【20261222】**朝向写入取证**：本地玩家 yaw/pitch 每次真的发生变化时，把「写入那一刻的完整调用栈」
 * 交给 {@code CameraGuard} 保存（只取最近一次）。
 *
 * <p>为什么不再在告警时抓栈：{@code CameraGuard.tick} 只在 tick 末尾比对上一拍/这一拍的朝向差，
 * 真正改朝向的第三方回调或网络包早已返回 ⇒ 告警时抓到的永远只有 {@code ASMEventHandler} 自身。
 * 在这里抓「写入现场」的完整栈，告警时直接打印它，才能看到是谁改的（例如第三方 util / 传送包处理器）。</p>
 *
 * <p>只对本地玩家生效（引用比较），只读不改行为；仅 client 列表注册。</p>
 */
@Mixin(value = net.minecraft.world.entity.Entity.class, remap = false)
public class RotationWriteTraceMixin {

    @Inject(method = "m_146922_(F)V", at = @At("HEAD"), remap = false)
    private void terminalbane$traceYawWrite(float yaw, CallbackInfo ci) {
        if (!MixinGate.allow("RotationWriteTraceMixin#terminalbane$traceYawWrite")) {
            return;
        }
        AppliedMark.hit("RotationWriteTraceMixin#terminalbane$traceYawWrite");
        try {
            com.terminalbane.client.CameraGuard.noteRotationWrite(this, true, yaw);
        } catch (Throwable ignored) {
            SilentWatch.note("mixin:RotationWriteTraceMixin#yaw", ignored);
        }
    }

    @Inject(method = "m_146926_(F)V", at = @At("HEAD"), remap = false)
    private void terminalbane$tracePitchWrite(float pitch, CallbackInfo ci) {
        if (!MixinGate.allow("RotationWriteTraceMixin#terminalbane$tracePitchWrite")) {
            return;
        }
        AppliedMark.hit("RotationWriteTraceMixin#terminalbane$tracePitchWrite");
        try {
            com.terminalbane.client.CameraGuard.noteRotationWrite(this, false, pitch);
        } catch (Throwable ignored) {
            SilentWatch.note("mixin:RotationWriteTraceMixin#pitch", ignored);
        }
    }
}
