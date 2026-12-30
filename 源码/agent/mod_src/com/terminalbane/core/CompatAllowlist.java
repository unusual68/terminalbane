package com.terminalbane.core;

/**
 * 兼容判定的占位接口。
 *
 * <p>旧实现按第三方模组包名硬编码白名单，这会把具体实现变成特殊目标并且无法覆盖未知实现。
 * 现在不维护任何第三方名单；调用方应依据公开 API、集合契约和结构护栏做通用判断。
 */
public final class CompatAllowlist {
    private CompatAllowlist() {
    }

    /** 不按类名判断兼容库；返回 false 让调用方走通用结构路径。 */
    public static boolean isKnownCompatClass(String className) {
        return false;
    }

    public static boolean isKnownCompatClass(Class<?> type) {
        return false;
    }

    public static String libOf(String className) {
        return "";
    }

    public static String line() {
        return "兼容白名单=无硬编码名单";
    }
}
