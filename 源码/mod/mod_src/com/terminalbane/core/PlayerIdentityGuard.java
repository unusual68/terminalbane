package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修368-W34 · 玩家实例身份守护】（红队第十一轮 W34）
 *
 * <p>推演结论：{@code server.getPlayerList().getPlayers()} 被 **15 处**使用
 * （{@code BaneCore}／{@code KlassGuard}／{@code SwordGuard}／{@code GuardTicker}／{@code SlotRollback}…），
 * {@code getPlayer(uuid)} 亦被用（{@code SwordTech:586}）—— 但**没有任何"同 UUID 的 ServerPlayer 实例身份基线"**。
 * 把列表里的玩家换成伪造实例 ⇒ 我方所有"守护玩家"的动作都作用在**假对象**上
 * （这是 W23 的同族，但这条直击"我到底在守谁"）。
 *
 * <p>刀法（每 2 秒，两条判据）：
 * <ol>
 *   <li>**实例身份基线**：同 UUID 的 {@code ServerPlayer} 实例在一局内不变；变了 ⇒ 告警
 *       （重新登录会换实例，但同一会话内不该换；换则记为事件并更新基线防刷屏）；</li>
 *   <li>**两 API 互校**：{@code getPlayers()} 里的实例与 {@code getPlayer(uuid)} 返回的实例
 *       必须**是同一个引用**；不同 ⇒ 说明列表被做过手脚 ⇒ 告警。</li>
 * </ol>
 */
public final class PlayerIdentityGuard {

    private static final AtomicLong SWAPS = new AtomicLong();
    private static volatile long lastCheck = 0L;
    private static volatile String lastNote = "";
    private static final java.util.Map<java.util.UUID, Object> BASE =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Object>();

    private PlayerIdentityGuard() {
    }

    /** 每 2 秒一次（由服务端 tick 驱动）。 */
    public static void tickServer(net.minecraft.server.MinecraftServer server) {
        try {
            if (!BaneConfig.playerIdentityGuard || server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < 2000L) {
                return;
            }
            lastCheck = now;
            Object list = server.getPlayerList();
            if (list == null) {
                return;
            }
            for (net.minecraft.server.level.ServerPlayer sp : server.getPlayerList().getPlayers()) {
                try {
                    if (sp == null) {
                        continue;
                    }
                    java.util.UUID id = sp.getUUID();
                    // ① 实例身份基线
                    Object b = BASE.get(id);
                    if (b == null) {
                        BASE.put(id, sp);
                    } else if (b != sp) {
                        SWAPS.incrementAndGet();
                        lastNote = "同 UUID 玩家实例被换（列表里是另一个实例）";
                        GuardEvents.reportThrottled("playerid368",
                                "[修368-W34 玩家实例] " + lastNote
                                        + " ⇒ 我方所有「守护玩家」的动作可能作用在假对象上；已更新基线");
                        BASE.put(id, sp);
                    }
                    // ② 两 API 互校：必须同一个引用
                    try {
                        net.minecraft.server.level.ServerPlayer direct =
                                server.getPlayerList().getPlayer(id);
                        if (direct != null && direct != sp) {
                            SWAPS.incrementAndGet();
                            lastNote = "getPlayer(uuid) 与列表返回不同实例";
                            GuardEvents.reportThrottled("playerid368",
                                    "[修368-W34 玩家实例] " + lastNote
                                            + "（同一 UUID 两个实例 ⇒ 列表被做过手脚）");
                        }
                    } catch (Throwable t) {
                        SilentWatch.note("PlayerIdentityGuard.direct", t);
                    }
                } catch (Throwable t) {
                    SilentWatch.note("PlayerIdentityGuard.player", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("PlayerIdentityGuard.tick", t);
        }
    }

    /** 生命周期 epoch 切换时忘掉旧的实例身份基线。 */
    public static void forget(java.util.UUID id) {
        if (id != null) BASE.remove(id);
    }

    /** 事件累计次数。 */
    public static long swaps() {
        return SWAPS.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = SWAPS.get();
            if (n == 0L) {
                return "玩家实例=正常";
            }
            return "玩家实例异常=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "玩家实例=?";
        }
    }
}