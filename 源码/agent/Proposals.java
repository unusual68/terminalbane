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

    private Proposals() {
    }

    private static String path(String name) {
        try {
            return new File(StateDir.dir(), name).getAbsolutePath();
        } catch (Throwable t) {
            return "/storage/emulated/0/FCL/" + name;
        }
    }

    /** 【修626-CS · 2026-10-12】自动**规则**（如前缀封印 `yukari$*`）是否可立即生效。
     *
     *  <p>为什么单独一条：{@link #allowAutoSeal} 的批准名单（{@code terminalbane-approved.txt}）
     *  走的是 {@code cfg.sealClasses}（"类名 contains"匹配）—— **前缀规则塞不进去**
     *  （{@code classSlash.contains("yukari$*")} 永远为 false）⇒ 批准了也不生效。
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

    /** 周期任务调用：读批准/拒绝名单（每 10 秒一次）。 */
    static void poll(AgentConfig cfg) {
        try {
            long now = System.currentTimeMillis();
            if (now - lastPoll < 10000L) {
                return;
            }
            lastPoll = now;
            readInto(path("terminalbane-denied.txt"), DENIED);
            File ap = new File(path("terminalbane-approved.txt"));
            // 【修649】★文件不存在 = 批准全部撤空 ⇒ 也要走撤销★
            //   事故（10-29 02:08 局实锤）：修645 把撤销逻辑放在了 isFile() 检查**之后**，
            //   而 approved.txt 不存在时这里直接 return ⇒ 撤销永远执行不到 ⇒
            //   sealClasses 里历史批准的 186 条（含 Alarm 等实体）永久残留 ⇒
            //   护栏每次都判 namedByUser=true 放行 ⇒ 生物继续看不见。
            //   "文件不存在"恰恰是"用户清空了批准"最常见的形式，必须当作空名单处理。
            if (!ap.isFile()) {
                revokeGone(cfg, java.util.Collections.<String>emptySet());
                return;
            }
            // 【修645】★批准名单必须可**撤销**★
            //   事故（10-28 22:57 局）：sealClasses 里积了 193 条（配置只写 1 条），
            //   其中 96 个是实体类 ⇒ 护栏看到 namedByUser=true 就放行 ⇒ 生物整类被封 ⇒ 看不见。
            //   旧代码：now2 收集了"当前批准列表"却**从头到尾没用过** ⇒ 从文件里删掉条目**不会撤销封印**，
            //   一旦批准过就永久留在 sealClasses 里（只能靠重启进程清掉）。
            //   现在：读到的条目才算批准；本次没读到的、且是我们自动加进去的 ⇒ 撤掉。
            LinkedHashSet<String> now2 = new LinkedHashSet<String>();
            for (String ln : Files.readAllLines(ap.toPath(), StandardCharsets.UTF_8)) {
                String s = ln == null ? "" : ln.trim();
                if (s.length() < 4 || s.startsWith("#")) {
                    continue;
                }
                String dot = s.split("\\|")[0].trim();
                now2.add(dot);
                if (APPROVED_RULES.contains(dot)) {
                    // 已按规则通道处理过
                } else if (dot.indexOf('*') >= 0 || dot.endsWith("$")) {
                    // 【修626-CS】批准的是**规则**（如 `yukari$*`）⇒ 进 sealMethods（前缀封印）
                    APPROVED_RULES.add(dot);
                    if (cfg != null && !cfg.sealMethods.contains(dot)) {
                        cfg.sealMethods.add(dot);
                        APPROVED_N.incrementAndGet();
                        AgentLog.warn("[修626-CS 提议] 已按你的批准纳入**规则**封印：" + dot);
                        ActionLedger.record("proposalApprovedRule", dot);
                    }
                    continue;
                }
                if (APPROVED_LAST.add(dot)) {
                    String slash = dot.replace('.', '/');
                    if (cfg != null && !cfg.sealClasses.contains(dot)) {
                        cfg.sealClasses.add(dot);
                    }
                    if (cfg != null) {
                        cfg.sealClasses.add(slash);
                    }
                    APPROVED_N.incrementAndGet();
                    AgentLog.warn("[修626-BJ 提议] 已按你的批准纳入封印：" + dot);
                    ActionLedger.record("proposalApproved", dot);
                }
            }
            // 【修645】撤销：本次没在批准文件里的条目 ⇒ 从 sealClasses 撤掉（只撤我们自动加进去的）
            revokeGone(cfg, now2);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修649】把"本次不在批准文件里的已批条目"从名单里撤掉。
     *
     * <p>抽成方法的原因：修645 的撤销逻辑写在 `poll` 的
     * `if (!ap.isFile()) return;` **之后**，于是"文件不存在"（= 批准清空的最常见形态）
     * 反而永远走不到撤销。实机 10-29 02:08 局实锤：approved.txt 不存在，
     * sealClasses 里历史批准的 186 条原封不动，实体继续被 namedByUser=true 放行封印。
     *
     * @param cfg 当前配置（可为 null，那时只清内存集合）
     * @param now2 本次批准文件里实际存在的条目；不在这个集合里的都算"被撤"
     */
    private static void revokeGone(AgentConfig cfg, java.util.Set<String> now2) {
        try {
            java.util.Iterator<String> it = APPROVED_LAST.iterator();
            while (it.hasNext()) {
                String gone = it.next();
                if (now2.contains(gone)) {
                    continue;
                }
                it.remove();
                if (cfg != null) {
                    cfg.sealClasses.remove(gone);
                    cfg.sealClasses.remove(gone.replace('.', '/'));
                }
                AgentLog.warn("[修649 撤销批准] " + gone
                        + " 已不在 terminalbane-approved.txt ⇒ 从封印名单撤掉（恢复自动判据）");
                ActionLedger.record("proposalRevoked", gone);
            }
        } catch (Throwable ignored) {
            /* 允许：撤销失败不影响已有封印，下一轮再试 */
        }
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
                + "·被拒" + SKIPPED_N.get();
    }
}
