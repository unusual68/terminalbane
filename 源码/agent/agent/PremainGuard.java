package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修462 · 取长补短之一：premain 保住 + 分级自愈阶梯（学它的 {@code PremainEater})】。
 *
 * <p>对手实证（解析结论）：「外部模组」有 {@code PremainEater.eatOnce} —— 它在**进场阶段**就把第三方
 * 的 premain/agent 吃掉。落到我们身上有两种结果：①我们的 agent 根本没挂上（那我们连日志都没有，无从自救）；
 * ②**挂上了但启动尾段被打断**（transformer 注册了、各种守卫却没起全）—— 这才是我们能打的那一半。
 *
 * <p>本类做两件事：
 * <ol>
 *   <li><b>尾段哨兵</b>：premain 走到最后会 {@link #markTail()}；<b>90s 内没见到尾标</b> ⇒ 台账
 *       「启动尾段未完成 ⇒ 疑被 PremainEater 打断」，并调 {@code TBAgent.startSideGuards(...)}
 *       **把这一整段补做一遍**（所有 start 都是幂等的）；</li>
 *   <li><b>分级自愈阶梯</b>（发现"我们的 transformer 掉线"时按级升级，每级都留证）：
 *       <ul>
 *         <li>L1：{@code TransformerEvictor.ensureLast} 重挂并排到末位；</li>
 *         <li>L2：{@code ServiceWatch.repair} 把原版类上的桥/改写重铺；</li>
 *         <li>L3：{@code KeepAlive.tick} 自身字节自愈 + 线程存活核对；</li>
 *         <li>L4：{@code SelfAttach.install} 用 attach API **把本 agent 再挂一次**（召回通道）；
 *             若 attach 不可用/被禁 ⇒ 台账点名（诚实边界，不假装成功）。</li>
 *       </ul></li>
 * </ol>
 */
public final class PremainGuard {

    /** 尾段缺失次数。 */
    public static final AtomicLong TAIL_MISSING = new AtomicLong();
    /** 补做成功次数。 */
    public static final AtomicLong REPAIRED = new AtomicLong();
    /** 阶梯触发次数（按级统计，字符串台账）。 */
    public static final AtomicLong L1 = new AtomicLong();
    public static final AtomicLong L2 = new AtomicLong();
    public static final AtomicLong L3 = new AtomicLong();
    public static final AtomicLong L4 = new AtomicLong();

    private static final long TICK_MS = 30000L;
    private static final long TAIL_DEADLINE_MS = 90000L;
    private static final long HEAL_COOLDOWN_MS = 300000L;
    /** 【2026-12-16】最后一次 L2（原版类整批重铺）的墙钟毫秒。 */
    private static volatile long LAST_L2_MS = 0L;

    private static volatile boolean tailDone = false;
    private static volatile long tailMs = 0L;
    private static volatile long lastHealMs = 0L;
    private static volatile long lastMissSeen = -1L;
    private static volatile boolean missed = false;

    private PremainGuard() {
    }

    /** premain 尾段抵达（由 TBAgent 在最后调用）。 */
    public static void markTail() {
        tailDone = true;
        tailMs = System.currentTimeMillis();
        if (missed) {
            AgentLog.info("[修462 premain哨兵] 尾标已抵达（此前曾判定缺失，现已补齐）");
        }
    }

    public static void start(final Instrumentation inst, final AgentConfig cfg) {
        ThreadGuard.runLoop("premainguard", new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(TICK_MS);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    try {
                        tick(inst, cfg);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        AgentLog.info("[修462 premain哨兵] 已接线（尾段哨兵 + 四级自愈阶梯，每 30s）");
    }

    private static void tick(Instrumentation inst, AgentConfig cfg) {
        long now = System.currentTimeMillis();
        // ---- ① 尾段哨兵
        long boot = BootLedger.bootMs();
        if (!tailDone && !missed && boot > 0 && now - boot > TAIL_DEADLINE_MS) {
            missed = true;
            TAIL_MISSING.incrementAndGet();
            AgentLog.warn("[修462 premain哨兵] 启动尾段在 " + (TAIL_DEADLINE_MS / 1000L)
                    + "s 内未抵达 ⇒ 疑被 PremainEater 打断（transformer 可能已注册、但守卫没起全）；正在补做整段");
            try {
                TBAgent.startSideGuards(inst, cfg);
                REPAIRED.incrementAndGet();
                AgentLog.info("[修462 premain哨兵] 补做完成（各 start 幂等）；累计补做 " + REPAIRED.get() + " 次");
            } catch (Throwable t) {
                AgentLog.warn("[修462 premain哨兵] 补做失败：" + t);
            }
        }
        // ---- ② 分级自愈阶梯（触发条件：哨兵未命中次数在增长）
        long miss = Heartbeat.selfMiss.get();
        if (lastMissSeen < 0) {
            lastMissSeen = miss;
            return;
        }
        if (miss > lastMissSeen && now - lastHealMs > HEAL_COOLDOWN_MS) {
            lastHealMs = now;
            lastMissSeen = miss;
            healLadder(inst, cfg, miss);
        } else {
            lastMissSeen = miss;
        }
    }

    private static void healLadder(Instrumentation inst, AgentConfig cfg, long missSeen) {
        AgentLog.warn("[修462 阶梯自愈] 检测到我方 transformer 掉线（selfMiss=" + missSeen + "）⇒ 由 L1 逐级升级");
        try {
            TransformerEvictor.ensureLast(inst, TBAgent.proxyTransformer());
            L1.incrementAndGet();
            AgentLog.info("[修462 阶梯自愈] L1 完成：已重挂我方 transformer 并排到末位");
        } catch (Throwable t) {
            AgentLog.warn("[修462 阶梯自愈] L1 失败：" + t);
        }
        try {
            // 【2026-12-16】120s 内最多重铺一次：selfMiss 增长一次就重铺 43 个原版类会把游戏拖死
            //   （12-16 局：21s 级停顿与 L2 的 43 类整批同刻；L1 已重挂 transformer，重铺不必每次做）。
            long nowL2 = System.currentTimeMillis();
            if (TBAgent.gameReadyConfirmed()) {
                // 【20261225 第二轮 · 通用安全闸】就绪后不做 L2 整批重转：曾把 ClientPacketListener 等
                //   第三方 Mixin 宿主重转后打崩（客户端包处理全 NPE）。L1 已重挂 transformer，足够覆盖新加载类。
                AgentLog.warn("[修462 阶梯自愈] L2 跳过：游戏已就绪（禁止就绪后整批重转原版类；L1 重挂/增量补课仍生效）");
            } else if (nowL2 - LAST_L2_MS >= 120_000L) {
                LAST_L2_MS = nowL2;
                ServiceWatch.repair("阶梯L2");
                L2.incrementAndGet();
                AgentLog.info("[修462 阶梯自愈] L2 完成：原版类桥/改写已重铺");
            } else {
                AgentLog.info("[修462 阶梯自愈] L2 跳过：120s 内已重铺过（避免反复 retransform 原版类造成长停顿）");
            }
        } catch (Throwable t) {
            AgentLog.warn("[修462 阶梯自愈] L2 失败：" + t);
        }
        try {
            KeepAlive.tick(inst);
            L3.incrementAndGet();
            AgentLog.info("[修462 阶梯自愈] L3 完成：自身字节自愈 + 线程核对");
        } catch (Throwable t) {
            AgentLog.warn("[修462 阶梯自愈] L3 失败：" + t);
        }
        // 【修1024 P2-8】L4 记忆：attach 是**进程级事实**（SelfAttach 只试一次）。已知关闭/不可用时
        //   不再每轮阶梯都打"L4 已尝试"（旧日志会让读者以为一直在尝试、可能快成功）。
        String av = SelfAttach.verdict();
        if (av != null && (av.startsWith("不可用") || av.startsWith("关闭"))) {
            AgentLog.info("[修1024 L4 记忆] attach=" + av + " ⇒ 本轮 L4 跳过（不假装成功、不再白试）");
        } else {
            try {
                SelfAttach.install(cfg);
                L4.incrementAndGet();
                AgentLog.info("[修462 阶梯自愈] L4 已尝试：attach 召回通道（详见 SelfAttach 日志；"
                        + "若该运行时禁 attach，本条会明确说明“不可用”，不假装成功）");
            } catch (Throwable t) {
                AgentLog.warn("[修462 阶梯自愈] L4 异常：" + t);
            }
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "premain哨兵=尾标" + (tailDone ? "齐" : "缺") + "/补" + REPAIRED.get()
                + "｜阶梯=L1:" + L1.get() + ",L2:" + L2.get() + ",L3:" + L3.get() + ",L4:" + L4.get()
                + "｜attach=" + SelfAttach.verdict();
    }
}