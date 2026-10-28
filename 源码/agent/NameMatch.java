package com.terminalbane.agent;

import java.util.List;
import java.util.Locale;

/**
 * 【审查 P1-5】★唯一的"点名"判据★。
 *
 * <p>事故背景：同一份 {@code sealClasses} 在五处判据里得到**不同结论** ——
 * <ul>
 *   <li>{@code AgentConfig.isExplicitlyNamed}：点/斜互认 + 精确相等 + {@code *} 前缀；</li>
 *   <li>{@code BaneTransformer.matchesSealConfig}：原始 {@code contains} ⇒ **点号条目永不命中**；</li>
 *   <li>{@code matchesSealTarget}：点号归一 + contains；</li>
 *   <li>{@code BytecodeEditor} 的两处循环：原始 {@code contains}（点号不命中）；</li>
 *   <li>{@code SealGate.explicitWanted}：原始 {@code contains}。</li>
 * </ul>
 * 结果就是"点名了却没封"与"没点名却封了"都能靠**写法**触发，日志/对账单无法解释。
 *
 * <p>本类的语义（统一、可测试）：
 * <ol>
 *   <li>两边都归一：小写、点号 → 斜杠、去首尾空白；</li>
 *   <li>条目里的 {@code #方法} 在类级匹配时**剥掉**；</li>
 *   <li>{@code *} 结尾 ⇒ 前缀匹配；</li>
 *   <li>其它 ⇒ {@code class.contains(entry)}（与工程既有默认名单的短词兼容）；</li>
 *   <li>**不做反向 contains**（否则"只点名子类"会放行父类）；</li>
 *   <li>条目长度 &lt; 3 ⇒ 忽略（防 `a`/`en` 这种误伤面）。</li>
 * </ol>
 */
public final class NameMatch {

    private NameMatch() {
    }

    /** 归一化：小写 + 点号转斜杠 + 去空白。 */
    public static String norm(String s) {
        if (s == null) {
            return "";
        }
        return s.trim().replace('.', '/').toLowerCase(Locale.ROOT);
    }

    /** 类级点名（`sealClasses`）。 */
    public static boolean isNamedClass(AgentConfig cfg, String classSlash) {
        return isNamedClass(cfg == null ? null : cfg.sealClasses, classSlash);
    }

    /** 方法级点名（`sealTargets` 的 `类#方法`，类级命中也算）。 */
    public static boolean isNamedMethod(AgentConfig cfg, String classSlash, String method) {
        if (cfg == null) {
            return false;
        }
        return isNamedClass(cfg.sealClasses, classSlash) || isNamedTarget(cfg.sealTargets, classSlash, method);
    }

    /** 某类是否有任何 `sealTargets` 条目（方法名可为 null = 不限定）。 */
    public static boolean isNamedTargetClass(AgentConfig cfg, String classSlash) {
        return isNamedTarget(cfg == null ? null : cfg.sealTargets, classSlash, null);
    }

    static boolean isNamedClass(List<String> entries, String classSlash) {
        return isNamedTarget(entries, classSlash, null);
    }

    /**
     * 【修644 诊断】返回**第一个命中**的条目原文（没命中 ⇒ null）。
     *
     * <p>为什么需要：本局实机出现"配置里 sealClasses 只有 1 条，却有 17 个实体类
     * 走 `via="整类:"` 被整类封印" —— 只看日志无法判断命中的是哪一条，
     * 于是只能猜（而"记得是这样"在本仓库历史上经常是错的）。把命中条目打出来，一目了然。
     */
    public static String firstNamedEntry(AgentConfig cfg, String classSlash) {
        return firstNamedEntry(cfg == null ? null : cfg.sealClasses, classSlash);
    }

    static String firstNamedEntry(List<String> entries, String classSlash) {
        try {
            if (entries == null || entries.isEmpty() || classSlash == null) {
                return null;
            }
            String cls = norm(classSlash);
            for (int i = 0; i < entries.size(); i++) {
                String e = norm(entries.get(i));
                if (e.length() < 3) {
                    continue;
                }
                int hash = e.indexOf('#');
                if (hash >= 0) {
                    e = e.substring(0, hash);
                }
                if (e.length() < 3) {
                    continue;
                }
                boolean hit = e.endsWith("*") ? cls.startsWith(e.substring(0, e.length() - 1))
                        : cls.contains(e);
                if (hit) {
                    return entries.get(i);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：诊断函数，失败返回 null 不影响判据 */
        }
        return null;
    }

    /** 核心匹配。{@code method==null} 时只看类部分。 */
    static boolean isNamedTarget(List<String> entries, String classSlash, String method) {
        try {
            if (entries == null || entries.isEmpty() || classSlash == null) {
                return false;
            }
            String cls = norm(classSlash);
            if (cls.isEmpty()) {
                return false;
            }
            String meth = method == null ? null : method.trim().toLowerCase(Locale.ROOT);
            for (String raw : entries) {
                if (raw == null) {
                    continue;
                }
                String e = norm(raw);
                if (e.isEmpty()) {
                    continue;
                }
                String eMethod = null;
                int hash = e.indexOf('#');
                if (hash >= 0) {
                    eMethod = e.substring(hash + 1);
                    e = e.substring(0, hash);
                }
                if (e.isEmpty() || e.length() < 3) {
                    continue;
                }
                // 方法限定：条目带 #方法 且我们查的是方法 ⇒ 方法名也要匹配（前缀/相等）
                if (method != null && eMethod != null && !eMethod.isEmpty()) {
                    boolean mOk = meth.equals(eMethod) || meth.startsWith(eMethod);
                    if (!mOk) {
                        continue;
                    }
                }
                if (e.endsWith("*")) {
                    if (cls.startsWith(e.substring(0, e.length() - 1))) {
                        return true;
                    }
                    continue;
                }
                if (cls.contains(e)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            AgentLog.count("silent:NameMatch");
        }
        return false;
    }
}
