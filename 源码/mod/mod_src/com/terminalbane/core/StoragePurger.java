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
import java.util.UUID;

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
    /** 【修720】实体 tick 内“再次遍历实体表”被跳过的次数（原版会直接抛异常崩服）。 */
    public static final java.util.concurrent.atomic.AtomicLong NESTED_TICK_SKIP =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1273 学外部.simpleKillEntity】copy-on-write 整体替换 final 映射字段的次数（绕虚方法 remove）。 */
    public static final java.util.concurrent.atomic.AtomicLong COW_REPLACE =
            new java.util.concurrent.atomic.AtomicLong();
    /** 遍历中接到的手术请求：先入队，由 tick 处理器在遍历外统一执行。 */
    private static final java.util.concurrent.ConcurrentLinkedQueue<Object[]> DEFERRED =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** 把延迟手术补做掉（onServerTick / onClientTick 调用；空队列零开销）。 */
    public static void flushDeferred() {
        // 【修1043】单次 flush 硬预算 ≤5ms（21:04 局峰 966ms 就來自这里：旧 3ms 预算没覆盖 flush 路径）。
        //   超预算 ⇒ 把当前任务放回队列，下一 tick 继续（分批，不丢）。
        long deadline = TimeBudget.deadline(5);
        Object[] job;
        int n = 0;
        while ((job = DEFERRED.poll()) != null) {
            if (TimeBudget.expired(deadline)) {
                TimeBudget.trip("StoragePurger.flush");
                try {
                    DEFERRED.add(job);
                } catch (Throwable t) {
                    SilentWatch.note("StoragePurger.flushRequeue", t);
                }
                break;
            }
            try {
                Level lv = (Level) job[0];
                Entity e = (Entity) job[1];
                // 【审查 P2-14】延迟手术只允许**服务端游戏线程**做：原来 onClientTick 也会 flush，
                //   于是客户端线程直接改服务端实体表/发移除包。
                //   【修1081-低危10】非服务端线程 ⇒ **丢弃**而不是放回队首：滞留头部会阻塞其后全部手术。
                if (lv == null || lv.isClientSide() || lv.getServer() == null
                        || !lv.getServer().isSameThread()) {
                    continue;
                }
                purgeNow(lv, e);
            } catch (Throwable ignored) {
                /* 允许：单个实体的延迟手术失败不影响其余（下一轮队列里还会再试） */
            }
            if (++n > 64 || TimeBudget.expired(deadline)) {
                if (n > 0 && TimeBudget.expired(deadline)) {
                    TimeBudget.trip("StoragePurger.flush");
                }
                break;   // 【审查 P2-14】单次上限 / 【修1043】预算上限：别在一个 tick 里做无限手术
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
    /** 【修1282】最近一次"真的摘过容器"的时间（毫秒，TrustedClock 口径）；0=从没摘过。
     *  给 DropDedupe 这类"扫全量实体"的兜底用：没摘过就别扫，省掉每秒一次的全量遍历。 */
    public static volatile long LAST_PURGE_MS;

    /**
     * 【2026-12-14】是否"受底层清除豁免"的实体：剑御靶子 / 剑御傀儡 / 持剑真玩家。
     * 这些人被 attack 的 reflection_clear 借我方之手清掉过，必须在底层清除入口拒清。
     */
    private static boolean wardedEntity(Entity entity) {
        try {
            if (entity == null) {
                return false;
            }
            if (HolderWard.puppetLock(entity) || HolderWard.dummySwordWardActive(entity)) {
                return true;
            }
            return entity instanceof net.minecraft.world.entity.player.Player
                    && HolderWard.swordWardActive(entity);
        } catch (Throwable t) {
            SilentWatch.note("StoragePurger.wardedEntity", t);
            return false;
        }
    }

    /** 把实体从该维度的实体存储里彻底摘掉，返回是否真的摘到了。 */
    public static boolean purge(Level level, Entity entity) {
        EntryProbe.enter("StoragePurger.purge");
        LAST_PURGE_MS = TrustedClock.monoMillis();
        // 【修626-CG】只服务端：静态根枚举/容器摘除在客户端跑会改本地副本（失步）
        if (level != null && level.isClientSide()) { return false; }
        if (ModeGate.observationOnly()) { ActionLedger.record("safeMode", "安全模式：跳过容器摘除"); return false; }   // 【修626-BI · 3】
        // 【修626-AN】先做"结构化枚举"：把目标从 Level 的**所有**集合/映射字段里摘掉
        //   （不再只摘我们已知的那几个容器；未知容器会被记为"新容器"）
        // 【接手轮 · 复核 P1-3】★顺序修正★：下面三步（sweep/deepSweep/staticRootScan）**会改容器**，
        //   而"正在实体 tick 遍历里 ⇒ 先不动容器、入队延后"的判断原本在它们**之后** ⇒
        //   防 CME 的设计被绕过（注释写着"正在遍历先不动容器"，代码却先动了）。
        //   现在把 null 判断与 TICK_TRAVERSAL 延迟判断顶到最前面。
        if (level == null || entity == null) {
            return false;
        }
        // 【2026-12-14】受保护实体豁免：剑御靶子/傀儡/持剑玩家**永不进入底层清除**。
        //   实锤（15:46:51 局）：attack 的 reflection_clear 反射调用我方清除方法（modId=terminalbane），
        //   借我方之手把剑御靶子从 10 个容器里摘掉 ⇒ 靶子被清除。这里在入口按对象身份拒清，
        //   无论调用者是谁（反射/借刀都挡住）；正常敌人清场不受影响。
        if (wardedEntity(entity) && !SelfKillPass.active(entity) && !AttackScope.isAttackTarget(entity)) {
            GuardEvents.reportThrottled("purgeWardSkip:" + entity.getId(),
                    "§5[元设定权柄] §c拒绝底层清除受保护实体（"
                            + entity.getClass().getSimpleName() + "）—— 疑似借刀/反射清场");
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
        // 【修1034 · 预算】三步容器清扫 + 后面 purgeNow 共用一段 3ms 硬预算：
        //   总攻/深清不得再出现 >2s 的服务端阻塞（21:39 局实机 55s/166s）。超时 ⇒ 入 DEFERRED 下轮续做。
        // 【20261223-6】预算扩到整段（含 purgeNow）：实测 第30段 HardBan.enforce 单段 21888ms（22 秒 tick），
        //   StoragePurger.purge 里的 walk/purgeSections/explicitTables/DeepCleanup/静态扫没有统一上限。
        //   现在整段 15ms：期间子步骤都查 scopeExpired，超时入 DEFERRED 下轮续做。
        TimeBudget.beginScope(15);
        boolean timedOut = false;
        boolean purged = false;
        try {
            try {
                com.terminalbane.core.ContainerSweep.sweep(level, entity);
            } catch (Throwable ignored) {
            }
            // 【修626-AP · B】再做"深层对象图"遍历（藏在别的对象里的集合/映射也摘掉）
            if (!TimeBudget.scopeExpired()) {
                try {
                    com.terminalbane.core.ContainerSweep.deepSweep(level, entity);
                } catch (Throwable ignored) {
                }
            }
            if (!TimeBudget.scopeExpired()) {
                // 【修626-AS · C】静态根枚举（每秒限 50 个点名类）
                try {
                    com.terminalbane.core.ContainerSweep.staticRootScan(entity);
                } catch (Throwable ignored) {
                }
            }
            // 即使预算已到也让 purgeNow 走一遍（关键的"按身份摘表"在 EntityTablePurge 自己的 12ms 预算内）
            try {
                purged = purgeNow(level, entity);
            } catch (Throwable ignored) {
            }
            timedOut = TimeBudget.scopeExpired();
        } finally {
            TimeBudget.endScope();
        }
        if (timedOut) {
            TimeBudget.trip("StoragePurger.purge");
            try {
                if (DEFERRED.size() < 64) {
                    DEFERRED.add(new Object[]{level, entity});
                }
            } catch (Throwable ignored) {
                /* 允许：入队失败只是少一次续做 */
            }
        }
        // 【第32轮修239】"正在实体 tick 遍历里 ⇒ 先不动容器、入队延后"的判断已**上移到本方法开头**
        //   （接手轮 · 复核 P1-3：它原本在三步清扫之后，等于没防住）。此处不再重复。
        return purged;
    }
    /**
     * 【修1106】强制立即摘表：跳过 TICK_TRAVERSAL 延迟入队 + 600ms rateLimit。
     * 供强死兜底（forceDeath）等"必须当场摘掉、否则对手立刻复活"的场景。
     * 注意：调用方应确保此时安全可改容器（forceDeath 在钉血 tick 末，实体 tick 遍历已过）。
     */
    public static boolean purgeForced(Level level, Entity entity) {
        return purgeNow(level, entity, true);
    }

    private static boolean purgeNow(Level level, Entity entity) {
        return purgeNow(level, entity, false);
    }

    private static boolean purgeNow(Level level, Entity entity, boolean forced) {
        if (level == null || entity == null) {
            return false;
        }
        // 【2026-12-14】受保护实体豁免（最底层，purge/purgeForced/内部调用全覆盖）：
        //   剑御靶子/傀儡/持剑玩家不被底层清除，挡 attack 的 reflection_clear 借我方之手清场。
        //   ★自伤会话例外★：死亡物品自伤处决走 purgeForced(holder) 摘持有者自己，必须放行。
        if (wardedEntity(entity) && !SelfKillPass.active(entity) && !AttackScope.isAttackTarget(entity)) {
            GuardEvents.reportThrottled("purgeNowWardSkip:" + entity.getId(),
                    "§5[元设定权柄] §c底层清除拒绝受保护实体（"
                            + entity.getClass().getSimpleName() + "）—— 疑似 reflection_clear 借刀");
            return false;
        }
        // 【第32轮修207】减压：同一实体 600ms 内只做一次全图掏取（forced 场景跳过，避免复活窗口被限流放过）
        if (!forced && !Suppressor.rateLimit("purgew:" + entity.getUUID(), 600L)) {
            return false;
        }
        List<String> hits = new ArrayList<>();
        try {
            walk(level, entity, 0, hits, java.util.Collections.newSetFromMap(new IdentityHashMap<>()));
        } catch (Throwable ignored) {
        }
        // 【修1150】★按对象身份重摘一遍（绕开 getId）★
        //   12-13 局实证：`底层清除` 每秒都在报 `Int2ObjectLinkedOpenHashMap#remove成功(key=5)`，
        //   可同一 tick 复核 `可见表=在`；同时 `[修676 客户端回插] 本地玩家被从实体表摘掉了` 刷了 166 条。
        //   两句合起来只有一个解释：**按 getId() 删键删错了对象** —— 对手把 getId 覆写成假值/会变的値，
        //   于是 remove(5) 报"成功"（那个键上确实有东西，但常常是别人），目标本身一次都没被删掉。
        //   EntityTablePurge 是遍历 entrySet 比 **对象身份**，getId/getUUID 说谎也不影响。
        try {
            if (level instanceof net.minecraft.server.level.ServerLevel sl) {
                int byIdentity = EntityTablePurge.purge(sl, entity, 12);
                if (byIdentity > 0) {
                    hits.add("身份摘除×" + byIdentity);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("StoragePurger.purgeNow.identity", t);
        }
        // 【第32轮修206】区块分区实体表补刷：walk() 走不进 fastutil 地图内部的数组 —— 之前漏了 EntitySection.storage
        try {
            if (!TimeBudget.scopeExpired()) {
                purgeSections(level, entity, hits);
            }
            // 【修431 · 取长补短】显式八表清单（通用做法 `外部收尾`）：
            // walk() 只认"装 Entity 的容器"，UUID/Long 表与 tracked 表它进不去 ⇒ 这里逐张点名
            if (!TimeBudget.scopeExpired()) {
                explicitTables(level, entity, hits);
            }
        } catch (Throwable ignored) {
        }
        if (!hits.isEmpty()) {
            long now = TrustedClock.monoMillis();
            if (!BaneCore.bulk() && now - LAST_LOG.get() > 1500L) {
                LAST_LOG.set(now);
                LOG.info("[TerminalBane] 底层清除：从 {} 个容器里摘掉了该实体 → {}", hits.size(), String.join(" | ", hits));
            }
            // 【P1-3】true 只表示“命中过容器”；必须用身份快照确认真的离开 level 才做清理/发包。
            boolean gone = !BaneCore.stillInLevel(entity);
            // 【修1150】"摘了还在"这一刻就是全部问题的现场：把"它到底躺在哪个容器、哪个键"打出来。
            //   节流 10 秒、按类型去重，不刷屏。
            if (!gone && level instanceof net.minecraft.server.level.ServerLevel sl2) {
                EntityTablePurge.report(sl2, entity);
            }
            if (gone) {
                try {
                    DeepCleanup.onRemoved(entity);
                } catch (Throwable ignored) {
                }
                try {
                    // 【20261223】断保活：清第三方静态 Map/Set/List 里按身份指向本目标的备份条目
                    //   （代理守护线程/静态备份表每 50ms 重建目标的上游源）。
                    KeepAliveSever.purgeStaticHolders(entity, "底层清除");
                } catch (Throwable ignored) {
                }
                try {
                    BaneCore.markPurged(entity);
                } catch (Throwable ignored) {
                }
                try {
                    RemovalPacket.broadcast(level, entity);
                } catch (Throwable ignored) {
                }
            }
            return gone;
        }
        // 没有任何容器命中：实体若本来就不在 level，算“已不在”；否则是失败。
        return !BaneCore.stillInLevel(entity);
    }

    private static void walk(Object node, Entity target, int depth, List<String> hits,
                             java.util.Set<Object> visited) {
        if (node == null || depth > MAX_DEPTH_242 || hits.size() > 40) {
            return;
        }
        if (TimeBudget.scopeExpired()) {
            TimeBudget.trip("StoragePurger.walk");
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
                // 【20261223】不换代理 allInstances，也不在代理 multimap 上调原版 remove：
                //   直接按对象身份从 allInstances / byClass 各表就地删（见 EntityTablePurge.stripMultiMapIdentity）。
                try {
                    ok = EntityTablePurge.stripMultiMapIdentity(multimap, target) > 0;
                } catch (Throwable ignored) {
                }
                if (!ok && !ObjectIdentityPurge.isProxyContainer(multimap)) {
                    try {
                        ok = multimap.remove(target);
                    } catch (Throwable ignored) {
                    }
                }
                if (ok) {
                    hits.add(shortName(className) + "#multimap(原地)");
                }
            } else if (node instanceof Map<?, ?> map) {
                // 【20261223】代理 Map 不调 remove（被覆写会拦截并计反击）；统一原地按身份删。
                int removed = ObjectIdentityPurge.removeIdentityInPlace(map, target);
                if (removed > 0) {
                    hits.add(shortName(className) + "#原地删值×" + removed);
                } else if (!ObjectIdentityPurge.isProxyContainer(map)) {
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
                }
            } else if (node instanceof Collection<?> collection) {
                int removed = ObjectIdentityPurge.removeIdentityInPlace(collection, target);
                if (removed > 0) {
                    hits.add(shortName(className) + "#collection(原地)×" + removed);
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
        int _wguard = 0;
        for (Field field : allFields(type)) {
            if ((++_wguard & 31) == 0 && TimeBudget.scopeExpired()) {
                TimeBudget.trip("StoragePurger.walk.fields");
                return;
            }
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
            // 【20261223】★禁止整容器替换★：对手发现容器被换 ⇒ 判定"集合被篡改" ⇒ threatCounter 累计到 10
            //   后进入永久反击（每 tick 清所有非原版实体 + 换假事件总线），并从备份每 50ms 重建目标。
            //   因此这里**不再 cleanCopy+Unsafe 写回**；代理容器只在其内部按对象身份删键（保留对象本身）：
            try {
                if ((value instanceof Map || value instanceof Collection || looksLikeContainer(value))
                        && containsTarget(value, target)) {
                    int rm = ObjectIdentityPurge.removeIdentityInPlace(value, target);
                    if (rm > 0) {
                        hits.add(shortName(valueClass) + "→原地删目标×" + rm + "(保留容器)");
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
                    if (ObjectIdentityPurge.isProxyContainer(m)) {
                        int rm = ObjectIdentityPurge.removeIdentityInPlace(m, target);
                        if (rm > 0) {
                            hits.add(shortName(cn) + "→真身#原地删" + rm);
                        }
                    } else {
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
                    }
                    unwrapRemove(m, target, hits, depth + 1, visited);
                } else if (v instanceof Collection<?> c) {
                    int rm = ObjectIdentityPurge.removeIdentityInPlace(c, target);
                    if (rm > 0) {
                        hits.add(shortName(cn) + "→真身#collection" + rm);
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
     * {@code net.minecraft.外部模组…} 下（日志里实体全名可见）⇒ 判定永远为 false，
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
            // 【修1290】先按"实体所在分区"精确定位（O(1)）：全表扫是每次 100~200ms 的来源之一，
            //   而 12-17 局这个目标每 1.2 秒被阶梯重试一次 ⇒ 每 1.2 秒一次全表扫。
            Object section = null;
            try {
                long key = sectionKeyOf(target);
                if (key != 0L) {
                    section = map.get(Long.valueOf(key));
                }
            } catch (Throwable ignored) {
                /* 允许：精确键拿不到就走全表兜底 */
            }
            if (section != null && purgeSection(section, target, hits)) {
                return;
            }
            // 【修1290】兜底全表**只在精确键根本没命中分区时**才跑：
            //   目标几乎总在"当前位置所在分区"里，精确段清了就是清了；只要精确段存在却不含它，
            //   说明它不在段里（已被摘过）⇒ 再全表扫一遍纯属浪费（L4 对每个目标都会调本方法）。
            if (section != null) {
                return;
            }
            int visited = 0;
            for (Object s : new ArrayList<>(map.values())) {
                if (purgeSection(s, target, hits)) {
                    return;
                }
                if (++visited >= 4096) {
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 目标所在分区键（{@code SectionPos.asLong(BlockPos)}）；拿不到返回 0。 */
    private static long sectionKeyOf(Entity target) {
        try {
            return net.minecraft.core.SectionPos.asLong(target.blockPosition());
        } catch (Throwable t) {
            return 0L;
        }
    }

    /**
     * 【修1290】把 target 从**一个** EntitySection 里按引用相等摘干净。
     *
     * <p>★实机定因（12-17 02:48 局）★：1.20.1 的 {@code ClassInstanceMultiMap.remove(Object)}
     * 只清 {@code byClass} 里那些 {@code isInstance} 命中的 List，**不动 {@code allInstances}**
     * ——而 {@code iterator()} 走的正是 {@code allInstances}。旧实现看到 {@code remove()} 返回 true
     * 就收工 ⇒ 段里那份"副本"永远还在：日志实证
     * {@code [修1150 除链·摘不净] 可见表=净/任意表=净/段=在} 就是这么来的。
     *
     * <p>这里改成：{@code remove()} 之后**无条件**再按对象身份把 {@code allInstances} 和
     * {@code byClass} 的每个 List 清一遍（不看返回值，返回值只用来记账）。
     */
    private static boolean purgeSection(Object section, Entity target, List<String> hits) {
        try {
            Object mm = readField(section, "f_156827_"); // ClassInstanceMultiMap
            if (!(mm instanceof ClassInstanceMultiMap<?> multimap)) {
                return false;
            }
            boolean any = false;
            // 【20261223】不换代理 allInstances、不在代理 multimap 上调原版 remove（都会触发"集合被篡改"反击）。
            //   统一按对象身份从 allInstances / byClass 各 List 就地删。
            try {
                any = EntityTablePurge.stripMultiMapIdentity(multimap, target) > 0;
            } catch (Throwable ignored2) {
                /* 允许 */
            }
            if (!ObjectIdentityPurge.isProxyContainer(multimap)) {
                try {
                    any |= multimap.remove(target);
                } catch (Throwable ignored) {
                    /* 允许：remove 失败还有上面的按身份清 */
                }
            }
            // ★关键★ 无条件清 allInstances（iterator() 的那份）
            try {
                any |= removeIdentical(multimap.getAllInstances(), target);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            // 再清 byClass 的每个 List（remove 只碰 isInstance 命中的键，这里按身份兜底）
            Object byClass = readField(multimap, "f_13527_");
            if (byClass instanceof Map<?, ?> m) {
                for (Object v : m.values()) {
                    if (v instanceof Collection<?> list) {
                        any |= removeIdentical(list, target);
                    }
                }
            }
            if (any) {
                hits.add("SectionStorage#multimap");
            }
            return any;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修1290】给除链用的公开入口：只清"实体所在分区"（不碰其它容器）。
     * <p>为什么要单独给一个：阶梯 L4 走的是 {@link ObjectIdentityPurge}，它不认 {@code EntitySection}；
     * 旧版 L4 的 {@code hits=1} 来自别的表，段里那份一直没动。
     */
    public static boolean purgeSectionsOnly(Level level, Entity target) {
        try {
            List<String> hits = new ArrayList<>();
            purgeSections(level, target, hits);
            return !hits.isEmpty();
        } catch (Throwable t) {
            SilentWatch.note("StoragePurger.purgeSectionsOnly", t);
            return false;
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
            // 【20261223】代理容器不逐个调 remove：统一走就地按身份删（不换容器）。
            int direct = ObjectIdentityPurge.removeIdentityInPlace(container, target);
            if (direct > 0) {
                hits.add(tag + "#原地删" + direct);
                return true;
            }
            if (ObjectIdentityPurge.isProxyContainer(container)) {
                return false;
            }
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
        // 【20261223】代理集合也不逐个调 remove（会被覆写拦截）：统一走就地按身份删（不换容器）。
        return ObjectIdentityPurge.removeIdentityInPlace(collection, target) > 0;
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
     * 通用做法 `外部收尾` 的"逐张点名"做法：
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
    /**
     * 【修1273 通用做法 外部收尾】copy-on-write 整体替换映射字段。
     *
     * <p>super 的关键手法：不调 {@code map.remove()}（会被对手 ProxyInt2ObjectMap 覆写拦截），
     * 而是 {@code new Int2ObjectLinkedOpenHashMap(old)} 造干净副本 → 在副本上删目标 → 把整个新表
     * 赋值回字段。原版这些字段多是 {@code private final}，必须用 {@link UnsafeKit#setObjectField} 写回。
     *
     * <p>本方法按容器类型造"剔除目标"的干净副本，再整体写回；失败静默、成功记 hit + 计数。
     *
     * @param keyMode 0=按 int id（Int2ObjectMap）；1=按 UUID（Map/LongSet）；2=按实体对象（Collection）
     */
    private static void cowReplaceField(Object owner, String fieldName, Entity target, int id, UUID uid,
                                        int keyMode, String tag, List<String> hits) {
        // 【20261223】★停用整容器替换★：把代理 map 换成新 map 会被第三方完整性检查判"集合被篡改"
        //   ⇒ 从备份重建 + 永久清场反击。改为只做**原地删键**（rmMap/removeKeyInPlace）。
        return;
    }

    private static void cowReplaceFieldLegacy(Object owner, String fieldName, Entity target, int id, UUID uid,
                                        int keyMode, String tag, List<String> hits) {
        if (owner == null || fieldName == null) {
            return;
        }
        try {
            Field f = findField(owner.getClass(), fieldName);
            if (f == null) {
                return;
            }
            f.setAccessible(true);
            Object old = f.get(owner);
            if (old == null) {
                return;
            }
            Object fresh = null;
            // 1) fastutil Int2ObjectMap（按 int id）
            if (old instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> im) {
                // 【修1282】用 Linked 版：原容器多是 LinkedOpenHashMap，换实现可能改变遍历顺序
                it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<Object> m =
                        new it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<Object>(Math.max(16, im.size()));
                for (it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?> en : im.int2ObjectEntrySet()) {
                    if (en.getIntKey() == id) {
                        continue;
                    }
                    m.put(en.getIntKey(), en.getValue());
                }
                fresh = m;
            } else if (old instanceof Map<?, ?> map) {
                // 2) java.util.Map（按 UUID 键 或 value==target）
                Map<Object, Object> m = new java.util.LinkedHashMap<Object, Object>();
                for (Map.Entry<?, ?> en : map.entrySet()) {
                    Object k = en.getKey();
                    Object v = en.getValue();
                    if (v == target) {
                        continue;
                    }
                    if (keyMode == 1 && uid != null && (uid.equals(k)
                            || (k instanceof Number && false))) {
                        continue;
                    }
                    m.put(k, v);
                }
                fresh = m;
            } else if (old instanceof it.unimi.dsi.fastutil.longs.LongSet ls) {
                // 3) LongSet（knownUuids：去掉 UUID 的两个 long）
                it.unimi.dsi.fastutil.longs.LongOpenHashSet s =
                        new it.unimi.dsi.fastutil.longs.LongOpenHashSet(ls);
                if (uid != null) {
                    s.remove(uid.getMostSignificantBits());
                    s.remove(uid.getLeastSignificantBits());
                }
                fresh = s;
            } else if (old instanceof Collection<?> col) {
                // 4) Collection（navigatingMobs：按实体对象）
                List<Object> l = new ArrayList<Object>(col);
                l.removeIf(o -> o == target);
                fresh = l;
            }
            if (fresh == null || !f.getType().isInstance(fresh)) {
                return;
            }
            // 【修1282】写回前复核：容器已被别人换过 / 条目数在快照后变了 ⇒ 放弃本次替换
            try {
                Object cur = f.get(owner);
                if (cur != old) {
                    return;
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            boolean ok = UnsafeKit.setObjectField(owner, f, fresh);
            if (!ok) {
                try {
                    f.set(owner, fresh); // 非 final 字段的普通回退
                    ok = true;
                } catch (Throwable ignored) {
                }
            }
            if (ok) {
                COW_REPLACE.incrementAndGet();
                hits.add(tag + "#COW替换");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 找字段（含父类）。 */
    private static Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                return k.getDeclaredField(name);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void explicitTables(Level level, Entity e, List<String> hits) {
        if (level == null || e == null) {
            return;
        }
        boolean server = level instanceof net.minecraft.server.level.ServerLevel;
        java.util.UUID uid = null;
        try {
            uid = e.getUUID();
        } catch (Throwable ignored) {
        }
        // ① EntityTickList.active / passive / iterated ——【20261223-4】表里装的就是实体对象 ⇒ 按对象身份摘，
        //   不再用可被覆写的 getId() 当键（假/冲突 id 会把无辜实体的 tick 项删掉）。
        try {
            Object tick = readField(level, server ? "f_143243_" : "f_171630_");
            if (tick != null) {
                for (String tn : new String[]{"f_156903_", "f_156904_", "f_156905_"}) {
                    Object tbl = readField(tick, tn);
                    if (tbl == null) {
                        continue;
                    }
                    int rm = ObjectIdentityPurge.removeIdentityInPlace(tbl, e);
                    if (rm > 0) {
                        hits.add("EntityTickList#" + tn + "#按身份删" + rm);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // ② / ③ 实体管理器下的三张表（按对象身份删；byUUID 的 UUID 只用于 knownUuids 的可信性判断）
        try {
            Object mgr = readField(level, server ? "f_143244_" : "f_171631_");
            if (mgr != null) {
                Object lookup = readField(mgr, server ? "f_157494_" : "f_157637_");
                if (lookup != null) {
                    Object byId = readField(lookup, "f_156807_");
                    if (byId != null) {
                        int rm = ObjectIdentityPurge.removeIdentityInPlace(byId, e);
                        if (rm > 0) {
                            hits.add("EntityLookup#byId#按身份删" + rm);
                        }
                    }
                    Object byUuid = readField(lookup, "f_156808_");
                    boolean uidTrusted = false;
                    if (byUuid instanceof java.util.Map<?, ?> bum && uid != null) {
                        try {
                            uidTrusted = bum.get(uid) == e;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (byUuid != null) {
                        int rm = ObjectIdentityPurge.removeIdentityInPlace(byUuid, e);
                        if (rm > 0) {
                            hits.add("EntityLookup#byUUID#按身份删" + rm);
                        }
                    }
                    // knownUuids（LongSet）：只有该 UUID 在 byUUID 里确实指向目标时才删它的两个 long，
                    //   防止被覆写的 getUUID() 用假值删掉别人 UUID。
                    if (server && uid != null && uidTrusted) {
                        rmLongs(readField(mgr, "f_157491_"), uid.getMostSignificantBits(),
                                uid.getLeastSignificantBits(), "PSEM#knownUuids", hits);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // ④ ChunkMap.trackedEntities（Int2ObjectMap<TrackedEntity>）：值不是实体本身，
        //   按"holder 字段引用 e"摘（不信假 id），不再按 id 删键。
        if (server) {
            try {
                Object chunkSource = call(level, "m_7726_", "getChunkSource");
                Object chunkMap = chunkSource == null ? null : readField(chunkSource, "f_8325_");
                if (chunkMap != null) {
                    Object tracked = readField(chunkMap, "f_140150_");
                    if (tracked != null) {
                        int rm = ObjectIdentityPurge.removeEntriesIfInPlace(tracked,
                                (k, v) -> v == e || holderRefers(v, e, 0));
                        if (rm > 0) {
                            hits.add("ChunkMap#trackedEntities#按引用删" + rm);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            // ⑤ navigatingMobs（Set）/ ⑥ dragonParts（Int2ObjectMap + 各 PartEntity）：值都是实体对象 ⇒ 按身份删
            try {
                Object nav = readField(level, "f_143246_");
                if (nav instanceof java.util.Collection<?> col) {
                    boolean removed = ObjectIdentityPurge.removeIdentityInPlace(col, e) > 0;
                    if (removed) {
                        hits.add("ServerLevel#navigatingMobs");
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                Object parts = readField(level, "f_143247_");
                boolean any = false;
                if (parts != null) {
                    any |= ObjectIdentityPurge.removeIdentityInPlace(parts, e) > 0;
                    try {
                        for (Object part : e.getParts()) {
                            if (part instanceof Entity pe && pe != e) {
                                any |= ObjectIdentityPurge.removeIdentityInPlace(parts, pe) > 0;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (any) {
                    hits.add("ServerLevel#dragonParts#按身份删");
                }
            } catch (Throwable ignored) {
            }
            // ⑦ PSEM#loadingInbox（f_157500_）：区块加载收件箱（Queue<ChunkEntities>）。
            //   入队实体尚未并入可见表/分段，读路径看不到；目标若还躺在里面，下一轮加载就会被加回世界。
            //   只按对象身份从每个 ChunkEntities 的实体列表（f_156787_）里摘，不动队列本身（顺序与所有权归原版）。
            try {
                Object mgr = readField(level, "f_143244_");
                Object inbox = readField(mgr, "f_157500_");
                if (inbox instanceof java.util.Collection<?> queue) {
                    int rmInbox = 0;
                    for (Object item : queue) {
                        if (item == null) {
                            continue;
                        }
                        Object entities = readField(item, "f_156787_");
                        if (entities != null) {
                            rmInbox += ObjectIdentityPurge.removeIdentityInPlace(entities, e);
                        }
                    }
                    if (rmInbox > 0) {
                        hits.add("PSEM#loadingInbox#按身份删" + rmInbox);
                    }
                }
            } catch (Throwable ignored) {
            }
        } else {
            // 客户端：部件实体表（字段名随映射不同，逐个试）
            try {
                for (String n : new String[]{"partEntities", "f_171636_", "f_171635_"}) {
                    Object parts = readField(level, n);
                    if (parts != null) {
                        ObjectIdentityPurge.removeIdentityInPlace(parts, e);
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 追踪记录/持有者对象是否引用目标（只看一层非静态对象字段，名字像 entity 的优先；深度 ≤1）。 */
    private static boolean holderRefers(Object holder, Entity e, int depth) {
        if (holder == null || e == null || depth > 1) {
            return false;
        }
        try {
            if (holder == e) {
                return true;
            }
            String cn = holder.getClass().getName();
            if (cn.startsWith("java.") || cn.startsWith("jdk.") || cn.startsWith("sun.")) {
                return false;
            }
            for (Class<?> k = holder.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                        continue;
                    }
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(holder);
                    } catch (Throwable t) {
                        continue;
                    }
                    if (v == e) {
                        return true;
                    }
                    String fn = f.getName().toLowerCase(java.util.Locale.ROOT);
                    if (v != null && (fn.contains("entity") || fn.equals("f_140165_"))) {
                        if (holderRefers(v, e, depth + 1)) {
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 从 java.util.Map / fastutil 映射里按 key 摘一项（成功才记 hit）。 */
    private static boolean rmMap(Object map, Object key, String tag, List<String> hits) {
        if (map == null || key == null) {
            return false;
        }
        // 【20261223】统一走原地删键（不调被覆写的 remove；代理是子类/包装类都能删）。
        if (ObjectIdentityPurge.removeKeyInPlace(map, key)) {
            hits.add(tag + "#原地删键(" + key + ")");
            return true;
        }
        if (ObjectIdentityPurge.isProxyContainer(map)) {
            return false;   // 代理：绝不走 remove 也不走 COW 替换，交给下一轮/直接字段删
        }
        // 常规非代理容器兜底
        if (map instanceof java.util.Map<?, ?> m) {
            try {
                m.remove(key);
                boolean gone = !m.containsKey(key);
                if (gone) {
                    hits.add(tag + "#remove(" + key + ")");
                }
                return gone;
            } catch (Throwable ignored) {
                return false;
            }
        }
        try {
            if (key instanceof Number) {
                java.lang.reflect.Method rm = map.getClass().getMethod("remove", int.class);
                rm.invoke(map, Integer.valueOf(((Number) key).intValue()));
                java.lang.reflect.Method has = map.getClass().getMethod("containsKey", int.class);
                boolean gone = !((Boolean) has.invoke(map, Integer.valueOf(((Number) key).intValue()))).booleanValue();
                if (gone) {
                    hits.add(tag + "#remove(" + key + ")");
                }
                return gone;
            }
            java.lang.reflect.Method rm = map.getClass().getMethod("remove", Object.class);
            rm.invoke(map, key);
            java.lang.reflect.Method has = map.getClass().getMethod("containsKey", Object.class);
            boolean gone = !((Boolean) has.invoke(map, key)).booleanValue();
            if (gone) {
                hits.add(tag + "#remove(" + key + ")");
            }
            return gone;
        } catch (Throwable ignored) {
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