package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SilentWatch;
import net.minecraft.util.ThreadingDetector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【2026-12-19 · 通用做法】屏蔽 {@link ThreadingDetector} 的并发自检。
 *
 * <p>外部模组 的 {@code 外部核心模组} 用 CLEAR 模式把 {@code ThreadingDetector.checkAndLock/checkAndUnlock}
 * （SRG：{@code m_199416_/m_199422_}）清成空方法；我方在 mod 侧用 Mixin HEAD cancel 等价实现。
 * 这与已有 {@code RngHandAudit} 记录的现场问题对应：共享 RandomSource 被并发使用时
 * ThreadingDetector 抛异常，导致攻击包被服务端丢弃（实战表现为“打不动”）。</p>
 */
@Mixin(value = ThreadingDetector.class, remap = false)
public class ThreadingDetectorGuardMixin {

    @Inject(method = "m_199416_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$skipCheckAndLock(CallbackInfo ci) {
        if (!MixinGate.allow("ThreadingDetectorGuardMixin#checkAndLock")) {
            return;
        }
        try {
            AppliedMark.hit("ThreadingDetectorGuardMixin#checkAndLock");
            ci.cancel();
        } catch (Throwable t) {
            SilentWatch.note("mixin:ThreadingDetectorGuardMixin#1", t);
        }
    }

    @Inject(method = "m_199422_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$skipCheckAndUnlock(CallbackInfo ci) {
        if (!MixinGate.allow("ThreadingDetectorGuardMixin#checkAndUnlock")) {
            return;
        }
        try {
            AppliedMark.hit("ThreadingDetectorGuardMixin#checkAndUnlock");
            ci.cancel();
        } catch (Throwable t) {
            SilentWatch.note("mixin:ThreadingDetectorGuardMixin#2", t);
        }
    }
}
