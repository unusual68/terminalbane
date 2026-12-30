package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

/**
 * 【车45FE-F · 修623】追踪 / 分区对齐器。
 *
 * <p><b>为什么需要</b>（2026-10-04 实机三连症状）：生物<b>动不了</b>、被打<b>不闪红</b>、<b>掉落物捡不了</b>。
 * 这三件事共用一个前提：<b>服务端要把这个实体当成“受追踪对象”</b>。
 * <ul>
 *   <li>动不了 / 不闪红 ⇒ `ChunkMap.entityMap` 里没有它（没追踪）⇒ `ServerEntity` 不会发位置/受伤包；</li>
 *   <li>捡不了 ⇒ 玩家 tick 用 AABB 扫“分区多值索引”找掉落物，而分区账本错位
 *       （`Entity ... wasn't found in section ... (moving to ...)` 连刷）⇒ 扫不到 ⇒ 捡不起来。</li>
 * </ul>
 *
 * <p><b>怎么做</b>（javap 双证过的两个原版入口）：
 * <ol>
 *   <li><b>分区对齐</b>：把实体的 `EntityInLevelCallback.f_157610_`（缓存的 sectionKey）改成一个不可能值，
 *       再调 `m_142044_()`（onMove）⇒ 原版自己会把实体 `add` 进 **存储里当前那一节的 ClassInstanceMultiMap**
 *       ⇒ 分区索引恢复（AABB 扫得到 ⇒ 能捡东西）；</li>
 *   <li><b>追踪启动</b>：对 `PersistentEntitySectionManager.f_157492_`（LevelCallback）调
 *       `m_141985_(Entity)`（= `ServerLevel$EntityCallbacks.onTrackingStart`，字节码实证它调
 *       `ServerChunkCache.m_8463_(Entity)`）⇒ 建 `TrackedEntity`/`ServerEntity` ⇒ 立刻补发加入包，
 *       之后位置、朝向、受伤（闪红）都由原版链路自己走；</li>
 *   <li>顺手 `m_141987_(Entity)`（onTickingStart ⇒ `EntityTickList.m_156908_`）兜底保证它进 tick 表。</li>
 * </ol>
 *
 * <p>节流：全局 5s 一轮、每轮每维度最多 24 个；只在 `trackHeal=true` 时工作。
 */
public final class TrackHeal {

    /** 成功接回追踪的实体数。 */
    public static final java.util.concurrent.atomic.AtomicLong HEALED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 分区对齐（onMove 重入）次数。 */
    public static final java.util.concurrent.atomic.AtomicLong SECT_FIX =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修623b】seenBy（玩家是否“已看到该实体”）被第三方代理接管 ⇒ 换回干净原版 Set 的次数。 */
    public static final java.util.concurrent.atomic.AtomicLong SEENBY_FIX =
            new java.util.concurrent.atomic.AtomicLong();

    private static long last = 0L;
    /** 【perf653】每 4 轮（≈20s）做一次全量兜底：AABB 查询依赖分区索引，而本类治的正是分区错位。 */
    private static long passes;
    private static boolean resolved = false;
    private static java.lang.reflect.Field mgrField;
    private static java.lang.reflect.Field cbMgrField;
    private static java.lang.reflect.Field cmField;
    private static java.lang.reflect.Field mapField;
    private static java.lang.reflect.Field entCbField;
    private static Class<?> cbClass;
    private static java.lang.reflect.Field cbKeyField;
    private static java.lang.reflect.Method cbMove;
    private static Class<?> seenByClass;
    private static java.lang.reflect.Field seenByField;
    private static java.lang.reflect.Method onTrackingStart;
    private static java.lang.reflect.Method onTickingStart;

    private TrackHeal() {
    }

    /** 自证行片段。 */
    public static String line() {
        return "追踪修复=" + HEALED.get() + "/分区对齐=" + SECT_FIX.get() + "/seenBy修复=" + SEENBY_FIX.get();
    }

    /** 由服务端 tick 调用（内部自带 5s 节流）。 */
    public static void tick(MinecraftServer server, long now) {
        try {
            if (!BaneConfig.trackHeal || server == null) {
                return;
            }
            // 【perf653】相位错峰：原来与 IdlePatrol/ServiceLedger/FieldRollback 等 5s 任务同拍，
            //   每 5 秒叠成一次 150–250ms 的尖峰。这里固定偏移 1s，周期仍是 5s，语义不变。
            if (last != 0L && !LagLedger.due(5000L, 1000L)) {
                return;
            }
            if (now - last < 4000L) {
                return; // 200ms 窗口内可能连续命中 3–4 tick；只允许本周期跑一次
            }
            last = now;
            for (ServerLevel lv : server.getAllLevels()) {
                try {
                    healLevel(lv);
                } catch (Throwable ignored) {
                    /* 允许：单个维度修复失败不拖垮其它维度；下一轮还会重试 */
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void healLevel(ServerLevel lv) {
        resolve(lv);
        if (mgrField == null || cbMgrField == null || entCbField == null) {
            return;
        }
        Object mgr = null;
        Object callbacks = null;
        try {
            mgr = mgrField.get(lv);
            callbacks = cbMgrField.get(mgr);
        } catch (Throwable ignored) {
        }
        Object map = null;
        try {
            map = mapField == null ? null : mapField.get(cmField.get(lv.getChunkSource()));
        } catch (Throwable ignored) {
        }
        if (!(map instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> entityMap)) {
            return;
        }
        // 【修623b】seenBy 去毒：第三方（如第三方模组 ProxySetForSeenBy）接管 seenBy ⇒ “玩家永远不算已看到”
        // ⇒ 服务端**永远不发**加入包（即使已追踪）。就地换成干净 LinkedHashSet（内容照抄）⇒ 原版会立刻补发。
        try {
            for (Object te : entityMap.values()) {
                healSeenBy(te);
            }
        } catch (Throwable ignored) {
        }
        int budget = 24;
        // 【perf653】快路径：对每个玩家做 96 格 AABB 查询（原版空间索引），只处理附近的少数实体。
        //   ⚠ 本类治的正是「分区索引错位」——索引坏了 AABB 可能查不到目标。因此每 4 轮（≈20s）
        //   强制走一次原来的 getAllEntities() 全量兜底；全量路径同样保留 96 格/未追踪/预算 24 判据。
        //   语义：破损索引最坏 20s 内仍能修（原 5s）；正常索引时 3/4 的轮次不再全扫。
        java.util.List<Entity> candidates;
        if (++passes % 4L == 0L) {
            candidates = StoragePurger.copyAll(lv.getAllEntities());
        } else {
            candidates = new java.util.ArrayList<Entity>();
            java.util.IdentityHashMap<Entity, Boolean> visited =
                    new java.util.IdentityHashMap<Entity, Boolean>();
            for (net.minecraft.server.level.ServerPlayer p : lv.players()) {
                try {
                    if (p == null || p.level() != lv) {
                        continue;
                    }
                    for (Entity e : lv.getEntitiesOfClass(
                            Entity.class, p.getBoundingBox().inflate(96.0D))) {
                        if (e != null && visited.put(e, Boolean.TRUE) == null) {
                            candidates.add(e);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        for (Entity e : candidates) {
            try {
                if (budget <= 0) {
                    break;
                }
                if (e == null || e.isRemoved()
                        || e instanceof net.minecraft.world.entity.player.Player) {
                    continue;
                }
                if (!nearAnyPlayer(lv, e, 96.0D)) {
                    continue;
                }
                if (entityMap.containsKey(e.getId())) {
                    continue; // 已追踪 ⇒ 原版链路自己会跑
                }
                budget--;
                repairSection(e);
                // 追踪启动 + tick 启动（javap：m_141985_ = onTrackingStart、m_141987_ = onTickingStart）
                invokeCb(callbacks, onTrackingStart, e);
                invokeCb(callbacks, onTickingStart, e);
                HEALED.incrementAndGet();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 【修623b】把 TrackedEntity 的 seenBy 从第三方代理换成干净原版 Set。 */
    private static void healSeenBy(Object te) {
        try {
            if (te == null) {
                return;
            }
            Class<?> tc = te.getClass();
            if (seenByClass != tc) {
                seenByClass = tc;
                seenByField = fieldByTypeName(tc, "java.util.Set");
                if (seenByField != null) {
                    seenByField.setAccessible(true);
                }
            }
            if (seenByField == null) {
                return;
            }
            Object cur = seenByField.get(te);
            if (cur instanceof java.util.Set<?> set && cur.getClass().getName().contains("Proxy")) {
                java.util.LinkedHashSet<Object> fresh = new java.util.LinkedHashSet<Object>(set);
                if (UnsafeKit.setObjectField(te, seenByField, fresh)) {
                    SEENBY_FIX.incrementAndGet();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修623】把实体的分区登记拉回“存储里当前那一节”（改 sectionKey ⇒ 调 onMove）。
     * <p>句柄按**运行时类**解析（`Entity.f_146801_` 的声明类型是接口 `EntityInLevelCallback`，
     * 真正实现是 `PersistentEntitySectionManager$Callback`，字段在那上面）。
     */
    private static void repairSection(Entity e) {
        try {
            if (entCbField == null) {
                return;
            }
            Object cb = entCbField.get(e);
            if (cb == null) {
                return;
            }
            Class<?> c = cb.getClass();
            if (cbClass != c) {
                cbClass = c;
                cbKeyField = fieldByTypeName(c, "long");
                cbMove = methodByName(c, "m_142044_");
                if (cbKeyField != null) {
                    cbKeyField.setAccessible(true);
                }
                if (cbMove != null) {
                    cbMove.setAccessible(true);
                }
            }
            if (cbKeyField == null || cbMove == null) {
                return;
            }
            long before = cbKeyField.getLong(cb);
            cbKeyField.setLong(cb, Long.MIN_VALUE);
            try {
                cbMove.invoke(cb);
                SECT_FIX.incrementAndGet();
            } catch (Throwable ignored) {
                cbKeyField.setLong(cb, before); // 失败就还原，别把它弄坏
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修623】ChunkMap 里装 TrackedEntity 的那张 Int2ObjectMap。
     * <p>javap 实证：`ChunkMap` 里**只有一个** Int2ObjectMap 字段（`f_140150_` = entityMap）⇒ 按类型名取即可。
     */
    private static java.lang.reflect.Field trackedMapField(Class<?> chunkMapType) {
        return fieldByTypeName(chunkMapType, "Int2ObjectMap");
    }

    private static void invokeCb(Object callbacks, java.lang.reflect.Method m, Entity e) {
        try {
            if (callbacks != null && m != null) {
                m.invoke(callbacks, e);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean nearAnyPlayer(ServerLevel lv, Entity e, double r) {
        try {
            double r2 = r * r;
            for (net.minecraft.server.level.ServerPlayer sp : lv.players()) {
                if (sp != null && sp.level() == lv && sp.distanceToSqr(e) <= r2) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 解析一次反射句柄（javap/tsrg 双证过的名字）。 */
    private static void resolve(ServerLevel lv) {
        if (resolved) {
            return;
        }
        resolved = true;
        try {
            mgrField = fieldByTypeName(ServerLevel.class, "EntitySectionManager");
            if (mgrField != null) {
                cbMgrField = fieldByTypeName(mgrField.getType(), "LevelCallback");
            }
            cmField = fieldByTypeName(lv.getChunkSource().getClass(), "ChunkMap");
            if (cmField != null) {
                mapField = trackedMapField(cmField.getType());
            }
            entCbField = fieldByTypeName(Entity.class, "EntityInLevelCallback");
            if (cbMgrField != null) {
                onTrackingStart = methodByName(cbMgrField.getType(), "m_141985_");
                onTickingStart = methodByName(cbMgrField.getType(), "m_141987_");
            }
            for (java.lang.reflect.Field f : new java.lang.reflect.Field[]{
                    mgrField, cbMgrField, cmField, mapField, entCbField}) {
                if (f != null) {
                    f.setAccessible(true);
                }
            }
            for (java.lang.reflect.Method m : new java.lang.reflect.Method[]{
                    onTrackingStart, onTickingStart}) {
                if (m != null) {
                    m.setAccessible(true);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static java.lang.reflect.Field fieldByTypeName(Class<?> type, String part) {
        try {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (f.getType().getName().contains(part)) {
                        return f;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static java.lang.reflect.Method methodByName(Class<?> type, String name) {
        try {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    if (m.getName().equals(name) && m.getParameterCount() == 1) {
                        return m;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}