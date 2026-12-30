package com.terminalbane.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修970】**攻击空世界闸**：目标实体的 {@code level()} 为 null 时，取消 {@code Player.attack}。
 *
 * <h2>为什么必须挡（2026-11-27 17:58 实机崩溃）</h2>
 * <pre>
 * java.lang.NullPointerException: Cannot invoke "MinecraftServer.m_278653_()" because the return value
 * of "net.minecraft.world.level.Level.m_7654_()" is null
 *   at net.minecraft.world.entity.LivingEntity.m_7625_(LivingEntity.java:1404)
 *   at net.minecraft.world.entity.LivingEntity.m_6668_(LivingEntity.java:1368)
 *   at net.minecraft.world.entity.player.Player.m_6667_(Player.java:590)
 *   at EndlessChaosSword.attackEntity(EndlessChaosSword.java:155)
 * </pre>
 * 含义：那把剑在 {@code onLeftClickEntity} 里直接 {@code player.attack(entity)}，
 * 而 {@code entity.level()} 已经是 null —— 实体**已经被摘出世界**，可对象仍然握在剑的手里
 * （我方清场/摘表之后，对手的引用还活着）。原版 {@code attack} 第一件事就是
 * {@code setLastHurtMob} → {@code level().getServer()} ⇒ 当场 NPE，**客户端直接崩**。
 *
 * <h2>边界（只做减法）</h2>
 * 只在 {@code target.level() == null} 时取消；正常实体一律放行，不改任何数值与判定。
 * 取消发生在 {@code ForgeHooks.onPlayerAttackTarget} **之前**，所以对手的 onLeftClickEntity 副作用也一并止住。
 */
@Mixin(value = net.minecraft.world.entity.player.Player.class, remap = false, priority = 12000)
public class PlayerAttackGuardMixin {

    @Inject(method = "m_5706_(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardAttackOnDetached(Entity target, CallbackInfo ci) {
        try {
            if (target == null) {
                return;
            }
            net.minecraft.world.level.Level lv = target.level();
            if (lv != null) {
                return;
            }
            if (!com.terminalbane.core.MixinGate.allow("PlayerAttackGuardMixin#terminalbane$guardAttackOnDetached")) {
                return;
            }
            com.terminalbane.core.AppliedMark.hit("PlayerAttackGuardMixin#terminalbane$guardAttackOnDetached");
            com.terminalbane.core.GuardEvents.reportThrottled("attackDetached:" + target.getId(),
                    "[修970 攻击空世界闸] 目标 level 为空 ⇒ 取消 Player.attack（不取消就是 NPE 崩客户端）"
                            + "｜class=" + target.getClass().getName()
                            + "｜removed=" + target.isRemoved());
            ci.cancel();
        } catch (Throwable ignored) { /* 允许：闸门自身异常绝不阻断攻击 */ com.terminalbane.core.SilentWatch.note("mixin:PlayerAttackGuardMixin#1", ignored);}
    }
}
