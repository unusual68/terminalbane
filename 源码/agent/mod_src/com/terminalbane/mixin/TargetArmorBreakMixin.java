package com.terminalbane.mixin;

import com.terminalbane.core.ArmorBreak;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【车45EI · 修599】攻击端 · **拆甲（读取层）**：处决窗口内的目标，{@code isInvulnerableTo} 一律 false。
 *
 * <p>配合 {@code LivingSemanticsMixin} 的 {@code isDeadOrDying→false} 分支，构成“两段式”的第一段：
 * 先拆甲（允许受伤）→ 写血 / die / 摘容器 → 再由压制 / 语义击杀判死。
 *
 * <p>只对“我们正在打它”的目标（{@link ArmorBreak} 窗口，按 UUID）生效；其它实体一律不动。
 */
@Mixin(value = Entity.class, remap = false)
public class TargetArmorBreakMixin {

    @Inject(method = "m_6673_(Lnet/minecraft/world/damagesource/DamageSource;)Z",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$armorBreakInvuln(net.minecraft.world.damagesource.DamageSource source,
                                              CallbackInfoReturnable<Boolean> cir) {
                                                  if (!com.terminalbane.core.MixinGate.allow("TargetArmorBreakMixin#terminalbane$armorBreakInvuln")) {
                                                      return;
                                                  }
        com.terminalbane.core.AppliedMark.hit("TargetArmorBreakMixin#terminalbane$armorBreakInvuln");
        try {
            if (ArmorBreak.active((Entity) (Object) this)) {
                cir.setReturnValue(Boolean.FALSE);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:TargetArmorBreakMixin#1", ignored);}
    }
}
