package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AN · 2026-10-11】**容器结构化枚举**（不再硬编码"从 2 个容器里摘掉"）。
 *
 * <p><b>要治的病</b>：`StoragePurger` 只摘我们**已知**的那几个容器（实体清单 / 分区 / tick 表 / 代理容器），
 * 于是对手只要把实体注册进**我们没见过的容器**（自定义实体表、自己实现的 tick 表、模组维度专用表…）
 * 就能"世界清单里搜不到、但我们的攻击还能打到"。
 *
 * <p><b>做法</b>：反射遍历 {@link Level} 及其父类的**所有字段**（深度 1，上限 200 个），
 * 凡是 {@link Collection} / {@link Map}：把目标实体（按**同一性**或 **UUID**）从里面摘掉；
 * 同时**记录容器类名**——不在已知名单里的就作为「**新容器**」记台账（= 对手新战线的早期信号）。
 *
 * <p>安全：只动"确实装着目标"的容器；不可变容器（unmodifiable/immutable）捕获异常跳过；
 * 不改任何非集合字段。开关 {@code containerSweep}（默认开）。
 */
public final class ContainerSweep {

    public static final AtomicLong SWEPT = new AtomicLong();
    public static final AtomicLong NEW_CONTAINERS = new AtomicLong();
    /** 已知容器类名片段（其余算"新容器"）。 */
    private static final String[] KNOWN = {"EntityLookup", "EntitySection", "ClassInstanceMultiMap",
            "EntityTickList", "PersistentEntitySectionManager", "TransientEntitySectionManager",
            "ChunkMap", "LevelEntityGetterAdapter", "Proxy", "ArrayList", "HashMap", "Int2ObjectOpenHashMap",
            "Object2ObjectOpenHashMap", "Reference2ObjectOpenHashMap", "YukariList", "BoundaryList"};
    private static final int MAX_FIELDS = 200;

    private ContainerSweep() {
    }

    /** 把目标从 Level 的**所有**集合/映射字段里摘掉；返回摘除的容器数。 */
    public static int sweep(Level level, Entity target) {

        // 【修626-CG】只服务端：客户端改的是本地副本（会失步），而且要避免在渲染线程做重活
        if (level != null && level.isClientSide()) { return 0; }
        if (level == null || target == null || !BaneConfig.containerSweep) {
            return 0;
        }
        int n = 0;
        try {
            Class<?> c = level.getClass();
            int fields = 0;
            while (c != null && c != Object.class && fields < MAX_FIELDS) {
                Field[] fs;
                try {
                    fs = c.getDeclaredFields();
                } catch (Throwable t) {
                    break;
                }
                for (int i = 0; i < fs.length && fields < MAX_FIELDS; i++) {
                    Field f = fs[i];
                    fields++;
                    try {
                        Class<?> ft = f.getType();
                        boolean coll = Collection.class.isAssignableFrom(ft);
                        boolean map = Map.class.isAssignableFrom(ft);
                        if (!coll && !map) {
                            continue;
                        }
                        f.setAccessible(true);
                        Object v = f.get(level);
                        if (v == null) {
                            continue;
                        }
                        boolean changed = coll ? purgeCollection((Collection<?>) v, target)
                                : purgeMap((Map<?, ?>) v, target);
                        if (changed) {
                            n++;
                            noteContainer(f.getName(), v.getClass().getName());
                        }
                    } catch (Throwable ignored) {
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        if (n > 0) {
            SWEPT.addAndGet(n);
        }
        return n;
    }

    private static boolean purgeCollection(Collection<?> col, Entity target) {
        try {
            boolean any = false;
            Iterator<?> it = col.iterator();
            while (it.hasNext()) {
                Object o = it.next();
                if (same(o, target)) {
                    try {
                        it.remove();
                        any = true;
                    } catch (Throwable ignored) {
                    }
                }
            }
            return any;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean purgeMap(Map<?, ?> map, Entity target) {
        try {
            boolean any = false;
            try {
                Iterator<? extends Map.Entry<?, ?>> it = map.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<?, ?> e = it.next();
                    if (same(e.getValue(), target)) {
                        try {
                            it.remove();
                            any = true;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return any;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 同一性 或 UUID 相同。 */
    private static boolean same(Object o, Entity target) {
        try {
            if (o == null) {
                return false;
            }
            if (o == target) {
                return true;
            }
            return (o instanceof Entity e) && e.getUUID() != null && e.getUUID().equals(target.getUUID());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 记录这次动的容器；不在已知名单里的算"新容器"。 */
    private static void noteContainer(String field, String cls) {
        try {
            boolean known = false;
            for (int i = 0; i < KNOWN.length; i++) {
                if (cls.contains(KNOWN[i])) {
                    known = true;
                    break;
                }
            }
            if (known) {
                return;
            }
            NEW_CONTAINERS.incrementAndGet();
            ActionLedger.record("containerNew", "发现并清理未知容器：字段=" + field + "｜类=" + cls);
            GuardEvents.reportThrottled("containerNew",
                    "[修626-AN 结构化摘除] 发现**未知容器**（对手的新战线？）：字段 " + field + "｜类 " + cls
                            + " ⇒ 已把目标从中摘掉");
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要。 */
    public static String line() {
        return "结构化摘除=动" + SWEPT.get() + "个容器/新容器" + NEW_CONTAINERS.get() + "个";
    }

    /** 【修626-AP · B】**深层对象图遍历**：从 Level 出发，按"容器样"对象有限深度展开，
     *  把目标从**藏在别的对象里的**集合/映射里也摘掉（治"对手换容器/藏深层"）。
     *
     *  <p>安全：只递归进"名字像容器/管理器/索引"的对象；访问上限 {@link #MAX_NODES}；
     *  同一性去重防环；时间上限 {@link #MAX_MS} 毫秒（超时立刻收工，绝不影响帧）。
     */
    /** 【修626-AS · G】上次深层是否很快（决定这次能不能挖更深）。 */
    private static volatile boolean LAST_DEEP_FAST = false;
    private static final int MAX_NODES = 2000;
    private static final long MAX_MS = 25L;
    /** 【修626-AR · ⑨】节流与配额：同一实体 1 秒最多一次深层遍历；每秒深层总耗时上限（防"堆数量换帧数"）。 */
    private static final long DEEP_PER_ENTITY_MS = 1000L;
    private static final long DEEP_BUDGET_MS = 120L;
    private static final java.util.Map<java.util.UUID, Long> DEEP_LAST = new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();
    private static volatile long DEEP_WIN_START = 0L;
    private static volatile long DEEP_WIN_USED = 0L;
    public static final java.util.concurrent.atomic.AtomicLong DEEP_SKIPPED =
            new java.util.concurrent.atomic.AtomicLong();

    public static int deepSweep(Level level, Entity target) {
        // 【修626-CG】只服务端：客户端改的是本地副本（会失步），而且要避免在渲染线程做重活
        if (level != null && level.isClientSide()) { return 0; }
        if (level == null || target == null || !BaneConfig.containerSweep) {
            return 0;
        }
        if (BaneConfig.containerSweepDepth <= 1) {
            return 0;
        }
        // 【修626-AR · ⑨】节流：同一实体 1 秒最多一次；每秒深层总耗时配额（超了直接跳过，绝不让帧数被换掉）
        try {
            long now = TrustedClock.monoMillis();
            java.util.UUID uid = target.getUUID();
            if (uid != null) {
                Long lastT = DEEP_LAST.get(uid);
                if (lastT != null && now - lastT.longValue() < DEEP_PER_ENTITY_MS) {
                    DEEP_SKIPPED.incrementAndGet();
                    return 0;
                }
                DEEP_LAST.put(uid, Long.valueOf(now));
                if (DEEP_LAST.size() > 512) {
                    DEEP_LAST.clear();
                }
            }
            if (now - DEEP_WIN_START > 1000L) {
                DEEP_WIN_START = now;
                DEEP_WIN_USED = 0L;
            }
            if (DEEP_WIN_USED >= DEEP_BUDGET_MS) {
                DEEP_SKIPPED.incrementAndGet();
                return 0;
            }
        } catch (Throwable ignored) {
        }
        int removed = 0;
        long t0 = System.nanoTime();
        java.util.Map<Object, Boolean> seen = new java.util.IdentityHashMap<Object, Boolean>();
        java.util.ArrayDeque<Object> queue = new java.util.ArrayDeque<Object>();
        queue.add(level);
        seen.put(level, Boolean.TRUE);
        int nodes = 0;
        int depth = 0;
        // 【修626-AS · G】上限自适应：上一次深层很快 ⇒ 允许挖更深（最多 5 层）
        int maxDepth = Math.min(LAST_DEEP_FAST ? 5 : 3, BaneConfig.containerSweepDepth);
        while (!queue.isEmpty() && nodes < MAX_NODES && depth < maxDepth) {
            if ((System.nanoTime() - t0) / 1000000L > MAX_MS) {
                break;
            }
            int size = queue.size();
            for (int i = 0; i < size && nodes < MAX_NODES; i++) {
                Object o = queue.poll();
                if (o == null) {
                    continue;
                }
                nodes++;
                try {
                    if (o instanceof Collection<?> col) {
                        if (purgeCollection(col, target)) {
                            removed++;
                            noteContainer("(深层集合)", col.getClass().getName());
                        }
                        for (Object v : col) {
                            enqueueIfContainerLike(v, seen, queue);
                        }
                        continue;
                    }
                    if (o instanceof Map<?, ?> map) {
                        if (purgeMap(map, target)) {
                            removed++;
                            noteContainer("(深层映射)", map.getClass().getName());
                        }
                        for (Object v : map.values()) {
                            enqueueIfContainerLike(v, seen, queue);
                        }
                        continue;
                    }
                    java.lang.reflect.Field[] fs = o.getClass().getDeclaredFields();
                    for (int k = 0; k < fs.length && nodes < MAX_NODES; k++) {
                        try {
                            java.lang.reflect.Field f = fs[k];
                            // 【修626-AR · ②】static 字段**也进去**：对手常把自愈状态放静态注册表/单例里
                            //   （旧版这里 `continue` 跳过 static ⇒ 那正是它最安全的藏身处）
                            Class<?> ft = f.getType();
                            if (!Collection.class.isAssignableFrom(ft) && !Map.class.isAssignableFrom(ft)
                                    && !looksLikeContainer(f.getType().getName())) {
                                continue;
                            }
                            f.setAccessible(true);
                            Object v = f.get(o);
                            enqueueIfContainerLike(v, seen, queue);
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            depth++;
        }
        try {
            long usedMs = (System.nanoTime() - t0) / 1000000L;
            DEEP_WIN_USED += usedMs;   // 【修626-AR · ⑨】记账进本秒配额
            LAST_DEEP_FAST = usedMs <= 8L;   // 【修626-AS · G】自适应
        } catch (Throwable ignored) {
        }
        if (removed > 0) {
            SWEPT.addAndGet(removed);
            ActionLedger.record("containerDeep", "深层摘除：动 " + removed + " 个容器（访问 " + nodes + " 个对象）");
        }
        return removed;
    }

    private static void enqueueIfContainerLike(Object v, java.util.Map<Object, Boolean> seen,
                                               java.util.ArrayDeque<Object> queue) {
        try {
            if (v == null || seen.containsKey(v)) {
                return;
            }
            String cn = v.getClass().getName();
            if (v instanceof Collection || v instanceof Map || looksLikeContainer(cn)) {
                seen.put(v, Boolean.TRUE);
                queue.add(v);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 名字像"装东西的对象"（容器/管理器/索引/表）。 */
    private static boolean looksLikeContainer(String cn) {
        if (cn == null) {
            return false;
        }
        String s = cn.toLowerCase(java.util.Locale.ROOT);
        return s.contains("map") || s.contains("set") || s.contains("list") || s.contains("lookup")
                || s.contains("manager") || s.contains("storage") || s.contains("section")
                || s.contains("index") || s.contains("track") || s.contains("holder") || s.contains("registry");
    }

    /** 一行摘要。 */
    public static String line2() {
        return "深层容器=动" + SWEPT.get() + "个";
    }

    /** 【修626-AS · C】**静态根枚举**：扫"点名 jar 里的类"的**静态**集合/映射字段，
     *  把目标摘掉 —— 治"对手把自愈状态放在静态注册表/单例里，Level 到不了它"。
     *
     *  <p>限流：**每秒最多 {@link #STATIC_PER_SEC} 个类**（类名由 agent 从 jar 条目名提供，只读不解析）；
     *  只在浅层/深层都跑过的同一轮里顺带做一次（调用点已带节流）。
     */
    /** 【修626-AT · 3+8】限流降到 20 类/秒（覆盖面变大 ⇒ 单秒花销要压住）。 */
    private static final int STATIC_PER_SEC = 20;
    private static volatile long STATIC_WIN = 0L;
    private static volatile int STATIC_USED = 0;
    public static final AtomicLong STATIC_SWEPT = new AtomicLong();

    public static int staticRootScan(Entity target) {
        try {
            if (target == null || !BaneConfig.containerSweep || !BaneConfig.containerStaticScan) {
                return 0;
            }
            long now = TrustedClock.monoMillis();
            if (now - STATIC_WIN > 1000L) {
                STATIC_WIN = now;
                STATIC_USED = 0;
            }
            if (STATIC_USED >= STATIC_PER_SEC) {
                return 0;
            }
            java.util.List<String> names = null;
            try {
                // 【修626-AT · 3+8】不再只扫"点名 jar" —— 扩到**全部 jar**（含 Forge/加载器 jar
                //   里 net.minecraftforge / cpw.mods / org.spongepowered 的类），治"把状态寄存在我们平时不碰的类里"
                names = com.terminalbane.client.AgentBridge.allClassNames();
            } catch (Throwable ignored) {
            }
            if (names == null || names.isEmpty()) {
                return 0;
            }
            int removed = 0;
            for (String n : names) {
                if (STATIC_USED >= STATIC_PER_SEC) {
                    break;
                }
                STATIC_USED++;
                try {
                    if (n.startsWith("java/") || n.startsWith("sun/") || n.startsWith("jdk/")
                            || n.startsWith("javax/")) {
                        continue;   // JDK 内部类不碰（安全）
                    }
                    Class<?> c = Class.forName(n.replace('/', '.'), false, ClassOrigin.class.getClassLoader());
                    java.lang.reflect.Field[] fs = c.getDeclaredFields();
                    for (int i = 0; i < fs.length; i++) {
                        java.lang.reflect.Field f = fs[i];
                        if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        Class<?> ft = f.getType();
                        boolean coll = Collection.class.isAssignableFrom(ft);
                        boolean map = Map.class.isAssignableFrom(ft);
                        if (!coll && !map) {
                            continue;
                        }
                        f.setAccessible(true);
                        Object v = f.get(null);
                        if (v == null) {
                            continue;
                        }
                        boolean ch = coll ? purgeCollection((Collection<?>) v, target)
                                : purgeMap((Map<?, ?>) v, target);
                        if (ch) {
                            removed++;
                            noteContainer(f.getName() + "(static)", v.getClass().getName());
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (removed > 0) {
                STATIC_SWEPT.addAndGet(removed);
                SWEPT.addAndGet(removed);
                ActionLedger.record("containerStatic", "静态根摘除：" + removed + " 处（点名类 " + STATIC_USED + " 个）");
            }
            return removed;
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
