package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【第32轮修244 f1】自定义网络包审计（攻防 #17：SimpleChannel 自定义 payload 可藏复活指令）。
 * <p>注入 {@code ClientPacketListener#m_7413_}（handleCustomPayload，javap 实锤；channel 访问器
 * {@code m_132042_}、数据 {@code m_132045_} 一并实锤）。
 * <p>形状判据（结构性，不看 mod 名）：channel 命名空间不是 {@code minecraft}（= 原版之外的自定义通道）
 * ⇒ 记账点名（节流）：<b>自定义通道审计，复活指令可藏在这里</b>。只审计不拦（拦了会断正常 mod 联机协议；
 * 真要拦按 channel 白名单收紧是后续项）。
 */
@Mixin(value = ClientPacketListener.class, remap = false)
public class CustomPayloadAuditMixin {
    @Inject(method = "m_7413_(Lnet/minecraft/network/protocol/game/ClientboundCustomPayloadPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$auditPayload(ClientboundCustomPayloadPacket p, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("CustomPayloadAuditMixin#terminalbane$auditPayload")) {
            return;
        }
        // 【修626-AS · B】**自定义包闸**：点名对手的自定义通道 / 载荷里带我方实体 UUID 的"复活指令" ⇒ 拒收。
        //   （实机实证：`channel=mcreator_sword_mod:…（复活/重建指令）` —— 旧版只审计不拦。）
        try {
            if (com.terminalbane.core.CustomPayloadGate.guard(p)) {
                try {
                    com.terminalbane.core.WarfareAudit.notePacket("custom-gate", true);
                } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:CustomPayloadAuditMixin#warfare2", ignored);}
                ci.cancel();
                return;
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:CustomPayloadAuditMixin#1", ignored);}
        com.terminalbane.core.AppliedMark.hit("CustomPayloadAuditMixin#terminalbane$auditPayload");
        try {
            // 【修626-BW】原为 "if (!<常量>) { … }" 的死块（常量恒真 ⇒ 永不执行），已移除
            String id = "";
            int size = 0;
            try {
                // 编译期=mojmap（getIdentifier/getData）；注入点的 m_7413_ 走 remap=false 直通 SRG（运行时）
                Object rl = p.getIdentifier();
                id = rl == null ? "" : rl.toString();
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:CustomPayloadAuditMixin#2", ignored);}
            try {
                net.minecraft.network.FriendlyByteBuf buf = p.getData();
                size = buf == null ? 0 : buf.readableBytes();
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:CustomPayloadAuditMixin#3", ignored);}
            // 【修284 叙事守恒⑮】payload 正文冒充我方签名 → 必拦（去针对化判据：判我方签名，不判对手 mod 名）。
            //（逆向实锤：对手 InformationPacket→Client.chat 可注入任意聊天；带我方「[元设定权柄]」签名=欺骗意图实锤）
            try {
                net.minecraft.network.FriendlyByteBuf b284 = p.getData();
                if (b284 != null) {
                    int ri = b284.readerIndex();
                    String raw284 = b284.toString(ri, b284.readableBytes(),
                            java.nio.charset.StandardCharsets.UTF_8);
                    b284.readerIndex(ri);
                    if (raw284.contains("[元设定权柄]")) {
                        GuardEvents.reportThrottled("sig284:" + id,
                                "【修284 叙事守恒】第三方 payload 冒充我方签名 → 已拦截（聊天欺骗面）");
                        ci.cancel();
                        return;
                    }
                }
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:CustomPayloadAuditMixin#4", ignored);}
            if (!id.startsWith("minecraft:")) {
                // 【修1221】对手通道完整审计：频次/时间/通道名进统一审计台（不存 payload 正文）
                try {
                    com.terminalbane.core.WarfareAudit.notePacket(id, false);
                } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:CustomPayloadAuditMixin#warfare", ignored);}
                GuardEvents.reportThrottled("payload244:" + id,
                        "【修244 f1】自定义网络包：channel=" + id + " bytes=" + size
                                + "（自定义通道审计——复活/重建指令可藏在这里）");
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:CustomPayloadAuditMixin#5", ignored);}
    }
}
