package com.terminalbane.core;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderOwner;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * RegistrySelfHeal 离线自测（不启动游戏）。
 *
 * <p>原有 32 项：查询回退只对注入快照中"我方注册表/对象/id/key/数字 ID"生效，
 * 其它对象/未捕获/开关关闭一律放行（返回 null/-1）。
 *
 * <p>扩展项：
 * <ul>
 *   <li>开关：registrySelfHeal 关闭时 verifyAndRepair 直接返回 0、不捕获不回写；
 *       registryQueryFallback 关闭时全部 fallback* 未命中；两者可独立。</li>
 *   <li>多条目 / 自有实体类型：物品与实体类型两个注册表、各自多个条目，按注册表+对象/id/key/数字 ID
 *       精确匹配，跨注册表与非自有对象一律放行。</li>
 *   <li>自愈：注入映射层快照与假注册表，模拟条目被删/字段被替换，验证只最小回写自有条目、
 *       其它条目不动、原始字段引用恢复、失败返回 -1、未捕获时不动作。</li>
 *   <li>回退命中计数：仅真正命中且开关打开时递增。</li>
 * </ul>
 *
 * <p>运行前需已存在一次 mod 构建产物（run.sh 会用当前源码覆盖编译本任务相关类）。
 */
public final class RegistryFallbackSelfTest {

    private static final String LINK_CLS = "com.terminalbane.core.RegistrySelfHeal$Link";
    private static final String INDEX_CLS = "com.terminalbane.core.RegistrySelfHeal$Index";
    private static final String SNAP_CLS = "com.terminalbane.core.RegistrySelfHeal$Snapshot";

    private static int pass;
    private static int fail;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("PASS " + name);
        } else {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> mapOf(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (Map<Object, Object>) f.get(target);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> listOf(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (List<Object>) f.get(target);
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> indexMap(Object idx, String name) throws Exception {
        return mapOf(idx, name);
    }

    private static Field fieldOf(Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ResourceKey<Object> key(String registryNs, String registryPath, ResourceLocation id) throws Exception {
        Constructor<ResourceKey> rc = ResourceKey.class.getDeclaredConstructor(ResourceLocation.class, ResourceLocation.class);
        rc.setAccessible(true);
        return rc.newInstance(new ResourceLocation(registryNs, registryPath), id);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Holder.Reference<Object> makeHolder(ResourceKey<Object> key) {
        return Holder.Reference.createStandAlone(new HolderOwner<Object>() { }, key);
    }

    private static Object newLink(Object registry, Object forge, Object value, ResourceLocation id, ResourceKey<?> key,
                                  int numericId, Holder.Reference<?> mappedHolder, Holder.Reference<?> forgeHolder,
                                  boolean mappedUsed, boolean forgeUsed) throws Exception {
        Class<?> c = Class.forName(LINK_CLS);
        Constructor<?> ctor = c.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object link = ctor.newInstance();
        set(link, "registry", registry);
        set(link, "forge", forge);
        set(link, "item", value);
        set(link, "id", id);
        set(link, "key", key);
        set(link, "numericId", numericId);
        set(link, "mappedHolder", mappedHolder);
        set(link, "forgeHolder", forgeHolder);
        set(link, "mappedUsed", mappedUsed);
        set(link, "forgeUsed", forgeUsed);
        return link;
    }

    private static Object newIndex(Object registry, Object forge, String label) throws Exception {
        Class<?> c = Class.forName(INDEX_CLS);
        Constructor<?> ctor = c.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object idx = ctor.newInstance();
        set(idx, "registry", registry);
        set(idx, "forge", forge);
        set(idx, "label", label);
        return idx;
    }

    private static void indexAdd(Object idx, Object link, Object value, ResourceLocation id, ResourceKey<?> key,
                                 int numericId) throws Exception {
        @SuppressWarnings("unchecked")
        List<Object> links = (List<Object>) listOf(idx, "links");
        links.add(link);
        indexMap(idx, "byValue").put(value, link);
        indexMap(idx, "byId").put(id, link);
        indexMap(idx, "byKey").put(key, link);
        indexMap(idx, "byNumeric").put(numericId, link);
    }

    private static Object newSnapshot() throws Exception {
        Class<?> c = Class.forName(SNAP_CLS);
        Constructor<?> ctor = c.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    private static void snapshotAdd(Object snap, Object idx) throws Exception {
        listOf(snap, "indexes").add(idx);
    }

    private static void installSnapshot(Object snap) throws Exception {
        Field f = RegistrySelfHeal.class.getDeclaredField("snapshot");
        f.setAccessible(true);
        f.set(null, snap);
    }

    private static void clearSnapshot() throws Exception {
        installSnapshot(null);
    }

    /** 假注册表：映射层字段名与 MappedRegistry 一致，供 verifyAndRepair/isIntact 反射读写。 */
    public static final class FakeRegistry {
        Map<ResourceLocation, Holder.Reference<?>> byLocation = new HashMap<>();
        Map<ResourceKey<?>, Holder.Reference<?>> byKey = new HashMap<>();
        Map<Object, Holder.Reference<?>> byValue = new IdentityHashMap<>();
        List<Holder.Reference<?>> byId = new ArrayList<>();
        Object2IntMap<Object> toId = new Object2IntOpenHashMap<>();
        List<Holder.Reference<?>> holdersInOrder = new ArrayList<>();
    }

    private static void addMappedEntry(FakeRegistry reg, Object value, ResourceLocation id, ResourceKey<?> key,
                                       Holder.Reference<?> holder, int numericId) {
        reg.byLocation.put(id, holder);
        reg.byKey.put(key, holder);
        reg.byValue.put(value, holder);
        while (reg.byId.size() <= numericId) {
            reg.byId.add(null);
        }
        reg.byId.set(numericId, holder);
        reg.toId.put(value, numericId);
    }

    private static void removeMappedEntry(FakeRegistry reg, Object value, ResourceLocation id, ResourceKey<?> key,
                                          int numericId) {
        reg.byLocation.remove(id);
        reg.byKey.remove(key);
        reg.byValue.remove(value);
        if (numericId >= 0 && numericId < reg.byId.size()) {
            reg.byId.set(numericId, null);
        }
        reg.toId.removeInt(value);
    }

    private static void breakMappedLink(FakeRegistry reg, Object link, Object value, ResourceLocation id,
                                       ResourceKey<?> key, Holder.Reference<?> holder, int numericId) throws Exception {
        // 破坏前按快照原始对象重新填回，确保多次破坏测试互不影响。
        set(link, "mappedByLocation0", reg.byLocation);
        set(link, "mappedByKey0", reg.byKey);
        set(link, "mappedByValue0", reg.byValue);
        set(link, "mappedById0", reg.byId);
        set(link, "mappedToId0", reg.toId);
        removeMappedEntry(reg, value, id, key, numericId);
    }

    private static Object mappedLink(FakeRegistry reg, Object value, ResourceLocation id, ResourceKey<?> key,
                                     Holder.Reference<?> holder, int numericId) throws Exception {
        Object link = newLink(reg, null, value, id, key, numericId, holder, holder, true, false);
        set(link, "mappedByLocation", fieldOf(FakeRegistry.class, "byLocation"));
        set(link, "mappedByKey", fieldOf(FakeRegistry.class, "byKey"));
        set(link, "mappedByValue", fieldOf(FakeRegistry.class, "byValue"));
        set(link, "mappedById", fieldOf(FakeRegistry.class, "byId"));
        set(link, "mappedToId", fieldOf(FakeRegistry.class, "toId"));
        set(link, "mappedHoldersInOrder", fieldOf(FakeRegistry.class, "holdersInOrder"));
        set(link, "mappedByLocation0", reg.byLocation);
        set(link, "mappedByKey0", reg.byKey);
        set(link, "mappedByValue0", reg.byValue);
        set(link, "mappedById0", reg.byId);
        set(link, "mappedToId0", reg.toId);
        return link;
    }

    private static Object singleItemSnapshot(Object fakeReg, Object fakeForge, Object fakeItem, ResourceLocation id,
                                             ResourceKey<Object> key, Holder.Reference<Object> holder, int numericId)
            throws Exception {
        Object snap = newSnapshot();
        Object idx = newIndex(fakeReg, fakeForge, "物品");
        Object link = newLink(fakeReg, fakeForge, fakeItem, id, key, numericId, holder, holder, false, true);
        indexAdd(idx, link, fakeItem, id, key, numericId);
        snapshotAdd(snap, idx);
        return snap;
    }

    public static void main(String[] args) throws Exception {
        BaneConfig.registrySelfHeal = true;
        BaneConfig.registryQueryFallback = true;

        // ─────────────────── 原有 32 项（保持断言与名称） ───────────────────
        // 1) 尚未捕获：所有回退都不干预
        Object unknownReg = new Object();
        Object unknownItem = new Object();
        check("uncaptured:key-null", RegistrySelfHeal.fallbackKey(unknownReg, unknownItem) == null);
        check("uncaptured:value-null", RegistrySelfHeal.fallbackValue(unknownReg, new ResourceLocation("x", "y")) == null);
        check("uncaptured:id-neg", RegistrySelfHeal.fallbackId(unknownReg, unknownItem) == -1);
        check("uncaptured:forge-null", RegistrySelfHeal.fallbackForgeRaw(unknownReg, new ResourceLocation("x", "y")) == null);

        // 2) 注入一份最小快照（不构造真实注册表；数据层是纯对象比较）
        Object fakeReg = new Object();
        Object fakeForge = new Object();
        Object fakeItem = new Object();
        ResourceLocation id = new ResourceLocation("terminalbane", "bane_sword");
        ResourceLocation otherId = new ResourceLocation("terminalbane", "other");
        ResourceKey<Object> key = key("minecraft", "item", id);
        Holder.Reference<Object> holder = makeHolder(key);
        installSnapshot(singleItemSnapshot(fakeReg, fakeForge, fakeItem, id, key, holder, 4242));

        // 3) MappedRegistry 层回退
        check("captured:key", id.equals(RegistrySelfHeal.fallbackKey(fakeReg, fakeItem)));
        check("key:other-value-null", RegistrySelfHeal.fallbackKey(fakeReg, new Object()) == null);
        check("key:other-reg-null", RegistrySelfHeal.fallbackKey(new Object(), fakeItem) == null);
        check("captured:value", RegistrySelfHeal.fallbackValue(fakeReg, id) == fakeItem);
        check("value:other-id-null", RegistrySelfHeal.fallbackValue(fakeReg, otherId) == null);
        check("captured:id", RegistrySelfHeal.fallbackId(fakeReg, fakeItem) == 4242);
        check("id:other-value-neg", RegistrySelfHeal.fallbackId(fakeReg, new Object()) == -1);
        Object rk = RegistrySelfHeal.fallbackResourceKey(fakeReg, fakeItem);
        check("captured:resourceKey", rk instanceof java.util.Optional<?> o && o.isPresent() && o.get() == key);
        check("resourceKey:other-null", RegistrySelfHeal.fallbackResourceKey(fakeReg, new Object()) == null);
        check("captured:contains", Boolean.TRUE.equals(RegistrySelfHeal.fallbackContainsKey(fakeReg, id)));
        check("contains:other-null", RegistrySelfHeal.fallbackContainsKey(fakeReg, otherId) == null);
        check("captured:byId", RegistrySelfHeal.fallbackById(fakeReg, 4242) == fakeItem);
        check("byId:other-null", RegistrySelfHeal.fallbackById(fakeReg, 4243) == null);

        // 4) ForgeRegistry 层回退（伪造 registry 不等于 forge，避免跨对象误命中）
        check("forge:raw", RegistrySelfHeal.fallbackForgeRaw(fakeForge, id) == fakeItem);
        check("forge:raw-wrong-reg-null", RegistrySelfHeal.fallbackForgeRaw(fakeReg, id) == null);
        check("forge:raw-other-id-null", RegistrySelfHeal.fallbackForgeRaw(fakeForge, otherId) == null);
        check("forge:value", RegistrySelfHeal.fallbackForgeKey(fakeForge, fakeItem) == id);
        check("forge:value-other-null", RegistrySelfHeal.fallbackForgeKey(fakeForge, new Object()) == null);
        check("forge:contains", Boolean.TRUE.equals(RegistrySelfHeal.fallbackForgeContains(fakeForge, id)));
        check("forge:contains-other-null", RegistrySelfHeal.fallbackForgeContains(fakeForge, otherId) == null);
        check("forge:id", RegistrySelfHeal.fallbackForgeId(fakeForge, fakeItem) == 4242);
        check("forge:id-by-name", RegistrySelfHeal.fallbackForgeIdByName(fakeForge, id) == 4242);
        check("forge:id-by-name-other", RegistrySelfHeal.fallbackForgeIdByName(fakeForge, otherId) == -1);
        check("forge:value-by-id", RegistrySelfHeal.fallbackForgeValueById(fakeForge, 4242) == fakeItem);
        check("forge:value-by-id-other", RegistrySelfHeal.fallbackForgeValueById(fakeForge, 4243) == null);
        Object fk = RegistrySelfHeal.fallbackForgeKeyById(fakeForge, 4242);
        check("forge:key-by-id", fk == key);
        check("forge:key-by-id-other-null", RegistrySelfHeal.fallbackForgeKeyById(fakeForge, 4243) == null);

        // 5) 未捕获时释放入口异常安全
        clearSnapshot();
        check("cleanup:uncaptured-null", RegistrySelfHeal.fallbackForgeResourceKey(fakeForge, fakeItem) == null);

        // ─────────────────── 扩展 1：查询回退开关 ───────────────────
        BaneConfig.registrySelfHeal = true;
        BaneConfig.registryQueryFallback = true;
        check("switch:defaults-on", BaneConfig.registrySelfHeal && BaneConfig.registryQueryFallback);
        installSnapshot(singleItemSnapshot(fakeReg, fakeForge, fakeItem, id, key, holder, 4242));
        long hitsBeforeOff = RegistrySelfHeal.fallbackHits();
        BaneConfig.registryQueryFallback = false;
        check("switch:query-off-key-null", RegistrySelfHeal.fallbackKey(fakeReg, fakeItem) == null);
        check("switch:query-off-value-null", RegistrySelfHeal.fallbackValue(fakeReg, id) == null);
        check("switch:query-off-id-neg", RegistrySelfHeal.fallbackId(fakeReg, fakeItem) == -1);
        check("switch:query-off-resourceKey-null", RegistrySelfHeal.fallbackResourceKey(fakeReg, fakeItem) == null);
        check("switch:query-off-holder-null", RegistrySelfHeal.fallbackHolder(fakeReg, key) == null);
        check("switch:query-off-holderById-null", RegistrySelfHeal.fallbackHolderById(fakeReg, 4242) == null);
        check("switch:query-off-contains-null", RegistrySelfHeal.fallbackContainsKey(fakeReg, id) == null);
        check("switch:query-off-byId-null", RegistrySelfHeal.fallbackById(fakeReg, 4242) == null);
        check("switch:query-off-forge-raw-null", RegistrySelfHeal.fallbackForgeRaw(fakeForge, id) == null);
        check("switch:query-off-forge-key-null", RegistrySelfHeal.fallbackForgeKey(fakeForge, fakeItem) == null);
        check("switch:query-off-forge-id-neg", RegistrySelfHeal.fallbackForgeId(fakeForge, fakeItem) == -1);
        check("switch:query-off-forge-byId-null", RegistrySelfHeal.fallbackForgeValueById(fakeForge, 4242) == null);
        check("switch:query-off-forge-delegate-null", RegistrySelfHeal.fallbackForgeDelegate(fakeForge, fakeItem) == null);
        check("switch:query-off-no-hit-count", RegistrySelfHeal.fallbackHits() == hitsBeforeOff);
        BaneConfig.registryQueryFallback = true;
        check("switch:query-on-key", id.equals(RegistrySelfHeal.fallbackKey(fakeReg, fakeItem)));
        check("switch:query-on-hit-count", RegistrySelfHeal.fallbackHits() == hitsBeforeOff + 1);

        // ─────────────────── 扩展 2：多条目 + 自有实体类型 ───────────────────
        Object entityReg = new Object();
        Object entityForge = new Object();
        Object entityValue = new Object();
        Object otherItemValue = new Object();
        Object otherEntityValue = new Object();
        ResourceLocation entityId = new ResourceLocation("terminalbane", "sword_warden");
        ResourceLocation otherEntityId = new ResourceLocation("terminalbane", "unknown_entity");
        ResourceLocation otherItemId = new ResourceLocation("terminalbane", "other_item");
        ResourceKey<Object> entityKey = key("minecraft", "entity_type", entityId);
        ResourceKey<Object> otherEntityKey = key("minecraft", "entity_type", otherEntityId);
        ResourceKey<Object> otherItemKey = key("minecraft", "item", otherItemId);
        Holder.Reference<Object> entityHolder = makeHolder(entityKey);

        Object multi = newSnapshot();
        Object itemIdx = newIndex(fakeReg, fakeForge, "物品");
        Object itemLink = newLink(fakeReg, fakeForge, fakeItem, id, key, 4242, holder, holder, false, true);
        indexAdd(itemIdx, itemLink, fakeItem, id, key, 4242);
        snapshotAdd(multi, itemIdx);
        Object entityIdx = newIndex(entityReg, entityForge, "实体类型");
        Object entityLink = newLink(entityReg, entityForge, entityValue, entityId, entityKey, 4242,
                entityHolder, entityHolder, false, true);
        indexAdd(entityIdx, entityLink, entityValue, entityId, entityKey, 4242);
        snapshotAdd(multi, entityIdx);
        installSnapshot(multi);

        check("multi:item-key", id.equals(RegistrySelfHeal.fallbackKey(fakeReg, fakeItem)));
        check("multi:item-value", RegistrySelfHeal.fallbackValue(fakeReg, id) == fakeItem);
        check("multi:item-id", RegistrySelfHeal.fallbackId(fakeReg, fakeItem) == 4242);
        check("multi:item-byId", RegistrySelfHeal.fallbackById(fakeReg, 4242) == fakeItem);
        check("multi:item-contains", Boolean.TRUE.equals(RegistrySelfHeal.fallbackContainsKey(fakeReg, id)));
        check("multi:entity-key", entityId.equals(RegistrySelfHeal.fallbackKey(entityReg, entityValue)));
        check("multi:entity-value", RegistrySelfHeal.fallbackValue(entityReg, entityId) == entityValue);
        check("multi:entity-id", RegistrySelfHeal.fallbackId(entityReg, entityValue) == 4242);
        check("multi:entity-byId", RegistrySelfHeal.fallbackById(entityReg, 4242) == entityValue);
        check("multi:entity-contains", Boolean.TRUE.equals(RegistrySelfHeal.fallbackContainsKey(entityReg, entityId)));
        check("multi:entity-resourceKey", RegistrySelfHeal.fallbackResourceKey(entityReg, entityValue)
                .map(k -> k == entityKey).orElse(false));
        check("multi:entity-holder-by-key", RegistrySelfHeal.fallbackHolder(entityReg, entityKey)
                .map(h -> h == entityHolder).orElse(false));
        check("multi:entity-holder-by-id", RegistrySelfHeal.fallbackHolderById(entityReg, 4242)
                .map(h -> h == entityHolder).orElse(false));
        check("multi:entity-forge-raw", RegistrySelfHeal.fallbackForgeRaw(entityForge, entityId) == entityValue);
        check("multi:entity-forge-key", RegistrySelfHeal.fallbackForgeKey(entityForge, entityValue) == entityId);
        check("multi:entity-forge-resourceKey", RegistrySelfHeal.fallbackForgeResourceKey(entityForge, entityValue)
                .map(k -> k == entityKey).orElse(false));
        check("multi:entity-forge-contains", Boolean.TRUE.equals(RegistrySelfHeal.fallbackForgeContains(entityForge, entityId)));
        check("multi:entity-forge-id", RegistrySelfHeal.fallbackForgeId(entityForge, entityValue) == 4242);
        check("multi:entity-forge-id-by-name", RegistrySelfHeal.fallbackForgeIdByName(entityForge, entityId) == 4242);
        check("multi:entity-forge-value-by-id", RegistrySelfHeal.fallbackForgeValueById(entityForge, 4242) == entityValue);
        check("multi:entity-forge-key-by-id", RegistrySelfHeal.fallbackForgeKeyById(entityForge, 4242) == entityKey);
        check("multi:entity-forge-delegate", RegistrySelfHeal.fallbackForgeDelegate(entityForge, entityValue)
                .map(h -> h == entityHolder).orElse(false));
        check("multi:entity-forge-delegate-or-throw", RegistrySelfHeal.fallbackForgeDelegateOrThrow(entityForge, entityValue) == entityHolder);
        check("multi:entity-forge-delegate-by-name", RegistrySelfHeal.fallbackForgeDelegateByName(entityForge, entityId)
                .map(h -> h == entityHolder).orElse(false));

        // 非自有对象 / 跨注册表 / 同名数字 ID 不串台
        check("multi:non-own-key-null", RegistrySelfHeal.fallbackKey(fakeReg, new Object()) == null);
        check("multi:non-own-id-null", RegistrySelfHeal.fallbackValue(fakeReg, otherItemId) == null);
        check("multi:non-own-byId-null", RegistrySelfHeal.fallbackById(fakeReg, 9999) == null);
        check("multi:non-own-contains-null", RegistrySelfHeal.fallbackContainsKey(fakeReg, otherItemId) == null);
        check("multi:non-own-resourceKey-null", RegistrySelfHeal.fallbackResourceKey(fakeReg, new Object()) == null);
        check("multi:non-own-holder-null", RegistrySelfHeal.fallbackHolder(fakeReg, otherItemKey) == null);
        check("multi:non-own-forge-key-null", RegistrySelfHeal.fallbackForgeKey(fakeForge, otherItemValue) == null);
        check("multi:non-own-forge-raw-null", RegistrySelfHeal.fallbackForgeRaw(fakeForge, otherItemId) == null);
        check("multi:non-own-forge-byId-null", RegistrySelfHeal.fallbackForgeValueById(fakeForge, 4243) == null);
        check("multi:non-own-entity-value-null", RegistrySelfHeal.fallbackValue(entityReg, otherEntityId) == null);
        check("multi:non-own-entity-key-null", RegistrySelfHeal.fallbackKey(entityReg, otherEntityValue) == null);
        check("multi:cross-item-key-on-entity-null", RegistrySelfHeal.fallbackKey(entityReg, fakeItem) == null);
        check("multi:cross-entity-key-on-item-null", RegistrySelfHeal.fallbackKey(fakeReg, entityValue) == null);
        check("multi:cross-id-null", RegistrySelfHeal.fallbackValue(fakeReg, entityId) == null);
        check("multi:cross-value-null", RegistrySelfHeal.fallbackValue(entityReg, id) == null);
        check("multi:cross-holder-null", RegistrySelfHeal.fallbackHolder(fakeReg, entityKey) == null);
        check("multi:cross-forge-raw-null", RegistrySelfHeal.fallbackForgeRaw(fakeForge, entityId) == null);
        check("multi:cross-forge-raw-null2", RegistrySelfHeal.fallbackForgeRaw(entityForge, id) == null);
        check("multi:forge-on-registry-object-null", RegistrySelfHeal.fallbackForgeRaw(entityReg, entityId) == null);
        check("multi:same-numeric-scoped-item", RegistrySelfHeal.fallbackById(fakeReg, 4242) == fakeItem);
        check("multi:same-numeric-scoped-entity", RegistrySelfHeal.fallbackById(entityReg, 4242) == entityValue);
        check("multi:other-registry-null", RegistrySelfHeal.fallbackKey(new Object(), fakeItem) == null);
        check("multi:other-forge-null", RegistrySelfHeal.fallbackForgeRaw(new Object(), id) == null);

        // 回退命中计数：只计真正命中（未命中/开关关闭不计）
        long countBase = RegistrySelfHeal.fallbackHits();
        Object hit1 = RegistrySelfHeal.fallbackKey(fakeReg, fakeItem);
        Object miss1 = RegistrySelfHeal.fallbackKey(fakeReg, new Object());
        Object hit2 = RegistrySelfHeal.fallbackValue(entityReg, entityId);
        Object hit3 = RegistrySelfHeal.fallbackForgeRaw(entityForge, entityId);
        Object miss2 = RegistrySelfHeal.fallbackForgeRaw(entityForge, otherEntityId);
        BaneConfig.registryQueryFallback = false;
        Object off = RegistrySelfHeal.fallbackKey(fakeReg, fakeItem);
        BaneConfig.registryQueryFallback = true;
        check("count:hits-only", hit1 != null && miss1 == null && hit2 == entityValue && hit3 == entityValue
                && miss2 == null && off == null && RegistrySelfHeal.fallbackHits() == countBase + 3);

        // ─────────────────── 扩展 3：verifyAndRepair（开关 / 最小回写 / 多条目） ───────────────────
        FakeRegistry itemFake = new FakeRegistry();
        FakeRegistry entityFake = new FakeRegistry();
        Object swordValue = new Object();
        Object ownItem2Value = new Object();
        Object foreignItemValue = new Object();
        Object ownEntity2Value = new Object();
        ResourceLocation ownItem2Id = new ResourceLocation("terminalbane", "nbt_source");
        ResourceLocation foreignItemId = new ResourceLocation("minecraft", "stone");
        ResourceLocation ownEntity2Id = new ResourceLocation("terminalbane", "test_dummy");
        ResourceKey<Object> ownItem2Key = key("minecraft", "item", ownItem2Id);
        ResourceKey<Object> foreignItemKey = key("minecraft", "item", foreignItemId);
        ResourceKey<Object> ownEntity2Key = key("minecraft", "entity_type", ownEntity2Id);
        Holder.Reference<Object> swordHolder = makeHolder(key);
        Holder.Reference<Object> ownItem2Holder = makeHolder(ownItem2Key);
        Holder.Reference<Object> foreignHolder = makeHolder(foreignItemKey);
        Holder.Reference<Object> ownEntity2Holder = makeHolder(ownEntity2Key);

        addMappedEntry(itemFake, swordValue, id, key, swordHolder, 10);
        addMappedEntry(itemFake, ownItem2Value, ownItem2Id, ownItem2Key, ownItem2Holder, 11);
        addMappedEntry(itemFake, foreignItemValue, foreignItemId, foreignItemKey, foreignHolder, 5);
        addMappedEntry(entityFake, entityValue, entityId, entityKey, entityHolder, 20);
        addMappedEntry(entityFake, ownEntity2Value, ownEntity2Id, ownEntity2Key, ownEntity2Holder, 21);

        Object swordLink = mappedLink(itemFake, swordValue, id, key, swordHolder, 10);
        Object ownItem2Link = mappedLink(itemFake, ownItem2Value, ownItem2Id, ownItem2Key, ownItem2Holder, 11);
        Object ownEntity2Link = mappedLink(entityFake, ownEntity2Value, ownEntity2Id, ownEntity2Key, ownEntity2Holder, 21);
        Object healSnap = newSnapshot();
        Object healItemIdx = newIndex(itemFake, null, "物品");
        indexAdd(healItemIdx, swordLink, swordValue, id, key, 10);
        indexAdd(healItemIdx, ownItem2Link, ownItem2Value, ownItem2Id, ownItem2Key, 11);
        snapshotAdd(healSnap, healItemIdx);
        Object healEntityIdx = newIndex(entityFake, null, "实体类型");
        indexAdd(healEntityIdx, ownEntity2Link, ownEntity2Value, ownEntity2Id, ownEntity2Key, 21);
        snapshotAdd(healSnap, healEntityIdx);
        installSnapshot(healSnap);

        long repairsBefore = RegistrySelfHeal.repairs();
        check("heal:intact-zero", RegistrySelfHeal.verifyAndRepair() == 0);
        check("heal:intact-no-repairs", RegistrySelfHeal.repairs() == repairsBefore);
        check("heal:intact-no-issues", RegistrySelfHeal.integrityIssues().isEmpty());

        // 单个条目被移除 → 最小回写，其它条目（含非自有）不动
        removeMappedEntry(itemFake, swordValue, id, key, 10);
        check("heal:missing-detected", !RegistrySelfHeal.integrityIssues().isEmpty());
        long rep1 = RegistrySelfHeal.repairs();
        check("heal:missing-restored", RegistrySelfHeal.verifyAndRepair() == 1);
        check("heal:missing-count", RegistrySelfHeal.repairs() == rep1 + 1);
        check("heal:missing-maps", itemFake.byLocation.get(id) == swordHolder
                && itemFake.byKey.get(key) == swordHolder
                && itemFake.byValue.get(swordValue) == swordHolder);
        check("heal:missing-byId", itemFake.byId.get(10) == swordHolder && itemFake.toId.getInt(swordValue) == 10);
        check("heal:missing-other-own-untouched", itemFake.byLocation.get(ownItem2Id) == ownItem2Holder
                && itemFake.byValue.get(ownItem2Value) == ownItem2Holder);
        check("heal:missing-foreign-untouched", itemFake.byLocation.get(foreignItemId) == foreignHolder
                && itemFake.byKey.get(foreignItemKey) == foreignHolder
                && itemFake.byValue.get(foreignItemValue) == foreignHolder
                && itemFake.byId.get(5) == foreignHolder
                && itemFake.toId.getInt(foreignItemValue) == 5);
        check("heal:holders-in-order-reset", itemFake.holdersInOrder == null);
        check("heal:intact-after", RegistrySelfHeal.integrityIssues().isEmpty());
        check("heal:second-zero", RegistrySelfHeal.verifyAndRepair() == 0);

        // 字段整体被替换（引用变了）→ 恢复原字段引用，同时补回自有条目
        removeMappedEntry(itemFake, swordValue, id, key, 10);
        Map<ResourceLocation, Holder.Reference<?>> originalByLocation = itemFake.byLocation;
        itemFake.byLocation = new HashMap<>();
        check("heal:field-ref-detected", !RegistrySelfHeal.integrityIssues().isEmpty());
        check("heal:field-ref-restored", RegistrySelfHeal.verifyAndRepair() == 1);
        check("heal:field-ref-same", itemFake.byLocation == originalByLocation);
        check("heal:field-ref-entry", itemFake.byLocation.get(id) == swordHolder);
        check("heal:field-ref-foreign-untouched", itemFake.byLocation.get(foreignItemId) == foreignHolder);

        // 多个自有条目同时被删（含实体类型注册表）→ 一次性全部回写，计数按条目
        removeMappedEntry(itemFake, swordValue, id, key, 10);
        removeMappedEntry(itemFake, ownItem2Value, ownItem2Id, ownItem2Key, 11);
        removeMappedEntry(entityFake, ownEntity2Value, ownEntity2Id, ownEntity2Key, 21);
        long repMulti = RegistrySelfHeal.repairs();
        check("heal:multi-restored", RegistrySelfHeal.verifyAndRepair() == 1);
        check("heal:multi-count", RegistrySelfHeal.repairs() == repMulti + 3);
        check("heal:multi-items", itemFake.byLocation.get(id) == swordHolder
                && itemFake.byLocation.get(ownItem2Id) == ownItem2Holder
                && itemFake.byValue.get(ownItem2Value) == ownItem2Holder);
        check("heal:multi-entity", entityFake.byLocation.get(ownEntity2Id) == ownEntity2Holder
                && entityFake.byKey.get(ownEntity2Key) == ownEntity2Holder
                && entityFake.byValue.get(ownEntity2Value) == ownEntity2Holder
                && entityFake.byId.get(21) == ownEntity2Holder
                && entityFake.toId.getInt(ownEntity2Value) == 21);
        check("heal:multi-foreign-untouched", itemFake.byLocation.get(foreignItemId) == foreignHolder
                && entityFake.byLocation.get(entityId) == entityHolder);
        check("heal:multi-clean", RegistrySelfHeal.integrityIssues().isEmpty());

        // 开关独立：自愈关 + 回退开 ⇒ 不回写，但查询命中快照
        removeMappedEntry(itemFake, swordValue, id, key, 10);
        long repOff = RegistrySelfHeal.repairs();
        BaneConfig.registrySelfHeal = false;
        BaneConfig.registryQueryFallback = true;
        check("switch:selfheal-off-no-repair", RegistrySelfHeal.verifyAndRepair() == 0);
        check("switch:selfheal-off-still-broken", itemFake.byLocation.get(id) == null && itemFake.byKey.get(key) == null);
        check("switch:selfheal-off-no-count", RegistrySelfHeal.repairs() == repOff);
        check("switch:fallback-on-with-heal-off", id.equals(RegistrySelfHeal.fallbackKey(itemFake, swordValue)));
        check("switch:heal-off-issues-visible", !RegistrySelfHeal.integrityIssues().isEmpty());
        BaneConfig.registrySelfHeal = true;
        check("switch:heal-on-repairs", RegistrySelfHeal.verifyAndRepair() == 1);
        check("switch:heal-on-restored", itemFake.byLocation.get(id) == swordHolder);

        // 开关独立：回退关 + 自愈开 ⇒ fallback 未命中，但回写照常
        removeMappedEntry(itemFake, swordValue, id, key, 10);
        BaneConfig.registryQueryFallback = false;
        check("switch:fallback-off-while-heal-on", RegistrySelfHeal.fallbackKey(itemFake, swordValue) == null);
        check("switch:heal-works-with-fallback-off", RegistrySelfHeal.verifyAndRepair() == 1);
        check("switch:heal-restored-with-fallback-off", itemFake.byLocation.get(id) == swordHolder);
        BaneConfig.registryQueryFallback = true;
        check("switch:fallback-back-on", id.equals(RegistrySelfHeal.fallbackKey(itemFake, swordValue)));

        // 自愈关闭 + 无快照 ⇒ verifyAndRepair 直接返回 0，不触发捕获
        clearSnapshot();
        BaneConfig.registrySelfHeal = false;
        check("switch:selfheal-off-no-capture", RegistrySelfHeal.verifyAndRepair() == 0 && !RegistrySelfHeal.captured());
        BaneConfig.registrySelfHeal = true;

        // 回写失败 ⇒ 返回 -1（fail-safe，不抛出）
        Object brokenReg = new Object();
        Object brokenSnap = newSnapshot();
        Object brokenIdx = newIndex(brokenReg, null, "物品");
        Object brokenValue = new Object();
        Object brokenLink = newLink(brokenReg, null, brokenValue, id, key, 10, holder, holder, true, false);
        indexAdd(brokenIdx, brokenLink, brokenValue, id, key, 10);
        snapshotAdd(brokenSnap, brokenIdx);
        installSnapshot(brokenSnap);
        check("heal:unrecoverable-neg", RegistrySelfHeal.verifyAndRepair() == -1);
        check("heal:unrecoverable-issue", !RegistrySelfHeal.integrityIssues().isEmpty());

        // 摘要：已有自愈/回退命中时显示两项
        String summary = RegistryGuard.summary();
        check("summary:heal-and-hits", summary.contains("自愈") && summary.contains("回退命中"));

        clearSnapshot();
        BaneConfig.registrySelfHeal = true;
        BaneConfig.registryQueryFallback = true;

        System.out.println("PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
