package com.terminalbane.mixin;

import com.terminalbane.core.HolderWard;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【车45EH · 修598】**持剑神躯 · 移除层 + 硬免疫**（参照 Source of Annihilation / 全知之刃的 ProtectList）。
 *
 * <ul>
 *   <li>{@code isInvulnerableTo}（{@code m_6673_}）→ true：连 /kill 类（BYPASSES_INVULNERABILITY）也免疫。
 *       （Forge 的 {@code LivingAttackEvent} 在更前面触发 ⇒ 格挡 / 碰剑者死等事件链不受影响。）</li>
 *   <li>{@code setRemoved}（{@code m_142467_}）与 {@code setLevelCallback}（{@code m_141960_}）→ 取消：
 *       玩家不许被“结构性清场 / 踢出世界”（正常死亡 KILLED 放行）。</li>
 * </ul>
 *
 * <p>只在「玩家 + 带剑（含 10 秒宽限） + 防御总开关 + 对应子开关」时生效（{@link HolderWard}）。
 */
@Mixin(value = Entity.class, remap = false)
public class HolderWardEntityMixin {

    @Inject(method = "m_6673_(Lnet/minecraft/world/damagesource/DamageSource;)Z",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardInvulnerable(net.minecraft.world.damagesource.DamageSource source,
                                               CallbackInfoReturnable<Boolean> cir) {
        com.terminalbane.core.AppliedMark.hit("HolderWardEntityMixin#terminalbane$wardInvulnerable");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("HolderWardEntityMixin#terminalbane$wardInvulnerable")) {
            return;
        }
        try {
            if (HolderWard.invulnActive((Entity) (Object) this)) {
                cir.setReturnValue(Boolean.TRUE);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "m_142467_(Lnet/minecraft/world/entity/Entity$RemovalReason;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardNoRemove(Entity.RemovalReason reason, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("HolderWardEntityMixin#terminalbane$wardNoRemove");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("HolderWardEntityMixin#terminalbane$wardNoRemove")) {
            return;
        }
        try {
            // 【修608 · 同伴防删】剑御傀儡=**全理由拦截（含 KILLED）**——它的设计就是“不被第三方抹除”；
            //   逃生闸＝关闭「傀儡/宠物轻神躯」（puppetWard）。玩家神躯仍只拦“非 KILLED”。
            // 【接手轮 · 2026-10-16 实机事故定因】★良性卸载理由必须放行★
            //  事故：`持剑神躯：已拦下一次结构性移除（UNLOADED_WITH_PLAYER）` 与被踢回主界面**同一秒**；
            //  随后服务端 6s/16s/26s 没有 tick（关闭流程卡死）⇒ JVM 被硬杀（agent 定性"突死"）。
            //  成因：本闸原来"**只要不是 KILLED 就拦**"，把 `UNLOADED_WITH_PLAYER`（玩家离开时的正常卸载）
            //  与 `UNLOADED_TO_CHUNK`（区块卸载/存盘）、`CHANGED_DIMENSION`（换维度）也拦了 ——
            //  而本工程自己的 KillService 注释早就写明这三种"只是存盘、实体会复活"，**属良性、不是对手在摘你**。
            //  拦住良性卸载 ⇒ 卸载/登出/换维度都走不完 ⇒ 卡死 ⇒ 客户端超时被踢。
            if (reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                    || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK
                    || reason == Entity.RemovalReason.CHANGED_DIMENSION) {
                return;   // 良性：放行原版流程
            }
            boolean warded = HolderWard.noRemoveActive((Entity) (Object) this);
            boolean puppet = HolderWard.puppetLock((Entity) (Object) this);
            if (warded && (reason != Entity.RemovalReason.KILLED || puppet)) {
                ci.cancel();
                if (puppet) {
                    HolderWard.noteBlocked();
                    com.terminalbane.core.GuardEvents.reportThrottled("ward-puppet:" + ((Entity) (Object) this).getId(),
                            "【同伴守卫】已拦下对剑御傀儡的移除（reason=" + reason + "）｜写入者栈="
                                    + com.terminalbane.core.Exterminate.firstRealFrame());
                } else {
                    com.terminalbane.core.GuardEvents.reportThrottled("ward-noremove:" + ((Entity) (Object) this).getId(),
                            "持剑神躯：已拦下一次结构性移除（" + reason + "）");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "m_141960_(Lnet/minecraft/world/level/entity/EntityInLevelCallback;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardNoLeave(net.minecraft.world.level.entity.EntityInLevelCallback callback, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("HolderWardEntityMixin#terminalbane$wardNoLeave");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("HolderWardEntityMixin#terminalbane$wardNoLeave")) {
            return;
        }
        try {
            if (HolderWard.noRemoveActive((Entity) (Object) this)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    // ===== 【修626-L · 2026-10-11】照对手（幻想境界）补齐实体侧四闸 =====

    /** {@code kill()}（{@code m_6074_}）→ 取消：不许被"一键处决"（含对手的 ForceSetDeadItem 类手段）。 */
    @Inject(method = "m_6074_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardKill(CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("HolderWardEntityMixin#terminalbane$wardKill");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("HolderWardEntityMixin#terminalbane$wardKill")) {
            return;
        }
        try {
            Entity self = (Entity) (Object) this;
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑豁免（kill/discard）
            }
            if (HolderWard.puppetLock(self) || HolderWard.noRemoveActive(self)) {
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    /** {@code remove(RemovalReason)}（{@code m_142687_}）→ 取消（傀儡全理由；神躯拦 KILLED/DISCARDED）。 */
    @Inject(method = "m_142687_(Lnet/minecraft/world/entity/Entity$RemovalReason;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardRemove(Entity.RemovalReason reason, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("HolderWardEntityMixin#terminalbane$wardRemove");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("HolderWardEntityMixin#terminalbane$wardRemove")) {
            return;
        }
        try {
            Entity self = (Entity) (Object) this;
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑豁免（remove）
            }
            boolean killLike = reason == Entity.RemovalReason.KILLED || reason == Entity.RemovalReason.DISCARDED;
            if (HolderWard.puppetLock(self)
                    || (killLike && HolderWard.noRemoveActive(self))) {
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    /** {@code discard()}（{@code m_146870_}）→ 取消：不许被静默丢弃。 */
    @Inject(method = "m_146870_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardDiscard(CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("HolderWardEntityMixin#terminalbane$wardDiscard");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("HolderWardEntityMixin#terminalbane$wardDiscard")) {
            return;
        }
        try {
            Entity self = (Entity) (Object) this;
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑豁免（kill/discard）
            }
            if (HolderWard.puppetLock(self) || HolderWard.noRemoveActive(self)) {
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    /** {@code isRemoved()}（{@code m_213877_}）→ 恒 false：所有"你已被移除"的判定都读到假。 */
    @Inject(method = "m_213877_()Z", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardIsRemoved(CallbackInfoReturnable<Boolean> cir) {
        com.terminalbane.core.AppliedMark.hit("HolderWardEntityMixin#terminalbane$wardIsRemoved");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("HolderWardEntityMixin#terminalbane$wardIsRemoved")) {
            return;
        }
        try {
            Entity self = (Entity) (Object) this;
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑打死的 ⇒ 不粉饰"未被移除"
            }
            if (HolderWard.readActive(self)) {
                cir.setReturnValue(Boolean.FALSE);
            }
        } catch (Throwable ignored) {
        }
    }
}
