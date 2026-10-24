package com.terminalbane.mixin;

import com.terminalbane.core.HealthTakeover;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【CR85x3 · 2026-10-24】血量**读写接管**（单一真值源）的实体 API 边界。
 *
 * <p>评审方案的修正版：读=取表、写=进表+取消；另外**必须**一并接管
 * {@code isAlive / isDeadOrDying}，否则：
 * <ul>
 *   <li>目标自己的 {@code isDeadOrDying} 只看它自己的存储 ⇒ 表里 0 也不会进死亡倒计时；</li>
 *   <li>目标自己的 {@code isAlive} 在 0 血时为 false ⇒ 很多 mod 的 tick 第一行就 return，
 *       baseTick 的 deathTime 永远不涨（pig2 就是这么卡住的）。</li>
 * </ul>
 * 接管期间：{@code isAlive = !isRemoved()}（让它照常 tick），
 * {@code isDeadOrDying = 表 ≤ 0}（让原版 tickDeath 走满 20 tick 后移除）。
 *
 * <p>只在服务端、{@code healthTakeover} 打开、实体已登记时生效，其余 fail-open；
 * 五个 handler 都过 {@code MixinGate}（safeMode / 单项关闭即时生效）。
 */
@Mixin(value = LivingEntity.class, remap = false, priority = 3000)
public abstract class LivingEntityHealthTakeoverMixin {

    @Inject(method = "m_21223_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$takeoverGetHealth(CallbackInfoReturnable<Float> cir) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("LivingEntityHealthTakeoverMixin#terminalbane$takeoverGetHealth")) {
                return;
            }
            Float v = HealthTakeover.read((LivingEntity) (Object) this);
            if (v != null) {
                cir.setReturnValue(v);
            }
        } catch (Throwable ignored) {
            /* 允许：接管失败就走原逻辑 */
        }
    }

    @Inject(method = "m_21153_(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$takeoverSetHealth(float value, CallbackInfo ci) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("LivingEntityHealthTakeoverMixin#terminalbane$takeoverSetHealth")) {
                return;
            }
            if (HealthTakeover.write((LivingEntity) (Object) this, value)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            /* 允许：接管失败就走原逻辑 */
        }
    }

    @Inject(method = "m_5634_(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$takeoverHeal(float amount, CallbackInfo ci) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("LivingEntityHealthTakeoverMixin#terminalbane$takeoverHeal")) {
                return;
            }
            if (HealthTakeover.active((LivingEntity) (Object) this)) {
                ci.cancel(); // 接管期间禁止自愈把表里的值抬回去
            }
        } catch (Throwable ignored) {
            /* 允许：取消失败就走原逻辑 */
        }
    }

    @Inject(method = "m_6084_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$takeoverIsAlive(CallbackInfoReturnable<Boolean> cir) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("LivingEntityHealthTakeoverMixin#terminalbane$takeoverIsAlive")) {
                return;
            }
            LivingEntity self = (LivingEntity) (Object) this;
            if (HealthTakeover.active(self)) {
                cir.setReturnValue(Boolean.valueOf(!self.isRemoved()));
            }
        } catch (Throwable ignored) {
            /* 允许：接管失败就走原逻辑 */
        }
    }

    @Inject(method = "m_21224_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$takeoverIsDeadOrDying(CallbackInfoReturnable<Boolean> cir) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("LivingEntityHealthTakeoverMixin#terminalbane$takeoverIsDeadOrDying")) {
                return;
            }
            LivingEntity self = (LivingEntity) (Object) this;
            Float v = HealthTakeover.read(self);
            if (v != null) {
                cir.setReturnValue(Boolean.valueOf(v.floatValue() <= 0.0F));
            }
        } catch (Throwable ignored) {
            /* 允许：接管失败就走原逻辑 */
        }
    }
}
