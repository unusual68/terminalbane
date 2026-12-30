package com.terminalbane.core;

import java.io.File;

/**
 * 【第32轮修223】**状态目录**：把"会被对手利用的名单/档案"从**公开可写目录**
 * （{@code /storage/emulated/0/FCL/…}，任何 app / adb / 文件管理器都能改）挪到
 * **游戏进程自己的私有目录**（{@code /data/user/0/com.tungsten.fcl/…}，只有本进程/本 uid 能读写）。
 * <p>
 * 为什么重要：{@code terminalbane-lifesources.txt} 是 agent "整体按第三方处理"的判据，
 * 放在公开目录就等于**把判据交给对手**（投毒 ⇒ 我们自伤）。nonce（修222）只是抬高成本，
 * 挪进私有目录才是**结构性修复**。
 * <p>
 * 选取顺序（第一个可写者胜）：{@code /data/user/0/com.tungsten.fcl/files/terminalbane} →
 * {@code /data/data/com.tungsten.fcl/files/terminalbane} → {@code /data/user/0/com.tungsten.fcl/files} →
 * 回退 {@code /storage/emulated/0/FCL}（保证可用性；此时会记一条降级说明）。
 * <p>
 * 注意：agent 侧有**同逻辑的镜像类**（{@code com.terminalbane.agent.StateDir}）——两边跑在同一进程、
 * 同一 uid，候选顺序一致 ⇒ 算出同一个目录，文件才能互通。
 */
public final class StateDir {

    /** 旧位置（公开可写）——只用于**迁移读取**。 */
    public static final String LEGACY_DIR = "/storage/emulated/0/FCL";

    private static final String[] CANDIDATES = {
            "/data/user/0/com.tungsten.fcl/files/terminalbane",
            "/data/data/com.tungsten.fcl/files/terminalbane",
            "/data/user/0/com.tungsten.fcl/files",
            "/data/data/com.tungsten.fcl/files",
            LEGACY_DIR
    };

    private static volatile File dir = null;
    private static volatile boolean fellBack = false;

    private StateDir() {
    }

    /** 当前状态目录（第一次调用时探测）。 */
    public static File dir() {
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
                        System.out.println("[TerminalBane-状态目录] 使用 " + c.getAbsolutePath()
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

    /** 旧位置同名文件（迁移读取用；不存在返回 null）。 */
    public static File legacy(String name) {
        try {
            File f = new File(LEGACY_DIR, name);
            return f.isFile() ? f : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 是否回退到了公开目录（供体检提示）。 */
    public static boolean isFallback() {
        dir();
        return fellBack;
    }

    /** 体检一行。 */
    public static String summaryLine() {
        return dir().getAbsolutePath() + (isFallback() ? "（回退·公开目录）" : "（私有·安全）");
    }
}