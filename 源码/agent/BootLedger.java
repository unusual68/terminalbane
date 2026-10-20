package com.terminalbane.agent;

import java.io.File;
import java.io.FileWriter;
import java.io.RandomAccessFile;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修462 · 取长补短之二：重启哨兵（学它的 {@code JvmRestart}）】。
 *
 * <p>对手实证（解析结论）：「回响物语2.0.0」有 {@code JvmRestart} —— **把 JVM 重启掉**。
 * 对它来说这是"重置战场"：我们的热状态（在案名单、封印、热更新）全部归零，而它自己的东西会在下一次启动里
 * 重新站起来。对我们来说，痛点是**我们看不到发生过**（重启后日志是新的，上一局的痕迹没了）。
 *
 * <p>本类把"重启"变成一条**可数的事实**（不猜、不拦）：
 * <ol>
 *   <li>每次启动往 {@code FCL/terminalbane-boot.log} 追加一行：时刻、pid、agent/mod jar 的 md5、距上次启动的间隔；</li>
 *   <li>若「距上次启动 &lt; 90 秒」⇒ 记一次**快速重启**（{@code FAST}）⇒ 台账点名
 *       「疑被强杀/重启（JvmRestart 类手法）」；</li>
 *   <li>同一进程里连续多次快速重启（≥3）⇒ {@code STORM}（重启风暴）⇒ 台账升级；</li>
 *   <li>同时把「重启前状态还有多少被保留」作为一个可查数（需要时用 {@link #lastBootAgeMs()} 与
 *       {@link #line()} 看）。</li>
 * </ol>
 * 注：我们**不**去拦重启（拦不掉、风险高）；但"重启了多少次、间隔多久、是谁的 md5 变了"从此全有据可查。
 */
public final class BootLedger {

    /** 快速重启计数（距上次启动 &lt; 90s）。 */
    public static final AtomicLong FAST = new AtomicLong();
    /** 重启风暴计数（同一进程内连续快速重启 ≥3 次）。 */
    public static final AtomicLong STORM = new AtomicLong();
    /** 启动总次数（本进程内见到的记录条数）。 */
    public static final AtomicLong BOOTS = new AtomicLong();

    private static final String LOG = "/storage/terminalbane/../emulated/0/FCL/terminalbane-boot.log";
    private static final String LOG_REAL = "/storage/emulated/0/FCL/terminalbane-boot.log";
    private static final long FAST_MS = 90000L;

    private static volatile long bootMs = 0L;
    private static volatile long prevBootMs = 0L;

    private BootLedger() {
    }

    /** 进程启动时调一次（幂等：重复调用只生效第一次）。 */
    public static void noteBoot() {
        if (bootMs > 0L) {
            return;
        }
        bootMs = System.currentTimeMillis();
        try {
            prevBootMs = readLastBootMs();
            long gap = prevBootMs > 0 ? (bootMs - prevBootMs) : -1L;
            if (gap > 0 && gap < FAST_MS) {
                long f = FAST.incrementAndGet();
                if (f >= 3) {
                    STORM.incrementAndGet();
                }
                AgentLog.warn("[修462 重启哨兵] 距上次启动仅 " + (gap / 1000L) + "s ⇒ 疑被强杀/重启"
                        + "（JvmRestart 类手法；累计快速重启 " + f + " 次"
                        + (f >= 3 ? "，已达“重启风暴”" : "") + "）");
            }
            append(bootMs, gap);
            BOOTS.incrementAndGet();
        } catch (Throwable t) {
            AgentLog.warn("[修462 重启哨兵] 记录启动失败：" + t);
        }
    }

    public static long bootMs() {
        return bootMs;
    }

    /** 距上次启动多久（毫秒；无记录返回 -1）。 */
    public static long lastBootAgeMs() {
        return prevBootMs > 0 ? (System.currentTimeMillis() - prevBootMs) : -1L;
    }

    private static String path() {
        try {
            File f = new File(LOG_REAL);
            if (f.getParentFile() != null && f.getParentFile().isDirectory()) {
                return LOG_REAL;
            }
        } catch (Throwable ignored) {
        }
        return LOG;
    }

    /** 读日志最后一行的时间戳。 */
    private static long readLastBootMs() {
        try {
            File f = new File(path());
            if (!f.isFile() || f.length() <= 0) {
                return -1L;
            }
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            try {
                long len = raf.length();
                int cap = (int) Math.min(512L, len);
                byte[] buf = new byte[cap];
                raf.seek(len - cap);
                raf.readFully(buf);
                String s = new String(buf, java.nio.charset.StandardCharsets.UTF_8);
                int nl = s.lastIndexOf('\n');
                if (nl >= 0 && nl + 1 < s.length()) {
                    s = s.substring(nl + 1);
                }
                int sp = s.indexOf(' ');
                if (sp > 0) {
                    return Long.parseLong(s.substring(0, sp).trim());
                }
            } finally {
                raf.close();
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    private static void append(long ts, long gap) {
        try {
            String agentMd5 = "";
            String modMd5 = "";
            try {
                agentMd5 = Integrity.md5File(new File("/storage/emulated/0/FCL/terminalbane-agent.jar"));
                modMd5 = Integrity.md5File(new File(
                        "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar"));
            } catch (Throwable ignored) {
            }
            String pid = "?";
            try {
                pid = java.lang.management.ManagementFactory.getRuntimeMXBean().getName();
            } catch (Throwable ignored) {
            }
            FileWriter w = new FileWriter(path(), true);
            try {
                w.write(ts + " gap=" + (gap < 0 ? "-1" : String.valueOf(gap))
                        + " pid=" + pid + " agent=" + shortMd5(agentMd5) + " mod=" + shortMd5(modMd5) + '\n');
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String shortMd5(String s) {
        if (s == null || s.length() < 8) {
            return String.valueOf(s);
        }
        return s.substring(0, 8);
    }

    /** 自证行片段。 */
    public static String line() {
        return "重启哨兵=快启" + FAST.get() + "/风暴" + STORM.get() + "/启" + BOOTS.get();
    }
}