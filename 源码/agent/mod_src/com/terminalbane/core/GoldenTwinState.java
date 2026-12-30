package com.terminalbane.core;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修1140 · 学自 某外部实现 的 LunarVitality 双影子】金身状态的双影子一致性防护。
 *
 * <p><b>学什么、不学什么</b>：某外部实现 把血量存在两条带随机 salt 异或的 lane 里，要求两路解码
 * 一致才采信，否则"回满血"。我们借用它的<b>双影子 + 一致性校验 + 随机 salt</b>来防"对手反射
 * 篡改金身状态位"，但<b>不学</b>它的"不一致就回满血"——那会盖住真实死亡，与 PlayerAnchor /
 * 修684「禁止盖住真死」铁律冲突。这里"改回"的是<b>金身状态位</b>（armed），不是血量，且只在
 * 金身档 + 防御开启时介入。
 *
 * <p>存储模型（每个玩家一个 {@link Slot}）：
 * <ul>
 *   <li>{@code state}：状态字，低 32 位 = 期望值 (1=armed/0=disarmed)，高 32 位 = 低32位取反（校验反码）。</li>
 *   <li>两条影子 {@code laneA/laneB} 各自用独立随机 {@code saltA/saltB} 异或 state，再混入一条
 *       lane 专属 tag；单看一条影子看不出状态，改一条不会同时改中两条。</li>
 *   <li>{@code read()} 解码两路：一致、反码校验通过、且 tag 匹配才返回 armed；否则返回 -1（判篡改）。</li>
 *   <li>{@code verifyOrRepair()}：只读不 repair 时用于断言；repair 版在判篡改时把两路重写回 armed 基线。</li>
 * </ul>
 *
 * <p>纯 Java、无 MC 依赖 ⇒ 可离线真值表测试。所有异常静默，绝不抛给调用方。
 */
public final class GoldenTwinState {

    private GoldenTwinState() {
    }

    private static final Map<UUID, Slot> SLOTS = new ConcurrentHashMap<>();

    /** armed 状态的规范值：低 32 位 1，高 32 位为其反码。 */
    private static final long ARMED = canon(1);
    /** disarmed 的规范值（合法出口用）：低 32 位 0，高 32 位为其反码 0xFFFFFFFF。 */
    private static final long DISARMED = canon(0);

    private static final int TAG_A = 0x5AA5_C3D7;
    private static final int TAG_B = 0x3C6E_F291;

    private static long canon(int value) {
        long lo = value & 0xFFFF_FFFFL;
        long hi = (~lo) & 0xFFFF_FFFFL;
        return (hi << 32) | lo;
    }

    private static int lo(long w) {
        return (int) (w & 0xFFFF_FFFFL);
    }

    private static int hi(long w) {
        return (int) ((w >>> 32) & 0xFFFF_FFFFL);
    }

    private static boolean wellFormed(long w) {
        return hi(w) == ~lo(w);
    }

    private static final class Slot {
        volatile long laneA;
        volatile long laneB;
        volatile int saltA;
        volatile int saltB;

        Slot(int saltA, int saltB, long state) {
            this.saltA = saltA;
            this.saltB = saltB;
            this.laneA = encode(state, saltA, TAG_A);
            this.laneB = encode(state, saltB, TAG_B);
        }
    }

    private static long encode(long state, int salt, int tag) {
        // 【修1144 · v59】修复 v58 编解码不互逆 bug：
        //   旧式 `m ^ rotateLeft(m,17)` 在 GF(2) 上等于乘 (1+X^17)，而 X+1 整除 1+X^17（17 是奇数）
        //   ⇒ 变换奇异、丢信息，任何 decode 都无法还原 ⇒ read() 恒 -1 ⇒ 每 3 秒误报"篡改"。
        //   改为"异或常量 + 一次循环移位"：移位在 GF(2) 上是可逆置换，encode/decode 严格互逆。
        long mixed = state ^ (((long) salt) << 32) ^ (tag & 0xFFFF_FFFFL);
        return Long.rotateLeft(mixed, 17);
    }

    private static long decode(long lane, int salt, int tag) {
        long mixed = Long.rotateRight(lane, 17);
        return mixed ^ (((long) salt) << 32) ^ (tag & 0xFFFF_FFFFL);
    }

    /** 首次接触时武装该玩家（写 armed 基线）。幂等：已有 slot 不动。 */
    public static void arm(UUID id) {
        if (id == null) return;
        SLOTS.computeIfAbsent(id, k -> {
            int sA = mixSeed(k, 0x9E37_79B9);
            int sB = mixSeed(k, 0xBF58_476D);
            return new Slot(sA, sB, ARMED);
        });
    }

    private static int mixSeed(UUID id, int extra) {
        long h = id.getMostSignificantBits() ^ id.getLeastSignificantBits() ^ extra;
        h ^= h >>> 33;
        h *= 0xFF51_AFD7_ED55_8CCDL;
        h ^= h >>> 33;
        return (int) h;
    }

    /**
     * 读取金身状态：1=armed 一致，0=disarmed 一致，-1=两路不一致/校验失败（判篡改）。
     * 未武装的玩家返回 -1（调用方可先 {@link #arm(UUID)}）。
     */
    public static int read(UUID id) {
        Slot s = id == null ? null : SLOTS.get(id);
        if (s == null) return -1;
        try {
            long a = decode(s.laneA, s.saltA, TAG_A);
            long b = decode(s.laneB, s.saltB, TAG_B);
            if (a != b || !wellFormed(a) || !wellFormed(b)) return -1;
            int v = lo(a);
            if (v == 1) return 1;
            if (v == 0) return 0;
            return -1;
        } catch (Throwable t) {
            SilentWatch.note("GoldenTwinState#read", t);
            return -1;
        }
    }

    /**
     * 一致性自检 + 必要时改回 armed 基线。返回 true 表示"当前金身状态可用"（原本一致 或 已修复）。
     *
     * <p>只在 {@code goldenTwinGuard} 开启时工作；不一致时把两路重写回 armed，记账并告警。
     * 不写实体血量、不碰死亡标记——真实死亡由生命周期机单独裁决，这里绝不盖住。
     */
    public static boolean verifyOrRepair(UUID id) {
        if (!BaneConfig.goldenTwinGuard) return true;
        if (id == null) return false;
        Slot s = SLOTS.get(id);
        if (s == null) {
            arm(id);
            return true;
        }
        int v = read(id);
        if (v >= 0) return true;
        // 不一致 ⇒ 判篡改 ⇒ 两路重写回 armed 基线
        try {
            synchronized (s) {
                s.laneA = encode(ARMED, s.saltA, TAG_A);
                s.laneB = encode(ARMED, s.saltB, TAG_B);
            }
            ActionLedger.record("goldenTwinRepair", "金身双影子不一致 ⇒ 已改回 armed 基线（uuid=" + id + "）");
            GuardEvents.reportThrottled("goldenTwinRepair:" + id,
                    "【修1140 金身双影子】检测到两路解码不一致 ⇒ 判为篡改，已改回 armed 基线（不覆盖真实死亡）");
            return true;
        } catch (Throwable t) {
            SilentWatch.note("GoldenTwinState#repair", t);
            return false;
        }
    }

    /** 合法地解除武装（安全模式/手动移除）——两路一致写 disarmed。 */
    public static void disarm(UUID id) {
        Slot s = id == null ? null : SLOTS.get(id);
        if (s == null) return;
        try {
            synchronized (s) {
                s.laneA = encode(DISARMED, s.saltA, TAG_A);
                s.laneB = encode(DISARMED, s.saltB, TAG_B);
            }
        } catch (Throwable t) {
            SilentWatch.note("GoldenTwinState#disarm", t);
        }
    }

    /** 供离线真值表测试：给定两条影子差一位，是否判定为篡改（不一致）。 */
    static boolean tamperDetectsInconsistency() {
        Slot s = new Slot(0x1234_5678, 0xABCD_EF01, ARMED);
        s.laneB ^= 1L; // 只改一条 lane
        return read(s, 0x1234_5678, 0xABCD_EF01) < 0;
    }

    private static int read(Slot s, int saltA, int saltB) {
        long a = decode(s.laneA, saltA, TAG_A);
        long b = decode(s.laneB, saltB, TAG_B);
        if (a != b || !wellFormed(a)) return -1;
        return lo(a) == 1 ? 1 : 0;
    }

    static int size() {
        return SLOTS.size();
    }
}
