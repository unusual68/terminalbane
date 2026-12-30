package com.terminalbane.core;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.InteractionResult;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityTeleportEvent;
import net.minecraftforge.event.entity.EntityTravelToDimensionEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingHealEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.EventPriority;

import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261224】剑 · 右键蓄力事件拦截（按住右键 = used>=6 的蓄力姿态）。
 *
 * <p>用户要求：「拿我方剑按住右键拦截事件」。用途：目标已被我们的血量控制按 0 血钉住 /
 * 已抹除（ERASED）时，第三方模组常用事件通道把它“救回来”或“藏起来”：
 * <ul>
 *   <li>{@link LivingHealEvent}：回血 / 再生 / 吸血 ⇒ 在 {@code LOWEST} + {@code receiveCanceled=true} 强制取消；</li>
 *   <li>{@link LivingDeathEvent}：取消死亡 = 无限复活/免死 ⇒ 在 {@code LOWEST} + {@code receiveCanceled=true}
 *       把第三方的取消复位，让死亡链继续走完；</li>
 *   <li>{@link LivingAttackEvent} / {@link LivingHurtEvent} / {@link LivingDamageEvent}：免伤 / 无敌 /
 *       伤害归零 ⇒ 在 {@code LOWEST} + {@code receiveCanceled=true} 把第三方的取消复位，伤害继续结算；</li>
 *   <li>{@link EntityJoinLevelEvent}：复活体 / 同 UUID 重加世界 / 读盘重载 ⇒ 在 {@code HIGHEST} 取消加入；</li>
 *   <li>{@link EntityTeleportEvent} / {@link EntityTravelToDimensionEvent}：传送 / 跨维度逃逸 ⇒
 *       在 {@code LOWEST} + {@code receiveCanceled=true} 取消，按住期间把目标留在原地；</li>
 *   <li>总线级事件门：按住期间每 500ms 调 {@link BusGuard#purgeThirdPartyListeners()} 摘除第三方监听
 *       （即使全局事件闸门配置关闭也生效；日志前缀 {@code [20261224 剑蓄力·事件门]}）。</li>
 * </ul>
 *
 * <p>按住状态：由 {@code BaneSwordItem.onUseTick}（服务端）每 tick 喂养；
 * {@code releaseUsing} / {@code onStopUsing} 立即清除；有效性以「弱引用玩家仍在用剑」为准
 * （isUsingItem + 物品仍是剑），松手/切物品/弱引用失效即剔除，卡顿长 tick 不再误判过期。
 * {@link #onUseTick} 只在服务端触发总线级事件门/总线自愈/钉血兜底。
 *
 * <p>目标判据（与 Lead 约定）：{@link HealthLockTable#isZeroLockedOrUuid}（对象身份或 UUID 读锁，
 * 能认出同 UUID 的复活/重建体）或 {@link HealthTakeover#zeroPinned} 或 {@link KillStateTable#isErased}。
 * 不写死任何对手名字；我方正在按住剑的玩家（holder）自身事件一律不拦。
 *
 * <p>默认开启（没有新配置键）：只在「右键蓄力」这一动作下生效；关闭攻击总闸/观测档时
 * 右键本身不进入蓄力（BaneSwordItem 的门控在调用点之前）。
 *
 * <p>监听器由 {@code TerminalBaneMod} 手动注册（{@code GuardBus.on}），本类**不加**
 * {@code @SubscribeEvent} / {@code @EventBusSubscriber}，避免重复注册。
 */
public final class SwordEventIntercept {

    /** 蓄力起步 tick 数：与 TimeStall 一致（0.3 秒），防快速点击误触。 */
    public static final int CHARGE_TICKS = 6;
    /** 动作栏提示节流（ms），避免每次回血/死亡事件都刷屏。 */
    private static final long FEEDBACK_MS = 1200L;
    /** 总线级事件门节流（ms）：按住期间每 250ms 复核一次第三方监听（“拦截一切事件”）。 */
    private static final long BUS_PURGE_MS = 250L;
    /** 【20261224】按住期间的总线/监听自愈节流（ms）：真总线被换走/我方监听被摘时 250ms 内补回。 */
    private static final long SELF_HEAL_MS = 250L;
    /** 【20261224】事件无关兜底（钉血维护）节流（ms）：按住期间每 500ms 驱动一次既有 pinTick。 */
    private static final long FAILSAFE_MS = 500L;

    /**
     * 【20261224】按住记录：弱引用玩家 + 最近一次 onUseTick 时刻。
     * <p>为什么不再只存时间戳：实机客户端/服务端会卡顿 11~21 秒，旧实现 onUseTick/gap >1s 就判过期 ⇒
     * 玩家明明还按着右键，事件拦截和事件门却静默关掉。现在有效性以「弱引用玩家仍在用剑」为准
     * （{@link #isHolding(Player)} 同时校验 isUsingItem + 物品仍是剑）；玩家被 GC/退出即自动失效。
     */
    private static final class Hold {
        final WeakReference<Player> player;
        volatile long at;

        Hold(Player player, long at) {
            this.player = new WeakReference<Player>(player);
            this.at = at;
        }
    }

    /** 服务端按住中的玩家 UUID → 按住记录。 */
    private static final Map<UUID, Hold> HOLDERS = new ConcurrentHashMap<>();
    /** 玩家 UUID → 上次动作栏提示时刻（ms）。 */
    private static final Map<UUID, Long> FEEDBACK_AT = new ConcurrentHashMap<>();
    /** 上次总线级事件门扫描时刻（ms）；-1 = 尚未扫描。 */
    private static final AtomicLong LAST_BUS_PURGE_MS = new AtomicLong(-1L);
    /** 事件门重入闸：扫描进行中时下一次 tick 直接跳过，绝不递归。 */
    private static final AtomicBoolean BUS_PURGING = new AtomicBoolean();
    /** 【20261224】监听注册幂等闸。 */
    private static final AtomicBoolean LISTENERS_REGISTERED = new AtomicBoolean();
    /** 【20261224】最近一次总线/监听自愈时刻（ms）。 */
    private static final AtomicLong LAST_SELF_HEAL_MS = new AtomicLong(-1L);
    /** 【20261224】最近一次事件无关兜底（pinTick）时刻（ms）。 */
    private static final AtomicLong LAST_FAILSAFE_MS = new AtomicLong(-1L);
    /** 【20261224】自愈/兜底触发次数（自证）。 */
    public static final AtomicLong SELF_HEALS = new AtomicLong();
    public static final AtomicLong FAILSAFE_RUNS = new AtomicLong();

    /** 已取消的目标回血次数。 */
    public static final AtomicLong HEALS_CANCELED = new AtomicLong();
    /** 已驳回的「目标死亡被取消」次数。 */
    public static final AtomicLong DEATHS_RESTORED = new AtomicLong();
    /** 已驳回的「目标攻击被取消」次数（LivingAttackEvent）。 */
    public static final AtomicLong ATTACKS_RESTORED = new AtomicLong();
    /** 已驳回的「目标受击被取消」次数（LivingHurtEvent）。 */
    public static final AtomicLong HURTS_RESTORED = new AtomicLong();
    /** 已驳回的「目标伤害被取消」次数（LivingDamageEvent）。 */
    public static final AtomicLong DAMAGES_RESTORED = new AtomicLong();
    /** 已拦截的目标加入世界/复活次数（EntityJoinLevelEvent）。 */
    public static final AtomicLong JOINS_CANCELED = new AtomicLong();
    /** 已禁止的目标传送次数（EntityTeleportEvent）。 */
    public static final AtomicLong TELEPORTS_BLOCKED = new AtomicLong();
    /** 已禁止的目标跨维度迁移次数（EntityTravelToDimensionEvent）。 */
    public static final AtomicLong TRAVELS_BLOCKED = new AtomicLong();
    /** 已驳回的「持剑右键交互被第三方取消」次数（PlayerInteractEvent 四种）。 */
    public static final AtomicLong INTERACTS_RESTORED = new AtomicLong();
    /** 总线级事件门执行次数（含未摘到监听器的扫描）。 */
    public static final AtomicLong BUS_PURGES = new AtomicLong();
    /** 总线级事件门累计摘除的第三方监听器数量。 */
    public static final AtomicLong BUS_LISTENERS_REMOVED = new AtomicLong();
    /** 防御性捕获的处理异常次数（事件路径上绝不外抛）。 */
    public static final AtomicLong ERRORS = new AtomicLong();

    private SwordEventIntercept() {
    }

    /**
     * 由 {@code BaneSwordItem.onUseTick} 每 tick 调用（双端都会进，只认服务端）。
     *
     * @param user 持剑使用者
     * @param used 已按住 tick 数；达到 {@link #CHARGE_TICKS}（0.3 秒）才记为“按住中”
     * @return 本次是否处于“剑蓄力按住中”（客户端/未达阈值/非玩家返回 false）
     */
    public static boolean onUseTick(LivingEntity user, int used) {
        try {
            if (!(user instanceof Player player) || user.level() == null || user.level().isClientSide()) {
                return false;
            }
            if (used < CHARGE_TICKS) {
                clear(player);
                return false;
            }
            UUID id = player.getUUID();
            if (id == null) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            Hold prev = HOLDERS.get(id);
            boolean fresh = prev == null || prev.player.get() != player;
            if (fresh) {
                HOLDERS.put(id, new Hold(player, now));
            } else {
                prev.at = now;
            }
            if (fresh) {
                // 【20261225】首次按住：立刻做一次事件门（不等 250ms 节流），并提示“拦截一切事件”。
                LAST_BUS_PURGE_MS.set(-1L);
                boolean globalGate = BaneConfig.swordEventGateGlobal;
                sendFeedback(player, globalGate
                        ? "§c§l[元设定权柄] §r§f拦截一切事件 §a已开启 §7（全事件门 · 摘除第三方全部监听 · 封锁一切非我方实体事件）"
                        : "§c§l[元设定权柄] §r§f拦截一切事件 §a已开启 §7（对手范围事件门 · 仅摘已交战对手监听 · 封锁一切非我方实体事件）");
            }
            // 【20261226】防御租约：按住期间持续续期；松手/切物品/停止使用即结束（isHolding/clear 也会清）。
            DefenseLease.hold(player, "swordHold",
                    Math.max(BaneConfig.swordStallRadius, BaneConfig.swordYaHoldPurgeRadius));
            // 【20261224】按住期间自愈：真总线被换走 ⇒ 立即写回；我方监听（GuardBus 登记表，含本类
            //   SwordEventIntercept 全部 lambda）被 某内容模组 之流摘掉 ⇒ 250ms 内补回。走 onUseTick（物品使用
            //   tick 路径，不依赖事件总线），所以总线拉锯/监听被摘的窗口里也能恢复。
            selfHealThrottled();
            // 【20261224】事件无关兜底：按住期间每 500ms 驱动一次既有钉血维护（不依赖 GuardTicker 那条
            //   总线事件链）；目标被第三方用非事件手段回血/复活时，仍按既有写 0/钉死逻辑压回去。
            holdFailsafe(player);
            // 【20261224】总线级事件门：按住期间每 500ms 摘除第三方监听（即使全局事件闸门配置关闭也生效）。
            //   放在“事件拦截已开启”提示之后：首次按住时先让玩家看到功能已开，事件门动作只走日志。
            purgeThirdPartyThrottled(player);
            return true;
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.onUseTick", t);
            return false;
        }
    }

    /**
     * 该玩家当前是否正按住右键用我方剑蓄力（服务端判据）。
     *
     * <p>三道闸：① 有未过期的 onUseTick 记录；② 仍在用物品；③ 用的就是我方剑。
     * 任何一道不满足都判否，保证切物品/丢剑/死亡不会留下“空挂”的拦截权。
     */
    public static boolean isHolding(Player player) {
        try {
            if (player == null || player.level() == null || player.level().isClientSide()) {
                return false;
            }
            UUID id = player.getUUID();
            if (id == null) {
                return false;
            }
            Hold hold = HOLDERS.get(id);
            if (hold == null) {
                return false;
            }
            // 有效性以“仍是同一个玩家在用剑”为准（卡顿/长 tick 不误判松手；松手/切物品立即失效）。
            if (hold.player.get() != player) {
                HOLDERS.remove(id, hold);
                DefenseLease.end(player);
                return false;
            }
            if (!player.isUsingItem()) {
                HOLDERS.remove(id, hold);
                DefenseLease.end(player);
                return false;
            }
            ItemStack use = player.getUseItem();
            if (!isInterceptStack(use)) {
                HOLDERS.remove(id, hold);
                DefenseLease.end(player);
                return false;
            }
            hold.at = TrustedClock.monoMillis();
            if (!DefenseLease.active(player)) {
                DefenseLease.hold(player, "swordHold",
                        Math.max(BaneConfig.swordStallRadius, BaneConfig.swordYaHoldPurgeRadius));
            }
            return true;
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.isHolding", t);
            return false;
        }
    }

    /** 当前服务端按住中的玩家数（顺带清掉过期项，供自证行/诊断用）。 */
    public static int holdingCount() {
        try {
            prune(TrustedClock.monoMillis());
            return HOLDERS.size();
        } catch (Throwable t) {
            SilentWatch.note("SwordEventIntercept.holdingCount", t);
            return 0;
        }
    }

    /** 松开右键 / 切走物品 / 停止使用：立刻撤销该玩家的按住状态。 */
    public static void clear(Player player) {
        try {
            if (player == null || player.getUUID() == null) {
                return;
            }
            HOLDERS.remove(player.getUUID());
            DefenseLease.end(player);
        } catch (Throwable ignored) {
            /* 允许：清理失败由超时兜底 */
        }
    }

    /** 便利重载：给 {@code LivingEntity} 形态的钩子（releaseUsing/onStopUsing）直接调用。 */
    public static void clear(LivingEntity entity) {
        if (entity instanceof Player player) {
            clear(player);
        }
    }

    /** 全清（停止托管/测试隔离用）。 */
    public static void clearAll() {
        try {
            HOLDERS.clear();
            FEEDBACK_AT.clear();
            DefenseLease.clearAll();
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /**
     * 【20261224】手动注册全部事件拦截监听（幂等；由 TerminalBaneMod 在启动时调一次）。
     * <p>全部经 {@link GuardBus} 登记：类/实例/lambda 被第三方从真总线摘掉后，
     * {@link GuardBus#ensureAllRegistered()} 会按原事件类/优先级/receiveCanceled 补回。
     * 传入显式事件类，重挂不依赖泛型反推。
     */
    public static void registerAll() {
        if (!LISTENERS_REGISTERED.compareAndSet(false, true)) {
            return;
        }
        try {
            GuardBus.on(EventPriority.LOWEST, true, LivingHealEvent.class,
                    SwordEventIntercept::onLivingHeal);
            GuardBus.on(EventPriority.LOWEST, true, LivingDeathEvent.class,
                    SwordEventIntercept::onLivingDeath);
            GuardBus.on(EventPriority.LOWEST, true, LivingAttackEvent.class,
                    SwordEventIntercept::onLivingAttack);
            GuardBus.on(EventPriority.LOWEST, true, LivingHurtEvent.class,
                    SwordEventIntercept::onLivingHurt);
            GuardBus.on(EventPriority.LOWEST, true, LivingDamageEvent.class,
                    SwordEventIntercept::onLivingDamage);
            GuardBus.on(EventPriority.HIGHEST, false, EntityJoinLevelEvent.class,
                    SwordEventIntercept::onEntityJoinLevel);
            GuardBus.on(EventPriority.LOWEST, true, EntityTeleportEvent.class,
                    SwordEventIntercept::onEntityTeleport);
            GuardBus.on(EventPriority.LOWEST, true, EntityTravelToDimensionEvent.class,
                    SwordEventIntercept::onEntityTravelDimension);
            // 持剑右键交互：四个子类分别注册（与原实现同覆盖；第三方取消/拒绝在末位复位）。
            GuardBus.on(EventPriority.LOWEST, true, PlayerInteractEvent.RightClickItem.class,
                    e -> onPlayerInteract(e));
            GuardBus.on(EventPriority.LOWEST, true, PlayerInteractEvent.RightClickBlock.class,
                    e -> onPlayerInteract(e));
            GuardBus.on(EventPriority.LOWEST, true, PlayerInteractEvent.RightClickEmpty.class,
                    e -> onPlayerInteract(e));
            GuardBus.on(EventPriority.LOWEST, true, PlayerInteractEvent.EntityInteract.class,
                    e -> onPlayerInteract(e));
            GuardEvents.reportThrottled("swordInterceptReg",
                    "[20261224 剑蓄力·事件拦截] 12 个事件监听已登记（GuardBus 保活表）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.registerAll", t);
        }
    }

    /**
     * 【20261224】确保总线是我方真总线、且 GuardBus 登记的我方监听全部在册；调用方可高频调用（内部有节流入口）。
     *
     * @return true = 本次确实做了总线写回或补挂了监听
     */
    public static boolean ensureRegistered() {
        boolean acted = false;
        try {
            if (!LISTENERS_REGISTERED.get()) {
                registerAll();
                acted = true;
            }
            if (BusGuard.restoreBusNow()) {
                acted = true;
            }
            if (GuardBus.ensureAllRegistered() > 0) {
                acted = true;
            }
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.ensureRegistered", t);
        }
        if (acted) {
            SELF_HEALS.incrementAndGet();
        }
        return acted;
    }

    /** 按住路径的节流自愈：总线被换/监听被摘时最多 250ms 内动作一次。 */
    private static void selfHealThrottled() {
        try {
            long now = TrustedClock.monoMillis();
            boolean swapped = BusGuard.isBusSwapped();
            long last = LAST_SELF_HEAL_MS.get();
            if (!swapped && last >= 0L && now - last < SELF_HEAL_MS) {
                return;
            }
            LAST_SELF_HEAL_MS.set(now);
            ensureRegistered();
        } catch (Throwable t) {
            SilentWatch.note("SwordEventIntercept.selfHeal", t);
        }
    }

    /**
     * 【20261224】事件无关兜底：按住剑蓄力期间每 {@link #FAILSAFE_MS} 驱动一次既有钉血维护
     * （{@code HealthOnlyAttack.pinTick} 是包内静态方法，由 GuardTicker 每 tick 调；这里只是在
     * 总线事件链可能停摆的窗口里多驱动一次，不新增/不修改任何处决逻辑）。
     * <p>只有确实存在钉血目标（{@code HealthOnlyAttack.armed()}）才跑，避免空转。
     * 走 onUseTick（物品使用 tick），不依赖事件总线；被回血/复活的已钉目标由既有写 0/强制收尾压回。
     */
    private static void holdFailsafe(Player player) {
        try {
            if (player == null || player.level() == null || player.level().isClientSide()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            long last = LAST_FAILSAFE_MS.get();
            if (last >= 0L && now - last < FAILSAFE_MS) {
                return;
            }
            if (!HealthOnlyAttack.armed()) {
                return;
            }
            MinecraftServer server = player.level().getServer();
            if (server == null || !server.isSameThread()) {
                return;
            }
            LAST_FAILSAFE_MS.set(now);
            HealthOnlyAttack.pinTick(server);
            FAILSAFE_RUNS.incrementAndGet();
            // 顺带把 2 tick 后的复核队列驱动一下（诊断/复核不依赖事件链）
            try {
                HealthOnlyAttack.afterTick(server);
            } catch (Throwable ignored) {
                /* 允许：诊断失败不影响兜底 */
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordEventIntercept.holdFailsafe", t);
        }
    }

    /**
     * 目标判据（与 Lead 约定）：零血读锁（对象身份或 UUID，能认出同 UUID 的复活/重建体）/ 0 血钉住 /
     * 状态表已抹除，任一命中即“该被拦住回血、免死、免伤、复活加入与迁移”。
     * 只看登记表，不读血量、不写字段、不抛异常；我方正在按住剑的玩家（holder）一律不算目标。
     */
    public static boolean isLockedTarget(Entity target) {
        return isLockedTarget(target, null);
    }

    /** 同上；给了 fallbackLevel（EntityJoinLevelEvent 的事件 level）就以它判服务端/客户端，否则用 target.level()。 */
    /** 右键“拦截一切事件”的合法道具：我方剑 + 事件拦截器物品。 */
    private static boolean isInterceptStack(ItemStack s) {
        try {
            return s != null && !s.isEmpty()
                    && (s.getItem() instanceof com.terminalbane.item.BaneSwordItem
                    || s.getItem() instanceof com.terminalbane.item.EventInterceptorItem);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isLockedTarget(Entity target, Level fallbackLevel) {
        if (target == null) {
            return false;
        }
        try {
            Level level = fallbackLevel != null ? fallbackLevel : target.level();
            if (level == null || level.isClientSide()) {
                return false;
            }
            // 【20261225】从“只拦被钉住/抹除的目标”升级为**拦截一切事件**：
            //   按住右键（剑或事件拦截器）期间，对一切非玩家、非我方实体生效（回血/免死/免伤/加入/传送/迁移）。
            //   玩家（含 holder 与其它玩家）永不拦；我方实体（terminalbane 命名空间 / 自类）不拦，
            //   否则会把剑自己的召唤物/护体实体也拦掉。
            if (target instanceof Player || isHolderTarget(target)) {
                return false;
            }
            try {
                if (BaneCore.isRealPlayer(target) || ClassOrigin.isSelfClass(target.getClass())) {
                    return false;
                }
                net.minecraft.resources.ResourceLocation id =
                        net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(target.getType());
                if (id != null && "terminalbane".equals(id.getNamespace())) {
                    return false;
                }
            } catch (Throwable ignored) {
                /* 允许：身份/注册名读不到时仍按可拦截处理（宁可拦，不误放对手） */
            }
            return true;
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.isLockedTarget", t);
            return false;
        }
    }

    /** 是否为我方正在按住剑蓄力的玩家（holder 自身事件一律不拦）。 */
    private static boolean isHolderTarget(Entity target) {
        try {
            return target instanceof Player player && isHolding(player);
        } catch (Throwable t) {
            SilentWatch.note("SwordEventIntercept.isHolderTarget", t);
            return false;
        }
    }

    /**
     * 回血拦截（由 TerminalBaneMod 在 {@code EVENT_BUS} 手动注册：LOWEST，receiveCanceled=true）。
     * 末位强制置取消；已有取消标记时不再重复记数/提示；只在目标命中判据且有玩家按住剑时动作。
     */
    public static void onLivingHeal(LivingHealEvent event) {
        try {
            if (event == null) {
                return;
            }
            float amount = event.getAmount();
            if (!(amount > 0.0F)) {
                return;
            }
            LivingEntity target = event.getEntity();
            boolean charged = anyCharging();
            // 【20261225】改血/死亡态目标：不要求右键蓄力，只要读锁/钉血在册就压住回血，
            //   防止目标自己或第三方在“血=0+已进死亡态”之后把它拉回活体。
            boolean lockedByUs = false;
            try {
                lockedByUs = com.terminalbane.core.HealthLockTable.isZeroLockedOrUuid(target)
                        || com.terminalbane.core.HealthTakeover.zeroPinned(target);
            } catch (Throwable ignored) {
                /* 允许：锁表异常按未锁定处理 */
            }
            if (!charged && !lockedByUs) {
                return;
            }
            if (lockedByUs && (target instanceof Player || BaneCore.isRealPlayer(target))) {
                return;
            }
            if (charged && !isLockedTarget(target) && !lockedByUs) {
                return;
            }
            // 【20261224】LOWEST 末位再置取消：即使别的监听器先取消后又复位，也按最终口径压住。
            boolean wasCanceled = event.isCanceled();
            event.setCanceled(true);
            if (wasCanceled) {
                return;
            }
            long n = HEALS_CANCELED.incrementAndGet();
            notifyHolders(target, "§c§l[元设定权柄] §r§f拦截一切事件：§e已封目标回血 §7(" + fmt(amount) + ")");
            GuardEvents.reportThrottled("swordInterceptHeal:" + target.getUUID(),
                    "[20261224 剑蓄力·事件拦截] 已取消 " + target.getClass().getSimpleName()
                            + " 的回血 " + fmt(amount) + "（累计 " + n + " 次）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.heal", t);
        }
    }

    /**
     * 死亡取消驳回（由 TerminalBaneMod 在 {@code EVENT_BUS} 手动注册：LOWEST，receiveCanceled=true）。
     * 只在「目标命中判据 + 事件已被第三方取消 + 有玩家按住剑」时复位取消，让死亡链走完。
     */
    public static void onLivingDeath(LivingDeathEvent event) {
        try {
            if (event == null || !event.isCanceled()) {
                return;
            }
            LivingEntity target = event.getEntity();
            boolean charged = anyCharging();
            // 【20261225】改血死亡态：读锁/钉血在册的目标不再要求“按住右键蓄力”，
            //   任何第三方取消其 LivingDeathEvent 都在 LOWEST 处复位，让死亡链走完。
            boolean lockedByUs = false;
            try {
                lockedByUs = com.terminalbane.core.HealthLockTable.isZeroLockedOrUuid(target)
                        || com.terminalbane.core.HealthTakeover.zeroPinned(target);
            } catch (Throwable ignored) {
                /* 允许：锁表异常按未锁定处理 */
            }
            if (!charged && !lockedByUs) {
                return;
            }
            if (lockedByUs && (target instanceof Player || BaneCore.isRealPlayer(target))) {
                return;
            }
            if (charged && !isLockedTarget(target) && !lockedByUs) {
                return;
            }
            event.setCanceled(false);
            long n = DEATHS_RESTORED.incrementAndGet();
            if (charged) {
                notifyHolders(target, "§c§l[元设定权柄] §r§f拦截一切事件：§e已驳回免死 §7（目标死亡放行）");
            }
            GuardEvents.reportThrottled("swordInterceptDeath:" + target.getUUID(),
                    "[20261225 死亡态·反免死] " + target.getClass().getSimpleName()
                            + " 的死亡被第三方取消 ⇒ 已驳回（蓄力=" + charged + "｜改血锁=" + lockedByUs
                            + "｜累计 " + n + " 次）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.death", t);
        }
    }

    /**
     * 攻击取消驳回（由 TerminalBaneMod 在 {@code EVENT_BUS} 手动注册：LOWEST，receiveCanceled=true）。
     * 目标被第三方以「攻击无效/无敌」取消时复位，让伤害链继续结算；只在事件确已被取消、
     * 目标命中判据且有人按住剑时动作一次。
     */
    public static void onLivingAttack(LivingAttackEvent event) {
        try {
            if (event == null || !anyCharging() || !event.isCanceled()) {
                return;
            }
            LivingEntity target = event.getEntity();
            if (!isLockedTarget(target)) {
                return;
            }
            event.setCanceled(false);
            long n = ATTACKS_RESTORED.incrementAndGet();
            notifyHolders(target, "§c§l[元设定权柄] §r§f拦截一切事件：§e已驳回免伤 §7(攻击 " + fmt(event.getAmount()) + ")");
            GuardEvents.reportThrottled("swordInterceptAttack:" + target.getUUID(),
                    "[20261224 剑蓄力·事件拦截] 已驳回 " + target.getClass().getSimpleName()
                            + " 被取消的攻击（" + fmt(event.getAmount()) + "，累计 " + n + " 次）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.attack", t);
        }
    }

    /** 受击取消驳回（由 TerminalBaneMod 手动注册：LOWEST，receiveCanceled=true）：同 {@link #onLivingAttack}。 */
    public static void onLivingHurt(LivingHurtEvent event) {
        try {
            if (event == null || !anyCharging() || !event.isCanceled()) {
                return;
            }
            LivingEntity target = event.getEntity();
            if (!isLockedTarget(target)) {
                return;
            }
            event.setCanceled(false);
            long n = HURTS_RESTORED.incrementAndGet();
            notifyHolders(target, "§c§l[元设定权柄] §r§f拦截一切事件：§e已驳回免伤 §7(受击 " + fmt(event.getAmount()) + ")");
            GuardEvents.reportThrottled("swordInterceptHurt:" + target.getUUID(),
                    "[20261224 剑蓄力·事件拦截] 已驳回 " + target.getClass().getSimpleName()
                            + " 被取消的受击（" + fmt(event.getAmount()) + "，累计 " + n + " 次）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.hurt", t);
        }
    }

    /** 伤害取消驳回（由 TerminalBaneMod 手动注册：LOWEST，receiveCanceled=true）：同 {@link #onLivingAttack}。 */
    public static void onLivingDamage(LivingDamageEvent event) {
        try {
            if (event == null || !anyCharging() || !event.isCanceled()) {
                return;
            }
            LivingEntity target = event.getEntity();
            if (!isLockedTarget(target)) {
                return;
            }
            event.setCanceled(false);
            long n = DAMAGES_RESTORED.incrementAndGet();
            notifyHolders(target, "§c§l[元设定权柄] §r§f拦截一切事件：§e已驳回免伤 §7(伤害 " + fmt(event.getAmount()) + ")");
            GuardEvents.reportThrottled("swordInterceptDamage:" + target.getUUID(),
                    "[20261224 剑蓄力·事件拦截] 已驳回 " + target.getClass().getSimpleName()
                            + " 被取消的伤害（" + fmt(event.getAmount()) + "，累计 " + n + " 次）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.damage", t);
        }
    }

    /**
     * 复活/重加拦回（由 TerminalBaneMod 手动注册：HIGHEST，receiveCanceled=false，先于其它监听器看到全部加入事件）。
     * 目标已被钉死/抹除且有人按住剑时，阻止它重新加入世界（复活体、同 UUID 重加、读盘重载）。
     * 非目标、我方 holder 玩家与客户端事件一律放行。
     */
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        try {
            if (event == null || !anyCharging()) {
                return;
            }
            Level level = event.getLevel();
            if (level == null || level.isClientSide()) {
                return;
            }
            Entity target = event.getEntity();
            if (!isLockedTarget(target, level)) {
                return;
            }
            if (event.isCanceled()) {
                return;
            }
            event.setCanceled(true);
            long n = JOINS_CANCELED.incrementAndGet();
            notifyHolders(level, "§c§l[元设定权柄] §r§f拦截一切事件：§e已拦截目标加入/复活");
            GuardEvents.reportThrottled("swordInterceptJoin:" + target.getUUID(),
                    "[20261224 剑蓄力·事件拦截] 已拦截 " + target.getClass().getSimpleName()
                            + " 加入世界（复活/重加，累计 " + n + " 次）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.join", t);
        }
    }

    /**
     * 传送禁令（由 TerminalBaneMod 手动注册：LOWEST，receiveCanceled=true）。
     * 目标被钉住/抹除且有人按住剑时取消传送，避免第三方借传送把它带离现场；
     * 事件已被取消时不重复记数/提示，但仍在末位压住取消态。
     */
    public static void onEntityTeleport(EntityTeleportEvent event) {
        try {
            if (event == null || !anyCharging()) {
                return;
            }
            Entity target = event.getEntity();
            if (!isLockedTarget(target)) {
                return;
            }
            boolean wasCanceled = event.isCanceled();
            event.setCanceled(true);
            if (wasCanceled) {
                return;
            }
            long n = TELEPORTS_BLOCKED.incrementAndGet();
            notifyHolders(target, "§c§l[元设定权柄] §r§f拦截一切事件：§e已禁止目标传送");
            GuardEvents.reportThrottled("swordInterceptTeleport:" + target.getUUID(),
                    "[20261224 剑蓄力·事件拦截] 已禁止 " + target.getClass().getSimpleName()
                            + " 传送（累计 " + n + " 次）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.teleport", t);
        }
    }

    /**
     * 跨维度迁移禁令（由 TerminalBaneMod 手动注册：LOWEST，receiveCanceled=true）。
     * 同 {@link #onEntityTeleport}：目标被钉住/抹除且有人按住剑时取消维度迁移。
     */
    public static void onEntityTravelDimension(EntityTravelToDimensionEvent event) {
        try {
            if (event == null || !anyCharging()) {
                return;
            }
            Entity target = event.getEntity();
            if (!isLockedTarget(target)) {
                return;
            }
            boolean wasCanceled = event.isCanceled();
            event.setCanceled(true);
            if (wasCanceled) {
                return;
            }
            long n = TRAVELS_BLOCKED.incrementAndGet();
            notifyHolders(target, "§c§l[元设定权柄] §r§f拦截一切事件：§e已禁止目标跨维度迁移");
            GuardEvents.reportThrottled("swordInterceptTravel:" + target.getUUID(),
                    "[20261224 剑蓄力·事件拦截] 已禁止 " + target.getClass().getSimpleName()
                            + " 跨维度迁移（累计 " + n + " 次）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.travel", t);
        }
    }

    /**
     * 持剑右键交互取消驳回（由 TerminalBaneMod 手动注册在四个 PlayerInteractEvent 子类，LOWEST，
     * receiveCanceled=true）。第三方把持剑右键取消 ⇒ 在末位复位，让蓄力/使用能正常起步；
     * 只针对“该手拿的正是我方剑”的取消事件，未取消事件与空手/其它物品一律不碰。
     */
    public static void onPlayerInteract(PlayerInteractEvent event) {
        try {
            if (event == null) {
                return;
            }
            Player player = event.getEntity();
            if (player == null || player.level() == null || player.level().isClientSide()) {
                return;
            }
            ItemStack use = event.getItemStack();
            if (!isInterceptStack(use)) {
                return;
            }
            boolean acted = false;
            // RightClickBlock：第三方把 useItem 判成 DENY 时，持剑右键改回 ALLOW（否则蓄力/使用被跳过）。
            if (event instanceof PlayerInteractEvent.RightClickBlock rcb) {
                try {
                    if (rcb.getUseItem() == net.minecraftforge.eventbus.api.Event.Result.DENY) {
                        rcb.setUseItem(net.minecraftforge.eventbus.api.Event.Result.ALLOW);
                        acted = true;
                    }
                } catch (Throwable ignored) {
                    /* 允许：结果态读不到就只处理取消态 */
                }
            }
            if (event.isCanceled()) {
                event.setCanceled(false);
                try {
                    event.setCancellationResult(InteractionResult.PASS);
                } catch (Throwable ignored) {
                    /* 允许：某些事件子类/results 不适用，复位取消态已足够 */
                }
                acted = true;
            }
            if (!acted) {
                return;
            }
            long n = INTERACTS_RESTORED.incrementAndGet();
            GuardEvents.reportThrottled("swordInterceptInteract:" + player.getUUID(),
                    "[20261224 剑蓄力·事件拦截] 已驳回持剑右键被取消（" + event.getClass().getSimpleName()
                            + "，累计 " + n + " 次）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.interact", t);
        }
    }

    /** 自证行：供控制台/自检读取。 */
    public static String line() {
        return "剑蓄力事件拦截=封回血" + HEALS_CANCELED.get()
                + "/放死亡" + DEATHS_RESTORED.get()
                + "/驳攻击" + ATTACKS_RESTORED.get()
                + "/驳受击" + HURTS_RESTORED.get()
                + "/驳伤害" + DAMAGES_RESTORED.get()
                + "/拦加入" + JOINS_CANCELED.get()
                + "/禁传送" + TELEPORTS_BLOCKED.get()
                + "/禁迁移" + TRAVELS_BLOCKED.get()
                + "/放右键" + INTERACTS_RESTORED.get()
                + "/事件门" + BUS_PURGES.get() + "回摘" + BUS_LISTENERS_REMOVED.get()
                + "/自愈" + SELF_HEALS.get() + "/兜底" + FAILSAFE_RUNS.get()
                + "/按住" + holdingCount()
                + "/" + DefenseLease.line()
                + "/错" + ERRORS.get();
    }

    /** 测试隔离用：清空按住表、提示节流、事件门节流与计数。 */
    public static void reset() {
        clearAll();
        HEALS_CANCELED.set(0L);
        DEATHS_RESTORED.set(0L);
        ATTACKS_RESTORED.set(0L);
        HURTS_RESTORED.set(0L);
        DAMAGES_RESTORED.set(0L);
        JOINS_CANCELED.set(0L);
        TELEPORTS_BLOCKED.set(0L);
        TRAVELS_BLOCKED.set(0L);
        INTERACTS_RESTORED.set(0L);
        BUS_PURGES.set(0L);
        BUS_LISTENERS_REMOVED.set(0L);
        LAST_BUS_PURGE_MS.set(-1L);
        SELF_HEALS.set(0L);
        FAILSAFE_RUNS.set(0L);
        LAST_SELF_HEAL_MS.set(-1L);
        LAST_FAILSAFE_MS.set(-1L);
        ERRORS.set(0L);
    }

    // ---------------------------------------------------------------- 内部

    /**
     * 【20261224】是否有任一玩家处于“剑蓄力按住中”。
     * <p>以 {@link #isHolding(Player)} 为准（仍在用剑），不再单看 onUseTick 时间戳：服务端卡顿/冻结
     * 超过 1 秒时旧实现会误判松手，导致事件拦截在长 tick 窗口里静默失效。玩家弱引用已失效/松手/
     * 切物品的项当场剔除。
     */
    private static boolean anyCharging() {
        if (HOLDERS.isEmpty()) {
            return false;
        }
        boolean any = false;
        try {
            for (Map.Entry<UUID, Hold> en : HOLDERS.entrySet()) {
                Hold hold = en.getValue();
                Player p = hold == null ? null : hold.player.get();
                if (p == null) {
                    HOLDERS.remove(en.getKey(), hold);
                    continue;
                }
                if (isHolding(p)) {
                    any = true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordEventIntercept.anyCharging", t);
            return false; // 判不清就不动事件，宁可少拦不误伤
        }
        return any;
    }

    /** 清掉已松手/弱引用失效的按住记录。 */
    private static void prune(long now) {
        try {
            for (Map.Entry<UUID, Hold> en : HOLDERS.entrySet()) {
                Hold hold = en.getValue();
                Player p = hold == null ? null : hold.player.get();
                if (p == null || !isHolding(p)) {
                    HOLDERS.remove(en.getKey(), hold);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordEventIntercept.prune", t);
        }
    }

    /**
     * 总线级事件门：按住剑蓄力期间每 {@link #BUS_PURGE_MS} 摘一次第三方事件监听（仅服务端）。
     * <ul>
     *   <li>客户端一律不调用（trigger.level().isClientSide() 再兜一道）；</li>
     *   <li>{@link #BUS_PURGING} 重入闸保证扫描期间绝不递归；</li>
     *   <li>节流用 CAS 抢占，异常只记 {@link #ERRORS}/SilentWatch，绝不影响事件链与按住状态；</li>
     *   <li>只在确实摘到监听器时记 GuardEvents + 动作栏；未摘到只累计 {@link #BUS_PURGES}。</li>
     * </ul>
     */
    private static void purgeThirdPartyThrottled(Player trigger) {
        try {
            if (trigger == null || trigger.level() == null || trigger.level().isClientSide()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            long last = LAST_BUS_PURGE_MS.get();
            if (last >= 0L && now - last < BUS_PURGE_MS) {
                return;
            }
            if (!BUS_PURGING.compareAndSet(false, true)) {
                return; // 上一轮扫描尚未结束：跳过，绝不递归
            }
            int removed;
            boolean globalGate = BaneConfig.swordEventGateGlobal;
            try {
                last = LAST_BUS_PURGE_MS.get();
                if (last >= 0L && now - last < BUS_PURGE_MS) {
                    return;
                }
                LAST_BUS_PURGE_MS.set(now);
                // 【20261226】默认只摘已交战对手根包的监听；旧“摘全部第三方”由 swordEventGateGlobal=true 显式启用。
                removed = globalGate ? BusGuard.purgeThirdPartyListeners() : BusGuard.purgeOpponentListeners();
            } finally {
                BUS_PURGING.set(false);
            }
            BUS_PURGES.incrementAndGet();
            if (removed <= 0) {
                return;
            }
            long total = BUS_LISTENERS_REMOVED.addAndGet(removed);
            String scopeText = globalGate ? "第三方全部" : "对手范围";
            notifyHolders(trigger.level(),
                    "§c§l[元设定权柄] §r§f拦截一切事件：§e" + scopeText + "监听表减少 " + removed + " 条");
            GuardEvents.reportThrottled("swordInterceptEventGate",
                    "[20261226 拦截一切事件·事件门] " + scopeText + "监听表减少 " + removed + " 条（累计 " + total
                            + " 条次，非去重；按住期间每 250ms 复核，松手即停；范围="
                            + (globalGate ? "全局旧档" : "已交战对手根包") + "）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SwordEventIntercept.purgeBus", t);
        }
    }

    /** 向所有正在按住剑的玩家发动作栏反馈（事件实际拦截时才调用，频率低）。 */
    private static void notifyHolders(Entity target, String text) {
        notifyHolders(target == null ? null : target.level(), text);
    }

    /** 同上，直接给 level（EntityJoinLevelEvent / 事件门这类没有 target.level() 的场景）。 */
    private static void notifyHolders(Level level, String text) {
        try {
            MinecraftServer server = level == null ? null : level.getServer();
            if (server == null || text == null) {
                return;
            }
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                if (sp != null && isHolding(sp)) {
                    sendFeedback(sp, text);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordEventIntercept.notify", t);
        }
    }

    /** 动作栏提示（节流）；任何失败都吞掉，绝不能影响事件链。 */
    private static void sendFeedback(Player player, String text) {
        try {
            if (player == null || text == null || player.getUUID() == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            Long last = FEEDBACK_AT.get(player.getUUID());
            if (last != null && now - last.longValue() < FEEDBACK_MS) {
                return;
            }
            FEEDBACK_AT.put(player.getUUID(), Long.valueOf(now));
            player.displayClientMessage(Component.literal(text), true);
        } catch (Throwable ignored) {
            /* 允许：提示失败不影响拦截 */
        }
    }

    private static String fmt(float v) {
        try {
            if (!Float.isFinite(v)) {
                return String.valueOf(v);
            }
            return String.format(Locale.ROOT, "%.1f", Float.valueOf(v));
        } catch (Throwable ignored) {
            return String.valueOf(v);
        }
    }
}
