package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1141 · 学自 某外部实现 的 verifyIntegrity(challenge)】函数体完整性证明（canary 心跳）。
 *
 * <p><b>学什么</b>：某外部实现 用"随机 challenge + 确定性纯函数 mix"做完整性应答，混三条 pipeline 的值，
 * 检测它的核心 mix 函数被 JVM 重定义/掏空。我们借用这个思路<b>保护我方保命核心判据</b>——
 * 对手（换类/字节码改写/allreturn）常把 {@code PlayerWardPolicy} 的判死函数改成恒返回 false，
 * 而 {@link MethodSentinel} 只查"返回值/副作用"，查不到"函数体被换但返回值恰好正常"的情形。
 *
 * <p><b>做法</b>：对一组纯布尔判据喂固定真值表输入，输出拼成位向量，再与随机 challenge 一起
 * 做 splitmix64 混合。首次可信时拍基线；每轮用新 challenge 复算，比对"位向量"部分（challenge 只做
 * 混淆、不参与基线）。位向量变了 ⇒ 某个判据的行为被改写 ⇒ 告警 + 记账。
 *
 * <p><b>纪律</b>：纯 Java、无 MC 依赖，可离线真值表测试；只读判据、不写任何状态；异常静默；
 * 基线为 null 时只拍基线不告警（冷启动宽限）。真值表输入全部避开会读全局配置的分支：
 * {@code closeDeathScreen} 传 {@code holdingSword=true} 走短路，不读 damageMode。
 */
public final class BodyProofCanary {

    private BodyProofCanary() {
    }

    /** 基线位向量（首次可信时拍下）；-1 = 未拍。 */
    private static volatile long baseline = -1L;
    private static final AtomicLong ROUNDS = new AtomicLong();
    private static final AtomicLong MISMATCH = new AtomicLong();

    /** 每轮调用：返回 true=完整，false=检测到行为被改写。 */
    public static boolean beat() {
        if (!BaneConfig.bodyProofGuard) return true;
        long bits = signature();
        long nowBase = baseline;
        if (nowBase == -1L) {
            baseline = bits;
            return true;
        }
        ROUNDS.incrementAndGet();
        if (bits != nowBase) {
            MISMATCH.incrementAndGet();
            ActionLedger.record("bodyProofMismatch",
                    "函数体完整性证明失配：期望=" + Long.toHexString(nowBase) + " 实得=" + Long.toHexString(bits));
            GuardEvents.reportThrottled("bodyProofMismatch",
                    "【修1141 函数体完整性证明】保命核心判据行为改变（疑似函数体被改写），基线="
                            + Long.toHexString(nowBase) + " 当前=" + Long.toHexString(bits));
            return false;
        }
        return true;
    }

    /** 把一组纯判据的真值表输出拼成位向量（确定性，与 challenge 无关）。 */
    static long signature() {
        long bits = 0L;
        int i = 0;
        // lockDeathTime(readActive, deathActive)
        bits |= bit(PlayerWardPolicy.lockDeathTime(false, true)) << i++;         // true
        bits |= bit(PlayerWardPolicy.lockDeathTime(false, false)) << i++;        // false
        // recoveryOk(rawHealth, removed)
        bits |= bit(PlayerWardPolicy.recoveryOk(20.0F, false)) << i++;           // true
        bits |= bit(PlayerWardPolicy.recoveryOk(Float.NaN, false)) << i++;       // false
        bits |= bit(PlayerWardPolicy.recoveryOk(20.0F, true)) << i++;            // false
        // restoreHealth(warded, hasRealSource, lastKnown, now)
        bits |= bit(PlayerWardPolicy.restoreHealth(true, false, 20.0F, 0.0F)) << i++; // true
        bits |= bit(PlayerWardPolicy.restoreHealth(true, true, 20.0F, 0.0F)) << i++;  // false
        bits |= bit(PlayerWardPolicy.restoreHealth(true, false, 0.0F, 0.0F)) << i++;  // false
        // rejectUuidChange(warded, sameUuid)
        bits |= bit(PlayerWardPolicy.rejectUuidChange(true, false)) << i++;     // true
        bits |= bit(PlayerWardPolicy.rejectUuidChange(true, true)) << i++;      // false
        // closeDeathScreen：holdingSword=true 走短路，不读 damageMode/配置，确定性
        bits |= bit(PlayerWardPolicy.closeDeathScreen(true, true, false, false, true)) << i++; // true
        bits |= bit(PlayerWardPolicy.closeDeathScreen(true, false, false, false, false)) << i++;// false
        return bits;
    }

    private static long bit(boolean b) {
        return b ? 1L : 0L;
    }

    /** 用随机 challenge 做一次 canary 应答（给日志/自证用；challenge 只混淆不参与基线）。 */
    public static long challengeResponse(long challenge) {
        long x = signature() ^ challenge;
        x += 0x9E3779B97F4A7C15L;
        x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
        x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
        return x ^ (x >>> 31);
    }

    static void resetForTest() {
        baseline = -1L;
    }

    static long baselineForTest() {
        return baseline;
    }

    static long rounds() {
        return ROUNDS.get();
    }

    static long mismatch() {
        return MISMATCH.get();
    }
}
