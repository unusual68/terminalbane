package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 修664：在原对象离开底层表之前阻断，正常实体、停服、显式清理放行。 */
@Mixin(targets = "net.minecraft.world.level.entity.EntityLookup", remap = false)
public class FakeHolderLookupRemoveMixin {
    @Inject(method = "m_156822_(Lnet/minecraft/world/level/entity/EntityAccess;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$preventDetach(net.minecraft.world.level.entity.EntityAccess access, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("FakeHolderLookupRemoveMixin#terminalbane$preventDetach")) return;
        com.terminalbane.core.AppliedMark.hit("FakeHolderLookupRemoveMixin#terminalbane$preventDetach");
        if (access instanceof net.minecraft.world.entity.Entity
                && com.terminalbane.core.FakeHolderWard.preventDetach((net.minecraft.world.entity.Entity) access)) {
            ci.cancel();
        }
    }
}
