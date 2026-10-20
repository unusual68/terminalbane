package com.terminalbane.mixin;

import com.terminalbane.core.BusGuard;
import com.terminalbane.core.Suppressor;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【第32轮修85】**语义击杀**（学 Secret 的 coremod 手段 —— 直接接管"死没死/多少血"的判定）。
 *
 * <p>对被我们**亲手处决过**（UUID 压制名单）或**类型被连坐**（TYPE_SWEEP）的实体，
 * 在原版三个判定方法上统一汇报"已死"：
 * <pre>
 *   getHealth()     → 0
 *   isAlive()       → false
 *   isDeadOrDying() → true
 * </pre>
 * 这样**所有**调用方（原版 AI/渲染、以及对手自己的"保护 / 复活 / 自我判定"逻辑）都会认为它已经死了，
 * 不用再跟它的各种"不死壳"（假血条 / 重写 isAlive / 复活钩子）硬碰。
 *
 * <p>安全边界：
 * <ul>
 *   <li>只对"我们亲手处置过"的实体生效（客观判据，无名单）；</li>
 *   <li>玩家永远不受影响（{@code isRealPlayer} 直接放过）；</li>
 *   <li>我们自己读写目标时用 {@link Suppressor#enterBypass()} 放行，绝不骗到自己；</li>
 *   <li>总开关：{@code suppressKill}；本招开关：{@code semanticKill}（配置项，默认开）。</li>
 * </ul>
 */
@Mixin(LivingEntity.class)
public abstract class LivingSemanticsMixin {

    @Inject(method = "m_21223_", at = @At("HEAD"), cancellable = true)
    private void terminalbane$semanticHealth(CallbackInfoReturnable<Float> cir) {
        com.terminalbane.core.AppliedMark.hit("LivingSemanticsMixin#terminalbane$semanticHealth");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingSemanticsMixin#terminalbane$semanticHealth")) {
            return;
        }
        try {
            // 【第32轮修109】监听器看门狗（此路径不经过事件总线，天然免疫"unregister"；内部 10 秒节流）
            BusGuard.watchdogCheck();
            if (Suppressor.semanticDead((LivingEntity) (Object) this)) {
                cir.setReturnValue(0.0F);
            }
            // 【车45EH ·修598】持剑神躯·读取锚定：血量读作不低于 1（治“面板外破防/读作 0 判死”）
            if (com.terminalbane.core.HolderWard.readActive((LivingEntity) (Object) this)) {
                cir.setReturnValue(1.0F);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "m_6084_", at = @At("HEAD"), cancellable = true)
    private void terminalbane$semanticAlive(CallbackInfoReturnable<Boolean> cir) {
        com.terminalbane.core.AppliedMark.hit("LivingSemanticsMixin#terminalbane$semanticAlive");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingSemanticsMixin#terminalbane$semanticAlive")) {
            return;
        }
        try {
            if (Suppressor.semanticDead((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.FALSE);
            }
            // 【车45EH ·修598】持剑神躯·读取锚定：isAlive 恒 true（治“假死”）
            if (com.terminalbane.core.HolderWard.readActive((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.TRUE);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "m_21224_", at = @At("HEAD"), cancellable = true)
    private void terminalbane$semanticDeadOrDying(CallbackInfoReturnable<Boolean> cir) {
        com.terminalbane.core.AppliedMark.hit("LivingSemanticsMixin#terminalbane$semanticDeadOrDying");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingSemanticsMixin#terminalbane$semanticDeadOrDying")) {
            return;
        }
        try {
            // 【车45EI ·修599】攻击端·两段式①：拆甲窗口内 ⇒ 报“未死”
            //（原版 hurt 见 isDeadOrDying=true 会直接 return false ⇒ 我们的刀落不下去）
            if (com.terminalbane.core.ArmorBreak.active((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.FALSE);
            } else if (Suppressor.semanticDead((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.TRUE);
            }
            // 【车45EH ·修598】持剑神躯·读取锚定：isDeadOrDying 恒 false（治“假死/死亡判定”）
            if (com.terminalbane.core.HolderWard.readActive((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.FALSE);
            }
        } catch (Throwable ignored) {
        }
    }
}
