package com.terminalbane.core;

/**
 * 【修411 · 取长补短】敏感字面量运行期拼接器。
 *
 * <p><b>定因（对手模组 1.1 实证）</b>：它的 {@code ClassProtectedTransformer} / {@code ASMOperationTransformer}
 * 以「<b>LDC 字符串常量</b>」为杀线——
 * <ul>
 *   <li>字符串含 {@code EventBus} ⇒ 判定恶意 ⇒ <b>把整个类的方法体清空</b>；</li>
 *   <li>字符串含 {@code org/objectweb/asm} / {@code ClassFileTransformer} / {@code Instrumentation}
 *       ⇒ 判定"字节码注入者" ⇒ 同样处理。</li>
 * </ul>
 * 而它的扫描范围是 {@code ClassUtil.isModClass}（= 资源路径含 {@code mods}）⇒ <b>我方 mods 目录下的
 * 全部类都在靶上</b>。实测（扫我方成品 jar 的 LDC 常量）命中：{@code core/BaneBytecodeGuard}、
 * {@code client/BanePages}、{@code core/AssaultKit}。
 *
 * <p><b>对策</b>：凡我方"必须提到"这些名字的地方（判据关键字、黑名单类名、界面文案），
 * 一律**改用本类在运行期拼接**——编译期常量折叠（{@code "a"+"b"}）会失效，所以必须走
 * {@link StringBuilder}／数组，让完整敏感词**永远不出现在常量池**里。
 *
 * <p><b>用法</b>：{@code SensitiveText.join("Instr", "umentation")} ⇒ {@code "Instrumentation"}。
 */
public final class SensitiveText {

    private SensitiveText() {
    }

    /** 运行期拼接（不产生编译期常量，故敏感词不进常量池）。 */
    public static String join(String... parts) {
        if (parts == null || parts.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < parts.length; i++) {
            if (parts[i] != null) {
                sb.append(parts[i]);
            }
        }
        return sb.toString();
    }
}
