package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 修664：覆盖直接 DataItem.setValue（含同步包 assignValues）的血槽写入口。 */
@Mixin(targets = "net.minecraft.network.syncher.SynchedEntityData$DataItem", remap = false)
public class FakeHolderDataItemMixin {
    @Inject(method = "m_135397_(Ljava/lang/Object;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$preventHealthWrite(Object value, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("FakeHolderDataItemMixin#terminalbane$preventHealthWrite")) return;
        com.terminalbane.core.AppliedMark.hit("FakeHolderDataItemMixin#terminalbane$preventHealthWrite");
        if (com.terminalbane.core.FakeHolderDataGuard.blockItem(this, value)) ci.cancel();
    }
}
