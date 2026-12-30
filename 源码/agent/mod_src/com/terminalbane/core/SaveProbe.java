package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修352-W17 · 存档层探针】（红队第六轮 W17）
 *
 * <p>推演结论：比命令层更底层的一招是**直接改存档**（`level.dat` / `playerdata/*.dat`）——
 * 开局即"假剑 / 被改属性"，绕过运行期校验的首次初始化窗口。
 *
 * <p>为什么不能直接做「hash 校验」：**`level.dat` 每次自动保存都会变**（游戏自己就一直在写），
 * 拿 hash 比对 ⇒ 必然误报。所以本类改用**可解释的时序判据**：
 * <ul>
 *   <li>记录 `level.dat` 的 mtime 变化；</li>
 *   <li>正常自动保存是**分钟级**；若发现**同 1 秒内被反复改写（连续 ≥3 次）** ⇒ 判为
 *       「异常高频写档」（典型的"第三方在连续改写存档"特征）⇒ 告警；</li>
 *   <li>同时把**世界目录路径**暴露到自检行（便于人去核）。</li>
 * </ul>
 *
 * <p>诚实边界：**只发现、不阻止**（存档写盘不能安全拦截）；发现后建议立刻退出并备份存档。
 */
public final class SaveProbe {

    private static final AtomicLong ALERTS = new AtomicLong();
    private static volatile String worldPath = "（待取：进世界后 5 秒内填）";
    private static volatile long lastMtime = 0L;
    private static volatile long lastWriteAt = 0L;
    private static volatile int rapidWrites = 0;
    private static volatile long lastCheckMs = 0L;
    private static volatile String lastNote = "";

    private SaveProbe() {
    }

    /** 服务端每 tick 调用（内部 250ms 节流）。
     *  【审查修复 · P2-01】采样间隔必须小于告警窗口：原 5000ms 采样 + 1000ms 判据 = 分支不可达。 */
    public static void onServer(net.minecraft.server.MinecraftServer server) {
        try {
            if (server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheckMs < 250L) {
                return;
            }
            lastCheckMs = now;
            java.nio.file.Path p = null;
            try {
                p = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.LEVEL_DATA_FILE);
            } catch (Throwable t) {
                SilentWatch.note("SaveProbe.path", t);
                return;
            }
            if (p == null) {
                return;
            }
            try {
                if (p.getParent() != null) {
                    worldPath = String.valueOf(p.getParent());
                }
            } catch (Throwable ignored) {
            }
            java.io.File f = p.toFile();
            if (!f.isFile()) {
                return;
            }
            long mt = f.lastModified();
            if (mt > 0L && mt != lastMtime) {
                // 【审查修复 · P2-01b】首变也算一次改写（原实现只建基线 ⇒ 实际第 4 次才告警）。
                long delta = lastWriteAt == 0L ? 0L : (now - lastWriteAt);
                lastMtime = mt;
                if (delta < 1000L) {
                    if (rapidWrites == 0) {
                        rapidWrites = 1;
                    } else {
                        rapidWrites++;
                    }
                    if (rapidWrites >= 3) {
                        ALERTS.incrementAndGet();
                        lastNote = "level.dat 在 1 秒内被反复改写 ×" + rapidWrites;
                        GuardEvents.reportThrottled("saveprobe",
                                "[修352-W17 存档探针] " + lastNote
                                        + " ⇒ 疑第三方在改存档（正常自动保存是分钟级）");
                        rapidWrites = 0;
                    }
                } else {
                    rapidWrites = 0;
                }
                lastWriteAt = now;
            }
        } catch (Throwable t) {
            SilentWatch.note("SaveProbe.onServer", t);
        }
    }

    /** 异常累计次数。 */
    public static long alerts() {
        return ALERTS.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = ALERTS.get();
            if (n == 0L) {
                return "存档探针=0（" + worldPath + "）";
            }
            return "存档异常=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "存档探针=?";
        }
    }
}