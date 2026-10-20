package com.terminalbane.core;

import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修457 · 「抗 Artemis」三刀（mod 侧）：配置防改】。
 *
 * <p>定因（对手解析实证）：「回响物语2.0.0」有 {@code agent.ArtemisConfigSaboteur}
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

    private ConfigGuard() {
    }

    /** 取配置文件（先试绝对路径，再退回工作目录相对路径）。 */
    private static File configFile() {
        try {
            File f = new File("/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties");
            if (f.isFile()) {
                return f;
            }
        } catch (Throwable ignored) {
        }
        try {
            return new File("config/terminalbane.properties");
        } catch (Throwable t) {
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
            long now = TrustedClock.monoMillis();
            if (now - lastMs < INTERVAL_MS) {
                return;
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