package com.terminalbane.core;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.core.SectionPos;
import net.minecraft.util.ClassInstanceMultiMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityLookup;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.LevelEntityGetterAdapter;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修728】**实体表层修复**：选择器/命令读到的三个结构，逐层按“同一实例”修。
 *
 * <h2>为什么单开一层（本仓库 L-98/L-99 的教训）</h2>
 * {@code @e} 的类型查询走 {@code LevelEntityGetterAdapter.get(type, consumer)}
 * → {@code EntityLookup.byId}；AABB 查询走适配器里**另存**的
 * {@code EntitySectionStorage → EntitySection.storage(ClassInstanceMultiMap)}。
 * 对手只要换其中一层（或把段容器的 {@code add} 换成静默拒收的代理），
 * 就会出现“byId 补满了、选择器仍然看不见”的分叉。
 * 本类只做反射级“同一实例”写回：不 new 实体、不换 UUID、不复活。
 *
 * <p>调用方负责 {@link Reentry} 语义：本类只碰容器，不碰实体状态。
 */
public final class EntitySurface {

    /** 适配器字段被对回原件次数。 */
    public static final AtomicLong ADAPTER_ALIGNED = new AtomicLong();
    /** 段容器被换成原版 ClassInstanceMultiMap 的次数。 */
    public static final AtomicLong SECTION_REPLACED = new AtomicLong();
    /** 段回填失败次数（自证：不能静默）。 */
    public static final AtomicLong SECTION_FAIL = new AtomicLong();
    /** 从远端表层清掉同一实例的次数。 */
    public static final AtomicLong PURGED = new AtomicLong();

    private static volatile boolean resolved;
    private static Field adapterLookupField;
    private static Field adapterSectionField;
    private static Field sectionStorageField;
    private static Field lookupByIdField;
    private static Field lookupByUuidField;
    private static Field storageSectionsField;

    private EntitySurface() {
    }

    /**
     * 把 {@code LevelEntityGetterAdapter} 内部的两个引用对回管理器原件。
     * 适配器自己另存了 visibleEntities/sectionStorage，只写管理器字段不会改变查询结果。
     */
    public static boolean alignAdapter(Object getter, Object lookup, Object sectionStorage) {
        try {
            resolve();
            if (!(getter instanceof LevelEntityGetterAdapter) || lookup == null || sectionStorage == null) {
                return false;
            }
            if (adapterLookupField == null || adapterSectionField == null) {
                return false;
            }
            if (adapterLookupField.get(getter) == lookup && adapterSectionField.get(getter) == sectionStorage) {
                return false;   // 已对齐：返回“这次没有改动”，避免调用方把每 tick 检查记成修复
            }
            boolean ok = UnsafeKit.setObjectField(getter, adapterLookupField, lookup);
            ok &= UnsafeKit.setObjectField(getter, adapterSectionField, sectionStorage);
            ok &= adapterLookupField.get(getter) == lookup;
            ok &= adapterSectionField.get(getter) == sectionStorage;
            if (ok) {
                ADAPTER_ALIGNED.incrementAndGet();
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("EntitySurface.alignAdapter", t);
            return false;
        }
    }

    /**
     * 保证同一实例在该段的 {@code ClassInstanceMultiMap} 里。
     *
     * <p>先走原版 {@code EntitySection.add}；{@code anyMatch} 读回不成立时，说明段容器是
     * “{@code add} 静默拒收”的代理 —— 只替换该段容器为新的原版 {@code ClassInstanceMultiMap}，
     * 先把既有实体逐个搬进新容器，再放入同一实例（L-98 的修法）。
     */
    public static boolean ensureSection(Object sectionStorage, Entity e, Class<?> baseClass) {
        try {
            resolve();
            if (!(sectionStorage instanceof EntitySectionStorage<?>) || e == null) {
                SECTION_FAIL.incrementAndGet();
                return false;
            }
            @SuppressWarnings("unchecked")
            EntitySectionStorage<Entity> storage = (EntitySectionStorage<Entity>) sectionStorage;
            EntitySection<Entity> section = storage.getOrCreateSection(SectionPos.asLong(e.blockPosition()));
            if (section == null) {
                SECTION_FAIL.incrementAndGet();
                return false;
            }
            if (contains(section, e)) {
                return true;
            }
            try {
                section.add(e);
            } catch (Throwable t) {
                SilentWatch.note("EntitySurface.sectionAdd", t);
            }
            if (contains(section, e)) {
                return true;
            }
            if (sectionStorageField == null) {
                SECTION_FAIL.incrementAndGet();
                return false;
            }
            Object curStorage = sectionStorageField.get(section);
            // 【20261223-4】只在原容器是**原版 ClassInstanceMultiMap 本身**时才允许换新：
            //   若对手把它包成代理/子类，换容器=触发"集合被篡改"反击（13:49 事故同型），宁可报失败。
            if (!(curStorage instanceof ClassInstanceMultiMap<?>)
                    || curStorage.getClass() != ClassInstanceMultiMap.class) {
                SECTION_FAIL.incrementAndGet();
                return false;
            }
            @SuppressWarnings("unchecked")
            Class<Entity> base = (Class<Entity>) (baseClass == null ? Entity.class : baseClass);
            ClassInstanceMultiMap<Entity> fresh = new ClassInstanceMultiMap<Entity>(base);
            section.getEntities().forEach(fresh::add);
            fresh.add(e);
            if (!UnsafeKit.setObjectField(section, sectionStorageField, fresh) || !contains(section, e)) {
                SECTION_FAIL.incrementAndGet();
                return false;
            }
            SECTION_REPLACED.incrementAndGet();
            return true;
        } catch (Throwable t) {
            SilentWatch.note("EntitySurface.ensureSection", t);
            SECTION_FAIL.incrementAndGet();
            return false;
        }
    }

    /** 该段容器里是否已有同一实例（只读；用于把“本来就健康”与“这次修好了”分开）。 */
    public static boolean sectionHas(Object sectionStorage, Entity e) {
        try {
            if (!(sectionStorage instanceof EntitySectionStorage<?>) || e == null) {
                return false;
            }
            @SuppressWarnings("unchecked")
            EntitySectionStorage<Entity> storage = (EntitySectionStorage<Entity>) sectionStorage;
            EntitySection<Entity> section = storage.getOrCreateSection(SectionPos.asLong(e.blockPosition()));
            return section != null && contains(section, e);
        } catch (Throwable t) {
            SilentWatch.note("EntitySurface.sectionHas", t);
            return false;
        }
    }

    /**
     * 【修732】**只读版**段检查：用 {@code getSection}（不创建），供在场不变量采样用。
     * <p>不能复用 {@link #sectionHas}：它为了修复会 {@code getOrCreateSection}，采样本身就会写段。
     */
    public static boolean sectionHasReadOnly(Object sectionStorage, Entity e) {
        try {
            if (!(sectionStorage instanceof EntitySectionStorage<?>) || e == null) {
                return false;
            }
            @SuppressWarnings("unchecked")
            EntitySectionStorage<Entity> storage = (EntitySectionStorage<Entity>) sectionStorage;
            EntitySection<Entity> section = storage.getSection(SectionPos.asLong(e.blockPosition()));
            return section != null && contains(section, e);
        } catch (Throwable t) {
            SilentWatch.note("EntitySurface.sectionHasReadOnly", t);
            return false;
        }
    }

    /** 把同一实例从 lookup（byId/byUuid）与段容器里清掉；换维度拉回主维度时用。 */
    public static boolean purge(Object lookup, Object sectionStorage, Entity e) {
        try {
            resolve();
            if (e == null) {
                return false;
            }
            boolean any = false;
            if (lookup instanceof EntityLookup<?> && lookupByIdField != null && lookupByUuidField != null) {
                Object byId = lookupByIdField.get(lookup);
                if (byId instanceof Int2ObjectMap<?> map) {
                    @SuppressWarnings("unchecked")
                    Int2ObjectMap<Object> m = (Int2ObjectMap<Object>) map;
                    int rawId = RawIdentity.rawId(e);
                    // 【20261223-4】不调被覆写的 remove：确认值就是目标后走安全就地删键（含 guard/委托字段）。
                    if (m.get(rawId) == e && ObjectIdentityPurge.removeKeyInPlace(m, rawId)) {
                        any = true;
                    }
                }
                Object byUuid = lookupByUuidField.get(lookup);
                if (byUuid instanceof Map<?, ?> map) {
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> m = (Map<Object, Object>) map;
                    Object uuid = RawIdentity.rawUuid(e);
                    if (uuid != null && m.get(uuid) == e && ObjectIdentityPurge.removeKeyInPlace(m, uuid)) {
                        any = true;
                    }
                }
            }
            if (storageSectionsField != null && sectionStorage != null) {
                Object sections = storageSectionsField.get(sectionStorage);
                if (sections instanceof Long2ObjectMap<?> map) {
                    for (Object value : map.values()) {
                        if (value instanceof EntitySection<?> section) {
                            @SuppressWarnings("unchecked")
                            EntitySection<Entity> s = (EntitySection<Entity>) section;
                            // 【20261223-4】段容器是原版实现才走原版 remove；代理/子类改走安全就地删。
                            Object secStorage = sectionStorageField == null ? null : sectionStorageField.get(s);
                            if (secStorage != null && secStorage.getClass() == ClassInstanceMultiMap.class) {
                                if (s.remove(e)) {
                                    any = true;
                                }
                            } else if (ObjectIdentityPurge.removeElementsIfInPlace(s.getEntities(), x -> x == e) > 0) {
                                any = true;
                            }
                        }
                    }
                }
            }
            if (any) {
                PURGED.incrementAndGet();
            }
            return any;
        } catch (Throwable t) {
            SilentWatch.note("EntitySurface.purge", t);
            return false;
        }
    }

    /** 自证行。 */
    public static String line() {
        return "表层=适配" + ADAPTER_ALIGNED.get() + "/段换" + SECTION_REPLACED.get() + "/段败" + SECTION_FAIL.get()
                + "/清" + PURGED.get();
    }

    private static boolean contains(EntitySection<Entity> section, Entity e) {
        try {
            return section.getEntities().anyMatch(x -> x == e);
        } catch (Throwable t) {
            SilentWatch.note("EntitySurface.contains", t);
            return false;
        }
    }

    private static void resolve() {
        if (resolved) {
            return;
        }
        synchronized (EntitySurface.class) {
            if (resolved) {
                return;
            }
            adapterLookupField = find(LevelEntityGetterAdapter.class, "f_156940_", "visibleEntities");
            adapterSectionField = find(LevelEntityGetterAdapter.class, "f_156941_", "sectionStorage");
            sectionStorageField = find(EntitySection.class, "f_156827_", "storage");
            lookupByIdField = find(EntityLookup.class, "f_156807_", "byId");
            lookupByUuidField = find(EntityLookup.class, "f_156808_", "byUuid");
            storageSectionsField = find(EntitySectionStorage.class, "f_156852_", "sections");
            resolved = true;
        }
    }

    private static Field find(Class<?> owner, String... names) {
        try {
            for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
                for (String n : names) {
                    try {
                        Field f = c.getDeclaredField(n);
                        f.setAccessible(true);
                        return f;
                    } catch (NoSuchFieldException ignored) {
                        /* 换下一个候选名/上一层 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("EntitySurface.find", t);
        }
        return null;
    }
}
