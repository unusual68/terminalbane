package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修385 · 红队第十二轮 W42＋W40】第三方线程记账 +「多证据」判据。
 *
 * <p><b>为什么必须做（实机铁证）</b>：本局日志里我方 W7 冻结哨兵报「客户端已 10 秒没有 tick」，
 * 可疑栈是 {@code wzz_3: CoreThread#run}、{@code wzz_1: WindowThread#run}（永爱）＋ {@code SSThread}
 * （super-steve）——即**第三方线程真的能把客户端 tick 卡住**，而我方只在“冻结”时被动报。
 *
 * <p><b>★W40「多证据」纪律</b>：第三方 transformer 会改写方法体、动 {@code localVariables/tryCatchBlocks}
 * ⇒ 单看调用栈认凶手不再可靠。因此本类判定一个线程为“第三方线程”要求**≥2 条独立证据**：
 * <ol>
 *   <li>E1 代码来源：栈帧类的 {@code ProtectionDomain} 路径里含 {@code /mods/}（来自 mod jar）；</li>
 *   <li>E2 包名证据：栈帧类名不是原版/框架/JDK/我方（=第三方包）；</li>
 *   <li>E3 名字证据：线程名不含我方/原版常见前缀。</li>
 * </ol>
 * 只有 {@code E1 &&（E2||E3）} 才计数——**禁止单栈独立成立**。本类只记账+告警（P3），不打断。
 *
 * <p><b>【车45DB · 修575】F3 三处改造</b>：
 * <ol>
 *   <li><b>挪出 tick 线程</b>：{@link #sample()} 只在 tick 线程做 90s 节流 + 提交，真正的扫描丢给
 *       专属守护线程 {@code terminalbane-tpthreadwatch} 执行（原先全量抓栈跑在 tick 线程上）；</li>
 *   <li><b>逐线程抓栈</b>：扫描用线程组枚举 + 逐线程 {@code getStackTrace()}，不再
 *       {@code Thread.getAllStackTraces()}（一次全量＝全局安全点；与修484 同款治法）；</li>
 *   <li><b>来源判定去 Class.forName 高频</b>：先做廉价检查（包名/线程名），只有可能命中的帧才查来源，
 *       且结果按类名缓存（上限 512 条）——原实现对每个帧都 {@code Class.forName}（帧内类加载）。</li>
 * </ol>
 */
public final class ThirdPartyThreadWatch {

    private static final AtomicLong SAMPLES = new AtomicLong();
    private static volatile String lastNote = "";
    private static volatile long lastTickMs;
    private static volatile int lastCount;

    /** 【修575】真活专属线程（单线程串行；由 tick 线程只做节流+提交）。 */
    private static final java.util.concurrent.ExecutorService WORK =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "terminalbane-tpthreadwatch");
                    t.setDaemon(true);
                    return t;
                }
            });

    /** 【修575】类名 → 是否来自 /mods/ 的缓存（防每次采样逐帧 forName）。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> FROM_MODS_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();
    private static final int CACHE_MAX = 512;

    private static final String[] VANILLA_PREFIX = {
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "net.minecraft.", "net.minecraftforge.",
            "cpw.mods.", "com.mojang.", "org.lwjgl.", "org.slf4j.", "org.apache.", "com.google.",
            "it.unimi.", "io.netty.", "org.jetbrains.", "com.terminalbane.",
    };
    private static final String[] KNOWN_THREAD_HINT = {
            "main", "Server thread", "Render thread", "Netty", "Worker", "C2 Compiler", "Reference",
            "Common-Cleaner", "Forge", "terminalbane", "bus-probe", "DestroyJavaVM", "Signal Dispatcher",
            "Finalizer", "Attach Listener", "JNA", "Timer", "Sound", "IO-Worker", "pool-", "Thread-",
    };

    private ThirdPartyThreadWatch() {
    }

    private static boolean vanilla(String cn) {
        for (String p : VANILLA_PREFIX) {
            if (cn.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    private static boolean knownName(String name) {
        for (String h : KNOWN_THREAD_HINT) {
            if (name.contains(h)) {
                return true;
            }
        }
        return false;
    }

    /** 【修575】线程组枚举（不触发全量抓栈）。 */
    private static java.util.List<Thread> threads() {
        java.util.List<Thread> out = new java.util.ArrayList<Thread>();
        try {
            ThreadGroup g = Thread.currentThread().getThreadGroup();
            while (g != null && g.getParent() != null) {
                g = g.getParent();
            }
            if (g == null) {
                return out;
            }
            int n = Math.max(16, g.activeCount() + 16);
            Thread[] arr = new Thread[n];
            int c = g.enumerate(arr, true);
            for (int i = 0; i < c; i++) {
                if (arr[i] != null) {
                    out.add(arr[i]);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 【修575】E1 代码来源判定：只对「非原版/框架/JDK/我方」的帧查，且按类名缓存。 */
    private static boolean fromMods(StackTraceElement[] st) {
        try {
            for (StackTraceElement e : st) {
                if (e == null) {
                    continue;
                }
                String cn = e.getClassName();
                if (cn == null || vanilla(cn)) {
                    continue; // 原版/框架/JDK/我方帧不看来源（也避免无谓 forName）
                }
                Boolean cached = FROM_MODS_CACHE.get(cn);
                if (cached != null) {
                    if (cached.booleanValue()) {
                        return true;
                    }
                    continue;
                }
                boolean hit = false;
                try {
                    Class<?> c = Class.forName(cn, false, ThirdPartyThreadWatch.class.getClassLoader());
                    java.security.CodeSource cs = c.getProtectionDomain() == null
                            ? null : c.getProtectionDomain().getCodeSource();
                    String loc = cs == null || cs.getLocation() == null ? "" : cs.getLocation().toString();
                    String low = loc.toLowerCase(java.util.Locale.ROOT);
                    hit = low.contains("/mods/") || low.contains("mods/");
                } catch (Throwable ignored) {
                }
                if (FROM_MODS_CACHE.size() > CACHE_MAX) {
                    FROM_MODS_CACHE.clear();
                }
                FROM_MODS_CACHE.put(cn, Boolean.valueOf(hit));
                if (hit) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String owner(StackTraceElement[] st) {
        try {
            for (StackTraceElement e : st) {
                if (e == null) {
                    continue;
                }
                String cn = e.getClassName();
                if (!vanilla(cn) && cn.indexOf('.') > 0) {
                    return cn + "#" + e.getMethodName();
                }
            }
        } catch (Throwable ignored) {
        }
        return "?";
    }

    /**
     * 每 90 秒一轮（由 GuardPulse.audit 驱动）。
     * 【车45DB · 修575】tick 线程只做节流 + 提交；扫描在专属线程跑（详见类注释）。
     */
    public static void sample() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastTickMs < 90_000L) {
                return;
            }
            lastTickMs = now;
            WORK.execute(new Runnable() {
                @Override
                public void run() {
                    scanNow();
                }
            });
        } catch (Throwable t) {
            SilentWatch.note("ThirdPartyThreadWatch.sample", t);
        }
    }

    /** 【修575】真扫描（专属线程内）。 */
    private static void scanNow() {
        try {
            SAMPLES.incrementAndGet();
            int count = 0;
            StringBuilder sb = new StringBuilder();
            for (Thread th : threads()) {
                try {
                    if (th == null || !th.isAlive()) {
                        continue;
                    }
                    StackTraceElement[] st = th.getStackTrace();
                    if (st == null || st.length == 0) {
                        continue;
                    }
                    // 先做廉价判据（包名 / 线程名）；全原版帧且名字已知 ⇒ 连来源都不查
                    boolean e2 = false;
                    for (StackTraceElement e : st) {
                        if (e != null && !vanilla(e.getClassName())) {
                            e2 = true;
                            break;
                        }
                    }
                    boolean e3 = !knownName(String.valueOf(th.getName()));
                    if (!(e2 || e3)) {
                        continue;
                    }
                    boolean e1 = fromMods(st);
                    if (!(e1 && (e2 || e3))) {
                        continue; // ★多证据纪律：禁止单栈独立成立
                    }
                    count++;
                    if (count <= 4) {
                        if (sb.length() > 0) {
                            sb.append(" ｜ ");
                        }
                        sb.append(th.getName()).append("←").append(owner(st));
                    }
                } catch (Throwable ignored) {
                }
            }
            lastCount = count;
            if (count > 0) {
                lastNote = count + " 个（" + sb + "）";
                GuardEvents.reportThrottled("tpthread385",
                        "[修385-W42 第三方线程] 在场所判定（多证据：mods/来源 ＋ 第三方包名/线程名）= "
                                + lastNote + " ⇒ 若出现客户端停 tick，优先怀疑这些线程（只记账，不打断）");
            }
        } catch (Throwable t) {
            SilentWatch.note("ThirdPartyThreadWatch.scanNow", t);
        }
    }

    /** 一行摘要（自检行用）。 */
    public static String summary() {
        try {
            if (SAMPLES.get() == 0L) {
                return "第三方线程=待采样";
            }
            if (lastCount == 0) {
                return "第三方线程=0";
            }
            return "第三方线程=" + lastNote + "（多证据）";
        } catch (Throwable t) {
            return "第三方线程=?";
        }
    }
}