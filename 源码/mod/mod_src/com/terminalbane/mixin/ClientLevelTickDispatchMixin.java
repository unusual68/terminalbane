package com.terminalbane.mixin;

import com.terminalbane.core.TimeStall;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 【P0-2026-10-30】客户端侧同一分发点：客户端也要停（动画/位移观感一致）。 */
@Mixin(value = ClientLevel.class, remap = false)
public class ClientLevelTickDispatchMixin {

    @Inject(method = "m_104639_(Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$stallDispatchClient(Entity entity, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ClientLevelTickDispatchMixin#terminalbane$stallDispatchClient")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ClientLevelTickDispatchMixin#terminalbane$stallDispatchClient");
        try {
            if (entity == null) {
                return;
            }
            // 【20261223】不再无条件跳过玩家：owner 由 TimeStall.isFrozen 排除；其它玩家是否冻由 swordStallFreezePlayers 决定。
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.ENTITY_TICK,
                    TimeStall.isFrozen(entity))) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：冻结判据失败时放行 */ com.terminalbane.core.SilentWatch.note("mixin:ClientLevelTickDispatchMixin#1", ignored);}
    }

    /** 【20261223 · 参考 某剑类模组】客户端时间/天空：时停期 tickTime 暂停。 */
    @Inject(method = "m_104826_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$stallClientTime(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ClientLevelTickDispatchMixin#terminalbane$stallClientTime")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ClientLevelTickDispatchMixin#terminalbane$stallClientTime");
        try {
            net.minecraft.client.multiplayer.ClientLevel self = (net.minecraft.client.multiplayer.ClientLevel) (Object) this;
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.SERVER_LEVEL,
                    TimeStall.isActive(self))) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:ClientLevelTickDispatchMixin#time", ignored);
        }
    }

    /** 【20261223】服务端下发的世界时间在时停期不推进（只挡“变新”的 setGameTime，回退/同步仍放行）。 */
    @Inject(method = "m_104637_(J)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$stallClientGameTime(long gameTime, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ClientLevelTickDispatchMixin#terminalbane$stallClientGameTime")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ClientLevelTickDispatchMixin#terminalbane$stallClientGameTime");
        try {
            net.minecraft.client.multiplayer.ClientLevel self = (net.minecraft.client.multiplayer.ClientLevel) (Object) this;
            if (TimeStall.isActive(self) && gameTime > self.getGameTime()) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:ClientLevelTickDispatchMixin#gameTime", ignored);
        }
    }

    /** 【20261223】客户端随机环境动画（火把烟/水花/雨滴等）在时停期暂停。 */
    @Inject(method = "m_104784_(III)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$stallClientAnimateTick(int x, int y, int z, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ClientLevelTickDispatchMixin#terminalbane$stallClientAnimateTick")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ClientLevelTickDispatchMixin#terminalbane$stallClientAnimateTick");
        try {
            net.minecraft.client.multiplayer.ClientLevel self = (net.minecraft.client.multiplayer.ClientLevel) (Object) this;
            if (TimeStall.isActive(self)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:ClientLevelTickDispatchMixin#animate", ignored);
        }
    }
}
