package com.terminalbane.mixin;

import com.terminalbane.core.Suppressor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * **压制中的生物不许跑自己的 tick**（第31轮修40）。
 * <p>
 * 为什么还需要这一层：{@code EntityTickGateMixin} 注入的是 {@code Entity.tick()}，
 * 而**几乎每个生物都 override 了 {@code LivingEntity.tick()}** —— 覆盖之后，
 * 父类那份被注入的 {@code tick} 根本不会被执行 ⇒ 上一版的"冻 tick"对生物等于没生效。
 * <p>
 * 这一版补上 {@code LivingEntity.m_8119_()}（javap 实测存在）：
 * 压制期内直接取消，它的 AI / 自愈 / 重新注册逻辑一行都跑不到。
 * 判据只看"是否在压制名单 / 生成封印内"，真玩家永不误伤。
 */
@Mixin(value = LivingEntity.class, remap = false)
public class LivingEntityTickGateMixin {

    @Inject(method = "m_8119_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeLivingTick(CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LivingEntityTickGateMixin#terminalbane$freezeLivingTick");
        try {
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.LIVING_TICK, Suppressor.isSuppressed((Entity) (Object) this))) {
                ci.cancel();
            }
            // 【车45EH ·修598】持剑神躯·死亡计时锁：死亡计时恒 0（写侧兜底；读侧由 isDeadOrDying 恒 false 覆盖）
            // 【CR88h】这是**直接写实体状态**，必须过运行期闸门：原来没有任何 safeMode/labMode 判断，
            // 运行中切安全模式后仍会把 deathTime 按住（FreezeDeny 只管上面的 cancel，管不到这一行）。
            if (com.terminalbane.core.MixinGate.allow(
                    "LivingEntityTickGateMixin#terminalbane$freezeLivingTick")) {
                if (com.terminalbane.core.HolderWard.readActive((Entity) (Object) this)) {
                    ((LivingEntity) (Object) this).deathTime = 0;
                }
            }
        } catch (Throwable ignored) {
        }
    }
}