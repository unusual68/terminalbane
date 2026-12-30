package com.terminalbane.mixin;

import com.terminalbane.client.PosTrace;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 位置写入追踪（第31轮修23 建立 / 修24 扩入口 / 修25 去过滤+看移动向量）。
 * <p>
 * SRG 名全部对 1.20.1 运行时 srg jar 的 {@code javap -p -s} + {@code srg_to_official_1.20.1.tsrg} 核过：
 * <pre>
 *   m_6034_  (DDD)V   = setPos      （Entity.move 在 offset245 统一调它来应用位移）
 *   m_20343_ (DDD)V   = setPosRaw
 *   m_20248_ (DDD)V   = absMoveTo(double,double,double)
 *   m_19890_ (DDDFF)V = absMoveTo(double,double,double,float,float)
 *   m_20011_ (Lnet/minecraft/world/phys/AABB;)V = setBoundingBox
 *   m_6478_  (Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V = move
 * </pre>
 * v3 起不再按"是不是 mc.player"过滤（只要求目标是 Player），用于识别"被 tick 的玩家对象"。
 */
@Mixin(value = Entity.class, remap = false)
public class SetPosTraceMixin {

    @Inject(method = "m_6034_(DDD)V", at = @At("HEAD"), remap = false, cancellable = true)
    private void tb$setPos(double x, double y, double z, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SetPosTraceMixin#tb$setPos")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("SetPosTraceMixin#tb$setPos");
        // 【车45EZ ·修616】傀儡锚定·写入闸：第三方把我方傀儷挪走 ⇒ 直接取消这次位置写入
        if (com.terminalbane.core.NanPosGuard.blocked((net.minecraft.world.entity.Entity) (Object) this, x, y, z, "setPos")) {
            ci.cancel();
            return;
        }
        if (com.terminalbane.core.CompanionAnchor.blocked(this, x, y, z, "setPos")) {
            ci.cancel();
            return;
        }
        PosTrace.onWrite("setPos", this, y);
    }

    @Inject(method = "m_20343_(DDD)V", at = @At("HEAD"), remap = false, cancellable = true)
    private void tb$setPosRaw(double x, double y, double z, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SetPosTraceMixin#tb$setPosRaw")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("SetPosTraceMixin#tb$setPosRaw");
        if (com.terminalbane.core.NanPosGuard.blocked((net.minecraft.world.entity.Entity) (Object) this, x, y, z, "setPosRaw")) {
            ci.cancel();
            return;
        }
        if (com.terminalbane.core.CompanionAnchor.blocked(this, x, y, z, "setPosRaw")) { // 【修616】
            ci.cancel();
            return;
        }
        PosTrace.onWrite("setPosRaw", this, y);
    }

    @Inject(method = "m_20248_(DDD)V", at = @At("HEAD"), remap = false, cancellable = true)
    private void tb$absMoveTo3(double x, double y, double z, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SetPosTraceMixin#tb$absMoveTo3")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("SetPosTraceMixin#tb$absMoveTo3");
        if (com.terminalbane.core.NanPosGuard.blocked((net.minecraft.world.entity.Entity) (Object) this, x, y, z, "absMoveTo(DDD)")) {
            ci.cancel();
            return;
        }
        if (com.terminalbane.core.CompanionAnchor.blocked(this, x, y, z, "absMoveTo(DDD)")) { // 【修616】
            ci.cancel();
            return;
        }
        PosTrace.onWrite("absMoveTo(DDD)", this, y);
    }

    @Inject(method = "m_19890_(DDDFF)V", at = @At("HEAD"), remap = false, cancellable = true)
    private void tb$absMoveTo5(double x, double y, double z, float yaw, float pitch, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SetPosTraceMixin#tb$absMoveTo5")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("SetPosTraceMixin#tb$absMoveTo5");
        if (com.terminalbane.core.NanPosGuard.blocked((net.minecraft.world.entity.Entity) (Object) this, x, y, z, "absMoveTo(DDDFF)")) {
            ci.cancel();
            return;
        }
        if (com.terminalbane.core.CompanionAnchor.blocked(this, x, y, z, "absMoveTo(DDDFF)")) { // 【修616】
            ci.cancel();
            return;
        }
        PosTrace.onWrite("absMoveTo(DDDFF)", this, y);
    }

    @Inject(method = "m_20011_(Lnet/minecraft/world/phys/AABB;)V", at = @At("HEAD"), remap = false)
    private void tb$setBox(AABB box, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("SetPosTraceMixin#tb$setBox");
        PosTrace.onSetBox(this, box);
    }

    /** 【修830·P0-3】单次 move 位移上限（格）。正常行走/飞行每 tick 远小于它；只有第三方直接调 move 才会超。 */
    private static final double TB_MOVE_MAX = 8.0D;

    @Inject(method = "m_6478_(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At("HEAD"), remap = false, cancellable = true)
    private void tb$moveHead(MoverType type, Vec3 movement, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SetPosTraceMixin#tb$moveHead")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("SetPosTraceMixin#tb$moveHead");
        // 【修830·P0-3】修735 只封了 setDeltaMovement；直接 move(SELF, Vec3(1e6,0,0)) 仍能拖停
        // BlockCollisions。这里按"单次位移向量"限幅：玩家超限 ⇒ 取消 + 留痕（audit-first，只拦异常量级）。
        net.minecraft.world.entity.Entity self = (net.minecraft.world.entity.Entity) (Object) this;
        if (self instanceof net.minecraft.world.entity.player.Player && movement != null) {
            double len = movement.length();
            // 【修1123】维度切换宽限内放行：跨维度后客户端与服务端的坐标会短暂不同步
            //   （本局 19:05:27 实锤 162.2 格 = 主世界 y=102 → 下界 y=-60 的落差）。
            //   把这个位移向量拦掉 ⇒ 服务端位置永远不收敛，客户端每 tick 都发同一个位置、
            //   每 tick 都被取消 ⇒ 玩家看到的就是「进下界动不了」。宽限期内只记账不拦。
            if (len > TB_MOVE_MAX && com.terminalbane.core.DimensionGrace.active()) {
                com.terminalbane.core.GuardEvents.reportThrottled("move-clamp-grace",
                        "move 位移向量 " + String.format(java.util.Locale.ROOT, "%.1f", len)
                                + " 格/次（维度宽限内）⇒ 已放行，让服务端坐标收敛");
                PosTrace.onMoveHead(this, movement, type);
                PosTrace.beginMove(this);
                return;
            }
            if (len > TB_MOVE_MAX) {
                com.terminalbane.core.GuardEvents.reportThrottled("move-clamp",
                        "move 位移向量 " + String.format(java.util.Locale.ROOT, "%.1f", len)
                                + " 格/次 > " + TB_MOVE_MAX + "，已取消");
                ci.cancel();
                return;
            }
        }
        PosTrace.onMoveHead(this, movement, type);
        PosTrace.beginMove(this);
    }

    @Inject(method = "m_6478_(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At("RETURN"), remap = false)
    private void tb$moveReturn(MoverType type, Vec3 movement, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("SetPosTraceMixin#tb$moveReturn");
        PosTrace.endMove(this, movement);
    }

    /** 【修626-AD】{@code moveTo(double,double,double)}（SRG {@code m_6021_}）：服务端传送常走它 ⇒ 一起过闸。 */
    @Inject(method = "m_6021_(DDD)V", at = @At("HEAD"), remap = false, cancellable = true)
    private void tb$moveTo(double x, double y, double z, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SetPosTraceMixin#tb$moveTo")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("SetPosTraceMixin#tb$moveTo");
        if (com.terminalbane.core.NanPosGuard.blocked((net.minecraft.world.entity.Entity) (Object) this, x, y, z, "moveTo(DDD)")) {
            ci.cancel();
            return;
        }
        if (com.terminalbane.core.CompanionAnchor.blocked(this, x, y, z, "moveTo(DDD)")) {
            ci.cancel();
        }
    }
}
