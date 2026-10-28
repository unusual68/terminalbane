package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修339-W7 · 客户端冻结哨兵】（红队推演第二轮 W7）
 *
 * <p>推演结论：上一轮的 {@link TickSentry} 只测**服务端 tick**。单机里还有另一半：
 * **客户端 tick（帧/输入回路）被冻结** —— 服务端还在跑、剑的自动逻辑还在动，但玩家这边
 * 画面不动、输入不响应 ⇒ 从玩家视角看「剑废了」，而且现场**没有任何日志**。
 *
 * <p>刀法（与 TickSentry 同构、独立通道）：客户端每 tick 打点；独立守护线程比对，
 * **连续 &gt;5 秒无客户端 tick** ⇒ 告警 ＋ 抓全线程栈点名第三方栈帧；经
 * {@link SentinelGuard} 注册（哨兵自身被杀也会被拉回）。
 *
 * <p>纪律：只诊断、不动手。
 */
public final class ClientSentry {

    /** 【修414】冻结嫌疑类台账（agent 侧 FreezeLink 读它 ⇒ 装回边探针）。 */
    private static final String SUSPECT_LEDGER =
            "/storage/emulated/0/FCL/terminalbane-freeze-suspects.log";
    /** 已写过的嫌疑类（去重）。 */
    private static final java.util.Set<String> SUSPECTED =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    private static final long STALL_MS = 5000L;
    private static final long POLL_MS = 2000L;
    private static final long STACK_MIN_GAP_MS = 10000L;
    /** 【修377】真·冻结阈值：5~10 秒只算「卡顿」，>10 秒才算冻结（避免加载/GC 一次就报警）。 */
    private static final long REAL_FREEZE_MS = 10000L;

    private static final AtomicLong BEATS = new AtomicLong();
    private static final AtomicLong STALLS = new AtomicLong();
    /** 【修624】冻结即打断：成功打断的第三方线程次数。 */
    private static final AtomicLong CHOPS = new AtomicLong();
    /** 【修624】打断台账（谁、在多少秒停摆时、证据帧是什么）。 */
    private static final String CHOP_LEDGER = "/storage/emulated/0/FCL/terminalbane-freeze-chop.log";
    private static final java.util.Map<String, Long> LAST_CHOP =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final java.util.Map<String, Boolean> MODS_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();
    /** 【修377】5~10 秒的短暂停顿（只计数、不告警）。 */
    private static final AtomicLong MILD = new AtomicLong();
    /** 【修377】失焦/后台导致的「预期内不 tick」（不算冻结）。 */
    private static final AtomicLong OUTSIDE = new AtomicLong();
    private static volatile boolean lastWindowFocused = true;
    private static volatile long lastBeat = 0L;
    private static volatile long lastStackAt = 0L;
    private static volatile String lastCulprit = "";
    private static volatile boolean started = false;

    private ClientSentry() {
    }

    /** 客户端每 tick 打点（由 ClientEvents.onClientTick 调用）。 */
    public static void beat() {
        try {
            lastBeat = TrustedClock.monoMillis();
            BEATS.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

    /** 启动（经「哨兵之哨兵」注册 ⇒ 被杀会自动重建）。 */
    public static void start() {
        try {
            if (started) {
                return;
            }
            started = true;
            SentinelGuard.register("client-sentry", new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(POLL_MS);
                            // 【修414】闭环第③步：读 agent 的 HOT 台账 ⇒ AllReturn 封印死循环类（自带 5s 节流）
                            LoopHotArbiter.poll();
                            long b = lastBeat;
                            if (b == 0L) {
                                continue; // 还没进过客户端 tick
                            }
                            // 【CR85r】暂停菜单 / 世界加载期（"准备生成区域中…"）本来就不 tick ⇒ 不算冻结。
                            //   实机证据（10:32 局）：25 秒加载期里报了 27 次"客户端冻结"，栈全是启动器 HTTP 线程。
                            if (ClientPause.paused() || ClientPause.loading()) {
                                lastBeat = TrustedClock.monoMillis();
                                OUTSIDE.incrementAndGet();
                                continue;
                            }
                            long gap = TrustedClock.monoMillis() - b;
                            if (gap > STALL_MS) {
                                // 【修377】★误报治理★：安卓嵌入启动器（FCL/Cacio）下，游戏**失焦/切后台**时
                                //   客户端 tick 本来就会停（实测静默挂机期间 12 次「客户端冻结」，栈全是
                                //   CacioEventPump 事件泵）⇒ 先问窗口是否聚焦；不聚焦 ⇒ 记「外部暂时」不算冻结。
                                boolean focused = windowFocused();
                                if (!focused) {
                                    OUTSIDE.incrementAndGet();
                                } else if (gap > REAL_FREEZE_MS) {
                                    // 二次确认：再等 1 秒看 tick 有没有恢复（滤掉一次性长帧 / 加载抖动）
                                    Thread.sleep(1000L);
                                    if (lastBeat == b) {
                                        STALLS.incrementAndGet();
                                        report(gap);
                                        // 【修624】★冻结即打断★：只对“多证据第三方线程”动手（见方法头）
                                        chopSuspects(gap);
                                    } else {
                                        MILD.incrementAndGet();
                                    }
                                } else {
                                    MILD.incrementAndGet(); // 5~10 秒：只记「卡顿」，不告警
                                }
                            }
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable t2) {
                            SilentWatch.note("ClientSentry.loop", t2);
                        }
                    }
                }
            });
            log("【修339-W7 客户端冻结哨兵】已启动（经「哨兵之哨兵」注册；判据：连续 >5 秒无客户端 tick）");
        } catch (Throwable t) {
            SilentWatch.note("ClientSentry.start", t);
        }
    }

    /** 【修624】客户端此刻是否处于“冻结”（>5 秒没 tick）——客副守望据此抑制误判。 */
    public static boolean frozen() {
        try {
            if (ClientPause.paused() || ClientPause.loading()) {
                return false; // 【CR85r】暂停/加载期不算冻结
            }
            long b = lastBeat;
            return b != 0L && TrustedClock.monoMillis() - b > STALL_MS;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【修624】打断计数（自证用）。 */
    public static long chops() {
        return CHOPS.get();
    }

    /**
     * 【修624 · 冻结即打断】客户端停摆 ⇒ 对**多证据第三方线程**下手（`Thread.interrupt()`，不碰 stop/suspend）。
     *
     * <p><b>为什么需要</b>（2026-10-04 实机）：`kakiku.pig2mod.MyHelper#lambda$preventForgeEventAttack` 那条
     * `Thread-1` 把客户端主线程冻了 **46 秒**；而【修543】把“拆线程”默认关成**只记账不打断**
     * ⇒ 这一冻没人管 ⇒ 生物定格 / 被打不闪红 / 打不中 / 掉落物捡不了。
     *
     * <p><b>纪律（多证据，防误伤）</b>：必须满足
     *   <ol>
     *     <li>E1 代码来源在 `/mods/`（第三方 jar）；**或**</li>
     *     <li>E2 第三方包名帧 ≥3 帧，且无 E1 时的所有帧都不属于原版/框架/JDK/我方；</li>
     *     <li>线程名不在保护名单（游戏/我方/启动器/GL/GC 线程一律不碰）；</li>
     *     <li>同一线程 5 秒内最多打断一次，单轮最多 6 条。</li>
     *   </ol>
     */
    private static void chopSuspects(long gapMs) {
        try {
            if (!BaneConfig.freezeChop) {
                return;
            }
            long now = TrustedClock.monoMillis();
            int done = 0;
            for (Map.Entry<Thread, StackTraceElement[]> en : Thread.getAllStackTraces().entrySet()) {
                try {
                    Thread th = en.getKey();
                    StackTraceElement[] st = en.getValue();
                    if (th == null || st == null || th == Thread.currentThread() || !th.isAlive()) {
                        continue;
                    }
                    String tn = String.valueOf(th.getName());
                    if (protectedThread(tn)) {
                        continue;
                    }
                    String culprit = thirdPartyEvidence(tn, st);
                    if (culprit == null) {
                        continue;
                    }
                    Long last = LAST_CHOP.get(tn);
                    if (last != null && now - last.longValue() < 5000L) {
                        continue;
                    }
                    if (done >= 6) {
                        break;
                    }
                    LAST_CHOP.put(tn, Long.valueOf(now));
                    // 【修626-G】熔断感知：terminalbane-disarm.txt 里有 nointerrupt ⇒ 只记账不动手
                    //（由 agent 侧自适应熔断自动写入，也可人手写；同一份约定，两侧一致）
                    boolean disarmed626 = ActionLedger.disarmAll();
                    if (!disarmed626) {
                        // 【修626-Y E3】收敛：同名线程反复重建时不再无脑重掐
                        if (ThreadChurn.allow(th.getName())) {
                            th.interrupt(); // 温和打断（不动 stop/suspend）
                            ThreadChurn.acted(th.getName());
                            CHOPS.incrementAndGet();
                        } else {
                            ActionLedger.record("threadChurn", "冻结即打断·退避：" + th.getName());
                        }
                    }
                    done++;
                    // 【修626-G】台账行加**时间戳**（旧 540 条零时间戳 ⇒ 无法与硬终止对时）
                    String line = "[" + ActionLedger.stamp() + "] 【修624 冻结即打断】客户端停摆 "
                            + (gapMs / 1000) + "s ⇒ " + (disarmed626 ? "【熔断·只记账】" : "打断线程 ")
                            + tn + "｜证据=" + culprit + "｜累计 " + CHOPS.get();
                    log(line);
                    appendChopLedger(line);
                    ActionLedger.record("chop624", tn + "｜证据=" + culprit + "｜停摆" + (gapMs / 1000)
                            + "s" + (disarmed626 ? "｜熔断只记账" : ""));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ClientSentry.chop", t);
        }
    }

    /** 【修624】保护名单：游戏/我方/启动器/GL/GC 线程一律不打断。 */
    private static boolean protectedThread(String n) {
        try {
            String s = n == null ? "" : n;
            return s.startsWith("terminalbane") || s.startsWith("main") || s.startsWith("Render thread")
                    || s.startsWith("Server thread") || s.startsWith("Netty") || s.startsWith("Worker")
                    || s.startsWith("Cacio") || s.startsWith("mio") || s.startsWith("Yukari")
                    || s.contains("Sentinel") || s.contains("Guardian") || s.contains("Reference Handler")
                    || s.contains("Finalizer") || s.contains("Signal") || s.contains("Common-Cleaner")
                    || s.contains("DestroyJavaVM") || s.contains("Timer") || s.contains("JNA");
        } catch (Throwable t) {
            /* 【修633】方向正确（返回 true = 当受保护线程 = **不打断**，宁严勿松），
               但原来**没有任何痕迹** ⇒ 判据坏掉时没人知道它一直在走这个分支。
               （2026-10-28 全量排查的三处之一。）现在补记账。 */
            SilentWatch.note("ClientSentry.protectedThread", t);
            return true;
        }
    }

    /** 【修624】多证据判定（E1 /mods/ 来源，或 E2 第三方包名帧 ≥3）；返回证据描述或 null。 */
    private static String thirdPartyEvidence(String threadName, StackTraceElement[] st) {
        try {
            String firstFrame = null;
            int third = 0;
            for (int i = 0; i < st.length; i++) {
                StackTraceElement f = st[i];
                if (f == null) {
                    continue;
                }
                String cn = f.getClassName();
                if (isBoring(cn)) {
                    continue;
                }
                third++;
                if (firstFrame == null) {
                    String simple = cn;
                    int dot = cn.lastIndexOf('.');
                    if (dot > 0 && dot + 1 < cn.length()) {
                        simple = cn.substring(dot + 1);
                    }
                    firstFrame = threadName + "：" + simple + "#" + f.getMethodName();
                }
                if (fromMods(cn)) {
                    return firstFrame + "（mods来源）";
                }
            }
            if (third >= 3 && firstFrame != null) {
                return firstFrame + "（第三方包名×" + third + "）";
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 【修624】该类是否来自 `/mods/`（带缓存；拿不到 CodeSource 就 false）。 */
    private static boolean fromMods(String cn) {
        try {
            Boolean c = MODS_CACHE.get(cn);
            if (c != null) {
                return c.booleanValue();
            }
            boolean hit = false;
            try {
                Class<?> k = Class.forName(cn, false, ClientSentry.class.getClassLoader());
                java.security.ProtectionDomain pd = k.getProtectionDomain();
                java.security.CodeSource cs = pd == null ? null : pd.getCodeSource();
                String loc = cs == null || cs.getLocation() == null ? "" : cs.getLocation().toString().toLowerCase();
                hit = loc.contains("/mods/");
            } catch (Throwable ignored) {
            }
            if (MODS_CACHE.size() < 512) {
                MODS_CACHE.put(cn, Boolean.valueOf(hit));
            }
            return hit;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void appendChopLedger(String line) {
        try {
            java.io.FileWriter fw = new java.io.FileWriter(CHOP_LEDGER, true);
            try {
                fw.write(line + "\n");
            } finally {
                fw.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 停摆累计（可视面用）。 */
    public static long stalls() {
        return STALLS.get();
    }

    /** 【修377】窗口是否聚焦：core 不得符号引用 client 包（铁律 9）⇒ 反射调**我方自己的**客户端探针。 */
    private static boolean windowFocused() {
        try {
            Class<?> c = Class.forName("com.terminalbane.client.ClientFocusProbe", false,
                    ClientSentry.class.getClassLoader());
            Object v = c.getMethod("focused").invoke(null);
            lastWindowFocused = !(v instanceof Boolean) || ((Boolean) v).booleanValue();
        } catch (Throwable t) {
            lastWindowFocused = true; // 拿不到 ⇒ fail-secure：仍按“可能真冻结”处理
        }
        return lastWindowFocused;
    }

    /** 一行摘要。 */
    public static String summary() {
        try {
            long s = STALLS.get();
            long mild = MILD.get();
            long outside = OUTSIDE.get();
            String tail = (mild > 0L ? "｜卡顿=" + mild : "") + (outside > 0L ? "｜失焦/后台=" + outside : "");
            if (s == 0L) {
                return "客户端冻结=0" + tail;
            }
            return "客户端冻结=" + s + "（最近卡点：" + (lastCulprit == null || lastCulprit.length() == 0 ? "—" : lastCulprit) + "）"
                + "｜打断=" + CHOPS.get() + tail;
        } catch (Throwable t) {
            return "客户端冻结=?";
        }
    }

    private static void report(long gap) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastStackAt < STACK_MIN_GAP_MS) {
                return;
            }
            lastStackAt = now;
            String culprit = topThirdPartyFrames();
            lastCulprit = culprit;
            // 【修414】闭环第①步：把栈上的**第三方 FQCN** 落盘（供 agent 侧 FreezeLink 装回边探针）
            writeSuspects();
            log("【修339-W7 客户端冻结哨兵】客户端已 " + (gap / 1000) + " 秒没有 tick（疑渲染/输入线程被阻塞或死等）"
                    + "｜可疑线程栈：" + (culprit.length() == 0 ? "（未找到第三方栈帧）" : culprit));
        } catch (Throwable t) {
            SilentWatch.note("ClientSentry.report", t);
        }
    }

    /** 从全线程栈里挑出「带第三方包名」的类#方法（排除 JDK / 原版 / Forge / 我方 / ASM / Mojang / LWJGL）。 */
    private static String topThirdPartyFrames() {
        StringBuilder sb = new StringBuilder();
        try {
            java.util.Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            int n = 0;
            for (java.util.Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                Thread th = e.getKey();
                StackTraceElement[] st = e.getValue();
                if (th == null || st == null) {
                    continue;
                }
                // 【CR85r】别再点名启动器/基础设施线程：实机 10:32 局 27 次"冻结"的"可疑栈"全是
                //   NanoHttpd（FCL 自己的 HTTP 服务）/ Netty / PluginGuardian —— 它们常态 RUNNABLE，
                //   跟客户端停摆没有因果关系。只留 RUNNABLE / BLOCKED 的真候选。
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
            SilentWatch.note("ClientSentry.stack", t);
        }
        return sb.toString();
    }

    /** 【修419】该类是否被我方"冻结点名"过（LoopHotArbiter 的封印护栏据此防伪账诱导）。 */
    public static boolean isSuspect(String dotName) {
        return dotName != null && SUSPECTED.contains(dotName);
    }

    /** 【修419】已点名嫌疑类数。 */
    public static int suspectCount() {
        return SUSPECTED.size();
    }

    /**
     * 【修414】闭环第①步：把当前全线程栈里的**第三方 FQCN** 追加到嫌疑台账。
     *
     * <p>为什么要落盘而不是直接调用：mod 与 agent 是两个类加载域（铁律 9：core 不得符号引用 agent），
     * 只能走**文件桥**（与 AllReturnLedger 同族的既有模式）。
     */
    private static void writeSuspects() {
        try {
            java.util.Set<String> fresh = new java.util.LinkedHashSet<String>();
            Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                StackTraceElement[] st = e.getValue();
                if (st == null) {
                    continue;
                }
                for (int i = 0; i < st.length; i++) {
                    String cn = st[i] == null ? null : st[i].getClassName();
                    if (cn == null || isBoring(cn) || cn.indexOf('.') < 0) {
                        continue;
                    }
                    if (!SUSPECTED.contains(cn)) {
                        fresh.add(cn);
                    }
                }
            }
            if (fresh.isEmpty()) {
                return;
            }
            java.io.FileWriter fw = new java.io.FileWriter(SUSPECT_LEDGER, true);
            try {
                for (String cn : fresh) {
                    SUSPECTED.add(cn);
                    if (SUSPECTED.size() > 256) {
                        break; // 上限：防无限增长
                    }
                    fw.write(cn + "\n");
                }
            } finally {
                fw.close();
            }
            log("【修414 闭环】已记录冻结嫌疑类 " + fresh.size() + " 个（累计 " + SUSPECTED.size()
                    + "）⇒ 交 agent 装回边探针");
        } catch (Throwable t) {
            SilentWatch.note("ClientSentry.writeSuspects", t);
        }
    }

    /** 【CR85r】基础设施/启动器线程：永远不作为"冻结嫌疑"。 */
    private static boolean infraThread(Thread th) {
        try {
            if (th == Thread.currentThread()) {
                return true;
            }
            Thread.State s = th.getState();
            if (s == Thread.State.WAITING || s == Thread.State.TIMED_WAITING) {
                return true; // 在睡/在等 ⇒ 不是"卡住别人"的那条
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
                    || cn.startsWith("org.lwjgl.") || cn.startsWith("com.mojang.") || cn.startsWith("org.objectweb.")
                    // 【修421】启动器/窗口/事件框架：它们不是对手（FCL 的 mio/cacio、热配置的 electronwill）
                    || cn.startsWith("mio.") || cn.startsWith("com.electronwill")
                    || cn.startsWith("com.github.caciocavallosilano") || cn.startsWith("cpw.mods.")
                    || cn.startsWith("fi.iki.elonen.")
                    || cn.startsWith("jdk.") || cn.startsWith("org.openjdk.");
        } catch (Throwable t) {
            return true;
        }
    }

    private static void log(String msg) {
        try {
            org.apache.logging.log4j.LogManager.getLogger("TerminalBane").warn(msg);
        } catch (Throwable t) {
            SilentWatch.note("ClientSentry.log", t);
        }
    }
}