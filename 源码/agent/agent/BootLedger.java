package com.terminalbane.agent;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修462 · 取长补短之二：重启哨兵（学它的 {@code JvmRestart}）】。
 *
 * <p>对手实证（解析结论）：「外部模组」有 {@code JvmRestart} —— **把 JVM 重启掉**。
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
 *
 * <p>【20261226 · 启动安全模式闭环（学 某外部实现 的启动前档位/恢复入口）】
 * <ol>
 *   <li>跨进程维护"连续快启次数"：快启（间隔 &lt; 90s）累加；间隔正常（≥90s）或本次已进入世界则清零。
 *       计数固定落盘 {@code FCL/terminalbane-bootfast.count}（可用 {@code -Dtb.boot.fastCountFile=} 覆盖，测试用）。</li>
 *   <li>连续快启 ≥ 阈值（默认 3，{@code -Dtb.boot.autoSafeCount=N} 可调；设 1 表示首次快启即触发）且自动安全启用
 *       （默认启用，{@code -Dtb.boot.autoSafe=0} 可关）⇒ 写安全模式 marker
 *       （路径与 mod 的 {@code SafeMode.MARKER} 一致；可用 {@code -Dtb.safemode.marker=} 覆盖，测试用；已有不覆盖）。</li>
 *   <li>{@link #noteBoot()} 在 {@code AgentConfig.load()} **之前**调用 ⇒ marker 在本局就被 agent 配置读取到
 *       （agent 进 safeMode、mod 的 mixin 插件也跳过全部 mixin），同时下次启动继续生效。避免"进不了游戏就改不了配置"的死循环。</li>
 *   <li>恢复：游戏内『应急』页「恢复正常启动」同时删除 marker 与快启计数文件；或手工同时删除两者。
 *       只删 marker 不删计数会被旧计数在 90 秒内重启时立刻再次写回。</li>
 *   <li>原有 FAST/STORM/BOOTS 统计与 {@link #line()} 格式保持不变；本机制只新增计数文件与 marker。</li>
 * </ol>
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

    /** 【20261226】连续快启计数文件（与 mod 侧恢复按钮约定同名；可由 -Dtb.boot.fastCountFile 覆盖，测试用）。 */
    private static final String FAST_COUNT_REAL = "/storage/emulated/0/FCL/terminalbane-bootfast.count";
    private static final String FAST_COUNT_PROP = "tb.boot.fastCountFile";

    /** 安全模式 marker：必须与 mod {@code com.terminalbane.core.SafeMode.MARKER}、AgentConfigLoader 的读取路径一致。 */
    private static final String SAFE_MARKER = "/storage/emulated/0/FCL/terminalbane-safemode.txt";
    private static final String SAFE_MARKER_PROP = "tb.safemode.marker"; // 与 mod SafeMode.MARKER_PROPERTY 同名
    private static final String AUTO_SAFE_PROP = "tb.boot.autoSafe"; // 0/false/off = 关闭自动安全
    private static final String[] AUTO_SAFE_COUNT_PROPS = {"tb.boot.autoSafeCount", "tb.boot.fastThreshold"};
    private static final int AUTO_SAFE_COUNT_DEFAULT = 3;
    private static final int AUTO_SAFE_COUNT_MAX = 50;
    /** 进入世界后的清零观察窗口（毫秒；daemon 线程每 2s 看一次）。 */
    private static final long READY_WATCH_MS = 360000L;

    private static volatile long bootMs = 0L;
    private static volatile long prevBootMs = 0L;
    /** 本进程读到的连续快启计数（仅观测用；真正真值在计数文件里）。 */
    private static volatile int fastStreak = 0;
    private static volatile boolean readyWatcherStarted = false;

    private BootLedger() {
    }

    /** 进程启动时调一次（幂等：重复调用只生效第一次）。 */
    public static synchronized void noteBoot() {
        if (bootMs > 0L) {
            return;
        }
        bootMs = System.currentTimeMillis();
        long gap = -1L;
        try {
            prevBootMs = readLastBootMs();
            gap = prevBootMs > 0 ? (bootMs - prevBootMs) : -1L;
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
        try {
            // 【20261226】必须在 AgentConfig.load 之前执行（本方法由 TBAgent.noteBoot 早段调用）：
            //   写了 marker 后，本次 AgentConfig.load 与 mod 的 MixinPlugin 都能读到 ⇒ 这一局就进安全模式。
            autoSafe(gap);
        } catch (Throwable t) {
            try {
                AgentLog.warn("[启动安全模式] 自动安全判定失败（不影响本次启动）：" + t);
            } catch (Throwable ignored) {
            }
        }
    }

    public static long bootMs() {
        return bootMs;
    }

    /** 距上次启动多久（毫秒；无记录返回 -1）。 */
    public static long lastBootAgeMs() {
        return prevBootMs > 0 ? (System.currentTimeMillis() - prevBootMs) : -1L;
    }

    // ------------------------------------------------------------------ 【20261226】启动安全模式闭环

    /**
     * 已进入世界：连续快启计数清零（持久化）。
     * <p>由 {@link #noteBoot()} 起的 daemon 观察线程在检测到 {@code TBAgent.READY_CONFIRMED}（或
     * {@code LifeSourceTargets.gameReady()}）为真时调用；也可被后续接线直接调用（幂等）。
     */
    public static synchronized void noteWorldReady() {
        try {
            File f = fastCountFile();
            if (f == null) {
                fastStreak = 0;
                return;
            }
            int cur = readFastCount(f);
            if (cur != 0) {
                writeFastCount(f, 0);
                AgentLog.info("[启动安全模式] 本次已进入世界 ⇒ 连续快启计数清零（下次启动不再累计）");
            }
            fastStreak = 0;
        } catch (Throwable t) {
            try {
                AgentLog.warn("[启动安全模式] 进入世界后清计数失败（不影响游戏）：" + t);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 当前连续快启计数（本进程启动时读到的值；观测用）。 */
    public static int fastStreak() {
        return fastStreak;
    }

    /** 自动安全一行摘要（台账/自检用）。 */
    public static String autoSafeLine() {
        String marker;
        try {
            marker = markerFile().isFile() ? "在" : "无";
        } catch (Throwable t) {
            marker = "?";
        }
        return "连快=" + fastStreak + "/" + autoSafeCount() + "（自动安全=" + (autoSafeEnabled() ? "开" : "关")
                + "，安全标记=" + marker + "）";
    }

    /** 供未来接线/测试直接调用的判定：是否要写安全标记（不写文件）。 */
    public static boolean autoSafeArmed() {
        return autoSafeEnabled() && fastStreak >= autoSafeCount();
    }

    private static void autoSafe(long gap) {
        boolean fast = gap > 0L && gap < FAST_MS;
        boolean normalGap = gap >= FAST_MS;
        File countFile = fastCountFile();
        int prev = countFile != null ? readFastCount(countFile) : 0;
        int streak;
        if (fast) {
            streak = prev + 1;
        } else if (normalGap) {
            // 间隔正常：上一次启动不是"快启死循环"（用户正常玩过/等了很久）⇒ 清零
            streak = 0;
        } else {
            // 无上次启动记录（首启/日志被清）⇒ 不累计
            streak = 0;
        }
        fastStreak = streak;
        if (countFile != null) {
            writeFastCount(countFile, streak);
        }
        int limit = autoSafeCount();
        File marker = markerFile();
        boolean markerExists = marker != null && marker.isFile();
        if (streak >= limit) {
            if (markerExists) {
                AgentLog.warn("[启动安全模式] 连续快启 " + streak + "/" + limit + "，安全标记已存在 ⇒ 不覆盖："
                        + (marker == null ? "?" : marker.getPath()));
            } else if (!autoSafeEnabled()) {
                AgentLog.warn("[启动安全模式] 连续快启 " + streak + "/" + limit
                        + "（已达阈值），但 -Dtb.boot.autoSafe=0 ⇒ 不写安全标记");
            } else if (marker != null && writeMarker(marker, streak, limit, gap, countFile)) {
                AgentLog.warn("==================================================================");
                AgentLog.warn("[启动安全模式] 检出连续快启 " + streak + " 次（阈值 " + limit
                        + "，最近间隔 " + (gap / 1000L) + "s，快启定义 < " + (FAST_MS / 1000L) + "s）");
                AgentLog.warn("[启动安全模式] 已写入安全标记：" + marker.getPath());
                AgentLog.warn("[启动安全模式] 本次启动即生效（marker 在 AgentConfig.load 之前写入）："
                        + "mod 侧 mixin 全跳过、agent 不装干预 transformer、运行期只观测。");
                AgentLog.warn("[启动安全模式] 恢复：游戏内『应急』页点『恢复正常启动（删安全标记+快启计数）』后重启；"
                        + "或同时删除 " + marker.getPath()
                        + (countFile == null ? "" : " 与 " + countFile.getPath()));
                AgentLog.warn("[启动安全模式] 只删 marker 不删计数：90 秒内重启会被旧计数再次写回。"
                        + "关闭自动安全：-Dtb.boot.autoSafe=0；调阈值：-Dtb.boot.autoSafeCount=N（默认 3）");
                AgentLog.warn("==================================================================");
            } else {
                AgentLog.warn("[启动安全模式] 连续快启 " + streak + "/" + limit + "，但写安全标记失败（路径不可写/父目录不存在）："
                        + (marker == null ? "?" : marker.getPath()));
            }
        } else if (fast && streak > 1) {
            AgentLog.warn("[启动安全模式] 连续快启 " + streak + "/" + limit + "（再 " + (limit - streak)
                    + " 次将自动进入安全模式；关闭：-Dtb.boot.autoSafe=0）");
        }
        if (streak > 0) {
            startReadyWatcher();
        }
    }

    /** 自动安全开关：默认开；-Dtb.boot.autoSafe=0/false/off/no 关闭。 */
    private static boolean autoSafeEnabled() {
        try {
            String v = System.getProperty(AUTO_SAFE_PROP, "1");
            if (v == null) {
                return true;
            }
            String s = v.trim();
            return !("0".equals(s) || "false".equalsIgnoreCase(s)
                    || "off".equalsIgnoreCase(s) || "no".equalsIgnoreCase(s));
        } catch (Throwable t) {
            return true;
        }
    }

    /** 连续快启阈值（默认 3；-Dtb.boot.autoSafeCount=N，夹到 1..50）。 */
    private static int autoSafeCount() {
        for (int i = 0; i < AUTO_SAFE_COUNT_PROPS.length; i++) {
            try {
                String v = System.getProperty(AUTO_SAFE_COUNT_PROPS[i]);
                if (v != null && v.trim().length() > 0) {
                    int n = Integer.parseInt(v.trim());
                    if (n < 1) {
                        n = 1;
                    }
                    if (n > AUTO_SAFE_COUNT_MAX) {
                        n = AUTO_SAFE_COUNT_MAX;
                    }
                    return n;
                }
            } catch (Throwable ignored) {
            }
        }
        return AUTO_SAFE_COUNT_DEFAULT;
    }

    private static File fastCountFile() {
        try {
            String p = System.getProperty(FAST_COUNT_PROP, "");
            if (p != null && p.trim().length() > 0) {
                return new File(p.trim());
            }
        } catch (Throwable ignored) {
        }
        return new File(FAST_COUNT_REAL);
    }

    private static File markerFile() {
        try {
            String p = System.getProperty(SAFE_MARKER_PROP, "");
            if (p != null && p.trim().length() > 0) {
                return new File(p.trim());
            }
        } catch (Throwable ignored) {
        }
        return new File(SAFE_MARKER);
    }

    private static int readFastCount(File f) {
        if (f == null || !f.isFile()) {
            return 0;
        }
        try {
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            try {
                int len = (int) Math.min(32L, raf.length());
                if (len <= 0) {
                    return 0;
                }
                byte[] buf = new byte[len];
                raf.readFully(buf);
                String s = new String(buf, java.nio.charset.StandardCharsets.US_ASCII).trim();
                int nl = s.indexOf('\n');
                if (nl >= 0) {
                    s = s.substring(0, nl).trim();
                }
                int sp = s.indexOf(' ');
                if (sp > 0) {
                    s = s.substring(0, sp);
                }
                int v = Integer.parseInt(s);
                return v > 0 ? Math.min(v, 1000) : 0;
            } finally {
                raf.close();
            }
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void writeFastCount(File f, int streak) {
        if (f == null) {
            return;
        }
        try {
            File parent = f.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.isDirectory()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            FileWriter w = new FileWriter(f, false);
            try {
                w.write(Integer.toString(Math.max(0, streak)));
                w.write('\n');
            } finally {
                w.close();
            }
        } catch (Throwable t) {
            try {
                AgentLog.warn("[启动安全模式] 写快启计数失败： " + t);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 写安全标记；已有（含并发出现）一律不覆盖。返回是否由本方法新建并写入成功。 */
    private static boolean writeMarker(File marker, int streak, int limit, long gap, File countFile) {
        try {
            File parent = marker.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.isDirectory()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            if (parent != null && !parent.isDirectory()) {
                return false;
            }
            if (marker.exists()) {
                return false; // 已有不覆盖（并发窗口也兜住）
            }
            if (!marker.createNewFile()) {
                return false; // 已被别人创建 ⇒ 不覆盖
            }
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
            String nl = "\n";
            StringBuilder sb = new StringBuilder(512);
            sb.append("TerminalBane 启动安全模式标记（自动写入）").append(nl);
            sb.append("原因=连续快启 ").append(streak).append(" 次（阈值 ").append(limit)
                    .append("；定义：距上次启动 < ").append(FAST_MS / 1000L).append(" 秒）").append(nl);
            sb.append("时间=").append(ts).append(nl);
            sb.append("最近间隔=").append(gap > 0 ? (gap / 1000L) : gap).append("s").append(nl);
            if (countFile != null) {
                sb.append("快启计数文件=").append(countFile.getPath()).append(nl);
            }
            sb.append("生效范围=agent（不装干预 transformer；只保留只观测/重入修复）、mod mixin（全部跳过）、运行期（BaneConfig.safeMode=true 只观测）").append(nl);
            sb.append("如何恢复：").append(nl);
            sb.append("  1) 进游戏后打开配置页『应急』，点『恢复正常启动（删安全标记+快启计数）』，重启即可；").append(nl);
            sb.append("  2) 或手动同时删除本文件").append(countFile == null ? "" : "与快启计数文件").append("（只删一个会被旧计数再次写回）；").append(nl);
            sb.append("  3) 若曾手动在 terminalbane-agent.properties 里写过 safeMode=true，也请改回 false。").append(nl);
            sb.append("关闭自动安全：启动参数 -Dtb.boot.autoSafe=0（默认开启）；调整阈值：-Dtb.boot.autoSafeCount=N（默认 3）。").append(nl);
            OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(marker, false), "UTF-8");
            try {
                w.write(sb.toString());
            } finally {
                w.close();
            }
            return true;
        } catch (Throwable t) {
            try {
                AgentLog.warn("[启动安全模式] 写安全标记失败：" + t);
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    /** 起一个 daemon 线程：本次已进入世界（READY_CONFIRMED=true）⇒ 连续快启计数清零。单飞、最多等 6 分钟。 */
    private static void startReadyWatcher() {
        if (readyWatcherStarted) {
            return;
        }
        synchronized (BootLedger.class) {
            if (readyWatcherStarted) {
                return;
            }
            readyWatcherStarted = true;
        }
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    long deadline = System.currentTimeMillis() + READY_WATCH_MS;
                    while (System.currentTimeMillis() < deadline) {
                        try {
                            Thread.sleep(2000L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                        if (agentReady()) {
                            noteWorldReady();
                            return;
                        }
                    }
                }
            }, "tb-boot-ready-watch");
            t.setDaemon(true);
            t.setPriority(1);
            t.start();
        } catch (Throwable t) {
            try {
                AgentLog.warn("[启动安全模式] 无法启动就绪观察线程（不影响启动）：" + t);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 反射读 TBAgent.READY_CONFIRMED（不直接依赖 TBAgent 类，避免测试/夹具单独编译本类时被拖累）。 */
    private static boolean agentReady() {
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, BootLedger.class.getClassLoader());
            Field f = c.getDeclaredField("READY_CONFIRMED");
            f.setAccessible(true);
            return f.getBoolean(null);
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 原有：启动日志/最近启动时间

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
                // 【修1044】mod jar 允许带构建标签（terminalbane-1.0.0-fixed.jar）
                modMd5 = Integrity.md5File(AntiPurge.findModJar());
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

    /** 自证行片段（保持原格式不变，避免破坏既有台账断言）。 */
    public static String line() {
        return "重启哨兵=快启" + FAST.get() + "/风暴" + STORM.get() + "/启" + BOOTS.get();
    }
}
