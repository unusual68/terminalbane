package com.terminalbane.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 事件总线守护（第31轮修9 · **通用版**）。
 * <p>
 * 记录「真总线」的引用；之后每 20 tick 比对一次 —— 一旦 {@code MinecraftForge.EVENT_BUS}
 * 被换成别的实例（假总线会让全游戏事件失效），立刻用 {@link UnsafeKit#setStaticFinal} 写回。
 * <p>
 * **不看是谁换的**（不针对任何 mod）；原版 / Forge 自己不会换它，所以只会命中「搞破坏的第三方」。
 */
public final class BusGuard {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** 真总线引用（第一次记住后不再更新）。 */
    private static volatile Object healthyBus;
    private static long counter;
    /** 【修626-X E1】替换计数与拉锯窗口。 */
    public static final java.util.concurrent.atomic.AtomicLong BUS_SWAPS =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile long lastSwapMs = 0L;
    private static volatile int swapsInWindow = 0;

    private BusGuard() {
    }

    /** 记住真总线（由主类在构造时调用）。 */
    public static void remember(Object bus) {
        try {
            if (bus != null && healthyBus == null) {
                healthyBus = bus;
            }
        } catch (Throwable ignored) {
        }
    }

    /** 每 tick 由服务端 / 客户端驱动（内部 20 tick 节流）。 */
    public static void tick() {
        try {
            if (!BaneConfig.blockBusSwap || healthyBus == null) {
                return;
            }
            if (++counter % 20 != 0) {
                return;
            }
            // 【修322】主动核对监听器表（不看心跳、不等探针）——对手“战斗瞬间摘线”时靠这条救命
            verifyAndResurrect();
            Object current = net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            if (current == healthyBus) {
                return;
            }
            // 【修626-X E1】**替换者画像 + 拉锯检测**（原来只说"被替换了"，没说"被谁换成了什么、换了多少次"）
            String replClass = current == null ? "null" : current.getClass().getName();
            boolean sameType = current != null && healthyBus != null
                    && current.getClass() == healthyBus.getClass();
            String form = current == null ? "置空"
                    : (sameType ? "同类新实例（重建）"
                    : (healthyBus != null && healthyBus.getClass().isAssignableFrom(current.getClass())
                    ? "子类/包装代理（冒名）" : "整对象替换（异类）"));
            try {
                long nowMs = TrustedClock.monoMillis();
                if (nowMs - lastSwapMs > 10000L) {
                    swapsInWindow = 0;
                }
                lastSwapMs = nowMs;
                swapsInWindow++;
            } catch (Throwable ignored) {
            }
            StringBuilder frames = new StringBuilder();
            try {
                StackTraceElement[] st = new Throwable().getStackTrace();
                for (int i = 0; i < st.length && i < 5; i++) {
                    String cn = st[i].getClassName();
                    if (cn.startsWith("com.terminalbane")) {
                        continue;
                    }
                    frames.append(cn).append('.').append(st[i].getMethodName()).append(' ');
                }
            } catch (Throwable ignored) {
            }
            try {
                com.terminalbane.core.ActionLedger.record("busSwap", "替换者=" + replClass + "｜形态=" + form
                        + "｜10秒内第 " + swapsInWindow + " 次｜取证栈=" + frames);
            } catch (Throwable ignored) {
            }
            if (swapsInWindow >= 3) {
                GuardEvents.reportThrottled("busChurn",
                        "[修626-X E1 总线拉锯] 10 秒内事件总线被替换 " + swapsInWindow + " 次"
                                + "（最近替换者=" + replClass + "，形态=" + form + "）⇒ 对手在跟我们拉锯："
                                + "保持写回，但不再无脑重注册（改用监听器逐条校对）");
            }
            java.lang.reflect.Field field = net.minecraftforge.common.MinecraftForge.class.getDeclaredField("EVENT_BUS");
            if (UnsafeKit.setStaticFinal(field, healthyBus)) {
                BUS_SWAPS.incrementAndGet();
                LOG.warn("[TerminalBane] 总线写回：EVENT_BUS 被替换（替换者=" + replClass + "，形态=" + form
                        + "），已写回真总线。");
                GuardEvents.reportThrottled("bus:" + replClass, "总线写回：事件总线被 " + replClass
                        + "（" + form + "）替换，已写回；10秒内第 " + swapsInWindow + " 次");
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 【第32轮修109】监听器看门狗

    /** 重新注册用的清单（与主类构造里注册的一致 + 自动订阅类）。 */
    private static final Class<?>[] RESURRECT_LIST = new Class<?>[]{
            BusGuard.class, // 【第32轮修226】探针监听器在本类 ⇒ 它也必须注册，否则探针永远收不到
            BaneGuard.class, EntityPurge.class, InventoryGuard.class,
            HitLightningEvents.class, CommandUnblock.class,
            // 【修322】补全：主类里另外注册的两个（原来漏了 ⇒ 被摘了永远补不回）
            KillFeed.class,
            com.terminalbane.entity.SwordWarden.class,
            // 【D5 · 2026-10-20】新监听器也要保活（否则被摘后背包脉冲静默失效）
            com.terminalbane.core.InventoryPulseEvents.class
    };

    /** 【修322】主动保活计数（缺一次补一次）。 */
    private static final java.util.concurrent.atomic.AtomicInteger REVIVE322 =
            new java.util.concurrent.atomic.AtomicInteger();
    private static volatile long lastVerifyMs;

    /** 【修322】已主动补回的监听器次数（可视面/日志用）。 */
    public static int reviveCount322() {
        return REVIVE322.get();
    }

    /**
     * 【修322】**主动核对监听器表** —— 反射只读 {@code MinecraftForge.EVENT_BUS.listeners}，
     * 看清单里的我方监听器**还在不在表里**；缺了就**当场重新注册**。
     *
     * <p>为什么必须主动：对手（实测 pig2mod 的 MyHelper）是**反射拿 listeners 表、把“其它 mod”的监听器全摘**，
     * 而且是在**战斗瞬间**摘 —— 心跳看门狗要等 15 秒才判定、总线探针最快 5 秒，玩家可能已经先死了。
     * 这里改成**每 5 秒直接核对表** ⇒ 摘了立刻补回（补回走公开 register，不需要 Unsafe）。
     *
     * <p>安全：只读表 ＋ 公开 API；读不到字段（Forge 改实现）⇒ 静默返回，不影响任何东西。
     */
    public static void verifyAndResurrect() {
        try {
            if (!BaneConfig.blockBusSwap) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastVerifyMs < 5000L) {
                return;
            }
            lastVerifyMs = now;
            Object bus = healthyBus;
            if (bus == null) {
                return;
            }
            java.util.Map<?, ?> listeners = listenersOf(bus);
            if (listeners == null) {
                return; // 读不到表（实现变了）⇒ 交给“探针/写回”两条链
            }
            for (int i = 0; i < RESURRECT_LIST.length; i++) {
                Class<?> cls = RESURRECT_LIST[i];
                if (cls == null || containsListener(listeners, cls)) {
                    continue;
                }
                try {
                    net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(cls);
                    int n = REVIVE322.incrementAndGet();
                    LOG.warn("[TerminalBane] [修322 总线保活] 我方监听器 {} 已从总线表消失 ⇒ 已当场补回（第 {} 次）",
                            cls.getSimpleName(), n);
                    GuardEvents.reportThrottled("revive322:" + cls.getName(),
                            "[修322 总线保活] 补回被摘监听器：" + cls.getSimpleName());
                } catch (Throwable t) {
                    // 【修331-H】语义与原来完全一致（吞掉、继续），只是留痕 ⇒ 自检行/页 11 可见
                    SilentWatch.note("BusGuard.verifyAndResurrect.register", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BusGuard.verifyAndResurrect", t); // 【修331-H】同上
        }
    }

    // ------------------------------------------------------------------ 【D5 · 2026-10-20】自愈
    /** 服务端事件路径的“年龄”（ms）：EntityPurge.onServerTick 每 tick 打心跳，停摆即变老。 */
    public static long serverTickAgeMs() {
        try {
            long t = heartbeatS;
            if (t == 0L) {
                return Long.MAX_VALUE;
            }
            return Math.max(0L, TrustedClock.monoMillis() - t);
        } catch (Throwable ignored) {
            return Long.MAX_VALUE;
        }
    }

    /** 某类监听器是否还在总线表里（读不到表 ⇒ 返回 true，不误报）。 */
    public static boolean isListenerPresent(Class<?> cls) {
        try {
            Object bus = healthyBus != null ? healthyBus : net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            java.util.Map<?, ?> m = listenersOf(bus);
            if (m == null) {
                return true;
            }
            return containsListener(m, cls);
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 强制核对并补回（绕过 5 秒节流；自检/恢复用）。返回本次补回个数。 */
    public static int verifyAndResurrectNow() {
        try {
            lastVerifyMs = 0L;
            int before = REVIVE322.get();
            verifyAndResurrect();
            return REVIVE322.get() - before;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 【修322】沿类链找 {@code listeners} 字段（只读）。 */
    private static java.util.Map<?, ?> listenersOf(Object bus) {
        try {
            for (Class<?> k = bus.getClass(); k != null; k = k.getSuperclass()) {
                try {
                    java.lang.reflect.Field f = k.getDeclaredField("listeners");
                    f.setAccessible(true);
                    Object o = f.get(bus);
                    return (o instanceof java.util.Map) ? (java.util.Map<?, ?>) o : null;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 【修322】表里有没有这个监听器（key 可能是 Class 或实例）。 */
    private static boolean containsListener(java.util.Map<?, ?> m, Class<?> cls) {
        try {
            if (m.containsKey(cls)) {
                return true;
            }
            for (Object k : m.keySet()) {
                if (k == cls) {
                    return true;
                }
                if (k instanceof Class && ((Class<?>) k) == cls) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 心跳：服务端 / 客户端各自写一个时间戳（volatile 共享，单机同 JVM）。 */
    private static volatile long heartbeatS;
    private static volatile long heartbeatC;
    private static volatile long lastWatchdogMs;
    private static volatile long lastResurrectMs;
    /** 【修249】"心跳停"诊断行的节流时间戳（60 秒一行）。 */
    private static volatile long lastStallWarnMs;

    /** 【第32轮修109】心跳更新（分别在 onServerTick / onClientTick 起头调用）。 */
    public static void heartbeat(boolean serverSide) {
        if (serverSide) {
            heartbeatS = TrustedClock.monoMillis();
        } else {
            heartbeatC = TrustedClock.monoMillis();
        }
    }

    /** 【第32轮修109】心跳归零（服务器不在线时调用，防"退出世界"被看门狗误判）。 */
    public static void heartbeatEnd(boolean serverSide) {
        if (serverSide) {
            heartbeatS = 0L;
        } else {
            heartbeatC = 0L;
        }
    }

    /**
     * 【第32轮修109】监听器看门狗 —— 防"对手直接 unregister 我们的监听器"（不换总线、只摘人）。
     * <p>原理：心跳只会在事件回调里更新 —— 某一侧心跳停 &gt;15 秒而进程还活着（本方法由 **mixin** 调用，
     * 不经过事件总线，天然免疫 unregister）⇒ 监听器被摘除 ⇒ 重新注册（unregister+register 净一份）。
     * <p>过滤：未启动（两侧心跳都 0）/ 游戏暂停（单机开菜单会停服务端 tick）/ 1 分钟复活冷却。
     */
    public static void watchdogCheck() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastWatchdogMs < 10_000L) {
                return;
            }
            lastWatchdogMs = now;
            // 【修262】防线自证对账的免疫驱动（watchdog 由 mixin 直调不走总线——被摘线也活着，
            // 正好能在「探针心跳冻结」时把报告发出来；与 onProbe 双驱动，audit() 自带 30s 节流）
            GuardPulse.audit();
            // 【修322】本方法由 **mixin 直调**（不走总线）⇒ 即使监听器被摘光了，这条也活着：
            // 主动核对监听器表并把被摘的当场补回（与 tick() 双驱动）。
            verifyAndResurrect();
            long s = heartbeatS;
            long c = heartbeatC;
            if (s == 0L && c == 0L) {
                heartbeatS = now;
                heartbeatC = now;
                return; // 还没启动：先立基准
            }
            boolean stopped = (s > 0L && now - s > 15_000L) || (c > 0L && now - c > 15_000L);
            if (!stopped) {
                return;
            }
            // 暂停/加载界面误报过滤（单机开菜单时服务端 tick 会停）
            try {
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                if (mc != null && mc.isPaused()) {
                    return;
                }
            } catch (Throwable ignored) {
            }
            // ===== 【第32轮修226】tick 心跳停**不能**推断“监听器被摘” =====
            // 实测：服务端落后 298 ticks（14.9 秒 / Can't keep up）以及**我们自己的时序删去**期间，
            // onServerTick 本来就不会跑 ⇒ 心跳必然停。原实现据此 unregister+register，
            // 把“卡顿/时序删去”误报成“对手拔线”并向用户播报。
            // 现在：这里只记诊断 + 续心跳；**真正的判定交给【总线探针】**（post 探针事件看能否被投递）。
            heartbeatS = now;
            heartbeatC = now;
            // 【修249】降噪：卡顿/时序删去的已知误报不值得 WARN ⇒ 降 INFO + 60 秒节流
            if (now - lastStallWarnMs > 60_000L) {
                lastStallWarnMs = now;
                LOG.info("[TerminalBane] 监听器心跳停 >15s（可能只是服务端卡顿/时序删去）⇒ 判定交给【总线探针】，本次不重注册。");
            }
        } catch (Throwable ignored) {
        }
    }

    // ==================================================================================
    // 【第32轮修226】**总线探针**：直接问总线“还认不认我们”（与 tick 无关）
    // ----------------------------------------------------------------------------------
    // 守护线程每 5 秒 post 一个自定义事件，看我们的监听器能否收到：
    //   收到 ⇒ 总线正常（哪怕服务端卡成幻灯片）；  收不到 ⇒ **真被摘**（这才配得上重新注册）。
    // 时序删去期间跳过（我们自己的时序删去会冻住一切）。
    // ==================================================================================
    /** 探针事件。 */
    public static final class TbProbeEvent extends net.minecraftforge.eventbus.api.Event {
    }

    private static volatile long probeAckMs;
    private static volatile long probePostedMs;
    private static volatile String probeVerdict = "尚未探测";
    private static volatile int probeFails = 0;

    /** 【接手轮 · 2026-10-17 · 红队加固④】一级事件计数（"总线被反复拔"）。 */
    public static final java.util.concurrent.atomic.AtomicLong INFRA_ALERTS =
            new java.util.concurrent.atomic.AtomicLong();
    /** 是否处于**降级**状态（总线被拔过 ⇒ 免死/免伤/防清包可能失守；探针恢复即解除）。 */
    public static volatile boolean DEGRADED = false;

    /** 【审查 P2-4】一级事件播报的节流时间戳。 */
    private static final java.util.concurrent.atomic.AtomicLong LAST_INFRA_REPORT =
            new java.util.concurrent.atomic.AtomicLong(0L);

    /** 自证片段：正常 / 降级(被拔 N 次)。 */
    public static String infraLine() {
        return DEGRADED
                ? "降级(被拔" + INFRA_ALERTS.get() + "次)"
                : ("正常" + (INFRA_ALERTS.get() > 0 ? "(曾被拔" + INFRA_ALERTS.get() + "次,已恢复)" : ""));
    }
    /** 【修249】冷启动预热标志：首次成功投递之前，"未投递"不算被摘（probeAckMs 初值 0 必然误判）。 */
    private static volatile boolean probeWarmed;
    /** 【修261】被摘告警的 30 秒节流时间戳（治 7 连击刷屏：旧码限速判定前每轮必 warn）。 */
    private static volatile long lastPullWarnMs;
    /** 【修252】复活限速（滑动窗口）：10 秒内最多 2 次，**永远可复活**——修249 的「3 次硬限次」被真敌人熬穿
     * （chaoswither 每 5 秒摘一次监听器，摘 4 次我方就永久下线 ⇒ 免死/免伤/防清包全哑火，玩家虚空死+背包被清）。 */
    private static final long RESURRECT_WINDOW_MS = 10_000L;
    private static final int RESURRECT_MAX = 2;
    private static final java.util.List<Long> RESURRECT_TIMES =
            java.util.Collections.synchronizedList(new java.util.ArrayList<Long>());
    private static Thread probeThread;

    /** 探针监听器：事件被投递到我们 ⇒ 记时间（这就是“总线还认我们”的直接证据）。 */
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void onProbe(TbProbeEvent e) {
        probeAckMs = TrustedClock.monoMillis();
        // 【修262】防线自证：探针投递达成=常驻心跳打点（每 5 秒必动，冻结即被封）+ 顺带驱动 30s 对账
        GuardPulse.beat(GuardPulse.PROBE_ACK);
        GuardPulse.audit();
    }

    /** 启动探针线程（幂等）。 */
    public static void ensureProbe() {
        try {
            if (probeThread != null) {
                return;
            }
            // 【第32轮修226】先确保本类已被总线认下（探针监听器就在本类里）
            try {
                net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(BusGuard.class);
            } catch (Throwable ignored) {
            }
            synchronized (BusGuard.class) {
                if (probeThread != null) {
                    return;
                }
                probeThread = new Thread(new Runnable() {
                    public void run() {
                        probeLoop();
                    }
                }, "terminalbane-bus-probe");
                probeThread.setDaemon(true);
                probeThread.start();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修267 主攻】直行化自卫：同 BaneBytecodeGuard.WATCHDOG_RUN —— while(flag) 形态免疫 InfiniteLoopInterceptor 直行化。 */
    private static volatile boolean PROBE_RUN = true;

    private static void probeLoop() {
        while (PROBE_RUN) {
            try {
                Thread.sleep(5000L);
                if (TimeStall.isActive()) {
                    probeVerdict = "时序删去中（跳过）";
                    continue;
                }
                long now = TrustedClock.monoMillis();
                probePostedMs = now;
                try {
                    net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(new TbProbeEvent());
                } catch (Throwable t) {
                    Diag.report("BusGuard.probePost", t);
                }
                Thread.sleep(1500L);
                if (probeAckMs >= probePostedMs) {
                    probeVerdict = "正常（探针已被投递）";
                    probeWarmed = true; // 【修249】首次成功投递 = 预热完成，此后才允许判"被摘"
                    if (DEGRADED) {
                        DEGRADED = false;   // 【红队加固④】探针恢复 ⇒ 解除降级（留计数备查）
                        GuardEvents.report("[TerminalBane] 【一级事件·基础设施】总线恢复投递 ⇒ 退出降级状态");
                    }
                    continue;
                }
                if (!probeWarmed) {
                    // 【修249】冷启动预热：probeAckMs 初值 0，第一次 post 后必然"未投递"——
                    // 这不是被摘，是监听器还没在总线上立住 ⇒ 只记状态，不报警、不重注册。
                    probeVerdict = "预热中（等待首次投递确认）";
                    continue;
                }
                probeFails++;
                probeVerdict = "探针未被投递 ⇒ 监听器确实被摘（第 " + probeFails + " 次）";
                // 【修261】告警收敛 + 现场见证 + 风暴升级（治 7 连击刷屏：旧码限速判定前每轮必 warn）
                String witness = pullWitness();
                String head = "[TerminalBane] 【总线探针】监听器**确实被摘**（第 " + probeFails + " 次）"
                        + witness;
                long nw = TrustedClock.monoMillis();
                if (nw - lastPullWarnMs > 30_000L) {
                    lastPullWarnMs = nw;
                    LOG.warn(head + "——⚠️ 疑似有程序在反复拔我们的事件总线（免死/免伤/防清包依赖它），已重新注册。");
                    // 【接手轮 · 2026-10-17 · 红队加固④】把"拔总线"从 WARN 升为**一级事件**：
                    //   计数 + 降级标志 + 台账（带现场）+ 不节流的播报。第 3 次开始每次记，
                    //   因为这不是"某条防线失效"，而是**对手在打我们的基础设施**（免死/免伤/防清包全挂在总线上）。
                    try {
                        long n = INFRA_ALERTS.incrementAndGet();
                        DEGRADED = true;
                        if (n >= 3) {
                            ActionLedger.record("infraBusYank", "第 " + n + " 次｜现场=" + witness);
                            // 【审查 P2-4】按 30 秒时间窗节流播报（原来每次失败都播 ⇒ 刷屏）
                            long nowI = TrustedClock.monoMillis();
                            if (nowI - LAST_INFRA_REPORT.get() > 30_000L) {
                                LAST_INFRA_REPORT.set(nowI);
                                GuardEvents.report("[TerminalBane] 【一级事件·基础设施】事件总线被反复拔（第 "
                                        + n + " 次）⇒ 免死/免伤/防清包处于**降级**状态，已重新注册；对手身份见现场="
                                        + witness);
                            }
                        }
                    } catch (Throwable ignored2) {
                        /* 允许：一级事件本身失败不连累重注册 */
                    }
                    GuardEvents.reportThrottled("busProbe", "【总线探针】监听器被摘（疑似拔线攻击）→ 已重新注册" + witness);
                } else if (probeFails % 5 == 0) {
                    // 风暴升级：5/10/15… 次点名一次"频繁拔线"（中间静默，终局强制归档）
                    LOG.error(head + "——⚠️⚠️ 频繁拔线攻击实锤（拔线者现场见证如上）！");
                }
                // 【修252】限速不限次：10 秒内最多复活 2 次（防误报刷屏），窗口过了就能继续复活。
                long nowMs = TrustedClock.monoMillis();
                boolean overRate;
                synchronized (RESURRECT_TIMES) {
                    RESURRECT_TIMES.add(nowMs);
                    while (!RESURRECT_TIMES.isEmpty() && nowMs - RESURRECT_TIMES.get(0) > RESURRECT_WINDOW_MS) {
                        RESURRECT_TIMES.remove(0);
                    }
                    overRate = RESURRECT_TIMES.size() > RESURRECT_MAX;
                }
                if (overRate) {
                    probeVerdict += "（复活限速中：10 秒 " + RESURRECT_MAX + " 次，窗口过即续）";
                    continue;
                }
                resurrect();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 【修261】被摘现场见证：枚举总线上现存监听者（listeners 表，修242 RenderAudit 实锤同款反射），
     * 点名第三方持有者（非 mc/forge/我方/jdk）——拔线者通常自己还留在总线上，这就是"谁干的"的留证。
     * 通用判据（按来源包名），不针对任何 mod。
     */
    private static String pullWitness() {
        try {
            Object bus = net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            java.lang.reflect.Field f = null;
            for (java.lang.reflect.Field c : bus.getClass().getDeclaredFields()) {
                if ("listeners".equals(c.getName()) && java.util.Map.class.isAssignableFrom(c.getType())) {
                    f = c;
                    break;
                }
            }
            if (f == null) {
                return "｜见证：无 listeners 表";
            }
            f.setAccessible(true);
            java.util.Map<?, ?> map = (java.util.Map<?, ?>) f.get(bus);
            int total = map == null ? 0 : map.size();
            StringBuilder sb = new StringBuilder("｜总线现存监听者 ").append(total).append(" 户，点名第三方：");
            int named = 0;
            if (map != null) {
                for (Object key : map.keySet()) {
                    Class<?> kc = (key instanceof Class) ? (Class<?>) key : key.getClass();
                    String n = kc.getName();
                    if (n.startsWith("net.minecraft") || n.startsWith("net.minecraftforge")
                            || n.startsWith("com.terminalbane") || n.startsWith("java") || n.startsWith("jdk")) {
                        continue;
                    }
                    if (named < 6 && sb.length() < 170) {
                        sb.append(n).append(' ');
                        named++;
                    }
                }
            }
            if (named == 0) {
                sb.append("（无）");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "｜见证失败：" + t.getClass().getSimpleName();
        }
    }

    /** 重新注册核心监听器（净一份）。 */
    public static void resurrect() {
        try {
            for (Class<?> cls : RESURRECT_LIST) {
                try {
                    net.minecraftforge.common.MinecraftForge.EVENT_BUS.unregister(cls);
                } catch (Throwable ignored) {
                }
                try {
                    net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(cls);
                } catch (Throwable ignored) {
                }
            }
            heartbeatS = TrustedClock.monoMillis();
            heartbeatC = TrustedClock.monoMillis();
            // 【修252】**不再自证**：老代码这里把 probeAckMs 设成 now（「作弊自证」——复活失败也会被判成功）。
            // 复活成败交给下一轮探针真实投递来判。
        } catch (Throwable ignored) {
        }
    }

    /** 体检 / 统计一行：区分“卡顿”与“真被摘”。 */
    public static String probeLine() {
        return probeVerdict;
    }
}