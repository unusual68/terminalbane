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

    private static final AtomicLong BEATS = new AtomicLong();
    private static final AtomicLong STALLS = new AtomicLong();
    private static volatile long lastBeat = 0L;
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
                            long gap = TrustedClock.monoMillis() - b;
                            if (gap > STALL_MS) {
                                STALLS.incrementAndGet();
                                report(gap);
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

    private static void report(long gap) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastStackAt < STACK_MIN_GAP_MS) {
                return; // 抓栈节流
            }
            lastStackAt = now;
            String culprit = topThirdPartyFrames();
            lastCulprit = culprit;
            log("【修334-W2 tick 停摆哨兵】服务端已 " + (gap / 1000) + " 秒没有 tick（疑被阻塞 / 死循环 / 死等）"
                    + "｜可疑线程栈：" + (culprit.length() == 0 ? "（未找到第三方栈帧）" : culprit));
        } catch (Throwable t) {
            SilentWatch.note("TickSentry.report", t);
        }
    }

    /** 从全线程栈里挑出「带第三方包名」的类#方法（自动排除 JDK / 原版 / Forge / 我方 / ASM / Mojang / LWJGL）。 */
    private static String topThirdPartyFrames() {
        StringBuilder sb = new StringBuilder();
        try {
            Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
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