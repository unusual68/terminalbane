package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【车45DC/DD · 修576】<b>Boss 条「直发包闸」（客户端侧）</b>。
 *
 * <p>修574 的服务端闸只守 {@code ServerBossEvent#addPlayer} 路径；对手若<b>直发 ADD 包</b>（绕过 addPlayer），
 * 客户端仍会把血条加进 overlay。本 mixin 在 {@code BossHealthOverlay.update}（SRG {@code m_93711_}）的 HEAD
 * 过第二道闸：ADD 型且事件名命中「我方在案目标名」⇒ 取消 ⇒ 血条根本不会进 overlay。
 *
 * <p>判据/记账全在 {@link com.terminalbane.core.BossBarGate#guardClientPacket(Object)}：
 * 结构判据（操作类型名含 "add"）、移除/进度/改名包一律放行、命中台账 `[车45CZ 血条闸·直发包拦截]`；
 * 开关沿用 {@code bossBarGate}；目标名变化时静默跳过（remap = false + SRG 名）。
 */
@Mixin(value = net.minecraft.client.gui.components.BossHealthOverlay.class, remap = false)
public class BossHealthOverlayGateMixin {

    @Inject(method = "m_93711_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateUpdate(net.minecraft.network.protocol.game.ClientboundBossEventPacket packet, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("BossHealthOverlayGateMixin#terminalbane$gateUpdate")) {
            return;
        }
        try {
            com.terminalbane.core.AppliedMark.hit("BossHealthOverlayGateMixin#terminalbane$gateUpdate");
            if (com.terminalbane.core.BossBarGate.guardClientPacket(packet)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:BossHealthOverlayGateMixin#1", ignored);}
    }

    /**
     * 【修1107 血条防御】update 类包查无此血条 ⇒ 忽略（原版此处必然 NPE）。
     *
     * <p>12-04 局 13:03:59 实证 8 条 {@code NullPointerException}（{@code LerpingBossEvent.m_142711_}
     * on null map.get）——血条先被移除、对手仍刷进度/改名包。与上面的 ADD 闸同款模式：
     * core 侧 {@link com.terminalbane.core.BossBarGate#guardStaleUpdate} 反射判据（零符号引用），
     * this 以 Object 传出（合并后即 BossHealthOverlay 实例）。
     */
    @Inject(method = "m_93711_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardStaleUpdate(net.minecraft.network.protocol.game.ClientboundBossEventPacket packet, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("BossHealthOverlayGateMixin#terminalbane$guardStaleUpdate")) {
            return;
        }
        try {
            if (com.terminalbane.core.BossBarGate.guardStaleUpdate(packet, this)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:BossHealthOverlayGateMixin#2", ignored);}
    }

    /**
     * 【20261222 · P0-1/P1-8】血条**绘制层**闸门：即使血条事件已经进了 overlay（服务端重加、
     * 直发包或旧版本残留），真正画到屏幕上也必须按标题再过一次「已处决目标」判据。
     * <p>两版 drawBar（4 参 / 6 参）都注入：4 参版内部会转调 6 参版，重复 cancel 无害。
     */
    @Inject(method = "m_280106_(Lnet/minecraft/client/gui/GuiGraphics;IILnet/minecraft/world/BossEvent;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$hideDrawBar4(net.minecraft.client.gui.GuiGraphics gui,
                                           int x, int y, net.minecraft.world.BossEvent bar,
                                           CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("BossHealthOverlayGateMixin#terminalbane$hideDrawBar4")) {
            return;
        }
        try {
            com.terminalbane.core.AppliedMark.hit("BossHealthOverlayGateMixin#terminalbane$hideDrawBar4");
            if (bar != null && com.terminalbane.core.BossBarGate.hideTitle(bar.getName())) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:BossHealthOverlayGateMixin#draw4", ignored);}
    }

    @Inject(method = "m_280093_(Lnet/minecraft/client/gui/GuiGraphics;IILnet/minecraft/world/BossEvent;II)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$hideDrawBar6(net.minecraft.client.gui.GuiGraphics gui,
                                           int x, int y, net.minecraft.world.BossEvent bar,
                                           int width, int height, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("BossHealthOverlayGateMixin#terminalbane$hideDrawBar6")) {
            return;
        }
        try {
            com.terminalbane.core.AppliedMark.hit("BossHealthOverlayGateMixin#terminalbane$hideDrawBar6");
            if (bar != null && com.terminalbane.core.BossBarGate.hideTitle(bar.getName())) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:BossHealthOverlayGateMixin#draw6", ignored);}
    }
}
