package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneGuard;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.TrustedClock;
import com.terminalbane.core.WardDeathGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EJ · 修600】防御端②（客户端半边）：**死亡界面 / 重生链反制**。
 *
 * <p>治「对手接管死亡界面（DeathRenderer：无法重生/无法退出）」与“假死界面”：
 * <ul>
 *   <li>持剑神躯生效时：死亡界面（原版或任何类名含 death/dead 的第三方界面）⇒ <b>强关</b>；</li>
 *   <li>已濒死且超过 2 秒仍未恢复 ⇒ <b>发一次重生请求</b>（逃生阀；服务端那份免死会同时把血拉满）。</li>
 * </ul>
 * 只在「带剑（含背包）＋防御总开关＋神躯＋wardDeathGuard」时生效；其它情形一律不动（交回原版）。
 */
public final class DeathRescue {

    private static final AtomicLong CLOSED = new AtomicLong();
    private static final AtomicLong RESPAWN = new AtomicLong();

    /**
     * 【接手轮 · 复核 P2】同一轮死亡内的重生请求**上限**。
     *
     * <p>类注释写"发**一次**重生请求"，实际是"每 2 秒一次、**无总次数上限**" ⇒ 真死时刷成重生包风暴
     * （而死亡界面又被本类强关 ⇒ 玩家点不到、只能等它发）。现在限 3 次（足够覆盖丢包），
     * **脱离濒死即清零**（下一轮死亡重新计）。
     */
    private static final java.util.concurrent.atomic.AtomicInteger RESPAWN_TRIES =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final int RESPAWN_MAX = 3;
    private static volatile long lastRespawnMs;

    private DeathRescue() {
    }

    /** 客户端 tick 调用（由 ClientEvents.onClientTick 挂）。 */
    public static void tick() {
        try {
            if (!BaneConfig.wardDeathGuard || !BaneConfig.defenseEnabled || !BaneConfig.holderWard) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            boolean holder = false;
            try {
                holder = BaneGuard.holding(mc.player);
            } catch (Throwable ignored) {
            }
            if (!holder) {
                return;
            }
            Screen scr = mc.screen;
            if (scr != null) {
                String n = scr.getClass().getName().toLowerCase(Locale.ROOT);
                boolean deathish = (scr instanceof net.minecraft.client.gui.screens.DeathScreen)
                        || n.contains("death") || n.contains("dead");
                if (deathish) {
                    mc.setScreen(null);
                    CLOSED.incrementAndGet();
                    GuardEvents.reportThrottled("warddeathui600",
                            "【神躯·死界反制】已强关死亡界面（" + scr.getClass().getSimpleName() + "）");
                }
            }
            long now = TrustedClock.monoMillis();
            boolean dying = false;
            try {
                dying = mc.player.isDeadOrDying();
            } catch (Throwable ignored) {
            }
            if (!dying) {
                RESPAWN_TRIES.set(0);   // 【接手轮】脱离濒死 ⇒ 清零（下一轮死亡重新计）
            }
            if (dying && RESPAWN_TRIES.get() < RESPAWN_MAX && now - lastRespawnMs > 2000L) {
                lastRespawnMs = now;
                RESPAWN_TRIES.incrementAndGet();
                try {
                    if (mc.getConnection() != null) {
                        mc.getConnection().send(new net.minecraft.network.protocol.game.ServerboundClientCommandPacket(
                                net.minecraft.network.protocol.game.ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
                        RESPAWN.incrementAndGet();
                        WardDeathGuard.noteRevive();
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段（客户端侧）。 */
    public static String line() {
        return "死界反制·客=关" + CLOSED.get() + "/复" + RESPAWN.get();
    }
}
