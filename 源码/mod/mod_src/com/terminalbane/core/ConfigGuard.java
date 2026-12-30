package com.terminalbane.core;

import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修457 · 配置防改（mod 侧）】。
 *
 * <p>定因（对手解析实证）：「外部模组」有 {@code agent.外部配置破坏器}
 * （{@code sabotage()/sabotageDir()/sabotageFile()}）——**直接改第三方配置文件**。
 * 我们的 {@code config/terminalbane.properties} 一旦被改（例如把开关写回默认/关掉），
 * 表现出来就是「功能莫名其妙没了」（静默失效）。
 *
 * <p>做法（结构判据，不点名任何 mod）：
 * <ol>
 *   <li>游戏启动后**快照**配置文件字节 + md5；</li>
 *   <li>每 5s 比对一次；一旦不一致且**不是我们自己写的** ⇒
 *       ① 把被改后的内容**另存为证据**（`terminalbane.properties.tampered-<ts>`）；
 *       ② 用我们的快照**写回**；③ 台账 + 计数；</li>
 *   <li>我们自己的 {@link BaneConfig#save()} 会调 {@link #noteSelfWrite()}（写完立刻重拍快照，避免自伤）。</li>
 * </ol>
 */
public final class ConfigGuard {

    /** 被外部改写并回写的次数。 */
    public static final AtomicLong FIXED = new AtomicLong();
    /** 检查轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static volatile byte[] snapshot;
    private static volatile String snapshotMd5 = "";
    private static volatile long lastMs = 0L;
    private static final long INTERVAL_MS = 5000L;

    /**
     * 【修1217】自写窗口：BaneConfigIO.save() 原子 move 到 noteSelfWrite() 重拍之间，
     *   5 秒巡检若读到新文件而快照还是旧的，会把旧内容当"外部篡改"写回 ⇒ 用户改动静默丢失。
     *   写盘期间本计数 >0，tick 直接跳过比对。
     */
    private static final java.util.concurrent.atomic.AtomicInteger SELF_WRITE_DEPTH =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 写盘开始时调用（可嵌套）。 */
    public static void beginSelfWrite() {
        SELF_WRITE_DEPTH.incrementAndGet();
    }

    /** 写盘结束（含失败路径）调用。 */
    public static void endSelfWrite() {
        int d = SELF_WRITE_DEPTH.decrementAndGet();
        if (d < 0) {
            SELF_WRITE_DEPTH.set(0);
        }
    }

    private ConfigGuard() {
    }

    /**
     * 【修1217】配置文件路径：与 {@code BaneConfig.file()} **同源**（FMLPaths.CONFIGDIR）。
     *   原来先试硬编码的 `/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/...`，
     *   版本目录改名或换启动器后守卫守的是另一份文件 ⇒ 快照/回写全错位。
     */
    private static File configFile() {
        try {
            return net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get()
                    .resolve("terminalbane.properties").toFile();
        } catch (Throwable t) {
            SilentWatch.note("ConfigGuard.configFile", t);
            return null;
        }
    }

    /** 启动时（或我们自己写完配置后）重拍快照。 */
    public static void noteSelfWrite() {
        try {
            if (!BaneConfig.configGuard) {
                return;   // 【CS43】守卫关掉时不拍快照（拍了也没用）
            }
            File f = configFile();
            if (f == null || !f.isFile()) {
                return;
            }
            byte[] b = Files.readAllBytes(f.toPath());
            snapshot = b;
            snapshotMd5 = md5(b);
        } catch (Throwable ignored) {
        }
    }

    /** 由 GuardTicker 每 tick 调用（内部 5s 节流）。
     *  <p>【修626-CS43】受 {@link BaneConfig#configGuard} 控制：关掉它 ⇒ **运行期改配置立即生效**
     *  （不再被写回启动快照）。做 A/B 或手改配置时请关。 */
    public static void tick() {
        try {
            if (!BaneConfig.configGuard) {
                return;
            }
            // 【修1217】自写窗口内不比对（写盘中的新文件不是篡改）
            if (SELF_WRITE_DEPTH.get() > 0) {
                return;
            }
            long now = TrustedClock.monoMillis();
            // 【perf653】相位错峰：5s 周期固定偏移 4.5s（读文件+MD5 不再与其它 5s 任务同拍）。
            if (lastMs != 0L && !LagLedger.due(INTERVAL_MS, 4500L)) {
                return;
            }
            if (now - lastMs < INTERVAL_MS - 1000L) {
                return; // 同一 200ms 窗口只跑一次
            }
            lastMs = now;
            ROUNDS.incrementAndGet();
            if (snapshot == null) {
                noteSelfWrite();
                return;
            }
            File f = configFile();
            if (f == null) {
                return;
            }
            if (!f.isFile()) {
                try {
                    Files.write(f.toPath(), snapshot);
                    FIXED.incrementAndGet();
                    GuardEvents.reportThrottled("cfgguard457",
                            "[修457 配置守卫] config/terminalbane.properties 不见了 ⇒ 已写回我们的副本");
                } catch (Throwable ignored) {
                }
                return;
            }
            byte[] cur = Files.readAllBytes(f.toPath());
            String curMd5 = md5(cur);
            if (curMd5.equals(snapshotMd5)) {
                return;
            }
            // 被外部改写：留证 + 回写
            try {
                File bak = new File(f.getPath() + ".tampered-" + now);
                Files.write(bak.toPath(), cur);
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] 【修457 配置守卫】terminalbane.properties 被外部改写（md5 {} ≠ {}）⇒ 证据 {}，正在写回",
                        curMd5, snapshotMd5, bak.getName());
            } catch (Throwable ignored) {
            }
            try {
                Files.write(f.toPath(), snapshot);
                FIXED.incrementAndGet();
                GuardEvents.reportThrottled("cfgguard457b",
                        "[修457 配置守卫] 已写回 config/terminalbane.properties（累计 " + FIXED.get() + " 次）"
                                + "—— 对手的“改配置让功能静默失效”这条被打掉");
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    private static String md5(byte[] b) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest(b);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length; i++) {
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "配置守卫=" + FIXED.get() + "/查" + ROUNDS.get();
    }
}