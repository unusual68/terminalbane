package com.terminalbane.agent;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AS · A】**崩溃感知自愈**：被我们动过手的类如果紧接着发生硬终止，就"记住别再碰它"。
 *
 * <p><b>要治的病</b>：D（封印前校验）只能保证"**我们的改写**不会让类过不了校验"，
 * 但对手**自己**在 tick 里崩、或在被封印后行为异常把游戏带走 —— 我们拦不住；而"一崩就整局白打"
 * 也是对手最省力的赢法（它赢一次，我们下次就投鼠忌器）。
 *
 * <p><b>做法（有记忆，而不是靠猜）</b>：
 * <ol>
 *   <li>每次我们对某个类动手（前缀封印/整类封印/行为追封/剥覆写）⇒ 追加一行到
 *       {@code FCL/terminalbane-seal-recent.txt}（类名 + 时间戳，环形截断）；</li>
 *   <li>开局读这份清单；若 {@link ActionLedger#deathVerdict()} 说明**上次是硬终止** ⇒
 *       把清单里**最后 N 个**目标写进 {@code FCL/terminalbane-noseal.txt}（持久"不再封印"名单），
 *       并在日志/台账点名；</li>
 *   <li>封印决策处（{@link SealGate}）遇到"不再封印"名单里的类 ⇒ **跳过封印**（但**容器摘除/语义击杀照旧**，
 *       也就是"换一种杀法"，而不是放过它）。</li>
 * </ol>
 *
 * <p>配置：{@code crashAutoExclude}（默认开）、{@code crashRecentMax}（默认 8）。
 */
final class NoSealMemory {

    /** 【修626-AY · F2】★信任源加固★：这两个文件能"削弱我们"（豁免封印）⇒ 默认放**私有目录**
     *  （外部应用写不到）；公开目录里的同名文件只在 {@code trustPublicFlags=true} 时才认，且一定告警。 */
    private static String recentPath() {
        try {
            return new java.io.File(StateDir.dir(), "terminalbane-seal-recent.txt").getAbsolutePath();
        } catch (Throwable t) {
            return "/storage/emulated/0/FCL/terminalbane-seal-recent.txt";
        }
    }

    private static String nosealPath() {
        try {
            return new java.io.File(StateDir.dir(), "terminalbane-noseal.txt").getAbsolutePath();
        } catch (Throwable t) {
            return "/storage/emulated/0/FCL/terminalbane-noseal.txt";
        }
    }

    private static final String PUBLIC_NOSEAL = "/storage/emulated/0/FCL/terminalbane-noseal.txt";
    private static final int RECENT_MAX = 300;
    private static final Set<String> NO_SEAL = ConcurrentHashMap.newKeySet();
    /** 【修626-AT · 1】豁免到期时刻（0 = 永久）与"连续崩溃"计数。 */
    private static final java.util.Map<String, Long> UNTIL = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final java.util.Map<String, Integer> STRIKES = new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    public static final AtomicLong LEARNED = new AtomicLong();
    private static volatile long lastWrite = 0L;

    private NoSealMemory() {
    }

    /** 我们对某个类动手了 ⇒ 记一笔（节流：同一类 3 秒内只记一次）。 */
    static void recordAction(String slash) {
        try {
            if (slash == null || slash.length() < 4) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastWrite < 20L) {
                return;   // 整体节流（批量封印时别把文件写爆）
            }
            lastWrite = now;
            File f = new File(recentPath());
            StringBuilder sb = new StringBuilder();
            String old = f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
            sb.append(old);
            sb.append(now).append(' ').append(slash.replace('/', '.')).append('\n');
            // 环形截断
            String all = sb.toString();
            String[] lines = all.split("\n");
            if (lines.length > RECENT_MAX) {
                StringBuilder cut = new StringBuilder();
                for (int i = lines.length - RECENT_MAX; i < lines.length; i++) {
                    cut.append(lines[i]).append('\n');
                }
                all = cut.toString();
            }
            Files.write(f.toPath(), all.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    /** 开局：若上次是硬终止 ⇒ 把最近的动手目标写进"不再封印"名单并加载。 */
    static void startupLoad(AgentConfig cfg) {
        try {
            NO_SEAL.clear();
            File nf = new File(nosealPath());
            long nowMs = System.currentTimeMillis();
            if (nf.isFile()) {
                for (String ln : Files.readAllLines(nf.toPath(), StandardCharsets.UTF_8)) {
                    String s = ln == null ? "" : ln.trim();
                    if (s.length() < 4 || s.startsWith("#")) {
                        continue;
                    }
                    String[] parts = s.split("\\|");
                    String cls = parts[0].trim().replace('.', '/');
                    long until = 0L;
                    int strikes = 1;
                    try {
                        if (parts.length > 1) {
                            until = Long.parseLong(parts[1].trim());
                        }
                        if (parts.length > 2) {
                            strikes = Integer.parseInt(parts[2].trim());
                        }
                    } catch (Throwable ignored) {
                    }
                    if (until == 0L || nowMs < until) {
                        NO_SEAL.add(cls);
                        UNTIL.put(cls, Long.valueOf(until));
                        STRIKES.put(cls, Integer.valueOf(strikes));
                    }
                    // 过期条目：忽略（下次学习时会重新计数）
                }
            }
            int before = NO_SEAL.size();
            String verdict = ActionLedger.deathVerdict();
            boolean hardKill = verdict != null && verdict.contains("硬终止");
            if (hardKill && cfg != null && cfg.crashAutoExclude) {
                File rf = new File(recentPath());
                if (rf.isFile()) {
                    List<String> lines = Files.readAllLines(rf.toPath(), StandardCharsets.UTF_8);
                    int n = 0;
                    int max = Math.max(1, cfg.crashRecentMax);
                    StringBuilder add = new StringBuilder();
                    long ttlMs = Math.max(1L, cfg.noSealTtlHours) * 3600_000L;
                    int needStrikes = Math.max(1, cfg.noSealStrikes);
                    for (int i = lines.size() - 1; i >= 0 && n < max; i--) {
                        String ln = lines.get(i);
                        if (ln == null || ln.length() < 6) {
                            continue;
                        }
                        int sp = ln.indexOf(' ');
                        String cls = sp > 0 ? ln.substring(sp + 1).trim() : ln.trim();
                        if (cls.length() < 4) {
                            continue;
                        }
                        String slash = cls.replace('.', '/');
                        Integer prev = STRIKES.get(slash);
                        int strikes = (prev == null ? 0 : prev.intValue()) + 1;
                        // 【修626-AT · 1】**时效**：只有连续崩到第 needStrikes 次才"永久"，
                        //   否则只豁免 ttlMs（默认 24 小时）—— 治"崩一次换永久免封"。
                        long until = strikes >= needStrikes ? 0L : System.currentTimeMillis() + ttlMs;
                        NO_SEAL.add(slash);
                        STRIKES.put(slash, Integer.valueOf(strikes));
                        UNTIL.put(slash, Long.valueOf(until));
                        add.append(slash.replace('/', '.')).append('|').append(until).append('|')
                                .append(strikes).append('\n');
                        n++;
                    }
                    if (n > 0) {
                        aappend(nf, add.toString());
                        LEARNED.addAndGet(n);
                        AgentLog.warn("[修626-AS A 崩溃自愈] 上次会话是**硬终止**（" + verdict
                                + "）⇒ 把最近动过手的 " + n + " 个类纳入「**不再封印**」名单"
                                + "（改用容器摘除/语义击杀；这是一次性学习，不针对任何 mod）");
                        ActionLedger.record("noSealLearn", "上次硬终止 ⇒ 新增不再封印 " + n
                                + " 个类：" + add.toString().trim().replace('\n', ','));
                    }
                }
            }
            // 【修626-AY · F2】公开目录里的 noseal 文件：能"削弱我们" ⇒ 默认**不认**，只告警。
            try {
                java.io.File pub = new java.io.File(PUBLIC_NOSEAL);
                if (pub.isFile()) {
                    boolean trust = cfg != null && cfg.trustPublicFlags;
                    AgentLog.warn("[修626-AY F2 信任源] 检测到**公开目录**里的 " + PUBLIC_NOSEAL
                            + (trust ? " ⇒ 已按配置信任（trustPublicFlags=true）并合并"
                            : " ⇒ **不信任**（默认；外部应用可写 ⇒ 不能被当成权威）"
                            + "；要认它请把 trustPublicFlags 设为 true，或直接改私有目录那份"));
                    ActionLedger.record("untrustedFlag", PUBLIC_NOSEAL + "｜公开目录的豁免名单"
                            + (trust ? "（已按配置信任）" : "（已忽略）"));
                    if (trust) {
                        for (String ln : Files.readAllLines(pub.toPath(), StandardCharsets.UTF_8)) {
                            String s2 = ln == null ? "" : ln.trim();
                            if (s2.length() > 3 && !s2.startsWith("#")) {
                                String cls = s2.split("\\|")[0].trim().replace('.', '/');
                                if (cls.length() > 3) {
                                    NO_SEAL.add(cls);
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            AgentLog.info("[修626-AS A 崩溃自愈] 已加载「不再封印」名单 " + NO_SEAL.size()
                    + " 个（本次新增 " + Math.max(0, NO_SEAL.size() - before) + "，上次生死=" + verdict + "）");
        } catch (Throwable ignored) {
        }
    }

    private static void aappend(File f, String text) {
        try {
            String old = f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
            if (old.length() > 64 * 1024) {
                old = old.substring(old.length() - 32 * 1024);
            }
            Files.write(f.toPath(), (old + text).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    /** 这个类是不是"不再封印"（改用别的杀法）。 */
    static boolean isNoSeal(String slash) {
        try {
            if (slash == null || !NO_SEAL.contains(slash)) {
                return false;
            }
            Long u = UNTIL.get(slash);
            if (u == null || u.longValue() == 0L) {
                return true;   // 永久（连续崩够次数）
            }
            if (System.currentTimeMillis() < u.longValue()) {
                return true;   // 时效内
            }
            // 【修626-AT · 1】过期 ⇒ 自动恢复封印资格（并清表）
            NO_SEAL.remove(slash);
            UNTIL.remove(slash);
            AgentLog.info("[修626-AT 崩溃自愈时效] " + slash.replace('/', '.')
                    + " 的\"不再封印\"豁免已到期 ⇒ 恢复封印资格（如仍崩会重新计时/累计次数）");
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    static String summary() {
        int perm = 0;
        for (java.util.Map.Entry<String, Long> e : UNTIL.entrySet()) {
            if (e.getValue() != null && e.getValue().longValue() == 0L) {
                perm++;
            }
        }
        return "不再封印=" + NO_SEAL.size() + "个（其中永久" + perm + "／时效内" + (NO_SEAL.size() - perm)
                + "｜学到" + LEARNED.get() + "）";
    }
}
