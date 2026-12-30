package com.terminalbane.mixin;

import com.terminalbane.core.TimeStall;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【第32轮修122】时序删去 · 粒子冻结：蓄力时序删去期间，把粒子引擎的每 tick 更新整个停掉。
 * <p>
 * {@code ParticleEngine.tick()} 的 SRG = {@code m_107388_()}（javap + CFR 实测：
 * 方法体正是"遍历 particles 列表逐颗更新 + 处理 TrackingEmitter"）。短路它 = 世界所有粒子
 * <b>定格在空中</b>；解冻后照常继续。
 * <p>
 * 客户端懒加载：服务端永不加载 ParticleEngine ⇒ 本 mixin 只在客户端生效（不会在服务端报错）。
 */
@Mixin(value = ParticleEngine.class, remap = false)
public class ParticleFreezeMixin {

    @Inject(method = "m_107388_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeParticles(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ParticleFreezeMixin#terminalbane$freezeParticles")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ParticleFreezeMixin#terminalbane$freezeParticles");
        try {
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.PARTICLE, TimeStall.isActive())) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ParticleFreezeMixin#1", ignored);}
    }
}