package com.terminalbane.entity;

import com.terminalbane.TerminalBaneMod;
import com.terminalbane.core.KillContext; // 【修1131】出手来源标注
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity.RemovalReason;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修696】「元设定权柄 · 归零兽」——**释放者的清场生物**。
 *
 * <p>效果：每 20 tick（1 秒）对**整个维度**做一次处决式清场，杀死/移除所有生物，
 * 除了它自己、它的释放者（{@link #setOwner(Player)} / 生成时最近玩家）、真实玩家、
 * 我方实体（剑御傀儡/假玩家/其它归零兽）与盟友实体。真实玩家的排除是 AGENTS 的
 * “真玩家保护”铁律，不能被这个生物绕开。
 *
 * <p>强度不是“再写一个 setHealth(0)”，而是**复用唯一处决链** {@code BaneCore.execute}：
 * 撤无敌/破自定义血量/真伤/写血/die/KillService/存储强摘/压制名单全在里面。
 * 处决后仍未确认消失的，再补一次 {@code KillService.eraseAndReport} + {@code StoragePurger.purge}
 * + {@code Suppressor.register}；下一轮脉冲会继续处理。每轮有 25ms 时间预算与 96 目标上限，
 * 防止一次清场把服务端 tick 钉死。
 *
 * <p>释放者绑定：
 * <ul>
 *   <li>刷怪蛋生成 ⇒ 第 0 tick 找 24 格内最近玩家（就是放蛋的人）；</li>
 *   <li>命令生成 ⇒ 同上；找不到玩家就按“无主”运行（仍清场，但没有任何豁免玩家）。</li>
 * </ul>
 * 归属只存 UUID，退出重进/跨维度仍有效。
 */
public class AnnihilationBeast extends Monster {

    /** 脉冲间隔：20 tick = 1 秒。 */
    private static final int PULSE_INTERVAL = 20;
    /**
     * 每轮最多处理多少个目标（剩下的下一轮继续）。
     * <p>【审查修复 P0-4】由硬编码 96 改为读配置（默认 16）：96/秒 × 全维度 × 无总轮次上限
     * ＝ 一个大存档几秒内生物全灭，且目标无法用 /kill 回收。
     */
    private static int maxPerPulse() {
        try {
            return Math.max(1, com.terminalbane.core.BaneConfig.annihilateMaxPerPulse);
        } catch (Throwable ignored) {
            return 16;
        }
    }
    /** 每轮处理预算：25ms（超过就收手，绝不把服务端 tick 钉住）。 */
    private static final long BUDGET_NS = 25_000_000L;
    /** 【修697】每轮最多跑几次“重兜底”（erase/purge/DeepCleanup/hardAssault）；其余留到下一轮。 */
    private static final int MAX_HEAVY_PER_PULSE = 4;
    /** 首次清场延迟：给释放者/绑定逻辑留 1 秒。 */
    private static final int FIRST_PULSE_TICK = 20;
    /** 【修696b】主人伤害窗口：窗口内允许主人击杀/收尾；窗口外一切非主人伤害/移除都拦。 */
    private static final long OWNER_DAMAGE_WINDOW_MS = 5000L;

    private UUID ownerUUID;
    /** 【修697】UI 只读展示；服务端线程写，volatile 保证可见。 */
    private volatile long totalAnnihilated;
    /** 【修697】“本轮不清场”日志节流（毫秒）。 */
    private static long lastOffenseGateLogMs;
    /** 【修702】remove 取证按“客户端/服务端 + reason”分别节流；静态共用会掩盖服务端移除。 */
    private static final Map<String, Long> LAST_REMOVAL_LOG = new ConcurrentHashMap<>();
    /** 【修702】良性卸载保留注册的留痕节流。 */
    private long lastBenignLogMs;
    /** 主人最近一次伤害时刻（毫秒）；volatile：伤害判定可能在别的线程。 */
    private volatile long lastOwnerDamageMs;
    /**
     * 主人主动收尾标记：只有它能绕过 remove 守卫。
     * <p>【修709】它必须是**带令牌**的：本局 18:04:22 出现 {@code ACTIVE 移除（dismissed=true ownerWindow=false）}，
     * 但无法证明是玩家潜行右键（而不是对手反射写字段）。裸 boolean 让第三方写一次 false → true
     * 就永久退场（{@code ensurePresent} 见 dismissed 直接 return），自愈链再也不会把它拉回。
     */
    private volatile boolean dismissed;
    /** 【审查修复 P0-4】释放者连续离线 tick 数（每 20 tick 累加 20）。 */
    private int ownerAbsentTicks;
    /** 【修709】收尾令牌时刻：只有 mobInteract/dismissAll 在 5 秒内设的 dismissed 才算合法。 */
    private volatile long dismissTokenMs;
    /** 收尾令牌有效期。 */
    private static final long DISMISS_TOKEN_MS = 5000L;
    /** 【修696c】服务端在册归零兽：即使 tick 被对手摘掉，服务端 tick 也能把它们拉回来。 */
    private static final Set<AnnihilationBeast> ACTIVE = ConcurrentHashMap.newKeySet();
    /** 最近一个可信坐标（防对手把实体 teleport 到 -999 后再回插到错误段）。 */
    private double goodX;
    private double goodY;
    private double goodZ;
    private boolean goodPos;
    /** 【修723】构造期就记下的身份：外部模组/对手模组用 Unsafe 直写 uuid/type/bb 后按这套拉回。 */
    private UUID tbUuid;
    private int tbId = -1;
    private EntityType<?> tbType;
    private EntityDimensions tbDims;
    private Component tbName;
    private boolean tbCaptured;
    /** 【修723】最后一个合法坐标（客户端副本被写 NaN 时也有得回）。 */
    private double tbLastX;
    private double tbLastY;
    private double tbLastZ;
    private boolean tbHasPos;
    /** 【修727】服务端命令面/选择器是否健康；客户端锚只镜像健康的活体。 */
    private volatile boolean commandMirrorOk = true;
    /** 【修728】主维度：生成时记下；对手把 level 字段改到别的维度时按这套拉回（同实例）。 */
    private net.minecraft.resources.ResourceKey<Level> homeDim;
    /** 【修728】被改维度拉回的日志节流。 */
    private long lastHomeLogMs;
    private long lastRecoverLogMs;
    private long lastEnsureMs;
    /** 【修700】“已拉回”成功日志单独计时：不能和“检测到缺失”共用时间戳，否则永远打不出来。 */
    private long lastReadBackLogMs;
    /** 【修707】命令面不健康日志节流。 */
    private long lastCmdLogMs;
    /**
     * 【修703】**对象身份账本**：只按引用记“谁该被救”，不看 UUID/id/类名/读口。
     * <p>22:50:52 局实证：ACTIVE 保留住了，但读口（{@code level.getEntities()}）在说“不在”，
     * 再入世界又一直失败 ⇒ 需要一个不会被第三方用任何理由摘掉的候选源。只在以下时机移除：
     * 用户显式退场（dismissed）、停服、超上限淘汰。
     */
    private static final Set<AnnihilationBeast> LIVE =
            Collections.newSetFromMap(new IdentityHashMap<AnnihilationBeast, Boolean>());
    /** 账本上限（防内存泄漏）。 */
    private static final int MAX_LIVE = 64;
    /** 【修703】账本自证行节流。 */
    private static long lastLedgerLogMs;
    /** 【修704】修复窗口统计：10 秒一行汇总，别每条都 WARN（01:58 局 656 条 WARN 就是这么来的）。 */
    private static final java.util.concurrent.atomic.AtomicLong W_CLEAR_OK = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong W_CLEAR_FAIL = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong W_POS_OK = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong W_POS_FAIL = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong W_ADD_OK = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong W_ADD_FAIL = new java.util.concurrent.atomic.AtomicLong();
    /** 修复耗时（纳秒）与次数：账本行给“每次修复多少 ms”。 */
    private static final java.util.concurrent.atomic.AtomicLong REPAIR_NS = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong REPAIR_N = new java.util.concurrent.atomic.AtomicLong();
    private static volatile long lastRepairWindowMs;
    private static volatile String lastRepairDetail = "-";
    private static volatile String lastAddFailReason = "-";
    private static volatile boolean lastAddOk = true;
    private static volatile long lastAddWindowMs;
    /** 【修704】段回调检查节流（5 秒；存量修复不是每 tick 的事）。 */
    private long lastCallbackCheckMs;
    /** 【修729】未在册归零兽扫描节流（1 秒）。 */
    private static long lastSweepMs;
    /** 【修723】命令面/碰撞盒自愈检查节流（1 秒）。 */
    private long lastSurfaceCheckMs;

    public AnnihilationBeast(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        // 【修738】登记进「实体换类巡检」：对手用 klass 指针把我方兽换成空壳时，事后有人能发现（见 EntityIdentityGuard）
        com.terminalbane.core.EntityIdentityGuard.track(this, "湮灭兽");
        this.xpReward = 0;
        try {
            var max = this.getAttribute(Attributes.MAX_HEALTH);
            if (max != null) {
                max.setBaseValue(2048.0D);
                this.setHealth(2048.0F);
            } else {
                this.setHealth(this.getMaxHealth());
            }
        } catch (Throwable t) {
            TerminalBaneMod.LOGGER.warn("[归零兽] 构造期属性写值失败（已吞，避免蛋 NPE）：{}", String.valueOf(t));
        }
        this.setPersistenceRequired();
        // 【修735】第一 tick 之前也可能被写 MAX_HEALTH；构造期先登记守卫。
        try {
            com.terminalbane.core.AttributeWard.protect(this);
            // 【修969c】把血量 DataItem 登记进拦截表 —— 没有这条登记，
            //   `DataItem.setValue` 那条底层路径根本反查不到"这个槽属于归零兽"，拦不住。
            com.terminalbane.core.FakeHolderDataGuard.bind(this);
            // 【修974】登记进统一守护名单：数据写/写血/移除三面都由 DefensePolicy 一处裁决
            com.terminalbane.core.DefensePolicy.registerGuarded(this, "beast");
            com.terminalbane.core.IdentityStamp.stamp(this, "beast");   // 【修974】身份写在实体身上
        } catch (Throwable ignored) {
            /* 允许：守卫登记失败不影响实体生成 */
        }
        this.captureIdentity();
        try {
            if (level instanceof ServerLevel server) {
                this.homeDim = server.dimension();
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.homeDim", t);
        }
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 2048.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.33D)
                .add(Attributes.ATTACK_DAMAGE, 999.0D)
                .add(Attributes.ARMOR, 30.0D)
                .add(Attributes.ARMOR_TOUGHNESS, 20.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D)
                .add(Attributes.FOLLOW_RANGE, 64.0D);
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new MeleeAttackGoal(this, 1.0D, false));
        this.goalSelector.addGoal(7, new LookAtPlayerGoal(this, Player.class, 16.0F));
        this.goalSelector.addGoal(8, new RandomLookAroundGoal(this));
        // 追杀非豁免生物；真正的清场靠 tick 脉冲，不靠这条目标选择。
        this.targetSelector.addGoal(1, new NearestAttackableTargetGoal<>(
                this, LivingEntity.class, 10, false, false, this::canHunt));
    }

    private boolean canHunt(LivingEntity e) {
        // 【修697】安全模式/研究档/攻击总闸关 ⇒ 不选目标、不近战（AI 也不许绕过安全模式）。
        if (!offenseAllowed()) {
            return false;
        }
        try {
            return e != null && e != this && e.isAlive() && !isExempt(e);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修697】近战也走同一道闸：安全模式只停“我们的”动作，不该被一个新生物绕过。
     * 1.20.1 {@code Mob#doHurtTarget(Entity)} 是 public，可直接覆盖。
     */
    @Override
    public boolean doHurtTarget(Entity target) {
        if (!offenseAllowed()) {
            return false;
        }
        return super.doHurtTarget(target);
    }

    /** 【修697】进攻三闸：攻击总闸 + 安全模式 + 研究档（与 CombatPolicy 同口径）。 */
    private static boolean offenseAllowed() {
        return com.terminalbane.core.BaneConfig.combatMaster
                && !com.terminalbane.core.DefenseSeal.safeMode()
                && !com.terminalbane.core.DefenseSeal.labMode();
    }

    /** 【修697】被模式闸挡住时留一条可数的证据（30 秒节流，防刷屏）。 */
    private static void noteOffenseBlocked() {
        try {
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - lastOffenseGateLogMs < 30_000L) {
                return;
            }
            lastOffenseGateLogMs = now;
            TerminalBaneMod.LOGGER.info("[归零兽] 安全模式/研究档/攻击总闸关 ⇒ 本轮不清场（不处决、不近战）");
        } catch (Throwable ignored) {
            /* 允许：日志失败不能影响 tick */
        }
    }

    /** 豁免：自己、释放者、真实玩家、我方实体、盟友实体。 */
    private boolean isExempt(Entity e) {
        if (e == null || e == this) {
            return true;
        }
        if (ownerUUID != null && ownerUUID.equals(e.getUUID())) {
            return true;
        }
        // 【审查修复 P0-4】默认只清**敌对生物**（Enemy）：动物/村民/宠物/流浪商人一律豁免。
        //   原行为是"除玩家与我方外全清"，在整合包里等于把别人的养殖场和村民交易所一起抹掉。
        if (com.terminalbane.core.BaneConfig.annihilateHostileOnly
                && !(e instanceof net.minecraft.world.entity.monster.Enemy)) {
            return true;
        }
        try {
            if (com.terminalbane.core.BaneCore.isRealPlayer(e)) {
                return true;
            }
        } catch (Throwable ignored) {
            return true; // 判不出来就保守不杀（真玩家保护优先）
        }
        try {
            if (com.terminalbane.core.ClassOrigin.isSelfClass(e.getClass())) {
                return true;
            }
        } catch (Throwable ignored) {
            /* 允许：来源判定失败时按“不是自家”继续走后面的盟友/真实玩家判据，不在这里放行/拒绝 */
        }
        try {
            if (com.terminalbane.core.AllyMods.isAllyEntity(e)) {
                return true;
            }
        } catch (Throwable ignored) {
            /* 允许：盟友判定失败只影响“是否放过”，不影响真玩家/释放者这两道更硬的豁免 */
        }
        return false;
    }

    @Override
    public void tick() {
        // 【修696c】在册：即使 tick 被对手从 EntityTickList 摘掉，服务端 tick 也能把它拉回来。
        try {
            if (!level().isClientSide()) {
                ACTIVE.add(this);
                registerLive(this);
                if (sanePos()) {
                    goodX = getX();
                    goodY = getY();
                    goodZ = getZ();
                    goodPos = true;
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.active", t);
        }
        // 【修724】客户端副本也要做原生身份/可见性归位（服务端 tick 的那一套客户端不跑）。
        repairIdentity();
        // 【修696b】防御加固：先归位再走原版 tick，走完再归位一次（对手可能在自己的 tick 里写血/写死）。
        maintainIntegrity();
        try {
            com.terminalbane.core.CompanionAnchor.anchorTick(this);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.anchor", t);
        }
        super.tick();
        maintainIntegrity();
        try {
            if (level().isClientSide()) {
                return;
            }
            if (ownerUUID == null && (tickCount % 10) == 0) {
                bindNearestPlayer();
            }
            // 【审查修复 P0-4】释放者离线超时 ⇒ 自动退场。
            //   原行为：ownerUUID 记着但人已退 ⇒ 兽继续全维度清场，且 hurt() 恒 false、/kill 无效。
            if (ownerUUID != null && (tickCount % 20) == 0) {
                if (ownerPlayer() == null) {
                    ownerAbsentTicks += 20;
                    int limit = com.terminalbane.core.BaneConfig.annihilateOwnerTimeoutSec;
                    if (limit > 0 && ownerAbsentTicks >= limit * 20) {
                        TerminalBaneMod.LOGGER.info("[归零兽] 释放者离线超过 {} 秒 ⇒ 自动退场", limit);
                        dismissSelf();
                        return;
                    }
                } else {
                    ownerAbsentTicks = 0;
                }
            }
            if (tickCount >= FIRST_PULSE_TICK && (tickCount % PULSE_INTERVAL) == 0) {
                annihilatePulse();
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.tick", t);
        }
    }

    /**
     * 【修696b】每次 tick 归位：血量上限/当前血/死亡计时/NoAI/火焰/药水。
     * 主人伤害窗口内（5 秒）不归位，允许主人用剑击杀/收尾；窗口外任何非主人写入都会被拉回。
     */
    private void maintainIntegrity() {
        try {
            if (level().isClientSide()) {
                return;
            }
            if (!isPersistenceRequired()) {
                setPersistenceRequired();
            }
            repairIdentity();
            restoreVitals();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.integrity", t);
        }
    }

    /**
     * 【修734】**不依赖实体自己 tick 的生命值/死亡位归位**。
     *
     * <p>本局（2026-11-17 03:07 起）实证：武器把血写成 0 之后，实体被写到世界外坐标
     * ⇒ {@code canPositionTick=false} ⇒ 原版**不再调用它的 tick()**，于是
     * {@link #maintainIntegrity()} 里的回血也一起停摆：血一直是 0、选择器一直是 OUT。
     * 现在由服务端 tick 的 {@link #ensureAll()} → {@link #quickRawRepair()} 直接调用本方法，
     * 即使实体暂时不在可 tick 的区块里也能恢复。
     *
     * <p>口径不变：只写回**同一个实例**（不 new/不换 UUID），回满血/清死亡位，不伪造“没被打过”。
     */
    private void restoreVitals() {
        try {
            if (level().isClientSide()) {
                return;
            }
            float before = getHealth();
            boolean broken = before < getMaxHealth() || dead || deathTime > 0 || hurtTime > 0
                    || hurtMarked || isNoAi();
            // 【修735】先把三样“下一次移动会拖死服务端/让回血永远无效”的东西按住：
            //   ① 速度被写到百万级（travel→move→BlockCollisions 遍历爆炸）；
            //   ② MAX_HEALTH base 被写 0（setHealth 永远被 clamp 成 0，回血无效）；
            //   ③ 包围盒被写巨大（与速度同一死法；由 repairIdentity 的 boxOk 分支重建）。
            com.terminalbane.core.MotionSanity.clamp(this);
            com.terminalbane.core.AttributeWard.protect(this);
            double baseBefore = -1.0D;
            try {
                var ai = getAttribute(Attributes.MAX_HEALTH);
                baseBefore = ai == null ? -1.0D : ai.getBaseValue();
            } catch (Throwable ignored) {
                /* 允许：读不到只影响日志，下面 ensureFloor 会修 */
            }
            com.terminalbane.core.AttributeWard.ensureFloor(this, 2048.0D);
            // 【修724】不再有“主人伤害窗口”：每 tick 都归位，别给任何武器留 5 秒空档。
            com.terminalbane.core.Reentry.enter();
            try {
                var max = getAttribute(Attributes.MAX_HEALTH);
                if (max != null && max.getBaseValue() < 2048.0D) {
                    max.setBaseValue(2048.0D);
                }
                // 【修969】★回填要校验★
                //   11-27 16:17 局：修734 每 tick 都在回填，日志却是「血 0.0→0.0」——
                //   对手在 setHealth 之后立刻把 DATA_HEALTH 改回 0，一次写入赢不了它。
                //   改成同 tick 连写 3 次并逐次校验；仍是 0 就在下一条日志里明说"回填被吞"。
                if (getHealth() < getMaxHealth()) {
                    float target = getMaxHealth();
                    for (int i969 = 0; i969 < 3; i969++) {
                        setHealth(target);
                        if (getHealth() >= target - 0.01F) {
                            break;
                        }
                    }
                }
                if (dead) {
                    dead = false;
                }
                deathTime = 0;
                hurtTime = 0;
                hurtMarked = false;
                if (isNoAi()) {
                    setNoAi(false);
                }
                setRemainingFireTicks(0);
                fallDistance = 0.0F;
                removeAllEffects();
            } finally {
                com.terminalbane.core.Reentry.exit();
            }
            if (broken) {
                double baseNow = -1.0D;
                try {
                    var ai = getAttribute(Attributes.MAX_HEALTH);
                    baseNow = ai == null ? -1.0D : ai.getBaseValue();
                } catch (Throwable ignored) {
                    /* 允许：仅日志 */
                }
                com.terminalbane.core.GuardEvents.reportThrottled("beastVitals734:" + getId(),
                        "[修734 归零兽] 血/死亡位被写坏（血 " + before + "→" + getHealth()
                                + "，MAX_HEALTH base " + baseBefore + "→" + baseNow
                                + "，有效上限 " + getMaxHealth()
                                + "，dead/deathTime/hurt 已归位）⇒ 由服务端 tick 直接恢复（不依赖实体自己 tick）");
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.vitals", t);
        }
    }

    // ------------------------------------------------------------------ 【修723】身份/碰撞箱自愈

    /**
     * 【修728】主维度 ServerLevel：生成时记下的维度，不跟随对手对 {@code level} 字段的改写。
     *
     * <p>为什么必须钉住（本局 15:18 实证）：{@code /say @e} 只列**命令源所在维度**的实体。
     * 对手把实体的 level 字段改到别的维度后，我方旧逻辑 {@code srv.getLevel(server.dimension())}
     * 会“跟着搬过去”，于是命令面判据在别的维度里看它一切健康，而玩家在 overworld 里
     * 的 {@code /say @e} 永远少一只 —— 自证全绿、症状照旧。
     */
    private ServerLevel homeLevel() {
        try {
            if (homeDim == null) {
                Level lv = level();
                if (lv instanceof ServerLevel sl) {
                    homeDim = sl.dimension();
                } else {
                    return null;
                }
            }
            net.minecraft.server.MinecraftServer srv = getServer();
            return srv == null ? null : srv.getLevel(homeDim);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.homeLevel", t);
            return null;
        }
    }

    /** 账本用：主维度/当前维度（不同的那一侧就是要拉回去的证据）。 */
    private String dimLine() {
        try {
            String home = homeDim == null ? "?" : String.valueOf(homeDim.location());
            String cur = level() == null ? "?" : String.valueOf(level().dimension().location());
            return "维度=主" + home + "/现" + cur + (home.equals(cur) ? "" : "（已拉回）");
        } catch (Throwable t) {
            return "维度=?";
        }
    }

    // ------------------------------------------------------------------ 【修732】只读探针读口

    /** 【修732】只读探针用：是否还在册（ACTIVE）。 */
    public static boolean presenceRegistered(AnnihilationBeast b) {
        return b != null && ACTIVE.contains(b);
    }

    /** 【修734】只读：是否已被用户显式退场（消息选择器兜底不得把退场兽补回来）。 */
    public boolean dismissedExplicitly() {
        return dismissTrusted();
    }

    /** 【修732】只读探针用：是否还在身份账本（LIVE，按对象引用）。 */
    public static boolean presenceLedgered(AnnihilationBeast b) {
        if (b == null) {
            return false;
        }
        synchronized (LIVE) {
            return LIVE.contains(b);
        }
    }

    /** 【修732】只读探针用：构造期记下的 UUID（被对手直写后用来判“身份还在不在”）。 */
    public UUID expectedUuid() {
        return tbUuid;
    }

    /** 【修732】只读探针用：构造期记下的 id。 */
    public int expectedId() {
        return tbId;
    }

    /** 【修732】只读探针用：构造期记下的类型。 */
    public EntityType<?> expectedType() {
        return tbType;
    }

    /** 【修732】只读探针用：生成时钉死的主维度。 */
    public net.minecraft.resources.ResourceKey<Level> homeDimension() {
        return homeDim;
    }

    /** 最近一次主人对它动手距今多少毫秒；从没打过返回 MAX_VALUE。 */
    private long sinceOwnerDamageMs() {
        long now = com.terminalbane.core.TrustedClock.monoMillis();
        return lastOwnerDamageMs <= 0L ? Long.MAX_VALUE : Math.max(0L, now - lastOwnerDamageMs);
    }

    /** 【修728】客户端锚把服务端权威坐标同步进来：下一次 repairIdentity 的兜底坐标才是新的。 */
    public void syncClientPose(double x, double y, double z) {
        try {
            this.tbLastX = x;
            this.tbLastY = y;
            this.tbLastZ = z;
            this.tbHasPos = true;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.syncClientPose", t);
        }
    }

    /** 构造期/首 tick 记身份；只认字段真值，不认可能被换类压掉的 getter。 */
    private void captureIdentity() {
        try {
            UUID u = com.terminalbane.core.RawIdentity.rawUuid(this);
            EntityType<?> t = com.terminalbane.core.RawIdentity.rawType(this);
            if (u == null || t == null) {
                return;
            }
            EntityDimensions d = t.getDimensions();
            if (d == null || !Float.isFinite(d.width) || !Float.isFinite(d.height)) {
                return;
            }
            tbUuid = u;
            tbId = com.terminalbane.core.RawIdentity.rawId(this);
            tbType = t;
            tbDims = d;
            tbName = getCustomName();
            tbCaptured = true;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.captureIdentity", t);
        }
    }

    /**
     * 【修723】把被直写的 UUID/类型/id/坐标/包围盒按构造期账本拉回。
     *
     * <p>外部模组 1.6.0 的 {@code reconcile} 写随机 uuid、{@code graftType} 把 type 写成 PIG、
     * {@code hideVanilla} 清 customName/隐身/静默；这些都不经过方法闸。这里每 tick 只做
     * “和账本不一样才写”，写后由 {@link com.terminalbane.core.RawEntity} 读回自证。
     * 同一实例，不 new、不换 UUID。
     */
    private void repairIdentity() {
        try {
            if (!tbCaptured) {
                captureIdentity();
            }
            if (!tbCaptured) {
                return;
            }
            double[] actual = com.terminalbane.core.RawEntity.pos(this);
            boolean posBad = actual == null
                    || !com.terminalbane.core.RawEntity.posFinite(actual[0], actual[1], actual[2]);
            double[] p = actual;
            if (posBad) {
                p = null;
                if (level() instanceof ServerLevel server) {
                    p = fallbackPos(server);
                }
                if (p == null && tbHasPos) {
                    p = new double[]{tbLastX, tbLastY, tbLastZ};
                }
                if (p == null) {
                    return;
                }
            }
            boolean identity = com.terminalbane.core.RawIdentity.identityOk(this, tbUuid, tbId, tbType);
            // 【修728】坐标被写到 -999/NaN 时，身份可能没变 ⇒ 旧代码只看 identity/box，永远不写回坐标。
            if (!identity || posBad) {
                com.terminalbane.core.RawIdentity.restoreIdentity(this, tbUuid, tbId, tbType, p[0], p[1], p[2]);
            } else if (!com.terminalbane.core.RawIdentity.boxOk(this)) {
                com.terminalbane.core.RawIdentity.restoreBox(this, tbDims, p[0], p[1], p[2]);
            }
            // 【修724】可见性/静默/名字的写回也标成“我方修复”：SynchedEntityData 闸会放行 Reentry。
            com.terminalbane.core.Reentry.enter();
            try {
                if (isInvisible()) {
                    setInvisible(false);
                }
                if (isSilent()) {
                    setSilent(false);
                }
                if (tbName != null && getCustomName() == null) {
                    setCustomName(tbName);
                }
            } finally {
                com.terminalbane.core.Reentry.exit();
            }
            double[] q = com.terminalbane.core.RawEntity.pos(this);
            if (q != null && com.terminalbane.core.RawEntity.posFinite(q[0], q[1], q[2])) {
                tbLastX = q[0];
                tbLastY = q[1];
                tbLastZ = q[2];
                tbHasPos = true;
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.repairIdentity", t);
        }
    }

    /** 这次伤害/移除是不是主人发起的（主人=释放者 UUID）。 */
    public boolean ownerSource(DamageSource source) {
        try {
            if (source == null) {
                return false;
            }
            // 【修699】第三方武器/死亡物品会把自己的伤害记到 owner 头上；只看 DamageSource
            //   的 entity/directEntity 会把“对手模组借主人名义”当成主人自己打的。调用栈里有第三方 ⇒ 不是主人。
            if (thirdPartyCaller()) {
                return false;
            }
            Player owner = ownerPlayer();
            if (owner == null) {
                return false;
            }
            return source.getEntity() == owner || source.getDirectEntity() == owner;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修699】调用栈里是否有第三方（对手模组/其它 mod）。只用于“归属判定”，不改变普通免伤。 */
    private static boolean thirdPartyCaller() {
        try {
            return com.terminalbane.core.BaneModRegistry.fromThirdParty(
                    com.terminalbane.core.BaneModRegistry.snapshotStack());
        } catch (Throwable t) {
            return false;
        }
    }

    private void markOwnerHit() {
        lastOwnerDamageMs = com.terminalbane.core.TrustedClock.monoMillis();
    }

    /** 【修709】合法收尾 = dismissed 且令牌未过期（只有 mobInteract/dismissAll 能发令牌）。 */
    private boolean dismissTrusted() {
        return dismissed
                && com.terminalbane.core.TrustedClock.monoMillis() - dismissTokenMs <= DISMISS_TOKEN_MS;
    }

    /** 【修724】给 BeastWard/混合器读的公开收尾判据（反射调用，避免 core 依赖 entity）。 */
    public boolean isDismissTrusted() {
        return dismissTrusted();
    }

    /**
     * 【修709】发现 {@code dismissed=true} 但没有新鲜令牌 ⇒ 判定为第三方直写字段，
     * 立刻重置并留证。绝不让一次"伪造 dismissed"变成永久退场。
     */
    private void suspectDismiss(String where) {
        try {
            if (!dismissed || dismissTrusted()) {
                return;
            }
            dismissed = false;
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - LAST_DISMISS_SUSPECT_MS.get() >= 3000L) {
                LAST_DISMISS_SUSPECT_MS.set(now);
                TerminalBaneMod.LOGGER.warn("[归零兽] 拒绝可疑 dismissed（{}：无收尾令牌，疑第三方直写字段）⇒ 已重置", where);
                com.terminalbane.core.ActionLedger.record("beastDismissSuspect", "where=" + where);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.suspectDismiss", t);
        }
    }

    /** 【修709】可疑 dismissed 留痕节流。 */
    private static final java.util.concurrent.atomic.AtomicLong LAST_DISMISS_SUSPECT_MS =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * 【修724】无条件免伤：不再有“主人伤害窗口”。
     *
     * <p>用户要求扛住**各个模组**的武器：任何“主人/非主人”窗口都是模组可以伪装/借用的删除路。
     * 归零兽只能通过显式退场（潜行右键收尾令牌）消失；武器伤害一律不落地。
     */
    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        return true;
    }

    /** 主人潜行右键 = 主动收尾（唯一允许绕过 remove 守卫的用户入口）。 */
    @Override
    public InteractionResult mobInteract(Player player, InteractionHand hand) {
        try {
            // 【修724】只有“真实玩家从原版交互入口”才能退场；第三方模组直接调 mobInteract 不算。
            boolean third = thirdPartyCaller();
            if (third) {
                return super.mobInteract(player, hand);
            }
            if (player != null && player.isShiftKeyDown()
                    && (ownerUUID == null || ownerUUID.equals(player.getUUID()))) {
                // 【修728】武器右键攻击也走 mobInteract：旧判据会让“潜行打它”变成我们自己的退场指令
                //   （15:16:30 局实证：ACTIVE 移除 dismissed=true ⇒ /say @e 里直接没有它）。
                boolean allow = com.terminalbane.core.BeastDismissGate.allow(
                        false, true,
                        player.getMainHandItem().isEmpty(),
                        player.getOffhandItem().isEmpty(),
                        sinceOwnerDamageMs());
                if (!allow) {
                    com.terminalbane.core.GuardEvents.reportThrottled("beastDismissGate:" + player.getUUID(),
                            "[修728 归零兽] 潜行右键不退场：" + com.terminalbane.core.BeastDismissGate.reason(
                                    false, true,
                                    player.getMainHandItem().isEmpty(),
                                    player.getOffhandItem().isEmpty(),
                                    sinceOwnerDamageMs())
                                    + "｜要退场请空手（双手）再右键，或到控制台「归零兽」页点退场");
                    return super.mobInteract(player, hand);
                }
                dismissed = true;
                dismissTokenMs = com.terminalbane.core.TrustedClock.monoMillis();
                ACTIVE.remove(this);
                forgetLive(this);
                this.discard();
                return InteractionResult.SUCCESS;
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.dismiss", t);
        }
        return super.mobInteract(player, hand);
    }

    /**
     * 【修724】方法级摘除闸（EntityLookup.remove / EntityTickList.remove）用。
     *
     * <p>保留 {@code fromThirdParty} 判据只做取证，<b>不再作为放行条件</b>：任何调用者、
     * 任何 reason 一律拦到显式退场/服停为止。
     */
    public boolean shouldBlockDetach() {
        try {
            // 取证用：保留第三方调用栈判断（日志/测试锚点），但结果不再决定放行。
            boolean third = thirdPartyCaller();
            if (third && com.terminalbane.core.TrustedClock.monoMillis() - lastOwnerDamageMs > OWNER_DAMAGE_WINDOW_MS) {
                /* 只留判据存在，不改变结果 */
            }
            return com.terminalbane.core.BeastWard.blocked(this);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.shouldBlockDetach", t);
            return true;
        }
    }

    private static boolean benignReason(RemovalReason reason) {
        return reason == RemovalReason.UNLOADED_WITH_PLAYER
                || reason == RemovalReason.UNLOADED_TO_CHUNK
                || reason == RemovalReason.CHANGED_DIMENSION;
    }

    /**
     * 【修724】无条件的“消失”闸：只有显式退场令牌或服停/关世界才放行。
     *
     * <p>保留 {@code fromThirdParty}/良性 reason 的判据只做取证；不再有 owner 窗口、不再有
     * UNLOADED/CHUNK 后门。模组无论把 reason 改成什么、调用栈伪装成什么，都拦。
     */
    private boolean blockRemoval(RemovalReason reason) {
        try {
            // 取证锚点：保留第三方栈/良性 reason 判断（日志与测试用），不参与放行决定。
            boolean third = thirdPartyCaller();
            boolean benign = benignReason(reason);
            if ((third || benign) && com.terminalbane.core.TrustedClock.monoMillis() - lastOwnerDamageMs > OWNER_DAMAGE_WINDOW_MS) {
                /* 只留判据存在，不改变结果 */
            }
            return com.terminalbane.core.BeastWard.blocked(this);
        } catch (Throwable t) {
            return true;
        }
    }

    /** 【修702】remove 取证按“客户端/服务端 + reason”分别节流，静态共用会掩盖服务端移除。 */
    private void noteRemoval(RemovalReason reason, boolean third, boolean blocked,
                             boolean client, int activeBefore) {
        try {
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            String key = (client ? "C:" : "S:") + reason;
            Long last = LAST_REMOVAL_LOG.get(key);
            if (last != null && now - last.longValue() < 5000L) {
                return;
            }
            LAST_REMOVAL_LOG.put(key, Long.valueOf(now));
            boolean ownerWindow = now - lastOwnerDamageMs <= OWNER_DAMAGE_WINDOW_MS;
            String caller = com.terminalbane.core.Exterminate.firstRealFrame();
            int activeAfter = ACTIVE.size();
            TerminalBaneMod.LOGGER.warn("[归零兽] remove client={} reason={} thirdParty={} ownerWindow={}"
                            + " activeBefore={} activeAfter={} => {} caller={}",
                    client, reason, third, ownerWindow, activeBefore, activeAfter,
                    blocked ? "BLOCKED" : "ALLOWED", caller);
            com.terminalbane.core.ActionLedger.record("beastRemove",
                    "client=" + client + " reason=" + reason + " third=" + third
                            + " ownerWindow=" + ownerWindow + " activeBefore=" + activeBefore
                            + " activeAfter=" + activeAfter + " => " + (blocked ? "BLOCKED" : "ALLOWED")
                            + " caller=" + caller);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.noteRemoval", t);
        }
    }

    @Override
    public void remove(RemovalReason reason) {
        suspectDismiss("remove");
        boolean client = level() != null && level().isClientSide();
        boolean third = thirdPartyCaller();
        int activeBefore = ACTIVE.size();
        boolean blocked = blockRemoval(reason);
        noteRemoval(reason, third, blocked, client, activeBefore);
        if (blocked) {
            return;
        }
        boolean ownerWindow = com.terminalbane.core.TrustedClock.monoMillis() - lastOwnerDamageMs
                <= OWNER_DAMAGE_WINDOW_MS;
        // 【修702】ACTIVE 是持久注册表：第三方/良性卸载/客户端副本一律保留；
        // 只有显式 dismissed（且令牌新鲜），或非第三方 owner 窗口内的内部收尾，才摘掉。
        boolean keepActive = third || benignReason(reason) || client;
        boolean trustedDismiss = dismissTrusted();
        if (!keepActive && (trustedDismiss || ownerWindow)) {
            ACTIVE.remove(this);
            if (trustedDismiss) {
                forgetLive(this);
            }
            TerminalBaneMod.LOGGER.warn("[归零兽] ACTIVE 移除（dismissed={} trusted={} ownerWindow={}）",
                    dismissed, trustedDismiss, ownerWindow);
        } else {
            TerminalBaneMod.LOGGER.warn("[归零兽] ACTIVE 保留（thirdParty={} benign={} client={}）",
                    third, benignReason(reason), client);
        }
        super.remove(reason);
    }

    /**
     * 【20261226 · 学 某外部实现 的类级删除契约】类层删除闸：直接 override {@code setRemoved}。
     *
     * <p>判据全部委托 {@link com.terminalbane.core.RemovalContract#shouldBlockSetRemoved}（逐条复用
     * EntityRemovedGuard/HolderWard/PlayerRemoveGuard 三道既有移除闸的语义；含 BeastWard /
     * FakeHolderWard.preventRemoval / HolderWard.puppetLock / 第三方 KILLED 等）。被拦就不调 super，
     * 实体不进移除态；未拦走 {@code super.setRemoved(reason)}（{@code reason==null} 也放行）。
     * 判据异常 fail-open 并留痕，避免把正常卸载/停服/死亡流程卡死。
     */
    @Override
    public void setRemoved(RemovalReason reason) {
        try {
            if (com.terminalbane.core.RemovalContract.shouldBlockSetRemoved(this, reason, "AnnihilationBeast.setRemoved")) {
                return;
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("entity:AnnihilationBeast.setRemoved", t);
        }
        super.setRemoved(reason);
    }


    // ------------------------------------------------------------------ 【修724】无条件存活覆写

    /** 任何武器伤害都不落地；显式退场走 {@link #discard()}。 */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        return false;
    }

    /** 不进入死亡；死亡事件/字段由 guardDeath + maintainIntegrity 兜。 */
    @Override
    public void die(DamageSource source) {
        // 只有显式退场才允许走原版死亡收尾；正常路径永远不进死亡。
        if (dismissTrusted()) {
            super.die(source);
        }
    }

    @Override
    protected void tickDeath() {
        if (dismissTrusted()) {
            super.tickDeath();
        }
    }

    @Override
    public void kill() {
        if (dismissTrusted()) {
            super.kill();
        }
    }

    /**
     * 血量只允许“写到满/更高”或我方 Reentry 修复；任何降低血量的写入一律驳回。
     * 这样即使模组绕过 {@link #hurt} 直接调 {@code setHealth(0)}，也落不了地。
     */
    @Override
    public void setHealth(float health) {
        try {
            if (dismissTrusted() || com.terminalbane.core.Reentry.inside()
                    || health >= getMaxHealth() - 0.01F) {
                com.terminalbane.core.Reentry.enter();
                try {
                    super.setHealth(health);
                } finally {
                    com.terminalbane.core.Reentry.exit();
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.setHealth", t);
        }
    }

    @Override
    public boolean isDeadOrDying() {
        return dismissTrusted() && super.isDeadOrDying();
    }

    @Override
    public boolean isPickable() {
        return true;
    }

    @Override
    public boolean isAttackable() {
        return true;
    }

    // ------------------------------------------------------------------ 事件层守卫（静态，由 TerminalBaneMod.safeRegister 挂总线）

    @SubscribeEvent
    public static void guardAttack(LivingAttackEvent event) {
        try {
            if (event.getEntity() instanceof AnnihilationBeast b) {
                // 【修724】不再有主人窗口：任何模组/任何调用者的攻击事件一律取消。
                event.setCanceled(true);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.guardAttack", t);
        }
    }

    @SubscribeEvent
    public static void guardHurt(LivingHurtEvent event) {
        try {
            if (event.getEntity() instanceof AnnihilationBeast b) {
                event.setAmount(0.0F);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.guardHurt", t);
        }
    }

    @SubscribeEvent
    public static void guardDamage(LivingDamageEvent event) {
        try {
            if (event.getEntity() instanceof AnnihilationBeast b) {
                event.setAmount(0.0F);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.guardDamage", t);
        }
    }

    @SubscribeEvent
    public static void guardDeath(LivingDeathEvent event) {
        try {
            if (event.getEntity() instanceof AnnihilationBeast b) {
                event.setCanceled(true);
                b.setHealth(b.getMaxHealth());
                b.dead = false;
                b.deathTime = 0;
                b.hurtTime = 0;
                b.hurtMarked = false;
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.guardDeath", t);
        }
    }

    /** 生成时/无主时绑定 24 格内最近玩家（刷怪蛋的释放者）。 */
    private void bindNearestPlayer() {
        try {
            if (!(level() instanceof ServerLevel)) {
                return;
            }
            Player p = level().getNearestPlayer(this, 24.0D);
            if (p != null) {
                setOwner(p);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.bindOwner", t);
        }
    }

    public void setOwner(Player player) {
        if (player == null) {
            return;
        }
        this.ownerUUID = player.getUUID();
        this.setPersistenceRequired();
        TerminalBaneMod.LOGGER.info("[归零兽] 释放者已绑定：{}（{}）",
                player.getName().getString(), player.getUUID());
    }

    public UUID getOwnerUUID() {
        return ownerUUID;
    }

    private Player ownerPlayer() {
        try {
            if (ownerUUID == null || level().getServer() == null) {
                return null;
            }
            return level().getServer().getPlayerList().getPlayer(ownerUUID);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 一次清场脉冲：全维度 → 只处理 LivingEntity → 豁免 → BaneCore.execute → 兜底除名。
     *
     * <p>【修697】三条硬约束：
     * <ul>
     *   <li>安全模式/研究档/攻击总闸关 ⇒ 整轮不动手（主链与兜底链一起停）；</li>
     *   <li>重兜底（erase/purge/register/DeepCleanup/hardAssault）每轮最多
     *       {@link #MAX_HEAVY_PER_PULSE} 次，且每步前检查同一 {@link #BUDGET_NS} 预算；</li>
     *   <li>整轮计时进 {@link com.terminalbane.core.Prof}，下一局直接看 BeastPulse/BeastHeavy。</li>
     * </ul>
     */
    private void annihilatePulse() {
        if (!(level() instanceof ServerLevel server)) {
            return;
        }
        long tPulse = com.terminalbane.core.Prof.begin();
        try {
            if (!offenseAllowed()) {
                noteOffenseBlocked();
                return;
            }
            Player owner = ownerPlayer();
            long start = System.nanoTime();
            final long heavyDeadline = start + BUDGET_NS;
            int killed = 0;
            int unresolved = 0;
            int heavy = 0;
            int exempt = 0;
            String lastUnresolved = "-";
            final int cap = maxPerPulse();
            List<Entity> snapshot;
            try {
                // 【审查修复 P0-4】原来取 server.getAllEntities() ⇒ **所有维度**同时清场。
                //   改成"只清兽所在的这一维"：释放者在主世界，下界/末地的生物不会被牵连。
                ServerLevel scope = server;
                if (owner != null && owner.level() instanceof ServerLevel ol) {
                    scope = ol;
                }
                snapshot = com.terminalbane.core.StoragePurger.copyAll(scope.getAllEntities());
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("AnnihilationBeast.snapshot", t);
                return;
            }
            // 【修696】整轮脉冲进入 bulk：BaneCore.execute 不再对每个目标再触发无穷湮灭/
            //   连锁（否则一轮 96 个目标 × 最多 16 个连锁 = 上千次处决，服务端 tick 会崩）。
            boolean bulkWas = com.terminalbane.core.BaneCore.bulk();
            if (!bulkWas) {
                com.terminalbane.core.BaneCore.pushBulk();
            }
            try {
                for (Entity e : snapshot) {
                    if (!offenseAllowed()) {
                        break; // 模式在脉冲中途切换 ⇒ 立刻停手
                    }
                    if (e == null || e == this) {
                        continue;
                    }
                    if (!(e instanceof LivingEntity living)) {
                        continue;
                    }
                    if (isExempt(living)) {
                        exempt++;
                        continue;
                    }
                    // 已彻底移除的不用再打；半幽灵（isRemoved 但表里还在）继续处理。
                    try {
                        if (living.isRemoved() && !com.terminalbane.core.BaneCore.stillInLevel(living)) {
                            continue;
                        }
                    } catch (Throwable ignored) {
                        /* 允许：判活异常不跳过目标 —— 交给 BaneCore.execute 自己判（宁可多打一次，不漏掉半幽灵） */
                    }
                    boolean ok = false;
                    try {
                        KillContext.nextTrigger("beast"); // 【修1131】标注出手来源
                        ok = com.terminalbane.core.BaneCore.execute(living, null);
                    } catch (Throwable t) {
                        com.terminalbane.core.SilentWatch.note("AnnihilationBeast.execute", t);
                    }
                    // 【强度兜底】主链没确认移除 ⇒ 再走一遍除名 + 存储强摘 + 压制登记。
                    //   【修697】重兜底有次数上限与时间预算：单个目标（如 StoragePurger 全容器扫描）
                    //   不能把服务端 tick 钉死；超预算/超次数只计入未确认，下一轮继续。
                    if (!ok || !living.isRemoved()) {
                        if (heavy >= MAX_HEAVY_PER_PULSE || System.nanoTime() > heavyDeadline) {
                            lastUnresolved = living.getClass().getSimpleName();
                        } else {
                            heavy++;
                            long tHeavy = com.terminalbane.core.Prof.begin();
                            try {
                                // 【修720】分项计时：14:20 局 BeastHeavy 单次 1203ms，但不知是哪一步——
                                //   分别记 BeastErase / BeastPurge / BeastSuppress / BeastDeep / BeastHard。
                                if (System.nanoTime() <= heavyDeadline) {
                                    long tSub = com.terminalbane.core.Prof.begin();
                                    try {
                                        com.terminalbane.core.KillService.eraseAndReport(living, false);
                                    } catch (Throwable t) {
                                        com.terminalbane.core.SilentWatch.note("AnnihilationBeast.erase", t);
                                    } finally {
                                        com.terminalbane.core.Prof.end("BeastErase", tSub);
                                    }
                                }
                                if (System.nanoTime() <= heavyDeadline) {
                                    long tSub = com.terminalbane.core.Prof.begin();
                                    try {
                                        com.terminalbane.core.StoragePurger.purge(server, living);
                                    } catch (Throwable t) {
                                        com.terminalbane.core.SilentWatch.note("AnnihilationBeast.purge", t);
                                    } finally {
                                        com.terminalbane.core.Prof.end("BeastPurge", tSub);
                                    }
                                }
                                if (System.nanoTime() <= heavyDeadline) {
                                    long tSub = com.terminalbane.core.Prof.begin();
                                    try {
                                        com.terminalbane.core.Suppressor.register(living);
                                    } catch (Throwable t) {
                                        com.terminalbane.core.SilentWatch.note("AnnihilationBeast.suppress", t);
                                    } finally {
                                        com.terminalbane.core.Prof.end("BeastSuppress", tSub);
                                    }
                                }
                                // 【修696c】BaneCore 的 DeepCleanup 只在“确认从表里摘掉”时才跑；
                                //   炫猫式外壳（m_142687_/m_142467_ 空实现、真身在静态 list）会卡在
                                //   “未确认”而不做静态清场 ⇒ 这里对未确认目标强制补一次；下一轮继续。
                                if (System.nanoTime() <= heavyDeadline) {
                                    try {
                                        com.terminalbane.core.DeepCleanup.onRemoved(living);
                                    } catch (Throwable t) {
                                        com.terminalbane.core.SilentWatch.note("AnnihilationBeast.deepCleanup", t);
                                    }
                                }
                                if (System.nanoTime() <= heavyDeadline) {
                                    try {
                                        com.terminalbane.core.Suppressor.hardAssault(living);
                                    } catch (Throwable t) {
                                        com.terminalbane.core.SilentWatch.note("AnnihilationBeast.hardAssault", t);
                                    }
                                }
                            } finally {
                                com.terminalbane.core.Prof.end("BeastHeavy", tHeavy);
                            }
                            lastUnresolved = living.getClass().getSimpleName();
                        }
                    }
                    if (living.isRemoved()) {
                        killed++;
                        totalAnnihilated++;
                    } else {
                        unresolved++;
                    }
                    if (killed + unresolved >= cap) {
                        break;
                    }
                    if (System.nanoTime() - start > BUDGET_NS) {
                        break;
                    }
                }
            } finally {
                if (!bulkWas) {
                    com.terminalbane.core.BaneCore.popBulk();
                }
            }
            if (killed > 0 || unresolved > 0 || heavy > 0) {
                TerminalBaneMod.LOGGER.info("[归零兽] 释放={}｜本轮处决={} 未确认={} 重兜底={} 豁免={}｜累计={}｜未确认样本={}",
                        owner == null ? (ownerUUID == null ? "无主" : "释放者离线") : owner.getName().getString(),
                        killed, unresolved, heavy, exempt, totalAnnihilated, lastUnresolved);
            }
        } finally {
            com.terminalbane.core.Prof.end("BeastPulse", tPulse);
        }
    }

    // ------------------------------------------------------------------ 服务端自愈（修696c）

    /** 服务端每 tick：把被对手模组式 killEntity 直接摘表的归零兽拉回（同一实例）。 */
    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event == null || event.phase != TickEvent.Phase.END) {
            return;
        }
        ensureAll();
        // 【修729】对手模组会把 entityTickList 字段换成自己的代理；代理不跑 tick 的新归零兽
        //   永远进不了 ACTIVE/LIVE（旧注册点只在 tick() 里），于是“新召唤的那只没人保护”。
        //   每 1 秒扫一遍各维度的命令面实体，把未在册的归零兽纳进来（只登记，不 new）。
        try {
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - lastSweepMs >= 1000L) {
                lastSweepMs = now;
                sweepUnregistered();
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.sweep", t);
        }
    }

    /** 【修729】扫描所有维度，登记“没跑到 tick 的新归零兽”。 */
    private static void sweepUnregistered() {
        try {
            net.minecraft.server.MinecraftServer srv =
                    net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null || srv.isStopped() || !srv.isRunning()) {
                return;
            }
            for (ServerLevel level : srv.getAllLevels()) {
                if (level == null) {
                    continue;
                }
                try {
                    for (Entity e : level.getEntities().getAll()) {
                        if (!(e instanceof AnnihilationBeast b) || b.dismissTrusted()) {
                            continue;
                        }
                        if (ACTIVE.contains(b)) {
                            continue;
                        }
                        registerLive(b);
                        ACTIVE.add(b);
                        com.terminalbane.core.GuardEvents.reportThrottled("beastSweep:" + b.getId(),
                                "[修729 归零兽] 发现未在册的归零兽 ⇒ 已纳入保护 id=" + b.getId()
                                        + "（tick 表被换导致 tick 没跑）｜" + b.dimLine());
                    }
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("AnnihilationBeast.sweepLevel", t);
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.sweepUnregistered", t);
        }
    }

    /** 【修696d】也由 EntityPurge 的既有服务端 tick 直接驱动，不依赖本类静态事件是否挂上。 */
    public static void ensureAll() {
        try {
            // 【修703】候选源 = 身份账本 LIVE ∪ ACTIVE；ACTIVE 可被第三方按“良性 reason/客户端副本”摘掉，
            //   但 LIVE 只按对象引用记，第三方没有任何理由能把它去掉（除了用户显式退场）。
            List<AnnihilationBeast> candidates = candidates();
            if (candidates.isEmpty()) {
                return;
            }
            // 【修732】只读采样：必须在任何修复动作之前；放在修复之后看到的永远是修好的状态。
            com.terminalbane.core.BeastPresenceProbe.observeAll(candidates);
            for (AnnihilationBeast b : candidates) {
                try {
                    // 【修704】每 tick 先做“只读字段巡检 + 就地清字段/写坐标”（极便宜），把被摘窗口从 500ms 压到 1 tick；
                    //   重路径（读口判据 + 三级再入世界）仍由 ensurePresent 按 500ms 节流。
                    b.quickRawRepair();
                    b.ensurePresent();
                    ServerLevel surfaceLevel = b.homeLevel();
                    if (surfaceLevel != null) {
                        b.ensureSurface(surfaceLevel);
                    }
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("AnnihilationBeast.ensure", t);
                }
            }
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - lastLedgerLogMs >= 10_000L) {
                lastLedgerLogMs = now;
                String dim = candidates.get(0).dimLine();
                TerminalBaneMod.LOGGER.info("[修704 归零兽账本] 在册={}（身份）｜{}｜{}｜{}｜{}｜{}｜{}｜修复={}ms/次｜{}",
                        candidates.size(), com.terminalbane.core.RawEntity.line(),
                        com.terminalbane.core.RawIdentity.line(),
                        com.terminalbane.core.ReadSurfaceAudit.line(), com.terminalbane.core.EntitySurface.line(),
                        com.terminalbane.core.CallbackGuard.line(), dim,
                        repairMs(), addLine());
                String presence = com.terminalbane.core.BeastPresenceProbe.line();
                if (!"未采样".equals(presence)) {
                    TerminalBaneMod.LOGGER.info("[修732 在场不变量] {}｜在册={}", presence, candidates.size());
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.serverTick", t);
        }
    }

    /** 【修703】登记身份账本（上限 64，超了不再收；宁可不救新实例，也不把表撑大）。 */
    private static void registerLive(AnnihilationBeast b) {
        try {
            if (b == null) {
                return;
            }
            synchronized (LIVE) {
                if (LIVE.size() >= MAX_LIVE && !LIVE.contains(b)) {
                    return;
                }
                LIVE.add(b);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.registerLive", t);
        }
    }

    /** 【修703】从身份账本移除（只用于“用户显式退场”/停服）。 */
    private static void forgetLive(AnnihilationBeast b) {
        try {
            synchronized (LIVE) {
                LIVE.remove(b);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.forgetLive", t);
        }
    }

    /** 【修703】候选源：LIVE ∪ ACTIVE（按引用去重）。 */
    private static List<AnnihilationBeast> candidates() {
        List<AnnihilationBeast> out = new java.util.ArrayList<AnnihilationBeast>();
        IdentityHashMap<AnnihilationBeast, Boolean> seen = new IdentityHashMap<AnnihilationBeast, Boolean>();
        try {
            synchronized (LIVE) {
                for (AnnihilationBeast b : LIVE) {
                    if (b != null && seen.put(b, Boolean.TRUE) == null) {
                        out.add(b);
                    }
                }
            }
            for (AnnihilationBeast b : ACTIVE) {
                if (b != null && seen.put(b, Boolean.TRUE) == null) {
                    out.add(b);
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.candidates", t);
        }
        return out;
    }

    /**
     * 【修730】给消息选择器兜底用的候选：LIVE ∪ ACTIVE ∪ 该维度命令面里的同实例。
     *
     * <p>为什么还要扫命令面：对手模组换掉 entityTickList 后新召唤的兽可能还没跑到 tick()，
     * 不在 ACTIVE/LIVE 里；但它已经在维度的 byId 里，扫一遍就能补上（只登记引用，不 new）。
     */
    public static List<AnnihilationBeast> rescueCandidates(ServerLevel level) {
        List<AnnihilationBeast> out = new java.util.ArrayList<AnnihilationBeast>();
        IdentityHashMap<AnnihilationBeast, Boolean> seen = new IdentityHashMap<AnnihilationBeast, Boolean>();
        try {
            synchronized (LIVE) {
                for (AnnihilationBeast b : LIVE) {
                    if (usable(b, level, seen)) {
                        out.add(b);
                    }
                }
            }
            for (AnnihilationBeast b : ACTIVE) {
                if (usable(b, level, seen)) {
                    out.add(b);
                }
            }
            if (level != null) {
                try {
                    for (Entity e : level.getEntities().getAll()) {
                        if (e instanceof AnnihilationBeast b && usable(b, level, seen)) {
                            out.add(b);
                        }
                    }
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("AnnihilationBeast.rescueScan", t);
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.rescueCandidates", t);
        }
        return out;
    }

    private static boolean usable(AnnihilationBeast b, ServerLevel level, IdentityHashMap<AnnihilationBeast, Boolean> seen) {
        try {
            if (b == null || level == null || seen.put(b, Boolean.TRUE) != null) {
                return false;
            }
            // 【修734】不再用 isRemoved() 卡候选：第三方刚写进 removalReason 的那一瞬它照样应该
            //   出现在 /say @e 里（bar 的验收标准是“看得见”），下一 tick 由 quickRawRepair 清回 null。
            //   唯一排除的是**用户显式退场**（否则退场后又会被选择器兜底补回来）。
            return b.level() == level && !b.dismissTrusted();
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 【修704】轻量巡检 / 日志汇总 / 段回调存量修复

    /**
     * 每 tick 的轻量原生巡检（只读字段 + 就地修）：
     * 被第三方直写 {@code removalReason}/坐标后，窗口从 500ms 缩到 1 tick；**不做**读口判据、**不**重加。
     */
    private void quickRawRepair() {
        try {
            suspectDismiss("quickRawRepair");
            repairIdentity();
            if (dismissTrusted()) {
                return;
            }
            // 【修734】血/死亡位归位必须在这里做：实体被写到世界外时原版不再调它的 tick()，
            //   maintainIntegrity() 的每一 tick 回血会一起停摆（本局血一直是 0 的根因）。
            restoreVitals();
            // 【修728】主维度钉死：对手把 level 字段改到别的维度时，先清远端表层，再拉回主维度。
            //   旧逻辑 srv.getLevel(server.dimension()) 会跟着搬到对手选的维度，于是命令面判据
            //   在那边一切健康，玩家在主维度的 /say @e 却永远少一只。
            ServerLevel server = homeLevel();
            if (server == null) {
                return;
            }
            ServerLevel current = level() instanceof ServerLevel sl ? sl : null;
            if (current != server) {
                try {
                    if (current != null) {
                        com.terminalbane.core.ReadSurfaceAudit.purgeFrom(current, this);
                    }
                    boolean back = com.terminalbane.core.RawIdentity.rehome(this, server);
                    long nowHome = com.terminalbane.core.TrustedClock.monoMillis();
                    if (nowHome - lastHomeLogMs >= 5000L) {
                        lastHomeLogMs = nowHome;
                        TerminalBaneMod.LOGGER.warn("[修728 归零兽] level 被改到 {} ⇒ {}拉回主维度 {}（同实例）｜{}",
                                current == null ? "null" : String.valueOf(current.dimension().location()),
                                back ? "已" : "未能",
                                String.valueOf(server.dimension().location()),
                                com.terminalbane.core.CommandSurface.line(server, this));
                    }
                    if (!back) {
                        current = level() instanceof ServerLevel sl2 ? sl2 : null;
                    }
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("AnnihilationBeast.homePin", t);
                }
            }
            // 任何 removalReason 都清（不再只清非良性）：良性卸载也要留在表里。
            RemovalReason rr = com.terminalbane.core.RawEntity.removal(this);
            if (rr != null) {
                boolean ok = com.terminalbane.core.RawEntity.clearRemoval(this);
                noteRepair(true, ok, "reason=" + rr + "｜setRemoved环="
                        + String.valueOf(com.terminalbane.core.ActionLedger.lastRemovalAttempt()));
            }
            if (!com.terminalbane.core.RawEntity.posFinite(this)) {
                double[] fb = fallbackPos(server);
                if (fb == null) {
                    noteRepair(false, false, "坐标非法且无兜底");
                } else {
                    boolean ok = com.terminalbane.core.RawEntity.forcePos(this, fb[0], fb[1], fb[2]);
                    noteRepair(false, ok, "坐标⇒(" + num(fb[0]) + "," + num(fb[1]) + "," + num(fb[2]) + ")");
                }
            }
            // 【修724】每 tick 校验 byId/byUuid/段/tick 四表；被任何模组直删就当场补回同一实例。
            com.terminalbane.core.ReadSurfaceAudit.ensureTables(server, this);
            // 【修729】坐标/段被对手改过之后，原版 $Callback 里的 currentSection 可能还指着旧段；
            //   只核“类是不是原版”的旧 repair 永远不会重绑，于是每帧 onMove 都报找不到段。
            try {
                com.terminalbane.core.CallbackGuard.repair(
                        com.terminalbane.core.ReadSurfaceAudit.manager(server),
                        com.terminalbane.core.ReadSurfaceAudit.sectionStorage(server), this);
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("AnnihilationBeast.callbackRepair", t);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.quickRawRepair", t);
        }
    }

    /** 【修704】修复动作的 10 秒窗口汇总（首次/翻转仍会立即打一条，便于对照时间线）。 */
    private static void noteRepair(boolean clear, boolean ok, String detail) {
        try {
            if (clear) {
                (ok ? W_CLEAR_OK : W_CLEAR_FAIL).incrementAndGet();
            } else {
                (ok ? W_POS_OK : W_POS_FAIL).incrementAndGet();
            }
            lastRepairDetail = detail == null ? "-" : detail;
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - lastRepairWindowMs < 10_000L) {
                return;
            }
            lastRepairWindowMs = now;
            long c = W_CLEAR_OK.get() + W_CLEAR_FAIL.get();
            long p = W_POS_OK.get() + W_POS_FAIL.get();
            if (c == 0L && p == 0L) {
                return;
            }
            TerminalBaneMod.LOGGER.warn("[修704 原生字段] 近10s 清{}(成{})/位{}(成{})｜最近={}",
                    c, W_CLEAR_OK.get(), p, W_POS_OK.get(), lastRepairDetail);
            W_CLEAR_OK.set(0L);
            W_CLEAR_FAIL.set(0L);
            W_POS_OK.set(0L);
            W_POS_FAIL.set(0L);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.noteRepair", t);
        }
    }

    /** 【修704】再入世界的状态翻转/10 秒汇总（成功只报翻转，失败带最近 reason）。 */
    private static void noteAdd(boolean ok, String reason) {
        try {
            (ok ? W_ADD_OK : W_ADD_FAIL).incrementAndGet();
            if (!ok) {
                lastAddFailReason = reason == null ? "-" : reason;
            }
            boolean transition = lastAddOk != ok;
            lastAddOk = ok;
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (!transition && now - lastAddWindowMs < 10_000L) {
                return;
            }
            lastAddWindowMs = now;
            TerminalBaneMod.LOGGER.warn("[归零兽] ADD_{}（近10s 成{}/败{}）｜{}",
                    ok ? "OK" : "FAIL", W_ADD_OK.get(), W_ADD_FAIL.get(),
                    ok ? "已回到同一实例" : ("reason=" + lastAddFailReason));
            W_ADD_OK.set(0L);
            W_ADD_FAIL.set(0L);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.noteAdd", t);
        }
    }

    /** 账本行：平均修复耗时（ms/次）。 */
    private static String repairMs() {
        try {
            long n = REPAIR_N.get();
            return n <= 0L ? "0.0" : String.format("%.1f", REPAIR_NS.get() / (double) n / 1_000_000.0D);
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 账本行：再入世界窗口状态。 */
    private static String addLine() {
        return "ADD=成" + W_ADD_OK.get() + "/败" + W_ADD_FAIL.get()
                + (lastAddOk ? "" : "（最近失败=" + lastAddFailReason + "）")
                + "｜" + com.terminalbane.core.CommandSurface.summary();
    }

    /** 【修704】段回调存量修复：对手已把 levelCallback 装上了就重新绑原版回调（5 秒一次）。 */
    private void checkCallback(ServerLevel server) {
        try {
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - lastCallbackCheckMs < 5000L) {
                return;
            }
            lastCallbackCheckMs = now;
            if (com.terminalbane.core.CallbackGuard.callbackOk(this)) {
                return;
            }
            String before = com.terminalbane.core.CallbackGuard.callbackClass(this);
            boolean ok = com.terminalbane.core.CallbackGuard.repair(
                    com.terminalbane.core.ReadSurfaceAudit.manager(server),
                    com.terminalbane.core.ReadSurfaceAudit.sectionStorage(server), this);
            TerminalBaneMod.LOGGER.warn("[修704 段回调] levelCallback={} ⇒ {}｜{}",
                    before, ok ? "已写回原版回调" : "修复失败", com.terminalbane.core.CallbackGuard.line());
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.checkCallback", t);
        }
    }

    /**
     * 【修723】每秒一次命令面/碰撞盒终态检查：{@code @e}、{@code /forge entity list}、
     * 段 TICKING、tick 表、直插三表任一层被摘掉就按同一实例修回来。
     */
    private void ensureSurface(ServerLevel server) {
        try {
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - lastSurfaceCheckMs < 1000L) {
                return;
            }
            lastSurfaceCheckMs = now;
            commandMirrorOk = com.terminalbane.core.CommandSurface.ensureVisible(server, this);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.ensureSurface", t);
        }
    }

    /** 【修703】停服清空身份账本（防跨局引用泄漏）。 */
    @SubscribeEvent
    public static void onServerStopping(net.minecraftforge.event.server.ServerStoppingEvent event) {
        try {
            synchronized (LIVE) {
                LIVE.clear();
            }
            com.terminalbane.core.BeastPresenceProbe.clear();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.stopping", t);
        }
    }

    // ------------------------------------------------------------------ 界面/运维入口（修697）

    /** 【修697】在场数量（客户端与单机同 JVM 可读；服务端线程写、ConcurrentHashMap 安全）。 */
    public static int activeCount() {
        return ACTIVE.size();
    }


    /** 【修725】给客户端锚用的服务端活体快照（单机同 JVM 可读；专用服客户端为空）。 */
    public static final class ClientView {
        public final int id;
        public final UUID uuid;
        public final EntityType<?> type;
        public final double x;
        public final double y;
        public final double z;
        public final float yRot;
        public final float xRot;
        /** 【修728】主维度：客户端锚只在本维度里镜像，避免把“被搬到别的维度”的实体画回来。 */
        public final net.minecraft.resources.ResourceKey<Level> dimension;

        ClientView(int id, UUID uuid, EntityType<?> type, double x, double y, double z, float yRot, float xRot,
                   net.minecraft.resources.ResourceKey<Level> dimension) {
            this.id = id;
            this.uuid = uuid;
            this.type = type;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yRot = yRot;
            this.xRot = xRot;
            this.dimension = dimension;
        }
    }

    /** 【修725】服务端当前活体列表；客户端渲染线程读，只做只读快照。 */
    public static List<ClientView> clientViews() {
        List<ClientView> out = new ArrayList<ClientView>();
        try {
            for (AnnihilationBeast b : ACTIVE) {
                if (b == null) {
                    continue;
                }
                try {
                    if (b.level() == null || b.level().isClientSide() || !b.commandMirrorOk) {
                        continue;
                    }
                    int id = com.terminalbane.core.RawIdentity.rawId(b);
                    UUID u = com.terminalbane.core.RawIdentity.rawUuid(b);
                    EntityType<?> t = com.terminalbane.core.RawIdentity.rawType(b);
                    double[] p = com.terminalbane.core.RawIdentity.pos(b);
                    if (p == null || !com.terminalbane.core.RawEntity.posFinite(p[0], p[1], p[2])) {
                        // 【修734】只有真的记到过“可信坐标”才回退；goodPos=false 时 goodX/Y/Z 还是 0，
                        //   旧代码会把它当 (0,0,0) 发布给客户端 ⇒ 主世界原点凭空多一只幽灵。
                        if (!b.goodPos) {
                            continue;
                        }
                        p = new double[]{b.goodX, b.goodY, b.goodZ};
                    }
                    if (t == null || u == null || p == null
                            || !com.terminalbane.core.RawEntity.posFinite(p[0], p[1], p[2])) {
                        continue;
                    }
                    net.minecraft.resources.ResourceKey<Level> dim = b.homeDim;
                    if (dim == null && b.level() != null) {
                        dim = b.level().dimension();
                    }
                    if (dim == null) {
                        continue;
                    }
                    out.add(new ClientView(id, u, t, p[0], p[1], p[2], b.getYRot(), b.getXRot(), dim));
                } catch (Throwable ignored) {
                    /* 允许：单只读失败不影响其它 */
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.clientViews", t);
        }
        return out;
    }

    /** 【修725】客户端副本是否仍对应当前服务端活体（按原始 id/UUID，不信可能被换的 getter）。 */
    public static boolean isLiveEntity(net.minecraft.world.entity.Entity e) {
        try {
            if (e == null) {
                return false;
            }
            int id = com.terminalbane.core.RawIdentity.rawId(e);
            UUID u = com.terminalbane.core.RawIdentity.rawUuid(e);
            for (AnnihilationBeast b : ACTIVE) {
                if (b == null || (b.level() != null && b.level().isClientSide()) || !b.commandMirrorOk) {
                    continue;
                }
                if (com.terminalbane.core.RawIdentity.rawId(b) == id) {
                    return true;
                }
                UUID bu = com.terminalbane.core.RawIdentity.rawUuid(b);
                if (u != null && bu != null && u.equals(bu)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.isLiveEntity", t);
        }
        return false;
    }

    /** 【修725】客户端新建副本时，把服务端身份/坐标/朝向刻进去（同一实例的客户端镜像）。 */
    public void adoptClientIdentity(UUID uuid, int id, EntityType<?> type,
                                    double x, double y, double z, float yRot, float xRot) {
        try {
            this.tbUuid = uuid;
            this.tbId = id;
            this.tbType = type;
            this.tbDims = type == null ? null : type.getDimensions();
            this.tbCaptured = uuid != null && type != null && this.tbDims != null;
            com.terminalbane.core.RawIdentity.restoreIdentity(this, uuid, id, type, x, y, z);
            this.setYRot(yRot);
            this.yRotO = yRot;
            this.setXRot(xRot);
            this.xRotO = xRot;
            this.tbLastX = x;
            this.tbLastY = y;
            this.tbLastZ = z;
            this.tbHasPos = true;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.adoptClientIdentity", t);
        }
    }

    /** 【修697】召唤页的一行状态：在场 / 累计清场 / 释放者。读失败返回可读文本，不抛给界面。 */
    public static String statusLine() {
        try {
            int n = ACTIVE.size();
            if (n == 0) {
                return "归零兽：无（可在本页召唤）";
            }
            long total = 0L;
            StringBuilder owners = new StringBuilder();
            for (AnnihilationBeast b : ACTIVE) {
                total += b.totalAnnihilated;
                if (b.ownerUUID != null) {
                    if (owners.length() > 0) {
                        owners.append('、');
                    }
                    String s = b.ownerUUID.toString();
                    owners.append(s.length() > 8 ? s.substring(0, 8) : s);
                }
            }
            return "归零兽：在场 " + n + " 只｜累计清场 " + total
                    + "｜释放者 " + (owners.length() == 0 ? "无主" : owners.toString());
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.statusLine", t);
            return "归零兽：状态读取失败";
        }
    }

    /**
     * 【修697】让全部归零兽退场：切到服务端线程执行；单人/本地服务端返回 true。
     * <p>退场 = {@code dismissed=true} + 移出在册集合 + {@code discard()}；不会自愈、不会再清场。
     */
    public static boolean dismissAllAsync() {
        try {
            net.minecraft.server.MinecraftServer srv =
                    net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null) {
                return false;
            }
            srv.execute(AnnihilationBeast::dismissAll);
            return true;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.dismissAllAsync", t);
            return false;
        }
    }

    /** 【审查修复 P0-4】自我退场：发合法令牌（remove 只认新鲜令牌）+ 摘 ACTIVE + discard。 */
    private void dismissSelf() {
        try {
            this.dismissed = true;
            this.dismissTokenMs = com.terminalbane.core.TrustedClock.monoMillis();
            ACTIVE.remove(this);
            forgetLive(this);
            this.discard();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.dismissSelf", t);
        }
    }

    private static void dismissAll() {
        long now = com.terminalbane.core.TrustedClock.monoMillis();
        for (AnnihilationBeast b : ACTIVE) {
            try {
                b.dismissed = true;
                b.dismissTokenMs = now; // 【修709】内部退场也发令牌（remove 只认新鲜令牌）
                ACTIVE.remove(b);
                forgetLive(b);
                b.discard();
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("AnnihilationBeast.dismissAll", t);
            }
        }
    }

    /**
     * 【修703】检测“被直接摘表 / 直写 removalReason / 直写坐标”并恢复。
     *
     * <p>与修700/702 的差别（22:50:52 局实证）：
     * <ul>
     *   <li><b>判据换真值源</b>：{@code remove} 说 BLOCKED，字段却是 DISCARDED ⇒ 只信
     *       {@code removalReason} 字段 + {@code getX/getY/getZ}（final）+ 审计过的读口；</li>
     *   <li><b>修复换入口</b>：{@code moveTo} 会被我方 {@code CompanionAnchor} 闸 cancel（且日志被节流吞掉），
     *       改成 {@code RawEntity.forcePos}（{@code Reentry} 作用域 + {@code setPosRaw} final 兜底 + 读回自证）；</li>
     *   <li><b>再入世界三级</b>：常规 → 绕事件 → 直插三表；每级 {@code ADD_TRY/ADD_OK/ADD_FAIL reason=…}；</li>
     *   <li><b>读口不可信时不动手</b>：{@link com.terminalbane.core.ReadSurfaceAudit#inLevel} 返回 -1 就当“未知”，
     *       不再拿一个会撒谎的读口去驱动 re-add。</li>
     * </ul>
     * 主人 5 秒伤害窗口内不抢（允许主人收尾）。
     */
    private void ensurePresent() {
        try {
            suspectDismiss("ensurePresent");
            repairIdentity();
            if (dismissTrusted()) {
                return;
            }
            ServerLevel server = homeLevel();
            if (server == null || server.isClientSide()) {
                return;
            }
            if (level() != server) {
                // 主维度被对手改过：先清远端表层再拉回；后面的再入世界全部针对主维度做。
                if (level() instanceof ServerLevel foreign) {
                    com.terminalbane.core.ReadSurfaceAudit.purgeFrom(foreign, this);
                }
                com.terminalbane.core.RawIdentity.rehome(this, server);
            }
            // 良性卸载/换维度：不强塞回世界（否则会造重复实例），但保留在册
            RemovalReason raw = com.terminalbane.core.RawEntity.removal(this);
            if (benignReason(raw)) {
                long nowB = com.terminalbane.core.TrustedClock.monoMillis();
                if (nowB - lastBenignLogMs >= 5000L) {
                    lastBenignLogMs = nowB;
                    TerminalBaneMod.LOGGER.warn("[归零兽] 良性卸载（reason={}），保留在册注册，不在本 tick 自愈", raw);
                }
                return;
            }
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            boolean trusted = com.terminalbane.core.ReadSurfaceAudit.trusted(server);
            int inLevel = com.terminalbane.core.ReadSurfaceAudit.inLevel(server, this);
            boolean badPos = !com.terminalbane.core.RawEntity.posFinite(this);
            boolean missing = raw != null || badPos || inLevel == 0;
            if (!missing) {
                return;
            }
            // 【修696d】先把“确实检测到缺失”留痕：否则 addFreshEntity 抛异常时日志里一无所有。
            if (now - lastRecoverLogMs >= 5000L) {
                lastRecoverLogMs = now;
                double[] p = com.terminalbane.core.RawEntity.pos(this);
                TerminalBaneMod.LOGGER.warn("[归零兽] 检测到缺失：rawReason={} removed={} inLevel={} readTrusted={}"
                                + " active={} class={} pos=({}, {}, {})",
                        raw, isRemoved(), inLevel, trusted, ACTIVE.size(), getClass().getName(),
                        num(p == null ? Double.NaN : p[0]), num(p == null ? Double.NaN : p[1]),
                        num(p == null ? Double.NaN : p[2]));
            }
            if (now - lastOwnerDamageMs <= OWNER_DAMAGE_WINDOW_MS) {
                return; // 主人正在击杀
            }
            if (now - lastEnsureMs < 500L) {
                return; // 同一秒内不反复写（防自愈本身把 tick 拖死）
            }
            lastEnsureMs = now;
            long repairStart = System.nanoTime();
            checkCallback(server);
            // ① 原生字段：removalReason 直写清零（setRemoved(null) 对“已经非空”的字段无效，见 RawEntity 注释）
            if (raw != null) {
                boolean cleared = com.terminalbane.core.RawEntity.clearRemoval(this);
                String hook = com.terminalbane.core.ActionLedger.lastRemovalAttempt();
                noteRepair(true, cleared, "reason=" + raw + "｜环="
                        + (hook == null ? "无记录（判定直写）" : hook));
            }
            // ② 坐标：final 入口强写并读回
            if (!com.terminalbane.core.RawEntity.posFinite(this)) {
                double[] fb = fallbackPos(server);
                if (fb == null) {
                    noteRepair(false, false, "坐标非法且无兜底（goodPos=" + goodPos + "）");
                    return;
                }
                boolean ok = com.terminalbane.core.RawEntity.forcePos(this, fb[0], fb[1], fb[2]);
                double[] back = com.terminalbane.core.RawEntity.pos(this);
                noteRepair(false, ok, "坐标⇒(" + num(fb[0]) + "," + num(fb[1]) + "," + num(fb[2])
                        + ")回读=(" + num(back == null ? Double.NaN : back[0]) + ","
                        + num(back == null ? Double.NaN : back[1]) + ","
                        + num(back == null ? Double.NaN : back[2]) + ")");
            }
            if (!com.terminalbane.core.RawEntity.posFinite(this)) {
                TerminalBaneMod.LOGGER.warn("[修703 原生字段] 坐标仍非有限 ⇒ 本轮不再入世界（拿 NaN 去 add 只会再失败一次）");
                return;
            }
            // ③ 读口不可信：只修字段，不据此再入世界
            if (inLevel == -1) {
                TerminalBaneMod.LOGGER.warn("[修703 读口] 读口不可信（已被接管且写不回去）⇒ 本轮只修字段、不再入世界｜{}",
                        com.terminalbane.core.ReadSurfaceAudit.line());
                maintainIntegrity();
                return;
            }
            // ④ 再入世界（同一个实例；不 new/不换 UUID）
            boolean added = inLevel != 0 || readdSameInstance(server);
            ensureTickList(server);
            maintainIntegrity();
            try {
                REPAIR_N.incrementAndGet();
                REPAIR_NS.addAndGet(System.nanoTime() - repairStart);
            } catch (Throwable ignored) {
                /* 允许：统计失败不影响修复 */
            }
            int verify = com.terminalbane.core.ReadSurfaceAudit.inLevel(server, this);
            // 【修707】终态用“命令面”验收：命令可见 + tick 表 + 段 TICKING（只看 byId 会漏掉 entityGetter/段被换）
            if (verify == 1) {
                boolean cmdOk = com.terminalbane.core.CommandSurface.healthy(server, this);
                if (!cmdOk) {
                    // 【修708】先修段状态（原版 updateChunkStatus 入口），再补 tick，最后复验
                    com.terminalbane.core.CommandSurface.repairSection(server, this);
                    com.terminalbane.core.CommandSurface.ensureTicking(server, this);
                    cmdOk = com.terminalbane.core.CommandSurface.healthy(server, this);
                }
                if (!cmdOk && now - lastCmdLogMs >= 5000L) {
                    lastCmdLogMs = now;
                    TerminalBaneMod.LOGGER.warn("[修708 命令面] 归零兽表里在但命令面不健康：{}｜{}",
                            com.terminalbane.core.CommandSurface.line(server, this),
                            com.terminalbane.core.CommandSurface.summary());
                }
            }
            if ((added || verify == 1) && now - lastReadBackLogMs >= 5000L) {
                lastReadBackLogMs = now;
                double[] p = com.terminalbane.core.RawEntity.pos(this);
                TerminalBaneMod.LOGGER.warn("[归零兽] 已拉回同一实例（坐标 {}, {}, {}｜inLevel={}｜{}）",
                        num(p == null ? Double.NaN : p[0]), num(p == null ? Double.NaN : p[1]),
                        num(p == null ? Double.NaN : p[2]), verify,
                        com.terminalbane.core.CommandSurface.line(server, this));
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.ensurePresent", t);
        }
    }

    /** 【修703】坐标兜底：goodPos → 主人 → 世界出生点；全部要求有限。 */
    private double[] fallbackPos(ServerLevel server) {
        try {
            if (goodPos && com.terminalbane.core.RawEntity.posFinite(goodX, goodY, goodZ)) {
                return new double[]{goodX, goodY, goodZ};
            }
            try {
                Player owner = ownerPlayer();
                if (owner != null && com.terminalbane.core.RawEntity.posFinite(owner.getX(), owner.getY(), owner.getZ())) {
                    return new double[]{owner.getX(), owner.getY(), owner.getZ()};
                }
            } catch (Throwable ignored) {
                /* 允许：主人离线/读失败落出生点 */
            }
            var sp = server.getSharedSpawnPos();
            return new double[]{sp.getX() + 0.5D, sp.getY(), sp.getZ() + 0.5D};
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.fallbackPos", t);
            return null;
        }
    }

    /**
     * 【修703】三级再入世界（全部是**同一个实例**；日志里每一步都能看到失败原因）。
     * <ol>
     *   <li>常规 {@code addFreshEntity}；</li>
     *   <li>{@code addNewEntityWithoutEvent}：对手在 {@code EntityJoinLevelEvent} 上取消时，常规入口必然 false；</li>
     *   <li>直插三表 + tick 表：管理器方法也拒收时用；日志必须标 {@code DIRECT_TABLE}（未重建 levelCallback）。</li>
     * </ol>
     */
    private boolean readdSameInstance(ServerLevel server) {
        try {
            if (server.addFreshEntity(this)) {
                noteAdd(true, "addFreshEntity");
                return true;
            }
            String join = com.terminalbane.core.ActionLedger.lastJoinCancel();
            noteAdd(false, join == null ? "addFreshEntity=false" : "event-canceled");
        } catch (Throwable t) {
            noteAdd(false, "exception addFreshEntity：" + t.getClass().getSimpleName());
        }
        try {
            Object mgr = com.terminalbane.core.ReadSurfaceAudit.manager(server);
            if (mgr instanceof net.minecraft.world.level.entity.PersistentEntitySectionManager) {
                boolean ok = ((net.minecraft.world.level.entity.PersistentEntitySectionManager) mgr)
                        .addNewEntityWithoutEvent(this);
                if (ok) {
                    try {
                        onAddedToWorld();
                    } catch (Throwable ignored) {
                        /* 允许：Forge 钩子异常不影响“已经进表”这个事实 */
                    }
                    noteAdd(true, "BYPASS_JOIN_EVENT");
                    return true;
                }
                noteAdd(false, "manager-reject");
            } else {
                noteAdd(false, "manager-missing（" + (mgr == null ? "null" : mgr.getClass().getName()) + "）");
            }
        } catch (Throwable t) {
            noteAdd(false, "exception addNewEntityWithoutEvent：" + t.getClass().getSimpleName());
        }
        if (com.terminalbane.core.ReadSurfaceAudit.insertDirect(server, this)) {
            noteAdd(true, "DIRECT_TABLE");
            return true;
        }
        noteAdd(false, "direct-table");
        return false;
    }

    /** 日志用：有限值一位小数，非有限值直接写 NaN/Infinity。 */
    private static String num(double v) {
        return Double.isFinite(v) ? String.format("%.1f", v) : String.valueOf(v);
    }

    private boolean sanePos() {
        try {
            // 【修728】-999 哨兵也算“非法”：旧判据只看 |x|<30000，会把对手的传送哨兵记成可信坐标。
            return com.terminalbane.core.RawEntity.posFinite(getX(), getY(), getZ())
                    && Math.abs(getX()) < 30000.0D && Math.abs(getZ()) < 30000.0D
                    && getY() > -2048.0D && getY() < 4096.0D
                    && !(Math.abs(getX() + 999.0D) < 0.01D && Math.abs(getY() + 999.0D) < 0.01D
                            && Math.abs(getZ() + 999.0D) < 0.01D);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 补回 EntityTickList（对手直删 tick 表后，实体即使还在 byId 里也不会再 tick）。 */
    private void ensureTickList(ServerLevel server) {
        try {
            // 【修707】先走带验证的通路（写后读回）；失败再退回反射 add
            if (com.terminalbane.core.CommandSurface.ensureTicking(server, this)) {
                return;
            }
            Object tickList = readField(server, "f_143243_", "entityTickList");
            if (tickList == null) {
                return;
            }
            java.lang.reflect.Method add = null;
            for (String n : new String[]{"m_156908_", "add"}) {
                try {
                    add = tickList.getClass().getDeclaredMethod(n, Entity.class);
                    add.setAccessible(true);
                    break;
                } catch (Throwable ignored) {
                    /* 允许：试下一个候选名 */
                }
            }
            if (add == null) {
                return;
            }
            try {
                add.invoke(tickList, this);
            } catch (Throwable ignored) {
                /* 已 tick / 重复加入：原版会自己忽略 */
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.tickList", t);
        }
    }

    // 【修703】removalReason 的反射实现已收敛到 com.terminalbane.core.RawEntity（一份实现，写后读回自证）。

    private static Object readField(Object owner, String... names) {
        try {
            for (String n : names) {
                for (Class<?> c = owner.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    try {
                        java.lang.reflect.Field f = c.getDeclaredField(n);
                        f.setAccessible(true);
                        return f.get(owner);
                    } catch (NoSuchFieldException ignored) {
                        /* 上一层 */
                    }
                }
            }
        } catch (Throwable t) {
            /* 允许：拿不到就跳过 */
        }
        return null;
    }

    // ------------------------------------------------------------------ 存档

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (ownerUUID != null) {
            tag.putUUID("TBAnnihilationOwner", ownerUUID);
        }
        tag.putLong("TBAnnihilationTotal", totalAnnihilated);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        try {
            if (tag.hasUUID("TBAnnihilationOwner")) {
                ownerUUID = tag.getUUID("TBAnnihilationOwner");
            }
            totalAnnihilated = tag.getLong("TBAnnihilationTotal");
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AnnihilationBeast.readTag", t);
        }
    }

    @Override
    public boolean fireImmune() {
        return true;
    }

    @Override
    public boolean removeWhenFarAway(double distance) {
        return false;
    }
}
