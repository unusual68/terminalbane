package com.terminalbane.mixin;

import com.terminalbane.core.SwordLockGate;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【20261227 · C-B 第二阶段】**装备槽写入保护**：{@code Player.setItemSlot(EquipmentSlot, ItemStack)}
 * （SRG {@code m_8061_}，HEAD 可取消）。
 *
 * <p>HEAD 读取当前槽旧值后交给 {@link SwordLockGate#shouldBlockSetItemSlot}：
 * <ul>
 *   <li>第三方调用栈把装备槽里的自有剑替换成非剑 ⇒ 取消（窄版，与锁剑开关无关）；</li>
 *   <li>锁剑模式 + 受保护玩家把自有剑写入非手部装备槽（头/胸/腿/脚）⇒ 取消；</li>
 *   <li>玩家在主手/副手/背包之间的正常切换（{@code HAND} 槽）以及把剑换下/丢弃不拦。</li>
 * </ul>
 * 判定异常由 {@link SwordLockGate} fail-open；本 handler 兜底留痕。
 */
@Mixin(value = Player.class, remap = false)
public class PlayerSetItemSlotGuardMixin {

    @Inject(method = "m_8061_(Lnet/minecraft/world/entity/EquipmentSlot;Lnet/minecraft/world/item/ItemStack;)V",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$guardSetItemSlot(EquipmentSlot slot, ItemStack stack, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("PlayerSetItemSlotGuardMixin#setItemSlot")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("PlayerSetItemSlotGuardMixin#setItemSlot");
        try {
            Player self = (Player) (Object) this;
            ItemStack current = self.getItemBySlot(slot);
            if (SwordLockGate.shouldBlockSetItemSlot(self, slot, stack, current)) {
                ci.cancel();
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("mixin:PlayerSetItemSlotGuardMixin#setItemSlot", t);
        }
    }
}
