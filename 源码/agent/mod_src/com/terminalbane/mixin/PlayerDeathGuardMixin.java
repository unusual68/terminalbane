package com.terminalbane.mixin;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修1039】客户端 `Player.die` 防崩（13:59:58 crash 的直接修复）。
 *
 * <p>崩溃栈：`Player.m_6667_`（Player 自己**覆写**了 die）→ `LivingEntity.m_6668_` → `m_7625_`
 * NPE（`level.getServer()==null`），由 EndlessChaosSword.attackEntity 在**客户端**调 `player.die()` 触发。
 * 旧 {@link ClientDeathGuardMixin} 只拦 `LivingEntity.m_6667_` ⇒ Player 覆写导致它根本没跑到。
 *
 * <p>这里在 `Player.m_6667_` 的 HEAD 取消客户端侧 die（含 level==null）。原版客户端从不主动调 die
 * （死亡由服务端同步），所以取消是安全的；服务端不受影响（条件只看客户端）。
 */
@Mixin(value = Player.class, remap = false)
public class PlayerDeathGuardMixin {

    @Inject(method = "m_6667_(Lnet/minecraft/world/damagesource/DamageSource;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void terminalbane$noClientPlayerDie(DamageSource source, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("PlayerDeathGuardMixin#terminalbane$noClientPlayerDie")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("PlayerDeathGuardMixin#terminalbane$noClientPlayerDie");
        try {
            Player self = (Player) (Object) this;
            if (self.level() == null || self.level().isClientSide) {
                ci.cancel();
                com.terminalbane.core.GuardEvents.reportThrottled("clientPlayerDie1039",
                        "客户端 Player.die() 被拦（第三方客户端调 die 会 NPE 崩游戏）："
                                + self.getName().getString());
            }
        } catch (Throwable ignored) { /* 允许：判据异常时放行原版语义 */ com.terminalbane.core.SilentWatch.note("mixin:PlayerDeathGuardMixin#1", ignored);}
    }
}
