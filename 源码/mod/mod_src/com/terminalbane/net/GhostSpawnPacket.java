package com.terminalbane.net;

import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

/**
 * 【修945】**裸靶幻影包**：服务端告诉客户端"在这个位置放一个玩家外观实体（用这个 id）"。
 *
 * <p>为什么要自建通道：裸靶子是 `ServerPlayer`，客户端要显示它必须先在 `playerInfoMap` 里
 * 有对应条目（`ClientPacketListener.handleAddPlayer` 的硬前提）。实测多轮：AddPlayer 到了、
 * PlayerInfo 从没到（日志 `PlayerInfo=无` 反复出现），换包/换顺序都没根治。
 *
 * <p>于是换成**不依赖原版玩家链**：客户端自己造一个 `RemotePlayer`（同 uuid / 同 entity id / 同坐标）
 * 塞进 `ClientLevel`。渲染、瞄准、左键命中全部照常；攻击包按 **entity id** 回到服务端，
 * 服务端解析到的仍然是真的裸靶子 —— 命中链路闭环。
 */
public class GhostSpawnPacket {

    /** 【修1081-M5】GhostClient.spawn 反射句柄缓存（解析一次，后续直接 invoke）。 */
    private static volatile java.lang.reflect.Method SPAWN_METHOD;
    /** 【修1081-M5】客户端类缺失标记（专用服务器只留痕一次，不再每包重试）。 */
    private static volatile boolean SPAWN_LOOKUP_FAILED = false;

    public final UUID uuid;
    public final String name;
    public final int entityId;
    public final double x;
    public final double y;
    public final double z;
    public final float yaw;
    public final float pitch;

    public GhostSpawnPacket(UUID uuid, String name, int entityId,
                            double x, double y, double z, float yaw, float pitch) {
        this.uuid = uuid;
        this.name = name == null ? "bare" : name;
        this.entityId = entityId;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
    }

    public static void encode(GhostSpawnPacket m, FriendlyByteBuf buf) {
        buf.writeUUID(m.uuid);
        buf.writeUtf(m.name, 64);
        buf.writeVarInt(m.entityId);
        buf.writeDouble(m.x);
        buf.writeDouble(m.y);
        buf.writeDouble(m.z);
        buf.writeFloat(m.yaw);
        buf.writeFloat(m.pitch);
    }

    public static GhostSpawnPacket decode(FriendlyByteBuf buf) {
        return new GhostSpawnPacket(buf.readUUID(), buf.readUtf(64), buf.readVarInt(),
                buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readFloat(), buf.readFloat());
    }

    public static void handle(GhostSpawnPacket m, java.util.function.Supplier<NetworkEvent.Context> sup) {
        NetworkEvent.Context ctx = sup.get();
        // 【修947】必须在**主线程**建实体：ClientLevel 的实体表不是线程安全的，渲染集合也只在主线程读。
        //   enqueueWork = Minecraft 主线程队列（日志里的 `Render thread` 就是它）⇒ 这里先落一行线程名，
        //   以后"包到了但没生成"能一眼分清是"没进主线程"还是"进了主线程没入表"。
        ctx.enqueueWork(() -> {
            try {
                com.terminalbane.core.GuardEvents.reportThrottled("ghostRecv947:" + m.entityId,
                        "[修947 收包] 幻影包进主线程｜id=" + m.entityId + "｜uuid=" + m.uuid
                                + "｜线程=" + Thread.currentThread().getName());
            } catch (Throwable ignored) {
                /* 允许：自证日志失败不影响生成 */
            }
            try {
                // 客户端类只在客户端加载：用反射调，避免专用服务器类加载问题
                // 【修1081-M5】解析结果缓存：每张幻影包都 Class.forName+getMethod（热路径）。
                //   缓存负结果（专用服务器上客户端类永远不存在）⇒ 只报一次，不再每包重试。
                java.lang.reflect.Method mth = SPAWN_METHOD;
                if (mth == null && !SPAWN_LOOKUP_FAILED) {
                    Class<?> c = Class.forName("com.terminalbane.client.GhostClient");
                    mth = c.getMethod("spawn", UUID.class, String.class, int.class,
                            double.class, double.class, double.class, float.class, float.class);
                    SPAWN_METHOD = mth;
                }
                if (mth != null) {
                    mth.invoke(null, m.uuid, m.name, Integer.valueOf(m.entityId),
                            Double.valueOf(m.x), Double.valueOf(m.y), Double.valueOf(m.z),
                            Float.valueOf(m.yaw), Float.valueOf(m.pitch));
                }
            } catch (Throwable t) {
                // 【修947】旧版这里是 `catch (Throwable ignored)`：Class.forName / 反射签名一变就完全静默，
                //   日志里既没有成功也没有失败。失败必须留痕。
                // 【修1081-M5】客户端类缺失（专用服务器）只留痕一次：SPAWN_LOOKUP_FAILED 拦住每包刷屏。
                if (t instanceof ClassNotFoundException || t instanceof NoClassDefFoundError) {
                    if (!SPAWN_LOOKUP_FAILED) {
                        SPAWN_LOOKUP_FAILED = true;
                        com.terminalbane.core.SilentWatch.note("GhostSpawnPacket.handle", t);
                    }
                } else {
                    com.terminalbane.core.GuardEvents.reportThrottled("ghostHandleFail:" + m.entityId,
                            "[修947 收包] 幻影处理失败｜id=" + m.entityId
                                    + "｜" + t.getClass().getSimpleName() + "：" + t.getMessage());
                    com.terminalbane.core.SilentWatch.note("GhostSpawnPacket.handle", t);
                }
            }
        });
        ctx.setPacketHandled(true);
    }
}
