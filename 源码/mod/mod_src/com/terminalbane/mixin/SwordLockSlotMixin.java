package com.terminalbane.mixin;

import com.terminalbane.core.SwordLockGate;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【20261227 · C-B 第二阶段】**锁剑模式 · 槽位放置**：{@code Slot.mayPlace(ItemStack)}
 * （SRG {@code m_5857_}，HEAD 可取消）。
 *
 * <p>只在玩家容器点击边界内、锁剑模式开启、点击玩家受保护时，拒绝把自有剑放进玩家自己背包以外的槽位
 * （外部容器/合成格/末影箱等）；玩家自己的背包槽照常放行。内部补剑/整理不在边界内，不受影响。
 * 判定异常由 {@link SwordLockGate} 内部 fail-open 处理，本 handler 只做兜底留痕。
 */
@Mixin(value = Slot.class, remap = false)
public class SwordLockSlotMixin {

    @Inject(method = "m_5857_(Lnet/minecraft/world/item/ItemStack;)Z",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$mayPlace(ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (!com.terminalbane.core.MixinGate.allow("SwordLockSlotMixin#mayPlace")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("SwordLockSlotMixin#mayPlace");
        try {
            if (SwordLockGate.shouldBlockMayPlace((Slot) (Object) this, stack)) {
                cir.setReturnValue(Boolean.FALSE);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("mixin:SwordLockSlotMixin#mayPlace", t);
        }
    }
}
