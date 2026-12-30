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

    /** 【20261223】回响式全局事件闸门：被摘除的第三方监听累计。 */
    public static final java.util.concurrent.atomic.AtomicLong GLOBAL_LISTENERS_PURGED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【20261226 · 回响拦截豁免】事件闸门/AABB 前缀清理时识别为盟友而保留的监听累计。 */
    public static final java.util.concurrent.atomic.AtomicLong ALLY_LISTENERS_KEPT =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【20261226 · 对手范围事件门】只摘“已交战对手根包”的监听时被摘除的累计。 */
    public static final java.util.concurrent.atomic.AtomicLong SCOPED_LISTENERS_PURGED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.Set<String> SCOPED_REMOVED_LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 已留痕的盟友监听（最多 8 条，避免每 500ms 扫描刷屏）。 */
    private static final java.util.Set<String> ALLY_LISTENERS_LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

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
            // 【20261224】从 20 tick（1s）收紧到 5 tick（250ms）：总线拉锯/监听被摘时更快写回与补挂。
            if (++counter % 5 != 0) {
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
            com.terminalbane.core.InventoryPulseEvents.class,
            // 【CR88d】纯观测监听器也要保活
            EventCancelAudit.class, DatapackTagSentinel.class, CapabilityAudit.class,
            // 【修827】右键假玩家开背包的监听器也要保活
            FakeHolderChest.class, FakeHolderDeathGuard.class,
            // 【20261223】◆02:36 局教训◆：对手只摘监听器不换总线 ⇒ 旧名单外的事件订阅类永久失效。
            //   把 @Mod.EventBusSubscriber 挂在 Forge 总线上的其余类也纳入保活。
            HitAnyEntityEvents.class, SwingStrike.class, SettlementTakeover.class,
            PlayerLifecycleEvents.class, HitchLedger.class,
            com.terminalbane.core.SpawnGuardEvents.class,
            com.terminalbane.core.ReadSurfaceAudit.class,
            com.terminalbane.core.CausalMirror.class,
            com.terminalbane.entity.AnnihilationBeast.class
    };

    /**
     * 【20261223】客户端专用监听类的反射保活名单（避免 core 包在专用服直接链接客户端类）。
     * 这些类只订阅 Forge 总线；被摘后按名字反射重新 register 即可（幂等，不含 ClientEvents）。
     */
    private static final String[] RESURRECT_NAMES = new String[]{
            "com.terminalbane.client.ScreenPurgeEvents",
            "com.terminalbane.client.AnyEntityAttackClient",
            "com.terminalbane.client.HudRescueOverlay",
            "com.terminalbane.client.HeldItemRescueOverlay",
            "com.terminalbane.client.DefenseHudOverlay",
            "com.terminalbane.client.PlayerRendererRestore",
            "com.terminalbane.client.FakeHolderFallbackRender",
            "com.terminalbane.client.ClientReloadEvents",
            "com.terminalbane.client.renderer.BaneTooltipRenderer",
            "com.terminalbane.client.renderer.BaneHoverArc",
            "com.terminalbane.client.SwapOverlay",
            "com.terminalbane.client.HealthBarOverlay",
            "com.terminalbane.client.SuperForceRender"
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
     * <p>为什么必须主动：对手（实测 外部模组mod 的 MyHelper）是**反射拿 listeners 表、把“其它 mod”的监听器全摘**，
     * 而且是在**战斗瞬间**摘 —— 心跳看门狗要等 15 秒才判定、总线探针最快 5 秒，玩家可能已经先死了。
     * 这里改成**每 5 秒直接核对表** ⇒ 摘了立刻补回（补回走公开 register，不需要 Unsafe）。
     *
     * <p>安全：只读表 ＋ 公开 API；读不到字段（Forge 改实现）⇒ 静默返回，不影响任何东西。
     */
    public static synchronized void verifyAndResurrect() {
        try {
            if (!BaneConfig.blockBusSwap) {
                return;
            }
            long now = TrustedClock.monoMillis();
            // 【20261224】5s → 1s：某内容模组 等摘线+总线拉锯时把“被摘窗口”压到 ~1s（按住右键时另有 250ms 自愈）。
            if (now - lastVerifyMs < 1000L) {
                return;
            }
            lastVerifyMs = now;
            Object bus = healthyBus;
            if (bus == null) {
                return;
            }
            // 【20261224】先写回真总线再核表：旧实现总线被换走时会把 RESURRECT_LIST 注册到假总线上。
            if (net.minecraftforge.common.MinecraftForge.EVENT_BUS != bus) {
                restoreBusNow();
            }
            // 【20261224】GuardBus 登记表全量核对（类/实例/lambda；含 SwordEventIntercept 的 12 个监听、
            //   ServerStarted/Stopping 等 lambda、所有经 GuardBus.register 的守卫类）。SwordEventIntercept
            //   首次还会懒注册一次（即使 TerminalBaneMod 未走到新入口）。
            try {
                SwordEventIntercept.ensureRegistered();
            } catch (Throwable t) {
                SilentWatch.note("BusGuard.verify.swordEnsure", t);
            }
            try {
                GuardBus.ensureAllRegistered();
            } catch (Throwable t) {
                SilentWatch.note("BusGuard.verify.guardEnsure", t);
            }
            java.util.Map<?, ?> listeners = listenersOf(bus);
            if (listeners == null) {
                return; // 读不到表（实现变了）⇒ 交给“探针/写回”两条链
            }
            net.minecraftforge.eventbus.api.IEventBus trueBus =
                    (bus instanceof net.minecraftforge.eventbus.api.IEventBus eb)
                            ? eb : net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            try {
                Class<?> ce = Class.forName("com.terminalbane.client.ClientEvents", false,
                        BusGuard.class.getClassLoader());
                java.lang.reflect.Method reb = ce.getMethod("ensureBusRegistration");
                reb.invoke(null);
            } catch (Throwable ignored) {
                /* 专用服或客户端类不可用；服务端监听器仍继续补回 */
            }
            for (int i = 0; i < RESURRECT_LIST.length; i++) {
                Class<?> cls = RESURRECT_LIST[i];
                if (cls == null || containsListener(listeners, cls)) {
                    continue;
                }
                try {
                    trueBus.register(cls);
                    notePulled(cls.getSimpleName());   // 【P0-2026-10-30】留"被摘"证据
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
            // 【20261223】客户端/反射名单：缺了才补（不 unregister，避免打断正在派发的监听器）
            for (int i = 0; i < RESURRECT_NAMES.length; i++) {
                try {
                    Class<?> cls = Class.forName(RESURRECT_NAMES[i], false, BusGuard.class.getClassLoader());
                    if (cls == null || containsListener(listeners, cls)) {
                        continue;
                    }
                    trueBus.register(cls);
                    notePulled(cls.getSimpleName());
                    int n = REVIVE322.incrementAndGet();
                    LOG.warn("[TerminalBane] [修322 总线保活] 我方监听器 {} 已从总线表消失 ⇒ 已当场补回（第 {} 次）",
                            cls.getSimpleName(), n);
                    GuardEvents.reportThrottled("revive322:" + cls.getName(),
                            "[修322 总线保活] 补回被摘监听器：" + cls.getSimpleName());
                } catch (Throwable ignored) {
                    /* 允许：类不在本环境/已卸载/注册失败，继续下一个 */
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
    /**
     * 【P0-2026-10-30 实机】本局总线被拔后客户端 tick 直接停摆 292 秒，
     * 而 `修466` 把这件事当成"总线被换"，52 次救援全打空。
     * 这里补一条**可判定的**证据：监听器表被摘时记谁被摘了多少次、最近一次是谁摘的。
     */
    private static final java.util.concurrent.atomic.AtomicLong PULLED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String pulledDetail = "无";

    /** 记一次"我方监听器被摘"。 */
    public static void notePulled(String what) {
        try {
            long n = PULLED.incrementAndGet();
            pulledDetail = what + "（第 " + n + " 次，t=" + System.currentTimeMillis() + "）";
        } catch (Throwable ignored) {
            /* 允许：记账失败不影响救援 */
        }
    }

    /** 被摘次数（自证行用）。 */
    public static long pulledCount() {
        return PULLED.get();
    }

    /** 被摘详情（自证行用）。 */
    public static String pulledLine() {
        return "摘线=" + PULLED.get() + "（" + pulledDetail + "）";
    }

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

    /**
     * 【修1037】立即把事件总线写回真总线（对手每 tick 换 ChaosEventBus 时用）。
     *
     * <p>只做一次引用比较 + 一次静态字段写；不注册监听器、不迭代任何表（因此不会被 ModLauncher
     * 的 launch plugin transformer 集合竞态咬到）。失败静默（没有真总线记录/字段拿不到）。
     */
    public static boolean restoreBusNow() {
        try {
            Object healthy = healthyBus;
            Object current = net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            if (healthy == null || current == healthy) {
                return false;
            }
            java.lang.reflect.Field field = net.minecraftforge.common.MinecraftForge.class.getDeclaredField("EVENT_BUS");
            if (UnsafeKit.setStaticFinal(field, healthy)) {
                BUS_SWAPS.incrementAndGet();
                // 【20261224】总线被对手逐 tick 换走时，旧实现每次都 WARN+report ⇒ 日志洪峰。
                //   现在 2 秒一条并带上抑制次数；恢复动作本身仍每次执行，不降频。
                long now = TrustedClock.monoMillis();
                if (now - lastRestoreLogMs >= 2000L) {
                    long sup = RESTORE_SUPPRESSED.getAndSet(0L);
                    lastRestoreLogMs = now;
                    LOG.warn("[TerminalBane] [修1037] 事件总线被替换（当前={}）⇒ 已立即写回真总线（近 2 秒内另抑制 {} 次）",
                            current.getClass().getName(), sup);
                    GuardEvents.reportThrottled("busRestore1037",
                            "[修1037] 事件总线被 " + current.getClass().getName() + " 替换 ⇒ 已写回真总线"
                                    + (sup > 0L ? "（近 2 秒另抑制 " + sup + " 次）" : ""));
                } else {
                    RESTORE_SUPPRESSED.incrementAndGet();
                }
                return true;
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("BusGuard.restoreBusNow", t);
            return false;
        }
    }

    /** 【20261224】restoreBusNow 的日志抑制计数（恢复动作不抑制）。 */
    private static volatile long lastRestoreLogMs;
    private static final java.util.concurrent.atomic.AtomicLong RESTORE_SUPPRESSED =
            new java.util.concurrent.atomic.AtomicLong();

    // ------------------------------------------------------------------ 【P0-2】通用中和支撑

    /** 当前是否被换成了非真总线。 */
    public static boolean isBusSwapped() {
        try {
            return healthyBus != null && net.minecraftforge.common.MinecraftForge.EVENT_BUS != healthyBus;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 当前 EVENT_BUS（可能已被第三方替换）。 */
    public static Object currentBus() {
        try {
            return net.minecraftforge.common.MinecraftForge.EVENT_BUS;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 第一次记住的真总线。 */
    public static Object healthyBus() {
        return healthyBus;
    }

    /** 【P0-2】按来源包名摘除已中和目标的监听器（先替换表项，不改正在遍历的 List）。 */
    public static final java.util.concurrent.atomic.AtomicLong LISTENERS_PURGED =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * 摘除某模块在本进程事件总线里的监听器。
     * <p>若当前总线已被换掉，当前（自定义）总线所有同模块监听器都摘；真总线仅摘 Tick/Render/Gui/Boss
     * 相关事件表项（够阻断自愈/重画，不扩大伤害面）。
     */
    public static int purgeListenersFrom(String packagePrefix, boolean healthyTickRenderOnly) {
        int removed = 0;
        try {
            if (packagePrefix == null || packagePrefix.isEmpty()) {
                return 0;
            }
            Object cur = net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            if (cur != null) {
                removed += purgeListenersOn(cur, packagePrefix, cur == healthyBus && healthyTickRenderOnly);
            }
            if (healthyBus != null && healthyBus != cur) {
                removed += purgeListenersOn(healthyBus, packagePrefix, healthyTickRenderOnly);
            }
            if (removed > 0) {
                LISTENERS_PURGED.addAndGet(removed);
            }
        } catch (Throwable t) {
            SilentWatch.note("BusGuard.purgeListenersFrom", t);
        }
        return removed;
    }

    private static int purgeListenersOn(Object bus, String packagePrefix, boolean onlyTickRender) {
        int removed = 0;
        try {
            java.util.Map<?, ?> map = listenersOf(bus);
            if (map == null) {
                return 0;
            }
            java.util.List<java.util.Map.Entry<?, ?>> entries =
                    new java.util.ArrayList<java.util.Map.Entry<?, ?>>();
            try {
                for (java.util.Map.Entry<?, ?> en : map.entrySet()) {
                    if (en != null) {
                        entries.add(en);
                    }
                }
            } catch (Throwable t) {
                return 0;
            }
            for (java.util.Map.Entry<?, ?> en : entries) {
                try {
                    Object key = en.getKey();
                    if (onlyTickRender && !isTickRenderKey(key)) {
                        continue;
                    }
                    Object val = en.getValue();
                    if (!(val instanceof java.util.List<?> list) || list.isEmpty()) {
                        continue;
                    }
                    java.util.List<Object> kept = new java.util.ArrayList<Object>(list.size());
                    boolean changed = false;
                    for (Object l : new java.util.ArrayList<Object>(list)) {
                        if (l != null && listenerFromModule(l, packagePrefix)) {
                            changed = true;
                            removed++;
                        } else if (l != null) {
                            kept.add(l);
                        }
                    }
                    if (changed) {
                        try {
                            @SuppressWarnings("unchecked")
                            java.util.Map<Object, Object> raw = (java.util.Map<Object, Object>) map;
                            raw.put(key, kept);
                        } catch (Throwable ignored) {
                            // 表项不可写时退回普通 remove（仍可能被旧 List 引用，至少不再新增投递）
                            try {
                                @SuppressWarnings("unchecked")
                                java.util.Map<Object, Object> raw = (java.util.Map<Object, Object>) map;
                                raw.remove(key);
                            } catch (Throwable ignored2) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BusGuard.purgeListenersOn", t);
        }
        return removed;
    }

    /**
     * 【20261223 · 回响物语对等】全局事件闸门：摘除真总线上所有**非框架/非我方**的监听器。
     * <p>判据与回响的 {@code ASMEventHandler} 事件闸门等价（它按 handler 类名前缀区分第一方/第三方）：
     * 我方用 {@code listenerName()}/ASMEventHandler 的 readable/handler 字段解析订阅方类名，
     * 只保留 JDK/MC/Forge/ModLauncher/渲染库/我方/FCL 前缀；其余（其它 mod）全部摘掉。
     * <p>默认关，只有 {@link BaneConfig#echoGlobalEventGate} 开启时才由 {@code EchoSwitches} 调用；
     * 会连用户其它内容 mod 的事件一起跳（与回响的全局事件闸门副作用相同）。
     */
    public static int purgeThirdPartyListeners() {
        int removed = 0;
        try {
            Object cur = net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            if (cur != null) {
                removed += purgeThirdPartyOn(cur);
            }
            if (healthyBus != null && healthyBus != cur) {
                removed += purgeThirdPartyOn(healthyBus);
            }
            if (removed > 0) {
                GLOBAL_LISTENERS_PURGED.addAndGet(removed);
            }
        } catch (Throwable t) {
            SilentWatch.note("BusGuard.purgeThirdPartyListeners", t);
        }
        return removed;
    }

    /**
     * 【20261226】**对手范围事件门（默认档）**：只摘除“已交战对手根包”的第三方监听，保留盟友/引擎/未交战模组。
     *
     * <p>与 {@link #purgeThirdPartyListeners()} 的区别：不再一刀切摘掉所有第三方监听。对手根包来自
     * {@link OpponentLedger}（玩家实际处决过的类自动学习）——打过的对手才摘，避免 某状态模组QueryBridge 式的
     * 基础设施误伤与用户显式放行命名空间的误伤。真正的目标事件拦截仍由 {@code SwordEventIntercept} 的 12 类
     * 事件监听（按目标）负责；本方法只是清理对手的事件旁路（自建 tick/heal/bossbar 等）。
     */
    public static int purgeOpponentListeners() {
        int removed = 0;
        try {
            Object cur = net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            if (cur != null) {
                removed += purgeOpponentOn(cur);
            }
            if (healthyBus != null && healthyBus != cur) {
                removed += purgeOpponentOn(healthyBus);
            }
        } catch (Throwable t) {
            SilentWatch.note("BusGuard.purgeOpponentListeners", t);
        }
        return removed;
    }

    private static int purgeOpponentOn(Object bus) {
        int removed = 0;
        try {
            java.util.Map<?, ?> map = listenersOf(bus);
            if (map == null) {
                return 0;
            }
            java.util.List<java.util.Map.Entry<?, ?>> entries = new java.util.ArrayList<java.util.Map.Entry<?, ?>>();
            for (java.util.Map.Entry<?, ?> en : map.entrySet()) {
                if (en != null) {
                    entries.add(en);
                }
            }
            for (java.util.Map.Entry<?, ?> en : entries) {
                try {
                    Object val = en.getValue();
                    if (!(val instanceof java.util.List<?> list) || list.isEmpty()) {
                        continue;
                    }
                    boolean changed = false;
                    for (Object l : list) {
                        if (l != null && shouldRemoveInScopedMode(l)) {
                            changed = true;
                            break;
                        }
                    }
                    if (!changed) {
                        continue;
                    }
                    java.util.List<Object> kept = new java.util.ArrayList<Object>(list.size());
                    for (Object l : list) {
                        if (l == null) {
                            continue;
                        }
                        if (shouldRemoveInScopedMode(l)) {
                            removed++;
                            SCOPED_LISTENERS_PURGED.incrementAndGet();
                            noteScopedRemoved(l);
                        } else {
                            kept.add(l);
                        }
                    }
                    try {
                        @SuppressWarnings("unchecked")
                        java.util.Map<Object, Object> raw = (java.util.Map<Object, Object>) map;
                        raw.put(en.getKey(), kept);
                    } catch (Throwable ignored) {
                        /* 允许：总线表结构不可写时下次再试 */
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个监听项失败不影响其余 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BusGuard.purgeOpponentOn", t);
        }
        return removed;
    }

    /** 保留第一方/盟友/包装器/判不出来源者；只有明确落在已交战对手根包里的才摘。 */
    private static boolean shouldRemoveInScopedMode(Object l) {
        try {
            if (l == null || isFirstPartyListener(l)) {
                return false;
            }
            String owner = ownerOfListener(l);
            if (owner == null || owner.isEmpty() || isWrapperOwner(owner)) {
                return false;
            }
            return OpponentLedger.ownerIsOpponent(owner);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String ownerOfListener(Object l) {
        try {
            String owner = null;
            try {
                java.lang.reflect.Method m = l.getClass().getMethod("listenerName");
                Object n = m.invoke(l);
                owner = parseSubscriber(n instanceof String ? (String) n : null);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            if (owner == null || owner.isEmpty() || isWrapperOwner(owner)) {
                String inner = firstCapturedClass(l, 0,
                        java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>()));
                if (inner != null) {
                    owner = inner;
                }
            }
            if (owner == null || owner.isEmpty()) {
                owner = l.getClass().getName();
            }
            return owner;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void noteScopedRemoved(Object listener) {
        try {
            String owner = ownerOfListener(listener);
            if (owner != null && SCOPED_REMOVED_LOGGED.size() < 8 && SCOPED_REMOVED_LOGGED.add(owner)) {
                LOG.info("[20261226 对手范围事件门] 已摘除已交战对手监听：{}（累计 {} 个；盟友/未交战模组保留）",
                        owner, Long.valueOf(SCOPED_LISTENERS_PURGED.get()));
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /**
     * 【20261224 性能】监听器判类缓存（弱键）：`echoGlobalEventGate` 每 500ms 扫一次整个总线表，
     * 旧实现每次都对所有监听器（含 ASMEventHandler 包装）重跑 `getMethod("listenerName")` +
     * 字段反射 `firstCapturedClass`。本局实测 `Echo:BusGate` 1.9–2.6s/分钟、单次峰值 235ms。
     * 判类只取决于监听器对象本身，缓存后稳态扫描只做一次查表。
     */
    private static final java.util.Map<Object, Boolean> FIRST_PARTY_CACHE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, Boolean>());

    private static int purgeThirdPartyOn(Object bus) {
        int removed = 0;
        try {
            java.util.Map<?, ?> map = listenersOf(bus);
            if (map == null) {
                return 0;
            }
            java.util.List<java.util.Map.Entry<?, ?>> entries = new java.util.ArrayList<java.util.Map.Entry<?, ?>>();
            for (java.util.Map.Entry<?, ?> en : map.entrySet()) {
                if (en != null) {
                    entries.add(en);
                }
            }
            for (java.util.Map.Entry<?, ?> en : entries) {
                try {
                    Object val = en.getValue();
                    if (!(val instanceof java.util.List<?> list) || list.isEmpty()) {
                        continue;
                    }
                    // 【20261224 性能】先只读判断有没有第三方监听器；没有就不分配 kept 副本、不写表。
                    boolean changed = false;
                    for (Object l : list) {
                        if (l == null || !isFirstPartyListener(l)) {
                            changed = true;
                            break;
                        }
                    }
                    if (!changed) {
                        continue;
                    }
                    java.util.List<Object> kept = new java.util.ArrayList<Object>(list.size());
                    for (Object l : list) {
                        if (l == null) {
                            continue;
                        }
                        if (isFirstPartyListener(l)) {
                            kept.add(l);
                        } else {
                            removed++;
                        }
                    }
                    try {
                        @SuppressWarnings("unchecked")
                        java.util.Map<Object, Object> raw = (java.util.Map<Object, Object>) map;
                        raw.put(en.getKey(), kept);
                    } catch (Throwable ignored) {
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BusGuard.purgeThirdPartyOn", t);
        }
        return removed;
    }

    private static boolean isFirstPartyListener(Object l) {
        try {
            Boolean cached = null;
            try {
                cached = FIRST_PARTY_CACHE.get(l);
            } catch (Throwable ignored) {
            }
            if (cached != null) {
                return cached.booleanValue();
            }
            boolean result = isFirstPartyListenerUncached(l);
            try {
                if (FIRST_PARTY_CACHE.size() > 4096) {
                    FIRST_PARTY_CACHE.clear();
                }
                FIRST_PARTY_CACHE.put(l, Boolean.valueOf(result));
            } catch (Throwable ignored) {
            }
            return result;
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean isFirstPartyListenerUncached(Object l) {
        try {
            String owner = null;
            try {
                java.lang.reflect.Method m = l.getClass().getMethod("listenerName");
                Object n = m.invoke(l);
                owner = parseSubscriber(n instanceof String ? (String) n : null);
            } catch (Throwable ignored) {
            }
            if (owner == null || owner.isEmpty() || isWrapperOwner(owner)) {
                String inner = firstCapturedClass(l, 0,
                        java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>()));
                if (inner != null) {
                    owner = inner;
                }
            }
            if (owner == null || owner.isEmpty()) {
                owner = l.getClass().getName();
            }
            if (isWrapperOwner(owner)) {
                return true;   // 判不出订阅方（事件总线内部包装）：保守放行，交给其它闸门
            }
            // 【20261226 · 回响拦截豁免】用户显式放行的命名空间监听永不被全局事件闸门摘除；
            //   留痕/计数进 ALLY_LISTENERS_KEPT，便于下一局日志确认豁免真的生效。
            if (AllyMods.isAlly(owner)) {
                noteAllyListenerKept(owner);
                return true;
            }
            return isFirstPartyModule(owner);
        } catch (Throwable t) {
            return true;
        }
    }

    private static String parseSubscriber(String readable) {
        try {
            if (readable == null) {
                return null;
            }
            String t = readable.trim();
            if (t.startsWith("ASM:")) {
                t = t.substring(4).trim();
            }
            int sp = t.indexOf(' ');
            if (sp > 0) {
                t = t.substring(0, sp);
            }
            return t.isEmpty() ? null : t;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isWrapperOwner(String owner) {
        return owner == null
                || owner.startsWith("net.minecraftforge.eventbus.")
                || owner.startsWith("java.lang.invoke.")
                || owner.startsWith("jdk.internal.");
    }

    /** 【20261226】盟友监听被保留的计数 + 前 8 个不同订阅方的留痕（避免每 500ms 刷屏）。 */
    private static void noteAllyListenerKept(String owner) {
        try {
            ALLY_LISTENERS_KEPT.incrementAndGet();
            if (owner != null && !owner.isEmpty()
                    && ALLY_LISTENERS_LOGGED.size() < 8 && ALLY_LISTENERS_LOGGED.add(owner)) {
                LOG.info("[修662 盟友名单] 回响事件闸门放过盟友监听：{}（保持注册；累计保留 {} 次）",
                        owner, Long.valueOf(ALLY_LISTENERS_KEPT.get()));
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isFirstPartyModule(String n) {
        if (n == null || n.isEmpty()) {
            return true;
        }
        int li = n.indexOf("$$Lambda");   // 第三方 lambda 监听器：类名以订阅方类为前缀
        if (li > 0) {
            n = n.substring(0, li);
        }
        // 【20261226 · 回响拦截豁免】用户显式放行的命名空间不是第三方：
        //   “回响式全局事件闸门”只摘敌方监听，盟友监听必须保持注册。
        if (AllyMods.isAlly(n)) {
            noteAllyListenerKept(n);
            return true;
        }
        return n.startsWith("net.minecraft.") || n.startsWith("net.minecraftforge.")
                || n.startsWith("cpw.mods.") || n.startsWith("com.mojang.")
                || n.startsWith("com.terminalbane.") || n.startsWith("com.tungsten.")
                || n.startsWith("org.spongepowered.") || n.startsWith("io.netty.")
                || n.startsWith("org.lwjgl.") || n.startsWith("com.google.")
                || n.startsWith("org.apache.") || n.startsWith("org.slf4j.")
                || n.startsWith("java.") || n.startsWith("javax.")
                || n.startsWith("jdk.") || n.startsWith("sun.")
                || n.startsWith("it.unimi.") || n.startsWith("org.joml.")
                || n.startsWith("org.objectweb.") || n.startsWith("com.electronwill.")
                || n.startsWith("org.jetbrains.") || n.startsWith("kotlin.");
    }

    /** 沿监听器对象的非静态字段（≤2 层）找第一个非框架/非事件总线内部类（ASMEventHandler.handler / lambda arg$N）。 */
    private static String firstCapturedClass(Object o, int depth, java.util.Set<Object> visited) {
        try {
            if (o == null || depth > 2 || !visited.add(o)) {
                return null;
            }
            String cn = o.getClass().getName();
            if (!isWrapperOwner(cn) && !isFirstPartyModule(cn)) {
                return cn;
            }
            for (Class<?> k = o.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                            || f.getType().isPrimitive()) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object v = f.get(o);
                        if (v == null) {
                            continue;
                        }
                        String vn = v.getClass().getName();
                        if (!isWrapperOwner(vn) && !isFirstPartyModule(vn)) {
                            return vn;
                        }
                        if (!(v instanceof String) && depth < 2) {
                            String deep = firstCapturedClass(v, depth + 1, visited);
                            if (deep != null) {
                                return deep;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isTickRenderKey(Object key) {
        try {
            String n = key instanceof Class<?> k ? k.getName() : String.valueOf(key);
            String l = n.toLowerCase(java.util.Locale.ROOT);
            return l.contains("render") || l.contains("tick") || l.contains("gui") || l.contains("boss");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean listenerFromModule(Object listener, String prefix) {
        try {
            if (listener == null) {
                return false;
            }
            String cn = listener.getClass().getName();
            // 【20261226 · 回响拦截豁免】按来源包名清理时也不得误摘盟友监听。
            if (AllyMods.isAlly(cn)) {
                noteAllyListenerKept(cn);
                return false;
            }
            if (cn.equals(prefix) || cn.startsWith(prefix + ".")) {
                return true;
            }
            try {
                java.lang.reflect.Method m = listener.getClass().getMethod("listenerName");
                Object n = m.invoke(listener);
                if (n instanceof String s) {
                    String owner = parseSubscriber(s);
                    if (owner != null && AllyMods.isAlly(owner)) {
                        noteAllyListenerKept(owner);
                        return false;
                    }
                    if (s.equals(prefix) || s.startsWith(prefix + ".") || s.contains(prefix)) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
            return objectReferencesModule(listener, prefix, 0,
                    java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>()));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean objectReferencesModule(Object o, String prefix, int depth,
                                                  java.util.Set<Object> visited) {
        if (o == null || depth > 2 || !visited.add(o)) {
            return false;
        }
        String cn = o.getClass().getName();
        if (cn.equals(prefix) || cn.startsWith(prefix + ".")) {
            return true;
        }
        if (cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("jdk.")
                || cn.startsWith("sun.") || cn.startsWith("it.unimi.") || cn.startsWith("org.slf4j.")
                || cn.startsWith("com.google.") || cn.startsWith("org.apache.")) {
            return false;
        }
        for (Class<?> k = o.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            java.lang.reflect.Field[] fs;
            try {
                fs = k.getDeclaredFields();
            } catch (Throwable t) {
                continue;
            }
            for (java.lang.reflect.Field f : fs) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(o);
                    if (v != null && objectReferencesModule(v, prefix, depth + 1, visited)) {
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    /** 【修322】沿类链找 {@code listeners} 字段（只读）。 */
    /** 反射读 {@code EventBus.listeners}（包级可见，供 {@link ListenerReaper} 复用）。 */
    static java.util.Map<?, ?> listenersOf(Object bus) {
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
            if (ClientPause.paused()) {
                return;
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
     * （外部模组 每 5 秒摘一次监听器，摘 4 次我方就永久下线 ⇒ 免死/免伤/防清包全哑火，玩家虚空死+背包被清）。 */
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
                // 【20261223】探针线程（不经过事件总线）每轮主动核对监听器表；
                //   不再依赖 BusGuard.tick 的服务器事件链——那条链本身被摘时正是最需要补挂的时候。
                try {
                    verifyAndResurrectNow();
                } catch (Throwable ignored) {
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

    /**
     * 【20261224】重新注册核心监听器。
     * <p>改进：①先把真总线写回；②只补“真总线 listeners 表里缺失”的类（旧实现无条件 unregister+register，
     * 在对手高频摘线时既慢又可能把刚恢复的监听再卸一遍）；③补 GuardBus 登记表的 lambda/类/实例
     * （SwordEventIntercept 的 12 个监听、ServerStarted/Stopping 等）；④保留客户端强重挂。
     * 不再伪造 probeAckMs（复活成败仍交给下一轮探针真实投递）。
     */
    public static void resurrect() {
        try {
            restoreBusNow();
            Object hb = healthyBus;
            net.minecraftforge.eventbus.api.IEventBus bus =
                    (hb instanceof net.minecraftforge.eventbus.api.IEventBus eb)
                            ? eb : net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            java.util.Map<?, ?> listeners = listenersOf(hb != null ? hb : bus);
            boolean known = listeners != null;
            for (Class<?> cls : RESURRECT_LIST) {
                try {
                    if (cls == null || (known && containsListener(listeners, cls))) {
                        continue;
                    }
                    bus.register(cls);
                } catch (Throwable ignored) {
                }
            }
            // 【20261223】客户端监听类 + ClientEvents 也补挂（旧实现只补 RESURRECT_LIST，
            //   ClientEvents 不在其中 ⇒ 监听器被摘后客户端 tick 永久停摆）
            for (int i = 0; i < RESURRECT_NAMES.length; i++) {
                try {
                    Class<?> cls = Class.forName(RESURRECT_NAMES[i], false, BusGuard.class.getClassLoader());
                    if (cls == null || (known && containsListener(listeners, cls))) {
                        continue;
                    }
                    bus.register(cls);
                } catch (Throwable ignored) {
                }
            }
            try {
                SwordEventIntercept.ensureRegistered();
            } catch (Throwable ignored) {
            }
            try {
                GuardBus.ensureAllRegistered();
            } catch (Throwable ignored) {
            }
            try {
                Class<?> ce = Class.forName("com.terminalbane.client.ClientEvents", false,
                        BusGuard.class.getClassLoader());
                ce.getMethod("forceBusRegistration").invoke(null);
            } catch (Throwable ignored) {
                /* 允许：专用服或客户端类不可用 */
            }
            try {
                Class<?> ci = Class.forName("com.terminalbane.client.ClientInit", false,
                        BusGuard.class.getClassLoader());
                ci.getMethod("forceRebindBusListeners").invoke(null);
            } catch (Throwable ignored) {
                /* 允许：专用服或客户端类不可用 */
            }
        } catch (Throwable ignored) {
        }
    }

    /** 体检 / 统计一行：区分“卡顿”与“真被摘”。 */
    public static String probeLine() {
        return probeVerdict;
    }
}