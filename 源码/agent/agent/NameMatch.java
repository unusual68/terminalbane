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

    /** 归一化：小写 + 点号转斜杠 + 去空白。 */
    /** 【修654】归一化结果缓存：本局 1787 行日志背后是 193 条名单 × 每方法一遍 norm()
     *  （trim + replace + toLowerCase 每次都分配新串）⇒ 启动期大量临时对象与 GC。
     *  归一化是纯函数，缓存不改变语义；上限 4096、超限不再写入，不会无限增长。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> NORM_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, String>();
    private static final int NORM_CACHE_MAX = 32768;   // 【20261225】4096→32768：全返回批量匹配时超限后反复 trim/replace/toLowerCase（帧热点 4–13%）

    public static String norm(String s) {
        if (s == null) {
            return "";
        }
        String cached = NORM_CACHE.get(s);
        if (cached != null) {
            return cached;
        }
        String v = s.trim().replace('.', '/').toLowerCase(Locale.ROOT);
        if (s.length() <= 200 && NORM_CACHE.size() < NORM_CACHE_MAX) {
            NORM_CACHE.putIfAbsent(s, v);
        }
        return v;
    }

    /** 测试用：清空归一化缓存。 */
    static void resetNormCache() {
        NORM_CACHE.clear();
        ENTRY_CACHE.clear();
    }

    // 只缓存不可变条目，不缓存名单命中。热写、替换、排序仍由调用处的实时列表决定。
    private static final java.util.concurrent.ConcurrentMap<String, NameMatch> ENTRY_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, NameMatch>();
    private final String part;
    private final String methodPart;
    private final boolean prefix;

    private NameMatch(String normalized) {
        int hash = normalized.indexOf('#');
        String cls = hash < 0 ? normalized : normalized.substring(0, hash);
        methodPart = hash < 0 ? "" : normalized.substring(hash + 1);
        prefix = cls.endsWith("*");
        // 旧判据先检查长度再去星号，ab* 有效，a* 无效。
        part = cls.length() < 3 ? null : prefix ? cls.substring(0, cls.length() - 1) : cls;
    }

    private static NameMatch entry(String raw) {
        NameMatch parsed = ENTRY_CACHE.get(raw);
        if (parsed != null) return parsed;
        parsed = new NameMatch(norm(raw));
        if (raw.length() <= 512 && ENTRY_CACHE.size() < 4096) ENTRY_CACHE.putIfAbsent(raw, parsed);
        return parsed;
    }

    private boolean matches(String cls) {
        return part != null && (prefix ? cls.startsWith(part) : cls.contains(part));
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

    /**
     * 【20261222 · 方法体级哑火】只认 `sealTargets` 里**带 `#方法`** 的点名条目（整类条目不参与）。
     *
     * <p>用途：{@code LifeSourceTargets} / 字段写入者扫描把现场取证到的方法（如 {@code cwDefence}）
     * 写进 {@code sealTargets} 后，方法体封印路径据此**精确放行该方法的引用返回** ——
     * 只封点名的那一个方法，不把整类 {@code sealClasses} 的引用返回规则一并放宽。
     *
     * <p>判据与 {@link #isNamedTarget} 同源：类部分 norm 后按 `*` 前缀 / contains 匹配；
     * 方法名（归一后）必须与条目的 `#方法` **精确相等**。
     */
    public static boolean isNamedTargetMethod(AgentConfig cfg, String classSlash, String method) {
        if (cfg == null || method == null) {
            return false;
        }
        try {
            List<String> entries = cfg.sealTargets;
            if (entries == null || entries.isEmpty() || classSlash == null) {
                return false;
            }
            String cls = norm(classSlash);
            if (cls.isEmpty()) {
                return false;
            }
            String meth = method.trim().toLowerCase(Locale.ROOT);
            if (meth.isEmpty()) {
                return false;
            }
            for (String raw : entries) {
                if (raw == null) {
                    continue;
                }
                NameMatch rule = entry(raw);
                if (meth.equals(rule.methodPart) && rule.matches(cls)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            AgentLog.count("silent:NameMatch");
        }
        return false;
    }

    static boolean isNamedClass(List<String> entries, String classSlash) {
        return isNamedTarget(entries, classSlash, null);
    }

    /**
     * 【修1289】★结构全返回的目标匹配★（比 {@link #isNamedTarget} 更严：**整类名不再前缀误伤**）。
     *
     * <p>要治的病：`structuralTargets` 原来用裸 `contains`，填 `com.foo.Bar` 会同时命中
     * `com.foo.BarBaz` / `x.com.foo.BarPlus` —— 这是"点名一个类、封了一族"的静默扩大化。
     *
     * <p>规则（都能用一句话讲清）：
     * <ol>
     *   <li>{@code *} 结尾 ⇒ 前缀（显式要通配，才给通配）；</li>
     *   <li>整类名相同 ⇒ 命中；</li>
     *   <li>"包前缀"：命中点后面必须是 {@code /}（`com/foo` 命中 `com/foo/Bar`，不命中 `com/foobar`）；</li>
     *   <li>段边界子串：命中点前面必须是 {@code /}，后面是串尾或 {@code /}、{@code $}；</li>
     *   <li>**看起来像完整类名**（含 {@code /} 且最后一段首字母大写）的条目，**不再退回 contains**；
     *       短词/包名（如 `某实体`）仍按子串匹配，兼容既有写法。</li>
     * </ol>
     * 判据纯度：只做字符串运算，不加载类、不反射 —— 可在 ClassFileTransformer 里安全调用。
     */
    public static boolean structuralHit(String classSlash, String entry) {
        try {
            if (classSlash == null || entry == null) {
                return false;
            }
            // 【20261225】隐藏类兼容：pkg/Cls+0x…、pkg.Cls/0x… 先剥隐藏后缀再按基类名匹配；
            //   目标条目本身若显式写成带 /0x/+0x 的形态也剥掉（与"按基类名登记"兼容）。
            String raw = HiddenAccess.stripHiddenSuffix(entry.trim());
            int h = raw.indexOf('#');
            if (h > 0) {
                raw = raw.substring(0, h).trim();
            }
            if (raw.length() < 5) {
                return false;
            }
            String cls = norm(HiddenAccess.stripHiddenSuffix(classSlash));
            if (cls.isEmpty()) {
                return false;
            }
            if (raw.endsWith("*")) {
                String pre = norm(raw.substring(0, raw.length() - 1));
                return !pre.isEmpty() && cls.startsWith(pre);
            }
            String e = norm(raw);
            // 短词原本最终也走 contains；边界命中必然是子串，反之无额外条件。
            if (e.indexOf('/') < 0) return cls.contains(e);
            if (cls.equals(e)) {
                return true;
            }
            if (cls.startsWith(e) && cls.length() > e.length()) {
                char nx = cls.charAt(e.length());
                if (nx == '/' || nx == '$') {
                    return true;   // 包前缀 / 内部类（Bar 命中 Bar$Inner）
                }
            }
            // 等价于 indexOf("/" + e)：仅验证首个左边界命中，右边界失败也不再查下一个。
            for (int at = cls.indexOf(e, 1); at >= 0; at = cls.indexOf(e, at + 1)) {
                if (cls.charAt(at - 1) != '/') continue;
                int end = at + e.length();
                return end == cls.length() || cls.charAt(end) == '/' || cls.charAt(end) == '$';
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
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
                String raw = entries.get(i);
                if (raw != null && entry(raw).matches(cls)) {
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
                NameMatch rule = entry(raw);
                if (meth != null && !rule.methodPart.isEmpty() && !meth.equals(rule.methodPart)) continue;
                if (rule.matches(cls)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            AgentLog.count("silent:NameMatch");
        }
        return false;
    }
}
