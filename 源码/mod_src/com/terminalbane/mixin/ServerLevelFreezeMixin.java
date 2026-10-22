package com.terminalbane.mixin;

import com.terminalbane.core.TimeStall;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【第32轮修125】时序删去 · 世界时钟冻结：
 * <ul>
 *   <li>短路 {@code ServerLevel.tickTime}（SRG {@code m_8809_()}）——昼夜不再推进；</li>
 *   <li>短路 {@code ServerLevel.advanceWeatherCycle}（SRG {@code m_184096_()}）——天气不再变化。</li>
 * </ul>
 */
@Mixin(value = ServerLevel.class, remap = false)
public class ServerLevelFreezeMixin {

    @Inject(method = "m_8809_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeTime(CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("ServerLevelFreezeMixin#terminalbane$freezeTime");
        try {
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.SERVER_LEVEL, TimeStall.isActive())) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修 · 2026-10-20】用 mixin 硬驱动虚空平台/区块追踪：不依赖 Forge 事件总线（本局 EntityPurge 的
     *  ServerTickEvent 没把 VoidPlatformGuard.tick 跑起来，导致登录后 per-player 追踪一次都没执行）。 */
    @Inject(method = "m_8793_(Ljava/util/function/BooleanSupplier;)V", at = @At("TAIL"), remap = false)
    private void terminalbane$driveVoidPlatform(java.util.function.BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        try {
            ServerLevel self = (ServerLevel) (Object) this;
            if (self.getServer() != null) {
                com.terminalbane.core.VoidPlatformGuard.tick(self.getServer());
            }
        } catch (Throwable ignored) {
            /* 允许：平台驱动失败不影响世界 tick */
        }
    }

    @Inject(method = "m_184096_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeWeather(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ServerLevelFreezeMixin#terminalbane$freezeWeather")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ServerLevelFreezeMixin#terminalbane$freezeWeather");
        try {
            if (TimeStall.isActive()) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
