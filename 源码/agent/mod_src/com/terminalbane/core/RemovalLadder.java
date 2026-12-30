package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * 【修1140】**转移除链**——把"杀不死"拆成 7 级可核验的阶梯，一级不行升一级，每级都留硬证据。
 *
 * <h2>为什么不是"再加强一点移除"</h2>
 * 12-12 局 外部实体 的日志把问题钉死了：{@code [修899 击杀回访] 复活（还在世界且没被移除）}
 * 刷了 22 条，{@code 守护证据} 450 条，但 {@code 带剑裸靶神躯=巡389/血0/死态0/移除0/回填0}
 * —— <b>每一路"修复"计数都是 0</b>。说明不是"修不动"，而是<b>判据和动作没对上</b>：
 * <ul>
 *   <li>判据读 {@code isRemoved()}（可被对手覆写成恒 false）⇒ 永远判"复活"；</li>
 *   <li>动作各自为政（SemanticKill / RemovedStateSeal / StoragePurger / ObjectIdentityPurge），
 *       谁都没保证"做完之后<b>可见表里没有这个实例</b>"，也没人复核。</li>
 * </ul>
 *
 * <h2>本类的两条纪律</h2>
 * <ol>
 *   <li><b>核验只认世界身份</b>：{@code getAllEntities()} 里有没有<b>这个实例</b>、
 *       {@code EntityLookup} 里有没有<b>这个实例</b>。{@code isRemoved()} / {@code getId()} /
 *       {@code getUUID()} 全部不进判据（都能被覆写）。</li>
 *   <li><b>阶梯跨调用续做</b>：每个目标记"下一次从第几级开始"，一次调用只推进到预算用完为止，
 *       不在一次里把 7 级全打一遍（那正是旧版把 20ms 预算吃光、后面每步都没执行的原因）。</li>
 * </ol>
 *
 * <h2>7 级（由轻到重）</h2>
 * <pre>
 * L1 原版 kill()             —— 走对手自己的死亡路径，能成则最干净（战利品/成就都对）
 * L2 终态回放                —— SemanticKill.applyTerminal：血 0 + dead + deathTime + 移除包
 * L3 移除 + 死亡态封印        —— remove(KILLED) + RemovedStateSeal（直写 removalReason/callback/NULL）
 * L4 身份摘表                —— ObjectIdentityPurge.strip：byId/byUuid/EntityLookup/分区，按对象身份删键
 * L5 停 tick                 —— ObjectIdentityPurge.stopTick：EntityTickList/navigatingMobs
 * L6 冻结                    —— canUpdate=false / noPhysics / 判定箱归零 / 速度清零
 * L7 身份抹除                —— ErasedState + HardBan 空间点 + 幽灵名单 + 移除包广播
 * </pre>
 *
 * <p>L7 之后仍然"可见表里有它"的，不再重试同一套：记 {@code [修1140 除链·卡住]} 并转
 * {@link KeepAliveSever}（说明它不是"没删掉"，而是"被上游每 tick 造回来"）。
 */
public final class RemovalLadder {

    /** 阶梯级数。 */
    public static final int STAGES = 7;

    /** 同一目标两次阶梯推进的最小间隔（ms）：跨 tick 续做，但别每 tick 都来。 */
    private static final long GAP_MS = 1200L;
    /** 卡住日志的按类节流（ms）。 */
    private static final long STUCK_LOG_MS = 10_000L;

    public static final AtomicLong RUNS = new AtomicLong();
    public static final AtomicLong CLEARED = new AtomicLong();
    public static final AtomicLong STUCK = new AtomicLong();
    /** 停在第 N 级（1..7）的次数。 */
    private static final AtomicLong[] STOP_AT = new AtomicLong[STAGES + 1];

    static {
        for (int i = 0; i <= STAGES; i++) {
            STOP_AT[i] = new AtomicLong();
        }
    }

    /** 目标 → [0]下一级 [1]上次推进 ms [2]推进次数 [3]最后停在第几级。 */
    private static final Map<UUID, long[]> PROG = new ConcurrentHashMap<UUID, long[]>();
    /** 类名 → 上次卡住日志 ms。 */
    private static final Map<String, Long> STUCK_LOG = new ConcurrentHashMap<String, Long>();
    /**
     * 【修1150】UUID → 上次"确认摘净"的时刻。
     * <p>为什么需要它：判"被上游造回来"的唯一合法证据是**曾经干净过**。
     * 旧版只要 7 级走完还在表里就判"被造回来"⇒ 12-13 局把"段存储没摘干净"
     * （我们自己的动作无效）误判成"对手每 tick 造回来"，整轮修复方向被带偏。
     */
    private static final Map<UUID, Long> WAS_CLEAN = new ConcurrentHashMap<UUID, Long>();
    /** "摘净过"的有效回溯窗口：超过它再出现，算新目标而不是"造回来"。 */
    private static final long REBUILD_WINDOW_MS = 60_000L;

    private RemovalLadder() {
    }

    /**
     * 推进一次阶梯（自动取服务端世界）。
     *
     * @return 本次的结论行（节流/不适用时返回 null，调用方不必再打日志）
     */
    public static String run(Entity target) {
        try {
            if (target == null) {
                return null;
            }
            if (!(target.level() instanceof ServerLevel level)) {
                return null;
            }
            return run(level, target, 60);
        } catch (Throwable t) {
            SilentWatch.note("RemovalLadder.run", t);
            return null;
        }
    }

    /**
     * 推进一次阶梯。
     *
     * @param budgetMs 本次预算（毫秒）；用尽即停，进度保留到下次
     */
    public static String run(ServerLevel level, Entity target, int budgetMs) {
        if (level == null || target == null || level.isClientSide()) {
            return null;
        }
        // 【2026-12-16】除链对真玩家一律不动（防御纵深：调用方漏了闸也不能摘真人）。
        if (BaneCore.isRealPlayer(target)) {
            return null;
        }
        if (ModeGate.skip("RemovalLadder")) {
            return null;
        }
        UUID id;
        try {
            id = Identity.canonical(target.getUUID());
        } catch (Throwable t) {
            return null;   // getUUID 抛异常 = 连身份都拿不到，交给上层（避免用错键串味）
        }
        long[] st = PROG.computeIfAbsent(id, k -> new long[]{0L, 0L, 0L, -1L});
        long now = TrustedClock.monoMillis();
        synchronized (st) {
            if (now - st[1] < GAP_MS) {
                return null;
            }
            st[1] = now;
            st[2]++;
            RUNS.incrementAndGet();
            long deadline = TimeBudget.deadline(Math.max(8, budgetMs));
            int from = (int) st[0];
            if (from < 0 || from >= STAGES) {
                from = 0;
            }
            // 【20261223-7】上一轮 7 级走完仍没除名 ⇒ st[0] 停在 STAGES-1，旧实现之后每次都只跑 L7：
            //   上游把表/段重新填回后 L4（身份摘表）再也不执行，某渲染实体 的"段=在 + L4 摘表 0"会一直挂着。
            //   卡住后的下一次从 L1 重新跑完整阶梯（GAP_MS 节流仍在）。
            if (from >= STAGES - 1) {
                from = 0;
            }
            StringBuilder marks = new StringBuilder();
            int reached = -1;
            // 【修1150】"摘完之后到底净没净"——这是区分"被造回来"和"没摘干净"的唯一依据。
            //   旧版没有这一步，于是只要 7 级走完还在表里，就一律判"被上游每 tick 造回来"⇒
            //   转去断保活源，而真正的毛病（段存储里的副本从没被摘掉）被这层结论盖住了。
            boolean cleanAfterStrip = false;
            for (int i = from; i < STAGES; i++) {
                String note = stage(level, target, i);
                marks.append('L').append(i + 1).append('=').append(note).append(' ');
                if (i == 3) {
                    cleanAfterStrip = EntityTablePurge.clean(level, target);
                }
                if (gone(level, target)) {
                    reached = i;
                    break;
                }
                if (TimeBudget.expired(deadline)) {
                    st[0] = Math.min(STAGES - 1, i + 1);
                    break;
                }
                st[0] = Math.min(STAGES - 1, i + 1);
            }
            String ev = evidence(level, target);
            if (reached >= 0) {
                st[3] = reached + 1L;
                STOP_AT[reached + 1].incrementAndGet();
                CLEARED.incrementAndGet();
                PROG.remove(id);
                WAS_CLEAN.put(id, Long.valueOf(now));   // 【修1150】"曾经干净过"的凭据
                String line = "[修1140 除链] 已除名｜停在第" + (reached + 1) + "级（" + stageName(reached)
                        + "）/共" + STAGES + "｜级记=" + marks.toString().trim() + "｜证据=" + ev
                        + "｜类=" + clsOf(target);
                GuardEvents.reportThrottled("ladder:ok:" + clsOf(target), line);
                return line;
            }
            // 没除名：全 7 级走完还不行 ⇒ 必须先分清是哪一种，否则下一步一定走错方向
            if (st[0] >= STAGES - 1) {
                STUCK.incrementAndGet();
                STOP_AT[STAGES].incrementAndGet();
                String cls = clsOf(target);
                Long last = STUCK_LOG.get(cls);
                if (last == null || now - last.longValue() >= STUCK_LOG_MS) {
                    STUCK_LOG.put(cls, Long.valueOf(now));
                    Long wasClean = WAS_CLEAN.get(id);
                    boolean rebuilt = wasClean != null && now - wasClean.longValue() < REBUILD_WINDOW_MS;
                    if (!rebuilt) {
                        // 【修1150】摘完 L4 立刻复核都还不干净 ⇒ 不是"被造回来"，是**我们自己没摘掉**。
                        //   12-13 局实证：L4=摘表:hits=1，同一调用内 可见表=在 —— 因为段存储只按深度 1 扫，
                        //   EntitySection 里那份副本从来没动过。这种情况去断保活源等于把方向带偏。
                        String line = "[修1150 除链·摘不净] 从来没干净过（L4 后立刻复核="
                                + (cleanAfterStrip ? "净" : "不净") + "）｜证据=" + ev
                                + "｜级记=" + marks.toString().trim() + "｜类=" + cls
                                + " ⇒ 不是「被造回来」，是我们没摘掉（见下一行普查）；别再往断保活源上耗";
                        GuardEvents.reportThrottled("ladder:notclean:" + cls, line);
                        EntityTablePurge.report(level, target);
                        return line;
                    }
                    String line = "[修1140 除链·卡住] 摘净过又被造回来（"
                            + (now - wasClean.longValue()) + "ms 前确认干净）｜证据=" + ev
                            + "｜级记=" + marks.toString().trim() + "｜类=" + cls
                            + " ⇒ 真保活源；转断保活源";
                    GuardEvents.reportThrottled("ladder:stuck:" + cls, line);
                    EntityTablePurge.report(level, target);
                    try {
                        KeepAliveSever.noteExhausted(target);
                    } catch (Throwable ignored) {
                        /* 允许：转交失败不影响阶梯结论 */
                    }
                    return line;
                }
            }
            return null;
        }
    }

    /** 单级动作；返回该级做了什么（一行，写进"级记"）。异常一律吞掉（一级失败不影响升下一级）。 */
    private static String stage(ServerLevel level, Entity target, int idx) {
        try {
            switch (idx) {
                case 0:
                    return "kill:" + s1Kill(target);
                case 1:
                    return "终态:" + s2Terminal(target);
                case 2:
                    return "移除+封印:" + s3RemoveSeal(target);
                case 3:
                    return "摘表:" + s4Unindex(level, target);
                case 4:
                    return "停tick:" + s5Untick(level, target);
                case 5:
                    return "冻结:" + s6Freeze(target);
                case 6:
                    return "抹除:" + s7Erase(level, target);
                default:
                    return "-";
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalLadder.stage" + idx, t);
            return "异常";
        }
    }

    /** L1 原版 kill：让对手走自己的死亡路径。 */
    private static String s1Kill(Entity target) {
        if (target instanceof LivingEntity le) {
            le.kill();
            return "done";
        }
        target.discard();
        return "discard";
    }

    /** L2 终态回放：血 0 + dead + deathTime + 移除包（不触发 die() 战利品链）。 */
    private static String s2Terminal(Entity target) {
        if (!(target instanceof LivingEntity le)) {
            return "非生物";
        }
        boolean ok = SemanticKill.applyTerminal(le);
        return ok ? "ok" : "no";
    }

    /** L3 移除 + 死亡态封印：直写 removalReason / callback=NULL / canUpdate=false / 判定箱归零。 */
    private static String s3RemoveSeal(Entity target) {
        boolean removed = false;
        try {
            target.remove(Entity.RemovalReason.KILLED);
            removed = true;
        } catch (Throwable ignored) {
            /* 允许：remove 被覆写/抛异常 ⇒ 下面靠直写字段 */
        }
        boolean sealed = RemovedStateSeal.apply(target);
        return (removed ? "remove" : "remove✗") + "/" + (sealed ? "seal" : "seal✗");
    }

    /** L4 身份摘表：先按**读路径**把 lookup + 段存储走到底（修1150），再交给旧的容器扫。 */
    private static String s4Unindex(ServerLevel level, Entity target) {
        int viaTable = EntityTablePurge.purge(level, target, 30);
        // 【修1290】★段存储单独补一刀★：EntityTablePurge / ObjectIdentityPurge 都不碰 EntitySection，
        //   而 1.20.1 的 ClassInstanceMultiMap.remove 只清 byClass、不清 allInstances（iterator 走它）
        //   ⇒ 旧版 L4 永远"摘不净"。这里在 L4 里直接按"实体所在分区"精确定位并清干净。
        boolean viaSection = StoragePurger.purgeSectionsOnly(level, target);
        ObjectIdentityPurge.Result r = ObjectIdentityPurge.strip(level, target, 20);
        if (r == null) {
            return "null";
        }
        return "表" + viaTable + "/段" + (viaSection ? "1" : "0")
                + "/hits=" + r.hits + (r.timedOut ? "/超时" : "");
    }

    /** L5 停 tick：从 EntityTickList / navigatingMobs 按对象身份删。 */
    private static String s5Untick(ServerLevel level, Entity target) {
        boolean ok = ObjectIdentityPurge.stopTickFast(level, target, 6);
        return ok ? "ok" : "no";
    }

    /** L6 冻结：即使还在某张表里，也不再 tick、不再碰撞、不再移动。 */
    private static String s6Freeze(Entity target) {
        int n = 0;
        n += setBool(target, false, "canUpdate", "f_19831_") ? 1 : 0;
        n += setBool(target, true, "noPhysics", "f_19824_") ? 1 : 0;
        try {
            target.setDeltaMovement(0.0D, 0.0D, 0.0D);
            n++;
        } catch (Throwable ignored) {
            /* 允许：速度写不动不影响冻结判据 */
        }
        try {
            target.setRemoved(Entity.RemovalReason.KILLED);
            n++;
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return "字段×" + n;
    }

    /** L7 身份抹除：把"这个 UUID 已被抹除"变成可查询状态，并封住所有再入路径。 */
    private static String s7Erase(ServerLevel level, Entity target) {
        int n = 0;
        try {
            // 【20261223】先断静态备份源（每 50ms 从静态备份表重建的上游），再抹除/封杀/广播。
            KeepAliveSever.purgeStaticHolders(target, "除链L7");
            n++;
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            ErasedState.mark(target);
            n++;
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            HardBan.add(target, "除链L7");
            HardBan.addSpot(target, "除链L7");
            n++;
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            GhostRegistry.rememberGhost(target);
            n++;
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            RemovalPacket.broadcast(level, target);
            n++;
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return "×" + n;
    }

    // ------------------------------------------------------------------ 核验（只认世界身份）

    /**
     * 硬证据"已除名"：可见表（getAllEntities + EntityLookup）**和段存储**里都没有<b>这个实例</b>。
     * <p>不看 {@code isRemoved()}：12-12 局的 22 条"复活"全部来自这个可被覆写的口。
     * <p>【修1150】把段存储纳入判据：段里还有副本 ⇒ 原版 {@code updateChunkStatus→startTracking}
     * 下一次可见性变化就会把它加回可见表，此时判"已除名"就是谎报（12-13 局 7 级全走完仍复活的真因）。
     */
    public static boolean gone(ServerLevel level, Entity target) {
        try {
            if (level == null || target == null) {
                return false;
            }
            // 【20261223】★除名判据加严★：旧判据只看世界表 ⇒ 深度清理已把目标从表/段摘净时，
            //   L1 原版 kill 就直接判"已除名"提前 return，L2-L7（停 tick/冻结/抹除/HardBan/移除包/断备份）
            //   全部没跑；而目标其实仍活着（isRemoved=false、还能被 tick/重加）。
            //   现在：世界表净 + 不在 tick 表 + removalReason 非空 才算对象侧已离场；
            //   第三方来源（或自愈特征）目标还必须进入不可再入终态（已抹除/中和）才算真正完成 ——
            //   保证 L5 停 tick、L6 冻结、L7 抹除+断备份+移除包一定执行。
            if (!EntityTablePurge.clean(level, target)) {
                return false;
            }
            if (ObjectIdentityPurge.tickContains(level, target)) {
                return false;
            }
            if (field(target, WriteSurface.REMOVAL_REASON) == null) {
                return false;
            }
            boolean terminal = false;
            try {
                terminal = KillStateTable.isErased(target) || NeutralizeSession.isErasedEntity(target);
            } catch (Throwable ignored) {
            }
            if (terminal) {
                return true;
            }
            // 非第三方、无自愈特征的普通目标：对象侧已离场即可（避免每只普通怪都跑全套 L7 重手）
            try {
                boolean foreign = foreignTarget(target);
                boolean selfHeal = NeutralizeSession.detectSelfHealing(target.getClass(),
                        NeutralizeSession.rootPackageOf(target.getClass().getName()));
                return !foreign && !selfHeal;
            } catch (Throwable ignored) {
                return false;
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalLadder.gone", t);
            return false;
        }
    }

    /** 第三方来源（mods/可写目录/包名伪装）判定，纯来源/行为，不写任何类名。 */
    private static boolean foreignTarget(Entity e) {
        try {
            Class<?> c = e == null ? null : e.getClass();
            if (c == null || ClassOrigin.isSelfClass(c)) {
                return false;
            }
            return ClassOrigin.fromMods(c) || ClassOrigin.fromWritable(c)
                    || ClassOrigin.disguised(c.getName(), c);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 证据行：可见表 / 任意表 / removalReason / dead / 血。 */
    public static String evidence(ServerLevel level, Entity target) {
        try {
            boolean visibleClean = ObjectIdentityPurge.verifyGoneFast(level, target);
            boolean anyTable = ObjectIdentityPurge.stillPresent(level, target);
            Object rr = field(target, WriteSurface.REMOVAL_REASON);
            boolean dead = boolField(target, WriteSurface.DEAD);
            String hp = "-";
            if (target instanceof LivingEntity le) {
                hp = String.valueOf(TrueHealth.health(le));
            }
            boolean tickIn = false;
            boolean erased = false;
            try {
                tickIn = ObjectIdentityPurge.tickContains(level, target);
                erased = KillStateTable.isErased(target) || NeutralizeSession.isErasedEntity(target);
            } catch (Throwable ignored) {
            }
            return "可见表=" + (visibleClean ? "净" : "在")
                    + "/任意表=" + (anyTable ? "在" : "净")
                    + "/段=" + (EntityTablePurge.sectionPresent(level, target) ? "在" : "净")
                    + "/tick=" + (tickIn ? "在" : "净")
                    + "/擦=" + (erased ? "是" : "否")
                    + "/rr=" + (rr == null ? "null" : String.valueOf(rr))
                    + "/dead=" + dead
                    + "/血=" + hp;
        } catch (Throwable t) {
            return "证据不可用";
        }
    }

    /** 级名（日志用）。 */
    public static String stageName(int idx) {
        switch (idx) {
            case 0:
                return "原版kill";
            case 1:
                return "终态回放";
            case 2:
                return "移除+封印";
            case 3:
                return "身份摘表";
            case 4:
                return "停tick";
            case 5:
                return "冻结";
            case 6:
                return "身份抹除";
            default:
                return "-";
        }
    }

    /** 自证行。 */
    public static String line() {
        StringBuilder sb = new StringBuilder("除链=推" + RUNS.get() + "/净" + CLEARED.get() + "/卡" + STUCK.get() + "｜停");
        for (int i = 1; i <= STAGES; i++) {
            if (i > 1) {
                sb.append('/');
            }
            sb.append('L').append(i).append(':').append(STOP_AT[i].get());
        }
        return sb.toString();
    }

    /** 清掉进度（玩家重生/换维度/重置时）。 */
    public static void forget(UUID id) {
        try {
            if (id != null) {
                PROG.remove(Identity.canonical(id));
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    // ------------------------------------------------------------------ 反射小工具

    private static String clsOf(Entity e) {
        try {
            return e == null ? "-" : e.getClass().getName();
        } catch (Throwable t) {
            return "-";
        }
    }

    private static Field findField(Entity target, String... names) {
        if (target == null || names == null) {
            return null;
        }
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (String n : names) {
                try {
                    Field f = c.getDeclaredField(n);
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException ignored) {
                    /* 允许：SRG/mojmap 双名逐个试 */
                } catch (Throwable ignored) {
                    /* 允许：setAccessible 被模块系统拒 ⇒ 换下一个名字 */
                }
            }
        }
        return null;
    }

    private static Object field(Entity target, String[] names) {
        try {
            Field f = findField(target, names);
            return f == null ? null : f.get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean boolField(Entity target, String[] names) {
        try {
            Field f = findField(target, names);
            return f != null && f.getBoolean(target);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean setBool(Entity target, boolean v, String... names) {
        try {
            Field f = findField(target, names);
            if (f == null) {
                return false;
            }
            f.setBoolean(target, v);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
