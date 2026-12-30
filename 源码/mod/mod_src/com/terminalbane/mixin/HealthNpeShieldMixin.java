package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.FakeHolderDataGuard;
import com.terminalbane.core.MixinGate;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修1246】getHealth 的 NPE 免疫盾（根治第三方 getHealth 注入链崩溃）。
 *
 * <p>现场（2026-12-11 局）：外部模组 用 mixin 在 {@code LivingEntity.m_21223_(getHealth)} 注入
 * handler（{@code handler$zzf000$modifyGetHealth}），读它自己的血量增量 accessor；该 accessor
 * 未 define 时 {@code SynchedEntityData.get()} 返回 null ⇒ {@code DataItem.m_135403_()} 抛 NPE。
 * 某状态模组 mod 又把 getHealth 重定向到自己的桥（{@code 某状态模组QueryBridge.redirectLivingGetHealth}），
 * 于是断线清理、存盘、各处 tick 只要读血就炸；断线时生成 crash report 又撞上无 SourceFile 的
 * 栈帧（{@code getFileName()==null}）二次 NPE ⇒ 整个游戏崩。
 *
 * <p>做法：在 getHealth 的 HEAD 用 {@link FakeHolderDataGuard#rawHealth} 直读真实同步槽——这正是
 * 原版 getHealth 的语义（读 DATA_HEALTH_ID），只是绕开 外部模组/某状态模组 的污染注入。
 * <ul>
 *   <li>priority 低于 {@code LivingSemanticsMixin}/{@code LivingWardMixin}（12000）：让判死/满血/锚定
 *       语义先跑；若它们已 cancel，本 mixin 不覆盖（{@code cir.isCancelled()==true} 直接返回）；</li>
 *   <li>读不到（NaN）才回退放行原版（正常游戏不会发生）；</li>
 *   <li>超热路径：一个 static 开关 + 单次 raw 读，无反射、无异常构造、无逐次日志。</li>
 * </ul>
 */
@Mixin(value = LivingEntity.class, remap = false, priority = 11000)
public abstract class HealthNpeShieldMixin {

    @Inject(method = "m_21223_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$healthNpeShield(CallbackInfoReturnable<Float> cir) {
        // 前序语义 mixin（判死恒 0 / 满血恒 20 / 接管）已经定了返回值 ⇒ 不覆盖
        if (cir.isCancelled()) {
            return;
        }
        if (!MixinGate.allow("HealthNpeShieldMixin#terminalbane$healthNpeShield")) {
            return;
        }
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            float raw = FakeHolderDataGuard.rawHealth(self);
            if (Float.isFinite(raw)) {
                AppliedMark.hit("HealthNpeShieldMixin#terminalbane$healthNpeShield");
                // 【修1246】HEAD cancel 会跳过原版方法体 ⇒ LivingSemantics 绑在原版 RETURN 上的
                //   "读锚定≥1"注入也不会跑。这里主动复现该语义（幂等：即便 RETURN 注入仍执行，
                //   结果相同），持剑神躯读血仍不低于 1，不破坏不死语义。
                if (com.terminalbane.core.HolderWard.readActive(self) && !(raw >= 1.0F)) {
                    raw = 1.0F;
                }
                cir.setReturnValue(Float.valueOf(raw));
            }
            // NaN/读不到 ⇒ 放行原版（正常游戏不会走到，仅在 accessor 体系异常时）
        } catch (Throwable ignored) {
            /* 允许：盾本身失败就放行原版，绝不把异常抛出去 */
        }
    }
}
