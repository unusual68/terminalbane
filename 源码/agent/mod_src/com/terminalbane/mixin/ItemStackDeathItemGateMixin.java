package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.NativeItemTickGate;
import com.terminalbane.core.DeathItemGuard;
import com.terminalbane.core.MixinGate;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修691】**死亡物品 tick 前拦截**：在 {@code ItemStack.inventoryTick} 的 HEAD，
 * 对护体玩家背包里的死亡物品（第三方覆盖层物品一类）先清零并取消 tick。
 *
 * <p>反编译实证：对手模组 {@code ItemDead.m_6883_}（= Item.inventoryTick）在物品存在于背包时
 * **每 tick** 调 {@code 第三方工具.killPlayer(player)}；每秒一次的 DeathItemSweep 来不及。
 * <p>SRG：{@code ItemStack.m_41666_(Level,Entity,int,boolean)V = inventoryTick}。
 * 只对护体玩家 + 命中死亡物品判据的格子生效；原版/我方物品由判据排除。
 */
@Mixin(value = ItemStack.class, priority = 12000, remap = false)
public class ItemStackDeathItemGateMixin {

    @Inject(method = "m_41666_(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;IZ)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$deathItemTick(Level level, Entity entity, int slot, boolean selected, CallbackInfo ci) {
        AppliedMark.hit("ItemStackDeathItemGateMixin#terminalbane$deathItemTick");
        if (!MixinGate.allow("ItemStackDeathItemGateMixin#terminalbane$deathItemTick")) {
            return;
        }
        // 【修1002】客户端侧：第三方物品的 inventoryTick 若引用 native 方法，Android 无实现
        //   ⇒ UnsatisfiedLinkError 崩 Render thread。客户端这一侧 DeathItemGuard 只做服务端，
        //   这里用通用字节码判据把口子堵上：命中就整段取消（纯视觉 tick，无玩法影响）。
        try {
            if (NativeItemTickGate.block((ItemStack) (Object) this, level)) {
                // 客户端也把这格同步清零：第三方死亡物品事件只按"背包里有没有死亡物品"触发，
                // 光取消物品自己的 tick 挡不住事件；服务端下一 tick 也会清并同步。
                try {
                    ((ItemStack) (Object) this).setCount(0);
                } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ItemStackDeathItemGateMixin#clear", ignored);}
                ci.cancel();
                return;
            }
        } catch (Throwable ignored) { /* 允许：判据失败放行原 tick（服务端死亡物品闸仍在下一段） */ com.terminalbane.core.SilentWatch.note("mixin:ItemStackDeathItemGateMixin#1", ignored);}
        try {
            if (DeathItemGuard.block((ItemStack) (Object) this, entity)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：判据失败放行原 tick，交给 DeathItemSweep 兜底 */ com.terminalbane.core.SilentWatch.note("mixin:ItemStackDeathItemGateMixin#2", ignored);}
    }
}
