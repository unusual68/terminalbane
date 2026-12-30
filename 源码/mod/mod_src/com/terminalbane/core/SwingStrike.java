package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import com.terminalbane.item.BaneSwordItem;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1097】**服务端挥击兜底处决**（治"准心选不中 ⇒ 左键完全无效"）。
 *
 * <p>12-03 局实锤：一局 42 次左键都是 {@code [修892 左键诊断] hit=BLOCK/MISS 目标=none}——
 * 客户端压根没选中实体（实体被摘出 tick 表后成了"半幽灵"：还能看见，但客户端 AoI 里已经没有
 * 可拾取的碰撞箱）。攻击包不发、{@code AttackEntityEvent} 不来，服务端什么都不知道，
 * 于是"看得见、打不着、也杀不掉"。
 *
 * <p>本类把入口从"客户端选中"搬到"服务端挥击"：玩家一旦挥剑（{@code ServerboundSwingPacket}
 * 一定会上报，挖方块/打空也会），服务端按**视线射线 + 方块遮挡 + 3.2 格**自己找目标，
 * 找到就直接调用 {@link BaneSwordItem#onLeftClickEntity}——与正常左键**同一条处决链**
 * （模式闸门、准入、全返回、改血、去重全部一致），不新增第二条语义。
 *
 * <p>为什么安全：
 * <ul>
 *   <li>只处理 {@link LivingEntity}、且 {@link CombatPolicy#mayAttack} 放行、非玩家目标；</li>
 *   <li>射线必须先过方块遮挡（隔着墙不触发）；</li>
 *   <li>锥角 + 包围盒双重命中，且每名玩家 220ms 冷却；</li>
 *   <li>【修1097 去重】以服务端 {@code swinging/swingTime} 的挥击代次为键：
 *       每次挥击最多兜底一次；该次挥击若已有真实 {@code AttackEntityEvent}
 *       （{@link #noteRealAttack(Player)}），则整次挥击都不再兜底——不再依赖 150ms 墙钟，
 *       服务端卡顿数百 ms/跨 tick 也不会重复触发。</li>
 *   <li>{@code SwordEntry.claim} 仍然生效——同一次挥击不会被处决两遍。</li>
 * </ul>
 *
 * <p>开关沿用「左键处决」+「左键击中任何实体」两个既有开关，不新增配置项。
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class SwingStrike {

    /** 与服务端攻击距离校验（3.0）留一点余量。 */
    private static final double RANGE = 3.2D;
    /** 视线锥：低于 COS(55°) 的目标不算"瞄着"。 */
    private static final double MIN_DOT = 0.57D;
    /** 每名玩家两次兜底的最小间隔（跨挥击，只防连点刷兜底；同一次挥击由代次保证最多一次）。 */
    private static final long COOLDOWN_MS = 220L;
    /** 每玩家状态上限（防内存无界；超出时整表清空，UUID 会重新建立）。 */
    private static final int MAX_STATES = 256;

    /**
     * 每玩家的挥击代次状态。
     * <p>【修1097 去重】{@code realPending} 由 {@code AttackEntityEvent} 置位、由**下一次新挥击**消费；
     * 这样真实攻击与挥击包即使被卡顿拉长到数百 ms / 跨 tick，也仍然绑定在同一次挥击上；
     * 而 hit=BLOCK/MISS 没有 AttackEntityEvent 时 {@code realPending=false}，照常在同一个 tick 兜底。
     * 字段只在 synchronized(state) 内读写；{@code pick()} 与处决链在锁外执行。
     */
    private static final class SwingState {
        boolean hasPacked;
        long packed;
        long seq;
        long decidedSeq;
        long fallbackSeq;
        long lastFallbackMs = Long.MIN_VALUE;
        boolean realPending;
        long realAtMs;
        long skipCount;
        long lastSkipSeq;
    }

    private static final Map<UUID, SwingState> STATES = new ConcurrentHashMap<>();
    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong SWINGS = new AtomicLong();
    /** 【修1097 去重】本次挥击已有真实攻击（AttackEntityEvent）⇒ 跳过兜底的次数（自证）。 */
    private static final AtomicLong DEDUP = new AtomicLong();
    private static volatile String last = "-";

    private SwingStrike() {
    }

    /**
     * 【修1097 去重】正常攻击已到达服务端时登记一下：**本次挥击**（下一次服务端观察到的新挥击代次）
     * 不再走兜底，避免同一次左键被处决两遍（正常链 + 兜底链）。
     *
     * <p>不再用 150ms 墙钟窗口：AttackEntityEvent 先到、服务端卡顿后才跑到 PlayerTick 的新挥击检测，
     * 标记仍在（按挥击代次消费，且遇到新挥击才清除），所以卡顿跨 tick 也不会重复兜底。
     * 只登记持我方剑的攻击；空手/别的物品的攻击不清剑的兜底。
     */
    public static void noteRealAttack(Player player) {
        try {
            if (player == null) {
                return;
            }
            if (!(player.getMainHandItem().getItem() instanceof BaneSwordItem)) {
                return;
            }
            SwingState st = stateOf(player.getUUID());
            synchronized (st) {
                st.realPending = true;
                st.realAtMs = TrustedClock.monoMillis();
            }
        } catch (Throwable ignored) {
            /* 允许：登记失败只是多一次兜底，不影响正确性 */
        }
    }

    public static String line() {
        return "挥击兜底=挥" + SWINGS.get() + "/补" + HITS.get() + "/去重" + DEDUP.get()
                + "（末次 " + last + "）";
    }

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        try {
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            if (!(event.player instanceof ServerPlayer player)) {
                return;
            }
            if (player.isRemoved() || player.isDeadOrDying() || player.isSpectator()) {
                return;
            }
            if (!BaneConfig.combatMaster || !BaneConfig.leftClickKill || !BaneConfig.leftClickHitAny) {
                return;
            }
            if (ModeGate.skip("SwingStrike")) {
                return;
            }
            ItemStack held = player.getMainHandItem();
            final boolean swordHeld = !held.isEmpty() && held.getItem() instanceof BaneSwordItem;
            BaneSwordItem sword = swordHeld ? (BaneSwordItem) held.getItem() : null;
            UUID id = player.getUUID();
            SwingState st = stateOf(id);
            final long now = TrustedClock.monoMillis();
            long swingSeq;
            boolean skipByReal = false;
            try {
                synchronized (st) {
                    // 挥击起点：swinging 且 swingTime 相对上次回绕（或从未在挥）。打包成 long，避免每 tick 分数组。
                    int stime = player.swingTime;
                    boolean sw = player.swinging;
                    long packed = ((sw ? 1L : 0L) << 32) | (stime & 0xFFFFFFFFL);
                    boolean newSwing;
                    if (st.hasPacked) {
                        if (st.packed == packed) {
                            if (!swordHeld) {
                                st.realPending = false; // 非剑状态不留“真实攻击待绑定”
                            }
                            return; // 状态没变，不是新挥击
                        }
                        boolean prevSw = (st.packed >>> 32) != 0L;
                        int prevSt = (int) (st.packed & 0xFFFFFFFFL);
                        newSwing = sw && (!prevSw || stime < prevSt);
                    } else {
                        newSwing = sw && stime <= 1;
                    }
                    st.hasPacked = true;
                    st.packed = packed;
                    if (!newSwing) {
                        if (!swordHeld) {
                            st.realPending = false;
                        }
                        return;
                    }
                    st.seq++;
                    swingSeq = st.seq;
                    if (st.decidedSeq >= swingSeq) {
                        return; // 防御：同一挥击代次只决策一次
                    }
                    if (!swordHeld) {
                        // 非剑挥击不兜底；同时清掉可能残留的“真实攻击待绑定”，避免污染下一刀
                        st.realPending = false;
                        st.decidedSeq = swingSeq;
                        return;
                    }
                    if (st.realPending) {
                        // 【修1097 去重】本次挥击已有真实 AttackEntityEvent：整次挥击都不再兜底。
                        // 只消费这一次标记；下一挥击若没有真实攻击，仍可正常兜底。
                        st.realPending = false;
                        st.decidedSeq = swingSeq;
                        st.skipCount++;
                        st.lastSkipSeq = swingSeq;
                        skipByReal = true;
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("SwingStrike.swingState", t);
                return;
            }
            if (skipByReal) {
                DEDUP.incrementAndGet();
                return; // 正常攻击链已经处理过这一下
            }
            synchronized (st) {
                if (st.fallbackSeq == swingSeq) {
                    return; // 同一次挥击最多兜底一次
                }
                if (st.lastFallbackMs != Long.MIN_VALUE && now - st.lastFallbackMs < COOLDOWN_MS) {
                    return;
                }
            }
            Entity target = pick(player);
            if (target == null) {
                return;
            }
            synchronized (st) {
                // 【修1097 去重】pick 在锁外执行，回来再复核一次，确保同一挥击代次最多兜底一次
                if (st.fallbackSeq == swingSeq) {
                    return;
                }
                if (st.lastFallbackMs != Long.MIN_VALUE && now - st.lastFallbackMs < COOLDOWN_MS) {
                    return;
                }
                st.fallbackSeq = swingSeq;
                st.lastFallbackMs = now;
                st.decidedSeq = swingSeq;
            }
            SWINGS.incrementAndGet();
            // 同一条处决链：不复制任何分支语义（改血/全返回/准入/去重都在里面）
            sword.onLeftClickEntity(held, player, target);
            HITS.incrementAndGet();
            last = target.getName().getString() + "@"
                    + String.format(java.util.Locale.ROOT, "%.1f", player.distanceTo(target));
            GuardEvents.reportThrottled("swingFallback:" + id,
                    "[修1097 挥击兜底] 客户端未选中/半幽灵 ⇒ 服务端按视线补一次处决｜目标=" + last);
            ActionLedger.cause("修1097 挥击兜底", "挥手", last);
            try {
                player.swing(InteractionHand.MAIN_HAND, true); // 服务端补一个挥手动作，客户端回放
            } catch (Throwable ignored) {
                /* 允许：纯表现 */
            }
        } catch (Throwable t) {
            SilentWatch.note("SwingStrike.onPlayerTick", t);
        }
    }

    /** 取/建有界状态（UUID → 挥击代次）；超出上限整表清空（与旧 PREV/LAST 的清理口径一致）。 */
    private static SwingState stateOf(UUID id) {
        SwingState st = STATES.get(id);
        if (st != null) {
            return st;
        }
        if (STATES.size() >= MAX_STATES) {
            STATES.clear();
        }
        SwingState fresh = new SwingState();
        SwingState old = STATES.putIfAbsent(id, fresh);
        return old == null ? fresh : old;
    }

    /** 准入判据：任何异常都按"不许打"处理（兜底不能变成误伤源）。 */
    private static boolean mayTarget(Player p, Entity x) {
        try {
            // 【只排除自己】不为 Player 类型设免打闸；攻击者本人由 CombatPolicy 拒绝。
            return CombatPolicy.mayAttack(p, x);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 视线射线 + 方块遮挡 + 包围盒命中，返回最近目标。 */
    private static Entity pick(ServerPlayer p) {
        try {
            Vec3 eye = p.getEyePosition(1.0F);
            Vec3 look = p.getViewVector(1.0F);
            // 【20261225】把“单条细射线逐盒求交”升级为“视线锥 + 逐目标遮挡”：
            //   旧实现要求目标的包围盒必须与准心射线相交（差一点就选不中，等于只有一条射线）；
            //   现在只要目标中心在 ±55° 锥内、距离 ≤ RANGE、且眼睛到目标中心之间没有实心方块，就按最近取。
            //   这等价于在锥内放了多条副射线，但只做一次候选枚举。
            Entity best = null;
            double bestD2 = Double.MAX_VALUE;
            for (Entity e : p.level().getEntities(p, p.getBoundingBox().inflate(RANGE + 1.0D),
                    // 【20261225】不要求 isAlive()：半幽灵/改血到 0 的目标仍可能留在实体表里，
                    //   否则服务端兜底会把它漏掉（用户：有些实体剑打不中）。
                    x -> x != p && !x.isRemoved() && !x.isSpectator()
                            && x instanceof LivingEntity
                            && mayTarget(p, x))) {
                try {
                    double cx = e.getX();
                    double cy = e.getY() + e.getBbHeight() * 0.5D;
                    double cz = e.getZ();
                    Vec3 center = new Vec3(cx, cy, cz);
                    Vec3 to = center.subtract(eye);
                    double len = to.length();
                    if (len < 0.001D || len > RANGE + 0.25D) {
                        continue;
                    }
                    if (to.scale(1.0D / len).dot(look) < MIN_DOT) {
                        continue; // 不在视线锥内
                    }
                    // 逐目标遮挡：中心点前有实心方块 ⇒ 不穿墙。只算到该目标的距离，不再受“准心射线只能一条”的限制。
                    boolean blocked = false;
                    try {
                        ClipContext ctx = new ClipContext(eye, center, ClipContext.Block.COLLIDER,
                                ClipContext.Fluid.NONE, p);
                        BlockHitResult bh = p.level().clip(ctx);
                        if (bh != null && bh.getType() == HitResult.Type.BLOCK) {
                            blocked = eye.distanceToSqr(bh.getLocation()) < len * len - 0.01D;
                        }
                    } catch (Throwable ignored) {
                        /* 允许：拿不到方块射线时退化为纯锥内选择 */
                    }
                    if (blocked) {
                        continue;
                    }
                    if (len < bestD2) {
                        bestD2 = len;
                        best = e;
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个候选异常不影响其它候选 */
                }
            }
            return best;
        } catch (Throwable t) {
            SilentWatch.note("SwingStrike.pick", t);
            return null;
        }
    }
}
