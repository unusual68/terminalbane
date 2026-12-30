package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修334-W2 · tick 停摆哨兵】（红队推演 W2）
 *
 * <p>推演结论：我方清场 / 计时 / 保活全部由**服务端 tick** 驱动 ⇒ 只要「让主循环不 tick」
 * （阻塞渲染线程、线程洪水、死循环、某个第三方回调里死等），剑就等于**睡着了**，而且现场什么都不报。
 *
 * <p>刀法（诊断优先、不点名）：
 * <ol>
 *   <li>{@link #beat()}：服务端每 tick 打一次点（由 {@code EntityPurge.onServerTick} 调用）；</li>
 *   <li>独立守护线程每 2 秒比对时间戳，若**连续 &gt;5 秒无 tick** ⇒ 判定停摆，累计 {@link #stalls()}
 *       并写一行告警；</li>
 *   <li>同时抓取**全线程栈**，把栈帧里带第三方包名的「类#方法」列出来（自动排除 JDK / 原版 / Forge /
 *       我方 / ASM / Mojang / LWJGL）⇒ **直接指出是谁在卡**（通用形状判据，不写任何 mod 名单）。</li>
 * </ol>
 *
 * <p>纪律：只诊断、不动手（不强行打断线程，避免把「慢」变成「崩」）；抓栈节流 10 秒。
 */
public final class TickSentry {

    private static final long STALL_MS = 5000L;
    private static final long POLL_MS = 2000L;
    private static final long STACK_MIN_GAP_MS = 10000L;

    /** 【修967】停摆现场落盘：只进日志会被截到 5 帧，事后无法定位完整调用链。 */
    private static final String PATH = "/storage/emulated/0/FCL/terminalbane-stall-runtime.txt";
    private static final int MAX_DUMPS = 10;
    private static final long MAX_BYTES = 1024L * 1024L;
    private static final java.util.concurrent.atomic.AtomicLong DUMPS =
            new java.util.concurrent.atomic.AtomicLong();

    private static final AtomicLong BEATS = new AtomicLong();
    private static final AtomicLong STALLS = new AtomicLong();
    private static volatile long lastBeat = 0L;
    /** 【修1101】上次轮询看到的服务端 tickCount（-1=还未取到）。 */
    private static volatile int lastTickCount = -1;
    private static volatile long lastStackAt = 0L;
    private static volatile String lastCulprit = "";
    private static volatile boolean started = false;

    private TickSentry() {
    }

    /** 服务端每 tick 打点。 */
    public static void beat() {
        try {
            lastBeat = TrustedClock.monoMillis();
            BEATS.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

    /** 启动守护线程（由 mod 初始化调用一次）。 */
    public static void start() {
        try {
            if (started) {
                return;
            }
            started = true;
            SentinelGuard.register("tick-sentry", new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(POLL_MS);
                            long b = lastBeat;
                            if (b == 0L) {
                                continue; // 还没进过世界
                            }
                            if (ClientPause.paused() || ClientPause.loading()) {
                                // 单机开菜单/暂停 / 世界加载期：服务端 tick 本来就会停，不能算停摆
                                // 【CR85r】加载期（"准备生成区域中…"）实测能连停 24 秒 ⇒ 必须一起豁免
                                lastBeat = TrustedClock.monoMillis();
                                continue;
                            }
                            // 【修1100】关服/退世界期服务端本来就不 tick：
                            //   12-03 局 19:04:15 玩家退出、服务端正在存盘，19:04:21 哨兵仍报
                            //   "已 5 秒没有 tick"，还抓了一份 Render thread 的栈（完全误导）。
                            //   服务端停止中 ⇒ 静默续期，不报停摆、不转储。
                            net.minecraft.server.MinecraftServer srv = null;
                            int tc = -1;
                            try {
                                srv = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
                                if (srv != null) {
                                    tc = srv.getTickCount();
                                }
                                if (srv == null || !srv.isRunning()) {
                                    lastBeat = TrustedClock.monoMillis();
                                    continue;
                                }
                            } catch (Throwable ignored) {
                                /* 允许：取不到服务端就按原逻辑 */
                            }
                            // 【修1101】双源交叉：lastBeat 只证明"我方打点链路走到了"。
                            //   12-03 22:21 局：服务端一直在跑（同一分钟还有命令/tick 预算），
                            //   哨兵却报「已 312 秒没有 tick」，抓的栈还是 Render thread 主线程 ⇒ 纯误报。
                            //   现在只要 tickCount 有推进，就续期，不再拿"我方没打点"当"服务端死了"。
                            if (tc >= 0) {
                                if (lastTickCount >= 0 && tc != lastTickCount) {
                                    lastBeat = TrustedClock.monoMillis();
                                }
                                lastTickCount = tc;
                            }
                            long gap = TrustedClock.monoMillis() - b;
                            if (gap > STALL_MS) {
                                STALLS.incrementAndGet();
                                report(gap, tc);
                            }
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable t2) {
                            SilentWatch.note("TickSentry.loop", t2);
                        }
                    }
                }
            });
            log("【修334-W2 tick 停摆哨兵】已启动（经「哨兵之哨兵」注册 ⇒ 被杀会自动重建；判据：连续 >"
                    + (STALL_MS / 1000) + " 秒无服务端 tick）");
        } catch (Throwable t) {
            SilentWatch.note("TickSentry.start", t);
        }
    }

    /** 停摆累计次数（可视面用）。 */
    public static long stalls() {
        return STALLS.get();
    }

    /** 累计 tick 打点数（可视面用）。 */
    public static long beats() {
        return BEATS.get();
    }

    /** 最近一次卡点（可视面用）。 */
    public static String lastCulprit() {
        return lastCulprit;
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long s = STALLS.get();
            if (s == 0L) {
                return "tick 停摆=0";
            }
            return "tick 停摆=" + s + "（最近卡点：" + (lastCulprit == null || lastCulprit.length() == 0 ? "—" : lastCulprit) + "）";
        } catch (Throwable t) {
            return "tick 停摆=?";
        }
    }

    private static void report(long gap, int tickCount) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastStackAt < STACK_MIN_GAP_MS) {
                return; // 抓栈节流
            }
            lastStackAt = now;
            Map<Thread, StackTraceElement[]> all = null;
            try {
                all = ThreadStackSampler.capture(96, 24);
            } catch (Throwable ignored) {
                /* 允许：抓不到就只报次数 */
            }
            String culprit = topThirdPartyFrames(all);
            lastCulprit = culprit;
            // 【修1124】★服务端线程原始栈（含我方）★
            //   修334 的 culprit 刻意排除了 com.terminalbane，12-07 19:04 那局 31837ms 停摆
            //   就只剩"（未找到第三方栈帧）"一句话，无法判断是不是我们自己的段卡住。
            //   这里额外打一行 Server thread 的前 8 帧（不过滤），下一局可直接定位到方法。
            String srvFrames = serverThreadHead(all, 8);
            if (srvFrames.length() > 0) {
                log("【修1124 停摆·服务端栈】" + srvFrames);
            }
            // 【修967】现场落盘（Server/Render 完整栈）
            dumpStallStacks(all, gap);
            // 【修999】停摆现场顺手登记第三方渲染器：不打断线程，只让渲染层别再调它（5 分钟 TTL）
            try {
                int m999 = com.terminalbane.core.RenderHazard.markFromThreads();
                if (m999 > 0) {
                    log("[修999 渲染危险类] 停摆现场登记 " + m999 + " 个（"
                            + com.terminalbane.core.RenderHazard.line() + "）");
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            log("【修334-W2 tick 停摆哨兵】服务端已 " + (gap / 1000) + " 秒没有 tick（疑被阻塞 / 死循环 / 死等）"
                    + (tickCount >= 0 ? "｜tickCount=" + tickCount : "")
                    + "｜可疑线程栈：" + (culprit.length() == 0 ? "（未找到第三方栈帧）" : culprit));
            // 【修1112】递归环：完整栈里同一帧反复出现 ⇒ 是"环"不是"慢"，直接点名。
            String loop = detectRecursion(all);
            if (loop != null) {
                log("【修1112 递归环】" + loop);
            }
        } catch (Throwable t) {
            SilentWatch.note("TickSentry.report", t);
        }
    }

    /** 从全线程栈里挑出「带第三方包名」的类#方法（自动排除 JDK / 原版 / Forge / 我方 / ASM / Mojang / LWJGL）。 */
    /**
     * 【修1124】取 {@code Server thread} 的前 N 帧，原样拼成一行（**不排除我方**）。
     * <p>用途：停摆日志里同时给出"可疑第三方"和"服务端线程实际在哪"，避免只看前者就误判。
     */
    private static String serverThreadHead(Map<Thread, StackTraceElement[]> all, int n) {
        try {
            if (all == null || n <= 0) {
                return "";
            }
            StackTraceElement[] st = null;
            for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                if (e.getKey() != null && "Server thread".equals(e.getKey().getName())) {
                    st = e.getValue();
                    break;
                }
            }
            if (st == null || st.length == 0) {
                return "";
            }
            StringBuilder sb = new StringBuilder(160);
            int lim = Math.min(st.length, n);
            for (int i = 0; i < lim; i++) {
                if (i > 0) {
                    sb.append(" <- ");
                }
                String cn = st[i].getClassName();
                int dot = cn.lastIndexOf('.');
                sb.append(dot > 0 ? cn.substring(dot + 1) : cn).append('#').append(st[i].getMethodName());
                // 行号只对"我方/第三方"有意义，原版多为 -1
                if (st[i].getLineNumber() > 0) {
                    sb.append(':').append(st[i].getLineNumber());
                }
            }
            if (st.length > lim) {
                sb.append(" …共").append(st.length).append("帧");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 【修967】把停摆那一刻的 Server / Render 线程完整栈写盘。
     *
     * <p>为什么必须落盘：日志里 {@link #report} 只留 TOP5 第三方帧（还被行宽截断），
     * 本局（11-27 14:09）抓到的是 {@code Server thread：Long2ObjectOpenHashMap$MapEntrySet#iterator} ——
     * 看得出"在遍历大表"，但**看不出是谁在遍历**（我方的深度清理？第三方刷怪？）。完整栈才答得了这个问题。
     *
     * <p>代价：复用同一份 {@code getAllStackTraces()} 结果，不额外抓栈；写盘在哨兵线程上，节流 10s、最多 10 份。
     */
    private static void dumpStallStacks(Map<Thread, StackTraceElement[]> all, long gap) {
        try {
            if (all == null) {
                return;
            }
            long n = DUMPS.incrementAndGet();
            if (n > MAX_DUMPS) {
                return;
            }
            java.io.File f = new java.io.File(PATH);
            if (f.isFile() && f.length() > MAX_BYTES) {
                // 【修1112】滚动而不是永久跳过：12-06 23:48 局 tick 停了 60 秒、落盘 0 份 ——
                //   旧实现「文件超 1MB 就直接 return」，后续每一局都再也不落盘，等于诊断瞎了。
                //   现在把旧文件改名 .1（只留一份），重开新文件，并在日志里留一行证据。
                java.io.File old = new java.io.File(PATH + ".1");
                try {
                    if (old.isFile()) {
                        old.delete();
                    }
                    f.renameTo(old);
                } catch (Throwable ignored) {
                }
                log("[修1112 停摆落盘] 旧文件超 " + (MAX_BYTES / 1024L) + "KB ⇒ 已滚动到 "
                        + (old.isFile() ? old.getName() : "（改名失败，已重开）"));
            }
            StringBuilder sb = new StringBuilder();
            sb.append("\n==== 【修967】tick 停摆 #").append(n)
                    .append(" @ ").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                            java.util.Locale.ROOT).format(new java.util.Date()))
                    .append("（已停 ").append(gap).append("ms）====\n");
            for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                Thread th = e.getKey();
                if (th == null) {
                    continue;
                }
                String nm = th.getName();
                if (!("Server thread".equals(nm) || "Render thread".equals(nm)
                        || "Client thread".equals(nm))) {
                    continue;
                }
                sb.append("\n---- [").append(nm).append("] state=").append(th.getState()).append('\n');
                StackTraceElement[] st = e.getValue();
                int lim = Math.min(st == null ? 0 : st.length, 60);
                for (int i = 0; i < lim; i++) {
                    sb.append("    at ").append(st[i]).append('\n');
                }
                if (st != null && st.length > lim) {
                    sb.append("    …共 ").append(st.length).append(" 帧\n");
                }
            }
            java.io.FileOutputStream out = new java.io.FileOutputStream(f, true);
            try {
                out.write(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } finally {
                out.close();
            }
            log("[修967 停摆落盘] 第 " + n + " 份 ⇒ " + PATH);
        } catch (Throwable t) {
            // 【修1112】落盘失败不能只吞：12-06 局 0 份落盘、日志里一个字都没有，无法判断是"没触发"还是"写不进"。
            SilentWatch.note("TickSentry.dumpStallStacks", t);
            try {
                log("[修1112 停摆落盘·失败] " + PATH + " ⇒ " + t);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 【修1112】**递归环识别**：停摆那一刻，看 Server thread 的完整栈里有没有"同一类反复出现"。
     *
     * <p>12-06 23:48 局实锤：日志只留 TOP5 第三方帧（还被截断），看不出
     * {@code CallBackHelper.isAlive → getHealth → accept → acceptSide → 外部实体.baseTick → 又回到 isAlive}
     * 这条跨 mod 递归；完整栈里同一个类出现十几次。现在直接把它算出来并落一行。
     */
    private static String detectRecursion(Map<Thread, StackTraceElement[]> all) {
        try {
            if (all == null) {
                return null;
            }
            StackTraceElement[] st = null;
            for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                if (e.getKey() != null && "Server thread".equals(e.getKey().getName())) {
                    st = e.getValue();
                    break;
                }
            }
            if (st == null || st.length < 8) {
                return null;
            }
            java.util.Map<String, Integer> count = new java.util.LinkedHashMap<String, Integer>();
            java.util.Map<String, String> frame = new java.util.LinkedHashMap<String, String>();
            for (StackTraceElement f : st) {
                if (f == null) {
                    continue;
                }
                String cn = f.getClassName();
                if (isBoring(cn)) {
                    continue;
                }
                String simple = cn;
                int dot = cn.lastIndexOf('.');
                if (dot > 0 && dot + 1 < cn.length()) {
                    simple = cn.substring(dot + 1);
                }
                String key = simple + "#" + f.getMethodName();
                Integer old = count.get(key);
                count.put(key, Integer.valueOf(old == null ? 1 : old.intValue() + 1));
                frame.put(key, simple);
            }
            StringBuilder sb = new StringBuilder();
            int repeats = 0;
            for (Map.Entry<String, Integer> e : count.entrySet()) {
                if (e.getValue().intValue() >= 2) {
                    if (sb.length() > 0) {
                        sb.append(" ｜ ");
                    }
                    sb.append(e.getKey()).append('×').append(e.getValue());
                    repeats++;
                    if (repeats >= 6) {
                        break;
                    }
                }
            }
            if (repeats == 0) {
                return null;
            }
            return "Server thread 栈共 " + st.length + " 帧，重复帧：" + sb
                    + "（同一帧 ≥2 次 ⇒ 递归/环，不是单纯慢）";
        } catch (Throwable t) {
            SilentWatch.note("TickSentry.detectRecursion", t);
            return null;
        }
    }

    private static String topThirdPartyFrames(Map<Thread, StackTraceElement[]> all) {
        StringBuilder sb = new StringBuilder();
        try {
            if (all == null) {
                all = ThreadStackSampler.capture(96, 24);
            }
            int n = 0;
            for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                Thread th = e.getKey();
                StackTraceElement[] st = e.getValue();
                if (th == null || st == null) {
                    continue;
                }
                // 【CR85r】只留 RUNNABLE / BLOCKED 的真候选；启动器/Netty 等基础设施线程永远不点名
                if (infraThread(th)) {
                    continue;
                }
                for (int i = 0; i < st.length; i++) {
                    StackTraceElement f = st[i];
                    if (f == null) {
                        continue;
                    }
                    String cn = f.getClassName();
                    if (isBoring(cn)) {
                        continue;
                    }
                    if (sb.length() > 0) {
                        sb.append(" ｜ ");
                    }
                    String simple = cn;
                    int dot = cn.lastIndexOf('.');
                    if (dot > 0 && dot + 1 < cn.length()) {
                        simple = cn.substring(dot + 1);
                    }
                    sb.append(th.getName()).append('：').append(simple).append('#').append(f.getMethodName());
                    n++;
                    if (sb.length() > 240 || n >= 5) {
                        return sb.toString();
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("TickSentry.stack", t);
        }
        return sb.toString();
    }

    /** 【CR85r】基础设施/启动器线程：永远不作为"停摆嫌疑"。 */
    private static boolean infraThread(Thread th) {
        try {
            if (th == Thread.currentThread()) {
                return true;
            }
            Thread.State s = th.getState();
            if (s == Thread.State.WAITING || s == Thread.State.TIMED_WAITING) {
                return true;
            }
            String n = String.valueOf(th.getName());
            return n.contains("NanoHttpd") || n.contains("PluginGuardian") || n.contains("Cacio")
                    || n.contains("mio") || n.startsWith("Netty") || n.contains("Signal")
                    || n.contains("Finalizer") || n.contains("Reference Handler") || n.contains("Common-Cleaner")
                    || n.contains("DestroyJavaVM") || n.contains("JNA") || n.contains("GLFW")
                    || n.startsWith("terminalbane");
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean isBoring(String cn) {
        try {
            if (cn == null || cn.length() == 0) {
                return true;
            }
            return cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("sun.")
                    || cn.startsWith("jdk.") || cn.startsWith("net.minecraft.") || cn.startsWith("net.minecraftforge.")
                    || cn.startsWith("com.terminalbane.") || cn.startsWith("org.apache.")
                    || cn.startsWith("org.lwjgl.") || cn.startsWith("com.mojang.") || cn.startsWith("org.objectweb.");
        } catch (Throwable t) {
            return true;
        }
    }

    private static void log(String msg) {
        try {
            org.apache.logging.log4j.LogManager.getLogger("TerminalBane").warn(msg);
        } catch (Throwable t) {
            SilentWatch.note("TickSentry.log", t);
        }
    }
}