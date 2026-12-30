package com.terminalbane.agent;

import java.io.File;
import java.io.FileReader;
import java.io.BufferedReader;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-G · 2026-10-11】**动作台账 + 会话生死标记 + 自适应熔断**（可归因化第一档）。
 *
 * <p>为什么要有它（实测缺口）：
 * <ol>
 *   <li>打断台账（mod 侧 {@code terminalbane-freeze-chop.log}）**540 条零时间戳** ⇒ 事后无法判断
 *       某次动手发生在硬终止前 2 秒还是 10 分钟前（10-10 / 10-11 两次突死都只能靠推测）；</li>
 *   <li>**没有"干净退出 vs 硬终止"的标记** ⇒ 连"这次是不是被打死的"都要靠人回忆；</li>
 *   <li>**没有任何熔断** ⇒ 同一个坑可以反复踩（修256 实锤：interrupt 打断外部模组核心线程 ⇒ 进程突死）。</li>
 * </ol>
 *
 * <p>本类做三件事：
 * <ol>
 *   <li><b>动作台账</b>（{@link #record}）：我方每次"激进动作"（拦线程 / 打断 / 字节手术 / 注册兜底…）
 *       追加一行到 {@code FCL/terminalbane-actions.log}，**逐行 flush**（硬终止也不丢最后一行）。
 *       格式固定为 {@code [MM-dd HH:mm:ss.SSS] 标签|细节|epoch=毫秒} —— 人类可读 + 机器可解析。</li>
 *   <li><b>会话生死标记</b>（{@link #beginSession}）：启动写 {@code SESSION_START}，shutdown hook 写
 *       {@code CLEAN_EXIT}。下次启动若发现上次**没有** {@code CLEAN_EXIT} ⇒ 判"上次硬终止"，
 *       用 {@code terminalbane-hb.txt} 的 mtime 逼近死亡时刻，把**死亡前 30 秒内**的我方动作点名。</li>
 *   <li><b>自适应熔断</b>（{@link #fused}）：同一标签累计 2 次落在硬终止窗口内 ⇒ 熔断该标签（持久化到
 *       {@code terminalbane-fuse.txt}），动作点在动手前先查 {@link #fused}；mod 侧标签额外把关键词写进
 *       {@code terminalbane-disarm.txt}（复用既有拆弹通道，mod 每 3 秒读一次）。</li>
 * </ol>
 *
 * <p>纪律：只读线程/文件信息、只写台账与熔断状态；**任何异常都不得外泄**（agent 绝不能弄崩游戏）。
 */
final class ActionLedger {

    /** 台账/状态文件所在目录（与 agent.log / hb.txt 同居所，方便一起取证）。
     *  <p>可用系统属性 {@code -Dtb.ledgerDir=…} 覆盖：**只为单元测试**（容器里没有设备路径）。
     *  <p>【接手轮 · 2026-10-15】再过一道 {@link TestMode#redirect}：测试态下强制改道 /tmp ——
     *  本台账的污染比日志更凶：单测写的标签/类名与实机**一字不差**（见
     *  {@code 交接材料/事故-证据污染-容器自检写进设备取证文件.md} 第二节实测）。 */
    static final String DIR = TestMode.redirect(
            System.getProperty("tb.ledgerDir", "/storage/emulated/0/FCL"));
    static final String LEDGER = DIR + "/terminalbane-actions.log";
    static final String SESSION = DIR + "/terminalbane-session.txt";
    static final String FUSE = DIR + "/terminalbane-fuse.txt";
    static final String DISARM = DIR + "/terminalbane-disarm.txt";
    static final String HB = DIR + "/terminalbane-hb.txt";

    /** "死亡前多少毫秒内的动作"算与我们的动手有关。 */
    private static final long WINDOW_MS = 30_000L;
    /** 累计几次落在窗口内就熔断。 */
    private static final int FUSE_AT = 2;
    /** 台账超过这个大小就滚动到 .old（防无限增长）。 */
    private static final long MAX_SIZE = 512 * 1024L;

    /** 【20261225 日志降噪】同一标签/归一化消息 2 秒内最多 4 条；accessAcl 等高频流水不再淹没台账。
     *  同时修掉与 mod 侧双 writer 轮转互踩：轮转改为 copy→truncate（保留 inode），不再 rename。 */
    private static final long NOISE_WINDOW_MS = 2000L;
    private static final int NOISE_LIMIT = 4;
    private static final Map<String, long[]> NOISE = new ConcurrentHashMap<String, long[]>();
    private static final AtomicLong NOISE_SUPPRESSED = new AtomicLong();

    private static final Object LOCK = new Object();
    /** 【CR88m】常开台账 writer：逐行 flush 保留硬终止取证，但不再每条 open/close。 */
    private static FileWriter LEDGER_WRITER = null;
    private static String LEDGER_WRITER_PATH = null;
    private static final java.time.format.DateTimeFormatter FMT =
            java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS");   // [626-CQ] thread safe
    private static final Map<String, Integer> STRIKES = new ConcurrentHashMap<String, Integer>();
    private static final Set<String> FUSED = ConcurrentHashMap.newKeySet();
    private static final AtomicLong COUNT = new AtomicLong();
    private static volatile long lastActionAt = 0L;
    private static volatile String lastActionTag = "-";
    private static volatile boolean started = false;
    /** 上次会话硬终止的判因结论（供自证行/日志引用）。 */
    private static volatile String lastDeathVerdict = "-";

    static {
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                @Override
                public void run() {
                    closeLedgerWriter();
                }
            }, "tb-actionledger-writer-close"));
        } catch (Throwable ignored) {
            /* 允许：关不掉 writer 只是少一次 flush */
        }
    }

    private ActionLedger() {
    }

    /** 时间戳（人类可读）。 */
    private static String stamp(long t) {
        try {
            return FMT.format(java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), java.time.ZoneId.systemDefault()));
        } catch (Throwable ignored) {
            return String.valueOf(t);
        }
    }

    /** 【1】动作台账：一行一条，逐行 flush。标签建议：threadBlock / chop624 / chop257 / chop543 / seal272 / regFallback。 */
    static void record(String tag, String msg) {
        try {
            long t = System.currentTimeMillis();
            COUNT.incrementAndGet();
            lastActionAt = t;
            lastActionTag = tag == null ? "-" : tag;
            if (noiseLimited(tag, msg, t)) {
                NOISE_SUPPRESSED.incrementAndGet();
                return;
            }
            String line = "[" + stamp(t) + "] " + (tag == null ? "-" : tag) + "|"
                    + (msg == null ? "" : msg) + "|epoch=" + t;
            writeLine(line);
        } catch (Throwable ignored) {
        }
    }

    /** 【2】会话开始：判上次是否硬终止 + 归因 + 熔断；注册干净退出钩子。 */
    static void beginSession(String ver) {
        try {
            if (started) {
                return;
            }
            started = true;
            new File(DIR).mkdirs();
            String prev = readAll(SESSION);
            boolean hadStart = prev != null && prev.indexOf("SESSION_START") >= 0;
            boolean hadClean = prev != null && prev.indexOf("CLEAN_EXIT") >= 0;
            writeAll(SESSION, "SESSION_START " + stamp(System.currentTimeMillis()) + " ver=" + (ver == null ? "?" : ver) + "\n");
            try {
                Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                    @Override
                    public void run() {
                        cleanExit();
                    }
                }, "tb-actionledger-exit"));
            } catch (Throwable ignored) {
            }
            loadFuse();
            if (hadStart && !hadClean) {
                correlate();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 正常退出标记。 */
    private static void cleanExit() {
        try {
            writeAll(SESSION, "SESSION_START " + stamp(System.currentTimeMillis()) + " ver=exit\nCLEAN_EXIT "
                    + stamp(System.currentTimeMillis()) + "\n");
        } catch (Throwable ignored) {
        }
    }

    /** 【3】熔断查询：true ⇒ 该标签已被熔断（动作点应"只记账不动手"）。 */
    static boolean fused(String tag) {
        try {
            return tag != null && FUSED.contains(tag);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 自证行片段。 */
    static String report() {
        return "台账=" + COUNT.get() + "/熔断" + FUSED.size() + "(" + (lastActionTag == null ? "-" : lastActionTag) + ")";
    }

    /** 上次会话硬终止的判因结论（"与我们的动手无关" / "最后一条=xxx" / "-"）。 */
    static String deathVerdict() {
        return lastDeathVerdict;
    }

    // ================= 内部 =================

    /** 归因：上次硬终止 ⇒ 用 hb.txt 的 mtime 逼近死亡时刻，找窗口内的我方动作。 */
    private static void correlate() {
        try {
            long hb = new File(HB).lastModified();
            List<String> lines = readLines(LEDGER);
            List<String> hits = new ArrayList<String>();
            String lastTag = null;
            String lastMsg = null;
            for (int i = lines.size() - 1; i >= 0 && hits.size() < 12; i--) {
                long ts = epochOf(lines.get(i));
                if (ts <= 0) {
                    continue;
                }
                if (hb > 0 && ts >= hb - WINDOW_MS && ts <= hb + 5000L) {
                    hits.add(lines.get(i));
                    if (lastTag == null) {
                        lastTag = tagOf(lines.get(i));
                        lastMsg = lines.get(i);
                    }
                }
                // 台账是追加式的：一旦早于窗口下界就可以停（更早的必然更早）
                if (hb > 0 && ts < hb - WINDOW_MS) {
                    break;
                }
            }
            if (lastTag != null) {
                lastDeathVerdict = "上次硬终止；死亡前 30s 内有我方动作 " + hits.size() + " 条，最后一条=" + lastTag;
                AgentLog.warn("[修626-G 生死判定] 上次会话**硬终止**（无 CLEAN_EXIT）⇒ " + lastDeathVerdict);
                for (int i = hits.size() - 1; i >= 0; i--) {
                    AgentLog.warn("[修626-G 临终动作] " + hits.get(i));
                }
                strike(lastTag);
            } else {
                lastDeathVerdict = "上次硬终止；死亡前 30s 内无我方动作（疑对手/系统/LMK）";
                AgentLog.warn("[修626-G 生死判定] 上次会话**硬终止**（无 CLEAN_EXIT）⇒ " + lastDeathVerdict);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 记一次"死在它后 30 秒内"；累计到阈值 ⇒ 熔断。 */
    private static void strike(String tag) {
        try {
            Integer cur = STRIKES.get(tag);
            int s = (cur == null ? 0 : cur.intValue()) + 1;
            STRIKES.put(tag, Integer.valueOf(s));
            if (s >= FUSE_AT && FUSED.add(tag)) {
                AgentLog.warn("[修626-G 自适应熔断] 标签「" + tag + "」累计 " + s
                        + " 次落在硬终止窗口内 ⇒ **本局起该机制只记账不动手**（写 " + FUSE + "）");
                if (tag.startsWith("chop")) {
                    appendDisarm("nointerrupt"); // mod 侧打断通道（BaneBytecodeGuard 每 3s 读一次）
                }
            }
            saveFuse();
        } catch (Throwable ignored) {
        }
    }

    private static void appendDisarm(String keyword) {
        try {
            writeAll(FUSE, ""); // 触发一次落盘（保持文件存在）
            FileWriter fw = new FileWriter(DISARM, true);
            fw.write(keyword + "\n");
            fw.flush();
            fw.close();
        } catch (Throwable ignored) {
        }
    }

    private static void loadFuse() {
        try {
            List<String> lines = readLines(new File(FUSE));
            for (String ln : lines) {
                int eq = ln.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String tag = ln.substring(0, eq).trim();
                String v = ln.substring(eq + 1).trim();
                try {
                    STRIKES.put(tag, Integer.valueOf((int) Long.parseLong(v.split("\\s+")[0])));
                } catch (Throwable ignored) {
                }
                if (ln.indexOf("FUSED") >= 0) {
                    FUSED.add(tag);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void saveFuse() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("# tag=累计次数 [FUSED=已熔断]\n");
            for (Map.Entry<String, Integer> e : STRIKES.entrySet()) {
                sb.append(e.getKey()).append('=').append(e.getValue())
                        .append(FUSED.contains(e.getKey()) ? " FUSED" : "").append('\n');
            }
            writeAll(FUSE, sb.toString());
        } catch (Throwable ignored) {
        }
    }

    private static String tagOf(String line) {
        try {
            int i = line.indexOf("] ");
            int j = line.indexOf('|', i + 2);
            if (i < 0 || j < 0) {
                return null;
            }
            return line.substring(i + 2, j).trim();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long epochOf(String line) {
        try {
            int k = line.lastIndexOf("epoch=");
            if (k < 0) {
                return 0L;
            }
            return Long.parseLong(line.substring(k + 6).trim());
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    /** 归一化 + 限流：同一标签/形态在 2 秒内最多 4 条；返回 true=本条只计数不落盘。 */
    private static boolean noiseLimited(String tag, String msg, long now) {
        try {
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
            if (NOISE.size() > 2048) {
                NOISE.clear();
            }
            String key = sb.toString();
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

    private static void writeLine(String line) {
        synchronized (LOCK) {
            try {
                File f = new File(LEDGER);
                if (f.exists() && f.length() > MAX_SIZE) {
                    // 【20261225】与 mod 侧共用台账：copy→truncate（同 inode，append 写者继续写新文件）。
                    //   旧 rename 会让另一侧仍打开的 FileWriter 继续写 .old（实测 .old 涨到 542MB）。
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
                if (LEDGER_WRITER == null || !LEDGER.equals(LEDGER_WRITER_PATH)) {
                    closeLedgerWriterLocked();
                    LEDGER_WRITER = new FileWriter(LEDGER, true);
                    LEDGER_WRITER_PATH = LEDGER;
                }
                // 【接手轮 · 2026-10-15】测试态行首加 [TEST]：事后一眼可辨"这条不是实机跑的"
                LEDGER_WRITER.write(TestMode.marker() + line + "\n");
                LEDGER_WRITER.flush();
            } catch (Throwable ignored) {
                closeLedgerWriterLocked();
            }
        }
    }

    /** 【CR88m】关闭常开台账 writer（调用方需持有 LOCK）。 */
    private static void closeLedgerWriterLocked() {
        try {
            if (LEDGER_WRITER != null) {
                LEDGER_WRITER.flush();
                LEDGER_WRITER.close();
            }
        } catch (Throwable ignored) {
            /* 允许：关不掉就丢弃句柄 */
        }
        LEDGER_WRITER = null;
        LEDGER_WRITER_PATH = null;
    }

    /** 【CR88m】线程安全的关闭入口（shutdown hook / 异常兜底）。 */
    private static void closeLedgerWriter() {
        synchronized (LOCK) {
            closeLedgerWriterLocked();
        }
    }

    private static void writeAll(String path, String content) {
        synchronized (LOCK) {
            try {
                FileWriter fw = new FileWriter(path, false);
                fw.write(content);
                fw.flush();
                fw.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String readAll(String path) {
        try {
            return readAll(new File(path));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readAll(File f) {
        try {
            if (f == null || !f.exists() || f.length() > 4L * 1024 * 1024) {
                return null;
            }
            BufferedReader r = new BufferedReader(new FileReader(f));
            try {
                StringBuilder sb = new StringBuilder();
                String ln;
                while ((ln = r.readLine()) != null) {
                    sb.append(ln).append('\n');
                }
                return sb.toString();
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static List<String> readLines(String path) {
        return readLines(new File(path));
    }

    private static List<String> readLines(File f) {
        List<String> out = new ArrayList<String>();
        try {
            String all = readAll(f);
            if (all == null) {
                return out;
            }
            int i = 0;
            while (i < all.length()) {
                int j = all.indexOf('\n', i);
                if (j < 0) {
                    j = all.length();
                }
                String ln = all.substring(i, j).trim();
                if (ln.length() > 0) {
                    out.add(ln);
                }
                i = j + 1;
            }
        } catch (Throwable ignored) {
        }
        return out;
    }
}
