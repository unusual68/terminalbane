package com.terminalbane.core;

import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 【修 · 2026-10-20】**区块追踪自愈（直接下发）**。
 *
 * <p>实机：玩家登录后一直不在 ChunkMap/PlayerMap 里，{@code updatePlayerStatus(player,true)} 从未跑；
 * 客户端 0,0 区块始终空，掉到 -64 被拉回。本类不再依赖“它会不会跑”：
 * <ul>
 *   <li>先尝试补 {@code ChunkMap.m_140192_(player,true)}（补登记）；</li>
 *   <li>无论补登记是否成功，**直接**给客户端发 {@code SetChunkCacheCenter} + 周围 7×7 的
 *       {@code LevelChunkWithLight}（服务端区块已存在），让客户端先能看见/碰撞；</li>
 *   <li>每玩家每维度只做一次（HEALED）。</li>
 * </ul>
 */
public final class ChunkTrackingHeal {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");
    private static final java.util.Set<String> HEALED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private ChunkTrackingHeal() {
    }

    public static void heal(ServerPlayer player) {
        if (player == null || BaneConfig.safeMode) {
            return;
        }
        try {
            ServerLevel level = player.serverLevel();
            String key = level.dimension().location() + ":" + player.getUUID();
            // 【2026-10-20】先查，不先标记：只有补登记成功或至少发出一块，才写 HEALED；
            //   否则首次失败（connection 未就绪/反射失败）会被永久跳过。
            if (HEALED.contains(key)) {
                return;
            }
            boolean registered = false;
            // 1) 先补登记（能成就成；失败也继续直接下发）
            try {
                Object cs = level.getChunkSource();
                java.lang.reflect.Field f = cs.getClass().getDeclaredField("f_8325_");
                f.setAccessible(true);
                Object chunkMap = f.get(cs);
                if (chunkMap != null) {
                    java.lang.reflect.Method m;
                    try {
                        m = chunkMap.getClass().getDeclaredMethod("m_140192_", ServerPlayer.class, boolean.class);
                    } catch (NoSuchMethodException ns) {
                        m = chunkMap.getClass().getDeclaredMethod("updatePlayerStatus", ServerPlayer.class, boolean.class);
                    }
                    m.setAccessible(true);
                    m.invoke(chunkMap, player, Boolean.TRUE);
                    registered = true;
                }
            } catch (Throwable t) {
                LOG.warn("[区块追踪] 补 updatePlayerStatus 失败：{}", t.toString());
            }
            // 2) 直接下发：中心 + 7×7 区块（服务端区块已存在，客户端先看见/有碰撞）
            int cx = player.getBlockX() >> 4;
            int cz = player.getBlockZ() >> 4;
            player.connection.send(new ClientboundSetChunkCacheCenterPacket(cx, cz));
            int sent = 0;
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    try {
                        LevelChunk chunk = level.getChunk(cx + dx, cz + dz);
                        player.connection.send(new ClientboundLevelChunkWithLightPacket(
                                chunk, level.getLightEngine(), null, null));
                        sent++;
                    } catch (Throwable ignored) {
                        /* 允许：单个区块发送失败不阻断其余 */
                    }
                }
            }
            // 【2026-10-20】只有真的成功（登记成功或至少发出去一块）才标记；失败留待下轮重试。
            if (registered || sent > 0) {
                HEALED.add(key);
                LOG.info("[区块追踪] 已自愈下发区块：{} @ ({},{}) 共 {} 块 + 中心包（登记={}）",
                        player.getName().getString(), cx, cz, sent, registered);
            } else {
                LOG.warn("[区块追踪] 本轮未成功（登记={} / 发包={}）⇒ 不标记，下轮重试：{}",
                        registered, sent, key);
            }
        } catch (Throwable t) {
            LOG.warn("[区块追踪] 自愈失败：{}", t.toString());
        }
    }

    /** 【2026-10-20】登出时清掉该玩家的 HEALED 记录（重登/重生可以重新自愈）。 */
    public static void forget(java.util.UUID id) {
        if (id == null) {
            return;
        }
        try {
            HEALED.removeIf(k -> k != null && k.endsWith(":" + id));
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响登出 */
        }
    }

    /** 【2026-10-20】换世界/服务端停止时清空全部 HEALED。 */
    public static void resetAll() {
        try {
            HEALED.clear();
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响世界停止 */
        }
    }
}
