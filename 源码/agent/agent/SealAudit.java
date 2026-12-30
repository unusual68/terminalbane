package com.terminalbane.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修626-V · 2026-10-11】**A1 封印对账单 ＋ A2 防线自检**。
 *
 * <p><b>要治的病</b>（2026-10-11 整晚踩的三个坑）：451 豁免把点名封印全挡掉、就绪门把对手类全推迟、
 * 记忆抱着已消失的实体——“我们都以为封住了，其实一条都没落”。共同点不是"没有手段"，
 * 而是**防线静默失效且无人报告**。
 *
 * <p><b>A1 封印对账单</b>：统计每个"点名目标"（{@code sealClasses} 子串、以及点名对手整体）
 * <b>见过多少类 / 实际封了多少方法</b>，把**见过却没封**的挑出来。这样"点名了但没封到"当场可见。
 *
 * <p><b>A2 防线自检</b>：一行报清当前**哪些自动豁免/闸门在生效**、封印规则有几条、推迟了多少类
 * （451 那次就是一行日志能查出来的事）。
 *
 * <p>时机：启动即刻一行；世界就绪后一行（**完整对账单**）；之后每 5 分钟一行。台账 tag {@code sealAudit}。
 */
final class SealAudit {

    /** 每个模式：{见到类数, 已封方法数}。 */
    private static final Map<String, int[]> STAT = new ConcurrentHashMap<String, int[]>();
    /** 【修1050】审查 P2-3：按模式记录**实际类名**（同一类重复 transform 只算一次）。 */
    private static final Map<String, java.util.Set<String>> SEEN =
            new ConcurrentHashMap<String, java.util.Set<String>>();
    private static final Map<String, java.util.Set<String>> SEALED =
            new ConcurrentHashMap<String, java.util.Set<String>>();
    /** 点名对手整体的桶。 */
    private static final String DRILL_BUCKET = "点名对手(整包)";
    private static volatile boolean started = false;

    private SealAudit() {
    }


    /** 【修1050】审查 P2-3：见到/封过的类名去重记账（每模式最多 2000 个类名，防内存无界）。 */
    private static void seenAdd(String key, String dot) {
        try {
            java.util.Set<String> set = SEEN.get(key);
            if (set == null) {
                set = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
                java.util.Set<String> prev = ((ConcurrentHashMap<String, java.util.Set<String>>) SEEN).putIfAbsent(key, set);
                if (prev != null) {
                    set = prev;
                }
            }
            if (set.size() < 2000) {
                set.add(dot);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void sealedAdd(String key, String dot) {
        try {
            java.util.Set<String> set = SEALED.get(key);
            if (set == null) {
                set = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
                java.util.Set<String> prev = ((ConcurrentHashMap<String, java.util.Set<String>>) SEALED).putIfAbsent(key, set);
                if (prev != null) {
                    set = prev;
                }
            }
            if (set.size() < 2000) {
                set.add(dot);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修626-V】名单命中：斜杠形态 / 点号形态**两种都认**（配置里常写斜杠式，而这里两边都有）。 */
    private static boolean hit(String pattern, String slash, String dot) {
        try {
            return slash.contains(pattern) || dot.contains(pattern)
                    || slash.contains(pattern.replace('.', '/')) || dot.contains(pattern.replace('/', '.'));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void bump(String key, int seen, int sealed) {
        try {
            int[] v = STAT.get(key);
            if (v == null) {
                v = new int[2];
                STAT.put(key, v);
            }
            synchronized (v) {
                v[0] += seen;
                v[1] += sealed;
            }
        } catch (Throwable ignored) {
        }
    }

    /** 见到一个类（在变换器里调用）。 */
    static void noteClass(AgentConfig cfg, String slash) {
        try {
            if (cfg == null || slash == null) {
                return;
            }
            String dot = slash.replace('/', '.');
            for (String cls : cfg.sealClasses) {
                if (cls != null && cls.length() > 2 && hit(cls, slash, dot)) {
                    bump(cls, 1, 0);
                    seenAdd(cls, dot);   // 【修1050】按类去重
                }
            }
            if (cfg.drillCovers(dot)) {
                bump(DRILL_BUCKET, 1, 0);
                seenAdd(DRILL_BUCKET, dot);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 封了方法（在变换器里调用；n = 本次封印的方法数）。 */
    static void noteSealed(AgentConfig cfg, String slash, int n) {
        try {
            if (cfg == null || slash == null || n <= 0) {
                return;
            }
            String dot = slash.replace('/', '.');
            for (String cls : cfg.sealClasses) {
                if (cls != null && cls.length() > 2 && hit(cls, slash, dot)) {
                    bump(cls, 0, n);
                    sealedAdd(cls, dot);   // 【修1050】按类去重
                }
            }
            if (cfg.drillCovers(dot)) {
                bump(DRILL_BUCKET, 0, n);
                sealedAdd(DRILL_BUCKET, dot);
            }
        } catch (Throwable ignored) {
        }
    }

    /** A1：封印对账单（点名了但没封到的会被点名）。 */
    static String report(AgentConfig cfg) {
        try {
            StringBuilder miss = new StringBuilder();
            StringBuilder ok = new StringBuilder();
            // 【修1050】审查 P2-3：旧实现把"命中次数"当"类数"累加（同一类 transform 多次就多算），
            //   "封了 N 个方法"也是每次 transform 重复累加 ⇒ 对账单数字虚高、看不出真实覆盖面。
            //   现在：见到/封过都按**类名集合**去重；方法数单独给（仍是累加，但措辞区分开）。
            java.util.Set<String> seenSet = new java.util.HashSet<String>();
            java.util.Set<String> sealedSet = new java.util.HashSet<String>();
            int sealedMethods = 0;
            List<String> keys = new ArrayList<String>(STAT.keySet());
            java.util.Collections.sort(keys);
            for (String k : keys) {
                int[] v = STAT.get(k);
                if (v == null) {
                    continue;
                }
                int s;
                int d;
                synchronized (v) {
                    s = v[0];
                    d = v[1];
                }
                if (s > 0) {
                    java.util.Set<String> sc = SEEN.get(k);
                    if (sc != null) {
                        seenSet.addAll(sc);
                    }
                }
                if (d > 0) {
                    java.util.Set<String> sd = SEALED.get(k);
                    if (sd != null) {
                        sealedSet.addAll(sd);
                    }
                    sealedMethods += d;
                }
                if (s > 0 && d == 0) {
                    if (miss.length() < 300) {
                        miss.append(k).append("(见到").append(s).append("/封0) ");
                    }
                } else if (d > 0 && ok.length() < 200) {
                    ok.append(k).append("(").append(d).append(") ");
                }
            }
            // 名单里压根没见到的（可能该 mod 没加载）
            List<String> notSeen = new ArrayList<String>();
            for (String cls : cfg.sealClasses) {
                if (cls != null && cls.length() > 2 && !STAT.containsKey(cls)) {
                    if (notSeen.size() < 8) {
                        notSeen.add(cls);
                    }
                }
            }
            return "封印对账单：名单 " + cfg.sealClasses.size() + " 条｜见到 " + seenSet.size() + " 类｜封了 " + sealedSet.size() + " 类/" + sealedMethods + " 个方法"
                    + (ok.length() > 0 ? "｜已封：" + ok.toString().trim() : "")
                    + (miss.length() > 0 ? "｜★未封到：" + miss.toString().trim() : "｜★未封到：无")
                    + (notSeen.isEmpty() ? "" : "｜本轮未见到（可能未加载）：" + notSeen);
        } catch (Throwable t) {
            return "封印对账单：统计异常 " + t;
        }
    }

    /**
     * 【修654 · 2026-10-29】**批准来源体检（只读）**。
     *
     * <p>为什么要有：193 条 sealClasses 里混着历史批准；用户需要一眼判断"哪些该清"，
     * 但 agent 不能替用户删数据。这一行给四个数：
     * <ul>
     *   <li>批准条数（归一化去重）；</li>
     *   <li>本局命中过多少条（确实有类匹配到）；</li>
     *   <li>命中的批准里有多少条对应实体类（整类封印实体 = 生物隐形，最该先看）；</li>
     *   <li>本局未命中多少条（可能不存在 / 未加载 / 只是历史残留）。</li>
     * </ul>
     *
     * <p>"类文件不存在"的精确判定需要类路径，agent 运行时拿不到全量 jar 清单；
     * 用只读工具 {@code tools/approval-health.py --approved ... --jars ...} 可给出精确的
     * 实体/不存在/长期未命中三张清单。本行只做无副作用的现场自证。
     */
    static String approvalHealthLine() {
        try {
            int total = SealProvenance.approvedCount();
            int hit = SealProvenance.approvedHitCount();
            int entity = SealProvenance.approvedEntityCount();
            int never = Math.max(0, total - hit);
            return "批准来源体检：批准 " + total + " 条（去重）"
                    + "｜本局命中 " + hit + " 条"
                    + "｜其中实体类 " + entity + " 条"
                    + "｜本局未命中 " + never + " 条（可能不存在/未加载；只读，不自动删）"
                    + "｜精确不存在清单：tools/approval-health.py";
        } catch (Throwable t) {
            return "批准来源体检：统计异常 " + t;
        }
    }

    /** A2：防线自检（一行说清当前哪些保护在生效 / 哪些闸门在推迟）。 */
    static String selfCheck(AgentConfig cfg) {
        try {
            StringBuilder sb = new StringBuilder("防线自检：");
        sb.append("初始化[").append(com.terminalbane.agent.AgentBoot.initState()).append("]｜");
            sb.append("451豁免=").append(cfg.heldExempt ? "开（注意：会免封" + HeldExempt.exemptCount() + "个命名空间）" : "关（点名封印不被挡）");
            sb.append("｜就绪前防线=").append(cfg.preReadyDefense ? "开" : "关（对手类要等就绪后才动）");
            sb.append("｜封印规则=").append(cfg.sealClasses.size()).append("类/").append(cfg.sealMethods.size()).append("方法");
            sb.append("｜闸门跳过：就绪").append(HeldExempt.SKIP_READY.get())
                    .append("/宽限").append(HeldExempt.SKIP_GRACE.get())
                    .append("/豁免").append(HeldExempt.SKIP_EXEMPT.get())
                    .append("/待补封").append(SealGate.pendingReady().size());
            sb.append("｜就绪门推迟=").append(BaneTransformer.preReadyDeferredCount());
            sb.append("｜宽限期=").append(HeldExempt.graceActive() ? "开" : "关");
            sb.append("｜").append(InjectReverse.summary());
            sb.append("｜已封过=").append(SealGate.sealedOnceCount())
                    .append("类（漂移即重封·节流跳过=").append(SealGate.throttledSkipCount())
                    .append("）");
            sb.append("｜").append(Fingerprints.summary());
            sb.append("｜").append(BehaviorSeal.summary());
            sb.append("｜").append(PreSealVerify.summary());
            // 【CR85z】隔离校验副本的自证：登记了几个加载器、挡下多少次冒充。
            //   这一行是"TCCL 为什么不再指向 PreSealVerify$1"的可观测证据。
            sb.append("｜").append(IsolationCopies.line());
            sb.append("｜").append(NoSealMemory.summary());
            sb.append("｜").append(NeverTouch.summary());
            // 【修662】盟友名单：0 次也要显示（"放过 0 次"证明的是"判据被接线了但名单为空"，
            //   而不是"这个键根本没被读"——后者是本工程最常踩的静默失效）。
            sb.append("｜").append(AllyMods.summary());
            // 【修654d】共享渲染/模型类护栏：本局拒绝了多少个类（0 也要显示，证明护栏被接线）
            sb.append("｜").append(RenderClassGuard.summary());
            sb.append("｜").append(SealShield.summary());
            sb.append("｜").append(BytecodeEditor.callFixSummary());   // 【修626-CS6】调用点拦截命中（>0 才算真生效过）
            // 【修695】实体存储写丢 + 字段表自检：0 与"表错"必须能分开看
            sb.append("｜").append(BytecodeEditor.entityStoreSummary());
            sb.append("｜").append(BytecodeEditor.entityStoreTableAudit());
            sb.append("｜").append(DrillTargets.summary());
            sb.append("｜").append(RefSeal.summary());
            sb.append("｜").append(InterventionPolicy.summary());
            sb.append("｜").append(InterventionPolicy.methodSummary());
            sb.append("｜").append(Proposals.summary());
            // 【修670】重入修复：0 也要显示（"0类/0点"证明判据被接线了；不显示则等于不知道它在不在）
            sb.append("｜").append(ReentryRepair.line())
                    .append(cfg.reentryRepair ? "" : "（已关）");
            // 【修741】类名护栏：0 也要显示（"验0/拦0/救0"证明判据被接线了）
            sb.append("｜").append(ClassNameGuard.line())
                    .append(cfg.classNameGuard ? "" : "（已关）");
            // 【修671】安全模式下的修复变压器：装没装、被调用了多少次 ——
            //   ★必须能区分"没装"与"装了没命中"★：17:43 局就是"写了但没装"，只看
            //   "重入修复=0类/0点" 分不出来，白查一轮。
            sb.append("｜安全模式修复变压器=");
            if (cfg.safeMode) {
                if (cfg.safeModeRepair) {
                    sb.append(RepairOnlyTransformer.SEEN.get()).append("类（已装·只做重入修复）");
                } else {
                    sb.append("关（safeModeRepair=false）");
                }
            } else {
                sb.append("不需要（safeMode=false，走完整管道）");
            }
            // 【修1024 A1/A2/P2-2/P2-7/P2-8/P2-9】transformer 健康与自愈自证：这些项**以前不在自检行里**，
            //   于是"agent 被反复摘除/回封空转"时成绩单仍然全绿（审查 P1-1 的结构原因之一）。
            sb.append("｜").append(TBAgent.transformerHealth());
            sb.append("｜回封空转=").append(SealVerify.resealNoEffect());
            sb.append("｜").append(SecurityFloor.line());
            sb.append("｜").append(TierAlign.line());
            sb.append("｜").append(AgentLog.budgetLine());
            sb.append("｜").append(PremainGuard.line());
            sb.append("｜").append(AgentCmdSig.line());
            return sb.toString();
        } catch (Throwable t) {
            return "防线自检：异常 " + t;
        }
    }

    /** 启动即刻一行 + 就绪后完整对账单 + 之后每 5 分钟一行。 */
    static void startPeriodic(final AgentConfig cfg) {
        try { Proposals.poll(cfg); } catch (Throwable ignored) { }   // 【修626-BJ · 4】每 10 秒读一次批准/拒绝名单

        if (started) {
            return;
        }
        started = true;
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        AgentLog.warn("[修626-V A2 防线自检] " + selfCheck(cfg));
                    } catch (Throwable ignored) {
                    }
                    boolean readyLogged = false;
                    long last = System.currentTimeMillis();
                    while (true) {
                try { Proposals.poll(TBAgent.liveCfg()); } catch (Throwable t) { AgentLog.count("silent:SealAudit"); }   // 【审查 P1-10】批准/拒绝每轮生效，不必重启
                        try {
                            Thread.sleep(10000L);
                        } catch (InterruptedException e) {
                            return;
                        }
                        try {
                            if (!readyLogged && LifeSourceTargets.gameReady()) {
                                readyLogged = true;
                                logReport(cfg, "世界就绪");
                                // 【接手轮 · 2026-10-15】(f1) 落一张"本局规则命中表"：
                                //   A2 只说"配置与名单的现状"，这张表说"每条判据**本局真的被走到了没有**"。
                                try {
                                    RuleTable.dump("世界就绪");
                                    AgentLog.info("[接手轮 规则命中表] " + RuleTable.summaryLine());
                                } catch (Throwable ignored) {
                                    /* 允许：落盘失败不影响防线（下次周期/退出还会再试） */
                                }
                            }
                            if (TrustedClock.monoMillis() - last >= 300000L) {
                                last = System.currentTimeMillis();
                                logReport(cfg, "周期");
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "terminalbane-sealaudit");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    private static void logReport(AgentConfig cfg, String why) {
        try {
            String r = report(cfg);
            AgentLog.warn("[修626-V A1 " + why + "] " + r);
            ActionLedger.record("sealAudit", why + "｜" + r);
            // 【修654】批准来源体检 + 修644 折叠总账：世界就绪/每 5 分钟各一行，保证"最终总数"有落点。
            AgentLog.warn("[修654 批准来源体检] " + approvalHealthLine());
            AgentLog.warn("[修644 折叠总账] " + BytecodeEditor.SealTrace.sessionLine());
        } catch (Throwable ignored) {
        }
    }

    /** 给 Mod 界面读的一行。 */
    static String summary(AgentConfig cfg) {
        return report(cfg);
    }

    static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
