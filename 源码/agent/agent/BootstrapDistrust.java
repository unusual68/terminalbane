package com.terminalbane.agent;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修215】**引导域降信任**（L1 缝 4：往 bootstrap 域塞类）。
 * <p>
 * 攻方手法（对手 HiddenBridgeModule 就是这么干的）：{@code appendToBootstrapClassLoaderSearch} /
 * 往引导域塞 jar，让自己的类以 {@code loader == null} 的身份进来 —— 这类位置**正常只该有
 * 原版 / JDK / 框架类**；一旦出现第三方，本身就是"被注入"的铁证。
 * <p>
 * 旧行为（修152）：只记一条日志。
 * <p>
 * 新行为：**列为"不信任源"**，并在后续每次 transform 时**整体按第三方处理**
 * （走重型守卫：类定义封锁 / 反射链哑火 / 循环打破…），不再因为"看起来像框架"或"loader 是引导域"
 * 而被按名放过。
 */
public final class BootstrapDistrust {

    private BootstrapDistrust() {
    }

    /** 上限（防被灌爆）。 */
    private static final int MAX = 200;

    /** 不信任源（斜杠形式类名）。 */
    private static final Set<String> UNTRUSTED =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    /** 记一个引导域不信任源；返回 true 表示新加入。 */
    public static boolean mark(String slashName) {
        try {
            if (slashName == null || slashName.isEmpty() || UNTRUSTED.contains(slashName)) {
                return false;
            }
            if (UNTRUSTED.size() >= MAX) {
                return false;
            }
            UNTRUSTED.add(slashName);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 是否已被列为引导域不信任源。 */
    public static boolean isUntrusted(String slashName) {
        try {
            return slashName != null && UNTRUSTED.contains(slashName);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 当前不信任源数量（统计用）。 */
    public static int size() {
        try {
            return UNTRUSTED.size();
        } catch (Throwable ignored) {
            return 0;
        }
    }
}