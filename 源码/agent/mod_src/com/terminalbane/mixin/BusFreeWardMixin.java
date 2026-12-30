package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.BusFreeWard;
import com.terminalbane.core.MixinGate;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 【P0-2026-12-22】免伤主路径脱钩 Forge 事件总线：LivingEntity 侧。
 *
 * <p>把 {@code LivingEntity.hurt} 里的 {@code ForgeHooks.onLivingAttack} 与
 * {@code actuallyHurt} 里的 {@code ForgeHooks.onLivingHurt/onLivingDamage} 重定向到
 * {@link BusFreeWard#forgeOnLivingAttack}/{@link BusFreeWard#forgeOnLivingHurt}/
 * {@link BusFreeWard#forgeOnLivingDamage}：先照常调用真 ForgeHooks（总线活着时行为不变），
 * 没有我方监听器处理时按 BaneGuard 同口径兜底。
 *
 * <p>玩家分支在 {@code Player} 覆盖的同名方法里（见 {@link BusFreeWardPlayerMixin}）。
 * 每个注入点接 {@code MixinGate}，失败方向放行。
 */
@Mixin(value = LivingEntity.class, remap = false, priority = 900)
public class BusFreeWardMixin {

    @Redirect(method = "m_6469_(Lnet/minecraft/world/damagesource/DamageSource;F)Z",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraftforge/common/ForgeHooks;onLivingAttack(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;F)Z"),
            remap = false, require = 0)
    private boolean terminalbane$freeAttack(LivingEntity entity, DamageSource source, float amount) {
        if (!MixinGate.allow("BusFreeWardMixin#terminalbane$freeAttack")) {
            return net.minecraftforge.common.ForgeHooks.onLivingAttack(entity, source, amount);
        }
        AppliedMark.hit("BusFreeWardMixin#terminalbane$freeAttack");
        return BusFreeWard.forgeOnLivingAttack(entity, source, amount);
    }

    @Redirect(method = "m_6475_(Lnet/minecraft/world/damagesource/DamageSource;F)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraftforge/common/ForgeHooks;onLivingHurt(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;F)F"),
            remap = false, require = 0)
    private float terminalbane$freeHurt(LivingEntity entity, DamageSource source, float amount) {
        if (!MixinGate.allow("BusFreeWardMixin#terminalbane$freeHurt")) {
            return net.minecraftforge.common.ForgeHooks.onLivingHurt(entity, source, amount);
        }
        AppliedMark.hit("BusFreeWardMixin#terminalbane$freeHurt");
        return BusFreeWard.forgeOnLivingHurt(entity, source, amount);
    }

    @Redirect(method = "m_6475_(Lnet/minecraft/world/damagesource/DamageSource;F)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraftforge/common/ForgeHooks;onLivingDamage(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;F)F"),
            remap = false, require = 0)
    private float terminalbane$freeDamage(LivingEntity entity, DamageSource source, float amount) {
        if (!MixinGate.allow("BusFreeWardMixin#terminalbane$freeDamage")) {
            return net.minecraftforge.common.ForgeHooks.onLivingDamage(entity, source, amount);
        }
        AppliedMark.hit("BusFreeWardMixin#terminalbane$freeDamage");
        return BusFreeWard.forgeOnLivingDamage(entity, source, amount);
    }
}
