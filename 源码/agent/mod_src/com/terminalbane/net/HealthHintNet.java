package com.terminalbane.net;

import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.SilentWatch;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225】血量镜像通道（terminalbane:hp）：单人局有本地内存桥，独立服务器靠这个包把
 * 服务端认定血量发给出手的玩家；客户端 {@code HealthHints} 表收到后血条直接显示服务端值。
 * 只读、S2C、每目标每次改血/钉血节流发送；通道注册失败也不影响游戏。
 */
public final class HealthHintNet {
    private static final String PROTO = "1";
    private static SimpleChannel CHANNEL;
    private static boolean inited;
    private static final AtomicLong SENT = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();

    private HealthHintNet() {
    }

    public static synchronized void register() {
        if (inited) {
            return;
        }
        inited = true;
        try {
            CHANNEL = NetworkRegistry.newSimpleChannel(
                    new ResourceLocation("terminalbane", "hp"),
                    () -> PROTO, PROTO::equals, PROTO::equals);
            CHANNEL.registerMessage(0, HealthHintPacket.class,
                    HealthHintPacket::encode, HealthHintPacket::decode, HealthHintPacket::handle,
                    Optional.of(NetworkDirection.PLAY_TO_CLIENT));
            GuardEvents.reportThrottled("healthHintNetRegister",
                    "[20261225 血量镜像] 通道已注册：terminalbane:hp（S2C）");
        } catch (Throwable t) {
            CHANNEL = null;
            SilentWatch.note("HealthHintNet.register", t);
            GuardEvents.reportThrottled("healthHintNetRegisterFail",
                    "[20261225 血量镜像] 通道注册失败：" + t.getClass().getSimpleName());
        }
    }

    /** 把一次改血后的“服务端认定血量”发给该玩家（无连接/通道未注册时静默跳过）。 */
    public static void send(ServerPlayer player, LivingEntity target, float hp, float max, boolean locked) {
        send(player, target, hp, max, locked, false);
    }

    /** 【20261225】deathFx=true 时客户端顺带播放 20 tick 的闪红倒地动画。 */
    public static void send(ServerPlayer player, LivingEntity target, float hp, float max, boolean locked,
                            boolean deathFx) {
        try {
            if (player == null || target == null || CHANNEL == null) {
                return;
            }
            if (player.connection == null || player.connection.connection == null) {
                return;
            }
            CHANNEL.sendTo(new HealthHintPacket(target.getId(), target.getUUID(), hp, max, locked, deathFx),
                    player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
            SENT.incrementAndGet();
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.note("HealthHintNet.send", t);
        }
    }

    public static String line() {
        return "血量镜像包=发" + SENT.get() + "/败" + FAILED.get();
    }
}
