package com.terminalbane.core;

import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AS · B】**自定义网络包闸**（从"只审计"升级为"可拦"）。
 *
 * <p><b>要治的病</b>：实机日志里 `【修244 f1】自定义网络包：channel=mcreator_sword_mod:…（复活/重建指令）`
 * —— 对手用**自定义 payload 通道**下"复活/重建"指令（也能注入文字、改客户端状态），而我们只审计不拦。
 *
 * <p><b>两条判据（任一命中就拒收）**：
 * <ol>
 *   <li>**通道名**命中点名对手命名空间（{@code BaneConfig.agentDrillHint} 与命名空间清单）；</li>
 *   <li>**载荷正文**里出现**我方按住/清掉的实体 UUID**（= "请你把 X 复活"这种指令的特征）。</li>
 * </ol>
 * 白名单：{@code minecraft}/{@code terminalbane}/{@code forge}/{@code fml} 通道一律放行。
 * 开关 {@code customPayloadGate}（默认开）；台账 tag {@code payloadGate}。
 */
public final class CustomPayloadGate {

    public static final AtomicLong BLOCKED = new AtomicLong();
    public static final AtomicLong SEEN = new AtomicLong();
    private static volatile String lastNote = "无";
    /** 【修626-AY · F5】限流与缓存。 */
    private static volatile long WIN_START = 0L;
    private static volatile int WIN_USED = 0;
    public static final AtomicLong SKIPPED = new AtomicLong();
    private static volatile java.util.Set<java.util.UUID> UUID_CACHE = java.util.Collections.emptySet();
    private static volatile long UUID_CACHE_AT = 0L;

    // ── 【C11 · 2026-10-22】按通道退避：实机 19:48:38→19:49:44（66 秒）同一通道被拒 **143 次**，
    //   我方台账/告警跟着刷 143 条，对手那边是重试风暴 ⇒ 两边都在烧。
    //   现在：同一通道 10 秒内被拒 ≥20 次 ⇒ 该通道静默 5 秒（**照样拒收**，只是不再逐条记账/告警），
    //   到期自动恢复；只记一次"进入静默"，让"拒了多少"仍可从计数 BLOCKED 读到。
    private static final long CH_WINDOW_MS = 10_000L;
    private static final int CH_LIMIT = 20;
    private static final long CH_MUTE_MS = 5_000L;
    private static final java.util.Map<String, long[]> CH_STATE = new java.util.concurrent.ConcurrentHashMap<String, long[]>();
    public static final AtomicLong MUTED = new AtomicLong();

    /** @return true = 本通道当前处于静默（只计数，不记账） */
    private static boolean channelMuted(String id, long nowMs) {
        try {
            long[] st = CH_STATE.get(id);
            if (st == null) {
                st = new long[]{nowMs, 0L, 0L};   // {窗口起点, 窗口内次数, 静默到}
                CH_STATE.put(id, st);
            }
            if (nowMs < st[2]) {
                MUTED.incrementAndGet();
                return true;
            }
            if (nowMs - st[0] > CH_WINDOW_MS) {
                st[0] = nowMs;
                st[1] = 0L;
            }
            st[1]++;
            if (st[1] >= CH_LIMIT) {
                st[2] = nowMs + CH_MUTE_MS;
                st[0] = nowMs;
                st[1] = 0L;
                if (CH_STATE.size() > 64) {
                    CH_STATE.clear();   // 有界：换局/多通道也不涨
                }
                GuardEvents.reportThrottled("payloadGateMute:" + id,
                        "[修626-AS B] 通道 " + id + " 10 秒内被拒 ≥" + CH_LIMIT
                                + " 次 ⇒ 静默 " + (CH_MUTE_MS / 1000) + " 秒（照样拒收，只是不再逐条记账）");
                return true;   // 本次已记账为"进入静默"，不再逐条写
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.count("CustomPayloadGate.mute", t);
            return false;
        }
    }

    private static java.util.Set<java.util.UUID> trackedCache(long nowMs) {
        try {
            if (nowMs - UUID_CACHE_AT > 1000L) {
                UUID_CACHE = Suppressor.trackedUuids();
                UUID_CACHE_AT = nowMs;
            }
            return UUID_CACHE;
        } catch (Throwable t) {
            return java.util.Collections.emptySet();
        }
    }

    private CustomPayloadGate() {
    }

    /** 返回 true = 这个包应当被拒收。 */
    public static boolean guard(ClientboundCustomPayloadPacket p) {
        try {
            if (!BaneConfig.customPayloadGate || p == null) {
                return false;
            }
            SEEN.incrementAndGet();
            // 【修626-AY · F5】★限流★：每秒最多检查 N 个包（默认 20）⇒ 刷包换 CPU 这条路被堵。
            long nowMs = TrustedClock.monoMillis();
            if (nowMs - WIN_START > 1000L) {
                WIN_START = nowMs;
                WIN_USED = 0;
            }
            if (WIN_USED >= Math.max(1, BaneConfig.payloadGatePerSec)) {
                SKIPPED.incrementAndGet();
                return false;
            }
            WIN_USED++;
            String id = "?";
            try {
                Object rl = p.getIdentifier();
                id = rl == null ? "?" : rl.toString();
            } catch (Throwable ignored) {
            }
            String ns = id.contains(":") ? id.substring(0, id.indexOf(':')) : id;
            if ("minecraft".equals(ns) || "terminalbane".equals(ns) || "forge".equals(ns)
                    || "fml".equals(ns) || "neoforge".equals(ns)) {
                return false;
            }
            // ① 通道命中点名对手
            boolean hit = false;
            try {
                hit = com.terminalbane.client.AgentBridge.isDrillNamespace(ns);
            } catch (Throwable ignored) {
            }
            // ② 载荷里出现我方按住/清掉的实体 UUID
            if (!hit) {
                try {
                    net.minecraft.network.FriendlyByteBuf buf = p.getData();
                    if (buf != null && buf.readableBytes() > 0 && buf.readableBytes() < 4096) {
                        byte[] b = new byte[buf.readableBytes()];
                        buf.getBytes(buf.readerIndex(), b);
                        String hay = new String(b, java.nio.charset.StandardCharsets.ISO_8859_1).toLowerCase();
                        // 【修626-AY · F5】UUID 集合**缓存 1 秒**（原来是每包整表拷贝 ⇒ O(n) 分配）
                        java.util.Set<java.util.UUID> tracked = trackedCache(nowMs);
                        for (java.util.UUID u : tracked) {
                            if (u != null && hay.contains(u.toString().toLowerCase())) {
                                hit = true;
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (hit) {
                long n = BLOCKED.incrementAndGet();
                lastNote = id;
                // 【C11】同一通道短时间内被刷 ⇒ 只计数，不再逐条写台账/告警（重试风暴两边都别烧）
                if (!channelMuted(id, nowMs)) {
                    ActionLedger.record("payloadGate", "拒收自定义包：channel=" + id + "（第 " + n + " 个）");
                    GuardEvents.reportThrottled("payloadGate:" + id,
                            "[修626-AS B 自定义包闸] 拒收点名对手/含我方实体 UUID 的自定义包：channel=" + id
                                    + "（第 " + n + " 个）");
                }
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 一行摘要。 */
    public static String line() {
        return "自定义包闸=拒" + BLOCKED.get() + "/见" + SEEN.get()
                + (MUTED.get() > 0 ? "/静默" + MUTED.get() : "")
                + "（最近：" + lastNote + "）";
    }
}
