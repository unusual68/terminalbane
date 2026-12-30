package com.terminalbane.agent;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-BC · 2026-10-11】**永不触碰名单** —— 装载器/配置/库/JDK 的类，一个字节都不动。
 *
 * <p><b>为什么必须有一条"铁律"</b>（实机崩溃复盘，2026-10-11 20:29）：
 * 我们新加的**指纹追封（修626-AM）**把 <b>NightConfig</b> 的
 * {@code com.electronwill.nightconfig.core.file.WriteAsyncFileConfig} 误判成"对手改名的新类"，
 * 封了它 <b>31 个方法</b>。而 <b>Forge 正是用 NightConfig 读 {@code mods.toml} 的</b> ⇒
 * FML 报 {@code Missing ModLoader in file (forge-…-universal.jar)} ⇒
 * {@code Failed to find system mod: minecraft} ⇒ **开不了游戏**（且换掉任何 mod 都没用，因为封印是每局重做的）。
 *
 * <p>教训：**"按形状判定对手"永远会有假阳性**，而这类假阳性一旦落在**装载器的必经路径**上，就是"游戏直接开不了"。
 * 所以这里立一条**不可协商**的白名单：命中前缀的类，**不封印、不剥覆写、不改调用点、不碰任何字节**。
 *
 * <p>名单可用配置 {@code neverTouch} 覆盖（逗号分隔，斜杠式前缀）；{@code neverTouchDefault=true} 表示
 * 在内置名单之外再追加。被拦下的类会**每类只告警一次**并计入 {@code neverTouchSkip}，A2 自检里能看见。
 */
final class NeverTouch {

    /** 内置名单：装载器 / 配置 / 字节码库 / JDK / 常用库 —— 这些是"游戏能不能开起来"的必经路径。 */
    private static final String[] DEFAULT = {
            "com/electronwill/",      // NightConfig —— Forge 读 mods.toml 就靠它（本次崩溃元凶）
            "net/minecraftforge/",    // Forge 本体
            "cpw/mods/",              // ModLauncher / SecureJarHandler
            "org/spongepowered/",     // Mixin
            "com/llamalad7/",         // MixinExtras（Mixin 框架扩展；被压平会让使用它的所有 Mixin 失效）
            "org/objectweb/asm/",     // ASM
            "java/", "javax/", "jdk/", "sun/", "com/sun/",          // JDK
            "io/netty/", "it/unimi/", "org/apache/", "com/google/", // 网络/压缩/工具
            "org/lwjgl/", "com/mojang/", "org/slf4j/", "org/log4j/",
            "moe/yushi/authlibinjector/",                            // 登录链路（封它会让你登不上）
            "kotlin/", "oshi/", "net/jodah/", "com/github/"
    };

    private static final Set<String> EXTRA = ConcurrentHashMap.newKeySet();
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();
    private static volatile boolean useDefault = true;
    public static final AtomicLong SKIPPED = new AtomicLong();
    private static volatile String lastNote = "-";

    private NeverTouch() {
    }

    /** 开局装载名单（cfg.neverTouch 追加）。 */
    static void load(AgentConfig cfg) {
        try {
            useDefault = cfg == null || cfg.neverTouchDefault;
            EXTRA.clear();
            if (cfg != null && cfg.neverTouch != null) {
                for (String s : cfg.neverTouch.split("[,;\\s]+")) {
                    String t = s == null ? "" : s.trim();
                    if (t.length() < 3) {
                        continue;
                    }
                    String slash = t.replace('.', '/');
                    if (!slash.endsWith("/")) {
                        slash = slash + "/";
                    }
                    EXTRA.add(slash);
                }
            }
            AgentLog.info("[修626-BC 永不触碰] 已装载：内置 " + (useDefault ? DEFAULT.length : 0)
                    + " 条 + 追加 " + EXTRA.size() + " 条（命中者一个字节都不改）");
        } catch (Throwable ignored) {
        }
    }

    /** 【修626-BH · 2】★看来源★：框架名 + **来源在 mods/**（第三方）⇒ **不受保护**（照打）。
     *  <p>治"对手把类命名成 net.minecraftforge.** / com.mojang.** 来躲进我们的保护里"。
     *  真正的框架/库类来源不在 mods ⇒ 照旧受保护（不会把游戏搞崩）。 */
    static boolean isProtected(String slash, java.security.ProtectionDomain pd) {
        try {
            if (!isProtected(slash)) {
                return false;
            }
            // 【修1050】审查 P1-12：只有**真正的框架名**才做"冒名取消"。
            //   旧实现只要 jar 在 mods/ 下就取消保护 ⇒ 大量 shade 进 mod 的库（com.electronwill.nightconfig
            //   最典型）重新可封 ⇒ 重演"封 NightConfig ⇒ FML 读不了 mods.toml ⇒ 开不了游戏"。
            //   库名（asm/netty/kotlin/nightconfig/…）永远保护，不管来源。
            if (pd != null && ClassOrigin.fromMods(pd) && isImpostorableFrame(slash)) {
                IMPOSTOR.incrementAndGet();
                if (WARNED.size() < 12 && IMPOSTORN.add(slash)) {
                    AgentLog.warn("[修626-BH 永不触碰·看来源] " + slash.replace('/', '.')
                            + " 是**框架名但来源在 mods/**（冒名）⇒ **不再受永不触碰保护**（照打）");
                }
                return false;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    /** 【修1050】审查 P1-12：只允许对这三类"框架名"做冒名取消（库名永远保护）。 */
    private static boolean isImpostorableFrame(String slash) {
        try {
            if (slash == null) {
                return false;
            }
            return slash.startsWith("net/minecraft/") || slash.startsWith("net/minecraftforge/")
                    || slash.startsWith("com/mojang/") || slash.startsWith("cpw/mods/");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 因"框架名冒名"而取消保护次数。 */
    public static final AtomicLong IMPOSTOR = new AtomicLong();
    private static final Set<String> IMPOSTORN = ConcurrentHashMap.newKeySet();

    /** 这个类是不是"绝对不碰"。 */
    static boolean isProtected(String slash) {
        try {
            if (slash == null || slash.length() < 3) {
                return false;
            }
            // 【审查 P1-1】旧实现是精确 contains，而 EXTRA 存的是带尾 '/' 的**前缀**
            //   ⇒ 配置 neverTouch=com.electronwill 100% 不生效（NightConfig 场景就是这么漏的）。
            for (String pre : EXTRA) {
                if (pre != null && !pre.isEmpty() && slash.startsWith(pre)) {
                    return true;
                }
            }
            if (!useDefault) {
                return false;
            }
            for (int i = 0; i < DEFAULT.length; i++) {
                if (slash.startsWith(DEFAULT[i])) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 拦下并记账（每类只刷一次日志）。 */
    static void noteSkip(String slash) {
        try {
            SKIPPED.incrementAndGet();
            lastNote = slash == null ? "-" : slash.replace('/', '.');
            // 【修626-BE】★不再逐类刷屏★：只报**前 5 个样例**，其余只计数（计数在 A2 自检里）
            if (slash != null && WARNED.add(slash) && WARNED.size() <= 5) {
                AgentLog.warn("[修626-BC 永不触碰] 样例（" + WARNED.size() + "/5）：跳过一个字节都不改："
                        + slash.replace('/', '.') + "（装载器/配置/库/JDK 的必经路径按其铁律一律不碰）");
                if (WARNED.size() == 5) {
                    AgentLog.info("[修626-BC 永不触碰] 后续同类**只计数、不再逐条打印**"
                            + "（总数见自检行的「永不触碰=跳过N次」）");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static String summary() {
        return "永不触碰=跳过" + SKIPPED.get() + "/冒名取消" + IMPOSTOR.get() + "次（最近：" + lastName() + "）";
    }

    private static String lastName() {
        String n = lastNote;
        return n == null || n.length() == 0 ? "-" : (n.length() > 48 ? n.substring(0, 48) + "…" : n);
    }

    /** 供自检/测试用：把名单打印成一行。 */
    static String describe() {
        StringBuilder sb = new StringBuilder();
        if (useDefault) {
            for (int i = 0; i < DEFAULT.length; i++) {
                sb.append(DEFAULT[i]).append(' ');
            }
        }
        for (String s : EXTRA) {
            sb.append(s).append(' ');
        }
        return sb.toString().trim().toLowerCase(Locale.ROOT);
    }
}
