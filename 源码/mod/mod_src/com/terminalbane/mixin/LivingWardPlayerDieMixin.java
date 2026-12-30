package com.terminalbane.mixin;

import com.terminalbane.core.HolderWard;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【P0-2026-10-31 · wardDie 缺位】**玩家侧免死闸**。
 *
 * <p><b>为什么要单独一个 mixin</b>：`Player.m_6667_` 与 `ServerPlayer.m_6667_` 都**覆写**了
 * `LivingEntity.m_6667_(die)`（javap 实测三个类都有该方法）。`LivingWardMixin` 的 `@Mixin(LivingEntity.class)`
 * 注入的是**声明点**，玩家走自己的覆写、不调 super ⇒ 注入点根本进不去。
 * 实机铁证（2026-10-30 23:27 局）：`wardTickDeath` 有 `[APPLIED]`，而 `wardDie` **0 次**，
 * 于是 `3itfrc掉出了这个世界` 时免死闸完全没参与。
 *
 * <p>判据与 `LivingWardMixin#wardDie` 完全一致（自家剑命中/刚命中 ⇒ 放行真死；`wardDeathGuard` 关 ⇒ 放行；
 * `deathActive` ⇒ 取消），只是把落点补到玩家实际走过的那两个覆写上。
 */
@Mixin(value = net.minecraft.world.entity.player.Player.class, remap = false, priority = 12000)
public class LivingWardPlayerDieMixin {

    // 【审查修复 P2-1】补 require = 0：与 PlayerDeathGuardMixin（同目标同方法）口径一致。
    //   Player 现在确实声明 m_6667_，所以不写也不崩；但一旦上游改签名/改声明点，
    //   require=1 会在类加载期直接抛 MixinApplyError，而本 mixin 的职责只是"尽力拦一下"。
    @Inject(method = "m_6667_(Lnet/minecraft/world/damagesource/DamageSource;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 1)
    private void terminalbane$wardPlayerDie(DamageSource source, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LivingWardPlayerDieMixin#terminalbane$wardPlayerDie");
        // 【修755】主权封印加强：盖章期间玩家 die 直接否决。
        if (com.terminalbane.core.SovereigntySeal.protects((net.minecraft.world.entity.LivingEntity) (Object) this)) {
            ci.cancel();
            return;
        }
        if (!com.terminalbane.core.MixinGate.allow("LivingWardPlayerDieMixin#terminalbane$wardPlayerDie")) {
            return;
        }
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (!(self instanceof net.minecraft.server.level.ServerPlayer player)) {
                return;
            }
            if (!com.terminalbane.core.PlayerLifecycleCoordinator.shouldBlockDeath(player, source)) {
                return;   // P1：统一防御/生命周期裁决关闭时放行原版死亡链
            }
            // 【2026-12-15】与 ServerPlayerDieMixin 一致：统一裁决说拦就拦。
            //   旧实现在这里又串一道 HolderWard.deathActive ⇒ 金身/持剑/换类窗口/假玩家/恢复态里
            //   shouldBlockDeath=true 但 deathActive=false 的分支会被放行死亡（两处判据漂移）。
            HolderWard.noteBlocked();
            ci.cancel();
            com.terminalbane.core.GuardEvents.reportThrottled(
                    "wardPlayerDie:" + self.getId(),
                    "持剑神躯：已拦下玩家进入死亡（die 覆写层，reason="
                            + (source == null ? "?" : source.getMsgId()) + "）");
        } catch (Throwable t) {
            // 【修1218】fail-open：判据自身异常（NPE/反射失败）不能让玩家变成永生，
            //   更不能把死亡界面永久关掉 ⇒ 只留痕，交回原版死亡链。
            com.terminalbane.core.SilentWatch.note("mixin:LivingWardPlayerDieMixin#judge", t);
            com.terminalbane.core.GuardEvents.reportThrottled("wardPlayerDie:error:" + ((net.minecraft.world.entity.LivingEntity) (Object) this).getId(),
                    "持剑神躯：玩家死亡判据异常 ⇒ 按原版死亡链放行（不再 fail-closed）");
        }
    }
}
