package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR85s · 2026-10-23 / 20261224 统一】左键攻击方式之一：**改血**（{@link BaneConfig.LeftClickMode#HEALTH_CHANGE}）。
 * <p>原只写一次（HEALTH_ONLY）与只钉死（HEALTH_PIN）已合并：命中先 {@link #strike} 全量写血，
 * 再无条件 {@link #strikePin} 起钉/读锁（见 {@link #changeHealth}），随后由持续写血把血钉到死。
 *
 * <p><b>为什么要这个模式</b>：面对「血量被藏在别处 / 死亡链被架空」的对手（本轮测试靶
 * healthtestentity 的 Tier1~4 就是这样：getHealth/isAlive/isDeadOrDying 全被 mixin 接管，
 * hurt 每次最多扣 10 且每 10 tick 只能挨一下、最低 1 点），全链处决会把「拆甲 / 破壁 / 写血 / die / 除名」
 * 一次性全打出去——**打死了也说不清是哪一步起的作用**。改血把变量收到一个：
 * 只写血量，然后看 getHealth 读不回 0，就知道「血压根没写进去」；读回 0 却不死，
 * 就知道「血写进去了、死亡链被架空」。
 *
 * <p><b>纪律</b>：
 * <ul>
 *   <li>做血量写入（{@code setHealth} + {@link HealthFieldProbe} 行为指纹字段写），并【20261225】在命中后
 *       进入死亡态（{@code dead/deathTime} + 直调原版 {@code die}）；不拆甲、不走全链处决，
 *       实际移除仍由钉血/原版收尾；</li>
 *   <li>写自己人/对手都要过 {@link Suppressor#enterBypass()}（否则被自家血量闸门取消）；</li>
 *   <li>未就绪（{@link ReadyGate#lethalOk()} 假）时不写——与全链处决同口径；</li>
 *   <li>异常一律吞掉并计数，绝不把异常抛回 tick 路径。</li>
 * </ul>
 */
public final class HealthOnlyAttack {

    /** 改血命中次数（自证）。 */
    private static final AtomicLong HITS = new AtomicLong();
    /** 改血判定为「已死」的次数。 */
    private static final AtomicLong DEAD = new AtomicLong();
    private static volatile String last = "无";
    /** 【CR85s】2 tick 后复核：改血在“每 tick 回夹”的靶子上会当场假死，必须晚一拍再读一次。 */
    private static final Queue<Pending> PENDING = new ConcurrentLinkedQueue<Pending>();
    private static final AtomicLong BOUNCED = new AtomicLong();

    /**
     * 【20261224 · 统一改血】一次命中 = <b>strike 全量写血 + strikePin 立即起钉/读锁</b>，两者都跑。
     *
     * <p>为什么不能按 strike 返回值短路：旧实机 iron_golem/某技能实体 只从 200→190（只有剑本身 5% 伤害），
     * 原因是 strike 写中一个探针字段就返回 true（fields&gt;0），调用方于是不再进 BaneCore 起钉/读锁；
     * 之后的刀又只走 strike，永远没有持续写血与读锁。现在无论 strike 是否返回 true，都继续 strikePin。
     * 命中后若目标活类覆写了血量/判死方法，立即请求 agent 剥掉其死亡链覆写。
     *
     * @param source 命中来源（leftClick/hurtEnemy/partEntity/sweep/execute），只用于日志
     * @return true = 全量写血或起钉至少一路生效；false = 两路都未生效（调用方可回落全链）
     */
    public static boolean changeHealth(Entity entity, Player player, String source) {
        if (entity == null) {
            return false;
        }
        // 【20261226】直连入口（左键/挥剑/hurtEnemy/右键实体）也纳入事务；
        //   若正处在 BaneCore.execute 里，begin 看到线程已有事务会返回 null，由外层统一收口。
        ExecutionTxn.Scope txn = ExecutionTxn.begin(entity, player,
                "health:" + (source == null ? "?" : source));
        boolean ok = false;
        try {
            ok = changeHealth0(entity, player, source);
            return ok;
        } finally {
            if (txn != null) {
                txn.finish(ok);
            }
        }
    }

    private static boolean changeHealth0(Entity entity, Player player, String source) {
        if (entity == null) {
            return false;
        }
        // 【修1220】目标已被真值击杀/注销（mirror-truth 或其它调用点先移除了它）⇒ 不再对已移除实体
        //   重复 strike/strikePin/进入死亡态/发客户端死亡动画；半幽灵（isRemoved 但仍在表）继续按旧链处理。
        try {
            if (entity.isRemoved() && !com.terminalbane.core.BaneCore.stillInLevel(entity)) {
                return false;
            }
        } catch (Throwable ignored) {
            /* 允许：读不到移除态按旧链继续 */
        }
        boolean struck = false;
        boolean pinned = false;
        boolean deathState = false;
        // 【20261224】写血前先抓一次真血：strike 会立刻写 0 并上同步读锁，strikePin 里再读只能是 0，
        //   而 cancelPin 的“取消钉血还原原血”依赖 originalHealth>0。这里把写血前的值交给起钉记录，
        //   锁仍在 strikePin 之后才套（见下方即时剑锁），不会把原血读成 0。
        float originalBeforeHit = Float.NaN;
        try {
            Entity rootPre = rootOf(entity);
            if (rootPre instanceof LivingEntity preLe) {
                originalBeforeHit = readbackOf(preLe);
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.change.preHealth", t);
        }
        try {
            struck = strike(entity, player);
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.change.strike", t);
        }
        try {
            pinned = strikePin(entity, player, originalBeforeHit);
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.change.pin", t);
        }
        // 【20261225】★改血模式加入“进入死亡态”★
        //   旧版只写血 0 后等原版 deathTime/tickDeath（或 6 tick 后兜底）：目标若把 setHealth/die/tickDeath
        //   覆写掉（某实体模组 的 die 是空实现、某内容模组 的 tickDeath 直接 通用复活方法），血即使写成 0 也永远
        //   不进死亡态。现在改血成功/起钉成功就当场钉死亡态（dead=true/deathTime>=1 + 直调原版 die），
        //   并登记短时“续命闸”阻止同位置立刻 new 出新副本。
        if (struck || pinned) {
            try {
                deathState = enterDeathState(entity, player, source);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.change.deathState", t);
            }
        }
        // 【20261224】★命中当 tick 立即上剑读锁（不等 SwordEntry.watch 的下一 tick 待接）★
        //   必须放在 strikePin 之后：strikePin 要先用真实 getHealth 记下原血（cancelPin 还原用），
        //   若先上锁会把原血读成 0，取消钉血时就恢复不了。这里只加读锁/刷新 TTL，不写血。
        boolean lockedNow = false;
        try {
            Entity rootLock = rootOf(entity);
            if (rootLock instanceof LivingEntity lockTarget) {
                lockedNow = SwordHealthGate.lockNow(player, lockTarget,
                        "change:" + (source == null ? "?" : source));
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.change.lockNow", t);
        }
        try {
            Entity root = rootOf(entity);
            if (root instanceof LivingEntity living && (struck || pinned) && TrueHealth.hasLiveOverride(living)) {
                SyncHealthPin.requestStripDeathOverrides(living,
                        "改血命中(" + (source == null ? "?" : source) + ")");
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.change.strip", t);
        }
        try {
            if (struck || pinned) {
                Entity rootDiag = rootOf(entity);
                GuardEvents.reportThrottled("healthChangeHit:" + entity.getUUID(),
                        "[改血] 命中 " + entity.getName().getString()
                                + "｜全量写血=" + struck + "｜起钉/读锁=" + pinned
                                + "｜进入死亡态=" + deathState
                                + "｜即时剑锁=" + lockedNow
                                + "｜getHealth读回=" + (rootDiag instanceof LivingEntity dl
                                        ? trim(readbackOf(dl)) : "非生物")
                                + (rootDiag != null ? "｜" + SwordHealthGate.lockLine(rootDiag) : "")
                                + "｜来源=" + (source == null ? "?" : source));
            }
        } catch (Throwable ignored) {
            /* 允许：留痕失败不影响命中 */
        }
        // 【20261225】把服务端认定血量写进内存镜像，供血条覆盖显示（某实体模组 函数血/读锁时客户端可能仍是旧值）。
        try {
            Entity rootHint = rootOf(entity);
            if (rootHint instanceof LivingEntity hl) {
                float shown = deathState ? 0.0F : readbackOf(hl);
                float maxHp = hl.getMaxHealth();
                boolean lockedHint = deathState || pinned;
                HealthHints.put(hl, shown, maxHp, lockedHint);
                // 【20261225】死亡态：登记客户端死亡动画（内置服内存队列 + 联机包），
                //   让实体在服务端移除前播放 20 tick 的闪红/倒地，而不是原地瞬间消失。
                // 【20261225 纯渲染】另经反射桥立即登记到客户端 UUID 名单（内置服同 JVM；专用服桥 no-op）：
                //   不等客户端 tick/队列消费，渲染帧一到就按真实时间强制 hurtTime/deathTime。
                if (deathState) {
                    DeathFxQueue.enqueue(hl, "serverDeathState");
                    DeathFxClientBridge.begin(hl, "serverDeathState");
                }
                // 【20261225】独立服务器：用 terminalbane:hp 把同一份服务端认定血量发给出手者。
                if (player instanceof net.minecraft.server.level.ServerPlayer spHint) {
                    com.terminalbane.net.HealthHintNet.send(spHint, hl, shown, maxHp, lockedHint, deathState);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.change.hint", t);
        }
        return struck || pinned;
    }

    /**
     * 【20261225】改血模式·让目标进入死亡态。
     *
     * <p>改血以前只写血等原版 {@code deathTime} 走完；以下目标把死亡链覆写成空实现或直接复活：
     * <ul>
     *   <li>某实体模组：{@code setHealth}/{@code die}/{@code remove} 全是空实现，血量在 {@code SS_HEALTH} 函数血里；</li>
     *   <li>某内容模组：{@code tickDeath}/{@code 通用复活方法} 每 tick 把血回满并清 deathTime，{@code onRemovedFromWorld}
     *       被移除时直接 copy 出一个新实例 {@code addFreshEntity}。</li>
     * </ul>
     * 因此改血命中后不再只“等”：<b>立即</b>①登记短时续命闸，②把血写 0，③用
     * {@link SpecialDie} 直调原版 {@code LivingEntity.die}（绕过子类空 die），④显式写
     * {@code dead=true / deathTime>=1}。实际移除仍由钉血/兜底/原版收尾，避免在攻击入口里直接拆世界表。
     *
     * @return true = 至少一条死亡态路径生效
     */
    private static boolean enterDeathState(Entity entity, Player player, String source) {
        try {
            Entity root = rootOf(entity);
            if (!(root instanceof LivingEntity living)) {
                return false;
            }
            if (living.level() == null || living.level().isClientSide()) {
                return false;
            }
            if (BaneCore.isRealPlayer(living) || !ReadyGate.lethalOk()) {
                return false;
            }
            // ① 续命闸：必须赶在 die/remove/onRemovedFromWorld 之前登记（某内容模组 在移除当帧就会尝试 new 新实例）。
            try {
                KillQuarantine.add(living, "改血死亡态(" + (source == null ? "?" : source) + ")");
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.deathState.quarantine", t);
            }
            // ①b 目标自己若有“结束/自裁/禁止复活”标志（某内容模组 的 mIsJisatsu 等），在移除前先置真：
            //    某内容模组.onRemovedFromWorld 一旦看到 isEnding=true 就直接 return，不再 new 新 某内容模组。
            int endingFlags = markSelfEnding(living);
            // ② 再写一次 0（直调原版血量槽；子类把 setHealth 覆空也不影响）。
            boolean zero = false;
            try {
                if (SuperCalls.directSetHealth(living, 0.0F)) {
                    zero = true;
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.deathState.zero", t);
            }
            try {
                living.setHealth(0.0F);
            } catch (Throwable ignored) {
                /* 允许：子类空 setHealth 不影响后续原版 die */
            }
            // ③ 原版 die：findSpecial 直调 LivingEntity.die，绕过“die 为空实现”的对手；
            //    SpecialDie 不可用/被保护时才退回虚调 die。
            net.minecraft.world.damagesource.DamageSource src = DeathCard.source(living);
            if (src == null) {
                try {
                    src = living.damageSources().genericKill();
                } catch (Throwable ignored) {
                    /* 允许：无伤害源就只写字段 */
                }
            }
            boolean baseDie = false;
            boolean virtualDie = false;
            if (src != null) {
                try {
                    baseDie = SpecialDie.tryDie(living, src);
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.deathState.baseDie", t);
                }
                if (!baseDie) {
                    try {
                        living.die(src);
                        virtualDie = true;
                    } catch (Throwable t) {
                        SilentWatch.note("HealthOnlyAttack.deathState.virtualDie", t);
                    }
                }
            }
            // ④ 显式钉死亡态（放在 die 之后，避免被目标自己的 die 清掉）。
            boolean deadFlag = hsSetBool(living, new String[]{"dead", "f_20890_"}, true);
            int beforeDt = hsReadInt(living, new String[]{"deathTime", "f_20919_"}, -1);
            boolean dt = hsSetInt(living, new String[]{"deathTime", "f_20919_"}, Math.max(1, beforeDt));
            // 有些 die 实现会把 0 血回填；死亡态落定后再压一次。
            try {
                SuperCalls.directSetHealth(living, 0.0F);
            } catch (Throwable ignored) {
                /* 允许：字段写失败不影响死亡态 */
            }
            GuardEvents.reportThrottled("healthDeathState:" + living.getUUID(),
                    "[改血·死亡态] " + typeName(living) + " 已进入死亡态｜写零=" + zero
                            + "｜原版die=" + baseDie + "/虚die=" + virtualDie
                            + "｜dead=" + deadFlag + "｜deathTime=" + dt
                            + "｜自终止标志=" + endingFlags
                            + "｜" + KillQuarantine.line()
                            + "｜来源=" + (source == null ? "?" : source));
            return zero || baseDie || virtualDie || deadFlag || dt;
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.enterDeathState", t);
            return false;
        }
    }

    /**
     * 【20261225】把目标类里语义明确的“自我结束/禁止重生”boolean 字段置真（按字段名强语义，不点名 mod）：
     * 匹配 selfterminat、selfend、norespawn、respawnblock、preventrespawn。
     * 命中后该目标在被移除时就不会走自己的“结束即新生”分支；续命闸仍作为第二层。
     */
    private static int markSelfEnding(LivingEntity living) {
        int n = 0;
        try {
            for (Class<?> k = living.getClass(); k != null && k != Object.class && k != LivingEntity.class;
                 k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    try {
                        if (f.getType() != boolean.class || java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        String name = f.getName().toLowerCase(java.util.Locale.ROOT);
                        if (!(name.contains("selfterminat") || name.contains("selfend")
                                || name.contains("norespawn") || name.contains("respawnblock")
                                || name.contains("preventrespawn"))) {
                            continue;
                        }
                        f.setAccessible(true);
                        if (!f.getBoolean(living)) {
                            f.setBoolean(living, true);
                            n++;
                        }
                    } catch (Throwable ignored) {
                        /* 允许：单字段写失败继续其它字段 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.markSelfEnding", t);
        }
        return n;
    }

    /** 反射写 boolean 字段（沿父类链；同时试开发名与 SRG 名）。 */
    private static boolean hsSetBool(Object owner, String[] names, boolean value) {
        try {
            for (String name : names) {
                for (Class<?> k = owner.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                    try {
                        java.lang.reflect.Field f = k.getDeclaredField(name);
                        if (f.getType() == boolean.class) {
                            f.setAccessible(true);
                            f.setBoolean(owner, value);
                            return true;
                        }
                    } catch (NoSuchFieldException ignored) {
                        /* 继续父类/下一个名字 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.hsSetBool", t);
        }
        return false;
    }

    private static int hsReadInt(Object owner, String[] names, int def) {
        try {
            for (String name : names) {
                for (Class<?> k = owner.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                    try {
                        java.lang.reflect.Field f = k.getDeclaredField(name);
                        if (f.getType() == int.class) {
                            f.setAccessible(true);
                            return f.getInt(owner);
                        }
                    } catch (NoSuchFieldException ignored) {
                        /* 继续 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.hsReadInt", t);
        }
        return def;
    }

    private static boolean hsSetInt(Object owner, String[] names, int value) {
        try {
            for (String name : names) {
                for (Class<?> k = owner.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                    try {
                        java.lang.reflect.Field f = k.getDeclaredField(name);
                        if (f.getType() == int.class) {
                            f.setAccessible(true);
                            f.setInt(owner, value);
                            return true;
                        }
                    } catch (NoSuchFieldException ignored) {
                        /* 继续 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.hsSetInt", t);
        }
        return false;
    }

    // ────────────────────────────── 改血·起钉/读锁（原改血，已并入统一改血）──────────────────────────────
    /**
     * 钉血目标：每 tick 末把血写 0，连续 20 tick 让原版 deathTime 走到 20 ⇒ remove(KILLED)。
     *
     * <p>【20261225】改为**按对象身份**存储（Set&lt;Pin&gt; + WeakReference）。旧实现用
     * {@code Map<UUID, Pin>}：真终端这类 getId()/getUUID() 每次调用都随机的目标，起钉时记的 UUID
     * 与下一 tick 的 UUID 不同 ⇒ 查不到/删不掉/重复起钉，还会把 PINS 撑大。现在以对象引用为准，
     * 同一对象重复命中只保留一个 Pin。
     */
    private static final java.util.Set<Pin> PINS =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 按对象身份找该实体当前的 Pin（不看 UUID/id；扫描 PINS，钉数通常个位数）。 */
    private static Pin pinOf(Entity e) {
        if (e == null) {
            return null;
        }
        try {
            for (Pin p : PINS) {
                if (p != null && p.target() == e) {
                    return p;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：并发修改/异常按未命中处理 */
        }
        return null;
    }

    static {
        ModeSession.onDisabled(ModeSession.Scope.ATTACK, HealthOnlyAttack::cancelPins);
    }

    /** 【CR88m】热路径短路：没有任何钉血目标时，HealthPin 的两个 mixin 不必过 MixinGate。
     *  异常时返回 true（保守：宁可不跳过，也不能把保护跳过）。 */
    public static boolean armed() {
        try {
            return !PINS.isEmpty();
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 【20261225】目标是否真的还在世界里——只认**对象身份**的直接容器复核。
     * <p>{@link BaneCore#stillInLevel(Entity)} 的第一判据是 {@link EntityTablePurge#directPresent(ServerLevel, Entity)}
     * （byId/byUuid/section/tickList/players/ChunkMap 原始容器按引用比对），随后才是按 UUID 查表与
     * getAllEntities 身份遍历。真终端这类 getUUID()/getId() 每次随机的目标，UUID 查表必 miss，
     * 身份遍历才是真相；{@code isRemoved()} 可被覆写，不能单独作为“已结束”依据。
     * <p>异常按“还在世界”处理（fail-closed）：宁可多钉几拍，也不把没摘净的目标误判为已结束。
     */
    private static boolean worldPresent(Entity e) {
        if (e == null) {
            return false;
        }
        try {
            if (e.level() instanceof ServerLevel sl) {
                try {
                    if (EntityTablePurge.directPresent(sl, e)) {
                        return true;
                    }
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.worldPresent.direct", t);
                }
            }
            return BaneCore.stillInLevel(e);
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.worldPresent", t);
            return true;
        }
    }

    /** 【20261225】对象确实已从世界摘掉（不是仅 isRemoved() 为真）。 */
    private static boolean targetGone(Entity e) {
        return e == null || !worldPresent(e);
    }

    /**
     * 【20261225】结清一个 Pin 关联的读锁/接管状态。
     * <p>对象身份优先（HealthTakeover.end(Entity)、SwordHealthGate.release(Entity) 都是按对象解锁），
     * 再按 Pin 创建时的 UUID 兜底；真终端的 UUID 每次随机，只按 UUID 释放会漏掉对象锁。
     */
    private static void releasePinHooks(Pin p, Entity target) {
        try {
            if (target instanceof LivingEntity le) {
                HealthTakeover.end(le);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        if (p != null) {
            try {
                HealthTakeover.end(p.id);
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        try {
            if (target != null) {
                SwordHealthGate.release(target);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        // 【20261225 第二轮】同步血钉也按对象摘：UUID 随机的目标只进对象索引，按 UUID unpin 匹配不到。
        try {
            if (target != null) {
                SyncHealthPin.unpin(target);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        if (p != null) {
            try {
                SwordHealthGate.release(p.id);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            try {
                HEAVY_AT.remove(target);
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
    }

    /** 钉血成功移除计数。 */
    private static final AtomicLong PINNED_KILLED = new AtomicLong();
    /** 钉血失败（时间到仍在）计数。 */
    private static final AtomicLong PINNED_FAILED = new AtomicLong();
    /** 【CR87g】超时后强制死亡（deathTime/tickDeath/remove 兜底）成功计数。 */
    private static final AtomicLong PINNED_FORCED = new AtomicLong();
    /** 【20261224】读锁确认生效后提前兜底成功次数。 */
    private static final AtomicLong PINNED_EARLY = new AtomicLong();
    /** 【20261224】提前兜底一次未移除、保留钉/读锁等终局的次数。 */
    private static final AtomicLong PINNED_EARLY_MISSED = new AtomicLong();
    /** 【修850】纯改血模式下超时放弃的次数。 */
    private static final AtomicLong PINNED_GAVE_UP = new AtomicLong();
    // 【修859】被判为常量血（读取被劫持）的目标数
    private static final AtomicLong CONSTANT_HEALTH = new AtomicLong();
    /** 钉血兜底 tick 上限（原版 deathTime 阈值是 20）。 */
    private static final int PIN_TICKS = 30;
    /**
     * 【20261224】读锁生效后的提前兜底宽限（tick）。
     * <p>读锁确认生效（读锁在册且 getHealth 读回 ≤0）后，先让原版 deathTime/tickDeath 跑这么几拍；
     * 目标仍在世界就提前走既有通用 {@link #forceDeath}（deathTime=20 + tickDeath + remove/摘表），
     * 不再苦等满 {@link #PIN_TICKS} tick。取 20：给客户端/服务端播完“闪红 + 倒地”死亡动画
     * （LivingEntityRenderer 用 deathTime 0→20 作 90° 倒地与受伤 overlay），再走强制移除。
     */
    static final int LOCK_GRACE_TICKS = 20;
    // 【20261225】去掉函数血/SSH 目标的 2 tick 特殊宽限：所有目标统一走 LOCK_GRACE_TICKS（20），
    //   不再按“函数血对象”给任何目标更短/更长的兜底；剑的改血只保留通用写血/读锁/兜底链。
    /** HEAD 钉血的重入闸（writeZero 里的探测会再读 getHealth，绝不能递归）。 */
    private static final ThreadLocal<Boolean> IN_PIN = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * 【20261223-5】重活节流：钉血每 tick 会被 beforeBaseTick×2 + pinTick×rounds 调用 writeZero；
     * 旧实现每次都跑整套重反射/全 jar 静态表扫描/同步层重钉 ⇒ 实测 GuardTicker 单段 2977ms、
     * 整 tick 5.4s，并制造巨量临时对象（GC 抖动/崩溃放大）。轻量写每调用照跑，重活每 250ms 最多一次/目标。
     */
    private static final java.util.Map<LivingEntity, Long> HEAVY_AT =
            java.util.Collections.synchronizedMap(new IdentityHashMap<LivingEntity, Long>());
    private static final long HEAVY_MIN_MS = 250L;

    private static final class Pin {
        /** 【20261225】起钉时的目标对象引用（对象身份优先；UUID/id 只作诊断与兜底）。 */
        final WeakReference<LivingEntity> ref;
        final UUID id;
        /**
         * 【修1119】原版实体 id（{@code Entity.getId()}）。
         * <p>为什么加：旧 {@link #find} 用 {@code level.getAllEntities()} 线性扫 UUID 比对，
         * 而 {@code pinTick} 是**每 pin 每 tick** 调一次 ⇒ O(钉数 × 全维度实体数)。
         * 原版有 O(1) 的 {@code Level.getEntity(int)}，id 在起钉时就已知，没理由不用。
         * 同时保留 UUID 复核：id 会被回收复用，只认 id 会误伤新实体。
         */
        final int entityId;
        final ServerLevel level;
        final String type;
        final Player actor;
        final float originalHealth;
        final int originalDeathTime;
        /**
         * 【审查修复 P1-3】原始的 MAX_HEALTH 基值。
         * <p>钉死时会把 MAX_HEALTH 写 0（加深 4），旧实现不记录原值 ⇒ 取消钉血后上限永久为 0：
         * 治疗无效、setHealth 被 clamp 到 0、血条空白。这里记录，{@link #cancelPin} 还原。
         */
        final double originalMaxHealth;
        int ticks = PIN_TICKS;
        // 【修859】常量血检测：连续多少 tick 读到的血量一模一样且 > 0。
        //   >= 8 表示目标的 getHealth 被劫持（覆写返回常量），写字段/同步层都读不回来。
        int constantTicks;
        float lastSeen = -1.0F;
        /** 【20261224】连续多少 tick 读锁确认生效（读锁在册 + getHealth 读回 ≤0）。 */
        int lockConfirmedTicks;
        /** 【20261224-2】读锁在册但 getHealth 读回仍 >0 的连续 tick 数（入口闸没落到目标类/被还原）。 */
        int unconfirmedLockTicks;
        /** 【20261224】提前兜底已尝试过一次（未移除则保留钉/读锁，等 30 tick 终局再兜底）。 */
        boolean earlyTried;
        /** 【20261224】最近一次 getHealth 读回与读锁状态（收尾诊断）。 */
        float lastReadback = Float.NaN;
        String lastLock = "";

        /** 【20261225】当前存活的目标对象（WeakReference，已 GC 返回 null）。 */
        LivingEntity target() {
            try {
                return ref == null ? null : ref.get();
            } catch (Throwable ignored) {
                return null;
            }
        }

        Pin(LivingEntity target, UUID id, int entityId, ServerLevel level, String type, Player actor,
                float originalHealth, int originalDeathTime, double originalMaxHealth) {
            this.ref = target == null ? null : new WeakReference<LivingEntity>(target);
            this.id = id;
            this.entityId = entityId;
            this.level = level;
            this.type = type;
            this.actor = actor;
            this.originalHealth = originalHealth;
            this.originalDeathTime = originalDeathTime;
            this.originalMaxHealth = originalMaxHealth;
        }
    }

    private static final class Pending {
        /** 【20261225】命中时的目标对象引用：复核优先用它（真终端的 UUID/id 每次随机，旧查表必失败）。 */
        final WeakReference<LivingEntity> ref;
        final UUID id;
        /** 【修1119】同 {@link Pin#entityId}：复核时走 O(1) 查找，不再全维度扫。 */
        final int entityId;
        final ServerLevel level;
        final String type;
        final float before;
        final float immediate;
        int ticks = 2;

        Pending(LivingEntity target, UUID id, int entityId, ServerLevel level, String type,
                float before, float immediate) {
            this.ref = target == null ? null : new WeakReference<LivingEntity>(target);
            this.id = id;
            this.entityId = entityId;
            this.level = level;
            this.type = type;
            this.before = before;
            this.immediate = immediate;
        }
    }

    private HealthOnlyAttack() {
    }

    /** 由 {@link GuardTicker#tick(MinecraftServer)} 每 tick 调用（2 tick 后复核）。 */
    static void afterTick(MinecraftServer server) {
        if (PENDING.isEmpty()) {
            return;
        }
        try {
            for (Pending p = PENDING.peek(); p != null; p = PENDING.peek()) {
                if (p.ticks-- > 0) {
                    break; // 队列按提交顺序，队头没到点 => 后面也没到
                }
                PENDING.poll();
                float after = Float.NaN;
                boolean removed = true;
                LivingEntity le = null;
                try {
                    // 【20261225】引用优先：同一对象即使 getUUID()/getId() 每次随机也找得到；
                    //   WeakReference 已 GC/为 null 时才退回旧 find。
                    LivingEntity byRef = p.ref == null ? null : p.ref.get();
                    if (byRef != null) {
                        le = byRef;
                    } else {
                        Entity e = find(p.level, p.entityId, p.id);
                        if (e instanceof LivingEntity l) {
                            le = l;
                        }
                    }
                    if (le != null) {
                        // 只有“对象真的已从世界摘掉”才算不在世界；removed=true 但仍在表里继续显示数值/接管态。
                        removed = targetGone(le);
                        after = le.getHealth();
                    }
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.verify", t);
                }
                // 【20261224】回夹误报修复：目标已被起钉/读锁接管时，getHealth 可能被闸成 0，
                //   也可能在 pinTick 重写前这一刻暂时读到目标自己回填的血；这两种都**不是**“血写不进去/回夹”。
                //   只有未接管、未移除、且 2 tick 后仍 >0 才记回夹。
                boolean held = false;
                try {
                    if (le != null) {
                        held = pinnedFor(le) || HealthLockTable.isZeroLocked(le) || HealthTakeover.zeroPinned(le);
                    }
                } catch (Throwable ignored) {
                    /* 允许：状态读不到按未接管处理 */
                }
                // 【20261224】只有“即时确实被压到 0/负值后又被写回”或“复核比即时更高”才算回夹；
                //   即时本来就 >0 且复核≈即时（如 200→190→190）是改血没压到 0，不能再误标回夹。
                boolean bounced = !removed && !held && !(after <= 0.0F)
                        && (p.immediate <= 0.0F || after > p.immediate + 0.01F);
                if (bounced) {
                    BOUNCED.incrementAndGet();
                }
                boolean stillHigh = !removed && !held && !bounced && after > 0.0F;
                String lockDiag = "";
                try {
                    if (le != null) {
                        lockDiag = "｜" + SwordHealthGate.lockLine(le);
                    }
                } catch (Throwable ignored) {
                    /* 允许：读锁诊断失败不影响复核日志 */
                }
                GuardEvents.reportThrottled("healthOnlyAfter",
                        "[改血·2 tick 后] " + p.type + " 血 " + trim(p.before) + " → 即时 " + trim(p.immediate)
                                + " → 复核 " + (removed ? "已不在世界" : trim(after))
                                + (held ? "｜持续钉血/读锁接管中（非回夹）"
                                        : bounced ? "｜★回夹（目标自己把血写回去了）"
                                        : stillHigh ? "｜仍活（改血未压到 0）" : "")
                                + lockDiag);
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.afterTick", t);
        }
    }

    /**
     * 【修1119】按原版实体 id 做 O(1) 查找，并用 UUID 复核（id 会回收复用，只认 id 会误伤新实体）。
     *
     * <p>旧实现无条件 {@code level.getAllEntities()} 线性扫；{@code pinTick} 每 pin 每 tick 调一次，
     * 钉 3 只、维度里 600 个实体 ⇒ 每 tick 1800 次 UUID 比较。现在正常路径是一次哈希查表。
     *
     * @param entityId 起钉/入队时记下的 {@code Entity.getId()}；&lt;0 表示没有（直接走兜底扫描）
     */
    private static Entity find(ServerLevel level, int entityId, UUID id) {
        if (entityId >= 0) {
            try {
                Entity e = level.getEntity(entityId);
                if (e != null && id.equals(e.getUUID())) {
                    return e;
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.findById", t);
            }
        }
        // 兜底：id 对不上（实体被重挂/换 id）时仍能按 UUID 找到，只是慢
        try {
            for (Entity e : level.getAllEntities()) {
                if (e != null && id.equals(e.getUUID())) {
                    return e;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.find", t);
        }
        return null;
    }

    /**
     * 对目标执行一次「改血」。
     *
     * @return true = 写完血后读回 ≤ 0 或已进入死亡态（血生效）；false = 血没落下去/不适用
     */
    public static boolean strike(Entity entity, Player player) {
        entity = rootOf(entity);
        if (!CombatPolicy.mayAttack(player, entity)) {
            GuardEvents.reportThrottled("healthOnlyAttackDenied", "改血：统一攻击裁决拒绝目标｜" + CombatPolicy.explainAttackDeny(player, entity));
            return false;
        }
        // 【P0-2026-10-30 实机】零件实体先映射到本体（外部大型实体是多部件实体）。
        if (!(entity instanceof LivingEntity living)) {
            return false;
        }
        float before = 0.0F;
        float after = 0.0F;
        int fields = 0;
        // 【CR85x · 2026-10-23】★绝不在客户端写血★
        //   实机证据（19:54 局）：客户端实体也被钉名单命中 ⇒ 客户端每 tick 做反射/换表，
        //   getHealth 被写成 0 ⇒ 客户端把实体当“已死”（不再正常渲染/追踪），
        //   玩家看到的是旧位置的模型，而真正判定箱在服务端位置 ⇒ “只能打旁边的空气”。
        //   客户端还会因此长时间不 tick（K 键界面打不开）。所有写血只在服务端做。
        if (living.level() == null || living.level().isClientSide()) {
            return false;
        }
        boolean prev = Suppressor.enterBypassFast();
        try {
            if (!ReadyGate.lethalOk()) {
                GuardEvents.reportThrottled("healthOnlyNotReady",
                        "[改血] 游戏尚未就绪 ⇒ 本次不写血（与全链处决同口径）");
                return false;
            }
            before = living.getHealth();
            try {
                living.setHealth(0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.setHealth", t);
            }
            // 【20261225】不再调用函数血/SSH 专用写血口：所有目标统一走通用字段/同步/自定义生命/静态表探测，
            //   读不穿时由通用死亡覆写剥离 + 读锁 + 兜底链处理（不按任何目标类型给特殊待遇）。
            // 行为指纹：不点名任何对手，试探哪个字段/同步项真的驱动 getHealth，然后把它写成 0
            try {
                fields += HealthFieldProbe.writeHealth(living, 0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.probe", t);
            }
            // 【CR87h】自定义生命（如 外部生命实现实体 的 have外部生命实现/give外部生命实现）：
            //   它的死亡判定不看 getHealth，必须把自定义生命也清零。
            try {
                if (CustomLifeProbe.zero(living)) {
                    fields++;
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.customLife", t);
            }
            // 【CR85v】“面板外血量”（外部生物模组 BossEntity 被自家 coremod 改成读 HealthManager 静态表）：
            //   原版血量写完也读不回来 ⇒ 必须把它的表也清零（改血、不触发自毁/删除）
            try {
                if (PanelHealthBreaker.zeroHealthOnly(living)) {
                    fields++;
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.panel", t);
            }
            // 【修1249】深层改血覆盖接入"改血"模式（Var/Cap/持久三路，只打本次目标）
            try { if (DeepHealthCoverage.apply(living)) fields++; }
            catch (Throwable t) { SilentWatch.note("HealthOnlyAttack.deepCoverage", t); }
            // 【2026-12-14 · 补齐三缺口】改血模式此前缺函数血/同步层/加密槽/getter 代理/斜率反解五路。
            //   外部实现的 VarHandle/Capability/Getter/Reflective/WorldSync 手段正打在这几路上。
            //   strike 是一次性调用（非每 tick）⇒ 全套无节流跑。
            // 同步层钉 0（治 getHealth 读同步数据项；钉血模式早已有，改血此前缺）
            try {
                com.terminalbane.core.SyncHealthPin.pinDead(living, 0.0F);
                // 【20261223-4】pinDead 是 void：旧实现无条件 fields++ ⇒ wrote 恒真、HEALTH_ONLY 模式下
                //   BaneSwordItem/SwordSweep 的"没写穿就回落处决链"永不触发（假成功）。改为读回证据：原始血槽 ≤0 才算写穿。
                float rawSlot = com.terminalbane.core.HealthFieldProbe.healthSlotRawValue(living);
                if ((Float.isFinite(rawSlot) && rawSlot <= 0.0F) || living.getHealth() <= 0.0F) {
                    fields++;
                }
            } catch (Throwable t) { SilentWatch.note("HealthOnlyAttack.strike.sync", t); }
            try {
                if (applyMissingBreakers(living, false) > 0) fields++;
            } catch (Throwable t) { SilentWatch.note("HealthOnlyAttack.strike.extraBreakers", t); }
            after = living.getHealth();
            // 【修785】口径统一：**"被移除且真的不在世界里"才算死**。
            //   原来单用 isRemoved()，而 removalReason 字段本工程自己会反射写、对手也会写
            //   ⇒ 字段为真但实体还在 entityManager 里跑（levelCallback 被换空的场景），
            //   会误报"处决成功"。KillService / BaneCore 早已用组合条件，这里补齐。
            boolean removedOut = living.isRemoved() && !BaneCore.stillInLevel(living);
            boolean dead = after <= 0.0F || living.isDeadOrDying() || removedOut;
            // 【P0-2026-10-30】"写血有没有穿"不等于"有没有立刻死"：目标是每 tick 回夹型时
            //   即时读回也可能成立。这里以"字段/同步层真的被改写"作为成功判据，
            //   只有一处都没写进去才交给调用方回落处决链。
            boolean wrote = dead || fields > 0;
            HITS.incrementAndGet();
            if (dead) {
                DEAD.incrementAndGet();
            }
            last = typeName(living) + " 血 " + trim(before) + "→即时" + trim(after)
                    + "（字段写 " + fields + "）" + (dead ? "｜即时已死" : "｜仍活");
            GuardEvents.reportThrottled("healthOnlyHit", "[改血] " + last
                    + "（2 tick 后自动复核；对“每 tick 回夹”的靶子即时值不算数）");
            // 2 tick 后复核（由 GuardTicker 驱动）：把「当场写下去」与「下一 tick 被目标写回」分开
            try {
                if (living.level() instanceof ServerLevel sl) {
                    // 【20261225】同一对象只留最新一条复核（按引用身份去重），避免一次连击刷多条“已不在世界”。
                    try {
                        PENDING.removeIf(q -> q != null && q.ref != null && q.ref.get() == living);
                    } catch (Throwable ignored) {
                        /* 允许：去重失败不影响入队 */
                    }
                    PENDING.offer(new Pending(living, living.getUUID(), living.getId(), sl,
                            typeName(living), before, after));
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.enqueue", t);
            }
            return wrote;
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.strike", t);
            return false;
        } finally {
            Suppressor.exitBypass(prev);
        }
    }

    // ────────────────────────────── 改血 ──────────────────────────────

    /**
     * 【CR85s2】**改血**：把目标的血每 tick 钉回 0，靠原版 `tickDeath` 的 deathTime 机制移除它。
     *
     * <p><b>为什么这样能杀</b>（原版事实，javap 核过 LivingEntity）：
     * <ul>
     *   <li>`baseTick()` 每 tick 检查 `isDeadOrDying()`，为真且实体在 ticking 区块 ⇒ `tickDeath()`；</li>
     *   <li>`tickDeath()` 把 `deathTime` 加 1；到 20 ⇒ `broadcastEntityEvent(60)` + `remove(KILLED)`。</li>
     * </ul>
     * 目标自己的 tick 每 tick 把血“回夹”到 ≥1，但它是在 `super.tick()` **之后**才写回；
     * 我们在**服务端 tick 末**再写 0 ⇒ 下一 tick 的 `baseTick` 每次都看到 0 ⇒ deathTime 连续 +1 ⇒ 20 tick 被移除。
     *
     * <p><b>怎么对“血藏在别处”的目标也生效</b>：反射调用它自己的 `writeProtectedHealth(float)`
     * （这个靶模组 Tier1~4 都实现了它，内部会把**全部存储层**一起写：字段/Map/AES/原生桥/堆外缓冲/同步项），
     * 再叠加 `setHealth(0)` + `HealthFieldProbe`（防其它实现没这个方法）。
     *
     * <p>纪律：仍然**不调用 die()/discard()/remove()** —— 移除是原版 deathTime 自己做的；
     * 我们只做“写血”这一件事。
     */
    public static boolean strikePin(Entity entity, Player player) {
        return strikePin(entity, player, Float.NaN);
    }

    /**
     * 【20261224】起钉内部重载：{@code knownOriginalHealth} 为写血前抓到的原血（NaN=按当前 getHealth 读），
     * 仅 {@link #changeHealth} 传入，保证取消钉血时能还原到命中前血量（见 {@link #cancelPin}）。
     */
    private static boolean strikePin(Entity entity, Player player, float knownOriginalHealth) {
        if (!CallerGuard.isInternalCaller("com.terminalbane.core.HealthOnlyAttack")) {
            GuardEvents.reportThrottled("healthPinExternalCaller", "改血钉死拒绝非本模组来源");
            return false;
        }
        entity = rootOf(entity);
        if (!ModeSession.allowed(ModeSession.Scope.ATTACK) || !CombatPolicy.mayAttack(player, entity)) {
            GuardEvents.reportThrottled("healthPinAttackDenied", "改血：统一攻击裁决拒绝目标｜" + CombatPolicy.explainAttackDeny(player, entity));
            return false;
        }
        if (!(entity instanceof LivingEntity living)) {
            return false;
        }
        Pin pin = null;
        try {
            if (!ReadyGate.lethalOk()) {
                GuardEvents.reportThrottled("healthPinNotReady",
                        "[改血] 游戏尚未就绪 ⇒ 不起钉（与全链处决同口径）");
                return false;
            }
            if (living.level() == null || living.level().isClientSide()) {
                return false; // 【CR85x】客户端不写血（见 strike 顶部注释）
            }
            if (!(living.level() instanceof ServerLevel sl)) {
                return false;
            }
            // 【CR87g】pin-only 接管：无条件登记（不再看全局 healthTakeover）。
            //   表值 0 + PINNED 写拒绝 ⇒ 目标 m_8119_ 的 setHealth(1) 回填不再生效。
            float originalHealth = living.getHealth();
            if (Float.isFinite(knownOriginalHealth) && knownOriginalHealth > 0.0F) {
                originalHealth = knownOriginalHealth;
            }
            int originalDeathTime = deathTimeOf(living);
            // 【审查修复 P1-3】记下 MAX_HEALTH 基值，供 cancelPin 还原（否则上限永久 0）。
            double originalMaxHealth = -1.0D;
            try {
                net.minecraft.world.entity.ai.attributes.AttributeInstance maxAttr =
                        living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
                if (maxAttr != null) {
                    originalMaxHealth = maxAttr.getBaseValue();
                }
            } catch (Throwable ignored) {
                /* 拿不到就不记；cancelPin 会跳过还原 */
            }
            if (!CombatPolicy.mayAttack(player, living)) return false;
            pin = new Pin(living, living.getUUID(), living.getId(), sl, typeName(living), player, originalHealth,
                    originalDeathTime,
                    originalMaxHealth);
            // 【20261225】对象身份去重：同一目标重复命中只保留一个 Pin（旧 Map<UUID> 在随机 UUID 下会每次新建）。
            synchronized (PINS) {
                Pin existing = pinOf(living);
                if (existing != null) {
                    return pinAllowed(existing, living);
                }
                PINS.add(pin);
            }
            try {
                HealthTakeover.beginPin(living);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.takeoverBegin", t);
            }
            if (!ModeSession.allowed(ModeSession.Scope.ATTACK) || !CombatPolicy.mayAttack(player, living)) {
                cancelPin(pin);
                return false;
            }
            writeZero(living, player);
            if (!ModeSession.allowed(ModeSession.Scope.ATTACK) || !CombatPolicy.mayAttack(player, living)
                    || !PINS.contains(pin)) {
                cancelPin(pin);
                return false;
            }
            HITS.incrementAndGet();
            GuardEvents.reportThrottled("healthPinStart",
                    "[改血] 已起钉：" + typeName(living) + "｜每 tick 末写血 0，"
                            + "等原版 deathTime 走满 20 tick（最多 " + PIN_TICKS + " tick）"
                            + "｜getHealth读回=" + trim(readbackOf(living)) + "｜" + SwordHealthGate.lockLine(living));
            return true;
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.strikePin", t);
            if (pin != null) cancelPin(pin);
            return false;
        }
    }

    /**
     * 【CR85u】由 {@code LivingEntityHealthPinMixin} 在 `baseTick()` 的 HEAD 调用（死亡检查之前）。
     * 不在钉名单 ⇒ 立即返回（每个实体每 tick 一次 Map 查询；钉名单为空时连查询都不做）。
     */
    public static void beforeBaseTick(Object self) {
        if (PINS.isEmpty()) {
            return;
        }
        if (!(self instanceof LivingEntity living)) {
            return;
        }
        // 【CR85x】客户端实体也可能命中同一 UUID —— 这里直接跳过，绝不写客户端血量
        if (living.level() == null || living.level().isClientSide()) {
            return;
        }
        try {
            // 【20261225】按对象身份找 Pin（不看随机 UUID）。
            Pin pin = pinOf(living);
            if (pin == null) {
                return;
            }
            if (!pinAllowed(pin, living)) {
                cancelPin(pin);
                return;
            }
            if (Boolean.TRUE.equals(IN_PIN.get())) {
                return;
            }
            IN_PIN.set(Boolean.TRUE);
            try {
                writeZero(living, pin.actor);
            } finally {
                IN_PIN.set(Boolean.FALSE);
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.beforeBaseTick", t);
        }
    }

    /** 服务端 tick 末（GuardTicker）调用：把钉住的每个目标血写 0，并检查是否已被原版移除。 */
    static void pinTick(MinecraftServer server) {
        if (PINS.isEmpty()) {
            return;
        }
        ModeSession.reconcile();
        if (!ModeSession.allowed(ModeSession.Scope.ATTACK)) {
            cancelPins();
            return;
        }
        try {
            for (Pin p : new ArrayList<Pin>(PINS)) {
                // 【20261225】对象引用优先：引用还在就用它（真终端 getUUID()/getId() 每次随机，
                //   旧 find(level, id, uuid) 必然找不到 ⇒ 误删钉/误判“已被移除”）。
                LivingEntity byRef = p.target();
                Entity e = byRef;
                if (e == null) {
                    e = find(p.level, p.entityId, p.id); // WeakReference 已 GC 时退回旧查表
                }
                // 【20261225】只有对象确实已从世界摘掉（对象身份直接容器复核）才判结束；
                //   不再用“isRemoved() 为真”单独结账（removed=true 在表=true 是假死，要继续钉/兜底）。
                if (e == null || targetGone(e)) {
                    PINS.remove(p);
                    PINNED_KILLED.incrementAndGet();
                    GuardEvents.reportThrottled("healthPinKilled",
                            "[改血] " + p.type + " 已被移除（原版 deathTime 机制，剩余 "
                                    + p.ticks + " tick）｜累计 " + PINNED_KILLED.get());
                    // 【2026-10-25 修 外部生命实现 残影】原版 deathTime 移除通常会发移除包；但 外部生命实现 的
                    //   EntityMixin 会 cancel setRemoved（have外部生命实现>0），客户端模型留下。
                    //   记进 GHOSTS，让客户端 EntityPurgeClient 按 UUID 强制摘掉；DeepCleanup 补移除包/清容器。
                    try {
                        if (e != null) {
                            GhostRegistry.rememberGhost(e);
                            DeepCleanup.onRemoved(e);
                        } else {
                            GhostRegistry.rememberGhost(p.id, p.type);
                        }
                    } catch (Throwable ignored) {
                        /* 允许：清理失败不影响击杀结果 */
                    }
                    // 【20261225】对象身份优先释放接管/剑读锁（UUID 随机的目标只按 id 释放会漏对象锁）。
                    releasePinHooks(p, e);
                    continue;
                }
                if (!(e instanceof LivingEntity le) || !pinAllowed(p, le)) {
                    cancelPin(p);
                    continue;
                }
                // 【20261224】先刷新剑读锁（目标在册或玩家仍持剑；只续期/重锁，不扩大范围）。
                //   锁表有界 + TTL 8s；每 tick 刷新保证钉血期间读层始终闸成 0。
                try {
                    SwordHealthGate.refresh(p.actor, le);
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.pin.lockRefresh", t);
                }
                // 【修850】多轮写：同一 tick 连写 N 轮，对抗目标的写回钩子（healthOnlyRounds，默认 2）
                int rounds = Math.max(1, BaneConfig.healthOnlyRounds);
                for (int r850 = 0; r850 < rounds; r850++) {
                    writeZero(le, p.actor);
                }
                // 【20261225】每 tick 重钉死亡态：某内容模组 的 通用复活方法 每 tick 把 deathTime 清 0、
                //   有些目标会把 dead 清回 false；这里在 tick 末再按死一次，配合 6 tick 后的兜底。
                try {
                    hsSetBool(le, WriteSurface.DEAD, true);
                    if (deathTimeOf(le) < 1) {
                        setDeathTimeOf(le, 1);
                    }
                } catch (Throwable ignored) {
                    /* 允许：字段写不进则等兜底 */
                }
                // 【20261225】每 tick 刷新服务端血量镜像（血条显示 0/PIN）；联机包每 5 tick 发一次。
                try {
                    float maxHpPin = le.getMaxHealth();
                    HealthHints.put(le, 0.0F, maxHpPin, true);
                    if (p.actor instanceof net.minecraft.server.level.ServerPlayer spPin && (p.ticks % 5 == 0)) {
                        com.terminalbane.net.HealthHintNet.send(spPin, le, 0.0F, maxHpPin, true);
                    }
                } catch (Throwable ignored) {
                    /* 允许：镜像失败不影响钉血 */
                }
                boolean lockHeld = readLockHeld(le);
                // 【20261224-2】getHealth 可能被对手覆写成“每读一次就自愈/重建实体表”（实机混沌凋零
                //   cwDefence 会卡 6 秒并复活）。读锁在册但连续读回 >0 时，不再每 tick 触发其 getter：
                //   前 3 tick 取真实 API 读回做证据，之后每 8 tick 才复读一次，其余用缓存值；
                //   到宽限后直接走父类直调兜底。
                boolean probeApi = !lockHeld || p.lockConfirmedTicks > 0
                        || p.unconfirmedLockTicks < 3 || (p.unconfirmedLockTicks % 8 == 0);
                float seen = Float.NaN;
                if (probeApi) {
                    try {
                        seen = le.getHealth();
                        if (seen > 0.0F && Math.abs(seen - p.lastSeen) < 0.0001F) {
                            p.constantTicks++;
                        } else {
                            p.constantTicks = 0;
                        }
                        p.lastSeen = seen;
                        if (p.constantTicks == 8) {
                            CONSTANT_HEALTH.incrementAndGet();
                            GuardEvents.reportThrottled("constantHealth:" + p.type,
                                    "[修859 常量血] " + p.type + " 连 8 tick 读回 " + seen
                                            + "（写完仍不变）⇒ getHealth 很可能被覆写成常量；"
                                            + "写字段/同步层对它无效，走兜底才可能致死");
                            ActionLedger.record("修859 常量血",
                                    p.type + " 读血被劫持（恒定 " + seen + "），建议 healthOnlyForce=true 走兜底");
                        }
                    } catch (Throwable ignored859) {
                        // 允许：读不到血不影响钉血本身
                        SilentWatch.note("HealthOnlyAttack.pin.readback", ignored859);
                    }
                } else {
                    seen = p.lastReadback;
                }
                // 【20261224】读层确认：读锁在册（HealthLockTable/HealthTakeover，getHealth 入口闸的判据）
                //   且真实 getHealth 读回 ≤0 ⇒ 闸已生效。若读回仍 >0（锁表在但闸没落到目标类字节/被还原），
                //   不算确认；连续 6 tick 后仍可走父类直调兜底。
                boolean lockConfirmed = readLockConfirmed(lockHeld, seen);
                if (lockConfirmed) {
                    p.unconfirmedLockTicks = 0;
                    p.lockConfirmedTicks++;
                    if (p.lockConfirmedTicks == 1) {
                        GuardEvents.reportThrottled("healthPinLockOk:" + p.id,
                                "[改血·读锁生效] " + p.type + " getHealth读回=" + trim(seen)
                                        + "｜" + lockStateOf(le) + "｜" + SwordHealthGate.lockLine(le)
                                        + " ⇒ 交给原版 deathTime/tickDeath 收尾（" + LOCK_GRACE_TICKS
                                        + " tick 后目标仍在即提前兜底）");
                    }
                } else {
                    p.lockConfirmedTicks = 0;
                    if (lockHeld && seen > 0.0F) {
                        p.unconfirmedLockTicks++;
                    } else {
                        p.unconfirmedLockTicks = 0;
                    }
                }
                p.lastReadback = seen;
                p.lastLock = lockStateOf(le);
                // 【20261224】提前兜底：读锁确认生效满宽限 ⇒ 常规提前；
                // 【20261224-2】读锁在册但 getter 闸被还原/读不穿，连续 6 tick 仍 >0 ⇒ 也提前走父类直调兜底
                //   （只在 healthOnlyForce 开时；不再每 tick 触发目标自愈 getter）。
                boolean remains = targetRemains(e);
                boolean unconfirmedEarly = !p.earlyTried && BaneConfig.healthOnlyForce
                        && lockHeld && !lockConfirmed && remains && p.unconfirmedLockTicks >= 6;
                boolean early = !p.earlyTried
                        && (shouldEarlyFinalize(BaneConfig.healthOnlyForce, lockConfirmed,
                                p.lockConfirmedTicks, remains,
                                LOCK_GRACE_TICKS)
                                || unconfirmedEarly);
                boolean timedOut = --p.ticks <= 0;
                if ((early || timedOut) && pinAllowed(p, le)) {
                    // 【修850】纯改血模式：不碰 deathTime/tickDeath/remove，只记账后放弃（只由超时触发）。
                    if (!BaneConfig.healthOnlyForce) {
                        PINS.remove(p);
                        releasePinHooks(p, e);
                        PINNED_GAVE_UP.incrementAndGet();
                        GuardEvents.reportThrottled("healthPinNoForce",
                                "[改血] " + p.type + " " + PIN_TICKS + " tick 未被原版移除 ⇒ 按模式约定不强杀");
                        continue;
                    }
                    // 【CR87g 第三层 + 20261224 提前兜底】强死亡兜底：设 deathTime=20 + 调 tickDeath；
                    //   仍不 removed 就 remove(KILLED) + StoragePurger/DeepRemovalCoverage/RemovedStateSeal
                    //   + ImmortalCustody（既有通用链，不点名任何类/模组）。原版 deathTime/tickDeath
                    //   仍先跑；提前兜底只是不等满 30 tick。
                    boolean forced = false;
                    if (e instanceof LivingEntity leForce) {
                        forced = forceDeath(leForce);
                    }
                    if (forced) {
                        PINS.remove(p);
                        releasePinHooks(p, e);
                        PINNED_FORCED.incrementAndGet();
                        if (early) {
                            PINNED_EARLY.incrementAndGet();
                        }
                        // 强制移除同样可能被 外部生命实现 的 setRemoved mixin 挡住 ⇒ 走客户端幽灵清理。
                        try {
                            GhostRegistry.rememberGhost(e);
                            DeepCleanup.onRemoved(e);
                        } catch (Throwable ignored) {
                            /* 允许：清理失败不影响击杀结果 */
                        }
                        GuardEvents.reportThrottled("healthPinForced",
                                "[改血·兜底] " + p.type + (early ? (lockConfirmed ? " 读锁生效后提前" : " 读锁未读穿/父类直调提前") : " 超时后") + "强制移除"
                                        + "（deathTime/tickDeath/remove）｜提前=" + early
                                        + "｜确认tick=" + p.lockConfirmedTicks
                                        + "｜getHealth读回=" + trim(seen) + "｜" + p.lastLock
                                        + "｜累计兜底 " + PINNED_FORCED.get());
                        continue;
                    }
                    if (early && !timedOut) {
                        // 提前兜底一次没移除：**目标还在** ⇒ 保留钉/读锁继续每 tick 写 0 + 刷新读锁，
                        //   等 30 tick 终局时再用同一条链兜底；不在这里摘钉/放锁（否则读层立刻回旧血）。
                        p.earlyTried = true;
                        PINNED_EARLY_MISSED.incrementAndGet();
                        GuardEvents.reportThrottled("healthPinEarlyMiss:" + p.id,
                                "[改血·兜底] " + p.type + (lockConfirmed ? " 读锁生效后提前兜底一次未移除" : " 父类直调提前兜底一次未移除") + "（getHealth读回="
                                        + trim(seen) + "｜" + p.lastLock + "）⇒ 保留钉/读锁，继续等到 "
                                        + PIN_TICKS + " tick 终局再兜底");
                        continue;
                    }
                    PINS.remove(p);
                    releasePinHooks(p, e);
                    PINNED_FAILED.incrementAndGet();
                    float after = readbackOf(le);
                    String diag = "";
                    try {
                        boolean dod = le.isDeadOrDying();
                        boolean alive = le.isAlive();
                        int dt = deathTimeOf(e);
                        diag = "｜deathTime=" + dt + "｜isDeadOrDying=" + dod + "｜isAlive=" + alive
                                + "｜写入器=" + healthWritersOf(e.getClass()).length
                                + "｜pos=" + e.blockPosition().toShortString();
                    } catch (Throwable ignored) {
                        /* 允许：诊断字段取不到就不显示 */
                    }
                    GuardEvents.reportThrottled("healthPinFailed",
                            "[改血] " + p.type + (early ? " 提前兜底后仍在" : " 超时仍在")
                                    + "（血=" + trim(after) + "｜getHealth读回=" + trim(seen)
                                    + "｜确认tick=" + p.lockConfirmedTicks + "｜" + p.lastLock + "）" + diag
                                    + " ⇒ 血的读取层没被写穿，或原版 deathTime 没推进"
                                    + "｜累计失败 " + PINNED_FAILED.get());
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.pinTick", t);
        }
    }

    private static boolean pinAllowed(Pin pin, LivingEntity target) {
        try {
            // 【20261225】不再用 !target.isRemoved() 一票否决：removed=true 但仍在世界（假死/回调被取消）
            //   的目标反而最需要继续钉血与 forceDeath；真正离场由 pinTick 的对象身份复核结账。
            return pin != null && target != null && ModeSession.allowed(ModeSession.Scope.ATTACK)
                    && !target.level().isClientSide()
                    && CombatPolicy.mayAttack(pin.actor, target);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【20261224】读锁判据：getHealth 入口闸（HookBridge.tbHealthLocked / agent 入口闸）认的两路来源
     * 任一在册即可（{@link HealthLockTable#isZeroLocked} / {@link HealthTakeover#zeroPinned}）。
     */
    private static boolean readLockHeld(LivingEntity le) {
        try {
            return HealthLockTable.isZeroLocked(le) || HealthTakeover.zeroPinned(le);
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.pin.lockHeld", t);
            return false;
        }
    }

    /**
     * 【20261224】读锁生效确认（纯判据，包内可单测）：读锁在册且真实 getHealth 读回 ≤0。
     * <p>读回 >0 说明“锁表在册但目标类 getHealth 没被闸住（或血被回夹）”，不能据此提前收尾。
     */
    static boolean readLockConfirmed(boolean lockHeld, float readback) {
        return lockHeld && Float.isFinite(readback) && readback <= 0.0F;
    }

    /**
     * 【20261224】提前兜底判据（纯判据，包内可单测）：强死兜底开 + 读锁确认 + 连续确认满宽限 + 目标仍在。
     */
    static boolean shouldEarlyFinalize(boolean force, boolean lockConfirmed, int confirmedTicks,
                                       boolean remains) {
        return shouldEarlyFinalize(force, lockConfirmed, confirmedTicks, remains, LOCK_GRACE_TICKS);
    }

    /** 带宽限参数的重载（保留旧 4 参签名兼容单测；所有目标共用 LOCK_GRACE_TICKS）。 */
    static boolean shouldEarlyFinalize(boolean force, boolean lockConfirmed, int confirmedTicks,
                                       boolean remains, int graceTicks) {
        return force && lockConfirmed && remains && confirmedTicks >= graceTicks;
    }

    /**
     * 【20261225】目标是否“真的还在世界”（对象身份容器复核，不看 isRemoved）；只在提前兜底前用。
     * <p>removed=true 但仍在表里的假死目标也应视为 remains（需要继续钉 + 宽限后 forceDeath）；
     * 真正不在世界的目标在 pinTick 的 gone 分支就被结账了。
     */
    private static boolean targetRemains(Entity e) {
        try {
            return e != null && e.level() != null && !e.level().isClientSide()
                    && worldPresent(e);
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.pin.remains", t);
            return false;
        }
    }

    /** 读 getHealth（异常返回 NaN；只用于钉血判定/诊断，不参与写血）。 */
    private static float readbackOf(LivingEntity e) {
        try {
            return e == null ? Float.NaN : e.getHealth();
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.pin.readbackOf", t);
            return Float.NaN;
        }
    }

    /** 读层诊断短串：读锁表 / 接管 / 剑读锁 三路状态。 */
    private static String lockStateOf(LivingEntity le) {
        try {
            boolean table = HealthLockTable.isZeroLocked(le);
            boolean takeover;
            try {
                takeover = HealthTakeover.zeroPinned(le);
            } catch (Throwable t) {
                takeover = false;
            }
            return "锁表=" + table + "/接管=" + takeover + "/" + SwordHealthGate.lockLine(le);
        } catch (Throwable t) {
            return SwordHealthGate.lockLine(le);
        }
    }

    private static void cancelPins() {
        for (Pin pin : new ArrayList<Pin>(PINS)) cancelPin(pin);
    }

    private static void cancelPin(Pin pin) {
        if (pin == null) return;
        try {
            MinecraftServer server = pin.level.getServer();
            if (server != null && !server.isSameThread()) {
                server.execute(() -> cancelPin(pin));
                return;
            }
        } catch (Throwable ignored) { /* 服务端不可用时继续本地幂等清理。 */ }
        if (!PINS.remove(pin)) return;
        // 【20261224】取消钉血时同步摘掉 SyncHealthPin 的 0 血读锁（否则下面的还原 getHealth/setHealth
        //   仍被读锁挡住，会把目标永久留在 0 血/改不回原血）。
        Entity entity = pin.target();
        try {
            if (entity != null) {
                SyncHealthPin.unpin(entity);
            }
            SyncHealthPin.unpin(pin.id);
        } catch (Throwable ignored) {
            /* 允许：SyncHealthPin 摘钉失败不影响其它清理 */
        }
        // 【20261225】对象身份优先：先拿到起钉时的引用，按对象释放接管/剑读锁；引用没了再按 UUID 兜底。
        try {
            if (entity instanceof LivingEntity leEnd) {
                HealthTakeover.end(leEnd);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        HealthTakeover.end(pin.id);
        // 【20261224】取消钉血时也摘掉命中当 tick 就套上的剑读锁：否则还原段的 getHealth 仍被闸成 0、
        //   setHealth(originalHealth) 被写入口闸拒绝，原血还原落空。先按对象清，再按 UUID 清。
        try {
            if (entity != null) {
                SwordHealthGate.release(entity);
            }
        } catch (Throwable ignored) {
            /* 允许：对象级剑读锁清理失败不影响取消流程 */
        }
        try {
            SwordHealthGate.release(pin.id);
        } catch (Throwable ignored) {
            /* 允许：剑读锁清理失败不影响取消流程 */
        }
        try {
            if (entity == null) {
                entity = find(pin.level, pin.entityId, pin.id);
            }
            if (entity != null) {
                try {
                    SwordHealthGate.release(entity);
                } catch (Throwable ignored) {
                    /* 允许：对象级剑读锁清理失败不影响还原 */
                }
            }
            if (entity instanceof LivingEntity living && !living.isRemoved()) {
                // 【审查修复 P1-3】先还原 MAX_HEALTH，再写血 —— 否则 setHealth 会被 0 上限 clamp 回 0。
                if (pin.originalMaxHealth > 0.0D) {
                    try {
                        net.minecraft.world.entity.ai.attributes.AttributeInstance maxAttr =
                                living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
                        if (maxAttr != null && maxAttr.getBaseValue() <= 0.0D) {
                            maxAttr.setBaseValue(pin.originalMaxHealth);
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("HealthOnlyAttack.cancelPin.maxAttr", t);
                    }
                }
                if (pin.originalHealth > 0.0F && pin.originalDeathTime == 0
                        && living.getHealth() <= 0.0F) {
                    living.setHealth(Math.min(pin.originalHealth, living.getMaxHealth()));
                    living.deathTime = 0;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("HealthOnlyAttack.cancelPin", t);
        }
    }

    /** 【156】目标是否在"改血"名单里（供 tick 闸共享：钉死需要 baseTick 跑死亡计时）。 */
    public static boolean pinnedFor(Entity e) {
        try {
            // 【20261225】按对象身份判断（旧实现用 getUUID()，对随机 UUID 的类恒 false）。
            return pinOf(e) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【156】目标是否在"接管/pin"里，且本 tick 的 m_8119_ 是由自家 Mixin handler 进入（合法链路）。 */
    public static boolean insideOwnPinHandler() {
        try {
            return Boolean.TRUE.equals(IN_PIN.get());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【P0-2026-10-30】改血没穿、回落到完整处决链的次数（自证用）。 */
    public static final java.util.concurrent.atomic.AtomicLong FALLBACK =
            new java.util.concurrent.atomic.AtomicLong();

    /** 记一次"改血失败 ⇒ 回落处决链"。 */
    public static void noteFallback(Entity e) {
        try {
            FALLBACK.incrementAndGet();
            GuardEvents.reportThrottled("healthFallback:" + (e == null ? "?" : e.getClass().getName()),
                    "[改血] 写血未生效 ⇒ 回落到完整处决链（"
                            + (e == null ? "?" : (e instanceof LivingEntity le0 ? typeName(le0) : e.getType().toString())) + "）");
        } catch (Throwable ignored) {
            /* 允许：计数失败不影响处决 */
        }
    }

    /** 零件实体 → 本体；不是零件原样返回（【P0】BaneCore.execute 也用它）。 */
    public static Entity rootOf(Entity entity) {
        try {
            if (entity instanceof net.minecraftforge.entity.PartEntity<?> part) {
                Entity parent = part.getParent();
                if (parent != null) {
                    return parent;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：映射失败按原实体处理 */
        }
        return entity;
    }

    /** 读原版 deathTime（f_20919_）；取不到返回 -1。 */
    private static int deathTimeOf(Entity e) {
        try {
            Class<?> k = e.getClass();
            int guard = 0;
            while (k != null && guard++ < 16) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if ("f_20919_".equals(f.getName())) {
                        f.setAccessible(true);
                        return f.getInt(e);
                    }
                }
                k = k.getSuperclass();
            }
        } catch (Throwable ignored) {
            /* 允许：字段名随映射变化时静默 */
        }
        return -1;
    }

    /**
     * 【CR87g 第三层】**强制死亡兜底**：30 tick 还没被原版 deathTime 移除时使用。
     * <p>顺序：① deathTime=20；② 反射调 `m_6153_`（tickDeath）；③ 仍 removed=false ⇒ `remove(KILLED)`。
     * 只对已进入钉血名单的目标调用；正常实体永远走不到这里。
     *
     * @return true = 目标已 removed（或强制移除成功）
     */
    private static boolean forceDeath(LivingEntity e) {
        try {
            if (e == null) {
                return false;
            }
            if (e.isRemoved() && !BaneCore.stillInLevel(e)) {
                return true;
            }
            // 【CR87h】兜底前再清一次自定义生命：否则 have外部生命实现()>0 仍会 cancel tickDeath/remove。
            try {
                CustomLifeProbe.zero(e);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.forceDeath.customLife", t);
            }
            boolean set = setDeathTimeOf(e, 20);
            boolean ticked = invokeTickDeath(e);
            // 【20261224-2】父类直调：原版 tickDeath/remove/setRemoved（绕过子类空覆写）。
            try { SuperCalls.directSetHealth(e, 0.0F); } catch (Throwable ignored) { }
            try { if (SuperCalls.directTickDeath(e)) ticked = true; } catch (Throwable ignored) { }
            boolean removed = (e.isRemoved() || SuperCalls.directIsRemoved(e)) && !BaneCore.stillInLevel(e);
            if (!removed) {
                try {
                    e.remove(Entity.RemovalReason.KILLED);
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.forceDeath.remove", t);
                }
                removed = (e.isRemoved() || SuperCalls.directIsRemoved(e)) && !BaneCore.stillInLevel(e);
            }
            if (!removed) {
                // 子类把 remove/setRemoved 覆写成空实现时，直调 Entity 原版实现（invokespecial）。
                try { SuperCalls.forceRemove(e, Entity.RemovalReason.KILLED); } catch (Throwable ignored) { }
                removed = (e.isRemoved() || SuperCalls.directIsRemoved(e)) && !BaneCore.stillInLevel(e);
            }
            // 【修1105】e.remove() 是虚方法，对手（外部模组 等）覆写 setRemoved/remove 拒绝 ⇒ removed=false
            // （12-12 局实证 deathTime=true/tickDeath=true 但 removed=false）。 remove 失败后接底层摘表：
            // StoragePurger 的 COW 整体替换 final 映射 + DeepRemovalCoverage 全 RemovalReason 回调/槽删/核验重摘，
            // 绕过被覆写的虚方法，真正把实体从世界表摘掉。
            if (!removed && e.level() != null) {
                // 【修1106】用 purgeForced 跳过 TICK_TRAVERSAL 延迟入队 + 600ms 限流：
                //   普通 purge() 在钉血 tick（正处实体遍历）里只会入队、当场什么都不做 ⇒ 修1105 落空。
                try {
                    com.terminalbane.core.StoragePurger.purgeForced(e.level(), e);
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.forceDeath.purge", t);
                }
                try {
                    com.terminalbane.core.DeepRemovalCoverage.apply(e);
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.forceDeath.deepRemove", t);
                }
                // 【修1106】断根：强制写 removalReason=KILLED / levelCallback=NULL / dead/deathTime，
                //   防对手把同一实例从 NBT 回灌后仍被当成"活着"。
                try {
                    com.terminalbane.core.RemovedStateSeal.apply(e);
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.forceDeath.seal", t);
                }
                // 【修1106】最后一道：读血/判死覆写型硬目标（外部模组）走分阶段收容（摘表+世界核验+tick抑制），
                //   不受类名点名表限制，按 DamagePlan.hardRead 行为特征判定。
                try {
                    com.terminalbane.core.ImmortalCustody.custodyHardRead(e);
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.forceDeath.custody", t);
                }
                removed = (e.isRemoved() || SuperCalls.directIsRemoved(e)) && !BaneCore.stillInLevel(e);
            }
            GuardEvents.reportThrottled("healthPinForce:" + e.getUUID(),
                    "[改血·兜底] " + typeName(e) + " 强制死亡：deathTime=" + set
                            + "｜tickDeath=" + ticked + "｜removed=" + removed
                            + (removed ? "｜底层摘表成功" : "｜底层摘表仍未确认"));
            return removed;
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.forceDeath", t);
            return false;
        }
    }

    /** 反射写原版 deathTime（f_20919_）。 */
    private static boolean setDeathTimeOf(Entity e, int value) {
        try {
            Class<?> k = e.getClass();
            int guard = 0;
            while (k != null && guard++ < 16) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if ("f_20919_".equals(f.getName())) {
                        f.setAccessible(true);
                        f.setInt(e, value);
                        return true;
                    }
                }
                k = k.getSuperclass();
            }
        } catch (Throwable ignored) {
            /* 允许：字段名随映射变化时静默 */
        }
        return false;
    }

    /** 反射调原版 tickDeath（m_6153_）；取不到返回 false。 */
    private static boolean invokeTickDeath(LivingEntity e) {
        try {
            Class<?> k = e.getClass();
            int guard = 0;
            while (k != null && guard++ < 16) {
                for (java.lang.reflect.Method m : k.getDeclaredMethods()) {
                    if ("m_6153_".equals(m.getName()) && m.getParameterCount() == 0) {
                        m.setAccessible(true);
                        m.invoke(e);
                        return true;
                    }
                }
                k = k.getSuperclass();
            }
        } catch (Throwable ignored) {
            /* 允许：映射变化时静默 */
        }
        return false;
    }

    /** 写 0：原版同步项 + 行为指纹字段 + 目标自己的 writeProtectedHealth（若存在）。 */
    private static void writeZero(LivingEntity living, Player actor) {
        if (living == null || !ModeSession.allowed(ModeSession.Scope.ATTACK)
                || !CombatPolicy.mayAttack(actor, living) || living.isRemoved()
                || living.level() == null || living.level().isClientSide()) {
            return; // 【CR85x】双保险：客户端一律不写
        }
        // 【CR85x3】接管期间同步维护表值（setHealth 会被接管 mixin 接住，这里兜 selfHeal 类路径）
        try {
            HealthTakeover.set(living, 0.0F);
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.takeoverSet", t);
        }
        boolean prev = Suppressor.enterBypassFast();
        try {
            try {
                living.setHealth(0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.setHealth", t);
            }
            // 【20261224-2】父类直调：绕过子类空 setter 直接写原版 DATA_HEALTH。
            try { SuperCalls.directSetHealth(living, 0.0F); } catch (Throwable ignored) { }
            // 【20261223-5】重活闸（见 HEAVY_AT 注释）：250ms 内的重复调用只做轻量写。
            boolean heavy = true;
            try {
                // 【20261225】按对象身份节流（旧实现用 getUUID()：真终端每次随机 ⇒ 永不命中节流、表被灌满）。
                long hnow = TrustedClock.monoMillis();
                synchronized (HEAVY_AT) {
                    Long hlast = HEAVY_AT.get(living);
                    if (hlast != null && hnow - hlast.longValue() < HEAVY_MIN_MS) {
                        heavy = false;
                    } else {
                        if (HEAVY_AT.size() > 256) {
                            HEAVY_AT.clear();
                        }
                        HEAVY_AT.put(living, Long.valueOf(hnow));
                    }
                }
            } catch (Throwable ignored) {
                heavy = true;
            }
            if (heavy) {
                // 【20261225】重活只走通用探测（字段/静态表/同步/深层覆盖）；函数血专用写口已从剑改血链移除。
                try {
                    HealthFieldProbe.writeHealth(living, 0.0F);
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.zero.probe", t);
                }
                // 【修1249】深层改血覆盖接入钉血写口（Var/Cap/持久三路，仅钉住目标）
                try { DeepHealthCoverage.apply(living); }
                catch (Throwable t) { SilentWatch.note("HealthOnlyAttack.zero.deep", t); }
            }
            // 【修853】加深 4：属性层 MAX_HEALTH 写 0 —— 有的实现从属性读上限，getter 改写对它无效。
            try {
                net.minecraft.world.entity.ai.attributes.AttributeInstance maxAttr =
                        living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
                if (maxAttr != null && maxAttr.getBaseValue() > 0.0D) {
                    maxAttr.setBaseValue(0.0D);
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.maxAttr", t);
            }
            // 【修850】加深 1：清伤害吸收（金苹果/装备的"黄血"）。血=0 但吸收>0 时有的实现仍判活着。
            try {
                living.setAbsorptionAmount(0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.absorption", t);
            }
            // 【修850】加深 2：清无敌帧，保证后续写入不被 invulnerableTime 挡。
            try {
                living.invulnerableTime = 0;
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.invuln", t);
            }
            if (heavy) {
            // 【修850】加深 3：反射层面的吸收字段（别的实现不走 setAbsorptionAmount）。
            try {
                for (java.lang.reflect.Field f : ReflectCacheKiller.fieldsOf(living.getClass())) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    String n = f.getName();
                    if ("absorptionAmount".equals(n) || "absorption".equals(n) || "absorb".equals(n)) {
                        f.setAccessible(true);
                        if (f.getType() == float.class) {
                            f.setFloat(living, 0.0F);
                        } else if (f.getType() == double.class) {
                            f.setDouble(living, 0.0D);
                        }
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.absorbField", t);
            }
            try {
                java.lang.reflect.Method[] ws = healthWritersOf(living.getClass());
                if (ws.length == 0) {
                    // 【P1-3-2026-10-30】普通 MCreator 实体没有自定义写入器是**正常**的（走原版 DataHealth）。
                    //   接管已生效时按设计跳过字段/同步层，日志不再谎报成"失败"。
                    boolean takeover = false;
                    try {
                        takeover = HealthTakeover.pinned(living);
                    } catch (Throwable ignored) {
                        /* 允许：接管状���读不到时按"未接管"打日志 */
                    }
                    if (takeover) {
                        GuardEvents.reportThrottled("healthWriterNonePinned:" + living.getClass().getName(),
                                "[改血] 类=" + living.getClass().getName()
                                        + "｜无自定义写入器（正常，走原版血量）｜接管已生效");
                    } else {
                        GuardEvents.reportThrottled("healthWriterNone:" + living.getClass().getName(),
                                "[改血] 类=" + living.getClass().getName()
                                        + "｜无自定义写入器｜只靠字段/同步层");
                    }
                }
                for (java.lang.reflect.Method w : ws) {
                    try {
                        w.invoke(living, Float.valueOf(0.0F));
                    } catch (Throwable ignored) {
                        /* 单个写入器失败不影响其它层 */
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.protected", t);
            }
            // 【CR87h】自定义生命：外部生命实现实体 的 have外部生命实现/give外部生命实现 不在 health 命名空间里，
            //   必须单独清零；否则它的 have外部生命实现()>0 会继续 cancel tickDeath/remove。
            try {
                CustomLifeProbe.zero(living);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.customLife", t);
            }
            // 【CR85v】面板外血量（外部生物模组 HealthManager 静态表）也清零
            try {
                PanelHealthBreaker.zeroHealthOnly(living);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.panel", t);
            }
            // 【CR85u】同步层也钉 0（治“getHealth 读同步数据项”的实现）
            try {
                SyncHealthPin.pinDead(living, 0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.sync", t);
            }
            // 【2026-12-14 · 缺口2】钉血模式此前缺加密槽/getter 代理/斜率反解三路。
            //   writeZero 每 tick 跑（beforeBaseTick + pinTick），这三路是重反射探针，
            //   故按目标节流（内部 750ms/目标），首轮即跑、之后不拖慢服务端。
            try {
                applyMissingBreakers(living, true);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.extraBreakers", t);
            }
            }
        } finally {
            Suppressor.exitBypass(prev);
        }
    }

    /**
     * 【2026-12-14 新增】补齐改血/钉血模式的两路通用改血对抗：
     * <ol>
     *   <li>{@link GetterProxyLock}：把血量 getter 字段用动态代理包住恒返回 0（治 getter 覆写）；</li>
     *   <li>{@link SlopeLethalWrite}：写 v+δ 标定 getHealth 的线性斜率，反解致死值直写（治线性缩放血）。</li>
     * </ol>
     * 两路内部各自有真玩家/我方实体/开关闸，这里只负责调度与节流。
     *
     * @param throttled true=按目标节流（钉血每 tick 路径）；false=每次都跑（改血单次路径）
     * @return 至少一路实际写入/包装的项数
     */
    private static int applyMissingBreakers(LivingEntity living, boolean throttled) {
        if (living == null || BaneCore.isRealPlayer(living)) {
            return 0;
        }
        if (throttled && !Suppressor.rateLimit("missingBreaker:" + living.getUUID(), 750L)) {
            return 0;
        }
        int acted = 0;
        // 1) getter 代理锁（治 getHealth 覆写返回常量/满血）
        try {
            acted += com.terminalbane.core.GetterProxyLock.apply(living);
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.extra.proxy", t);
        }
        // 2) 斜率反解（治血量被线性缩放/派生字段）
        try {
            acted += com.terminalbane.core.SlopeLethalWrite.apply(living);
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.extra.slope", t);
        }
        if (acted > 0) {
            GuardEvents.reportThrottled("missingBreaker:" + living.getUUID(),
                    "[改血/钉血 补齐] " + typeName(living) + " 代理锁/斜率反解 命中 "
                            + acted + " 项");
        }
        return acted;
    }

    /** 【CR85u】每个类的“血量写入器”缓存（名字含 health、单 float 参数、void 返回）。 */
    private static final java.util.Map<Class<?>, java.lang.reflect.Method[]> WRITERS =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, java.lang.reflect.Method[]>();

    /**
     * 找**所有**可能的血量写入入口（不再只认 `writeProtectedHealth` 一个名字）：
     * `void xxxHealth(float)` 形态即可（排除 max/min/damage/heal/setHealth 这些会改错语义的）。
     * 命中与否由写入后 `getHealth()` 是否真的下降来验证 —— 写不动的会自动被忽略（值已写坏也无所谓，
     * 因为目标本来就在我们的钉死名单里）。
     */
    private static java.lang.reflect.Method[] healthWritersOf(Class<?> c) {
        return WRITERS.computeIfAbsent(c, k -> {
            java.util.List<java.lang.reflect.Method> out = new java.util.ArrayList<java.lang.reflect.Method>();
            try {
                Class<?> q = k;
                int guard = 0;
                while (q != null && guard++ < 16) {
                    for (java.lang.reflect.Method m : ReflectCacheKiller.methodsOf(q)) {
                        if (m.getParameterCount() != 1 || m.getParameterTypes()[0] != float.class
                                || m.getReturnType() != void.class) {
                            continue;
                        }
                        String n = m.getName().toLowerCase(java.util.Locale.ROOT);
                        if (!n.contains("health")) {
                            continue;
                        }
                        // 【CR87f】★这里曾经把 writeProtectedHealth 自己排除了★：
                        //   `health` 的字符里含 `heal` ⇒ 旧的 n.contains("heal") 恒真
                        //   ⇒ Tier2~4 唯一的“多层写 0”入口从来没被调用过（血恒读回 150/200）。
                        //   现在只排除**真正的 heal 语义**（heal、healXxx）与 setHealth，
                        //   `writeProtectedHealth` / `syncProtectedHealth` 一律保留。
                        boolean healLike = n.equals("heal") || n.startsWith("heal");
                        if (n.contains("max") || n.contains("min") || n.contains("damage")
                                || healLike || n.equals("sethealth")) {
                            continue;
                        }
                        try {
                            m.setAccessible(true);
                            out.add(m);
                        } catch (Throwable ignored) {
                            /* 允许：拿不到句柄的方法跳过 */
                        }
                    }
                    if (q == net.minecraft.world.entity.LivingEntity.class) {
                        break;
                    }
                    q = q.getSuperclass();
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.healthWritersOf", t);
            }
            return out.toArray(new java.lang.reflect.Method[0]);
        });
    }

    public static String line() {
        return "改血=中" + HITS.get() + "/死" + DEAD.get()
                + "｜钉死=成" + PINNED_KILLED.get() + "/败" + PINNED_FAILED.get()
                + "/兜底" + PINNED_FORCED.get() + "/提前" + PINNED_EARLY.get()
                + "/提前未" + PINNED_EARLY_MISSED.get()
                + "｜" + CustomLifeProbe.line()
                + "｜" + SuperCalls.line()
                + "（最近：" + last + "）";
    }

    private static String typeName(LivingEntity e) {
        try {
            return String.valueOf(e.getType().toShortString());
        } catch (Throwable ignored) {
            return "?";
        }
    }

    private static String trim(float v) {
        try {
            return String.format(java.util.Locale.ROOT, "%.1f", Float.valueOf(v));
        } catch (Throwable ignored) {
            return String.valueOf(v);
        }
    }
}
