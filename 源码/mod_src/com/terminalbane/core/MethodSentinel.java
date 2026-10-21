package com.terminalbane.core;

import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修465 · 对等反制之一（mod 侧）：方法哨兵 —— 专抓 allreturn / wrapall 症状】。
 *
 * <p>对手 coremod 层的 {@code GuardTransformer} 有八个总开关，其中 {@code allreturn}（把所有方法改成"直接返回"）
 * 与 {@code wrapall}（把方法全包一层）**打的就是"让我们自己的代码空转"**：
 * 我们的方法还在、调用也不报错，但返回 {@code null} / {@code 0} / {@code false}，或者干脆不产生副作用。
 *
 * <p>本类用**行为探针**把它抓出来（不猜、不点名任何 mod）：
 * <ol>
 *   <li><b>返回值探针</b>：调用一串我方自己的 {@code line()} 方法（它们**必须**返回非空字符串）
 *       ⇒ 任何一个返回 {@code null} 或空串 ⇒ 台账「我方 X 返回空 ⇒ 疑被 allreturn」；</li>
 *   <li><b>副作用探针</b>（10 分钟节流）：对配置文件做一次"自写 + 校验变化"——
 *       调用 {@link BaneConfig#save()} 后若文件内容**没变**，说明"保存行为被抽空" ⇒ 同类症状；</li>
 *   <li>全部 try/catch；只读+一次自写，绝不改变游戏行为。</li>
 * </ol>
 */
public final class MethodSentinel {

    /** 返回值异常（null/空）次数。 */
    public static final AtomicLong SUSPECT = new AtomicLong();
    /** 副作用失效（保存后文件没变）次数。 */
    public static final AtomicLong SAVE_DEAD = new AtomicLong();
    /** 轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long INTERVAL_MS = 60000L;
    private static final long SAVE_INTERVAL_MS = 600000L;

    private static volatile long lastMs = 0L;
    private static volatile long lastSaveMs = 0L;

    private MethodSentinel() {
    }

    /** 由 GuardTicker 每 tick 调用（内部节流）。 */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < INTERVAL_MS) {
                return;
            }
            lastMs = now;
            ROUNDS.incrementAndGet();
            probe("ConfigGuard.line", ConfigGuard.line(), null);
            probe("CounterLevel.line", CounterLevel.line(), null);
            probe("ServiceLedger.line", ServiceLedger.line(), null);
            probe("MixinPresence.line", MixinPresence.line(), null);
            probe("NativeProbe.line", NativeProbe.line(), null);
            probe("WipeSentinel.line", WipeSentinel.line(), null);
            probe("ChunkIdentityGuard.line", ClientReflect.clientLine("com.terminalbane.core.ChunkIdentityGuard"), null);
            probe("HeldWeaponReport.line", HeldWeaponReport.line(), null);
            probe("TypePurge.line", TypePurge.line(), null);
            probe("ClientHalf.line", ClientReflect.clientLine("com.terminalbane.core.ClientHalf"), null);
            // 副作用探针（低频）
            if (now - lastSaveMs > SAVE_INTERVAL_MS) {
                lastSaveMs = now;
                saveProbe();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 返回值探针：结果必须非空。 */
    private static void probe(String who, String value, Object unused) {
        try {
            if (value == null || value.length() == 0) {
                SUSPECT.incrementAndGet();
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] [修465 方法哨兵] 我方 {} 返回{} ⇒ 疑被 allreturn/wrapall 抽空（累计 {} 次）",
                        who, value == null ? "null" : "空串", SUSPECT.get());
            }
        } catch (Throwable ignored) {
        }
    }

    /** 副作用探针：save() 之后文件必须发生变化（否则说明"保存行为"被抽空）。 */
    private static void saveProbe() {
        File f = null;
        String before = null;
        try {
            f = new File("/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties");
            if (!f.isFile()) {
                f = new File("config/terminalbane.properties");
            }
            if (f == null || !f.isFile()) {
                return;
            }
            before = md5(Files.readAllBytes(f.toPath()));
            // 触发一次真实保存（会写盘 + 重拍 ConfigGuard 快照）
            BaneConfig.counterLevel = BaneConfig.counterLevel; // 触发类初始化，避免首次 save 被静态初始化吞掉
            BaneConfig.save();
            String after = md5(Files.readAllBytes(f.toPath()));
            if (before != null && before.equals(after)) {
                SAVE_DEAD.incrementAndGet();
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] [修465 方法哨兵] 调 BaneConfig.save() 后配置文件**未变化** ⇒ "
                                + "疑“保存行为”被抽空（allreturn 类症状；累计 {} 次）", SAVE_DEAD.get());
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
            return null;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "方法哨兵=疑" + SUSPECT.get() + "/存死" + SAVE_DEAD.get() + "/巡" + ROUNDS.get();
    }
}