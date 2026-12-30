package com.terminalbane.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 【修469 · 车6】启动期静默门（boot-quiet）。
 *
 * <p>背景（2026-09-27 对照局 A 实证）：外部模组的 premain agent 与我方 agent 同时
 * 在"启动极早期"上线时，启动链会卡死/崩溃在 mod 加载之前；只留它自己（我方 mod 禁用、
 * 我方 agent 自动静默）时，游戏能跑到 modloading-worker → 资源加载 → 着色器 → 进游戏
 * （它的里程碑 mask=0x96，含 gameRunning）。⇒ 触发器在我方的"启动早期上线"。
 *
 * <p>刀法：把我方 agent 的字节码作业整体推迟到"游戏就绪"之后 ——
 * <ol>
 *   <li>{@code BaneTransformer.transform} 静默期内直接 return null（只做纯字符串标记探测）；</li>
 *   <li>{@code TransformerEvictor} 的拔除 / 管道重排静默期内一律不动（不在启动早期拔它的变压器）；</li>
 *   <li>心跳的哨兵重转换 / 补挂 / 重排静默期内不做；</li>
 *   <li>premain 里"重转换 / 校准 / 拔除"类作业进延迟队列，就绪后在独立线程回放。</li>
 * </ol>
 *
 * <p>铁律（类初始化期）：静默期内的判据只允许**纯字符串比较**与基本类型运算，
 * 绝不触碰类元数据（不反射、不读 ProtectionDomain / CodeSource、不 getResource）。
 */
public final class BootQuiet {

    /** 总开关（-Dtb.bootQuiet=0 可关）。 */
    public static volatile boolean enabled = true;

    /** 超时兜底（毫秒）：到点仍未见到就绪判据 ⇒ 客户端转"只读审计"，服务端才 fail-open。 */
    public static volatile long quietMs = 180000L;

    /** 【修1101 · 审查 P1-8】硬超时：客户端在只读审计下最多再等这么久，之后才被迫放开改写。 */
    public static volatile long hardMs = 600000L;

    /** 【修1101】是否处于"已超时但只做只读审计"状态（不改字节，供自检行显示）。 */
    private static volatile boolean AUDIT_ONLY = false;

    private static volatile boolean clientSeen = false;
    private static volatile boolean serverSeen = false;

    private static final AtomicBoolean READY = new AtomicBoolean(false);
    private static final long T0 = System.currentTimeMillis();
    private static final List<Runnable> DEFERRED = new ArrayList<Runnable>();

    /** 就绪判据（纯字符串，按类名精确等于比较）。 */
    private static final String[] MARKERS = {
            "net/minecraft/client/Minecraft",
            "net/minecraft/client/gui/screens/TitleScreen",
            "net/minecraft/client/renderer/GameRenderer"
    };

    /** 【修1101】专用服务端标记：只有它、没有客户端标记时，超时才允许 fail-open。 */
    private static final String SERVER_MARKER = "net/minecraft/server/MinecraftServer";
    /** 【修1101】客户端标记：见过它（但未到就绪类）说明是客户端慢启动，不能提前改写。 */
    private static final String CLIENT_HINT = "net/minecraft/client/";

    static {
        try {
            String v = System.getProperty("tb.bootQuiet");
            if (v != null && ("0".equals(v) || "false".equalsIgnoreCase(v))) {
                enabled = false;
            }
            String q = System.getProperty("tb.bootQuietMs");
            if (q != null) {
                try {
                    long n = Long.parseLong(q.trim());
                    if (n >= 3000L) {
                        quietMs = n;
                    }
                } catch (Throwable ignored) {
                }
            }
            // 【修1101】硬上限也可调（默认 600s）
            String h = System.getProperty("tb.bootQuietHardMs");
            if (h != null) {
                try {
                    long n = Long.parseLong(h.trim());
                    if (n >= 3000L) {
                        hardMs = n;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private BootQuiet() {
    }

    /** 已就绪（静默期结束）。 */
    public static boolean done() {
        return READY.get();
    }

    /** 静默中（开关开 && 未就绪）。 */
    public static boolean quiet() {
        return enabled && !READY.get();
    }

    /** 可在 transform 回调里安全调用：纯字符串判据，够到就绪标记即开门。 */
    public static void note(String className) {
        if (READY.get() || className == null) {
            return;
        }
        // 【修1101】轻量分类：只做 startsWith / equals，不碰类元数据
        if (!clientSeen && className.startsWith(CLIENT_HINT)) {
            clientSeen = true;
        }
        if (!serverSeen && SERVER_MARKER.equals(className)) {
            serverSeen = true;
        }
        for (int i = 0; i < MARKERS.length; i++) {
            if (MARKERS[i].equals(className)) {
                markReady("类标记 " + className);
                return;
            }
        }
    }

    /** 【修1101】超时后是否只能读、不能改（客户端慢启动保护）。 */
    public static boolean auditOnly() {
        return AUDIT_ONLY;
    }

    /** 【修1101】自检一行：启动静默门的状态（给日志/体检用）。 */
    public static String status() {
        return "启动静默=" + (!enabled ? "关" : (READY.get() ? "已就绪" : "静默中"))
                + (AUDIT_ONLY ? "/超时只读" : "")
                + "｜客户端标记=" + clientSeen + " 服务端标记=" + serverSeen
                + "｜超时 " + quietMs + "ms 硬上限 " + hardMs + "ms";
    }

    public static void markReady(String why) {
        if (!READY.compareAndSet(false, true)) {
            return;
        }
        try {
            AgentLog.info("[修469 启动静默] 静默期结束（" + why + "）｜历时 "
                    + (System.currentTimeMillis() - T0) + "ms ⇒ 我方恢复字节码作业");
        } catch (Throwable ignored) {
        }
        replay();
    }

    /** 延迟作业：静默期入队；已就绪则立刻执行。 */
    public static void defer(Runnable r) {
        if (r == null) {
            return;
        }
        if (READY.get()) {
            safeRun(r);
            return;
        }
        synchronized (DEFERRED) {
            if (!READY.get()) {
                DEFERRED.add(r);
                return;
            }
        }
        safeRun(r);
    }

    private static void safeRun(Runnable r) {
        try {
            r.run();
        } catch (Throwable ignored) {
        }
    }

    private static void replay() {
        final List<Runnable> copy;
        synchronized (DEFERRED) {
            copy = new ArrayList<Runnable>(DEFERRED);
            DEFERRED.clear();
        }
        if (copy.isEmpty()) {
            return;
        }
        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    AgentLog.info("[修469 启动静默] 回放延迟作业 " + copy.size() + " 项");
                } catch (Throwable ignored) {
                }
                for (int i = 0; i < copy.size(); i++) {
                    safeRun(copy.get(i));
                }
                try {
                    AgentLog.info("[修469 启动静默] 延迟作业回放完毕");
                } catch (Throwable ignored) {
                }
            }
        }, "tb-bootquiet-replay");
        th.setDaemon(true);
        th.start();
    }

    /** 看门狗：每 2 秒查就绪标记文件 + 超时兜底；premain 里调用一次。 */
    public static void startWatchdog(final AgentConfig cfg) {
        final String flagPath = (cfg == null || cfg.readyFlagFile == null || cfg.readyFlagFile.length() == 0)
                ? "/storage/emulated/0/FCL/tb_game_ready" : cfg.readyFlagFile;
        try {
            AgentLog.info("[修469 启动静默] 已开启：就绪判据=游戏类标记 / 就绪文件 " + flagPath
                    + " / 超时兜底 " + quietMs + "ms");
        } catch (Throwable ignored) {
        }
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    while (!READY.get()) {
                        Thread.sleep(2000L);
                        try {
                            if (new java.io.File(flagPath).exists()) {
                                markReady("就绪标记文件 " + flagPath);
                                return;
                            }
                        } catch (Throwable ignored) {
                        }
                        if (TrustedClock.monoMillis() - T0 > quietMs) {
                            // 【修1101 · 审查 P1-8】旧行为到点就 fail-open 开始改写：
                            //   低端机/首次启动 >180s 很常见，等于回到"启动早期上线导致卡死"的窗口。
                            //   现在分级：专用服务端（只见过 server 标记）才提前放开；
                            //   客户端先转"只读审计"，等真正就绪；硬上限 600s 才被迫放开。
                            if (serverSeen && !clientSeen) {
                                markReady("服务端超时兜底 " + quietMs + "ms");
                                return;
                            }
                            if (TrustedClock.monoMillis() - T0 > hardMs) {
                                markReady("硬超时兜底 " + hardMs + "ms（未见客户端就绪类）");
                                return;
                            }
                            if (!AUDIT_ONLY) {
                                AUDIT_ONLY = true;
                                AgentLog.warn("[修1101 启动静默] 超过 " + quietMs
                                        + "ms 仍未见客户端就绪类 ⇒ 转**只读审计**（不改字节），等真正就绪；"
                                        + "硬上限 " + hardMs + "ms（客户端慢启动不再被提前改写）");
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "tb-bootquiet-watch");
        t.setDaemon(true);
        t.start();
    }
}
