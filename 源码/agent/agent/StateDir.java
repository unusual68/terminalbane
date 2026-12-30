package com.terminalbane.agent;

import java.io.File;

/**
 * 【第32轮修223】**状态目录（agent 侧镜像）** —— 与 mod 侧 {@code com.terminalbane.core.StateDir}
 * **候选顺序完全一致**；两边跑在同一进程、同一 uid ⇒ 算出同一个目录，文件才能互通。
 * <p>
 * 目的：把 {@code terminalbane-lifesources.txt} / {@code terminalbane-native-untrusted.txt} 这类
 * "会被对手利用"的文件从**公开可写目录**挪到**游戏私有目录**（结构性修复，不是靠 nonce 抬成本）。
 */
public final class StateDir {

    /** 旧位置（公开可写）——仅用于迁移读取。 */
    public static final String LEGACY_DIR = "/storage/emulated/0/FCL";

    private static final String[] CANDIDATES = {
            "/data/user/0/com.tungsten.fcl/files/terminalbane",
            "/data/data/com.tungsten.fcl/files/terminalbane",
            "/data/user/0/com.tungsten.fcl/files",
            "/data/data/com.tungsten.fcl/files",
            LEGACY_DIR
    };

    /** 【修626-CS】离线测试/复现用：{@code -Dtb.stateDir=/tmp/…} 直接指定，不做探测。
     *  <p>为什么需要：容器里状态目录探测**会命中设备真实私有目录**（两边同 uid）⇒
     *  一个离线测试就能把"提议"写进玩家界面能看到的地方。测试必须能完全不碰设备。 */
    private static final String OVERRIDE = System.getProperty("tb.stateDir", "").trim();

    private static volatile File dir = null;
    private static volatile boolean fellBack = false;

    private StateDir() {
    }

    /** 当前状态目录（首次调用探测）。 */
    public static File dir() {
        if (OVERRIDE.length() > 0) {
            File o = new File(OVERRIDE);
            if (!o.isDirectory()) {
                o.mkdirs();
            }
            return o;
        }
        File d = dir;
        if (d != null) {
            return d;
        }
        synchronized (StateDir.class) {
            if (dir != null) {
                return dir;
            }
            for (int i = 0; i < CANDIDATES.length; i++) {
                File c = new File(CANDIDATES[i]);
                try {
                    if (!c.isDirectory()) {
                        c.mkdirs();
                    }
                    if (c.isDirectory() && c.canWrite()) {
                        dir = c;
                        fellBack = LEGACY_DIR.equals(CANDIDATES[i]);
                        AgentLog.info("[状态目录] 使用 " + c.getAbsolutePath()
                                + (fellBack ? "（回退到公开目录！私有目录不可写）" : "（私有目录 ✓）"));
                        return dir;
                    }
                } catch (Throwable ignored) {
                }
            }
            dir = new File(LEGACY_DIR);
            fellBack = true;
            return dir;
        }
    }

    /** 状态文件（私有目录优先）。 */
    public static File file(String name) {
        return new File(dir(), name);
    }

    /** 旧位置同名文件（迁移读取；不存在返回 null）。 */
    public static File legacy(String name) {
        try {
            File f = new File(LEGACY_DIR, name);
            return f.isFile() ? f : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 体检一行。 */
    public static String summaryLine() {
        dir();
        return dir.getAbsolutePath() + (fellBack ? "（回退·公开目录）" : "（私有·安全）");
    }
}