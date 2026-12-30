package com.terminalbane.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

/**
 * 【修1104】**幽灵实锤反馈包**：服务端告诉所有客户端"这个 entityId 在服务端实体表里不存在"。
 *
 * <p>触发源：{@code InteractGhostProbeMixin} 卡在 {@code ServerboundInteractPacket.m_179603_}
 * （getTarget，按 entityId 查实体表）的 RETURN —— javap SRG jar 反编译铁证：
 * {@code handleInteract} 里查无此实体时 {@code ifnull 102} 直接 return，**零日志、零反馈**。
 * 客户端却留着副本（渲染+碰撞箱都在，准心能选中）⇒ 剑一剑一剑被静默丢弃 ⇒ "看得见、打不中"。
 *
 * <p>客户端收到后：按 id 在 {@code ClientLevel} 里找副本，命中即整摘
 * （{@code ClientGhostDrop.drop}：removeEntity + entityStorage 双表摘除 + 补移除态）。
 * 谁打了幽灵，谁的幽灵就地消失 —— 不用再等 500ms 扫描名单命中。
 *
 * <p>广播语义：幽灵副本可能同时存在于多个客户端（对手假包发给所有客户端），
 * 广播让所有客户端的同一 id 副本一并清理；没有该副本的客户端只会记账一行，零副作用。
 */
public class GhostMissPacket {

    /** 【修1104】GhostClient 侧反射句柄缓存（解析一次，后续直接 invoke；专用服务器只留痕一次）。 */
    private static volatile java.lang.reflect.Method MISS_METHOD;
    /** 【修1104】客户端类缺失标记。 */
    private static volatile boolean MISS_LOOKUP_FAILED = false;

    public final int entityId;

    public GhostMissPacket(int entityId) {
        this.entityId = entityId;
    }

    public static void encode(GhostMissPacket m, FriendlyByteBuf buf) {
        buf.writeVarInt(m.entityId);
    }

    public static GhostMissPacket decode(FriendlyByteBuf buf) {
        return new GhostMissPacket(buf.readVarInt());
    }

    public static void handle(GhostMissPacket m, java.util.function.Supplier<NetworkEvent.Context> sup) {
        NetworkEvent.Context ctx = sup.get();
        // 【修1104】摘实体必须回主线程（ClientLevel 实体表不是线程安全的；同修947 的定则）
        ctx.enqueueWork(() -> {
            try {
                java.lang.reflect.Method mth = MISS_METHOD;
                if (mth == null && !MISS_LOOKUP_FAILED) {
                    Class<?> c = Class.forName("com.terminalbane.client.GhostMissClient");
                    mth = c.getMethod("handle", int.class);
                    MISS_METHOD = mth;
                }
                if (mth != null) {
                    mth.invoke(null, Integer.valueOf(m.entityId));
                }
            } catch (Throwable t) {
                // 【修1104】失败必须留痕（同修947：静默会让"摘除链没跑"无从排查）
                if (t instanceof ClassNotFoundException || t instanceof NoClassDefFoundError) {
                    if (!MISS_LOOKUP_FAILED) {
                        MISS_LOOKUP_FAILED = true;
                        com.terminalbane.core.SilentWatch.note("GhostMissPacket.handle", t);
                    }
                } else {
                    com.terminalbane.core.GuardEvents.reportThrottled("ghostMissFail:" + m.entityId,
                            "[修1104 收包] 幽灵反馈处理失败｜id=" + m.entityId
                                    + "｜" + t.getClass().getSimpleName() + "：" + t.getMessage());
                    com.terminalbane.core.SilentWatch.note("GhostMissPacket.handle", t);
                }
            }
        });
        ctx.setPacketHandled(true);
    }
}
