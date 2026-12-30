package com.terminalbane.mixin;

import com.terminalbane.core.SwordSweep;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * **挥剑钩子**（第31轮修49）：把"我方剑的自带判定"挂到 {@code LivingEntity.swing} 上。
 * <p>
 * 为什么选 swing：玩家**按左键**时客户端一定会调 {@code swing} 并发
 * {@code ServerboundSwingPacket}，服务端 {@code ServerGamePacketListenerImpl.handleAnimate}
 * 又会调 {@code player.swing(hand)} ——**无论原版有没有选中目标都会走这里**。
 * 所以即使对手让自己"选不到"（不可拾取 / 空判定箱 / 取消 hurt），我们依然能拿到这次挥剑。
 * <p>
 * SRG 核对：{@code LivingEntity.m_6674_(Lnet/minecraft/world/InteractionHand;)V}
 * = {@code swing(InteractionHand)}（javap 实测；{@code ServerPlayer} 覆写里也是调 Player/LivingEntity 的实现）。
 */
@Mixin(value = LivingEntity.class, remap = false)
public class SwordSweepMixin {

    @Inject(method = "m_6674_(Lnet/minecraft/world/InteractionHand;)V",
            at = @At("TAIL"), remap = false)
    private void terminalbane$sweep(InteractionHand hand, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("SwordSweepMixin#terminalbane$sweep");
        try {
            SwordSweep.onSwing((LivingEntity) (Object) this, hand);
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:SwordSweepMixin#1", ignored);}
    }
}