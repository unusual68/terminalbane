package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修385 · 红队第十二轮 W42＋W40】第三方线程记账 +「多证据」判据。
 *
 * <p><b>为什么必须做（实机铁证）</b>：本局日志里我方 W7 冻结哨兵报「客户端已 10 秒没有 tick」，
 * 可疑栈是第三方模组自建线程
 * （外部模组）——即**第三方线程真的能把客户端 tick 卡住**，而我方只在“冻结”时被动报。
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

    /**
     * 【修1085】JVM / 游戏关键线程：**永不打断**（打断它们不是干预对手，是把整个进程拖死）。
     * <p>12-03 局实锤：Server thread / Render thread / 优化模组 的区块构建线程都被误打断，
     * 服务端 `Can't keep up! Running 15136ms or 302 ticks behind`，客户端帧 302-904ms。
     */
    private static boolean criticalThread(String name) {
        if (name == null || name.isEmpty()) {
            return true;
        }
        String n = name;
        String lower = n.toLowerCase(java.util.Locale.ROOT);
        // 精确/前缀族
        if (n.equals("main") || n.equals("Server thread") || n.equals("Render thread")
                || n.equals("DestroyJavaVM") || n.equals("Signal Dispatcher")
                || n.equals("Common-Cleaner") || n.equals("Reference Handler")
                || n.equals("Finalizer") || n.equals("Notification Thread")
                || n.equals("ServerService Thread") || n.equals("Service Thread")
                || n.equals("Attach Listener") || n.equals("VM Thread")
                || n.equals("VM Periodic Task Thread") || n.equals("Sweeper thread")) {
            return true;
        }
        if (n.startsWith("Netty ") || n.startsWith("Chunk Render") || n.startsWith("Render Task")
                || n.startsWith("Worker-") || n.startsWith("IO-Worker")
                || n.startsWith("Datafixer") || n.startsWith("Sound Engine")
                || n.startsWith("Download-") || n.startsWith("Proxy ") ) {
            return true;
        }
        // 线程池 / 定时器 / GC / JIT：可能是框架，也可能是原版调度
        if (lower.startsWith("pool-") || lower.startsWith("timer")
                || lower.contains("gc") || lower.startsWith("c1 compiler")
                || lower.startsWith("c2 compiler") || lower.startsWith("g1 ")
                || lower.startsWith("forkjoinpool") || lower.startsWith("common-")
                || lower.startsWith("scheduled") || lower.startsWith("async")) {
            return true;
        }
        return false;
    }

    /**
     * 【修1085】攻击语义线程名：只有"名字本身就是攻击/裁剪/清除"的自建线程才值得打断。
     * <p>判据刻意收窄——外部模块自建的裁剪/攻击线程这类才是真目标；
     * Render/Server/Chunk 这些"顺路调了第三方代码"的线程一律不在内。
     */
    private static boolean attackerName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        String n = name.toLowerCase(java.util.Locale.ROOT);
        return n.contains("attack") || n.contains("kill")
                || n.contains("cheat") || n.contains("hack") || n.contains("steal")
                || n.contains("erase") || n.contains("purge");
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
                    // 【修1084】升级：只记账 → **单次打断**（每线程身份一次）。
                    //   12-02 二局实锤：对手客户端常驻线程（如 外部裁剪线程 裁剪器）在后台空转，
                    //   是「拿上对手剑动不了/卡顿」的嫌疑源。interrupt 是最温和的干预：
                    //   只唤醒 sleep/wait 中的循环（外部工具 的静态 lambda 轮询必中招），
                    //   不 stop 不强杀；若它吞掉中断继续转，本类记账照旧、不再重复打断。
                    String tid = String.valueOf(th.getName()) + "#" + th.getId();
                    // 【修1085】★撤回无差别打断★：12-03 局实锤灾难——`Server thread` / `Render thread`
                    //   / 优化模组 的 `Chunk Render Task Executor` 因为栈里"顺路"调用了第三方 mod 代码
                    //   （事件/mixin 帧）而被判"第三方线程"并 interrupt ⇒ 服务端一次被打断后
                    //   `Can't keep up! Running 15136ms or 302 ticks behind`（19 次，最长 15 秒），
                    //   客户端帧 302-904ms。打断 JVM 关键线程不是"温和干预"，是把整个进程往死里拖。
                    //   现在：① 关键线程（主线程/服务端/渲染/Netty/区块构建/GC/编译/池）**永不打断**；
                    //   ② 只有"线程名本身就是攻击语义"（attack/kill/cheat/hack…）才打断；
                    //   ③ 其余一律只记账（回到修1082 的原语义）。
                    boolean mayBreak = BaneConfig.threadInterrupt
                            && !criticalThread(th.getName()) && attackerName(th.getName());
                    if (mayBreak && INTERRUPTED.add(tid)) {
                        try {
                            th.interrupt();
                            long ic = INTERRUPT_COUNT.incrementAndGet();
                            GuardEvents.reportThrottled("tpthread385:int",
                                    "[修385-W42 第三方线程·打断] " + th.getName()
                                            + " ← " + owner(st) + " ⇒ 已 interrupt（单次，累计 " + ic + "）");
                        } catch (Throwable ignored) {
                        }
                    } else if (!BaneConfig.threadInterrupt && INTERRUPTED.add(tid)) {
                        // 【修1086 观察化】默认只记一次"本可以打断但没有"——保留证据，不付卡顿代价。
                        GuardEvents.reportThrottled("tpthreadObs:" + tid,
                                "[修1086 线程观察] " + th.getName() + " ← " + owner(st)
                                        + " ⇒ 具攻击语义，但 threadInterrupt=false（只观察，不打断）");
                    }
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

    /** 【修1084】已打断过的线程身份（防重复打断刷屏）。 */
    private static final java.util.Set<String> INTERRUPTED =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    /** 【修1084】累计打断次数。 */
    private static final AtomicLong INTERRUPT_COUNT = new AtomicLong();

    /** 一行摘要（自检行用）。 */
    public static String summary() {
        try {
            if (SAMPLES.get() == 0L) {
                return "第三方线程=待采样";
            }
            if (lastCount == 0) {
                return "第三方线程=0（打断" + INTERRUPT_COUNT.get() + "）";
            }
            return "第三方线程=" + lastNote + "（多证据·打断" + INTERRUPT_COUNT.get() + "）";
        } catch (Throwable t) {
            return "第三方线程=?";
        }
    }
}