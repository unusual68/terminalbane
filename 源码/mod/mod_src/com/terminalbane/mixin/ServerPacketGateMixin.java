package com.terminalbane.mixin;

import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【车45DU · 修588 / 车45DV · 修589】<b>服务端收包闸</b>（P7 §3.3；默认审计档）。
 *
 * <p>挂 {@code ServerGamePacketListenerImpl} 六个关键 handler 的 HEAD：
 * SetCreativeModeSlot／ContainerClick／MovePlayer／Interact／ChatCommand／CustomPayload。
 * v1（588）栈判=「进程内第三方伪造」；v2（589）**内容级判据**：
 * 物品类名（创造槽/容器携带物）／通道命名空间／命令文本（危险名+选择器）——命中仅审计（`内K`）。
 * 默认只审计；{@code serverPacketGateBlock=true} 时对「栈判命中」的包拒绝（MovePlayer 永不拒，防回拉）。
 */
@Mixin(value = net.minecraft.server.network.ServerGamePacketListenerImpl.class, remap = false)
public class ServerPacketGateMixin {

    /** 【20261222】服务端 handleInteract 需要玩家句柄（SRG 私有字段，Mixin 编译期绑定）。 */
    @org.spongepowered.asm.mixin.Shadow
    @org.spongepowered.asm.mixin.Final
    private net.minecraft.server.level.ServerPlayer f_9743_;

    @Inject(method = "m_5964_(Lnet/minecraft/network/protocol/game/ServerboundSetCreativeModeSlotPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateCreative(net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket packet,
                                            CallbackInfo ci) {
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gateCreative")) {
            return;
        }
        try {
            int slot = -1;
            String content = null;
            try {
                slot = packet.getSlotNum();
                ItemStack st = packet.getItem();
                if (st != null && !st.isEmpty()) {
                    content = st.getItem().getClass().getName();
                }
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#1", ignored);}
            if (com.terminalbane.core.ServerPacketGate.gate("SetCreativeModeSlot", "slot=" + slot, content)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#2", ignored);}
    }

    @Inject(method = "m_5914_(Lnet/minecraft/network/protocol/game/ServerboundContainerClickPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateContainer(net.minecraft.network.protocol.game.ServerboundContainerClickPacket packet,
                                             CallbackInfo ci) {
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gateContainer")) {
            return;
        }
        try {
            String detail = "?";
            String content = null;
            try {
                detail = "cid=" + packet.getContainerId() + " slot=" + packet.getSlotNum();
                ItemStack st = packet.getCarriedItem();
                if (st != null && !st.isEmpty()) {
                    content = st.getItem().getClass().getName();
                }
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#3", ignored);}
            if (com.terminalbane.core.ServerPacketGate.gate("ContainerClick", detail, content)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#4", ignored);}
    }

    @Inject(method = "m_7185_(Lnet/minecraft/network/protocol/game/ServerboundMovePlayerPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateMove(net.minecraft.network.protocol.game.ServerboundMovePlayerPacket packet,
                                        CallbackInfo ci) {
        // 【修1299】先于原版 handleMovePlayer 校验：NaN/Inf 移动包直接取消，绝不让原版 disconnect 踢人。
        //   这一层独立于 serverPacketGate 审计开关（安全护栏不应被审计开关关掉）。
        try {
            if (com.terminalbane.core.MovePacketGuard.shouldCancel(packet, "handleMovePlayer")) {
                ci.cancel();
                return;
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#moveNaN", ignored);}
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gateMove")) {
            return;
        }
        try {
            // 只审计，永不拒（拒移动包会造成回拉）
            com.terminalbane.core.ServerPacketGate.gate("MovePlayer", detail(packet), null);
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#5", ignored);}
    }

    @Inject(method = "m_6946_(Lnet/minecraft/network/protocol/game/ServerboundInteractPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateInteract(net.minecraft.network.protocol.game.ServerboundInteractPacket packet,
                                            CallbackInfo ci) {
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gateInteract")) {
            return;
        }
        try {
            int id = com.terminalbane.core.ServerPacketGate.intField(packet, "entityId", "f_134030_");
            if (com.terminalbane.core.ServerPacketGate.gate("Interact", "targetId=" + id, null)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#6", ignored);}
    }

    /**
     * 【20261222 · 参照回响物语 handleInteract 拦截】我方剑攻击包接管：只在“原版会拒绝/丢弃”的边界生效
     * （非法攻击目标 掉落物/经验球/箭；或超出原版 6 格交互距离的目标）；普通近战原样交给原版。
     */
    @Inject(method = "m_6946_(Lnet/minecraft/network/protocol/game/ServerboundInteractPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$swordInteractTakeover(
            net.minecraft.network.protocol.game.ServerboundInteractPacket packet, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$swordInteractTakeover")) {
            return;
        }
        try {
            com.terminalbane.core.AppliedMark.hit("ServerPacketGateMixin#terminalbane$swordInteractTakeover");
            net.minecraft.server.level.ServerPlayer sp = this.f_9743_;
            if (sp == null || sp.level() == null
                    || !(sp.level() instanceof net.minecraft.server.level.ServerLevel sl)) {
                return;
            }
            if (com.terminalbane.core.SwordInteractGate.handle(sp, packet, sl)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#swordInteract", ignored);
        }
    }

    @Inject(method = "m_214047_(Lnet/minecraft/network/protocol/game/ServerboundChatCommandPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateCommand(net.minecraft.network.protocol.game.ServerboundChatCommandPacket packet,
                                           CallbackInfo ci) {
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gateCommand")) {
            return;
        }
        try {
            String cmd = "?";
            try {
                String c = packet.command();
                if (c != null) {
                    cmd = c.length() > 120 ? c.substring(0, 120) : c;
                }
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#7", ignored);}
            if (com.terminalbane.core.ServerPacketGate.gate("ChatCommand", cmd, null)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#8", ignored);}
    }

    @Inject(method = "m_7423_(Lnet/minecraft/network/protocol/game/ServerboundCustomPayloadPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gatePayload(net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket packet,
                                           CallbackInfo ci) {
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gatePayload")) {
            return;
        }
        try {
            String detail = "?";
            String content = null;
            try {
                net.minecraft.resources.ResourceLocation id = packet.getIdentifier();
                if (id != null) {
                    detail = id.toString();
                    content = id.getNamespace();
                }
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#9", ignored);}
            if (com.terminalbane.core.ServerPacketGate.gate("CustomPayload", detail, content)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#10", ignored);}
    }

    @Inject(method = "m_7502_(Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateAction(net.minecraft.network.protocol.game.ServerboundPlayerActionPacket packet,
                                         CallbackInfo ci) {
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gateAction")) {
            return;
        }
        try {
            if (com.terminalbane.core.ServerPacketGate.gate("PlayerAction", detail(packet), null)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#11", ignored);}
    }

    @Inject(method = "m_5760_(Lnet/minecraft/network/protocol/game/ServerboundUseItemPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateUseItem(net.minecraft.network.protocol.game.ServerboundUseItemPacket packet,
                                          CallbackInfo ci) {
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gateUseItem")) {
            return;
        }
        try {
            if (com.terminalbane.core.ServerPacketGate.gate("UseItem", detail(packet), null)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#12", ignored);}
    }

    @Inject(method = "m_6371_(Lnet/minecraft/network/protocol/game/ServerboundUseItemOnPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateUseItemOn(net.minecraft.network.protocol.game.ServerboundUseItemOnPacket packet,
                                            CallbackInfo ci) {
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gateUseItemOn")) {
            return;
        }
        try {
            if (com.terminalbane.core.ServerPacketGate.gate("UseItemOn", detail(packet), null)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#13", ignored);}
    }

    @Inject(method = "m_7798_(Lnet/minecraft/network/protocol/game/ServerboundSetCarriedItemPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateCarried(net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket packet,
                                          CallbackInfo ci) {
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gateCarried")) {
            return;
        }
        try {
            if (com.terminalbane.core.ServerPacketGate.gate("SetCarriedItem", detail(packet), null)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#14", ignored);}
    }

    @Inject(method = "m_7965_(Lnet/minecraft/network/protocol/game/ServerboundPickItemPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gatePick(net.minecraft.network.protocol.game.ServerboundPickItemPacket packet,
                                       CallbackInfo ci) {
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gatePick")) {
            return;
        }
        try {
            if (com.terminalbane.core.ServerPacketGate.gate("PickItem", detail(packet), null)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#15", ignored);}
    }

    @Inject(method = "m_6829_(Lnet/minecraft/network/protocol/game/ServerboundEditBookPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateBook(net.minecraft.network.protocol.game.ServerboundEditBookPacket packet,
                                       CallbackInfo ci) {
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一个包闸
        if (!com.terminalbane.core.MixinGate.allow("ServerPacketGateMixin#terminalbane$gateBook")) {
            return;
        }
        try {
            if (com.terminalbane.core.ServerPacketGate.gate("EditBook", detail(packet), null)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerPacketGateMixin#16", ignored);}
    }

    private static String detail(Object o) {
        try {
            return o == null ? "?" : o.getClass().getSimpleName();
        } catch (Throwable t) {
            return "?";
        }
    }
}
