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
        if (!com.terminalbane.core.MixinGate.allow("ServerLevelFreezeMixin#terminalbane$freezeTime")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ServerLevelFreezeMixin#terminalbane$freezeTime");
        try {
            ServerLevel self = (ServerLevel) (Object) this;
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.SERVER_LEVEL, TimeStall.isActive(self))) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerLevelFreezeMixin#1", ignored);}
    }

    /**
     * 【修1025 · M3】维护"当前正在 tick 的维度" ThreadLocal：
     * {@code ServerLevel.tick}（SRG m_8793_）HEAD 登记 / TAIL 清理，供 {@code ChunkLoadFreezeMixin}
     * 与 {@code TickFreezeMixin} 判维度（它们自己拿不到 level 引用）。
     */
    /** 【20261223 · 参考 某剑类模组】自定义刷怪器（幻翼/猫/巡逻队/村庄围攻等）在时停维度暂停。 */
    @Inject(method = "m_8799_(ZZ)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeCustomSpawners(boolean spawnEnemies, boolean spawnFriendlies, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ServerLevelFreezeMixin#terminalbane$freezeCustomSpawners")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ServerLevelFreezeMixin#terminalbane$freezeCustomSpawners");
        try {
            ServerLevel self = (ServerLevel) (Object) this;
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.NATURAL_SPAWN,
                    com.terminalbane.core.TimeStall.isActive(self))) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:ServerLevelFreezeMixin#customSpawners", ignored);
        }
    }

    @Inject(method = "m_8793_(Ljava/util/function/BooleanSupplier;)V", at = @At("HEAD"), remap = false)
    private void terminalbane$markTickingLevel(java.util.function.BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        try {
            TimeStall.markTickingLevel((ServerLevel) (Object) this);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ServerLevelFreezeMixin.markTickingLevel", t);
        }
    }

    /** 【修1025 · M3】离开 ServerLevel.tick 时清理维度 ThreadLocal（TAIL；异常路径下一 tick HEAD 覆盖）。 */
    @Inject(method = "m_8793_(Ljava/util/function/BooleanSupplier;)V", at = @At("TAIL"), remap = false)
    private void terminalbane$clearTickingLevel(java.util.function.BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        try {
            TimeStall.clearTickingLevel();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ServerLevelFreezeMixin.clearTickingLevel", t);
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
        } catch (Throwable ignored) { /* 允许：平台驱动失败不影响世界 tick */ com.terminalbane.core.SilentWatch.note("mixin:ServerLevelFreezeMixin#2", ignored);}
    }

    @Inject(method = "m_184096_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeWeather(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ServerLevelFreezeMixin#terminalbane$freezeWeather")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ServerLevelFreezeMixin#terminalbane$freezeWeather");
        try {
            ServerLevel self = (ServerLevel) (Object) this;
            if (TimeStall.isActive(self)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerLevelFreezeMixin#3", ignored);}
    }
}
