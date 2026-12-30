package com.terminalbane.core;

import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 【修 · 2026-10-20 / 2026-10-21】**区块追踪自愈（优先原版链路，阻塞式取块已删）**。
 *
 * <p>实机：玩家登录后一直不在 ChunkMap/PlayerMap 里，{@code updatePlayerStatus(player,true)} 从未跑；
 * 客户端 0,0 区块始终空，掉到 -64 被拉回。本类做两步：
 * <ul>
 *   <li>先补 {@code ChunkMap.m_140192_(player,true)}（补登记）。<b>成功即交给原版追踪/发包链路</b>，
 *       不再额外直发 49 个区块包（避免重复包、光照抖动和一次性 2MB+ 流量）；</li>
 *   <li>只有补登记失败（反射路径不可用/连接未就绪）才降级为“直发已在内存里的区块”：
 *       用 {@code getChunkNow}（**非阻塞**），范围 5×5，缺失的跳过，不生成区块。</li>
 * </ul>
 * 每玩家每维度只做一次（HEALED）；重生/换维度/登出会清（见 {@link #forget} / {@link #forgetDimension}）。
 */
public final class ChunkTrackingHeal {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");
    private static final java.util.Set<String> HEALED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 直发兜底失败次数（自证/诊断用）。 */
    private static final java.util.concurrent.atomic.AtomicLong FAILED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 失败日志节流（防每 20 tick 刷屏）。 */
    private static volatile long lastFailLog;

    private ChunkTrackingHeal() {
    }

    public static void heal(ServerPlayer player) {
        if (player == null || ModeGate.observationOnly()) {
            return;
        }
        try {
            ServerLevel level = player.serverLevel();
            String key = level.dimension().location() + ":" + player.getUUID();
            // 先查，不先标记：只有补登记成功或直发成功才写 HEALED。
            if (HEALED.contains(key)) {
                return;
            }
            // 1) 先补登记。成功 ⇒ 原版 ChunkMap 会负责后续发包/更新；不要重复直发。
            if (register(player, level)) {
                HEALED.add(key);
                LOG.info("[区块追踪] 已补 updatePlayerStatus(true)：{} @ {}",
                        player.getName().getString(), player.blockPosition());
                return;
            }
            // 2) 补登记失败 ⇒ 仅在已加载区块上做非阻塞兜底。
            if (player.connection == null) {
                noteFail(key, "connection=null（登录未完成）");
                return;
            }
            int cx = player.getBlockX() >> 4;
            int cz = player.getBlockZ() >> 4;
            player.connection.send(new ClientboundSetChunkCacheCenterPacket(cx, cz));
            int sent = 0;
            int missing = 0;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    try {
                        // ★非阻塞：只发已经加载的区块，绝不 getChunk 现场生成★
                        LevelChunk chunk = level.getChunkSource().getChunkNow(cx + dx, cz + dz);
                        if (chunk == null) {
                            missing++;
                            continue;
                        }
                        player.connection.send(new ClientboundLevelChunkWithLightPacket(
                                chunk, level.getLightEngine(), null, null));
                        sent++;
                    } catch (Throwable ignored) {
                        /* 允许：单个区块发送失败不阻断其余 */
                    }
                }
            }
            if (sent > 0) {
                HEALED.add(key);
                LOG.info("[区块追踪] 已直发已加载区块：{} @ ({},{}) 共 {} 块（缺 {} 块，未生成）",
                        player.getName().getString(), cx, cz, sent, missing);
            } else {
                noteFail(key, "直发 0 块（已加载 0 / 缺失 " + missing + "），下轮重试");
            }
        } catch (Throwable t) {
            LOG.warn("[区块追踪] 自愈失败：{}", t.toString());
        }
    }

    /** 补 ChunkMap.updatePlayerStatus(true)；返回是否真的调用成功。 */
    private static boolean register(ServerPlayer player, ServerLevel level) {
        try {
            Object cs = level.getChunkSource();
            java.lang.reflect.Field f = cs.getClass().getDeclaredField("f_8325_");
            f.setAccessible(true);
            Object chunkMap = f.get(cs);
            if (chunkMap == null) {
                return false;
            }
            java.lang.reflect.Method m;
            try {
                m = chunkMap.getClass().getDeclaredMethod("m_140192_", ServerPlayer.class, boolean.class);
            } catch (NoSuchMethodException ns) {
                m = chunkMap.getClass().getDeclaredMethod("updatePlayerStatus", ServerPlayer.class, boolean.class);
            }
            m.setAccessible(true);
            m.invoke(chunkMap, player, Boolean.TRUE);
            return true;
        } catch (Throwable t) {
            // 只在首次/低频时把真实原因打出来，不再只写“补登记失败”。
            long now = TrustedClock.monoMillis();
            if (now - lastFailLog > 5000L) {
                lastFailLog = now;
                LOG.warn("[区块追踪] 补 updatePlayerStatus 失败：{}", t.toString());
            }
            return false;
        }
    }

    private static void noteFail(String key, String why) {
        try {
            FAILED.incrementAndGet();
            long now = TrustedClock.monoMillis();
            if (now - lastFailLog > 5000L) {
                lastFailLog = now;
                LOG.warn("[区块追踪] 本轮未成功（{}）⇒ 不标记，下轮重试：{}", why, key);
            }
        } catch (Throwable ignored) {
            /* 允许：诊断失败不影响主流程 */
        }
    }

    /** 自证片段（K 菜单/日志用）。 */
    public static String line() {
        return "区块追踪=已补" + HEALED.size() + "/失败" + FAILED.get();
    }

    /** 【2026-10-21】登出/重生/换维度：清掉该玩家的 HEALED 记录，让下一段生命周期重新自愈。 */
    public static void forget(java.util.UUID id) {
        if (id == null) {
            return;
        }
        try {
            String suffix = ":" + id;
            HEALED.removeIf(k -> k != null && k.endsWith(suffix));
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响后续自愈 */
        }
    }

    /** 【2026-10-21】维度卸载：清掉该维度的 HEALED（同名新世界不能继承旧结论）。 */
    public static void forgetDimension(String dim) {
        if (dim == null || dim.isEmpty()) {
            return;
        }
        try {
            String prefix = dim + ":";
            HEALED.removeIf(k -> k != null && k.startsWith(prefix));
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响后续自愈 */
        }
    }

    /** 换世界/服务端停止时清空全部 HEALED。 */
    public static void resetAll() {
        try {
            HEALED.clear();
            FAILED.set(0L);
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响世界停止 */
        }
    }
}
