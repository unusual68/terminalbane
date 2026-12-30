package com.terminalbane.core;

/**
 * 【修1123】**维度切换宽限**：换维度后的头几秒，审计/清场类重活一律让路。
 *
 * <p>实机依据（12-07 19:04 局，latest_game.log）：
 * <pre>
 *   19:03:56  客户端收到 respawn 包 ⇒ LocalPlayer 重建（capability 重挂）
 *   19:04:04  修334-W2「服务端已 6 秒没有 tick」
 *   19:04:14  「已 16 秒没有 tick」  可疑线程栈=外部模组LegacyEntityData#acceptSide
 *   19:04:25  「已 26 秒没有 tick」
 *   19:04:28  【修809】tick 停摆 31837ms（tickCount 增量=1）｜栈=EntityPurge→GuardTicker
 *   19:05:17  【修1110 卡死现场】静=5s｜玩家tick+=1｜按键[W=true,A=true] 位置不变
 * </pre>
 *
 * <p>结论：跨维度本身就是「卸主世界区块 + 载下界出生区块 + 生成地形 + 重建玩家」的大工程，
 * 我们再往那几个 tick 里叠 30 个审计段（GuardTicker / TypePurge / PurgeKit / BoundaryPurge），
 * 就是在已经卡住的 tick 上再压一层 ⇒ 玩家看到的是"进下界就动不了"。
 *
 * <p>纪律：宽限期只停**审计与清场**，绝不停「人能不能动」的关键路径
 * （护体判定 / 免死 / 剑槽保底 / 心跳）。清场名单本身不丢，宽限结束后照旧执行。
 */
public final class DimensionGrace {

    /** 默认宽限：8 秒（200 tick 的一半以上，盖住下界出生区块加载）。 */
    public static final long DEFAULT_MS = 8000L;

    /** 到期时刻（monoMillis）。0 = 未激活。 */
    private static volatile long untilMs;

    private DimensionGrace() {
    }

    /** 开始（或延长）宽限。 */
    public static void begin() {
        begin(DEFAULT_MS);
    }

    /** 开始（或延长）指定时长的宽限；已在更晚的到期时刻则不缩短。 */
    public static void begin(long ms) {
        try {
            long t = TrustedClock.monoMillis() + Math.max(0L, ms);
            if (t > untilMs) {
                untilMs = t;
            }
        } catch (Throwable ignored) {
            /* 允许：时钟读不到就当没宽限 */
        }
    }

    /** 是否处于宽限期内（热路径：一次 volatile 读 + 一次时钟读）。 */
    public static boolean active() {
        long u = untilMs;
        return u != 0L && TrustedClock.monoMillis() < u;
    }

    /** 剩余毫秒（自证用）。 */
    public static long leftMs() {
        long u = untilMs;
        if (u == 0L) {
            return 0L;
        }
        long n = u - TrustedClock.monoMillis();
        return n > 0L ? n : 0L;
    }

    public static void clear() {
        untilMs = 0L;
    }

    /** 自证行。 */
    public static String line() {
        return "维度宽限=" + (active() ? ("剩" + (leftMs() / 1000L) + "s") : "关");
    }
}
