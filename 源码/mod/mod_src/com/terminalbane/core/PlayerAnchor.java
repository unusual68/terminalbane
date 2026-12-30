package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * 【修667 · 2026-11-08】**真人护体的周期锚定（每两轮或按请求）**：把被"直写字段"造成的死亡/移除态按回原状。
 *
 * <p>为什么真人也要这一层：2026-11-08 00:43 局反编译实证，外部模组的处置链
 * （{@code 第三方工具.killPlayer}）走的是**字段直写**，一个方法闸都碰不到：
 * <pre>
 *   entity.m_21153_(0.0F)                  ← setHealth：被写血守卫拦住了
 *   entity.f_20919_ = 20                   ← deathTime 直写：驱动原版 tickDeath
 *   entity.onRemovedFromWorld()
 *   ClassUtils.replaceClass(entity, DeathServerPlayer.class)
 *   entity.m_20084_(UUID.randomUUID())     ← 换 UUID：名单/会话/剑契全部对不上
 * </pre>
 * 而 {@code DeathServerPlayer.m_6075_}（= {@code baseTick}，javap 行号对齐实证）里**直接写**
 * {@code this.f_146795_ = DISCARDED}，绕过 {@code setRemoved} 的 HEAD 闸。
 *
 * <p>口径（与假玩家锚定同一套纪律）：**只改字段/只按住计时**，不 new、不换 UUID、不重新加入世界、不写血。
 * 关：护体判据不成立（没带剑 / 总闸关 / 真实死亡流程 {@code allowDeathProgress}）时一律不动。
 */
public final class PlayerAnchor {

    /** 清回移除态的次数（证明字段直写这条路径真的在发生）。 */
    public static final AtomicLong UNSTUCK = new AtomicLong();
    /** 按住死亡计时的次数。 */
    public static final AtomicLong DEATH_LOCKS = new AtomicLong();
    /** 【修668】把玩家类从第三方子类换回原版 {@code ServerPlayer} 的次数。 */
    public static final AtomicLong CLASS_RESTORES = new AtomicLong();
    /** 最近一次动作说明。 */
    private static volatile String last = "-";
    /** 【修674】每个玩家"上一次看到的健康血量"（UUID → 血值）。
     *  用途：血量被直写成 0 之后，按回**原值**而不是拉满（用户要求"血只能恢复到原基线"）。 */
    private static final java.util.Map<java.util.UUID, Float> LAST_HEALTH =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Float>();
    /** 【修674】血量复位次数。 */
    private static final java.util.concurrent.atomic.AtomicLong HEALTH_RESTORES =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【2026-12-17】玩家回填复核节流（UUID→上次毫秒）。 */
    private static final java.util.Map<java.util.UUID, Long> ENSURE_AT =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();

    private static volatile Field removalField;
    private static volatile boolean removalFieldBroken;

    private PlayerAnchor() {
    }

    private static Field removalField() {
        if (removalField == null && !removalFieldBroken) {
            try {
                Field f = null;
                for (Class<?> c = Entity.class; c != null && c != Object.class; c = c.getSuperclass()) {
                    for (String n : new String[]{"removalReason", "f_146795_"}) {
                        try {
                            f = c.getDeclaredField(n);
                            break;
                        } catch (NoSuchFieldException ignored) {
                            /* 换下一个候选名/上一层 */
                        }
                    }
                    if (f != null) break;
                }
                if (f == null) {
                    removalFieldBroken = true;
                    return null;
                }
                f.setAccessible(true);
                removalField = f;
            } catch (Throwable t) {
                removalFieldBroken = true;
                SilentWatch.note("PlayerAnchor.removalField", t);
                return null;
            }
        }
        return removalField;
    }

    /** 只读：当前移除理由（null=没被置移除态）。 */
    public static Entity.RemovalReason removalReasonOf(Entity e) {
        try {
            Field f = removalField();
            return f == null || e == null ? null : (Entity.RemovalReason) f.get(e);
        } catch (Throwable t) {
            SilentWatch.note("PlayerAnchor.removalReasonOf", t);
            return null;
        }
    }

    /** 【修899 · 车C/B4】护体状态转移表（uuid → 上次状态）。 */
    private static final java.util.Map<java.util.UUID, WardState.State> WARD_PREV =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, WardState.State>();

    /** 【修1016】真人 UUID ↔ 档案 UUID 的别名只登记一次。 */
    private static final com.terminalbane.core.CanonicalSet ALIASED = new com.terminalbane.core.CanonicalSet();

    /** 【修1043】立即执行请求。取走时原子清零，不覆盖并发到达的新请求。 */
    private static final AtomicLong FORCE_AT_MS = new AtomicLong();
    private static int lastSampleTick = -20;

    public static void requestNow(String why) {
        FORCE_AT_MS.set(TrustedClock.monoMillis());
    }

    static boolean forcePending() {
        return FORCE_AT_MS.get() > 0L;
    }

    /** 取走一次立即执行请求（windowMs 内的请求有效；取走即清）。 */
    public static boolean consumeForce(long windowMs) {
        try {
            if (!forcePending()) return false;
            long t = FORCE_AT_MS.getAndSet(0L);
            return t > 0L && TrustedClock.monoMillis() - t <= Math.max(1L, windowMs);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void tick(MinecraftServer server) {
        if (server == null || !server.isRunning() || server.isStopped()) return;
        try {
            // 锚定隔轮执行，不能依赖玩家 tickCount 恰好整除 5/20（奇偶错位可一直漏检）。
            // 按服务端时间窗跨界采样；慢 tick 后只查一次，不补跑积压的窗口。
            int nowTick = server.getTickCount();
            boolean slowWatch = nowTick / 5 != lastSampleTick / 5;
            boolean sampleWard = nowTick / 20 != lastSampleTick / 20;
            lastSampleTick = nowTick;
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                try {
                    // 【修1016】真人也登记 entity↔profile UUID 别名（剑契/身份判据共用）
                    if (sp.getUUID() != null && ALIASED.add(sp.getUUID())) {
                        try {
                            java.util.UUID pid = sp.getGameProfile() == null ? null : sp.getGameProfile().getId();
                            if (pid != null) {
                                com.terminalbane.core.Identity.alias(sp.getUUID(), pid);
                            }
                        } catch (Throwable ignored) {
                            /* 允许：档案拿不到就跳过 */
                        }
                    }
                    // 【修1011 性能】这两项原来是 tick 级（20Hz）：一个玩家 0.95ms/次、峰值 30ms。
                    //   字段写监控/mark word 登记不需要 20Hz —— 降到 4Hz（250ms 一次），
                    //   检测延迟最多 1 个 200ms 窗口，换掉 4/5 的反射开销（实测 PlayerAnchor 530ms/min）。
                    if (slowWatch) {
                        // 【修934】mark word 只读检测登记（护体玩家）
                        try {
                            MarkWordWatch.watch(sp, "player");
                        } catch (Throwable ignored) {
                            /* 允许 */
                        }
                        // 【修1219】字段写监控每 5 tick；死亡/移除相关仍在每次锚定时检查。
                        try {
                            PlayerFieldWatch.check(sp);
                        } catch (Throwable ignored) {
                            /* 允许 */
                        }
                    }
                    // 【修906】写血闸的回填（被外部写低后立刻恢复）
                    try {
                        DeathGuard.tickRestore(sp);
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                    // 【修899 · 车C/B2】直杀探测：谁把玩家直接置移除态（不经 hurt/die）
                    try {
                        DirectKillProbe.check(sp);
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                    // 【修899 · 车C/B4】护体状态机：状态变化时留一条
                    //   【修900b 自查】这条原来每 tick 每玩家跑；WardState.of 内部要摸
                    //   HolderWard/FakeHolderWard/SwordShield 多层判据 ⇒ 降为每 20 tick 一次
                    //   （状态机不需要 tick 级精度，变化与否 1 秒内可见即可）。
                    if (sampleWard) {
                        try {
                            WardState.State st = WardState.of(sp);
                            WardState.State prev = WARD_PREV.put(sp.getUUID(), st);
                            if (prev != null && prev != st) {
                                GuardEvents.reportThrottled("wardState:" + sp.getUUID(),
                                        "[修899 护体状态] " + sp.getName().getString() + "："
                                                + prev.label + " → " + st.label);
                            }
                        } catch (Throwable ignored) {
                            /* 允许 */
                        }
                    }
                    // 【修894→897】★裸靶子只走"让客户端看得见"的那一步★
                    //   894 无条件跳过 ⇒ 活靶子也不再有实体段回填 ⇒ 19:49 那局客户端完全看不见
                    //   （`修682 实体数` 恒 1、`修892` 全程 MISS）。但也不能整段 anchor() 放回来：
                    //   那会带上"换类 / 血量锚定 / 修683 回填"这些**真人护体**动作，靶子会被当真人养血。
                    //   所以：活靶子 → 只做 ensureStoredForRealPlayer（列表+实体段落表）；尸体 → 直接跳过。
                    if (FakeHolderSpawner.isBareStrict(sp)) {
                        if (!sp.isRemoved()) {
                            try {
                                FakeHolderAnchor.ensureStoredForRealPlayer(sp);
                            } catch (Throwable ignored) {
                                /* 允许：落表失败不影响真人路径 */
                            }
                        }
                        continue;
                    }
                    // 【修1216】★进入本轮时是否已是移除态★：真死那一 tick 会在 anchor() 里
                    //   被 clearRemoval 清成 null，随后单看 isRemoved() 会把"尸体"当活人回填
                    //   ⇒ 与重生新实例同 UUID ⇒ 追踪断裂 ⇒ 重生后动不了。先把原始状态留住。
                    boolean removedOnEntry = sp.isRemoved();
                    anchor(sp);
                    // 【修680】服务端线程发布同一原玩家的真实数值；客户端仅消费不可变快照。
                    PlayerLifecycleCoordinator.publishProtectedVitals(sp);
                    // 【修683】服务端选择器回填：say @e / forge entity list 读的是服务端表，
                    //   只会回插**同一实例**（不 new、不换 UUID）。
                    // 【修1216】真死/已进入死亡提交的那一次禁止回填；被第三方恶意置移除但
                    //   已被 anchor() 救回的活人仍照常回填（保住"say @e 找得到自己"）。
                    if (!removedOnEntry || (!PlayerLifecycleCoordinator.allowDeathProgress(sp) && rawAlive(sp))) {
                        // 【2026-12-17】回填判据含大量反射/段容器扫描；健康玩家旧版每 2 tick 跑一次纯浪费
                        //   （12-16 局 GT:PlayerAnchor 峰值 440~497ms）。存活期改为 ≥1s 复核一次；
                        //   本拍刚清过移除态（removedOnEntry）则立即复核，不延迟。
                        long ensureNow = TrustedClock.monoMillis();
                        Long lastEnsure = ENSURE_AT.get(sp.getUUID());
                        boolean ensureDue = removedOnEntry || lastEnsure == null
                                || ensureNow - lastEnsure.longValue() >= 1000L;
                        if (ensureDue) {
                            ENSURE_AT.put(sp.getUUID(), Long.valueOf(ensureNow));
                            FakeHolderAnchor.ensureStoredForRealPlayer(sp);
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.note("PlayerAnchor.anchor", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("PlayerAnchor.tick", t);
        }
    }

    private static void anchor(ServerPlayer sp) {
        if (sp == null || sp.level() == null || sp.level().isClientSide()) return;
        if (FakeHolderSpawner.removing()) return;                       // 用户正在移除
        // 【修668】★第一件事：先把类指针换回原版——**必须排在所有判据之前**★
        //   对手模组把玩家换成 DeathServerPlayer（ServerPlayer 的子类），它覆写了
        //   getHealth()=0 / isRemoved()=true / isAlive()=false / isDeadOrDying()=true /
        //   写血入口被改成"无论传什么，落到真血槽的永远是 0"；baseTick 直写 removalReason 再递归 killPlayer。
        //   我们所有读取锚定与写回都注入在**父类**方法的 HEAD 上，子类不调 super ⇒ **一行都不执行**。
        //   ★所以不能把这一步放在"护体判据成立之后"：判据本身（deathActive/allowDeathProgress）读的正是
        //   被覆写的那些方法，会先被骗成 false/REAL_DEAD，于是永远走不到换类★。
        //   只对**真人**做（我方假玩家本来就是有意的子类 OwnedFakePlayer），且只在防御生效时做。
        restoreClassIfNeeded(sp);
        // 【修899 · 车A/B5】实例身份指纹：换类/换实例当场可见（成本=一次 ConcurrentHashMap 查）
        try {
            EntityIdentityGuard.checkInstance(sp);
        } catch (Throwable ignored) {
            /* 允许 */
        }
        if (WardPass.ownHitRecent(sp)) return;                          // 自家剑打死的：放行
        // 【修668】"真实死亡流程"不能单看会话阶段：会话一旦被写成 REAL_DEAD 就再也回不来，
        //   而那一步当初正是被 DeathServerPlayer 覆写的 getHealth()=0 骗出来的。
        //   判据改成**血槽里的真值**：真值还活着（>0 且没被移除）⇒ 这次"死亡"没走完，继续护体。
        boolean wardedEarly = HolderWard.deathActive(sp) || HolderWard.noRemoveActive(sp);
        // 【修674】★血量复位必须排在"alive 判据"之前★
        //   2026-11-08 23:34 局：血量 20.0 → 0.0，日志写"伤害来源为空"，紧接着 CLONE_START/REAPWN_COMMITTED
        //   （新实例诞生 = 用户明确禁止的"换新"）。根因是这个方法只按住 deathTime/removalReason，
        //   **血量是空门**：alive 一读到 0，下面整段护体直接 return，血再也回不来。
        //   现在：先按回原值，再判 alive —— 顺序反了就永远救不到。
        // 【修684】★真死要认：进入 REAL_DEAD 之后不许再按血★
        //   2026-11-09 16:09 局实证：会话已被判 REAL_DEAD，这里仍把血按回 20.0
        //   ⇒ 一边"已死"（allowDeathProgress=true，所有护体闸让路）、一边"满血"，
        //   死亡界面关不掉、对手每 tick 继续 die，最后 1011 条死亡播报 + 客户端 3fps。
        //   真死之后按血 = "盖住"（用户三条铁律里明令禁止的那一种）。
        boolean realDeath = PlayerLifecycleCoordinator.allowDeathProgress(sp);
        if (!realDeath) {
            restoreHealthIfNeeded(sp, wardedEarly);
        }
        boolean alive = rawAlive(sp);
        if (realDeath && !alive) return;   // 真死：放行
        boolean warded = wardedEarly;
        if (!warded && !alive) return;
        // ① 死亡计时被直写 ⇒ 按回 0（原版 tickDeath 靠它推进）
        if (sp.deathTime > 0) {
            sp.deathTime = 0;
            DEATH_LOCKS.incrementAndGet();
            last = "死亡计时按回 0（被直写 deathTime>0）";
        }
        // ② 移除态被直写（DeathServerPlayer.baseTick 就这么干）⇒ 同一实例清回 null
        clearRemoval(sp);
    }

    /**
     * 【修674】血量被清零 ⇒ 按回**原值**（不拉满、不换实例、不换 UUID）。
     *
     * <p>为什么必须在 {@code anchor()} 里、且排在 alive 判据之前：沙箱实证
     * （2026-11-08 23:34）血量 `20.0 → 0.0` 且"伤害来源为空"，之后就直接
     * `CLONE_START` → `RESPAWN_COMMITTED`。老代码在读到 0 的那一刻就 return，
     * 血再也回不来 —— 这正是"扛不住"的最后一段。
     *
     * <p>三条限制（见 {@link PlayerWardPolicy#restoreHealth}）：
     * 护体成立 / 没有真实伤害来源 / 上一刻还活着。**有真实伤害来源的一律放行**（真被打死要认）。
     */
    private static void restoreHealthIfNeeded(ServerPlayer sp, boolean warded) {
        try {
            java.util.UUID id = sp.getUUID();
            float now = FakeHolderDataGuard.rawHealth(sp);
            Float prevBox = LAST_HEALTH.get(id);
            float prev = prevBox == null ? -1.0F : prevBox.floatValue();
            Object src = null;
            try {
                src = sp.getLastDamageSource();
            } catch (Throwable t) {
                SilentWatch.note("PlayerAnchor.damageSource", t);
            }
            // 【修683】判据补"魂绑身份"：剑被对手夺走/背包被清空时，warded 会瞬间为假，
            //   而真血槽照样会被写成 0（14:19 局诊断实证）。魂绑与本刻持剑无关。
            boolean owner = warded || SwordSoulbound.isBound(id);
            if (!PlayerWardPolicy.restoreHealth(owner, src != null, prev, now)) {
                // 还活着 ⇒ 只更新基线（记录"刚才那一刻的健康血量"）
                if (!Float.isNaN(now) && now > 0.0F) {
                    LAST_HEALTH.put(id, Float.valueOf(now));
                } else if (now <= 0.0F && prev > 0.0F && src == null) {
                    // warded 不成立但确实是从 >0 掉到 0 且无来源 ⇒ 至少把基线留住，供下一 tick 判
                    LAST_HEALTH.put(id, Float.valueOf(prev));
                }
                return;
            }
            if (!FakeHolderDataGuard.writeRaw(sp, prev)) {
                last = "血量复位失败（写不进真血槽）";
                return;
            }
            HEALTH_RESTORES.incrementAndGet();
            last = "血量按回原值 " + prev + "（被直写成 " + now + "，无伤害来源）";
            GuardEvents.reportThrottled("health674:" + id,
                    "【修674 血量复位】" + sp.getName().getString() + " 的血被直写成 " + now
                            + "（伤害来源为空）⇒ 已按回原值 " + prev
                            + "（不换实例、不换 UUID、不拉满）");
        } catch (Throwable t) {
            SilentWatch.note("PlayerAnchor.restoreHealth", t);
        }
    }

    /**
     * 【修669】**一次性把"死亡态"修回原状**：换回类 → 清 deathTime → 清 removalReason。
     *
     * <p>为什么恢复流程必须调它：{@code recoverProtectedPlayer} 的成功判据要读
     * `isRemoved()`（= {@code removalReason != null}），而 {@code DeathServerPlayer.baseTick}
     * **已经把那个字段写成 DISCARDED** —— 光换回类不改字段，判据照样是"已移除" ⇒
     * 2026-11-08 14:36 局日志实证：`真人护体：…已换回原版` 的**下一条**就是
     * `protected-recovery-retry-failed`（类回原版了，字段还是死的）。
     *
     * @return 修完之后的**真值存活**（只读字段与真血槽）
     */
    public static boolean repair(ServerPlayer sp) {
        if (sp == null) return false;
        restoreClassIfNeeded(sp);
        try {
            if (sp.deathTime > 0) {
                sp.deathTime = 0;
                DEATH_LOCKS.incrementAndGet();
                last = "死亡计时按回 0（恢复流程）";
            }
        } catch (Throwable t) {
            SilentWatch.note("PlayerAnchor.repair.deathTime", t);
        }
        clearRemoval(sp);
        // 【修690 D7】体态/睡眠修复：对手可把玩家按成 Pose.DYING / 睡眠态（第三方模组同族）。
        try {
            if (sp.getPose() == net.minecraft.world.entity.Pose.DYING) {
                sp.setPose(net.minecraft.world.entity.Pose.STANDING);
            }
            if (sp.isSleeping()) {
                sp.stopSleeping();
            }
        } catch (Throwable t) {
            SilentWatch.note("PlayerAnchor.repair.pose", t);
        }
        return rawAlive(sp);
    }

    /** 【修669】把**同一实例**上被直写进去的移除态清回 null（不 new、不换 UUID、不重新加世界）。 */
    public static boolean clearRemoval(ServerPlayer sp) {
        try {
            Entity.RemovalReason r = removalReasonOf(sp);
            boolean listed = sp.getServer() != null
                    && sp.getServer().getPlayerList().getPlayer(sp.getUUID()) == sp;
            if (!PlayerWardPolicy.clearRemoval(true, r == null ? null : r.name(), listed)) return false;
            Field f = removalField();
            if (f == null) return false;
            f.set(sp, null);
            if (removalReasonOf(sp) != null) return false;
            UNSTUCK.incrementAndGet();
            last = "移除态清回 null（原理由 " + r.name() + "）";
            HolderWard.noteBlocked();
            return true;
        } catch (Throwable t) {
            SilentWatch.note("PlayerAnchor.clearRemoval", t);
            return false;
        }
    }

    /**
     * 【修668】**把被换成第三方子类的玩家类换回原版**（幂等；调用方可以在热路径上反复调）。
     *
     * <p>为什么必须能单独调：换类与死亡裁决可能落在**同一 tick** 内（对手换完类立刻调 die/killPlayer），
     * 而每 tick 的 {@code GuardTicker} 来不及跑 ⇒ 裁决里必须先自己换一次，否则照样被骗。
     */
    public static boolean restoreClassIfNeeded(ServerPlayer sp) {
        try {
            // 【修894】裸靶子也是**有意的子类**（OwnedFakePlayer）⇒ 绝不能"换回原版"：
            //   换掉之后它的 hurt/die/remove 覆写全丢、isRealPlayer 变 true ⇒ 空手打它被自家 SHIELD 挡、
            //   死了还被当真人回填进实体段。这里连 isBareStrict 一起排除。
            if (sp == null
                    || com.terminalbane.core.OwnedFakePlayer.isOwnInstance(sp)
                    || FakeHolderSpawner.isOurs(sp)
                    || FakeHolderSpawner.isBareStrict(sp)) return false;
            if (sp.getClass() == ServerPlayer.class) return false;
            if (!DefensePolicy.enabled()) return false;
            if (!PlayerWardPolicy.restoreClass(true, false)) return false;
            String before = sp.getClass().getName();
            // 【修959】先把“换类”记进 ClassSwapGuard，死亡/写血/移除入口都能看到 1.5s 窗口。
            ClassSwapGuard.noteSwap(sp, "类=" + before);
            BaneGuard.tryUnswap(sp, ServerPlayer.class);
            if (sp.getClass() != ServerPlayer.class) return false;
            CLASS_RESTORES.incrementAndGet();
            last = "玩家类换回原版（原=" + before + "）";
            GuardEvents.reportThrottled("playerClassRestore:" + sp.getUUID(),
                    "真人护体：玩家类被换成 " + before + " ⇒ 已换回原版（否则读到的血量/存活全是它编的）");
            return true;
        } catch (Throwable t) {
            SilentWatch.note("PlayerAnchor.restoreClassIfNeeded", t);
            return false;
        }
    }

    /**
     * 【修668】**真值存活**：只读字段（{@code removalReason}）与真血槽，**不读任何可被覆写的方法**。
     *
     * <p>为什么不能读方法：{@code DeathServerPlayer} 覆写了 {@code getHealth()=0}、{@code isRemoved()=true}、
     * {@code isDeadOrDying()=true}、{@code getRemovalReason()=DISCARDED} —— 用它们判活，
     * 一个真血 20 的玩家会被判成"已死"，恢复判据随即失败并放行原版死亡链（本局 20 秒一轮循环就是这么来的）。
     */
    public static boolean rawAlive(ServerPlayer sp) {
        try {
            if (sp == null) return false;
            if (removalReasonOf(sp) != null) return false;
            return PlayerWardPolicy.recoveryOk(FakeHolderDataGuard.rawHealth(sp), false);
        } catch (Throwable t) {
            SilentWatch.note("PlayerAnchor.rawAlive", t);
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "｜真人护体=清移" + UNSTUCK.get() + "/按死计" + DEATH_LOCKS.get()
                + "/换回类" + CLASS_RESTORES.get()
                // 【修674】血量复位：0 也要显示（"按回0"证明判据被接线了；缺失则等于不知道它在不在）
                + "/按血" + HEALTH_RESTORES.get() + "（" + last + "）";
    }
}
