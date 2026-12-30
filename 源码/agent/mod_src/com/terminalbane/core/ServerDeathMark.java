package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1114】<b>服务端权威死亡标记</b>（客户端侧）——治"客户端与服务端不一致"。
 *
 * <h2>要治的单点</h2>
 * {@code ClientboundPlayerCombatKillPacket} 是**服务端真死时下发的原版包**，也是客户端
 * 打开原版死亡界面的唯一官方路径。旧实现把"护体在场"当成拒收条件：
 * <pre>
 *   if (gate &amp;&amp; (warded || pending)) ci.cancel();
 * </pre>
 * 问题在于客户端算不出"服务端是否真死"：
 * <ul>
 *   <li>单机/自开服：服务端 {@code phase=REAL_DEAD} 时 {@code allowDeathProgress} 只对
 *       {@code ServerPlayer} 生效，客户端 {@code LocalPlayer} 永远返回 false ⇒ {@code wardedNow=true}；</li>
 *   <li>联机到别人的服：本机根本没有服务端会话，{@code phase=OFFLINE} ⇒ 上面两条判据都失效。</li>
 * </ul>
 * 结果：**真死的包被拒收 ⇒ 没有界面、没有重生入口**，比"多出一个假死界面"严重得多。
 *
 * <h2>刀法：按"包从哪来"判，不按"我有没有护体"判</h2>
 * 真包必走 {@code PacketUtils.ensureRunningOnSameThread}（无论当前是否已在主线程，栈里都有这一帧）；
 * 进程内伪造包是第三方直接调 handler，栈里没有网络帧。
 * <ul>
 *   <li>网络来源 ⇒ {@link #mark(String)} 并**放行**（真死，界面必须出现）；</li>
 *   <li>非网络来源 ⇒ 交给护体判据（假死，可拒收）。</li>
 * </ul>
 *
 * <p>标记由 {@code ClientboundRespawnPacket} 清除（重生完成），并设 180 秒硬上限
 * （防服务端崩了之后永久抑制客户端防线）。
 */
public final class ServerDeathMark {

    /** 标记硬上限：到点自动失效，避免服务端异常时长期抑制客户端判据。 */
    private static final long MAX_MS = 180_000L;
    /** 【2026-12-16】“强杀自伤”死亡包标记（零宽字符，肉眼不可见）：带此标记的死亡界面
     *  连“持剑吞真死界面”也不让路——死亡物品明确要求把界面弹出来。 */
    public static final String FORCED_MARK = "\u200B\u200C";

    private static volatile long atMs = 0L;
    /** 【2026-12-16】最近一次“强杀自伤”死亡包的时刻。 */
    private static volatile long forcedAtMs = 0L;
    private static volatile String why = "";
    /** 【2026-12-16】客户端正在处理 Respawn 包的时间窗（允许该流程自己 setScreen(null) 关掉死亡界面）。 */
    private static volatile long respawnAt = 0L;

    private static final AtomicLong MARKS = new AtomicLong();
    private static final AtomicLong FAKES = new AtomicLong();
    private static final AtomicLong SUSPECT = new AtomicLong();

    private ServerDeathMark() {
    }

    /** 服务端真死（网络来源的 CombatKill 包）⇒ 打标。 */
    public static void mark(String reason) {
        atMs = TrustedClock.monoMillis();
        why = reason == null ? "" : reason;
        MARKS.incrementAndGet();
    }

    /** 重生包到达 ⇒ 清标（真死事务结束）。 */
    public static void clear() {
        if (atMs != 0L) {
            atMs = 0L;
            why = "";
        }
        respawnAt = 0L;
        forcedAtMs = 0L;
    }

    /** 【2026-12-16】记下“这是强杀自伤死亡包”（带 FORCED_MARK 的 CombatKill）。 */
    public static void markForced() {
        forcedAtMs = TrustedClock.monoMillis();
    }

    /** 【2026-12-16】玩家仍在死亡界面时续期：避免在死亡界面停留超过 180 秒后标记过期、
     *  真死界面保护失效（客户端每 tick 在「界面是 DeathScreen 且标记有效」时调用）。 */
    public static void refresh() {
        long now = TrustedClock.monoMillis();
        if (atMs != 0L) {
            atMs = now;
        }
        if (forcedAtMs != 0L) {
            forcedAtMs = now;
        }
    }

    /** 【2026-12-16】当前是否处于“强杀自伤”死亡事务（此时死亡界面优先于持剑吞屏）。 */
    public static boolean forced() {
        long t = forcedAtMs;
        if (t == 0L) {
            return false;
        }
        if (TrustedClock.monoMillis() - t > MAX_MS) {
            forcedAtMs = 0L;
            return false;
        }
        return true;
    }

    /** 【2026-12-16】重生包处理开始：允许原版这条路径关闭死亡界面（窗口 5 秒，防异常卡死）。 */
    public static void beginRespawn() {
        respawnAt = TrustedClock.monoMillis();
    }

    /** 【2026-12-16】是否正在处理重生包（此时允许 setScreen(null)）。 */
    public static boolean respawnInProgress() {
        long t = respawnAt;
        return t != 0L && TrustedClock.monoMillis() - t < 5000L;
    }

    /** 当前是否处于"服务端已判死"窗口。 */
    public static boolean active() {
        long t = atMs;
        if (t == 0L) {
            return false;
        }
        if (TrustedClock.monoMillis() - t > MAX_MS) {
            atMs = 0L;
            return false;
        }
        return true;
    }

    /** 记一次"非网络来源的死亡包"（假死）。 */
    public static void noteFake() {
        FAKES.incrementAndGet();
    }

    /** 记一次"网络来源但护体在场"的可疑包（可能是进程内往 channel 注入）。 */
    public static void noteSuspect() {
        SUSPECT.incrementAndGet();
    }

    /**
     * 当前调用栈是否来自真实网络路径。
     *
     * <p>真包在 1.20.1 一定经过 {@code PacketUtils.ensureRunningOnSameThread}
     * （同线程时直接调用、跨线程时包成 lambda 交给主线程执行 —— 两种栈里都有这个类）。
     */
    public static boolean fromNetwork() {
        try {
            for (StackTraceElement el : Thread.currentThread().getStackTrace()) {
                String cn = el.getClassName();
                if (cn == null) {
                    continue;
                }
                if (cn.startsWith("net.minecraft.network.PacketUtils")
                        || cn.startsWith("net.minecraft.network.Connection")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：取不到栈时按"非网络来源"处理（退回护体判据，安全侧） */
        }
        return false;
    }

    public static String line() {
        return "服务端死标=记" + MARKS.get() + "/假" + FAKES.get() + "/疑" + SUSPECT.get()
                + (active() ? "（在场：" + why + "）" : "");
    }
}
