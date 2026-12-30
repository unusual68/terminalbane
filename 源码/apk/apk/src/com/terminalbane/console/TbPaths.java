package com.terminalbane.console;

import android.os.Environment;

import java.io.File;

/**
 * 设备路径常量。
 *
 * <p>只读/写 FCL 的公开目录；不碰 FCL 私有数据区（那需要 Shizuku，第一版不做）。
 */
public final class TbPaths {

    /** 设备存储根。 */
    public static final String SD = "/storage/emulated/0";

    private TbPaths() {
    }

    /** FCL 工作目录：优先 /storage/emulated/0/FCL，其次 Environment 兜底。 */
    public static File fclRoot() {
        File a = new File("/storage/emulated/0/FCL");
        if (a.isDirectory()) {
            return a;
        }
        try {
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null) {
                File b = new File(ext, "FCL");
                if (b.isDirectory()) {
                    return b;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：环境不可用时退回常量路径 */
        }
        return a;
    }

    public static File mcRoot() {
        return new File(fclRoot(), ".minecraft");
    }

    public static File versionsDir() {
        return new File(mcRoot(), "versions");
    }

    /** 当前实例名（可被 Store 覆盖；【修1025-APK】P2-18：净化后再拼路径，防 ../ 穿越）。 */
    public static String instanceName() {
        String v = Store.get("instance", "");
        if (v == null || v.length() == 0) {
            return "1.20.1-Forge580";
        }
        // 只允许字母/数字/点/下划线/短横；"." ".." 与含分隔符的一律退回默认名。
        if (!v.matches("[A-Za-z0-9._-]{1,64}") || ".".equals(v) || "..".equals(v)) {
            return "1.20.1-Forge580";
        }
        return v;
    }

    public static File versionDir() {
        return new File(versionsDir(), instanceName());
    }

    public static File versionJson() {
        return new File(versionDir(), instanceName() + ".json");
    }

    public static File modsDir() {
        return new File(versionDir(), "mods");
    }

    public static File modJar() {
        return new File(modsDir(), "terminalbane-1.0.0.jar");
    }

    public static File agentJar() {
        return new File(fclRoot(), "terminalbane-agent.jar");
    }

    public static File agentLog() {
        return new File(fclRoot(), "terminalbane-agent.log");
    }

    public static File agentProps() {
        return new File(fclRoot(), "terminalbane-agent.properties");
    }

    public static File bridgeProps() {
        return new File(fclRoot(), "terminalbane-bridge.properties");
    }

    public static File bridgeToken() {
        return new File(fclRoot(), "terminalbane-bridge.token");
    }

    public static File suspects() {
        return new File(fclRoot(), "terminalbane-suspects.txt");
    }

    public static File crashDir() {
        return new File(fclRoot(), "crash-capture");
    }

    public static File gameLog() {
        return new File(fclRoot(), "log/latest_game.log");
    }

    public static File storeFile() {
        return new File(fclRoot(), "tb-console.conf");
    }

    /** agent jar 在版本 json 里应出现的参数。 */
    public static String agentArg() {
        return "-javaagent:" + agentJar().getAbsolutePath();
    }
}
