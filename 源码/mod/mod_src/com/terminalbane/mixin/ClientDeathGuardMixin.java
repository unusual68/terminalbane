package com.terminalbane.mixin;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修832】客户端侧禁止执行 {@code die()}（崩溃实录 2026-11-24 19:43）。
 *
 * <p>崩溃栈：
 * <pre>
 *   Player.die (Player.java:590)
 *     ← LivingEntity.die → LivingEntity.m_7625_   ← NPE：level.getServer() 为 null
 *       ← EndlessChaosSword.attackEntity(:155)     ← 第三方剑在**客户端**命中就调 die
 *         ← MultiPlayerGameMode ← Render thread
 * </pre>
 *
 * <p>根因：客户端 level 没有 server，任何在客户端调 {@code die()} 的第三方代码都会 NPE 崩游戏。
 * 原版客户端**从不**主动调 die（死亡由服务端同步血量/`deathTime`），所以这里直接取消是安全的。
 *
 * <p>为什么不是"针对无尽混沌打补丁"：任何 mod 在客户端命中时调 die 都会炸，
 * 拦在 {@code LivingEntity.die} 的 HEAD 一次覆盖全部。
 */
@Mixin(value = LivingEntity.class, remap = false)
public class ClientDeathGuardMixin {

    @Inject(method = "m_6667_(Lnet/minecraft/world/damagesource/DamageSource;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$noClientDie(DamageSource source, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ClientDeathGuardMixin#terminalbane$noClientDie")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ClientDeathGuardMixin#terminalbane$noClientDie");
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            // 【修1039】level==null 也当客户端拦下（第三方在客户端 die ⇒ level.getServer() 必 NPE）
            if (self.level() == null || self.level().isClientSide) {
                ci.cancel();
                com.terminalbane.core.GuardEvents.reportThrottled("clientDie",
                        "客户端侧 die() 被拦（防第三方在客户端执行死亡逻辑 NPE）："
                                + self.getName().getString());
            }
        } catch (Throwable ignored) { /* 允许：判据异常时放行原版语义 */ com.terminalbane.core.SilentWatch.note("mixin:ClientDeathGuardMixin#1", ignored);}
    }

    /**
     * 【修1039】崩溃栈下一层：{@code LivingEntity.m_6668_}（dropAllDeathLoot）。
     * <p>13:59:58 崩溃栈：Player.m_6667_ → LivingEntity.m_6668_ → m_7625_（dropFromLootTable）NPE
     * （客户端 level.getServer()==null）。即使 die 入口被别处绕过，这一层也在客户端直接取消，
     * 保证第三方（EndlessChaosSword 等）在客户端调 die 不再 NPE。
     */
    @Inject(method = "m_6668_(Lnet/minecraft/world/damagesource/DamageSource;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void terminalbane$noClientDropLoot(DamageSource source, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ClientDeathGuardMixin#terminalbane$noClientDropLoot")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ClientDeathGuardMixin#terminalbane$noClientDropLoot");
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (self.level() == null || self.level().isClientSide) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：判据异常时放行原版语义 */ com.terminalbane.core.SilentWatch.note("mixin:ClientDeathGuardMixin#2", ignored);}
    }
}
