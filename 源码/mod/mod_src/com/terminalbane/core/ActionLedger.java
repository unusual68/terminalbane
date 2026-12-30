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
    private static final String LEDGER = BaneForensics.ROOT + "/terminalbane-actions.log";
    /** 拆弹文件（与 agent 侧 LastGasp/BaneBytecodeGuard 同一约定）。 */
    private static final String DISARM = BaneForensics.ROOT + "/terminalbane-disarm.txt";
    /** 台账滚动阈值。 */
    private static final long MAX_SIZE = 512L * 1024L;
    /** 拆弹文件缓存时长（3 秒，避免每 tick 读盘）。 */
    private static final long DISARM_TTL_MS = 3000L;

    private static final Object LOCK = new Object();
    /** 【20261225 日志降噪】非关键标签按「标签+归一化消息」限流：2 秒内同一形态最多 4 条；
     *  另修掉与 agent 侧双 writer 轮转互踩：轮转改成 copy→truncate（保持同一 inode），不再 rename。 */
    private static final long NOISE_WINDOW_MS = 2000L;
    private static final int NOISE_LIMIT = 4;
    private static final java.util.concurrent.ConcurrentHashMap<String, long[]> NOISE =
            new java.util.concurrent.ConcurrentHashMap<String, long[]>();
    private static final AtomicLong NOISE_SUPPRESSED = new AtomicLong();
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
            boolean critical = tag != null && CRITICAL.contains(tag);
            // 【20261225 日志降噪】非关键标签按归一化形态限流（如 accessAcl 的 (第N次) 只留前 4 条）。
            if (!critical && noiseLimited(tag, msg, t)) {
                NOISE_SUPPRESSED.incrementAndGet();
                return;
            }
            COUNT.incrementAndGet();
            // 【修814】镜像一份到事件流：台账是所有"值得记的事"的统一入口，
            //   在这里镜像等于零遗漏覆盖所有既有点位（APK 可以按序号增量拉取）。
            try {
                EventStream.push(tag, msg);
            } catch (Throwable ignored) {
                /* 允许：事件流失败绝不影响台账 */
            }
            String line = "[" + FMT.format(java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), java.time.ZoneId.systemDefault())) + "] " + (tag == null ? "-" : tag) + "|"
                    + (msg == null ? "" : msg) + "|epoch=" + t;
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

    /**
     * 【修899 · 车C/C3】**因果四元组**：触发源 → 动作 → 目标 → 结果。
     * <p>现有 {@link #record(String, String)} 只有"动作|细节"，事后无法回答"谁触发的、结论是什么"。
     * 新点位一律用这个；老点位不用改（两套并存，格式可 grep）。
     */
    public static void cause(String tag, String cause, String detail) {
        record(tag, "cause=" + (cause == null ? "-" : cause) + "｜" + (detail == null ? "" : detail));
    }

    /** 归一化 + 限流：同一标签/形态在 2 秒内最多 4 条；返回 true=本条应丢弃。 */
    private static boolean noiseLimited(String tag, String msg, long now) {
        try {
            String key = noiseKey(tag, msg);
            if (NOISE.size() > 2048) {
                NOISE.clear();
            }
            long[] st = NOISE.get(key);
            if (st == null) {
                st = new long[]{now, 0L};
                NOISE.put(key, st);
            }
            synchronized (st) {
                if (now - st[0] >= NOISE_WINDOW_MS) {
                    st[0] = now;
                    st[1] = 0L;
                }
                st[1]++;
                return st[1] > NOISE_LIMIT;
            }
        } catch (Throwable t) {
            return false;
        }
    }

    private static String noiseKey(String tag, String msg) {
        StringBuilder sb = new StringBuilder(160);
        sb.append(tag == null ? "-" : tag).append('|');
        if (msg != null) {
            boolean lastNum = false;
            for (int i = 0; i < msg.length() && sb.length() < 160; i++) {
                char c = msg.charAt(i);
                if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')) {
                    if (!lastNum) {
                        sb.append('#');
                        lastNum = true;
                    }
                } else {
                    sb.append(c);
                    lastNum = false;
                }
            }
        }
        return sb.toString();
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
                // 【20261225】与 agent 侧共用同一台账：轮转改成 copy→truncate（同一 inode，append 写者无需重开）。
                //   旧实现 rename 后，agent 的常开 FileWriter 仍写 .old ⇒ .old 曾涨到 542MB。
                File old = new File(LEDGER + ".old");
                try {
                    java.nio.file.Files.copy(f.toPath(), old.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (Throwable ignored) {
                }
                try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "rw")) {
                    raf.setLength(0L);
                } catch (Throwable ignored) {
                }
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

    // ------------------------------------------------------------------ 【修703】内存环形取证

    /**
     * 最近若干次 {@code Entity.setRemoved(...)} 的尝试（reason / 实体 / 调用者 / 是否被我方 cancel）。
     *
     * <p>只放内存、**不落盘**：这条路径每秒可能几十次，写盘会把 tick 拖死。
     * 用途：{@link com.terminalbane.core.RawEntity} 发现 {@code removalReason} 从 null 变非 null 时，
     * 对照这份环 —— 环里没有对应记录 ⇒ 判定为“直写字段，方法钩子不可见”，而不是我们漏看。
     */
    private static final java.util.ArrayDeque<String> REMOVAL_ATTEMPTS = new java.util.ArrayDeque<String>();
    /** 最近若干次“我方实体的 EntityJoinLevelEvent 被取消”。 */
    private static final java.util.ArrayDeque<String> JOIN_CANCELS = new java.util.ArrayDeque<String>();
    private static final int TRACE_MAX = 8;
    private static final AtomicLong REMOVAL_ATTEMPTS_N = new AtomicLong();
    private static final AtomicLong JOIN_CANCELS_N = new AtomicLong();

    /** 记一次 setRemoved 尝试（内存环）。 */
    public static void noteRemovalAttempt(String s) {
        try {
            REMOVAL_ATTEMPTS_N.incrementAndGet();
            synchronized (LOCK) {
                REMOVAL_ATTEMPTS.addLast(s == null ? "-" : s);
                while (REMOVAL_ATTEMPTS.size() > TRACE_MAX) {
                    REMOVAL_ATTEMPTS.removeFirst();
                }
            }
        } catch (Throwable ignored) {
            /* 允许：取证缓冲失败不影响移除链 */
        }
    }

    /** 最近一次 setRemoved 尝试（无记录返回 null）。 */
    public static String lastRemovalAttempt() {
        try {
            synchronized (LOCK) {
                return REMOVAL_ATTEMPTS.isEmpty() ? null : REMOVAL_ATTEMPTS.peekLast();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** setRemoved 尝试累计次数（用于“钩子到底有没有被走到”的对账）。 */
    public static long removalAttempts() {
        return REMOVAL_ATTEMPTS_N.get();
    }

    /** 记一次“我方实体 join 事件被取消”。 */
    public static void noteJoinCancel(String s) {
        try {
            JOIN_CANCELS_N.incrementAndGet();
            synchronized (LOCK) {
                JOIN_CANCELS.addLast(s == null ? "-" : s);
                while (JOIN_CANCELS.size() > TRACE_MAX) {
                    JOIN_CANCELS.removeFirst();
                }
            }
        } catch (Throwable ignored) {
            /* 允许：取证缓冲失败不影响事件链 */
        }
    }

    /** 最近一次 join 事件取消（无记录返回 null）。 */
    public static String lastJoinCancel() {
        try {
            synchronized (LOCK) {
                return JOIN_CANCELS.isEmpty() ? null : JOIN_CANCELS.peekLast();
            }
        } catch (Throwable t) {
            return null;
        }
    }

}
