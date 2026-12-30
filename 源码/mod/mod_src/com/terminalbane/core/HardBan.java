package com.terminalbane.core;

import java.util.Map;
import net.minecraft.world.entity.Entity;

/**
 * 【修902】**永久封杀名单**（治"复活型目标"）。
 *
 * <p>23:39 那局实测：某个"复活型"自定义生物——
 * 我们的处决链把能做的都做了（`killTrace` 段：预置总攻/拆甲/死卡/破壁/真伤/写血/die/specialDie/
 * 移除未确认(留活口)/移除除名/压制…），出现过一次 `removed=true`，但 30 秒回访连续判"假死/复活"。
 * 也就是说：**它能自己把实例重新登记回世界**，单次处决永远追不上它的复活速度。
 *
 * <p>做法：把"复活过"的目标 UUID 记成**封杀**，之后所有"插入"路径（我们已有的
 * `EntityManagerAddGuardMixin` / `EntitySectionAddGuardMixin` / `EntityAddGuardMixin`
 * 都走 {@link Suppressor#rejectReason}）一律拒绝，并由 {@code EntityPurge} 周期性
 * 把它从世界里再摘一次（幂等，直到进程结束）。
 *
 * <p>落盘：`/storage/emulated/0/FCL/terminalbane-hardban.txt`，重启后仍然生效。
 */
public final class HardBan {

    private static final Map<java.util.UUID, String> BANNED =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, String>();
    /**
     * 【修1102】封杀到期时刻（墙钟 ms）。
     * <p><b>病根（12-03 22:17 局）</b>：旧的「永久封杀」**没有到期概念**，而且落盘重启后仍然生效。
     * 很多 MCreator 模组的 BOSS 用**固定 UUID** 生成（祭坛/结构定点刷新）⇒ 一旦被封杀，
     * 玩家**再也召唤不出来**（日志里同一个 UUID bf7b1e13-… 被拒 53 次，重启也不会好）。
     * <p>现在改成「限时封杀」：{@link #BAN_TTL_MS} 到期自动解封；落盘行首的写入时刻
     * 用来在重启后继续倒计时（旧档没有该列 ⇒ 视为立即过期，不再永久锁死）。
     */
    private static final Map<java.util.UUID, Long> UNTIL =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();
    /** 封杀时限：10 分钟。够压住"复活型"的连续重生，又不至于让定点 BOSS 永远出不来。 */
    private static final long BAN_TTL_MS = 10L * 60L * 1000L;
    private static final String FILE = "/storage/emulated/0/FCL/terminalbane-hardban.txt";
    private static final java.util.concurrent.atomic.AtomicLong ADDED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong ENFORCED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile boolean loaded = false;
    /** 【20261223-6】enforce 节流：旧实现每 tick 对每个被封实体做全套 StoragePurger.purge；
     *  实测 第30段(HardBan.enforce) 单段 21888ms（22 秒 tick）。现在 ≤5 次/秒 + 8ms 预算 + 每目标 1s 一次重摘。 */
    private static volatile long LAST_ENFORCE_MS = 0L;
    private static final Map<java.util.UUID, Long> ENFORCE_AT =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();

    private HardBan() {
    }

    /**
     * 【修1285】掉落物、经验球、自家实体（TerminalBolt/SwordWarden）不做永久/空间封杀：
     * 旧版剑扇形判定把它们当对手处决后，会写 UUID 封杀 + 30 分钟空间封杀点，
     * 导致该位置新掉落的物品/自家闪电后续被插入闸拒绝。
     */
    private static boolean technicalNonTarget(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            if (e instanceof net.minecraft.world.entity.item.ItemEntity
                    || e instanceof net.minecraft.world.entity.ExperienceOrb) {
                return true;
            }
            return ClassOrigin.isSelfClass(e.getClass());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【20261225】取一个**稳定**的 UUID：连续两次 {@code getUUID()} 必须相同。
     * <p>真终端这类 getId()/getUUID() 每次调用都随机的目标，若照旧写名单，只会把随机 UUID 灌进
     * {@link #BANNED} 并落盘（既封不到任何东西，又污染名单/IdentityGraph）。不稳定时返回 null，
     * 调用方改记“类型 + 空间点”（HardBanSpot 按类+位置，不依赖 UUID）。
     */
    private static java.util.UUID stableUuid(Entity e) {
        try {
            java.util.UUID a = e.getUUID();
            java.util.UUID b = e.getUUID();
            if (a == null || b == null || !a.equals(b)) {
                return null;
            }
            return a;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 记一个"会复活"的目标：UUID 永久封杀 + 落盘。 */
    public static void add(Entity e, String why) {
        try {
            if (e == null || technicalNonTarget(e)) {
                return;
            }
            // 【2026-12-16】真玩家 UUID 绝不进永久封杀（半幽灵/回访补摘等路径都不能碰真人）。
            if (BaneCore.isRealPlayer(e)) {
                return;
            }
            // 【2026-12-13】自伤会话内不能把持有者自己写进永久封杀：
            //   日志实证「回访=复活（还在世界且没被移除）」会封自己 UUID 并落盘，
            //   关掉死亡物品后仍被周期摘除。
            if (SelfKillPass.active(e)) {
                return;
            }
            // 【修993】遭遇战闸：开关打开后，非战斗态不允许"永久封杀"这类重手
            if (!com.terminalbane.core.Encounter.heavyAllowed()) {
                return;
            }
            String label = e.getClass().getName() + "｜" + e.getName().getString();
            // 【20261225】UUID 不稳定（每次 getUUID 随机）的目标：不写 UUID 名单/落盘（否则全是垃圾键），
            //   只记空间点（同类+位置，换 UUID 仍可命中）并留一条诊断。正常实体的封杀语义不变。
            java.util.UUID uuid = stableUuid(e);
            if (uuid == null) {
                try {
                    addSpot(e, "UUID随机｜" + (why == null ? "-" : why));
                } catch (Throwable ignored) {
                    /* 允许：空间点失败不影响诊断 */
                }
                GuardEvents.reportThrottled("hardBanRandomUuid:" + e.getClass().getName(),
                        "[修902 永久封杀] " + label + " ⇒ getUUID() 每次变化（随机 UUID）⇒ 不写 UUID 名单，只记类型/空间点｜原因=" + why);
                try {
                    ActionLedger.cause("修902 永久封杀(类型/空间)", why, label);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                return;
            }
            if (BANNED.putIfAbsent(uuid, label) != null) {
                // 【修1102】已在案：把到期时刻往后续（重新复活 ⇒ 重新计时），但**不无限延长**
                UNTIL.put(uuid, System.currentTimeMillis() + BAN_TTL_MS);
                return;
            }
            UNTIL.put(uuid, System.currentTimeMillis() + BAN_TTL_MS);
            ADDED.incrementAndGet();
            try (java.io.FileWriter w = new java.io.FileWriter(FILE, true)) {
                w.write(System.currentTimeMillis() + "\t" + uuid + "\t" + label
                        + "\t" + (why == null ? "-" : why) + "\n");
            } catch (Throwable ignored) {
                /* 允许：落盘失败仍内存生效 */
            }
            GuardEvents.reportThrottled("hardBan:" + uuid,
                    "[修902 永久封杀] " + label + " ⇒ 之后所有插入路径一律拒绝并周期摘除｜原因=" + why);
            try {
                ActionLedger.cause("修902 永久封杀", why, label);
            } catch (Throwable ignored) {
                /* 允许 */
            }
        } catch (Throwable t) {
            SilentWatch.note("HardBan.add", t);
        }
    }

    /** 【修906】空间键：dim|x|y|z（取整到 1 格）+ 类名 —— 换 UUID 复活也能命中。 */
    private static final class Spot {
        final String dim;
        final double x;
        final double y;
        final double z;
        final String cls;
        final long untilMs;

        Spot(String dim, double x, double y, double z, String cls, long untilMs) {
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
            this.cls = cls;
            this.untilMs = untilMs;
        }
    }

    private static final java.util.List<Spot> SPOTS =
            new java.util.concurrent.CopyOnWriteArrayList<Spot>();
    private static final java.util.concurrent.atomic.AtomicLong SPOT_HITS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final long SPOT_TTL_MS = 30L * 60L * 1000L;

    /** 记一个空间封杀点（给会换 UUID 复活的类型用）。 */
    public static void addSpot(Entity e, String why) {
        try {
            if (e == null || e.level() == null || technicalNonTarget(e)) {
                return;
            }
            if (!com.terminalbane.core.Encounter.heavyAllowed()) {
                return;
            }
            String dim = String.valueOf(e.level().dimension().location());
            String cls = e.getClass().getName();
            // 【修937】牧场/刷怪塔豁免：附近同类实体 > 3 个 ⇒ 不记空间点（防连带永久封）
            try {
                int same = 0;
                for (Entity o : e.level().getEntities(e,
                        new net.minecraft.world.phys.AABB(e.getX() - 8, e.getY() - 4, e.getZ() - 8,
                                e.getX() + 8, e.getY() + 4, e.getZ() + 8))) {
                    if (o != e && o.getClass() == e.getClass()) {
                        same++;
                    }
                }
                if (same > 3) {
                    GuardEvents.reportThrottled("spotSkip:" + e.getUUID(),
                            "[修937 空间键豁免] 附近同类 " + same + " 个（牧场/刷怪塔）⇒ 不记空间封杀");
                    return;
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            for (Spot s : SPOTS) {
                if (s.cls.equals(cls) && s.dim.equals(dim)
                        && Math.abs(s.x - e.getX()) < 2.0D
                        && Math.abs(s.y - e.getY()) < 2.0D
                        && Math.abs(s.z - e.getZ()) < 2.0D) {
                    return;   // 已有点
                }
            }
            if (SPOTS.size() > 128) {
                SPOTS.remove(0);
            }
            SPOTS.add(new Spot(dim, e.getX(), e.getY(), e.getZ(), cls,
                    System.currentTimeMillis() + SPOT_TTL_MS));
            GuardEvents.reportThrottled("hardBanSpot:" + cls + (int) e.getX(),
                    "[修906 空间封杀] " + e.getName().getString() + "（" + cls + "）@ "
                            + (int) e.getX() + "," + (int) e.getY() + "," + (int) e.getZ()
                            + " ⇒ 换 UUID 复活也会被拒｜原因=" + why);
        } catch (Throwable t) {
            SilentWatch.note("HardBan.addSpot", t);
        }
    }

    /**
     * 【修924】只进内存、**不落盘**的封杀（给"可能是误判"的场景用，例如插入风暴）。
     * 重启即失效，避免把正常实体永久封在外面。
     */
    public static void addTransient(Entity e, String why) {
        try {
            if (e == null || technicalNonTarget(e)) {
                return;
            }
            // 【20261225】随机 UUID 目标不写 UUID 临时名单（垃圾键、且会污染 IdentityGraph 规范表）。
            java.util.UUID rawT = stableUuid(e);
            if (rawT == null) {
                GuardEvents.reportThrottled("hardBanTransientRandomUuid:" + e.getClass().getName(),
                        "[修924 临时封杀] " + e.getClass().getName() + " ⇒ getUUID() 每次变化（随机 UUID）⇒ 跳过 UUID 临时封杀｜" + why);
                return;
            }
            java.util.UUID tid = com.terminalbane.core.Identity.canonical(rawT);
            BANNED.put(tid, "transient:" + why);
            // 【修1102】临时封杀同样要写到期表：hit() 对 UNTIL 缺失的条目按"已过期"解封，
            //   不写 ⇒ 修924 的插入风暴临时封杀会被下一次 hit() 立刻作废。
            UNTIL.put(tid, System.currentTimeMillis() + BAN_TTL_MS);
            GuardEvents.reportThrottled("hardBanTransient:" + e.getUUID(),
                    "[修924 临时封杀] " + e.getName().getString() + "｜" + why + "（仅本局，不落盘）");
        } catch (Throwable t) {
            SilentWatch.note("HardBan.addTransient", t);
        }
    }

    /** 这个实体是否在封杀名单：UUID 精确命中，或"同维度 + 2 格内 + 同类名"命中。 */
    public static boolean hit(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            loadOnce();
            // 【20261225】UUID 随机的目标不做 UUID 名单/IdentityGraph 查询（每次都是新垃圾键），
            //   直接落到下面的空间点判据（同类+位置）。正常实体路径不变。
            java.util.UUID rawId = stableUuid(e);
            java.util.UUID id = rawId == null ? null : com.terminalbane.core.Identity.canonical(rawId);
            if (id != null && !BANNED.containsKey(id)) {
                id = rawId;
            }
            if (id != null && BANNED.containsKey(id)) {
                // 【修1102】到期即解封：旧实现"永久封杀 + 落盘"⇒ 固定 UUID 的定点 BOSS 永远放不出来
                Long until = UNTIL.get(id);
                if (until == null || until.longValue() <= System.currentTimeMillis()) {
                    BANNED.remove(id);
                    UNTIL.remove(id);
                } else {
                    return true;
                }
            }
            if (SPOTS.isEmpty() || e.level() == null) {
                return false;
            }
            String dim = String.valueOf(e.level().dimension().location());
            String cls = e.getClass().getName();
            long now = System.currentTimeMillis();
            for (Spot s : SPOTS) {
                if (s.untilMs < now) {
                    SPOTS.remove(s);
                    continue;
                }
                if (!s.cls.equals(cls) || !s.dim.equals(dim)) {
                    continue;
                }
                if (Math.abs(s.x - e.getX()) < 2.0D && Math.abs(s.y - e.getY()) < 2.0D
                        && Math.abs(s.z - e.getZ()) < 2.0D) {
                    SPOT_HITS.incrementAndGet();
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("HardBan.hit", t);
        }
        return false;
    }

    /** 自证行里的空间封杀计数。 */
    public static String spotLine() {
        return "空间点=" + SPOTS.size() + "/命中" + SPOT_HITS.get();
    }

    /** 由 EntityPurge 周期驱动：把封杀目标从世界里再摘一次（幂等）。 */
    public static void enforce(net.minecraft.server.MinecraftServer server) {
        try {
            if (server == null) {
                return;
            }
            // 【修1027 · P2-5】先 loadOnce 再判空：旧顺序在重启后"没人撞过"时 BANNED 为空 ⇒ 落盘的封杀
            //   周期摘除永远空转（11-27 P2-4 未闭环）。
            loadOnce();
            if (BANNED.isEmpty()) {
                return;
            }
            // 【20261223-6】限频 + 硬预算：旧实现每 tick 对每个被封实体做全套 StoragePurger.purge，
            //   实测 第30段(HardBan.enforce) 单段 21888ms（22 秒 tick）。现在 ≤5 次/秒 + 8ms 预算 + 每目标 1s 一次重摘。
            long nowEnf = TrustedClock.monoMillis();
            if (nowEnf - LAST_ENFORCE_MS < 200L) {
                return;
            }
            LAST_ENFORCE_MS = nowEnf;
            if (ENFORCE_AT.size() > 512) {
                ENFORCE_AT.clear();
            }
            long nowWall = System.currentTimeMillis();
            TimeBudget.beginScope(8);
            int processed = 0;
            try {
                outer:
                for (net.minecraft.server.level.ServerLevel lv : server.getAllLevels()) {
                    for (net.minecraft.world.entity.Entity e : StoragePurger.copyAll(lv.getAllEntities())) {
                        if (processed >= 4 || TimeBudget.scopeExpired()) {
                            TimeBudget.trip("HardBan.enforce");
                            break outer;
                        }
                        if (e == null) {
                            continue;
                        }
                        java.util.UUID id1102 = e.getUUID();
                        if (!BANNED.containsKey(id1102)) {
                            continue;
                        }
                        // 【修1102】到期不再摘除（否则玩家刚召唤出来的定点 BOSS 会被周期清理再删一次）
                        Long until1102 = UNTIL.get(id1102);
                        if (until1102 == null || until1102.longValue() <= nowWall) {
                            BANNED.remove(id1102);
                            UNTIL.remove(id1102);
                            continue;
                        }
                        Long lastAt = ENFORCE_AT.get(id1102);
                        if (lastAt != null && nowEnf - lastAt.longValue() < 1000L) {
                            continue;   // 同一目标 1 秒内不重复全套重摘
                        }
                        ENFORCE_AT.put(id1102, Long.valueOf(nowEnf));
                        processed++;
                        try {
                            e.setRemoved(net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                            StoragePurger.purge(lv, e);
                            ENFORCED.incrementAndGet();
                        } catch (Throwable ignored) {
                            /* 允许：单个失败不影响其它 */
                        }
                    }
                }
            } finally {
                TimeBudget.endScope();
            }
        } catch (Throwable t) {
            SilentWatch.note("HardBan.enforce", t);
        }
    }

    private static void loadOnce() {
        if (loaded) {
            return;
        }
        loaded = true;
        try {
            java.io.File f = new java.io.File(FILE);
            if (!f.isFile()) {
                return;
            }
            for (String ln : java.nio.file.Files.readAllLines(f.toPath())) {
                if (ln == null || ln.isEmpty()) {
                    continue;
                }
                String[] parts = ln.split("\t");
                if (parts.length >= 3) {
                    try {
                        // 【修1102】行首是写入时刻（墙钟 ms）⇒ 重启后继续倒计时；已过期的不再装载。
                        //   旧档同样是这个格式；几天前写的条目在这里直接过期 ⇒ 定点 BOSS 解封。
                        long writtenAt = Long.parseLong(parts[0].trim());
                        long until1102 = writtenAt + BAN_TTL_MS;
                        if (until1102 <= System.currentTimeMillis()) {
                            continue;
                        }
                        java.util.UUID id1102 = java.util.UUID.fromString(parts[1]);
                        BANNED.put(id1102, parts[2]);
                        UNTIL.put(id1102, Long.valueOf(until1102));
                    } catch (Throwable ignored) {
                        /* 允许：坏行跳过 */
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 【修903】清空封杀名单（APK「清黑名单」按钮用）。@return 清掉的条数 */
    public static int clear() {
        int n = BANNED.size();
        // 【修984b】★空间点必须一起清★：修906 起 addSpot 会按「维度+1格坐标+类名」记 30 分钟封杀点，
        //   而旧 clear() 只清 UUID 名单 ⇒ 用户按了「清黑名单」后，同一坐标的同类目标仍然放不出来
        //   （与修623「猪永远放不出来」同一类自伤）。现在两本账一起清，并把数字报出来。
        int spots = SPOTS.size();
        try {
            BANNED.clear();
            UNTIL.clear();   // 【修1102】到期表跟着一起清（否则残留的 UNTIL 会让新条目提前解封/错判）
            SPOTS.clear();
            new java.io.File(FILE).delete();
        } catch (Throwable ignored) {
            /* 允许 */
        }
        if (n > 0 || spots > 0) {
            GuardEvents.reportThrottled("hardBanClear903",
                    "[修903 清黑名单] 已清空：UUID " + n + " 条 ＋ 空间点 " + spots + " 个");
        }
        return n;
    }

    /** 【2026-12-13】只清某个 UUID 的误封（自伤测试关掉物品时调用）。 */
    public static int clearUuid(java.util.UUID id) {
        if (id == null) {
            return 0;
        }
        int n = 0;
        try {
            if (BANNED.remove(id) != null) {
                n++;
            }
            UNTIL.remove(id);
            // 空间点按坐标+类名记，无法只按 UUID 精确清；本处的 UUID 账先清掉即可。
        } catch (Throwable t) {
            SilentWatch.note("HardBan.clearUuid", t);
        }
        return n;
    }

    /** 【修984b】只清空间封杀点（按钮可选：UUID 名单要留、场地要解锁时用）。 */
    public static int clearSpots() {
        int spots = SPOTS.size();
        try {
            SPOTS.clear();
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return spots;
    }

    /** 【修984b】当前空间点数量（自证行/现场按钮用）。 */
    public static int spotSize() {
        return SPOTS.size();
    }

    public static int size() {
        loadOnce();
        // 【修1102】顺带清掉已到期的条目：回显里的数字必须是"当前还封着几条"
        try {
            long now = System.currentTimeMillis();
            for (java.util.Map.Entry<java.util.UUID, Long> en : UNTIL.entrySet()) {
                Long u = en.getValue();
                if (u == null || u.longValue() <= now) {
                    BANNED.remove(en.getKey());
                    UNTIL.remove(en.getKey());
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return BANNED.size();
    }

    public static String line() {
        return "限时封杀=" + size() + "/新增" + ADDED.get() + "/摘除" + ENFORCED.get()
                + "（TTL " + (BAN_TTL_MS / 60000L) + "分钟）";
    }
}
