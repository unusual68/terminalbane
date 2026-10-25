package com.terminalbane.core;

import net.minecraft.util.ClassInstanceMultiMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 绕过对方拦截，直接掏底层实体存储（**按对象身份**，不看 ID）。
 * <p>
 * 为什么不能按 ID：目标实体把 {@code getId()} / {@code getUUID()} 都改写成"每次调用返回随机值"，
 * 所以 vanilla 的 {@code EntityLookup.remove(entity)}（内部用 {@code entity.getId()} 当键）永远找不到它，
 * 加上对方又把 {@code EntityLookup.remove} / {@code EntitySection.remove} 都 cancel 了，
 * 结果就是"杀死了但永远留在实体表里"。
 * <p>
 * 这里改成：从 {@link Level} 出发，逐层下钻到实体存储相关的对象，
 * 凡是 <b>值 == 目标实体（引用相等）</b> 的键值对/集合元素，就**连键一起删掉**：
 * <pre>
 *   level
 *   └── PersistentEntitySectionManager / TransientEntitySectionManager
 *         ├── EntityLookup          → Int2ObjectMap(byId) + Map&lt;UUID,T&gt;(byUuid)   ← /forge entity list 的来源
 *         ├── EntitySectionStorage  → Long2ObjectMap&lt;EntitySection&gt;
 *         │                             └── ClassInstanceMultiMap（区块实体表）
 *         └── 其它 Map / Collection（含 EntityTickList 之类）
 * </pre>
 */
public final class StoragePurger {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane");

    /**
     * "底层清除"日志的节流时间戳。
     * <p>
     * 自动清扫一轮可能摘掉几十个实体（第16轮实测：每 2 秒 20 个 rainbow_lighting），
     * 逐条打日志在手机上就是存储 IO 卡顿 + 日志刷屏，所以这里"批量模式静默 + 1.5 秒节流"。
     */
    private static final java.util.concurrent.atomic.AtomicLong LAST_LOG =
            new java.util.concurrent.atomic.AtomicLong(0L);
    /** 【第32轮修242 b2】下钻深度上限（6→10）：对手把实体藏更深的自研容器/字段链里；预算由 hits>40 兜底防爆。 */
    private static final int MAX_DEPTH_242 = 10;

    /** 需要下钻的类名关键字（避免把整个世界对象图都翻一遍）。 */
    private static final String[] RELEVANT = {
            "EntitySectionManager",
            "EntitySectionStorage",
            "EntityLookup",
            "EntityTickList",
            "ClassInstanceMultiMap",
            "LevelEntityGetterAdapter",
            "EntityStorage"
    };

    private StoragePurger() {
    }

    private static boolean relevant(String className) {
        for (String key : RELEVANT) {
            if (className.contains(key)) {
                return true;
            }
        }
        return false;
    }

    // ============ 【第32轮修239】实体 tick 遍历期间的手术延迟（防 CME 崩客户端） ============
    /** 当前线程正在实体 tick 遍历的深度（由 EntityTickListNullGuardMixin 维护）。 */
    public static final ThreadLocal<int[]> TICK_TRAVERSAL = ThreadLocal.withInitial(() -> new int[1]);
    /** 遍历中接到的手术请求：先入队，由 tick 处理器在遍历外统一执行。 */
    private static final java.util.concurrent.ConcurrentLinkedQueue<Object[]> DEFERRED =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** 把延迟手术补做掉（onServerTick / onClientTick 调用；空队列零开销）。 */
    public static void flushDeferred() {
        Object[] job;
        int n = 0;
        while ((job = DEFERRED.poll()) != null) {
            try {
                Level lv = (Level) job[0];
                Entity e = (Entity) job[1];
                // 【审查 P2-14】延迟手术只允许**服务端游戏线程**做：原来 onClientTick 也会 flush，
                //   于是客户端线程直接改服务端实体表/发移除包。非服务端线程 ⇒ 放回队列（下一轮再试）。
                if (lv == null || lv.isClientSide() || lv.getServer() == null
                        || !lv.getServer().isSameThread()) {
                    DEFERRED.add(job);
                    break;
                }
                purgeNow(lv, e);
            } catch (Throwable ignored) {
                /* 允许：单个实体的延迟手术失败不影响其余（下一轮队列里还会再试） */
            }
            if (++n > 64) {
                break;   // 【审查 P2-14】单次上限：别在一个 tick 里做无限手术
            }
        }
    }
    /** 【第32轮修242 b5】遍历快照：先把 Iterable 拷成 List 再迭代 —— 防"遍历期被改容器"（CME / 被吞 / 漏清）。 */
    public static java.util.List<Entity> copyAll(Iterable<Entity> it) {   // 【接手轮 2026-10-17】客户端半边也要用（纯快照工具）
        java.util.List<Entity> out = new ArrayList<>();
        try {
            for (Entity e : it) {
                out.add(e);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }
    /** 把实体从该维度的实体存储里彻底摘掉，返回是否真的摘到了。 */
    public static boolean purge(Level level, Entity entity) {
        EntryProbe.enter("StoragePurger.purge");
        // 【修626-CG】只服务端：静态根枚举/容器摘除在客户端跑会改本地副本（失步）
        if (level != null && level.isClientSide()) { return false; }
        if (BaneConfig.safeMode) { ActionLedger.record("safeMode", "安全模式：跳过容器摘除"); return false; }   // 【修626-BI · 3】
        // 【修626-AN】先做"结构化枚举"：把目标从 Level 的**所有**集合/映射字段里摘掉
        //   （不再只摘我们已知的那几个容器；未知容器会被记为"新容器"）
        // 【接手轮 · 复核 P1-3】★顺序修正★：下面三步（sweep/deepSweep/staticRootScan）**会改容器**，
        //   而"正在实体 tick 遍历里 ⇒ 先不动容器、入队延后"的判断原本在它们**之后** ⇒
        //   防 CME 的设计被绕过（注释写着"正在遍历先不动容器"，代码却先动了）。
        //   现在把 null 判断与 TICK_TRAVERSAL 延迟判断顶到最前面。
        if (level == null || entity == null) {
            return false;
        }
        try {
            if (TICK_TRAVERSAL.get()[0] > 0 && DEFERRED.size() < 64) {
                DEFERRED.add(new Object[]{level, entity});
                return false;
            }
        } catch (Throwable ignored) {
            /* 允许：判据异常时按"不在遍历中"继续（与原来一致） */
        }
        try {
            com.terminalbane.core.ContainerSweep.sweep(level, entity);
        } catch (Throwable ignored) {
        }
        // 【修626-AP · B】再做"深层对象图"遍历（藏在别的对象里的集合/映射也摘掉）
        try {
            com.terminalbane.core.ContainerSweep.deepSweep(level, entity);
        } catch (Throwable ignored) {
        }
        // 【修626-AS · C】静态根枚举（每秒限 50 个点名类）
        try {
            com.terminalbane.core.ContainerSweep.staticRootScan(entity);
        } catch (Throwable ignored) {
        }
        // 【第32轮修239】"正在实体 tick 遍历里 ⇒ 先不动容器、入队延后"的判断已**上移到本方法开头**
        //   （接手轮 · 复核 P1-3：它原本在三步清扫之后，等于没防住）。此处不再重复。
        return purgeNow(level, entity);
    }
    private static boolean purgeNow(Level level, Entity entity) {
        if (level == null || entity == null) {
            return false;
        }
        // 【第32轮修207】减压：同一实体 600ms 内只做一次全图掏取（之前右键按住会被每 tick 调用 → 手机端拖垮 tick）
        if (!Suppressor.rateLimit("purgew:" + entity.getUUID(), 600L)) {
            return false;
        }
        List<String> hits = new ArrayList<>();
        try {
            walk(level, entity, 0, hits, java.util.Collections.newSetFromMap(new IdentityHashMap<>()));
        } catch (Throwable ignored) {
        }
        // 【第32轮修206】区块分区实体表补刷：walk() 走不进 fastutil 地图内部的数组 —— 之前漏了 EntitySection.storage
        try {
            purgeSections(level, entity, hits);
            // 【修431 · 取长补短】显式八表清单（学 super-steve `SSUtil.simpleKillEntity`）：
            // walk() 只认"装 Entity 的容器"，UUID/Long 表与 tracked 表它进不去 ⇒ 这里逐张点名
            explicitTables(level, entity, hits);
        } catch (Throwable ignored) {
        }
        if (!hits.isEmpty()) {
            long now = TrustedClock.monoMillis();
            if (!BaneCore.bulk() && now - LAST_LOG.get() > 1500L) {
                LAST_LOG.set(now);
                LOG.info("[TerminalBane] 底层清除：从 {} 个容器里摘掉了该实体 → {}", hits.size(), String.join(" | ", hits));
            }
            // 【第32轮修98】任何"底层清除"成功 = 深度清理的统一入口（覆盖所有调用路径）
            try {
                DeepCleanup.onRemoved(entity);
            } catch (Throwable ignored) {
            }
            // 【第32轮修189】登记“刚被清除” → 客户端会拦住对它的攻击（防踢“无效实体”）
            try {
                BaneCore.markPurged(entity);
            } catch (Throwable ignored) {
            }
            // 【修433 · 取长补短】发移除包（学 super-steve simpleKillEntity 的最后一步）：
            //   服务端表摘干净了还不够 —— 主动把"移除"同步给所有玩家，防客户端幽灵实体
            try {
                RemovalPacket.broadcast(level, entity);
            } catch (Throwable ignored) {
            }
            return true;
        }
        return false;
    }

    private static void walk(Object node, Entity target, int depth, List<String> hits,
                             java.util.Set<Object> visited) {
        if (node == null || depth > MAX_DEPTH_242 || hits.size() > 40) {
            return;
        }
        if (node instanceof Entity || node instanceof String) {
            return;
        }
        if (!visited.add(node)) {
            return;
        }
        Class<?> type = node.getClass();
        String className = type.getName();
        // ---- 1) 容器：按"引用相等"把目标实体删掉 ----
        try {
            if (node instanceof ClassInstanceMultiMap<?> multimap) {
                boolean ok = false;
                try {
                    ok = multimap.remove(target);
                } catch (Throwable ignored) {
                }
                if (!ok) {
                    // 兜底：直接扫活列表，按引用相等删
                    ok = removeIdentical(multimap.getAllInstances(), target);
                }
                if (ok) {
                    hits.add(shortName(className) + "#multimap");
                }
            } else if (node instanceof Map<?, ?> map) {
                List<Object> keys = new ArrayList<>();
                try {
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (entry.getValue() == target) {
                            keys.add(entry.getKey());
                        }
                    }
                } catch (Throwable ignored) {
                }
                for (Object key : keys) {
                    try {
                        map.remove(key);
                        hits.add(shortName(className) + "#remove(key=" + key + ")");
                    } catch (Throwable ignored) {
                    }
                }
            } else if (node instanceof Collection<?> collection) {
                if (removeIdentical(collection, target)) {
                    hits.add(shortName(className) + "#collection");
                }
            } else if (looksLikeContainer(node)) {
                // 【第32轮修242 b1】自研容器（不实现 Map/Collection 接口）：按"形状"反射调 remove(Object) 摘除
                //（攻防清单 #17：自研存取容器让 instanceof 分支全部落空 ⇒ walk 对它睁眼瞎）。
                // 只试 remove(Object) 一次；被架空/异常则放弃（底层字段手术是 unwrapRemove/cleanCopy 的活）。
                try {
                    java.lang.reflect.Method rm = type.getMethod("remove", Object.class);
                    Object ret = rm.invoke(node, target);
                    if (Boolean.TRUE.equals(ret)) {
                        hits.add(shortName(className) + "#shapeRemove");
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }

        // ---- 1.5) 第31轮修40：**代理容器解包** ----
        // 实测：对手会把自己的实体包在自定义代理里（日志原话「已阻止…的ID 3 被Int2ObjectMap.remove移除」），
        // 对代理调 remove 会被它拦下 ⇒ 这里把非 JDK 的包装类拆开，直接对**内部真身 map** 调用 remove。
        try {
            unwrapRemove(node, target, hits, 0, visited);
        } catch (Throwable ignored) {
        }

        // ---- 2) 继续下钻（只进"实体存储相关"的类 / 代理类 / 容器）----
        if (depth > 0 && !relevant(className) && !isProxyWrapper(node) && !looksLikeContainer(node)) {
            return;
        }
        for (Field field : allFields(type)) {
            if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                continue;
            }
            Object value;
            try {
                field.setAccessible(true);
                value = field.get(node);
            } catch (Throwable ignored) {
                continue;
            }
            if (value == null) {
                continue;
            }
            String valueClass = value.getClass().getName();
            // ---- 第31轮修42：**把"代理容器"就地换成真身容器** ----
            // 对手把自己的实体包在包装类里、并覆盖 remove() 来拦我们（日志：`已阻止…被Int2ObjectMap.remove移除`）。
            // 与其跟它斗，不如把原版字段里的代理**替换成它内部的真身容器**：
            // 这样连原版自己的移除路径都恢复，它的拦截器再也收不到调用。
            try {
                // ---- 第31轮修44/48：把"代理容器"就地换成**干净的原版容器** ----
                // 实测：对手的代理是**子类**（`ProxyInt2ObjectMap extends Int2ObjectOpenHashMap`、
                // `ProxyHashMap extends HashMap`…共 9 个），靠覆盖 put/remove 拦住我们 ⇒ **没有内部真身可取**。
                // 正确做法：新建干净容器 + 复制内容（剔除目标）+ 用 Unsafe 写回原字段
                // （原版字段是 `private final`，普通 Field.set 会抛异常 —— 这也是修42/43 一直没生效的原因之一）。
                // 第31轮修48：**必须再加 `containsTarget(value, target)`** —— 只换“确实装着她”的容器，
                // 否则会把原版用于**别的实体**的容器也一起换掉，导致
                // `Entity xxx wasn't found in section … (moving to …)` 这类连带损伤。
                if (isProxyWrapper(value) && looksLikeContainer(value) && containsTarget(value, target)) {
                    Object fresh = cleanCopy(value, target);
                    if (fresh != null && field.getType().isInstance(fresh)) {
                        boolean ok = UnsafeKit.setObjectField(node, field, fresh);
                        if (!ok) {
                            try {
                                field.setAccessible(true);
                                field.set(node, fresh);
                                ok = true;
                            } catch (Throwable ignored) {
                            }
                        }
                        if (ok) {
                            hits.add(shortName(valueClass) + "→已换成干净容器(" + shortName(fresh.getClass().getName())
                                    + (containsTarget(fresh, target) ? "/注意:仍含目标" : "/已剔除目标") + ")");
                            value = fresh;
                            valueClass = fresh.getClass().getName();
                        } else {
                            hits.add(shortName(valueClass) + "→换不动(final?)");
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (value instanceof Map || value instanceof Collection || looksLikeContainer(value) || relevant(valueClass)) {
                walk(value, target, depth + 1, hits, visited);
            }
        }
    }
    /**
     * 第31轮修40：**把"代理容器"拆开，直接对内部真身容器动刀**。
     * <p>
     * 适用场景：对手把自己的实体包进自定义的 Map/Collection 包装类里（并覆盖 {@code remove()} 来拦我们）。
     * 做法：只对**非 JDK / 非原版**的包装类生效，逐个字段找出内部的 Map/Collection，直接对它 remove；
     * 仍然删不掉就继续往里拆（最多 3 层）。
     */
    private static void unwrapRemove(Object node, Entity target, List<String> hits, int depth,
                                     java.util.Set<Object> visited) {
        if (node == null || depth > 3) {
            return;
        }
        String cn = node.getClass().getName();
        // 第31轮修43：**只看 java./jdk.**，其余（含对手放在 net.minecraft.* 下的代理、以及 fastutil 容器）
        // 都要处理 —— 否则要么拆不进去（修41 的坑），要么把自己的代理也排除掉（修42 的坑）。
        if (cn.startsWith("java.") || cn.startsWith("jdk.")) {
            return;
        }
        if (!isProxyWrapper(node) && !looksLikeContainer(node)) {
            return; // 既不是包装类、也不是容器 ⇒ 没必要递归
        }
        // 第31轮修41：**不要**在这里用 visited 去重 —— walk() 早就把这个节点标记过了，
        // 复用同一个集合会让 unwrap 永远直接 return（修40 的"代理解包"因此从未生效）。
        if (depth > 0 && !visited.add(node)) {
            return;
        }
        for (Field f : allFields(node.getClass())) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                continue;
            }
            Object v;
            try {
                f.setAccessible(true);
                v = f.get(node);
            } catch (Throwable ignored) {
                continue;
            }
            if (v == null) {
                continue;
            }
            try {
                // 第31轮修42：对任何"像容器"的字段值做一次**带验证**的删除
                // （覆盖 fastutil 等**不**实现 java.util.Map 的容器）
                if (looksLikeContainer(v)) {
                    removeVerified(v, target, shortName(cn) + "→" + shortName(v.getClass().getName()), hits);
                }
            } catch (Throwable ignored) {
            }
            try {
                if (v instanceof Map<?, ?> m) {
                    List<Object> keys = new ArrayList<>();
                    for (Map.Entry<?, ?> en : m.entrySet()) {
                        if (en.getValue() == target) {
                            keys.add(en.getKey());
                        }
                    }
                    for (Object k : keys) {
                        m.remove(k);
                        hits.add(shortName(cn) + "→真身#remove(key=" + k + ")");
                    }
                    unwrapRemove(m, target, hits, depth + 1, visited);
                } else if (v instanceof Collection<?> c) {
                    if (removeIdentical(c, target)) {
                        hits.add(shortName(cn) + "→真身#collection");
                    }
                    unwrapRemove(c, target, hits, depth + 1, visited);
                } else {
                    unwrapRemove(v, target, hits, depth + 1, visited);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // ==================================================================================
    // 第31轮修42：容器判定 / 代理解包 / **带验证**的删除
    // ==================================================================================

    /** 看起来像"容器"的类名（含 fastutil 的 {@code Int2ObjectMap} —— 它**不**实现 java.util.Map）。 */
    private static boolean looksLikeContainer(Object o) {
        if (o == null) {
            return false;
        }
        if (o instanceof Map || o instanceof Collection) {
            return true;
        }
        String n = o.getClass().getName();
        return n.endsWith("Map") || n.contains("Map") || n.endsWith("Set") || n.endsWith("List")
                || n.endsWith("Multimap") || n.contains("MultiMap");
    }

    /**
     * 是不是"包装/代理类"（第31轮修43：**改成按名字判定**）。
     * <p>修42 的坑：原来用"非 net.minecraft. 包"来认第三方 —— 但对手的类恰好也在
     * {@code net.minecraft.FantasyBoundary…} 下（日志里实体全名可见）⇒ 判定永远为 false，
     * 代理替换从来没触发。现在只看类名里有没有 proxy / wrapper / delegate（大小写不敏感），
     * 只看 java./jdk. 排除（那是 JDK 自己的反射代理，不该动）。
     */
    private static boolean isProxyWrapper(Object o) {
        if (o == null) {
            return false;
        }
        String n = o.getClass().getName();
        String l = n.toLowerCase();
        if (l.startsWith("java.") || l.startsWith("jdk.")) {
            return false;
        }
        return l.contains("proxy") || l.contains("wrapper") || l.contains("delegate");
    }

    /**
     * 第31轮修44：给"代理容器"造一个**干净的原版副本**（内容照抄，但把目标剔除）。
     * <p>覆盖 4 类：fastutil 的 {@code Int2ObjectMap}、{@code Set}、{@code List}、{@code Map}。
     */
    private static Object cleanCopy(Object container, Entity target) {
        try {
            if (container instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> im) {
                it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Object> fresh =
                        new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(Math.max(16, im.size()));
                for (it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?> en : im.int2ObjectEntrySet()) {
                    if (en.getValue() != target) {
                        fresh.put(en.getIntKey(), en.getValue());
                    }
                }
                return fresh;
            }
            if (container instanceof java.util.Set<?> s) {
                java.util.LinkedHashSet<Object> fresh = new java.util.LinkedHashSet<>(s);
                fresh.removeIf(o -> o == target);
                return fresh;
            }
            if (container instanceof java.util.List<?> l) {
                java.util.ArrayList<Object> fresh = new java.util.ArrayList<>(l);
                fresh.removeIf(o -> o == target);
                return fresh;
            }
            if (container instanceof java.util.Map<?, ?> m) {
                java.util.HashMap<Object, Object> fresh = new java.util.HashMap<>(m);
                fresh.values().removeIf(o -> o == target);
                return fresh;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /* 第31轮修44（审计）：`findInnerContainer()` 已删除 —— 实测对手的代理是**子类**
       （`ProxyInt2ObjectMap extends Int2ObjectOpenHashMap`），没有"内部真身"可取；
       正确做法见 `cleanCopy()` + `UnsafeKit.setObjectField()`（换成干净的原版容器）。 */

    /** 无参调用（依次尝试若干候选方法名）。 */
    private static Object call(Object o, String... names) {
        try {
            for (String n : names) {
                for (java.lang.reflect.Method m : o.getClass().getMethods()) {
                    if (m.getName().equals(n) && m.getParameterCount() == 0) {
                        m.setAccessible(true);
                        return m.invoke(o);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 尽力调用 {@code remove(key)}（自动匹配 int / Object 形参）。 */
    private static void callRemove(Object container, Object key) {
        try {
            for (java.lang.reflect.Method m : container.getClass().getMethods()) {
                if (!m.getName().equals("remove") || m.getParameterCount() != 1) {
                    continue;
                }
                Class<?> pt = m.getParameterTypes()[0];
                try {
                    m.setAccessible(true);
                    if (pt == int.class && key instanceof Integer) {
                        m.invoke(container, (Integer) key);
                    } else if (pt.isInstance(key)) {
                        m.invoke(container, key);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 目标是否**还在**这个容器里（用值比较，不看 remove 的返回值 —— 对手会骗人）。 */
    private static boolean containsTarget(Object container, Object target) {
        try {
            if (container instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> en : m.entrySet()) {
                    if (en.getValue() == target) {
                        return true;
                    }
                }
                return false;
            }
            Object es = call(container, "int2ObjectEntrySet", "entrySet", "object2ObjectEntrySet");
            if (es instanceof Collection<?> col) {
                for (Object e : col) {
                    if (call(e, "getValue") == target) {
                        return true;
                    }
                }
            }
            if (container instanceof Collection<?> c) {
                for (Object o : c) {
                    if (o == target) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【第32轮修206】把实体从「区块分区实体表」里按引用相等摘掉（EntitySectionStorage→EntitySection.storage）。 */
    private static void purgeSections(Level level, Entity target, List<String> hits) {
        try {
            if (!(level instanceof net.minecraft.server.level.ServerLevel)) {
                return;
            }
            Object manager = readField(level, "f_143244_"); // PersistentEntitySectionManager
            if (manager == null) {
                return;
            }
            Object storage = readField(manager, "f_157495_"); // EntitySectionStorage
            if (storage == null) {
                return;
            }
            Object sections = readField(storage, "f_156852_"); // Long2ObjectMap<EntitySection>
            if (!(sections instanceof Map<?, ?> map)) {
                return;
            }
            int done = 0;
            for (Object section : new ArrayList<>(map.values())) {
                try {
                    Object mm = readField(section, "f_156827_"); // ClassInstanceMultiMap
                    if (mm instanceof ClassInstanceMultiMap<?> multimap) {
                        boolean ok = false;
                        try {
                            ok = multimap.remove(target);
                        } catch (Throwable ignored) {
                        }
                        if (!ok) {
                            ok = removeIdentical(multimap.getAllInstances(), target);
                        }
                        if (ok) {
                            hits.add("SectionStorage#multimap");
                            done++;
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (done >= 8) {
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 读一层字段（含父类）。 */
    private static Object readField(Object node, String name) {
        try {
            Class<?> c = node.getClass();
            while (c != null && c != Object.class) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.get(node);
                } catch (NoSuchFieldException ignored) {
                }
                c = c.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * **带验证**地把 target 从容器里删掉（第31轮修42）。
     * <p>覆盖两类容器：① {@code java.util.Map} / {@code Collection}；② fastutil 风格（{@code int2ObjectEntrySet}）。
     * <p>只有"删完之后 {@link #containsTarget} 为 false"才算成功 ⇒ 日志不会再把"被拦截"误报成命中。
     */
    private static boolean removeVerified(Object container, Object target, String tag, List<String> hits) {
        try {
            Object es = call(container, "int2ObjectEntrySet", "entrySet", "object2ObjectEntrySet");
            if (es instanceof Collection<?> col) {
                List<Object> keys = new ArrayList<>();
                for (Object e : col) {
                    if (call(e, "getValue") == target) {
                        Object k = call(e, "getIntKey", "getKey");
                        if (k != null) {
                            keys.add(k);
                        }
                    }
                }
                for (Object k : keys) {
                    callRemove(container, k);
                }
                if (!keys.isEmpty()) {
                    if (!containsTarget(container, target)) {
                        hits.add(tag + "#remove成功(key=" + keys.get(0) + ")");
                        return true;
                    }
                    hits.add(tag + "#remove被拦截(key=" + keys.get(0) + ")");
                    return false;
                }
            }
            if (container instanceof Collection<?> c) {
                boolean any = false;
                for (Object o : new ArrayList<>(c)) {
                    if (o == target) {
                        any = true;
                        try {
                            c.remove(o);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (any) {
                    if (!containsTarget(container, target)) {
                        hits.add(tag + "#collection成功");
                        return true;
                    }
                    hits.add(tag + "#collection被拦截");
                    return false;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 按引用相等（==）从集合里删，返回是否删掉了。 */
    private static boolean removeIdentical(Collection<?> collection, Object target) {
        boolean removed = false;
        try {
            List<Object> snapshot = new ArrayList<>(collection);
            for (Object element : snapshot) {
                if (element == target) {
                    try {
                        removed |= collection.remove(element);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return removed;
    }

    private static String shortName(String className) {
        int index = className.lastIndexOf('.');
        return index < 0 ? className : className.substring(index + 1);
    }

    private static List<Field> allFields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        Class<?> current = type;
        while (current != null && current != Object.class) {
            for (Field field : current.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                fields.add(field);
            }
            current = current.getSuperclass();
        }
        return fields;
    }

    // ================================================================ 【修431 · 取长补短】显式八表清单
    /**
     * 学 super-steve `SSUtil.simpleKillEntity` 的"逐张点名"做法：
     * {@link #walk} 只能摘"装着 Entity 的容器"，而下面这些表<b>不装 Entity</b>（装 id / UUID / long / PartEntity），
     * 或者挂在别的对象上 ⇒ 必须显式摘一遍。清单（服务端 6 张 + 客户端 4 张）：
     * <ol>
     *   <li>{@code EntityTickList.f_156903_}（active：Int2ObjectMap，按实体 id）</li>
     *   <li>{@code EntityLookup.f_156807_}（byId）／{@code f_156808_}（byUUID）</li>
     *   <li>{@code PersistentEntitySectionManager.f_157491_}（<b>knownUuids：LongSet</b>，按 UUID 的两个 long）</li>
     *   <li>{@code ChunkMap.f_140150_}（trackedEntities：Int2ObjectMap&lt;TrackedEntity&gt;）</li>
     *   <li>{@code ServerLevel.f_143246_}（navigatingMobs：Set）</li>
     *   <li>{@code ServerLevel.f_143247_}（dragonParts：Int2ObjectMap，含 PartEntity）</li>
     *   <li>客户端：{@code ClientLevel.f_171631_.f_157637_}（byId/byUUID）、{@code f_171630_.f_156903_}（active）、
     *       {@code partEntities}</li>
     * </ol>
     */
    private static void explicitTables(Level level, Entity e, List<String> hits) {
        if (level == null || e == null) {
            return;
        }
        boolean server = level instanceof net.minecraft.server.level.ServerLevel;
        int id;
        java.util.UUID uid;
        try {
            id = e.getId();
            uid = e.getUUID();
        } catch (Throwable t) {
            return;
        }
        // ① EntityTickList.active（按 id）
        try {
            Object tick = readField(level, server ? "f_143243_" : "f_171630_");
            if (tick != null) {
                rmMap(readField(tick, "f_156903_"), id, "EntityTickList#active", hits);
            }
        } catch (Throwable ignored) {
        }
        // ② / ③ 实体管理器下的三张表
        try {
            Object mgr = readField(level, server ? "f_143244_" : "f_171631_");
            if (mgr != null) {
                // EntityLookup（服务端 f_157494_ / 客户端 f_157637_）
                Object lookup = readField(mgr, server ? "f_157494_" : "f_157637_");
                if (lookup != null) {
                    rmMap(readField(lookup, "f_156807_"), id, "EntityLookup#byId", hits);
                    rmMap(readField(lookup, "f_156808_"), uid, "EntityLookup#byUUID", hits);
                }
                // knownUuids（LongSet；服务端）
                if (server && uid != null) {
                    rmLongs(readField(mgr, "f_157491_"), uid.getMostSignificantBits(),
                            uid.getLeastSignificantBits(), "PSEM#knownUuids", hits);
                }
            }
        } catch (Throwable ignored) {
        }
        // ④ ChunkMap.trackedEntities（按 id；服务端）
        if (server) {
            try {
                Object chunkSource = call(level, "m_7726_", "getChunkSource");
                Object chunkMap = chunkSource == null ? null : readField(chunkSource, "f_8325_");
                if (chunkMap != null) {
                    rmMap(readField(chunkMap, "f_140150_"), id, "ChunkMap#trackedEntities", hits);
                }
            } catch (Throwable ignored) {
            }
            // ⑤ navigatingMobs（Set）/ ⑥ dragonParts（Int2ObjectMap + 各 PartEntity）
            try {
                Object nav = readField(level, "f_143246_");
                if (nav instanceof java.util.Collection<?> col) {
                    if (col.remove(e)) {
                        hits.add("ServerLevel#navigatingMobs");
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                Object parts = readField(level, "f_143247_");
                boolean any = rmMap(parts, id, "ServerLevel#dragonParts", hits);
                try {
                    for (Object part : e.getParts()) {
                        if (part instanceof Entity pe) {
                            any |= rmMap(parts, pe.getId(), "ServerLevel#dragonParts(part)", hits);
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (any) {
                    // 已在 rmMap 内记 hits
                }
            } catch (Throwable ignored) {
            }
        } else {
            // 客户端：部件实体表（字段名随映射不同，逐个试）
            try {
                for (String n : new String[]{"partEntities", "f_171636_", "f_171635_"}) {
                    Object parts = readField(level, n);
                    if (parts != null) {
                        rmMap(parts, id, "ClientLevel#" + n, hits);
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 从 java.util.Map / fastutil 映射里按 key 摘一项（成功才记 hit）。 */
    private static boolean rmMap(Object map, Object key, String tag, List<String> hits) {
        if (map == null || key == null) {
            return false;
        }
        // ---- 常规路径：实现 java.util.Map（fastutil 的 Object2Object* 也在这一类）----
        if (map instanceof java.util.Map<?, ?> m) {
            try {
                boolean ok = m.remove(key) != null;
                if (ok) {
                    hits.add(tag + "#remove(" + key + ")");
                }
                return ok;
            } catch (Throwable ignored) {
                return false;
            }
        }
        // ---- 【CR88h】fastutil 原始类型键映射（Int2ObjectMap 等）**不实现 java.util.Map** ----
        // 之前这里直接 return false ⇒ EntityTickList#active / ChunkMap#trackedEntities 的
        // "显式表清理"其实一直没执行，而且一声不响。现在按 int 键/对象键各试一次。
        String cn = map.getClass().getName();
        if (!cn.startsWith("it.unimi.dsi.fastutil.")) {
            return false;
        }
        if (key instanceof Number) {
            try {
                java.lang.reflect.Method rm = map.getClass().getMethod("remove", int.class);
                if (rm.invoke(map, Integer.valueOf(((Number) key).intValue())) != null) {
                    hits.add(tag + "#remove(" + key + ")");
                    return true;
                }
            } catch (Throwable ignored) {
                /* 允许：该 fastutil 映射不是 int 键 ⇒ 走下面的对象键路径 */
            }
        }
        try {
            java.lang.reflect.Method rm = map.getClass().getMethod("remove", Object.class);
            if (rm.invoke(map, key) != null) {
                hits.add(tag + "#remove(" + key + ")");
                return true;
            }
        } catch (Throwable ignored) {
            /* 允许：两种键都摘不掉 ⇒ 交给 walk/cleanCopy 的兜底路径 */
        }
        return false;
    }

    /** 从 fastutil 的 LongSet 里摘掉 UUID 的两个 long（remove(long) / remove(Object) 都试）。 */
    private static boolean rmLongs(Object set, long hi, long lo, String tag, List<String> hits) {
        if (set == null) {
            return false;
        }
        boolean any = false;
        for (long v : new long[]{hi, lo}) {
            try {
                java.lang.reflect.Method m = set.getClass().getMethod("remove", long.class);
                any |= Boolean.TRUE.equals(m.invoke(set, v));
                continue;
            } catch (Throwable ignored) {
            }
            try {
                java.lang.reflect.Method m = set.getClass().getMethod("remove", Object.class);
                any |= Boolean.TRUE.equals(m.invoke(set, Long.valueOf(v)));
            } catch (Throwable ignored) {
            }
        }
        if (any) {
            hits.add(tag + "#remove(longs)");
        }
        return any;
    }
}