package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 通用压制器（第31轮修33）：**把"被处决了却还活着"的目标压制到真正消失**。
 * <p>
 * 设计原则（与全项目一致）：**不看名字、不认 mod、没有任何名单**。
 * 只看两个客观事实：
 * <ol>
 *   <li>它是我们**刚刚处决过**的那个实体（按 {@link Entity#getUUID()} 认，不看类名）；</li>
 *   <li>它**又出现在了世界里**（被重新加回 / 从没真的离开）。</li>
 * </ol>
 * 手段是一条**越往后越硬**的阶梯（每"回来一次"就提升一级）：
 * <pre>
 *   L1：撤销无敌 + 清无敌帧 + 剥掉所有正面效果 / 伤害吸收 + 血量上限压回正常
 *   L2：写血 0 → die() → setRemoved(KILLED) → discard()
 *   L3：从**全部维度**的实体容器里摘除（StoragePurger 深度清扫）
 *   L4：清空骑乘/被骑乘关系 + 再摘一次（防止"附着在别的实体上"）
 * </pre>
 * 压制期内（默认 12 秒）每 100ms 扫一次，超时自动放行（不会长期干扰世界）。
 */
public final class Suppressor {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger("TerminalBane-Suppress");

    /** UUID → [到期时刻ms, 当前等级, 命中次数] */
    static final Map<UUID, long[]> LIST = new ConcurrentHashMap<>();
    /** 【第32轮修97】UUID → 最后一次见到的实体弱引用（"确认消失"时对残留做最后一遍深度清理用）。 */
/** 目标最后可见位置（【修413】套容器保护壳）。 */
    private static final Map<UUID, java.lang.ref.WeakReference<Entity>> LAST_SEEN =
            ContainerShield.map(new ConcurrentHashMap<UUID, java.lang.ref.WeakReference<Entity>>(),
                    "Suppressor.LAST_SEEN");
    /** 【第32轮修100】UUID → 目标显示名（供客户端 Boss 条清道夫按名移除残留血条）。 */

    // ==== 【第32轮修245 拆巨石】类型清场域已迁 TypePurge；以下为兼容门面（外部 API 零改动） ====
    static void noteTypeHit(String cls, long now) {
        TypePurge.noteTypeHit(cls, now);
    }
    /** 【修622】带实体上下文的入案门面（PurgeKit 等批量支路用）。 */
    static void noteTypeHit(Entity e, long now) {
        TypePurge.noteTypeHit(e, now);
    }
    public static void sweepType(String className, long ms) {
        TypePurge.sweepType(className, ms);
    }
    public static boolean typeBanned(String className) {
        return TypePurge.typeBanned(className);
    }
    private static void sweepTypes(MinecraftServer server, long now) {
        TypePurge.sweepTypes(server, now);
    }

    private static final AtomicLong LAST_LOG = new AtomicLong(0L);
    private static long lastSweep;
    /** 【第32轮修199】线程再打断节拍。 */
    private static int threadSweepTick;

    private Suppressor() {
    }

    /** 处决目标后登记（压制期内持续压制）。 */
    /** 【修626-V C1】当前"记忆"里的目标 UUID 快照（记忆对账用）。 */
    public static java.util.Set<UUID> trackedUuids() {
        try {
            return new java.util.HashSet<UUID>(LIST.keySet());
        } catch (Throwable t) {
            return new java.util.HashSet<UUID>();
        }
    }

    /**
     * 【修1080】登记查证：该 UUID 当前是否真的在压制名单里（只读，不拷贝、无副作用）。
     * BaneCore 的台账「压制」标记用它核实——旧版 register 是 void 且内部有多个拒绝出口
     * （suppressKill 总闸/盟友/幽灵），拒绝时台账照样记「压制」⇒ 留痕失真。
     */
    public static boolean tracked(java.util.UUID id) {
        try {
            return id != null && LIST.containsKey(id);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修626-V C1】把一个已经不在世界里的目标从我们的记忆里摘掉（治"打幽灵"）。 */
    public static boolean dropUuid(UUID id) {
        try {
            if (id == null) {
                return false;
            }
            boolean any = LIST.remove(id) != null;
            try {
                SEALS.remove(id);
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#dropUuid", ignored);
            }
            try {
                LAST_SEEN.remove(id);
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#dropUuid", ignored);
            }
            try {
                DONE_DEPARTED.remove(id);
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#dropUuid", ignored);
            }
            return any;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修1120】已有压制状态是否应当"保留等级、只续期"。
     *
     * <p>判据抽成独立方法只为**可回归测试**（{@code register()} 需要真 Entity，单测造不出来）。
     * 语义：等级已经爬到 2 以上 ⇒ 绝不允许被高频重登记打回起点。
     *
     * @param prev 表里已有的状态行（8 元 long[]）；null / 长度不足 / 等级 ≤2 ⇒ false
     */
    static boolean keepLevel(long[] prev) {
        return prev != null && prev.length >= 8 && prev[1] > 2L;
    }

    public static void register(Entity target) {
        try {
            if (!BaneConfig.suppressKill || target == null) {
                return;
            }
            // 【只排除自己】显式攻击目标不再按玩家/自家实体/盟友类型拒登记。
            if (!AttackScope.isAttackTarget(target)) {
                if (BaneCore.isRealPlayer(target)
                        || com.terminalbane.core.ClassOrigin.isSelfClass(target.getClass())) {
                    return; // 【第32轮修200】非攻击路径：自家实体（雷霆等）不进压制名单
                }
                // 【修662】盟友实体不登记压制（否则一次误伤/旧名单会把友军永久拖进清场链）
                if (AllyMods.isAllyEntity(target)) {
                    return;
                }
            }
            // 【CR85r · 2026-10-23】★幽灵不登记★：实机 10:32 局，打一个"世界清单里已经不存在"的目标时
            //   每次攻击都会把它重新登记进 LIST ⇒ 记忆对账 6 秒后又摘掉 ⇒ 台账每 25 秒一条
            //   「记忆对账：摘掉 1 条」（10:35:19 / 10:35:40 / 10:36:07 三连）。登记前先看它是否还在世界里。
            try {
                // 【修654g · 审计 K-01】半幽灵（isRemoved 但世界表里还在）仍要登记，否则压制链断。
                if (target.isRemoved() && !BaneCore.stillInLevel(target)) {
                    SilentWatch.count("Suppressor#ghostRegister");
                    return;
                }
                if (!BaneCore.stillInLevel(target)) {
                    SilentWatch.count("Suppressor#ghostRegister");
                    return;
                }
            } catch (Throwable ignored) {
                // 允许：判据异常时按“可能还在”处理（继续登记，行为与旧版一致）
            }
            boolean reviver200 = isReviverLikely(target); // 【第32轮修200】复活型标志（只有它进入“隔离期”）
            // 【第32轮修204】通用复活锁：同 UUID 被清掉后又回来 → 自动升级为“复活型”（隔离+类型清场），不再依赖点名
            if (!reviver200 && BaneConfig.respawnLock && tombstoneHit(target.getUUID())) {
                reviver200 = true;
                // 【A2 · 2026-10-19】同类型 60 秒内被重建 ≥3 次 ⇒ 升级为类型按住（治“重建速度 ≥ 清除速度”）
                RebuildWatch.onTombstoneHit(target);
                GuardEvents.reportThrottled("reborn204:" + target.getClass().getName(),
                        "【通用复活锁】" + target.getClass().getName() + " 被杀后同实体又回来 → 自动按“复活型”处理（隔离+类型清场）");
                LOG.info("[TerminalBane] 【通用复活锁】{}（{}）被杀后同实体又回来 → 自动按“复活型”处理（隔离+类型清场）",
                        target.getClass().getName(), target.getUUID());
            }
            // 【修1120】★不许降级★：12-12 局实证等级序列是
            //   2→3→4→5→6 → 2→3→4 → 2→3→4→5→6，永远升不到顶。
            //   原因就是这里无条件 `LIST.put(..., 2L, ...)`，而两个高频调用点（BaneCore 每次攻击、
            //   KillStateMachine **每 tick**）都会进来 ⇒ 刚爬到 L5/L6（类型连坐，唯一能压住
            //   "重建快于清除"的手段）就被拍回 L2，阶梯等于白爬。
            //   已在表内且等级更高 ⇒ 只续期，不动等级、不重跑封印/幽灵登记/hardAssault。
            java.util.UUID tid = target.getUUID();
            long until = TrustedClock.monoMillis() + Math.max(1000L, BaneConfig.suppressSeconds * 1000L);
            long[] prev = LIST.get(tid);
            if (keepLevel(prev)) {
                if (until > prev[0]) {
                    prev[0] = until; // 只延长压制期
                }
                if (reviver200 && prev[7] == 0L) {
                    prev[7] = 1L;    // 后来才被判定为复活型 ⇒ 补一次总攻（首刀那次没赶上）
                    try {
                        hardAssault(target);
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#register", ignored);
                    }
                }
                return;
            }
            LIST.put(tid, new long[]{
                    until,
                    2L, 0L, 0L, 0L, 0L, 0L, reviver200 ? 1L : 0L}); // 【第32轮修205】数组 8 元：[6]=隔离计时（0=未开始）、[7]=复活型标记（放行判定读 [7]）；修40：直接从等级 2 起步
            refreshSeal(target, SEAL_MS); // 第31轮修39：登记时同时开"同类型+同位置"的生成封印
            // 【修1284】★登记 ≠ 已经清掉★：原来这里无条件 rememberGhost，于是"只是被登记/被范围清场扫到"
            //   的实体（某状态模组 / 外部模组 这类正常生物）也进了 10 分钟幽灵名单 ⇒ 客户端被当场摘除 ⇒ 放出来看不见。
            //   幽灵只该由"服务端确认真摘掉了"的路径登记（BaneCore / RemovalLadder / 清掉落物 等）。
            // 【第32轮修199】“复活型”目标（隐藏类 / 自定义血量 API）：首刀即总攻（全阶梯 + 拆回调 + 拆登记 + 类型清场）
            try {
                if (reviver200) {
                    hardAssault(target);
                }
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#register", ignored);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#register", ignored);
        }
    }
// ==================================================================================
    // 第31轮修39：**生成封印**（对付"换个新实例（新 UUID）重生"）
    // ==================================================================================

    /**
     * 第31轮修40：**血量写入闸门**的旁路开关。
     * <p>压制期间，任何"给它回血"的写入（{@code setHealth}/{@code heal}）都会被
     * {@code LivingEntityHealthGateMixin} 拦下；只有我们自己写血 0 时把这一位打开。
     * <p>用 ThreadLocal 而不是静态布尔：写入可能来自服务端线程或"守护线程"，不能互相干扰。
     */
    public static final ThreadLocal<byte[]> BYPASS = ThreadLocal.withInitial(() -> new byte[]{0});

    /**
     * 第31轮修41：是否允许"主动把目标从服务端 tick 表里摘除"。
     * <p>默认 false —— 实测这招会让某些第三方 tick 表 mixin 混入 null 实体，
     * 导致客户端 tick 循环 NPE 崩溃。冻 tick（两个 GateMixin）已经能实现同样效果。
     */
    private static final boolean BANE_TICKLIST_PULL = false;

    /** 我们自己写血量时用：是否处于"放行"状态。 */
    public static boolean bypassOn() {
        try {
            return BYPASS.get()[0] != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 【第32轮修85】语义击杀
    //借鉴通用做法 的 coremod 手段：把「已死 / 0 血」的判定**接管**到我们自己手里。
    //对我们"亲手处决过 / 被类型连坐"的目标，下面三个原版方法将统一汇报"已死"：
    // getHealth()=0、isAlive()=false、isDeadOrDying()=true ⇒所有调用方（原版 AI、渲染、
    //以及对手自己的"保护/复活"逻辑）都会认为它已经死了，不必跟它的各种"不死壳"硬碰。
    //我们自己读写目标时用 enterBypass()/exitBypass() 放行，避免把自己的击杀流程也骗到。

    /** 【第32轮修85】进入"我们自己读写"放行态（可嵌套：返回旧值，退出时用 exitBypass 恢复）。 */
    /**
     * 【P0-3-2026-10-30 实机】当前线程是否处于"改血"的自家写血路径。
     * <p>钉血从 `LivingEntity#handler$…healthPinBeforeBaseTick` 进入时，栈上第一个非框架帧是
     * 目标模组实体类，`CallerGuard` 会把自家写血判成借刀（实机 19:29:14 / 19:31:30 两条 F1）。
     */
    private static boolean insidePinPath() {
        try {
            return com.terminalbane.core.HealthOnlyAttack.insideOwnPinHandler();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修626-AY · F1】★安全★：放行态是"我们自己的保护开关"，**必须校验调用者**。
     *  <p>漏洞（审计发现）：它原是 `public static` 且无校验 —— 对手一句反射
     *  {@code Class.forName("com.terminalbane.core.Suppressor").getMethod("enterBypass").invoke(null)}
     *  就能在自己做致命写入时**把我们全部保护放行**。现在：非我方调用 ⇒ **不改状态**（返回当前值的令牌）
     *  ＋告警＋台账。 */
    public static byte[] enterBypass() {
        return new byte[]{enterBypassToken()};
    }

    /**
     * 【修1119】热路径版：返回"进入前的放行态"（true=原本就放行）。
     *
     * <p>为什么加这个：{@code enterBypass()} 每次要 {@code new byte[1]} 只为把旧值带出去，
     * 而它的 7 个调用点全在"每次攻击 / 每次写血"的路径上（{@code HealthOnlyAttack} ×2、
     * {@code BaneCore} ×2、{@code KillFinish}、{@code CausalMirror}、{@code Suppressor} 自身）。
     * 布尔版零分配，语义完全等价；{@code byte[]} 版保留给反射契约与外部调用方。
     */
    public static boolean enterBypassFast() {
        return enterBypassToken() != 0;
    }

    /** 放行态令牌本体（byte 而非数组，避免热路径分配）。 */
    private static byte enterBypassToken() {
        try {
            // 【P0-3-2026-10-30 实机】钉血路径从 `LivingEntity#handler$…healthPinBeforeBaseTick`
            //   进入时，栈上第一个非框架帧是**目标模组实体类**，旧判据把自家写血当成"借刀"拒掉
            //   （19:29:14 / 19:31:30 两条 [修626-AY F1] 就在起钉后 1 秒）。这里放行"钉死名单内"这一条。
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.Suppressor") && !insidePinPath()) {
                byte cur = 0;
                try {
                    cur = BYPASS.get()[0];
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#enterBypass", ignored);
                }
                GuardEvents.reportThrottled("bypassReject",
                        "[修626-AY F1] 拦下**非我方**对 Suppressor.enterBypass 的调用 ⇒ 未开启放行态（防「保护被关」）");
                try {
                    ActionLedger.record("bypassReject", "拒绝第三方调用 enterBypass（调用者不在我方栈内）");
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#enterBypass", ignored);
                }
                return cur;
            }
            byte[] g = BYPASS.get();
            byte prev = g[0];
            g[0] = 1;
            return prev;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 【第32轮修85】退出放行态（恢复进入前的值）。 */
    public static void exitBypass(byte[] prev) {
        try {
            BYPASS.get()[0] = (prev != null && prev.length > 0) ? prev[0] : 0;
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#exitBypass", ignored);
        }
    }

    /** 【修1119】{@link #enterBypassFast()} 的对称退出（零分配）。 */
    public static void exitBypass(boolean prev) {
        try {
            BYPASS.get()[0] = (byte) (prev ? 1 : 0);
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#exitBypass", ignored);
        }
    }

    /**
     * 【第32轮修85】这个实体在"语义"上是否已经被我们判定为死亡。
     * <p>命中条件（客观、无名单）：<b>它是我们亲手处决过的</b>（UUID 在压制名单里）或
     * <b>它的类型被连坐</b>（TypePurge.TYPE_SWEEP）。其余一律返回 false（绝不误伤）。
     */
    public static boolean semanticDead(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            if (bypassOn()) {
                return false; // 我们自己读写目标时放行（否则 escalate 里 "isDeadOrDying()" 会骗到我们自己）
            }
            if (BaneCore.isRealPlayer(e) || BaneCore.isStructuralRealPlayer(e)) {
                return false;
            }
            // 【20261222 · 建议 7.3】ERASED 状态是比"压制名单"更硬的真源：
            //   处决成功后即使语义击杀开关被改、或对手覆写 isAlive/getHealth，
            //   引擎与对手读到的仍是"已死"（TB 自己通过 bypassOn 看真值）。
            if (KillStateTable.isErased(e)) {
                return true;
            }
            if (!BaneConfig.semanticKill || !BaneConfig.suppressKill) {
                return false;
            }
            // 【修1047】★"改血"的目标也要报已死★
            //   12-01 局实证：healthOnlyMode 下按修958 **不登记压制名单**（register 会绕过改血），
            //   而本方法只认压制名单 / 类型连坐 ⇒ `isDeadOrDying()` 仍然是目标自己覆写的 false
            //   ⇒ 原版 `LivingEntity.tick()` 里 `if (isDeadOrDying()) deathTime++` 永不进入
            //   ⇒ 血已写 0 却"站着不死"（外部实体 从起钉到真被移除拖了 66 秒）。
            //   钉住 = 我们已经判定它该死了 ⇒ 语义层必须一致，否则整套"改血"是空转。
            if (e instanceof LivingEntity && HealthTakeover.pinned((LivingEntity) e)) {
                return true;
            }
            if (LIST.isEmpty() && TypePurge.TYPE_SWEEP.isEmpty()) {
                return false;
            }
            if (typeBanned(e.getClass().getName())) {
                return true;
            }
            long[] st = LIST.get(e.getUUID());
            return st != null && st.length >= 2 && st[1] >= 2L;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【第32轮修87】把"死亡"写进**同步数据**（客户端血条 / 读 synched 的 mod 也会看到 0 血）。
     * <p>
     * 写法对比（借鉴通用做法）：他们不光管服务端的 {@code getHealth}，还用 AT 打开
     * {@code LivingEntity.f_20961_}（DATA_HEALTH_ID）去动同步数据；我们这一步做同样的事：
     * 把 {@code SynchedEntityData} 里的血量项强写 0（{@code force=true} 会立刻同步给所有客户端）。
     * <p>失败只跳过（一次性记日志），绝不影响其它手段。
     */
    private static volatile java.lang.reflect.Field DATA_HEALTH_ID_F;
    private static volatile java.lang.reflect.Method SYNC_SET_M;
    /** 【第32轮修198】命中的 set 是否为 3 参版本（true=带 force）。 */
    private static volatile boolean SYNC_SET_FORCE;
    private static volatile boolean syncDeathBroken;

    // ------------------------------------------------------------------ 【第32轮修88】字段直写（对齐通用字段直写做法）
    /**
     * 【第32轮修88】把 {@code Entity.removalReason} 字段**直接写**成 KILLED。
     * <p>
     * 借鉴通用做法 的"AT 打开字段直写"思路：某些实体把 {@code setRemoved()} 方法重写/拦掉（调了没用），
     * 但**字段**还老实躺在那里 —— 直接把字段置成 KILLED，{@code isRemoved()} 立刻变 true，
     * 绕过一切方法层面的拦截。（我们仍旧先走正常的 setRemoved/discard，这一刀只是补强。）
     */
    private static volatile java.lang.reflect.Field REMOVAL_REASON_F;
    private static volatile boolean removalReasonBroken;

    /** 直接写 removalReason = KILLED（失败只跳过）。 */
    public static void forceRemovedReason(Entity e) {
        try {
            if (removalReasonBroken || e == null) {
                return;
            }
            if (REMOVAL_REASON_F == null) {
                // 【CR88o · 2026-10-27】★原实现只有「Entity.class.getDeclaredField」一条路★
                //   实机铁证（18:49:10 latest_game.log）：
                //     [CR85e 静默定因] Suppressor#forceRemovedReason 首次：NoSuchFieldException: removalReason
                //     ← Suppressor.forceRemovedReason:304 ← EntityPurgeClient.purgeClientGhosts:418
                //   而 SRG jar 里该字段确实叫 f_146795_ 且**就声明在 Entity 本类**
                //   （javap: private net.minecraft.world.entity.Entity$RemovalReason f_146795_;）——
                //   说明运行期 Entity.class 拿到的那个 Class 对象与离线 srg 不同（重映射/改写）。
                //
                //   现在改成三层兜底，并**把每次失败的名字与原因都记下来**（原来只报第一个名字，
                //   第二个 f_146795_ 为什么失败完全看不到 ⇒ 无从判读）：
                //     ① Entity.class.getDeclaredField（原名）
                //     ② 沿**实例实际类**的父类链找（对手实体可能自己声明了同名字段）
                //     ③ 沿实例实际类的父类链按「类型是 Entity$RemovalReason」找唯一字段
                java.lang.reflect.Field f = findField(Entity.class, "removalReason", "f_146795_");
                if (f == null && e != null) {
                    f = findField(e.getClass(), "removalReason", "f_146795_");
                }
                if (f == null && e != null) {
                    f = findByType(e.getClass(), net.minecraft.world.entity.Entity.RemovalReason.class);
                }
                if (f != null) {
                    try {
                        f.setAccessible(true);
                        REMOVAL_REASON_F = f;
                    } catch (Throwable t) {
                        SilentWatch.count("Suppressor#forceRemovedReason.setAccessible", t);
                    }
                }
                if (REMOVAL_REASON_F == null) {
                    removalReasonBroken = true;
                    LOG.info("[TerminalBane] removalReason 直写不可用（三种找法都失败；"
                            + "Entity 字段名=" + dumpEntityFieldNames() + "）");
                    return;
                }
            }
            Object cur = REMOVAL_REASON_F.get(e);
            if (cur == null) {
                REMOVAL_REASON_F.set(e, Entity.RemovalReason.KILLED);
            }
        } catch (Throwable t) {
            removalReasonBroken = true;
        }
    }

    /**
     * 【CR88o】沿类链找字段：先 getDeclaredField，找不到就上父类（原来只查一层）。
     *
     * @return 找到的字段（已跳过不可访问的），都没有则 null
     */
    private static java.lang.reflect.Field findField(Class<?> start, String... names) {
        for (String n : names) {
            for (Class<?> c = start; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField(n);
                    if (f != null) {
                        return f;
                    }
                } catch (Throwable ignored) {
                    /* 允许：这个名字在本层没有 ⇒ 继续往上/换名，属正常探测 */
                }
            }
        }
        return null;
    }

    /**
     * 【CR88o】按**字段类型**找唯一字段（对手把名字改了也能找到）。
     *
     * @return 唯一命中则返回，0 个或多个都不猜（返回 null）
     */
    private static java.lang.reflect.Field findByType(Class<?> start, Class<?> type) {
        java.lang.reflect.Field hit = null;
        for (Class<?> c = start; c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (!type.isAssignableFrom(f.getType())) {
                    continue;
                }
                if (hit != null) {
                    return null;   // 不唯一 ⇒ 不猜（猜错会写坏别的字段）
                }
                hit = f;
            }
        }
        return hit;
    }

    /** 【CR88o】把 Entity 里所有含 "emoval"/"146795" 的字段名打出来（诊断用，只在彻底失败时调一次）。 */
    private static String dumpEntityFieldNames() {
        try {
            StringBuilder sb = new StringBuilder();
            for (java.lang.reflect.Field f : Entity.class.getDeclaredFields()) {
                String n = f.getName();
                if (n.contains("emoval") || n.contains("146795")) {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(n);
                }
            }
            return sb.length() == 0 ? "(无匹配)" : sb.toString();
        } catch (Throwable t) {
            return "(dump 失败:" + t.getClass().getSimpleName() + ")";
        }
    }

    /** 把目标的同步血量写 0（客户端侧一致）。 */
    public static void syncDeathData(Entity e) {
        try {
            if (syncDeathBroken || !(e instanceof LivingEntity le)) {
                return;
            }
            if (DATA_HEALTH_ID_F == null) {
                // 【P0-2026-10-30 实机】1.20.1 运行时这两个名字都不存在（javap 实测 0 命中），
                //   旧写法则每次 escalate 都抛 NoSuchFieldException ⇒ 同步血量归零整条静默失效
                //   （本局 game.log:617）。改为按**类型 + 名字含 health** 反查，再退回已知名。
                for (String n : new String[]{"f_20920_", "DATA_HEALTH_ID", "f_20961_", "DATA_HEALTH"}) {
                    try {
                        java.lang.reflect.Field f = LivingEntity.class.getDeclaredField(n);
                        f.setAccessible(true);
                        DATA_HEALTH_ID_F = f;
                        break;
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#syncDeathData", ignored);
                    }
                }
                if (DATA_HEALTH_ID_F == null) {
                    // 反查：LivingEntity 里所有 EntityDataAccessor<Float> 静态字段，取名字含 health 的第一个。
                    try {
                        for (java.lang.reflect.Field f : LivingEntity.class.getDeclaredFields()) {
                            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                                continue;
                            }
                            if (!net.minecraft.network.syncher.EntityDataAccessor.class.isAssignableFrom(f.getType())) {
                                continue;
                            }
                            String ln = f.getName().toLowerCase(java.util.Locale.ROOT);
                            if (ln.contains("health")) {
                                f.setAccessible(true);
                                DATA_HEALTH_ID_F = f;
                                LOG.info("[TerminalBane] 同步血量通道已按类型反查定位：{}", f.getName());
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#syncDeathData.probe", ignored);
                    }
                }
                if (DATA_HEALTH_ID_F == null) {
                    syncDeathBroken = true;
                    LOG.info("[TerminalBane] 同步血量归零不可用（按类型反查也没找到，跳过；不影响其它手段）");
                    return;
                }
            }
            if (SYNC_SET_M == null) {
                // 【第32轮修198】修方法解析：3参（SRG m_276349_ / dev set）优先 → 回退2参（SRG m_135381_ / dev set）
                try {
                    SYNC_SET_M = net.minecraft.network.syncher.SynchedEntityData.class.getDeclaredMethod(
                            "m_276349_", net.minecraft.network.syncher.EntityDataAccessor.class, Object.class, boolean.class);
                    SYNC_SET_FORCE = true;
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#syncDeathData", ignored);
                }
                if (SYNC_SET_M == null) {
                    try {
                        SYNC_SET_M = net.minecraft.network.syncher.SynchedEntityData.class.getDeclaredMethod(
                                "set", net.minecraft.network.syncher.EntityDataAccessor.class, Object.class, boolean.class);
                        SYNC_SET_FORCE = true;
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#syncDeathData", ignored);
                    }
                }
                if (SYNC_SET_M == null) {
                    try {
                        SYNC_SET_M = net.minecraft.network.syncher.SynchedEntityData.class.getDeclaredMethod(
                                "m_135381_", net.minecraft.network.syncher.EntityDataAccessor.class, Object.class);
                        SYNC_SET_FORCE = false;
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#syncDeathData", ignored);
                    }
                }
                if (SYNC_SET_M == null) {
                    try {
                        SYNC_SET_M = net.minecraft.network.syncher.SynchedEntityData.class.getDeclaredMethod(
                                "set", net.minecraft.network.syncher.EntityDataAccessor.class, Object.class);
                        SYNC_SET_FORCE = false;
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#syncDeathData", ignored);
                    }
                }
                if (SYNC_SET_M != null) {
                    SYNC_SET_M.setAccessible(true);
                }
                if (SYNC_SET_M == null) {
                    syncDeathBroken = true;
                    LOG.info("[TerminalBane] 同步血量归零不可用（SynchedEntityData#set 没找到，跳过）");
                    return;
                }
            }
            Object accessor = DATA_HEALTH_ID_F.get(null);
            if (accessor == null) {
                return;
            }
            // 【车45CY · 修573】类型守卫：血量槽必须是 FLOAT 系；不符就不写（避免我方自己把槽写歪 ⇒ 每 tick CCE）
            if (accessor instanceof net.minecraft.network.syncher.EntityDataAccessor<?> acc
                    && !SyncSlots.typeOk(acc.getSerializer(), Float.valueOf(0.0F))) {
                return;
            }
            net.minecraft.network.syncher.SynchedEntityData data = le.getEntityData();
            if (SYNC_SET_FORCE) {
                SYNC_SET_M.invoke(data, accessor, 0.0F, Boolean.TRUE);
            } else {
                SYNC_SET_M.invoke(data, accessor, 0.0F);
            }
        } catch (Throwable t) {
            syncDeathBroken = true;
        }
    }

    /**
     * 【第32轮修90】**顽固清扫**（通用做法：{@code Traversal} + {@code HealthModify} + {@code SetAllBooleanField} + {@code 外部实体Remover} 组合拳）：
     * <ol>
     *   <li>**值清扫**：把目标**自己类**里所有"数值等于旧血量"的字段（float/double/int/long）改写 0
     *       —— 它把血量藏在自己的字段里也一起改掉；</li>
     *   <li>**旗标清扫**：把目标自己类里的 boolean 字段全部置 false（反它的"不死 / 保护 / 自愈"开关）；</li>
     *   <li>**集合清扫**：从目标自己类的**静态** Collection/Map 里把 目标 / 它的 UUID / 它的 id 摘掉
     *       （防它从"存活名单"里被复活）。</li>
     * </ol>
     * 安全边界：只扫 **mod 自己的类层级**（一路向上，遇到 {@code net/minecraft} / {@code java} 就停），
     * 绝不动原版字段；玩家永远跳过；全程 try/catch。
     */
    public static void scrubStubborn(Entity e, float oldHealth) {
        try {
            if (e == null || !BaneConfig.stubbornScrub || BaneCore.isRealPlayer(e) || BaneCore.isStructuralRealPlayer(e)) {
                return;
            }
            // 【第32轮修207】减压：同一目标 800ms 内只扫一次（右键按住会被每 tick 调用）
            if (!rateLimit("scrub:" + e.getUUID(), 800L)) {
                return;
            }
            int changed = 0;
            changed += scrubValues(e, oldHealth);
            changed += smashFlags(e);
            changed += sweepStatics(e);
            if (changed > 0) {
                GuardEvents.reportThrottled("stubborn:" + e.getClass().getName(),
                        "顽固清扫：" + e.getClass().getName() + " → 命中 " + changed + " 处（值/旗标/集合）");
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#scrubStubborn", ignored);
        }
    }

    /** 只扫"mod 自己的类层级"：向上直到遇到原版/JDK 包名就停。 */
    private static boolean isOursLayer(Class<?> c) {
        if (c == null) {
            return false;
        }
        String n = c.getName();
        return !(n.startsWith("net.minecraft") || n.startsWith("java") || n.startsWith("jdk")
                || n.startsWith("sun") || n.startsWith("com.mojang") || n.startsWith("org.spongepowered"));
    }

    /** ① 值清扫：把等于旧血量的数值字段改成 0。 */
    /** 【接手轮 · 复核 P2-11】因名字"显然不是血量镜像"而被跳过的字段次数（可见化）。 */
    private static final java.util.concurrent.atomic.AtomicLong SKIPPED_SCRUB_NAME =
            new java.util.concurrent.atomic.AtomicLong();

    private static int scrubValues(Entity e, float oldHealth) {
        int n = 0;
        try {
            if (oldHealth <= 0.01F) {
                return 0;
            }
            // 【接手轮 · 复核 P2-11】★名字过滤★：本方法是"按**数值等于旧血量**猜字段"，值碰撞会误零。
            //   最危险的碰撞是 `maxHealth == health`（满血时必然相等）—— 把 maxHealth 写 0 会让目标
            //   变得不可伤害/立即死亡；计时器/计数类字段同型。这里按名字排掉"显然不是血量"的那些
            //   （只影响启发式匹配，不改变"真血量镜像字段"的清除能力；跳过数计入 n？不，另计）。
            //   注：本方法只在第三方类层级上跑（isOursLayer 闸），原版实体不受影响。
            for (Class<?> c = e.getClass(); isOursLayer(c) && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    try {
                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        // 【接手轮 · 复核 P2-11】"显然不是血量镜像"的字段直接跳过（见本方法开头的说明）
                        String fn = f.getName() == null ? "" : f.getName().toLowerCase(java.util.Locale.ROOT);
                        if (fn.contains("max") || fn.contains("timer") || fn.contains("tick")
                                || fn.contains("time") || fn.contains("cooldown") || fn.contains("delay")
                                || fn.contains("age") || fn.contains("count") || fn.contains("capacity")
                                || fn.contains("size") || fn.contains("score") || fn.contains("damage")) {
                            SKIPPED_SCRUB_NAME.incrementAndGet();
                            continue;
                        }
                        Class<?> t = f.getType();
                        f.setAccessible(true);
                        if (t == float.class) {
                            float v = f.getFloat(e);
                            if (Math.abs(v - oldHealth) < 0.001F) {
                                f.setFloat(e, 0.0F);
                                n++;
                            }
                        } else if (t == double.class) {
                            double v = f.getDouble(e);
                            if (Math.abs(v - oldHealth) < 0.001D) {
                                f.setDouble(e, 0.0D);
                                n++;
                            }
                        } else if (t == int.class) {
                            int v = f.getInt(e);
                            if (v > 0 && Math.abs((float) v - oldHealth) < 0.001F) {
                                f.setInt(e, 0);
                                n++;
                            }
                        } else if (t == long.class) {
                            long v = f.getLong(e);
                            if (v > 0L && Math.abs((float) v - oldHealth) < 0.001F) {
                                f.setLong(e, 0L);
                                n++;
                            }
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#scrubValues", ignored);
                    }
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#scrubValues", ignored);
        }
        return n;
    }

    /** ② 旗标清扫：把目标自己类的 boolean 字段置 false（跳过 SRG 名 f_ 开头的原版字段）。 */
    private static int smashFlags(Entity e) {
        int n = 0;
        try {
            for (Class<?> c = e.getClass(); isOursLayer(c) && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    try {
                        if (f.getType() != boolean.class || f.getName().startsWith("f_")) {
                            continue;
                        }
                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        f.setAccessible(true);
                        if (f.getBoolean(e)) {
                            f.setBoolean(e, false);
                            n++;
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#smashFlags", ignored);
                    }
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#smashFlags", ignored);
        }
        return n;
    }

    /** ③ 集合清扫：把目标从它自己类的静态 Collection/Map 里摘掉。 */
    private static int sweepStatics(Entity e) {
        int n = 0;
        try {
            Object uuid = e.getUUID();
            int id = e.getId();
            for (Class<?> c = e.getClass(); isOursLayer(c) && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    try {
                        if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        f.setAccessible(true);
                        Object v = f.get(null);
                        if (v instanceof java.util.Collection<?> col) {
                            try {
                                if (col.remove(e)) {
                                    n++;
                                }
                            } catch (Throwable ignored) {
                                SilentWatch.count("Suppressor#sweepStatics", ignored);
                            }
                            try {
                                if (col.remove(uuid)) {
                                    n++;
                                }
                            } catch (Throwable ignored) {
                                SilentWatch.count("Suppressor#sweepStatics", ignored);
                            }
                            try {
                                if (col.remove(id)) {
                                    n++;
                                }
                            } catch (Throwable ignored) {
                                SilentWatch.count("Suppressor#sweepStatics", ignored);
                            }
                        } else if (v instanceof java.util.Map<?, ?> map) {
                            try {
                                if (map.remove(uuid) != null) {
                                    n++;
                                }
                            } catch (Throwable ignored) {
                                SilentWatch.count("Suppressor#sweepStatics", ignored);
                            }
                            try {
                                if (map.remove(id) != null) {
                                    n++;
                                }
                            } catch (Throwable ignored) {
                                SilentWatch.count("Suppressor#sweepStatics", ignored);
                            }
                            try {
                                if (map.values().remove(e)) {
                                    n++;
                                }
                            } catch (Throwable ignored) {
                                SilentWatch.count("Suppressor#sweepStatics", ignored);
                            }
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#sweepStatics", ignored);
                    }
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#sweepStatics", ignored);
        }
        return n;
    }

    /** 【第32轮修197】类型名归一化：隐藏类 "pkg.Class/0x…" → "pkg.Class"（让封印/连坐对隐藏类同样生效）。 */
    static String normType(String name) {
        try {
            if (name == null) {
                return "";
            }
            int i = name.indexOf("/0x");
            return i > 0 ? name.substring(0, i) : name;
        } catch (Throwable t) {
            return name == null ? "" : name;
        }
    }

    // ==== 【第32轮修245 拆巨石】总攻域已迁 AssaultKit；以下为兼容门面 ====
    static boolean isReviverLikely(Entity e) {
        return AssaultKit.isReviverLikely(e);
    }
    public static void hardAssault(Entity e) {
        AssaultKit.hardAssault(e);
    }
    static boolean breakEntityCallback(Entity e) {
        return AssaultKit.breakEntityCallback(e);
    }
    static int sweepForeignRegs(Entity e) {
        return AssaultKit.sweepForeignRegs(e);
    }

    public static void heavyBackoff(long ms) {
        try {
            heavyBackoffUntil = Math.max(heavyBackoffUntil, TrustedClock.monoMillis() + Math.max(1000L, ms));
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#heavyBackoff", ignored);
        }
    }

    /** 【第32轮修217】在案（隔离）目标数量 —— 供空转期巡查判断"要不要继续盯"。 */
    public static int quarantineCount() {
        try {
            return LIST.size();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * 【第32轮修216】该实体是否"在案"（隔离名单 / 类型清场 / 墓碑）—— 供保活源定位做廉价预筛。
     */
    public static boolean trackedByGate(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (LIST.containsKey(e.getUUID())) {
                return true;
            }
            if (TypePurge.TYPE_SWEEP.containsKey(normType(e.getClass().getName()))) {
                return true;
            }
            return tombstoneHit(e.getUUID());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【第32轮修214】**隔离档案回灌**：启动时把落盘的隔离目标重新塞回既有闸门。
     * <p>意义：对手常用的"崩你一下 / 让你重开"不再等于"隔离清空"。
     */
    public static void recallQuarantine(UUID id, String type, long until) {
        try {
            if (id == null || !BaneConfig.suppressKill) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (until <= now) {
                return;
            }
            // 8 元状态：{到期, 等级(直接重手段), 命中次数, 最后见到, heavy 时刻, 黏住起点, 隔离计时, 复活型标记}
            LIST.put(id, new long[]{until, 4L, 0L, 0L, 0L, 0L, now, 1L});
            if (type != null && !type.isEmpty() && BaneConfig.typeConsecrate) {
                String t = normType(type);
                if (t != null && !t.isEmpty() && !TypePurge.TYPE_SWEEP.containsKey(t)) {
                    TypePurge.TYPE_SWEEP.put(t, until);
                }
            }
            LOG.info("[TerminalBane] 【存档哨兵】隔离档案回灌：{} → 继续拒绝进入（至 {}）",
                    id, new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date(until)));
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#recallQuarantine", ignored);
        }
    }

    /** 【第32轮修214】隔离档案回灌（类型清场侧）。 */
    /** 【修1283】原版/Forge/框架类型名判定（与 StoreSentinel.persistType 的排除口径一致）。 */
    static boolean isVanillaTypeName(String t) {
        return t == null || t.startsWith("net.minecraft.") || t.startsWith("net.minecraftforge.")
                || t.startsWith("com.mojang.") || t.startsWith("java.") || t.startsWith("jdk.")
                || t.startsWith("it.unimi.");
    }

    public static void recallType(String type, long until) {
        try {
            if (type == null || type.isEmpty() || !BaneConfig.typeConsecrate) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (until <= now) {
                return;
            }
            String t = normType(type);
            // 【修1283】原版/框架类型不许回灌（跨局档案也一样）：
            //   实机事故——旧版本写进档案的 `T net.minecraft.world.entity.item.ItemEntity`，
            //   之后**每局启动都回灌**成"类型清场在案" ⇒ 掉落物在插入闸门就被拒收 ⇒ 地上的东西
            //   从开局就捡不起来（只在极少数绕过闸门的生成路径下还能出现，比如对方 mod 自己 spawn 的）。
            if (t != null && !t.isEmpty() && !ClassOrigin.isSelfType(t) && !isVanillaTypeName(t)) {
                TypePurge.TYPE_SWEEP.put(t, until);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#recallType", ignored);
        }
    }
    /** 【第32轮修204】记一块“墓碑”：这个 UUID 刚被我们清掉并放行过。 */
    private static void tombstone(UUID id, long now) {
        try {
            if (!BaneConfig.respawnLock) {
                return;
            }
            if (DONE_DEPARTED.size() > 1024) {
                DONE_DEPARTED.entrySet().removeIf(en -> en.getValue() == null || now - en.getValue() > RESPAWN_TOMBSTONE_MS);
                if (DONE_DEPARTED.size() > 2048) {
                    DONE_DEPARTED.clear();
                }
            }
            DONE_DEPARTED.put(id, now);
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#tombstone", ignored);
        }
    }

    /** 【第32轮修204】通用复活锁：这个 UUID 是否“被清掉后又在窗口内回来”。 */
    private static boolean tombstoneHit(UUID id) {
        try {
            Long t = DONE_DEPARTED.get(id);
            return t != null && (TrustedClock.monoMillis() - t) <= RESPAWN_TOMBSTONE_MS;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【第32轮修228】客户端加入被拒的日志（与其它拒绝日志共用节流）。 */
    public static void logRejected228(Entity e) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - LAST_REJECT_LOG.get() > 1500L && LAST_REJECT_LOG.compareAndSet(LAST_REJECT_LOG.get(), now)) {
                LOG.info("[TerminalBane] 已拒绝生成（客户端加入 · {} · UUID {}）—— 对手在客户端换新 UUID 重建也会被拦住",
                        e.getClass().getName(), e.getUUID());
                try {
                    Exterminate.noteReviver(e); // 【车45EL ·修601】复活源自动点名（默认只建议）
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#logRejected228", ignored);
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#logRejected228", ignored);
        }
    }

    /** 【第32轮修235】客户端“登记”被拒的日志（与其它拒绝日志共用节流）。 */
    public static void logClientRegisterRejected(Entity e) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - LAST_REJECT_LOG.get() > 1500L && LAST_REJECT_LOG.compareAndSet(LAST_REJECT_LOG.get(), now)) {
                LOG.info("[TerminalBane] 已拒绝生成（客户端登记 · {} · UUID {}）—— 挂的是 TransientEntitySectionManager 的登记收口",
                        e.getClass().getName(), e.getUUID());
                try {
                    Exterminate.noteReviver(e); // 【车45EL ·修601】复活源自动点名（默认只建议）
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#logClientRegisterRejected", ignored);
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#logClientRegisterRejected", ignored);
        }
    }

    /** 【第32轮修205】实体管理器层“已拒绝生成”日志（与其它拒绝日志共用节流）。 */
    public static void logRejected205(String where, Entity e) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - LAST_REJECT_LOG.get() > 1500L && LAST_REJECT_LOG.compareAndSet(LAST_REJECT_LOG.get(), now)) {
                LOG.info("[TerminalBane] 已拒绝生成（{} · {} · UUID {}）—— 重新加入被拦下",
                        where, e.getClass().getName(), e.getUUID());
                try {
                    Exterminate.noteReviver(e); // 【车45EL ·修601】复活源自动点名（默认只建议）
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#logRejected205", ignored);
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#logRejected205", ignored);
        }
    }
    /** 目标最后一次被处决时的"指纹"：类型 + 位置 + 封印到期时刻；另带登记时豁免的邻近同族 UUID。 */
    private static final class Seal {
        /** 【20261227 · C-D】目标 UUID：查统一处决点记录（KillSiteSeal）的邻接豁免用。 */
        final UUID targetUuid;
        /** 【修623】是否允许“封印原版类型”（只有复活型/复刷目标才 true）。 */
        final boolean ok;
        /** 精确类名（normType 后）；与 {@link #entityType} 任一匹配即命中。 */
        final String type;
        /** 实体类型；同一 EntityType 的不同实现类也可命中，与精确类名互补。 */
        final EntityType<?> entityType;
        /** 登记/类型变化时已在半径内的同族实体 UUID（非玩家、非目标）：这些旁观者不受本封印影响。 */
        final Set<UUID> ignoredUuids;
        final double x;
        final double y;
        final double z;
        volatile long until;

        Seal(UUID targetUuid, String type, double x, double y, double z, long until, boolean ok,
             EntityType<?> entityType, Set<UUID> ignoredUuids) {
            this.targetUuid = targetUuid;
            this.ok = ok;
            this.type = type;
            this.entityType = entityType;
            this.ignoredUuids = ignoredUuids == null ? ConcurrentHashMap.<UUID>newKeySet() : ignoredUuids;
            this.x = x;
            this.y = y;
            this.z = z;
            this.until = until;
        }
    }

    /** 每个被处决目标一份封印（按 UUID 存，上限 64 份，防止无限增长）。 */
    /**
     * 封印台账（处决后封印的实体）。
     *
     * <p>【修412 · 取长补短】套 {@link ContainerShield} 保护壳：此前是裸 ConcurrentHashMap，
     * 对手只要拿到字段并 {@code clear()}，封印就一次性全忘（= 对手模组 {@code EntityListHandler}
     * 防的正是这类「容器被擦除/替换」）；现在**只有信任调用栈**能擦除，其余一律拒绝 + 记账。
     */
    private static final Map<UUID, Seal> SEALS =
            ContainerShield.map(new ConcurrentHashMap<UUID, Seal>(), "Suppressor.SEALS");
    /** 封印基础时长。 */
    private static final long SEAL_MS = 30_000L;
    /** 顽抗目标（等级≥3）的封印时长。 */
    static final long SEAL_LONG_MS = 60_000L;
    /** 被拒绝一次 → 封印自动延长这么多（"它一直敲门，门就一直关着"）。 */
    private static final long SEAL_STEP_MS = 30_000L;
    /** 封印最长能延长到（上限 10 分钟，防止永久封锁）。 */
    private static final long SEAL_CAP_MS = 600_000L;
    /** 【第32轮修200】“压制成功”后的隔离期：不立即放行（防它靠自家回调 / 复活登记把同一实体再塞回来）。 */
    private static final long QUARANTINE_MS = 300_000L;
    /** 【第32轮修204】通用复活锁：同 UUID 被清掉后 5 分钟内又回来 → 自动升级为“复活型”（隔离+类型清场）。 */
    private static final long RESPAWN_TOMBSTONE_MS = 300_000L;
    /** 墓碑表：UUID → 放行时刻 ms（被杀掉后又出现 = 复活型实锤）。 */
/** 已离开标记（【修413】套容器保护壳：防对手清零后重复入库）。 */
    private static final Map<UUID, Long> DONE_DEPARTED =
            ContainerShield.map(new ConcurrentHashMap<UUID, Long>(), "Suppressor.DONE_DEPARTED");
    /** 判定为"同一个东西"的距离（格）。 */
    private static final double SEAL_RADIUS = 12.0D;
    /** 每个封印登记时豁免的半径内同族实体 UUID 上限（防大群实体时无限增长/长时间扫描）。 */
    private static final int SEAL_IGNORED_MAX = 64;

    private static final AtomicLong LAST_REJECT_LOG = new AtomicLong(0L);
    /** 第31轮修44：「压制成功」的日志节流。 */
    private static final AtomicLong LAST_DONE_LOG = new AtomicLong(0L);
    /** 【第32轮修206】「总攻」日志节流（右键按住时 register 每 tick 触发，防刷屏）。 */
    private static final AtomicLong LAST_ASSAULT_LOG = new AtomicLong(0L);
    /** 【第32轮修207】“热点操作”通用节流表：key → 上次放行时刻。 */
/** 限速表（【修413】套容器保护壳：防对手清零限速）。 */
    private static final Map<String, Long> RATE =
            ContainerShield.map(new ConcurrentHashMap<String, Long>(), "Suppressor.RATE");

    /** 【第32轮修207】通用节流：同一 key 在 ms 内只放行一次（返回 true = 放行）。 */
    /** 【第32轮修227】节流跳过计数（= 我们主动放弃的重活次数，防把服务端拖停）。 */
    private static final java.util.concurrent.atomic.AtomicLong THROTTLE_SKIPS =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile long throttleLastLog = 0L;

    // ==================================================================================
    // 【修1122】客户端"当场摘除"的防风暴闸
    //   实机（12-07 19:05 局，latest_game.log）：
    //     [19:05:39] [客户端当场摘除] ...（上一个 10s 窗口内同 key 另被抑制 36441 条）
    //     [19:05:59] ... 72218 条
    //     [19:06:09] ... 88375 条        ⇒ ≈8800 次/秒
    //   同期：客户端 tick 连续 60 秒不推进（修339-W7）、玩家 5 秒只 tick 1 次（修1110 卡死现场）。
    //   成因：对手每帧重建同一份幽灵副本，我们每帧"当场摘除"一次（dropFromStorage + setRemoved +
    //   拼 UUID 字符串 + 告警节流表）⇒ 渲染线程被这份死循环吃满。
    //   对策：2 秒内只真摘一次；10 秒内被要求 >200 次 ⇒ 熔断 30 秒（零分配直接返回）。
    // ==================================================================================

    /** UUID → [窗口起点ms, 窗口内请求数, 上次真摘ms]。 */
    private static final Map<UUID, long[]> DROP_SEEN =
            new ConcurrentHashMap<UUID, long[]>();
    /** UUID → 熔断到期 ms（期间完全不摘，交给渲染闸挡）。 */
    private static final Map<UUID, Long> DROP_FUSED =
            new ConcurrentHashMap<UUID, Long>();

    /** 【第32轮修227】至今被节流跳过的重活次数。 */
    public static long throttleSkips() {
        return THROTTLE_SKIPS.get();
    }

    public static boolean rateLimit(String key, long ms) {
        try {
            long now = TrustedClock.monoMillis();
            Long last = RATE.get(key);
            if (last != null && now - last < ms) {
                // 【第32轮修227】记一笔 + 每 30 秒报一次（这样“拉锯导致卡顿”就有据可查）
                long n = THROTTLE_SKIPS.incrementAndGet();
                if (now - throttleLastLog > 30_000L) {
                    throttleLastLog = now;
                    LOG.info("[TerminalBane] 【节流】已主动跳过 {} 次重清场动作（防把服务端 tick 拖停）", n);
                }
                return false;
            }
            RATE.put(key, now);
            if (RATE.size() > 1024) {
                RATE.entrySet().removeIf(en -> en.getValue() == null || now - en.getValue() > 120_000L);
            }
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 刷新/新建某实体的封印。{@code extraMs} 为本次封印时长。 */
    static void refreshSeal(Entity e, long extraMs) {
        try {
            if (e == null) {
                return;
            }
            UUID id = e.getUUID();
            if (id == null) {
                return;
            }
            long until = TrustedClock.monoMillis() + extraMs;
            String type = normType(e.getClass().getName());
            EntityType<?> entityType = null;
            try {
                entityType = e.getType();
            } catch (Throwable ignored) {
                /* 允许：类型读取失败时仅按精确类名封印 */
                SilentWatch.count("Suppressor#refreshSeal.type", ignored);
            }
            Seal old = SEALS.get(id);
            boolean typeChanged = old == null || !old.type.equals(type) || old.entityType != entityType;
            if (old != null && !typeChanged && old.until > until) {
                return; // 高频路径：类型未变且已有更长封印，不扫描邻近实体
            }
            Set<UUID> ignored;
            if (old != null && !typeChanged) {
                // 同类型刷新：复用已登记的邻接豁免，不重复扫描（register 会高频调用本方法）
                ignored = old.ignoredUuids;
            } else {
                if (old == null && SEALS.size() >= 64) {
                    // 简单清理：先丢掉已过期的
                    long now = TrustedClock.monoMillis();
                    SEALS.entrySet().removeIf(en -> en.getValue() == null || now > en.getValue().until);
                    if (SEALS.size() >= 64) {
                        return;
                    }
                }
                ignored = ConcurrentHashMap.newKeySet();
                if (old != null) {
                    // 类型变化：先合并旧封印已豁免的 UUID（上限内），并保留更长 TTL
                    for (UUID oldId : old.ignoredUuids) {
                        if (ignored.size() >= SEAL_IGNORED_MAX) {
                            break;
                        }
                        if (oldId != null) {
                            ignored.add(oldId);
                        }
                    }
                    if (old.until > until) {
                        until = old.until;
                    }
                }
                // 【20261227 · C-D】首次登记/类型变化时写入统一处决点记录（幂等合并；不回调本类，无递归）
                try {
                    KillSiteSeal.arm(e);
                } catch (Throwable t) {
                    SilentWatch.count("Suppressor#refreshSeal.killSite", t);
                }
                collectSealIgnored(e, entityType, e.getClass(), ignored);
            }
            SEALS.put(id, new Seal(id, type, e.getX(), e.getY(), e.getZ(), until,
                    isReviverLikely(e), entityType, ignored)); // 【修623】原版普通生物不封（要封需 false=true）
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#refreshSeal", ignored);
        }
    }

    /**
     * 把目标周围半径 {@link #SEAL_RADIUS} 内**当时已存在**的同族实体 UUID 记入 {@code out}。
     * <p>只用于首次创建封印/目标类型变化时（不参与每次 register 的热路径）；仅服务端执行；
     * 非玩家、排除目标自身；上限 {@link #SEAL_IGNORED_MAX}。匹配口径 = 同 EntityType 或同精确类。
     */
    private static void collectSealIgnored(Entity target, EntityType<?> entityType, Class<?> cls, Set<UUID> out) {
        try {
            if (out == null) {
                return;
            }
            if (target != null && entityType != null && cls != null && out.size() < SEAL_IGNORED_MAX) {
                net.minecraft.world.level.Level level = target.level();
                if (level != null && !level.isClientSide()) {
                    double x = target.getX();
                    double y = target.getY();
                    double z = target.getZ();
                    net.minecraft.world.phys.AABB area = new net.minecraft.world.phys.AABB(
                            x - SEAL_RADIUS, y - SEAL_RADIUS, z - SEAL_RADIUS,
                            x + SEAL_RADIUS, y + SEAL_RADIUS, z + SEAL_RADIUS);
                    UUID targetId = target.getUUID();
                    for (Entity other : level.getEntities(target, area,
                            o -> o != null && !(o instanceof net.minecraft.world.entity.player.Player)
                                    && (o.getType() == entityType || o.getClass() == cls))) {
                        if (out.size() >= SEAL_IGNORED_MAX) {
                            break;
                        }
                        if (other == null || other == target) {
                            continue;
                        }
                        UUID otherId = other.getUUID();
                        if (otherId != null && !otherId.equals(targetId)) {
                            out.add(otherId);
                        }
                    }
                }
            }
            // 【20261227 · C-D】合并统一处决点记录的邻接豁免（KillSiteSeal.ignoredFor；上限内）
            mergeKillSiteSealIgnored(target, out);
        } catch (Throwable t) {
            SilentWatch.count("Suppressor#collectSealIgnored", t);
            mergeKillSiteSealIgnored(target, out);
        }
    }

    /** 【20261227 · C-D】把统一处决点记录的邻接豁免并入旧封印的 ignored 集合（上限 {@link #SEAL_IGNORED_MAX}）。 */
    private static void mergeKillSiteSealIgnored(Entity target, Set<UUID> out) {
        try {
            if (target == null || out == null) {
                return;
            }
            for (UUID id : KillSiteSeal.ignoredFor(target)) {
                if (out.size() >= SEAL_IGNORED_MAX) {
                    break;
                }
                if (id != null) {
                    out.add(id);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("Suppressor#mergeKillSiteSealIgnored", t);
        }
    }

    /** 【修623】清空全部生成封印（供 K 菜单「清除禁生成」一并调用 / 自证用）。 */
    public static int clearSeals() {
        try {
            int n = SEALS.size();
            SEALS.clear();
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 【修623】当前未过期封印条数（自证行用）。 */
    public static int sealCount() {
        try {
            long now = TrustedClock.monoMillis();
            int n = 0;
            for (Seal s : SEALS.values()) {
                if (s != null && now <= s.until) {
                    n++;
                }
            }
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 命中封印：同精确类名或同 EntityType + 距离 ≤ 12 格 + 封印未过期 + 非登记时邻接豁免。 */
    private static Seal sealHit(Entity e, long now) {
        try {
            if (SEALS.isEmpty()) {
                return null;
            }
            String type = normType(e.getClass().getName());
            double x = e.getX();
            double y = e.getY();
            double z = e.getZ();
            UUID uid = null;
            boolean killSiteActive = KillSiteSeal.active();   // 【20261227 · C-D】统一处决点邻接豁免
            for (Seal s : SEALS.values()) {
                if (s == null || now > s.until) {
                    continue;
                }
                boolean typeMatch = s.type.equals(type);
                if (!typeMatch && s.entityType != null) {
                    try {
                        typeMatch = e.getType() == s.entityType;
                    } catch (Throwable ignored) {
                        /* 允许：类型读取失败按类名结果处理 */
                        SilentWatch.count("Suppressor#sealHit.type", ignored);
                    }
                }
                if (!typeMatch) {
                    continue;
                }
                // 【修623】原版类型只在“复活型/复刷”封印下才拦（普通猪被封印 ⇒ 台子上永远放不出同类）
                if (!s.ok && TypePurge.isVanillaType(type)) {
                    continue;
                }
                // 登记/类型变化时已在场的同族旁观者：不冻结、不拒收，避免处决一只误伤附近同类
                //   【20261227 · C-D】同时认统一处决点记录（KillSiteSeal）的邻接豁免（合并后可能新增）
                if ((s.ignoredUuids != null && !s.ignoredUuids.isEmpty()) || killSiteActive) {
                    if (uid == null) {
                        try {
                            uid = e.getUUID();
                        } catch (Throwable ignored) {
                            /* 允许：取不到 UUID 时不做豁免 */
                            SilentWatch.count("Suppressor#sealHit.uuid", ignored);
                        }
                    }
                    if (uid != null && s.ignoredUuids != null && s.ignoredUuids.contains(uid)) {
                        continue;
                    }
                    if (uid != null && killSiteActive && KillSiteSeal.isIgnored(s.targetUuid, uid)) {
                        continue;
                    }
                }
                double dx = x - s.x;
                double dy = y - s.y;
                double dz = z - s.z;
                if (dx * dx + dy * dy + dz * dz <= SEAL_RADIUS * SEAL_RADIUS) {
                    return s;
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#sealHit", ignored);
        }
        return null;
    }

    /**
     * **是否应当拒绝这个实体进入世界 / 是否应冻结它的 tick**（第31轮修39）。
     * <p>两种命中：① UUID 在压制名单里；② 落在某个封印内（同类型、同位置、封印未过期 —— 用来挡"换 UUID 重生成"）。
     * <p>真玩家永不拒绝；命中后封印会自动延长（上限 10 分钟）。
     */
    /** 【车45FE · 修621】闸门拒绝**分因计数**（1=类型清场 2=压制名单 3=幽灵名单 4=封印窗口）。 */
    public static final java.util.concurrent.atomic.AtomicLong GR_TYPE = new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong GR_LIST = new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong GR_GHOST = new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong GR_SEAL = new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong GR_PASS = new java.util.concurrent.atomic.AtomicLong();
    /** 【修621】各因首见样例（最多 3 条/因），供“到底是谁在拒”取证。 */
    private static final java.util.Map<String, String> GR_SAMPLE = new java.util.concurrent.ConcurrentHashMap<String, String>();

    /** 【修621】闸门拒绝分因自证行（挂到客副守望/自检行里）。 */
    public static String gateRejectLine() {
        return "闸门拒=类" + GR_TYPE.get() + "/单" + GR_LIST.get() + "/灵" + GR_GHOST.get() + "/封" + GR_SEAL.get()
                + "（放行" + GR_PASS.get() + "）｜在案类型=" + TypePurge.inCaseCount() + " 封印=" + sealCount() + grSampleLine();
    }

    private static String grSampleLine() {
        try {
            if (GR_SAMPLE.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder("｜首见:");
            for (java.util.Map.Entry<String, String> en : GR_SAMPLE.entrySet()) {
                sb.append(en.getKey()).append('=').append(en.getValue()).append(' ');
            }
            return sb.toString().trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 【修621】带闸门名的判据（语义与原 {@link #shouldReject(Entity)} **完全一致**，只多记一笔账）。 */
    public static boolean shouldReject(Entity e, String gate) {
        int r = rejectReason(e);
        if (r == 0) {
            GR_PASS.incrementAndGet();
            return false;
        }
        String cls = "-";
        try {
            cls = e == null ? "-" : e.getClass().getName();
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#shouldReject", ignored);
        }
        java.util.concurrent.atomic.AtomicLong c =
                r == 1 ? GR_TYPE : r == 2 ? GR_LIST : r == 3 ? GR_GHOST : GR_SEAL;
        long n = c.incrementAndGet();
        String key = r == 1 ? "类型" : r == 2 ? "名单" : r == 3 ? "幽灵" : "封印";
        String cntKey = key + "#" + Math.min(3L, n);
        if (!GR_SAMPLE.containsKey(cntKey) && GR_SAMPLE.size() < 24) {
            GR_SAMPLE.put(cntKey, gate + ":" + cls);
            LOG.info("[TerminalBane] 【修621 闸门取证】{} 拒收（原因={}｜闸门={}｜类={}）", Long.valueOf(n), key, gate, cls);
        }
        return true;
    }

    /**
     * 【车45FE ·修621】拒绝分因：0=放行 1=类型清场 2=压制名单 3=幽灵名单 4=封印窗口
     * 5=改血续命闸/重复生成 6=处决点封禁（【20261227 · C-D】KillSiteSeal 预检）。
     * <p>**判据与顺序与原 {@link #shouldReject(Entity)} 一字不差**，只把“哪条判据咬住”报出来，
     * 供“生物渲染/碰撞箱全没”这类事故定因（原来只知道闸门在拒，不知道谁在拒）。
     */
    public static int rejectReason(Entity e) {
        try {
            // 【修 · 2026-10-20】真玩家硬豁免：登录早期 PlayerList 可能还没登记 UUID，
            //   isRealPlayer 会误判；ServerPlayer 本身绝不能被实体插入闸门拦下（拦了就没有实体/追踪/区块）。
            if (e == null) {
                return 0;
            }
            if (BaneCore.isRealPlayer(e)
                    || BaneCore.isStructuralRealPlayer(e)
                    || e instanceof net.minecraft.world.entity.player.Player
                    || e instanceof net.minecraft.server.level.ServerPlayer) {
                return 0;
            }
            // 【20261227 · C-D】处决点封禁预检独立于 suppressKill：总闸关时只走这一条；
            //   服务端/客户端、玩家/自家/盟友/掉落物与 ok 原版例外都在 KillSiteSeal 内判。
            if (!BaneConfig.suppressKill) {
                return KillSiteSeal.reject(e) ? 6 : 0;
            }
            // 【修662】盟友实体即使还留在历史名单/幽灵/类型清场里也不拒收（用户点名不拦）
            if (AllyMods.isAllyEntity(e)) {
                return 0;
            }
            // 【修1282】原版掉落物 / 经验球：**永不进实体插入闸门**。
            //   实机事故：一只 ItemEntity 的 UUID 因历史案底进了幽灵名单 ⇒ 生成被拒 + 客户端当场摘除
            //   ⇒ 地上的东西看不见、捡不起来；同时 section 表与对象不一致，"wasn't found in section" 刷屏。
            //   闸门的作用是拦"复活的目标"，与掉落物无关，这里直接放行。
            if (e instanceof net.minecraft.world.entity.item.ItemEntity
                    || e instanceof net.minecraft.world.entity.ExperienceOrb) {
                return 0;
            }
            // 【第32轮修216】保活源定位：每一次“它又回来了”我们都在现场（所有闸门都走这里）
            LifeSourceTrace.note(e, "闸门");
            if (com.terminalbane.core.ClassOrigin.isSelfClass(e.getClass())) {
                return 0; // 【P0-3】自家实体按 codeSource 判定（雷霆等）；名字前缀可被冒名
            }
            long now = TrustedClock.monoMillis();
            // 【20261225】改血·死亡态续命闸：刚被改血打进死亡态的第三方目标，20 秒内同位置不允许
            //   同类型新副本重新登记（某内容模组 等“移除时 new 新实体再 addFreshEntity”的复活逻辑）。
            //   放在类型清场/永久封杀之前：它是第一现场，必须赶在 addEntityWithoutEvent 绕过时也拦住。
            if (KillQuarantine.hit(e)) {
                if (now - LAST_REJECT_LOG.get() > 1500L
                        && LAST_REJECT_LOG.compareAndSet(LAST_REJECT_LOG.get(), now)) {
                    LOG.info("[TerminalBane] 已拒绝生成（改血续命闸 · {} @ {},{},{}）—— 刚进入死亡态，同位置/宽域世代窗口暂不允许新副本",
                            e.getClass().getName(), (int) e.getX(), (int) e.getY(), (int) e.getZ());
                }
                dropOnClient(e, "改血续命闸");
                return 5;
            }
            // 【20261227 · C-D】统一处决点封禁预检：不重复记账（KillSiteSeal.reject 内部计数+节流日志）；
            //   放在续命闸之后，保留 KillQuarantine 的升级窗计数与原有判据优先顺序。
            if (KillSiteSeal.reject(e)) {
                return 6;
            }
            if (Suppressor.typeBanned(e.getClass().getName())) {
                if (now - LAST_REJECT_LOG.get() > 1500L
                        && LAST_REJECT_LOG.compareAndSet(LAST_REJECT_LOG.get(), now)) {
                    LOG.info("[TerminalBane] 已拒绝生成（类型清场 · {}）—— 全维度禁止再生", e.getClass().getName());
                }
                return 1;
            }
            if (Suppressor.uuidHit(e, now)) {
                if (now - LAST_REJECT_LOG.get() > 1500L
                        && LAST_REJECT_LOG.compareAndSet(LAST_REJECT_LOG.get(), now)) {
                    LOG.info("[TerminalBane] 已拒绝生成（压制名单内 · UUID {}）—— 不许进入实体表 / tick 表 / 空间分区",
                            e.getUUID());
                }
                dropOnClient(e, "压制名单");
                return 2;
            }
            // 【修902】永久封杀（复活型目标）：所有插入路径一律拒绝
            if (HardBan.hit(e)) {
                if (now - LAST_REJECT_LOG.get() > 1500L
                        && LAST_REJECT_LOG.compareAndSet(LAST_REJECT_LOG.get(), now)) {
                    LOG.info("[TerminalBane] 已拒绝生成（永久封杀 · {}）—— 该目标会复活，永久拒绝登记", e.getUUID());
                }
                dropOnClient(e, "永久封杀");
                return 4;
            }
            if (ghostHit(e, now)) {
                if (now - LAST_REJECT_LOG.get() > 1500L
                        && LAST_REJECT_LOG.compareAndSet(LAST_REJECT_LOG.get(), now)) {
                    LOG.info("[TerminalBane] 已拒绝生成（幽灵名单 · UUID {}）—— 服务端已清除，客户端不许再登记",
                            e.getUUID());
                }
                // 【P0-2026-10-30 实机】拒收只是"不让新副本进来"，**已经在那份**必须当场摘掉。
                //   本局客户端 292 秒没有 tick ⇒ 靠 tick 驱动的清理链一次都没跑（日志 0 条），
                //   星辉死神的残留就是这么留下的。这里不依赖任何 tick。
                dropOnClient(e, "幽灵名单");
                return 3;
            }
            Seal s = sealHit(e, now);
            if (s == null) {
                // 【20261225】同帧/同位置重复生成闸（某实体 一次召唤双实例等）。
                //   放在所有拒收判据之后、真正放行之前：同一对象重复过闸不算重复。
                if (KillQuarantine.joinDuplicate(e)) {
                    if (now - LAST_REJECT_LOG.get() > 1500L
                            && LAST_REJECT_LOG.compareAndSet(LAST_REJECT_LOG.get(), now)) {
                        LOG.info("[TerminalBane] 已拒绝生成（重复生成闸 · {} @ {},{},{}）—— 同一位置短时间内的第二个实例",
                                e.getClass().getName(), (int) e.getX(), (int) e.getY(), (int) e.getZ());
                    }
                    dropOnClient(e, "重复生成");
                    return 5;
                }
                return 0;
            }
            // 【修623】★不再“被拒续期”★（旧行为：同类型反复被拒 ⇒ 封印无限延长，台子上永远放不出同类）
            if (now - LAST_REJECT_LOG.get() > 1500L && LAST_REJECT_LOG.compareAndSet(LAST_REJECT_LOG.get(), now)) {
                LOG.info("[TerminalBane] 已拒绝生成（压制窗口内 · 同类型 {} @ {},{},{}）—— 换 UUID 重生也进不来",
                        s.type, String.format("%.1f", s.x), String.format("%.1f", s.y), String.format("%.1f", s.z));
            }
            return 4;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 【P0-2026-10-30】客户端侧的"当场摘除"：不依赖客户端 tick，也不依赖任何清理链。 */
    private static void dropOnClient(Entity e, String why) {
        try {
            if (e == null || e.level() == null || !e.level().isClientSide()) {
                return;
            }
            // 【修1122】★摘除风暴闸★（详见 DROP_SEEN 注释）：先做零分配的限流判断，再决定要不要摘。
            UUID did = e.getUUID();
            long nowD = TrustedClock.monoMillis();
            Long fuse = DROP_FUSED.get(did);
            if (fuse != null) {
                if (nowD < fuse.longValue()) {
                    return;   // 熔断中：一次 map 读 + 一次比较就返回，不拼串、不摘除
                }
                DROP_FUSED.remove(did);
                DROP_SEEN.remove(did);
            }
            long[] ds = DROP_SEEN.get(did);
            if (ds == null) {
                if (DROP_SEEN.size() > 256) {
                    // 兜底：异常多样本时整表清（只是限流表，清空无副作用）
                    DROP_SEEN.clear();
                }
                ds = new long[]{nowD, 0L, 0L};
                DROP_SEEN.put(did, ds);
            }
            if (nowD - ds[0] > 10_000L) {
                ds[0] = nowD;
                ds[1] = 0L;
            }
            ds[1]++;
            if (ds[1] > 200L) {
                DROP_FUSED.put(did, nowD + 30_000L);
                DROP_SEEN.remove(did);
                GuardEvents.reportThrottled("dropFuse1122",
                        "【修1122 摘除熔断】" + e.getClass().getName() + " 的副本 10 秒内被要求摘 "
                                + ds[1] + " 次 ⇒ 暂停摘除 30 秒（对手在每帧重造，摘不完；改由渲染闸挡）");
                return;
            }
            // 同一 UUID 2 秒内只真摘一次：上一次摘除没被覆盖前，重复摘同一个对象毫无意义。
            if (nowD - ds[2] < 2000L) {
                return;
            }
            ds[2] = nowD;
            boolean ok = com.terminalbane.core.ClientGhostDrop.drop(e.level(), e);
            // 当场没摘干净 ⇒ 登记进"待摘名单"，由客户端每 20 tick 兜底（双驱动，不依赖主清扫闸）。
            if (!ok) {
                try {
                    Class<?> c = Class.forName("com.terminalbane.client.EntityPurgeClient");
                    c.getMethod("addPendingDrop", Entity.class).invoke(null, e);
                } catch (Throwable ignored) {
                    /* 允许：专用服没有 client 类 ⇒ 跳过 */
                }
            }
            // 【修1122】key 不再拼 UUID（每秒上万次 UUID.toString 本身就是 GC 压力）：按类型聚合。
            GuardEvents.reportThrottled("clientDropNow:" + why + ":" + e.getClass().getName(),
                    "[客户端当场摘除] " + why + " · " + e.getClass().getSimpleName() + " ⇒ "
                            + (ok ? "已摘掉本地副本" : "已登记待摘（下 tick 兜底）")
                            + "（不依赖客户端 tick）");
        } catch (Throwable ignored) {
            /* 允许：摘除失败不影响拒收语义 */
        }
    }

    /** 【修621】旧入口（保留给历史调用点：内部走分因版，账照记）。 */
    public static boolean shouldReject(Entity e) {
        return shouldReject(e, "未命名");
    }

    /** 【第32轮修238】UUID 是否在 10 分钟幽灵名单里（= 被我们亲手清掉过的案底）。 */
    private static boolean ghostHit(Entity e, long now) {
        try {
            UUID id = e.getUUID();
            Long until = id == null ? null : GhostRegistry.GHOSTS.get(id);
            if (until == null) {
                return false;
            }
            if (now <= until) {
                return true;
            }
            GhostRegistry.GHOSTS.remove(id);
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }
    /** UUID 是否在压制名单里（过期自动清理）。 */
    static boolean uuidHit(Entity e, long now) {
        try {
            if (LIST.isEmpty()) {
                return false;
            }
            long[] st = LIST.get(e.getUUID());
            if (st == null) {
                return false;
            }
            if (now > st[0]) {
                // 第31轮修57：与“压制到真的消失为止”（修56）保持一致 —— 过期不摘名单，
                // 只续 3 秒（真正的放行由 tick() 判定“连续 3 秒看不到它”）。
                if (BaneConfig.suppressUntilGone) {
                    st[0] = now + 3000L;
                    return true;
                }
                LIST.remove(e.getUUID());
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 每 tick 的硬节流（第31轮修34：修33 的"每100ms 全维度深挖"把服务端 tick 卡住过 30~56 秒）。 */
    private static final long PASS_MS = 50L; // 第31轮修38：≈每 tick（20/s）—— 频率必须 ≥ 对手"自我复活"的频率
    /** 同一个目标两次"动手"的最小间隔（第31轮修44：已废弃常量，保留注释说明避免误用）。 */
    /** 重手段（深挖容器 / 断骑乘）的最小间隔。 */
    private static final long HEAVY_MS = 1500L;
    /** 一轮最多处理几个目标（防止名单很大时爆掉）。 */
    private static final int MAX_PER_PASS = 6;
    /** 一次深挖超过这个毫秒数 → 后续 5 秒不再做重手段（自适应退避）。 */
    private static final long HEAVY_COST_LIMIT = 150L;
    private static long heavyBackoffUntil;
    /** 【车45AV · 修541】类型清场轮间隔（原来每 tick 一轮 ⇒ 改为 **100ms 一轮**，5 倍降载）。 */
    private static long lastTypeSweep = 0L;

    /** 【车45BM ·修556】对手线程点名扫描（**不抓栈**）。
     *  <p>背景：原来在服务端 tick 线程里调 {@code Thread.getAllStackTraces()} —— 那是一次 native 全量抓栈，
     *  会短暂冻结整个 VM（违反自家铁律④「禁止 tick 线程调 getAllStackTraces」）。现在改走 ThreadMXBean，
     *  **只取线程名/id**（getThreadInfo(ids, 0) 的第二个参数 0 = 不抓栈）。 */
    private static int sweepSuspectThreads199() {
        int hit = 0;
        try {
            java.lang.management.ThreadMXBean mx = java.lang.management.ManagementFactory.getThreadMXBean();
            long[] ids = mx.getAllThreadIds();
            java.lang.management.ThreadInfo[] infos = mx.getThreadInfo(ids, 0); // 0 = 不抓栈
            long self = Thread.currentThread().getId();
            for (int i = 0; i < ids.length; i++) {
                try {
                    if (ids[i] == self) {
                        continue;
                    }
                    java.lang.management.ThreadInfo ti = (infos == null || i >= infos.length) ? null : infos[i];
                    String n = ti == null ? null : ti.getThreadName();
                    if (n == null) {
                        continue;
                    }
                    String low = n.toLowerCase(java.util.Locale.ROOT);
                    // 【修626-C · 2026-10-11 判据清理】两处修正：
                    //  ① 归一化连字符/下划线再比对：不同命名风格的线程名统一处理。
                    //  ② 先排除我方线程：原判据没有任何"自己人"豁免，名字一撞就会打断自己。
                    //     我方线程名约定：terminalbane*/tb-*（与 agent 侧修458/修427 的基线一致）。
                    String norm = low.replace("-", "").replace("_", "").replace(" ", "");
                    if (norm.contains("terminalbane") || low.startsWith("tb-")) {
                        continue;
                    }
                    // 【修915】不再按"对方线程名"判：凡是**看起来像模组自定义线程**（不含原版/网络/工作池关键词）
                    //   都算候选，命中后仍只记账（threadChop 默认 false 才真打断）。
                    boolean vanillaThread = norm.contains("server") || norm.contains("render")
                            || norm.contains("netty") || norm.contains("worker")
                            || norm.contains("forkjoin") || norm.contains("commonpool")
                            || norm.contains("main") || norm.contains("scheduler")
                            || norm.contains("timer") || norm.contains("pool");
                    if (!vanillaThread) {
                        hit++;
                        boolean disarm626 = ActionLedger.disarmAll(); // 【修626-G】熔断感知
                        // 【修1219】彻底不再 interrupt：即便 threadChop=true 也只留证。
                        //   名字判据既会误杀宿主线程也能被对手改名绕过，收益远低于突死风险。
                        if (disarm626) {
                            SilentWatch.count("Suppressor.threadChopDisarmed", new IllegalStateException("disarm"));
                        } else {
                            ActionLedger.record("chop543", n + "（修543 命中，仅记账不打断）");
                        }
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#sweepSuspectThreads199", ignored);
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#sweepSuspectThreads199", ignored);
        }
        return hit;
    }

    /** 【修556】按 id 找 Thread 对象（只在线程组里枚举，不抓栈；仅 threadChop=true 时走到）。 */
    private static Thread findThreadById199(long id) {
        try {
            ThreadGroup g = Thread.currentThread().getThreadGroup();
            while (g != null && g.getParent() != null) {
                g = g.getParent();
            }
            if (g == null) {
                return null;
            }
            Thread[] buf = new Thread[Math.max(64, g.activeCount() * 2 + 16)];
            int n = g.enumerate(buf, true);
            for (int i = 0; i < n; i++) {
                Thread t = buf[i];
                if (t != null && t.getId() == id) {
                    return t;
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#findThreadById199", ignored);
        }
        return null;
    }

    /** 谁对我造成过伤害 → 也进压制名单（通用「谁打我我打谁」，不看名字）。 */
    public static void registerAttacker(Entity attacker) {
        try {
            if (!BaneConfig.retaliateLadder) {
                return;
            }
            register(attacker);
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#registerAttacker", ignored);
        }
    }

    /** 服务端每 tick 调用（内部 100ms 节流；名单为空时零开销）。 */
    public static void tick() {
        try {
            // 【2026-10-20】安全/研究档：不压制、不复活清扫。
            if (ModeGate.noIntervention()) {
                return;
            }
            if (!BaneConfig.suppressKill) {
                return;
            }
            // 【车45AV · 修543】★拆线程＝**只记账不打断**（默认；用户点名「不要了」）★
            // 旧行为：每 10 秒按线程名扫并 interrupt() ——
            // 实测对手线程会立刻重建 ⇒ 打断—重建的 churn 把服务端/渲染线程一起拖慢。
            // 现在：只在开关 threadChop=true 时才打断；默认仅统计（60 秒报一行）。
            try {
                if (++threadSweepTick % 1200 == 0) {
                    // 【车45BM ·修556】不再在 tick 线程里 Thread.getAllStackTraces()（会短暂冻结整个 VM）
                    //  改用 ThreadMXBean 只取线程名/id ⇒ 零抓栈（仅 threadChop=true 时才去拿 Thread 对象打断）
                    int hit199 = sweepSuspectThreads199();
                    if (hit199 > 0) {
                        GuardEvents.reportThrottled("suspectThread199", BaneConfig.threadChop
                                ? ("【拆线程】已再次打断对方线程 ×" + hit199)
                                : ("【修543 拆线程仅记账】对方线程在场 ×" + hit199 + "（不再打断）"));
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#tick", ignored);
            }
            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            // ---------- 【第32轮修84】类型连坐：**每 tick 都清**（不再受 50ms 节流限制） ----------
            // 被连坐的类型就是"越打越多"的那一类（实测：清了 3 次，20 秒后又变成 5 只），
            // 必须抢在它下一轮复制之前按掉；单类型每轮有上限（TypePurge.TYPE_SWEEP_PER_PASS），开销可控。
            // 【车45AV · 修541】类型清场从“每 tick 一轮”降为 **每 500ms 一轮**
            // 【修1122】再降一级 100ms → 500ms：本局 `EntityPurge=3092ms/分钟` 里相当一部分是
            //   这条路径（每轮对每个在案类型挑 6 个目标走 escalate=进对手判死覆写）。
            //   对手复制节奏是"秒级"，500ms 一轮仍然抢在它前面；单轮上限不变。
            if (!TypePurge.TYPE_SWEEP.isEmpty() && now - lastTypeSweep >= 500L) {
                lastTypeSweep = now;
                sweepTypes(server, now);
            }
            if (LIST.isEmpty()) {
                return;
            }
            if (now - lastSweep < PASS_MS) {
                return;
            }
            lastSweep = now;
            int processed = 0;
            for (Map.Entry<UUID, long[]> entry : LIST.entrySet()) {
                if (processed >= MAX_PER_PASS) {
                    break;
                }
                UUID id = entry.getKey();
                long[] state = entry.getValue();
                if (state == null || state.length < 5) {
                    LIST.remove(id);
                    continue;
                }
                if (now > state[0]) {
                    // ---------- 第31轮修56：压制改成"**直到真的消失为止**" ----------
                    // 旧行为：一到点就放手（对手往往在放手后又冒出来）。
                    // 新行为：过期后**不放手** —— 只要还在（state[3] = 上次看到它的时刻）就每轮续 3 秒；
                    // 连续 3 秒完全看不到它 = 真消失 → 报"压制成功"并放行；
                    // 兜底：单个目标最多粘 10 分钟（防止永久锁死名单）。
                    if (BaneConfig.suppressUntilGone) {
                        if (state.length < 6) {
                            state = java.util.Arrays.copyOf(state, 6);
                            LIST.put(id, state);
                        }
                        if (state[5] == 0L) {
                            state[5] = now; // 第一次过期：记下"开始粘"的时刻
                        }
                        boolean gone = state[3] <= 0L || (now - state[3]) > 3000L; // 从没再见到 = 也算真消失
                        if (gone && !(state.length >= 8 && state[7] == 1L)) {
                            // 【第32轮修200】普通目标：维持旧行为——“成功”即放行（避免隔离名单膨胀）
                            if (now - LAST_DONE_LOG.get() > 1000L
                                    && LAST_DONE_LOG.compareAndSet(LAST_DONE_LOG.get(), now)) {
                                LOG.info("[TerminalBane] 压制成功：目标已从世界消失（等级 {}，UUID {}）", state[1], id);
                            }
                            try {
                                java.lang.ref.WeakReference<Entity> wr = LAST_SEEN.remove(id);
                                Entity last = wr == null ? null : wr.get();
                                if (last != null) {
                                    DeepCleanup.onRemoved(last);
                                }
                            } catch (Throwable ignored) {
                                SilentWatch.count("Suppressor#tick", ignored);
                            }
                            tombstone(id, now); // 【第32轮修204】记“墓碑”：被杀后同 UUID 又回来 → 下一刀自动升级复活型
                            LIST.remove(id);
                            continue;
                        }
                        if (gone) {
                            // 【第32轮修200】“复活型”：进入隔离期（默认 5 分钟）不立即放行 —— 防它靠自家回调 / 复活登记把同一实体再塞回来（实机：42 秒内复活 3 次）。
                            if (state.length < 7) {
                                state = java.util.Arrays.copyOf(state, 7);
                                LIST.put(id, state);
                            }
                            if (state[6] == 0L) {
                                state[6] = now;
                                StoreSentinel.persistUuid(id, null, QUARANTINE_MS); // 【第32轮修214】隔离期落盘（重启不清空）
                                if (now - LAST_DONE_LOG.get() > 1000L
                                        && LAST_DONE_LOG.compareAndSet(LAST_DONE_LOG.get(), now)) {
                                    LOG.info("[TerminalBane] 压制成功：目标已从世界消失（等级 {}，UUID {}）→ 进入隔离 {} 秒（防复活）",
                                            state[1], id, QUARANTINE_MS / 1000L);
                                }
                                // 【第32轮修97】确认消失：对残留（血条 / 静态名单）做最后一遍深度清理
                                try {
                                    java.lang.ref.WeakReference<Entity> wr = LAST_SEEN.remove(id);
                                    Entity last = wr == null ? null : wr.get();
                                    if (last != null) {
                                        DeepCleanup.onRemoved(last);
                                    }
                                } catch (Throwable ignored) {
                                    SilentWatch.count("Suppressor#tick", ignored);
                                }
                            }
                            if (now - state[6] >= QUARANTINE_MS) {
                                // 【第32轮修214】放行前复核（观察窗）：隔离期满，但最近 60 秒还见过它 ⇒ 不算真放行
                                if (BaneConfig.storeObserve && state.length > 3 && state[3] > 0L
                                        && (now - state[3]) < StoreSentinel.OBSERVE_MS) {
                                    state[6] = now;
                                    state[0] = now + 3000L;
                                    continue;
                                }
                                tombstone(id, now); // 【第32轮修204】隔离期满放行也记墓碑（再回来 → 直接升级复活型）
                                StoreSentinel.releaseUuid(id); // 【第32轮修214】真放行 → 从隔离档案里摘掉
                                LIST.remove(id); // 隔离期满且一直没再见到 → 真放行
                                continue;
                            }
                            state[0] = now + 3000L; // 隔离期内继续每轮巡查（发现再塞回就继续压）
                        } else {
                            state[0] = now + 3000L; // 续期：每轮再看
                        }
                    } else {
                        LIST.remove(id);
                        continue; // 压制期到 → 放行（旧行为）
                    }
                }
                // P1 性能退避：同一目标刚刚被看见时无需再次全量复制所有实体；
                // 复活链仍会在下一观察窗内被发现，但不再每 50ms 扫全世界。
                if (state[3] > 0L && now - state[3] < 500L && now <= state[0]) {
                    continue;
                }
                boolean urgent = true; // 第31轮修40：L1/L2 都是便宜操作 ⇒ 每轮（50ms）都动手，频率必须压过对手的自我修复
                // 第31轮修44（审计）：urgent 恒为 true ⇒ 下面这段节流已成死代码，直接删掉，
                // 靠 PASS_MS=50ms 控制频率即可（≤20 次/秒）。
                boolean heavy = (now - state[4] >= HEAVY_MS) && (now >= heavyBackoffUntil);
                boolean found = false;
                for (ServerLevel level : server.getAllLevels()) {
                    if (found) {
                        break;
                    }
                    try {
                        for (Entity e : StoragePurger.copyAll(level.getEntities().getAll())) { // 【修242 b5】快照化
                            if (e == null || !id.equals(e.getUUID())) {
                                continue;
                            }
                            found = true;
                            processed++;
                            state[2]++;
                            if (state[2] >= 3 && state[1] < 6L) {
                                state[1]++;       // 每被"救回来"3 次 → 提升一级手段（【第32轮修83】上限 4 → 6：L5/L6 = 类型连坐）
                                state[2] = 0;
                                // 第31轮修36：升级说明对面很赖 → 再给它 8 秒压制期
                                state[0] = Math.max(state[0], now + 8000L);
                            }
                            state[3] = now;
                            if (state.length >= 7) {
                                state[6] = 0L; // 【第32轮修200】又见到它 → 隔离计时清零
                            }
                            // 【第32轮修97】记住"最后一次见到的实体"（确认消失时对它做最后一遍深度清理）
                            try {
                                LAST_SEEN.put(id, new java.lang.ref.WeakReference<>(e));
                                if (LAST_SEEN.size() > 256) {
                                    LAST_SEEN.entrySet().removeIf(en -> en.getValue() == null || en.getValue().get() == null);
                                }
                            } catch (Throwable ignored) {
                                SilentWatch.count("Suppressor#tick", ignored);
                            }
                            // 第31轮修39：每次"动手"都刷新封印（顽抗目标封 60 秒；被拒绝时还会自动延长）
                            refreshSeal(e, state[1] >= 3L ? SEAL_LONG_MS : SEAL_MS);
                            long t0 = TrustedClock.monoMillis();
                            // 【第32轮修207】减压：同一目标 500ms 内不做重复阶梯（右键按住时 50ms/轮 → 降为 2 次/秒）
                            if (rateLimit("list:" + id, 500L)) {
                                escalate(e, (int) state[1], heavy);
                            }
                            long cost = TrustedClock.monoMillis() - t0;
                            if (heavy) {
                                state[4] = now;
                                if (cost > HEAVY_COST_LIMIT) {
                                    heavyBackoffUntil = now + 5000L; // 太重 → 退避 5 秒
                                }
                            }
                            if (now - LAST_LOG.get() > 1500L && LAST_LOG.compareAndSet(LAST_LOG.get(), now)) {
                                LOG.info("[TerminalBane] 压制中（等级 {}/{}）：{} @ {} 仍存在 —— 已按阶梯处理"
                                                + "（血量={} 无敌={} 已移除={}）",
                                        state[1], heavy ? "重手段" : "轻手段",
                                        e.getClass().getName(), level.dimension().location(),
                                        hpOf(e), invOf(e), removedOf(e));
                            }
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#tick", ignored);
                    }
                }
                // 【第32轮修205】复活型（隔离中）不再走这里的“打死了”中途播报 —— 由隔离逻辑接管（防“压制成功”误报）
                if (!found && !(state.length >= 8 && state[7] == 1L)
                        && now > state[0] - (Math.max(1000L, BaneConfig.suppressSeconds * 1000L)) + 1000L) {
                    // 前 1 秒允许"还没被加回来"的空窗；之后仍找不到 → 视为真消失
                    // 第31轮修44：**明确报一声"打死了"**（原来只把压制期清零，日志安静得没法确认成败）
                    if (now - LAST_DONE_LOG.get() > 1000L && LAST_DONE_LOG.compareAndSet(LAST_DONE_LOG.get(), now)) {
                        LOG.info("[TerminalBane] 压制成功：目标已从世界消失（等级 {}，UUID {}）", state[1], id);
                    }
                    state[0] = Math.min(state[0], now);
                    // 【第32轮修97】"世界已找不到它"也做最后一遍深度清理（血条/静态名单残留兜底）
                    try {
                        java.lang.ref.WeakReference<Entity> wr = LAST_SEEN.get(id);
                        Entity last = wr == null ? null : wr.get();
                        if (last != null) {
                            DeepCleanup.onRemoved(last);
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#tick", ignored);
                    }
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#tick", ignored);
        }
    }

    private static String hpOf(Entity e) {
        try {
            if (e instanceof LivingEntity le) {
                return le.getHealth() + "/" + le.getMaxHealth();
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#hpOf", ignored);
        }
        return "-";
    }

    private static String invOf(Entity e) {
        try {
            return Boolean.toString(e.isInvulnerable());
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#invOf", ignored);
        }
        return "?";
    }

    private static String removedOf(Entity e) {
        try {
            return Boolean.toString(e.isRemoved());
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#removedOf", ignored);
        }
        return "?";
    }

    /** 阶梯：等级越高、手段越硬。{@code heavy} = 是否允许"重手段"（深挖容器 / 断骑乘）。 */
    public static boolean escalate(Entity e, int level, boolean heavy) {
        // 【P0-1/K-02】这是致死底牌：必须是真玩家/外部调用/模式闸三重拒绝。
        // 【2026-12-16】真玩家即使处于自伤会话也不进底牌：escalate 会做类型清场/摘表/总攻，
        //   对 ServerPlayer 类型 = 全维度清场（掉帧+把真人摘出世界）。真玩家自伤走专用轻量线。
        if (e == null || BaneCore.isRealPlayer(e) || BaneCore.isStructuralRealPlayer(e)) {
            return false;
        }
        if (!CallerGuard.isInternalCaller("com.terminalbane.core.Suppressor")) {
            CallerGuard.report("Suppressor.escalate", e.getType().toString());
            return false;
        }
        if (ModeGate.skip("Suppressor.escalate") && !SelfKillPass.active(e)) {
            return false;
        }
        boolean touched = false;
        // 【第32轮修85】我们自己的击杀流程要放行语义改写（否则 isDeadOrDying()=true 会让我们跳过 die()）
        boolean semPrev = enterBypassFast();
        // 【车45EI ·修599】攻击端·拆甲：阶梯每一级都先开窗（写血 / die / 摘容器不是白打）
        try {
            ArmorBreak.open(e, 8000L);
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#escalate", ignored);
        }
        // 【第31轮修69】这里**不再**无脑 rememberGhost —— 只在下面“服务端真的摘掉了”时记，
        // 否则客户端会把**服务端还活着**的实体也清掉（现象就是生物“隐身”）。
        try {
            // ---------- L1：拆掉一切"保命壳" ----------
            try {
                e.setInvulnerable(false);
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#escalate", ignored);
            }
            try {
                e.invulnerableTime = 0;
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#escalate", ignored);
            }
            // 【第32轮修195】“自定义体系”破防：清自定义无敌墙（如 iInvulnerableTime）+ 自定义血量（ssSetHealth）→ 0
            try {
                CustomDefenseBreaker.strike(e);
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#escalate", ignored);
            }
            // 【第32轮修206】外部生物模组 系“面板外血量”破防（每轮都压，防自回血）
            try {
                PanelHealthBreaker.strike(e);
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#escalate", ignored);
            }
            // 【第32轮修200】每轮都拆一遍对方的实体回调（它会每 tick 装回来 —— 不给它重装的机会）
            try {
                breakEntityCallback(e);
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#escalate", ignored);
            }
            if (e instanceof LivingEntity le) {
                try {
                    for (MobEffectInstance inst : new ArrayList<>(le.getActiveEffects())) {
                        if (inst != null && inst.getEffect() != null
                                && inst.getEffect().getCategory() == MobEffectCategory.BENEFICIAL) {
                            le.removeEffect(inst.getEffect());
                        }
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                try {
                    le.setAbsorptionAmount(0.0F);
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                try {
                    if (le.getAttribute(Attributes.MAX_HEALTH) != null
                            && le.getAttribute(Attributes.MAX_HEALTH).getBaseValue() > 1024.0D) {
                        le.getAttribute(Attributes.MAX_HEALTH).setBaseValue(20.0D);
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                touched = true;
            }
            // ---------- L2：写血 0 / die / 移除 ----------
            // 【修422】★就绪门控★：资源未加载完就「致死」会走到 LootTable ⇒
            //   Forge 的战利品管理器未就绪 ⇒ 抛 IllegalStateException（实机崩溃）。
            //   未就绪 ⇒ 只做**非致命压制**（后面的 setRemoved/discard 不掉战利品，照常执行）。
            if (level >= 1 && !com.terminalbane.core.ReadyGate.lethalOk()) {
                com.terminalbane.core.ReadyGate.noteBlocked();
            } else if (level >= 1) { // 第31轮修40：任何等级都尝试处决（原来等级 1 不处决 ⇒ 前期等于没打）
                float oldHp = -1.0F; // 【第32轮修90】顽固清扫用
                if (e instanceof LivingEntity le) {
                    try {
                        oldHp = le.getHealth();
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#escalate", ignored);
                    }
                    try {
                        byte[] guard = BYPASS.get();
                        // 【CR88h · H3】必须恢复"进入前"的值，不能写死 0：
                        // 外层 escalate 开头已经 enterBypass()，这里写 0 会把外层放行态一起清掉 ⇒
                        // 后面的 isDeadOrDying() 被语义层改成 true ⇒ die() 永远不执行（死亡/掉落整条链丢失）。
                        byte prevBypass = guard[0];
                        guard[0] = 1; // 让我们自己写血 0 时不被自家"血量写入闸门"拦下
                        try {
                            le.setHealth(0.0F);
                        } finally {
                            guard[0] = prevBypass;
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#escalate", ignored);
                    }
                    try {
                        if (!le.isDeadOrDying()) {
                            le.die(e.damageSources().genericKill());
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#escalate", ignored);
                    }
                }
                try {
                    // 【接手轮·为何这里**不用** KillService】本类专治"对手覆写/空实现移除路径"的实体：
                    //   干净路径（remove(DISCARDED)）在它们身上可能被 levelCallback 空实现吃掉；
                    //   这里要的是"直调 final 的 setRemoved + 紧随的 discard + 字段级兜底"。
                    //   分层口径见 KillService 类注释「三层手段与边界」。
                    e.setRemoved(Entity.RemovalReason.KILLED);
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                try {
                    e.discard();
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                // 【第32轮修96】深度清理：防"血条+模型残留"（补移除包 / 摘血条 / 静态名单手术）
                try {
                    DeepCleanup.onRemoved(e);
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                // 【第32轮修87】同步血量写 0（客户端血条/读 synched 的调用方也看到"已死"；借鉴通用做法 的同步侧写法）
                try {
                    syncDeathData(e);
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                // 【P0-2】只有确认离表才写 removalReason；否则字段直写会把目标变成半幽灵。
                if (!BaneCore.stillInLevel(e)) {
                    try {
                        forceRemovedReason(e);
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#escalate", ignored);
                    }
                    try {
                        scrubStubborn(e, oldHp);
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#escalate", ignored);
                    }
                } else {
                    SilentWatch.count("Suppressor.escalate.halfGhost");
                }
                // ---------- L2.5（第31轮修36）：从服务端 tick 表摘除 ----------
                // 第31轮修41：**默认关掉** —— 实测"主动摘 tick 表"会让某些第三方 tick 表 mixin 混入 null 实体，
                // 客户端 tick 循环拿到 null 直接 NPE 崩溃（crash-2026-09-19_12.56.15）。
                // 现在改由"冻 tick"实现同样效果且不破坏别人的表：EntityTickGateMixin + LivingEntityTickGateMixin。
                if (BANE_TICKLIST_PULL) {
                    try {
                        if (e.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                            TickGuard.removeFromTickList(sl, e);
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("Suppressor#escalate", ignored);
                    }
                }
                touched = !BaneCore.stillInLevel(e);
                // 【修737 · 通用做法：zeroBounds/SelectorHide】确认没摘掉（还站着）⇒
                //   零碰撞箱（抓不到人/点选不到）+ 选择器隐形（/kill @e、execute as @e 看不到）。
                //   两条独立 try：任何一条失败都不能影响另一条，也不能影响后面的 L3/L4。
                if (!touched) {
                    try {
                        com.terminalbane.core.ZeroBounds.zero(e);
                    } catch (Throwable tb) {
                        SilentWatch.count("Suppressor#zeroBounds", tb);
                    }
                    try {
                        com.terminalbane.core.SelectorHide.hide(e);
                    } catch (Throwable tb) {
                        SilentWatch.count("Suppressor#selectorHide", tb);
                    }
                }
            }
            // 【第32轮修207】减压：L3/L4 的“全维度掏容器”合并节流（同一目标 1.2s 一次）
            boolean doPurge = heavy && rateLimit("purge:" + e.getUUID(), 1200L);
            // ---------- L3：全维度容器深度摘除（重手段，只在 heavy 时做） ----------
            if (level >= 3 && doPurge) {
                try {
                    MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
                    if (server != null) {
                        for (ServerLevel lv : server.getAllLevels()) {
                            try {
                                if (StoragePurger.purge(lv, e)) {
                                    GhostRegistry.rememberGhost(e); // 第31轮修69：服务端确认摘掉了 ⇒ 客户端也可以清
                                    DeepCleanup.onRemoved(e); // 【第32轮修96】深度清理：补移除包 / 摘血条 / 静态名单手术
                                }
                            } catch (Throwable ignored) {
                                SilentWatch.count("Suppressor#escalate", ignored);
                            }
                        }
                    } else {
                        if (StoragePurger.purge(e.level(), e)) {
                            GhostRegistry.rememberGhost(e);
                            DeepCleanup.onRemoved(e); // 【第32轮修96】
                        }
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                touched = true;
            }
            // ---------- L4：断开骑乘关系后再摘一次（重手段） ----------
            if (level >= 4 && doPurge) {
                try {
                    for (Entity passenger : new ArrayList<>(e.getPassengers())) {
                        try {
                            passenger.stopRiding();
                        } catch (Throwable ignored) {
                            SilentWatch.count("Suppressor#escalate", ignored);
                        }
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                try {
                    e.stopRiding();
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                try {
                    if (StoragePurger.purge(e.level(), e)) {
                        GhostRegistry.rememberGhost(e); // 第31轮修69
                        DeepCleanup.onRemoved(e); // 【第32轮修96】
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                touched = true;
            }
            // ---------- L5（第32轮修83）：**类型连坐** ----------
            // 扛到第 5 级 ⇒ 认定"这个类型会反复复活" ⇒ 把它整个类型拉进清场名单：
            // 之后每轮把「同类型的任何实例」按同一套阶梯处理（不限 UUID、不限位置、不限距离），
            // 并由「生成拦截」在加入世界时就拒掉。
            if (level >= 5) {
                try {
                    String cls = normType(e.getClass().getName()); // 【第32轮修200】归一化名（曾致“类型连坐”日志每轮刷屏）
                    // 【修1102】★L5 自动连坐必须带"复活证据"★
                    //   12-03 22:17 局：EpicGod 被砍 4 剑就升到 L5 ⇒ 整类 90 秒禁生
                    //   （41 条「已拒绝生成（类型清场）」）⇒ 用户想再召唤它时"放不出来"，
                    //   而且旧文案写"5 分钟·命中续期"，与修622 改成的"不续期"实现自相矛盾。
                    //   现在只对「复活型 / 幽灵名单命中（这个 UUID 我们亲手清过）」入案：
                    //   普通 BOSS 被打死就死，不再因为"打了 4 剑"被整类禁生。
                    boolean reviveEvidence1102 = false;
                    try {
                        reviveEvidence1102 = isReviverLikely(e)
                                || com.terminalbane.core.GhostRegistry.isRememberedGhost(e.getUUID());
                    } catch (Throwable ignored) {
                        /* 允许：取证失败按"无证据"处理（宁可不连坐，也不误禁一整类） */
                    }
                    if (!reviveEvidence1102) {
                        GuardEvents.reportThrottled("l5noRevive:" + cls,
                                "[修1102 连坐闸] " + cls + " 升到 L5，但**没有复活证据** ⇒ 只清当前实例，"
                                        + "不把整类拉进类型清场（否则玩家重新召唤也放不出来）");
                    } else if (!BaneConfig.typeAutoBan) {
                        /* 【修622】总闸关着：只有手动点名才入案 */
                    } else {
                        // 【2026-12-16】先 sweepType 再按真实入表结果打日志：sweepType 会拒绝原版/盟友/自己类型，
                        //   旧顺序“先打已进入类型清场、后校验”会误报（ServerPlayer 曾因此被误报进清场 90 秒）。
                        boolean wasIn = TypePurge.TYPE_SWEEP.containsKey(cls);
                        sweepType(cls, TypePurge.sweepMs());
                        if (!wasIn && TypePurge.TYPE_SWEEP.containsKey(cls)) {
                            LOG.info("[TerminalBane] 类型连坐：{} 已进入类型清场（全维度全灭 · 禁止再生 · {} 秒 · 不续期 · 到期自动解除）",
                                    cls, TypePurge.sweepMs() / 1000L);
                        }
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("Suppressor#escalate", ignored);
                }
                touched = true;
            }
        } catch (Throwable ignored) {
            SilentWatch.count("Suppressor#escalate", ignored);
        }
        exitBypass(semPrev);
        return touched;
    }

    /**
     * 【CR88m】廉价“是否可能压制任何目标”判据：只读三张表的 empty 状态，不查实体/不取 UUID。
     * <p>热路径（EntityTickGate / HealthGate）先用它短路；返回 true 时再走完整的 isSuppressed。
     * <p>异常时返回 true（保守：宁可不跳过保护）。
     */
    public static boolean any() {
        try {
            if (!BaneConfig.suppressKill) {
                return false;
            }
            if (!LIST.isEmpty()) {
                return true;
            }
            if (!SEALS.isEmpty()) {
                return true;
            }
            return !TypePurge.TYPE_SWEEP.isEmpty();
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 第31轮修38：这个实体是否**正在被我方压制**（供「禁止重新加入世界」的 mixin 判定）。
     * <p>只看 UUID + 压制期是否到期 ⇒ 不看名字、不看类型。
     */
    public static boolean isSuppressed(Entity e) {
        try {
            if (e == null || !BaneConfig.suppressKill) {
                return false; // 第31轮修44（审计）：总开关关掉时，冻结/血量闸门也必须一起停，否则“关了开关还在压制”
            }
            long now = TrustedClock.monoMillis();
            // 【第32轮修83】类型连坐：该类型已被拉进"类型清场"名单
            // ⇒ 一律视为"压制中"（不许加入世界 / 冻 tick / 血量写入闸门全程生效）
            if (Suppressor.typeBanned(e.getClass().getName())) {
                return true;
            }
            // 第31轮修39：UUID 命中 或 落在生成封印内（同类型+同位置）
            if (Suppressor.uuidHit(e, now)) {
                return true;
            }
            Seal s = sealHit(e, now);
            if (s == null) {
                return false;
            }
            if (BaneConfig.suppressKill && !BaneCore.isRealPlayer(e) && !BaneCore.isStructuralRealPlayer(e)) {
                return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    // ==================================================================================
    // 第31轮修64：**客户端幽灵名单**

    // ==== 【第32轮修245 拆巨石】幽灵域已迁 GhostRegistry；兼容门面（外部 API 零改动） ====
    public static void rememberGhost(Entity e) {
        GhostRegistry.rememberGhost(e);
    }
    public static boolean isClientGhostOnly(Entity e) {
        return GhostRegistry.isClientGhostOnly(e);
    }
    public static boolean isGhostCandidate(Entity e) {
        return GhostRegistry.isGhostCandidate(e);
    }
    public static int activeCount() {
        return GhostRegistry.activeCount();
    }
    public static java.util.List<String> ghostNames() {
        return GhostRegistry.ghostNames();
    }
    public static void clear() {
        LIST.clear();
        GhostRegistry.clearGhosts(); // 第31轮修64：换世界/退出时一起清
            }

    /**
     * 【第32轮修113】清理「禁生成黑名单」——类型连坐名单（TypePurge.TYPE_SWEEP）+ 连坐窗口计数（TypePurge.TYPE_HITS）。
     * <p>被误伤的生物类型立刻恢复正常生成；开关本身不受影响。
     *
     * @return 清理掉的类型条数
     */
    /**
     * 【20261223 · 回响物语 writeBooleanFields 对等】把目标类继承链上的所有**实例 boolean 字段**置 false。
     * <p>只在 {@link BaneConfig#scrubEntityBooleans} 开启时于处决链×除名阶段调用；
     * 比较激进（可能清掉实体内部状态位），默认关。
     * @return 被从 true 置为 false 的字段数
     */
    public static int scrubEntityBooleans(Entity e) {
        int n = 0;
        try {
            if (e == null) {
                return 0;
            }
            for (Class<?> c = e.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                java.lang.reflect.Field[] fs;
                try {
                    fs = c.getDeclaredFields();
                } catch (Throwable t) {
                    continue;
                }
                for (java.lang.reflect.Field f : fs) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType() != boolean.class) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        if (f.getBoolean(e)) {
                            f.setBoolean(e, false);
                            n++;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("Suppressor.scrubEntityBooleans", t);
        }
        return n;
    }

    public static int clearTypeSweep() {
        try {
            int n = TypePurge.TYPE_SWEEP.size();
            TypePurge.TYPE_SWEEP.clear();
            try {
                TypePurge.TYPE_HITS.clear();
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#clearTypeSweep", ignored);
            }
            // 【车45CU ·修571】与 TypePurge.clearInCase 同口径的「真正解禁三件套」：
            //   ① 清持久化类型档案（否则载入/重启回灌 ⇒ 解禁无效）；② 立刻还原渲染器/可见性。
            int np = 0;
            try {
                np = StoreSentinel.clearPersistedTypes();
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#clearTypeSweep", ignored);
            }
            int nr = 0;
            try {
                nr = com.terminalbane.client.InCaseRendererMute.forceRestore();
            } catch (Throwable ignored) {
                SilentWatch.count("Suppressor#clearTypeSweep", ignored);
            }
            LOG.info("[TerminalBane] [修113/修571 清理禁生成] 已清 {} 个类型；档案清 {} 条 · 渲染/可见性还原 {} 项",
                    n, np, nr);
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }
}