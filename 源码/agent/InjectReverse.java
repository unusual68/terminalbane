package com.terminalbane.agent;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AA · 2026-10-11】**反向点名**（补最后一个盲区）。
 *
 * <p><b>盲区是什么</b>（实机实证）：对手的 **mixin 类不走我们的变换器**（Mixin 用自己的加载链，
 * 日志里 {@code FantasyBoundary.mixin} 出现 0 次）⇒ 想在"mixin 类"上下手是做不到的。
 * 但 Mixin 会把 handler **复制进原版宿主类**，而宿主类**一定**经过我们的变换器。
 *
 * <p><b>做法（不靠配置、不猜前缀）</b>：在宿主类字节里发现 {@code <前缀>$<名字>} 形态的方法名 ⇒
 * 把前缀拿去**点名对手的 jar** 里反查（{@link InjectPrefixScan#ownerOf}）——查得到，就说明
 * "这个前缀属于某个点名对手"，**当场**把这个前缀加进封印规则（{@code 前缀$*}）并写台账/日志。
 * 于是：① 不需要人手抄前缀；② 对手换前缀/换 mod 也能自动认；③ 内容 mod（不在点名名单）的注入
 * **照旧放行**，不会误伤。
 *
 * <p>判据用 {@link InjectPrefixScan} 同一份屏蔽表（lambda/access/val$/this$/terminalbane…）。
 */
final class InjectReverse {

    /** 反向点名成功次数（自证）。 */
    public static final AtomicLong LEARNED = new AtomicLong();
    /** 【修626-CS】因过提议制而**没有当场生效**的自动规则数（"想封但先问你"）。 */
    public static final AtomicLong PROPOSED = new AtomicLong();
    /** 前缀 → 归属 jar（缓存；空串 = 查过、不属于任何点名 jar）。 */
    private static final Map<String, String> OWNER = new ConcurrentHashMap<String, String>();
    /** 学到的前缀（保持顺序，便于展示）。 */
    private static final Map<String, String> LEARNED_MAP = new LinkedHashMap<String, String>();
    /** 【CR88m】原版宿主“学到前缀但默认不封”的计数：只汇总，不逐类写 ActionLedger。 */
    private static final AtomicLong VANILLA_SKIPPED = new AtomicLong();

    private InjectReverse() {
    }

    static String cachedOwner(String prefix) {
        return OWNER.get(prefix);
    }

    static void rememberOwner(String prefix, String owner) {
        try {
            if (prefix != null) {
                OWNER.put(prefix, owner == null ? "" : owner);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 在宿主类字节里找 {@code <前缀>$…} 形态的方法名 ⇒ 反查归属 ⇒ 命中则当场加入封印规则。
     *
     *  <p>【修626-AC · 性能】改**字节级**扫描并**收敛范围**：只在"可能的宿主"（原版类 / 点名对手的类）上做，
     *  单类候选上限 24 个 —— 原来每个类都 `new String(整个类字节)` 再全量扫（几万类 × 几十 KB）
     *  是"进游戏很慢"的主因之一。 */
    static void learn(AgentConfig cfg, String hostSlash, byte[] buf) {
        try {
            if (cfg == null || buf == null || !cfg.autoSealInjected || hostSlash == null) {
                return;
            }
            if (buf.length < 64 || buf.length > 1500000) {
                return;
            }
            boolean vanillaHost = hostSlash.startsWith("net/minecraft/");
            // 【修626-CS46】★原版宿主：必须显式开启 vanillaHostSeal（或类被显式点名）才允许学规则★
            //   否则只记账不动手——这是两次启动崩（LivingEntity 重复定义）的直接闸门。
            if (vanillaHost && !cfg.vanillaHostSeal
                    && !cfg.isExplicitlyNamed(hostSlash)) {
                // 【CR88m】原版宿主默认不封是**常态**，不是“激进动作”；
                //   以前每个原版类写一条 ActionLedger（单局 1,885 条，逐行 open/flush/close）。
                //   现在只计数 + 每 10 秒最多一条进度，真正需要明细时看 AgentLog。
                long skipped = VANILLA_SKIPPED.incrementAndGet();
                if (skipped == 1L || skipped % 200L == 0L) {
                    AgentLog.throttled("injectReverseVanillaSkipped",
                            "[修626-AA] 原版宿主默认不封：已跳过 " + skipped
                                    + " 个（vanillaHostSeal=false；只计数，不逐类记台账）");
                }
                return;
            }
            boolean hostish = vanillaHost || cfg.drillCovers(hostSlash.replace('/', '.'));
            if (!hostish) {
                return;
            }
            if (FastScan.indexOf(buf, (byte) '$', 0) < 0) {
                return;
            }
            // 【修626-AC · 性能】**单趟统计**候选前缀（原来是"对每个候选各扫一遍 countAscii" = O(24n)）。
            //   一趟扫完：收集 `<小写标识符>$<标识符>` 形态并计数（最多记 32 个不同前缀）。
            java.util.Map<String, Integer> cand = new java.util.HashMap<String, Integer>();
            int i = 0;
            int n = buf.length;
            while (i < n && cand.size() <= 32) {
                if (buf[i] != '$') {
                    i++;
                    continue;
                }
                int s2 = i;
                while (s2 > 0 && FastScan.ident(buf[s2 - 1])) {
                    s2--;
                }
                int len2 = i - s2;
                if (len2 >= 3 && len2 <= 24 && i + 1 < n && FastScan.ident(buf[i + 1])) {
                    boolean lower = true;
                    for (int k = s2; k < i; k++) {
                        byte b = buf[k];
                        if (!((b >= 'a' && b <= 'z') || (b >= '0' && b <= '9') || b == '_')) {
                            lower = false;
                            break;
                        }
                    }
                    if (lower) {
                        String p2 = new String(buf, s2, len2, java.nio.charset.StandardCharsets.ISO_8859_1);
                        Integer c2 = cand.get(p2);
                        cand.put(p2, Integer.valueOf(c2 == null ? 1 : c2.intValue() + 1));
                    }
                }
                i++;
            }
            if (cand.isEmpty()) {
                return;
            }
            int lookups = 0;
            for (java.util.Map.Entry<String, Integer> e : cand.entrySet()) {
                String prefix = e.getKey();
                if (denied(prefix) || !looksLikeHandlerPrefix(prefix)) {
                    continue;
                }
                String rule = prefix + "$*";
                if (cfg.sealMethods.contains(rule)) {
                    continue;
                }
                boolean knownOwner = cachedOwner(prefix) != null;
                if (!knownOwner && e.getValue().intValue() < 2) {
                    continue;
                }
                if (lookups >= 6) {
                    break;
                }
                lookups++;
                String owner = InjectPrefixScan.ownerOf(cfg, prefix);
                if (owner == null) {
                    continue;
                }
                // 【修626-CS · 2026-10-12】★自动封印必须过提议制★
                //   缺口：proposeOnly 只管"自动判据"，这条链路过去是"学到即封"⇒
                //   "audit-first / 你点头才动手"在自动链路上是假的（2026-10-12 两次实机崩溃都从这条链路进来）。
                if (cfg.autoSealNeedsApproval
                        && !Proposals.allowAutoSealRule(cfg, rule, "反向点名："
                        + hostSlash.replace('/', '.') + " 里的注入前缀 " + prefix + "$ 归属 " + owner)) {
                    PROPOSED.incrementAndGet();
                    ActionLedger.record("injectReverseProposed", hostSlash.replace('/', '.')
                            + "｜前缀=" + prefix + "$*｜归属=" + owner
                            + "｜只写提议（批准：terminalbane-approved.txt 写一行 " + rule + "）");
                    continue;
                }
                cfg.sealMethods.add(rule);
                LEARNED.incrementAndGet();
                synchronized (LEARNED_MAP) {
                    LEARNED_MAP.put(prefix, owner);
                }
                AgentLog.warn("[修626-AA 反向点名] 宿主类 " + hostSlash.replace('/', '.')
                        + " 里发现注入 handler 前缀「" + prefix + "$」⇒ 反查到归属 " + owner
                        + " ⇒ 已当场加入封印规则（本次会话立即生效）");
                ActionLedger.record("injectReverse", hostSlash.replace('/', '.') + "｜前缀=" + prefix
                        + "$*｜归属=" + owner + "｜已加入封印规则");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 屏蔽表（与 InjectPrefixScan 同口径）。 */
    private static boolean denied(String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        for (int i = 0; i < DENY.length; i++) {
            if (p.equals(DENY[i])) {
                return true;
            }
        }
        return false;
    }

    private static final String[] DENY = {"lambda", "access", "values", "deserializelambda", "switch_table",
            "val", "this", "terminalbane", "handler", "mixinextras", "redirect", "wrap", "synthetic", "eventbus"};



    /** 给界面/自检读的一行。 */
    public static String summary() {
        try {
            StringBuilder sb = new StringBuilder("反向点名=").append(LEARNED.get())
                    .append(PROPOSED.get() > 0 ? ("（待批" + PROPOSED.get() + "）") : "");
            synchronized (LEARNED_MAP) {
                if (!LEARNED_MAP.isEmpty()) {
                    sb.append("（");
                    int n = 0;
                    for (Map.Entry<String, String> e : LEARNED_MAP.entrySet()) {
                        if (n++ >= 4) {
                            sb.append("…");
                            break;
                        }
                        sb.append(e.getKey()).append("$←").append(e.getValue()).append(' ');
                    }
                    sb.append('）');
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "反向点名=?";
        }
    }

    /** 【修626-AC】"像注入 handler 前缀"的廉价判据：全小写字母/数字/下划线、长度 3..24、至少含一个字母。
     *  <p>挡掉原版字节里那堆无关的 {@code Foo$1} / {@code Outer$Inner}（那些前缀是大写开头的类名）。 */
    static boolean looksLikeHandlerPrefix(String p) {
        try {
            if (p == null || p.length() < 3 || p.length() > 24) {
                return false;
            }
            boolean letter = false;
            for (int i = 0; i < p.length(); i++) {
                char c = p.charAt(i);
                if (c >= 'a' && c <= 'z') {
                    letter = true;
                } else if (!((c >= '0' && c <= '9') || c == '_')) {
                    return false;
                }
            }
            return letter;
        } catch (Throwable t) {
            return false;
        }
    }
}
