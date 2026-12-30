package com.terminalbane.mixin;

import com.terminalbane.core.RemoveGuard;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【第32轮修156】“深层免删 · Transient 段回调”（通用做法：外部防打击实现实体保护套的段回调层）：
 * 第三方经 {@code TransientEntitySectionManager$Callback.onRemove}（SRG m_142472_）摘除
 * “我方目标（玩家 / 剑掉落物）” → 取消；原版流程不受影响。
 * <p>用 targets 字符串引用（目标类为包私有）；defaultRequire=0 保底。
 */
@Mixin(targets = "net.minecraft.world.level.entity.TransientEntitySectionManager$Callback", remap = false)
public class SectionRemoveGuardTransientMixin<T extends net.minecraft.world.level.entity.EntityAccess> {

    @Shadow
    @Final
    private T f_157668_;

    @Inject(method = "m_142472_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardRemove(net.minecraft.world.entity.Entity.RemovalReason reason, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SectionRemoveGuardTransientMixin#terminalbane$guardRemove")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("SectionRemoveGuardTransientMixin#terminalbane$guardRemove");
        try {
            if (this.f_157668_ instanceof net.minecraft.world.entity.Entity entity
                    && com.terminalbane.core.FakeHolderWard.preventRemoval(entity, reason)) {
                ci.cancel();
                return;
            }
            if (RemoveGuard.shouldGuard(this.f_157668_)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:SectionRemoveGuardTransientMixin#1", ignored);}
    }
}
