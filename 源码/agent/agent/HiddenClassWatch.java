package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225】隐藏类**低频周期兜底扫描**。
 *
 * <p>为什么需要：隐藏类首载**不走 CFLH**（JDK17 的 KlassFactory 对 is_hidden 跳过 ClassFileLoadHook）
 * ⇒ allReturnAuto 打开之后才被 {@code Lookup.defineHiddenClass} 定义出来的隐藏类
 * （例如 某实体模组 后放出来的实体）不会被 BanePipeline 自动处理；只在"打开瞬间"扫一遍已加载类不够。
 *
 * <p>做法：
 * <ul>
 *   <li>后台守护线程每 2s 醒一次，真正每 {@value #INTERVAL_MS}ms 扫一轮；</li>
 *   <li>仅当 {@code allReturnAuto=true} 或 {@code structuralTargets} 非空、且 agent 已就绪时启用；关闭即停；</li>
 *   <li>扫 {@code getAllLoadedClasses}：隐藏类名（/0x、+0x、.0x）按**基类名**匹配
 *       {@link AllReturnAuto#eligible} 或显式目标（structuralTargets / sealClasses / sealTargets）；</li>
 *   <li>用 WeakHashMap 记"已处理过的 Class 身份"，同一隐藏类不反复 unhide/retransform；
 *       失败只记节流日志、加入已处理集合，不循环重试；</li>
 *   <li>每轮最多处理 {@value #PER_ROUND} 个（批大小上限，避免 STW 卡顿）；先 nativeUnhide 再 retransform。</li>
 * </ul>
 */
final class HiddenClassWatch {

    /** 扫描间隔（ms）。 */
    static final long INTERVAL_MS = 3000L;
    /** 每轮最多处理的隐藏类数量。 */
    static final int PER_ROUND = 16;

    private static volatile boolean started = false;
    private static volatile long lastTickMs = 0L;

    private static final Set<Class<?>> HANDLED =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Class<?>, Boolean>()));

    private static final AtomicLong ROUNDS = new AtomicLong();
    private static final AtomicLong PICKED = new AtomicLong();
    private static final AtomicLong OK = new AtomicLong();
    private static final AtomicLong FAIL = new AtomicLong();
    private static final AtomicLong LAMBDA_SKIP = new AtomicLong();
    private static volatile String lastNote = "-";

    private HiddenClassWatch() {
    }

    /** 幂等启动守护线程（TBAgent.startInternal 调用一次）。 */
    static void startOnce() {
        if (started) {
            return;
        }
        synchronized (HiddenClassWatch.class) {
            if (started) {
                return;
            }
            started = true;
        }
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(2000L);
                        } catch (InterruptedException ie) {
                            return;
                        }
                        try {
                            tick();
                        } catch (Throwable th) {
                            AgentLog.count("silent:HiddenClassWatch");
                        }
                    }
                }
            }, "terminalbane-hidden-watch");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
            AgentLog.info("[隐藏类周期扫描] 已启动（每 " + (INTERVAL_MS / 1000L)
                    + "s 一轮；仅 allReturnAuto=true 或 structuralTargets 非空时工作，每轮上限 " + PER_ROUND + "）");
        } catch (Throwable th) {
            started = false;
            AgentLog.count("silent:HiddenClassWatch");
        }
    }

    /**
     * 一次节拍（可从守护线程或 TBAgent.pulseAgentPresence 调用；内部按 INTERVAL_MS 限频）。
     * 只做"调度判定 + 扫描 + 逐类 unhide/retransform"；异常全部吞掉计数。
     */
    static void tick() {
        try {
            Instrumentation in = TBAgent.instRef();
            AgentConfig cfg = TBAgent.liveCfg();
            if (in == null || cfg == null || !cfg.enabled) {
                return;
            }
            // 启动/装模期不重转换（与其它就绪门/看门狗同口径；就绪后再兜底）
            if (!TBAgent.READY_CONFIRMED) {
                return;
            }
            boolean auto = cfg.allReturnAuto && TBAgent.allReturnArmed();   // 【20261225】激活闸
            boolean structural = cfg.structuralTargets != null && !cfg.structuralTargets.isEmpty();
            if (!auto && !structural) {
                return;   // 关闭全返回/无结构目标 ⇒ 停止扫描
            }
            // 【20261225】全返回批量重转换正在跑（持 TBAgent.class 锁）：直接让路，避免同一隐藏类并发重转换。
            if (TBAgent.allReturnAutoRunning()) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastTickMs < INTERVAL_MS) {
                return;
            }
            lastTickMs = now;
            sweep(in, cfg, auto, structural);
        } catch (Throwable t) {
            AgentLog.count("silent:HiddenClassWatch");
        }
    }

    /** 扫描 + 分批处理（包内可见，离线 harness 可直接调用）。 */
    static void sweep(Instrumentation inst, AgentConfig cfg, boolean auto, boolean structural) {
        if (inst == null || cfg == null || (!auto && !structural)) {
            return;
        }
        ROUNDS.incrementAndGet();
        List<Class<?>> pick = new ArrayList<Class<?>>();
        int autoN = 0;
        int explicitN = 0;
        int scannedHidden = 0;
        try {
            Class<?>[] all = inst.getAllLoadedClasses();
            if (all == null) {
                return;
            }
            for (int i = 0; i < all.length && pick.size() < PER_ROUND; i++) {
                Class<?> c = all[i];
                try {
                    if (c == null || c.isArray() || c.isPrimitive() || c.isInterface()
                            || IsolationCopies.isCopy(c)) {
                        continue;
                    }
                    String raw = c.getName();
                    if (raw == null || !(HiddenAccess.isHiddenName(raw) || LoadedIndex.isHiddenClass(c))) {
                        continue;
                    }
                    if (HANDLED.contains(c)) {
                        continue;
                    }
                    if (TBAgent.hiddenRetransformBlocked(c)) {
                        HANDLED.add(c);   // 【20261225】曾 VerifyError 的隐藏类：冷却期内不再挑
                        continue;
                    }
                    scannedHidden++;
                    String base = HiddenAccess.toSlashBase(raw);
                    if (base == null || base.isEmpty()) {
                        HANDLED.add(c);
                        continue;
                    }
                    // 【20261227 P0】生成隐藏类（JDK lambda / __ 包装器）硬守卫：
                    //   无论 auto 还是 explicitTarget 命中都不碰（旧实现只在 auto 分支跳过 ⇒
                    //   explicitTarget 分支会把 $$Lambda 类解锁+重转换 ⇒ NoClassDefFoundError）。
                    if (HiddenAccess.isGeneratedHidden(base)) {
                        HANDLED.add(c);
                        LAMBDA_SKIP.incrementAndGet();
                        continue;
                    }
                    boolean autoTarget = false;
                    if (auto) {
                        ProtectionDomain pd = HiddenAccess.effectivePd(c.getProtectionDomain(), c);
                        autoTarget = AllReturnAuto.eligible(cfg, base, pd, OursNamespace.isOursSource(base, pd), null);
                    }
                    boolean explicitTarget = false;
                    if (!autoTarget) {
                        explicitTarget = explicitMatch(cfg, base);
                    }
                    if (!autoTarget && !explicitTarget) {
                        continue;   // 不标记 HANDLED：以后若被登记为显式目标/打开全返回，还能被扫到
                    }
                    // 先占位：同一隐藏类失败后不循环重试（下轮不再挑它）
                    HANDLED.add(c);
                    pick.add(c);
                    if (autoTarget) {
                        autoN++;
                    } else {
                        explicitN++;
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:HiddenClassWatch");
                }
            }
        } catch (Throwable t) {
            return;
        }
        if (pick.isEmpty()) {
            return;
        }
        if (TBAgent.allReturnAutoRunning()) {
            return;   // 扫描期间全返回批量任务开始 ⇒ 本轮让路（未标记 HANDLED 的类下轮再扫）
        }
        // 配置在扫描期间可能被热改/关掉：处理前再核一次总闸，避免关闭后仍重转换
        AgentConfig now = null;
        try {
            now = TBAgent.liveCfg();
        } catch (Throwable ignored) {
        }
        if (now == null || !now.enabled
                || (!now.allReturnAuto && (now.structuralTargets == null || now.structuralTargets.isEmpty()))) {
            return;
        }
        int ok = 0;
        int fail = 0;
        for (int i = 0; i < pick.size(); i++) {
            Class<?> c = pick.get(i);
            try {
                if (HiddenAccess.unhideAndRetransform(c, inst, "hidden-watch")) {
                    ok++;
                } else {
                    fail++;
                }
            } catch (Throwable ignored) {
                fail++;
            }
            if (i + 1 < pick.size()) {
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        PICKED.addAndGet(pick.size());
        OK.addAndGet(ok);
        FAIL.addAndGet(fail);
        lastNote = "auto=" + autoN + "/显式=" + explicitN + " 成功=" + ok + "/失败=" + fail;
        AgentLog.throttled("hiddenWatch:" + pick.size() + ":" + ok,
                "[隐藏类周期扫描] 发现 " + pick.size() + " 个新隐藏类目标（自动=" + autoN + "，显式=" + explicitN
                        + "）⇒ 已 unhide+retransform 成功=" + ok + " 失败=" + fail
                        + "｜累计处理=" + OK.get() + "/失败=" + FAIL.get() + "/lambda跳过=" + LAMBDA_SKIP.get());
    }

    /** 【20261225】登记"这个隐藏类已由立即路径（applyAllReturnAuto/applyStructuralNow/retrofit）处理"⇒ 周期扫描不重复。 */
    static void noteProcessed(Class<?> c) {
        try {
            if (c != null) {
                HANDLED.add(c);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 显式目标（structuralTargets / sealClasses / sealTargets）：按归一化基类名匹配。 */
    private static boolean explicitMatch(AgentConfig cfg, String base) {
        try {
            if (cfg.structuralTargets != null) {
                for (int i = 0; i < cfg.structuralTargets.size(); i++) {
                    String t = cfg.structuralTargets.get(i);
                    if (t != null && !t.isEmpty() && NameMatch.structuralHit(base, t)) {
                        return true;
                    }
                }
            }
            return NameMatch.isNamedClass(cfg, base) || NameMatch.isNamedTargetClass(cfg, base);
        } catch (Throwable t) {
            return false;
        }
    }

    static String summaryLine() {
        return "轮=" + ROUNDS.get() + "/挑中=" + PICKED.get() + "/成功=" + OK.get() + "/失败=" + FAIL.get()
                + "/lambda跳过=" + LAMBDA_SKIP.get() + "（最近：" + lastNote + "）";
    }
}
