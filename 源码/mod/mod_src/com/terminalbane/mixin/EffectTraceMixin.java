package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【车45DE · 修577】<b>效果写取证</b>（观测；不改行为）。
 *
 * <p>注入 {@code LivingEntity.addEffect} 的两个重载（SRG {@code m_7292_} / {@code m_147207_}）HEAD：
 * 节流采样 + 第三方判定 ⇒ 记 {@code [车45DE 写入者取证] 效果写：addEffect=… dur=…｜写入者=…}。
 * 开关 {@code writerTrace}。
 */
@Mixin(value = net.minecraft.world.entity.LivingEntity.class, remap = false)
public class EffectTraceMixin {

    @Inject(method = "m_7292_", at = @At("HEAD"), remap = false)
    private void terminalbane$traceAddEffect1(net.minecraft.world.effect.MobEffectInstance inst, CallbackInfoReturnable<Boolean> cir) {
        note(inst);
    }

    @Inject(method = "m_147207_", at = @At("HEAD"), remap = false)
    private void terminalbane$traceAddEffect2(net.minecraft.world.effect.MobEffectInstance inst, net.minecraft.world.entity.Entity source, CallbackInfoReturnable<Boolean> cir) {
        note(inst);
    }

    private static void note(net.minecraft.world.effect.MobEffectInstance inst) {
        try {
            if (com.terminalbane.core.TracePoint.sample("mark:effect", 60000L)) {
                com.terminalbane.core.AppliedMark.hit("EffectTraceMixin#terminalbane$traceAddEffect");
            }
            String eff = "?";
            int dur = -1;
            try {
                eff = String.valueOf(inst.getEffect());
                dur = inst.getDuration();
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EffectTraceMixin#1", ignored);}
            com.terminalbane.core.TracePoint.noteThirdParty("效果写", "addEffect=" + eff + " dur=" + dur,
                    "effect", 2000L, com.terminalbane.core.TracePoint.EFFECT);
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EffectTraceMixin#2", ignored);}
    }
}