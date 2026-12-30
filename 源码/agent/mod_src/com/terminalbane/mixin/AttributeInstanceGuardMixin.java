package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.AttributeWard;
import com.terminalbane.core.MixinGate;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修735】**MAX_HEALTH base 写入口闸**：只拦我方向守卫登记过的属性实例。
 *
 * <p>对手（外部模组 的 {@code EntityKillerHelp}）在攻击链里直接
 * {@code getAttribute(MAX_HEALTH).setBaseValue(0.0)}；base=0 之后原版
 * {@code setHealth(x)} 会被 {@code clamp(0, getMaxHealth())} 夹回 0，
 * 血量永远恢复不了。守卫只拦“非有限 / 低于下限”的写，我方 {@code Reentry} 放行。
 */
@Mixin(value = AttributeInstance.class, remap = false)
public class AttributeInstanceGuardMixin {

    @Inject(method = "m_22100_(D)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardBase(double value, CallbackInfo ci) {
        if (!MixinGate.allow("AttributeInstanceGuardMixin#guardBase")) {
            return;
        }
        AppliedMark.hit("AttributeInstanceGuardMixin#guardBase");
        try {
            if (AttributeWard.blocked(this, value)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：守卫判定异常时放行原逻辑（宁漏勿误伤） */ com.terminalbane.core.SilentWatch.note("mixin:AttributeInstanceGuardMixin#1", ignored);}
    }
}
