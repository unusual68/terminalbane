package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 粒子屏蔽（第31轮修11；**第31轮修21 修正注入目标**）：注入 {@code ParticleEngine.createParticle}。
 * <p>
 * ⚠️ 修21 修掉的 bug：原来写的是 mojmap 签名
 * {@code m_6966_(ParticleOptions, ClientLevel, DDDDDD)Particle} ——
 * 而 1.20.1 **生产环境（SRG）** 里真正的入口是
 * {@code m_107370_(ParticleOptions, DDDDDD)Particle}（**没有 ClientLevel 参数**，level 是实例字段）。
 * 名字对不上 → 注入被 mixin 静默丢弃（配置里 defaultRequire:0）→ 这个开关一直是死的。
 * <p>
 * 开关打开（{@link BaneConfig#blockParticles}）时 → 返回 {@code null}（这次粒子不生成）。
 * 默认关闭（会影响所有视觉效果，包括原版火焰 / 水花），需要「攻击粒子效果」时再打开。
 */
@Mixin(value = ParticleEngine.class, remap = false)
public class ParticleGuardMixin {

    @Inject(method = "m_107370_(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)Lnet/minecraft/client/particle/Particle;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardParticle(ParticleOptions options,
                                            double x, double y, double z,
                                            double vx, double vy, double vz,
                                            CallbackInfoReturnable<Particle> cir) {
                                                if (!com.terminalbane.core.MixinGate.allow("ParticleGuardMixin#terminalbane$guardParticle")) {
                                                    return;
                                                }
        com.terminalbane.core.AppliedMark.hit("ParticleGuardMixin#terminalbane$guardParticle");
        try {
            if (BaneConfig.blockParticles) {
                cir.setReturnValue(null);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ParticleGuardMixin#1", ignored);}
    }
}
