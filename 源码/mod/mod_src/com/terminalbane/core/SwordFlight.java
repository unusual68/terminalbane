package com.terminalbane.core;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修1145 · v60】持我方剑可飞行（服务端授权 + 双端同步）。
 *
 * <p>需求：有我方剑的玩家能够飞行；没剑后恢复普通行走（不残留飞行）。
 *
 * <p>做法（服务端权威，客户端由 MC 自带的 {@code ClientboundPlayerAbilitiesPacket} 同步）：
 * <ul>
 *   <li>每 tick 遍历在线真人：此刻持剑（{@link BaneGuard#holding}）且未处于旁观/创造、
 *       防御开启时 → 只授予 {@code abilities.mayfly=true}（【修1299】与创造模式同款：不强制起飞，
 *       双击空格开关飞行、跳跃上升、潜行下降，区别只是其他模式也能飞），并调用
 *       {@code ServerPlayer.onUpdateAbilities()} 同步到客户端。</li>
 *   <li>不再持剑/离线上 → 撤销**由我方授予的**飞行：只在 {@link #GRANTED} 记录里的人才回收，
 *       绝不碰玩家原本创造/旁观或其它来源的飞行（避免误伤）。</li>
 *   <li>授予是幂等的：状态没变化就不发包（onUpdateAbilities 每 tick 发会拖慢网络/客户端）。</li>
 * </ul>
 *
 * <p><b>与能力基线的协调</b>：{@link AbilityBaseline} 每 2 秒会把 mayfly 压回首次基线、
 * 把「flying=true 但基线 mayfly=false」当非法飞行压回。若不豁免，本类刚授予的飞行会在下一轮
 * 被还原。故 {@link AbilityBaseline} 对 {@link #isFlightGranted(UUID)} 为真者跳过 mayfly/flying 两项还原。
 *
 * <p>纪律：异常静默（{@link SilentWatch}），不写血量、不碰死亡标记；只在防御开启时介入。
 */
public final class SwordFlight {

    private SwordFlight() {
    }

    /** 由本类授予飞行的玩家（用于精确回收，避免误撤销第三方/创造/旁观飞行）。 */
    private static final Map<UUID, Boolean> GRANTED = new ConcurrentHashMap<UUID, Boolean>();

    /** 我方是否授予了该玩家飞行（供 AbilityBaseline 豁免）。 */
    public static boolean isFlightGranted(UUID id) {
        return id != null && GRANTED.containsKey(id);
    }

    /** 成功授予次数（诊断计数）。 */
    private static final java.util.concurrent.atomic.AtomicLong GRANTS =
            new java.util.concurrent.atomic.AtomicLong();

    public static long grants() {
        return GRANTS.get();
    }

    /**
     * 服务端每 tick 驱动（由 GuardTicker 调用，仅主线程）。
     */
    public static void tick(net.minecraft.server.MinecraftServer server) {
        if (server == null) {
            return;
        }
        // 开关关闭/防御关闭/安全实验模式：不再授予，但要主动回收之前由我方授予的飞行，
        // 避免"关了开关人还在飞"。故这些分支仍需遍历玩家（revoke 只对 GRANTED 内的人生效，O(1)）。
        boolean active = BaneConfig.swordFlight && DefensePolicy.enabled()
                && !DefenseSeal.safeMode() && !DefenseSeal.labMode();
        try {
            for (net.minecraft.server.level.ServerPlayer sp : server.getPlayerList().getPlayers()) {
                try {
                    if (!active) {
                        if (sp.isCreative() || sp.isSpectator()) {
                            GRANTED.remove(sp.getUUID());
                        } else {
                            revoke(sp);
                        }
                    } else {
                        tickPlayer(sp);
                    }
                } catch (Throwable t) {
                    SilentWatch.count("SwordFlight#player", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordFlight.tick", t);
        }
    }

    private static void tickPlayer(net.minecraft.server.level.ServerPlayer sp) {
        if (sp == null) {
            return;
        }
        if (sp.isSpectator() || sp.isCreative()) {
            // 创造/旁观自带飞行：只丢弃我方授权记录，绝不改它们原版能力（否则切创造会被关飞行）。
            GRANTED.remove(sp.getUUID());
            return;
        }
        // 我方生成的假玩家/裸靶不授予（它们不该飞）。
        if (OwnedFakePlayer.isOwnInstance(sp) || FakeHolderSpawner.isOurs(sp)) {
            revoke(sp);
            return;
        }
        boolean sword = BaneGuard.holding(sp);
        if (sword) {
            grant(sp);
        } else {
            revoke(sp);
        }
    }

    /** 授予飞行（幂等：状态未变则不发包）。 */
    private static void grant(net.minecraft.server.level.ServerPlayer sp) {
        net.minecraft.world.entity.player.Abilities a = sp.getAbilities();
        if (a == null) {
            return;
        }
        // 【修1299】与创造模式飞行一致：只授予"可以飞"（mayfly），不强制起飞。
        //   玩家像创造模式一样双击空格开始/停止飞行、跳跃上升、潜行下降；区别只是
        //   生存/冒险等其他模式持有我方剑也能飞。
        boolean changed = false;
        if (!a.mayfly) {
            a.mayfly = true;
            changed = true;
        }
        java.util.UUID id = sp.getUUID();
        boolean first = !GRANTED.containsKey(id);
        if (first) {
            GRANTED.put(id, Boolean.TRUE);
            GRANTS.incrementAndGet();
        }
        if (changed || first) {
            sync(sp);
            if (first) {
                GuardEvents.reportThrottled("swordFlight:" + id,
                        "【修1299 持剑飞行】已授予飞行能力（持我方剑｜mayfly=true，与创造模式同款双击空格飞行）");
                ActionLedger.record("swordFlightGrant", "持剑飞行已授予");
            }
        }
    }

    /** 仅回收"由我方授予"的飞行；不碰玩家原本的创造/旁观/第三方飞行。 */
    private static void revoke(net.minecraft.server.level.ServerPlayer sp) {
        if (sp == null) {
            return;
        }
        java.util.UUID id = sp.getUUID();
        // 【修1146 · v62】ConcurrentHashMap.remove 返回 Boolean；id 不在表里时返回 null。
        // 旧写法 `!GRANTED.remove(id)` 对 null 做自动拆箱 ⇒ NPE。没剑玩家每 tick 都走 revoke，
        // 日志刷「SwordFlight#player×1916」。用 Boolean.TRUE.equals 做 null-safe。
        if (!Boolean.TRUE.equals(GRANTED.remove(id))) {
            return;
        }
        net.minecraft.world.entity.player.Abilities a = sp.getAbilities();
        if (a != null) {
            boolean changed = false;
            if (a.flying) {
                a.flying = false;
                changed = true;
            }
            // 生存模式我方把 mayfly 也压回；若此刻又变成创造/旁观则别误关（tickPlayer 已提前 revoke）。
            if (a.mayfly) {
                a.mayfly = false;
                changed = true;
            }
            if (changed) {
                sync(sp);
            }
        }
        GuardEvents.reportThrottled("swordFlightOff:" + id,
                "【修1145 持剑飞行】剑已离手，飞行已回收");
    }

    /** 关开关/换世界：撤销全部授权。 */
    public static void revokeAll() {
        if (GRANTED.isEmpty()) {
            return;
        }
        GRANTED.clear();
    }

    /** 把能力同步到客户端（官方 API：内部构造 ClientboundPlayerAbilitiesPacket 发给本人）。 */
    private static void sync(net.minecraft.server.level.ServerPlayer sp) {
        try {
            sp.onUpdateAbilities();
        } catch (Throwable t) {
            SilentWatch.count("SwordFlight#sync", t);
        }
    }

    /** 生命周期 epoch 切换：丢弃授权记录。 */
    public static void forget(java.util.UUID id) {
        if (id != null) {
            GRANTED.remove(id);
        }
    }
}
