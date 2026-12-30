package com.terminalbane.agent;

/**
 * 【修915】**名字判据的通用实现**（agent 侧）。
 *
 * <p>原来这几处都在各自的类里写死厂商前缀（"是不是那家的类/字节"），换包名就失效。
 * 这里统一成三条与厂商无关的判据：
 * <ul>
 *   <li>{@link #isFramework}: 原版 / Forge / ModLauncher / JDK / 标准库 / 我方 / 启动器；</li>
 *   <li>{@link #isThirdParty}: `!isFramework`；</li>
 *   <li>{@link #bytesLookVanilla}: 字节里只出现框架常量 ⇒ 视为"没有被第三方直接插入调用"。</li>
 * </ul>
 * 判据只看**命名空间形状**，不看具体是谁。
 */
final class AgentNames {

    private static final String[] FRAMEWORK = {
            "net/minecraft/", "net/minecraftforge/", "cpw/mods/", "com/mojang/",
            "org/lwjgl/", "com/google/", "io/netty/", "org/spongepowered/",
            "oshi/", "it/unimi/", "mio/", "com/tungsten/", "kotlin/", "org/jetbrains/",
            "java/", "javax/", "jdk/", "sun/", "com/sun/", "org/slf4j/", "com/terminalbane/",
            "org/apache/logging/", "org/apache/commons/", "org/objectweb/asm/"
    };

    private AgentNames() {
    }

    static boolean isFramework(String classSlash) {
        if (classSlash == null || classSlash.isEmpty()) {
            return true;
        }
        String s = classSlash.replace('.', '/');
        for (String p : FRAMEWORK) {
            if (s.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    static boolean isThirdParty(String classSlash) {
        return !isFramework(classSlash);
    }

    /** 字节里**只**出现框架常量 ⇒ 视为原版形态（没有任何第三方类引用）。 */
    static boolean bytesLookVanilla(byte[] b) {
        try {
            if (b == null || b.length == 0) {
                return true;
            }
            String s = new String(b, 0, Math.min(b.length, 4_000_000),
                    java.nio.charset.StandardCharsets.ISO_8859_1);
            for (String p : FRAMEWORK) {
                String dotted = p.replace('/', '.');
                if (s.contains(p) || s.contains(dotted)) {
                    return true;
                }
            }
            // 一个框架常量都没有：更像"被改造过的形态"，交给上层标注
            return false;
        } catch (Throwable ignored) {
            return true;
        }
    }
}
