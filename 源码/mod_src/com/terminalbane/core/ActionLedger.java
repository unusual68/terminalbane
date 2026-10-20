package com.terminalbane.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-G · 2026-10-11】动作台账（mod 侧）——与 agent 侧 {@code com.terminalbane.agent.ActionLedger}
 * **共用同一份文件与同一套格式**。
 *
 * <p>格式：{@code [MM-dd HH:mm:ss.SSS] 标签|细节|epoch=毫秒}（人类可读 + 机器可解析）。
 *
 * <p>解决的实测缺口：
 * <ol>
 *   <li>旧打断台账（{@code terminalbane-freeze-chop.log}）**540 条零时间戳** ⇒ 事后无法与硬终止对时；</li>
 *   <li>agent 侧的"硬终止归因"需要一份**带时间、跨两侧**的动作流水：死亡前 30 秒内做过什么，一眼可见；</li>
 *   <li>熔断通道：{@code terminalbane-disarm.txt} 里出现 {@code nointerrupt} ⇒ **所有打断类动作只记账不动手**
 *       （由 agent 的自适应熔断自动写入，也可人手写）。</li>
 * </ol>
 *
 * <p>纪律：绝不抛异常、绝不阻塞（游戏线程会调它）。
 */
public final class ActionLedger {

    /** 台账文件（与 agent 侧同一个）。 */
    private static final String LEDGER = "/storage/emulated/0/FCL/terminalbane-actions.log";
    /** 拆弹文件（与 agent 侧 LastGasp/BaneBytecodeGuard 同一约定）。 */
    private static final String DISARM = "/storage/emulated/0/FCL/terminalbane-disarm.txt";
    /** 台账滚动阈值。 */
    private static final long MAX_SIZE = 512L * 1024L;
    /** 拆弹文件缓存时长（3 秒，避免每 tick 读盘）。 */
    private static final long DISARM_TTL_MS = 3000L;

    private static final Object LOCK = new Object();
    private static final java.time.format.DateTimeFormatter FMT =
            java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS");   // [626-CQ] thread safe
    private static final AtomicLong COUNT = new AtomicLong();
    private static volatile long disarmAt = 0L;
    private static volatile Set<String> DISARM_SET = new HashSet<String>();
    private static volatile boolean disarmAll = false;

    private ActionLedger() {
    }

    /** 统一时间戳（给别的台账也用它，保证两份文件时间口径一致）。 */
    public static String stamp() {
        try {
            return FMT.format(java.time.LocalDateTime.ofInstant(
                    java.time.Instant.ofEpochMilli(System.currentTimeMillis()),
                    java.time.ZoneId.systemDefault()));
        } catch (Throwable ignored) {
            return String.valueOf(System.currentTimeMillis());
        }
    }

    /** 记一条动作（标签建议：chop624 / chop257 / chop543 / regFallback）。 */
    /** 【修626-CF】关键标签：立即落盘（保住"崩溃前最后一行"的诊断价值）。 */
    private static final java.util.Set<String> CRITICAL = new java.util.HashSet<String>(java.util.Arrays.asList(
            "noSealLearn", "verifyVeto", "sealShield", "proposalApproved", "hardKill", "untrustedFlag",
            "lethalCmd", "payloadGate", "registryAudit", "impostor", "fieldGuard"));

    private static java.io.FileWriter WRITER = null;
    private static final StringBuilder BUF = new StringBuilder();
    private static long LAST_FLUSH = 0L;
    private static boolean HOOKED = false;

    /**
     * 【修626-CF】**批量落盘**：原来每条记录都 open→write→flush→close（战斗中每秒上百条 ⇒ 每帧多次磁盘 flush ⇒ 掉帧 ✗）。
     * 现在：常开写入器 + 最多 500ms 或 8KB 落一次盘；**关键标签仍然立即落盘** ✓。
     */
    public static void record(String tag, String msg) {
        try {
            long t = System.currentTimeMillis();
            COUNT.incrementAndGet();
            String line = "[" + FMT.format(java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), java.time.ZoneId.systemDefault())) + "] " + (tag == null ? "-" : tag) + "|"
                    + (msg == null ? "" : msg) + "|epoch=" + t;
            boolean critical = tag != null && CRITICAL.contains(tag);
            synchronized (LOCK) {
                BUF.append(line).append('\n');
                long now = System.currentTimeMillis();
                if (!critical && BUF.length() < 8192 && now - LAST_FLUSH < 500L) {
                    return;                 // 攒着，稍后一起写
                }
                writeBufferLocked(t);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 立即把缓冲落盘（退出/关键点调用）。 */
    public static void flush() {
        try {
            synchronized (LOCK) {
                if (BUF.length() > 0) {
                    writeBufferLocked(System.currentTimeMillis());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void writeBufferLocked(long t) {
        try {
            File f = new File(LEDGER);
            if (f.exists() && f.length() > MAX_SIZE) {
                File old = new File(LEDGER + ".old");
                if (old.exists()) {
                    old.delete();
                }
                if (WRITER != null) {
                    try {
                        WRITER.close();
                    } catch (Throwable ignored) {
                    }
                    WRITER = null;
                }
                f.renameTo(old);
            }
            if (WRITER == null) {
                WRITER = new FileWriter(LEDGER, true);
                if (!HOOKED) {
                    HOOKED = true;
                    try {
                        Runtime.getRuntime().addShutdownHook(new Thread(() -> flush(), "tb-ledger-flush"));
                    } catch (Throwable ignored) {
                    }
                }
            }
            WRITER.write(BUF.toString());
            WRITER.flush();
            BUF.setLength(0);
            LAST_FLUSH = t;
        } catch (Throwable ignored) {
        }
    }

    /** 累计条数（自证行用）。 */
    public static long count() {
        return COUNT.get();
    }

    /**
     * 【熔断】是否"全部打断动作停手"：拆弹文件里出现 {@code nointerrupt}。
     * <p>由 agent 侧的自适应熔断在"同一打断标签连续两次落在硬终止窗口内"时自动写入；
     * 也可人手把 {@code nointerrupt} 写进 {@code /storage/emulated/0/FCL/terminalbane-disarm.txt} 立刻停手。
     */
    public static boolean disarmAll() {
        try {
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - disarmAt > DISARM_TTL_MS) {
                disarmAt = now;
                Set<String> set = new HashSet<String>();
                // 【修626-AY · F2】★信任源加固★：拆弹文件能"让所有打断停手" ⇒ 默认读**私有目录**那份
                //   （外部应用写不到）；只有私有那份不存在时，才考虑公开目录那份，并按配置决定是否信任
                //   （默认信任：保留"人手写公开文件立刻停手"的老用法，**但一定告警 + 记账**）。
                File f = null;
                try {
                    File priv = new File(com.terminalbane.core.StateDir.dir(), "terminalbane-disarm.txt");
                    if (priv.isFile()) {
                        f = priv;
                    }
                } catch (Throwable ignored) {
                }
                if (f == null) {
                    File pub = new File(DISARM);
                    if (pub.isFile()) {
                        if (BaneConfig.trustPublicFlags) {
                            f = pub;
                            GuardEvents.reportThrottled("disarmPublic",
                                    "[修626-AY F2 信任源] 正在使用**公开目录**的拆弹文件（外部应用可写）：" + DISARM
                                            + " ⇒ 已按配置信任并告警；要更严就把 trustPublicFlags 设为 false 或改用私有目录那份");
                        } else {
                            ActionLedger.record("untrustedFlag", "忽略公开目录的拆弹文件（trustPublicFlags=false）：" + DISARM);
                            GuardEvents.reportThrottled("disarmPublicIgnored",
                                    "[修626-AY F2 信任源] 已**忽略**公开目录的拆弹文件（trustPublicFlags=false）：" + DISARM);
                        }
                    }
                }
                if (f != null && f.exists()) {
                    BufferedReader r = new BufferedReader(new FileReader(f));
                    try {
                        String ln;
                        while ((ln = r.readLine()) != null) {
                            String s = ln.trim().toLowerCase(java.util.Locale.ROOT);
                            int hash = s.indexOf('#');
                            if (hash >= 0) {
                                s = s.substring(0, hash).trim();
                            }
                            for (String tok : s.split("[\\s,;]+")) {
                                if (tok.length() > 0) {
                                    set.add(tok);
                                }
                            }
                        }
                    } finally {
                        r.close();
                    }
                }
                DISARM_SET = set;
                disarmAll = set.contains("nointerrupt");
            }
            return disarmAll;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【修626-I】从共享台账里读某标签最近 N 条（agent 侧写、mod 侧读 ⇒ 两侧信息互通）。
     * <p>用途：开局点名"谁在冒我方命名空间"（{@code impostor}）、"已断源了哪些对手 transformer"
     * （{@code tfEvict}）、"名单外未中性化的"（{@code tfSkip}）。
     */
    public static java.util.List<String> readTag(String tag, int limit) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        try {
            File f = new File(LEDGER);
            if (f == null || !f.exists() || f.length() > 4L * 1024 * 1024) {
                return out;
            }
            String needle = "|" + tag + "|";
            java.util.ArrayDeque<String> keep = new java.util.ArrayDeque<String>();
            BufferedReader r = new BufferedReader(new FileReader(f));
            try {
                String ln;
                while ((ln = r.readLine()) != null) {
                    int i = ln.indexOf(needle);
                    if (i < 0) {
                        continue;
                    }
                    int j = ln.indexOf("|epoch=", i + needle.length());
                    String msg = (j > 0) ? ln.substring(i + needle.length(), j) : ln.substring(i + needle.length());
                    keep.addLast(msg);
                    while (keep.size() > Math.max(1, limit)) {
                        keep.removeFirst();
                    }
                }
            } finally {
                r.close();
            }
            out.addAll(keep);
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 当前拆弹关键词集合（排障/自证用）。 */
    public static Set<String> disarmKeywords() {
        disarmAll();
        return DISARM_SET;
    }

    /** 【修626-Y E4】取台账末尾 N 行（战报页用）。 */
    public static java.util.List<String> tail(int limit) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        try {
            File f = new File(LEDGER);
            if (f == null || !f.exists() || f.length() > 4L * 1024 * 1024) {
                return out;
            }
            java.util.ArrayDeque<String> keep = new java.util.ArrayDeque<String>();
            BufferedReader r = new BufferedReader(new FileReader(f));
            try {
                String ln;
                while ((ln = r.readLine()) != null) {
                    keep.addLast(ln);
                    while (keep.size() > Math.max(1, limit)) {
                        keep.removeFirst();
                    }
                }
            } finally {
                r.close();
            }
            out.addAll(keep);
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 【修626-Y E4】按 tag 计数（战报页用）：返回 "tag=N tag=N …"（计数降序）。 */
    public static String countByTag() {
        try {
            File f = new File(LEDGER);
            if (f == null || !f.exists() || f.length() > 4L * 1024 * 1024) {
                return "（台账文件不存在或过大）";
            }
            java.util.Map<String, Integer> m = new java.util.HashMap<String, Integer>();
            BufferedReader r = new BufferedReader(new FileReader(f));
            try {
                String ln;
                while ((ln = r.readLine()) != null) {
                    int b = ln.indexOf("] ");
                    if (b < 0) {
                        continue;
                    }
                    int e = ln.indexOf('|', b + 2);
                    if (e < 0) {
                        continue;
                    }
                    String tag = ln.substring(b + 2, e).trim();
                    if (tag.length() == 0 || tag.length() > 40) {
                        continue;
                    }
                    Integer c = m.get(tag);
                    m.put(tag, Integer.valueOf(c == null ? 1 : c.intValue() + 1));
                }
            } finally {
                r.close();
            }
            java.util.List<java.util.Map.Entry<String, Integer>> l =
                    new java.util.ArrayList<java.util.Map.Entry<String, Integer>>(m.entrySet());
            l.sort(new java.util.Comparator<java.util.Map.Entry<String, Integer>>() {
                @Override
                public int compare(java.util.Map.Entry<String, Integer> a,
                                   java.util.Map.Entry<String, Integer> b2) {
                    return b2.getValue().intValue() - a.getValue().intValue();
                }
            });
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (java.util.Map.Entry<String, Integer> e2 : l) {
                if (n++ >= 18) {
                    sb.append("…");
                    break;
                }
                sb.append(e2.getKey()).append('=').append(e2.getValue()).append("  ");
            }
            return sb.length() == 0 ? "（暂无记录）" : sb.toString().trim();
        } catch (Throwable t) {
            return "统计异常：" + t;
        }
    }

}
