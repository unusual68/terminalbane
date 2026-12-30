package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.BusFreeWard;
import com.terminalbane.core.MixinGate;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 【P0-2026-12-22】免伤主路径脱钩 Forge 事件总线：Player 侧。
 *
 * <p>{@code Player} 覆盖了 {@code hurt}（{@code m_6469_}）与 {@code actuallyHurt}（{@code m_6475_}），
 * 分别调用 {@code ForgeHooks.onPlayerAttack} 与 {@code ForgeHooks.onLivingHurt/onLivingDamage}
 * （LivingAttackEvent 对玩家走的是 onPlayerAttack）。这里把三个调用重定向到
 * {@link BusFreeWard}：总线活着时照旧由 BaneGuard 监听器裁决，总线被换/监听器被摘时按同口径兜底。
 *
 * <p>每个注入点接 {@code MixinGate}，失败方向放行。
 */
@Mixin(value = Player.class, remap = false, priority = 900)
public class BusFreeWardPlayerMixin {

    @Redirect(method = "m_6469_(Lnet/minecraft/world/damagesource/DamageSource;F)Z",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraftforge/common/ForgeHooks;onPlayerAttack(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;F)Z"),
            remap = false, require = 0)
    private boolean terminalbane$freePlayerAttack(LivingEntity entity, DamageSource source, float amount) {
        if (!MixinGate.allow("BusFreeWardPlayerMixin#terminalbane$freePlayerAttack")) {
            return net.minecraftforge.common.ForgeHooks.onPlayerAttack(entity, source, amount);
        }
        AppliedMark.hit("BusFreeWardPlayerMixin#terminalbane$freePlayerAttack");
        return BusFreeWard.forgeOnPlayerAttack(entity, source, amount);
    }

    @Redirect(method = "m_6475_(Lnet/minecraft/world/damagesource/DamageSource;F)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraftforge/common/ForgeHooks;onLivingHurt(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;F)F"),
            remap = false, require = 0)
    private float terminalbane$freePlayerHurt(LivingEntity entity, DamageSource source, float amount) {
        if (!MixinGate.allow("BusFreeWardPlayerMixin#terminalbane$freePlayerHurt")) {
            return net.minecraftforge.common.ForgeHooks.onLivingHurt(entity, source, amount);
        }
        AppliedMark.hit("BusFreeWardPlayerMixin#terminalbane$freePlayerHurt");
        return BusFreeWard.forgeOnLivingHurt(entity, source, amount);
    }

    @Redirect(method = "m_6475_(Lnet/minecraft/world/damagesource/DamageSource;F)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraftforge/common/ForgeHooks;onLivingDamage(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;F)F"),
            remap = false, require = 0)
    private float terminalbane$freePlayerDamage(LivingEntity entity, DamageSource source, float amount) {
        if (!MixinGate.allow("BusFreeWardPlayerMixin#terminalbane$freePlayerDamage")) {
            return net.minecraftforge.common.ForgeHooks.onLivingDamage(entity, source, amount);
        }
        AppliedMark.hit("BusFreeWardPlayerMixin#terminalbane$freePlayerDamage");
        return BusFreeWard.forgeOnLivingDamage(entity, source, amount);
    }
}
