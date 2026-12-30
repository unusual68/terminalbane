package com.terminalbane.core;

/**
 * 【20261223-3】**CodeSource / URL → 真实文件**统一解析。
 *
 * <p>ModLauncher/securejarhandler 下，游戏与模组类的 {@code ProtectionDomain.getCodeSource().getLocation()}
 * 不是 {@code file:}，而是 {@code union:/…/mods/xxx.jar%23127!/}（多模组联合文件系统 + 装载序号）。
 * 旧代码直接 {@code new File(loc.toURI())} 会抛 IllegalArgumentException / 解析不到，
 * 且异常常被 catch 吞掉 ⇒ 依赖“同 jar 枚举类/算 md5/读源 jar”的功能静默失效
 * （13:49 局静态备份扫描“类0·字段0·摘0”即此因）。本类只做纯字符串/文件解析，不碰游戏类。
 */
public final class JarPaths {

    private JarPaths() {
    }

    /**
     * 把 URL 解析为真实存在的 File（jar 或目录）；解析不到返回 null。
     * 支持 file:/…、jar:file:/…!/、union:/…%23N!/、带 %xx 编码的中文/方括号路径。
     */
    public static java.io.File fileOf(java.net.URL loc) {
        if (loc == null) {
            return null;
        }
        try {
            java.io.File f = new java.io.File(loc.toURI());
            if (f.exists()) {
                return f;
            }
        } catch (Throwable ignored) {
            /* union: 等非 file: 协议 ⇒ 走字符串解析 */
        }
        try {
            return fileOf(loc.toString());
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 字符串形态的解析（URL.toString() 或裸路径）。 */
    public static java.io.File fileOf(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        try {
            String s = raw;
            if (s.startsWith("jar:")) {
                s = s.substring(4);
            }
            int bang = s.indexOf("!/");
            if (bang > 0) {
                s = s.substring(0, bang);
            }
            int hash = s.indexOf("%23");
            if (hash > 0) {
                s = s.substring(0, hash);
            }
            int hash2 = s.indexOf('#');
            if (hash2 > 0) {
                s = s.substring(0, hash2);
            }
            int colon = s.indexOf(':');
            if (colon > 0 && colon < 12) {
                s = s.substring(colon + 1);
            }
            String dec = java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
            java.io.File f = new java.io.File(dec);
            if (f.exists()) {
                return f;
            }
            // 兜底：路径仍带尾巴 ⇒ 逐级向上找第一个真实文件
            java.io.File p = f;
            while (p != null && !p.exists()) {
                p = p.getParentFile();
            }
            return p != null && p.exists() ? p : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
