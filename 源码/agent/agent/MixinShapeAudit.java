package com.terminalbane.agent;

import java.nio.charset.StandardCharsets;

/**
 * 【第32轮修215】**Mixin 形态审计**（L1 缝 3：形态不在封印判定里 —— 封印第 4 天然短板）。
 * <p>
 * 已知边界（修212 / 攻防推演都记过）：我们的 Mixin 封印只认 sponge 生成的
 * {@code handler$<hash>$<modid>$<name>} 形态。攻方换形态就能躲：
 * <ul>
 *   <li>{@code @Overwrite} / 合并方法（不产生 handler$ 调用点）；</li>
 *   <li>非常规注入点（改写而非调用）；</li>
 *   <li>自研注入系统（如外部模组 WzzMixin：不注入 handler$，直接往原版方法里插外部静态调用）。</li>
 * </ul>
 * 这一类**没法靠命名判据封印**（只能靠调用点哑火兜底），所以本类的职责是**让它可见**：
 * 是 Mixin 类、却不带 {@code handler$} ⇒ 记一条，标明“封印覆盖不到、已靠调用点哑火兜底”。
 */
public final class MixinShapeAudit {

    private MixinShapeAudit() {
    }

    private static final byte[] MIXIN_ANNO =
            "Lorg/spongepowered/asm/mixin/Mixin;".getBytes(StandardCharsets.UTF_8);
    private static final byte[] HANDLER = "handler$".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OVERWRITE =
            "Lorg/spongepowered/asm/mixin/Overwrite;".getBytes(StandardCharsets.UTF_8);
    private static final byte[] INJECT =
            "Lorg/spongepowered/asm/mixin/injection/Inject;".getBytes(StandardCharsets.UTF_8);
    private static final byte[] REDIRECT =
            "Lorg/spongepowered/asm/mixin/injection/Redirect;".getBytes(StandardCharsets.UTF_8);

    /**
     * 报告“形态未覆盖”的 Mixin；常规形态（带 handler$）或不是 Mixin 类返回 null。
     */
    public static String scan(byte[] classfileBuffer) {
        try {
            if (classfileBuffer == null || classfileBuffer.length < 32) {
                return null;
            }
            if (!contains(classfileBuffer, MIXIN_ANNO)) {
                return null;
            }
            if (contains(classfileBuffer, HANDLER)) {
                return null; // 常规形态：封印判定覆盖得到，无需报告
            }
            String form;
            if (contains(classfileBuffer, OVERWRITE)) {
                form = "@Overwrite / 合并方法（不产生 handler$ 调用点）";
            } else if (contains(classfileBuffer, REDIRECT)) {
                form = "@Redirect（改写调用而非注入调用点）";
            } else if (contains(classfileBuffer, INJECT)) {
                form = "非常规 @Inject（未生成 handler$ 命名）";
            } else {
                form = "自研注入形态（不注入 handler$，可能直接往原版方法插外部调用）";
            }
            return "Mixin 形态=" + form + " → 封印判定覆盖不到（已知边界），已由调用点哑火兜底；"
                    + "若见它反复复活，优先查它的注入目标方法";
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 朴素字节包含（both ASCII-safe sequences；UTF-8 里不会出现误配）。 */
    private static boolean contains(byte[] hay, byte[] needle) {
        if (hay == null || needle == null || needle.length == 0 || hay.length < needle.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}