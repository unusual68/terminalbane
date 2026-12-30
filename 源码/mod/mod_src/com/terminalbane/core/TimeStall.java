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
    /** 冻结名单（实体 UUID）——【P1-2026-10-31】按 side 分两张表。
     *  旧实现是单份静态：单机双端同 classloader，而 onUseTick 两端都跑、各用自己 level 的实体集，
     *  每 180ms clear()+addAll ⇒ 两边互相覆盖（名单抖动），且无法按维度隔离。 */
    private static final Set<UUID> FROZEN_SERVER = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> FROZEN_CLIENT = ConcurrentHashMap.newKeySet();
    /** 名单上次刷新时刻（ms）。【20261223】按端分开：旧单份 lastRefresh 在单机双端会互相饿死（一端刷新后另一端直接 return 不更新自己的表）。 */
    private static volatile long lastRefresh = 0L;
    private static volatile long lastRefreshServer = 0L;
    private static volatile long lastRefreshClient = 0L;
    /** 【20261223】刷新间隔（ms）：180→100ms；另外 isFrozen 有实时坐标圈兜底，新实体/进圈实体当 tick 即冻。 */
    private static final long REFRESH_MS = 100L;
    /** 【20261223 · 用户实测反馈】最近一次“仍在按右键用剑”的 onUseTick 时刻（ms）。
     *  按住持续期间到达总时长上限时自动续期，不再 60s 到点直接失效；只有真正停用/切剑后才走原上限/冷却。 */
    private static volatile long lastUseTickMs = 0L;
    /** 【20261223 · 加强时停】持剑者缓存坐标/半径（双端各自维护；isFrozen 实时圈判据用，免每实体查世界/玩家表）。 */
    private static volatile double ownerX, ownerY, ownerZ;
    private static volatile double stallRadius = 16.0D;
    private static volatile boolean ownerPosValid = false;
    /** 上次「被喂养」时刻（ms）——看门狗 / 兜底自检用。 */
    private static volatile long lastSeen = 0L;
    /** 【第32轮修124】会话开始时刻（ms）——总时长上限用（切换武器后继续计时）。 */
    private static volatile long sessionStart = 0L;
    /** 【第32轮修135】格挡冻结名单（通用做法Guard）：被弹反的攻击者单独停住（UUID → 到期时刻 ms）。 */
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
            if (now < cooldownUntil) {
                if (active) {
                    clear();
                }
                return 0;   // 【修952】硬上限到点后的冷却期，不许重建
            }
            lastSeen = now;
            if (used < 6) {
                return 0; // 0.3 秒内不时序删去
            }
            lastUseTickMs = now;
            boolean clientSide = user.level().isClientSide();
            try {
                stallDim = String.valueOf(user.level().dimension().location());
                ownerX = user.getX();
                ownerY = user.getY();
                ownerZ = user.getZ();
                ownerPosValid = true;
                if (user instanceof net.minecraft.world.entity.player.Player op) {
                    ownerId = op.getUUID();
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            if (!active) {
                active = true;
                sessionStart = now; // 【第32轮修124】新会话：开始计时（切换武器后时序删去继续，直到总时长）
            }
            // 【修937】半径对齐；【20261223】每 tick 缓存有效半径（isFrozen 实时圈用）
            double r = Math.max(4.0D, BaneConfig.swordStallRadius);
            if (BaneConfig.stallMatchAttackRange) {
                r = Math.max(r, BaneConfig.specialRange);
            }
            stallRadius = r;
            long sideLast = clientSide ? lastRefreshClient : lastRefreshServer;
            if (now - sideLast < REFRESH_MS) {
                return (clientSide ? FROZEN_CLIENT : FROZEN_SERVER).size();
            }
            if (clientSide) {
                lastRefreshClient = now;
            } else {
                lastRefreshServer = now;
            }
            lastRefresh = now;
            Set<UUID> next = new java.util.HashSet<>();
            // 【修919/20261223】除持剑者本人外全冻（含真玩家/假玩家/我方生物）；是否冻其它玩家由开关控制
            final boolean freezePlayers = BaneConfig.swordStallFreezePlayers;
            for (Entity e : user.level().getEntities(user, user.getBoundingBox().inflate(r),
                    e -> e != user && (freezePlayers || !(e instanceof Player)))) {
                next.add(e.getUUID());
            }
            Set<UUID> table = clientSide ? FROZEN_CLIENT : FROZEN_SERVER;
            table.clear();
            table.addAll(next);
            return table.size();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * 【CR88m】廉价判据：时序删去是否处于激活态（不查具体实体、不做超时自检）。
     * <p>EntityTickGate 先用它短路；true 时再走完整的 isFrozen。
     */
    /** 【修919】当前时停维度（空 = 未激活）。 */
    /** 【修939】当前时停的持有者（用于死亡/下线时强制解除）。 */
    private static volatile java.util.UUID ownerId;

    public static java.util.UUID owner() {
        return ownerId;
    }

    /** 【修939】由 EntityPurge 周期校验：持有者死亡/离线 ⇒ 立刻解除时停。 */
    public static void validateOwner(net.minecraft.server.MinecraftServer server) {
        try {
            if (!active || ownerId == null || server == null) {
                return;
            }
            net.minecraft.server.level.ServerPlayer sp = server.getPlayerList().getPlayer(ownerId);
            if (sp == null || sp.isDeadOrDying() || sp.isRemoved()) {
                hardClear();
                GuardEvents.reportThrottled("stallOwner:" + ownerId,
                        "[修939 时停解除] 持有者已死亡/离线 ⇒ 已强制结束时停");
            }
        } catch (Throwable t) {
            SilentWatch.note("TimeStall.validateOwner", t);
        }
    }

    /**
     * 【修945】**宽限期续命**：切武器后 `onUseTick` 不再跑，冻结名单会停在上一拍快照。
     * 由 EntityPurge 每 10 tick 调一次：只要还在宽限内，就按**持有者当前位置**重算冻结名单，
     * 并刷新 lastSeen（避免 1.5 秒自愈把时停清掉）。
     */
    public static void retain(net.minecraft.server.MinecraftServer server) {
        try {
            if (!active || softUntil <= 0L || server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now >= softUntil) {
                return;   // 宽限已过，交给 isActive() 正常清理
            }
            net.minecraft.server.level.ServerPlayer sp =
                    ownerId == null ? null : server.getPlayerList().getPlayer(ownerId);
            if (sp == null) {
                return;
            }
            lastSeen = now;   // 续命
            try {
                ownerX = sp.getX();
                ownerY = sp.getY();
                ownerZ = sp.getZ();
                stallDim = String.valueOf(sp.level().dimension().location());
                ownerPosValid = true;
            } catch (Throwable ignored) {
            }
            double r = Math.max(4.0D, BaneConfig.swordStallRadius);
            if (BaneConfig.stallMatchAttackRange) {
                r = Math.max(r, BaneConfig.specialRange);
            }
            stallRadius = r;
            java.util.Set<java.util.UUID> next = new java.util.HashSet<java.util.UUID>();
            for (net.minecraft.world.entity.Entity e : sp.level().getEntities(sp,
                    sp.getBoundingBox().inflate(r), e -> e != sp)) {
                next.add(e.getUUID());
            }
            if (!sp.level().isClientSide()) {
                FROZEN_SERVER.clear();
                FROZEN_SERVER.addAll(next);
            } else {
                FROZEN_CLIENT.clear();
                FROZEN_CLIENT.addAll(next);
            }
        } catch (Throwable t) {
            SilentWatch.note("TimeStall.retain", t);
        }
    }

    public static String dimension() {
        return stallDim;
    }

    public static boolean any() {
        return active;
    }

    /**
     * 【第32轮修122】供粒子冻结等查询：当前是否处于时序删去（含超时自检）。
     */
    /** 【修918】"松开/换武器"后的宽限截止时刻（0 = 没软释放）。 */
    private static volatile long softUntil = 0L;

    /** 【修919】时停生效的维度（方块 tick 冻结按维度判）。 */
    private static volatile String stallDim = "";


    /**
     * 【修918】软释放：松开右键或**切走武器**时不再立刻解除时停，
     * 而是进入宽限（默认 {@code swordStallAfterSwitchMs}，4 秒），期间换回剑/继续按右键都能续上。
     */
    public static void softRelease() {
        try {
            if (!active) {
                return;
            }
            softUntil = TrustedClock.monoMillis()
                    + Math.max(500L, BaneConfig.swordStallAfterSwitchMs);
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 立即解除（死亡/下线/关开关用）。 */
    public static void hardClear() {
        softUntil = 0L;
        cooldownUntil = 0L;
        ownerId = null;
        clear();
    }

    /**
     * 【修1025 · M3】"当前 ServerLevel.tick 上下文"的维度（ThreadLocal）。
     *
     * <p>为什么需要：{@code ServerChunkCache.tick} / {@code LevelTicks.tick} 这两个 mixin 拿不到所属维度
     * （ServerChunkCache 有 level 字段但 remap=false 下不能直读；LevelTicks 根本没有 level 引用），
     * 旧版只能调无参 {@code isActive()} ⇒ A 维度开时停会连带冻结 B 维度的区块加载/计划刻（11-27 P0-1 残留）。
     * 由 {@code ServerLevelFreezeMixin} 在 {@code ServerLevel.tick}（SRG m_8793_）HEAD/TAIL 设置/清理；
     * 不在该上下文时退回全局判据（保持旧行为，不制造新语义）。
     */
    private static final ThreadLocal<net.minecraft.world.level.Level> TICKING_LEVEL =
            new ThreadLocal<net.minecraft.world.level.Level>();

    /** 【修1025】进入某个 ServerLevel.tick 时登记维度（由 ServerLevelFreezeMixin HEAD 调用）。 */
    public static void markTickingLevel(net.minecraft.world.level.Level level) {
        try {
            if (level == null) {
                TICKING_LEVEL.remove();
            } else {
                TICKING_LEVEL.set(level);
            }
        } catch (Throwable t) {
            SilentWatch.note("TimeStall.markTickingLevel", t);
        }
    }

    /** 【修1025】离开 ServerLevel.tick 时清理（TAIL 调用；异常路径下一 tick HEAD 会覆盖）。 */
    public static void clearTickingLevel() {
        try {
            TICKING_LEVEL.remove();
        } catch (Throwable t) {
            SilentWatch.note("TimeStall.clearTickingLevel", t);
        }
    }

    /**
     * 【修1025】按"当前正在 tick 的维度"判时停：在 ServerLevel.tick 上下文内等价于
     * {@code isActive(level)}；上下文外退回无参 {@code isActive()}（旧行为）。
     */
    public static boolean isActiveForTickingLevel() {
        try {
            net.minecraft.world.level.Level level = TICKING_LEVEL.get();
            return level != null ? isActive(level) : isActive();
        } catch (Throwable t) {
            SilentWatch.note("TimeStall.isActiveForTickingLevel", t);
            return isActive();
        }
    }

    /** 【修952】带维度的判据：只冻结当前时停维度，别维度不再被四个 freeze mixin 连带停掉。 */
    public static boolean isActive(net.minecraft.world.level.Level level) {
        if (!isActive()) {
            return false;
        }
        if (level == null) {
            return true;
        }
        try {
            String dim = level.dimension().location().toString();
            String cur = stallDim;
            return cur == null || cur.isEmpty() || cur.equals(dim);
        } catch (Throwable t) {
            return true;
        }
    }

    public static boolean isActive() {
        try {
            if (!active) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            // 【修918】软释放宽限：换武器/松手后仍在宽限内 ⇒ 继续有效
            if (softUntil > 0L) {
                if (now < softUntil) {
                    return true;
                }
                softUntil = 0L;
                clear();
                return false;
            }
            if (now - sessionStart > stallMaxMs()) {
                // 【20261223 · 按住续期】用户实测：按住右键约 60s 后时停自动失效。
                //   只要最近 350ms 内仍在调用 onUseTick（确实按着右键用剑），就刷新会话起点继续停；
                //   只有真正停用/切剑（onUseTick 不再跑）才走原总时长上限与 5s 冷却。
                if (now - lastUseTickMs <= 350L) {
                    sessionStart = now;
                } else {
                    clear(); // 【第32轮修124】总时长到 → 自动解除
                    cooldownUntil = now + 5_000L;   // 【修952】冷却 5s，防下一 tick 续上
                    return false;
                }
            }
            if (now - lastSeen > 1500L) {
                active = false;
                FROZEN_SERVER.clear();
                FROZEN_CLIENT.clear();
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
            // 【20261223 · 按住续期】同上：仍在持续按住用剑 ⇒ 刷新会话起点，不失效
            if (now - lastUseTickMs <= 350L) {
                sessionStart = now;
            } else {
                clear();
                cooldownUntil = now + 5_000L;   // 【修952】
                return false;
            }
        }
        if (now - lastSeen > 1500L) {
            active = false;
            FROZEN_SERVER.clear();
            FROZEN_CLIENT.clear();
            return false;
        }
        try {
            if (e == null) {
                return false;
            }
            // 【20261223 · 加强时停】只排除持剑者本人；其它玩家（含真玩家/假玩家）由 swordStallFreezePlayers 控制。
            //   旧实现 `if (e instanceof Player) return false;` 让“含真玩家”的口径从未生效。
            if (ownerId != null && e.getUUID().equals(ownerId)) {
                return false;
            }
            if (e instanceof Player && !BaneConfig.swordStallFreezePlayers) {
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
            Set<UUID> table = (e.level() != null && e.level().isClientSide()) ? FROZEN_CLIENT : FROZEN_SERVER;
            if (table.contains(e.getUUID())) {
                return true;
            }
            // 【20261223 · 参考 某剑类模组】全维度时停：同维度所有非持剑者实体都停（含远处 Boss/玩家/新生成实体）。
            if (BaneConfig.swordStallWholeDimension && inStallDimension(e)) {
                return true;
            }
            // 【20261223 · 加强时停】实时坐标圈兜底（半径模式）：名单 100ms 刷新之间的新实体/进圈实体/刷新漏网者，当 tick 即冻。
            return inStallZone(e);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【20261223 · 参考 某剑类模组】实体是否在时停维度（全维度冻结用）。 */
    private static boolean inStallDimension(Entity e) {
        try {
            if (!active || e == null || e.level() == null) {
                return false;
            }
            String dim = stallDim;
            if (dim == null || dim.isEmpty()) {
                return false;
            }
            return dim.equals(String.valueOf(e.level().dimension().location()));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【20261223】实体是否在持剑者时停圈内（同维度、距离≤当前有效半径）；不查实体表/玩家表，零额外分配。 */
    private static boolean inStallZone(Entity e) {
        try {
            if (!active || !ownerPosValid || e == null || e.level() == null) {
                return false;
            }
            String dim = stallDim;
            if (dim == null || dim.isEmpty()) {
                return false;
            }
            if (!dim.equals(String.valueOf(e.level().dimension().location()))) {
                return false;
            }
            double r = stallRadius;
            if (r < 1.0D) {
                return false;
            }
            double dx = e.getX() - ownerX;
            double dy = e.getY() - ownerY;
            double dz = e.getZ() - ownerZ;
            return dx * dx + dy * dy + dz * dz <= r * r;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 解除时序删去（松开右键 / 换物品 / 看门狗）。返回解除前冻结的实体数。 */
    public static int clear() {
        try {
            int n = FROZEN_SERVER.size() + FROZEN_CLIENT.size();
            FROZEN_SERVER.clear();
            FROZEN_CLIENT.clear();
            active = false;
            lastRefresh = 0L;
            lastRefreshServer = 0L;
            lastRefreshClient = 0L;
            lastUseTickMs = 0L;
            ownerPosValid = false;
            // 【P1-2026-10-31】原来不清 sessionStart / GUARD_FROZEN：
            //   ① sessionStart 残留 ⇒ 下一次开会话的"总时长"判断沿用旧起点（可能立刻被判定超时）；
            //   ② isFrozen 首行 `!active` 直接 false ⇒ 格挡冻结 guardFreeze 在 clear 之后**永久失效**。
            sessionStart = 0L;
            softUntil = 0L;   // 【修947】解除后不留宽限残值（否则下一次切武器会被旧截止时刻骗过）
            GUARD_FROZEN.clear();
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
     * 【第32轮修135】格挡冻结（通用做法Guard 的弹反）：把被格挡的攻击者单独「停住」。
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
        // 【P1-2026-10-31 实机】**保养不能无条件喂**：旧实现每 tick 无条件 keepAlive()，
        //   于是"1.5 秒没人喂养就自愈"这条安全阀被自己喂死；切武器早退不 clear() 时会停到
        //   swordStallSeconds（默认 60 秒），期间区块/时间/计划刻/粒子全停 ⇒ 存档层误伤。
        //   现在：只有在"确实还在按右键用剑"时才喂；否则立即 clear()。
        //
        // 【修947】★不再依赖 releaseUsing 一定跑到★
        //   实机 01:27:41 开时停 → 01:27:42 就打印"已松手/已切武器 ⇒ 立即解除（宽限已过）"，
        //   说明切武器那一刻 softUntil 仍是 0（releaseUsing 没执行/被吞），宽限从未建立。
        //   这里改成按"手里还有没有剑"分流：
        //     · 切走武器（手里无剑）⇒ 自己建立 4 秒宽限并续命；
        //     · 仍握着剑（只是松开右键）⇒ 立即解除（保持"松手=收招"）。
        try {
            boolean usingSword = user != null
                    && user.isUsingItem()
                    && user.getUseItem().getItem() instanceof com.terminalbane.item.BaneSwordItem;
            if (!usingSword) {
                if (!active) {
                    return;
                }
                boolean holdingSword = user != null
                        && (user.getMainHandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem
                        || user.getOffhandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem);
                long now0 = TrustedClock.monoMillis();
                if (!holdingSword) {
                    // ★切武器：宽限自己建（不靠 releaseUsing）★
                    if (softUntil <= now0) {
                        softRelease();
                        if (now0 - lastSwitchLog > 1000L) {
                            lastSwitchLog = now0;
                            GuardEvents.reportThrottled("stallSwitch:" + ownerId,
                                    "[修947 时停] 切武器⇒宽限 "
                                            + Math.max(500L, BaneConfig.swordStallAfterSwitchMs) + "ms｜冻结="
                                            + (FROZEN_SERVER.size() + FROZEN_CLIENT.size()));
                        }
                    }
                    keepAlive();
                    return;
                }
                // 宽限期残留但人已经把剑拿回来了：按"松手"处理，立即解除
                clear();
                GuardEvents.reportThrottled("stallAutoClear",
                        "时序删去：已松手 ⇒ 立即解除（手里仍是剑）");
                return;
            }
            // 仍在用剑：只延长 lastSeen，不重置 sessionStart（总时长上限照样生效）
            keepAlive();
        } catch (Throwable ignored) {
            /* 允许：判定失败按"不在用剑"处理（宁可提前解除，也不残留冻结） */
        }
    }

    /** 【修952】60 秒上限到点后的冷却：防止下一 tick 立刻重建（旧实现 = 无限续期）。 */
    private static volatile long cooldownUntil = 0L;

    /** 【修947】切武器宽限日志节流（1 秒一条）。 */
    private static volatile long lastSwitchLog = 0L;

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
