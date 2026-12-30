package com.terminalbane.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修738】我方对象 / 实体的「类指针」事后巡检（KlassGuard 的实体面补口）。
 *
 * <p><b>为什么补它（出处：2026-11-17 逆向外部模组 2.6 crk 的实证 + 本轮自查）</b>：
 * 对手模组用 {@code SubClassFactory.killByClassSwap} 直接改写目标对象头里的 klass 指针，把目标换成
 * 运行时生成的「空壳子类」——{@code hurt / die / isRemoved / getHealth} 全部失效，表现为「杀不掉」。
 * 这正是本项目「杀不掉，不是复活」那条铁律要防的形态。
 *
 * <p>我方的现状是**两半**：{@code KillerGuard} 在**调用点**拒绝「我方实体 → 任意克隆」；
 * {@code KlassGuard} 用严格类相等巡检**7 个客户端/玩家槽**。缺口很清楚：
 * <b>我方世界里的实体（湮灭兽 / 持剑神躯 / 剑御 / 假玩家）不在任何巡检面上</b>——
 * 对手若用 native / 反射方式绕过调用点直接换类，我们的守护体变成空壳，没有人会发现。
 *
 * <p><b>判据</b>：登记时记下对象**此刻**的 {@code getClass()}（= 对象头 klass 指针的可观测投影）；
 * 之后每轮比对，严格相等才算正常——{@code instanceof} 对子类恒真，对手模组 1.1 那一课已经吃过（见 KlassGuard）。
 *
 * <p><b>还原的四道闸</b>（与 KlassGuard 同纪律，宁可漏、不可战）：
 * <ol>
 *   <li>只还原「期望类的子类」：{@code expected.isAssignableFrom(actual)}。对象的字段布局原本就是
 *       按 {@code expected} 分配的，回写只会让它变「简单」，不会越界；</li>
 *   <li>每个对象最多 {@value #MAX_RESTORE_PER_OBJECT} 次（不陪对手拉锯）；</li>
 *   <li>总开关由**调用侧传入**（生产 {@code BaneConfig.klassGuardRestore}；关掉 ⇒ 退化为只告警）；</li>
 *   <li>全过程 try/catch：单个对象的判据失败不能中断整轮巡检，更不能打断 tick。</li>
 * </ol>
 *
 * <p><b>停摆电报</b>：{@link #tick(boolean, boolean)} 由 tick 驱动；停摆判定跑在本类**自己的守护线程**
 * （每 2 秒一轮）。tick 驱动被摘/被停时，线程仍会点名「巡检停摆」——这正是本轮逆向里对手模组栽的坑
 * （它的 5 层验证只被一个 {@code if} 消费，删掉这一行整条防线静默归零，见账本 L-220）。
 *
 * <p><b>可测性</b>：本类**不引用任何 Minecraft 类型**（移除判据走反射 {@code isRemoved}），
 * 因此 {@code tests/TestEntityIdentityGuard} 可以在没有游戏类路径的 JVM 里走生产入口做端到端断言。
 */
public final class EntityIdentityGuard {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** 巡检节流：1 秒一轮。代价是 O(登记数) 次 {@code getClass()}，登记数是个位数到几十。 */
    private static final long SWEEP_INTERVAL_MS = 1000L;
    /** 停摆判定：超过这么久没有完成一轮 ⇒ 电报。
     *  <p>取 30 s 而不是 5 s：单机暂停/加载时 tick 本来就会停，阈值太小会把"暂停"报成"停摆"。
     *  真被摘掉调用点时是**永久**不扫，30 s 足够区分。 */
    private static final long STALL_MS = 30_000L;
    /** 停摆电报间隔（防刷屏）。 */
    private static final long STALL_REPORT_MS = 120_000L;
    /** 单个对象最多还原次数（防拉锯）。 */
    private static final int MAX_RESTORE_PER_OBJECT = 2;
    /** 登记表上限（防异常路径无限登记；超了只告警一次，不阻碍主链）。 */
    private static final int MAX_WATCHES = 1024;

    /** 一条登记项。弱引用：对象被回收/移除 ⇒ 自动出表，不需要任何外部注销（防泄漏）。 */
    static final class Watch {
        final WeakReference<Object> ref;
        final Class<?> expected;
        final String tag;
        final String id;
        int restores;

        Watch(Object o, String tag) {
            this.ref = new WeakReference<Object>(o);
            this.expected = o.getClass();
            this.tag = tag;
            this.id = Integer.toHexString(System.identityHashCode(o));
        }
    }

    private static final List<Watch> WATCHES = new CopyOnWriteArrayList<Watch>();
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();
    private static final Map<Class<?>, Method> REMOVED_METHOD = new ConcurrentHashMap<Class<?>, Method>();
    private static final Set<Class<?>> REMOVED_ABSENT = ConcurrentHashMap.newKeySet();

    /** 巡检轮次（自证：证明这条链真的在跑）。 */
    public static final AtomicLong SWEEPS = new AtomicLong();
    /** 检出换类次数。 */
    public static final AtomicLong SWAPPED = new AtomicLong();
    /** 成功还原次数。 */
    public static final AtomicLong RESTORED = new AtomicLong();
    /** 因登记表满而**没被登记**的对象数（自证行可见：>0 就是有实体在裸奔）。 */
    public static final AtomicLong DROPPED = new AtomicLong();

    private static volatile long lastSweepMs;
    /** 最近一次**tick 调用**（与"最近一次扫描"分开：停摆判定看的是它）。 */
    private static volatile long lastTickMs;
    private static volatile long lastStallReportMs;
    private static volatile boolean overflowWarned;
    /** 生产开关快照（{@link #tick(boolean, boolean)} 每 tick 同步）。 */
    private static volatile boolean enabled = true;
    /** 【修740】扫描互斥：客户端/服务端双 tick 链并发时，只允许一条在扫。 */
    private static final java.util.concurrent.atomic.AtomicBoolean SWEEPING =
            new java.util.concurrent.atomic.AtomicBoolean();
    /** 独立守护线程是否已起（只起一次）。 */
    private static volatile boolean watchdogStarted;

    private EntityIdentityGuard() {
    }

    /**
     * 登记一个「我方对象」：记下它**此刻**的类作为期望类。同一实例重复登记是幂等的。
     *
     * @param o   实体 / 玩家 / 任意我方对象（弱引用持有，不延长生命周期）
     * @param tag 人读的位置名（进日志与事件页）
     */
    public static void track(Object o, String tag) {
        if (o == null) {
            return;
        }
        try {
            Class<?> c = o.getClass();
            for (Watch w : WATCHES) {
                if (w.ref.get() == o) {
                    return;                     // 幂等：同一实例只登记一次
                }
            }
            if (WATCHES.size() >= MAX_WATCHES) {
                // 【修739】先清死项再拒：旧实现在满表时**静默**停止登记新实体（新兽从此没人巡检）。
                purgeDead();
                if (WATCHES.size() >= MAX_WATCHES) {
                    DROPPED.incrementAndGet();
                    if (!overflowWarned) {
                        overflowWarned = true;
                        LOG.warn("[TerminalBane] 实体换类巡检登记表已满（{}），后续对象不再登记", MAX_WATCHES);
                    }
                    return;
                }
            }
            WATCHES.add(new Watch(o, tag == null ? c.getSimpleName() : tag));
            // 【修1092】双保险接线：SelfIdentityGuard 原来只有 tick()/line() 被调用、watch() 零调用，
            //   守卫集合永远是空的。这里在登记主巡检的同时喂给它一份——
            //   两套巡检用不同节流（1s / 10s）与不同实现，对手只摘掉其中一套时另一套仍能发现。
            try {
                com.terminalbane.core.SelfIdentityGuard.watch(o, tag);
            } catch (Throwable ignored) {
                /* 允许：第二道登记失败不影响主巡检 */
            }
        } catch (Throwable ignored) {
            /* 允许：登记失败只影响这一个对象，不能连累调用它的实体构造器 */
        }
    }

    /** 注销一个对象（实体移除时调用；不调用也行，下一轮巡检会自己发现）。 */
    public static void forget(Object o) {
        if (o == null) {
            return;
        }
        try {
            for (Watch w : WATCHES) {
                if (w.ref.get() == o) {
                    WATCHES.remove(w);
                    return;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：注销失败由下一轮巡检兜底 */
        }
    }

    /** 服务器/客户端每 tick 驱动；内部 1 秒节流。 */
    public static void tick(boolean enabledFlag, boolean restoreEnabled) {
        enabled = enabledFlag;
        try {
            if (!enabledFlag) {
                return;
            }
            startWatchdogOnce();
            long now = TrustedClock.monoMillis();
            lastTickMs = now;                   // 每 tick 都记：停摆判据看"tick 还在不在"，而不是"扫描节流到没到"
            if (now - lastSweepMs < SWEEP_INTERVAL_MS) {
                return;
            }
            lastSweepMs = now;                  // 先记心跳：即使表为空，「巡检在跑」也要可见
            if (WATCHES.isEmpty()) {
                return;
            }
            sweepNow(restoreEnabled);
        } catch (Throwable ignored) {
            /* 允许：巡检失败不能打断 tick；调用侧还有 SilentWatch 记账 */
        }
    }

    /**
     * 起一条**自己的**守护线程（每 2 秒一轮）：巡检停摆由它电报。
     * <p>为什么不是"另一条 tick 链"：BaneGuard 会被若干单编测试当生产件编译（它们只带桩类），
     * 多一个符号引用就会把测试的 baseline 编译打断；而守护线程还能在"tick 驱动被摘掉"时继续活着点名。
     * 出处：对手模组 2.6 crk 的自检只被一个 if 消费，删掉即静默归零（见账本 L-220）。
     */
    private static void startWatchdogOnce() {
        if (watchdogStarted) {
            return;
        }
        synchronized (EntityIdentityGuard.class) {
            if (watchdogStarted) {
                return;
            }
            watchdogStarted = true;
            try {
                Thread t = new Thread(EntityIdentityGuard::watchdogLoop, "terminalbane-entity-identity-watchdog");
                t.setDaemon(true);
                t.start();
            } catch (Throwable ignored) {
                /* 允许：线程起不来只影响「停摆电报」，不影响巡检本身 */
            }
        }
    }

    private static void watchdogLoop() {
        while (true) {
            try {
                Thread.sleep(2000L);
            } catch (InterruptedException e) {
                return;                     // 被要求收摊：静默退出即可
            }
            try {
                watchdog(TrustedClock.monoMillis());
            } catch (Throwable ignored) {
                /* 允许：单轮电报失败不影响下一轮 */
            }
        }
    }

    /** 停摆判定：超过 {@value #STALL_MS} 没扫过且有登记对象 ⇒ 电报。 */
    private static void watchdog(long nowMs) {
        try {
            if (!enabled) {
                return;
            }
            long last = lastTickMs;
            if (last == 0L || WATCHES.isEmpty()) {
                return;                         // 还没进世界 / 没有登记对象：不算停摆
            }
            // 【修739】暂停/加载时 tick 本来就会停：必须由 tick 源判断"游戏在跑"，否则暂停 30 s 就误报。
            if (!ProbeHeartbeat.tickFresh(nowMs)) {
                return;
            }
            long gap = nowMs - last;
            if (gap <= STALL_MS) {
                return;
            }
            if (nowMs - lastStallReportMs < STALL_REPORT_MS) {
                return;
            }
            lastStallReportMs = nowMs;
            LOG.error("[TerminalBane] 实体换类巡检停摆：最近一轮在 {} ms 前（期望间隔 ≤ {} ms）", gap, SWEEP_INTERVAL_MS);
            GuardEvents.report("类指针守护（实体）**巡检停摆**：" + gap + " ms 未扫（闸还在，但没人跑）");
        } catch (Throwable ignored) {
            /* 允许：停摆电报失败不影响下一轮 */
        }
    }

    /** 自证行片段（进体检页 / 日志）。 */
    /** 【修899 · 车A/B5】实例身份指纹：(UUID → identityHashCode + 类名)。换类/换实例立刻可见。 */
    private static final java.util.Map<java.util.UUID, String> FP =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, String>();
    private static final java.util.concurrent.atomic.AtomicLong FP_CHANGED =
            new java.util.concurrent.atomic.AtomicLong();

    /** 每 tick 对在线玩家校验一次（由 PlayerAnchor 驱动；成本 = 一次 map 查找）。 */
    public static void checkInstance(net.minecraft.server.level.ServerPlayer sp) {
        try {
            if (sp == null) {
                return;
            }
            String now = System.identityHashCode(sp) + "@" + sp.getClass().getName();
            String prev = FP.put(sp.getUUID(), now);
            if (prev != null && !prev.equals(now)) {
                FP_CHANGED.incrementAndGet();
                // 【修966】自家假人/裸靶换类**不进**死亡免疫窗口：
                //   我方主动"降级换类/孪生替换"也走这里，进去就等于自己给自己上 1.5 秒不可死 + 回满血。
                boolean ours966 = com.terminalbane.core.OwnedFakePlayer.isOwnInstance(sp)
                        || FakeHolderSpawner.isOurs(sp)
                        || FakeHolderSpawner.isBareStrict(sp);
                if (ours966) {
                    try {
                        com.terminalbane.core.ClassSwapGuard.noteVoluntarySwap(sp, "旧=" + prev + " 新=" + now);
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                } else {
                    // 【修906】换类/换实例 ⇒ 进入"死亡免疫窗口"（防同 tick 突袭）
                    try {
                        ClassSwapGuard.noteSwap(sp, "旧=" + prev + " 新=" + now);
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                }
                GuardEvents.reportThrottled("instanceChange:" + sp.getUUID(),
                        "[修899 实例身份变化] " + sp.getName().getString()
                                + "｜旧=" + prev + "｜新=" + now
                                + "（疑似换类/换实例，已拒绝沿用旧判据）");
                try {
                    ActionLedger.record("修899 实例身份变化",
                            sp.getName().getString() + " 旧=" + prev + " 新=" + now);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityIdentityGuard.checkInstance", t);
        }
    }

    /** 自证行片段。 */
    public static String instanceLine() {
        return "实例指纹=" + FP.size() + "/变化" + FP_CHANGED.get();
    }

    public static String line() {
        String drop = DROPPED.get() > 0 ? "/丢" + DROPPED.get() : "";
        return "实体换类=扫" + SWEEPS.get() + "/换" + SWAPPED.get()
                + "/还" + RESTORED.get() + "/护" + liveCount() + drop;
    }

    /** 清掉已回收/已移除的登记项（表满时先做这一步，而不是拒绝新对象）。 */
    private static void purgeDead() {
        try {
            for (Watch w : WATCHES) {
                Object o = w.ref.get();
                if (o == null || isRemoved(o)) {
                    WATCHES.remove(w);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：清理失败下一轮巡检还会再清 */
        }
    }

    /** 当前仍在巡检的对象数。 */
    public static int liveCount() {
        int n = 0;
        for (Watch w : WATCHES) {
            if (w.ref.get() != null) {
                n++;
            }
        }
        return n;
    }

    /**
     * 立刻扫一轮（不走时间节流）。返回本轮**发现**的换类数。
     * <p>包级可见：{@code tests/TestEntityIdentityGuard} 走这个生产入口做端到端断言。
     */
    static int sweepNow(boolean restoreEnabled) {
        // 【修740】客户端与服务端各有一条 tick 链，同一 JVM（单机）里会同时扫：
        // 无互斥时 SWAPPED 会翻倍、同一对象会被两次"还原"（第二次空转）、w.restores 也会竞争。
        if (!SWEEPING.compareAndSet(false, true)) {
            return 0;
        }
        try {
            SWEEPS.incrementAndGet();
            int anomalies = 0;
            for (Watch w : WATCHES) {
                Object o = w.ref.get();
                if (o == null) {
                    WATCHES.remove(w);
                    continue;
                }
                try {
                    if (isRemoved(o)) {
                        WATCHES.remove(w);
                        continue;
                    }
                    Class<?> actual = o.getClass();
                    if (actual == w.expected) {
                        continue;
                    }
                    anomalies++;
                    SWAPPED.incrementAndGet();
                    report(w, actual);
                    restore(w, o, actual, restoreEnabled);
                } catch (Throwable ignored) {
                    /* 允许：单个对象的判据失败不能中断整轮巡检 */
                }
            }
            return anomalies;
        } finally {
            SWEEPING.set(false);
        }
    }

    /** 只报一次同形异常（LOG 层），事件页走节流（10 秒）。 */
    private static void report(Watch w, Class<?> actual) {
        String key = w.tag + "|" + w.expected.getName() + "|" + actual.getName();
        if (REPORTED.add(key)) {
            if (REPORTED.size() > 512) {
                REPORTED.clear();
            }
            LOG.warn("[TerminalBane] 实体换类巡检：{}（{}）被换成 {}，应为 {}",
                    w.tag, w.id, actual.getName(), w.expected.getName());
        }
        GuardEvents.reportThrottled("entklass:" + key,
                "类指针守护（实体）：" + w.tag + " 实际类 " + actual.getName()
                        + "（应为 " + w.expected.getName() + "）");
    }

    /** 还原（四道闸见类 javadoc）。 */
    private static void restore(Watch w, Object o, Class<?> actual, boolean restoreEnabled) {
        if (!restoreEnabled || w.restores >= MAX_RESTORE_PER_OBJECT) {
            return;
        }
        if (!w.expected.isAssignableFrom(actual)) {
            return;                             // 不是「期望类的子类」⇒ 结构可能不同，只报不还
        }
        w.restores++;
        boolean ok = KlassPtr.swapRestore(o, w.expected);
        if (ok) {
            RESTORED.incrementAndGet();
        }
        LOG.warn("[TerminalBane] 实体换类还原：{} {} → {}（第 {} 次{}）",
                w.tag, actual.getName(), w.expected.getName(), w.restores, ok ? "成功" : "失败");
        GuardEvents.reportThrottled("entklass-restore:" + w.tag + ":" + w.id,
                "类指针还原（实体）：" + w.tag + " " + actual.getName() + " → " + w.expected.getName()
                        + (ok ? "（第 " + w.restores + " 次）" : "（失败，可能 Unsafe 不可用）"));
    }

    /** 反射判「已移除」：本类不引用 Minecraft 类型，测试 JVM 才能直接加载（见类 javadoc）。 */
    private static boolean isRemoved(Object o) {
        Class<?> c = o.getClass();
        if (REMOVED_ABSENT.contains(c)) {
            return false;
        }
        Method m = REMOVED_METHOD.get(c);
        if (m == null) {
            try {
                // 【20261223-4】运行时是 SRG 名（m_213877_ = isRemoved）；字符串不会被重映射 ⇒ 旧代码在实机恒
                //   NoSuchMethodException ⇒ isRemoved 永远 false（实体移除后监护项不清/判据失效）。两套名都试。
                try {
                    m = c.getMethod("m_213877_");
                } catch (NoSuchMethodException srgMiss) {
                    m = c.getMethod("isRemoved");
                }
            } catch (Throwable t) {
                REMOVED_ABSENT.add(c);
                return false;
            }
            REMOVED_METHOD.put(c, m);
        }
        try {
            Object r = m.invoke(o);
            return r instanceof Boolean && ((Boolean) r);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 测试用：清空登记表与计数器（生产代码不调用）。 */
    static void resetForTest() {
        WATCHES.clear();
        REPORTED.clear();
        REMOVED_METHOD.clear();
        REMOVED_ABSENT.clear();
        SWEEPS.set(0);
        SWAPPED.set(0);
        RESTORED.set(0);
        DROPPED.set(0);
        lastSweepMs = 0L;
        lastTickMs = 0L;
        lastStallReportMs = 0L;
        overflowWarned = false;
    }
}
