package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1010 · D1】统一准入层：把"谁可以动我们/世界"收敛成**一个判据源 + 五类入口**。
 *
 * <p>为什么要收：现在 324 条规则各自写判据（前缀、名单、字段名…），改一条口径要翻遍文件；
 * 而 2.6 那种"平台型"对手只用一个 {@code AccessRules} 就把反射/句柄/字段全管住。
 * 本类把**判定**抽出来（{@link Gate} 五类入口 + 目标类名），执行仍留在各自闸门里
 * （{@link AccessAcl} 的写通道、mixin 的行为闸、{@code entityStoreWriteGuard} 的 PUTFIELD 丢弃…）。
 *
 * <p>三档力度与 {@link AccessAcl} 完全一致：`0` 放行 / `1` 拦我方状态 / `2` 拦 MC（enforceMc 下）/`3` 只留证。
 * 这一层**只做判定**，不写任何状态 —— 所以它可以被单测、被 A/B、被日志复现。
 */
public final class Admission {

    /** 入口分类：反射/句柄、Unsafe 内存、字段与容器写、渲染链、网络包。 */
    public enum Gate {
        REFLECTION, UNSAFE, FIELD_STORE, RENDER, PACKET
    }

    /** 判定次数（自证用）。 */
    public static final AtomicLong DECIDED = new AtomicLong();

    private Admission() {
    }

    /** 我方状态（默认拦）。 */
    public static boolean isOurs(String className) {
        return className != null && className.startsWith("com.terminalbane.");
    }

    /** 游戏本体/框架（默认只留证）。 */
    public static boolean isGame(String className) {
        return className != null
                && (className.startsWith("net.minecraft.") || className.startsWith("net.minecraftforge.")
                || className.startsWith("cpw.mods."));
    }

    /** 是否对 MC/Forge 目标真拦（读 BaneConfig，单测可无视）。 */
    public static boolean enforceMc() {
        try {
            return BaneConfig.accessAclEnforceMc;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 统一判定。入口类别目前对"目标类"采同一套三档；差异留给调用方（例如 RENDER 只看是否在册危险渲染器）。
     */
    public static int decide(Gate gate, String targetClass) {
        DECIDED.incrementAndGet();
        if (isOurs(targetClass)) {
            return 1;
        }
        if (isGame(targetClass)) {
            return enforceMc() ? 2 : 3;
        }
        return 0;
    }

    public static String line() {
        return "准入判定=" + DECIDED.get() + "（enforceMc=" + (enforceMc() ? "开" : "关") + "）";
    }
}
