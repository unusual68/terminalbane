package com.terminalbane.net;

import com.terminalbane.core.DeathFxQueue;
import com.terminalbane.core.HealthHints;
import com.terminalbane.core.SilentWatch;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;

/** 【20261225】服务端认定的血量/死亡态提示（S2C，terminalbane:hp）。只读镜像 + 死亡动画触发，不参与权限判定。 */
public final class HealthHintPacket {
    public final int entityId;
    public final UUID id;
    public final float hp;
    public final float max;
    public final boolean locked;
    /** true = 刚进入改血死亡态，客户端可播 20 tick 的闪红倒地动画。 */
    public final boolean deathFx;

    public HealthHintPacket(int entityId, UUID id, float hp, float max, boolean locked, boolean deathFx) {
        this.entityId = entityId;
        this.id = id;
        this.hp = hp;
        this.max = max;
        this.locked = locked;
        this.deathFx = deathFx;
    }

    public static void encode(HealthHintPacket m, FriendlyByteBuf buf) {
        buf.writeVarInt(m.entityId);
        buf.writeUUID(m.id);
        buf.writeFloat(m.hp);
        buf.writeFloat(m.max);
        buf.writeBoolean(m.locked);
        buf.writeBoolean(m.deathFx);
    }

    public static HealthHintPacket decode(FriendlyByteBuf buf) {
        return new HealthHintPacket(buf.readVarInt(), buf.readUUID(), buf.readFloat(), buf.readFloat(),
                buf.readBoolean(), buf.readBoolean());
    }

    public static void handle(HealthHintPacket m, Supplier<NetworkEvent.Context> sup) {
        NetworkEvent.Context ctx = sup.get();
        ctx.enqueueWork(() -> {
            try {
                if (m.id != null) {
                    HealthHints.putByUuid(m.id, m.hp, m.max, m.locked);
                }
                if (m.deathFx) {
                    // 【20261225】队列保留兼容（tick/渲染前会消费）；同时经反射桥立即登记到客户端名单，
                    //   不依赖客户端 tick——渲染帧只要画到该 UUID 就能看到闪红+倒地。
                    DeathFxQueue.enqueueRaw(m.entityId, m.id, "packet");
                    com.terminalbane.core.DeathFxClientBridge.beginRaw(m.entityId, m.id, "packet");
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthHintPacket.handle", t);
            }
        });
        ctx.setPacketHandled(true);
    }
}
