package com.terminalbane.core;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45DU · 修588 / 车45DV · 修589】<b>服务端收包闸</b>（P7 §3.3；审计档）。
 *
 * <p>v1（588）：<b>进程内第三方伪造</b>——handler HEAD 处栈里若有第三方帧才记账。
 * v2（589·本车）：<b>内容级判据</b>——物品类名/通道命名空间/命令文本的「在案」命中
 * （根级：{@link TypePurge#inCaseTypes()} 的两段根；命名空间级：在案类名串互查；命令级：危险名+选择器）。
 * 内容命中 ⇒ **仅审计**（`内K` 计数；不自动拒——拒绝仍只由「栈判＋{@code serverPacketGateBlock}」控制）。
 *
 * <p>自证行 {@code 收包闸=审N/拒M/内K}；开关 {@code serverPacketGate}（默认 true）／{@code serverPacketGateBlock}（默认 false）。
 * 全部 try/catch；600s 缓存名单。
 */
public final class ServerPacketGate {

    public static final AtomicLong AUDIT = new AtomicLong();
    public static final AtomicLong BLOCK = new AtomicLong();
    /** 【车45DV · 修589】内容级命中次数（只审计）。 */
    public static final AtomicLong CONTENT = new AtomicLong();

    private static volatile Set<String> ROOTS;
    private static volatile long ROOTS_MS;
    private static volatile String JOINED;
    private static volatile long JOINED_MS;

    private static final String[] DANGEROUS = {
            "clear", "kill", "tp", "teleport", "attribute", "gamemode", "effect", "damage",
            "ban", "ban-ip", "kick", "op", "deop", "item", "ride", "give", "fill", "setblock",
            "summon", "difficulty", "weather", "time", "spreadplayers", "worldborder", "forceload"
    };

    private ServerPacketGate() {
    }

    public static String line() {
        return "收包闸=审" + AUDIT.get() + "/拒" + BLOCK.get() + "/内" + CONTENT.get();
    }

    /** 在案根集（两段根；600s 缓存；从 TypePurge.inCaseTypes 推导）。 */
    public static Set<String> inCaseRoots() {
        try {
            long now = TrustedClock.monoMillis();
            Set<String> r = ROOTS;
            if (r != null && now - ROOTS_MS < 600000L) {
                return r;
            }
            java.util.HashSet<String> out = new java.util.HashSet<String>();
            Set<String> inCase = TypePurge.inCaseTypes();
            if (inCase != null) {
                for (String cn : inCase) {
                    String root = SuspectsFile.rootOf(cn);
                    if (!root.isEmpty()) {
                        out.add(root);
                    }
                }
            }
            ROOTS = out;
            ROOTS_MS = now;
            return out;
        } catch (Throwable t) {
            return java.util.Collections.emptySet();
        }
    }

    /** 在案类名串（600s 缓存；用于命名空间级粗查）。 */
    private static String inCaseJoined() {
        try {
            long now = TrustedClock.monoMillis();
            String j = JOINED;
            if (j != null && now - JOINED_MS < 600000L) {
                return j;
            }
            StringBuilder sb = new StringBuilder();
            Set<String> inCase = TypePurge.inCaseTypes();
            if (inCase != null) {
                for (String cn : inCase) {
                    if (cn != null) {
                        sb.append(cn.toLowerCase(Locale.ROOT)).append('|');
                    }
                }
            }
            JOINED = sb.toString();
            JOINED_MS = now;
            return JOINED;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 内容级判据（传入「线索串」：物品类名/通道 ns/命令文本…）。 */
    private static boolean contentHit(String content) {
        try {
            if (content == null || content.isEmpty()) {
                return false;
            }
            String root = SuspectsFile.rootOf(content);
            if (!root.isEmpty() && inCaseRoots().contains(root)) {
                return true;
            }
            String joined = inCaseJoined();
            if (!joined.isEmpty()) {
                String low = content.toLowerCase(Locale.ROOT);
                if (low.indexOf('.') < 0 && low.indexOf(' ') < 0 && low.length() >= 4) {
                    return joined.contains(low);
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 危险命令判定（危险名 + 含选择器 @）。 */
    private static boolean dangerousCommand(String cmd) {
        try {
            if (cmd == null || cmd.isEmpty() || cmd.indexOf('@') < 0) {
                return false;
            }
            String low = cmd.trim().toLowerCase(Locale.ROOT);
            if (low.startsWith("/")) {
                low = low.substring(1);
            }
            int sp = low.indexOf(' ');
            String name = sp > 0 ? low.substring(0, sp) : low;
            int colon = name.indexOf(':');
            if (colon >= 0 && colon + 1 < name.length()) {
                name = name.substring(colon + 1);
            }
            for (int i = 0; i < DANGEROUS.length; i++) {
                if (DANGEROUS[i].equals(name)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 返回 true = 拒（调用方 ci.cancel()）。content = 内容级线索（可 null）。 */
    public static boolean gate(String pkg, String detail, String content) {
        try {
            if (!BaneConfig.serverPacketGate || pkg == null) {
                return false;
            }
            // 【车45DV · 修589】内容级命中：只审计（不改变拒绝语义）
            boolean ch = false;
            try {
                ch = contentHit(content);
                if (!ch && "ChatCommand".equals(pkg) && dangerousCommand(detail)) {
                    ch = true;
                }
            } catch (Throwable ignored) {
            }
            if (ch) {
                CONTENT.incrementAndGet();
                GuardEvents.reportThrottled("spgc:" + pkg,
                        "[车45DV 收包闸·内容] 在案内容命中：" + pkg + "（" + detail + "｜线索=" + content + "）");
                try {
                    String root = SuspectsFile.rootOf(content == null ? "" : content);
                    SuspectsFile.note("收包闸·内容", pkg + "：" + detail, root);
                } catch (Throwable ignored) {
                }
            }
            // 栈判（v1）：进程内第三方伪造
            if (!TracePoint.sample("spg:" + pkg, 2000L)) {
                return false;
            }
            if (!BaneModRegistry.fromThirdParty(BaneModRegistry.snapshotStack())) {
                return false;
            }
            AUDIT.incrementAndGet();
            String w = TracePoint.writerOf();
            GuardEvents.reportThrottled("spg:" + pkg,
                    "[车45DU 收包闸] 进程内伪造包：" + pkg + "（" + detail + "）｜来源=" + w);
            try {
                SuspectsFile.note("收包闸", pkg + "：" + detail, SuspectsFile.rootOf(w));
            } catch (Throwable ignored) {
            }
            if (BaneConfig.serverPacketGateBlock) {
                BLOCK.incrementAndGet();
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 反射读 int 字段（双名候选；读不到返回 -1）——给 Interact 的 entityId 等。 */
    /** 【接手轮 · 复核 P2-3】字段句柄缓存（键 = 类名#字段名）。原来每个包都 getDeclaredField+setAccessible，
     *  而 Interact 这类包是**高频**的（每次交互一个包）⇒ 纯开销。 */
    private static final java.util.Map<String, java.lang.reflect.Field> FIELD_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Field>();

    public static int intField(Object o, String... names) {
        try {
            if (o == null || names == null) {
                return -1;
            }
            for (int i = 0; i < names.length; i++) {
                try {
                    String ck = o.getClass().getName() + '#' + names[i];
                    java.lang.reflect.Field f = FIELD_CACHE.get(ck);
                    if (f == null) {
                        f = o.getClass().getDeclaredField(names[i]);
                        f.setAccessible(true);
                        if (FIELD_CACHE.size() > 256) {
                            FIELD_CACHE.clear();   // 卫生上限：键数量本就极少，超了说明异常
                        }
                        FIELD_CACHE.put(ck, f);
                    }
                    Object v = f.get(o);
                    if (v instanceof Number) {
                        return ((Number) v).intValue();
                    }
                } catch (NoSuchFieldException nsf) {
                    // 试下一个名
                } catch (Throwable t) {
                    return -1;
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }
}
