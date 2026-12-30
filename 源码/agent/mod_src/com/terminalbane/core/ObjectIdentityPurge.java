package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

/**
 * 【修1034】**按对象身份**把实体从服务端各实体容器里摘干净（不看 id/UUID，不换容器对象）。
 *
 * <p>为什么需要（21:29 局两个"杀不掉"目标的共同缺口）：
 * <ul>
 *   <li>篡改型生物（外部模组）：`remove()` 被覆写成空 ⇒ 只能按对象身份删键；它的
 *       `ServerTickHandler` 一旦发现"换容器"就整表重建并进入永久反击态 ⇒ 绝对不能换容器；</li>
 *   <li>第三方终端（第三方终端）：`getId()/getUUID()` 每次调用都变（Bad* 工具类）⇒ 任何按
 *       id/uuid 的清除（含 StoragePurger 的 byId/byUuid 键路径）都会 miss。</li>
 * </ul>
 *
 * <p>做法（只删键、不换表、不调被覆写的 remove）：
 * <ol>
 *   <li>可见实体存储（`EntityLookup.byId/byUuid` 等 Map）按**值 == target** 删；</li>
 *   <li>`EntityTickList` 的 Int2ObjectMap/Set 按值删（先停 tick：不再自愈/写备份）；</li>
 *   <li>`EntitySectionStorage`（分区段容器）按值删；</li>
 *   <li>`ChunkMap` 的 tracking/可见表按值删；</li>
 *   <li>最后直写 `removalReason` 字段（`setRemoved` 被覆写也能生效）并广播移除包。</li>
 * </ol>
 *
 * <p>全部反射 + 单次调用 <b>≤ 8ms</b> 预算（{@link TimeBudget}），超时返回 partial，
 * 由调用方下一轮续做；只在 Server thread 跑。
 */
public final class ObjectIdentityPurge {

    /** 单次 strip 的时间预算（ms）。 */
    public static final int BUDGET_MS = 8;
    /** 反射遍历深度上限（防异常容器递归）。 */
    private static final int MAX_DEPTH = 6;   // 【修1037】外层 BadEntityTickList + 内层 Proxy* 两层代理

    private ObjectIdentityPurge() {
    }

    /** 摘除结果：changed=改过任何容器；still=仍在服务端实体表里（按对象身份判定）。 */
    public static final class Result {
        public final boolean changed;
        public final boolean still;
        public final boolean timedOut;
        public final int hits;

        Result(boolean changed, boolean still, boolean timedOut, int hits) {
            this.changed = changed;
            this.still = still;
            this.timedOut = timedOut;
            this.hits = hits;
        }

        public String line() {
            return "摘" + (changed ? "到" : "空") + "/" + hits + "处｜仍在表=" + still
                    + (timedOut ? "｜预算截断" : "");
        }
    }

    /** 按对象身份把 target 从 level 的各实体容器摘掉（不换容器、不调 remove）。 */
    public static Result strip(ServerLevel level, Entity target) {
        return strip(level, target, BUDGET_MS);
    }

    /** 【修1037】带预算的深度摘除（代理层多时给更大预算）。 */
    public static Result strip(ServerLevel level, Entity target, int budgetMs) {
        int[] hits = new int[]{0};
        boolean[] timedOut = new boolean[]{false};
        long deadline = TimeBudget.deadline(budgetMs);
        try {
            if (level == null || target == null) {
                return new Result(false, false, false, 0);
            }
            // ① 可见实体存储（byId/byUuid 等）
            hits[0] += stripStorage(level, target, deadline, timedOut);
            // 【修1150】★段存储走到底★（这是"摘了还在"的真根因，别再往对手身上推）
            //   旧代码第 ④ 步用 stripObject(sections, target, **1**, …)：深度 1 只到
            //   EntitySectionStorage#sections 那张 Long2ObjectMap，**永远碰不到实体本身**
            //   （sections → EntitySection → f_156827_ ClassInstanceMultiMap → f_13529_ List 共 4 层）。
            //   原版 PersistentEntitySectionManager.updateChunkStatus → startTracking →
            //   visibleEntityStorage.add 正是从段存储里把它加回可见表的 —— 纯原版代码、栈上无第三方帧、
            //   也不经过 addNewEntity（所以插入闸门一次都没命中）。摘不干净，就永远"杀了又回来"。
            hits[0] += EntityTablePurge.purge(level, target, 24);
            // ② tick 表（先停 tick：篡改型生物/第三方终端都不再自愈/重加）
            Object tick = findFieldByType(level, "EntityTickList");
            if (tick != null && !TimeBudget.expired(deadline)) {
                hits[0] += stripObject(tick, target, 1, deadline, timedOut, new java.util.HashSet<Object>());
            }
            // ③ ChunkMap 跟踪表（便宜，先做）
            Object chunkMap = findFieldByType(level, "ChunkMap");
            if (chunkMap != null && !TimeBudget.expired(deadline)) {
                hits[0] += stripObject(chunkMap, target, 1, deadline, timedOut, new java.util.HashSet<Object>());
            }
            // ④ 分区段容器：**已由 ① 里的 EntityTablePurge 按读路径走到底**（深度 1 的旧写法是空转，
            //    修1150 实测 hits 恒为 1 就是它——只摘了 byUuid，段里的副本一个没动）。
            //    这里不再重复扫，省下的预算留给上面两步。
            // ⑤ 直写移除态（setRemoved 被空覆写的目标靠这一步；只写字段）
            try {
                Suppressor.forceRemovedReason(target);
            } catch (Throwable t) {
                SilentWatch.note("ObjectIdentityPurge.forceRemovedReason", t);
            }
            // 【本轮修复】stillPresent 必须与 strip 共用同一截止时间；旧版无预算深扫（containsValue 递归）
            //   在收容回环里把服务端线程卡死 26–37 秒（17:22 局冻结的直接原因）。
            boolean still = stillPresent(level, target, deadline);
            return new Result(hits[0] > 0, still, timedOut[0], hits[0]);
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.strip", t);
            return new Result(hits[0] > 0, true, timedOut[0], hits[0]);
        }
    }

    /** 【修1034】只停 tick（先把目标从 EntityTickList 摘掉，再清备份/删键；不换容器）。 */
    public static boolean stopTick(ServerLevel level, Entity target) {
        try {
            if (level == null || target == null) {
                return false;
            }
            Object tick = findFieldByType(level, "EntityTickList");
            if (tick == null) {
                return false;
            }
            boolean[] timedOut = new boolean[]{false};
            int n = stripObject(tick, target, 1, TimeBudget.deadline(BUDGET_MS),
                    timedOut, new java.util.HashSet<Object>());
            // 【修1290】按身份清容器之外，再直呼一次原版 remove(Entity)：
            //   BossEntity 那类把 removal 架空的对手，EntityTickList 是唯一还肯"照 id 删"的原版入口
            n += callTickRemove(tick, target) ? 1 : 0;
            return n > 0;
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.stopTick", t);
            return false;
        }
    }

    /**
     * 【修1290】直呼 tick 表的删实体方法；【20261223-4】不再按形状盲调（EntityTickList 同时有
     * add(Entity)/remove(Entity)，getMethods() 顺序无保证，盲调可能把目标**重新塞回** tick 表还报成功）。
     * <p>只认原版映射名/常见删法名（m_156912_/remove/含 remove|delete|discard|erase），并在调用后用
     * 身份回读复核：目标真不在了才算成功。
     */
    private static boolean callTickRemove(Object tick, Entity target) {
        if (tick == null || target == null) {
            return false;
        }
        try {
            java.lang.reflect.Method pick = null;
            java.lang.reflect.Method fallback = null;
            for (java.lang.reflect.Method m : tick.getClass().getMethods()) {
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length != 1 || !ps[0].isInstance(target)) {
                    continue;
                }
                Class<?> rt = m.getReturnType();
                if (rt != void.class && rt != boolean.class && rt != Boolean.class) {
                    continue;
                }
                String n = m.getName();
                if ("m_156912_".equals(n) || "remove".equals(n)) {
                    pick = m;
                    break;
                }
                String l = n.toLowerCase(java.util.Locale.ROOT);
                if (fallback == null && (l.contains("remove") || l.contains("delete")
                        || l.contains("discard") || l.contains("erase"))) {
                    fallback = m;
                }
            }
            java.lang.reflect.Method use = pick != null ? pick : fallback;
            if (use == null) {
                return false;
            }
            use.setAccessible(true);
            use.invoke(tick, target);
            // 只以"真的不在了"为成功（不看被覆写的返回值 / 不看方法名）
            return !containsValue(tick, target, 2, TimeBudget.deadline(8));
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.callTickRemove", t);
        }
        return false;
    }

    /** 【修1037】按对象身份清 Level 自身的集合/映射字段（navigatingMobs 等；外层 BadEntityTickList 也在此列）。 */
    public static int stripLevelFields(ServerLevel level, Entity target) {
        try {
            if (level == null || target == null) {
                return 0;
            }
            int n = 0;
            for (Class<?> c = level.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                        continue;
                    }
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(level);
                    } catch (Throwable t) {
                        continue;   // 允许：不可读字段跳过
                    }
                    n += removeValue(v, target);
                    // 自研容器（ProxySetForSeenBy 等）不是 Map/Set 接口 ⇒ 挖一层真实内部表
                    if (v != null && !(v instanceof java.util.Collection<?>) && !(v instanceof Map<?, ?>)) {
                        n += stripObject(v, target, 1, TimeBudget.deadline(BUDGET_MS),
                                new boolean[]{false}, new java.util.HashSet<Object>());
                    }
                }
            }
            return n;
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.stripLevelFields", t);
            return 0;
        }
    }

    /**
     * 【修1037】★世界身份核验★：按**对象身份**确认 target 已不在服务端实体枚举/各层容器里。
     * <p>纪律：绝不读 isRemoved/isAlive/getUUID/getId（三类不死对手把它们全覆写了）；
     * 读不到/判不了 ⇒ 返回 false（宁可下一轮重试，不谎报成功）。
     */
    public static boolean verifyGone(ServerLevel level, Entity target) {
        boolean[] ok = new boolean[]{false};
        long deadline = TimeBudget.deadline(BUDGET_MS + 8);
        try {
            if (level == null || target == null) {
                return false;
            }
            for (Entity e : StoragePurger.copyAll(level.getAllEntities())) {
                if (TimeBudget.expired(deadline)) {
                    return false;
                }
                if (e == target) {
                    return false;
                }
            }
            if (stillPresent(level, target, deadline)) {
                return false;
            }
            // Level 自身字段（navigatingMobs / entityTickList / 自研代理集合）
            for (Class<?> c = level.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                        continue;
                    }
                    if (TimeBudget.expired(deadline)) {
                        return false;
                    }
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(level);
                    } catch (Throwable t) {
                        continue;   // 允许：不可读字段按"无法核验"由 deadline/下一轮重试兜底
                    }
                    if (containsValue(v, target, 3, deadline)) {
                        return false;
                    }
                }
            }
            ok[0] = true;
            return true;
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.verifyGone", t);
            return false;
        }
    }

    /** 【修1038】快速停 tick（≤5ms，只删 tick 表内部直接容器；不递归 Level 全字段）。 */
    public static boolean stopTickFast(ServerLevel level, Entity target, int budgetMs) {
        try {
            if (level == null || target == null) {
                return false;
            }
            Object tick = findFieldByType(level, "EntityTickList");
            if (tick == null) {
                return false;
            }
            long deadline = TimeBudget.deadline(budgetMs <= 0 ? 5 : budgetMs);
            boolean[] timedOut = new boolean[]{false};
            int n = stripObject(tick, target, 1, deadline, timedOut, new java.util.HashSet<Object>());
            n += callTickRemove(tick, target) ? 1 : 0;   // 【修1290】原版 remove(Entity) 再兜一刀
            return n > 0;
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.stopTickFast", t);
            return false;
        }
    }

    /** 【修1038】浅层 Level 字段清理（只删直接 Map/Set 值 == target；不递归，≤1ms）。 */
    public static int stripLevelShallow(ServerLevel level, Entity target) {
        try {
            if (level == null || target == null) {
                return 0;
            }
            int n = 0;
            for (Class<?> c = level.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                        continue;
                    }
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(level);
                    } catch (Throwable t) {
                        continue;   // 允许：不可读字段跳过
                    }
                    n += removeValue(v, target);
                }
            }
            return n;
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.stripLevelShallow", t);
            return 0;
        }
    }

    /**
     * 【修1038】★快速世界身份核验★（收容成功判据）：只认"实体枚举 + byId/byUuid/存储 + 分区"，
     * **不把 tick 表/导航表残留当作失败**（篡改型Boss的 tick 已被 suppress mixin 停掉，删不净不影响用户看到/杀掉）。
     */
    public static boolean verifyGoneFast(ServerLevel level, Entity target) {
        try {
            if (level == null || target == null) {
                return false;
            }
            long deadline = TimeBudget.deadline(10);
            for (Entity e : StoragePurger.copyAll(level.getAllEntities())) {
                if (TimeBudget.expired(deadline)) {
                    return false;
                }
                if (e == target) {
                    return false;
                }
            }
            Object storage = findFieldByType(level, "PersistentEntitySectionManager", "TransientEntitySectionManager");
            if (storage != null) {
                Object inner = findFieldByType(storage, "EntityLookup", "EntityStorage");
                if (inner != null && containsValue(inner, target, 3, deadline)) {
                    return false;
                }
            }
            // 【修1038】分区段残留不算失败：只要 visible 主表（getAllEntities + byId/byUuid）已摘净，
            //   实体就不会被选择器/渲染/追踪找到；分区清理由 purge 阶段继续尽力做。
            return true;
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.verifyGoneFast", t);
            return false;
        }
    }

    /** 按对象身份判断目标是否还在服务端实体表（不读 isRemoved/getId/getUUID 这些可被覆写的口）。 */
    public static boolean stillPresent(ServerLevel level, Entity target) {
        return stillPresent(level, target, TimeBudget.deadline(8));
    }

    /**
     * 【本轮修复】带截止时间的 stillPresent：整次判活都受 deadline 约束；判不了/超时一律按"还在"（保守），
     * 防止 containsValue 对象图深扫在收容回环里无限拖住服务端线程。
     */
    public static boolean stillPresent(ServerLevel level, Entity target, long deadline) {
        try {
            if (level == null || target == null) {
                return false;
            }
            if (TimeBudget.expired(deadline)) {
                return true;
            }
            Object storage = findFieldByType(level, "PersistentEntitySectionManager", "TransientEntitySectionManager");
            if (storage != null) {
                Object inner = findFieldByType(storage, "EntityLookup", "EntityStorage");
                if (inner != null && containsValue(inner, target, 3, deadline)) {
                    return true;
                }
            }
            if (TimeBudget.expired(deadline)) {
                return true;
            }
            Object sections = findFieldByType(level, "EntitySectionStorage");
            if (sections != null && containsValue(sections, target, 3, deadline)) {
                return true;
            }
            if (TimeBudget.expired(deadline)) {
                return true;
            }
            Object tick = findFieldByType(level, "EntityTickList");
            return tick == null || containsValue(tick, target, 3, deadline);
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.stillPresent", t);
            return true;   // 判不了按"还在"处理（宁可下一轮重试，也不谎报成功）
        }
    }

    // ------------------------------------------------------------------ 反射工具

    private static int stripStorage(ServerLevel level, Entity target, long deadline, boolean[] timedOut) {
        try {
            Object storage = findFieldByType(level, "PersistentEntitySectionManager", "TransientEntitySectionManager");
            Object inner = storage == null ? null : findFieldByType(storage, "EntityLookup", "EntityStorage");
            int n = 0;
            if (inner != null) {
                for (Field f : inner.getClass().getDeclaredFields()) {
                    if (TimeBudget.expired(deadline)) {
                        timedOut[0] = true;
                        break;
                    }
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(inner);
                    } catch (Throwable t) {
                        continue;   // 允许：只读/不可访问字段跳过
                    }
                    n += removeValue(v, target);
                }
            }
            // 【修1102 · 审查 P2】「摘空/0处」兜底：上面是按**类名关键字**两层找容器，
            //   一旦某个版本的 Level 字段层级变了（或容器被第三方换成子类），第一轮就摘 0 处。
            //   这里再扫一遍 level 自身的全部字段（深度 1）：任何 Map/Collection/数组里躺着同一对象身份 ⇒ 摘。
            //   成本：只在"上面一处都没摘到"时跑，且只扫 level 的直接字段（≤40 个）。
            if (n == 0 && !TimeBudget.expired(deadline)) {
                for (Class<?> c = level.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) {
                        if (TimeBudget.expired(deadline)) {
                            timedOut[0] = true;
                            break;
                        }
                        Object v;
                        try {
                            f.setAccessible(true);
                            v = f.get(level);
                        } catch (Throwable t) {
                            continue;
                        }
                        n += removeValue(v, target);
                    }
                }
            }
            return n;
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.stripStorage", t);
            return 0;
        }
    }

    /** 从任意容器/对象图里按对象身份删 target（深度受限 + deadline）。 */
    private static int stripObject(Object root, Entity target, int depth, long deadline,
                                   boolean[] timedOut, java.util.Set<Object> visited) {
        if (root == null || depth > MAX_DEPTH) {
            return 0;
        }
        if (TimeBudget.expired(deadline)) {
            timedOut[0] = true;
            return 0;
        }
        if (!visited.add(root)) {
            return 0;
        }
        int n = removeValue(root, target);
        try {
            for (Class<?> c = root.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                        continue;
                    }
                    if (TimeBudget.expired(deadline)) {
                        timedOut[0] = true;
                        return n;
                    }
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(root);
                    } catch (Throwable t) {
                        continue;   // 允许：不可读字段跳过
                    }
                    n += stripObject(v, target, depth + 1, deadline, timedOut, visited);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.stripObject", t);
        }
        return n;
    }

    /** 容器本身若按值含 target 就删（Map/Set/Int2ObjectMap/数组不碰）。 */
    private static int removeValue(Object container, Entity target) {
        return removeIdentityInPlace(container, target);
    }

    /**
     * 【20261223】**就地**按对象身份从容器里删 target（绝不替换容器对象、不调被覆写的 remove）。
     * <p>第三方代理多为「继承并覆写 remove/clear」：整容器替换会触发其完整性反击
     * （日志：维度集合被篡改→从备份重建→永久清场）。这里改用不经过虚方法 remove 的删除路径：
     * <ul>
     *   <li>java.util.Map：entrySet 迭代器 remove（HashMap 子类走私有 removeNode）；</li>
     *   <li>fastutil Int2ObjectMap：int2ObjectEntrySet 迭代器 remove（走私有 removeEntry）；</li>
     *   <li>Collection：迭代器 remove / removeIf（ArrayList 子类的 removeIf 直改内部数组），
     *       都删不动时再沿代理类的**委托字段**找内部真身容器删；全程保留原容器对象。</li>
     * </ul>
     * @return 实际删掉的条目数（只看 size 变化，不信被覆写的返回值）
     */
    public static int removeIdentityInPlace(Object container, Object target) {
        if (container == null || target == null) {
            return 0;
        }
        try {
            if (container instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> im) {
                int before = im.size();
                try {
                    java.util.Iterator<? extends it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?>> it =
                            im.int2ObjectEntrySet().iterator();
                    int guard = 0;
                    while (it.hasNext() && guard++ < 100000) {
                        int sz = im.size();
                        it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?> en = it.next();
                        if (en != null && en.getValue() == target) {
                            it.remove();
                            if (im.size() >= sz) {
                                break;   // 删了但 size 没缩 ⇒ 被覆写拦截，立刻停（防刷屏/死循环）
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                int removed = before - im.size();
                if (removed > 0) {
                    return removed;
                }
                return removeInDelegateFields(container, target, 0);
            }
            if (container instanceof Map<?, ?> map) {
                int before = map.size();
                try {
                    java.util.Iterator<? extends Map.Entry<?, ?>> it = map.entrySet().iterator();
                    int guard = 0;
                    while (it.hasNext() && guard++ < 100000) {
                        int sz = map.size();
                        Map.Entry<?, ?> en = it.next();
                        if (en != null && en.getValue() == target) {
                            it.remove();
                            if (map.size() >= sz) {
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                int removed = before - map.size();
                if (removed > 0) {
                    return removed;
                }
                return removeInDelegateFields(container, target, 0);
            }
            if (container instanceof java.util.Collection<?> c) {
                // 【20261223-2】★第三方 List/Collection 绝不调 iterator().remove()/removeIf()★
                //   实机 13:16 局：代理 List 的 iterator/remove 被覆写，删不掉还反复触发 remove(int)
                //   ⇒ 单次调用刷出 10 万行日志、服务端线程卡死、整条处决链走不完（87MB 日志）。
                //   改为直接操作 ArrayList 的 elementData/size 原字段（UnsafeKit），完全绕开被覆写方法。
                boolean foreign = isProxyContainer(c)
                        || !(c.getClass().getName().startsWith("java.")
                        || c.getClass().getName().startsWith("it.unimi."));
                if (foreign) {
                    int viaArr = UnsafeKit.removeFromArrayList(c, target);
                    if (viaArr > 0) {
                        return viaArr;
                    }
                    // 拿不到内部数组（非 ArrayList 的代理）：只沿委托字段找真身容器，绝不调它的 remove
                    return removeInDelegateFields(container, target, 0);
                }
                int before = c.size();
                try {
                    java.util.Iterator<?> it = c.iterator();
                    int guard = 0;
                    int cap = Math.min(4096, before * 2 + 16);
                    while (it.hasNext() && guard++ < cap) {
                        if (it.next() == target) {
                            it.remove();
                            if (c.size() >= before) {
                                break;   // 删了但 size 没变 ⇒ 该容器不认这个删法，别再循环
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                int removed = before - c.size();
                if (removed > 0) {
                    return removed;
                }
                try {
                    c.removeIf(o -> o == target);
                } catch (Throwable ignored) {
                }
                removed = before - c.size();
                if (removed > 0) {
                    return removed;
                }
                return removeInDelegateFields(container, target, 0);
            }
            if (container instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> lm) {
                int before = lm.size();
                try {
                    java.util.Iterator<? extends it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<?>> it =
                            lm.long2ObjectEntrySet().iterator();
                    int guard = 0;
                    while (it.hasNext() && guard++ < 100000) {
                        int sz = lm.size();
                        it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<?> en = it.next();
                        if (en != null && en.getValue() == target) {
                            it.remove();
                            if (lm.size() >= sz) {
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                int removed = before - lm.size();
                if (removed > 0) {
                    return removed;
                }
                return removeInDelegateFields(container, target, 0);
            }
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.removeIdentityInPlace", t);
        }
        return 0;
    }

    // ------------------------------------------------------------------ 20261223-4：按谓词安全就地删

    /**
     * 【20261223-4】按谓词就地删 Collection 元素：第三方 ArrayList（含子类）直接改 elementData；
     * 其它第三方先拆委托字段；实在拆不到才退到带 guard+size 校验的迭代器（被拦一次就停）。
     * JDK/fastutil 容器同样用带 guard+size 校验的迭代器（不调 removeIf）。
     */
    public static int removeElementsIfInPlace(Object container, Predicate<Object> match) {
        if (container == null || match == null) {
            return 0;
        }
        try {
            if (!(container instanceof Collection<?> c)) {
                return removeElementsInDelegateFields(container, match, 0);
            }
            String cn = container.getClass().getName();
            boolean jdk = cn.startsWith("java.") || cn.startsWith("it.unimi.");
            if (!jdk) {
                int viaArr = UnsafeKit.removeWhereFromArrayList(container, match);
                if (viaArr > 0) {
                    return viaArr;
                }
                int viaDel = removeElementsInDelegateFields(container, match, 0);
                if (viaDel > 0) {
                    return viaDel;
                }
            }
            int before = c.size();
            int guard = 0;
            int cap = Math.min(200000, Math.max(64, before * 2 + 16));
            try {
                java.util.Iterator<?> it = c.iterator();
                while (it.hasNext() && guard++ < cap) {
                    if ((guard & 63) == 0 && TimeBudget.scopeExpired()) {
                        TimeBudget.trip("ObjectIdentityPurge.elements");
                        break;
                    }
                    int sz = c.size();
                    Object o = it.next();
                    if (match.test(o)) {
                        it.remove();          // 第三方代理：被覆写时不缩 size ⇒ 下面立刻 break（最多多拦一次）
                        if (c.size() >= sz) {
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return Math.max(0, before - c.size());
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.removeElementsIfInPlace", t);
            return 0;
        }
    }

    /**
     * 【20261223-4】按谓词就地删 Map/Int2ObjectMap 条目（key/value 都交给谓词）：
     * 代理先拆委托字段，再退到带 guard+size 校验的迭代器；返回以 size 变化为准。
     */
    public static int removeEntriesIfInPlace(Object container, BiPredicate<Object, Object> match) {
        if (container == null || match == null) {
            return 0;
        }
        try {
            if (container instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> im) {
                if (isProxyContainer(container)) {
                    int viaDel = removeEntriesInDelegateFields(container, match, 0);
                    if (viaDel > 0) {
                        return viaDel;
                    }
                }
                return removeInt2Entries(im, match);
            }
            if (container instanceof Map<?, ?> map) {
                if (isProxyContainer(container)) {
                    int viaDel = removeEntriesInDelegateFields(container, match, 0);
                    if (viaDel > 0) {
                        return viaDel;
                    }
                }
                return removeMapEntries(map, match);
            }
            return removeEntriesInDelegateFields(container, match, 0);
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.removeEntriesIfInPlace", t);
            return 0;
        }
    }

    private static int removeInt2Entries(it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> im,
                                         BiPredicate<Object, Object> match) {
        int before;
        try {
            before = im.size();
        } catch (Throwable t) {
            return 0;
        }
        int guard = 0;
        int cap = Math.min(200000, Math.max(64, before * 2 + 16));
        try {
            java.util.Iterator<? extends it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?>> it =
                    im.int2ObjectEntrySet().iterator();
            while (it.hasNext() && guard++ < cap) {
                if ((guard & 63) == 0 && TimeBudget.scopeExpired()) {
                    TimeBudget.trip("ObjectIdentityPurge.int2entries");
                    break;
                }
                int sz = im.size();
                it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?> en = it.next();
                if (en != null && match.test(Integer.valueOf(en.getIntKey()), en.getValue())) {
                    it.remove();
                    if (im.size() >= sz) {
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            return Math.max(0, before - im.size());
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int removeMapEntries(Map<?, ?> map, BiPredicate<Object, Object> match) {
        int before;
        try {
            before = map.size();
        } catch (Throwable t) {
            return 0;
        }
        int guard = 0;
        int cap = Math.min(200000, Math.max(64, before * 2 + 16));
        try {
            java.util.Iterator<? extends Map.Entry<?, ?>> it = map.entrySet().iterator();
            while (it.hasNext() && guard++ < cap) {
                if ((guard & 63) == 0 && TimeBudget.scopeExpired()) {
                    TimeBudget.trip("ObjectIdentityPurge.entries");
                    break;
                }
                int sz = map.size();
                Map.Entry<?, ?> en = it.next();
                if (en != null && match.test(en.getKey(), en.getValue())) {
                    it.remove();
                    if (map.size() >= sz) {
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            return Math.max(0, before - map.size());
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 拆代理类的非静态容器字段（委派型 Collection 代理）；只下钻 2 层，不碰 JDK/原版/我方类。 */
    private static int removeElementsInDelegateFields(Object wrapper, Predicate<Object> match, int depth) {
        if (wrapper == null || depth > 2) {
            return 0;
        }
        try {
            String cn = wrapper.getClass().getName();
            if (cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("jdk.")
                    || cn.startsWith("it.unimi.") || cn.startsWith("net.minecraft.")
                    || cn.startsWith("com.terminalbane.")) {
                return 0;
            }
            for (Class<?> k = wrapper.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                String kn = k.getName();
                if (kn.startsWith("java.") || kn.startsWith("it.unimi.") || kn.startsWith("net.minecraft.")) {
                    break;
                }
                for (Field f : k.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                        continue;
                    }
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(wrapper);
                    } catch (Throwable t) {
                        continue;
                    }
                    if (v == null || v == wrapper) {
                        continue;
                    }
                    int n = 0;
                    if (v instanceof Collection) {
                        n = removeElementsIfInPlace(v, match);
                    } else if (v instanceof Map || v instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                        n = removeEntriesIfInPlace(v, (k2, v2) -> match.test(v2));
                    } else if (depth < 2) {
                        n = removeElementsInDelegateFields(v, match, depth + 1);
                    }
                    if (n > 0) {
                        return n;
                    }
                }
            }
            return 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 拆代理类的非静态 Map/Int2ObjectMap 字段（委派型 Map 代理）；只下钻 2 层，不碰 JDK/原版/我方类。 */
    private static int removeEntriesInDelegateFields(Object wrapper, BiPredicate<Object, Object> match, int depth) {
        if (wrapper == null || depth > 2) {
            return 0;
        }
        try {
            String cn = wrapper.getClass().getName();
            if (cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("jdk.")
                    || cn.startsWith("it.unimi.") || cn.startsWith("net.minecraft.")
                    || cn.startsWith("com.terminalbane.")) {
                return 0;
            }
            for (Class<?> k = wrapper.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                String kn = k.getName();
                if (kn.startsWith("java.") || kn.startsWith("it.unimi.") || kn.startsWith("net.minecraft.")) {
                    break;
                }
                for (Field f : k.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                        continue;
                    }
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(wrapper);
                    } catch (Throwable t) {
                        continue;
                    }
                    if (v == null || v == wrapper) {
                        continue;
                    }
                    int n = 0;
                    if (v instanceof Map || v instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                        n = removeEntriesIfInPlace(v, match);
                    } else if (depth < 2) {
                        n = removeEntriesInDelegateFields(v, match, depth + 1);
                    }
                    if (n > 0) {
                        return n;
                    }
                }
            }
            return 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 沿代理类的非 JDK 字段找内部真身容器并就地删（委派型代理；继承型代理在这里自然跳过）。 */
    private static int removeInDelegateFields(Object wrapper, Object target, int depth) {
        if (wrapper == null || depth > 2) {
            return 0;
        }
        try {
            String cn = wrapper.getClass().getName();
            if (cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("jdk.")
                    || cn.startsWith("it.unimi.") || cn.startsWith("net.minecraft.")
                    || cn.startsWith("com.google.") || cn.startsWith("org.slf4j.")) {
                return 0;
            }
            for (Class<?> k = wrapper.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                String kn = k.getName();
                if (kn.startsWith("java.") || kn.startsWith("it.unimi.")
                        || kn.equals("net.minecraft.util.ClassInstanceMultiMap")) {
                    break;
                }
                for (Field f : k.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                            || f.getType().isPrimitive()) {
                        continue;
                    }
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(wrapper);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    if (v == null || v == wrapper || v == target) {
                        continue;
                    }
                    int n = removeIdentityInPlace(v, target);
                    if (n > 0) {
                        return n;
                    }
                    n = removeInDelegateFields(v, target, depth + 1);
                    if (n > 0) {
                        return n;
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.removeInDelegateFields", t);
        }
        return 0;
    }

    /** 按 key 就地删一项（不调被覆写的 remove；用于 ChunkMap/trackedEntities 等按 id 存的表）。 */
    public static boolean removeKeyInPlace(Object container, Object key) {
        if (container == null || key == null) {
            return false;
        }
        try {
            if (container instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> im) {
                try {
                    int want = ((Number) key).intValue();
                    int before = im.size();
                    int guard = 0;
                    int cap = Math.min(200000, Math.max(64, before * 2 + 16));
                    java.util.Iterator<? extends it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?>> it =
                            im.int2ObjectEntrySet().iterator();
                    while (it.hasNext() && guard++ < cap) {
                        int sz = im.size();
                        it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?> en = it.next();
                        if (en != null && en.getIntKey() == want) {
                            it.remove();
                            if (im.size() >= sz) {
                                break;
                            }
                        }
                    }
                    if (im.size() < before) {
                        return true;
                    }
                } catch (Throwable ignored) {
                }
                // 不信任代理的 containsKey：非代理才用它判"键已不在"；代理先拆委托字段
                if (!isProxyContainer(container)) {
                    try {
                        if (!im.containsKey(((Number) key).intValue())) {
                            return true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return removeKeyInDelegateFields(container, key, 0);
            }
            if (container instanceof Map<?, ?> map) {
                int before;
                try {
                    before = map.size();
                } catch (Throwable t) {
                    return false;
                }
                try {
                    java.util.Iterator<? extends Map.Entry<?, ?>> it = map.entrySet().iterator();
                    int guard = 0;
                    int cap = Math.min(200000, Math.max(64, before * 2 + 16));
                    while (it.hasNext() && guard++ < cap) {
                        int sz = map.size();
                        Map.Entry<?, ?> en = it.next();
                        if (en != null && (en.getKey() == key || (key != null && key.equals(en.getKey())))) {
                            it.remove();
                            if (map.size() >= sz) {
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                int after;
                try {
                    after = map.size();
                } catch (Throwable t) {
                    after = before;
                }
                if (after < before) {
                    return true;
                }
                if (!isProxyContainer(container)) {
                    try {
                        if (!map.containsKey(key)) {
                            return true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                // 委托型代理：内部真身
                return removeKeyInDelegateFields(container, key, 0);
            }
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.removeKeyInPlace", t);
        }
        return false;
    }

    private static boolean removeKeyInDelegateFields(Object wrapper, Object key, int depth) {
        if (wrapper == null || depth > 2) {
            return false;
        }
        try {
            String cn = wrapper.getClass().getName();
            if (cn.startsWith("java.") || cn.startsWith("it.unimi.") || cn.startsWith("net.minecraft.")
                    || cn.startsWith("com.google.") || cn.startsWith("org.slf4j.")) {
                return false;
            }
            for (Field f : wrapper.getClass().getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                    continue;
                }
                f.setAccessible(true);
                Object v = f.get(wrapper);
                if (v == null || v == wrapper) {
                    continue;
                }
                if (v instanceof Map || v instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                    if (removeKeyInPlace(v, key)) {
                        return true;
                    }
                }
                if (removeKeyInDelegateFields(v, key, depth + 1)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 这个容器是否是第三方代理（按来源/类名判定，不点名任何具体类）：换容器会触发完整性反击，必须原地删。 */
    public static boolean isProxyContainer(Object o) {
        if (o == null) {
            return false;
        }
        try {
            String n = o.getClass().getName();
            if (n.startsWith("java.") || n.startsWith("javax.") || n.startsWith("jdk.")
                    || n.startsWith("it.unimi.") || n.startsWith("com.google.")
                    || n.startsWith("org.slf4j.") || n.startsWith("org.apache.")
                    || n.startsWith("com.terminalbane.")) {
                return false;
            }
            if (n.equals("net.minecraft.util.ClassInstanceMultiMap")
                    || n.equals("net.minecraft.world.level.entity.EntityLookup")) {
                return false;
            }
            String l = n.toLowerCase(java.util.Locale.ROOT);
            if (l.contains("proxy") || l.contains("wrapper") || l.contains("delegate")) {
                return true;
            }
            Class<?> c = o.getClass();
            return ClassOrigin.fromMods(c) || ClassOrigin.fromWritable(c);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 目标是否仍在某维度的 tick 表里（按对象身份；用于判断能否提前收工）。 */
    public static boolean tickContains(ServerLevel level, Entity target) {
        try {
            if (level == null || target == null) {
                return false;
            }
            Object tick = findFieldByType(level, "EntityTickList");
            return tick != null && containsValue(tick, target, 2, TimeBudget.deadline(8));
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.tickContains", t);
            return true;   // 判不了按"还在"（宁可继续推进 L2-L7）
        }
    }

    private static boolean containsValue(Object root, Entity target, int depth) {
        return containsValue(root, target, depth, TimeBudget.deadline(8), new int[]{0});
    }

    /**
     * 【本轮修复】带截止时间/步数上限的对象图判活。
     * <p><b>语义</b>：返回 true 表示“在/判不了（超时，按仍在处理）”，false 才表示“确定不在”。
     * 所有调用点都用 true 做保守判定（stillPresent/verifyGone/verifyGoneFast/tickContains/callTickRemove），
     * 所以超时返回 true 不会误报“已清干净”，只会让下一轮继续核验。
     * 旧实现无预算、无步数上限：EntityLookup → 多层容器/段存储的深度递归在收容回环里能跑十几秒以上，
     * 17:22 局服务端线程卡死 26–37 秒即由此而来。
     */
    private static boolean containsValue(Object root, Entity target, int depth, long deadline) {
        return containsValue(root, target, depth, deadline, new int[]{0});
    }

    private static boolean containsValue(Object root, Entity target, int depth, long deadline, int[] steps) {
        if (root == null || depth < 0) {
            return false;
        }
        if (root == target) {
            return true;
        }
        if ((++steps[0] & 63) == 0
                && (steps[0] > 200000 || (deadline > 0L && TimeBudget.expired(deadline)))) {
            return true;   // 判不了按“还在”（保守）
        }
        if (root instanceof Map<?, ?> map) {
            int n = 0;
            for (Object v : map.values()) {
                if (v == target) {
                    return true;
                }
                if ((++n & 1023) == 0 && (deadline > 0L && TimeBudget.expired(deadline))) {
                    return true;
                }
            }
            return false;
        }
        if (root instanceof java.util.Set<?> set) {
            int n = 0;
            for (Object v : set) {
                if (v == target) {
                    return true;
                }
                if ((++n & 1023) == 0 && (deadline > 0L && TimeBudget.expired(deadline))) {
                    return true;
                }
            }
            return false;
        }
        if (root instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> im) {
            int n = 0;
            for (Object v : im.values()) {
                if (v == target) {
                    return true;
                }
                if ((++n & 1023) == 0 && (deadline > 0L && TimeBudget.expired(deadline))) {
                    return true;
                }
            }
            return false;
        }
        if (depth == 0) {
            return false;
        }
        for (Class<?> c = root.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                    continue;
                }
                if (deadline > 0L && TimeBudget.expired(deadline)) {
                    return true;   // 判不了按“还在”
                }
                try {
                    f.setAccessible(true);
                    if (containsValue(f.get(root), target, depth - 1, deadline, steps)) {
                        return true;
                    }
                } catch (Throwable t) {
                    continue;   // 允许：读不到的字段按不存在处理（下一轮还会重试）
                }
            }
        }
        return false;
    }

    /** 在对象字段里找"值类型名含关键字"的那个值（不引用具体类，双端安全）。 */
    private static Object findFieldByType(Object o, String... keys) {
        try {
            for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(o);
                    } catch (Throwable t) {
                        continue;
                    }
                    if (v == null) {
                        continue;
                    }
                    String n = v.getClass().getName();
                    for (String k : keys) {
                        if (n.contains(k)) {
                            return v;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ObjectIdentityPurge.findFieldByType", t);
        }
        return null;
    }
}
