package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.MotionSanity;
import com.terminalbane.core.RawIdentity;
import com.terminalbane.core.Reentry;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修735】**碰撞箱写入口闸**：第三方把我方实体包围盒写成巨大/零体积/非有限时拒绝。
 *
 * <p>巨大包围盒与巨大速度是同一个死法：{@code Entity.move} 会按包围盒范围遍历碰撞，
 * 服务端 tick 直接停摆。修728 只治了“零体积（碰撞箱消失）”，这里补“巨大/离位”。
 */
@Mixin(value = Entity.class, remap = false)
public class EntityBoxGuardMixin {

    @Inject(method = "m_20011_(Lnet/minecraft/world/phys/AABB;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardBox(AABB box, CallbackInfo ci) {
        if (!MixinGate.allow("EntityBoxGuardMixin#guardBox")) {
            return;
        }
        AppliedMark.hit("EntityBoxGuardMixin#guardBox");
        try {
            Entity self = (Entity) (Object) this;
            if (Reentry.inside() || !MotionSanity.isProtected(self) || RawIdentity.boxSane(box)) {
                return;
            }
            GuardEvents.reportThrottled("boxGate:" + self.getId(),
                    "[修735 碰撞箱守] 拦下第三方把我方实体包围盒写成 " + box
                            + " ⇒ 不清掉就会在 Entity.move 里遍历巨大范围（服务端 tick 停摆）");
            ci.cancel();
        } catch (Throwable ignored) { /* 允许：守卫判定异常时放行原逻辑 */ com.terminalbane.core.SilentWatch.note("mixin:EntityBoxGuardMixin#1", ignored);}
    }
}
