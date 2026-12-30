package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【车45DN · 修584】<b>伤害链取证</b>（观测；不改行为）——P2 观测面扩到 8 点的第 6/7 点。
 *
 * <p>挂在 {@code LivingEntity#hurt}（SRG {@code m_6469_}，"谁在打"）与
 * {@code LivingEntity#setHealth}（SRG {@code m_21153_}，"谁在改血"）的 HEAD：
 * 2s 节流 × 仅第三方才记 {@code [车45DE 写入者取证] 伤害/改血：…｜写入者=类#方法:行}。
 * 开关 {@code writerTrace}；默认每 60s 打一次 AppliedMark 代表本 mixin 真跑过。
 */
@Mixin(value = net.minecraft.world.entity.LivingEntity.class, remap = false)
public class DamageTraceMixin {

    @Inject(method = "m_6469_(Lnet/minecraft/world/damagesource/DamageSource;F)Z",
            at = @At("HEAD"), remap = false)
    private void terminalbane$traceHurt(net.minecraft.world.damagesource.DamageSource source, float amount,
                                        CallbackInfoReturnable<Boolean> cir) {
        try {
            if (com.terminalbane.core.TracePoint.sample("mark:dmg", 60000L)) {
                com.terminalbane.core.AppliedMark.hit("DamageTraceMixin#terminalbane$traceHurt");
            }
            String src = "?";
            try {
                String s = String.valueOf(source);
                src = s.length() > 100 ? s.substring(0, 100) : s;
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:DamageTraceMixin#1", ignored);}
            com.terminalbane.core.TracePoint.noteThirdParty("伤害",
                    "hurt=" + src + " amount=" + amount,
                    "dmg", 2000L, com.terminalbane.core.TracePoint.DAMAGE);
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:DamageTraceMixin#2", ignored);}
    }

    @Inject(method = "m_21153_(F)V", at = @At("HEAD"), remap = false)
    private void terminalbane$traceSetHealth(float value, CallbackInfo ci) {
        try {
            if (com.terminalbane.core.TracePoint.sample("mark:shealth", 60000L)) {
                com.terminalbane.core.AppliedMark.hit("DamageTraceMixin#terminalbane$traceSetHealth");
            }
            com.terminalbane.core.TracePoint.noteThirdParty("改血",
                    "setHealth=" + value,
                    "shealth", 2000L, com.terminalbane.core.TracePoint.DAMAGE);
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:DamageTraceMixin#3", ignored);}
    }
}