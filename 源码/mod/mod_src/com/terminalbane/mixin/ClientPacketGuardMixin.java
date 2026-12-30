package com.terminalbane.mixin;

import com.terminalbane.core.ActionLedger;
import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SilentWatch;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修1287】客户端包处理器异常护栏。
 *
 * <p><b>事故链</b>：12-21 16:40/16:42 放出 外部模组 的 某技能实体 时，客户端处理
 * {@code 外部模组:main} 自定义包抛异常 → 原版 {@code Connection.exceptionCaught} 在客户端连接上
 * 会向服务端回发一个 {@code ClientboundDisconnectPacket} → 服务端用 {@code ServerGamePacketListenerImpl}
 * 去接，强转 {@code ClientGamePacketListener} 失败 → 服务端以
 * “此服务器发送了一个无效的数据包” 把玩家踢出世界。
 *
 * <p>这里在 {@code Connection.m_129517_}(genericsFtw) 的 HEAD 截住客户端侧（{@code ClientPacketListener}）
 * 的包分发，自己调用 {@code packet.handle(listener)} 并吞掉异常（合法断线包除外），
 * 避免一个第三方包的处理器异常把单人世界踢回标题画面；异常仍按节流写入日志/台账便于定位。
 */
@Mixin(value = Connection.class, remap = false)
public class ClientPacketGuardMixin {

    @Inject(method = "m_129517_(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private static void terminalbane$guardClientPacket(Packet<?> packet, PacketListener listener, CallbackInfo ci) {
        if (!MixinGate.allow("ClientPacketGuardMixin#terminalbane$guardClientPacket")) {
            return;
        }
        AppliedMark.hit("ClientPacketGuardMixin#terminalbane$guardClientPacket");
        // 只接管客户端侧；服务端/登录阶段保持原版行为（错方向包的 ClassCastException 仍会正常报错）。
        if (!(listener instanceof ClientPacketListener)) {
            return;
        }
        String pn = packet == null ? "null" : packet.getClass().getName();
        // 合法断线包不要吞：服务端主动断开、登录被拒等仍走原版。
        if (pn.endsWith("ClientboundDisconnectPacket") || pn.endsWith("ClientboundLoginDisconnectPacket")) {
            return;
        }
        ci.cancel();
        try {
            @SuppressWarnings("unchecked")
            Packet<PacketListener> raw = (Packet<PacketListener>) packet;
            raw.handle(listener);
        } catch (Throwable t) {
            // 【20261222】正常跨线程重调度：客户端包处理器里的 PacketUtils.ensureRunningOnSameThread 在非主线程
            //   会先把 handle 排回主线程，再抛 RunningOnDifferentThreadException；原版 Connection.channelRead0
            //   的 try/catch 表本来就是忽略这个异常。旧版把它当“处理器异常”记日志/台账（日志里 300+ 条
            //   `修1287 … Clientbound*Packet｜cause=…RunningOnDifferentThreadException` 全是正常调度）。
            //   这里与原先语义对齐：静默忽略（任务已在主线程队列里），不吞真实异常、不计护栏失败。
            if (t != null && t.getClass().getName().endsWith("RunningOnDifferentThreadException")) {
                return;
            }
            // 【20261225】兜底：第三方 Mixin 在 handler HEAD 抛异常时，原版包处理已被异常中断（例如
            //   11:56 局 某内容模组 的 MxClientPacketListener 在 Move/Teleport/Remove 包上 NPE ⇒ 客户端
            //   实体移除/移动全部不落地、残影堆积）。这里至少把“移除实体包”按 id 直接摘掉客户端副本。
            try {
                if (packet instanceof net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket rem) {
                    net.minecraft.client.Minecraft mcFb = net.minecraft.client.Minecraft.getInstance();
                    if (mcFb != null && mcFb.level != null) {
                        for (int id : rem.getEntityIds().toIntArray()) {
                            try {
                                mcFb.level.removeEntity(id, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                            } catch (Throwable ignored2) {
                                /* 允许：单 id 失败继续下一个 */
                            }
                        }
                    }
                }
            } catch (Throwable ignoredFb) {
                /* 允许：兜底失败不能盖过原护栏 */
            }
            try {
                GuardEvents.reportThrottled("clientPacketGuard:" + pn,
                        "[修1287 客户端包异常护栏] 已吞掉客户端包处理器异常（不再回发断线包踢自己）：packet=" + pn
                                + "｜cause=" + t);
                SilentWatch.note("clientPacketGuard:" + pn, t);
                ActionLedger.record("clientPacketGuard", "吞掉客户端包处理器异常：" + pn + "｜" + t);
            } catch (Throwable ignored) {
                /* 允许：护栏自身失败也不能再抛回去 */
            }
        }
    }
}
