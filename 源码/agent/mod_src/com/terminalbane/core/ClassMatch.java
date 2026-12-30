package com.terminalbane.core;

/**
 * 【修1220】类名匹配统一入口（借鉴对手 IUniversalClassTransformer 的三档匹配语义）。
 *
 * <p>为什么需要：我方多处判据各自写 {@code startsWith/equals/contains}，
 * 口径不一（有的含点、有的含斜杠、有的区分隐藏类），新增判据时容易漏。
 * 本类只提供**纯函数式匹配 + 留痕**，不改变任何现有行为：
 * 调用方把原来的字符串判断换成这里的方法即可获得统一口径和统计。
 */
public final class ClassMatch {

    /** 匹配档位。 */
    public enum Mode { START, EXACT, CONTAINS }

    private static final java.util.concurrent.atomic.AtomicLong HITS =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private ClassMatch() {
    }

    /** 统一匹配：className 同时接受点号与斜杠两种写法；隐藏类（/0x）先归一。 */
    public static boolean matches(String className, String pattern, Mode mode) {
        if (className == null || pattern == null) {
            return false;
        }
        String c = canonical(className);
        String p = canonical(pattern);
        boolean ok;
        switch (mode) {
            case EXACT:
                ok = c.equals(p);
                break;
            case CONTAINS:
                ok = c.contains(p);
                break;
            case START:
            default:
                ok = c.startsWith(p);
                break;
        }
        if (ok) {
            HITS.incrementAndGet();
            last = mode + " " + p + " ← " + c;
        }
        return ok;
    }

    /** 便捷重载：startsWith。 */
    public static boolean starts(String className, String prefix) {
        return matches(className, prefix, Mode.START);
    }

    /** 便捷重载：equals。 */
    public static boolean exact(String className, String name) {
        return matches(className, name, Mode.EXACT);
    }

    /** 便捷重载：contains。 */
    public static boolean contains(String className, String token) {
        return matches(className, token, Mode.CONTAINS);
    }

    /** 隐藏类归一：去掉 {@code /0x…} 后缀，斜杠转点。 */
    public static String canonical(String className) {
        if (className == null) {
            return "";
        }
        String c = className.replace('/', '.');
        int at = c.indexOf("/0x");
        if (at < 0) at = c.indexOf(".0x");
        if (at > 0) {
            c = c.substring(0, at);
        }
        return c;
    }

    /** 是否隐藏类（lambda / 动态代理）。 */
    public static boolean isHidden(String className) {
        return className != null && (className.contains("/0x") || className.contains(".0x"));
    }

    /** 自证行。 */
    public static String line() {
        return "类名匹配=" + HITS.get() + " 次（末次 " + last + "）";
    }
}
