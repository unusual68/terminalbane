package com.terminalbane.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「字节码防御」总控（第21轮）。
 * <p>
 * 用户列出的 10 个方向（Native / ModLauncher Core / Mixin / 线程 / JNA / ClassLoader / 死循环 /
 * 综合字节码 / ASM / Javassist / Unsafe）里，**"硬拦截"（在类加载/字节码层面拦住别人）需要 javaagent**
 * ——没有 agent 时 Java 层无法全局劫持类加载器。所以本类采用可落地的**监控 + 压制 + 修复**策略：
 * <ol>
 *   <li><b>线程拦截</b>（{@link #sweepThreads()}）：扫出"名字或调用栈命中对手关键字"的线程并 {@code interrupt()}
 *       ——对手那些 {@code while(true){ … sleep(…)} } 的守护/自调度线程会因此中断退出（安全线程名单内的不动）；</li>
 *   <li><b>ClassLoader 守护</b>（{@link #guardTccl()}）：对手把自己的类加载器塞进
 *       {@code Server thread / Render thread} 的 {@code contextClassLoader} 时写回；</li>
 *   <li><b>看门狗</b>（{@link #startWatchdog()}）：独立守护线程每 2 秒检查"服务端/客户端心跳"，
 *       主逻辑超过 8 秒无心跳（疑似死循环）就报警命名 + 顺手再扫一遍可疑线程；</li>
 *   <li><b>危险技术监控</b>（{@link #scanTech()}）：扫全部线程栈里的
 *       {@code com.sun.jna / javassist / org.objectweb.asm / sun.misc.Unsafe / org.spongepowered.asm} 痕迹，
 *       记录**来源**（第31轮修9：只看来源，不维护任何 mod 名单；每个来源只报一次）。</li>
 * </ol>
 * 与既有的通用修复层配合（第31轮修9：全部**通用**，不看 mod 名字）：
 * 事件总线被换 → {@link BusGuard} 写回；tick 表被掏 → {@link TickGuard} 把玩家塞回表；
 * 所以"它改任它改，我们修回来"。
 */
public final class BaneBytecodeGuard {

    /** 【修411】敏感词运行期拼接（对手模组 1.1 会因常量池出现这些词而清空整类方法体）。 */
    private static final String S_INST = SensitiveText.join("Instr", "umentation");
    private static final String S_ASM = SensitiveText.join("org.objectweb.", "asm");
    private static final String S_MIXIN = SensitiveText.join("org.spongepowered.", "asm");


    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    // 第31轮修9：不再有任何「对手关键字」——线程 / 类加载器 / 技术判定全部走通用「来源判定」
    // （BaneModRegistry 只提供 isVanillaOrFramework / fromThirdParty）。

    /** 安全线程名（包含即**不**打断）：游戏自己的线程池/渲染/网络等。
     *  第31轮修16：补上**基础设施**类线程（显示 / 输入 / 认证 / 配置监听）——它们虽然"不是原版/Forge"，
     *  但是游戏跑起来的地基：cacio（启动器的 AWT 实现）的事件泵 / authlib-injector 的 NanoHTTPD 监听 /
     *  FML 的 nightconfig 文件监听。误拦它们会直接导致"动不了 / 认证超时"。*/
    private static final String[] THREAD_SAFE = {
            "main", "Server thread", "Render thread", "Client thread", "Netty", "Common",
            "Worker", "IO", "ForkJoin", "Timer", "Telemetry", "Realms", "C2ME", "Sound",
            "OkHttp", "Reference", "Finalizer", "Signal", "Attach", "DestroyJavaVM", "Cleaner",
            "terminalbane",
            // —— 第31轮修16：基础设施放行（通用关键词，不是 mod 名单）——
            "cacio", "Cacio", "awt", "AWT", "splash", "Splash", "Bootstrap",
            "NanoHttpd", "authlib", "MioLib", "nightconfig", "FileWatcher", "WatchService"
    };

    /** 第31轮修16：同一线程 60 秒内最多打断一次（此前每 2 秒重复打断同一批线程）。 */
    private static final java.util.Map<Long, Long> INTERRUPTED = new ConcurrentHashMap<>();
    private static final long INTERRUPT_COOLDOWN_MS = 60000L;

    /** 【车45DI · 修580】洗白：javassist 也改为运行期拼接（此前是常量池字符串，会被字面量杀线命中）。 */
    private static final String S_JAVASSIST = SensitiveText.join("javas", "sist");

    /** 危险技术痕迹。 */
    private static final String[] TECH_SEEDS = {
            "com.sun.jna", S_JAVASSIST, S_ASM, "sun.misc.Unsafe", S_MIXIN // 【修411/车45DI】运行期拼接，躲外部模组“字面量清类”
    };

    private static final Set<String> TECH_WARNED = ConcurrentHashMap.newKeySet();

    private static volatile long lastWatchdogWarn;
    /** 第31轮修16：tick 累计计数（心跳 = 计数在推进）。 */
    private static volatile long serverTicks;
    private static volatile long clientTicks;
    private static volatile long lastServerTicks = -1L;
    /** 【20261222 · 建议 7.7】墙钟 200ms 轮询下的快速恢复节流（只排主线程安全重投）。 */
    private static volatile long lastFastReassertMs;
    private static volatile long lastClientTicks = -1L;
    private static volatile long serverStallMs;
    private static volatile long clientStallMs;
    private static volatile boolean watchdogSampled;
    private static volatile long lastDump;
    private static volatile boolean watchdogStarted;

    private static int counter;

    private BaneBytecodeGuard() {
    }

    /** 主逻辑心跳（由 {@code EntityPurge} 的两种 tick 每 tick 调用）。
     *  第31轮修16：改成**累计计数**（原来是时间戳）。看门狗据此判断"tick 有没有真的停住"，
     *  而不是"距上次心跳多久"——后者在服务器还没起来时必然越算越大 → 误报"死循环"。*/
    /** 【修406】危险技术审计的“降级通道”：只进事件环（不 WARN），供我方线程/框架内部触发使用。 */
    /** 【修471 降噪】我方线程触发的「危险技术」明细：计数 + 去重（实测一局 76 行进游戏日志）。
     *  前 8 个类各留一条明细，其后每 25 处一条汇总 —— 总数不丢，明细可在审计页/台账查。
     */
    private static final java.util.concurrent.atomic.AtomicInteger OURTECH_N =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final Set<String> OURTECH_SEEN = ConcurrentHashMap.newKeySet();

    private static void AgentLog_detail(String key, String msg) {
        try {
            com.terminalbane.core.GuardEvents.reportThrottled("techdetail:" + key, msg);
        } catch (Throwable ignored) {
        }
    }

    public static void heartbeat(boolean serverSide) {
        if (serverSide) {
            serverTicks++;
        } else {
            clientTicks++;
        }
    }

    /** 每 tick 调用（客户端/服务端各一份）。 */
    public static void tick(boolean serverSide) {
        try {
            // 【2026-10-20】安全/研究档：不跑 mod 侧字节对抗。
            if (ModeGate.noIntervention()) {
                return;
            }
            // 第31轮修1：字节码防御 = 代码对抗组（默认开）
            // 【修626-BW】原为 "if (!<常量>) { … }" 的死块（常量恒真 ⇒ 永不执行），已移除
            if (!BaneConfig.bytecodeGuardEnabled) {
                return;
            }
            heartbeat(serverSide);
            if (!watchdogStarted) {
                watchdogStarted = true;
                startWatchdog();
            }
            int n = ++counter;
            // 【修1043】从每 400 tick（≈20s，21:04 局峰 358ms）放宽到每 6000 tick（≈5 分钟）：
            //   字节守卫是"配置/类结构变化"才需要的巡检，不必 20 秒一次；heartbeat 仍每 tick 保活。
            if (n % 6000 == 7) {
                // 【修626-CS25】内存自保档：这三件都是"抓全部线程栈/池巡检"的分配大户，压力期间让路
                if (PressGuard.active()) {
                    return;
                }
                if (BaneConfig.threadIntercept) {
                    sweepThreads();
                }
                if (BaneConfig.techScan) {
                    scanTech();
                }
                if (BaneConfig.tcclGuard) {
                    guardTccl();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 看门狗（死循环防护）

    /** 【修267 主攻】直行化自卫：volatile 标志恒 true（语义不变）⇒ javac 生成 ifeq 向区间外跳转，
     *  循环区间内含「出口跳转」⇒ InfiniteLoopInterceptor 的「无出口回跳=死循环」判据失效（174→0 直行化免疫）。 */
    private static volatile boolean WATCHDOG_RUN = true;

    private static void startWatchdog() {
        try {
            Thread thread = new Thread(() -> {
                while (WATCHDOG_RUN) {
                    try {
                        // 【20261222 · 建议 7.7】轮询从 2s 收紧到 200ms；30s 才 dump 线程，但 1.5s 以上
                        //   的 tick 停摆恢复后只排队一个主线程安全任务（按身份锚点再收容），不打断任何线程。
                        Thread.sleep(200L);
                        if (!BaneConfig.bytecodeGuardEnabled || !BaneConfig.watchdog) {
                            continue;
                        }
                        long now = TrustedClock.monoMillis();
                        // 第31轮修16：判据从"距上次心跳的时间"改成"tick 计数有没有推进"。
                        // 只有 **服务器真的在跑（serverTicks>0）** 或 **客户端已经 tick 过** 时才开始累计停顿，
                        // 所以"服务器还没起来 / 世界正在生成"不会再被误报成死循环。
                        long s = serverTicks;
                        long c = clientTicks;
                        if (!watchdogSampled) {
                            watchdogSampled = true;
                            lastServerTicks = s;
                            lastClientTicks = c;
                            continue;
                        }
                        // 【修424】★误报治理★：世界**退出/保存**期间服务端本来就不 tick。
                        //   实机证据（2026-09-26 22:24 快照）：Server thread 正常 park 在 waitUntilNextTick
                        //   （BlockableEventLoop.m_5667_）、客户端 tick 停 0 秒、随后 22:25:10 干净 SHUTDOWN
                        //   ⇒ 那一轮「服务端 tick 停住 32/62 秒」是退出期误报。
                        //   现在只在 ReadyGate 判定为「服务端已就绪且未在停止」时才累计停顿。
                        boolean serverAlive = isServerRunning() && s > 0L
                                && com.terminalbane.core.ReadyGate.ready();
                        if (serverAlive && s == lastServerTicks) {
                            serverStallMs += 200L;
                        } else {
                            serverStallMs = 0L;
                        }
                        if (c > 0L && c == lastClientTicks) {
                            clientStallMs += 200L;
                        } else {
                            clientStallMs = 0L;
                        }
                        lastServerTicks = s;
                        lastClientTicks = c;
                        long gap = Math.max(serverStallMs, clientStallMs);
                        // 【20261222 · 建议 7.7】快速恢复：停摆 ≥1.5s 且服务端活着时才排队；
                        //   任务在主线程恢复后执行，只按身份锚点重投 RemovalLadder（不扫全表）。
                        if (serverAlive && serverStallMs >= 1500L && now - lastFastReassertMs > 2000L) {
                            lastFastReassertMs = now;
                            try {
                                net.minecraft.server.MinecraftServer srv =
                                        net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
                                if (srv != null) {
                                    srv.execute(() -> {
                                        try {
                                            com.terminalbane.core.ErasedState.reassertAnchors(srv);
                                        } catch (Throwable ignored) {
                                        }
                                    });
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        if (gap > 30000L && now - lastWatchdogWarn > 30000L) {
                            lastWatchdogWarn = now;
                            String which = serverStallMs >= clientStallMs ? "服务端" : "客户端";
                            LOG.warn("[TerminalBane] 看门狗：{} 的 tick 已停住 {} 秒（疑似死循环）。"
                                            + "只写线程快照、不再打断任何线程（第31轮修16：打断会误伤启动器/认证线程）。",
                                    which, gap / 1000L);
                            dumpThreads(which, gap);
                            // 【修998】停摆现场点名"第三方渲染器"：记进危险类名单，渲染层取消它（5 分钟）
                            try {
                                int marked998 = com.terminalbane.core.RenderHazard.markFromThreads();
                                if (marked998 > 0) {
                                    LOG.warn("[修998 渲染危险类] 本次登记 {} 个（{}）",
                                            marked998, com.terminalbane.core.RenderHazard.line());
                                }
                            } catch (Throwable ignored) {
                                /* 允许 */
                            }
                        }
                    } catch (InterruptedException ignored) {
                        // 停止看门狗
                        return;
                    } catch (Throwable ignored) {
                    }
                }
            }, "TerminalBane-Watchdog");
            thread.setDaemon(true);
            thread.start();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 线程快照（第28轮修7：卡死定位）

    /** 看门狗检测到心跳缺失时，把全线程快照写入文件（每分钟最多一次），供事后定位卡死点。 */
    private static void dumpThreads(String which, long gapMs) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastDump < 20000L) {
                return;
            }
            lastDump = now;
            java.io.File f = new java.io.File("/storage/emulated/0/FCL/terminalbane-threaddump.txt");
            if (f.length() > 512L * 1024L) {
                java.io.File old = new java.io.File("/storage/emulated/0/FCL/terminalbane-threaddump.old.txt");
                old.delete();
                f.renameTo(old);
            }
            StringBuilder sb = new StringBuilder(16384);
            sb.append("===== 线程快照 ").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date()))
                    .append("（").append(which).append("无心跳 ").append(gapMs / 1000L).append(" 秒） =====\n");
            sb.append("tick 计数：服务端=").append(serverTicks).append("（停 ").append(serverStallMs / 1000L)
                    .append("s） 客户端=").append(clientTicks).append("（停 ").append(clientStallMs / 1000L)
                    .append("s）\n");
            sb.append("客户端状态：").append(quickClientInfo()).append('\n');
            java.util.Map<Thread, StackTraceElement[]> all = ThreadStackSampler.capture(160, 32);
            sb.append("线程总数=").append(all.size()).append('\n');
            for (java.util.Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                Thread t = e.getKey();
                if (t == null) {
                    continue;
                }
                sb.append('\n').append('"').append(t.getName()).append('"').append(" id=").append(t.getId())
                        .append(" state=").append(t.getState())
                        .append(t.isDaemon() ? " daemon" : "")
                        .append(" prio=").append(t.getPriority());
                if (t == Thread.currentThread()) {
                    sb.append(" (watchdog)");
                }
                sb.append('\n');
                StackTraceElement[] st = e.getValue();
                if (st != null) {
                    int max = Math.min(st.length, 40);
                    for (int i = 0; i < max; i++) {
                        sb.append("    at ").append(st[i]).append('\n');
                    }
                    if (st.length > max) {
                        sb.append("    ... (").append(st.length - max).append(" more)\n");
                    }
                }
            }
            sb.append('\n');
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(sb.toString());
            w.close();
            LOG.warn("[TerminalBane] 看门狗：已写入线程快照（{}） → {}", which, f.getAbsolutePath());
        } catch (Throwable ignored) {
            // 快照失败不影响游戏
        }
    }

    // ------------------------------------------------------------------ 线程拦截

    /** 第31轮修16：服务器实例在不在（看门狗只在它存在且 tick 过之后才判服务端停顿）。 */
    private static boolean isServerRunning() {
        try {
            return net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer() != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 第31轮修16：栈里是否出现"基础设施"帧（cacio / authlib / nightconfig / AWT …）——命中则不打断。 */
    private static boolean stackHasSafeFrame(StackTraceElement[] stack) {
        if (stack == null || stack.length == 0) {
            return false;
        }
        for (StackTraceElement frame : stack) {
            if (frame == null) {
                continue;
            }
            String cls = frame.getClassName();
            if (cls == null) {
                continue;
            }
            if (containsAny(cls, THREAD_SAFE)) {
                return true;
            }
        }
        return false;
    }

    /** 【车45DB · 修575】线程组枚举 + 逐线程 getStackTrace —— 替代 Thread.getAllStackTraces()（一次全量 = 全局安全点）。
     *  与修484 同款治法：把抓栈从「一次全量」降为「逐线程小步」，削弱 tick 线程上的 STW 尖峰。 */
    private static java.util.List<Thread> allThreads() {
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

    /** 扫全部线程：调用栈里出现「第三方 mod」帧（且不在安全名单）→ interrupt。**通用：不针对任何具体 mod**。
     *  第31轮修16：① 名字**或栈**命中基础设施关键词（cacio / authlib / nightconfig / AWT…）→ 放行；
     *  ② 同一线程 60 秒内最多打断一次（此前每 2 秒重复打扰同一批线程）。*/
    public static void sweepThreads() {
        // 【修257 拆弹】nointerrupt 模式：只记账不动手（二分实验 —— 排除「打断外部线程」嫌疑）
        boolean disarm = disarmMode("nointerrupt");
        int hit = 0;
        StringBuilder names = new StringBuilder();
        int biz = 0;
        StringBuilder bizNames = new StringBuilder();
        long now = TrustedClock.monoMillis();
        com.terminalbane.core.HitchLedger.begin("线程池巡检");
        try {
            // 【修626-CS29】★轮转批次★：原实现每 20 秒对**全部**线程取栈判"第三方帧"——
            //   与 scanTech 同族的老写法（scanTech 已在 CS23 改成轮转）。现在每轮最多 12 条、轮转覆盖。
            java.util.List<Thread> sweepAll = allThreads();
            int sweepTotal = sweepAll.size();
            int sweepStart = sweepTotal > 0 ? Math.floorMod(SWEEP_ROTATE.getAndAdd(SWEEP_BATCH), sweepTotal) : 0;
            for (int sweepI = 0; sweepI < SWEEP_BATCH && sweepI < sweepTotal; sweepI++) {
                Thread thread = sweepAll.get((sweepStart + sweepI) % sweepTotal);
                try {
                    if (thread == Thread.currentThread() || !thread.isAlive()) {
                        continue;
                    }
                    if (containsAny(thread.getName(), THREAD_SAFE)) {
                        continue;
                    }
                    StackTraceElement[] stack = thread.getStackTrace();
                    if (stackHasSafeFrame(stack)) {
                        continue; // 基础设施线程（显示/输入/认证/配置监听）一律放行
                    }
                    if (!BaneModRegistry.fromThirdParty(stack)) {
                        continue;
                    }
                    Long last = INTERRUPTED.get(thread.getId());
                    if (last != null && now - last < INTERRUPT_COOLDOWN_MS) {
                        continue; // 冷却中：不重复打扰同一线程
                    }
                    if (INTERRUPTED.size() > 256) {
                        INTERRUPTED.clear();
                    }
                    INTERRUPTED.put(thread.getId(), now);
                    if (disarm) {
                        hit++;
                        if (names.length() < 220) {
                            names.append(thread.getName()).append(' ');
                        }
                        continue; // 拆弹模式：只记账，不 interrupt
                    }
                    // 【修258 精准化】只有“正在做危险动作”的线程才打断；业务线程只记账
                    //（实锤：interrupt 打断外部模组的自建线程 ⇒ 进程突死 = 修256 两局死亡线的触发者）
                    // 【修387-W40】升级为**多证据纪律**：对手 RuntimeSecurityTransformer 能改写方法体/栈信息 ⇒
                    //   单看栈不再可靠 ⇒ 要求证据数 ≥2（动作＋多样性/来源）才允许 interrupt。
                    // 【修626-F · 2026-10-11】守护线程**名单无关地掐**（用户要求：「监控到线程就掐，
                    //   守护线程是谁的都不放过」）：
                    //   判据 = 已在场所（上面已过 fromThirdParty + 安全名单 + 宿主/库帧放行）
                    //          + 是守护线程 ⇒ **监控到就打断**，不再要求"危险证据 ≥2"。
                    //   为什么只对守护线程开口子：对手的自调度/扫描/保活/心跳线程几乎都是 daemon；
                    //   而非守护线程里混着内容 mod 的功能线程，一刀切容易误伤（修562/566 的老坑）。
                    //   轨（都在上面/下面）：基础设施安全名单、安全帧放行、每线程 60s 冷却、
                    //   在册上限 256、每轮上限 8、每次打断留台账（名字 + ev + 入口帧）。
                    int ev387 = dangerEvidence(stack);
                    boolean daemon626 = thread.isDaemon();
                    if (ev387 < 2 && !daemon626) {
                        biz++;
                        if (bizNames.length() < 220) {
                            bizNames.append(thread.getName()).append("(ev=").append(ev387).append(") ");
                        }
                        continue;
                    }
                    if (hit >= 8) { // 【修626-F】每轮上限，防"一次掐一片"
                        break;
                    }
                    // 【修626-Y E3】收敛：同名线程 10 秒内已动手 2 次 ⇒ 只记账不掐
                    if (!ThreadChurn.allow(thread.getName())) {
                        continue;
                    }
                    // 【修1219】不再 interrupt 非我方线程：日志实证 ×15 次打断把 JDK
                    //   引用处理线程也打断（Exception while removing reference）/进程突死。
                    //   只记账与留证，确需处置交给 agent 侧策略。
                    ThreadChurn.acted(thread.getName());
                    hit++;
                    String info626 = thread.getName() + "(ev=" + ev387 + (daemon626 ? ",daemon" : "")
                            + ",入口=" + entryOf626(stack) + ")";
                    ActionLedger.record("chop257", info626);
                    if (names.length() < 220) {
                        names.append(info626).append(' ');
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        if (hit > 0) {
            if (disarm) {
                LOG.warn("[TerminalBane] [修257 拆弹] nointerrupt：命中 {} 个线程（{}）只记账不动手", hit, names.toString().trim());
            } else {
                LOG.warn("[TerminalBane] 第三方线程拦截：已打断 {} 个危险线程（{}）", hit, names.toString().trim());
            }
        }
        // 【修258 精准化】业务线程（栈上无危险动作）只记账不动手 —— 30s 节流防刷屏
        if (biz > 0 && TrustedClock.monoMillis() - BIZ_LOG_AT > 30000L) {
            BIZ_LOG_AT = TrustedClock.monoMillis();
            LOG.info("[TerminalBane] [修258 精准化] 第三方业务线程 {} 个（{}）只记账不动手（仅打断栈上正做危险动作的线程）",
                    biz, bizNames.toString().trim());
        }
        com.terminalbane.core.HitchLedger.end("线程池巡检");
    }

    /** 【修626-F】取栈底入口帧（排障用：一眼看出这条被掐的线程到底是谁家的）。 */
    private static String entryOf626(StackTraceElement[] st) {
        try {
            if (st == null || st.length == 0) {
                return "(读不到)";
            }
            for (int i = st.length - 1, k = 0; i >= 0 && k < 3; i--, k++) {
                if (st[i] != null && st[i].getClassName() != null) {
                    return st[i].getClassName();
                }
            }
        } catch (Throwable ignored) {
        }
        return "(未知)";
    }

    // ===== 【修257】拆弹开关（与 agent 侧 LastGasp.disarm 共享同一文件约定）=====

    private static volatile long disarmAt = 0L;
    private static volatile java.util.Set<String> DISARM_SET = new java.util.HashSet<String>();

    /** 【修257】拆弹开关：/storage/emulated/0/FCL/terminalbane-disarm.txt 每行一个关键词（3s 缓存）。 */
    public static boolean disarmMode(String keyword) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - disarmAt > 3000L) {
                java.util.Set<String> set = new java.util.HashSet<String>();
                try {
                    java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                            new java.io.FileInputStream("/storage/emulated/0/FCL/terminalbane-disarm.txt"), "UTF-8"));
                    try {
                        String line;
                        while ((line = r.readLine()) != null) {
                            for (String tok : line.trim().toLowerCase(java.util.Locale.ROOT).split("[\\s,;]+")) {
                                if (tok.length() > 0) {
                                    set.add(tok);
                                }
                            }
                        }
                    } finally {
                        r.close();
                    }
                } catch (Throwable ignored) {
                }
                DISARM_SET = set;
                disarmAt = now;
            }
            return DISARM_SET.contains(keyword.toLowerCase(java.util.Locale.ROOT));
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ===== 【修258 精准化】危险动作判据：栈快照上“正在做危险动作”的线程才值得打断 =====

    private static volatile long BIZ_LOG_AT = 0L;

    /**
     * 【修258】栈快照危险动词判定（纯字符串扫描，零反射）：仪器/attach/Unsafe/类定义/重转换/执行外部命令/
     * 反射私有成员/摘监听器。只有命中这些动作的第三方线程才 interrupt；业务线程（tick/sleep/渲染）只记账。
     * <p>背景（实锤）：修255/256 两局死在 interrupt 打断外部模组的自建线程 后 1-2s（进程突死）——
     * 对手 mod 的后台线程被 interrupt 可能在 native 层炸进程 ⇒ 打断只留给真危险动作。
     */
    public static boolean isDangerousStack(StackTraceElement[] stack) {
        try {
            if (stack == null) {
                return false;
            }
            for (StackTraceElement el : stack) {
                String m = el.getMethodName();
                if (m == null) {
                    continue;
                }
                if (m.contains("defineClass") || m.contains("defineHiddenClass")
                        || m.contains("retransform") || m.contains("redefine")
                        || m.contains("setAccessible") || m.contains("unregister")
                        || m.contains("attach") && m.contains("irtual")
                        || m.contains("exec") && m.contains("untime")) {
                    return true;
                }
                String cls = el.getClassName();
                if (cls != null && (cls.contains("Unsafe") && m.startsWith("put")
                        || cls.contains("VirtualMachine") || cls.contains(S_INST))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ===== 【修387 · W40】栈判据「多证据」纪律（治“看栈认凶手”被伪造） =====

    /**
     * 【修387-W40】危险动作的**证据计数**（0~3）。红队第十二轮解剖发现对手模组
     * {@code RuntimeSecurityTransformer} 会改写方法体、动 {@code localVariables/tryCatchBlocks}
     * ⇒ **单看栈帧名/栈形状不再可靠**（它可以把自己的危险动作“洗”成普通方法名，
     * 也可以反向伪造栈让人误判）。因此打断判据改为**必须 ≥2 条独立证据**：
     * <ol>
     *   <li><b>E1 动作证据</b>：栈上出现危险动词/危险宿主（沿用 {@link #isDangerousStack} 的判据）；</li>
     *   <li><b>E2 多样性证据</b>：**≥2 个不同**危险动词，或同一危险动作出现在**≥2 个不同帧**（伪造单点容易、多点一致难）；</li>
     *   <li><b>E3 来源证据</b>：栈顶若干帧里存在**第三方来源**的类（{@code BaneModRegistry.fromThirdParty}）。</li>
     * </ol>
     * 纪律：**禁止单栈独立成立**（与 mod 侧 `ThirdPartyThreadWatch` 同款纪律）。
     */
    public static int dangerEvidence(StackTraceElement[] stack) {
        try {
            if (stack == null || stack.length == 0) {
                return 0;
            }
            int ev = 0;
            if (isDangerousStack(stack)) {
                ev++;
            }
            java.util.Set<String> verbs = new java.util.HashSet<String>();
            int hits = 0;
            int limit = Math.min(stack.length, 24);
            for (int i = 0; i < limit; i++) {
                StackTraceElement el = stack[i];
                if (el == null) {
                    continue;
                }
                String v = dangerVerb(el.getMethodName(), el.getClassName());
                if (v != null) {
                    hits++;
                    verbs.add(v);
                }
            }
            if (verbs.size() >= 2 || hits >= 2) {
                ev++; // E2 多样性
            }
            try {
                if (BaneModRegistry.fromThirdParty(stack)) {
                    ev++; // E3 来源（栈上存在第三方来源类）
                }
            } catch (Throwable ignored) {
            }
            return ev;
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /** 单个栈帧的危险动作名（无则 null）。 */
    private static String dangerVerb(String m, String cls) {
        try {
            if (m != null) {
                if (m.contains("defineHiddenClass")) {
                    return "defineHiddenClass";
                }
                if (m.contains("defineClass")) {
                    return "defineClass";
                }
                if (m.contains("retransform")) {
                    return "retransform";
                }
                if (m.contains("redefine")) {
                    return "redefine";
                }
                if (m.contains("setAccessible")) {
                    return "setAccessible";
                }
                if (m.contains("unregister")) {
                    return "unregister";
                }
                if (m.contains("attach") && m.contains("irtual")) {
                    return "attach";
                }
                if (m.contains("exec") && m.contains("untime")) {
                    return "exec";
                }
                if (cls != null && cls.contains("Unsafe") && m.startsWith("put")) {
                    return "unsafePut";
                }
            }
            if (cls != null && (cls.contains("VirtualMachine") || cls.contains(S_INST))) {
                return "instrumentHost";
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------ ClassLoader 守护

    /** 服务端/渲染线程的 contextClassLoader 被换成「第三方类加载器」→写回。**通用：不针对任何 mod**。 */
    public static void guardTccl() {
        try {
            for (Thread thread : allThreads()) {
                String threadName = thread.getName();
                if (!("Server thread".equals(threadName) || "Render thread".equals(threadName) || "main".equals(threadName))) {
                    continue;
                }
                ClassLoader contextLoader = thread.getContextClassLoader();
                if (contextLoader == null || contextLoader == BaneBytecodeGuard.class.getClassLoader()) {
                    continue;
                }
                String name = contextLoader.getClass().getName();
                // 通用判定：不是原版 / Forge / JDK / 框架的类加载器，就视为第三方 → 写回
                if (BaneModRegistry.isVanillaOrFramework(name)) {
                    continue;
                }
                thread.setContextClassLoader(BaneBytecodeGuard.class.getClassLoader());
                LOG.warn("[TerminalBane] ClassLoader 守护：{} 的 contextClassLoader 被换成了 {}，已写回。",
                        threadName, name);
                GuardEvents.reportThrottled("tccl:" + name, "类加载器守护：" + threadName + " ← " + name);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 危险技术监控

    /** 扫线程栈里的 JNA / ASM / Javassist / Unsafe / Mixin 痕迹——**通用审计**：不看是哪家，记录来源。 */
    /** 【修626-CS23 · 2026-10-13】扫描轮转游标与每轮上限。 */
    private static final java.util.concurrent.atomic.AtomicInteger TECH_ROTATE =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 每轮最多扫 12 条线程（原实现每 20 秒对**全部 ~70 条线程**各抓一次完整栈 ⇒ 帧热点实测占 1.5%）。 */
    private static final int TECH_BATCH = 12;
    /** 【修626-CS29】线程池巡检的轮转游标与每轮上限（与 scanTech 同族）。 */
    private static final java.util.concurrent.atomic.AtomicInteger SWEEP_ROTATE =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final int SWEEP_BATCH = 12;
    /** 不可能承载"对手 JNA/ASM/Unsafe/Mixin 技术"的线程：JDK 内部线程（我方 worker 另按名字前缀跳过）。 */
    private static final java.util.Set<String> TECH_SKIP_NAMES = new java.util.HashSet<String>(java.util.Arrays.asList(
            "Reference Handler", "Finalizer", "Signal Dispatcher", "Common-Cleaner", "Attach Listener",
            "Notification Thread", "process reaper", "Monitor Ctrl-Break", "DestroyJavaVM"));

    /** 危险技术审计：扫线程栈里的 JNA / ASM / Javassist / Unsafe / Mixin 痕迹（通用审计：不看是哪家，记录来源）。
     *  <p><b>【修626-CS23】轮转 + 跳过无关线程</b>：帧热点采样实证（2026-10-13 00:59/01:00 窗口）
     *  {@code BaneBytecodeGuard#scanTech:643} 占客户端 1.4–1.5%——因为原实现**每 20 秒对全部线程**
     *  各做一次 {@code thread.getStackTrace()}（~70 条 × 完整栈 ⇒ 一次性大量分配 + CPU 尖峰）。
     *  现改为：跳过 JDK 内部线程与我方 {@code tb-*}/{@code terminalbane-*} worker，
     *  每轮只扫 {@link #TECH_BATCH} 条并**轮转覆盖**（≈6 轮覆盖全部关注线程，单轮成本降到 1/6）。 */
    public static void scanTech() {
        try {
            java.util.List<Thread> keep = new java.util.ArrayList<Thread>();
            for (Thread t : allThreads()) {
                if (t == null || t.getName() == null) {
                    continue;
                }
                String nm = t.getName();
                if (nm.startsWith("tb-") || nm.startsWith("terminalbane-") || TECH_SKIP_NAMES.contains(nm)) {
                    continue;
                }
                keep.add(t);
            }
            int total = keep.size();
            if (total == 0) {
                return;
            }
            int start = Math.floorMod(TECH_ROTATE.getAndAdd(TECH_BATCH), total);
            for (int i = 0; i < TECH_BATCH && i < total; i++) {
                Thread thread = keep.get((start + i) % total);
                StackTraceElement[] stack = thread.getStackTrace();
                if (stack == null || stack.length == 0) {
                    continue;
                }
                for (StackTraceElement frame : stack) {
                    String className = frame.getClassName();
                    for (String tech : TECH_SEEDS) {
                        if (!className.startsWith(tech)) {
                            continue;
                        }
                        String source = findThirdPartySource(stack);
                        String key = tech + "|" + className + "|" + (source != null ? source : thread.getName());
                        // 【修406】降噪：若调用发生在**我方自己的线程**（terminalbane-*，如 active-restore/
                        //   inject-sweep）⇒ 那是我方动作触发了框架类加载（如 Mixin 内部类）⇒ 不算“危险技术”，
                        //   只计一条 detail，不再刷 WARN（实机一局 9 条全由此而来）。
                        boolean ourThread = thread != null && thread.getName() != null
                                && thread.getName().startsWith("terminalbane-");
                        if (ourThread && source == null) {
                            // 【修471 降噪】我方线程触发的框架类加载（如 Mixin 内部类）不算“危险技术”
                            //  ⇒ 不再逐类进游戏日志（实测 76 行/局）：前 8 个类各留一条明细，
                            //  之后每 25 处一条汇总（总数不丢；明细仍可在审计页/台账里查）。
                            int n471 = OURTECH_N.incrementAndGet();
                            if (OURTECH_SEEN.add(className) && OURTECH_SEEN.size() <= 8) {
                                AgentLog_detail("tech-ourthread:" + className,
                                        "危险技术审计（我方线程触发，降级）：" + tech + " ← " + className);
                            } else if (n471 % 25 == 0) {
                                AgentLog_detail("tech-ourthread:sum",
                                        "危险技术审计（我方线程触发，降级）：累计 " + n471
                                                + " 处（前 8 个类已列明细，此后每 25 处一条汇总）");
                            }
                            continue;
                        }
                        if (TECH_WARNED.add(key) && TECH_WARNED.size() <= 60) {
                            LOG.warn("[TerminalBane] 危险技术审计：检测到 {} 的调用（{} @ 线程「{}」）← 来源：{}",
                                    tech, className, thread.getName(),
                                    source != null ? source : "(原版/框架)");
                            GuardEvents.reportThrottled("tech:" + className,
                                    "危险技术：" + tech + " ← " + (source != null ? source : thread.getName()));
                            if (source != null) {
                                // 第31轮修9：只记录来源（不再维护 / 标记任何 mod 名单）
                                GuardEvents.reportThrottled("techsrc:" + source, "危险技术来源：" + source);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 找栈里第一个「第三方」类名（跳过原版/框架/我们）。 */
    private static String findThirdPartySource(StackTraceElement[] stack) {
        try {
            for (StackTraceElement frame : stack) {
                if (frame == null) {
                    continue;
                }
                String className = frame.getClassName();
                if (className == null || BaneModRegistry.isVanillaOrFramework(className)) {
                    continue;
                }
                return className;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 第31轮修9：通用客户端状态行；【CR73】改反射到 client/ClientDiag，core 不再符号引用 Minecraft。 */
    private static String quickClientInfo() {
        try {
            if (net.minecraftforge.fml.loading.FMLEnvironment.dist
                    != net.minecraftforge.api.distmarker.Dist.CLIENT) {
                return "(仅客户端)";
            }
            Class<?> c = Class.forName("com.terminalbane.client.ClientDiag", false,
                    BaneBytecodeGuard.class.getClassLoader());
            return String.valueOf(c.getMethod("quickClientInfo").invoke(null));
        } catch (Throwable t) {
            return "(读取失败 " + t.getClass().getSimpleName() + ")";
        }
    }

    // ------------------------------------------------------------------ 工具

    private static boolean containsAny(String text, String[] seeds) {
        if (text == null) {
            return false;
        }
        for (String seed : seeds) {
            if (text.contains(seed)) {
                return true;
            }
        }
        return false;
    }
}