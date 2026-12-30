package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneModRegistry;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 防踢/防断（第27轮修1）：注入「玩家断开」的必经点
 * （{@code ServerGamePacketListenerImpl.m_9942_} —— 发送 Disconnect 包 + 关闭连接）。
 * <p>
 * 仅当"调用栈里出现对手模组"（= 对手发起的踢/断）时取消；玩家自己退出（无对手栈帧）不受影响。
 * 用 SRG 名（{@code m_9942_}）+ {@code remap = false} —— 本工程没有 refmap，SRG 名在生产环境可精确寻址。
 * （defaultRequire=0：万一目标名变化，注入静默跳过，不影响游戏。）
 */
@Mixin(value = net.minecraft.server.network.ServerGamePacketListenerImpl.class, remap = false)
public class KickGuardMixin {

    @Inject(method = "m_9942_(Lnet/minecraft/network/chat/Component;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardKick(Component reason, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("KickGuardMixin#terminalbane$guardKick")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("KickGuardMixin#terminalbane$guardKick");
        try {
            // 第31轮修7：通用判定——不看是哪家 mod，只看"是不是第三方发起的断开"
            if (!BaneConfig.kickGuard) {
                return;
            }
            if (BaneModRegistry.fromThirdParty(com.terminalbane.core.BaneModRegistry.snapshotStack())) {
                ci.cancel();
                // 【修1115】节流：13:57 局对手每 tick 调 disconnect，原实现每次都打一行（1917 条/2 分钟）
                //   ⇒ 日志 IO 把帧时间拖到 509ms。计数仍走 GuardEvents 内部累计，只收敛输出频率。
                com.terminalbane.core.GuardEvents.reportThrottled("kickGuard",
                        "防踢/防断：拦截了一次第三方发起的断开");
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:KickGuardMixin#1", ignored);}
    }
}
