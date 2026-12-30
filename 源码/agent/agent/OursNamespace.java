package com.terminalbane.agent;

import java.security.ProtectionDomain;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【2026-12-16】**"我方命名空间"按来源判**的单一入口。
 *
 * <p>背景：agent 管线里 30 处 `com/terminalbane/` 判断只看类名（前置就绪门 / 即时封印 /
 * 自动范围门 / fieldWriteGate / 外部模组Only 规则…）。对手模组只要把自己的类定义在
 * `com.terminalbane.*`（mods jar / 可写目录），这些闸就会把它当成"我方类"直接跳过；
 * 而真正的来源判定（{@link OursOnly}）只在调用者信任根里用，管线没用它。
 *
 * <p>本类缓存两类事实：
 * <ul>
 *   <li>{@link #isOursSource}：按 ProtectionDomain 的 CodeSource 判定（agent jar 自身 /
 *       已锁定指纹的我方 mod jar；TestMode 的 build/classes 由 OursOnly 处理）；</li>
 *   <li>{@link #FOREIGN}：确认冒充的类（小写斜杠）。确认后 {@link #isOursName} 对它返回 false，
 *       静态的"跳过我方类"判据（CallFix.isFrameworkClass / RenderSilence / BytecodeEditor …）
 *       也会把它当第三方处理。</li>
 * </ul>
 *
 * <p>判据失败时的取舍：只有"来源非空且 OursOnly 明确说不属于我方"才判冒名；
 * ProtectionDomain/CodeSource 缺失（测试/动态定义/早期加载）仍按旧行为视作我方，
 * 避免把真正我方类（尤其 selfProtect/selfBaseline）误当第三方处理。
 */
final class OursNamespace {

    private static final Set<String> FOREIGN = ConcurrentHashMap.newKeySet();

    private OursNamespace() {
    }

    /** 类名是否落在我方命名空间，且来源确实是我们（agent jar / 锁定的 mod jar）。 */
    static boolean isOursSource(String slashName, ProtectionDomain pd) {
        try {
            if (slashName == null || !slashName.startsWith("com/terminalbane/")) {
                return false;
            }
            String loc = "";
            try {
                if (pd != null && pd.getCodeSource() != null && pd.getCodeSource().getLocation() != null) {
                    loc = pd.getCodeSource().getLocation().toString();
                }
            } catch (Throwable ignored) {
                loc = "";
            }
            if (loc == null || loc.length() == 0) {
                return !isForeignImpostor(slashName);
            }
            if (OursOnly.isOursSource(loc)) {
                return true;
            }
            if (FOREIGN.add(lower(slashName))) {
                AgentLog.warn("[我方命名空间] 冒名类（来源不是我方 jar）：" + slashName.replace('/', '.')
                        + " ← " + loc + " ⇒ 按第三方处理");
            }
            return false;
        } catch (Throwable t) {
            AgentLog.count("silent:oursNamespace");
            return !isForeignImpostor(slashName);
        }
    }

    static void markForeign(String slashName) {
        try {
            if (slashName != null) {
                FOREIGN.add(lower(slashName));
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:oursNamespace");
        }
    }

    static boolean isForeignImpostor(String slashName) {
        try {
            return slashName != null && FOREIGN.contains(lower(slashName));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 名称像我方、且不是已确认的冒名者。静态守卫（无 ProtectionDomain）用这一条。 */
    static boolean isOursName(String slashName) {
        try {
            return slashName != null && slashName.startsWith("com/terminalbane/")
                    && !FOREIGN.contains(lower(slashName));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
