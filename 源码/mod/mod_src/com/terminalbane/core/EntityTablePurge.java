package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

/**
 * 【修1150】**读路径优先的摘表**——把"摘了还在"从猜测变成可核验。
 *
 * <h2>为什么再加一层（修1140 之后仍然没死）</h2>
 * 12-13 局日志把链条钉死了：
 * <pre>
 * [修1140 除链·卡住] 级记=… L4=摘表:hits=1 …｜证据=可见表=在/任意表=在
 * [底层清除] 从 15 个容器里摘掉了该实体 → EntityLookup#byId#remove(5) …（每秒一次，摘得动）
 * [CR88d 事件取消] EntityJoinLevelEvent 被取消（该类累计 87 次）
 * [修1220] 实体表字段自检 1/15 字段异常：PersistentEntitySectionManager#f_157497_
 * </pre>
 * 三行合起来只有一个解释：<b>插入闸门全空转、摘表动作看着成功、但可见表里一直有它</b>。
 *
 * <h2>根因（对着 1.20.1 原版字节码逐字段核对，不是猜）</h2>
 * <ol>
 *   <li>{@code PersistentEntitySectionManager} 里有两份容器：{@code f_157494_} = {@code EntityLookup}
 *       （可见表，{@code getAllEntities()} 读的就是它的 {@code byId}）、{@code f_157495_} =
 *       {@code EntitySectionStorage}（段存储）。实体**同时在两处**。</li>
 *   <li>段存储不是一层：{@code sections(Long2ObjectMap) → EntitySection → f_156827_ ClassInstanceMultiMap
 *       → f_13529_ List}。旧代码 {@code stripObject(sections, target, 1, …)} 的深度只到第一层的 map，
 *       <b>永远碰不到实体本身</b> ⇒ 段存储里的副本从来没被摘掉过（日志里 hits 恒为 1 就是这个原因）。</li>
 *   <li>原版 {@code updateChunkStatus(ChunkPos, Visibility)} 在可见性变化时会遍历该区块各段，
 *       对每个实体调 {@code startTracking(entity)} ⇒ {@code visibleEntityStorage.add(entity)}。
 *       <b>这是纯原版代码，栈上没有任何第三方帧</b>，也不经过 {@code addNewEntity}（所以插入闸门一次都没命中），
 *       实体就这样被"原版自己"每帧加回来。修1140 判"被上游每 tick 造回来"方向对，但把上游认成了对手 mod。</li>
 * </ol>
 *
 * <h2>本类只做三件事</h2>
 * <ol>
 *   <li>{@link #purge}：从<b>读路径本身</b>（{@code level.getEntities()} 那个适配器）反查两份容器，
 *       按<b>对象身份</b>摘除，段存储走到底（原版 {@code EntitySection#remove} 优先，摘不动再按身份挖
 *       {@code ClassInstanceMultiMap}）；</li>
 *   <li>{@link #clean}：三处（读路径枚举 / lookup / 段存储）**都净**才算净 —— 旧判据只看前两处，
 *       于是"段里还有"被当成"已经干净"；</li>
 *   <li>{@link #census}：一行说清"它到底在哪个容器、哪个键上、{@code getId()} 有没有说谎"。
 *       下一局不用再猜。</li>
 * </ol>
 */
public final class EntityTablePurge {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane-TablePurge");

    /** 摘除动作计数（自证用）。 */
    public static final AtomicLong PURGES = new AtomicLong();
    public static final AtomicLong LOOKUP_HITS = new AtomicLong();
    public static final AtomicLong SECTION_HITS = new AtomicLong();
    public static final AtomicLong CENSUS_RUNS = new AtomicLong();

    /** 读路径枚举上限（防"表被灌成百万级"时把 tick 拖死）。 */
    private static final int ENUM_CAP = 20000;

    /** 普查播报节流（按类型）。 */
    private static final long CENSUS_MS = 10_000L;
    private static final Map<String, Long> CENSUS_AT = new java.util.concurrent.ConcurrentHashMap<String, Long>();

    /** 上次普查原文（体检页用）。 */
    private static volatile String lastCensus = "-";

    /** 【修1150】反射方法缓存（段数上千时不能再每次扫方法表）。 */
    private static final Map<String, Method> METHOD_CACHE = new java.util.concurrent.ConcurrentHashMap<String, Method>();
    /** 找不到的方法键（ConcurrentHashMap 不收 null 值，所以单独记"没有"）。 */
    private static final java.util.Set<String> METHOD_MISS = java.util.Collections.newSetFromMap(
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    private EntityTablePurge() {
    }

    /**
     * 按对象身份把 target 从"读路径真正读的两份容器"里摘掉。
     *
     * @return 实际摘掉的处数（0 = 一处都没摘到，说明容器不在我们能碰的位置）
     */
    public static int purge(ServerLevel level, Entity target, int budgetMs) {
        if (level == null || target == null) {
            return 0;
        }
        PURGES.incrementAndGet();
        long deadline = TimeBudget.deadline(Math.max(6, budgetMs));
        int n = 0;
        try {
            Object reader = reader(level);
            Object lookup = field(reader, "f_156940_", "visibleEntities");
            Object sections = field(reader, "f_156941_", "sectionStorage");
            if (lookup == null || sections == null) {
                Object manager = manager(level);
                if (lookup == null) {
                    lookup = field(manager, "f_157494_", "visibleEntityStorage");
                }
                if (sections == null) {
                    sections = field(manager, "f_157495_", "sectionStorage");
                }
            }
            int lk = stripLookup(lookup, target);
            if (lk > 0) {
                LOOKUP_HITS.addAndGet(lk);
            }
            n += lk;
            int sec = stripSections(sections, target, deadline);
            if (sec > 0) {
                SECTION_HITS.addAndGet(sec);
            }
            n += sec;
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.purge", t);
        }
        return n;
    }

    /**
     * ★世界身份核验★：读路径枚举 + lookup + 段存储 + 待加载收件箱，**四处都净**才算净。
     * <p>不看 {@code isRemoved()/isAlive()/getId()/getUUID()}（都能被覆写）。
     * <p>【20261227】待加载收件箱（{@code PSEM#f_157500_}）里还挂着目标也算"还在"：入队实体尚未并入
     * 可见表/分段，但下一轮加载就会被加回世界。
     */
    public static boolean clean(ServerLevel level, Entity target) {
        if (level == null || target == null) {
            return true;
        }
        try {
            Object reader = reader(level);
            Object lookup = field(reader, "f_156940_", "visibleEntities");
            Object sections = field(reader, "f_156941_", "sectionStorage");
            if (lookup == null || sections == null) {
                Object manager = manager(level);
                if (lookup == null) {
                    lookup = field(manager, "f_157494_", "visibleEntityStorage");
                }
                if (sections == null) {
                    sections = field(manager, "f_157495_", "sectionStorage");
                }
            }
            if (enumerated(level, target)) {
                return false;
            }
            if (holdsIdentity(lookup, target)) {
                return false;
            }
            if (holdsIdentity(field(sections, "f_156852_", "sections"), target)) {
                return false;
            }
            // 【20261227】待加载收件箱里还挂着它也按"还在"（下一轮加载就会加回世界）。
            return !loadingInboxHolds(level, target);
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.clean", t);
            return false;   // 判不了按"还在"（宁可下一轮重试，不谎报成功）
        }
    }

    /**
     * 读路径枚举里有没有**这个实例**（{@code level.getAllEntities()} = 选择器/渲染/追踪读的那一份）。
     */
    public static boolean enumerated(ServerLevel level, Entity target) {
        try {
            int cap = ENUM_CAP;
            for (Entity e : level.getAllEntities()) {
                if (e == target) {
                    return true;
                }
                if (--cap <= 0) {
                    break;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.enumerated", t);
            return true;   // 枚举失败按"还在"
        }
        return false;
    }

    /**
     * 段存储里还有没有**这个实例**（独立判据，供证据行使用）。
     * <p>为什么要单列：12-13 局"可见表=净但人还站着"就是这种半净状态 —— 可见表摘掉了，
     * 段里那份还在，下一次可见性变化又被 {@code startTracking} 加回去。
     */
    public static boolean sectionPresent(ServerLevel level, Entity target) {
        try {
            if (level == null || target == null) {
                return false;
            }
            Object reader = reader(level);
            Object sections = field(reader, "f_156941_", "sectionStorage");
            if (sections == null) {
                sections = field(manager(level), "f_157495_", "sectionStorage");
            }
            return holdsIdentity(field(sections, "f_156852_", "sections"), target);
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.sectionPresent", t);
            return true;   // 判不了按"还在"
        }
    }

    /**
     * 一行普查：它到底躺在哪个容器、哪个键上，{@code getId()} 有没有说谎。
     *
     * <p>这是本轮唯一的"决定性诊断"——修1140 之前所有结论都建立在"摘了但还在"这个黑箱上，
     * 有了这一行，下一局要么看到"键对不上（getId 说谎）"，要么看到"段里还有（深度不够）"，
     * 要么看到"三处都净但枚举还在（读的是第三个对象）"，三条路互斥，不用再猜。
     */
    public static String census(ServerLevel level, Entity target) {
        try {
            if (level == null || target == null) {
                return "普查=不可用";
            }
            Object reader = reader(level);
            Object lookup = field(reader, "f_156940_", "visibleEntities");
            Object sections = field(reader, "f_156941_", "sectionStorage");
            if (lookup == null || sections == null) {
                Object manager = manager(level);
                if (lookup == null) {
                    lookup = field(manager, "f_157494_", "visibleEntityStorage");
                }
                if (sections == null) {
                    sections = field(manager, "f_157495_", "sectionStorage");
                }
            }
            StringBuilder sb = new StringBuilder("读路径=").append(nameOf(reader));
            sb.append("｜lookup=").append(nameOf(lookup));
            sb.append("｜byId").append(keyOf(field(lookup, "f_156807_", "byId"), target));
            sb.append("｜byUuid").append(keyOf(field(lookup, "f_156808_", "byUuid"), target));
            sb.append("｜段").append(sectionKeys(field(sections, "f_156852_", "sections"), target));
            sb.append("｜枚举=").append(enumerated(level, target) ? "在" : "净");
            sb.append("｜id=").append(safeId(target));
            sb.append("｜uuid=").append(safeUuid(target));
            sb.append("｜实例=").append(Integer.toHexString(System.identityHashCode(target)));
            return sb.toString();
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.census", t);
            return "普查=异常(" + t.getClass().getSimpleName() + ")";
        }
    }

    /**
     * 【修1297】多源并集枚举：不依赖 level.getAllEntities()/getEntities() 这层可被第三方过滤的读面，
     * 直接按反射把 byId / byUuid / 段存储 / tickList / players 里的实体按对象身份合并（不重复）。
     * 用于右键全维度清除、血条清理等「必须看见真实实体」的路径；返回数组上限 {@link #ENUM_CAP}。
     */
    public static java.util.List<Entity> allEntities(ServerLevel level) {
        java.util.List<Entity> out = new java.util.ArrayList<Entity>();
        if (level == null) {
            return out;
        }
        java.util.Set<Entity> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Entity, Boolean>());
        try {
            for (Entity e : level.getAllEntities()) {
                addEntity(out, seen, e);
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.allEntities.visible", t);
        }
        try {
            for (net.minecraft.world.entity.player.Player p : level.players()) {
                addEntity(out, seen, p);
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.allEntities.players", t);
        }
        Object lookup = null;
        Object sections = null;
        try {
            Object reader = reader(level);
            lookup = field(reader, "f_156940_", "visibleEntities");
            sections = field(reader, "f_156941_", "sectionStorage");
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.allEntities.reader", t);
        }
        if (lookup == null || sections == null) {
            try {
                Object manager = manager(level);
                if (lookup == null) {
                    lookup = field(manager, "f_157494_", "visibleEntityStorage");
                }
                if (sections == null) {
                    sections = field(manager, "f_157495_", "sectionStorage");
                }
            } catch (Throwable t) {
                SilentWatch.note("EntityTablePurge.allEntities.manager", t);
            }
        }
        try {
            collectEntities(field(lookup, "f_156807_", "byId"), out, seen, 2);
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.allEntities.byId", t);
        }
        try {
            collectEntities(field(lookup, "f_156808_", "byUuid"), out, seen, 2);
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.allEntities.byUuid", t);
        }
        try {
            Object smap = field(sections, "f_156852_", "sections");
            if (smap instanceof Map<?, ?> m) {
                for (Object sec : m.values()) {
                    if (out.size() >= ENUM_CAP) {
                        break;
                    }
                    if (sec == null) {
                        continue;
                    }
                    Object multi = field(sec, "f_156827_", "storage");
                    if (multi == null) {
                        continue;
                    }
                    collectEntities(field(multi, "f_13529_", "allInstances"), out, seen, 1);
                    collectEntities(field(multi, "f_13527_", "map"), out, seen, 2);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.allEntities.sections", t);
        }
        try {
            // 【20261222 · 建议 7.1】world 的 entityTickList 在 ServerLevel#f_143243_，
            // 旧代码误把 PersistentEntitySectionManager#f_157492_（callbacks）当 tickList ⇒ 永远扫不到。
            Object tickList = field(level, "f_143243_", "entityTickList");
            if (tickList != null) {
                collectEntities(field(tickList, "f_156903_", "active"), out, seen, 2);
                collectEntities(field(tickList, "f_156904_", "passive"), out, seen, 2);
                collectEntities(field(tickList, "f_156905_", "iterated"), out, seen, 2);
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.allEntities.tickList", t);
        }
        return out;
    }

    /**
     * 【20261222 · 建议 7.1】**直接句柄复核**：不依赖可被替换的 {@code getEntities()/getAllEntities()}
     * 遍历结果，直接按对象身份查原始容器：可见表 byId/byUuid、段存储、tickList、玩家列表、ChunkMap 追踪表、
     * 待加载收件箱（{@code PSEM#f_157500_}）。
     * 任何一项命中 ⇒ 还在世界里；全部查不到 ⇒ 才可能真的已清除。异常一律按“可能还在”交回上层（false 时由调用方
     * 继续走原有 fail-closed 路径）。
     */
    public static boolean directPresent(ServerLevel level, Entity target) {
        if (level == null || target == null) {
            return false;
        }
        try {
            Object lookup = null;
            Object sections = null;
            try {
                Object reader = reader(level);
                lookup = field(reader, "f_156940_", "visibleEntities");
                sections = field(reader, "f_156941_", "sectionStorage");
            } catch (Throwable t) {
                SilentWatch.note("EntityTablePurge.directPresent.reader", t);
            }
            Object manager = null;
            try {
                manager = manager(level);
                if (lookup == null) {
                    lookup = field(manager, "f_157494_", "visibleEntityStorage");
                }
                if (sections == null) {
                    sections = field(manager, "f_157495_", "sectionStorage");
                }
            } catch (Throwable t) {
                SilentWatch.note("EntityTablePurge.directPresent.manager", t);
            }
            try {
                if (lookup != null) {
                    if (holdsIdentity(field(lookup, "f_156807_", "byId"), target, 2)) {
                        return true;
                    }
                    if (holdsIdentity(field(lookup, "f_156808_", "byUuid"), target, 2)) {
                        return true;
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("EntityTablePurge.directPresent.lookup", t);
            }
            try {
                if (sections != null
                        && holdsIdentity(field(sections, "f_156852_", "sections"), target, 3)) {
                    return true;
                }
            } catch (Throwable t) {
                SilentWatch.note("EntityTablePurge.directPresent.sections", t);
            }
            try {
                Object tickList = field(level, "f_143243_", "entityTickList");
                if (tickList != null) {
                    if (holdsIdentity(field(tickList, "f_156903_", "active"), target, 2)
                            || holdsIdentity(field(tickList, "f_156904_", "passive"), target, 2)
                            || holdsIdentity(field(tickList, "f_156905_", "iterated"), target, 2)) {
                        return true;
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("EntityTablePurge.directPresent.tickList", t);
            }
            try {
                // ServerLevel#players = f_8546_（直接字段，取不到再退回方法）。
                Object players = field(level, "f_8546_", "players");
                if (players != null) {
                    if (holdsIdentity(players, target, 1)) {
                        return true;
                    }
                } else {
                    for (net.minecraft.world.entity.player.Player p : level.players()) {
                        if (p == target) {
                            return true;
                        }
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("EntityTablePurge.directPresent.players", t);
            }
            try {
                Object chunkSource = level.getChunkSource();
                // ServerChunkCache#chunkMap = f_8325_；ChunkMap#entityMap = f_140150_。
                Object chunkMap = field(chunkSource, "f_8325_", "chunkMap");
                Object tracked = field(chunkMap, "f_140150_", "entityMap");
                if (tracked != null && holdsIdentity(tracked, target, 2)) {
                    return true;
                }
            } catch (Throwable t) {
                SilentWatch.note("EntityTablePurge.directPresent.chunkMap", t);
            }
            try {
                // 【20261227】待加载收件箱（PSEM#f_157500_）：已入队、尚未并入可见表/分段的实例同样算"还在"。
                if (loadingInboxHolds(level, target)) {
                    return true;
                }
            } catch (Throwable t) {
                SilentWatch.note("EntityTablePurge.directPresent.loadingInbox", t);
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.directPresent", t);
            return false;
        }
    }

    /**
     * 【20261227 · 待加载收件箱复核】原版 {@code PersistentEntitySectionManager#f_157500_}
     * （{@code loadingInbox}）里是否还挂着这个实例。
     * <p>区块加载出来的实体先入队，主线程 tick 时才并入分段/可见表；这段时间读路径枚举与 lookup
     * 都看不到它，但它下一秒就会被加回世界 ⇒ 必须按"还在世界"处理。
     * <p>队列元素是 {@code ChunkEntities}，其实体列表字段为 {@code f_156787_}（取不到时退回只读
     * {@code m_156792_/getEntities} 流）；全程只看对象身份，不调用任何可被覆写的方法。
     * 取不到管理器/队列时返回 false（不能凭"看不到"反推已净，原判据仍照常生效），异常留痕后同样不阻断。
     */
    private static boolean loadingInboxHolds(ServerLevel level, Entity target) {
        if (level == null || target == null) {
            return false;
        }
        try {
            Object inbox = field(manager(level), "f_157500_", "loadingInbox");
            if (!(inbox instanceof java.util.Collection<?> queue)) {
                return false;
            }
            for (Object item : queue) {
                if (item == null) {
                    continue;
                }
                Object entities = field(item, "f_156787_", "entities");
                if (entities != null) {
                    if (holdsIdentity(entities, target, 2)) {
                        return true;
                    }
                    continue;
                }
                // 字段名随映射变化时退回公开 getter（只读、无副作用；流只消费一次）。
                try {
                    Method getter = cachedMethod(item.getClass(), "m_156792_", "getEntities", 0);
                    Object stream = getter == null ? null : getter.invoke(item);
                    if (stream instanceof java.util.stream.Stream<?> s && s.anyMatch(o -> o == target)) {
                        return true;
                    }
                } catch (Throwable t) {
                    SilentWatch.count("EntityTablePurge.loadingInboxHolds.getter", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.loadingInboxHolds", t);
        }
        return false;
    }

    private static void addEntity(java.util.List<Entity> out, java.util.Set<Entity> seen, Entity e) {
        if (e == null || out.size() >= ENUM_CAP) {
            return;
        }
        if (seen.add(e)) {
            out.add(e);
        }
    }

    private static void collectEntities(Object container, java.util.List<Entity> out, java.util.Set<Entity> seen, int depth) {
        if (container == null || depth < 0 || out.size() >= ENUM_CAP) {
            return;
        }
        if (container instanceof Entity ent) {
            addEntity(out, seen, ent);
            return;
        }
        try {
            if (container instanceof Map<?, ?> map) {
                for (Object v : map.values()) {
                    if (v instanceof Entity ent) {
                        addEntity(out, seen, ent);
                    } else if (depth > 0 && (v instanceof Map<?, ?> || v instanceof Iterable<?>)) {
                        collectEntities(v, out, seen, depth - 1);
                    }
                }
                return;
            }
            if (container instanceof Iterable<?> it) {
                for (Object v : it) {
                    if (v instanceof Entity ent) {
                        addEntity(out, seen, ent);
                    } else if (depth > 0 && (v instanceof Map<?, ?> || v instanceof Iterable<?>)) {
                        collectEntities(v, out, seen, depth - 1);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.collectEntities", t);
        }
    }

    /** 带节流的普查播报（除链卡住时调）。 */
    public static String report(ServerLevel level, Entity target) {
        try {
            String type = target == null ? "-" : target.getClass().getName();
            long now = TrustedClock.monoMillis();
            Long last = CENSUS_AT.get(type);
            if (last != null && now - last.longValue() < CENSUS_MS) {
                return null;
            }
            CENSUS_AT.put(type, Long.valueOf(now));
            CENSUS_RUNS.incrementAndGet();
            String line = "[修1150 读表普查] " + census(level, target);
            lastCensus = line;
            LOG.info(line);
            GuardEvents.reportThrottled("tableCensus:" + type, line);
            return line;
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.report", t);
            return null;
        }
    }

    /** 自证行。 */
    public static String line() {
        return "读表=摘" + PURGES.get() + "/lookup" + LOOKUP_HITS.get()
                + "/段" + SECTION_HITS.get() + "/普查" + CENSUS_RUNS.get() + "（" + lastCensus + "）";
    }

    // ------------------------------------------------------------------ 摘除

    /** 可见表：byId / byUuid 按身份删，再走一遍原版 {@code EntityLookup#remove}（键口径不一致时兜底）。 */
    private static int stripLookup(Object lookup, Entity target) {
        if (lookup == null) {
            return 0;
        }
        int n = removeIdentity(field(lookup, "f_156807_", "byId"), target);
        n += removeIdentity(field(lookup, "f_156808_", "byUuid"), target);
        // 【20261223】代理 EntityLookup 不调原版 remove（会走被覆写的 byId/byUuid.remove ⇒ 拦截+反击计数）；
        //   上面 removeIdentity 已就地按身份删净。
        if (!ObjectIdentityPurge.isProxyContainer(lookup)) {
            try {
                Method m = cachedMethod(lookup.getClass(), "m_156822_", "remove", 1);
                if (m != null) {
                    m.invoke(lookup, target);
                }
            } catch (Throwable t) {
                SilentWatch.note("EntityTablePurge.stripLookup", t);
            }
        }
        return n;
    }

    /**
     * 段存储：{@code sections → EntitySection → ClassInstanceMultiMap}，深度必须够（旧代码只到第一层）。
     * <p>先按实体坐标**定点**找那一段（便宜且一定命中），定点没摘到才全表扫（位置字段可能被覆写成假值）。
     * 全表扫带 deadline：段数上千时只摘一部分，下一轮接着来。
     */
    private static int stripSections(Object sections, Entity target, long deadline) {
        Object map = field(sections, "f_156852_", "sections");
        if (!(map instanceof Map<?, ?> m)) {
            return 0;
        }
        int n = 0;
        try {
            Object hit = sectionAt(sections, target);
            if (hit != null && stripSection(hit, target, deadline)) {
                // 定点就摘到了 ⇒ 不再全表扫（世界实体多时这是每分钟几百次的全量遍历）
                return n + 1;
            }
            int[] deepBudget = new int[]{4096};
            for (Object sec : m.values()) {
                if (sec == null || sec == hit) {
                    continue;
                }
                if (TimeBudget.expired(deadline)) {
                    break;   // 段多时跨调用续做：下一轮还会来
                }
                if (stripSection(sec, target, deadline, deepBudget)) {
                    n++;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.stripSections", t);
        }
        return n;
    }

    /** 按实体坐标定点取那一段（{@code EntitySectionStorage#getSection(long)}，取不到返回 null）。 */
    private static Object sectionAt(Object sections, Entity target) {
        if (sections == null || target == null) {
            return null;
        }
        try {
            long key = net.minecraft.core.SectionPos.asLong(target.blockPosition());
            Method m = cachedMethod(sections.getClass(), "m_156895_", "getSection", 1);
            return m == null ? null : m.invoke(sections, Long.valueOf(key));
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.sectionAt", t);
            return null;
        }
    }

    /** 单段：按对象身份就地摘净（不换代理容器；代理类不调原版 remove，避免拦截与反击计数）。 */
    private static boolean stripSection(Object sec, Entity target, long deadline) {
        return stripSection(sec, target, deadline, new int[]{4096});
    }

    private static boolean stripSection(Object sec, Entity target, long deadline, int[] deepBudget) {
        Object multi = null;
        try {
            multi = field(sec, "f_156827_", "storage");
        } catch (Throwable ignored) {
        }
        boolean proxy = multi != null && ObjectIdentityPurge.isProxyContainer(multi);
        if (!proxy) {
            try {
                Method m = cachedMethod(sec.getClass(), "m_188355_", "remove", 1);
                if (m != null && sec.getClass().getName().equals("net.minecraft.world.level.entity.EntitySection")) {
                    m.invoke(sec, target);
                }
            } catch (Throwable t) {
                SilentWatch.note("EntityTablePurge.stripSection", t);
            }
        }
        int n = 0;
        try {
            if (multi != null) {
                // 【20261223】不换 allInstances 容器（换容器 = 篡改实锤，会触发第三方从备份重建/永久清场）；
                //   直接在 allInstances 与 byClass 各 List 上按对象身份删（代理 List 走 removeIf/迭代器绕过覆写）。
                n += stripMultiMapIdentity(multi, target);
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.stripSection.multi", t);
        }
        // 【20261223-7】类名/字段被换（自定义 section / 自定义 multimap / 代理容器套在别的字段里）时，
        //   上面的定点字段全拿不到 ⇒ hits=0，但 holdsIdentity/普查仍能在段里找到它（某渲染实体 的"段=在"）。
        //   兜底：从 section 对象出发，沿所有非静态字段把可达容器里的 target 按身份删干净（深度/预算受限）。
        if (n == 0) {
            n += stripDeep(sec, target, 3, deadline, deepBudget);
            if (n == 0 && multi != null) {
                n += stripDeep(multi, target, 2, deadline, deepBudget);
            }
        }
        return n > 0;
    }

    /**
     * 【20261223-7】通用身份清除：从 root 出发沿 Map/Collection/数组/非 JDK 字段递归，把 target 从任意
     * 可达容器里按对象身份删掉（不依赖任何具体字段名/类名）。仅用于 section/multimap 这类小对象图。
     * @return 实际删掉的处数
     */
    private static int stripDeep(Object root, Entity target, int depth, long deadline, int[] budget) {
        if (root == null || target == null || depth < 0 || budget == null || budget[0] <= 0
                || TimeBudget.expired(deadline)) {
            return 0;
        }
        if (root == target || root instanceof Entity) {
            return 0;
        }
        budget[0]--;
        int n = 0;
        try {
            if (root instanceof Map<?, ?> map) {
                java.util.ArrayList<Object> vals = new java.util.ArrayList<Object>();
                int cap = 0;
                for (Object v : map.values()) {
                    if (++cap > 2048 || TimeBudget.expired(deadline)) {
                        break;
                    }
                    if (v != null && v != target && !(v instanceof Entity)) {
                        vals.add(v);
                    }
                }
                for (Object v : vals) {
                    n += stripDeep(v, target, depth - 1, deadline, budget);
                }
                return n + ObjectIdentityPurge.removeEntriesIfInPlace(map,
                        (k, v) -> k == target || v == target);
            }
            if (root instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> im) {
                java.util.ArrayList<Object> vals = new java.util.ArrayList<Object>();
                int cap = 0;
                for (Object v : im.values()) {
                    if (++cap > 2048 || TimeBudget.expired(deadline)) {
                        break;
                    }
                    if (v != null && v != target && !(v instanceof Entity)) {
                        vals.add(v);
                    }
                }
                for (Object v : vals) {
                    n += stripDeep(v, target, depth - 1, deadline, budget);
                }
                return n + ObjectIdentityPurge.removeEntriesIfInPlace(im, (k, v) -> v == target);
            }
            if (root instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> lm) {
                java.util.ArrayList<Object> vals = new java.util.ArrayList<Object>();
                int cap = 0;
                for (Object v : lm.values()) {
                    if (++cap > 2048 || TimeBudget.expired(deadline)) {
                        break;
                    }
                    if (v != null && v != target && !(v instanceof Entity)) {
                        vals.add(v);
                    }
                }
                for (Object v : vals) {
                    n += stripDeep(v, target, depth - 1, deadline, budget);
                }
                return n + ObjectIdentityPurge.removeIdentityInPlace(lm, target);
            }
            if (root instanceof Collection<?> col) {
                n += ObjectIdentityPurge.removeIdentityInPlace(col, target);
                if (depth > 0) {
                    Object[] snap;
                    try {
                        snap = col.toArray();
                    } catch (Throwable t) {
                        snap = null;
                    }
                    if (snap != null) {
                        int cap = Math.min(snap.length, 1024);
                        for (int i = 0; i < cap; i++) {
                            Object v = snap[i];
                            if (v != null && v != target && !(v instanceof Entity)) {
                                n += stripDeep(v, target, depth - 1, deadline, budget);
                            }
                        }
                    }
                }
                return n;
            }
            if (root.getClass().isArray()) {
                if (root instanceof Object[] arr) {
                    int cap = Math.min(arr.length, 1024);
                    for (int i = 0; i < cap; i++) {
                        Object v = arr[i];
                        if (v != null && v != target && !(v instanceof Entity)) {
                            n += stripDeep(v, target, depth - 1, deadline, budget);
                        }
                    }
                }
                return n;
            }
            Class<?> rc = root.getClass();
            if (jdkType(rc)) {
                return 0;
            }
            for (Class<?> c = rc; c != null && c != Object.class; c = c.getSuperclass()) {
                if (jdkType(c)) {
                    continue;
                }
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()
                            || TimeBudget.expired(deadline) || budget[0] <= 0) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        n += stripDeep(f.get(root), target, depth - 1, deadline, budget);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.stripDeep", t);
        }
        return n;
    }

    /**
     * 【20261223】就地按对象身份把 target 从 {@code ClassInstanceMultiMap}（allInstances + byClass 各 List）
     * 删掉，**保留原容器对象**（代理列表也不替换）。返回删掉的条目数。
     */
    public static int stripMultiMapIdentity(Object multi, Entity target) {
        if (multi == null) {
            return 0;
        }
        int n = 0;
        try {
            n += ObjectIdentityPurge.removeIdentityInPlace(field(multi, "f_13529_", "allInstances"), target);
            Object byClass = field(multi, "f_13527_", "map");
            if (byClass instanceof Map<?, ?> mm) {
                for (Object list : new ArrayList<Object>(mm.values())) {
                    n += ObjectIdentityPurge.removeIdentityInPlace(list, target);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.stripMultiMapIdentity", t);
        }
        return n;
    }

    /**
     * 【20261223】把 {@code ClassInstanceMultiMap.f_13529_}（allInstances）上的第三方代理/自定义 List
     * 换成干净 {@link ArrayList}（剔除目标实体），从根上避开 ProxyListForAllInstances 的 remove 拦截与刷屏。
     * @return 1=替换成功且目标原本在列表里；0=无需替换/替换失败/目标不在
     */
    public static int replaceProxyAllInstances(Object multi, Entity target) {
        // 【20261223】已停用：不再把代理 allInstances 换成 ArrayList（换容器会触发第三方完整性反击）。
        //   统一走 stripMultiMapIdentity 就地删键；保留本方法签名兼容旧调用点。
        if (target != null) {
            stripMultiMapIdentity(multi, target);
        }
        return 0;
    }

    private static int replaceProxyAllInstancesLegacy(Object multi, Entity target) {
        if (multi == null) {
            return 0;
        }
        try {
            Field f = findField(multi, "f_13529_", "allInstances");
            if (f == null) {
                return 0;
            }
            Object cur = f.get(multi);
            if (!(cur instanceof java.util.Collection<?> col)) {
                return 0;
            }
            String cn = col.getClass().getName();
            if (cn.startsWith("java.util.")) {
                return 0; // 原版 ArrayList 等：不需要换
            }
            boolean hit = false;
            ArrayList<Object> fresh = new ArrayList<Object>(Math.max(8, col.size()));
            for (Object o : col) {
                if (o == target) {
                    hit = true;
                } else {
                    fresh.add(o);
                }
            }
            boolean ok;
            try {
                ok = UnsafeKit.setObjectField(multi, f, fresh);
            } catch (Throwable ignored3) {
                ok = false;
            }
            if (!ok) {
                try {
                    f.setAccessible(true);
                    f.set(multi, fresh);
                    ok = true;
                } catch (Throwable ignored4) {
                    ok = false;
                }
            }
            if (!ok) {
                return 0;
            }
            try {
                ActionLedger.record("proxyListReplaced", "ClassInstanceMultiMap#" + cn + " → ArrayList"
                        + (hit ? "（已剔除目标）" : ""));
            } catch (Throwable ignored5) {
            }
            return hit ? 1 : 0;
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.replaceProxyAllInstances", t);
            return 0;
        }
    }

    private static boolean isProxyCollection(Collection<?> col) {
        if (col == null) {
            return false;
        }
        String n = col.getClass().getName();
        if (n.startsWith("java.util.")) {
            return false;
        }
        String l = n.toLowerCase(java.util.Locale.ROOT);
        // 【20261223-4】去掉 "某渲染实体"：不按特定对手类名判代理（该函数目前无调用点）。
        return l.contains("proxy") || l.contains("wrapper") || l.contains("delegate");
    }

    private static Field findField(Object o, String... names) {
        if (o == null) {
            return null;
        }
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (String n : names) {
                try {
                    Field f = c.getDeclaredField(n);
                    f.setAccessible(true);
                    return f;
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /** 容器里按**对象身份**删（Map 按 value、Set/List 按元素）；代理容器也原地删、不换容器。 */
    private static int removeIdentity(Object container, Entity target) {
        return ObjectIdentityPurge.removeIdentityInPlace(container, target);
    }

    /** 【修1288】JDK 内部类判定：这些类在 JPMS 下不可 setAccessible，扫字段只会反复抛异常。 */
    private static boolean jdkType(Class<?> c) {
        if (c == null) {
            return true;
        }
        String n = c.getName();
        return n.startsWith("java.") || n.startsWith("javax.") || n.startsWith("jdk.")
                || n.startsWith("sun.") || n.startsWith("com.sun.");
    }

    /** 容器里有没有**这个实例**（深度 3：够到 段 → 多值映射 → 列表）。 */
    private static boolean holdsIdentity(Object root, Entity target) {
        return holdsIdentity(root, target, 3);
    }

    private static boolean holdsIdentity(Object root, Entity target, int depth) {
        if (root == null || depth < 0) {
            return false;
        }
        try {
            if (root == target) {
                return true;
            }
            // 【20261223-4】容器遍历必须在 jdkType 跳过之前：byUuid=HashMap、players=ArrayList、
            //   ChunkMap.entityMap=fastutil Int2ObjectMap；旧实现遇到 java.* 直接 false ⇒ 这些表里有目标也判"已净"。
            //   不钻 Entity 本身：那是另一个实体的内部，钻进去既慢又没意义。
            if (root instanceof Map<?, ?> map) {
                for (Object v : map.values()) {
                    if (v == target) {
                        return true;
                    }
                    if (depth > 0 && !(v instanceof Entity) && holdsIdentity(v, target, depth - 1)) {
                        return true;
                    }
                }
                return false;
            }
            if (root instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> im) {
                for (Object v : im.values()) {
                    if (v == target) {
                        return true;
                    }
                    if (depth > 0 && !(v instanceof Entity) && holdsIdentity(v, target, depth - 1)) {
                        return true;
                    }
                }
                return false;
            }
            if (root instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> lm) {
                for (Object v : lm.values()) {
                    if (v == target) {
                        return true;
                    }
                    if (depth > 0 && !(v instanceof Entity) && holdsIdentity(v, target, depth - 1)) {
                        return true;
                    }
                }
                return false;
            }
            if (root instanceof java.util.Collection<?> col) {
                for (Object v : col) {
                    if (v == target) {
                        return true;
                    }
                    if (depth > 0 && !(v instanceof Entity) && holdsIdentity(v, target, depth - 1)) {
                        return true;
                    }
                }
                return false;
            }
            if (root.getClass().isArray()) {
                if (!root.getClass().getComponentType().isPrimitive()) {
                    Object[] arr = (Object[]) root;
                    int n = Math.min(arr.length, 4096);
                    for (int i = 0; i < n; i++) {
                        Object v = arr[i];
                        if (v == target) {
                            return true;
                        }
                        if (depth > 0 && !(v instanceof Entity) && holdsIdentity(v, target, depth - 1)) {
                            return true;
                        }
                    }
                }
                return false;
            }
            if (depth == 0) {
                return false;
            }
            // 【修1288】JDK 内部类不反射（Android/JPMS 上 setAccessible 会抛 InaccessibleObjectException，
            // 16:42 局 30 秒内 506 次打崩 holdsIdentity，拖慢清场）。只扫 mod/游戏自己的容器。
            if (jdkType(root.getClass())) {
                return false;
            }
            for (Class<?> c = root.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                if (jdkType(c)) {
                    continue;
                }
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        if (holdsIdentity(f.get(root), target, depth - 1)) {
                            return true;
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("EntityTablePurge.holdsIdentity", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.holdsIdentity.root", t);
        }
        return false;
    }

    // ------------------------------------------------------------------ 反射小工具

    /** 读路径：{@code level.getEntities()}（选择器/渲染/追踪读的就是这个适配器）。 */
    private static Object reader(ServerLevel level) {
        try {
            return level == null ? null : level.getEntities();
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.reader", t);
            return null;
        }
    }

    /** 实体管理器（{@code ServerLevel#f_143244_}）；读路径反查失败时兜底。 */
    private static Object manager(ServerLevel level) {
        return field(level, "f_143244_", "entityManager");
    }

    /** 按名字（SRG 优先，开发名兜底）取字段值。 */
    private static Object field(Object o, String... names) {
        if (o == null || names == null) {
            return null;
        }
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (String n : names) {
                try {
                    Field f = c.getDeclaredField(n);
                    f.setAccessible(true);
                    return f.get(o);
                } catch (NoSuchFieldException ignored) {
                    SilentWatch.count("EntityTablePurge.field.miss");
                } catch (Throwable t) {
                    SilentWatch.note("EntityTablePurge.field", t);
                }
            }
        }
        return null;
    }

    /**
     * 找单参方法（SRG 优先，开发名兜底）。
     * <p>【修1150】结果按 {@code 类名#srg/参数数} 缓存：段数上千时每段都 {@code getDeclaredMethods()}
     * 会把 tick 拖死（实测 EntityPurge 一分钟已占 9.4 秒，不能再加反射开销）。
     * 找不到也缓存（用哨兵），避免反复扫方法表。
     */
    private static Method cachedMethod(Class<?> type, String srg, String dev, int params) {
        if (type == null) {
            return null;
        }
        String key = type.getName() + '#' + srg + '/' + params;
        Method cached = METHOD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        if (METHOD_MISS.contains(key)) {
            return null;
        }
        Method found = null;
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getParameterCount() != params) {
                    continue;
                }
                String n = m.getName();
                if (!srg.equals(n) && !dev.equals(n)) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                } catch (Throwable t) {
                    SilentWatch.note("EntityTablePurge.method.setAccessible", t);
                }
                found = m;
                break;
            }
            if (found != null) {
                break;
            }
        }
        if (found == null) {
            METHOD_MISS.add(key);
        } else {
            METHOD_CACHE.put(key, found);
        }
        return found;
    }

    /** 键摘要：{@code [键]} = 命中，{@code =无} = 没有，{@code ?} = 不是 Map。 */
    private static String keyOf(Object container, Entity target) {
        try {
            if (!(container instanceof Map<?, ?> map)) {
                return container == null ? "(空)" : "?";
            }
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<?, ?> en : map.entrySet()) {
                if (en != null && en.getValue() == target) {
                    sb.append('[').append(en.getKey()).append(']');
                    if (sb.length() > 80) {
                        break;
                    }
                }
            }
            return sb.length() == 0 ? "=无" : sb.toString();
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.keyOf", t);
            return "?";
        }
    }

    /** 段存储里命中的段键（段多时只报前 4 个）。 */
    private static String sectionKeys(Object sections, Entity target) {
        try {
            if (!(sections instanceof Map<?, ?> map)) {
                return sections == null ? "(空)" : "?";
            }
            StringBuilder sb = new StringBuilder();
            int hit = 0;
            for (Map.Entry<?, ?> en : map.entrySet()) {
                if (en == null || en.getValue() == null) {
                    continue;
                }
                if (holdsIdentity(en.getValue(), target, 2)) {
                    hit++;
                    if (hit <= 4) {
                        sb.append('[').append(en.getKey()).append(']');
                        if (hit == 1) {
                            // 【20261223-7】诊断：段里到底是谁/什么容器在装它（自定义 section/multimap/代理列表）
                            try {
                                Object sec = en.getValue();
                                sb.append('{').append(sec.getClass().getSimpleName());
                                Object multi = field(sec, "f_156827_", "storage");
                                if (multi != null) {
                                    sb.append('/').append(multi.getClass().getSimpleName());
                                    Object all = field(multi, "f_13529_", "allInstances");
                                    if (all != null) {
                                        sb.append('/').append(all.getClass().getSimpleName());
                                    }
                                }
                                sb.append('}');
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }
            return hit == 0 ? "=无" : (hit + "段" + sb);
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.sectionKeys", t);
            return "?";
        }
    }

    private static String nameOf(Object o) {
        try {
            return o == null ? "(空)" : o.getClass().getSimpleName();
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.nameOf", t);
            return "?";
        }
    }

    private static String safeId(Entity e) {
        try {
            return String.valueOf(e.getId());
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.safeId", t);
            return "抛异常";
        }
    }

    private static String safeUuid(Entity e) {
        try {
            java.util.UUID u = e.getUUID();
            return u == null ? "null" : u.toString();
        } catch (Throwable t) {
            SilentWatch.note("EntityTablePurge.safeUuid", t);
            return "抛异常";
        }
    }
}
