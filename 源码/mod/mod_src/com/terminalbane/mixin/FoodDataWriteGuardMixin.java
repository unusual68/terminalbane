package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneModRegistry;
import com.terminalbane.core.FoodDataGuard;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.Reentry;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.food.FoodData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修689】<b>饥饿/饱和度写守卫</b>：第三方把"我方护体玩家"的饥饿/饱和**下调** ⇒ 取消 + 记账。
 *
 * <p>依据（反编译 docs/74 §5）：对手模组的 {@code killPlayer} 直接
 * {@code entity.getFoodData().setFoodLevel(0)} / {@code setSaturation(0)}；
 * 这两条不经过 {@code SynchedEntityData}，旧的"玩家数据写守卫"看不见。
 *
 * <p>SRG 核对（{@code srg_to_official_1.20.1.tsrg}）：
 * {@code FoodData.m_38705_(I)V = setFoodLevel}、{@code m_38717_(F)V = setSaturation}、
 * {@code m_38702_()I = getFoodLevel}、{@code m_38722_()F = getSaturationLevel}。
 *
 * <p>只拦**下调**：吃饭、正常消耗、我方免饥饿（走 Reentry）都不受影响。
 * 归属靠 {@link FoodDataGuard} 的 WeakHashMap（{@code FoodData} 本身不持有玩家引用）。
 */
@Mixin(value = FoodData.class, remap = false)
public class FoodDataWriteGuardMixin {

    @Inject(method = "m_38705_(I)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardFoodLevel(int value, CallbackInfo ci) {
        try {
            if (!MixinGate.allow("FoodDataWriteGuardMixin#terminalbane$guardFoodLevel")) {
                return;
            }
            if (Reentry.inside() || !com.terminalbane.core.DefenseSeal.dataWriteGuard()) {
                return;
            }
            com.terminalbane.core.AppliedMark.hit("FoodDataWriteGuardMixin#terminalbane$guardFoodLevel");
            FoodData self = (FoodData) (Object) this;
            ServerPlayer owner = FoodDataGuard.ownerOf(self);
            if (owner == null || !FoodDataGuard.warded(owner)) {
                return;
            }
            int current = self.getFoodLevel();   // 编译期是 mojmap 名；SRG 只用于 @Inject 的 method 串
            if (value >= current) {
                return;   // 抬高/持平放行（吃饭、回血）
            }
            if (!BaneModRegistry.fromThirdParty(BaneModRegistry.snapshotStack())) {
                return;
            }
            ci.cancel();
            FoodDataGuard.noteBlocked(owner, "饥饿值", Integer.valueOf(current), Integer.valueOf(value));
        } catch (Throwable ignored) { /* 允许：守卫失败不能连累正常吃饭 */ com.terminalbane.core.SilentWatch.note("mixin:FoodDataWriteGuardMixin#1", ignored);}
    }

    @Inject(method = "m_38717_(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardSaturation(float value, CallbackInfo ci) {
        try {
            if (!MixinGate.allow("FoodDataWriteGuardMixin#terminalbane$guardSaturation")) {
                return;
            }
            if (Reentry.inside() || !com.terminalbane.core.DefenseSeal.dataWriteGuard()) {
                return;
            }
            com.terminalbane.core.AppliedMark.hit("FoodDataWriteGuardMixin#terminalbane$guardSaturation");
            FoodData self = (FoodData) (Object) this;
            ServerPlayer owner = FoodDataGuard.ownerOf(self);
            if (owner == null || !FoodDataGuard.warded(owner)) {
                return;
            }
            float current = self.getSaturationLevel();   // 同上：编译期用 mojmap 名
            if (value >= current) {
                return;
            }
            if (!BaneModRegistry.fromThirdParty(BaneModRegistry.snapshotStack())) {
                return;
            }
            ci.cancel();
            FoodDataGuard.noteBlocked(owner, "饱和度", Float.valueOf(current), Float.valueOf(value));
        } catch (Throwable ignored) { /* 允许：卫生 */ com.terminalbane.core.SilentWatch.note("mixin:FoodDataWriteGuardMixin#2", ignored);}
    }
}
