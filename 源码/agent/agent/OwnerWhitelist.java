package com.terminalbane.agent;

import java.util.ArrayList;
import java.util.List;

/**
 * 【修308】owner 白名单（**客观、非对手名单**）。
 *
 * <p>用途：判断一个字节码调用点的 owner 是否属于「原版 / Forge / JDK / 常见库 / 我方」。
 * <ul>
 *   <li>{@link #isFrameworkOwner(String)}：白名单内 ⇒ 正常；</li>
 *   <li>{@link #isForeignOwner(String)}：白名单外 ⇒ **原版类里出现这种 owner 只可能是被注入的**
 *       ⇒ 用作「coremod 注入痕」判据（修308）。</li>
 * </ul>
 *
 * <p>白名单可按 properties {@code ownerWhitelistExtra}（逗号分隔，斜杠形式）追加 —— 万一某个良性库
 * 被误判，用户可自行加白。
 */
public final class OwnerWhitelist {

    /** 基础白名单前缀（斜杠形式）。 */
    private static final String[] BASE = {
            "java/", "javax/", "jdk/", "sun/", "com/sun/",
            "com/mojang/", "net/minecraft/", "net/minecraftforge/",
            "org/spongepowered/", "org/apache/", "org/slf4j/", "org/objectweb/", "org/ow2/",
            "org/jetbrains/", "org/lwjgl/", "org/joml/", "org/antlr/", "org/jline/",
            "org/fusesource/", "org/checkerframework/", "org/tukaani/",
            "io/netty/", "com/google/", "it/unimi/", "joptsimple/", "oshi/",
            "net/jodah/", "com/electronwill/",
            "cpw/mods/", "com/terminalbane/"
    };

    private static volatile String[] EXTRA = new String[0];

    private OwnerWhitelist() {
    }

    /** 启动时调用一次：装载用户追加的白名单。 */
    public static void init(AgentConfig cfg) {
        try {
            if (cfg == null || cfg.ownerWhitelistExtra == null || cfg.ownerWhitelistExtra.trim().isEmpty()) {
                EXTRA = new String[0];
                return;
            }
            List<String> out = new ArrayList<String>();
            String[] parts = cfg.ownerWhitelistExtra.split(",");
            for (int i = 0; i < parts.length; i++) {
                String s = parts[i].trim().replace('.', '/');
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
            EXTRA = out.toArray(new String[0]);
        } catch (Throwable ignored) {
            EXTRA = new String[0];
        }
    }

    /** 白名单内（原版 / Forge / JDK / 常见库 / 我方）⇒ true。空/异常一律按“白名单内”处理（保守，不哑火）。 */
    public static boolean isFrameworkOwner(String owner) {
        try {
            if (owner == null || owner.isEmpty()) {
                return true;
            }
            String o = owner;
            // 【修309】数组 / 基本类型描述符（`[B`、`[I`、`[Ljava/lang/Object;`…）**不是第三方 owner** ——
            // 它们出现在原版字节码里完全正常（数组 clone 等）。修308 曾把它们误判成“注入痕”，
            // 于是对 `[B.clone()` 这类调用做 NEUTER ⇒ 把合法的数组复制哑火 ⇒ registry/登录阶段崩
            //（实测本局最后一条日志：`ClientPacketListener ← [B.clone`，随即 crash-22.08.42）。
            // 【修1050】审查 P2-5：删除 `indexOf('.')` 短路 —— 字节码里的 owner 永远是斜杠形态，
            //   出现点号只可能是外部传入的字符串，不能据此判成"框架"。
            if (o.indexOf('[') >= 0 || o.indexOf(';') >= 0) {
                return true;
            }
            while (o.startsWith("[")) {
                o = o.substring(1);
            }
            if (o.startsWith("L") && o.endsWith(";") && o.length() > 2) {
                o = o.substring(1, o.length() - 1);
            }
            if (o.isEmpty()) {
                return true;
            }
            for (int i = 0; i < BASE.length; i++) {
                if (o.startsWith(BASE[i])) {
                    return true;
                }
            }
            String[] ex = EXTRA;
            for (int i = 0; i < ex.length; i++) {
                if (o.startsWith(ex[i])) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 白名单外 ⇒ true（= 原版类里的“注入痕”特征）。 */
    public static boolean isForeignOwner(String owner) {
        return !isFrameworkOwner(owner);
    }
}