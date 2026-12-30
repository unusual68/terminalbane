package com.terminalbane.core;

/**
 * 【20261222 · 规则合规】“难杀实体”通用分类门面（纯逻辑，不引用任何 Minecraft 类）。
 *
 * <p>不再按第三方包名/类名点名。分类只依据**运行期行为会话**：
 * {@link NeutralizeSession} 记录的自愈类（静态复活标志/血条缓存/监听器/自愈方法）或
 * {@link KillStateTable} 的已抹除状态。这样对任何模组实体一视同仁，也不误伤普通模组生物。
 */
public final class ImmortalClass {

    /** 通用种类（只用于开关与诊断，不再对应具体第三方模组）。 */
    public enum Kind {
        NONE,
        /** 已建立通用中和会话、或检测到自愈/复活行为的实体类。 */
        SELF_HEALING
    }

    private ImmortalClass() {
    }

    /** 按类名查询是否已有“整类中和”会话；不依赖任何第三方名字。 */
    public static Kind classifyName(String className) {
        try {
            if (className == null || className.isEmpty()) {
                return Kind.NONE;
            }
            return NeutralizeSession.isClassWide(className) ? Kind.SELF_HEALING : Kind.NONE;
        } catch (Throwable ignored) {
            return Kind.NONE;
        }
    }

    public static boolean isImmortalName(String className) {
        return classifyName(className) != Kind.NONE;
    }

    public static String kindName(Kind kind) {
        return kind == Kind.SELF_HEALING ? "自愈实体" : "-";
    }
}
