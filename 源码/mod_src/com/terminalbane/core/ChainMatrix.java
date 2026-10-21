package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修466 · 对等反制之二（mod 侧）：链心跳矩阵（对 {@code ForgeBusTakeover}）】。
 *
 * <p>对手 coremod 层的 {@code ForgeBusTakeover} 打的是**事件总线**：换掉总线对象、或把我们注册的监听器摘掉。
 * 结果同样是"静默失效"：某一条链不再被驱动，而其它链看着还正常。
 *
 * <p>我们本来就有 {@link BusGuard}（总线写回 + 探针事件 + {@code resurrect()} 救援）。
 * 本类**补的是"定位"**：把三条独立的链心跳分别读出来，**点名到底是哪一条停了**，并在停摆时触发救援：
 * <ul>
 *   <li><b>服务端 tick 链</b>：{@link GuardTicker#lastTickMs}（每 tick 推进）；</li>
 *   <li><b>服务端巡检链</b>：{@link WipeSentinel#ROUNDS}（3s 一轮）；</li>
 *   <li><b>客户端链</b>：{@link ClientHalf#ROUNDS}（客户端 tick 驱动）。</li>
 * </ul>
 * 停摆判定：值在 15s 内**完全没变**（且此前推进过）⇒ 台账 + 计数 + 调 {@code BusGuard.resurrect()}（节流 30s）。
 */
public final class ChainMatrix {

    /** 检出"链停摆"次数。 */
    public static final AtomicLong STALLS = new AtomicLong();
    /** 触发救援（BusGuard.resurrect）次数。 */
    public static final AtomicLong RESCUES = new AtomicLong();
    /** 轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long INTERVAL_MS = 5000L;
    private static final long STALL_MS = 15000L;
    private static final long RESCUE_COOLDOWN_MS = 30000L;

    private static volatile long lastMs = 0L;
    private static volatile long lastRescueMs = 0L;

    private static long prevServerTick = -1L;
    private static long prevServerPatrol = -1L;
    private static long prevClient = -1L;
    private static long serverTickStamp = 0L;
    private static long serverPatrolStamp = 0L;
    private static long clientStamp = 0L;

    private ChainMatrix() {
    }

    /** 由 GuardTicker 每 tick 调用（内部 5s 节流）。 */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < INTERVAL_MS) {
                return;
            }
            lastMs = now;
            ROUNDS.incrementAndGet();

            if (ClientPause.paused()) {
                // 单机暂停：客户端链/服务端 tick 都不推进，先重置基准，恢复后不误报
                serverTickStamp = now;
                serverPatrolStamp = now;
                clientStamp = now;
                return;
            }

            long st = GuardTicker.lastTickMs;
            long sp = WipeSentinel.ROUNDS.get();
            long cl = ClientReflect.clientHalfRounds();

            if (st != prevServerTick) {
                prevServerTick = st;
                serverTickStamp = now;
            }
            if (sp != prevServerPatrol) {
                prevServerPatrol = sp;
                serverPatrolStamp = now;
            }
            if (cl != prevClient) {
                prevClient = cl;
                clientStamp = now;
            }

            boolean serverDead = serverTickStamp > 0L && (now - serverTickStamp) > STALL_MS;
            boolean patrolDead = serverPatrolStamp > 0L && (now - serverPatrolStamp) > STALL_MS;
            boolean clientDead = clientStamp > 0L && (now - clientStamp) > STALL_MS;

            if (serverDead || patrolDead || clientDead) {
                STALLS.incrementAndGet();
                StringBuilder sb = new StringBuilder();
                if (serverDead) {
                    sb.append("服务端 tick 链");
                }
                if (patrolDead) {
                    sb.append(sb.length() > 0 ? " + " : "").append("服务端巡检链");
                }
                if (clientDead) {
                    sb.append(sb.length() > 0 ? " + " : "").append("客户端链");
                }
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] [修466 链矩阵] 停摆：" + sb + "（>15s 无推进）⇒ 疑 ForgeBusTakeover 摘监听器/换总线；"
                                + "尝试 BusGuard 救援（累计停摆 " + STALLS.get() + " 次）");
                if (now - lastRescueMs > RESCUE_COOLDOWN_MS) {
                    lastRescueMs = now;
                    try {
                        BusGuard.resurrect();
                        RESCUES.incrementAndGet();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "链矩阵=停" + STALLS.get() + "/救" + RESCUES.get() + "/巡" + ROUNDS.get();
    }
}