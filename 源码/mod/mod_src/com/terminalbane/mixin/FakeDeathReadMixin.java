package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.FakeDeathRead;
import com.terminalbane.core.MixinGate;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修737 · 通用做法：ZeroHealthMixin】假死读数：{@code getHealth} 直接返回 0。
 *
 * <p>只对 {@link FakeDeathRead} 名册里的目标生效（处决链标记、TTL 到期自动解除）。
 * 引擎读到 0 会自己走 {@code tickDeath → remove}，全程不经过目标的 {@code hurt/die/setHealth}，
 * 所以"免伤/免死事件取消"对它无效。
 *
 * <p>热路径：先看配置静态布尔 + 名册是否为空，两者都便宜；只有命中才写 AppliedMark。
 */
@Mixin(value = LivingEntity.class, remap = false, priority = 12000)
public class FakeDeathReadMixin {

    @Inject(method = "m_21223_()F", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$fakeDeathRead(CallbackInfoReturnable<Float> cir) {
        if (!FakeDeathRead.readsZero((LivingEntity) (Object) this)) {
            return;
        }
        if (!MixinGate.allow("FakeDeathReadMixin#getHealth")) {
            return;
        }
        AppliedMark.hit("FakeDeathReadMixin#getHealth");
        // 【修1218】同一 getHealth 上有多个 HEAD 注入，前序已定返回值就不覆盖
        if (cir.isCancelled()) {
            return;
        }
        cir.setReturnValue(0.0F);
    }
}
