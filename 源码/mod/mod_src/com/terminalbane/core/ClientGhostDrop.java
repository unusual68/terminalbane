package com.terminalbane.core;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 【P0-2026-10-30 实机】**客户端侧"把实体从实体存储里摘掉"的唯一实现**。
 *
 * <p>为什么必须有它：本局客户端从 23:28:45 起连续 292 秒没有 tick，
 * 而清理链路 {@code EntityPurgeClient.purgeClientGhosts} 只由客户端 tick 驱动
 * ⇒ 整条清除链**一次都没被调用**（本局"客户端幽灵清除"相关日志 = 0 条，连失败都没有）。
 * 于是服务端已 `removed=true` 的星辉死神，客户端模型一直留着。
 *
 * <p>为什么放 core：加入闸 {@link Suppressor#rejectReason} 也在 core，
 * 且"当场摘除"必须发生在**拒收那一刻**，不能再等 tick。
 *
 * <p>为什么用反射：core 类不能在专用服上引用 {@code ClientLevel}（会触发 client 类加载）。
 */
public final class ClientGhostDrop {

    private ClientGhostDrop() {
    }

    /** 【修1114】渲染线程兜底摘除的节流状态（不能在 mixin 里放静态字段：会并进目标类）。 */
    private static long lastRenderDropAt;
    private static int renderDropHits;

    /**
     * 【修1114】**渲染线程兜底摘除**。
     *
     * <p>为什么需要：{@code EntityPurgeClient.purgeImmortalCopies} 只在**客户端 tick** 里跑；
     * 12-06 19:48 局客户端 tick 从 19:48:09 起停摆（修339-W7 报 11s→71s），整条摘除链**一次都没执行**
     * （"客户端不死类副本已摘除" = 0 条），只剩渲染硬闸每帧 cancel（10s 内 500+ 次）。
     * 渲染线程不依赖 tick，所以在这里补一次：摘掉后自然不再进入渲染枚举。
     *
     * @return true = 本次真的摘掉了一处
     */
    public static boolean dropFromRenderThread(Entity target) {
        try {
            if (target == null) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastRenderDropAt < 1000L) {
                return false;
            }
            lastRenderDropAt = now;
            // 【修1310】渲染线程正在遍历 entitiesForRendering() 的原始 byId 表，
            // 此时绝不能直接删表（ConcurrentModificationException 会把渲染线程打断）。
            // 改为交给客户端 tick 的 PendingClientDrops 队列，在遍历之外按对象身份整摘。
            boolean queued = false;
            try {
                Class<?> pending = Class.forName("com.terminalbane.client.PendingClientDrops", false,
                        ClientGhostDrop.class.getClassLoader());
                Method offer = pending.getMethod("offer", Entity.class);
                Object r = offer.invoke(null, target);
                queued = Boolean.TRUE.equals(r);
            } catch (Throwable t) {
                SilentWatch.note("ClientGhostDrop.dropFromRenderThread.offer", t);
            }
            if (queued) {
                renderDropHits++;
                GuardEvents.reportThrottled("immortalRenderDrop1114",
                        "【修1310】渲染线程兜底：已把不死类客户端副本排入待摘队列："
                                + target.getClass().getName() + "（累计 " + renderDropHits + " 次）");
                return true;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 把目标从客户端实体存储里按**对象身份**摘掉（byId / byUuid 两张表都摘）。
     *
     * @return true = 至少摘掉一处
     */
    public static boolean drop(Level level, Entity target) {
        if (level == null || target == null) {
            return false;
        }
        boolean any = false;
        // ① 先走原版下线路径（能跑通就一定干净）
        try {
            any = tryRemoveEntity(level, target);
        } catch (Throwable ignored) {
            /* 允许：客户端类不可见/签名不同 ⇒ 走② */
        }
        // ② 直接摘 entityStorage（removeEntity 不碰它；副本不是正常 add 进来的 ⇒ 回调不会跑）
        any |= dropFromStorage(level, target);
        // ③ 补一次移除态，让渲染/追踪都认为它没了
        try {
            Suppressor.forceRemovedReason(target);
        } catch (Throwable ignored) {
            /* 允许：字段直写失败不影响②的效果 */
        }
        try {
            target.setRemoved(Entity.RemovalReason.DISCARDED);
        } catch (Throwable ignored) {
            /* 允许：同上 */
        }
        return any;
    }

    /** 【修1114】实体移除方法的按类缓存（ClientLevel=m_171642_ / ServerLevel=m_143429_，名字不同）。 */
    private static final java.util.Map<Class<?>, java.lang.reflect.Method> REMOVE_CACHE =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, java.lang.reflect.Method>();

    /**
     * 【修1114】按**方法签名**找"移除实体"方法，而不是按名字找。
     *
     * <p>旧实现 {@code getMethod("removeEntity", int.class, Entity.RemovalReason.class)} 在 SRG 运行期
     * **必然抛 NoSuchMethodException**（1.20.1 生产环境字节码里是 {@code m_171642_} / {@code m_143429_}，
     * 没有 {@code removeEntity} 这个名字）⇒ ① 这一步从装机起就没成功过一次，一直靠 ② 硬摘存储兜着。
     */
    private static boolean tryRemoveEntity(Level level, Entity target) {
        if (level == null || target == null) {
            return false;
        }
        Class<?> key = level.getClass();
        java.lang.reflect.Method cached = REMOVE_CACHE.get(key);
        if (cached != null) {
            try {
                cached.invoke(level, Integer.valueOf(target.getId()), Entity.RemovalReason.DISCARDED);
                return true;
            } catch (Throwable ignored) {
                REMOVE_CACHE.remove(key);
            }
        }
        for (Class<?> k = key; k != null && k != Object.class; k = k.getSuperclass()) {
            java.lang.reflect.Method[] ms;
            try {
                ms = k.getDeclaredMethods();
            } catch (Throwable ignored) {
                continue;
            }
            for (java.lang.reflect.Method m : ms) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length != 2 || pt[0] != int.class || !pt[1].getName().endsWith("Entity$RemovalReason")) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    m.invoke(level, Integer.valueOf(target.getId()), Entity.RemovalReason.DISCARDED);
                    REMOVE_CACHE.put(key, m);
                    return true;
                } catch (Throwable ignored) {
                    /* 允许：签名匹配但调用失败 ⇒ 继续找 */
                }
            }
        }
        return false;
    }

    /** 只摘实体存储（不碰 removeEntity）。 */
    public static boolean dropFromStorage(Level level, Entity target) {
        try {
            if (level == null || target == null) {
                return false;
            }
            Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            boolean any = false;
            // ① 实体管理器整张对象图：当前 entityStorage（可能是对方自定义 EntityLookup 子类）、
            //    sectionStorage → sections → EntitySection.storage、以及 entityGetter.visibleEntities
            //    （渲染枚举 entitiesForRendering() 真正读的**原始** EntityLookup，旧实现漏掉的正是它）。
            Object storage = findField2(level, "TransientEntitySectionManager", "PersistentEntitySectionManager");
            if (storage != null) {
                any |= purgeGraph(storage, target, 0, visited);
            }
            // ② tick 表（可能已被对方换成自定义 EntityTickList 子类）也按对象身份摘。
            any |= purgeTickLists(level, target, visited);
            return any;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【修1310】按对象身份递归摘除：从实体管理器/事件总线等根对象出发，把 target 从
     * Map / Int2ObjectMap / Long2ObjectMap / Collection 里删掉，并继续深入值对象。
     * <p>不进入 Entity / Level / JDK 内部，避免把整张世界图拖进来；深度 ≤8。
     */
    private static boolean purgeGraph(Object node, Entity target, int depth, Set<Object> visited) {
        if (node == null || depth > 8 || node == target) {
            return false;
        }
        if (node instanceof Entity || node instanceof Level) {
            return false;
        }
        if (!visited.add(node)) {
            return false;
        }
        boolean any = false;
        // Map（含 byUuid）：【20261223】就地按身份删（不调被代理覆写的 remove、不换容器）
        if (node instanceof Map<?, ?> map) {
            if (ObjectIdentityPurge.removeIdentityInPlace(map, target) > 0) {
                any = true;
            }
            java.util.List<Object> vals;
            try {
                vals = new ArrayList<>(map.values());
            } catch (Throwable t) {
                return any;
            }
            for (Object v : vals) {
                if (v != null && v != target && !(v instanceof Entity)) {
                    any |= purgeGraph(v, target, depth + 1, visited);
                }
            }
            return any;
        }
        // fastutil Int2ObjectMap（EntityLookup.byId / EntityTickList 三张表）：同样就地按身份删。
        if (node instanceof Int2ObjectMap<?> im) {
            java.util.List<Object> vals = new ArrayList<>();
            try {
                for (Int2ObjectMap.Entry<?> en : im.int2ObjectEntrySet()) {
                    if (en == null || en.getValue() == null || en.getValue() == target) {
                        continue;
                    }
                    if (!(en.getValue() instanceof Entity)) {
                        vals.add(en.getValue());
                    }
                }
            } catch (Throwable t) {
                /* 允许：遍历失败时仍尝试删除 */
            }
            if (ObjectIdentityPurge.removeIdentityInPlace(im, target) > 0) {
                any = true;
            }
            for (Object v : vals) {
                if (!(v instanceof Entity)) {
                    any |= purgeGraph(v, target, depth + 1, visited);
                }
            }
            return any;
        }
        // fastutil Long2ObjectMap（EntitySectionStorage.sections）
        if (node instanceof Long2ObjectMap<?> lm) {
            java.util.List<Object> vals = new ArrayList<>();
            try {
                for (Long2ObjectMap.Entry<?> en : lm.long2ObjectEntrySet()) {
                    if (en != null && en.getValue() != null && en.getValue() != target) {
                        vals.add(en.getValue());
                    }
                }
            } catch (Throwable t) {
                return any;
            }
            for (Object v : vals) {
                if (!(v instanceof Entity)) {
                    any |= purgeGraph(v, target, depth + 1, visited);
                }
            }
            return any;
        }
        // Collection（含 ClassInstanceMultiMap：其 remove(Object) 会同步清 byClass 与 allInstances）
        if (node instanceof java.util.Collection<?> c) {
            java.util.List<Object> snap;
            try {
                snap = new ArrayList<>(c);
            } catch (Throwable t) {
                return any;
            }
            // 【20261223】就地按身份删（代理 List 走 removeIf 绕过被覆写的 remove；不换容器）
            if (ObjectIdentityPurge.removeIdentityInPlace(c, target) > 0) {
                any = true;
            }
            for (Object o : snap) {
                if (o != null && o != target && !(o instanceof Entity)) {
                    any |= purgeGraph(o, target, depth + 1, visited);
                }
            }
            return any;
        }
        String cn = node.getClass().getName();
        if (cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("sun.")
                || cn.startsWith("jdk.") || cn.startsWith("it.unimi.") || cn.startsWith("org.slf4j.")
                || cn.startsWith("com.google.") || cn.startsWith("org.apache.")) {
            return false;
        }
        for (Class<?> k = node.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            Field[] fs;
            try {
                fs = k.getDeclaredFields();
            } catch (Throwable t) {
                continue;
            }
            for (Field f : fs) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object v;
                try {
                    f.setAccessible(true);
                    v = f.get(node);
                } catch (Throwable t) {
                    continue;
                }
                if (v == null || v == target || v instanceof Entity) {
                    continue;
                }
                // 【20261223】★不换代理容器★：换容器会触发第三方完整性恢复（把代理/实体表重建回来，
                //   表现为"已摘 N 次仍在"）。这里只在其内部按对象身份就地删键，保留原容器对象。
                try {
                    if (v instanceof Map || v instanceof java.util.Collection
                            || v instanceof Int2ObjectMap) {
                        if (ObjectIdentityPurge.removeIdentityInPlace(v, target) > 0) {
                            any = true;
                        }
                    }
                } catch (Throwable ignored) {
                }
                any |= purgeGraph(v, target, depth + 1, visited);
            }
        }
        return any;
    }

    /** 【20261223】是否是第三方代理容器（名字含 proxy/wrapper/delegate，JDK 容器除外）。 */
    private static boolean isProxyContainer(Object o) {
        if (o == null) {
            return false;
        }
        String n = o.getClass().getName();
        if (n.startsWith("java.") || n.startsWith("it.unimi.")) {
            return false;
        }
        String l = n.toLowerCase(java.util.Locale.ROOT);
        // 【20261223-4】去掉 "某渲染实体"：不按特定对手类名判代理（该函数目前也无调用点）。
        return l.contains("proxy") || l.contains("wrapper") || l.contains("delegate");
    }

    /**
     * 【20261223】把字段上的代理容器换成干净原生容器（按对象身份剔除目标）。
     * 支持 Int2ObjectMap / Map / Collection（List、Set）；字段 final 用 Unsafe 写回。
     * @param changed [0] 置 true 表示已替换
     * @return 若替换成功返回新容器，否则返回原对象
     */
    private static Object replaceProxyContainer(Object owner, Field f, Object v, Entity target, boolean[] changed) {
        if (!isProxyContainer(v)) {
            return v;
        }
        try {
            Object fresh = null;
            if (v instanceof Int2ObjectMap<?> im) {
                it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Object> nf =
                        new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Object>(Math.max(8, im.size()));
                boolean hit = false;
                for (Int2ObjectMap.Entry<?> en : im.int2ObjectEntrySet()) {
                    if (en == null) {
                        continue;
                    }
                    if (en.getValue() == target) {
                        hit = true;
                    } else {
                        nf.put(en.getIntKey(), en.getValue());
                    }
                }
                if (hit) {
                    fresh = nf;
                }
            } else if (v instanceof Map<?, ?> m) {
                java.util.HashMap<Object, Object> nf =
                        new java.util.HashMap<Object, Object>(Math.max(8, m.size()));
                boolean hit = false;
                for (Map.Entry<?, ?> en : m.entrySet()) {
                    if (en == null) {
                        continue;
                    }
                    if (en.getValue() == target || en.getKey() == target) {
                        hit = true;
                        continue;
                    }
                    nf.put(en.getKey(), en.getValue());
                }
                if (hit) {
                    fresh = nf;
                }
            } else if (v instanceof java.util.Collection<?> c) {
                java.util.Collection<Object> nf = (v instanceof Set)
                        ? new java.util.HashSet<Object>(Math.max(8, c.size()))
                        : new ArrayList<Object>(Math.max(8, c.size()));
                boolean hit = false;
                for (Object o : c) {
                    if (o == target) {
                        hit = true;
                    } else {
                        nf.add(o);
                    }
                }
                if (hit) {
                    fresh = nf;
                }
            }
            if (fresh == null || !f.getType().isInstance(fresh)) {
                return v;
            }
            boolean ok = false;
            try {
                ok = UnsafeKit.setObjectField(owner, f, fresh);
            } catch (Throwable ignored) {
            }
            if (!ok) {
                try {
                    f.setAccessible(true);
                    f.set(owner, fresh);
                    ok = true;
                } catch (Throwable ignored) {
                }
            }
            if (ok) {
                changed[0] = true;
                return fresh;
            }
        } catch (Throwable ignored) {
        }
        return v;
    }

    /** 把 Level 上所有 EntityTickList（含对方替换的自定义子类）里的 target 按身份摘掉。 */
    private static boolean purgeTickLists(Level level, Entity target, Set<Object> visited) {
        boolean any = false;
        try {
            for (Class<?> k = level.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                Field[] fs;
                try {
                    fs = k.getDeclaredFields();
                } catch (Throwable t) {
                    continue;
                }
                for (Field f : fs) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    String tn = f.getType().getName();
                    if (!tn.endsWith("EntityTickList") && !tn.contains("TickList")) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object v = f.get(level);
                        if (v != null) {
                            any |= purgeGraph(v, target, 0, visited);
                        }
                    } catch (Throwable ignored) {
                        /* 允许：单个字段失败继续 */
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return any;
    }

    // ------------------------------------------------------------------ 【P0-1/P0-2】残留探测

    /**
     * 【P0-1/P0-2】只读探测：在客户端渲染枚举 + 原始实体存储对象图中寻找已处决目标的残影。
     * 不修改任何表；调用方可在主线程安全遍历后决定深摘。
     */
    public static List<Entity> findResidues(Level level, UUID uuid, int entityId,
                                            String className, String rootPkg, boolean classWide) {
        List<Entity> out = new ArrayList<Entity>();
        try {
            if (level == null) {
                return out;
            }
            Set<Entity> seen = Collections.newSetFromMap(new IdentityHashMap<Entity, Boolean>());
            // ① 渲染枚举（ClientLevel#entitiesForRendering；生产环境是 SRG 名 m_104735_，两种都试）
            try {
                Object r = null;
                for (String mn : new String[]{"entitiesForRendering", "m_104735_"}) {
                    try {
                        Method m = level.getClass().getMethod(mn);
                        r = m.invoke(level);
                        if (r != null) {
                            break;
                        }
                    } catch (Throwable ignored) {
                        /* 允许：换下一个候选名 */
                    }
                }
                if (r instanceof Iterable<?> it) {
                    for (Object o : it) {
                        if (o instanceof Entity e && matchesResidue(e, uuid, entityId, className, classWide)
                                && seen.add(e)) {
                            out.add(e);
                        }
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：专用服/类不可见 ⇒ 只扫原始存储 */
            }
            // ② 原始实体管理器 + tick 表对象图
            Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            Object storage = findField2(level, "TransientEntitySectionManager", "PersistentEntitySectionManager");
            if (storage != null) {
                collectGraphResidues(storage, uuid, entityId, className, classWide,
                        0, visited, seen, out);
            }
            collectTickListResidues(level, uuid, entityId, className, classWide, visited, seen, out);
        } catch (Throwable t) {
            SilentWatch.note("ClientGhostDrop.findResidues", t);
        }
        return out;
    }

    private static boolean matchesResidue(Entity e, UUID uuid, int entityId,
                                          String className, boolean classWide) {
        try {
            if (e == null) {
                return false;
            }
            String cn = e.getClass().getName();
            if (classWide && className != null
                    && (cn.equals(className) || cn.startsWith(className + "$"))) {
                return true;
            }
            if (uuid != null && uuid.equals(e.getUUID())) {
                return true;
            }
            if (entityId >= 0 && e.getId() == entityId
                    && (className == null || className.equals(cn))) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void collectGraphResidues(Object node, UUID uuid, int entityId, String className,
                                             boolean classWide, int depth, Set<Object> visited,
                                             Set<Entity> seen, List<Entity> out) {
        if (node == null || depth > 8) {
            return;
        }
        if (node instanceof Entity e) {
            if (matchesResidue(e, uuid, entityId, className, classWide) && seen.add(e)) {
                out.add(e);
            }
            return;
        }
        if (node instanceof Level) {
            return;
        }
        if (!visited.add(node)) {
            return;
        }
        if (node instanceof Map<?, ?> map) {
            List<Object> vals = new ArrayList<Object>();
            try {
                for (Map.Entry<?, ?> en : map.entrySet()) {
                    if (en == null) {
                        continue;
                    }
                    Object v = en.getValue();
                    if (v instanceof Entity e) {
                        if (matchesResidue(e, uuid, entityId, className, classWide) && seen.add(e)) {
                            out.add(e);
                        }
                    } else if (v != null) {
                        vals.add(v);
                    }
                }
            } catch (Throwable t) {
                return;
            }
            for (Object v : vals) {
                collectGraphResidues(v, uuid, entityId, className, classWide, depth + 1,
                        visited, seen, out);
            }
            return;
        }
        if (node instanceof Int2ObjectMap<?> im) {
            List<Object> vals = new ArrayList<Object>();
            try {
                for (Int2ObjectMap.Entry<?> en : im.int2ObjectEntrySet()) {
                    if (en == null) {
                        continue;
                    }
                    Object v = en.getValue();
                    if (v instanceof Entity e) {
                        if (matchesResidue(e, uuid, entityId, className, classWide) && seen.add(e)) {
                            out.add(e);
                        }
                    } else if (v != null) {
                        vals.add(v);
                    }
                }
            } catch (Throwable t) {
                return;
            }
            for (Object v : vals) {
                collectGraphResidues(v, uuid, entityId, className, classWide, depth + 1,
                        visited, seen, out);
            }
            return;
        }
        if (node instanceof Long2ObjectMap<?> lm) {
            List<Object> vals = new ArrayList<Object>();
            try {
                for (Long2ObjectMap.Entry<?> en : lm.long2ObjectEntrySet()) {
                    if (en == null) {
                        continue;
                    }
                    Object v = en.getValue();
                    if (v instanceof Entity e) {
                        if (matchesResidue(e, uuid, entityId, className, classWide) && seen.add(e)) {
                            out.add(e);
                        }
                    } else if (v != null) {
                        vals.add(v);
                    }
                }
            } catch (Throwable t) {
                return;
            }
            for (Object v : vals) {
                collectGraphResidues(v, uuid, entityId, className, classWide, depth + 1,
                        visited, seen, out);
            }
            return;
        }
        if (node instanceof java.util.Collection<?> c) {
            List<Object> snap;
            try {
                snap = new ArrayList<Object>(c);
            } catch (Throwable t) {
                return;
            }
            for (Object o : snap) {
                if (o instanceof Entity e) {
                    if (matchesResidue(e, uuid, entityId, className, classWide) && seen.add(e)) {
                        out.add(e);
                    }
                } else if (o != null) {
                    collectGraphResidues(o, uuid, entityId, className, classWide, depth + 1,
                            visited, seen, out);
                }
            }
            return;
        }
        String cn = node.getClass().getName();
        if (cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("sun.")
                || cn.startsWith("jdk.") || cn.startsWith("it.unimi.") || cn.startsWith("org.slf4j.")
                || cn.startsWith("com.google.") || cn.startsWith("org.apache.")) {
            return;
        }
        for (Class<?> k = node.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            Field[] fs;
            try {
                fs = k.getDeclaredFields();
            } catch (Throwable t) {
                continue;
            }
            for (Field f : fs) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object v;
                try {
                    f.setAccessible(true);
                    v = f.get(node);
                } catch (Throwable t) {
                    continue;
                }
                if (v instanceof Entity e) {
                    if (matchesResidue(e, uuid, entityId, className, classWide) && seen.add(e)) {
                        out.add(e);
                    }
                } else if (v != null) {
                    collectGraphResidues(v, uuid, entityId, className, classWide, depth + 1,
                            visited, seen, out);
                }
            }
        }
    }

    private static void collectTickListResidues(Level level, UUID uuid, int entityId,
                                                String className, boolean classWide,
                                                Set<Object> visited, Set<Entity> seen, List<Entity> out) {
        try {
            for (Class<?> k = level.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                Field[] fs;
                try {
                    fs = k.getDeclaredFields();
                } catch (Throwable t) {
                    continue;
                }
                for (Field f : fs) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    String tn = f.getType().getName();
                    if (!tn.endsWith("EntityTickList") && !tn.contains("TickList")) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object v = f.get(level);
                        if (v != null) {
                            collectGraphResidues(v, uuid, entityId, className, classWide, 0,
                                    visited, seen, out);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 在对象 o 的字段里找类型名含任一关键字的那个值（双端通用，不引用 client 类）。 */
    private static Object findField2(Object o, String k1, String k2) {
        try {
            for (Class<?> k = o.getClass(); k != null; k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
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
                    String n = v.getClass().getName();
                    if (n.contains(k1) || n.contains(k2)) {
                        return v;
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：找不到就返回 null */
        }
        return null;
    }
}
