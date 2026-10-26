package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修114】剑 · 蓄力时序删去：按住右键期间，把周围「非玩家实体」的 tick 冻住。
 * <p>
 * 原理：{@code EntityTickGateMixin} 在 {@code Entity.tick} 的 HEAD 处查本类名单：
 * 名单内实体 → 整个 tick 直接短路（AI / 物理 / 自定义代码全部停摆）。
 * 双端各自维护「自己世界」的名单（客户端也冻 → 动画/位移全停，观感是真正的「时序删去」）。
 * <p>
 * 安全阀（三层）：① 松开右键 / 换物品 → {@code BaneSwordItem.releaseUsing} 立即 {@link #clear()}；
 * ② 看门狗（{@code BaneGuard.onPlayerTick} 双端）；③ 兜底自检：{@link #isFrozen} 里
 * 1.5 秒没被喂养 → 名单自动作废（任何路径残留都会在 1.5 秒内自行恢复）。
 */
public final class TimeStall {

    private TimeStall() {
    }

    /** 是否处于时序删去（fast-path：false 时全链路零开销）。 */
    private static volatile boolean active = false;
    /** 冻结名单（实体 UUID）。 */
    private static final Set<UUID> FROZEN = ConcurrentHashMap.newKeySet();
    /** 名单上次刷新时刻（ms）。 */
    private static volatile long lastRefresh = 0L;
    /** 上次「被喂养」时刻（ms）——看门狗 / 兜底自检用。 */
    private static volatile long lastSeen = 0L;
    /** 【第32轮修124】会话开始时刻（ms）——总时长上限用（切换武器后继续计时）。 */
    private static volatile long sessionStart = 0L;
    /** 【第32轮修135】格挡冻结名单（学「永爱之刃」Guard）：被弹反的攻击者单独停住（UUID → 到期时刻 ms）。 */
    private static final java.util.Map<UUID, Long> GUARD_FROZEN = new ConcurrentHashMap<>();

    /**
     * 由 {@code BaneSwordItem.onUseTick} 每 tick 调用（双端各自跑）。
     *
     * @param user 持剑使用者
     * @param used 已按住 tick 数（0.3 秒 = 6 tick 后才启动时序删去，防快速点击误触）
     * @return 当前冻结名单大小（未激活返回 0）
     */
    public static int onUseTick(LivingEntity user, int used) {
        try {
            if (!BaneConfig.swordStall) {
                if (active) {
                    clear();
                }
                return 0;
            }
            long now = TrustedClock.monoMillis();
            lastSeen = now;
            if (used < 6) {
                return 0; // 0.3 秒内不时序删去
            }
            if (!active) {
                active = true;
                sessionStart = now; // 【第32轮修124】新会话：开始计时（切换武器后时序删去继续，直到总时长）
            }
            if (now - lastRefresh < 180L) {
                return FROZEN.size();
            }
            lastRefresh = now;
            double r = Math.max(4.0D, BaneConfig.swordStallRadius);
            Set<UUID> next = new java.util.HashSet<>();
            for (Entity e : user.level().getEntities(user, user.getBoundingBox().inflate(r),
                    e -> !(e instanceof Player))) {
                next.add(e.getUUID());
            }
            FROZEN.clear();
            FROZEN.addAll(next);
            return FROZEN.size();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * 【CR88m】廉价判据：时序删去是否处于激活态（不查具体实体、不做超时自检）。
     * <p>EntityTickGate 先用它短路；true 时再走完整的 isFrozen。
     */
    public static boolean any() {
        return active;
    }

    /**
     * 【第32轮修122】供粒子冻结等查询：当前是否处于时序删去（含超时自检）。
     */
    public static boolean isActive() {
        try {
            if (!active) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (now - sessionStart > stallMaxMs()) {
                clear(); // 【第32轮修124】总时长到 → 自动解除
                return false;
            }
            if (now - lastSeen > 1500L) {
                active = false;
                FROZEN.clear();
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【第32轮修124】时序删去总时长（ms）——由配置「最长蓄力（秒）」控制。 */
    private static long stallMaxMs() {
        try {
            return (long) (Math.max(5.0D, BaneConfig.swordStallSeconds) * 1000.0D);
        } catch (Throwable ignored) {
            return 60_000L;
        }
    }

    /**
     * 实体是否被时序删去冻结（由 {@code EntityTickGateMixin} 每 tick 查询）。
     * <p>兜底自检：1.5 秒没人喂养 → 自动作废（防任何路径的残留冻结）。
     */
    public static boolean isFrozen(Entity e) {
        if (!active) {
            return false;
        }
        long now = TrustedClock.monoMillis();
        if (now - sessionStart > stallMaxMs()) {
            clear();
            return false;
        }
        if (now - lastSeen > 1500L) {
            active = false;
            FROZEN.clear();
            return false;
        }
        try {
            if (e instanceof Player) {
                return false;
            }
            // 【第32轮修135】格挡冻结：被「时序删去格挡」弹反的攻击者单独停住（含不在半径内的远程袭击）。
            Long guardUntil = GUARD_FROZEN.get(e.getUUID());
            if (guardUntil != null) {
                if (now < guardUntil) {
                    return true;
                }
                GUARD_FROZEN.remove(e.getUUID());
            }
            return FROZEN.contains(e.getUUID());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 解除时序删去（松开右键 / 换物品 / 看门狗）。返回解除前冻结的实体数。 */
    public static int clear() {
        try {
            int n = FROZEN.size();
            FROZEN.clear();
            active = false;
            lastRefresh = 0L;
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 【第32轮修135】本次时序删去会话开始时间（ms）——供「衔尾裁决」窗口判断。 */
    public static long sessionStart() {
        return sessionStart;
    }

    /**
     * 【第32轮修135】格挡冻结（学「永爱之刃」Guard 的弹反）：把被格挡的攻击者单独「停住」。
     * 与 FROZEN 名单并行生效（即使它在半径外、或被下一轮重扫覆盖，也照样停）。
     *
     * @param e  目标实体（玩家与 null 自动忽略）
     * @param ms 停住时长（毫秒）
     */
    public static void guardFreeze(Entity e, long ms) {
        try {
            if (e == null || e instanceof Player) {
                return;
            }
            long now = TrustedClock.monoMillis();
            GUARD_FROZEN.values().removeIf(v -> v < now); // 顺手清理过期项
            GUARD_FROZEN.put(e.getUUID(), now + Math.max(100L, ms));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 看门狗（由 {@code BaneGuard.onPlayerTick} 双端调用）：
     * 「已激活但玩家不再持剑使用」且 400ms 没喂养 → 立即解除。
     */
    public static void tickWatchdog(LivingEntity user) {
        // 【第32轮修124】语义升级：不再因"没拿剑"解除——切换武器要保持时序删去。
        // 改为纯保养（"未持剑 0.4s 清"的旧行为取消；总时长 / 1.5s 自愈在 isActive/isFrozen 里管）。
        keepAlive();
    }

    /** 【第32轮修124】保养：会话在 → 持续喂养（防 1.5s 自愈误触；切换武器后时序删去靠它续命）。 */
    public static void keepAlive() {
        try {
            if (!active) {
                return;
            }
            lastSeen = TrustedClock.monoMillis();
        } catch (Throwable ignored) {
        }
    }
}
