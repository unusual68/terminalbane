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
            // 【修672】★早退条件放开★：旧实现在这里要求 wardDeathGuard / defenseEnabled / holderWard
            //   **三个键全开**，否则整段（含下面的"强关假死界面"）一行都不跑。
            //   2026-11-08 19:16 局实证：护盾池 80 生效、血量满，屏幕上却留着死亡界面，
            //   日志里【神躯·死界反制】一次都没出现 ⇒ 就是被这三个键里的某一个挡在门外。
            //   现在：只要「防御总闸 + 客户端钩子」开着就进；**护体/持剑**的判据在下面逐项算，
            //   不满足时那一段自己会跳过（不会误关真人死亡界面）。
            if (!com.terminalbane.core.DefenseSeal.defenseEnabled() || !com.terminalbane.core.DefenseSeal.clientHooks()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            // 【修672】护体判据放宽：原来只认 holding（手上/背包里有我们的剑）。
            //   护盾档下"护体"由 HolderWard 判定（服务端一直在守着），持有判据可能为 false
            //   ⇒ 整段被挡在门外。现在：持有 **或** 护体成立 都进。
            boolean holder = false;
            try {
                holder = BaneGuard.holding(mc.player)
                        || com.terminalbane.core.HolderWard.wardedNow(mc.player);
            } catch (Throwable ignored) {
                /* 允许：读不到持有/护体状态时按"没有"处理（退回原版行为） */
            }
            if (!holder) {
                return;
            }
            // 【修1120】此刻持剑（不含 wardedNow 的魂绑/宽限）：
            //   · 真死界面一并吞掉的唯一否决条件；
            //   · 同时也是"不自动重生"的条件（吞了界面又替玩家重生 = 自己送死）。
            boolean holdingSword = false;
            try {
                holdingSword = com.terminalbane.core.BaneConfig.swallowRealDeath
                        && BaneGuard.holding(mc.player)
                        && !com.terminalbane.core.ServerDeathMark.forced();
            } catch (Throwable ignored) {
                /* 允许：读不到背包时按未持剑处理（退回修1114 行为） */
            }
            // 服务端免死闸是主裁决；客户端不得在保护链尚未完成时主动发重生包。
            // 旧逻辑在 isDeadOrDying=true 的瞬间自动 PERFORM_RESPAWN，导致服务端
            // 同 UUID 克隆仍在旧实体未完全摘除时被重复加入，随后出现 duplicate UUID、
            // DistanceManager 缺记录，表现为死后搜不到且无法移动。死亡界面仍由下方
            // 逻辑处理，真正重生只交给服务端/玩家按钮。
            com.terminalbane.core.PlayerLifecycleCoordinator.Phase phase =
                    com.terminalbane.core.PlayerLifecycleCoordinator.phase(mc.player.getUUID());
            // 【修1114】服务端真死标记（网络来源的 CombatKill 包）也算 REAL_DEAD：
            //   联机到别人的服时本机没有服务端会话，phase 恒为 OFFLINE ⇒ 只靠相位会判成"假死"，
            //   于是不发重生包、还去关界面 —— 客户端与服务端就这样各说各话。
            boolean realDead = phase == com.terminalbane.core.PlayerLifecycleCoordinator.Phase.REAL_DEAD
                    || com.terminalbane.core.ServerDeathMark.active();
            boolean serverWard = phase == com.terminalbane.core.PlayerLifecycleCoordinator.Phase.PROTECTED_DYING;
            boolean dying = realDead;
            boolean clientDead = false;
            try {
                clientDead = mc.player.isDeadOrDying() || mc.player.getHealth() <= 0.0F
                        || mc.player.deathTime > 0;
                dying |= clientDead;
            } catch (Throwable ignored) {
            }
            boolean protectedPending = com.terminalbane.core.PlayerLifecycleCoordinator
                    .protectedRecoveryPending(mc.player.getUUID());
            Screen scr = mc.screen;
            if (scr != null) {
                String n = scr.getClass().getName().toLowerCase(Locale.ROOT);
                boolean deathish = (scr instanceof net.minecraft.client.gui.screens.DeathScreen)
                        || n.contains("death") || n.contains("dead")
                        // 【修1120】持剑 + 服务端真死标 + 第三方混淆名界面 ⇒ 也算死亡接管
                        || (holdingSword && com.terminalbane.core.ServerDeathMark.active());
                // 【修669】旧判据只看 protectedPending（服务端已确认恢复）；护盾档下服务端只要没走到
                //   PROTECTED_DYING，这里就不关 ⇒ 屏幕上留着第三方死亡界面（14:36 局"血量没归零但有死亡界面"）。
                //   现在：护体成立且本地还活着关；protectedPending 时无条件关。
                boolean clientAlive = false;
                try {
                    clientAlive = mc.player.getHealth() > 0.0F && mc.player.deathTime <= 0;
                } catch (Throwable ignored) {
                    /* 允许：读不到本地玩家状态时按"不活着"处理（退回原版死亡界面，不误关） */
                }
                boolean warded = com.terminalbane.core.HolderWard.wardedNow(mc.player);
                // 【修1120】此刻持剑 ⇒ 连服务端真死（CombatKill）的界面也关（用户 16:02 指令）
                if (com.terminalbane.core.PlayerWardPolicy.closeDeathScreen(
                        warded, deathish, protectedPending, clientAlive, holdingSword)) {
                    mc.setScreen(null);
                    CLOSED.incrementAndGet();
                    GuardEvents.reportThrottled("warddeathui600",
                            "【神躯·死界反制】已强关假死界面（" + scr.getClass().getSimpleName()
                                    + "｜护体=" + warded + "/本地活着=" + clientAlive
                                    + "/持剑=" + holdingSword + "）");
                }
            }
            // 真死显示原版死亡界面并允许有限重生请求；保护态只关假死界面、不发克隆请求。
            if (protectedPending) {
                RESPAWN_TRIES.set(0);
                return;
            }
            long now = TrustedClock.monoMillis();
            if (!dying) {
                RESPAWN_TRIES.set(0);   // 脱离濒死 ⇒ 清零（下一轮死亡重新计）
                return;
            }
            // 【修1113】假死不发重生包：dying 里含 clientDead（客户端血被写 0 / deathTime>0），
            //   而 autoRespawn(dying, ...) 的实现是 `dying && !serverWard && !protectedPending`，
            //   realDead 形参根本没参与 —— 对手把客户端血写 0、服务端却还是 ACTIVE 时，
            //   这里会替对手发出 PERFORM_RESPAWN（服务端要么拒、要么按真死推进）。
            //   现在：护体在场就不算 dying，只认服务端 REAL_DEAD 或"无护体的客户端死亡"。
            boolean wardedAuto = false;
            try {
                wardedAuto = com.terminalbane.core.HolderWard.wardedNow(mc.player);
            } catch (Throwable ignored) {
                /* 允许：读不到护体状态时按"无护体"处理（退回原有自动重生行为） */
            }
            // 【修1120】持剑时**绝不**自动重生：界面已经被吞掉，再发 PERFORM_RESPAWN
            //   等于替玩家承认死亡（掉物品、换实体、克隆），与"持剑就是不死"直接矛盾。
            boolean autoDying = !holdingSword && (realDead || (dying && !wardedAuto));
            boolean allowAutoRespawn = !protectedPending && com.terminalbane.core.PlayerLifecyclePolicy.autoRespawn(
                    autoDying, serverWard, protectedPending, realDead);
            if (allowAutoRespawn && RESPAWN_TRIES.get() < RESPAWN_MAX && now - lastRespawnMs > 2000L) {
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

    /** 生命周期 epoch 切换时清理旧会话的自动重生节流与次数。 */
    public static void reset(java.util.UUID id) {
        try {
            if (Minecraft.getInstance() != null && Minecraft.getInstance().player != null
                    && id != null && id.equals(Minecraft.getInstance().player.getUUID())) {
                RESPAWN_TRIES.set(0);
                lastRespawnMs = 0L;
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("DeathRescue.reset", t);
        }
    }

    /** 自证行片段（客户端侧）。 */
    public static String line() {
        return "死界反制·客=关" + CLOSED.get() + "/复" + RESPAWN.get();
    }
}
