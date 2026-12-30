package com.terminalbane.core;

import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修787】玩家"存在性/能力"巡检：补上伤害事件覆盖不到的两类打穿。
 *
 * <p>背景（2026-11-25 审查 §"什么能击败我方持剑玩家"）：
 * <ul>
 *   <li><b>直接摘除</b>：对手调 {@code Entity.remove()} / 换 {@code levelCallback} 时**不走伤害事件**，
 *       {@code BaneGuard.onAttack} 完全看不到 ⇒ 玩家"凭空消失"；</li>
 *   <li><b>能力改写</b>：{@code isSpectator=true} / {@code abilities.invulnerable} 被改，
 *       会让后续所有战斗与免伤判据失效（人还在，但已经"不是玩家"）。</li>
 * </ul>
 *
 * <p>做法：只读巡检 + **最小修复**（异常移除尝试 {@code unsetRemoved()}），全部记账。
 * 不碰伤害链、不改事件优先级 —— 那条线与对手硬碰需要实机验证。
 */
public final class PlayerPresenceGuard {

    /** 同一玩家同一类异常 10 秒内只记一条（防刷屏）。 */
    private static final long LEDGER_THROTTLE_MS = 10000L;
    private static final Map<String, Long> LAST_NOTE = new ConcurrentHashMap<String, Long>();

    private PlayerPresenceGuard() {
    }

    /** 由 {@code BaneGuard.onPlayerTick} 每 tick 调用（内部极轻：两次字段读 + 一次 map 查）。 */
    public static void tick(ServerPlayer player) {
        if (player == null) {
            return;
        }
        try {
            checkGhostRemoval(player);
            checkCapabilityTamper(player);
            checkKickPath(player);
        } catch (Throwable t) {
            SilentWatch.note("PlayerPresenceGuard.tick", t);
        }
    }

    /** 异常移除：已 removed、没死、血>0、但服务端玩家表里还有他 ⇒ 拉回来。 */
    private static void checkGhostRemoval(ServerPlayer player) {
        try {
            if (!player.isRemoved()) {
                return;
            }
            // 【修1113】判据从纯血量改为"护体优先"：对手先写血=0 再 setRemoved 时，
            //   旧判据会把这条唯一的"摘除拉回"主动放过（与死亡界面同族的判据投毒）。
            //   护体在场（含魂绑/剑契/10s 宽限）⇒ 服务端没走真死流程，一定是外部摘除，必须拉回；
            //   真死时 phase=REAL_DEAD ⇒ wardedNow=false，仍按原逻辑放过。
            boolean wardedPresence = false;
            try {
                wardedPresence = com.terminalbane.core.HolderWard.wardedNow(player);
            } catch (Throwable t) {
                SilentWatch.note("PlayerPresenceGuard.warded", t);
            }
            if (!wardedPresence && (player.isDeadOrDying() || player.getHealth() <= 0.0F)) {
                return; // 无护体的正常死亡，别动
            }
            if (player.server == null) {
                return;
            }
            ServerPlayer listed = player.server.getPlayerList().getPlayer(player.getUUID());
            if (listed == null) {
                return; // 服务端已经不认了：真正的退出/踢出，交给 KickGuard
            }
            // ★ 这里是"被摘除但没死"：写回未移除状态。
            //   unsetRemoved() 是 protected，这里用 setRemoved(null)（等价于清空 removalReason）；
            //   若该 API 在某些映射下不可用，退回反射（双名）。
            boolean restored = false;
            try {
                player.setRemoved(null);
                restored = !player.isRemoved();
            } catch (Throwable t) {
                restored = unsetByReflect(player);
            }
            if (!restored) {
                note(player, "ghostRemovalFail", "玩家被摘除且写回失败（血=" + player.getHealth() + "）");
                return;
            }
            note(player, "ghostRemoval",
                    "玩家被摘除但未死亡（血=" + player.getHealth() + "）⇒ 已 unsetRemoved 拉回");
        } catch (Throwable t) {
            SilentWatch.note("PlayerPresenceGuard.ghost", t);
        }
    }

    /**
     * 【修808】踢人路径补强（对标对手的 `PlayerListMixin`）。
     *
     * <p>我方只有 {@code KickGuardMixin} 拦 {@code ServerGamePacketListenerImpl.m_9942_}（发断开包那一刻）。
     * 但"把人从玩家表摘掉"是另一条路：{@code PlayerList.remove(player)} 不走那个方法，
     * 玩家会从玩家列表消失、不再被 tick，而连接可能还活着。
     *
     * <p>这里不去 mixin（SRG 名不可靠，写错就静默失效），改用**巡检**：连接还活着、但玩家表里没有他 ⇒ 记账。
     * 只记账不动手：把人硬塞回玩家表涉及登录流程，做错比被踢更糟。
     */
    private static void checkKickPath(ServerPlayer player) {
        try {
            if (player.server == null) {
                return;
            }
            boolean listed = player.server.getPlayerList().getPlayer(player.getUUID()) != null;
            // 1.20.1 的 ServerGamePacketListenerImpl 没有 getConnection()，字段是 connection
            boolean connAlive = player.connection != null
                    && player.connection.connection != null
                    && player.connection.connection.isConnected();
            if (!listed && connAlive) {
                note(player, "kickPath", "连接还活着但已不在玩家表里（疑似 PlayerList.remove 路径被利用）");
            }
        } catch (Throwable t) {
            SilentWatch.note("PlayerPresenceGuard.kick", t);
        }
    }

    /** 能力改写：旁观/无敌被对手拨掉或拔高时的留痕（只记账，不改创造/旁观玩家的合法状态）。 */
    private static void checkCapabilityTamper(ServerPlayer player) {
        try {
            boolean spectator = player.isSpectator();
            boolean wasSpectator = LAST_SPECTATOR.getOrDefault(player.getUUID(), Boolean.FALSE).booleanValue();
            LAST_SPECTATOR.put(player.getUUID(), Boolean.valueOf(spectator));
            if (spectator && !wasSpectator) {
                note(player, "spectator", "玩家被切到旁观（isSpectator 由 false→true）⇒ 战斗/免伤判据会失效");
            }
            boolean inv = player.getAbilities().invulnerable;
            boolean wasInv = LAST_INVUL.getOrDefault(player.getUUID(), Boolean.FALSE).booleanValue();
            LAST_INVUL.put(player.getUUID(), Boolean.valueOf(inv));
            if (wasInv && !inv && !player.isCreative() && !player.isSpectator()) {
                note(player, "invulOff", "无敌标志由 true→false（非创造/旁观）⇒ 可能被对手改写");
            }
        } catch (Throwable t) {
            SilentWatch.note("PlayerPresenceGuard.cap", t);
        }
    }

    /** 反射兜底：unsetRemoved（Mojmap/SRG 双名）。 */
    static boolean unsetByReflect(ServerPlayer player) {
        String[] names = {"unsetRemoved", "m_142467_"};
        for (String n : names) {
            try {
                java.lang.reflect.Method m = net.minecraft.world.entity.Entity.class.getDeclaredMethod(n);
                m.setAccessible(true);
                m.invoke(player);
                return !player.isRemoved();
            } catch (Throwable ignored) {
                /* 允许：试下一个名字 */
            }
        }
        return false;
    }

    private static final com.terminalbane.core.CanonicalMap<Boolean> LAST_SPECTATOR = new com.terminalbane.core.CanonicalMap<Boolean>();
    private static final com.terminalbane.core.CanonicalMap<Boolean> LAST_INVUL = new com.terminalbane.core.CanonicalMap<Boolean>();

    private static void note(ServerPlayer player, String kind, String detail) {
        try {
            long now = TrustedClock.monoMillis();
            String key = kind + "|" + player.getUUID();
            Long last = LAST_NOTE.get(key);
            if (last != null && now - last.longValue() < LEDGER_THROTTLE_MS) {
                SilentWatch.count("PlayerPresenceGuard." + kind);
                return;
            }
            LAST_NOTE.put(key, Long.valueOf(now));
            ActionLedger.record("修787 " + kind, detail);
            GuardEvents.reportThrottled("presence:" + kind, "【修787】" + detail);
        } catch (Throwable ignored) {
            /* 允许：记账失败不影响巡检本身 */
        }
    }

    /** 换局/退出时清缓存（由 PlayerLifecycleCoordinator 或断线回调调）。 */
    public static void forget(UUID id) {
        if (id == null) {
            return;
        }
        LAST_SPECTATOR.remove(id);
        LAST_INVUL.remove(id);
    }
}
