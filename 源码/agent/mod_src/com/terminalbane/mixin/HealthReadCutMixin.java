package com.terminalbane.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修851】**改血深度：读取层截断**（只对"钉住目标"生效）。
 *
 * <p>已有三层是"往字段里写 0"，但如果目标自己在 {@code getHealth()} 里做手脚
 * （返回 max(真实值, 1)、读自己的 Map/AES/堆外缓冲），写字段就被它盖住。
 * 这里直接在**读取出口**改成 0，让它自己的读取逻辑失效。
 *
 * <p>两个插桩：
 * <ul>
 *   <li>{@code m_21223_}（{@code getHealth}）：钉住 ⇒ 返回 {@code 0.0F}；</li>
 *   <li>{@code m_21224_}（{@code isDeadOrDying}）：钉住 ⇒ 返回 {@code true}（死亡逻辑改写，
 *       让依赖这个判据的分支直接走"已死"路径）。</li>
 * </ul>
 *
 * <p><b>只对 {@link com.terminalbane.core.HealthTakeover#pinned} 命中的目标生效</b>——
 * 不钉的实体（包括我方玩家）读取行为完全不变。
 *
 * <p>与 {@code LivingSemanticsMixin}（我方防御：让对手读我方时看到"活着"）**作用对象不重叠**：
 * 那个管我方玩家，这个管被钉的攻击目标。
 */
@Mixin(value = LivingEntity.class, remap = false)
public class HealthReadCutMixin {

    @Inject(method = "m_21223_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$cutGetHealth(CallbackInfoReturnable<Float> cir) {
        if (!com.terminalbane.core.MixinGate.allow("HealthReadCutMixin#terminalbane$cutGetHealth")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("HealthReadCutMixin#terminalbane$cutGetHealth");
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            // 【2026-12-14】剑御靶子/傀儡是我方防守对象，绝不能被当成"被钉的攻击目标"读成 0
            //   （否则 attack 的 getter 锁 + 我方截断叠加，靶场/HUD 看到血量 0/1）。
            if (com.terminalbane.core.HolderWard.dummySwordWardActive(self)
                    || com.terminalbane.core.HolderWard.puppetLock(self)) {
                return;
            }
            if (com.terminalbane.core.HealthTakeover.pinned(self)) {
                if (cir.isCancelled()) {
                    return;   // 【修1218】不覆盖前序 HEAD 的返回值
                }
                cir.setReturnValue(Float.valueOf(0.0F));
            }
        } catch (Throwable ignored) { /* 允许：判据异常时让原版语义走 */ com.terminalbane.core.SilentWatch.note("mixin:HealthReadCutMixin#1", ignored);}
    }

    /** 【修853】血量上限归零：任何 heal()/回血到满 都会被夹到 0，比追着写血更省。 */
    @Inject(method = "m_21233_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$cutMaxHealth(CallbackInfoReturnable<Float> cir) {
        if (!com.terminalbane.core.MixinGate.allow("HealthReadCutMixin#terminalbane$cutMaxHealth")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("HealthReadCutMixin#terminalbane$cutMaxHealth");
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (com.terminalbane.core.HolderWard.dummySwordWardActive(self)
                    || com.terminalbane.core.HolderWard.puppetLock(self)) {
                return;   // 剑御靶子/傀儡：上限不被攻击截断归零
            }
            if (com.terminalbane.core.HealthTakeover.pinned(self)) {
                cir.setReturnValue(Float.valueOf(0.0F));
            }
        } catch (Throwable ignored) { /* 允许：判据异常时走原版 */ com.terminalbane.core.SilentWatch.note("mixin:HealthReadCutMixin#2", ignored);}
    }

    /**
     * 【修853】受伤后立刻归零：**不取消 hurt**（保留原版伤害反馈/音效/击退），只在其返回后补一刀写血。
     * 这样"打了就掉到 0"，而不是等下一次 tick。
     */
    @Inject(method = "m_6469_", at = @At("RETURN"), remap = false)
    private void terminalbane$hurtThenZero(net.minecraft.world.damagesource.DamageSource source,
                                          float amount,
                                          CallbackInfoReturnable<Boolean> cir) {
        if (!com.terminalbane.core.MixinGate.allow("HealthReadCutMixin#terminalbane$hurtThenZero")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("HealthReadCutMixin#terminalbane$hurtThenZero");
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (com.terminalbane.core.HealthTakeover.pinned(self)) {
                self.setHealth(0.0F);
            }
        } catch (Throwable ignored) { /* 允许：写不进去就交给 tick 末的钉血 */ com.terminalbane.core.SilentWatch.note("mixin:HealthReadCutMixin#3", ignored);}
    }

    @Inject(method = "m_21224_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$cutDeadOrDying(CallbackInfoReturnable<Boolean> cir) {
        if (!com.terminalbane.core.MixinGate.allow("HealthReadCutMixin#terminalbane$cutDeadOrDying")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("HealthReadCutMixin#terminalbane$cutDeadOrDying");
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (com.terminalbane.core.HealthTakeover.pinned(self)) {
                // 只是让"它自己认为已死"——真正移除仍由原版流程/兜底决定
                cir.setReturnValue(Boolean.TRUE);
            }
        } catch (Throwable ignored) { /* 允许：同上 */ com.terminalbane.core.SilentWatch.note("mixin:HealthReadCutMixin#4", ignored);}
    }
}
