package com.terminalbane.agent;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-BJ · 4】**默认"审计 + 提议"**：自动封印不再直接动手，而是**写一条提议**，由你在界面上批准。
 *
 * <p>理由：我们所有"自动"判据都是**启发式**（形状指纹、行为、重建链），而启发式一定会误伤 ——
 * 这轮就是 NightConfig 被当对手封了 ⇒ 游戏开不了。把"自动"从"直接封"降级为"提议 + 你点头"，
 * 误伤的代价就从"开不了游戏"变成"多问一句"。
 *
 * <p>通道（都在 <b>应用私有目录</b>，外部应用写不到）：
 * <ul>
 *   <li>{@code terminalbane-proposals.txt}：agent 写，格式 {@code 类名|理由|次数|首次时间}；</li>
 *   <li>{@code terminalbane-approved.txt}：**你/界面写**，一行一个类名 ⇒ agent 每 10 秒读一次并纳入封印；</li>
 *   <li>{@code terminalbane-denied.txt}：你写的"别再提"名单 ⇒ agent 不再提议同一类。</li>
 * </ul>
 * 开关：{@code proposeOnly}（默认 <b>true</b>）；{@code proposeOnlyExplicit=false}（显式名单不受影响）。
 */
final class Proposals {

    private static final int MAX = 200;
    private static final Set<String> PROPOSED = ConcurrentHashMap.newKeySet();
    private static final Set<String> DENIED = ConcurrentHashMap.newKeySet();
    private static final Set<String> APPROVED_LAST = ConcurrentHashMap.newKeySet();
    public static final AtomicLong PROPOSED_N = new AtomicLong();
    public static final AtomicLong APPROVED_N = new AtomicLong();
    public static final AtomicLong SKIPPED_N = new AtomicLong();
    private static volatile long lastPoll = 0L;
    private static volatile boolean gateLogged = false;

    private Proposals() {
    }

    /**
     * 【20261225】批准名单是否生效：默认只在“全返回 / 结构模式”显式开启时读 terminalbane-approved.txt。
     * <p>为什么：11:56 局启动时旧的 92 条批准（含 BossEntity / 某实体模组实体 等）被重新灌进
     * cfg.sealClasses，于是 11:44 又出现 [显式-剥覆写] BossEntity 8 个，违反 04:00 的“安全复位后不应再剥
     * BossEntity”验收。现在安全启动（allReturnAuto=false 且 allReturnStructural=false）不加载旧批准；
     * 文件本身保留，开启全返回后下一次 poll 再加载（需要“始终启用批准”可加 -Dtb.approvalsAlways=1）。
     */
    private static boolean approvalsActive(AgentConfig cfg) {
        if (cfg == null) {
            return false;
        }
        if ("1".equals(System.getProperty("tb.approvalsAlways", "0"))) {
            return true;
        }
        // 【20261225】全返回自动激活必须先由 mod 在客户端初始化 armed，避免启动窗口加载旧批准
        return TBAgent.allReturnArmed() && (cfg.allReturnAuto || cfg.allReturnStructural);
    }

    private static String path(String name) {
        try {
            return new File(StateDir.dir(), name).getAbsolutePath();
        } catch (Throwable t) {
            return "/storage/emulated/0/FCL/" + name;
        }
    }

    /** 【修626-CS · 2026-10-12】自动**规则**（如前缀封印 `foreign$*`）是否可立即生效。
     *
     *  <p>为什么单独一条：{@link #allowAutoSeal} 的批准名单（{@code terminalbane-approved.txt}）
     *  走的是 {@code cfg.sealClasses}（"类名 contains"匹配）—— **前缀规则塞不进去**
     *  （{@code classSlash.contains("foreign$*")} 永远为 false）⇒ 批准了也不生效。
     *  所以规则类提议用同一个文件、同一套 denied 逻辑，但批准后写入 {@code cfg.sealMethods}。 */
    static boolean allowAutoSealRule(AgentConfig cfg, String rule, String reason) {
        try {
            boolean proposeOnly = cfg == null || cfg.proposeOnly || cfg.autoSealNeedsApproval;
            if (!proposeOnly) {
                return true;
            }
            if (rule == null || rule.length() < 3) {
                return true;
            }
            if (DENIED.contains(rule)) {
                SKIPPED_N.incrementAndGet();
                return false;
            }
            if (APPROVED_RULES.contains(rule)) {
                return true;
            }
            propose(rule, reason);
            return false;
        } catch (Throwable t) {
            return false;   // 【修626-CS】出错时**保守**：宁可不封（旧行为是 true = 直接封）
        }
    }

    /** 已被批准的**规则**（含 `*` 的前缀封印等）。 */
    private static final Set<String> APPROVED_RULES = ConcurrentHashMap.newKeySet();

    /** 自动判据想封这个类：返回 true = 已批准可封；false = 只写提议（默认）。 */
    static boolean allowAutoSeal(AgentConfig cfg, String dotName, String reason) {
        try {
            boolean proposeOnly = cfg == null || cfg.proposeOnly;
            if (!proposeOnly) {
                return true;
            }
            if (dotName == null || dotName.length() < 4) {
                return true;
            }
            if (DENIED.contains(dotName)) {
                SKIPPED_N.incrementAndGet();
                return false;
            }
            if (APPROVED_LAST.contains(dotName)) {
                return true;
            }
            propose(dotName, reason);
            return false;
        } catch (Throwable t) {
            return true;   // 出错时保守：按老行为（显式名单仍受 proposeOnlyExplicit 控制）
        }
    }

    private static void propose(String dotName, String reason) {
        try {
            if (!PROPOSED.add(dotName) || PROPOSED.size() > MAX) {
                return;
            }
            PROPOSED_N.incrementAndGet();
            File f = new File(path("terminalbane-proposals.txt"));
            String old = f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
            String line = dotName + "|" + (reason == null ? "-" : reason) + "|"
                    + System.currentTimeMillis() + "\n";
            Files.write(f.toPath(), (old + line).getBytes(StandardCharsets.UTF_8));
            AgentLog.warn("[修626-BJ 提议] 想封但先问你：" + dotName + "（" + reason
                    + "）⇒ 在界面「提议」页批准（或写进 terminalbane-approved.txt）。"
                    + "要恢复「自动直接封」就把 proposeOnly 设为 false");
        } catch (Throwable ignored) {
        }
    }

    /** 【修652】每份配置的静态来源快照；生产载入完成时登记，不能把批准增量拍成配置。 */
    private static final java.util.Map<AgentConfig, Baseline> BASELINES =
            new java.util.WeakHashMap<AgentConfig, Baseline>();
    private static volatile boolean restartRequired;

    private static final class Baseline {
        final Set<String> classes;
        final Set<String> methods;
        Baseline(AgentConfig cfg) {
            classes = new LinkedHashSet<String>(cfg.sealClasses);
            methods = new LinkedHashSet<String>(cfg.sealMethods);
        }
    }

    static synchronized void configured(AgentConfig cfg) {
        if (cfg != null) {
            BASELINES.put(cfg, new Baseline(cfg));
        }
    }

    /** 周期任务：两类授权分别做差集；重复读取/配置换实例都保持幂等。 */
    static synchronized void poll(AgentConfig cfg) {
        if (cfg == null) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (now - lastPoll < 10000L) {
                return;
            }
            lastPoll = now;
            Baseline base = BASELINES.get(cfg);
            if (base == null) {
                configured(cfg); // 测试/手工构造配置的兜底；生产在 Loader 登记。
                base = BASELINES.get(cfg);
            }
            readInto(path("terminalbane-denied.txt"), DENIED);
            File ap = new File(path("terminalbane-approved.txt"));
            Set<String> classes = new LinkedHashSet<String>();
            Set<String> rules = new LinkedHashSet<String>();
            boolean approvalsOn = approvalsActive(cfg);
            if (!approvalsOn) {
                if (!gateLogged) {
                    gateLogged = true;
                    AgentLog.info("[修652 提议闸] 全返回/结构模式关闭（安全启动）⇒ 不加载 terminalbane-approved.txt；"
                            + "旧批准不进入 sealClasses（文件保留；开启全返回后再生效，-Dtb.approvalsAlways=1 可强制启用）");
                }
            } else if (ap.isFile()) {
                for (String ln : Files.readAllLines(ap.toPath(), StandardCharsets.UTF_8)) {
                    String s = ln == null ? "" : ln.trim();
                    if (s.startsWith("#")) {
                        continue;
                    }
                    int bar = s.indexOf('|');
                    String entry = (bar < 0 ? s : s.substring(0, bar)).trim();
                    if (entry.length() < 4) {
                        continue;
                    }
                    if (entry.indexOf('*') >= 0 || entry.endsWith("$")) {
                        rules.add(entry);
                    } else {
                        classes.add(entry);
                    }
                }
            }
            boolean changed = false;
            for (String rule : rules) {
                boolean fresh = APPROVED_RULES.add(rule);
                if (!cfg.sealMethods.contains(rule)) {
                    cfg.sealMethods.add(rule);
                    changed = true;
                }
                if (fresh) {
                    APPROVED_N.incrementAndGet();
                    ActionLedger.record("proposalApprovedRule", rule);
                }
            }
            for (String entry : classes) {
                boolean fresh = APPROVED_LAST.add(entry);
                SealProvenance.noteApprovedByUser(entry);
                if (!cfg.sealClasses.contains(entry)) {
                    cfg.sealClasses.add(entry);
                    changed = true;
                }
                String slash = entry.replace('.', '/');
                if (!cfg.sealClasses.contains(slash)) {
                    cfg.sealClasses.add(slash);
                    changed = true;
                }
                if (fresh) {
                    APPROVED_N.incrementAndGet();
                    ActionLedger.record("proposalApproved", entry);
                }
            }
            boolean revoked = revokeGone(cfg, base, classes, rules);
            if (changed || revoked) {
                AgentConfigViews.invalidate(cfg);
                // 【修1024】批准/撤销是**合法名单变更**：重拍安全键下限快照，别把撤销又补回去
                try {
                    SecurityFloor.pardon(cfg);
                } catch (Throwable t) {
                    AgentLog.count("silent:securityFloor");
                }
            }
            if (revoked) {
                restartRequired = true;
                AgentLog.warn("[修652 撤销批准] 授权及派生规则已撤；已经改写的已加载类需重启恢复，不能把撤名单当字节恢复");
                ActionLedger.record("proposalRestartRequired", "批准已撤，已加载类需重启恢复");
            }
        } catch (Throwable failure) {
            AgentLog.warn("[修652 提议同步] 读取/同步失败，保留上一份授权状态：" + failure);
        }
    }

    /** 只撤批准增量，配置文件仍独立持有的相同规则不得被删。 */
    private static boolean revokeGone(AgentConfig cfg, Baseline base, Set<String> classes, Set<String> rules) {
        boolean revoked = false;
        for (String gone : new LinkedHashSet<String>(APPROVED_RULES)) {
            if (rules.contains(gone)) {
                continue;
            }
            APPROVED_RULES.remove(gone);
            if (!base.methods.contains(gone)) {
                cfg.sealMethods.removeAll(java.util.Collections.singleton(gone));
            }
            ActionLedger.record("proposalRevokedRule", gone);
            revoked = true;
        }
        for (String gone : new LinkedHashSet<String>(APPROVED_LAST)) {
            if (classes.contains(gone)) {
                continue;
            }
            APPROVED_LAST.remove(gone);
            SealProvenance.forgetUserIntent(gone);
            String slash = gone.replace('.', '/');
            if (!base.classes.contains(gone)) {
                cfg.sealClasses.removeAll(java.util.Collections.singleton(gone));
            }
            if (!base.classes.contains(slash)) {
                cfg.sealClasses.removeAll(java.util.Collections.singleton(slash));
            }
            ActionLedger.record("proposalRevoked", gone);
            revoked = true;
        }
        return revoked;
    }

    private static void readInto(String path, Set<String> into) {
        try {
            File f = new File(path);
            if (!f.isFile()) {
                return;
            }
            for (String ln : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                String s = ln == null ? "" : ln.trim();
                if (s.length() >= 4 && !s.startsWith("#")) {
                    into.add(s.split("\\|")[0].trim());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static String summary() {
        java.io.File pf = new java.io.File(path("terminalbane-proposals.txt"));
        boolean exists = pf.isFile();
        return "提议制=" + (exists ? "有待批" : "无") + "/提议" + PROPOSED_N.get() + "·已批" + APPROVED_N.get()
                + "·被拒" + SKIPPED_N.get() + (restartRequired ? "·撤销待重启恢复已加载类" : "");
    }
}
