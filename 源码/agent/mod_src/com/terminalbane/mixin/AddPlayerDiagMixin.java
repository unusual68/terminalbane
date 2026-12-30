package com.terminalbane.mixin;

import net.minecraft.network.protocol.game.ClientboundAddPlayerPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修902 · 裸靶可见性诊断】**客户端到底有没有收到 AddPlayer**。
 *
 * <p>23:37 那局：服务端台账证明 `getEntity=true / 玩家列表=true / 已向 1 个真客户端补发
 * PlayerInfo+AddPlayer`，但客户端 `[修682 实体数]` 仍是 1、`[修901 客户端登记]` 一条都没有。
 * 分不清是"包没到"还是"包到了但客户端没建实体"。
 *
 * <p>本 Mixin 挂在包处理入口，**每收到一个 AddPlayer 就记一次**（含 id / uuid / 名字 / 位置）：
 * <ul>
 *   <li>有这行 ⇒ 包到了，问题在客户端建实体那一步（下一步查 handleAddPlayer 的早期 return）；</li>
 *   <li>没这行 ⇒ 包根本没到（连的是别的连接/被网关拦），与 PlayerInfo 一起查。</li>
 * </ul>
 * 只记录，不改任何行为。
 */
@Mixin(value = ClientboundAddPlayerPacket.class, remap = false)
public class AddPlayerDiagMixin {

    @Inject(method = "m_5797_(Lnet/minecraft/network/protocol/game/ClientGamePacketListener;)V",
            at = @At("HEAD"), remap = false)
    private void terminalbane$diagAddPlayer(net.minecraft.network.protocol.game.ClientGamePacketListener listener,
                                            CallbackInfo ci) {
        try {
            ClientboundAddPlayerPacket self = (ClientboundAddPlayerPacket) (Object) this;
            // 【修941】顺手报"客户端有没有这个 uuid 的 PlayerInfo 条目"——
            //   `ClientPacketListener.handleAddPlayer` 的第一句就是查它，查不到就静默 return（不建实体）。
            String info = "?";
            try {
                net.minecraft.client.multiplayer.ClientPacketListener cpl =
                        net.minecraft.client.Minecraft.getInstance().getConnection();
                if (cpl != null) {
                    Object pi = null;
                    for (String mn : new String[]{"m_104949_", "getPlayerInfo"}) {
                        try {
                            java.lang.reflect.Method m = cpl.getClass().getMethod(mn, java.util.UUID.class);
                            m.setAccessible(true);
                            pi = m.invoke(cpl, self.getPlayerId());
                            break;
                        } catch (Throwable ignored) { /* 换下一个名字 */ com.terminalbane.core.SilentWatch.note("mixin:AddPlayerDiagMixin#1", ignored);}
                    }
                    info = (pi != null) ? "有" : "无";
                }
            } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:AddPlayerDiagMixin#2", ignored);}
            com.terminalbane.core.GuardEvents.reportThrottled(
                    "addPlayerDiag:" + self.getPlayerId() + ":" + self.getEntityId(),
                    "[修902 收包] AddPlayer 到达客户端｜entityId=" + self.getEntityId()
                            + "｜uuid=" + self.getPlayerId()
                            + "｜PlayerInfo=" + info
                            + "｜pos=" + String.format(java.util.Locale.ROOT, "%.1f,%.1f,%.1f",
                            self.getX(), self.getY(), self.getZ()));
        } catch (Throwable ignored) { /* 允许：诊断失败不影响收包 */ com.terminalbane.core.SilentWatch.note("mixin:AddPlayerDiagMixin#3", ignored);}
    }
}
