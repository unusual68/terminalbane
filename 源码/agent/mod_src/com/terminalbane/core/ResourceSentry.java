package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修336-W4 · 资源哨兵】（红队推演 W4 的 Java 侧）
 *
 * <p>推演结论：资源战（堆内存 / 线程洪水 / 元空间）是**同船沉没型**手段 —— 一旦打起来，
 * 我方防线和对手一起沉，且现场没有任何一行日志说明「是资源被打爆了」。本类把这条**变成可观测**：
 *
 * <ul>
 *   <li><b>堆</b>：每 5 秒采样 used/max，超过 85% ⇒ 告警（节流 60 秒）并记录峰值；</li>
 *   <li><b>线程</b>：每 5 秒读 JVM 线程总数（经 {@code java.lang.management}），超过 500 ⇒ 告警，
 *       并列出「包名不像 JDK / 原版 / Forge / 我方」的可疑线程名（通用判据，不点名任何 mod）；</li>
 *   <li>计数与峰值经 {@link #summary()} 进自检行 / K 菜单（红队演练要求：窗口必须可观测）。</li>
 * </ul>
 *
 * <p>纪律：**只观测不动手**（不强制 GC、不打断线程 —— 那会把「慢」变成「崩」）。
 */
public final class ResourceSentry {

    private static final long POLL_MS = 5000L;
    private static final long ALERT_MIN_GAP_MS = 60000L;
    private static final double HEAP_ALERT_RATE = 0.85D;
    private static final int THREAD_ALERT_COUNT = 500;

    private static final AtomicLong ALERTS = new AtomicLong();
    private static volatile int peakHeapPct = 0;
    private static volatile int lastHeapPct = 0;
    private static volatile int lastThreads = 0;
    private static volatile long lastHeapAlertAt = 0L;
    private static volatile long lastThreadAlertAt = 0L;
    private static volatile String lastSuspect = "";
    private static volatile boolean started = false;

    private ResourceSentry() {
    }

    /** 启动守护线程（由 mod 初始化调用一次）。 */
    public static void start() {
        try {
            if (started) {
                return;
            }
            started = true;
            SentinelGuard.register("resource-sentry", new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(POLL_MS);
                            sampleHeap();
                            sampleMeta(); // 【修350-W19】元空间 / 已加载类计数
                            sampleThreads();
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable t2) {
                            SilentWatch.note("ResourceSentry.loop", t2);
                        }
                    }
                }
            });
            log("【修336-W4 资源哨兵】已启动（经「哨兵之哨兵」注册 ⇒ 被杀会自动重建；堆 >85% 或线程 >500 时告警）");
        } catch (Throwable t) {
            SilentWatch.note("ResourceSentry.start", t);
        }
    }

    /** 累计告警次数。 */
    public static long alerts() {
        return ALERTS.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            return "内存=" + lastHeapPct + "%（峰 " + peakHeapPct + "%）· 元空间=" + metaMb + "MB（类 "
                    + loadedClasses + "）· 线程=" + lastThreads
                    + " · 资源告警=" + ALERTS.get()
                    + (lastSuspect.length() == 0 ? "" : "（可疑：" + lastSuspect + "）");
        } catch (Throwable t) {
            return "资源=?";
        }
    }

    private static void sampleHeap() {
        try {
            Runtime r = Runtime.getRuntime();
            long max = r.maxMemory();
            if (max <= 0L) {
                return;
            }
            long used = r.totalMemory() - r.freeMemory();
            int pct = (int) Math.round(used * 100.0D / max);
            lastHeapPct = pct;
            if (pct > peakHeapPct) {
                peakHeapPct = pct;
            }
            if (pct >= (int) (HEAP_ALERT_RATE * 100.0D)) {
                long now = TrustedClock.monoMillis();
                if (now - lastHeapAlertAt > ALERT_MIN_GAP_MS) {
                    lastHeapAlertAt = now;
                    ALERTS.incrementAndGet();
                    log("【修336-W4 资源哨兵】堆内存已用 " + pct + "%（上限 " + (max / 1048576L) + "MB）"
                            + " ⇒ 疑资源战（同船沉没型）；建议立刻离开世界 / 关掉可疑 mod 后重进");
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ResourceSentry.heap", t);
        }
    }

    /** 【修350-W19】元空间告警阈值（MB）与最近采样值。 */
    private static final int META_ALERT_MB = 256;
    private static volatile int metaMb = -1;
    private static volatile int loadedClasses = -1;
    private static volatile long lastMetaAlertAt = 0L;

    /** 【修350-W19 元空间哨兵】采样 MetaSpace / Compressed Class Space 与已加载类计数。
     *  <p>红队第六轮 W19：资源战不只打**堆** —— 大量 `defineClass` / 类加载器泄漏会把 **MetaSpace** 打爆，
     *  届时我方 transformer 抛 `OutOfMemoryError`（catch Throwable 也救不回）⇒ 必须**先看得见**。
     *  <p>纪律：只观测、不动手（不强制 GC、不卸载类）。
     */
    private static void sampleMeta() {
        try {
            long metaUsed = -1L;
            long metaMax = -1L;
            try {
                java.util.List<java.lang.management.MemoryPoolMXBean> pools =
                        java.lang.management.ManagementFactory.getMemoryPoolMXBeans();
                for (int i = 0; i < pools.size(); i++) {
                    java.lang.management.MemoryPoolMXBean pm = pools.get(i);
                    if (pm == null || pm.getName() == null) {
                        continue;
                    }
                    String pn = pm.getName();
                    if (pn.indexOf("Metaspace") >= 0 || pn.indexOf("Compressed Class Space") >= 0) {
                        java.lang.management.MemoryUsage mu = pm.getUsage();
                        if (mu != null) {
                            metaUsed = Math.max(metaUsed, mu.getUsed());
                            metaMax = Math.max(metaMax, mu.getMax());
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            int loaded = -1;
            try {
                loaded = java.lang.management.ManagementFactory.getClassLoadingMXBean().getLoadedClassCount();
            } catch (Throwable ignored) {
            }
            metaMb = metaUsed < 0L ? -1 : (int) (metaUsed / 1048576L);
            loadedClasses = loaded;
            if (metaMb >= META_ALERT_MB) {
                long now = TrustedClock.monoMillis();
                if (now - lastMetaAlertAt > ALERT_MIN_GAP_MS) {
                    lastMetaAlertAt = now;
                    ALERTS.incrementAndGet();
                    log("【修350-W19 元空间哨兵】元空间已用 " + metaMb + "MB（阈值 " + META_ALERT_MB + "MB）"
                            + (metaMax > 0L ? " / 上限 " + (metaMax / 1048576L) + "MB" : "（无上限）")
                            + " · 已加载类=" + loaded + " ⇒ 疑类加载器泄漏 / 元空间攻击");
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ResourceSentry.meta", t);
        }
    }

    private static void sampleThreads() {
        try {
            int n = -1;
            try {
                n = java.lang.management.ManagementFactory.getThreadMXBean().getThreadCount();
            } catch (Throwable ignored) {
                n = Thread.activeCount();
            }
            lastThreads = n;
            if (n >= THREAD_ALERT_COUNT) {
                long now = TrustedClock.monoMillis();
                if (now - lastThreadAlertAt > ALERT_MIN_GAP_MS) {
                    lastThreadAlertAt = now;
                    ALERTS.incrementAndGet();
                    String sus = suspectThreads();
                    lastSuspect = sus;
                    log("【修336-W4 资源哨兵】JVM 线程数 " + n + "（阈值 " + THREAD_ALERT_COUNT + "）"
                            + " ⇒ 疑线程洪水｜可疑线程：" + (sus.length() == 0 ? "（未找到第三方命名）" : sus));
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ResourceSentry.threads", t);
        }
    }

    /** 列出「线程栈顶不在 JDK / 原版 / Forge / 我方」的线程名（最多 3 个）。 */
    private static String suspectThreads() {
        StringBuilder sb = new StringBuilder();
        try {
            Map<Thread, StackTraceElement[]> all = ThreadStackSampler.capture(96, 24);
            int n = 0;
            for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                Thread th = e.getKey();
                StackTraceElement[] st = e.getValue();
                if (th == null || st == null || st.length == 0) {
                    continue;
                }
                StackTraceElement top = st[0];
                if (top == null) {
                    continue;
                }
                String cn = top.getClassName();
                if (cn == null || cn.length() == 0) {
                    continue;
                }
                if (cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("sun.")
                        || cn.startsWith("jdk.") || cn.startsWith("net.minecraft.")
                        || cn.startsWith("net.minecraftforge.") || cn.startsWith("com.terminalbane.")
                        || cn.startsWith("org.apache.") || cn.startsWith("org.lwjgl.")
                        || cn.startsWith("com.mojang.") || cn.startsWith("org.objectweb.")) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(th.getName());
                n++;
                if (n >= 3) {
                    break;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ResourceSentry.suspect", t);
        }
        return sb.toString();
    }

    private static void log(String msg) {
        try {
            org.apache.logging.log4j.LogManager.getLogger("TerminalBane").warn(msg);
        } catch (Throwable t) {
            SilentWatch.note("ResourceSentry.log", t);
        }
    }
}