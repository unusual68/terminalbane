package com.terminalbane.mixin;

import com.terminalbane.core.HolderWard;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修626-L · 2026-10-11】**傀儡/同伴三闸（Mixin 级）**：不许被"关 AI ／ 改仇恨目标"。
 *
 * <p>对手对篡改型生物做了同样的事（{@code MobMixin.外部模组$preventSetNoAi / preventSetTarget}），
 * 目的就是"对手的傀儡既打不死、也夺不走"。我们对**剑御傀儡**与**已驯服宠物**照做：
 * <ul>
 *   <li>{@code setNoAi}（{@code m_21557_}）→ 取消：不能被"缴械式"关掉 AI；</li>
 *   <li>{@code setTarget}（{@code m_6710_}）→ 取消：仇恨目标不能被外部改写（防"策反"）。</li>
 * </ul>
 * 只在 {@link HolderWard#puppetLock} / {@link HolderWard#companion} 判定成立时生效。
 *
 * <p><b>【接手轮 · 复核结论：不做"仅第三方栈才拦"的改动】</b>复核曾建议"已驯服宠物/傀儡连原版 AI 索敌
 * 都拿不到 ⇒ 应只在第三方调用栈时拦"，但那是**与本类意图相反**的：
 * 本类正是照抄对手对篡改型生物做的 {@code preventSetNoAi / preventSetTarget} ——
 * "仇恨目标不能被**任何**外部来源改写（防策反）"就是它存在的理由。
 * 按复核改会把这个保护**削弱**成"只防第三方"，原版 AI/其它 mod 仍可改目标。
 */
@Mixin(value = Mob.class, remap = false)
public class MobWardMixin {

    @Inject(method = "m_21557_(Z)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardSetNoAi(boolean noAi, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("MobWardMixin#terminalbane$wardSetNoAi");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("MobWardMixin#terminalbane$wardSetNoAi")) {
            return;
        }
        try {
            if (HolderWard.puppetLock((Mob) (Object) this) || HolderWard.companion((Mob) (Object) this)) {
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:MobWardMixin#1", ignored);}
    }

    @Inject(method = "m_6710_(Lnet/minecraft/world/entity/LivingEntity;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardSetTarget(LivingEntity target, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("MobWardMixin#terminalbane$wardSetTarget");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("MobWardMixin#terminalbane$wardSetTarget")) {
            return;
        }
        try {
            if (HolderWard.puppetLock((Mob) (Object) this) || HolderWard.companion((Mob) (Object) this)) {
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:MobWardMixin#2", ignored);}
    }
}
