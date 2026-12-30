package com.terminalbane.core;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import java.util.List;

/**
 * 处决核心（第31轮修9 · **去针对化后的通用硬实力版**）。
 * <p>
 * 这里**没有任何「按对手类名」的特判** —— 不论目标是什么：
 * <ol>
 *   <li>撤销无敌标记、剥掉保命壳（药水效果 / 伤害吸收）；</li>
 *   <li>把 Infinity 血量上限压回正常；</li>
 *   <li>2000 真伤 → 写血 0 → （没死透就）强制 {@code die()} → {@code setRemoved} → 底层除名兜底；</li>
 *   <li>特效（音效 + 粒子 + 视觉闪电）→ 击杀回血 → **不死必杀登记**（没死透就追杀）→ **类型追猎登记** → 无穷湮灭。</li>
 * </ol>
 * 「锁血 / 免伤 / 免删 / 复活」这些赖皮手段都由上面的通用手段覆盖（不需要认识对手）。
 */
public final class BaneCore {

    private BaneCore() {
    }

    /** 「批量模式」标记（范围斩时安静处理，只播一条汇总）。 */
    private static final ThreadLocal<Boolean> BULK = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /** 「无穷湮灭」标记（连锁波及的目标不再二次连锁，防递归）。 */
    private static final ThreadLocal<Boolean> CHAIN = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /** 上一次单点处决的连锁数（给武器播报用）。 */
    private static final ThreadLocal<Integer> LAST_CHAIN = ThreadLocal.withInitial(() -> 0);

    /** 【2026-10-21 · A1 三态】一次处决的最终结果：击杀 / 只打伤 / 完全无效。 */
    public enum Outcome { KILLED, DAMAGED, NO_EFFECT }

    /** 上一次单点处决的三态结果（给 A1 记账与诊断用）。 */
    private static final ThreadLocal<Outcome> LAST_OUTCOME =
            ThreadLocal.withInitial(() -> Outcome.NO_EFFECT);

    /** 取上一次处决的三态结果（取完归零）。 */
    public static Outcome consumeLastOutcome() {
        Outcome o = LAST_OUTCOME.get();
        LAST_OUTCOME.set(Outcome.NO_EFFECT);
        return o;
    }

    /** 三态判据：removed ⇒ 已击杀；只 hurt ⇒ 打伤未杀；否则完全无效。 */
    public static Outcome classify(boolean hurt, boolean removed) {
        if (removed) {
            return Outcome.KILLED;
        }
        return hurt ? Outcome.DAMAGED : Outcome.NO_EFFECT;
    }

    /** 「不死必杀」追杀名单（弱引用；被处决没死透的目标 → 持续补刀）。 */
    private static final java.util.Map<Entity, long[]> PURSUIT =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /** 「类型追猎」名单：{@code dim|typeKey → [到期ms, x, y, z]}（复活压制）。 */
    private static final java.util.Map<String, long[]> TYPE_HUNT = new java.util.concurrent.ConcurrentHashMap<>();

    public static boolean bulk() {
        return Boolean.TRUE.equals(BULK.get());
    }

    /** 【修696】批量清场：临时置 bulk（抑制**每个**目标再触发无穷湮灭/连锁）。
     *  归零兽在一轮脉冲里处理几十个目标，若逐个再连锁 16 个，一发脉冲会变成上千次处决；
     *  调用方必须成对（push/pop），并保留进入前的状态。外部调用一律拒绝。 */
    public static void pushBulk() {
        try {
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.BaneCore")) {
                return;
            }
            BULK.set(Boolean.TRUE);
        } catch (Throwable t) {
            SilentWatch.note("BaneCore.pushBulk", t);
        }
    }

    public static void popBulk() {
        try {
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.BaneCore")) {
                return;
            }
            BULK.set(Boolean.FALSE);
        } catch (Throwable t) {
            SilentWatch.note("BaneCore.popBulk", t);
        }
    }

    /** 当前是否处于「无穷湮灭」的波及处理中。 */
    public static boolean chainActive() {
        return Boolean.TRUE.equals(CHAIN.get());
    }

    /** 取走「上一次单点处决的连锁数」（取完归零）。 */
    public static int consumeLastChain() {
        int n = LAST_CHAIN.get();
        LAST_CHAIN.set(0);
        return n;
    }

    /**
     * 自动斩杀（范围斩 / 连锁 / 清扫）的**友军保护**过滤。
     * <p>
     * 默认跳过：动物、村民、傀儡、水生生物、环境生物（蝙蝠）、已驯服宠物、任何「命名生物」。
     */
    /**
     * 第31轮修34：**真玩家**判定（通用，不看名字）。
     * <p>
     * 只看客观事实：是 {@code Player} **且**有连接 / 在服务端玩家列表里 → 真玩家（保护）；
     * 否则（召唤出来的"玩家人形"/假玩家：`connection == null` 或不在玩家列表）→ 当普通怪物处理。
     * 开关 {@link BaneConfig#attackFakePlayers} 关掉时一律按真玩家保护（保守）。
     */
    /** 客户端 LocalPlayer 类；专用服拿不到（返回 null，避免 RuntimeDistCleaner）。 */
    /** 【修1295】热路径缓存（FrameHotspot 实证每 tick 反复 Class.forName）。 */
    private static volatile Class<?> LOCAL_PLAYER_CLASS;
    private static volatile boolean LOCAL_PLAYER_CLASS_TRIED;
    private static Class<?> localPlayerClassOrNull() {
        if (LOCAL_PLAYER_CLASS_TRIED) {
            return LOCAL_PLAYER_CLASS;
        }
        synchronized (BaneCore.class) {
            if (!LOCAL_PLAYER_CLASS_TRIED) {
                Class<?> found = null;
                try {
                    found = Class.forName("net.minecraft.client.player.LocalPlayer", false, BaneCore.class.getClassLoader());
                } catch (Throwable t) {
                    found = null;
                }
                LOCAL_PLAYER_CLASS = found;
                LOCAL_PLAYER_CLASS_TRIED = true;
            }
            return LOCAL_PLAYER_CLASS;
        }
    }

    /** 【修692】客户端本地玩家（拿不到 client 类时返回 false，专用服安全）。 */
    public static boolean isLocalPlayer(Entity entity) {
        try {
            Class<?> c = localPlayerClassOrNull();
            return c != null && entity != null && c.isInstance(entity);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修692】血量恒 20 的适用对象：服务端我方护体/魂绑玩家，或客户端本地玩家。 */
    public static boolean healthAlwaysFull(net.minecraft.world.entity.LivingEntity entity) {
        try {
            if (!DefenseSeal.healthAlwaysFull() || entity == null) {
                return false;
            }
            if (entity instanceof net.minecraft.server.level.ServerPlayer sp) {
                if (HolderWard.whitelistActive()) {
                    return HolderWard.whitelistContains(sp);
                }
                return HolderWard.wardedNow(sp) || SwordSoulbound.isBound(sp.getUUID());
            }
            // 【修1146 · v62】客户端本地玩家：没剑 + 服务端真死（CombatKill 已打标）⇒ 让路，
            // 不再把 getHealth 读作 20。否则「服务端真死、客户端血仍显示 20」⇒
            // 血量没清零就死 / 死亡界面反复弹；且回插判据 getHealth>0 恒真把尸体塞回表。
            // 持剑玩家（holding=true）不受影响，仍读 20（金身不死）。
            if (isLocalPlayer(entity) && entity instanceof net.minecraft.world.entity.player.Player localP) {
                try {
                    if (com.terminalbane.core.ServerDeathMark.active()
                            && !com.terminalbane.core.BaneGuard.holding(localP)) {
                        return false;
                    }
                } catch (Throwable ignored) {
                    /* 让路判据失败按原行为钉血（保守） */
                }
                if (HolderWard.whitelistActive()) {
                    return HolderWard.whitelistContains(localP);
                }
                return true;
            }
            // 【2026-12-18 · 外部模组对照】名单护体 / 非玩家持剑生物（Mob/ArmorStand）读层恒 20
            if (HolderWard.whitelistActive() && entity instanceof net.minecraft.world.entity.player.Player wp) {
                return HolderWard.whitelistContains(wp);
            }
            return HolderWard.mobSwordWard(entity);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【2026-12-16】结构性“真玩家”判据（**仅用于安全分支**：绝不对真玩家跑 mob 处决/总攻/摘表链）。
     *
     * <p>与 {@link #isRealPlayer(Entity)} 的区别：不依赖 {@code attackFakePlayers} 配置，
     * 也不因对手换了 ServerPlayer 的子类（mods 里的 Disguised 类）就返回 false；
     * 排除我方假玩家/裸靶/TestDummy。判定异常时保守返回 true（宁可走安全线）。
     */
    public static boolean isStructuralRealPlayer(Entity entity) {
        // 【只排除自己】正在被我方显式攻击的目标不再按“真玩家”做安全豁免。
        if (AttackScope.isAttackTarget(entity)) {
            return false;
        }
        return isStructuralRealPlayerRaw(entity);
    }

    /**
     * 【自伤保护】不看 AttackScope 的结构性真玩家判据：专门给“拒绝攻击者本人”的入口闸使用，
     * 避免进入 AttackScope 之后把攻击者本人也误当成可处决目标。假人/裸靶/测试靶仍不算真人，
     * 因而 DeathTickSweep 的(holder, holder) 自伤链不受影响。
     */
    public static boolean isStructuralRealPlayerRaw(Entity entity) {
        try {
            if (!(entity instanceof net.minecraft.server.level.ServerPlayer sp)) {
                return false;
            }
            if (com.terminalbane.core.OwnedFakePlayer.isOwnInstance(sp)
                    || com.terminalbane.core.FakeHolderSpawner.isOurs(sp)
                    || com.terminalbane.core.FakeHolderSpawner.isBareStrict(sp)) {
                return false;
            }
            // 以服务端玩家列表的实例身份为准（不依赖 connection 是否为 null、类名是否原版）；
            // 只有拿不到服务器（早期/测试）时才退回 connection 判据。
            net.minecraft.server.MinecraftServer srv =
                    net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (srv != null) {
                for (net.minecraft.server.level.ServerPlayer real : srv.getPlayerList().getPlayers()) {
                    if (real == sp) {
                        return true;
                    }
                }
                return false;
            }
            return sp.connection != null;
        } catch (Throwable t) {
            SilentWatch.note("BaneCore.isStructuralRealPlayer", t);
            return true;
        }
    }

    /**
     * 【自伤保护】目标是否就是攻击者本人：按对象与玩家 UUID 判定，且只保护真正的服务端玩家；
     * 假人/裸靶自伤（DeathTickSweep 的 holder,holder）和 SelfKillPass 的自伤测试继续放行。
     * attacker==null 时无法判定“自己”，这里不误杀无主攻击（由 AOE 入口保证永远带出真正的出手者）。
     */
    public static boolean isSelfAttack(Entity target, Player attacker) {
        try {
            if (!(target instanceof Player targetPlayer) || attacker == null
                    || SelfKillPass.active(target)) {
                return false;
            }
            boolean same = attacker == targetPlayer
                    || (attacker.getUUID() != null && attacker.getUUID().equals(targetPlayer.getUUID()));
            if (!same) {
                return false;
            }
            return isStructuralRealPlayerRaw(target);
        } catch (Throwable t) {
            SilentWatch.note("BaneCore.selfAttack", t);
            return true;
        }
    }

    public static boolean isRealPlayer(Entity entity) {
        try {
            // 【只排除自己】正在被我方显式攻击的目标不再按“真玩家”做安全豁免。
            if (AttackScope.isAttackTarget(entity)) {
                return false;
            }
            if (!(entity instanceof Player)) {
                return false;
            }
            // 【2026-12-16】结构性真玩家优先：服务端玩家名单里就是本实例 ⇒ 一律按真人保护。
            //   旧判据依赖 attackFakePlayers + 类名（ClassOrigin.disguised）：对手把真人换进
            //   net.minecraft.* 命名的第三方子类时本方法会返回 false，所有“不对真人做”的闸失效。
            if (isStructuralRealPlayer(entity)) {
                return true;
            }
            // 【修887】★裸靶子不是真玩家★
            //   attackFakePlayers 默认 false ⇒ 下面那条会把**任何 Player** 都当真玩家
            //   （包括 FakePlayer/裸靶子）⇒ execute 报"[修343-W12] 拒绝处决真玩家"。
            //   裸靶子是测试靶子，必须能被处决。
            if (com.terminalbane.core.FakeHolderSpawner.isBareStrict(entity)) {
                return false;
            }
            if (!DefenseSeal.attackFakePlayers()) {
                return true;
            }
            if (entity instanceof net.minecraft.server.level.ServerPlayer sp) {
                if (sp.connection == null) {
                    return false;
                }
                // 【第32轮修241 d3】类伪装补丁：ServerPlayer 的第三方子类藏在"玩家"里走全链豁免 ——
                // 来源铁证（/mods/）说明它不是原版玩家栈里的东西 ⇒ 不当真玩家。
                if (ClassOrigin.disguised(sp.getClass().getName(), sp.getClass())) {
                    return false;
                }
                net.minecraft.server.MinecraftServer srv =
                        net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
                if (srv != null) {
                    for (net.minecraft.server.level.ServerPlayer real : srv.getPlayerList().getPlayers()) {
                        if (real == sp) {
                            return true;
                        }
                    }
                    return false;
                }
                return true;
            }
            // 【2026-10-21 · 评审 P1-3】专用服没有 client 类：先按“服务端”返回，
            //   不要让 instanceof LocalPlayer 在 DEDICATED_SERVER 上触发 RuntimeDistCleaner。
            try {
                if (entity.level() != null && !entity.level().isClientSide()) {
                    return !ClassOrigin.disguised(entity.getClass().getName(), entity.getClass());
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#203", ignored);
                /* 允许：拿不到 level 时继续走下面的客户端判据 */
            }
            // 【第32轮修241 d3】客户端侧：LocalPlayer 子类伪装（对手把假玩家塞进客户端渲染/逻辑，
            // 靠"instanceof Player"走全链豁免）。判据：不是 LocalPlayer 本体 + 来源在 mods/或可写目录 ⇒ 假。
            // 【2026-10-21 · 评审 P1-3】★不能写 instanceof LocalPlayer★：那会在类验证期把 client 类
            //   拉进 DEDICATED_SERVER（GameTest 实测：inventory 测试直接 RuntimeDistCleaner）。
            //   用 Class.forName(false) 只在客户端拿到类；拿不到就按“其它 Player 子类”处理。
            Class<?> localPlayer = localPlayerClassOrNull();
            if (localPlayer != null && localPlayer.isInstance(entity)) {
                return entity.getClass() == localPlayer
                        || !ClassOrigin.disguised(entity.getClass().getName(), entity.getClass());
            }
            // 【第32轮修241 d3】其它 Player 子类（自定义假玩家实体）：来源在 mods/或可写目录 ⇒ 假
            return !ClassOrigin.disguised(entity.getClass().getName(), entity.getClass());
        } catch (Throwable t) {
            return true; // 判定异常 → 保守当真玩家
        }
    }

    public static boolean isAutoSlayable(Entity entity) {
        // 【只排除自己】不再按玩家/自家实体/盟友/动物/村民/宠物等目标类型做免打排除。
        // 调用方仍按对象身份跳过攻击者本人；是否存活由调用方各自的 isAlive 判据检查。
        return entity instanceof LivingEntity;
    }

    // ------------------------------------------------------------------ 通用斩杀

    /**
     * 处决单个目标（**通用**：不看目标是谁）。
     *
     * @return 是否成功（打出伤害或强制移除）
     */
    /**
     * 【修962】同一线程、同一目标的重入闸。
     *
     * <p>除了已经修掉的 AbsolutePriority → execute 递归，还有一条同目标环：
     * {@code execute → target.hurt() → BaneGuard.reflectKill() → execute(同一目标)}。
     * 会反弹伤害/借刀的 Boss 可以把它变成无限递归。这里按**对象身份**拦同目标重入；
     * 不同目标（连锁、反杀另一只）仍放行。
     */
    private static final ThreadLocal<java.util.Set<Entity>> ACTIVE_TARGETS =
            ThreadLocal.withInitial(() -> java.util.Collections.newSetFromMap(
                    new java.util.IdentityHashMap<Entity, Boolean>()));

    /**
     * 【修974】★早期退出判据★
     *
     * <p>实测：普通怪一刀走完全部 20+ 段（拆甲/破壁/死卡/真伤/写血/die/移除/摘表/深层清理），
     * 其中十几段对"已经被原版打死"的目标完全白跑 —— 每段都有 try/catch、反射、有时还有表扫描。
     * 判据刻意保守：只有"已移除 **且** 真的不在世界表"才算完事；
     * 半幽灵（isRemoved=true 但仍在表里）必须继续走后面的段（修654g 的教训）。
     */
    /**
     * 处决链的深改血入口：只走通用的读回链，不再调用任何第三方专属写血/收尾通道。
     */
    private static void zeroDeepOrTheirKill(net.minecraft.world.entity.LivingEntity living, KillTrace trace) {
        // 【20261225】处决链只走通用读回/深层写血；不再调用函数血/SSH 专用写血口。
        try {
            if (com.terminalbane.core.ReadbackChain.apply(living)) trace.mark("深改血");
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#deepHealth", ignored);
        }
    }

    /** 【20261227 · 通用做法】通过附着对象自身生命入口压灭隐藏生命（有则做，无则零成本）。 */
    private static void suppressAttachedState(net.minecraft.world.entity.LivingEntity owner, KillTrace trace) {
        try {
            if (!ReadyGate.lethalOk()) {
                return;
            }
            int attachedKilled = AttachedStateProbe.suppress(owner);
            if (attachedKilled > 0) {
                trace.mark("附态");
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#attachedState", ignored);
        }
    }

    private static boolean confirmedGone(Entity t) {
        // ① 原判据：已移除 **且** 不在世界表（修654g 的保守口径，不误伤半幽灵）
        //   【20261227】若仍存在活着的附着生命状态对象，不能算离场；让处决链继续压灭它。
        try {
            if (t != null && t.isRemoved() && !stillInLevel(t)) {
                if (t instanceof LivingEntity leAttached
                        && (AttachedStateProbe.hasLiveAttachedState(leAttached)
                        || RegistryLifeProbe.hasLive(leAttached))) {
                    return false;
                }
                return true;
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#308", ignored);
            /* 允许 */
        }
        // ② 【修984】半幽灵封堵：isRemoved() 被对手覆写恒 false 时，① 永远不成立 ⇒
        //    实体带着 0 血留在世界里，`/say @e` 与 `/forge entity list` 都还搜得到、渲染和碰撞箱也在。
        //    判据（三条同时成立）：**不在任何一张世界表里** + **读血 ≤ 0** + **不是刚生成的新实体**。
        //    命中即按"已死"处理，并永久封杀（下一条插入就拒、换 UUID 复活也拒）。
        try {
            if (t == null || !(t instanceof LivingEntity le)) {
                return false;
            }
            // 【2026-12-16】真玩家不走“半幽灵”判死：否则会把仍在名单里的真人按“不在世界表 + 血0”
            //   写进 HardBan/GhostRegistry（客户端按 UUID 哑火渲染/摘除真人）。
            if (isRealPlayer(t)) {
                return false;
            }
            if (stillInLevel(t)) {
                return false;                 // 还在表里 ⇒ 必须继续走移除/摘表，不能提前收工
            }
            if (le.tickCount < 5) {
                return false;                 // 刚生成还没入表，不能当成"已死"
            }
            if (TrueHealth.health(le) > 0.0F) {
                return false;                 // 血还在 ⇒ 是活靶子（可能只是表暂时没索引），继续处理
            }
            if (AttachedStateProbe.hasLiveAttachedState(le)) {
                return false;                 // 附着生命状态还活着 ⇒ 不是完整死亡
            }
            try {
                HardBan.add(t, "半幽灵=血0且不在世界");
                HardBan.addSpot(t, "半幽灵=血0且不在世界");
                GhostRegistry.rememberGhost(t);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#332", ignored);
                /* 允许 */
            }
            GuardEvents.reportThrottled("halfGhost984:" + t.getUUID(),
                    "[修984 半幽灵封杀] isRemoved 被覆写也认：血=" + TrueHealth.health(le)
                            + " 且不在世界表 ⇒ 按已死处理并永久封杀｜目标=" + t.getName().getString()
                            + "｜class=" + t.getClass().getName());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【修1140】**对外暴露的硬证据判死**（给 {@link KillRecheck} / {@link RemovalLadder} 用）。
     *
     * <p>为什么必须单开一个口：{@link KillRecheck} 原来自己读 {@code isRemoved()} 判"真死/复活"，
     * 而 12-12 局的目标把这个方法覆写成恒 false ⇒ 22 条 {@code 击杀回访=复活} 全是假结论，
     * 每条还顺带触发一次"防御加护 60 秒"，等于自己给对手续命。
     * 本方法只走 {@link #confirmedGone} 的两条硬判据（世界表身份 + 血 0 且不在表）。
     */
    public static boolean goneByEvidence(Entity t) {
        try {
            return confirmedGone(t);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【修976】★每 tick 攻击预算★
     *
     * <p>早退解决的是**单目标**成本；但右键范围斩/全维度会在一 tick 内串行处理几十个目标，
     * 每个仍走完整链 —— 卡顿的形态不是"一刀慢"，是"一 tick 里二十刀"。
     * {@code ResourceSentinel} 是**事后**降级（3 拍慢才减档），来不及。
     *
     * <p>做法：本 tick 已花超过 {@link #BUDGET_NS} 就把**后续目标**排队到下一刀（复用重入队列），
     * 不丢、不改判据；主目标（第一个）永远放行。
     */
    private static final long BUDGET_NS = 25L * 1_000_000L; // 【修1088】120→25ms：服务端一 tick 只有 50ms，
    //   120ms 的预算本身允许超支 2.4 倍 ⇒ 12-02 局 19 次 Can't keep up、单 tick 2647ms。
    //   25ms = 半 tick：超过就把后续目标排队，而不是在同 tick 里硬塞；重档处决已由
    //   ExecutionQueue 限 250ms 一次，不需要 120ms 的余量。
    private static volatile long budgetAnchor = 0L;
    private static volatile long budgetUsedNs = 0L;
    private static final java.util.concurrent.atomic.AtomicLong BUDGET_DEFER =
            new java.util.concurrent.atomic.AtomicLong();

    /** 本 tick 预算是否还够（用 GuardTicker 的心跳当 tick 锚）。 */
    private static boolean budgetAvailable() {
        try {
            long anchor = GuardTicker.lastTickMs;
            if (anchor != budgetAnchor) {
                budgetAnchor = anchor;
                budgetUsedNs = 0L;
            }
            return budgetUsedNs < BUDGET_NS;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 记录本刀耗时（进入预算）。 */
    private static void budgetCharge(long ns) {
        try {
            if (ns > 0L) {
                budgetUsedNs += ns;
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#381", ignored);
            /* 允许 */
        }
    }

    /** 被预算推迟的次数（现场按钮/自检用）。 */
    public static long budgetDeferred() {
        return BUDGET_DEFER.get();
    }

    /** 【修974】本次调用"是否我方内部发起"的判定缓存（execute→execute0 共用一次全栈遍历）。 */
    private static final ThreadLocal<Boolean> INTERNAL_974 = new ThreadLocal<Boolean>();
    /** 【修974b】调用层次计数：只有最外层那次判"是否我方内部发起"，内层一律复用结果。 */
    private static final ThreadLocal<int[]> DEPTH_974 = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[1];
        }
    };

    private static boolean internalCached() {
        Boolean v = INTERNAL_974.get();
        if (v != null) {
            return v.booleanValue();
        }
        boolean r;
        try {
            // 【修993】先走"定深 1 帧"快判：最近的真实帧就是第三方 ⇒ 直接判外部，不用收集整栈
            if (CallerGuard.immediateCallerIsOtherMod()) {
                r = false;
            } else {
                r = CallerGuard.isInternalCaller("com.terminalbane.core.BaneCore");
            }
        } catch (Throwable t) {
            r = true;
        }
        INTERNAL_974.set(Boolean.valueOf(r));
        return r;
    }

    /** 【修968】重入重试队列：被"同目标重入闸"拒掉的那一刀，等栈退干净后再补一刀。 */
    private static final java.util.concurrent.ConcurrentLinkedQueue<Entity> REENTRY_Q =
            new java.util.concurrent.ConcurrentLinkedQueue<Entity>();
    private static final java.util.Map<Entity, Long> REENTRY_AT =
            new java.util.concurrent.ConcurrentHashMap<Entity, Long>();
    /** 【修995】入队时的维度（出队重验：换维度的目标不再补刀）。 */
    /** 【修998】"移除被代理挡住"的拆支柱节流（UUID → 上次时刻）。 */
    private static final java.util.Map<java.util.UUID, Long> LAST_BOUNDARY998 =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();

    private static final java.util.Map<Entity, String> REENTRY_DIM =
            new java.util.concurrent.ConcurrentHashMap<Entity, String>();
    private static final java.util.concurrent.atomic.AtomicLong QUEUE_DROP =
            new java.util.concurrent.atomic.AtomicLong();
    private static final int REENTRY_MAX = 8;
    private static final long REENTRY_GAP_MS = 200L;
    /** 【修1051】★补刀重入闩★：drain 正在跑时，任何新的 noteReentry 一律丢弃。
     *  <p>12-01 22:23 局实证（67 秒 tick 停摆）：`drainReentry → execute → execute0`
     *  → 内部 `AbsolutePriority.strike` 又调 `execute` → 同一目标在栈内 → `noteReentry` 入队
     *  → `execute0` 返回 → finally 里 `active` 空 → 再 `drainReentry` → **队列永远非空**
     *  ⇒ `while ((t = Q.poll()) != null)` 死循环，786 次 `修447`、Server thread 永不返回、
     *  服务端 67 秒没有 tick、玩家卡在原地只能杀进程。
     *  <p>补刀过程中再次重入 = "这一刀还是递归打不死它"，再排队也只是无限重复，直接丢并记账。 */
    private static final java.util.concurrent.atomic.AtomicBoolean DRAINING =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 【修1051】单轮补刀硬上限（剩下的留到下一 tick 由 reentryTick 捞，绝不在这里自旋）。 */
    private static final int DRAIN_MAX_PER_ROUND = 8;
    /** 【修1051】单轮补刀时间预算（ms）：超了立刻收手，把控制权还给 tick。 */
    private static final long DRAIN_BUDGET_MS = 40L;
    /** 【修1051】同一目标累计补刀次数（超过就认定"递归型不死"，改走容器摘除/语义击杀）。 */
    private static final java.util.Map<Entity, Integer> REENTRY_TRIES =
            new java.util.concurrent.ConcurrentHashMap<Entity, Integer>();
    private static final int REENTRY_MAX_TRIES = 3;
    /** 【修976b】排队项寿命：超过 3 秒没被下一次攻击取走就丢（否则 Entity 强引用常驻）。 */
    private static final long REENTRY_TTL_MS = 3000L;
    /** 【修976b】最近一次攻击者：tick 尾兜底补刀时要用。 */
    private static volatile Player lastAttacker;

    private static void noteReentry(Entity t) {
        try {
            if (t == null || REENTRY_Q.size() >= REENTRY_MAX) {
                return;
            }
            // 【修1051】补刀过程中又重入 ⇒ 排队只会自喂养成死循环（12-01 22:23 局 tick 停摆根因）
            if (DRAINING.get()) {
                QUEUE_DROP.incrementAndGet();
                try {
                    GuardEvents.reportThrottled("reentrySelfFeed:" + t.getUUID(),
                            "[修1051 补刀自喂养] 补刀这一刀又被重入 ⇒ 不再排队（递归型不死，改走容器摘除/语义击杀）｜目标="
                                    + t.getName().getString());
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#471", ignored);
                }
                return;
            }
            // 【修1051】同目标累计补刀次数上限：递归型目标补 3 次仍重入 ⇒ 放弃补刀
            Integer prevTries = REENTRY_TRIES.get(t);
            int tries = prevTries == null ? 0 : prevTries.intValue();
            if (tries >= REENTRY_MAX_TRIES) {
                QUEUE_DROP.incrementAndGet();
                return;
            }
            long now = TrustedClock.monoMillis();
            Long last = REENTRY_AT.get(t);
            if (last != null && now - last.longValue() < REENTRY_GAP_MS) {
                return;   // 200ms 内不重复排队（防 A→B→A 的乒乓）
            }
            REENTRY_TRIES.put(t, Integer.valueOf(tries + 1));
            REENTRY_AT.put(t, Long.valueOf(now));
            try {
                if (t.level() != null) {
                    REENTRY_DIM.put(t, String.valueOf(t.level().dimension().location()));
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#493", ignored);
                /* 允许：取不到维度就不做维度重验 */
            }
            if (REENTRY_AT.size() > 256) {
                REENTRY_AT.clear();
                REENTRY_DIM.clear();
                REENTRY_TRIES.clear();   // 【修1051】一起清，防 Entity 强引用无限积累
            }
            REENTRY_Q.offer(t);
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#502", ignored);
            /* 允许 */
        }
    }

    private static void drainReentry(Player attacker) {
        // 【修1051】★重入闩 + 双上限★（12-01 22:23 局：这里曾把服务端 tick 卡死 67 秒）
        //   ① 已经在 drain ⇒ 直接返回（drain 内 execute 的 finally 会再次调进来）
        //   ② 单轮最多 DRAIN_MAX_PER_ROUND 个
        //   ③ 单轮最多 DRAIN_BUDGET_MS 毫秒
        //   超出的项留在队列里，由 reentryTick（tick 尾）或下一刀继续处理 —— 绝不在这里自旋。
        if (!DRAINING.compareAndSet(false, true)) {
            return;
        }
        try {
            drainReentry0(attacker);
        } catch (Throwable t) {
            SilentWatch.count("BaneCore.drainReentry", t);
        } finally {
            DRAINING.set(false);
        }
    }

    private static void drainReentry0(Player attacker) {
        Entity t;
        long now = TrustedClock.monoMillis();
        long deadline = System.nanoTime() + DRAIN_BUDGET_MS * 1_000_000L;
        int done = 0;
        while (done < DRAIN_MAX_PER_ROUND && (t = REENTRY_Q.poll()) != null) {
            done++;
            // 【修1051】出队**不删**时间戳：旧实现 `REENTRY_AT.remove(t)` 让 200ms 防乒乓永久失效
            //   （下次入队时 last==null ⇒ 不拦）⇒ 同一目标可以每轮都进队。改成保留。
            Long at = REENTRY_AT.get(t);
            String dim0 = REENTRY_DIM.remove(t);
            // 【修976b】过期项直接丢：排队超过 3 秒的目标已经不该再补刀（也可能早被别的路径处理了）
            if (at != null && now - at.longValue() > REENTRY_TTL_MS) {
                QUEUE_DROP.incrementAndGet();
                continue;
            }
            // 【修995】出队前重验（学文档的"队列执行前重新验证"）：目标已死/已离表/换维度/空 ⇒ 丢弃并记账
            try {
                if (t == null || t.level() == null || t.level().isClientSide() || t.isRemoved()
                        || !stillInLevel(t)) {
                    QUEUE_DROP.incrementAndGet();
                    continue;
                }
                if (dim0 != null) {
                    String dim1 = String.valueOf(t.level().dimension().location());
                    if (!dim0.equals(dim1)) {
                        QUEUE_DROP.incrementAndGet();
                        GuardEvents.reportThrottled("queue995dim:" + t.getUUID(),
                                "[修995 队列重验] 目标换维度 ⇒ 丢弃补刀｜" + dim0 + " → " + dim1);
                        continue;
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#557", ignored);
                /* 允许：重验失败按原路径继续（宁漏勿误伤） */
            }
            try {
                execute(t, attacker);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#562", ignored);
                /* 允许：补刀失败不影响本次调用 */
            }
            if (System.nanoTime() > deadline) {
                // 【修1051】超预算 ⇒ 立刻收手（本轮剩下的留给下一 tick）
                GuardEvents.reportThrottled("drainBudget1051",
                        "[修1051 补刀预算] 本轮已用满 " + DRAIN_BUDGET_MS
                                + "ms ⇒ 停止补刀，余下留到下一 tick｜本轮=" + done);
                break;
            }
        }
        if (!REENTRY_Q.isEmpty()) {
            GuardEvents.reportThrottled("drainLeft1051",
                    "[修1051 补刀限额] 本轮处理 " + done + " 个，队列仍有 " + REENTRY_Q.size()
                            + " 个 ⇒ 留到下一 tick（不再自旋）");
        }
    }

    /** 【修995】队列丢弃计数（出队重验拦下的：过期/已死/换维度）。 */
    public static long queueDrop() {
        return QUEUE_DROP.get();
    }

    public static String queueLine() {
        return "队列丢=" + QUEUE_DROP.get();
    }

    /** 【修976b】tick 尾兜底：没人再攻击时也要把过期排队项清掉，避免强引用残留。 */
    public static void reentryTick() {
        try {
            Player atk = lastAttacker;
            if (REENTRY_Q.isEmpty()) {
                if (!REENTRY_AT.isEmpty()) {
                    REENTRY_AT.clear();
                }
                if (!REENTRY_TRIES.isEmpty()) {
                    // 【修1051】队列空了 ⇒ 补刀次数账也归零（下一刀重新计数）
                    REENTRY_TRIES.clear();
                }
                return;
            }
            long now = TrustedClock.monoMillis();
            int n = REENTRY_Q.size();
            for (int i = 0; i < n; i++) {
                Entity t = REENTRY_Q.poll();
                if (t == null) {
                    break;
                }
                Long at = REENTRY_AT.get(t);
                if (at == null || now - at.longValue() <= REENTRY_TTL_MS) {
                    REENTRY_Q.offer(t);          // 还没过期，留在队里
                } else {
                    REENTRY_AT.remove(t);
                }
            }
            if (atk != null && !REENTRY_Q.isEmpty() && ACTIVE_TARGETS.get().isEmpty()) {
                drainReentry(atk);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#620", ignored);
            /* 允许：兜底失败不影响 tick */
        }
    }

    /** 【只排除自己】登记当前攻击目标（部件映射到本体），返回旧栈供 finally 恢复。 */
    private static AttackScope.Frame enterAttackScope(Entity target, Player attacker) {
        Entity scopeTarget = target;
        try {
            Entity rootScope = HealthOnlyAttack.rootOf(scopeTarget);
            if (rootScope != null && rootScope != scopeTarget) {
                scopeTarget = rootScope;
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#scopeRoot", ignored);
        }
        return AttackScope.enter(target, scopeTarget, attacker);
    }

    /**
     * 【20261226 · 攻击事务入口】所有剑/挥剑/链式/排队的处决都从这里进；内层递归与
     * BaneCore.execute→HealthOnlyAttack.changeHealth 共享同一个顶层事务（见 {@link ExecutionTxn}）。
     * 事务层只合并/复核/记黑匣子，不改变处决链本身；关闭 executionTxn 即完全退回旧行为。
     */
    public static boolean execute(Entity target, Player attacker) {
        if (target == null || isSelfAttack(target, attacker)) {
            return executeImpl(target, attacker);
        }
        ExecutionTxn.Scope txn = ExecutionTxn.begin(target, attacker, "execute");
        boolean ok = false;
        try {
            ok = executeImpl(target, attacker);
            return ok;
        } finally {
            if (txn != null) {
                txn.finish(ok);
            }
        }
    }

    private static boolean executeImpl(Entity target, Player attacker) {
        // 【自伤保护】攻击者本人永远不能被任何入口处决：AOE/连击/队列补刀即使漏传了真正的
        //   出手者，也不能把 Player 自己带进 AttackScope 后绕过真人保护（会摘掉 tick/chunk 表）。
        if (isSelfAttack(target, attacker)) {
            LAST_OUTCOME.set(Outcome.NO_EFFECT);
            try {
                GuardEvents.reportThrottled("execSelfGuard:" + target.getUUID(),
                        "[自伤保护] 拒绝处决攻击者本人｜目标=" + target.getName().getString()
                                + "｜attacker=" + (attacker == null ? "null" : attacker.getName().getString()));
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#selfGuard", ignored);
            }
            return false;
        }
        // 【只排除自己】用户再次显式攻击的目标：清掉历史「已抹除」缓存，让本次攻击真正重试，
        //   而不是在 executeDepth0 里按旧 ERASED 标记直接返回成功。
        try {
            if (target != null) {
                ErasedState.forget(target.getUUID());
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#scopeForget", ignored);
        }
        // 【本局修复】进处决链即视为玩家主动交战（压力层/tick 冻结此前已通过 Engagement 门槛）。
        try {
            Engagement.mark(target);
        } catch (Throwable ignored) {
            /* 允许：登记失败不影响处决 */
        }
        // 【修974b】层次计数：只有最外层那次才重算"是否我方内部发起"，内层一律复用（旧版只按 ACTIVE 是否空判，
        //   内层先进入的极端顺序会沿用上一次的旧判定）。
        int[] depth974 = DEPTH_974.get();
        depth974[0]++;
        final boolean top995 = depth974[0] == 1;
        if (top995) {
            // 【修995】顶层动作上下文：动作 ID / 触发类型 / 最终四态（只观测）
            // 【修1131】带上目标身份，并把调用方声明的来源（sword/sweep/queue/command/…）定格下来
            KillContext.begin("attack", target);
            // 【修1008】决策账本：开局一条（谁、什么类），后面每层追加
            try {
                if (target != null) {
                    DecisionLedger.note(target.getUUID(), "BEGIN", "进入处决链",
                            String.valueOf(target.getType()));
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#640", ignored);
                /* 允许：账本失败不影响处决 */
            }
            // 【修1060】对手点名：玩家实际处决谁，谁的类进对手名单（agent 修937 判定 + BlockEntity 前缀联动）
            try {
                OpponentLedger.note(target);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#646", ignored);
                /* 允许：登记失败不影响处决 */
            }
        }
        boolean ok995 = false;
        // 【修1131】进链前血量快照：出口用它区分"没打死"（NO_EFFECT）和"打死了没摘干净"（DEAD_BUT_PRESENT）。
        //   只取一次、只在顶层取，异常一律记 -1（表示"没快照到"，不参与判定）。
        final float hpBefore1131 = (top995 && target != null) ? healthSnapshot(target) : -1.0F;
        AttackScope.Frame scopePrev = enterAttackScope(target, attacker); // 【只排除自己】
        // 【修1032】战斗诊断：[攻] 顶层轨迹（内层返回 null；关闭时零开销）
        CombatDiag.Trace diagTrace = CombatDiag.beginAttack(target, attacker);
        try {
            ok995 = executeDepth0(target, attacker);
            return ok995;
        } finally {
            AttackScope.exit(scopePrev);
            if (top995) {
                try {
                    // 【修1131】先把上下文抓出来：end() 之后 current() 就是 null 了（旧代码在 end 之后
                    //   才读 policy ⇒ 日志里"原因"永远是 "-"，把拒绝理由丢了）。
                    KillContext kc1131 = KillContext.current();
                    KillOutcome o;
                    // 【2026-12-16】ERASED 必须以“真的不在了”为准：execute0 的 boolean 对 DAMAGED 也返回 true，
                    //   旧写法 `else if (ok995) ERASED` 会把只掉血/没死的攻击标成 ERASED/成功。
                    boolean goneNow = false;
                    try {
                        goneNow = target != null && confirmedGone(target);
                    } catch (Throwable tGone) {
                        SilentWatch.note("BaneCore.goneNow", tGone);
                    }
                    if (target == null) {
                        o = KillOutcome.IGNORE;
                    } else if (goneNow) {
                        o = ok995 ? KillOutcome.ERASED : KillOutcome.NORMAL_DEATH;
                    } else if (isDeadOrDying1131(target)) {
                        // 【修1131】假死：进入死亡态但还在表里 —— 本局 22 条"击杀回访=复活"就是这一类
                        o = KillOutcome.DEAD_BUT_PRESENT;
                    } else if (noEffect1131(target, hpBefore1131)) {
                        // 【修1131】血没动、也没死 ⇒ 伤害/写血全被挡（血钉三路被压回就是这种）
                        o = KillOutcome.NO_EFFECT;
                    } else if (target instanceof net.minecraft.world.entity.player.Player
                            || EntityRole.isOurs(target)
                            || ClassTwinSwap.isHusk(target)) {
                        o = KillOutcome.PROTECTED;
                    } else if (target.isRemoved()) {
                        // 【修1131】已 removed 却仍在世界实体表 ⇒ 读数自相矛盾（不能当成功，也不能当无效）
                        o = KillOutcome.INCONSISTENT;
                    } else {
                        o = KillOutcome.UNKNOWN;
                    }
                    // 【修1037】★不死实体最终结果必须以"世界身份核验"为准★：
                    //   02:28 局篡改型Boss "成功(ERASED)" 是假成功（只信 ErasedState，实体仍在世界）。
                    //   核验不过 ⇒ 当场收容；仍不过 ⇒ 把结果降级为 UNKNOWN（不写 ERASED），[攻] 行写"不通过"。
                    String worldVerify = "";
                    boolean immortalOk = true;
                    if (target != null && com.terminalbane.core.ImmortalCustody.isImmortal(target)) {
                        try {
                            boolean gone1037 = com.terminalbane.core.ImmortalCustody.verifyGone(target);
                            if (!gone1037) {
                                com.terminalbane.core.ImmortalCustody.handleNow(target);
                                gone1037 = com.terminalbane.core.ImmortalCustody.verifyGone(target);
                            }
                            immortalOk = gone1037;
                            worldVerify = gone1037 ? "｜世界身份核验=通过" : "｜世界身份核验=不通过(仍在表)";
                            if (!gone1037 && (o == KillOutcome.ERASED || o == KillOutcome.NORMAL_DEATH)) {
                                o = KillOutcome.UNKNOWN;
                                LAST_OUTCOME.set(Outcome.NO_EFFECT);
                            } else if (gone1037) {
                                // 【2026-12-16】世界身份核验通过即算抹除（目标 isRemoved() 可能被覆写恒 false）
                                o = KillOutcome.ERASED;
                            }
                        } catch (Throwable t) {
                            SilentWatch.note("BaneCore.immortalVerify1037", t);
                            immortalOk = false;
                            worldVerify = "｜世界身份核验=异常";
                        }
                    }
                    KillContext.end(o);
                    // 【修1008】四态落账：这是 /tbk why 的最后一条
                    try {
                        if (target != null) {
                            DecisionLedger.note(target.getUUID(), "END", String.valueOf(o),
                                    "ok=" + ok995 + " removed=" + target.isRemoved()
                                            + (kc1131 == null ? "" : "｜" + kc1131.describe()));
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#704", ignored);
                        /* 允许：账本失败不影响处决 */
                    }
                    // 【修1032】[攻] 一行：目标 + 真实阶段链（KillTrace 的 mark 顺序）+ 结果/卡点
                    try {
                        java.util.List<String> diagSteps = KillTrace.currentStages();
                        KillTrace.clearCurrent();
                        String policy = "-";
                        if (kc1131 != null && kc1131.policy != null) {
                            policy = kc1131.policy;
                        }
                        String act = (kc1131 == null) ? "" : ("｜动作=#" + kc1131.actionId + "/" + kc1131.trigger);
                        String diagResult;
                        String oText = outcomeText(o);
                        boolean claimedKill = ok995 && (o == KillOutcome.ERASED || o == KillOutcome.NORMAL_DEATH);
                        if (claimedKill && immortalOk) {
                            diagResult = "成功(" + oText + ")" + worldVerify + act;
                        } else if (claimedKill) {
                            diagResult = "假成功已拦截｜原判=" + oText + worldVerify + act;
                        } else if (ok995) {
                            diagResult = "链返回true但未确认离场(" + oText + ")" + worldVerify + act;
                        } else if (target == null) {
                            diagResult = "无目标" + act;
                        } else {
                            diagResult = oText + "｜removed=" + target.isRemoved()
                                    + "｜在表=" + stillInLevel(target)
                                    + worldVerify
                                    + ("-".equals(policy) ? "" : "｜原因=" + policy)
                                    + act;
                        }
                        if (diagSteps != null) {
                            CombatDiag.replaySteps(diagTrace, diagSteps);
                        }
                        CombatDiag.endAttack(diagTrace, diagResult);
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#733", ignored);
                        /* 允许：诊断失败绝不能影响处决结果 */
                    }
                } catch (Throwable ignored) {
                    KillContext.end(KillOutcome.UNKNOWN);
                }
            }
            if (--depth974[0] <= 0) {
                depth974[0] = 0;
                INTERNAL_974.remove();
            }
        }
    }

    // ================================================================== 【修1131】出口裁定辅助

    /**
     * 【修1131】进链前的血量快照。异常返回 -1（表示"没取到"，不参与 NO_EFFECT 判定）。
     *
     * <p>只读、不改状态；对手把 {@code getHealth()} 覆写成会抛/会自增的实现也不会影响处决。
     */
    private static float healthSnapshot(Entity target) {
        try {
            if (target instanceof net.minecraft.world.entity.LivingEntity le) {
                float hp = le.getHealth();
                return Float.isFinite(hp) ? hp : -1.0F;
            }
        } catch (Throwable ignored) {
            /* 允许：快照失败按"没取到"处理 */
        }
        return -1.0F;
    }

    /** 【修1131】目标是否已进入死亡态（isDeadOrDying 在对手实现里也可能抛，全部吞掉）。 */
    private static boolean isDeadOrDying1131(Entity target) {
        try {
            // 注意：isDeadOrDying() 定义在 LivingEntity 上，Entity 没有这个方法（编译期就会挂）
            return target instanceof net.minecraft.world.entity.LivingEntity le && le.isDeadOrDying();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【修1131】判定"打了但等于没打"：血量没降（或取不到/非法）且目标还活着。
     *
     * <p>阈值用 0.01 而不是 0：原版伤害有 float 累积误差，"掉了 0.004 血"实质就是没打中。
     * 只有拿到了进链前快照（≥0）才判，取不到时一律返回 false（宁可 UNKNOWN 也不假报 NO_EFFECT）。
     */
    private static boolean noEffect1131(Entity target, float hpBefore) {
        if (hpBefore < 0.0F) {
            return false;
        }
        float hpAfter = healthSnapshot(target);
        if (hpAfter < 0.0F) {
            return false;
        }
        return hpAfter >= hpBefore - 0.01F;
    }

    /**
     * 【修1140】转移除链升级：反境界拆支柱没摘掉时调用，按 L1→L7 升一级再核验。
     *
     * @return true = 阶梯走完后<b>世界身份核验</b>通过（可见表里已没有这个实例）
     */
    private static boolean ladderEscalate1140(Entity target) {
        try {
            String note = RemovalLadder.run(target);
            return note != null && confirmedGone(target);
        } catch (Throwable t) {
            SilentWatch.count("baneCore#ladder1140", t);
            return false;
        }
    }

    private static boolean executeDepth0(Entity target, Player attacker) {
        if (target == null) {
            return execute0(null, attacker);
        }
        // 【修996】已抹除 ⇒ 直接当成功返回（不再重复跑链、不再刷日志）
        // 【修1037】★不死实体不认 ErasedState★：02:28 局篡改型Boss的 "成功(ERASED)" 是假成功
        //   （只按 ErasedState 判，实体仍在世界里刷 removed-packet）。必须按对象身份核验，
        //   不通过就当场收容；收容仍不通过 ⇒ 返回 false（绝不假报）。
        try {
            if (ErasedState.isErased(target)) {
                if (com.terminalbane.core.ImmortalCustody.isImmortal(target)) {
                    boolean gone = com.terminalbane.core.ImmortalCustody.verifyGone(target);
                    if (!gone) {
                        com.terminalbane.core.ImmortalCustody.handleNow(target);
                        gone = com.terminalbane.core.ImmortalCustody.verifyGone(target);
                    }
                    if (gone) {
                        LAST_OUTCOME.set(Outcome.KILLED);
                    }
                    return gone;
                }
                LAST_OUTCOME.set(Outcome.KILLED);
                return true;
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#767", ignored);
            /* 允许 */
        }
        // 【修993】遭遇战窗口：重手段（类型清场/永久封杀/换类）靠它判"现在能不能动重手"
        try {
            com.terminalbane.core.Encounter.markHit();
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#773", ignored);
            /* 允许 */
        }
        // 【修974b】顶层进入才清缓存（内层共用同一次全栈遍历的结果）
        if (DEPTH_974.get()[0] <= 1) {
            INTERNAL_974.remove();
        }
        lastAttacker = attacker;   // 【修976b】tick 尾兜底补刀用
        java.util.Set<Entity> active = ACTIVE_TARGETS.get();
        // 【修976】本 tick 预算用完 ⇒ 后面的目标排队到下一刀（主目标不受影响：它进这里时 ACTIVE 为空）
        if (!active.isEmpty() && !budgetAvailable()) {
            BUDGET_DEFER.incrementAndGet();
            try {
                GuardEvents.reportThrottled("budget976:" + target.getUUID(),
                        "[修976 攻击预算] 本 tick 已花满 " + (BUDGET_NS / 1_000_000L)
                                + "ms ⇒ 目标排队到下一刀｜目标=" + target.getName().getString());
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#789", ignored);
                /* 允许 */
            }
            // 【修1086】排队不再是 FIFO：按威胁度进分级队列（重档 1/tick + 轻档 8/tick），
            //   由 GuardTicker 每 tick 驱动。旧 noteReentry 保留为开关关闭时的退路。
            if (BaneConfig.executionQueue) {
                ExecutionQueue.defer(target, lastAttacker);
            } else {
                noteReentry(target);
            }
            return false;
        }
        if (!active.add(target)) {
            // 【修968】★重入不再等于放弃这一刀★
            //   原实现直接 return false：对手只要在 hurt() 里反射回我们的 execute（execute→hurt→reflectKill→execute），
            //   这一刀就"被自己的递归闸吃掉"—— 日志里 某实体模组 ThirdParty / 某状态模组 / 绿虫子都吃过这一下。
            //   递归闸本身必须留（否则服务端 tick 停摆），改成：登记到重试队列，等**整条栈退干净**后再补一刀。
            try {
                GuardEvents.reportThrottled("execReentry:" + target.getUUID(),
                        "[修962 处决重入] 同一目标已在 execute 栈内 ⇒ 本次不递归（已排队，栈退出后补刀）｜目标="
                                + target.getName().getString());
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#804", ignored);
                /* 允许 */
            }
            noteReentry(target);
            return false;
        }
        long t0Budget = System.nanoTime();
        try {
            return execute0(target, attacker);
        } finally {
            budgetCharge(System.nanoTime() - t0Budget);
            active.remove(target);
            // 【修1051】目标已真移除/抹除 ⇒ 补刀次数账清零（下次复活重新给 3 次机会）
            try {
                if (target.isRemoved() || ErasedState.isErased(target)) {
                    REENTRY_TRIES.remove(target);
                    REENTRY_AT.remove(target);
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#822", ignored);
                /* 允许：清账失败不影响主链 */
            }
            if (active.isEmpty()) {
                ACTIVE_TARGETS.remove();
                // 栈已完全退出 ⇒ 此时再打不算重入
                drainReentry(attacker);
            }
        }
    }

    /**
     * 【修1033】是否"裸靶 + 我方剑"（与 修1018/修1026 同源判据：每次/最近持剑宽限内，且总开关开）。
     * 命中 ⇒ 触发处决链的我方实体硬闸，按持剑神躯走非破坏性裁定；空手返回 false（可被链打死）。
     */
    private static boolean isArmedBareTarget(Entity target) {
        try {
            if (!(target instanceof Player p)) {
                return false;
            }
            if (!FakeHolderSpawner.isOurs(target) || !FakeHolderSpawner.isBareStrict(target)) {
                return false;
            }
            return DefenseSeal.bareSwordWard()
                    && FakeHolderSwordWard.armedForBare(p, DefenseSeal.wardHoldGraceMs());
        } catch (Throwable t) {
            SilentWatch.note("BaneCore.isArmedBareTarget", t);
            return false;   // 判不了 ⇒ 保持旧行为（空手语义），绝不让"判不出来"变成打不死的靶
        }
    }

    private static boolean execute0(Entity target, Player attacker) {
        EntryProbe.enter("BaneCore.execute");
        // 【修916】★入口玩家硬闸★（纵深防御）：上游若漏了判据，这里也不会对玩家出手。
        //   两份外部审计的"唯一干净免疫路径 = 让 Boss 冒充 Player"正因为这条闸门成立；
        //   这里把它从"依赖上游"变成"入口自证"。
        try {
            if (!AttackScope.isAttackTarget(target) && target instanceof net.minecraft.world.entity.player.Player
                    && !EntityRole.isBare(target)
                    && !DefenseSeal.attackRealPlayers()
                    && !SelfKillPass.active(target)
                    && (isRealPlayer(target) || !DefenseSeal.attackFakePlayers())) {
                GuardEvents.reportThrottled("execPlayerGate:" + target.getUUID(),
                        "[修916 处决玩家闸] 拒绝处决 Player 类目标｜isBare=false｜isRealPlayer="
                                + isRealPlayer(target) + "｜attackFakePlayers="
                                + DefenseSeal.attackFakePlayers());
                LAST_OUTCOME.set(Outcome.NO_EFFECT);
                return false;
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#870", ignored);
            /* 允许：闸门自身异常不阻断旧逻辑（上游仍有一道） */
        }
        // 【修969】★我方实体硬闸★（纵深防御，排在玩家闸之后）
        //   11-27 16:17 局实证：左键手持无尽混沌剑点自家「归零兽」⇒ 走完整处决链（起钉→血归零→容器摘除）
        //   ⇒ `[修890 处决结果] handled=false｜isRemoved=true｜仍在世界=false` ⇒ 渲染不到、/say @e 搜不到、
        //   假人同理开不了背包。上游 CombatPolicy 已按"attackOwnEntities + 潜行"收紧，这里再自证一道：
        //   入口就拒，不依赖任何上游开关有没有被别的路径放宽。
        boolean ownTarget969 = false;
        try {
            // 【修1033】裸靶+我方剑＝已武装：一律按"自家实体"处理，破坏性链（写血/die/摘表/深清）
            //   必须跳过。修1018 只把死亡事件挡下，链本身仍把裸靶从实体表里摘掉 ⇒
            //   21:36 局 `entityTable=false / 真死3`（视觉上仍死、命令也搜不到）。
            //   空手裸靶**不算**自家实体（保留"空手能被链打死"的反面对照）。
            ownTarget969 = PlayerLifecyclePolicy.treatAsOwnEntity(
                    target != null && com.terminalbane.core.EntityRole.isOurs(target),
                    target != null && com.terminalbane.core.EntityRole.isBare(target),
                    target != null && isArmedBareTarget(target));
            if (ownTarget969 && !AttackScope.isAttackTarget(target) && !(DefenseSeal.attackOwnEntities()
                    && attacker != null && attacker.isShiftKeyDown())) {
                GuardEvents.reportThrottled("execOwnEntity969:" + target.getUUID(),
                        "[修969 我方实体闸] 拒绝处决自家实体｜目标=" + target.getName().getString()
                                + "｜class=" + target.getClass().getName()
                                + "｜attackOwnEntities=" + DefenseSeal.attackOwnEntities()
                                + "｜潜行=" + (attacker != null && attacker.isShiftKeyDown()));
                LAST_OUTCOME.set(Outcome.NO_EFFECT);
                return false;
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#898", ignored);
            /* 允许：闸门自身异常不阻断旧逻辑 */
        }
        // 【修1033-b · D5】自家实体（含已武装裸靶）**不进破坏链**：
        //   旧 修969b 只 gate 了 5 处，总攻/拆甲/死卡/破防/ForeignMobAdapter 等破坏段没有 gate ⇒
        //   `attackOwnEntities+潜行` 时仍会写血/die/摘表（verify-bare 报告 §2.1 实测）。
        //   这里在破坏段之前显式 no-op：不依赖任何开关、不写任何状态；要调试请用 /tbk 专用入口。
        if (ownTarget969 && !AttackScope.isAttackTarget(target)) {
            // 注：此处 KillTrace 尚未创建（在更后面），no-op 事实由下面的 GuardEvents/CombatDiag 自证。
            CombatDiag.defense(target, "(玩家左键/链入口)", "处决", "自家实体闸", true, "own-entity-noop");
            LAST_OUTCOME.set(Outcome.NO_EFFECT);
            try {
                GuardEvents.reportThrottled("execOwnNoop1033:" + target.getUUID(),
                        "[修1033] 目标是我方实体（含已武装裸靶）⇒ 不进破坏链（不写血/die/摘表）｜"
                                + target.getName().getString());
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#913", ignored);
                /* 允许 */
            }
            return false;
        }
        // 【修969b】自家实体的**非破坏性**裁定：允许进链（用户显式潜行 + 开关），但绝不写血 / 不 die / 不摘表。
        //   11-27 16:17 局实证：用无尽混沌剑砍自家归零兽 ⇒ hurt() 恒 false（伤害本来落不了地），
        //   可链里的「钉血 0 / SyncHealthPin / 血表清零 / 容器摘除」全做了 ⇒ 兽带 0 血被摘出世界，
        //   渲染不到、/say @e 搜不到。伤害可以不落地，但状态不能被我们自己写坏。
        // 【修899 · 车B/A2】先算"这个目标的读血/判死被谁覆写了"，决定后续建议路径（同类别只记一次）
        try {
            DamagePlan.begin(target, "execute");
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#925", ignored);
            /* 允许 */
        }
        // 【修904】外部模组免疫生物（某状态模组 / ds）→ 先走它们的官方断点，绕开整条无效长链。
        //   左键 / 右键范围斩 / 视线扇形 / 服务端瞄准 都是从这里进来的，所以一处接线覆盖四条路。
        try {
            boolean healthOnly = BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_CHANGE;
            if (healthOnly) {
                // 【修957】改血改为写 0：让目标走"血量归零 → 原版死亡"这条路。
                //   旧值 1.0 是为了"可见掉血但不死"；用户明确要求改血致死。
                if (!ownTarget969) {
                    ForeignMobAdapter.setHealthOnly(target, 0.0F);
                    // 【修1220 · 真值击杀】mirror-truth 改血 0 现在会真正打空真值并 unregister，
                    //   皮囊随之 removeForOwner/forceDiscard。此时目标已移除，必须在此收口：
                    //   不再走下面的 changeHealth/死亡链（否则对已移除实体重复 die/strike/起钉，且末尾
                    //   removedSkip891 会把本次成功击杀当成失败返回）。
                    try {
                        if (target.isRemoved() && !stillInLevel(target)) {
                            LAST_OUTCOME.set(Outcome.KILLED);
                            KillRecheck.after(true, target, "外部适配");
                            AttackRetry.noteSuccess(target);
                            return true;
                        }
                    } catch (Throwable ignored1220) {
                        SilentWatch.count("baneCore#1220removed", ignored1220);
                    }
                }
            } else if (ForeignMobAdapter.attemptKill(target, attacker)) {
                LAST_OUTCOME.set(Outcome.KILLED);
                try {
                    KillRecheck.after(true, target, "外部适配");
                    AttackRetry.noteSuccess(target);
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#944", ignored);
                    /* 允许 */
                }
                return true;
            }
        } catch (Throwable t904) {
            SilentWatch.note("BaneCore.adapter904", t904);
        }
        // 【修883】★入口必打★：这是判定"到底进没进 execute"的唯一硬证据。
        //   前几轮都是"入口进了但没日志"卡住 —— 那时分不清是 execute 没进，还是进了某条 return 没留痕。
        try {
            com.terminalbane.core.GuardEvents.reportThrottled(
                    "execEntry883:" + (target == null ? "null" : target.getUUID().toString()),
                    "[修883 execute 入口] 目标=" + (target == null ? "null" : target.getName().getString())
                            + "｜lcm=" + BaneConfig.leftClickMode
                            + "｜swordAttackMode=" + BaneConfig.swordAttackMode
                            + "｜combatMaster=" + BaneConfig.combatMaster
                            + "｜leftClickKill=" + BaneConfig.leftClickKill
                            + "｜mode=" + com.terminalbane.core.DefenseSeal.damageMode());
        } catch (Throwable ignored883) {
            SilentWatch.count("baneCore#963", ignored883);
            /* 允许 */
        }
        // 【修875】改血 = **死因必须是血量归零**，不是"只做写血"。
        //   所以：拆甲/死卡/破壁/真伤/写血/die 全都照做（这些是让血能降下去的手段），
        //   只是**跳过最后的"底层除名"**（那是把实体从存储里摘掉，死因就不是血了）。
        //   旧实现直接 return strikePin() 短路全链 ⇒ 连拆甲都不做，遇到有读取层护体的目标根本降不到 0。
        // 【修878】★统一到 K 界面的 leftClickMode★
        //   原来两套开关：K 界面写 leftClickMode（三态枚举）但**没人读**；APK 按钮写 swordAttackMode。
        //   两边各改各的 ⇒ K 界面切了没效果、APK 切了 K 界面不显示。现在以 leftClickMode 为准。
        BaneConfig.syncSwordMode();
        BaneConfig.LeftClickMode lcm = BaneConfig.leftClickMode;
        if (lcm == null) {
            lcm = BaneConfig.LeftClickMode.EXECUTE;
        }
        boolean healthOnlyMode = lcm == BaneConfig.LeftClickMode.HEALTH_CHANGE;
        LAST_OUTCOME.set(Outcome.NO_EFFECT);
        // 【20261224 · 统一改血】命中即同时执行：strike 全量写血 + strikePin 起钉/读锁。
        //   不再按 strike 返回值短路起钉（旧实机 iron_golem/某技能实体 只有剑 5% 伤害，就是 strike
        //   因 fields>0 返回 true 后从未起钉/读锁）。起钉后每 tick 持续写 0，读锁让 getHealth 读取归零；
        //   随后仍走完整处决链，但 healthOnlyMode 会跳过底层强摘。
        if (healthOnlyMode && !ownTarget969) {
            try {
                boolean changed = HealthOnlyAttack.changeHealth(target, attacker, "execute");
                ActionLedger.record("改血·命中即起钉",
                        "目标=" + (target == null ? "null" : target.getName().getString())
                                + " ⇒ " + (changed ? "全量写血+起钉/读锁已执行" : "改血/起钉未命中（仍走全链）"));
            } catch (Throwable t876) {
                SilentWatch.note("BaneCore.execute.pin876", t876);
            }
        }

        // 【P0-2026-10-30 实机】**零件实体先映射到本体**：
        //   多部件生物（末影龙那种 Forge PartEntity）点中的是零件，它不在 EntityLookup 里 ⇒
        //   `stillInLevel` 恒 false ⇒ `gone = removed && !stillInLevel` 恒真 ⇒ 假成功（报"已除名"本体没动），
        //   且压制名单记的是零件 UUID，本体永远不受压。必须先换成本体再走全链。
        //   ⚠ 外部大型实体（外部模组）**不是**多部件实体，见 docs/15 §九；别拿它当零件样本。
        try {
            Entity root = HealthOnlyAttack.rootOf(target);
            if (root != null && root != target) {
                EntryProbe.enter("BaneCore.execute.partRoot");
                target = root;
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1020", ignored);
            /* 允许：映射失败按原目标处理 */
        }
        LAST_OUTCOME.set(Outcome.NO_EFFECT);
        if (!CombatPolicy.mayAttack(attacker, target)) {
            // 准入不过 ⇒ 不起钉、不进链
            healthOnlyMode = false;
            // 【修891】★静默 return 是这轮查不动的根因★：CombatPolicy 有 5 条静默 DENY，
            //   以前这里只对"真玩家"留痕 ⇒ 裸靶子被静默拒绝时，日志里只有入口那一行。
            //   现在**任何**目标被拒都留一条带原因的记录。
            try {
                GuardEvents.reportThrottled(
                        "mayAttackDeny891:" + (target == null ? "null" : target.getUUID()),
                        "[修891 攻击裁决拒绝] execute 被 CombatPolicy 拒绝｜原因="
                                + CombatPolicy.explainAttackDeny(attacker, target)
                                + "｜目标=" + (target == null ? "null" : target.getName().getString())
                                + "｜class=" + (target == null ? "null" : target.getClass().getName())
                                + "｜isBare=" + FakeHolderSpawner.isBareStrict(target)
                                + "｜isOurs=" + FakeHolderSpawner.isOurs(target)
                                + "｜isRealPlayer=" + isRealPlayer(target)
                                + "｜lcm=" + BaneConfig.leftClickMode);
                ActionLedger.record("修891 攻击裁决拒绝",
                        (target == null ? "null" : target.getName().getString())
                                + " 原因=" + CombatPolicy.explainAttackDeny(attacker, target));
            } catch (Throwable ignored891) {
                SilentWatch.count("baneCore#1044", ignored891);
                /* 允许：诊断失败不影响判定 */
            }
            if (target instanceof Player && isRealPlayer(target)) {
                GuardEvents.reportThrottled("noselfharm:" + target.getUUID(),
                        "攻击裁决：拒绝处决在线真实玩家");
            }
            return false;
        }
        // 【修343-W12】①调用者来源判定：处决是攻击性 API，**只允许我方自己调**
        //   —— 防第三方 mod 直接调我方 API"借刀杀人"（此类 API 在游戏类加载器里可见）
        //
        // 【修882】★诊断★：这道闸门静默 return false，之前查不出"打不中"就卡在这。
        //   把判定结果和调用栈前几帧打出来，一眼看是"被当借刀"还是"正常放行"。
        try {
            boolean internal882 = internalCached();   // 【修974】缓存：一次调用只走一次全栈遍历
            if (!internal882) {
                StringBuilder sb882 = new StringBuilder();
                java.util.List<java.lang.StackWalker.StackFrame> fr882 = java.lang.StackWalker.getInstance(
                        java.util.EnumSet.of(java.lang.StackWalker.Option.RETAIN_CLASS_REFERENCE))
                        .walk(x -> x.limit(8).collect(java.util.stream.Collectors.toList()));
                for (java.lang.StackWalker.StackFrame f : fr882) {
                    sb882.append(f.getClassName()).append('#').append(f.getMethodName()).append(" < ");
                }
                com.terminalbane.core.GuardEvents.reportThrottled("borrowGate882:" + target.getUUID(),
                        "[修882 借刀闸门] 判定为非内部调用 ⇒ execute 静默拒绝｜目标="
                                + (target == null ? "null" : target.getName().getString())
                                + "｜lcm=" + BaneConfig.leftClickMode
                                + "｜栈=" + sb882);
                com.terminalbane.core.ActionLedger.record("修882 借刀闸门拒绝",
                        "目标=" + (target == null ? "null" : target.getName().getString())
                                + " 栈=" + sb882);
            }
        } catch (Throwable ignored882) {
            SilentWatch.count("baneCore#1077", ignored882);
            /* 允许：诊断失败不影响判定 */
        }
        if (!internalCached()) {   // 【修974】同上，读缓存
            // 【修435 · 现场定因】借刀闸门**按目标类型**细化（02:48 那局的 `mio.Wrapper` 就是死在这一步）：
            //   目标是生物/玩家 ⇒ 这才是"借刀杀人"的真风险 ⇒ 照旧拦；
            //   目标是**非生物**（经验球 / 掉落物 / 其它非 LivingEntity） ⇒ 对我们只是"清理 API" ⇒
            //   放行，但**只走清理路径**（discard + 八表摘 + 移除包 + 幽灵登记），不进入攻击链。
            if (BorrowGate.isCleanableNonLiving(target)) {
                try {
                    BorrowGate.cleanup(target);
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#1088", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
                return false;
            }
            BorrowGate.noteBlocked();
            CallerGuard.report("BaneCore.execute", "target=" + target.getClass().getName());
            return false;
        }
        boolean isPlayer = isStructuralRealPlayer(target);
        // 【修343-W12】②真玩家保护：**带连接的真玩家一律不处决**
        //   —— 防「诱导自家武器反打玩家」（对手伪造的假玩家 connection 为空 ⇒ 仍照旧处决，语义不变）
        try {
            // 【修888】★裸靶子豁免★
            //   判据是 `connection != null`，而裸靶子经 joinPlayerList 后挂着 FakeConnListener
            //   ⇒ connection != null ⇒ 被当成"带连接的真玩家"拒绝。
            //   这也是前面 isRealPlayer/CombatPolicy 全部豁免后仍然杀不死的最后一环。
            // 【修966】把 attackRealPlayers 接进这一环。
            //   修918 加了这个开关，修916 也认它，但**这条连接闸没认** ⇒ 开了开关还是被拒，
            //   日志只有一句"[修343-W12] 拒绝处决真玩家"，看起来像开关没保存。
            if (!AttackScope.isAttackTarget(target) && target instanceof net.minecraft.server.level.ServerPlayer sp343
                    && sp343.connection != null
                    && !FakeHolderSpawner.isBareStrict(sp343)
                    && !DefenseSeal.attackRealPlayers() && !SelfKillPass.active(target)) {
                GuardEvents.reportThrottled("noselfharm:" + sp343.getUUID(),
                        "[修343-W12] 拒绝处决真玩家（自家武器反打防护）：" + sp343.getName().getString());
                return false;
            }
        } catch (Throwable t) {
            SilentWatch.note("BaneCore.playerGuard", t);
        }
        // 【CR88c 评审修复】登记必须放在**调用者闸门与真玩家闸门之后**：
        //   否则第三方可借 execute() 把任意实体塞进对账表（A5 会写试探值），
        //   真玩家也可能在被拒绝前先被登记。现在只有合法内部调用、非真玩家才登记。
        try {
            if (target instanceof net.minecraft.world.entity.LivingEntity le88) {
                FieldReconcile.track(le88);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1126", ignored);
            /* 允许：登记只是观测，失败绝不能影响处决链本身 */
        }
        // 【审查 P0-3】只有"已移除**且**真的不在 level 里"才放过；半幽灵（字段 removed 但仍在 section）
        //   必须继续处理，否则剑/范围斩全部被这条早退挡住 ⇒ 永久杀不死。
        if (target.isRemoved() && !stillInLevel(target)) {
            // 【修891b】另一条静默 return：目标"已移除且真的不在 level"时直接放过。
            //   正常情况下这是对的（半幽灵继续处理），但一旦判据出错就完全无声 ⇒ 留一条记录。
            try {
                GuardEvents.reportThrottled("removedSkip891:" + target.getUUID(),
                        "[修891b 早退] 目标 isRemoved=true 且不在 level ⇒ 跳过处决"
                                + "｜目标=" + target.getName().getString());
            } catch (Throwable ignored891b) {
                SilentWatch.count("baneCore#1138", ignored891b);
                /* 允许 */
            }
            return false;
        }
        // 【P2 · 2026-10-19】结构化记录：这一刀走到哪一段、结果如何、耗时多少（失败/慢才落账）
        KillTrace trace = KillTrace.begin(target);
        trace.mark("入口");   // 【修1032】[攻] 步骤链起点
        // 【修899 · 车D/A2】★按画像"早打"★：先按目标的覆写画像选一条最可能生效的路先走，
        //   后面的常规链照旧保留当兜底（不删任何一步，避免"选了路反而更弱"）。
        //   ① 判死被覆写（血量归零也不死）⇒ 直接走"四路径重试"直杀；
        //   ② 读血被覆写（读到的数被它自己编）⇒ 先起钉（字段+属性+读取截断），让后续判定读到 0。
        try {
            // 【20261223】画像命中读血/判死覆写 ⇒ 立刻请求 agent 剥该类死亡链覆写（详见 SyncHealthPin）
            DamagePlan.Plan plan899 = DamagePlan.of(target); SyncHealthPin.maybeStripFromPlan(plan899, target);
            // 【修958】画像互斥是个洞：绿虫子/某状态模组 同时"读血覆写+判死覆写" ⇒ 两个 else-if 都不进，
            //   AbsolutePriority 与 strikePin 全被跳过。改成独立判据，两者都接上。
            // 【修961】AbsolutePriority 的“全链”会回调 execute；内层必须跳过画像直杀，否则无限递归。
            // 【修1080】画像直杀挂 atkForceDeath：它是强制死亡的替代路径（判死被覆写时直杀），
            //   旧版不认分段开关 ⇒ 单关 atkForceDeath 做对照时画像命中的目标照样被杀。
            if (!com.terminalbane.core.AbsolutePriority.active() && !healthOnlyMode
                    && BaneConfig.atkForceDeath && plan899.overridesDeath) {
                String r899 = com.terminalbane.core.AbsolutePriority.strike(target, attacker);
                trace.mark("画像直杀");
                try {
                    ActionLedger.cause("修899 画像直杀", "判死覆写", target.getName().getString() + " ⇒ " + r899);
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#1160", ignored);
                    /* 允许 */
                }
            }
            // 【修1080】画像起钉挂 atkHealthWrite：读血被覆写目标的持续钉 0 属于写血面，
            //   旧版无条件执行 ⇒ 关 atkHealthWrite 做 A/B 对照时血照样被写走（「关=血保持原样」不成立）。
            if (BaneConfig.atkHealthWrite && plan899.overridesHealth && target instanceof LivingEntity) {
                boolean pinned899 = HealthOnlyAttack.strikePin(target, attacker);
                trace.mark("画像起钉");
                try {
                    ActionLedger.cause("修899 画像起钉", "读血覆写",
                            target.getName().getString() + " ⇒ " + (pinned899 ? "已起钉" : "起钉失败"));
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#1170", ignored);
                    /* 允许 */
                }
            }
        } catch (Throwable t899) {
            SilentWatch.note("BaneCore.planFirst899", t899);
        }
        // 【A1 · 2026-10-19】同类目标连续打不死 ⇒ 下一刀先“总攻”拆基础设施，再走常规链（不加伤害，只换招）
        long preemptStartNanos = 0L;
        boolean preempted = false;
        // 【修956】改血/钉血模式不允许"预置总攻"：hardAssault 会拆回调/强摘，
        //   直接绕过下面的 healthOnlyMode 守卫（实机绿虫子 1 血仍被总攻杀死）。
        if (!healthOnlyMode && BaneConfig.preemptAssault && AttackRetry.shouldPreempt(target)) {
            preemptStartNanos = System.nanoTime();
            try {
                Suppressor.hardAssault(target);
                AttackRetry.notePreempted();
                preempted = true;
                trace.mark("预置总攻");
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1189", ignored);
                /* 允许：总攻失败不影响常规处决链 */
            }
        }

        // 【车45EI ·修599】攻击端·两段式①「拆甲」：先开窗（让目标的读取层护体在本次处决里失效），
        //   打完再走下面的压制 / 语义击杀（第二段）。窗口 6 秒，自动过期。
        try {
            com.terminalbane.core.ArmorBreak.open(target, 6000L);
            trace.mark("拆甲");
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1199", ignored);
        }
        // 【车45EM ·修602】底牌：全 bypass 伤害类型（无敌/护甲/抗性/冷却全穿透）先试一手
        try {
            if (BaneConfig.deathCard && target instanceof net.minecraft.world.entity.LivingEntity tbDC
                    && ReadyGate.lethalOk()) {   // 【审查 P1-10】DeathCard 也必须过就绪门（否则可能触发掉落表未就绪崩溃）
                com.terminalbane.core.DeathCard.strike(tbDC);
                trace.mark("死卡");
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1208", ignored);
        }

        // 0) 撤销「无敌」标记 + 剥掉一切「保命壳」（药水效果 / 伤害吸收）
        // 【修1078】分段开关：K 界面「链路与档位」可关（关=保留无敌帧/药水/吸收，供 A/B 对照）。
        if (BaneConfig.atkPeelShell) {
            try {
                target.setInvulnerable(false);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1214", ignored);
            }
            if (target instanceof LivingEntity livingShell) {
                try {
                    livingShell.removeAllEffects();
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#1219", ignored);
                }
                try {
                    livingShell.setAbsorptionAmount(0.0F);
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#1223", ignored);
                }
                stopUseBeforePeel(livingShell);   // 【20261227】使用物品中先止住，失败只留痕
            }
        } else {
            trace.mark("剥壳(关)");
        }

        // 0.5) 【第32轮修195】“自定义体系”破防：清自定义无敌墙 + 自定义血量归零（专治“打不动 / 杀不死”）
        // 【修1078】分段开关 atkWallBreak。
        if (BaneConfig.atkWallBreak) {
            try {
                CustomDefenseBreaker.strike(target);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1230", ignored);
            }
            // 【第32轮修206】外部生物模组 系“面板外血量”破防（HealthManager 表→0 + 替它触发自毁链）
            try {
                PanelHealthBreaker.strike(target);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1235", ignored);
            }
            trace.mark("破壁");
        } else {
            trace.mark("破壁(关)");
        }

        // 【修693c · A5】处决前清掉已知的 NBT 保护标记（精确键名、只对非玩家；docs/75 §5）
        try {
            NbtMarkAudit.strike(target);
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1242", ignored);
            /* 允许：标记清除失败不影响主链 */
        }

        // 1) 把「血量上限 = Infinity」这种赖皮属性压回正常值
        if (target instanceof LivingEntity living) {
            try {
                AttributeInstance maxHealth = living.getAttribute(Attributes.MAX_HEALTH);
                if (maxHealth != null) {
                    double base = maxHealth.getBaseValue();
                    if (Double.isInfinite(base) || base > 10000.0D) {
                        maxHealth.setBaseValue(200.0D);
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1256", ignored);
            }
        }

        // 1.5) 【第32轮修90】记下"旧血量"，杀完做顽固清扫（血藏在它自己字段里也一起改掉）
        float oldHp = -1.0F;
        if (target instanceof LivingEntity livingHp) {
            try {
                oldHp = TrueHealth.health(livingHp);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1265", ignored);
            }
        }

        // 2) 真伤
        // 【第32轮修85】整段击杀流程进入"放行态"：语义改写（isDeadOrDying 等）不干扰我们自己
        boolean semPrev = Suppressor.enterBypassFast();
        // 【审查修复 P0-1 · 2026-12-01】放行态必须由 finally 收口。
        //   原实现只在方法尾部（旧 1558 行）复位，而 1227/1262 两处 `return true` 会直接跳过它
        //   ⇒ 该线程（服务端主线程 / tick 线程）永久 BYPASS=1，血量闸与玩家写血守卫
        //   （LivingEntityHealthGateMixin:53/143）对所有人失效，且无自愈路径。
        //   下面把整段击杀流程纳入 try/finally：任何 return / 异常都会复位。
        //   注：大段 body 保持原缩进（不重排 300+ 行），以换取可读的 diff。
        DamageSource source;
        boolean hurt = false;
        boolean removed = false;
        boolean stillAlive = false;
        try {
        try {
            // 【修802】优先用我方声明的伤害类型（8 个 bypass 标签），拿不到才回落原版 genericKill
            DamageSource own = com.terminalbane.core.DeathCard.source(target);
            source = own != null ? own : target.damageSources().genericKill();
        } catch (Throwable t) {
            // 【CR88h】取不到伤害源就做不了真伤链，直接放弃本次处决（finally 会复位放行态）。
            return false;
        }
        try {
            // 【修1078】真伤轮分段开关：关=不打真伤，直接落到写血/die 段（对照实验用）。
            if (BaneConfig.atkTrueDamage) {
                target.invulnerableTime = 0;
                // 【修422】就绪门控：未就绪时不做致死真伤（真伤会致 die ⇒ 掉落 ⇒ LootModifierManager 未就绪崩溃）
                hurt = com.terminalbane.core.ReadyGate.lethalOk() && target.hurt(source, com.terminalbane.core.AdaptiveCombat.adaptiveDamage(target, attacker, 20000.0F));
                // 【修433 · 取长补短】手搓受伤流程兜底（通用做法 外部受伤）：
                //   hurt() 被拦/被架空时，清受伤帧 + 同步层扣血 + 行为指纹改字段，把这口血实打实扣下去
                if (com.terminalbane.core.ReadyGate.lethalOk()
                        && target instanceof net.minecraft.world.entity.LivingEntity living433) {
                    com.terminalbane.core.ForceHurt.escalate(living433, com.terminalbane.core.AdaptiveCombat.adaptiveDamage(living433, attacker, 20000.0F));
                } // 【第32轮修83】真伤 2000 → 20000（面板 1008 之上再兜一层，专治高血量/高减伤）
                // 【修737 · 通用做法：burst】伤害类型轮换：单一类型被免疫/事件取消时，
                //   换几种类型再打（每段清 invulnerableTime）。第一发仍是 genericKill，与旧行为一致。
                try {
                    if (com.terminalbane.core.ReadyGate.lethalOk()
                            && target instanceof net.minecraft.world.entity.LivingEntity livingRot) {
                        com.terminalbane.core.DamageRotation.strike(livingRot, attacker, com.terminalbane.core.AdaptiveCombat.adaptiveDamage(livingRot, attacker, 20000.0F));
                    }
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.count("BaneCore#damageRotation", t);
                }
                trace.mark("真伤");
            } else {
                trace.mark("真伤(关)");
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1312", ignored);
        }

        if (target instanceof LivingEntity attachedOwner) suppressAttachedState(attachedOwner, trace);

        // 【修974】★确认已死就收工★：原版 hurt 打死会 setRemoved ⇒ "已移除且不在世界"= 真走了。
        //   下面还有 写血/die/移除/摘表/深层清理 十几段，对这类目标全是白跑。
        if (confirmedGone(target)) {
            trace.mark("真伤后确认离场");
            try {
                KillRecheck.after(true, target, "真伤");
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1321", ignored);
                /* 允许 */
            }
            LAST_OUTCOME.set(Outcome.KILLED); AttackRetry.noteSuccess(target); return true;
        }

        // 3) 兜底写血
        // 【修1078】写血面分段开关：关=只靠真伤/die 杀（血保持原样，便于诊断"血到底被谁写走"）。
        if (BaneConfig.atkHealthWrite && target instanceof LivingEntity living) {
            try {
                if (!ownTarget969
                        && TrueHealth.health(living) > 0.0F && com.terminalbane.core.ReadyGate.lethalOk()) {
                    living.setHealth(0.0F);
                    // 【修432 · 取长补短】① 行为指纹定位"血量字段"（不点名）：写试探值 → 读 getHealth() 是否跟随
                    //   ⇒ 血藏在它自己字段 / 同步数据项里也能被写掉；② 同步层兜底：把它钉在 0（防诈尸）
                    try {
                        HealthFieldProbe.writeHealth(living, 0.0F);
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#1337", ignored);
                        /* 允许：追杀补刀失败不改主流程，下一次 tick 会再来 */
                    }
                    try {
                        SyncHealthPin.pinDead(living, 0.0F);
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#1342", ignored);
                        /* 允许：追杀补刀失败不改主流程，下一次 tick 会再来 */
                    }
                    // 【v56 · 修1131/1132 · 参考通用】写血之后再补两层"读口径"与"反解"：
                    //   ① 斜率反解：写 cur±1 探数据源→getHealth 的线性关系，反解致死值直写（治线性缩放血量）；
                    //   ② 动态代理：用 Proxy 包住血量 getter 恒返回 0，抗"每 tick 回填"。
                    //   两者都是纯 Java、无 agent 依赖；各自 try/catch，失败不影响主链。
                    try {
                        if (SlopeLethalWrite.apply(living) > 0) {
                            trace.mark("斜率反解");
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#slope", ignored);
                    }
                    try {
                        if (GetterProxyLock.apply(living) > 0) {
                            trace.mark("代理锁");
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#proxyLock", ignored);
                    }
                    // 【修1248/1251】深层改血（Var/Cap/持久 + 函数式加密血清零）
                    zeroDeepOrTheirKill(living, trace); // 【修1275/1281】函数血硬清零，清不动就借它自己的 killEntity(true)
                    trace.mark("写血");
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1347", ignored);
            }
        }

        // 【修974】写血之后同样查一次（原版 tickDeath 会自己摘除）
        if (confirmedGone(target)) {
            trace.mark("写血后确认离场");
            try {
                KillRecheck.after(true, target, "写血");
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1356", ignored);
                /* 允许 */
            }
            LAST_OUTCOME.set(Outcome.KILLED); AttackRetry.noteSuccess(target); return true;
        }

        // 3.5) 强制死亡流程（hurt 失败又还活着时，直接走 die()）
        // 【修422】就绪门控：未就绪 ⇒ 跳过 die()/forceDrops（这两步会直接触发战利品掉落）
        if (!isPlayer && target instanceof LivingEntity && !com.terminalbane.core.ReadyGate.lethalOk()) {
            com.terminalbane.core.ReadyGate.noteBlocked();
        }
        if (!isPlayer && !ownTarget969 && BaneConfig.atkForceDeath && target instanceof LivingEntity livingDie
                && com.terminalbane.core.ReadyGate.lethalOk()) {
            try {
                if (!livingDie.isDeadOrDying()) {
                    // 【第32轮修102】处决必掉：写 0 血仍读回 > 0（血表被架空）⇒ 手动补跑一遍掉落
                    //（专治「被打死却不掉东西」；正常死亡的目标不走这里，不会多掉）
                    boolean looksImmortal = false;
                    try {
                        looksImmortal = TrueHealth.health(livingDie) > 0.0F;
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#1376", ignored);
                        /* 允许：追杀补刀失败不改主流程，下一次 tick 会再来 */
                    }
                    if (looksImmortal) {
                        SwordTech.forceDrops(livingDie, attacker);
                    }
                    livingDie.die(source);
                    trace.mark("die");
                    // 【修737 · 通用做法：ForceKill】普通 die 没打死（被子类覆写成空实现）⇒
                    //   用 findSpecial 直调 LivingEntity.die 本身（invokespecial 语义，绕过覆写）。
                    if (!livingDie.isDeadOrDying()) {
                        try {
                            if (com.terminalbane.core.SpecialDie.tryDie(livingDie, source)) {
                                trace.mark("specialDie");
                            }
                        } catch (Throwable t) {
                            com.terminalbane.core.SilentWatch.count("BaneCore#specialDie", t);
                        }
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1396", ignored);
            }
        }

        // 【修982】确认离场时，顺手清"跨 jar 血条"——
        //   篡改型Boss这类目标不会走 IdTableAdapter，屏幕上那条血条（accelerator 的 BAR_DATA）
        //   就永远留着。这里是处决链里唯一"确定它已经没了"的位置。
        if (confirmedGone(target)) {
            try {
                com.terminalbane.core.ledger.IdTableAdapter.purgeGlobalRenderTables(target);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1406", ignored);
                /* 允许 */
            }
            // 【修983b】★确认离场 ⇒ 主动广播原版移除包★：对手的"移除包"可能被它自己的通道/类加载器
            //   搞成 invalid message（2026-11-28 篡改型Boss实机：客户端刷 "Received invalid message
            //   …ServerEntityRemovePacket"），我们发原版包兜底，客户端模型/判定箱才会真的消失。
            try {
                if (target.level() instanceof net.minecraft.server.level.ServerLevel sl983) {
                    com.terminalbane.core.RemovalPacket.broadcast(sl983, target);
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1416", ignored);
                /* 允许 */
            }
            // 【修983】★把目标登记进幽灵名单，客户端才有资格去清它★
            //   实机（11-27 22:0x）：篡改型Boss服务端已经被摘走，客户端模型/碰撞箱/血条全留着 ——
            //   因为 EntityPurgeClient.purgeClientGhosts 只在"名单非空"时才扫客户端实体表，
            //   而这个目标从没进过 GhostRegistry ⇒ 扫描直接 return。
            try {
                com.terminalbane.core.GhostRegistry.rememberGhost(target);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1425", ignored);
                /* 允许 */
            }
            // 【修1039】通用血条清理：确定离场 ⇒ 立即清屏幕上方残留 bar（含第三方自定义 bar）
            try {
                com.terminalbane.core.BossBarPurge.noteDead(target);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1431", ignored);
                /* 允许：血条清理失败不影响处决 */
            }
            // 【修996】状态位：后续注入/闸门直接问"这个 UUID 已抹除"，不再靠猜 isRemoved
            // 【修1037】不死实体必须世界身份核验通过后才写（否则就是给假成功发通行证）
            try {
                if (!com.terminalbane.core.ImmortalCustody.isImmortal(target)
                        || com.terminalbane.core.ImmortalCustody.verifyGone(target)) {
                    com.terminalbane.core.ErasedState.mark(target);
                } else {
                    SilentWatch.count("BaneCore.erasedDeferred1037");
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1443", ignored);
                /* 允许 */
            }
        }

        // 4) 强制移除：**先走干净路径** —— KillService（幂等 + 玩家保护 + 就绪门 + 借刀面封口 + 留痕）。
        //    本段仍是"三段式"的第①段：下面 4.5 的字段直写与第 5) 段的容器手术**必须保留** ——
        //    对手可以把 levelCallback 换成空实现（那样 setRemoved 会跑完、实体却没被摘出世界）。
        removed = false;
        scrubBooleansIfEnabled(target, isPlayer || ownTarget969);   // 【20261223】回响式全布尔清零（默认关）
        // 【修1078】强制移除分段开关：关=不摘实体存储（目标只按原版死亡流程移除；KillFinish 仍会收尾）。
        if (!isPlayer && !ownTarget969 && BaneConfig.atkForceErase) {
            try {
                // 【接手轮 · 复核修正】用 eraseAndReport：返回值 = **本次是否真的同步移除了**
                //   （erase 在非主线程会交主线程后立即返回，此刻 isRemoved() 仍是 false ⇒
                //    原来用 isRemoved() 推断会丢信号）。升级链路不依赖它（看血量/伤害）。
                removed = KillService.eraseAndReport(target, false);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1458", ignored);
            }
            // 4.5) 【修654g · 审计 K-01】**只有确认摘除后才写 removalReason**。
            //   旧实现无论 erase 成功与否都写 ⇒ isRemoved() 恒真 ⇒ 后续所有判活（KillService 幂等、
            //   Suppressor 登记、HurtLedger、GhostGate、MassKill 过滤）全部把它当"已死"跳过
            //   ⇒ 第一刀失败 = 永久打不死（半幽灵自锁）。
            //   现在：erase 报成功 **且** 世界表里已经不是它，才写字段；否则留活口给下一刀。
            boolean gone = removed && !stillInLevel(target);
            boolean goneRetry998 = false;
            if (gone) {
                try {
                    Suppressor.forceRemovedReason(target);
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#1470", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
                try {
                    Suppressor.scrubStubborn(target, oldHp);
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#1475", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
                try {
                    RemovedStateSeal.apply(target); // 【修690 A3】确认除名后补死亡态硬写
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#1480", ignored);
                    /* 允许：死亡态收尾失败不影响主链 */
                }
            } else {
                SilentWatch.count("BaneCore.halfGhost");
                trace.mark("移除未确认(留活口)");
                // 【修998 / 20261222 规则合规】移除未确认 ⇒ 不再按第三方模组拆容器/掐线程，
                //   只走通用收容/重摘路径；节流 2 秒/目标。
                try {
                    Long last = LAST_BOUNDARY998.get(target.getUUID());
                    long now998 = TrustedClock.monoMillis();
                    // 【修1037】不死对手不做 2s 节流（它们的每 tick 自愈会把窗口抢回来；收容链自身有重试上限）
                    if (last == null || now998 - last.longValue() > 2000L
                            || com.terminalbane.core.ImmortalCustody.isImmortal(target)) {
                        LAST_BOUNDARY998.put(target.getUUID(), Long.valueOf(now998));
                        GuardEvents.reportThrottled("boundaryChain998:" + target.getUUID(),
                                "[修998] 移除被拒 ⇒ 收容/重摘｜目标="
                                        + target.getName().getString()
                                        + "｜类=" + target.getClass().getSimpleName());
                        if (LAST_BOUNDARY998.size() > 256) {
                            LAST_BOUNDARY998.clear();
                        }
                        if (com.terminalbane.core.ImmortalCustody.isImmortal(target)) {
                            // 【修1037】行为判定为难杀的实体统一走收容链：
                            //   停 tick → 按对象身份逐层删键 → 直写 removalReason → **世界身份核验通过**才算摘除。
                            if (target.level() instanceof net.minecraft.server.level.ServerLevel sl1037) {
                                com.terminalbane.core.ImmortalCustody.handleNow(target);
                                boolean gone1037 = com.terminalbane.core.ImmortalCustody.verifyGone(target);   // 【修1038】快速世界核验（tick残留不算失败）
                                trace.mark(gone1037 ? "不死收容(世界核验通过)" : "不死收容未确认");
                                if (gone1037) {
                                    removed = true;
                                    goneRetry998 = true;
                                } else {
                                    // 不认假成功：让本轮结果保持 UNKNOWN，交给 [攻] 行明示"世界身份核验=不通过"
                                    SilentWatch.count("BaneCore.immortalNotGone");
                                }
                            }
                        } else {
                            if (target.level() instanceof net.minecraft.server.level.ServerLevel sl998) {
                                boolean retry998 = com.terminalbane.core.StoragePurger.purge(sl998, target);
                                if (retry998 && target.isRemoved() && !stillInLevel(target)) {
                                    trace.mark("深度重摘后摘除");
                                    removed = true;
                                    goneRetry998 = true;
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#1532", ignored);
                    /* 允许：拆支柱失败不影响主链 */
                }
                // 【修709】未确认移除 ⇒ 立刻做一次深度清理（BossEvent / 静态名单 / 同包容器）。
                //   本局实证（18:02:12）：某实体模组 ThirdParty 的代理被总攻移除后，真身仍在
                //   某实体模组ThirdPartyLevel 的静态数据表里，玩家接下来 30 秒反复砍都杀不死；
                //   旧链只在 StoragePurger 命中后才调 DeepCleanup ⇒ 这类"没有实体可摘"的目标
                //   一次深度清理都没有。DeepCleanup 自带幂等/2.5s 节流，可安全重复调用。
                try {
                    DeepCleanup.onRemoved(target);
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#1542", ignored);
                    /* 允许：深度清理失败不影响处决链 */
                }
                // 【修1140】转移除链：反境界没摘掉就升一级（L1→L7，世界身份核验）
                if (goneRetry998 || ladderEscalate1140(target)) {
                    try {
                        Suppressor.forceRemovedReason(target);
                        Suppressor.scrubStubborn(target, oldHp);
                        RemovedStateSeal.apply(target);
                        // 【修1037】不死对手：世界身份核验通过才写 ERASED（此分支 goneRetry998 已是核验结果）
                        if (!com.terminalbane.core.ImmortalCustody.isImmortal(target)
                                || com.terminalbane.core.ImmortalCustody.verifyGone(target)) {
                            ErasedState.mark(target);
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#1556", ignored);
                        /* 允许 */
                    }
                }
            }
            trace.mark("移除/除名");
        }

        // 5) 底层除名兜底（血量没被写掉 / 伤害被拦时，掏实体存储强摘）
        //
        // 【修875】改血模式**跳过这一步**：除名是把实体从存储里摘掉，死因变成"被移除"，
        //   而不是"血量归零"。跳过它，目标只能靠血 0 → 原版 deathTime → 原版移除这条正路死。
        if (healthOnlyMode) {
            ActionLedger.record("修875 改血·跳过除名",
                    "目标=" + (target == null ? "null" : target.getName().getString())
                            + "｜已走拆甲/真伤/写血，不做底层强摘");
        }
        stillAlive = false;
        if (target instanceof LivingEntity living) {
            try {
                stillAlive = TrueHealth.stillAlive(living);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1577", ignored);
            }
        }
        if (!healthOnlyMode && !isPlayer && BaneConfig.atkForceErase && (stillAlive || !hurt)) {   // 【修875】改血⇒不做底层强摘
            try {
                boolean purged = StoragePurger.purge(target.level(), target);
                // 【P0-4/P1-3】purge=true 只代表命中过容器；只有身份快照确认不在 level 才算 removed。
                // 【修952】purge 的 gone 可能是"本来就不在 level"（别维度/未加载）；
                //   必须同时确认 isRemoved()，否则会把"没摘掉"当成功。
                if (purged && target.isRemoved() && !stillInLevel(target)) {
                    removed = true;
                    DeepCleanup.onRemoved(target); // 【第32轮修97】命中处就是"底层清除"的实际发生地：立刻深度清理
                    // 【修1248】深层移除（全reason回调/callback直调/fastutil槽）
                    try { DeepRemovalCoverage.apply(target); }
                    catch (Throwable ignored) { SilentWatch.count("baneCore#deepRemove", ignored); }
                    try {
                        RemovedStateSeal.apply(target); // 【修690 A3】存储强摘成功后的死亡态硬写
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#1591", ignored);
                        /* 允许：死亡态收尾失败不影响主链 */
                    }
                    trace.mark("存储强摘");
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1596", ignored);
            }
        }
        // 5.5) 第31轮修33：**通用压制** —— 处决过的实体（按 UUID）进压制名单，
        // 若它又被加回世界 / 一直没真死 → 每 100ms 按阶梯继续处理，直到真的消失（默认 12 秒）。
        try {
            // 【修958】改血不登记压制：register 对复活型会直接 hardAssault，等于绕过"改血"。
            // 【修1078】压制登记分段开关：关=处决后不做阶梯补刀（研究"它自己会怎么复活"用）。
            // 【修1080】台账「压制」标记改为查证后记：register 是 void 且内部有多个拒绝出口
            //   （suppressKill 总闸/盟友/幽灵判据），拒绝时旧版照样记「压制」⇒ 留痕失真。
            if (!isPlayer && !healthOnlyMode && BaneConfig.atkSuppressRegister) {
                Suppressor.register(target);
                if (Suppressor.tracked(target.getUUID())) {
                    trace.mark("压制");
                }
            }
            // 【v56 · 修1133/1134】接入两项新能力（都在各自开关内、异常自吞）：
            //   · 状态机收尾：处决确认后 arm，独立计时器 N tick 后统一 KILLED 清理，治诈尸；
            //   · 持久化灭绝：类型级落盘（默认关，需显式开启），重启后仍禁该类型生成。
            if (!isPlayer && !healthOnlyMode) {
                try {
                    KillStateMachine.arm(target);
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#arm", ignored);
                }
                try {
                    ExtinctionStore.markType(target, "处决链确认");
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#extinct", ignored);
                }
                extinctSelfHealClass(target); // 【20261222 · P1-5】自愈类目标按类记灭绝
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1607", ignored);
        }
        // 【修431 · 取长补短】伤害记账：这一刀没打成（!hurt）或打完仍活着（血表被架空/被顶回）⇒ 挂账，
        // 交 HurtLedger 每 tick 补刀（前 3 次重放真伤，之后升级为硬摘）。
        // 【修1080】挂 atkLedgerOwe 总闸：旧版无开关 ⇒ 链路段全关做对照时，欠账补刀仍在链外杀敌
        //   （重放真伤+写 0 血→硬摘）——「全关」从来不是安全对照组。
        try {
            if (!healthOnlyMode && !isPlayer && BaneConfig.atkLedgerOwe && (stillAlive || !hurt)) {
                HurtLedger.owe(target, hurt ? 20000.0F : 40000.0F);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1615", ignored);
        }
        // 8.7) 【修737 · 通用做法】"删不掉还站着"的收尾三件套：
        //   零碰撞箱 → 选择器隐形 → 假死读数。
        //   只对本次处决仍活着/未确认移除的目标做；每条独立 try，失败不影响其它条。
        if (!isPlayer && target instanceof LivingEntity still && (stillAlive || !removed)) {
            try {
                com.terminalbane.core.ZeroBounds.zero(target);
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.count("BaneCore#zeroBounds", t);
            }
            try {
                com.terminalbane.core.SelectorHide.hide(target);
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.count("BaneCore#selectorHide", t);
            }
            try {
                com.terminalbane.core.FakeDeathRead.mark(still);
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.count("BaneCore#fakeDeath", t);
            }
            trace.mark("学习收尾");
        }
        // 【修275】击杀播报：被剑消灭的生物在聊天栏公告（随机概念级裁决词；事件钩+强杀链双保险）
        try {
            if (!isPlayer && removed && !stillInLevel(target)) {
                // 统一登记已确认击杀：客户端模型与 Boss 血条都可能绕过正常移除包，
                // EntityPurgeClient / BossHealthOverlay 清道夫据此按 UUID/名称收尾。
                GhostRegistry.rememberGhost(target);
                KillFeed.announce(target, attacker);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1651", ignored);
        }

        } finally {
            // 【审查修复 P0-1】唯一收口点：正常结束、1227/1262 早退、任意 Throwable 都会到这里。
            Suppressor.exitBypass(semPrev); // 【第32轮修85】击杀流程结束，恢复语义改写的正常生效
        }

        // 7) 特效
        effects(target);
        // 【修447】对手模组式收尾：体态归零 + 同 UUID/同类型全清 + 类型按住（通用做法收尾）
        try {
            com.terminalbane.core.KillFinish.finish(target);
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1664", ignored);
        }
        // 【修1059】复活粉碎登记：对手若 cancel 自己的死亡事件/原地重建，2 秒内会被周期扫描补刀。
        // 【修1080】三个前置：①respawnCrusherEnabled 关=登记端也关（旧版只挡消费端）；②改血模式不登记
        //   （与压制登记同口径）；③确认死亡/移除才登记——旧版「没杀死也登记」，扫描按类型+半径找
        //   同类活体会把旁边站着没被处决的同类误当「复活」补刀（RespawnCrusher.java 扫描判据）。
        try {
            if (!isPlayer && BaneConfig.respawnCrusherEnabled && !healthOnlyMode && (removed || !stillAlive)) {
                com.terminalbane.core.RespawnCrusher.noteKill(target);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1669", ignored);
        }
        // 【修277】光束轨迹已删（纯演出，用户点名下线）

        // 8) 击杀回血
        if (BaneConfig.lifesteal && attacker != null && (hurt || removed)) {
            try {
                attacker.setHealth(attacker.getMaxHealth());
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1677", ignored);
            }
        }
        // 【第32轮修153】风暴充能（通用做法：外部防打击实现风暴虹吸护盾；供护盾激活）
        if (BaneConfig.swordStormShield && attacker != null && (hurt || removed)) {
            try {
                SwordTech.stormChargeOnKill(attacker);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#1684", ignored);
            }
        }

        // 8.5) 不死必杀：登记追杀
        if (!isPlayer && (hurt || removed) ) {
            addPursuit(target);
        }

        // 8.6) 类型追猎：登记「该类型」
        if (!isPlayer && removed && !stillInLevel(target) && BaneConfig.typeHunt) {
            registerTypeHunt(target);
        }

        // 9) 无穷湮灭（单点处决后波及周围敌人；批量 / 连锁中不再触发）
        int chain = 0;
        if (removed && !stillInLevel(target) && !isPlayer && BaneConfig.chainKill
                && !bulk() && !Boolean.TRUE.equals(CHAIN.get())) {
            chain = chainSlay(target.level(), target, attacker);
        }
        LAST_CHAIN.set(chain);
        // 【A1 · 2026-10-21】三态记账：KILLED 才算成功；DAMAGED 也算“这一刀没杀死”，
        //   必须继续累计失败并在下一刀换招（旧版把“打伤”当成功 ⇒ 永远不触发预置总攻）。
        Outcome outcome = classify(hurt, removed);
        LAST_OUTCOME.set(outcome);
        if (outcome == Outcome.KILLED) {
            AttackRetry.noteSuccess(target);
        } else {
            AttackRetry.noteFailure(target);
        }
        if (outcome == Outcome.DAMAGED) {
            AttackRetry.noteDamaged();
        }
        // 【A1 · 2026-10-20】预置总攻的成败/耗时也要记账（连续 3 次失败 ⇒ 暂停该类 60 秒）。
        //   只有 KILLED 才算预置成功；打伤未杀 = 失败，继续换招。
        if (preempted) {
            double preemptMs = (System.nanoTime() - preemptStartNanos) / 1_000_000.0D;
            AttackRetry.notePreemptResult(target, outcome == Outcome.KILLED, preemptMs);
        }
        // 【修905】★改血升级链★：这一刀没弄死 ⇒ 先探测"写了算不算数"，再走外置账本/直杀。
        //   画像三分类（CAPPED / HIDDEN / MIRROR）由 ResistProfile 在失败时判定，不靠类名。
        // 【修938】★改血 / 钉血模式：**不允许**落到处决升级链★
        //   实机（23:23 局）：HEALTH_ONLY 打"绿虫子"，本意只是掉血，结果升级链把它换成了
        //   `TwinPathfinderMob`（还活着、血还是 200）——那既不是"改血"，也没真杀死，只是把类搞脏了。
        boolean healthOnlyMode938 = BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_CHANGE
                || BaneConfig.swordHealthOnly || BaneConfig.swordAttackMode > 0;
        if (!healthOnlyMode938 && outcome != Outcome.KILLED && target != null && !target.isRemoved()) {
            try {
                if (ResistProfile.escalate(target, attacker)) {
                    outcome = Outcome.KILLED;
                    LAST_OUTCOME.set(outcome);
                    AttackRetry.noteSuccess(target);
                }
            } catch (Throwable t905) {
                SilentWatch.note("BaneCore.resist905", t905);
            }
        }
        trace.mark("复核");   // 【修1032】[攻] 步骤链终点（结果行随顶层 execute 出口发出）
        trace.finish(hurt, removed);
        // 【修901】★回访登记收敛到 execute 出口★
        //   原来只有 BaneSwordItem 左键那条登记；右键范围斩 / 服务端瞄准 / 画像直杀都不登记
        //   ⇒ 21:58 那局 `回访=登记0`，明明杀过。《修899 车A/A3》的闭环在这里才算真正接上。
        try {
            if (!isPlayer) KillRecheck.after(outcome != Outcome.NO_EFFECT, target, "execute");
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1749", ignored);
            /* 允许 */
        }
        return outcome != Outcome.NO_EFFECT;
    }

    /** 无穷湮灭：处决一个目标后，自动波及半径内的其他敌人（最多 16 个）。 */
    private static int chainSlay(Level level, Entity origin, Player attacker) {
        int n = 0;
        try {
            CHAIN.set(Boolean.TRUE);
            double r = Math.max(1.0D, BaneConfig.chainRange);
            List<LivingEntity> around = level.getEntitiesOfClass(LivingEntity.class,
                    origin.getBoundingBox().inflate(r),
                    e -> e != attacker && e != origin && isAutoSlayable(e));
            for (LivingEntity e : around) {
                if (n >= 16) {
                    break;
                }
                try {
                    if (execute(e, attacker)) {
                        n++;
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#1772", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
            }
        } catch (Throwable ignored) {
        } finally {
            CHAIN.set(Boolean.FALSE);
        }
        return n;
    }

    /**
     * 形而上否决（右键 / 潜行连坐）。
     *
     * @param includePlayers 是否连玩家一起处决（潜行右键）
     * @return 被处决的目标数量
     */
    /**
     * 【修898】右键范围斩的目标闸：**真人一律不打**；裸靶子（测试靶）是 Player，必须放行。
     * <p>旧判据是 `!(e instanceof Player)` ⇒ 裸靶子被整类排除 ⇒ 右键永远杀不掉它。
     */
    private static boolean sweepTargetAllowed(Entity e) {
        // 【只排除自己】范围斩不再按 Player 类型排除；调用方已按对象身份跳过攻击者本人。
        return e != null;
    }

    /** 【修899 · 车B/A4】把第三方 mod 的实体排到前面（它们最可能带反制）。 */
    private static List<LivingEntity> pollutedFirst(List<LivingEntity> in) {
        try {
            if (in == null || in.size() < 2) {
                return in;
            }
            // 【修899 · 车C/C1】先按"打过我们的人"分组，再按"污染来源"分组
            List<LivingEntity> hot = new java.util.ArrayList<LivingEntity>();
            List<LivingEntity> cold = new java.util.ArrayList<LivingEntity>();
            for (LivingEntity e : in) {
                if (ThreatLedger.isThreat(e)) {
                    hot.add(e);
                }
            }
            for (LivingEntity e : in) {
                if (ThreatLedger.isThreat(e)) {
                    continue;
                }
                if (PollutionIndex.promote(e)) {
                    hot.add(e);
                } else {
                    cold.add(e);
                }
            }
            hot.addAll(cold);
            return hot;
        } catch (Throwable t) {
            SilentWatch.note("BaneCore.pollutedFirst", t);
            return in;
        }
    }

    public static int domain(Level level, Player player, boolean includePlayers) {
        if (!CallerGuard.isInternalCaller("com.terminalbane.core.BaneCore")) {
            GuardEvents.reportThrottled("domainExternalCaller", "范围攻击拒绝非本模组来源");
            return 0;
        }
        // 【审查 P1-1/P1-2】安全模式 / 客户端边界（原来 BaneSwordItem 的客户端分支会真的跑攻击链）
        if (level == null || player == null || DefenseSeal.safeMode() || DefenseSeal.labMode()
                || !BaneConfig.combatMaster || level.isClientSide()) {
            return 0; // 【P1 · 对照模式】范围处决同样不启动
        }
        int count = 0;
        BULK.set(Boolean.TRUE);
        try {
            int limit = Math.max(1, BaneConfig.sweepLimit);
            // 【2026-12-15】一次右键内按**对象身份**去重：①近扫与②远扫列表会重叠（高血/Enemy 且在近圈内），
            //   旧实现同一目标会被 execute 两次、hitBolts 劈两轮；③ 的 done 用 getId() 也挡不住
            //   被覆写的 id。这里用 IdentityHashMap 集合，全程只看对象本身。
            java.util.Set<Entity> seen = java.util.Collections.newSetFromMap(
                    new java.util.IdentityHashMap<Entity, Boolean>());

            // ① 近扫：范围内所有非玩家、非友军目标
            AABB near = player.getBoundingBox().inflate(BaneConfig.attackRange);
            List<LivingEntity> mobs = pollutedFirst(level.getEntitiesOfClass(LivingEntity.class, near,
                    e -> e != player && sweepTargetAllowed(e) && isAutoSlayable(e)));
            for (LivingEntity mob : mobs) {
                if (count >= limit) {
                    break;
                }
                if (!seen.add(mob)) {
                    continue;
                }
                if (!BaneConfig.swordHealthOnly) {
                    hitBolts(mob); // 【第32轮修136】右键处决命中 → 雷电
                    // 【修873】改血模式下**不放雷电**：雷电是真实实体，会点燃方块/伤到别的实体，
                    //   那就不是"改血"了。
                }
                // 【20261225】剑右键清场不再附带全返回；自身拦截/清除链保持纯粹。
                if (execute(mob, player)) {
                    count++;
                }
            }
            // 【修899 · 车B/A1】命中来源：近扫
            HitLedger.hit(HitLedger.Path.NEAR, count);

            // ② 远扫（强敌狙击 = 怪物 / 高血生物）
            AABB far = player.getBoundingBox().inflate(BaneConfig.specialRange);
            List<LivingEntity> special = pollutedFirst(level.getEntitiesOfClass(LivingEntity.class, far,
                    e -> e != player && sweepTargetAllowed(e) && isAutoSlayable(e)
                            && (e instanceof net.minecraft.world.entity.monster.Enemy
                            || e.getMaxHealth() >= 100.0F)));
            for (LivingEntity entity : special) {
                if (count >= limit) {
                    break;
                }
                if (!seen.add(entity)) {
                    continue;   // ① 已处理的（高血/Enemy 同时在近圈）不重复进链
                }
                if (!BaneConfig.swordHealthOnly) {
                    hitBolts(entity); // 【第32轮修136】远扫命中 → 雷电
                }
                if (execute(entity, player)) {
                    count++;
                }
            }

            // ③ 兜底全扫（【修860】不信任 AABB）
            //
            // AABB 扫描有两个可被对手利用的点：
            //   ① 插桩/覆写 `Entity.getBoundingBox()` 让它返回远离实体的盒子；
            //   ② 直接用 `setBoundingBox()` 把盒子挪走（我方 EntityBoxGuardMixin 只护自家实体）。
            // 两种都会让 `getEntitiesOfClass` 命中不到它。这里按 **position() 直线距离** 再扫一遍：
            // ServerLevel.m_8583_()（getAllEntities）遍历全量，用实体坐标算距离，完全不看包围盒。
            // 代价：每按一次右键遍历一次实体表（几十毫秒级），可接受。
            try {
                if (level instanceof net.minecraft.server.level.ServerLevel sl860) {
                    double maxR = Math.max(BaneConfig.attackRange, BaneConfig.specialRange);
                    double maxSq = maxR * maxR;
                    java.util.List<LivingEntity> extra = new java.util.ArrayList<LivingEntity>();
                    for (Entity e : sl860.getAllEntities()) {
                        if (!(e instanceof LivingEntity le860) || le860 == player
                                || !sweepTargetAllowed(le860)) {
                            continue;
                        }
                        if (!seen.add(le860)) {
                            continue;   // ①② 已经处理过的（按对象身份，不用可被覆写的 getId）
                        }
                        if (!isAutoSlayable(le860)) {
                            continue;
                        }
                        if (le860.position().distanceToSqr(player.position()) > maxSq) {
                            continue;
                        }
                        extra.add(le860);
                    }
                    extra = pollutedFirst(extra);
                    int missed = 0;
                    for (LivingEntity le860 : extra) {
                        if (count >= limit) {
                            break;
                        }
                        missed++;
                        if (!BaneConfig.swordHealthOnly) {
                            hitBolts(le860);
                        }
                        if (execute(le860, player)) {
                            count++;
                        }
                    }
                    if (missed > 0) {
                        GuardEvents.reportThrottled("domainAabbFallback",
                                "[修860 AABB兜底] 常规 AABB 扫漏 " + missed
                                        + " 个（按坐标距离补上）⇒ 目标可能改了包围盒");
                    }
                }
            } catch (Throwable t860) {
                SilentWatch.note("BaneCore.domain.aabbFallback", t860);
            }

            // ③.5）靶向·其他实体：非生物实体（铠甲架 / 画 / 矿车 / 船 / 展示框…）一并清除
            // 【修874】按用户要求：**清除非生物实体不受改血影响**（铠甲架/画/矿车照常清）。
            //   改血约束的是\“生物的血怎么死\”，不是\“地上那些摆件留不留\”。
            if (BaneConfig.attackOtherEntities) {
                java.util.List<Entity> others = new java.util.ArrayList<>();
                for (Entity e : level.getEntities(player, near,
                        x -> !(x instanceof LivingEntity)
                                && !(x instanceof net.minecraft.world.entity.item.ItemEntity)
                                && !(x instanceof net.minecraft.world.entity.ExperienceOrb))) {
                    others.add(e);
                }
                for (Entity e : others) {
                    if (count >= limit) {
                        break;
                    }
                    try {
                        e.discard();
                        StoragePurger.purge(level, e);
                        if (!stillInLevel(e)) {
                            count++;
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#1970", ignored);
                        /* 允许：追杀补刀失败不改主流程，下一次 tick 会再来 */
                    }
                }
            }

            // 潜行连坐：连玩家一起处决（【只排除自己】不为真玩家/假玩家设免打闸；近扫已包含玩家，这里只补未处理过的）
            if (includePlayers) {
                List<Player> others = level.getEntitiesOfClass(Player.class, near, p -> p != player);
                for (Player other : others) {
                    if (count >= limit) {
                        break;
                    }
                    if (!seen.add(other)) {
                        continue;
                    }
                    if (execute(other, player)) {
                        count++;
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            BULK.set(Boolean.FALSE);
        }
        return count;
    }

    // ------------------------------------------------------------------ 不死必杀（追杀补刀）

    /**
     * 【修1007】追杀窗口与上限：从「8 次 × 400ms」（≈3.2 秒就收手）改成「按时间窗 + 每 tick 都补」。
     *
     * <p>对手（万物之源 归源斩）是 30ms 级持续压制，专治"血量写回"；我们原来 400ms 一次、8 次封顶，
     * 写回只要落在缝里就判它死了然后收工。这里不再赌节奏：窗口 12 秒、每 tick 至少一次
     * （{@code EntityPurge} 在 tick 首尾各调一次 ⇒ 等效 ~25ms），全在服务端线程，
     * **不抄 30ms 跨线程直写**（那是 UB）。
     */
    private static final long PURSUIT_WINDOW_MS = 12_000L;
    /** 硬上限（≈2 分钟满速），防病态目标把 tick 拖住。 */
    private static final int PURSUIT_MAX_HITS = 1200;
    /** 【修1008】每次 tickPursuit 最多处理多少目标（首尾两次调用 ⇒ 每 tick ≤2 倍）。
     *  【20261223-6】8→2：每个目标都会跑 forceSlay（KillService+DeepCleanup+StoragePurger+PanelHealthBreaker），
     *  8 个/次×2 次/秒 叠出过 4s+ 的 EntityPurge 峰值。 */
    private static final int PURSUIT_PER_CALL = 2;
    /** 【20261223-6】tickPursuit 单次调用时间预算（ns）：超过就不再处理后面的目标（下 tick 继续）。 */
    private static final long PURSUIT_BUDGET_NS = 6_000_000L;

    /** 把目标加入追杀名单（时间窗内每 tick 补刀，直到它真正从实体表消失或窗口到期）。 */
    private static void addPursuit(Entity target) {
        try {
            if (target == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            // 状态：0=次数 1=写回次数 2=窗口截止 3=写过 0 4=只摘不伤
            PURSUIT.put(target, new long[]{0L, 0L, now + PURSUIT_WINDOW_MS, 0L, 0L});
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#2029", ignored);
        }
    }

    /** 【修1009】追杀名单大小（`/tbk state` 用）。 */
    public static int pursuitSize() {
        try {
            return PURSUIT.size();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 【修1011 性能】追杀快照缓冲（仅服务端线程，串行复用）。 */
    private static final java.util.List<java.util.Map.Entry<Entity, long[]>> PURSUIT_SNAP =
            new java.util.ArrayList<>();

    /** 追杀 tick（由服务端每 tick 调用；名单为空时零开销）。 */
    public static void tickPursuit() {
        try {
            // 【2026-10-20】安全/研究档：不追杀、不补刀（研究档要普通武器基线）。
            if (DefenseSeal.safeMode() || DefenseSeal.labMode() || !BaneConfig.combatMaster) {
                return;
            }
            if (PURSUIT.isEmpty()) {
                return;
            }
            // 【修626-BW】原为 "if (!<常量>) { … }" 的死块（常量恒真 ⇒ 永不执行），已移除
            long now = TrustedClock.monoMillis();
            // 【2026-10-20】synchronizedMap + WeakHashMap 迭代不安全（WeakHashMap 自身也会被 GC 清理）：
            //   这里先做快照，再在快照上遍历；删除走 map.remove（不在迭代器上改）。
            // 【修1011 性能】复用同一个快照缓冲：本方法只在服务端线程串行调用（tick 首/尾），
            //   不必每次 new ArrayList（原来空名单外每 tick 两次分配）。
            java.util.List<java.util.Map.Entry<Entity, long[]>> snapshot = PURSUIT_SNAP;
            synchronized (PURSUIT) {
                snapshot.clear();
                snapshot.addAll(PURSUIT.entrySet());
            }
            int budget = PURSUIT_PER_CALL;   // 【修1008】每 tick 预算：不让追杀把 tick 拖垮
            long _pDeadline = System.nanoTime() + PURSUIT_BUDGET_NS;
            for (java.util.Map.Entry<Entity, long[]> entry : snapshot) {
                if (--budget < 0 || System.nanoTime() - _pDeadline >= 0L) {
                    break;
                }
                Entity entity = entry.getKey();
                long[] state = entry.getValue();
                if (entity == null || state == null) {
                    if (entity != null) {
                        PURSUIT.remove(entity);
                    }
                    continue;
                }
                if (state.length < 5) {
                    // 旧状态（gen1007 之前入队的 {次数, 下次时间}）⇒ 直接丢，不让它按老节奏跑
                    PURSUIT.remove(entity);
                    continue;
                }
                if (now > state[2]) {
                    PURSUIT.remove(entity);
                    continue;
                }
                boolean gone;
                try {
                    gone = entity.isRemoved() && !stillInLevel(entity);
                } catch (Throwable t) {
                    gone = true;
                }
                if (gone) {
                    PURSUIT.remove(entity);
                    continue;
                }
                if (state[0] >= PURSUIT_MAX_HITS) {
                    PURSUIT.remove(entity);
                    continue;
                }
                state[0]++;
                // 【修1007】不再 400ms 一跳：每 tick（首尾两次调用 ⇒ 等效 ~25ms）都压一次
                float hp = -1.0F;
                try {
                    if (entity instanceof LivingEntity le) {
                        hp = TrueHealth.health(le);
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#2110", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
                if (state[4] != 0L) {
                    // 【修1007 升级】只摘不伤：对手把血写回来也不再陪它玩伤害层
                    try {
                        KillService.erase(entity);
                        DeepCleanup.onRemoved(entity);
                        StoragePurger.purge(entity.level(), entity);
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#2119", ignored);
                        /* 允许：追杀补刀失败不改主流程，下一次 tick 会再来 */
                    }
                    continue;
                }
                if (state[3] != 0L && hp > 0.0F) {
                    // 【修1008】三振才锁死：一次写回可能只是同步抖动，连续三次才是"它确实有写回防线"。
                    state[1]++;
                    if (state[1] >= 3L) {
                        state[4] = 1L;
                        try {
                            GuardEvents.reportThrottled("pursuitEscalate:" + entity.getUUID(),
                                    "§5[元设定权柄] §e【修1007/1008 升级】目标血量第 " + state[1] + " 次被写回 " + hp
                                            + " ⇒ 转「只摘不伤」（不再走伤害层，直接 removalReason + 摘表 + 删包）");
                            ActionLedger.record("pursuitEscalate", "第" + state[1] + "次写回⇒只摘不伤（" + entity.getUUID() + "）");
                            DecisionLedger.note(entity.getUUID(), "ERASE_ONLY", "锁死", "写回次数=" + state[1]);
                        } catch (Throwable ignored) {
                            SilentWatch.count("baneCore#2135", ignored);
                            /* 允许：追杀补刀失败不改主流程，下一次 tick 会再来 */
                        }
                    } else {
                        DecisionLedger.note(entity.getUUID(), "WRITEBACK", "第" + state[1] + "次",
                                "血量=" + hp + "（未锁死，仍走伤害层）");
                    }
                }
                try {
                    boolean slain = forceSlay(entity);
                    // 【修1011 性能】SLAY 每个目标每 tick 都写会造字符串垃圾（最坏 16 条/tick）：
                    //   只记首刀与每 20 刀，够复盘又不刷分配。
                    if (state[0] <= 1L || state[0] % 20L == 0L) {
                        DecisionLedger.note(entity.getUUID(), "SLAY", slain ? "已执行" : "未完成", "hp=" + hp);
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#2150", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
                try {
                    if (entity instanceof LivingEntity le2 && TrueHealth.health(le2) <= 0.0F) {
                        state[3] = 1L;   // 记下"我们确实把它写成 0 过"，下次读回 >0 就是写回
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#2157", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#2161", ignored);
        }
    }

    /** 强制抹除（追杀专用；静默、不依赖任何被覆盖的流程）。 */
    private static boolean forceSlay(Entity target) {
        try {
            try {
                target.setInvulnerable(false);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#2170", ignored);
            }
            // 【第32轮修195】“自定义体系”破防（追杀补刀同样拆壳）
            try {
                CustomDefenseBreaker.strike(target);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#2175", ignored);
            }
            // 【第32轮修206】外部生物模组 系“面板外血量”破防（追杀补刀同样执行）
            try {
                PanelHealthBreaker.strike(target);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#2180", ignored);
            }
            if (target instanceof LivingEntity living) {
                // 【接手轮 · 复核 P1-2】自家写血同样要开 bypass（否则被自家 LivingEntityHealthGateMixin 取消）
                boolean semPrevWrite = Suppressor.enterBypassFast();
                try {
                    // 【修1105】就绪门（修422 纪律补齐）：追杀补刀的写血 0 同样要过门
                    if (TrueHealth.health(living) > 0.0F && com.terminalbane.core.ReadyGate.lethalOk()) {
                        living.setHealth(0.0F);
                    } else if (TrueHealth.health(living) > 0.0F) {
                        com.terminalbane.core.ReadyGate.noteBlocked();
                    }
                } catch (Throwable ignored) {
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                } finally {
                    Suppressor.exitBypass(semPrevWrite);
                }
                try {
                    living.removeAllEffects();
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#2196", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
            }
            try {
                // 【接手轮】干净路径统一走 KillService（原来直调 setRemoved(KILLED)；KILLED 与 DISCARDED
                //   在 1.20.1 都是 shouldDestroy=true，且本仓库没有任何地方读 getRemovalReason()）。
                KillService.erase(target);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#2204", ignored);
            }
            try {
                DeepCleanup.onRemoved(target); // 【第32轮修97】兜底移除：顺带深度清理
                return StoragePurger.purge(target.level(), target);
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#2209", ignored);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 实体是否还在它所在维度的实体表里（按对象身份比对；服务端维度）。
     *  <p>【2026-10-20】原来遍历全维度实体做身份比对（O(N)，追杀/处决热路径调用）；
     *  改为 UUID 的 O(1) 查表 + 身份校验（同 UUID 但被换实例仍然算“不在”）。 */
    public static boolean stillInLevel(Entity entity) {
        try {
            if (!(entity.level() instanceof net.minecraft.server.level.ServerLevel serverLevel)) {
                return false;
            }
            // 【20261222 · 建议 7.1】先看直接句柄原始容器（byId/byUuid/段存储/tickList/玩家/追踪表）：
            //   对手替换 getEntities()/getAllEntities() 过滤读面时，旧路径会误报“不在”导致秒杀假成功。
            try {
                if (EntityTablePurge.directPresent(serverLevel, entity)) {
                    return true;
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#directPresent", ignored);
            }
            try {
                Entity found = serverLevel.getEntities().get(entity.getUUID());
                if (found == entity) {
                    return true;
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#2230", ignored);
                /* getUUID 可能被目标改写/抛异常，落②身份快照 */
            }
            // 【修690 A6】先看 byId 表：对手可以只过滤遍历、不删表（HiddenFilteredList / forEach 替换）
            try {
                if (IterationVisibility.tableSaysPresent(serverLevel, entity)) {
                    return true;
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#2238", ignored);
                /* 允许：对账失败落下面的遍历 */
            }
            // 对手把 getId()/getUUID() 改成随机值时，UUID 查不到；用对象身份逐项比对兜底。
            try {
                for (Entity e : serverLevel.getAllEntities()) {
                    if (e == entity) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#2248", ignored);
                /* 遍历失败交给外层 fail-closed */
            }
            return false;
        } catch (Throwable ignored) {
            return true;
        }
    }

    // ------------------------------------------------------------------ 类型追猎（复活压制）

    /** 登记「类型追猎」：记录被处决实体的类型 + 位置 + 60 秒有效期。 */
    private static void registerTypeHunt(Entity killed) {
        try {
            if (killed == null) {
                return;
            }
            String key = killed.level().dimension().location() + "|" + typeKey(killed);
            if (TYPE_HUNT.size() > 240) {
                long now = TrustedClock.monoMillis();
                TYPE_HUNT.entrySet().removeIf(e -> e.getValue() == null || e.getValue()[0] < now);
            }
            TYPE_HUNT.put(key, new long[]{TrustedClock.monoMillis() + 60_000L,
                    (long) killed.getX(), (long) killed.getY(), (long) killed.getZ()});
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#2272", ignored);
        }
    }

    /**
     * 【第32轮修113】清理「禁生成黑名单」——类型追猎名单（TYPE_HUNT，60 秒窗口）。
     * <p>被追猎拦截的类型立刻恢复正常生成；开关本身不受影响。
     *
     * @return 清理掉的条目数
     */
    public static int clearTypeHunt() {
        try {
            int n = TYPE_HUNT.size();
            TYPE_HUNT.clear();
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 类型追猎匹配（由 {@code EntityPurge.onEntityJoinLevel} 调用；命中 → 该实体不进世界）。 */
    public static boolean typeHuntMatch(Entity joined) {
        try {
            if (!BaneConfig.typeHunt) {
                return false;
            }
            if (!(joined instanceof LivingEntity) || joined instanceof Player) {
                return false;
            }
            // 【修662】盟友类型不追猎（即使旧 TYPE_HUNT 里还留有记录）
            if (AllyMods.isAllyEntity(joined)) {
                return false;
            }
            // 【第32轮修83】类型连坐优先：这个类型是我们**亲手处决过、且反复复活**的
            // ⇒ 不再受"安全放行"限制（有些"怎么都杀不死"的第三方实体恰好是 Animal / 带自定义名，
            //   会被下面的安全阀直接放行，于是它一次次被重新加回世界）
            if (Suppressor.typeBanned(joined.getClass().getName())) {
                return true;
            }
            if (!isAutoSlayable(joined)) {
                return false;
            }
            long[] state = TYPE_HUNT.get(joined.level().dimension().location() + "|" + typeKey(joined));
            if (state == null) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (now > state[0]) {
                return false;
            }
            double r = Math.max(1.0D, BaneConfig.typeHuntRadius);
            double dx = joined.getX() - state[1];
            double dy = joined.getY() - state[2];
            double dz = joined.getZ() - state[3];
            return dx * dx + dy * dy + dz * dz <= r * r;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 实体「类型键」（类名；通用，不依赖任何名单）。 */
    private static String typeKey(Entity entity) {
        try {
            return Suppressor.normType(entity.getClass().getName()); // 【第32轮修197】隐藏类 /0x → 基名
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    // ------------------------------------------------------------------ 表现 / 工具

    /**
     * 【第31轮修71】命中即劈闪电（仿 外部模组 的 {@code FoxBlade#summonLightningBolts}）。
     * <p>做法和它家一致：在目标位置召唤**真 {@code LightningBolt} 实体**（可选 {@code visualOnly}），
     * 并登记成“我方闪电” ⇒ 渲染端直接把它染成主题色（{@code ColoredBolts}）。
     * <p>数量 &gt; 1 时给每道一点随机偏移（看起来像一簇），和它家一样只做表现、不改伤害。
     */
    /** 【第31轮修73】命中闪电的日志上限（避免刷屏）。 */
    private static int hitBoltsLogged = 0;

    /** 【修310】上一道「击杀闪电」的时刻（全局节流用）。 */
    private static long lastSlayBoltMs = 0L;

    /**
     * 【修310】击杀闪电降量判据（用户反馈「击杀生物的闪电太多」）——三道客观闸门，全可配置：
     * <ol>
     *   <li><b>概率</b>：{@code slayLightningPercent}（默认 35 ⇒ 约 1/3 的击杀才劈）；</li>
     *   <li><b>时间节流</b>：{@code slayLightningMinMs}（默认 1200ms ⇒ 连杀时最多 1.2 秒一道）；</li>
     *   <li><b>附近去重</b>：目标 6 格内已有我方闪电（{@link com.terminalbane.entity.TerminalBolt}）⇒ 不再劈。</li>
     * </ol>
     * 三道都不看“生物是谁”，纯表现层降噪。
     */
    private static boolean slayAllowed(Entity target) {
        try {
            int p = Math.max(0, Math.min(100, BaneConfig.slayLightningPercent));
            if (p <= 0) {
                return false;
            }
            if (p < 100
                    && java.util.concurrent.ThreadLocalRandom.current().nextInt(100) >= p) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastSlayBoltMs < Math.max(0L, (long) BaneConfig.slayLightningMinMs)) {
                return false;
            }
            lastSlayBoltMs = now;
            if (target.level() instanceof ServerLevel srv310) {
                if (!srv310.getEntitiesOfClass(com.terminalbane.entity.TerminalBolt.class,
                        new net.minecraft.world.phys.AABB(
                                target.getX() - 6.0D, target.getY() - 6.0D, target.getZ() - 6.0D,
                                target.getX() + 6.0D, target.getY() + 6.0D, target.getZ() + 6.0D)).isEmpty()) {
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    public static void hitBolts(Entity target) {
        if (!CallerGuard.isInternalCaller("com.terminalbane.core.BaneCore")) {
            CallerGuard.report("BaneCore.hitBolts", "雷击入口拒绝非本模组来源");
            return;
        }
        hitBolts(target, null);
    }

    public static void hitBolts(Entity target, Player attacker) {
        if (!CallerGuard.isInternalCaller("com.terminalbane.core.BaneCore")) {
            CallerGuard.report("BaneCore.hitBolts", "雷击入口拒绝非本模组来源");
            return;
        }
        try {
            // 【修909→911】★改血模式一律不劈闪电★（用户要求：改血就打掉血，不要视觉噪音）
            //   放在这个**唯一入口**：左键/右键/范围斩/KillFeed/受击反制所有路径都走这里。
            //   加固：先 syncSwordMode（K界面/APK 三套键都会收敛到 leftClickMode），再判三处，
            //   避免"刚在界面切到改血、下一刀还按旧模式劈雷"的一拍延迟。
            try {
                BaneConfig.syncSwordMode();
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#2413", ignored);
                /* 允许 */
            }
            if (BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_CHANGE
                    || BaneConfig.swordHealthOnly
                    || BaneConfig.swordAttackMode > 0) {
                return;
            }
            if (target == null || !BaneConfig.hitLightning
                    || !CombatPolicy.mayAttack(attacker, target)) {
                return;
            }
            if (!(target.level() instanceof ServerLevel server)) {
                return;
            }
            // 【第32轮修136】防重复（通用做法）：目标处 2.5 格内已有我方闪电 → 本次不再劈（防"同一点连环劈"刷屏）。
            try {
                if (!server.getEntitiesOfClass(com.terminalbane.entity.TerminalBolt.class,
                        new net.minecraft.world.phys.AABB(
                                // 【修310】去重半径 2.5 → 5.0（用户反馈闪电太多：同区域不再连环劈）
                                target.getX() - 5.0D, target.getY() - 5.0D, target.getZ() - 5.0D,
                                target.getX() + 5.0D, target.getY() + 5.0D, target.getZ() + 5.0D)).isEmpty()) {
                    return;
                }
            } catch (Throwable ignored) {
                SilentWatch.count("baneCore#2438", ignored);
            }
            // 批量/连锁模式下自动降噪（否则一刀扫一片时会有几十道闪电）
            int count = bulk() || Boolean.TRUE.equals(CHAIN.get())
                    ? 1 : Math.max(1, Math.min(8, BaneConfig.hitLightningCount));
            java.util.Random rnd = new java.util.Random();
            for (int i = 0; i < count; i++) {
                // 【第31轮修74】优先用**我们自己的闪电实体**（照它家的 外部闪电实体）：
                // 它能带 useType 配色（3=彩虹），并由专属渲染器 TerminalBoltRenderer 绘制。
                net.minecraft.world.entity.LightningBolt bolt = null;
                try {
                    bolt = com.terminalbane.TerminalBaneMod.TERMINAL_BOLT.get().create(server);
                    if (bolt instanceof com.terminalbane.entity.TerminalBolt tb) {
                        tb.setUseType(BaneConfig.hitLightningUseType);
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#2453", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
                if (bolt == null) {
                    // 回退：实体类型没注册上（不该发生）⇒ 仍用原版闪电，功能不至于没
                    bolt = net.minecraft.world.entity.EntityType.LIGHTNING_BOLT.create(server);
                }
                if (bolt == null) {
                    return;
                }
                double ox = count == 1 ? 0.0D : (rnd.nextDouble() - 0.5D) * 2.6D;
                double oz = count == 1 ? 0.0D : (rnd.nextDouble() - 0.5D) * 2.6D;
                bolt.moveTo(target.getX() + ox, target.getY() - 1.0D, target.getZ() + oz); // 【第32轮修137】y-1（照外部模组）
                bolt.setVisualOnly(BaneConfig.hitLightningVisualOnly);
                server.addFreshEntity(bolt);
                try {
                    com.terminalbane.client.ColoredBolts.mark(bolt.getId());
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#2470", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
                // 【第31轮修73】留痕：方便在日志里验收（以前完全看不到有没有生效）
                if (hitBoltsLogged++ < 40) {
                    org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                            "[TerminalBane] 命中闪电：第 {} 道 @ {},{},{}（目标 {}，visualOnly={}，id={}）",
                            i + 1, (int) bolt.getX(), (int) bolt.getY(), (int) bolt.getZ(),
                            target.getName().getString(), BaneConfig.hitLightningVisualOnly, bolt.getId());
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#2481", ignored);
        }
    }

    /**
     * 表现层：音效 + 粒子 + **视觉闪电**（手动单点处决时）。
     * <p>批量 / 连锁模式下自动降噪：不劈闪电、粒子减量。
     */
    public static void effects(Entity target) {
        try {
            // 【第32轮修207】减压：同一目标 800ms 内只报一次音效/特效（右键按住会每 tick 命中）
            if (!Suppressor.rateLimit("fx:" + target.getUUID(), 800L)) {
                return;
            }
            Level level = target.level();
            level.playSound(null, target.blockPosition(), SoundEvents.BEACON_DEACTIVATE, SoundSource.MASTER, 3.0F, 0.5F);
            level.playSound(null, target.blockPosition(), SoundEvents.ENDER_DRAGON_HURT, SoundSource.MASTER, 2.0F, 0.6F);
            if (level instanceof ServerLevel server) {
                boolean quiet = bulk() || Boolean.TRUE.equals(CHAIN.get());
                // 【修310】击杀闪电降量：概率 ＋ 全局时间节流 ＋ 附近去重（用户反馈「击杀生物的闪电太多」）
                // 【修447】击杀闪电照「外部模组」形态：每次必劈 + 多道彩虹环绕（见 SlayBolts）
                if (BaneConfig.slayLightning
                        && (BaneConfig.slayLightningBurst || (!quiet && slayAllowed(target)))) {
                    try {
                        com.terminalbane.core.SlayBolts.slayBurst(server, target);
                    } catch (Throwable ignored) {
                        SilentWatch.count("baneCore#2506", ignored);
                        /* 允许：追杀补刀失败不改主流程，下一次 tick 会再来 */
                    }
                }
                // 【第32轮修106】命中碎片（通用做法：外部防打击实现体素剑的 Shard 爆散）
                try {
                    SwordTech.shardFx(server, target);
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#2513", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
                // 第31轮修32：命中粒子效果（用户要求「剑击中不再有粒子效果」→ 默认关，可在控制台打开）
                if (BaneConfig.hitParticles) {
                    server.sendParticles(ParticleTypes.FLASH,
                            target.getX(), target.getY() + 1.0D, target.getZ(), 3, 0.0D, 0.0D, 0.0D, 0.0D);
                    server.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                            target.getX(), target.getY() + 1.0D, target.getZ(),
                            quiet ? 24 : 80, 1.5D, 1.5D, 1.5D, 0.05D);
                    if (!quiet) {
                        server.sendParticles(ParticleTypes.END_ROD,
                                target.getX(), target.getY() + 0.6D, target.getZ(),
                                24, 0.8D, 0.8D, 0.8D, 0.02D);
                    }
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#2530", ignored);
        }
    }

    /**
     * 第31轮修32：**彩色闪电**。
     * <p>
     * 原版闪电只有白色；这里在目标上方 8 格拉一条**自下而上色相渐变**的 dust 粒子柱
     * （底部红 → 顶部紫），再在顶端炸开一圈彩虹，看起来就是"彩色闪电"。
     */
    private static void rainbowBolt(ServerLevel server, Entity target) {
        double x = target.getX();
        double z = target.getZ();
        double y0 = target.getY();
        int steps = 30;
        double height = 8.5D;
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            double y = y0 + t * height;
            int rgb = lightningColorAt(t);
            // 主柱：加粗的彩色粉尘（每点 6 颗，看起来才像"一根雷柱"而不是"一条线"）
            server.sendParticles(dust(rgb, 2.2F), x, y, z, 6, 0.10D, 0.10D, 0.10D, 0.0D);
            // 电流火花：原版"电火花"粒子（让整条柱有噼啪感）
            if (i % 2 == 0) {
                try {
                    server.sendParticles(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK,
                            x, y, z, 2, 0.08D, 0.08D, 0.08D, 0.0D);
                } catch (Throwable ignored) {
                    SilentWatch.count("baneCore#2557", ignored);
                    /* 允许：读血量/补刀兜底失败不抛给 tick（名单里还有别的目标） */
                }
            }
            // 每 5 步来一条小分叉（闪电不该是笔直一根）
            if (i > 3 && i % 5 == 0) {
                double ax = (java.util.concurrent.ThreadLocalRandom.current().nextDouble() - 0.5D) * 1.1D;
                double az = (java.util.concurrent.ThreadLocalRandom.current().nextDouble() - 0.5D) * 1.1D;
                server.sendParticles(dust(rgb, 1.8F), x + ax, y, z + az, 2, 0.05D, 0.05D, 0.05D, 0.0D);
            }
        }
        // 顶端：一道闪光 + 一圈同色爆开
        try {
            server.sendParticles(net.minecraft.core.particles.ParticleTypes.FLASH, x, y0 + height, z, 1,
                    0.0D, 0.0D, 0.0D, 0.0D);
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#2572", ignored);
        }
        for (int i = 0; i < 20; i++) {
            double a = i * Math.PI * 2.0D / 20.0D;
            server.sendParticles(dust(lightningColorAt(1.0D), 2.0F),
                    x + Math.cos(a) * 1.4D, y0 + height, z + Math.sin(a) * 1.4D,
                    1, 0.0D, 0.0D, 0.0D, 0.0D);
        }
    }

    /**
     * 第31轮修35：**闪电配色的"颜色"**（用户反馈"彩色闪电是指颜色"⇒ 改主题色，不再是彩虹乱配色）。
     * <p>
     * 默认 {@code CYAN_VIOLET}：青 → 紫 → 品红（不含红/绿/黄，最像"魔法闪电"）。
     */
    private static int lightningColorAt(double t) {
        try {
            switch (BaneConfig.lightningColor) {
                case VIOLET:
                    return hsbToRgb(0.80F - 0.04F * (float) t, 0.85F, 1.0F);
                case BLUE:
                    return hsbToRgb(0.60F - 0.03F * (float) t, 0.85F, 1.0F);
                case GOLD:
                    return hsbToRgb(0.13F - 0.03F * (float) t, 0.95F, 1.0F);
                case RED:
                    return hsbToRgb(0.99F, 0.90F, 1.0F);
                case RAINBOW:
                    return hsbToRgb((float) (t * 0.85D), 0.95F, 1.0F);
                case CYAN_VIOLET:
                default:
                    return hsbToRgb(0.52F + 0.32F * (float) t, 0.90F, 1.0F);
            }
        } catch (Throwable ignored) {
            return 0x66DDFF;
        }
    }

    private static net.minecraft.core.particles.DustParticleOptions dust(int rgb, float scale) {
        return new net.minecraft.core.particles.DustParticleOptions(
                new org.joml.Vector3f(((rgb >> 16) & 0xFF) / 255.0F,
                        ((rgb >> 8) & 0xFF) / 255.0F, (rgb & 0xFF) / 255.0F), scale);
    }

    /** 手写 HSB→RGB（避免引入 java.awt）。 */
    private static int hsbToRgb(float h, float s, float b) {
        h = h - (float) Math.floor(h);
        float r;
        float g;
        float bl;
        if (s <= 0.0F) {
            r = g = bl = b;
        } else {
            int i = (int) (h * 6.0F);
            float f = h * 6.0F - i;
            float p = b * (1.0F - s);
            float q = b * (1.0F - s * f);
            float t = b * (1.0F - s * (1.0F - f));
            switch (i % 6) {
                case 0 -> {
                    r = b;
                    g = t;
                    bl = p;
                }
                case 1 -> {
                    r = q;
                    g = b;
                    bl = p;
                }
                case 2 -> {
                    r = p;
                    g = b;
                    bl = t;
                }
                case 3 -> {
                    r = p;
                    g = q;
                    bl = b;
                }
                case 4 -> {
                    r = t;
                    g = p;
                    bl = b;
                }
                default -> {
                    r = b;
                    g = p;
                    bl = q;
                }
            }
        }
        return (((int) (r * 255.0F) & 0xFF) << 16) | (((int) (g * 255.0F) & 0xFF) << 8)
                | ((int) (bl * 255.0F) & 0xFF);
    }

    // ------------------------------------------------------------------ 【第32轮修189】防踢：最近被“底层清除”的实体
    private static final java.util.Map<java.util.UUID, Long> PURGED_RECENT = new java.util.concurrent.ConcurrentHashMap<>();

    /** 【第32轮修189】记录一次“底层清除”（防客户端再攻击幽灵 → 服务端踢“无效实体”）。 */
    public static void markPurged(net.minecraft.world.entity.Entity e) {
        try {
            if (e == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (PURGED_RECENT.size() > 1024) {
                PURGED_RECENT.entrySet().removeIf(en -> now - en.getValue() > 120_000L);
            }
            PURGED_RECENT.put(e.getUUID(), now);
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#2680", ignored);
        }
    }

    /** 【第32轮修189】是否“最近被清除”（保留 120 秒）。 */
    public static boolean isRecentlyPurged(net.minecraft.world.entity.Entity e) {
        try {
            if (e == null) {
                return false;
            }
            Long t = PURGED_RECENT.get(e.getUUID());
            return t != null && TrustedClock.monoMillis() - t <= 120_000L;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Component tip(String text) {
        return Component.literal(text);
    }

    /**
     * 【20261222】处决自愈/中和类目标后记入“自愈类灭绝”：
     * - 强证据（会话 selfHealing=true）⇒ 24h 自愈类灭绝（独立文件，/tbk unban 可清）；
     * - extinctionPersist=true 时同时写持久灭绝表（CLASS）。
     */
    private static void extinctSelfHealClass(net.minecraft.world.entity.Entity target) {
        try {
            if (target != null && NeutralizeSession.isClassWide(target.getClass().getName())) {
                NeutralizeSession.confirmSelfHealingClass(target);
                ExtinctionStore.markClass(target, "自愈类处决");
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#extinctClass", ignored);
        }
    }

    /** 【20261223 · 回响物语 writeBooleanFields 对等】可选：除名前把目标类继承链上的实例 boolean 全置 false（默认关）。 */
    private static void scrubBooleansIfEnabled(net.minecraft.world.entity.Entity target, boolean exempt) {
        try {
            if (exempt || target == null || !BaneConfig.scrubEntityBooleans) {
                return;
            }
            int bn = Suppressor.scrubEntityBooleans(target);
            if (bn > 0) {
                GuardEvents.reportThrottled("scrubBooleans:" + target.getUUID(),
                        "[处决·全布尔清零] 目标=" + target.getClass().getName() + "｜置false=" + bn);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#scrubBooleans", ignored);
        }
    }

    /**
     * 【20261227】处决剥壳前：目标若正在使用物品（拉弓/举盾/喝药/引导等），先 stopUsingItem 止住。
     * <p>使用态会在后续伤害/移除链里继续结算（放箭、完成使用、触发回调），处决前先停掉更干净。
     * 只在 {@code atkPeelShell} 开启时由剥壳段调用；失败只留痕，不影响主链。
     */
    private static void stopUseBeforePeel(LivingEntity living) {
        try {
            if (living.isUsingItem()) {
                living.stopUsingItem();
            }
        } catch (Throwable ignored) {
            SilentWatch.count("baneCore#1225", ignored);
        }
    }

    /** 【20261222】[攻] 聊天栏用的中文结果名（内部枚举原样保留给日志/台账）。 */
    private static String outcomeText(KillOutcome o) {
        if (o == null) {
            return "未知";
        }
        switch (o) {
            case NORMAL_DEATH: return "正常死亡";
            case ERASED: return "已抹除";
            case PROTECTED: return "受保护";
            case IGNORE: return "不适用";
            case DEAD_BUT_PRESENT: return "已死但仍在表";
            case NO_EFFECT: return "无效果";
            case INCONSISTENT: return "读数矛盾";
            case UNKNOWN:
            default: return "未确认";
        }
    }
}