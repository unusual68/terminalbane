package com.terminalbane.mixin;

import com.terminalbane.core.HolderWard;
import com.terminalbane.core.SilentWatch;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【2026-12-14】**剑御靶子 · 实体 Tick 表移除闸**。
 *
 * <p>attack 的 {@code detachStrongLockedEntities} 在强锁定时直接调
 * {@code EntityTickList.remove(m_156912_)} 把目标从 tick 表摘掉，绕过 setRemoved。这里在
 * tick 表 remove 入口放闸：剑御靶子/傀儡一律不许被第三方从 tick 表移除。
 *
 * <p>只认客观判据，异常放行原版语义（fail-open）。
 */
@Mixin(value = EntityTickList.class, remap = false)
public class SwordWardTickListRemoveMixin {

    @Inject(method = "m_156912_(Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$swordWardTickListRemove(Entity e, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SwordWardTickListRemoveMixin#terminalbane$swordWardTickListRemove")) {
            return;
        }
        try {
            if (e != null && HolderWard.tableRemoveGuard(e)) {
                com.terminalbane.core.GuardEvents.reportThrottled("swordWardTickRm:" + e.getId(),
                        "§5[元设定权柄] §c剑御/持剑玩家：已拦下第三方从 tick 表移除（"
                                + e.getClass().getSimpleName() + "）");
                ci.cancel();
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:SwordWardTickListRemoveMixin#1", t);
        }
    }
}
