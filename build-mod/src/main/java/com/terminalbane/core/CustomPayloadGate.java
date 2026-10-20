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
                ActionLedger.record("payloadGate", "拒收自定义包：channel=" + id + "（第 " + n + " 个）");
                GuardEvents.reportThrottled("payloadGate:" + id,
                        "[修626-AS B 自定义包闸] 拒收点名对手/含我方实体 UUID 的自定义包：channel=" + id
                                + "（第 " + n + " 个）");
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 一行摘要。 */
    public static String line() {
        return "自定义包闸=拒" + BLOCKED.get() + "/见" + SEEN.get() + "（最近：" + lastNote + "）";
    }
}
