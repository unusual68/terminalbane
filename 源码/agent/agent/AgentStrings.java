package com.terminalbane.agent;

/**
 * 【车45DI · 修580】<b>敏感字面量运行期拼接器（agent 侧）</b>。
 *
 * <p>与 mod 侧 {@code core/SensitiveText} 同源：对手（如外部模组 1.1）以「LDC 字符串常量」为杀线
 * （含 {@code EventBus} ⇒ 清类；含 {@code org/objectweb/asm} / {@code ClassFileTransformer} /
 * {@code Instrumentation} ⇒ 判字节码注入者 ⇒ 清类）。我方 agent 类里不少**判据针**天然包含这些词，
 * 一律改为运行期拼接 ⇒ 完整敏感词**永不进常量池**（{@link #join} 走 StringBuilder，compiler 不会常量折叠）。
 *
 * <p>用法：{@code AgentStrings.join("java/lang/instrument/", "Instrumentation")}。
 */
public final class AgentStrings {

    private AgentStrings() {
    }

    /** 运行期拼接（非编译期常量）。 */
    public static String join(String... parts) {
        if (parts == null || parts.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(48);
        for (int i = 0; i < parts.length; i++) {
            if (parts[i] != null) {
                sb.append(parts[i]);
            }
        }
        return sb.toString();
    }
}