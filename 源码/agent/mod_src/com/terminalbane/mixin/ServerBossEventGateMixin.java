package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【车45CZ · 修574】<b>Boss 条点名闸</b>（服务端一侧收口）。
 *
 * <p>治「剑打生物，屏幕上方血条还在」：对手（外部模组 的 {@code 第三方线程}）在服务端反复
 * {@code ServerBossEvent#addPlayer} 重加血条，与我们客户端清道夫形成「清了又加」的拉锯。
 * 本 mixin 在 {@code addPlayer}（SRG {@code m_6543_}）的 HEAD 过一道闸：标题命中
 * 「我方已处决过的目标名」（{@link com.terminalbane.core.Suppressor#ghostNames()}）⇒ 就地取消，
 * 并由 {@link com.terminalbane.core.BossBarGate} 记账 + 重加取证（带写入者栈）。
 *
 * <p>defaultRequire=0 由 mixin 配置的 defaultRequire 决定；方法名用 SRG（{@code remap = false}），
 * 目标名变化时静默跳过，不影响游戏。
 */
@Mixin(value = net.minecraft.server.level.ServerBossEvent.class, remap = false)
public class ServerBossEventGateMixin {

    @Inject(method = "m_6543_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateAddPlayer(net.minecraft.server.level.ServerPlayer player, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ServerBossEventGateMixin#terminalbane$gateAddPlayer")) {
            return;
        }
        try {
            com.terminalbane.core.AppliedMark.hit("ServerBossEventGateMixin#terminalbane$gateAddPlayer");
            if (com.terminalbane.core.BossBarGate.gateAdd((net.minecraft.world.BossEvent) (Object) this, player)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerBossEventGateMixin#1", ignored);}
    }
}
