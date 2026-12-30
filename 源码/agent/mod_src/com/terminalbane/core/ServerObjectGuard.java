package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修357-W23 · 服务端侧核心对象守护】（红队第八轮 W23）
 *
 * <p>推演结论：客户端侧早有 {@code ClientObjectGuard}（守本地玩家 / 世界 / 字体 ＋ 三张表），
 * 但**服务端侧完全空白**——{@code ServerPlayer.connection} / {@code ServerPlayer.gameMode}
 * 在全工程里只有**读取使用**（{@code BaneCore}、{@code BaneGuard} 的 teleport、{@code DeepCleanup} 的 send），
 * **没有任何替换检测**。
 *
 * <p>危险在于「**静默失效**」：把这两个对象换成伪造实例后，
 * 我方 {@code teleport()} / {@code send()} / {@code gameMode.getGameModeForPlayer()} 会
 * **「调用成功但没有效果」**（例如虚空拉回报成功、人其实还在虚空）。
 *
 * <p>刀法（客观判据）：每 2 秒按**真实类**校验（{@code ServerGamePacketListenerImpl} /
 * {@code ServerPlayerGameMode}）；类不符 ⇒ 记账 ＋ 告警（节流）＋ {@link BaneGuard#tryUnswap} 尝试回写。
 */
public final class ServerObjectGuard {

    private static final AtomicLong SWAPS = new AtomicLong();
    private static volatile long lastCheck = 0L;
    private static volatile String lastNote = "";

    private ServerObjectGuard() {
    }

    /** 每 1 秒一次（由 BaneGuard 的玩家 tick 驱动）；【修959】从 2s 收紧。 */
    public static void tick(net.minecraft.server.level.ServerPlayer sp) {
        try {
            if (!BaneConfig.serverObjectGuard || sp == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < 1000L) {
                return;
            }
            lastCheck = now;
            String hit = null;
            // ① 网络连接对象（teleport / send 都走它）
            try {
                Object c = sp.connection;
                if (c != null && c.getClass() != net.minecraft.server.network.ServerGamePacketListenerImpl.class) {
                    hit = "connection=" + c.getClass().getName();
                    BaneGuard.tryUnswap(c, net.minecraft.server.network.ServerGamePacketListenerImpl.class);
                }
            } catch (Throwable t) {
                SilentWatch.note("ServerObjectGuard.conn", t);
            }
            // ② 游戏模式对象（W20 读值走它；对象被换 ⇒ 读到的永远是假值）
            try {
                Object gm = sp.gameMode;
                if (gm != null && gm.getClass() != net.minecraft.server.level.ServerPlayerGameMode.class) {
                    hit = (hit == null ? "" : hit + "; ") + "gameMode=" + gm.getClass().getName();
                    BaneGuard.tryUnswap(gm, net.minecraft.server.level.ServerPlayerGameMode.class);
                }
            } catch (Throwable t) {
                SilentWatch.note("ServerObjectGuard.mode", t);
            }
            if (hit != null) {
                SWAPS.incrementAndGet();
                lastNote = hit;
                GuardEvents.reportThrottled("serverobj357",
                        "[修357-W23 服务端对象守护] 服务端核心对象被掉包 ⇒ 已尝试反换回：" + hit
                                + "（不修的话 teleport/send/gameMode 读取会「成功但无效」）");
            }
        } catch (Throwable t) {
            SilentWatch.note("ServerObjectGuard.tick", t);
        }
    }

    /** 被掉包累计次数。 */
    public static long swaps() {
        return SWAPS.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = SWAPS.get();
            if (n == 0L) {
                return "服务端对象=正常";
            }
            return "服务端对象被换=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "服务端对象=?";
        }
    }
}