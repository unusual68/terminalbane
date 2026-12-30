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
@Mixin(value = Entity.class, remap = false, priority = 12000)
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
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:HolderWardEntityMixin#1", ignored);}
    }

    @Inject(method = "m_142467_(Lnet/minecraft/world/entity/Entity$RemovalReason;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardNoRemove(Entity.RemovalReason reason, CallbackInfo ci) {
        // 【修1216】reason==null = 清除移除态（unsetRemoved/setRemoved(null)），必须无条件放行：
        //   重生自愈就靠它把"卡在 removed 态的本地/服务端玩家"救回来。
        //   本注入 priority=12000，若在这里 cancel，PlayerRemoveGuardMixin 的放行也会被抵消。
        if (reason == null) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("HolderWardEntityMixin#terminalbane$wardNoRemove");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("HolderWardEntityMixin#terminalbane$wardNoRemove")) {
            return;
        }
        try {
            Entity self724h = (Entity) (Object) this;
            // 【修724】归零兽：setRemoved 任何 reason 都拦（含 UNLOADED/CHUNK），只放行显式收尾/服停。
            if (com.terminalbane.core.BeastWard.blocked(self724h)) {
                com.terminalbane.core.GuardEvents.reportThrottled("beastrm724h:" + self724h.getId(),
                        "[修724 归零兽] 已拦 setRemoved reason=" + reason + "（无条件存活）");
                ci.cancel();
                return;
            }
            // 【修608 · 同伴防删】剑御傀儡=**全理由拦截（含 KILLED）**——它的设计就是“不被第三方抹除”；
            //   逃生闸＝关闭「傀儡/宠物轻神躯」（puppetWard）。玩家神躯仍只拦“非 KILLED”。
            // 【接手轮 · 2026-10-16 实机事故定因】★良性卸载理由必须放行★
            //  事故：`持剑神躯：已拦下一次结构性移除（UNLOADED_WITH_PLAYER）` 与被踢回主界面**同一秒**；
            //  随后服务端 6s/16s/26s 没有 tick（关闭流程卡死）⇒ JVM 被硬杀（agent 定性"突死"）。
            //  成因：本闸原来"**只要不是 KILLED 就拦**"，把 `UNLOADED_WITH_PLAYER`（玩家离开时的正常卸载）
            //  与 `UNLOADED_TO_CHUNK`（区块卸载/存盘）、`CHANGED_DIMENSION`（换维度）也拦了 ——
            //  而本工程自己的 KillService 注释早就写明这三种"只是存盘、实体会复活"，**属良性、不是对手在摘你**。
            //  拦住良性卸载 ⇒ 卸载/登出/换维度都走不完 ⇒ 卡死 ⇒ 客户端超时被踢。
            // 【2026-12-14】剑御靶子/傀儡不吃这个良性豁免：attack 的 dimension_remove 正是
            //   setRemoved(CHANGED_DIMENSION)，若放行靶子会被这个理由摘掉；玩家仍需放行以免登出卡死。
            Entity selfWard = (Entity) (Object) this;
            if (HolderWard.puppetLock(selfWard) || HolderWard.dummySwordWardActive(selfWard)) {
                // 靶子只放行真正无害的 UNLOADED 两理由（区块存盘），CHANGED_DIMENSION 一律拦。
                if (reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                        || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK) {
                    return;
                }
            } else if (reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                    || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK
                    || reason == Entity.RemovalReason.CHANGED_DIMENSION) {
                return;   // 良性：放行原版流程（玩家/其它实体保持原语义）
            }
            Entity selfW = (Entity) (Object) this;
            if (selfW instanceof net.minecraft.server.level.ServerPlayer sp
                    && com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(sp)) {
                return; // REAL_DEAD 由原版完成摘除与重生前回调
            }
            boolean warded = HolderWard.noRemoveActive(selfW);
            boolean puppet = HolderWard.puppetLock(selfW);
            // 【P0-8】第三方用 KILLED 理由摘我方玩家也要拦；自家死亡/卸载流程不受影响。
            boolean thirdPartyKill = reason == Entity.RemovalReason.KILLED
                    && com.terminalbane.core.RemoveGuard.shouldGuard(selfW);
            if (warded && (reason != Entity.RemovalReason.KILLED || puppet || thirdPartyKill)) {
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
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:HolderWardEntityMixin#2", ignored);}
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
            Entity self = (Entity) (Object) this;
            // 【修704】段回调闸：我方实体的 levelCallback 只准“原版登记回调 / NULL”。
            //   11-14 01:56 局实证：对手模组把归零兽的 levelCallback 换成自己的 第三方死亡回调，
            //   在回调里直接调 EntityLookup/EntityTickList.remove 摘表 —— 方法闸（setRemoved）与表闸都挡不到。
            if (com.terminalbane.core.CallbackGuard.isProtected(self)
                    && !com.terminalbane.core.CallbackGuard.accept(self, callback)) {
                ci.cancel();
                com.terminalbane.core.GuardEvents.reportThrottled("callbackGate:" + self.getId(),
                        "【修704 段回调闸】拒绝第三方替换 levelCallback｜实体=" + self.getClass().getName()
                                + " id=" + self.getId() + "｜回调=" + com.terminalbane.core.CallbackGuard.callbackClass(self)
                                + "｜调用者=" + com.terminalbane.core.Exterminate.firstRealFrame());
                return;
            }
            if (com.terminalbane.core.FakeHolderWard.active(self)) {
                // 真正登记的 callback 必须允许；否则生成时就没有段回调，后续实体表不一致。
                if (callback != net.minecraft.world.level.entity.EntityInLevelCallback.NULL) return;
                if (com.terminalbane.core.FakeHolderWard.preventDetach(self)) { ci.cancel(); return; }
            }
            if (self instanceof net.minecraft.server.level.ServerPlayer realDead
                    && com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(realDead)) {
                return;
            }
            // P0：玩家自然死亡/重生会走 setLevelCallback；若这里仍拦住旧实例，
            // 新 ServerPlayer 无法完成换绑，表现为复活后不能移动、实体查询不到自己。
            if (self instanceof net.minecraft.world.entity.LivingEntity living
                    && living instanceof net.minecraft.world.entity.player.Player
                    && living.isDeadOrDying()) {
                return;
            }
            if (HolderWard.noRemoveActive(self)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:HolderWardEntityMixin#3", ignored);}
    }

    // ===== 【修626-L · 2026-10-11】照对手（第三方模组）补齐实体侧四闸 =====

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
            if (self instanceof net.minecraft.server.level.ServerPlayer realDead
                    && com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(realDead)) return;
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑豁免（kill/discard）
            }
            if (HolderWard.puppetLock(self) || HolderWard.noRemoveActive(self)) {
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:HolderWardEntityMixin#4", ignored);}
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
            if (self instanceof net.minecraft.server.level.ServerPlayer realDead
                    && com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(realDead)) return;
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑豁免（remove）
            }
            boolean killLike = reason == Entity.RemovalReason.KILLED || reason == Entity.RemovalReason.DISCARDED;
            if (HolderWard.puppetLock(self)
                    || (killLike && HolderWard.noRemoveActive(self))) {
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:HolderWardEntityMixin#5", ignored);}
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
            if (self instanceof net.minecraft.server.level.ServerPlayer realDead
                    && com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(realDead)) return;
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑豁免（kill/discard）
            }
            if (HolderWard.puppetLock(self) || HolderWard.noRemoveActive(self)) {
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:HolderWardEntityMixin#6", ignored);}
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
            if (self instanceof net.minecraft.server.level.ServerPlayer realDead
                    && com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(realDead)) return;
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑打死的 ⇒ 不粉饰"未被移除"
            }
            if (HolderWard.readActive(self)) {
                cir.setReturnValue(Boolean.FALSE);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:HolderWardEntityMixin#7", ignored);}
    }
}
