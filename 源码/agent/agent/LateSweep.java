package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;

/**
 * 【修329 · 世界就绪后重扫】把四条「启动扫描类」防线（修300 表哑火 / 修302 渲染回调 /
 * 修304 补丁器 / 修307 coremod 靶类）在**世界加载完成之后**再扫一遍。
 *
 * <p>定因（实机日志三局一模一样）：这些链的启动扫描全部是「已加载类里未命中…（0 个）」——
 * 不是判据错，而是**时机太早**：对手的补丁器 / 渲染回调 / 靶类普遍在**世界期才加载**
 * ⇒ 启动那一刻它们根本不在 JVM 里。修311 / 修326 / 修328 已把「补丁器 / 渲染回调 / 重建链」
 * 改成**加载期即时封印**（治本）。本类再补一层**兜底重扫**：即使某条链的即时判据漏了，
 * 世界就绪后对**全量已加载类**再判一次也能收掉（对手若在世界中途加载，第二轮重扫仍能收）。
 *
 * <p>「世界就绪」判据（客观、不点名任何对手）：已加载类里出现
 * {@code net.minecraft.server.level.ServerLevel} 或 {@code net.minecraft.client.multiplayer.ClientLevel}。
 *
 * <p>纪律：**只用 {@code getAllLoadedClasses()} 按名字匹配，绝不 Class.forName**
 * （修319/320 铁律：任何可能触发类加载的操作都有嵌套定义风险，这里统一遵守）。
 */
public final class LateSweep {

    /** 每世界最多重扫轮数。【车45BD · 修549】2 → **1**（原来进世界后两轮重扫，每轮都 retransform 一批）。 */
    private static final int ROUNDS_PER_WORLD = 1;
    /** 两轮之间的最小间隔（进世界后立刻一轮，之后相隔）。【车45BD · 修549】10000 → **60000**。 */
    private static final long ROUND_GAP_MS = 60000L;
    /** 轮询间隔。 */
    private static final long POLL_MS = 4000L;

    private LateSweep() {
    }

    /** 启动守护线程（由 TBAgent 在 transformer 注册后调用）。 */
    public static void start(final AgentConfig cfg) {
        try {
            // 【车45BJ ·修554】开关：lateSweep=false ⇒ 本类整条重扫/补封链不启动
            if (cfg != null && !cfg.lateSweep) {
                AgentLog.info("[修554] 断链·补课（LateSweep）已被开关关闭（lateSweep=false）");
                return;
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    // 【修399】先设 TCCL（否则 Forge 事件系统用 App loader 解析事件类 ⇒ 污染 eventbus ⇒ 启动崩）
                    TBAgent.applyGameContextLoader();
                    int rounds = 0;
                    long lastRound = 0L;
                    boolean seenWorld = false;
                    boolean flushedReady = false;
                    while (true) {
                        try {
                            Thread.sleep(POLL_MS);
                            Instrumentation in = TBAgent.instRef();
                            if (in == null) {
                                continue;
                            }
                            boolean world = hasWorldClass(in) && TBAgent.gameReadyConfirmed();
                            if (!world) {
                                if (seenWorld) {
                                    seenWorld = false;
                                    rounds = 0; // 世界退出 ⇒ 复位，下个世界再扫
                                }
                                continue;
                            }
                            long now = TrustedClock.monoMillis();
                            if (!seenWorld) {
                                seenWorld = true;
                                rounds = 0;
                                lastRound = 0L;
                            }
                                // 【修448-A】真就绪后的第一件事：把“就绪前被闸门拒绝”的类统一补封
                                if (!flushedReady) {
                                    flushedReady = true;
                                    flushPendingOnReady(cfg);
                                }
                            if (rounds >= ROUNDS_PER_WORLD) {
                                continue;
                            }
                            if (lastRound != 0L && now - lastRound < ROUND_GAP_MS) {
                                continue;
                            }
                            lastRound = now;
                            rounds++;
                            sweep(cfg, rounds);
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable t2) {
                            try {
                                ErrWatch.report("lateSweep", t2);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }, "terminalbane-late-sweep");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[修329 世界就绪重扫] 已接线（判据 = 世界类出现在已加载类里；每世界最多 "
                    + ROUNDS_PER_WORLD + " 轮）");
        } catch (Throwable t) {
            try {
                ErrWatch.report("lateSweepStart", t);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 【车45BS ·修560】补封前的豁免复核：返回非 null = 跳过补封的理由。
     *  <p>两道判据：①**合成方法级名**（我们自己的 `__类_方法_事件` 命名）一律不补封——这类“补封”等于绕过豁免；
     *  ②名字对应的真实类若来自 `mods/`（且不是点名对手）⇒ 内容 mod，不补封。 */
    private static String skipReason560(String cn) {
        try {
            if (cn == null || cn.length() == 0) {
                return "空名";
            }
            if (cn.contains("__")) {
                return "合成方法级哑火名（防绕过豁免；修560）";
            }
            String dot = cn.replace('/', '.');
            if (DrillTargets.isDrill(dot)) {
                return null; // 点名对手：照旧补封
            }
            Instrumentation in = TBAgent.instRef();
            if (in == null) {
                return null;
            }
            Class<?>[] all = in.getAllLoadedClasses();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                // 【CR85z 2026-10-24】跳过我方隔离校验副本：副本没有真实 code source（不在 /mods/ 下），
                //   会让"内容 mod 豁免"判据**漏判** ⇒ 把内容 mod 的类误补封。
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                if (c == null || !dot.equals(c.getName())) {
                    continue;
                }
                String loc = "";
                try {
                    java.security.ProtectionDomain pd = c.getProtectionDomain();
                    java.security.CodeSource cs = pd == null ? null : pd.getCodeSource();
                    loc = (cs == null || cs.getLocation() == null) ? "" : cs.getLocation().toString();
                } catch (Throwable ignored) {
                }
                if (loc.toLowerCase(java.util.Locale.ROOT).contains("/mods/")) {
                    return "内容 mod（按来源 jar 豁免补封；修560）";
                }
                break;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 【修448-A】游戏真就绪后：把 SealGate 在“就绪前”拒绝过的类统一补封（治封印链空转）。 */
    private static void flushPendingOnReady(AgentConfig cfg) {
        try {
            java.util.List<String> pend = SealGate.pendingReady();
            if (pend.isEmpty()) {
                AgentLog.info("[修448 就绪补封] 就绪前被闸门拒绝的类=0（无需补封）");
                return;
            }
            int added = 0;
            int skipped560 = 0;
            java.util.List<String> sealable = new java.util.ArrayList<String>();
            for (int i = 0; i < pend.size(); i++) {
                String cn = pend.get(i);
                // 【车45BS ·修560】★补封前重新过一遍豁免★
                //  定因（45BR 后的实机）：修448 把“就绪前被拒”的类**无条件补封** ⇒ 绕过了修451/修559 的全部豁免，
                //  全知之刃的 7 个渲染回调合成名（`a/b/c/e/q/__ja_aip_RenderLevelStageEvent` …）就是这样被补封的
                //  ⇒ 它的物品渲染链断（加 agent 物品空白、不加正常）。
                String why560 = skipReason560(cn);
                if (why560 != null) {
                    skipped560++;
                    AgentLog.info("[修560 补封豁免] " + (cn == null ? "?" : cn.replace('/', '.'))
                            + " ⇒ 跳过补封（" + why560 + "）");
                    continue;
                }
                if (cn != null && cn.length() > 0) {
                    sealable.add(cn);
                    if (!cfg.sealClasses.contains(cn)) {
                        SealProvenance.noteAuto(cn, "就绪补扫");   // 【修650】自动判据 ⇒ 不算用户意图
                        cfg.sealClasses.add(cn);
                        added++;
                    }
                }
            }
            int ok = 0;
            for (int from = 0; from < sealable.size(); from += 4) { // 【车45BD · 修549】16 → 4：每批 retransform 更小，减少单次全局停顿
                java.util.List<String> batch = sealable.subList(from, Math.min(from + 4, sealable.size()));
                ok += TBAgent.retrofitClassesByNames(batch);
            }
            SealGate.clearPendingReady();
            AgentLog.info("[修448 就绪补封] 就绪前被闸门拒绝的类=" + pend.size()
                    + "（跳过豁免 " + skipped560 + "）⇒ 加入封印白名单 +" + added + "，已补封 " + ok + " 个");
            try {
                RulesDigest.refresh(cfg);
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            ErrWatch.report("flushPending448", t);
        }
    }

    /** 世界是否已就绪（只按名字匹配，不触发任何类加载）。 */
    private static boolean hasWorldClass(Instrumentation in) {
        try {
            Class<?>[] all = in.getAllLoadedClasses();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null) {
                    continue;
                }
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本冒充"世界类"会让就绪判据提前为真
                    continue;
                }
                String n = c.getName();
                if ("net.minecraft.server.level.ServerLevel".equals(n)
                        || "net.minecraft.client.multiplayer.ClientLevel".equals(n)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 一轮重扫：把四条链各跑一次（各 run 内部自带来源判定与护栏，重复跑幂等）。 */
    private static void sweep(AgentConfig cfg, int round) {
        int dc = 0;
        int dt = 0;
        int dp = 0;
        int dr = 0;
        try {
            int before = cfg.sealClasses.size();
            if (cfg.tableSilence) {
                TableSilence.run(cfg);
                dc = cfg.sealClasses.size() - before;
                before = cfg.sealClasses.size();
            }
            if (cfg.renderSilence) {
                int mt = cfg.sealTargets.size();
                RenderSilence.run(cfg);
                dr = cfg.sealTargets.size() - mt;
                dc += cfg.sealClasses.size() - before;
                before = cfg.sealClasses.size();
            }
            if (cfg.patcherSilence) {
                PatcherSilence.run(cfg);
                dp = cfg.sealClasses.size() - before;
            }
            // 【修307】靶类中和（PatcherSilence.run 内部已含 silenceCoreTargets）
            dt = dc;
        } catch (Throwable t) {
            try {
                ErrWatch.report("lateSweepRun", t);
            } catch (Throwable ignored) {
            }
        }
        try {
            AgentLog.info("[修329 世界就绪重扫] 第 " + round + " 轮完成：新增封印类 +" + dc
                    + "（表哑火 +" + dt + "），新增方法级哑火 +" + dr
                    + "，补丁器/靶类 +" + dp + "；封印总数=" + cfg.sealClasses.size()
                    + "，方法级总数=" + cfg.sealTargets.size());
            try {
                RulesDigest.refresh(cfg); // 【修329-B】台账增量化：把加载期/重扫新增的封印写进主台账
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }
}
