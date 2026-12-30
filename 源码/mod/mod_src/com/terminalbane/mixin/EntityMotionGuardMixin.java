package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.MotionSanity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修735】**速度写入口闸**：第三方把我们方实体的速度写到百万级时直接拒绝。
 *
 * <p>实机证据（2026-11-17 12:49 局）：位置传送被拦后，服务端 tick 停摆 122 秒，
 * 三份线程快照都停在 {@code AnnihilationBeast.tick → travel → Entity.move → BlockCollisions}。
 * 原因就是“速度”被写成巨大值，原版移动会按这个位移遍历碰撞/区块。
 */
@Mixin(value = Entity.class, remap = false)
public class EntityMotionGuardMixin {

    @Inject(method = "m_20256_(Lnet/minecraft/world/phys/Vec3;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardDeltaVec(Vec3 v, CallbackInfo ci) {
        if (!MixinGate.allow("EntityMotionGuardMixin#guardDeltaVec")) {
            return;
        }
        AppliedMark.hit("EntityMotionGuardMixin#guardDeltaVec");
        try {
            if (v != null && MotionSanity.blocked(this, v.x, v.y, v.z)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：守卫判定异常时放行原逻辑 */ com.terminalbane.core.SilentWatch.note("mixin:EntityMotionGuardMixin#1", ignored);}
    }

    @Inject(method = "m_20334_(DDD)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardDeltaXyz(double x, double y, double z, CallbackInfo ci) {
        if (!MixinGate.allow("EntityMotionGuardMixin#guardDeltaXyz")) {
            return;
        }
        AppliedMark.hit("EntityMotionGuardMixin#guardDeltaXyz");
        try {
            if (MotionSanity.blocked(this, x, y, z)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：守卫判定异常时放行原逻辑 */ com.terminalbane.core.SilentWatch.note("mixin:EntityMotionGuardMixin#2", ignored);}
    }
}
