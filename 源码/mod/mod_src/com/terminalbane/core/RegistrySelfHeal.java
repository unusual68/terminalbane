package com.terminalbane.core;

import com.google.common.collect.BiMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.ObjectList;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraftforge.registries.ForgeRegistry;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 自有注册项的内存自愈与查询回退。
 *
 * <p>保护范围：{@code BuiltInRegistries.ITEM} 与 {@code BuiltInRegistries.ENTITY_TYPE} 中
 * 所有 {@code terminalbane} 命名空间的自有注册条目（只通过注册表公开 API 的
 * {@code keySet/get/getHolder/getId} 枚举与取快照，不扫描也不改动其它命名空间的条目）。
 * 对每个自有条目，在 MappedRegistry 映射、Forge 包装层 holders 表、ForgeRegistry 映射里
 * 保存一份原始引用与条目快照。一旦发现对应字段被替换、条目被移除或被同名顶替，只对
 * 缺失/被顶替的自有条目做最小原地回写（保持原字段引用；不整表回写、不动其它条目、
 * 不动注册表冻结状态）。
 *
 * <p>在下一次校验之前，注册表查询 HEAD 的兜底会把指向"我方物品/实体类型/键/数字 ID"
 * 的查询直接解析回我方对象，避免存档读取/渲染/命令补全时短暂变成空气。兜底按
 * "注册表对象 + 自有对象/ID/键/数字 ID" 精确匹配，非自有对象一律放行。
 *
 * <p>开关：{@link BaneConfig#registrySelfHeal} 控制 {@link #verifyAndRepair()}（关=直接返回 0，
 * 不捕获也不回写）；{@link BaneConfig#registryQueryFallback} 控制全部 {@code fallback*} 查询
 * （关=返回 null/-1 表示未命中，让原方法继续）。两者相互独立。
 *
 * <p>范围边界：不修改/删除任何 Mod 或游戏文件；所有动作只在当前进程内的注册表映射上进行；
 * 任何异常只留痕不抛出。版本适配：Forge 1.20.1 的 MappedRegistry 与 ForgeRegistry 私有字段名
 * 按官方名/SRG 双名查找，找不到对应层时退化为只保能识别的层。
 */
public final class RegistrySelfHeal {

    private static final String NS = "terminalbane";

    private static final AtomicLong REPAIRS = new AtomicLong();
    private static final AtomicLong REPAIR_FAILS = new AtomicLong();
    private static final AtomicLong CAPTURE_FAILS = new AtomicLong();
    private static final AtomicLong FALLBACK_HITS = new AtomicLong();
    private static final AtomicLong FALLBACK_FAILS = new AtomicLong();

    /** 已捕获的全部自有条目快照；发布后只读。 */
    private static volatile Snapshot snapshot;

    private RegistrySelfHeal() {
    }

    /** 一层注册表结构（Mapped / Forge 包装 / ForgeRegistry）的原始快照（单个自有条目）。 */
    private static final class Link {
        Object registry;
        Object item;
        ResourceLocation id;
        ResourceKey<?> key;
        int numericId;

        Holder.Reference<?> mappedHolder;
        Holder.Reference<?> forgeHolder;

        boolean mappedUsed;
        Field mappedByLocation;
        Field mappedByKey;
        Field mappedByValue;
        Field mappedById;
        Field mappedToId;
        Field mappedHoldersInOrder;
        Object mappedByLocation0;
        Object mappedByKey0;
        Object mappedByValue0;
        Object mappedById0;
        Object mappedToId0;

        boolean wrapperUsed;
        Field wrapperByName;
        Field wrapperByValue;
        Field wrapperById;
        Field wrapperSorted;
        Object wrapperByName0;
        Object wrapperByValue0;
        Object wrapperById0;

        boolean forgeUsed;
        Object forge;
        Field forgeNames;
        Field forgeKeys;
        Field forgeIds;
        Field forgeAvailability;
        Field forgeDelegatesByName;
        Field forgeDelegatesByValue;
        Object forgeNames0;
        Object forgeKeys0;
        Object forgeIds0;
        Object forgeAvailability0;
        Object forgeDelegatesByName0;
        Object forgeDelegatesByValue0;
    }

    /** 一个注册表（物品或实体类型）的快照及按对象/名称/键/数字 ID 的索引。 */
    private static final class Index {
        Object registry;
        Object forge;
        String label;
        final List<Link> links = new ArrayList<>();
        final Map<Object, Link> byValue = new IdentityHashMap<>();
        final Map<ResourceLocation, Link> byId = new HashMap<>();
        final Map<ResourceKey<?>, Link> byKey = new HashMap<>();
        final Map<Integer, Link> byNumeric = new HashMap<>();
    }

    /** 全部自有注册表的不可变快照集合。 */
    private static final class Snapshot {
        final List<Index> indexes = new ArrayList<>();
    }

    /**
     * 首次成功捕获后保留快照；后续调用幂等返回。
     * 只读注册表，不修改任何注册表结构；注册表尚未就绪或暂无自有条目时返回，等待下次重试。
     */
    public static synchronized void ensureCaptured() {
        if (snapshot != null) {
            return;
        }
        try {
            Snapshot snap = new Snapshot();
            Index items = captureRegistry(BuiltInRegistries.ITEM, Registries.ITEM, "物品");
            if (items != null) {
                snap.indexes.add(items);
            }
            Index entities = captureRegistry(BuiltInRegistries.ENTITY_TYPE, Registries.ENTITY_TYPE, "实体类型");
            if (entities != null) {
                snap.indexes.add(entities);
            }
            if (snap.indexes.isEmpty()) {
                return;
            }
            snapshot = snap;
        } catch (Throwable t) {
            failCapture("RegistrySelfHeal.capture", t);
        }
    }

    /** 通过注册表公开 API 枚举并捕获一个注册表中全部自有命名空间条目。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Index captureRegistry(Registry registry, ResourceKey registryKey, String label) {
        if (registry == null) {
            return null;
        }
        try {
            Set<ResourceLocation> keys = registry.keySet();
            if (keys == null) {
                return null;
            }
            List<ResourceLocation> own = new ArrayList<>();
            for (ResourceLocation id : keys) {
                if (id != null && NS.equals(id.getNamespace())) {
                    own.add(id);
                }
            }
            if (own.isEmpty()) {
                return null;
            }
            own.sort(Comparator.comparing(ResourceLocation::toString));

            Index idx = new Index();
            idx.registry = registry;
            idx.label = label;

            // ── ① MappedRegistry 层（Forge 包装类继承自它；包装类的这几张表通常为空）──
            Field mappedByLocation = findField(MappedRegistry.class, "byLocation", "f_205841_");
            Field mappedByKey = findField(MappedRegistry.class, "byKey", "f_205842_");
            Field mappedByValue = findField(MappedRegistry.class, "byValue", "f_205843_");
            Field mappedById = findField(MappedRegistry.class, "byId", "f_122672_");
            Field mappedToId = findField(MappedRegistry.class, "toId", "f_122673_");
            Field mappedHoldersInOrder = findField(MappedRegistry.class, "holdersInOrder", "f_211051_");
            Object mappedByLocation0 = readField(mappedByLocation, registry);
            Object mappedByKey0 = readField(mappedByKey, registry);
            Object mappedByValue0 = readField(mappedByValue, registry);
            Object mappedById0 = readField(mappedById, registry);
            Object mappedToId0 = readField(mappedToId, registry);

            // ── ② Forge 包装层（NamespacedWrapper 等）：字段在当前注册表对象上 ──
            Field wrapperByName = findField(registry.getClass(), "holdersByName");
            Field wrapperByValue = findField(registry.getClass(), "holders");
            Field wrapperById = findField(registry.getClass(), "holdersById");
            Field wrapperSorted = findField(registry.getClass(), "holdersSorted");
            Object wrapperByName0 = readField(wrapperByName, registry);
            Object wrapperByValue0 = readField(wrapperByValue, registry);
            Object wrapperById0 = readField(wrapperById, registry);
            boolean wrapperUsable = wrapperByName != null && wrapperByValue != null && wrapperById != null
                    && (wrapperByName0 instanceof Map || wrapperByValue0 instanceof Map
                    || wrapperById0 instanceof java.util.List);

            // ── ③ ForgeRegistry 层 ──
            Field forgeNames = null;
            Field forgeKeys = null;
            Field forgeIds = null;
            Field forgeAvailability = null;
            Field forgeDelegatesByName = null;
            Field forgeDelegatesByValue = null;
            Object forgeNames0 = null;
            Object forgeKeys0 = null;
            Object forgeIds0 = null;
            Object forgeAvailability0 = null;
            Object forgeDelegatesByName0 = null;
            Object forgeDelegatesByValue0 = null;
            Field delegateField = findField(registry.getClass(), "delegate");
            Object delegate = readField(delegateField, registry);
            if (delegate instanceof ForgeRegistry<?>) {
                idx.forge = delegate;
                forgeNames = findField(ForgeRegistry.class, "names");
                forgeKeys = findField(ForgeRegistry.class, "keys");
                forgeIds = findField(ForgeRegistry.class, "ids");
                forgeAvailability = findField(ForgeRegistry.class, "availabilityMap");
                forgeDelegatesByName = findField(ForgeRegistry.class, "delegatesByName");
                forgeDelegatesByValue = findField(ForgeRegistry.class, "delegatesByValue");
                forgeNames0 = readField(forgeNames, delegate);
                forgeKeys0 = readField(forgeKeys, delegate);
                forgeIds0 = readField(forgeIds, delegate);
                forgeAvailability0 = readField(forgeAvailability, delegate);
                forgeDelegatesByName0 = readField(forgeDelegatesByName, delegate);
                forgeDelegatesByValue0 = readField(forgeDelegatesByValue, delegate);
            }
            boolean forgeUsable = idx.forge != null && forgeNames != null && forgeKeys != null && forgeIds != null
                    && forgeAvailability != null && forgeDelegatesByName != null && forgeDelegatesByValue != null;

            long failsBefore = CAPTURE_FAILS.get();
            for (ResourceLocation id : own) {
                try {
                    Object value = registry.get(id);
                    if (value == null) {
                        CAPTURE_FAILS.incrementAndGet();
                        continue;
                    }
                    ResourceKey key = ResourceKey.create(registryKey, id);
                    Holder.Reference<?> holder = lookupHolder(registry, key, value);
                    if (holder == null) {
                        CAPTURE_FAILS.incrementAndGet();
                        continue;
                    }
                    int numeric = registry.getId(value);
                    if (numeric < 0) {
                        CAPTURE_FAILS.incrementAndGet();
                        continue;
                    }

                    Link l = new Link();
                    l.registry = registry;
                    l.item = value;
                    l.id = id;
                    l.key = key;
                    l.numericId = numeric;
                    l.mappedHolder = holder;

                    l.mappedByLocation = mappedByLocation;
                    l.mappedByKey = mappedByKey;
                    l.mappedByValue = mappedByValue;
                    l.mappedById = mappedById;
                    l.mappedToId = mappedToId;
                    l.mappedHoldersInOrder = mappedHoldersInOrder;
                    l.mappedByLocation0 = mappedByLocation0;
                    l.mappedByKey0 = mappedByKey0;
                    l.mappedByValue0 = mappedByValue0;
                    l.mappedById0 = mappedById0;
                    l.mappedToId0 = mappedToId0;
                    l.mappedUsed = mapGet(l.mappedByLocation0, id) == holder
                            || mapGet(l.mappedByKey0, key) == holder
                            || mapGet(l.mappedByValue0, value) == holder;

                    l.wrapperByName = wrapperByName;
                    l.wrapperByValue = wrapperByValue;
                    l.wrapperById = wrapperById;
                    l.wrapperSorted = wrapperSorted;
                    l.wrapperByName0 = wrapperByName0;
                    l.wrapperByValue0 = wrapperByValue0;
                    l.wrapperById0 = wrapperById0;
                    l.wrapperUsed = wrapperUsable;

                    if (forgeUsable) {
                        l.forge = idx.forge;
                        l.forgeNames = forgeNames;
                        l.forgeKeys = forgeKeys;
                        l.forgeIds = forgeIds;
                        l.forgeAvailability = forgeAvailability;
                        l.forgeDelegatesByName = forgeDelegatesByName;
                        l.forgeDelegatesByValue = forgeDelegatesByValue;
                        l.forgeNames0 = forgeNames0;
                        l.forgeKeys0 = forgeKeys0;
                        l.forgeIds0 = forgeIds0;
                        l.forgeAvailability0 = forgeAvailability0;
                        l.forgeDelegatesByName0 = forgeDelegatesByName0;
                        l.forgeDelegatesByValue0 = forgeDelegatesByValue0;
                        l.forgeUsed = true;
                        Object holderObj = mapGet(forgeDelegatesByName0, id);
                        if (!(holderObj instanceof Holder.Reference<?>)) {
                            holderObj = mapGet(forgeDelegatesByValue0, value);
                        }
                        l.forgeHolder = holderObj instanceof Holder.Reference<?> hr ? hr : holder;
                    }

                    if (!l.mappedUsed && !l.wrapperUsed && !l.forgeUsed) {
                        CAPTURE_FAILS.incrementAndGet();
                        continue;
                    }
                    idx.links.add(l);
                    idx.byValue.put(value, l);
                    idx.byId.put(id, l);
                    idx.byKey.put(key, l);
                    idx.byNumeric.put(numeric, l);
                } catch (Throwable t) {
                    failCapture("RegistrySelfHeal.captureEntry", t);
                }
            }
            long skipped = CAPTURE_FAILS.get() - failsBefore;
            if (skipped > 0L) {
                try {
                    GuardEvents.reportThrottled("regguard-capture",
                            "[修351-W18 注册表] 自有" + label + "注册项快照捕获不完整（跳过 " + skipped
                                    + " 个，累计 " + CAPTURE_FAILS.get() + " 次）");
                } catch (Throwable ignored) {
                    SilentWatch.count("RegistrySelfHeal.captureSkipReport");
                }
            }
            return idx.links.isEmpty() ? null : idx;
        } catch (Throwable t) {
            failCapture("RegistrySelfHeal.captureRegistry", t);
            return null;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Holder.Reference<?> lookupHolder(Registry registry, ResourceKey<?> key, Object value) {
        try {
            Optional<Holder.Reference<?>> found = (Optional) registry.getHolder((ResourceKey) key);
            if (found != null && found.isPresent()) {
                return found.get();
            }
        } catch (Throwable t) {
            SilentWatch.note("RegistrySelfHeal.holderLookup", t);
        }
        try {
            if (value instanceof Item item) {
                return item.builtInRegistryHolder();
            }
            if (value instanceof EntityType<?> type) {
                return type.builtInRegistryHolder();
            }
        } catch (Throwable t) {
            SilentWatch.note("RegistrySelfHeal.builtinHolder", t);
        }
        return null;
    }

    /**
     * 校验并尝试原地恢复（受 {@link BaneConfig#registrySelfHeal} 控制）。
     * 只对缺失/被顶替的自有条目回写自己的 holder/value，保持原字段引用，不动其它条目。
     *
     * @return 0=开关关闭/完整或尚未捕获；1=发现异常并已恢复；-1=发现异常但恢复失败
     */
    public static int verifyAndRepair() {
        try {
            if (!BaneConfig.registrySelfHeal) {
                return 0;
            }
            Snapshot snap = snapshot;
            if (snap == null) {
                ensureCaptured();
                snap = snapshot;
            }
            if (snap == null) {
                return 0;
            }
            int repaired = 0;
            boolean failed = false;
            for (Index idx : snap.indexes) {
                for (Link l : idx.links) {
                    if (isIntact(l)) {
                        continue;
                    }
                    if (repair(l)) {
                        repaired++;
                    } else {
                        failed = true;
                        REPAIR_FAILS.incrementAndGet();
                        SilentWatch.note("RegistrySelfHeal.repair",
                                new IllegalStateException("own registry entry not restored: " + l.id));
                    }
                }
            }
            if (repaired > 0) {
                REPAIRS.addAndGet(repaired);
            }
            if (failed) {
                GuardEvents.reportThrottled("regguard-heal-fail",
                        "[修351-W18 注册表] 自有注册项回写失败（累计 " + REPAIR_FAILS.get() + " 次）");
                return -1;
            }
            if (repaired > 0) {
                GuardEvents.reportThrottled("regguard-heal",
                        "[修351-W18 注册表] 自有注册项被改动，已在内存中回写（本次 " + repaired
                                + " 项，累计 " + REPAIRS.get() + " 次）");
                return 1;
            }
            return 0;
        } catch (Throwable t) {
            SilentWatch.note("RegistrySelfHeal.verifyAndRepair", t);
            REPAIR_FAILS.incrementAndGet();
            try {
                GuardEvents.reportThrottled("regguard-heal-fail",
                        "[修351-W18 注册表] 自有注册项自愈异常（累计 " + REPAIR_FAILS.get() + " 次）");
            } catch (Throwable ignored) {
                SilentWatch.count("RegistrySelfHeal.reportFail");
            }
            return -1;
        }
    }

    public static long repairs() {
        return REPAIRS.get();
    }

    /** 查询回退命中累计次数（Mapped / Forge 两层都计入；未命中/开关关闭不计）。 */
    public static long fallbackHits() {
        return FALLBACK_HITS.get();
    }

    public static boolean captured() {
        return snapshot != null;
    }

    /**
     * 只读完整性查询：返回已捕获但当前快照层不完整的自有条目描述（不做回写）。
     * 尚未捕获/开关关闭时也可能非空（供告警展示）；空列表=当前未发现异常。
     */
    public static List<String> integrityIssues() {
        try {
            Snapshot snap = snapshot;
            if (snap == null) {
                return Collections.emptyList();
            }
            List<String> issues = new ArrayList<>();
            for (Index idx : snap.indexes) {
                for (Link l : idx.links) {
                    try {
                        if (!isIntact(l)) {
                            issues.add((idx.label == null ? "" : idx.label + " ")
                                    + (l.id == null ? "?" : l.id) + " 映射不完整");
                        }
                    } catch (Throwable t) {
                        SilentWatch.note("RegistrySelfHeal.integrityEntry", t);
                        issues.add((l.id == null ? "?" : l.id) + " 校验异常");
                    }
                }
            }
            return issues;
        } catch (Throwable t) {
            SilentWatch.note("RegistrySelfHeal.integrityIssues", t);
            return Collections.singletonList("自有注册项完整性查询异常");
        }
    }

    private static boolean isIntact(Link l) {
        if (l.mappedUsed) {
            if (!sameField(l.mappedByLocation, l.registry, l.mappedByLocation0)
                    || !sameField(l.mappedByKey, l.registry, l.mappedByKey0)
                    || !sameField(l.mappedByValue, l.registry, l.mappedByValue0)
                    || !sameField(l.mappedById, l.registry, l.mappedById0)
                    || !sameField(l.mappedToId, l.registry, l.mappedToId0)) {
                return false;
            }
            if (mapGet(l.mappedByLocation0, l.id) != l.mappedHolder
                    || mapGet(l.mappedByKey0, l.key) != l.mappedHolder
                    || mapGet(l.mappedByValue0, l.item) != l.mappedHolder) {
                return false;
            }
            if (!listHas(l.mappedById0, l.numericId, l.mappedHolder)) {
                return false;
            }
            if (!(l.mappedToId0 instanceof Object2IntMap<?> tim) || tim.getInt(l.item) != l.numericId) {
                return false;
            }
        }
        if (l.wrapperUsed) {
            if (!sameField(l.wrapperByName, l.registry, l.wrapperByName0)
                    || !sameField(l.wrapperByValue, l.registry, l.wrapperByValue0)
                    || !sameField(l.wrapperById, l.registry, l.wrapperById0)) {
                return false;
            }
            if (mapGet(l.wrapperByName0, l.id) != l.mappedHolder
                    || mapGet(l.wrapperByValue0, l.item) != l.mappedHolder
                    || !listHas(l.wrapperById0, l.numericId, l.mappedHolder)) {
                return false;
            }
            if (l.wrapperSorted != null) {
                Object sorted = readField(l.wrapperSorted, l.registry);
                if (sorted != null && !listHas(sorted, -1, l.mappedHolder)) {
                    return false;
                }
            }
        }
        if (l.forgeUsed) {
            if (!sameField(l.forgeNames, l.forge, l.forgeNames0)
                    || !sameField(l.forgeKeys, l.forge, l.forgeKeys0)
                    || !sameField(l.forgeIds, l.forge, l.forgeIds0)
                    || !sameField(l.forgeAvailability, l.forge, l.forgeAvailability0)
                    || !sameField(l.forgeDelegatesByName, l.forge, l.forgeDelegatesByName0)
                    || !sameField(l.forgeDelegatesByValue, l.forge, l.forgeDelegatesByValue0)) {
                return false;
            }
            if (mapGet(l.forgeNames0, l.id) != l.item
                    || mapGet(l.forgeKeys0, l.key) != l.item
                    || mapGet(l.forgeIds0, l.numericId) != l.item
                    || !bitSetHas(l.forgeAvailability0, l.numericId)
                    || mapGet(l.forgeDelegatesByName0, l.id) != l.forgeHolder
                    || mapGet(l.forgeDelegatesByValue0, l.item) != l.forgeHolder) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean repair(Link l) {
        try {
            if (l.mappedUsed) {
                setField(l.registry, l.mappedByLocation, l.mappedByLocation0);
                setField(l.registry, l.mappedByKey, l.mappedByKey0);
                setField(l.registry, l.mappedByValue, l.mappedByValue0);
                setField(l.registry, l.mappedById, l.mappedById0);
                setField(l.registry, l.mappedToId, l.mappedToId0);
                putEntry(l.mappedByLocation0, l.id, l.mappedHolder);
                putEntry(l.mappedByKey0, l.key, l.mappedHolder);
                putEntry(l.mappedByValue0, l.item, l.mappedHolder);
                listSet(l.mappedById0, l.numericId, l.mappedHolder);
                if (l.mappedToId0 instanceof Object2IntMap tim) {
                    tim.put(l.item, l.numericId);
                }
                if (l.mappedHoldersInOrder != null) {
                    setField(l.registry, l.mappedHoldersInOrder, null);
                }
            }
            if (l.wrapperUsed) {
                setField(l.registry, l.wrapperByName, l.wrapperByName0);
                setField(l.registry, l.wrapperByValue, l.wrapperByValue0);
                setField(l.registry, l.wrapperById, l.wrapperById0);
                putEntry(l.wrapperByName0, l.id, l.mappedHolder);
                putEntry(l.wrapperByValue0, l.item, l.mappedHolder);
                listSet(l.wrapperById0, l.numericId, l.mappedHolder);
                if (l.wrapperSorted != null) {
                    setField(l.registry, l.wrapperSorted, null);
                }
            }
            if (l.forgeUsed) {
                setField(l.forge, l.forgeNames, l.forgeNames0);
                setField(l.forge, l.forgeKeys, l.forgeKeys0);
                setField(l.forge, l.forgeIds, l.forgeIds0);
                setField(l.forge, l.forgeAvailability, l.forgeAvailability0);
                setField(l.forge, l.forgeDelegatesByName, l.forgeDelegatesByName0);
                setField(l.forge, l.forgeDelegatesByValue, l.forgeDelegatesByValue0);
                putEntry(l.forgeNames0, l.id, l.item);
                putEntry(l.forgeKeys0, l.key, l.item);
                putEntry(l.forgeIds0, l.numericId, l.item);
                if (l.forgeAvailability0 instanceof BitSet bits) {
                    bits.set(l.numericId, true);
                }
                putEntry(l.forgeDelegatesByName0, l.id, l.forgeHolder);
                putEntry(l.forgeDelegatesByValue0, l.item, l.forgeHolder);
            }
            return isIntact(l);
        } catch (Throwable t) {
            SilentWatch.note("RegistrySelfHeal.repair0", t);
            return false;
        }
    }

    /** 回退查询异常：计数 + 留痕 + 10 秒限流上报；调用方返回未命中让原方法继续（fail-safe）。 */
    private static void failFallback(String where, Throwable t) {
        SilentWatch.note(where, t);
        FALLBACK_FAILS.incrementAndGet();
        try {
            GuardEvents.reportThrottled("regguard-fallback",
                    "[修351-W18 注册表] 查询回退异常，已放行原方法（" + where
                            + "，累计 " + FALLBACK_FAILS.get() + " 次）");
        } catch (Throwable ignored) {
            SilentWatch.count("RegistrySelfHeal.fallbackReport");
        }
    }

    /** 快照捕获异常：计数 + 留痕 + 10 秒限流上报；本次跳过，下次校验再重试（fail-safe）。 */
    private static void failCapture(String where, Throwable t) {
        CAPTURE_FAILS.incrementAndGet();
        SilentWatch.note(where, t);
        try {
            GuardEvents.reportThrottled("regguard-capture",
                    "[修351-W18 注册表] 自有注册项快照捕获异常，已跳过本次（" + where
                            + "，累计 " + CAPTURE_FAILS.get() + " 次）");
        } catch (Throwable ignored) {
            SilentWatch.count("RegistrySelfHeal.captureReport");
        }
    }

    // ───────────────────────────── 查询回退（Mixin 调用） ─────────────────────────────

    private static Index indexByRegistry(Object registry) {
        if (registry == null) {
            return null;
        }
        Snapshot s = snapshot;
        if (s == null) {
            return null;
        }
        for (Index idx : s.indexes) {
            if (idx.registry == registry) {
                return idx;
            }
        }
        return null;
    }

    private static Index indexByForge(Object forge) {
        if (forge == null) {
            return null;
        }
        Snapshot s = snapshot;
        if (s == null) {
            return null;
        }
        for (Index idx : s.indexes) {
            if (idx.forge != null && idx.forge == forge) {
                return idx;
            }
        }
        return null;
    }

    public static ResourceLocation fallbackKey(Object registry, Object value) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByRegistry(registry);
            if (idx == null) {
                return null;
            }
            Link l = idx.byValue.get(value);
            if (l == null || l.id == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.id;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackKey", t);
            return null;
        }
    }

    public static Object fallbackValue(Object registry, ResourceLocation id) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByRegistry(registry);
            if (idx == null || id == null) {
                return null;
            }
            Link l = idx.byId.get(id);
            if (l == null || l.item == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.item;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackValue", t);
            return null;
        }
    }

    public static int fallbackId(Object registry, Object value) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return -1;
            }
            Index idx = indexByRegistry(registry);
            if (idx == null) {
                return -1;
            }
            Link l = idx.byValue.get(value);
            if (l == null) {
                return -1;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.numericId;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackId", t);
            return -1;
        }
    }

    public static Optional<ResourceKey<?>> fallbackResourceKey(Object registry, Object value) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByRegistry(registry);
            if (idx == null) {
                return null;
            }
            Link l = idx.byValue.get(value);
            if (l == null || l.key == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return Optional.of(l.key);
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackResourceKey", t);
            return null;
        }
    }

    public static Optional<Holder.Reference<?>> fallbackHolder(Object registry, ResourceKey<?> key) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByRegistry(registry);
            if (idx == null || key == null) {
                return null;
            }
            Link l = idx.byKey.get(key);
            if (l == null || l.mappedHolder == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return Optional.of(l.mappedHolder);
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackHolder", t);
            return null;
        }
    }

    public static Optional<Holder.Reference<?>> fallbackHolderById(Object registry, int id) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByRegistry(registry);
            if (idx == null) {
                return null;
            }
            Link l = idx.byNumeric.get(id);
            if (l == null || l.mappedHolder == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return Optional.of(l.mappedHolder);
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackHolderById", t);
            return null;
        }
    }

    public static Boolean fallbackContainsKey(Object registry, ResourceLocation id) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByRegistry(registry);
            if (idx == null || id == null || !idx.byId.containsKey(id)) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return Boolean.TRUE;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackContainsKey", t);
            return null;
        }
    }

    public static Object fallbackById(Object registry, int id) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByRegistry(registry);
            if (idx == null) {
                return null;
            }
            Link l = idx.byNumeric.get(id);
            if (l == null || l.item == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.item;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackById", t);
            return null;
        }
    }

    public static Object fallbackForgeRaw(Object forge, ResourceLocation id) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByForge(forge);
            if (idx == null || id == null) {
                return null;
            }
            Link l = idx.byId.get(id);
            if (l == null || !l.forgeUsed || l.item == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.item;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeRaw", t);
            return null;
        }
    }

    public static ResourceLocation fallbackForgeKey(Object forge, Object value) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByForge(forge);
            if (idx == null) {
                return null;
            }
            Link l = idx.byValue.get(value);
            if (l == null || !l.forgeUsed || l.id == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.id;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeKey", t);
            return null;
        }
    }

    public static Optional<ResourceKey<?>> fallbackForgeResourceKey(Object forge, Object value) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByForge(forge);
            if (idx == null) {
                return null;
            }
            Link l = idx.byValue.get(value);
            if (l == null || !l.forgeUsed || l.key == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return Optional.of(l.key);
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeResourceKey", t);
            return null;
        }
    }

    public static Boolean fallbackForgeContains(Object forge, ResourceLocation id) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByForge(forge);
            if (idx == null || id == null) {
                return null;
            }
            Link l = idx.byId.get(id);
            if (l == null || !l.forgeUsed) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return Boolean.TRUE;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeContains", t);
            return null;
        }
    }

    public static int fallbackForgeId(Object forge, Object value) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return -1;
            }
            Index idx = indexByForge(forge);
            if (idx == null) {
                return -1;
            }
            Link l = idx.byValue.get(value);
            if (l == null || !l.forgeUsed) {
                return -1;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.numericId;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeId", t);
            return -1;
        }
    }

    public static int fallbackForgeIdByName(Object forge, ResourceLocation id) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return -1;
            }
            Index idx = indexByForge(forge);
            if (idx == null || id == null) {
                return -1;
            }
            Link l = idx.byId.get(id);
            if (l == null || !l.forgeUsed) {
                return -1;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.numericId;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeIdByName", t);
            return -1;
        }
    }

    public static Object fallbackForgeValueById(Object forge, int id) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByForge(forge);
            if (idx == null) {
                return null;
            }
            Link l = idx.byNumeric.get(id);
            if (l == null || !l.forgeUsed || l.item == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.item;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeValueById", t);
            return null;
        }
    }

    public static ResourceKey<?> fallbackForgeKeyById(Object forge, int id) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByForge(forge);
            if (idx == null) {
                return null;
            }
            Link l = idx.byNumeric.get(id);
            if (l == null || !l.forgeUsed || l.key == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.key;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeKeyById", t);
            return null;
        }
    }

    public static Optional<Holder.Reference<?>> fallbackForgeDelegate(Object forge, Object value) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByForge(forge);
            if (idx == null) {
                return null;
            }
            Link l = idx.byValue.get(value);
            if (l == null || !l.forgeUsed || l.forgeHolder == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return Optional.of(l.forgeHolder);
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeDelegate", t);
            return null;
        }
    }

    public static Holder.Reference<?> fallbackForgeDelegateOrThrow(Object forge, Object value) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByForge(forge);
            if (idx == null) {
                return null;
            }
            Link l = idx.byValue.get(value);
            if (l == null || !l.forgeUsed || l.forgeHolder == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.forgeHolder;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeDelegateOrThrow", t);
            return null;
        }
    }

    public static Optional<Holder.Reference<?>> fallbackForgeDelegateByName(Object forge, ResourceLocation id) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByForge(forge);
            if (idx == null || id == null) {
                return null;
            }
            Link l = idx.byId.get(id);
            if (l == null || !l.forgeUsed || l.forgeHolder == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return Optional.of(l.forgeHolder);
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeDelegateByName", t);
            return null;
        }
    }

    public static Holder.Reference<?> fallbackForgeDelegateOrThrowByName(Object forge, ResourceLocation id) {
        try {
            if (!BaneConfig.registryQueryFallback) {
                return null;
            }
            Index idx = indexByForge(forge);
            if (idx == null || id == null) {
                return null;
            }
            Link l = idx.byId.get(id);
            if (l == null || !l.forgeUsed || l.forgeHolder == null) {
                return null;
            }
            FALLBACK_HITS.incrementAndGet();
            return l.forgeHolder;
        } catch (Throwable t) {
            failFallback("RegistrySelfHeal.fallbackForgeDelegateOrThrowByName", t);
            return null;
        }
    }

    // ───────────────────────────── 反射工具 ─────────────────────────────

    private static Field findField(Class<?> owner, String... names) {
        for (String name : names) {
            for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
                try {
                    Field f = type.getDeclaredField(name);
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException ignored) {
                    // 尝试备用名/父类
                } catch (Throwable t) {
                    SilentWatch.note("RegistrySelfHeal.findField", t);
                    return null;
                }
            }
        }
        return null;
    }

    private static Object readField(Field field, Object target) {
        if (field == null || target == null) {
            return null;
        }
        try {
            return field.get(target);
        } catch (Throwable t) {
            SilentWatch.note("RegistrySelfHeal.readField", t);
            return null;
        }
    }

    private static boolean setField(Object target, Field field, Object value) {
        if (target == null || field == null) {
            return false;
        }
        try {
            return UnsafeKit.setObjectField(target, field, value);
        } catch (Throwable t) {
            SilentWatch.note("RegistrySelfHeal.setField", t);
            return false;
        }
    }

    private static boolean sameField(Field field, Object target, Object original) {
        return field != null && readField(field, target) == original;
    }

    private static Object mapGet(Object map, Object key) {
        if (!(map instanceof Map<?, ?> m) || key == null) {
            return null;
        }
        try {
            return m.get(key);
        } catch (Throwable t) {
            SilentWatch.note("RegistrySelfHeal.mapGet", t);
            return null;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void putEntry(Object mapObj, Object key, Object value) {
        if (mapObj == null || key == null || value == null) {
            return;
        }
        try {
            if (mapObj instanceof BiMap bm) {
                bm.forcePut(key, value);
            } else if (mapObj instanceof Map map) {
                map.put(key, value);
            }
        } catch (Throwable t) {
            SilentWatch.note("RegistrySelfHeal.putEntry", t);
        }
    }

    private static boolean bitSetHas(Object obj, int index) {
        return obj instanceof BitSet b && b.get(index);
    }

    private static boolean listHas(Object obj, int index, Object expected) {
        try {
            if (obj instanceof java.util.List<?> list) {
                if (index >= 0) {
                    return index < list.size() && list.get(index) == expected;
                }
                for (Object o : list) {
                    if (o == expected) {
                        return true;
                    }
                }
                return false;
            }
        } catch (Throwable t) {
            SilentWatch.note("RegistrySelfHeal.listHas", t);
        }
        return false;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void listSet(Object obj, int index, Object value) {
        if (obj == null || index < 0 || value == null) {
            return;
        }
        try {
            if (obj instanceof ObjectList list) {
                if (list.size() <= index) {
                    list.size(index + 1);
                }
                list.set(index, value);
            } else if (obj instanceof java.util.List list) {
                while (list.size() <= index) {
                    list.add(null);
                }
                list.set(index, value);
            }
        } catch (Throwable t) {
            SilentWatch.note("RegistrySelfHeal.listSet", t);
        }
    }
}
