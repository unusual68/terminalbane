package com.terminalbane.agent;

import java.security.ProtectionDomain;
import java.util.Locale;

/**
 * 【第32轮修215】**来源三证**（L1 缝 1：包名伪装）。
 * <p>
 * 攻方手法：把类名 / 包名做成 {@code net/minecraft/…}、{@code org/spongepowered/…}、{@code net/minecraftforge/…}，
 * 骗过我们**按名字**的框架白名单（{@link CallFix#isFrameworkClass}）⇒ 类直接进白名单、不过我们的管道。
 * <p>
 * 反制：判定不只看名字，而是**三证**——
 * <ol>
 *   <li><b>名字</b>：是否长得像框架（前缀命中）；</li>
 *   <li><b>来源</b>：{@code ProtectionDomain.codeSource} 的 jar 路径 —— 落在 {@code /mods/} 或可写目录
 *       （{@code /sdcard}、{@code /storage}、{@code /data/local/tmp}、{@code /tmp}、{@code /mnt}）= 第三方铁证；</li>
 *   <li><b>加载器</b>：由调用方（{@code BaneTransformer}）一并参考（bootstrap / platform 才是 JDK 侧）。</li>
 * </ol>
 * 三者一对照：**名字像框架 + 来源在 mods/可写目录 ⇒ 判为“包名伪装”，按第三方处理**（不再被白名单按名放过）。
 */
public final class ClassOrigin {

    private ClassOrigin() {
    }

    /** 框架/原版常用根前缀（小写斜杠形式）——只用于“像不像框架”这一步，不作为放行依据。 */
    private static final String[] FRAMEWORK_ROOTS = {
            "net/minecraft/", "net/minecraftforge/", "com/mojang/", "cpw/mods/",
            "org/spongepowered/", "org/apache/", "com/google/", "io/netty/", "it/unimi/",
            "java/", "javax/", "jdk/", "sun/", "com/sun/", "kotlin/", "org/lwjgl/",
            // 【20261227】常见通用库根（数学 / 字节码 / 日志 / XML / 工具库）——**通用库类别**，不点名任何模组。
            //   指纹追封/来源判定把这些库当“框架”跳过：它们不是对手的“改名新类”，
            //   20:42 实机 org.joml.AxisAngle4d 被方法名指纹误命中就是缺了这一类。
            "org/joml/", "org/objectweb/", "org/slf4j/", "org/jetbrains/",
            "org/xml/", "org/w3c/", "com/ibm/", "org/fusesource/",
            "org/checkerframework/", "org/tukaani/", "oshi/", "net/jodah/",
            "com/electronwill/", "joptsimple/"
    };

    /** 可写目录（与 NativeAudit 的分级口径一致；这些位置的 jar 一定是第三方）。 */
    private static final String[] WRITABLE_ROOTS = {
            "/sdcard/", "/storage/", "/mnt/", "/data/local/tmp", "/tmp/", "/var/tmp/"
    };

    /** 取 codeSource 路径（小写；拿不到返回空串）。 */
    public static String codeSource(ProtectionDomain pd) {
        try {
            if (pd == null || pd.getCodeSource() == null || pd.getCodeSource().getLocation() == null) {
                return "";
            }
            String p = pd.getCodeSource().getLocation().getPath();
            return p == null ? "" : p.toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 名字是否“像框架”（前缀命中）。 */
    public static boolean nameLooksLikeFramework(String slashName) {
        try {
            if (slashName == null) {
                return false;
            }
            String n = slashName.toLowerCase(Locale.ROOT);
            for (int i = 0; i < FRAMEWORK_ROOTS.length; i++) {
                if (n.startsWith(FRAMEWORK_ROOTS[i])) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** jar 来源是否在 mods 目录（目录段精确匹配）。
     * <p>【第32轮修251·g5 刷屏真凶】老判据 {@code contains("/mods/")} 会命中 **{@code libraries/cpw/mods/}**
     * （ModLauncher 的包结构！）⇒ g5「名像加载器底座…移出豁免区」把 62 个真底座类 ×2 轮全点名
     * （用户日志实锤 124 行刷屏）。修250 修的 fromWritable 是另一条腿（e3 已治好：2434→8 条），
     * g5 的触发分支是 fromMods ⇒ 本刀钉它。
     * <p>现在：剥掉 union 尾巴（{@code !/}、{@code %23…}）后取 <b>jar 所在目录段</b>，只认「目录名 = mods」：
     * {@code …/versions/1.20.1-Forge580/mods/xxx.jar} ⇒ 命中；{@code …/libraries/cpw/mods/modlauncher/10.0.9/modlauncher.jar}
     * ⇒ 目录段是 {@code 10.0.9}，不命中（真底座永别误报）。 */
    public static boolean fromMods(ProtectionDomain pd) {
        try {
            String src = codeSource(pd).replace('\\', '/');
            if (src.isEmpty()) {
                return false;
            }
            int bang = src.indexOf("!/");
            if (bang >= 0) {
                src = src.substring(0, bang);
            }
            int hash = src.indexOf("%23");
            if (hash >= 0) {
                src = src.substring(0, hash);
            }
            int jar = src.lastIndexOf(".jar");
            if (jar >= 0) {
                src = src.substring(0, jar + 4);
            }
            int slash = src.lastIndexOf('/');
            String dir = slash >= 0 ? src.substring(0, slash) : "";
            return dir.endsWith("/mods") || dir.equals("mods");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** jar 来源是否在可写目录（/sdcard、/storage、/tmp …）且**不在正经居所**里。
     * <p>【第32轮修250】正经居所豁免：FCL 把整个游戏（libraries / versions / assets）装在 /storage 下 ——
     * 老判据「starts with /storage/ = 可疑」会把**全宇宙**判成可疑（e3 Lambda 哨兵 2434 行刷屏的病根、
     * 修224 熔断 862 次误判的病根、修244 g5「名像加载器」潜伏误伤的病根，三处同源）。
     * 现在：先问「是不是住在 libraries/versions/assets/jrt（正经居所）」——是 ⇒ 不算可疑；再看可写前缀。 */
    public static boolean fromWritable(ProtectionDomain pd) {
        try {
            String src = codeSource(pd);
            if (isLegitHome(src)) {
                return false;
            }
            // 【第32轮修222】真前缀判定（原来还允许 contains ⇒ 私有目录里带 "/storage/" 之类的路径会被误判为可写）
            for (int i = 0; i < WRITABLE_ROOTS.length; i++) {
                if (src.startsWith(WRITABLE_ROOTS[i])) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【第32轮修250】正经居所：游戏/依赖本体的安装位置（在可写介质上但绝非“可疑来源”）。 */
    public static boolean isLegitHome(String srcLower) {
        try {
            if (srcLower == null || srcLower.isEmpty()) {
                return false;
            }
            return srcLower.contains("/libraries/")
                    || srcLower.contains("/versions/")
                    || srcLower.contains("/assets/")
                    || srcLower.startsWith("jrt:")
                    || srcLower.contains("!/libraries/");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【第32轮修224·紧急】**硬豁免**：这些前缀即便是“框架名”也**永不当第三方**。
     * <p>根因：FCL 把 libraries（Mixin 框架、Guava）和游戏 jar 全放在 {@code /storage/}（可写）下，
     * 若只按“来源在可写目录”判伪装，就会把 **sponge/guava/原版**全部判成第三方 ⇒ 框架被我们
     * 施加第三方规则 ⇒ 启动即崩（实测 862 行误判 + ClassCastException 闪退）。
     */
    private static final String[] HARD_EXEMPT = {
            "org/spongepowered/", "com/google/", "com/mojang/", "cpw/mods/",
            "io/netty/", "it/unimi/", "org/apache/", "org/lwjgl/", "org/slf4j/",
            "kotlin/", "org/jetbrains/", "org/objectweb/", "com/electronwill/",
            "org/xml/", "org/w3c/", "com/ibm/", "de/siegmar/", "ca/weblite/"
    };

    /** 只有“原版包名”才值得判伪装（伪装别的框架对我们没有收益，只会误伤）。 */
    private static boolean disguiseWorthChecking(String slashName) {
        try {
            String n = slashName == null ? "" : slashName.toLowerCase(Locale.ROOT);
            for (int i = 0; i < HARD_EXEMPT.length; i++) {
                if (n.startsWith(HARD_EXEMPT[i])) {
                    return false;
                }
            }
            return n.startsWith("net/minecraft/") || n.startsWith("net/minecraftforge/");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【核心·第32轮修224】是否“包名伪装”。
     * <p>判据收窄为三层：①名字必须是**原版包名**（net.minecraft./net.minecraftforge.）；
     * ②且**不在硬豁免名单**里；③且 jar 来源确实在 {@code /mods/}（**只认 mods 目录**——
     * “可写目录”在这个环境里几乎处处成立，作为判据会把框架/原版一起误判，故不再使用）。
     */
    public static boolean looksDisguised(String slashName, ProtectionDomain pd) {
        try {
            if (!disguiseWorthChecking(slashName)) {
                return false;
            }
            return fromMods(pd);
        } catch (Throwable ignored) {
            return false;
        }
    }
}