package com.terminalbane.client;

import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.FakeHolderDataGuard;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.PlayerLifecycleCoordinator;
import com.terminalbane.core.SilentWatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.player.LocalPlayer;

/**
 * 【修692】**客户端血量恒 20**（用户 2026-11-10 明确要求）。
 *
 * <p>实机 10:36 局：服务端血量已经是 20.0，但客户端 `LocalPlayer` 被换成
 * `DeathLocalPlayer` / 同步槽被写 0 ⇒ `客户端=0.0 / 服务端=20.0`，死亡界面照出。
 * 本类只做三件事：
 * <ol>
 *   <li>把本地玩家的原始同步血量槽写回 20（{@link FakeHolderDataGuard#writeRaw}，不走被覆写的 setHealth）；</li>
 *   <li>`deathTime = 0`；</li>
 *   <li>如果屏幕是原版/自定义死亡界面，关掉它。</li>
 * </ol>
 *
 * <p>只对客户端本地玩家执行；服务端由 BaneGuard 的每 tick 归位负责。
 * 总开关：{@link BaneConfig#healthAlwaysFull}（默认开）。
 */
public final class ClientHealthPin {

    private static final AtomicLong ROUNDS = new AtomicLong();
    private static final AtomicLong WROTE = new AtomicLong();
    private static final AtomicLong SCREENS = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();
    /** 【审查修复 P1-1】因原版死亡界面在场而跳过的次数（可观测：区分"没生效"与"故意让路"）。 */
    private static final AtomicLong DEAD_SKIPS = new AtomicLong();

    private ClientHealthPin() {
    }

    /** 由 ClientEvents 每客户端 tick 调。 */
    public static void tick() {
        try {
            if (!com.terminalbane.core.DefenseSeal.clientHooks() || !com.terminalbane.core.DefenseSeal.healthAlwaysFull()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            LocalPlayer player = mc.player;
            // 【审查修复 P1-1 · 2026-12-01】原版死亡界面一旦出现，说明**服务端已经判死**
            //   （ClientboundPlayerCombatKillPacket 才会开这个屏）。此时再钉血/关屏只会造成软锁：
            //   客户端显示满血站着、却没有"重生/返回标题"按钮，只能强退重连。
            //   服务端没判死时（对手把本地同步槽写 0）不会有这个屏 ⇒ 钉血逻辑照旧生效。
            // 【修1112】2026-12-07 13:07 局：服务端**没有**判死（生命周期 ACTIVE、写血被拦并回填 20），
            //   界面是第三方在客户端塞的；旧逻辑见到 DeathScreen 就一律让路 ⇒ 界面永久停在屏幕上。
            //   现在只对**服务端真死（REAL_DEAD）**让路；其余情况照常钉血并在末尾关屏。
            boolean realDead = false;
            try {
                realDead = PlayerLifecycleCoordinator.phase(player.getUUID())
                        == PlayerLifecycleCoordinator.Phase.REAL_DEAD
                        // 【修1114】服务端已发真死包（网络来源）⇒ 本机没有服务端会话时 phase=OFFLINE，
                        //   只靠相位会误判成"非真死"⇒ 钉血 + 关屏 ⇒ 真死界面消失。以标记为准。
                        || com.terminalbane.core.ServerDeathMark.active();
            } catch (Throwable ignored) {
                /* 允许：读不到会话时按"非真死"处理（下面关屏还会再核一次） */
            }
            // 【修1120】此刻持剑：用户 2026-12-07 16:02 要求「把真的死亡界面也吞掉，持剑就是不死」。
            //   判据是"此刻手上/副手/背包里有我方剑"，不看剑契/魂绑/宽限。
            //   关掉 BaneConfig.swallowRealDeath 即恢复修1114 的"真死必须让路"。
            boolean holdingSword = false;
            try {
                holdingSword = BaneConfig.swallowRealDeath
                        && com.terminalbane.core.BaneGuard.holding(player)
                        && !com.terminalbane.core.ServerDeathMark.forced();
            } catch (Throwable ignored) {
                /* 允许：读不到背包按未持剑处理（让路，保留重生入口） */
            }
            // 【修1146 · v62】没剑 + 服务端真死 ⇒ 一律让路（不再要求死亡界面已经创建）：
            //   旧判据带 mc.screen instanceof DeathScreen，真死包到达但界面还没建立的那一 tick
            //   仍会走下面钉血到 20 ⇒ 「血没清零就死 / 满血弹死亡界面 / 界面反复弹」。
            //   持剑玩家（holdingSword=true）不受影响，继续钉血金身。
            if (realDead && !holdingSword) {
                DEAD_SKIPS.incrementAndGet();
                return;
            }
            ROUNDS.incrementAndGet();
            // 原始同步槽：即使 getHealth 被 DeathLocalPlayer 覆写成 0，HUD/原版也读这个槽。
            boolean wrote = FakeHolderDataGuard.writeRaw(player, 20.0F);
            try {
                player.setHealth(20.0F);
            } catch (Throwable ignored) {
                /* 允许：子类覆写拒绝；raw 槽已写 */
            }
            // setHealth 之后再写一次，防子类覆写把槽改回 0。
            wrote = FakeHolderDataGuard.writeRaw(player, 20.0F) || wrote;
            try {
                player.deathTime = 0;
            } catch (Throwable ignored) {
                /* 允许：字段不可写时下一 tick 继续 */
            }
            if (wrote) {
                WROTE.incrementAndGet();
            }
            // 【审查修复 P1-1】只关**自定义**死亡屏，原版 DeathScreen 一律不动（那是唯一的重生入口）。
            // 【修1112】现在原版 DeathScreen 也关 —— 但只在**服务端非真死**时（realDead=false）。
            //   真死（REAL_DEAD）在上面已经 return，走不到这里。
            if (mc.screen != null && (!realDead || holdingSword)
                    && isDeathScreen(mc.screen.getClass().getName())) {
                mc.setScreen(null);
                if (mc.screen == null) {
                    SCREENS.incrementAndGet();
                    GuardEvents.reportThrottled("healthPin692:" + player.getUUID(),
                            "【修692】客户端血量恒 20：已关死亡界面（服务端非真死）");
                } else {
                    FAILED.incrementAndGet();
                }
            }
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.note("ClientHealthPin.tick", t);
        }
    }

    private static boolean isDeathScreen(String name) {
        return name != null && (name.equals(DeathScreen.class.getName()) || name.contains("DeathScreen"));
    }

    /** 体检页/调试用。 */
    public static String line() {
        return "客户端血量恒20=巡" + ROUNDS.get() + "/写" + WROTE.get() + "/关界面" + SCREENS.get()
                + "/让路(真死)" + DEAD_SKIPS.get() + "/失败" + FAILED.get();
    }
}
