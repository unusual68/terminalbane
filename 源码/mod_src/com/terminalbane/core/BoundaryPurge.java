package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【接手轮 · 2026-10-17】反「幻想境界(FantasyBoundary)」· **两条破法**。
 *
 * <p><b>为什么要有这个类</b>：{@code 源码/README_mod.md} 的"对八云紫破法"表里写了三条路，但**源码里只有第②条**：
 * <ol>
 *   <li><b>整体换容器</b>（本类 {@link #swapContainers}）——文档原话："不调 remove，直接把容器整体换掉"；</li>
 *   <li>字段直写（**已有**：{@code Suppressor.forceRemovedReason}：绕过被接管的 setRemoved/remove，直写 removalReason）；</li>
 *   <li><b>先关守护线程开关</b>（本类 {@link #killGuardianThreads}）——文档原话：
 *       "先关开关再动表：GuardianThreadManager.activated / clientActivated 置 false + interrupt 线程
 *        + 清 YukariList.YUKARI_BACKUP"。</li>
 * </ol>
 * 2026-10-17 实机：我们对着八云紫打了 4 剑、跑了「总攻/类型连坐/隔离档案/半幽灵收尾」，它仍然站着 ——
 * 因为①③两条**在代码里不存在**（`BoundaryPurge` 当时只出现在文档里），而对手的代理容器与守护线程
 * 会把状态一次次重建回来。
 *
 * <p><b>他们的实现（我从其 jar 里实测出来的，不是猜的）</b>：
 * <ul>
 *   <li>代理容器是**继承并覆盖**（不是包装）：{@code ProxyInt2ObjectMap extends Int2ObjectOpenHashMap}、
 *       {@code ProxyClassInstanceMultiMap extends ClassInstanceMultiMap} ⇒ **没有委托字段可解包**，
 *       所以只能整体换掉（这正是文档给出该解法的原因）；</li>
 *   <li>代理类都在 {@code net.minecraft.FantasyBoundary.util.proxy.*}（9 个）；</li>
 *   <li>守护线程开关：{@code GuardianThreadManager} 的静态 {@code AtomicBoolean}
 *       {@code activated / clientActivated / isResurrecting / clientResurrecting}；其线程名含 {@code Yukari-Guardian}；</li>
 *   <li>复活备份表：{@code YukariList.YUKARI_BACKUP}（{@code ConcurrentHashMap<UUID, YukariBackup>}）。</li>
 * </ul>
 *
 * <p><b>顺序极其重要</b>：必须**先**关开关、再动表（否则他们每 50ms 把实体重建回来）。
 * 本类把这一点固化成契约：{@code AssaultKit} 里先 {@code killGuardianThreads()} 再 {@code swapContainers()}
 * （顺序由闸门 S42c 看守）。
 *
 * <p><b>工程约束</b>：每个动作都有开关（{@code boundaryPurge} / {@code boundaryGuardianOff} /
 * {@code boundarySwapContainers} / {@code boundaryClearBackup}）；每次都得计数 + 写台账；反射全部 fail-soft
 * （失败只记账，绝不让游戏崩）。逃生闸：把 {@code boundaryPurge} 写 false 即可整层关闭。
 */
public final class BoundaryPurge {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger("TerminalBane-Boundary");

    private BoundaryPurge() {
    }

    // ── 实测常量（来自对手 jar，改版本时这里的"类名/线程名"可能变，所以判据全部 fail-soft）──
    /** 对手守护线程管理器（静态开关所在类）。 */
    private static final String GUARDIAN = "net.minecraft.FantasyBoundary.util.GuardianThreadManager";
    /** 对手复活备份表。 */
    private static final String YUKARI_LIST = "net.minecraft.FantasyBoundary.util.YukariList";

    // ── 计数（自证用）──
    public static final AtomicLong GUARDIAN_OFF = new AtomicLong();
    public static final AtomicLong THREADS_HIT = new AtomicLong();
    public static final AtomicLong BACKUP_CLEARED = new AtomicLong();
    public static final AtomicLong CONTAINERS_SWAPPED = new AtomicLong();
    public static final AtomicLong ENTRIES_DROPPED = new AtomicLong();
    /** **见到**过多少个对手代理容器（即使换不动也计数 ⇒ 判断我们的下钻有没有摸到它们）。 */
    public static final AtomicLong PROXIES_SEEN = new AtomicLong();

    /** 一行自证（挂到自检/总攻播报里）。 */
    public static String line() {
        return "反境界·开关关" + GUARDIAN_OFF.get() + "/掐线程" + THREADS_HIT.get()
                + "/清备份" + BACKUP_CLEARED.get() + "/换容器" + CONTAINERS_SWAPPED.get()
                + "/剔条目" + ENTRIES_DROPPED.get();
    }

    // ------------------------------------------------------------------ 纯判据（可离线测试）

    /** 是不是对手的代理容器（**委派给纯判据类**：这样离线单测测的就是生产代码本身）。 */
    static boolean isTheirProxy(String className) {
        return BoundaryNames.isTheirProxy(className);
    }

    /** 是不是对手的守护线程（同上，委派）。 */
    static boolean isGuardianThreadName(String name) {
        return BoundaryNames.isGuardianThreadName(name);
    }

    // ------------------------------------------------------------------ 破法③：先关开关

    /**
     * 关掉对手的守护线程开关 + 掐它的线程 + 清复活备份表。
     *
     * <p>**必须排在换容器之前**（文档原话"先关开关再动表"）：否则我们清完表，它的守护线程 50ms 后又建回来。
     */
    public static void killGuardianThreads() {
        try {
            if (!BaneConfig.boundaryPurge || BaneConfig.safeMode || BaneConfig.labMode) {
                return;
            }
            if (BaneConfig.boundaryGuardianOff) {
                switchOff();
                interruptThreads();   // 【审查 P2-7】interrupt 也归这个开关管（原来无条件执行 ⇒ "关=不做"不成立）
            }
            if (BaneConfig.boundaryClearBackup) {
                clearBackup();
            }
        } catch (Throwable t) {
            SilentWatch.count("BoundaryPurge-kill", t);
        }
    }

    /** 把对手守护线程管理器的 4 个静态开关置 false（反射，按字段名；失败即下次再来）。 */
    private static void switchOff() {
        try {
            Class<?> c = classOrNull(GUARDIAN, TARGET_LOADER);
            if (c == null) {
                return;
            }
            int n = 0;
            for (String fn : new String[]{"activated", "clientActivated", "isResurrecting", "clientResurrecting"}) {
                try {
                    Field f = c.getDeclaredField(fn);
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v instanceof java.util.concurrent.atomic.AtomicBoolean ab) {
                        if (ab.getAndSet(false)) {
                            n++;
                        }
                    }
                } catch (Throwable ignored) {
                    /* 允许：单字段失败不影响其余；有计数兜底（SilentWatch 在更外层） */
                }
            }
            if (n > 0) {
                GUARDIAN_OFF.addAndGet(n);
                ActionLedger.record("boundaryGuardianOff",
                        "已关掉对手守护线程开关 " + n + " 个（GuardianThreadManager）");
                LOG.info("[TerminalBane] [反境界] 已关掉对手守护线程开关 {} 个", n);
            }
        } catch (Throwable t) {
            SilentWatch.count("BoundaryPurge-off", t);
        }
    }

    /** 线程列表缓存（【审查 P1-1】不再用 `getAllStackTraces()`：那会 dump **全部线程的栈**，
     *  而本方法被剑命中（150ms 冷却）与看门狗（5s，服务端 tick）调用 ⇒ 实测是卡顿风险）。 */
    private static final java.util.concurrent.atomic.AtomicLong THREADS_AT =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static final long THREADS_TTL_MS = 10_000L;
    private static volatile Thread[] THREADS_CACHE = new Thread[0];

    /** 取全部线程（**不取栈**；10 秒缓存）。 */
    private static Thread[] threadsCached() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - THREADS_AT.get() < THREADS_TTL_MS) {
                return THREADS_CACHE;
            }
            THREADS_AT.set(now);   // ★先推进★：即使下面抛异常也不会每次重算
            ThreadGroup root = Thread.currentThread().getThreadGroup();
            while (root != null && root.getParent() != null) {
                root = root.getParent();
            }
            if (root == null) {
                return THREADS_CACHE;
            }
            Thread[] arr = new Thread[Math.max(16, root.activeCount() * 2 + 8)];
            int n = root.enumerate(arr, true);
            Thread[] out = new Thread[n];
            System.arraycopy(arr, 0, out, 0, n);
            THREADS_CACHE = out;
            return out;
        } catch (Throwable t) {
            SilentWatch.count("BoundaryPurge-thr", t);
            return THREADS_CACHE;
        }
    }

    /** 掐掉名字带 `Yukari-Guardian` 的线程（interrupt；**不用已废弃的 stop**）。 */
    private static void interruptThreads() {
        try {
            Thread[] all = threadsCached();
            if (all == null || all.length == 0) {
                return;
            }
            int n = 0;
            for (Thread th : all) {
                try {
                    if (th == null || !th.isAlive() || !isGuardianThreadName(th.getName())) {
                        continue;
                    }
                    th.interrupt();
                    n++;
                } catch (Throwable ignored) {
                    /* 允许：单个线程失败不影响其余 */
                }
            }
            if (n > 0) {
                THREADS_HIT.addAndGet(n);
                ActionLedger.record("boundaryThreads", "已 interrupt 对手守护线程 " + n + " 个");
                LOG.info("[TerminalBane] [反境界] 已 interrupt 对手守护线程 {} 个", n);
            }
        } catch (Throwable t) {
            SilentWatch.count("BoundaryPurge-thr", t);
        }
    }

    /** 清空 {@code YukariList.YUKARI_BACKUP}（它就靠这张表把我们删掉的实体重建回来）。 */
    private static void clearBackup() {
        try {
            Class<?> c = classOrNull(YUKARI_LIST, TARGET_LOADER);
            if (c == null) {
                return;
            }
            Field f = null;
            for (String fn : new String[]{"YUKARI_BACKUP", "f_1", "backup"}) {
                try {
                    f = c.getDeclaredField(fn);
                    f.setAccessible(true);
                    break;
                } catch (Throwable ignored) {
                    /* 允许：换下一个候选字段名 */
                }
            }
            if (f == null) {
                return;
            }
            Object v = f.get(null);
            if (v instanceof Map<?, ?> m) {
                int was = m.size();
                if (was > 0) {
                    m.clear();
                    BACKUP_CLEARED.incrementAndGet();
                    ActionLedger.record("boundaryBackup", "已清对手复活备份表 " + was + " 条");
                    LOG.info("[TerminalBane] [反境界] 已清对手复活备份表 {} 条", was);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("BoundaryPurge-bak", t);
        }
    }

    // ------------------------------------------------------------------ 组合动作（顺序契约内置）

    /**
     * 对**一个**他们(幻想境界)的目标做完两条破法 —— 顺序**内置**，调用方不可能写错。
     *
     * <p>为什么要有这个组合入口：2026-10-17 那局把两条破法**只挂在「总攻」链**上，而那条链那局
     * **一次都没触发**（`【总攻】` 出现 0 次）⇒ 两条破法全程空转、八云紫照旧站着。
     * 现在挂到"必定会走"的两处（剑命中 / 周期看门狗），并且顺序在这个方法里定死：
     * **先关他们的守护线程开关，再换容器**（先清表等于白清）。
     */
    public static void dismantle(Entity target) {
        if (!BaneConfig.boundaryPurge || BaneConfig.safeMode || BaneConfig.labMode || target == null) {
            return;
        }
        try {
            TARGET_LOADER = target.getClass().getClassLoader();   // 【P2-1】后续取他们的类优先用它
        } catch (Throwable ignored) {
            /* 允许：拿不到 loader 就走 context CL 兜底 */
        }
        try {
            killGuardianThreads();
        } catch (Throwable t) {
            SilentWatch.count("BoundaryPurge-dismantle", t);
        }
        try {
            swapContainers(target);
        } catch (Throwable t) {
            SilentWatch.count("BoundaryPurge-dismantle", t);
        }
        try {
            GuardEvents.reportThrottled("boundary-dismantle:" + target.getClass().getName(),
                    "【反境界】" + line());
        } catch (Throwable t) {
            SilentWatch.count("BoundaryPurge-dismantle", t);
        }
    }

    /** 【审查 P2-1】最近一次目标实体的 loader（取他们的类时优先用它）。 */
    private static volatile ClassLoader TARGET_LOADER;

    /** 看门狗节流（**无论有没有命中都要推进**，否则每 tick 扫全表）。 */
    /** 【审查 P1-4】**按维度**节流（原来全局共用 ⇒ 非首个维度永远被早退，看门狗形同虚设）。 */
    private static final java.util.Map<String, Long> LAST_WATCH = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final long WATCH_MS = 5000L;

    /**
     * 周期看门狗：世界里只要有他们的实体，就直接拆他们的支柱（**不依赖任何攻击路径/是否命中**）。
     *
     * <p>这就是上面那次教训的正面解法：人可能没打中、总攻可能没触发、判据可能没归类，
     * 但只要"他们的实体在世界里"，支柱就该被拆。
     */
    public static void watchdog(net.minecraft.server.level.ServerLevel level) {
        try {
            if (!BaneConfig.boundaryPurge || BaneConfig.safeMode || BaneConfig.labMode || level == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            String lvKey = level.dimension().location().toString();
            Long lastLv = LAST_WATCH.get(lvKey);
            if (lastLv != null && now - lastLv.longValue() < WATCH_MS) {
                return;
            }
            LAST_WATCH.put(lvKey, Long.valueOf(now));   // ★先推进节流★：即使下面抛异常也不会变成每 tick 扫
            Entity hit = null;
            for (Entity e : StoragePurger.copyAll(level.getEntities().getAll())) {
                if (e != null && BoundaryNames.isTheirClass(e.getClass().getName())
                        && !BaneCore.isRealPlayer(e)) {
                    hit = e;
                    break;
                }
            }
            if (hit != null) {
                dismantle(hit);
            }
        } catch (Throwable t) {
            SilentWatch.count("BoundaryPurge-watch", t);
        }
    }

    // ------------------------------------------------------------------ 破法①：整体换容器

    /**
     * 把目标所在存档里、被对手**代理容器**顶替掉的实体表整体换成裸容器，并在复制时**剔除目标**。
     *
     * <p>为什么不能调 {@code remove}：他们的代理类**覆盖了 remove/clear**（实测继承自原版容器并重写），
     * 调了等于没调（日志里那句 {@code ProxyClassInstanceMultiMap 已阻止 …被 remove 移除} 就是它）。
     * 所以只能"把容器换掉，让目标在新容器里根本不存在"。
     *
     * @return 换掉的容器个数
     */
    public static int swapContainers(Entity target) {
        try {
            // 【审查 P0-1 硬前置】只对**学到的对手类**换容器，且**必须已确认清空备份表**
            //   （否则对手每 tick 的 restoreProxy 会把实体表重建成"只含八云紫" ⇒ 其它实体永久丢失）。
            if (!BaneConfig.boundaryPurge || !BaneConfig.boundarySwapContainers
                    || BaneConfig.safeMode || BaneConfig.labMode || target == null) {
                return 0;
            }
            if (!BoundaryNames.isTheirClass(target.getClass().getName())) {
                return 0;
            }
            if (BACKUP_CLEARED.get() <= 0L) {
                ActionLedger.record("boundarySwapRefused",
                        "拒绝换容器：备份表尚未确认清空（防对手 restoreProxy 重建整表⇒其它实体丢失）");
                return 0;
            }
            Object root = null;
            try {
                root = target.level();
            } catch (Throwable ignored) {
                /* 允许：拿不到 level 就没法换容器（不抛出去） */
            }
            if (root == null) {
                return 0;
            }
            int swapped = 0;
            int dropped = 0;
            ArrayDeque<Object> queue = new ArrayDeque<Object>();
            IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<Object, Boolean>();
            queue.add(root);
            seen.put(root, Boolean.TRUE);
            int visited = 0;
            while (!queue.isEmpty() && visited < 2000) {   // 【接手轮】800→2000：要能走到 EntitySectionStorage 那么深
                Object o = queue.poll();
                visited++;
                for (Field f : fieldsOf(o.getClass())) {
                    // 【安全】只看实例字段：静态表由 sweepForeignRegs 那条路负责（否则会摸遍整个 JVM）
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(o);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    if (v == null) {
                        continue;
                    }
                    if (isTheirProxy(v.getClass().getName())) {
                        PROXIES_SEEN.incrementAndGet();   // 见到了（哪怕换不动）——诊断用
                        Object bare = bareCopy(v, target);
                        if (bare != null) {
                            try {
                                f.set(o, bare);
                                swapped++;
                                dropped += droppedCount(v, target);
                            } catch (Throwable ignored) {
                                /* 允许：换不动（final/类型不符）就跳过 */
                            }
                        }
                        continue;
                    }
                    if (walkable(v) && !seen.containsKey(v)) {
                        seen.put(v, Boolean.TRUE);
                        queue.add(v);
                    }
                }
            }
            if (swapped > 0) {
                CONTAINERS_SWAPPED.addAndGet(swapped);
                ENTRIES_DROPPED.addAndGet(dropped);
                ActionLedger.record("boundarySwap", "已把 " + swapped + " 个对手代理容器换成裸容器（剔除条目 "
                        + dropped + "）｜目标=" + target.getClass().getName());
                LOG.info("[TerminalBane] [反境界] 已换掉 {} 个代理容器（剔除条目 {}）", swapped, dropped);
            }
            return swapped;
        } catch (Throwable t) {
            SilentWatch.count("BoundaryPurge-swap", t);
            return 0;
        }
    }

    /** 造一个"裸"同类容器：类型按**原容器的接口**决定（fastutil 索引表 / 原版多映射 / Map / Set / List），内容剔除目标。 */
    private static Object bareCopy(Object src, Entity target) {
        try {
            // ① fastutil 索引表（他们的 ProxyInt2ObjectMap 就是这一类；它**不是** java.util.Map，必须单独认）
            if (src instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> im) {
                it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Object> fresh =
                        new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Object>();
                for (it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?> e : im.int2ObjectEntrySet()) {
                    // ★按 id 剔★：这张表的**值可能是 TrackedEntity 之类包装**（实测他们的
                    //   ProxyInt2ObjectMapForTrackedEntity 就是这种），instanceof Entity 判不到 ⇒
                    //   目标会被**复制进新容器** ⇒ `/say @e` 又能搜到它（实机 2026-10-17 反馈）。
                    //   键就是实体 id，按 id 剔不依赖值的类型。
                    if (e.getIntKey() == target.getId()) {
                        continue;
                    }
                    if (!sameTarget(e.getValue(), target)) {
                        fresh.put(e.getIntKey(), e.getValue());
                    }
                }
                return fresh;
            }
            // ② 原版多映射（ProxyClassInstanceMultiMap 继承它）；泛型由 base 决定 ⇒ 刻意用裸类型重建
            if (src instanceof net.minecraft.util.ClassInstanceMultiMap<?> cmm) {
                Class<?> base = baseClassOf(cmm);
                if (base == null) {
                    return null;
                }
                net.minecraft.util.ClassInstanceMultiMap fresh =
                        new net.minecraft.util.ClassInstanceMultiMap(base);
                Collection<?> inst = allInstances(cmm);
                if (inst == null) {
                    return null;   // 【审查 P1-3】读不到实例 ⇒ 放弃交换
                }
                for (Object e : inst) {
                    if (!sameTarget(e, target)) {
                        fresh.add(e);
                    }
                }
                return fresh;
            }
            // ③ 普通 Map
            if (src instanceof Map<?, ?> m) {
                Map<Object, Object> fresh = new ConcurrentHashMap<Object, Object>();
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getKey() instanceof Integer ik && ik.intValue() == target.getId()) {
                        continue;   // 键就是实体 id（同上：不依赖值的类型）
                    }
                    if (sameTarget(e.getValue(), target) || sameTarget(e.getKey(), target)) {
                        continue;
                    }
                    fresh.put(e.getKey(), e.getValue());
                }
                return fresh;
            }
            // ④ Set（knownUuids / seenBy）
            if (src instanceof Set<?> s) {
                Set<Object> fresh = ConcurrentHashMap.newKeySet();
                for (Object e : s) {
                    if (!sameTarget(e, target)) {
                        fresh.add(e);
                    }
                }
                return fresh;
            }
            // ⑤ List（allInstances）
            if (src instanceof List<?> l) {
                List<Object> fresh = new java.util.concurrent.CopyOnWriteArrayList<Object>();
                for (Object e : l) {
                    if (!sameTarget(e, target)) {
                        fresh.add(e);
                    }
                }
                return fresh;
            }
        } catch (Throwable t) {
            SilentWatch.count("BoundaryPurge-bare", t);
        }
        return null;
    }

    /** 目标剔除判据：**身份相同**，或「都有 UUID 且相等」（代理容器里存的是实体本身或它的 UUID）。 */
    private static boolean sameTarget(Object v, Entity target) {
        if (v == null || target == null) {
            return false;
        }
        if (v == target) {
            return true;
        }
        try {
            if (v instanceof Entity e) {
                return e.getUUID() != null && e.getUUID().equals(target.getUUID());
            }
            if (v instanceof java.util.UUID u) {
                return u.equals(target.getUUID());
            }
        } catch (Throwable ignored) {
            /* 允许：取 UUID 失败（实体已被移除）⇒ 只按身份判 */
        }
        return false;
    }

    /** 累计剔掉的条目数（只用于自证）。 */
    private static int droppedCount(Object src, Entity target) {
        int n = 0;
        try {
            if (src instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (sameTarget(e.getValue(), target) || sameTarget(e.getKey(), target)) {
                        n++;
                    }
                }
            } else if (src instanceof Collection<?> c) {
                for (Object e : c) {
                    if (sameTarget(e, target)) {
                        n++;
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：只影响自证数字 */
        }
        return n;
    }

    /** 取 ClassInstanceMultiMap 的「基础类」（javap 实测字段名 f_13528_；旧名 key 作兜底）。 */
    private static Class<?> baseClassOf(Object cmm) {
        // 【审查 P1-3】必须**遍历父类**：字段在 ClassInstanceMultiMap 上，他们的 Proxy 子类只声明静态缓存
        //   （原来 getDeclaredField 对代理子类永远 null ⇒ 这条分支是死代码）。
        Class<?> k = cmm.getClass();
        int depth = 0;
        while (k != null && k != Object.class && depth < 6) {
            for (String fn : new String[]{"f_13528_", "key"}) {
                try {
                    Field f = k.getDeclaredField(fn);
                    f.setAccessible(true);
                    Object v = f.get(cmm);
                    if (v instanceof Class<?>) {
                        return (Class<?>) v;
                    }
                } catch (Throwable ignored) {
                    /* 允许：换下一个候选字段名/父类 */
                }
            }
            k = k.getSuperclass();
            depth++;
        }
        return null;
    }

    /** 取 ClassInstanceMultiMap 里全部实例（javap 实测方法名 m_13532_；可读名 getAllInstances 作兜底）。 */
    private static Collection<?> allInstances(Object cmm) {
        for (String mn : new String[]{"m_13532_", "getAllInstances"}) {   // javap 实测：m_13532_() = 全部实例
            try {
                java.lang.reflect.Method m = cmm.getClass().getMethod(mn);
                Object v = m.invoke(cmm);
                if (v instanceof Collection<?> c) {
                    return new ArrayList<Object>(c);
                }
            } catch (Throwable ignored) {
                /* 允许：换下一个候选方法名 */
            }
        }
        // 【审查 P1-3】读失败返回 **null**（调用方放弃交换）；绝不返回空列表（否则会拿空 CMM 覆盖、清空整段）
        return null;
    }

    /** 走路边界：只钻原版与服务端/世界相关的对象，以及 fastutil 容器（避免把整个 JVM 摸一遍）。 */
    private static boolean walkable(Object v) {
        try {
            String n = v.getClass().getName();
            if (n.startsWith("java.") || n.startsWith("javax.") || n.startsWith("sun.")) {
                return false;
            }
            return n.startsWith("net.minecraft.") || n.startsWith("it.unimi.dsi.fastutil.")
                    || n.startsWith("net.minecraftforge.");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 类字段（含父类，深度 ≤4）。 */
    private static List<Field> fieldsOf(Class<?> c) {
        List<Field> out = new ArrayList<Field>();
        try {
            Class<?> k = c;
            int depth = 0;
            while (k != null && k != Object.class && depth < 4) {
                for (Field f : k.getDeclaredFields()) {
                    out.add(f);
                }
                k = k.getSuperclass();
                depth++;
            }
        } catch (Throwable ignored) {
            /* 允许：字段读取失败 ⇒ 返回已收集的 */
        }
        return out;
    }

    /** 取对手类（不存在返回 null；**不抛异常**）。
     *  【审查 P2-1】优先用**目标实体自己的 loader**（原来只用 context CL：loader 不同就静默不生效，
     *  且在错误 loader 里 `Class.forName` 有"同包重复定义"的风险）——由 {@link #dismantle} 传入。 */
    private static Class<?> classOrNull(String name, ClassLoader prefer) {
        try {
            if (prefer != null) {
                try {
                    return Class.forName(name, false, prefer);
                } catch (Throwable ignored) {
                    /* 允许：换下一个 loader 再试 */
                }
            }
            ClassLoader cl = null;
            try {
                cl = Thread.currentThread().getContextClassLoader();
            } catch (Throwable ignored) {
                /* 允许：拿不到 context CL 就用默认 */
            }
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
