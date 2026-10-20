package com.terminalbane.core;

/**
 * 【接手轮 · 2026-10-17】反「幻想境界(FantasyBoundary)」的**纯判据**（不 import 任何 Minecraft 类）。
 *
 * <p>为什么单独抽一个类：这些判据是"打不打得准"的关键，必须能**离线单测**（`tests/TestBoundaryNames.java`）。
 * 放在 {@link BoundaryPurge} 里就得把整个 Minecraft 拖进测试类路径，等于测不了。
 *
 * <p>依据全部来自**对手 jar 的实测**（不是猜）：
 * <ul>
 *   <li>代理容器都在 `net.minecraft.FantasyBoundary.util.proxy.*`（9 个：ProxyInt2ObjectMap /
 *       ProxyClassInstanceMultiMap / ProxyHashMap / ProxyConcurrentHashMap / ProxyInt2ObjectMapForTrackedEntity /
 *       ProxyListForAllInstances / ProxyMapForByClass / ProxySet / ProxySetForSeenBy）；</li>
 *   <li>守护线程名含 `Yukari-Guardian`（其 jar 内字符串）。</li>
 * </ul>
 */
public final class BoundaryNames {

    private BoundaryNames() {
    }

    /** 对手代理容器所在包（**小写**比较，避免大小写写错就失效）。 */
    private static final String PROXY_PKG = "net.minecraft.fantasyboundary.util.proxy.";
    /** 守护线程名的归一化特征（去掉连字符后比较，`Yukari-Guardian` 与 `YukariGuardian` 都能命中）。 */
    private static final String GUARDIAN_TOKEN = "yukariguardian";

    /** 是不是对手的代理容器（按**类名**判，绝不加载他们的类）。 */
    public static boolean isTheirProxy(String className) {
        if (className == null || className.isEmpty()) {
            return false;
        }
        return className.toLowerCase(java.util.Locale.ROOT).startsWith(PROXY_PKG);
    }

    /** 他们所有类的共同包名特征（实测：`net.minecraft.FantasyBoundary.*` —— 连包名都伪装成原版）。 */
    private static final String THEIR_TOKEN = "fantasyboundary";

    /** 是不是他们（幻想境界）的类/实体（按类名 contains，大小写不敏感）。 */
    public static boolean isTheirClass(String className) {
        if (className == null || className.isEmpty()) {
            return false;
        }
        return className.toLowerCase(java.util.Locale.ROOT).contains(THEIR_TOKEN);
    }

    /** 是不是对手的守护线程（按线程名；连字符可有可无、大小写不敏感）。 */
    public static boolean isGuardianThreadName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        String low = name.toLowerCase(java.util.Locale.ROOT).replace("-", "").replace("_", "");
        return low.contains(GUARDIAN_TOKEN);
    }

    /** 对手的 9 个代理容器类名（给日志/文档用；不参与判定）。 */
    public static final String[] PROXY_SIMPLE_NAMES = {
            "ProxyInt2ObjectMap", "ProxyInt2ObjectMapForTrackedEntity", "ProxyClassInstanceMultiMap",
            "ProxyHashMap", "ProxyConcurrentHashMap", "ProxyListForAllInstances", "ProxyMapForByClass",
            "ProxySet", "ProxySetForSeenBy",
    };
}
