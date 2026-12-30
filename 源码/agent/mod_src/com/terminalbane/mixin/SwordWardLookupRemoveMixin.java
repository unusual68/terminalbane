package com.terminalbane.mixin;

import com.terminalbane.core.HolderWard;
import com.terminalbane.core.SilentWatch;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityLookup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【2026-12-14】**剑御靶子 · 实体查找表移除闸**。
 *
 * <p>attack 的 {@code RemovalTechniques.fastRemove/fullChainClear} 与 EcaContainers 收尾直接从
 * {@code EntityLookup} 的 byId/byUuid 表里 remove 靶子，绕过 {@code setRemoved}（那层已被
 * {@link HolderWardEntityMixin} 挡住）。这里在存储层最底层的 {@code remove} 上再放一道闸：
 * 剑御靶子/傀儡一律不许被第三方从查找表摘掉。
 *
 * <p>只认 {@link HolderWard#puppetLock}/{@link HolderWard#dummySwordWardActive} 的客观判据，
 * 正常卸载/玩家不被影响；异常放行原版语义（fail-open，避免卡 tick）。
 */
@Mixin(value = EntityLookup.class, remap = false)
public abstract class SwordWardLookupRemoveMixin {

    @Inject(method = "m_156822_(Lnet/minecraft/world/level/entity/EntityAccess;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$swordWardLookupRemove(EntityAccess access, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SwordWardLookupRemoveMixin#terminalbane$swordWardLookupRemove")) {
            return;
        }
        try {
            if (!(access instanceof Entity e)) {
                return;
            }
            if (HolderWard.tableRemoveGuard(e)) {
                com.terminalbane.core.GuardEvents.reportThrottled("swordWardLookupRm:" + e.getId(),
                        "§5[元设定权柄] §c剑御/持剑玩家：已拦下第三方从实体查找表移除（"
                                + e.getClass().getSimpleName() + "）");
                ci.cancel();
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:SwordWardLookupRemoveMixin#1", t);
        }
    }
}
