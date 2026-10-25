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
    private static Class<?> localPlayerClassOrNull() {
        try {
            return Class.forName("net.minecraft.client.player.LocalPlayer", false, BaneCore.class.getClassLoader());
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isRealPlayer(Entity entity) {
        try {
            if (!(entity instanceof Player)) {
                return false;
            }
            if (!BaneConfig.attackFakePlayers) {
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
        try {
            if (!(entity instanceof LivingEntity) || isRealPlayer(entity)) {
                return false;
            }
            if (!BaneConfig.safeSlay) {
                return true;
            }
            if (entity instanceof net.minecraft.world.entity.animal.Animal) {
                return false;
            }
            if (entity instanceof net.minecraft.world.entity.npc.AbstractVillager) {
                return false;
            }
            if (entity instanceof net.minecraft.world.entity.animal.AbstractGolem) {
                return false;
            }
            if (entity instanceof net.minecraft.world.entity.animal.WaterAnimal) {
                return false;
            }
            if (entity instanceof net.minecraft.world.entity.ambient.AmbientCreature) {
                return false;
            }
            if (entity instanceof net.minecraft.world.entity.TamableAnimal tamable && tamable.isTame()) {
                return false;
            }
            if (entity.hasCustomName()) {
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }

    // ------------------------------------------------------------------ 通用斩杀

    /**
     * 处决单个目标（**通用**：不看目标是谁）。
     *
     * @return 是否成功（打出伤害或强制移除）
     */
    public static boolean execute(Entity target, Player attacker) {
        EntryProbe.enter("BaneCore.execute");
        LAST_OUTCOME.set(Outcome.NO_EFFECT);
        if (target == null || target == attacker) {
            return false;
        }
        // 【审查 P1-1/P1-2】安全模式与服务端边界：攻击链原来完全没有这两道闸
        if (BaneConfig.safeMode) {
            return false;
        }
        // 【P1 · 2026-10-19 · 对照模式】剑只当普通武器：处决链整体不启动（研究档要能测“普通剑”基线）
        if (BaneConfig.labMode) {
            return false;
        }
        // 【2026-10-21 · 评审 P0-2】攻击总闸关 ⇒ 处决链不启动（含追杀/连锁/预置总攻）。
        if (!BaneConfig.combatMaster) {
            return false;
        }
        try {
            if (target.level() != null && target.level().isClientSide()) {
                return false;
            }
        } catch (Throwable ignored) {
            /* 允许：拿不到 level 就按服务端处理 */
        }
        // 【车45ET · 修610】自家实体保护（硬闸，放在最前）：剑御傀儡 / 自研闪电**绝不进攻击链**。
        //   旧版没有这一层 ⇒ 攻击波及（领域/AOE）会把自家傀儡与闪电一起拖进「首刀总攻 + 永爱式收尾」，
        //   傀儡被自家按进"类型按住 30 分钟"（2026-10-03 14:11:28~30 日志铁证）。
        if (ClassOrigin.isSelfClass(target.getClass())) {
            GuardEvents.reportThrottled("selfEntity610:" + target.getClass().getName(),
                    "[修610 自家保护] 拒绝把自家实体拉进攻击链：" + target.getClass().getName());
            return false;
        }
        // 【修343-W12】①调用者来源判定：处决是攻击性 API，**只允许我方自己调**
        //   —— 防第三方 mod 直接调我方 API"借刀杀人"（此类 API 在游戏类加载器里可见）
        if (!CallerGuard.isInternalCaller("com.terminalbane.core.BaneCore")) {
            // 【修435 · 现场定因】借刀闸门**按目标类型**细化（02:48 那局的 `mio.Wrapper` 就是死在这一步）：
            //   目标是生物/玩家 ⇒ 这才是"借刀杀人"的真风险 ⇒ 照旧拦；
            //   目标是**非生物**（经验球 / 掉落物 / 其它非 LivingEntity） ⇒ 对我们只是"清理 API" ⇒
            //   放行，但**只走清理路径**（discard + 八表摘 + 移除包 + 幽灵登记），不进入攻击链。
            if (BorrowGate.isCleanableNonLiving(target)) {
                try {
                    BorrowGate.cleanup(target);
                } catch (Throwable ignored) {
                }
                return false;
            }
            BorrowGate.noteBlocked();
            CallerGuard.report("BaneCore.execute", "target=" + target.getClass().getName());
            return false;
        }
        boolean isPlayer = isRealPlayer(target);
        // 【修343-W12】②真玩家保护：**带连接的真玩家一律不处决**
        //   —— 防「诱导自家武器反打玩家」（对手伪造的假玩家 connection 为空 ⇒ 仍照旧处决，语义不变）
        try {
            if (target instanceof net.minecraft.server.level.ServerPlayer sp343 && sp343.connection != null) {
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
            /* 允许：登记只是观测，失败绝不能影响处决链本身 */
        }
        // 【审查 P0-3】只有"已移除**且**真的不在 level 里"才放过；半幽灵（字段 removed 但仍在 section）
        //   必须继续处理，否则剑/范围斩全部被这条早退挡住 ⇒ 永久杀不死。
        if (target.isRemoved() && !stillInLevel(target)) {
            return false;
        }
        // 【P2 · 2026-10-19】结构化记录：这一刀走到哪一段、结果如何、耗时多少（失败/慢才落账）
        KillTrace trace = KillTrace.begin(target);
        // 【A1 · 2026-10-19】同类目标连续打不死 ⇒ 下一刀先“总攻”拆基础设施，再走常规链（不加伤害，只换招）
        long preemptStartNanos = 0L;
        boolean preempted = false;
        if (AttackRetry.shouldPreempt(target)) {
            preemptStartNanos = System.nanoTime();
            try {
                Suppressor.hardAssault(target);
                AttackRetry.notePreempted();
                preempted = true;
                trace.mark("预置总攻");
            } catch (Throwable ignored) {
                /* 允许：总攻失败不影响常规处决链 */
            }
        }

        // 【车45EI ·修599】攻击端·两段式①「拆甲」：先开窗（让目标的读取层护体在本次处决里失效），
        //   打完再走下面的压制 / 语义击杀（第二段）。窗口 6 秒，自动过期。
        try {
            com.terminalbane.core.ArmorBreak.open(target, 6000L);
            trace.mark("拆甲");
        } catch (Throwable ignored) {
        }
        // 【车45EM ·修602】底牌：全 bypass 伤害类型（无敌/护甲/抗性/冷却全穿透）先试一手
        try {
            if (BaneConfig.deathCard && target instanceof net.minecraft.world.entity.LivingEntity tbDC
                    && ReadyGate.lethalOk()) {   // 【审查 P1-10】DeathCard 也必须过就绪门（否则可能触发掉落表未就绪崩溃）
                com.terminalbane.core.DeathCard.strike(tbDC);
                trace.mark("死卡");
            }
        } catch (Throwable ignored) {
        }

        // 0) 撤销「无敌」标记 + 剥掉一切「保命壳」（药水效果 / 伤害吸收）
        try {
            target.setInvulnerable(false);
        } catch (Throwable ignored) {
        }
        if (target instanceof LivingEntity livingShell) {
            try {
                livingShell.removeAllEffects();
            } catch (Throwable ignored) {
            }
            try {
                livingShell.setAbsorptionAmount(0.0F);
            } catch (Throwable ignored) {
            }
        }

        // 0.5) 【第32轮修195】“自定义体系”破防：清自定义无敌墙 + 自定义血量归零（专治“打不动 / 杀不死”）
        try {
            CustomDefenseBreaker.strike(target);
        } catch (Throwable ignored) {
        }
        // 【第32轮修206】omnimobs 系“面板外血量”破防（HealthManager 表→0 + 替它触发自毁链）
        try {
            OmniHealthBreaker.strike(target);
        } catch (Throwable ignored) {
        }
        trace.mark("破壁");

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
            }
        }

        // 1.5) 【第32轮修90】记下"旧血量"，杀完做顽固清扫（血藏在它自己字段里也一起改掉）
        float oldHp = -1.0F;
        if (target instanceof LivingEntity livingHp) {
            try {
                oldHp = livingHp.getHealth();
            } catch (Throwable ignored) {
            }
        }

        // 2) 真伤
        // 【第32轮修85】整段击杀流程进入"放行态"：语义改写（isDeadOrDying 等）不干扰我们自己
        byte[] semPrev = Suppressor.enterBypass();
        DamageSource source;
        try {
            source = target.damageSources().genericKill();
        } catch (Throwable t) {
            // 【CR88h】原来这一行在 try **外面**：一旦它抛异常，下面的 exitBypass 永远执行不到
            // ⇒ 该线程永久处于放行态（语义改写对它不再生效，后续击杀判定全乱）。
            // 取不到伤害源就做不了真伤链，直接成对退出并放弃本次处决。
            Suppressor.exitBypass(semPrev);
            return false;
        }
        boolean hurt = false;
        try {
            target.invulnerableTime = 0;
            // 【修422】就绪门控：未就绪时不做致死真伤（真伤会致 die ⇒ 掉落 ⇒ LootModifierManager 未就绪崩溃）
            hurt = com.terminalbane.core.ReadyGate.lethalOk() && target.hurt(source, 20000.0F);
            // 【修433 · 取长补短】手搓受伤流程兜底（学 super-steve SSUtil.forceHurt）：
            //   hurt() 被拦/被架空时，清受伤帧 + 同步层扣血 + 行为指纹改字段，把这口血实打实扣下去
            if (com.terminalbane.core.ReadyGate.lethalOk()
                    && target instanceof net.minecraft.world.entity.LivingEntity living433) {
                com.terminalbane.core.ForceHurt.escalate(living433, 20000.0F);
            } // 【第32轮修83】真伤 2000 → 20000（面板 1008 之上再兜一层，专治高血量/高减伤）
            trace.mark("真伤");
        } catch (Throwable ignored) {
        }

        // 3) 兜底写血
        if (target instanceof LivingEntity living) {
            try {
                if (living.getHealth() > 0.0F && com.terminalbane.core.ReadyGate.lethalOk()) {
                    living.setHealth(0.0F);
                    // 【修432 · 取长补短】① 行为指纹定位"血量字段"（不点名）：写试探值 → 读 getHealth() 是否跟随
                    //   ⇒ 血藏在它自己字段 / 同步数据项里也能被写掉；② 同步层兜底：把它钉在 0（防诈尸）
                    try {
                        HealthFieldProbe.writeHealth(living, 0.0F);
                    } catch (Throwable ignored) {
                    }
                    try {
                        SyncHealthPin.pinDead(living, 0.0F);
                    } catch (Throwable ignored) {
                    }
                    trace.mark("写血");
                }
            } catch (Throwable ignored) {
            }
        }

        // 3.5) 强制死亡流程（hurt 失败又还活着时，直接走 die()）
        // 【修422】就绪门控：未就绪 ⇒ 跳过 die()/forceDrops（这两步会直接触发战利品掉落）
        if (!isPlayer && target instanceof LivingEntity && !com.terminalbane.core.ReadyGate.lethalOk()) {
            com.terminalbane.core.ReadyGate.noteBlocked();
        }
        if (!isPlayer && target instanceof LivingEntity livingDie
                && com.terminalbane.core.ReadyGate.lethalOk()) {
            try {
                if (!livingDie.isDeadOrDying()) {
                    // 【第32轮修102】处决必掉：写 0 血仍读回 > 0（血表被架空）⇒ 手动补跑一遍掉落
                    //（专治「被打死却不掉东西」；正常死亡的目标不走这里，不会多掉）
                    boolean looksImmortal = false;
                    try {
                        looksImmortal = livingDie.getHealth() > 0.0F;
                    } catch (Throwable ignored) {
                    }
                    if (looksImmortal) {
                        SwordTech.forceDrops(livingDie, attacker);
                    }
                    livingDie.die(source);
                    trace.mark("die");
                }
            } catch (Throwable ignored) {
            }
        }

        // 4) 强制移除：**先走干净路径** —— KillService（幂等 + 玩家保护 + 就绪门 + 借刀面封口 + 留痕）。
        //    本段仍是"三段式"的第①段：下面 4.5 的字段直写与第 5) 段的容器手术**必须保留** ——
        //    对手可以把 levelCallback 换成空实现（那样 setRemoved 会跑完、实体却没被摘出世界）。
        boolean removed = false;
        if (!isPlayer) {
            try {
                // 【接手轮 · 复核修正】用 eraseAndReport：返回值 = **本次是否真的同步移除了**
                //   （erase 在非主线程会交主线程后立即返回，此刻 isRemoved() 仍是 false ⇒
                //    原来用 isRemoved() 推断会丢信号）。升级链路不依赖它（看血量/伤害）。
                removed = KillService.eraseAndReport(target, false);
            } catch (Throwable ignored) {
            }
            // 4.5) 【第32轮修88】字段直写：removalReason = KILLED（对方把 setRemoved 拦了也拦不住字段）
            try {
                Suppressor.forceRemovedReason(target);
            } catch (Throwable ignored) {
            }
            // 4.6) 【第32轮修90】顽固清扫（值/旗标/静态集合；学 ArcaneVortex 的组合拳）
            try {
                Suppressor.scrubStubborn(target, oldHp);
            } catch (Throwable ignored) {
            }
            trace.mark("移除/除名");
        }

        // 5) 底层除名兜底（血量没被写掉 / 伤害被拦时，掏实体存储强摘）
        boolean stillAlive = false;
        if (target instanceof LivingEntity living) {
            try {
                stillAlive = living.getHealth() > 0.0F && !living.isDeadOrDying();
            } catch (Throwable ignored) {
            }
        }
        if (!isPlayer && (stillAlive || !hurt)) {
            try {
                boolean purged = StoragePurger.purge(target.level(), target);
                removed |= purged;
                if (purged) {
                    DeepCleanup.onRemoved(target); // 【第32轮修97】命中处就是"底层清除"的实际发生地：立刻深度清理
                    trace.mark("存储强摘");
                }
            } catch (Throwable ignored) {
            }
        }
        // 5.5) 第31轮修33：**通用压制** —— 处决过的实体（按 UUID）进压制名单，
        // 若它又被加回世界 / 一直没真死 → 每 100ms 按阶梯继续处理，直到真的消失（默认 12 秒）。
        try {
            Suppressor.register(target);
            trace.mark("压制");
        } catch (Throwable ignored) {
        }
        // 【修431 · 取长补短】伤害记账：这一刀没打成（!hurt）或打完仍活着（血表被架空/被顶回）⇒ 挂账，
        // 交 HurtLedger 每 tick 补刀（前 3 次重放真伤，之后升级为硬摘）。
        try {
            if (!isPlayer && (stillAlive || !hurt)) {
                HurtLedger.owe(target, hurt ? 20000.0F : 40000.0F);
            }
        } catch (Throwable ignored) {
        }
        // 【修275】击杀播报：被剑消灭的生物在聊天栏公告（随机概念级裁决词；事件钩+强杀链双保险）
        try {
            if (!isPlayer && (hurt || removed)) {
                KillFeed.announce(target, attacker);
            }
        } catch (Throwable ignored) {
        }

        // 7) 特效
        Suppressor.exitBypass(semPrev); // 【第32轮修85】击杀流程结束，恢复语义改写的正常生效
        effects(target);
        // 【修447】永爱式收尾：体态归零 + 同 UUID/同类型全清 + 类型按住（学 ForeverUtil.killEntity）
        try {
            com.terminalbane.core.KillFinish.finish(target);
        } catch (Throwable ignored) {
        }
        // 【修277】光束轨迹已删（纯演出，用户点名下线）

        // 8) 击杀回血
        if (BaneConfig.lifesteal && attacker != null && (hurt || removed)) {
            try {
                attacker.setHealth(attacker.getMaxHealth());
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修153】风暴充能（学「DiexvDream」风暴虹吸护盾；供护盾激活）
        if (BaneConfig.swordStormShield && attacker != null && (hurt || removed)) {
            try {
                SwordTech.stormChargeOnKill(attacker);
            } catch (Throwable ignored) {
            }
        }

        // 8.5) 不死必杀：登记追杀
        if (!isPlayer && (hurt || removed) ) {
            addPursuit(target);
        }

        // 8.6) 类型追猎：登记「该类型」
        if (!isPlayer && (hurt || removed) && BaneConfig.typeHunt) {
            registerTypeHunt(target);
        }

        // 9) 无穷湮灭（单点处决后波及周围敌人；批量 / 连锁中不再触发）
        int chain = 0;
        if ((hurt || removed) && !isPlayer && BaneConfig.chainKill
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
        trace.finish(hurt, removed);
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
    public static int domain(Level level, Player player, boolean includePlayers) {
        // 【审查 P1-1/P1-2】安全模式 / 客户端边界（原来 BaneSwordItem 的客户端分支会真的跑攻击链）
        if (level == null || player == null || BaneConfig.safeMode || BaneConfig.labMode
                || !BaneConfig.combatMaster || level.isClientSide()) {
            return 0; // 【P1 · 对照模式】范围处决同样不启动
        }
        int count = 0;
        BULK.set(Boolean.TRUE);
        try {
            int limit = Math.max(1, BaneConfig.sweepLimit);

            // ① 近扫：范围内所有非玩家、非友军目标
            AABB near = player.getBoundingBox().inflate(BaneConfig.attackRange);
            List<LivingEntity> mobs = level.getEntitiesOfClass(LivingEntity.class, near,
                    e -> e != player && !(e instanceof Player) && isAutoSlayable(e));
            for (LivingEntity mob : mobs) {
                if (count >= limit) {
                    break;
                }
                hitBolts(mob); // 【第32轮修136】右键处决命中 → 雷电（学「永爱之刃」的右键击中雷电）
                if (execute(mob, player)) {
                    count++;
                }
            }

            // ② 远扫（强敌狙击 = 怪物 / 高血生物）
            AABB far = player.getBoundingBox().inflate(BaneConfig.specialRange);
            List<LivingEntity> special = level.getEntitiesOfClass(LivingEntity.class, far,
                    e -> e != player && !(e instanceof Player) && isAutoSlayable(e)
                            && (e instanceof net.minecraft.world.entity.monster.Enemy
                            || e.getMaxHealth() >= 100.0F));
            for (LivingEntity entity : special) {
                if (count >= limit) {
                    break;
                }
                hitBolts(entity); // 【第32轮修136】远扫命中 → 雷电
                if (execute(entity, player)) {
                    count++;
                }
            }

            // ③.5）靶向·其他实体：非生物实体（铠甲架 / 画 / 矿车 / 船 / 展示框…）一并清除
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
                        count++;
                    } catch (Throwable ignored) {
                    }
                }
            }

            // ③ 潜行连坐：连玩家一起处决 —— **仅假玩家**；带连接的真玩家一律保护（execute 的修343-W12 闸）
            if (includePlayers) {
                int skipped = 0;
                List<Player> others = level.getEntitiesOfClass(Player.class, near, p -> p != player);
                for (Player other : others) {
                    if (count >= limit) {
                        break;
                    }
                    if (isRealPlayer(other)) {
                        skipped++;
                        continue;
                    }
                    if (execute(other, player)) {
                        count++;
                    }
                }
                if (skipped > 0) {
                    GuardEvents.reportThrottled("pvp343w12",
                            "[P1 PVP] 连坐跳过真玩家 " + skipped + " 个（真玩家受保护；只有假玩家可处决）");
                }
            }
        } catch (Throwable ignored) {
        } finally {
            BULK.set(Boolean.FALSE);
        }
        return count;
    }

    // ------------------------------------------------------------------ 不死必杀（追杀补刀）

    /** 把目标加入追杀名单（每 0.4 秒补刀一次、最多 8 次，直到它真正从实体表消失）。 */
    private static void addPursuit(Entity target) {
        try {
            if (target == null || target instanceof Player) {
                return;
            }
            PURSUIT.put(target, new long[]{8L, TrustedClock.monoMillis() + 400L});
        } catch (Throwable ignored) {
        }
    }

    /** 追杀 tick（由服务端每 tick 调用；名单为空时零开销）。 */
    public static void tickPursuit() {
        try {
            // 【2026-10-20】安全/研究档：不追杀、不补刀（研究档要普通武器基线）。
            if (BaneConfig.safeMode || BaneConfig.labMode || !BaneConfig.combatMaster) {
                return;
            }
            if (PURSUIT.isEmpty()) {
                return;
            }
            // 【修626-BW】原为 "if (!<常量>) { … }" 的死块（常量恒真 ⇒ 永不执行），已移除
            long now = TrustedClock.monoMillis();
            // 【2026-10-20】synchronizedMap + WeakHashMap 迭代不安全（WeakHashMap 自身也会被 GC 清理）：
            //   这里先做快照，再在快照上遍历；删除走 map.remove（不在迭代器上改）。
            java.util.List<java.util.Map.Entry<Entity, long[]>> snapshot;
            synchronized (PURSUIT) {
                snapshot = new java.util.ArrayList<>(PURSUIT.entrySet());
            }
            for (java.util.Map.Entry<Entity, long[]> entry : snapshot) {
                Entity entity = entry.getKey();
                long[] state = entry.getValue();
                if (entity == null || state == null) {
                    if (entity != null) {
                        PURSUIT.remove(entity);
                    }
                    continue;
                }
                if (now < state[1]) {
                    continue;
                }
                boolean gone;
                try {
                    gone = entity.isRemoved() && !stillInLevel(entity);
                } catch (Throwable t) {
                    gone = true;
                }
                if (gone || state[0] <= 0L) {
                    PURSUIT.remove(entity);
                    continue;
                }
                state[0]--;
                state[1] = now + 400L;
                try {
                    forceSlay(entity);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 强制抹除（追杀专用；静默、不依赖任何被覆盖的流程）。 */
    private static boolean forceSlay(Entity target) {
        try {
            try {
                target.setInvulnerable(false);
            } catch (Throwable ignored) {
            }
            // 【第32轮修195】“自定义体系”破防（追杀补刀同样拆壳）
            try {
                CustomDefenseBreaker.strike(target);
            } catch (Throwable ignored) {
            }
            // 【第32轮修206】omnimobs 系“面板外血量”破防（追杀补刀同样执行）
            try {
                OmniHealthBreaker.strike(target);
            } catch (Throwable ignored) {
            }
            if (target instanceof LivingEntity living) {
                // 【接手轮 · 复核 P1-2】自家写血同样要开 bypass（否则被自家 LivingEntityHealthGateMixin 取消）
                byte[] semPrevWrite = Suppressor.enterBypass();
                try {
                    if (living.getHealth() > 0.0F) {
                        living.setHealth(0.0F);
                    }
                } catch (Throwable ignored) {
                } finally {
                    Suppressor.exitBypass(semPrevWrite);
                }
                try {
                    living.removeAllEffects();
                } catch (Throwable ignored) {
                }
            }
            try {
                // 【接手轮】干净路径统一走 KillService（原来直调 setRemoved(KILLED)；KILLED 与 DISCARDED
                //   在 1.20.1 都是 shouldDestroy=true，且本仓库没有任何地方读 getRemovalReason()）。
                KillService.erase(target);
            } catch (Throwable ignored) {
            }
            try {
                DeepCleanup.onRemoved(target); // 【第32轮修97】兜底移除：顺带深度清理
                return StoragePurger.purge(target.level(), target);
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 实体是否还在它所在维度的实体表里（按对象身份比对；服务端维度）。
     *  <p>【2026-10-20】原来遍历全维度实体做身份比对（O(N)，追杀/处决热路径调用）；
     *  改为 UUID 的 O(1) 查表 + 身份校验（同 UUID 但被换实例仍然算“不在”）。 */
    private static boolean stillInLevel(Entity entity) {
        try {
            if (entity.level() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
                Entity found = serverLevel.getEntities().get(entity.getUUID());
                return found == entity;
            }
        } catch (Throwable ignored) {
            /* 允许：查表异常按“不在”处理，交给后续清理链 */
        }
        return false;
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
     * 【第31轮修71】命中即劈闪电（仿 ArcaneVortex 的 {@code FoxBlade#summonLightningBolts}）。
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
        try {
            if (target == null || !BaneConfig.hitLightning || target instanceof Player) {
                return;
            }
            if (!(target.level() instanceof ServerLevel server)) {
                return;
            }
            // 【第32轮修136】防重复（学「永爱之刃」）：目标处 2.5 格内已有我方闪电 → 本次不再劈（防"同一点连环劈"刷屏）。
            try {
                if (!server.getEntitiesOfClass(com.terminalbane.entity.TerminalBolt.class,
                        new net.minecraft.world.phys.AABB(
                                // 【修310】去重半径 2.5 → 5.0（用户反馈闪电太多：同区域不再连环劈）
                                target.getX() - 5.0D, target.getY() - 5.0D, target.getZ() - 5.0D,
                                target.getX() + 5.0D, target.getY() + 5.0D, target.getZ() + 5.0D)).isEmpty()) {
                    return;
                }
            } catch (Throwable ignored) {
            }
            // 批量/连锁模式下自动降噪（否则一刀扫一片时会有几十道闪电）
            int count = bulk() || Boolean.TRUE.equals(CHAIN.get())
                    ? 1 : Math.max(1, Math.min(8, BaneConfig.hitLightningCount));
            java.util.Random rnd = new java.util.Random();
            for (int i = 0; i < count; i++) {
                // 【第31轮修74】优先用**我们自己的闪电实体**（照它家的 RainbowLightningBolt）：
                // 它能带 useType 配色（3=彩虹），并由专属渲染器 TerminalBoltRenderer 绘制。
                net.minecraft.world.entity.LightningBolt bolt = null;
                try {
                    bolt = com.terminalbane.TerminalBaneMod.TERMINAL_BOLT.get().create(server);
                    if (bolt instanceof com.terminalbane.entity.TerminalBolt tb) {
                        tb.setUseType(BaneConfig.hitLightningUseType);
                    }
                } catch (Throwable ignored) {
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
                bolt.moveTo(target.getX() + ox, target.getY() - 1.0D, target.getZ() + oz); // 【第32轮修137】y-1（照永爱）
                bolt.setVisualOnly(BaneConfig.hitLightningVisualOnly);
                server.addFreshEntity(bolt);
                try {
                    com.terminalbane.client.ColoredBolts.mark(bolt.getId());
                } catch (Throwable ignored) {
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
                // 【修447】击杀闪电照「永爱之刃」形态：每次必劈 + 多道彩虹环绕（见 ForeverBolts）
                if (BaneConfig.slayLightning && !(target instanceof Player)
                        && (BaneConfig.slayLightningLikeForever || (!quiet && slayAllowed(target)))) {
                    try {
                        com.terminalbane.core.ForeverBolts.slayBurst(server, target);
                    } catch (Throwable ignored) {
                    }
                }
                // 【第32轮修106】命中碎片（学「DiexvDream」体素剑的 Shard 爆散）
                try {
                    SwordTech.shardFx(server, target);
                } catch (Throwable ignored) {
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
}