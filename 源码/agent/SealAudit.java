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
    /** 点名对手整体的桶。 */
    private static final String DRILL_BUCKET = "点名对手(整包)";
    private static volatile boolean started = false;

    private SealAudit() {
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
                }
            }
            if (cfg.drillCovers(dot)) {
                bump(DRILL_BUCKET, 1, 0);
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
                }
            }
            if (cfg.drillCovers(dot)) {
                bump(DRILL_BUCKET, 0, n);
            }
        } catch (Throwable ignored) {
        }
    }

    /** A1：封印对账单（点名了但没封到的会被点名）。 */
    static String report(AgentConfig cfg) {
        try {
            StringBuilder miss = new StringBuilder();
            StringBuilder ok = new StringBuilder();
            int seen = 0;
            int sealed = 0;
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
                seen += s;
                sealed += d;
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
            return "封印对账单：名单 " + cfg.sealClasses.size() + " 条｜见到 " + seen + " 类｜封了 " + sealed + " 个方法"
                    + (ok.length() > 0 ? "｜已封：" + ok.toString().trim() : "")
                    + (miss.length() > 0 ? "｜★未封到：" + miss.toString().trim() : "｜★未封到：无")
                    + (notSeen.isEmpty() ? "" : "｜本轮未见到（可能未加载）：" + notSeen);
        } catch (Throwable t) {
            return "封印对账单：统计异常 " + t;
        }
    }

    /** A2：防线自检（一行说清当前哪些保护在生效 / 哪些闸门在推迟）。 */
    static String selfCheck(AgentConfig cfg) {
        try {
            StringBuilder sb = new StringBuilder("防线自检：");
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
            sb.append("｜").append(SealShield.summary());
            sb.append("｜").append(BytecodeEditor.callFixSummary());   // 【修626-CS6】调用点拦截命中（>0 才算真生效过）
            sb.append("｜").append(DrillTargets.summary());
            sb.append("｜").append(RefSeal.summary());
            sb.append("｜").append(InterventionPolicy.summary());
            sb.append("｜").append(InterventionPolicy.methodSummary());
            sb.append("｜").append(Proposals.summary());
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
                try { Proposals.poll(TBAgent.CFG); } catch (Throwable t) { AgentLog.count("silent:SealAudit"); }   // 【审查 P1-10】批准/拒绝每轮生效，不必重启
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
