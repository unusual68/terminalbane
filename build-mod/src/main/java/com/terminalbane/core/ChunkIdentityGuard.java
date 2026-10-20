package com.terminalbane.core;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修461 · 取长补短之二B（mod 侧）：区块身份哨兵（学它的 {@code ChunkReset}）】。
 *
 * <p>对手实证（解析结论）：「回响物语2.0.0」有 {@code ChunkReset}——**把区块重置/回滚**。
 * 对我们的后果是"我们的东西没了、地形回到原样、实体被清"，而**没有任何异常**（区块卸载/重载完全合法）。
 *
 * <p>判据（结构、客观、不点名任何 mod）：**同坐标的区块对象身份变了**。
 * <ul>
 *   <li>每 5s 记下「玩家所在区块（维度:cx,cz）→ {@code System.identityHashCode(chunk)}」；</li>
 *   <li>同一个键再出现时身份**不同** ⇒ 那个坐标的区块被**换成了另一个对象**（正常只是卸载后重载，
 *       但我们对比的是"玩家一直站着的区块"）⇒ 台账点名 + 计数；</li>
 *   <li>连续 3 次拿不到区块（而玩家没换维度/没走远）⇒ 台账"区块变空"；</li>
 *   <li>档位 ≥3（锁死）：额外调用 {@code level.getChunk(cx,cz)} **强制加载兜底**（安全动作，
 *       保证我们脚下不是"空世界"）。</li>
 * </ul>
 * 客户端半边同判据（{@code ClientLevel}）。自证行出 {@code 区块哨兵=替换N/空M}。
 */
public final class ChunkIdentityGuard {

    /** 区块对象被替换次数。 */
    public static final AtomicLong REPLACED = new AtomicLong();
    /** 区块连续拿不到（疑变空）次数。 */
    public static final AtomicLong EMPTY = new AtomicLong();
    /** 轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long INTERVAL_MS = 5000L;
    private static volatile long lastMs = 0L;

    private static final Map<String, Integer> SERVER_ID = new HashMap<String, Integer>();
    private static final Map<String, Integer> CLIENT_ID = new HashMap<String, Integer>();
    private static final Map<String, Integer> SERVER_MISS = new HashMap<String, Integer>();
    private static final Map<String, Integer> CLIENT_MISS = new HashMap<String, Integer>();

    private ChunkIdentityGuard() {
    }

    /** 由 GuardTicker 每 tick 调用（内部 5s 节流）。 */
    public static void tick(MinecraftServer server) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < INTERVAL_MS) {
                return;
            }
            lastMs = now;
            ROUNDS.incrementAndGet();
            // ---- 服务端：以所有玩家的脚下区块为观察点
            try {
                if (server != null) {
                    for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                        if (p == null) {
                            continue;
                        }
                        if (!(p.level() instanceof ServerLevel)) {
                            continue;
                        }
                        ServerLevel lv = (ServerLevel) p.level();
                        int cx = p.getBlockX() >> 4;
                        int cz = p.getBlockZ() >> 4;
                        String key = lv.dimension().location() + ":" + cx + "," + cz;
                        LevelChunk chunk = lv.getChunkSource().getChunkNow(cx, cz);
                        observe("服务端", key, chunk == null ? -1 : System.identityHashCode(chunk), SERVER_ID, SERVER_MISS);
                        if (chunk == null && CounterLevel.level() >= CounterLevel.LOCK) {
                            try {
                                lv.getChunk(cx, cz); // 强制加载兜底（档≥3 才做）
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            // ---- 客户端半边
            try {
                Minecraft mc = Minecraft.getInstance();
                ClientLevel cl = mc == null ? null : mc.level;
                if (cl != null && mc.player != null) {
                    int cx = mc.player.getBlockX() >> 4;
                    int cz = mc.player.getBlockZ() >> 4;
                    String key = cl.dimension().location() + ":" + cx + "," + cz;
                    Object ch = null;
                    try {
                        ch = cl.getChunkSource().getChunkNow(cx, cz);
                    } catch (Throwable ignored) {
                    }
                    observe("客户端", key, ch == null ? -1 : System.identityHashCode(ch), CLIENT_ID, CLIENT_MISS);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    private static void observe(String side, String key, int id, Map<String, Integer> ids, Map<String, Integer> miss) {
        if (id < 0) {
            Integer m = miss.get(key);
            int n = (m == null ? 0 : m) + 1;
            miss.put(key, n);
            if (n == 3) {
                EMPTY.incrementAndGet();
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] [修461 区块哨兵] {}玩家所在区块 {} 连续 3 次拿不到（疑被重置/抹空）"
                                + "；累计 " + EMPTY.get() + " 次", side, key);
            }
            return;
        }
        miss.remove(key);
        Integer prev = ids.get(key);
        if (prev != null && prev.intValue() != id) {
            REPLACED.incrementAndGet();
            org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                    "[TerminalBane] [修461 区块哨兵] {}玩家所在区块 {} 的**对象身份发生变化**（{} → {}）"
                            + "⇒ 该坐标的区块被换成另一个实例（疑被 ChunkReset/回滚；累计 {} 次）",
                    side, key, prev, id, REPLACED.get());
        }
        ids.put(key, id);
    }

    /** 自证行片段。 */
    public static String line() {
        return "区块哨兵=替换" + REPLACED.get() + "/空" + EMPTY.get() + "/巡" + ROUNDS.get();
    }
}