package com.terminalbane.core;

import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AS · B / 修1286】**自定义网络包闸**（只拦真正像"复活/重建指令"的包）。
 *
 * <p><b>要治的病</b>：实机日志里 `【修244 f1】自定义网络包：channel=mcreator_sword_mod:…（复活/重建指令）`
 * —— 对手用**自定义 payload 通道**下"复活/重建"指令（也能注入文字、改客户端状态），而我们只审计不拦。
 *
 * <p><b>修1286 事故</b>：12-21 16:40/16:42 放出 外部模组 的 某技能实体 时，`外部模组:main` 的同步包被
 * 按**通道名**整条拒收（10 秒内 20+ 个），随后放行的 1 字节包让客户端处理器异常 → 客户端按原版逻辑
 * 向服务端回发 `ClientboundDisconnectPacket` → 服务端强转失败，以"此服务器发送了一个无效的数据包"踢人。
 * 整通道拒收会把玩家自己正在用的模组打断，因此改为：
 * <ol>
 *   <li>**载荷正文里出现我方按住/清掉的实体 UUID** ⇒ 仍拒收（明确的"复活/重建 X"指令）；</li>
 *   <li>**通道名**命中点名对手命名空间时**只做文本特征检查**：载荷是 UTF-8/ASCII 文本且包含
 *       revive/resurrect/rebuild/respawn/reanimate/复活/重建/重生/生成 等指令词 ⇒ 拒收；</li>
 *   <li>其余（包括 1 字节同步包、二进制状态包）**只审计放行**，不再整通道丢弃。</li>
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
    /** 【修1286】命名空间审计放行的记账节流（同通道 5 秒一条）。 */
    private static final java.util.Map<String, Long> AUDIT_LAST = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    public static final AtomicLong MUTED = new AtomicLong();
    /** 【修1286】命名空间命中但只审计放行的包数。 */
    public static final AtomicLong NAMESPACE_AUDITED = new AtomicLong();
    private static final String[] REVIVE_WORDS = {
            "revive", "resurrect", "rebuild", "respawn", "reanimate", "restore",
            "复活", "重建", "重生", "生成", "召回"
    };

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
            // 【修662】盟友 mod 的自定义通道放行（否则友军的同步/功能包会被当成"复活指令"拒收）
            if (AllyMods.isAlly(ns)) {
                return false;
            }
            // ① 通道命中点名对手（只作为文本特征检查的线索，不再单独据此整通道拒收）
            boolean nsHit = false;
            try {
                nsHit = com.terminalbane.client.AgentBridge.isDrillNamespace(ns);
            } catch (Throwable ignored) {
            }
            boolean uuidHit = false;
            boolean wordHit = false;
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
                            uuidHit = true;
                            break;
                        }
                    }
                    // 【修1286】只有点名命名空间的通道才检查文本指令词；普通二进制同步包直接放行。
                    if (nsHit && !uuidHit && looksLikeText(b)) {
                        String text = new String(b, java.nio.charset.StandardCharsets.UTF_8).toLowerCase();
                        for (String w : REVIVE_WORDS) {
                            if (text.contains(w)) {
                                wordHit = true;
                                break;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            boolean hit = uuidHit || (nsHit && wordHit);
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
            if (nsHit) {
                // 【修1286】命名空间命中但载荷没有 UUID/指令词 ⇒ 只审计放行，避免打断玩家自己装的模组。
                NAMESPACE_AUDITED.incrementAndGet();
                lastNote = id;
                Long prev = AUDIT_LAST.get(id);
                if (prev == null || nowMs - prev > 5_000L) {
                    AUDIT_LAST.put(id, nowMs);
                    if (AUDIT_LAST.size() > 64) {
                        AUDIT_LAST.clear();
                    }
                    ActionLedger.record("payloadGateAudit", "放行点名通道（非复活指令）：channel=" + id);
                    GuardEvents.reportThrottled("payloadGateAudit:" + id,
                            "[修1286 自定义包闸] 放行点名通道的普通包：channel=" + id
                                    + "（仅审计，不整通道拒收）");
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 粗略判断载荷是否是可读文本（用于只对文本型复活指令做词面拦截）。 */
    private static boolean looksLikeText(byte[] b) {
        int printable = 0;
        for (byte x : b) {
            int v = x & 0xFF;
            if (v == 9 || v == 10 || v == 13 || (v >= 32 && v < 127) || v >= 0xC2) {
                printable++;
            }
        }
        return printable * 10 >= b.length * 8;
    }

    /** 一行摘要。 */
    public static String line() {
        return "自定义包闸=拒" + BLOCKED.get() + "/见" + SEEN.get()
                + (NAMESPACE_AUDITED.get() > 0 ? "/审计放行" + NAMESPACE_AUDITED.get() : "")
                + (MUTED.get() > 0 ? "/静默" + MUTED.get() : "")
                + "（最近：" + lastNote + "）";
    }
}
