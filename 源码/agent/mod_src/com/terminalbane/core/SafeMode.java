package com.terminalbane.core;

import java.io.File;

/**
 * 【2026-10-21】**安全模式的单一入口**（mod 侧）。
 *
 * <p>背景：安全模式原先有三个入口，各自读自己的东西：
 * <ul>
 *   <li>{@link SafeModeMixinPlugin} 读系统属性 {@code -Dterminalbane.safeMode=1}、marker 文件、配置文件；</li>
 *   <li>agent 的 {@code AgentConfig} 读系统属性 + marker；</li>
 *   <li>{@code BaneConfig} **只读配置文件**。</li>
 * </ul>
 * 于是 "WorldHealthCanary 自动写 marker" 之后，下一局会出现
 * <b>mixin 全跳过、agent 封印停手，但 mod 运行期仍然在动手</b>的“半安全模式”。
 *
 * <p>本类只负责回答一个问题：**外部是否要求安全模式**（系统属性或 marker）。
 * 配置文件里的 {@code safeMode=} 仍由 {@link BaneConfig} 自己读；本类不依赖 BaneConfig，
 * 因此可以在 mixin 插件加载的极早期安全调用。
 *
 * <p>测试用 {@code -Dtb.safemode.marker=<临时文件>} 覆盖 marker 路径，避免碰实机取证目录。
 */
public final class SafeMode {

    /** 系统属性：显式要求安全模式。 */
    public static final String PROPERTY = "terminalbane.safeMode";

    /** 安全模式 marker 文件（存在即安全模式）。 */
    public static final String MARKER = "/storage/emulated/0/FCL/terminalbane-safemode.txt";

    /** 测试用 marker 路径覆盖（默认走 {@link #MARKER}）。 */
    public static final String MARKER_PROPERTY = "tb.safemode.marker";

    private SafeMode() {
    }

    /** 系统属性或 marker 文件是否要求安全模式（与 agent 侧保持同一口径）。 */
    public static boolean externalRequested() {
        try {
            if ("1".equals(System.getProperty(PROPERTY, "0"))) {
                return true;
            }
        } catch (Throwable ignored) {
            /* 允许：SecurityManager / 受限环境读不到属性时按“未要求”处理 */
        }
        try {
            File f = new File(markerPath());
            if (f.isFile()) {
                return true;
            }
        } catch (Throwable ignored) {
            /* 允许：路径不可读时按“未要求”处理；不能因为读不到 marker 就把功能全关 */
        }
        return false;
    }

    /** marker 文件路径（测试可通过 {@link #MARKER_PROPERTY} 覆盖）。 */
    public static String markerPath() {
        try {
            String p = System.getProperty(MARKER_PROPERTY, "");
            if (p != null && !p.isEmpty()) {
                return p;
            }
        } catch (Throwable ignored) {
            /* 允许：读取测试属性失败时退回默认路径 */
        }
        return MARKER;
    }
}
