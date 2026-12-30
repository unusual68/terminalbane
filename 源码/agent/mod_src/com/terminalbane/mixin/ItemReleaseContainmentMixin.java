package com.terminalbane.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 右键释放的**异常兜底**（2026-11-03 实机定因）。
 *
 * <p>本局 23:05:46 崩溃栈：{@code ServerboundPlayerActionPacket} →
 * {@code LivingEntity.releaseUsingItem} → 第三方 {@code VanShRadiantSun.useRemove} →
 * {@code ExceptionInInitializerError: NoSuchFieldException: theUnsafe}。
 * 第三方在释放回调里做静态初始化，失败后异常直接冒到服务器 tick，整局被打断。
 *
 * <p>做法：只把 {@code ItemStack.releaseUsing} 这一次调用包起来 —— 正常时原样转发；
 * 抛 {@code Throwable} 时记账并**清空使用中状态**（等价于原版 {@code stopUsingItem()}），
 * 让这一下释放变成“没生效”，而不是“服务器崩掉”。
 *
 * <p>边界：
 * <ul>
 *   <li>只影响**释放**这一条路径；开火/蓄力/伤害链一律不动；</li>
 *   <li>不改 Unsafe 防线：拦截仍会拦截，这里只负责不让拦截的后果炸掉服务器；</li>
 *   <li>受 {@link com.terminalbane.core.MixinGate} 单项关闭与 safeMode 管辖。</li>
 * </ul>
 */
@Mixin(value = LivingEntity.class, remap = false)
public class ItemReleaseContainmentMixin {

    private static final String RELEASE = "Lnet/minecraft/world/item/ItemStack;m_41674_(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/LivingEntity;I)V";

    @Redirect(method = "m_21253_()V",
            at = @At(value = "INVOKE", target = RELEASE), remap = false)
    private void terminalbane$containRelease(net.minecraft.world.item.ItemStack stack,
                                             net.minecraft.world.level.Level level,
                                             LivingEntity self, int useDuration) {
        com.terminalbane.core.AppliedMark.hit("ItemReleaseContainmentMixin#terminalbane$containRelease");
        if (!com.terminalbane.core.MixinGate.allow(
                "ItemReleaseContainmentMixin#terminalbane$containRelease")) {
            stack.releaseUsing(level, self, useDuration);
            return;
        }
        try {
            stack.releaseUsing(level, self, useDuration);
        } catch (Throwable t) {
            try {
                self.stopUsingItem();
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ItemReleaseContainmentMixin#1", ignored);}
            try {
                String who = self instanceof ServerPlayer sp && sp.getGameProfile() != null
                        ? sp.getGameProfile().getName() : String.valueOf(self.getType());
                com.terminalbane.core.GuardEvents.reportThrottled(
                        "releaseContain:" + self.getId(),
                        "右键释放异常已隔离（" + who + "，物品=" + stack.getItem() + "）：" + t);
                com.terminalbane.core.ActionLedger.record("releaseContained",
                        "隔离右键释放异常：" + t);
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ItemReleaseContainmentMixin#2", ignored);}
        }
    }
}
