package com.terminalbane.core;

import net.minecraft.core.SectionPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.entity.EntityLookup;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修703】**读口审计**：先证明 {@code level.getEntities()} 这张口子还是原版对象，再用它判“在不在”。
 *
 * <h2>为什么（本局实证）</h2>
 * <pre>
 *   22:50:52  [归零兽] 检测到缺失：removed=false reason=null inLevel=false   ← 读口说不在
 *   22:50:53  [归零兽] addFreshEntity 未成功（返回 false）⇒ 下一轮继续      ← 再入世界被拒
 * </pre>
 * “不在”是由 {@code level.getEntities()} 得出的；而对手可以把这条链上的五个对象逐层换掉
 * （{@code entityManager→RejectingManager}、{@code visibleEntityStorage→NoopEntityLookup}、
 * {@code byId/byUuid→PutDiscardMaps}、{@code entityGetter→PlayerOnlyEntityGetter}、
 * {@code entityTickList} 被换）。读口被接管时，{@code stillInLevel()} 会**稳定地说谎**，
 * 我们就会“判缺失 → 反复 add → 永远失败”，日志还全是“已修”。
 *
 * <h2>刀法（只认“实例变了”，不点名任何模组）</h2>
 * <ol>
 *   <li>服务端启动时给每个维度拍**原件快照**（五层对象 + 它们各自的字段句柄）；</li>
 *   <li>每次判据前做身份校验；任何一层不是快照里的那个实例 ⇒ 记一行 {@code [修703 读口]} 并
 *       **写回快照**（final 用 {@link UnsafeKit}），**写后读回自证**；</li>
 *   <li>写不回去就记一次 {@code RESTORE_FAIL} 并**不再重试该字段**（对 1ms/10ms 重申的对手不拉锯）；</li>
 *   <li>校验不通过时 {@link #inLevel} 返回 -1（未知），调用方**不许**据此再入世界（宁可不动手）。</li>
 * </ol>
 *
 * <p><b>诚实边界</b>：这是“读口对象层”的守护，不保证对手用 {@code Unsafe} 直改地图内容也能发现；
 * 直改地图内容由 {@code BaneCore.stillInLevel} 的对象级遍历兜（逐个对象 identity 比对）。
 */
public final class ReadSurfaceAudit {

    /** 读口对象被换次数（自证）。 */
    public static final AtomicLong FOREIGN = new AtomicLong();
    /** 写回成功次数（自证）。 */
    public static final AtomicLong RESTORED = new AtomicLong();
    /** 写回失败次数（自证：失败后该字段不再重试）。 */
    public static final AtomicLong RESTORE_FAIL = new AtomicLong();
    /** 审计轮次（自证：证明这条链真的在跑）。 */
    public static final AtomicLong CHECKS = new AtomicLong();
    /** 直插实体表成功次数。 */
    public static final AtomicLong DIRECT_INSERT = new AtomicLong();
    /** 最近一次动作。 */
    private static volatile String last = "-";
    /** 已经放弃（写不回去）的字段键：{@code 维度|字段}。 */
    private static final java.util.Set<String> GIVEN_UP = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 日志节流（每维度 5 秒）。 */
    private static final Map<ServerLevel, Long> LAST_LOG = Collections.synchronizedMap(new WeakHashMap<ServerLevel, Long>());
    /** 【修704】trusted 结果缓存（1 秒）：原来每次判据都全量校验 13 个反射字段 ⇒ 该局 110 次/秒。 */
    private static final Map<ServerLevel, long[]> TRUST_CACHE = Collections.synchronizedMap(new WeakHashMap<ServerLevel, long[]>());
    /** 维度 → 快照（弱键：不阻止维度被卸载回收）。 */
    private static final Map<ServerLevel, Snapshot> SNAPS = Collections.synchronizedMap(new WeakHashMap<ServerLevel, Snapshot>());

    private ReadSurfaceAudit() {
    }

    /** 一个维度的五层原件。 */
    private static final class Snapshot {
        Object manager;
        Object lookup;
        Object sectionStorage;
        Object tickList;
        Object entityGetter;
        Field managerField;
        Field lookupField;
        Field tickListField;
        Field getterField;
        Field byIdField;
        Field byUuidField;
        Object byId;
        Object byUuid;
        boolean capturedLate;
    }

    // ------------------------------------------------------------------ 事件

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        try {
            MinecraftServer server = event.getServer();
            if (server == null) {
                return;
            }
            for (ServerLevel level : server.getAllLevels()) {
                capture(level, false);
            }
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.started", t);
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        try {
            SNAPS.clear();
            LAST_LOG.clear();
            GIVEN_UP.clear();
            TRUST_CACHE.clear();
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.stopping", t);
        }
    }

    // ------------------------------------------------------------------ 判据

    /**
     * 读口是否可信（服务端线程调用）。
     *
     * @return true = 五层都与启动快照同实例（或已写回成功）；false = 已经被接管且写不回去
     */
    public static boolean trusted(ServerLevel level) {
        try {
            if (level == null) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            long[] c = TRUST_CACHE.get(level);
            if (c != null && now - c[0] < 1000L) {
                return c[1] != 0L;
            }
            boolean ok = trustedUncached(level);
            TRUST_CACHE.put(level, new long[]{now, ok ? 1L : 0L});
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.trusted", t);
            return true;
        }
    }

    /** 不做缓存的全量身份校验（1 秒最多一次；真正要重加时才会走到它的结果）。 */
    private static boolean trustedUncached(ServerLevel level) {
        try {
            Snapshot snap = SNAPS.get(level);
            if (snap == null) {
                snap = capture(level, true);
                if (snap == null) {
                    return true; // 拍不到快照 ⇒ 不做判断（避免把“我们不会看”当成“对手在动手”）
                }
            }
            CHECKS.incrementAndGet();
            boolean ok = true;
            // ① 维度 → 实体管理器
            Object mgr = readField(level, "f_143244_", "entityManager");
            if (!same(mgr, snap.manager)) {
                ok &= restore(level, "manager", level, snap.managerField, snap.manager, mgr);
                mgr = readField(level, "f_143244_", "entityManager");
            }
            if (mgr == null || !same(mgr, snap.manager)) {
                return false;
            }
            // ② 管理器 → visibleEntityStorage / sectionStorage / entityGetter
            Object lookup = readField(mgr, "f_157494_", "visibleEntityStorage");
            if (!same(lookup, snap.lookup)) {
                ok &= restore(level, "lookup", mgr, snap.lookupField, snap.lookup, lookup);
                lookup = readField(mgr, "f_157494_", "visibleEntityStorage");
            }
            Object section = readField(mgr, "f_157495_", "sectionStorage");
            Object getter = readField(mgr, "f_157496_", "entityGetter");
            if (!same(getter, snap.entityGetter)) {
                ok &= restore(level, "getter", mgr, snap.getterField, snap.entityGetter, getter);
                getter = readField(mgr, "f_157496_", "entityGetter");
            }
            // 【修728】适配器自己另存了 visibleEntities/sectionStorage：只把管理器字段写回原件还不够，
            // 适配器内部若指向诱饵表，level.getEntities() 仍然“稳定说谎”（L-99 第 2 条）。
            EntitySurface.alignAdapter(getter, snap.lookup, snap.sectionStorage);
            // ③ lookup → byId / byUuid（都是 final：被换成 PutDiscardMaps 时普通反射写不回去）
            if (lookup != null) {
                Object byId = snap.byIdField == null ? null : get(snap.byIdField, lookup);
                Object byUuid = snap.byUuidField == null ? null : get(snap.byUuidField, lookup);
                if (!same(byId, snap.byId)) {
                    ok &= restore(level, "byId", lookup, snap.byIdField, snap.byId, byId);
                }
                if (!same(byUuid, snap.byUuid)) {
                    ok &= restore(level, "byUuid", lookup, snap.byUuidField, snap.byUuid, byUuid);
                }
            }
            // ④ 维度 → EntityTickList
            Object tick = readField(level, "f_143243_", "entityTickList");
            if (!same(tick, snap.tickList)) {
                ok &= restore(level, "tickList", level, snap.tickListField, snap.tickList, tick);
            }
            if (!ok) {
                note(level, "读口已被接管且写不回去 ⇒ 本轮判据按“未知”处理（不再据此再入世界）");
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.trusted", t);
            return true; // 判据异常按“可信”处理：宁可少一次“未知”，也不让审计本身把自愈卡死
        }
    }

    /**
     * 三态“在不在”：1=在，0=不在，-1=读口不可信（不许据此动手）。
     *
     * <p>与 {@link BaneCore#stillInLevel(Entity)} 的分工：那条链会尝试各种绕行读法；
     * 这里只负责先回答“这条链的结果现在能不能信”。
     */
    public static int inLevel(ServerLevel level, Entity e) {
        try {
            if (e == null) {
                return 0;
            }
            if (!trusted(level)) {
                return -1;
            }
            Object mgr = manager(level);
            Object lookup = mgr == null ? null : readField(mgr, "f_157494_", "visibleEntityStorage");
            // 【修723】当前字段被换成过滤克隆时，用启动快照里的原件回答“它还在不在”。
            Object original = originalLookup(level);
            if (original != null) {
                lookup = original;
            }
            if (lookup instanceof EntityLookup<?> table) {
                try {
                    if (table.getEntity(e.getId()) == e || table.getEntity(e.getUUID()) == e) {
                        return 1;
                    }
                } catch (Throwable ignored) {
                    /* 允许：单表查询异常落下面的对象级遍历 */
                }
            }
            return BaneCore.stillInLevel(e) ? 1 : 0;
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.inLevel", t);
            return -1;
        }
    }

    /** 【修704】取维度的 EntityLookup（给段回调修复/直插用）。 */
    public static Object lookup(ServerLevel level) {
        try {
            Object mgr = manager(level);
            return mgr == null ? null : readField(mgr, "f_157494_", "visibleEntityStorage");
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.lookup", t);
            return null;
        }
    }

    /** 【修704】取维度的 EntitySectionStorage（给段回调修复用）。 */
    public static Object sectionStorage(ServerLevel level) {
        try {
            Object mgr = manager(level);
            return mgr == null ? null : readField(mgr, "f_157495_", "sectionStorage");
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.sectionStorage", t);
            return null;
        }
    }

    /** 取维度的实体管理器（反射 + 类型兜底）。 */
    public static Object manager(ServerLevel level) {
        try {
            Object mgr = readField(level, "f_143244_", "entityManager");
            if (mgr != null) {
                return mgr;
            }
            return fieldOfType(level, PersistentEntitySectionManager.class);
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.manager", t);
            return null;
        }
    }

    // ------------------------------------------------------------------ 【修723】启动快照原件

    /** 启动时拍下的**原版实体管理器**（即使 level.entityManager 字段被换成 RejectingManager，它也还在）。 */
    public static Object originalManager(ServerLevel level) {
        Snapshot s = SNAPS.get(level);
        return s == null ? null : s.manager;
    }

    /** 启动快照里的 visibleEntityStorage（byId/byUuid 所在对象）。 */
    public static Object originalLookup(ServerLevel level) {
        Snapshot s = SNAPS.get(level);
        return s == null ? null : s.lookup;
    }

    /** 启动快照里的 EntitySectionStorage。 */
    public static Object originalSectionStorage(ServerLevel level) {
        Snapshot s = SNAPS.get(level);
        return s == null ? null : s.sectionStorage;
    }

    /** 启动快照里的 EntityTickList。 */
    public static Object originalTickList(ServerLevel level) {
        Snapshot s = SNAPS.get(level);
        return s == null ? null : s.tickList;
    }

    /** 启动快照里的 LevelEntityGetter（命令/选择器读的那条链的原件）。 */
    public static LevelEntityGetter<Entity> originalGetter(ServerLevel level) {
        try {
            Snapshot s = SNAPS.get(level);
            if (s != null && s.entityGetter instanceof LevelEntityGetter<?>) {
                @SuppressWarnings("unchecked")
                LevelEntityGetter<Entity> g = (LevelEntityGetter<Entity>) s.entityGetter;
                return g;
            }
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.originalGetter", t);
        }
        return null;
    }

    /**
     * 【修723】直插**启动快照原件**：不经过当前 {@code level.entityManager} 字段，也不经过
     * 可能被换掉的 byId/byUuid/getter。写后用同一张表读回自证。
     *
     * <p>为什么必须另开这一条：外部模组 的 {@code RejectingManager.addNewEntity} 会按
     * {@code gone()} 拒收；而它换掉的 byId/byUuid 是 {@code PutDiscardMaps}，put 进去等于丢进黑洞。
     * 启动快照里的原件不会跟着字段一起被换，是唯一的“硬”写入面。
     */
    public static boolean insertDirectOriginal(ServerLevel level, Entity e) {
        if (level == null || e == null) {
            return false;
        }
        try {
            Snapshot s = SNAPS.get(level);
            if (s == null) {
                s = capture(level, true);
            }
            if (s == null || s.manager == null || s.lookup == null) {
                last = "直插原件：无快照";
                return false;
            }
            // ① 先把字段写回快照对象（对手可能把 manager 内部字段换成过滤克隆）
            if (s.lookupField != null) {
                Object cur = get(s.lookupField, s.manager);
                if (cur != s.lookup) {
                    UnsafeKit.setObjectField(s.manager, s.lookupField, s.lookup);
                }
            }
            if (s.getterField != null) {
                Object cur = get(s.getterField, s.manager);
                if (cur != s.entityGetter) {
                    UnsafeKit.setObjectField(s.manager, s.getterField, s.entityGetter);
                }
            }
            if (s.byIdField != null) {
                Object cur = get(s.byIdField, s.lookup);
                if (cur != s.byId) {
                    UnsafeKit.setObjectField(s.lookup, s.byIdField, s.byId);
                }
            }
            if (s.byUuidField != null) {
                Object cur = get(s.byUuidField, s.lookup);
                if (cur != s.byUuid) {
                    UnsafeKit.setObjectField(s.lookup, s.byUuidField, s.byUuid);
                }
            }
            // ② 身份件三表：直接 put（不走 EntityLookup.add —— 它在 UUID 已存在时只打 WARN 不覆盖）
            Object id = rawId(e);
            Object uuid = rawUuid(e);
            if (id != null && s.byId instanceof Int2ObjectMap<?>) {
                @SuppressWarnings("unchecked")
                Int2ObjectMap<Object> byId = (Int2ObjectMap<Object>) s.byId;
                byId.put(((Integer) id).intValue(), e);
            }
            if (uuid != null && s.byUuid instanceof Map<?, ?>) {
                @SuppressWarnings("unchecked")
                Map<Object, Object> byUuid = (Map<Object, Object>) s.byUuid;
                byUuid.put(uuid, e);
            }
            // ③ 段容器 + tick 表（修728：段容器的 add 可能是静默拒收代理，要按实例验证/换原版容器）
            if (s.sectionStorage != null) {
                EntitySurface.ensureSection(s.sectionStorage, e, Entity.class);
            }
            EntitySurface.alignAdapter(s.entityGetter, s.lookup, s.sectionStorage);
            if (s.tickList instanceof EntityTickList tick) {
                try {
                    if (!tick.contains(e)) {
                        tick.add(e);
                    }
                } catch (Throwable t) {
                    SilentWatch.note("ReadSurfaceAudit.tickInsert", t);
                }
            }
            // ④ 写后读回：只认同一实例
            boolean back = true;
            if (s.byId instanceof Int2ObjectMap<?>) {
                Object got = ((Int2ObjectMap<?>) s.byId).get(e.getId());
                back &= got == e;
            }
            if (s.byUuid instanceof Map<?, ?>) {
                Object got = ((Map<?, ?>) s.byUuid).get(e.getUUID());
                back &= got == e;
            }
            if (back) {
                try {
                    CallbackGuard.repair(s.manager, s.sectionStorage, e);
                } catch (Throwable t) {
                    SilentWatch.note("ReadSurfaceAudit.callbackRepair", t);
                }
                try {
                    e.onAddedToWorld();
                } catch (Throwable t) {
                    SilentWatch.note("ReadSurfaceAudit.onAddedToWorld", t);
                }
                DIRECT_INSERT.incrementAndGet();
                last = "直插原件成功 id=" + safeId(e);
            } else {
                last = "直插原件未生效 id=" + safeId(e);
            }
            return back;
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.insertDirectOriginal", t);
            return false;
        }
    }

    /**
     * 【修724】每 tick 的轻量“四表存在性”检查：byId / byUuid / 段容器 / tick 表。
     *
     * <p>与 {@link #insertDirectOriginal} 的分工：这里**不重写全部字段、不触发 onAddedToWorld**，
     * 只在被任何模组直删/换容器时把同一实例补回；发现容器被换就把启动快照原件写回。
     * 返回 false 只表示“本轮没补齐”，下一 tick 继续。
     */
    public static boolean ensureTables(ServerLevel level, Entity e) {
        if (level == null || e == null) {
            return false;
        }
        try {
            Snapshot s = SNAPS.get(level);
            if (s == null) {
                s = capture(level, true);
            }
            if (s == null || s.manager == null || s.lookup == null) {
                return false;
            }
            boolean changed = false;
            // ① level.entityManager 字段被换成 RejectingManager ⇒ 写回启动快照
            if (s.managerField != null) {
                Object cur = readField(level, "f_143244_", "entityManager");
                if (cur != s.manager && UnsafeKit.setObjectField(level, s.managerField, s.manager)) {
                    changed = true;
                }
            }
            // ② manager 内部 lookup/getter 字段被换 ⇒ 写回
            if (s.lookupField != null) {
                Object cur = get(s.lookupField, s.manager);
                if (cur != s.lookup && UnsafeKit.setObjectField(s.manager, s.lookupField, s.lookup)) {
                    changed = true;
                }
            }
            if (s.getterField != null) {
                Object cur = get(s.getterField, s.manager);
                if (cur != s.entityGetter && UnsafeKit.setObjectField(s.manager, s.getterField, s.entityGetter)) {
                    changed = true;
                }
            }
            // 【修728】适配器内部引用也要对回原件（L-99：适配器另有 f_156940_/f_156941_）
            if (EntitySurface.alignAdapter(s.entityGetter, s.lookup, s.sectionStorage)) {
                changed = true;
            }
            // ③ byId / byUuid 容器被换 ⇒ 写回快照，再按同一实例补键
            if (s.byIdField != null && get(s.byIdField, s.lookup) != s.byId) {
                changed |= UnsafeKit.setObjectField(s.lookup, s.byIdField, s.byId);
            }
            if (s.byUuidField != null && get(s.byUuidField, s.lookup) != s.byUuid) {
                changed |= UnsafeKit.setObjectField(s.lookup, s.byUuidField, s.byUuid);
            }
            int id = RawIdentity.rawId(e);
            java.util.UUID uuid = RawIdentity.rawUuid(e);
            boolean idOk = false;
            boolean uuidOk = false;
            if (s.byId instanceof Int2ObjectMap<?> byId) {
                Object got = byId.get(id);
                if (got != e) {
                    @SuppressWarnings("unchecked")
                    Int2ObjectMap<Object> map = (Int2ObjectMap<Object>) byId;
                    map.put(id, e);
                    changed = true;
                }
                idOk = byId.get(id) == e;
            }
            if (s.byUuid instanceof Map<?, ?> byUuid) {
                Object got = byUuid.get(uuid);
                if (got != e) {
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> map = (Map<Object, Object>) byUuid;
                    map.put(uuid, e);
                    changed = true;
                }
                uuidOk = byUuid.get(uuid) == e;
            }
            // ④ 段容器：按实例验证；add 被静默拒收时换原版 ClassInstanceMultiMap（L-98）
            boolean hadSection = EntitySurface.sectionHas(s.sectionStorage, e);
            boolean secOk = EntitySurface.ensureSection(s.sectionStorage, e, Entity.class);
            if (secOk && !hadSection) {
                changed = true;
            }
            // ⑤ tick 表
            boolean tickOk = false;
            if (s.tickList instanceof EntityTickList tick) {
                tickOk = tick.contains(e);
                if (!tickOk) {
                    tick.add(e);
                    tickOk = tick.contains(e);
                    changed |= tickOk;
                }
            }
            if (changed) {
                DIRECT_INSERT.incrementAndGet();
                last = "四表补 id=" + safeId(e);
            }
            return idOk && uuidOk && secOk && tickOk;
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.ensureTables", t);
            return false;
        }
    }

    private static Object rawId(Entity e) {
        try {
            return Integer.valueOf(RawIdentity.rawId(e));
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object rawUuid(Entity e) {
        try {
            return RawIdentity.rawUuid(e);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 【修728】把同一实例从某个**不是主维度**的表层里清掉。
     *
     * <p>为“对手把实体 level 字段改到别的维度”准备：先把同一实例从远端 byId/byUuid/段/tick
     * 里移除，再由调用方 {@code RawIdentity.rehome} 拉回主维度并按同一实例重插。
     * 只按引用匹配，不碰别的实体。
     */
    public static boolean purgeFrom(ServerLevel level, Entity e) {
        try {
            if (level == null || e == null) {
                return false;
            }
            Snapshot s = SNAPS.get(level);
            Object lookup = s != null && s.lookup != null ? s.lookup : lookup(level);
            Object storage = s != null && s.sectionStorage != null ? s.sectionStorage : sectionStorage(level);
            boolean any = EntitySurface.purge(lookup, storage, e);
            Object tick = s != null && s.tickList != null ? s.tickList : readField(level, "f_143243_", "entityTickList");
            if (tick instanceof EntityTickList list) {
                try {
                    list.remove(e);
                    any = true;
                } catch (Throwable t) {
                    SilentWatch.note("ReadSurfaceAudit.purgeTick", t);
                }
            }
            return any;
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.purgeFrom", t);
            return false;
        }
    }

    /**
     * 最后一条再入世界路径：**不经过事件、不经过管理器方法**，直接把同一实例塞回三张表 + tick 表。
     *
     * <p>用于“管理器的 add 被事件/管理器拒绝”这一档。边界：不重建 {@code levelCallback}
     * （那是包内构造器），因此日志必须标 {@code DIRECT_TABLE}，并且只用在我们自己的在册实体上。
     */
    public static boolean insertDirect(ServerLevel level, Entity e) {
        try {
            if (level == null || e == null) {
                return false;
            }
            // 【修723】优先直插启动快照原件：当前 manager 可能是 RejectingManager，字段也可能被换。
            if (insertDirectOriginal(level, e)) {
                return true;
            }
            Object mgr = manager(level);
            if (mgr == null) {
                last = "直插：取不到管理器";
                return false;
            }
            Object lookup = readField(mgr, "f_157494_", "visibleEntityStorage");
            Object storage = readField(mgr, "f_157495_", "sectionStorage");
            Object tick = readField(level, "f_143243_", "entityTickList");
            boolean any = false;
            if (lookup instanceof EntityLookup) {
                try {
                    ((EntityLookup<Entity>) lookup).add(e);
                    any = true;
                } catch (Throwable ignored) {
                    /* 允许：表拒绝（PutDiscardMaps/重复 UUID）时继续尝试段容器 */
                }
            }
            if (storage instanceof EntitySectionStorage) {
                try {
                    long key = net.minecraft.core.SectionPos.asLong(e.blockPosition());
                    EntitySection<Entity> section = ((EntitySectionStorage<Entity>) storage).getOrCreateSection(key);
                    section.add(e);
                    any = true;
                } catch (Throwable ignored) {
                    /* 允许：段容器写入失败不影响 tick 表补回 */
                }
            }
            if (tick instanceof EntityTickList) {
                try {
                    ((EntityTickList) tick).add(e);
                    any = true;
                } catch (Throwable ignored) {
                    /* 允许：tick 表补回失败（下一轮再试） */
                }
            }
            boolean back = lookup instanceof EntityLookup && ((EntityLookup<Entity>) lookup).getEntity(e.getUUID()) == e;
            if (back) {
                DIRECT_INSERT.incrementAndGet();
                last = "直插成功 id=" + safeId(e);
            } else {
                last = "直插未生效 id=" + safeId(e);
            }
            return back;
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.insertDirect", t);
            return false;
        }
    }

    // ------------------------------------------------------------------ 快照 / 写回

    private static Snapshot capture(ServerLevel level, boolean late) {
        try {
            Snapshot s = new Snapshot();
            s.capturedLate = late;
            s.managerField = field(level.getClass(), ServerLevel.class, "f_143244_", "entityManager");
            s.manager = s.managerField != null ? get(s.managerField, level) : fieldOfType(level, PersistentEntitySectionManager.class);
            if (s.manager != null) {
                Class<?> mc = s.manager.getClass();
                s.lookupField = field(mc, PersistentEntitySectionManager.class, "f_157494_", "visibleEntityStorage");
                s.getterField = field(mc, PersistentEntitySectionManager.class, "f_157496_", "entityGetter");
                s.lookup = s.lookupField != null ? get(s.lookupField, s.manager) : fieldOfType(s.manager, EntityLookup.class);
                s.sectionStorage = fieldOfType(s.manager, EntitySectionStorage.class);
                s.entityGetter = s.getterField != null ? get(s.getterField, s.manager) : fieldOfType(s.manager, LevelEntityGetter.class);
            }
            s.tickListField = field(level.getClass(), ServerLevel.class, "f_143243_", "entityTickList");
            s.tickList = s.tickListField != null ? get(s.tickListField, level) : fieldOfType(level, EntityTickList.class);
            if (s.lookup != null) {
                s.byIdField = field(s.lookup.getClass(), EntityLookup.class, "f_156807_", "byId");
                s.byUuidField = field(s.lookup.getClass(), EntityLookup.class, "f_156808_", "byUuid");
                s.byId = s.byIdField != null ? get(s.byIdField, s.lookup) : null;
                s.byUuid = s.byUuidField != null ? get(s.byUuidField, s.lookup) : null;
            }
            SNAPS.put(level, s);
            if (late) {
                last = "迟到快照 " + level.dimension().location();
                GuardEvents.reportThrottled("readSurfaceLate:" + level.dimension().location(),
                        "[修703 读口] 该维度没有启动快照，已按当前对象补拍（若本局此前已被接管，这份基线不可信）");
            }
            return s;
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.capture", t);
            return null;
        }
    }

    /** 写回一个被换的对象；写后读回自证。失败只记一次（不拉锯）。 */
    private static boolean restore(ServerLevel level, String slot, Object owner, Field field,
                                   Object expect, Object current) {
        try {
            FOREIGN.incrementAndGet();
            String key = level.dimension().location() + "|" + slot;
            note(level, "读口对象被换：" + slot + " 现=" + className(current) + " 原=" + className(expect));
            if (field == null || owner == null || GIVEN_UP.contains(key)) {
                return GIVEN_UP.contains(key) ? false : same(readField(owner, field), expect);
            }
            boolean ok = UnsafeKit.setObjectField(owner, field, expect);
            Object back = get(field, owner);
            if (ok && back == expect) {
                RESTORED.incrementAndGet();
                last = "写回 " + slot;
                return true;
            }
            RESTORE_FAIL.incrementAndGet();
            GIVEN_UP.add(key);
            last = "写回失败 " + slot;
            note(level, "读口写回失败（本字段本局不再重试）：" + slot + " 现=" + className(back));
            return false;
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.restore", t);
            return false;
        }
    }

    private static Object readField(Object owner, Field field) {
        return owner == null || field == null ? null : get(field, owner);
    }

    private static Object get(Field field, Object owner) {
        try {
            return field.get(owner);
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.get", t);
            return null;
        }
    }

    private static boolean same(Object a, Object b) {
        return a == b;
    }

    /** 反射读字段（官方名 / SRG 名双候选，沿类链找）。 */
    private static Object readField(Object owner, String... names) {
        if (owner == null) {
            return null;
        }
        try {
            for (String n : names) {
                for (Class<?> c = owner.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    try {
                        Field f = c.getDeclaredField(n);
                        f.setAccessible(true);
                        return f.get(owner);
                    } catch (NoSuchFieldException ignored) {
                        /* 换下一个候选名/上一层 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.read", t);
        }
        return null;
    }

    /** 取类链上指定名字的字段句柄（官方名 / SRG 名）。 */
    private static Field field(Class<?> start, Class<?> stopAt, String... names) {
        try {
            for (Class<?> c = start; c != null && c != Object.class; c = c.getSuperclass()) {
                for (String n : names) {
                    try {
                        Field f = c.getDeclaredField(n);
                        f.setAccessible(true);
                        return f;
                    } catch (NoSuchFieldException ignored) {
                        /* 换下一个候选名 */
                    }
                }
                if (c == stopAt) {
                    break;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.field", t);
        }
        return null;
    }

    /** 类型唯一的实例字段（不点名、不猜 SRG）。 */
    private static Object fieldOfType(Object owner, Class<?> type) {
        return owner == null ? null : fieldOfType(owner.getClass(), owner, type);
    }

    private static Object fieldOfType(Class<?> start, Object owner, Class<?> type) {
        try {
            for (Class<?> c = start; c != null && c != Object.class; c = c.getSuperclass()) {
                Field found = null;
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || !type.isAssignableFrom(f.getType())) {
                        continue;
                    }
                    if (found != null) {
                        found = null; // 同类里不唯一 ⇒ 不猜
                        break;
                    }
                    found = f;
                }
                if (found != null) {
                    found.setAccessible(true);
                    return found.get(owner);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.typeField", t);
        }
        return null;
    }

    private static void note(ServerLevel level, String msg) {
        try {
            long now = TrustedClock.monoMillis();
            Long prev = LAST_LOG.get(level);
            if (prev != null && now - prev.longValue() < 5000L) {
                return;
            }
            LAST_LOG.put(level, Long.valueOf(now));
            last = msg;
            GuardEvents.reportThrottled("readSurface:" + (level == null ? "-" : level.dimension().location()),
                    "[修703 读口] " + msg);
        } catch (Throwable t) {
            SilentWatch.note("ReadSurfaceAudit.note", t);
        }
    }

    private static String className(Object o) {
        try {
            return o == null ? "null" : o.getClass().getName();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static int safeId(Entity e) {
        try {
            return e.getId();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 自证行（归零兽/GuardPulse 用）。 */
    public static String line() {
        return "读口=审" + CHECKS.get() + "/换" + FOREIGN.get() + "/回" + RESTORED.get()
                + "/败" + RESTORE_FAIL.get() + "/直插" + DIRECT_INSERT.get()
                + (last.equals("-") ? "" : "（" + last + "）");
    }
}
