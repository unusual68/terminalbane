package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.LivingEntity;

/**
 * 【修690 D6】**同步读层真值**：绕过被第三方 mixin 改写的 {@code SynchedEntityData.get}，
 * 直接读 {@code itemsById} 里 DataItem 的原始值。
 *
 * <p>为什么要：外部生命实现 在 {@code SynchedEntityData.get} 的 RETURN 上对 Float 减 1000；
 * 我们的 {@link SynchedEntityDataGuardMixin} 只守写、不守读。读层被改后，客户端 HUD / 其他
 * mod 直接读同步槽会拿到假值；{@link HolderWard} 只锚 {@code getHealth}，救不了所有读取者。
 *
 * <p>本类只读；health accessor 用 SRG + 开发名双查；拿不到就返回 null（mix-in 放行原值）。
 * 开关 {@link BaneConfig#synchedReadGuard}。
 */
public final class ReadLayerPin {

    /** 读层修正次数。 */
    public static final AtomicLong FIXED = new AtomicLong();
    /** 尝试次数。 */
    public static final AtomicLong CHECKS = new AtomicLong();

    private static volatile EntityDataAccessor<Float> healthKey;
    private static volatile boolean keyBroken;
    private static volatile Field itemsField;
    private static volatile boolean itemsBroken;

    private ReadLayerPin() {
    }

    @SuppressWarnings("unchecked")
    public static EntityDataAccessor<Float> healthKey() {
        if (healthKey == null && !keyBroken) {
            try {
                Field f;
                try {
                    f = LivingEntity.class.getDeclaredField("f_20961_");
                } catch (NoSuchFieldException dev) {
                    f = LivingEntity.class.getDeclaredField("DATA_HEALTH_ID");
                }
                f.setAccessible(true);
                healthKey = (EntityDataAccessor<Float>) f.get(null);
            } catch (Throwable t) {
                keyBroken = true;
                SilentWatch.note("ReadLayerPin.healthKey", t);
            }
        }
        return healthKey;
    }

    public static boolean isHealthKey(EntityDataAccessor<?> key) {
        if (key == null || !BaneConfig.synchedReadGuard) {
            return false;
        }
        EntityDataAccessor<Float> h = healthKey();
        return h != null && h.getId() == key.getId();
    }

    /** 直接读 DataItem 的原始值（不经过 get 的 mixin 返回值）。 */
    public static Object rawValue(SynchedEntityData data, EntityDataAccessor<?> key) {
        if (data == null || key == null) {
            return null;
        }
        try {
            if (itemsField == null && !itemsBroken) {
                try {
                    itemsField = SynchedEntityData.class.getDeclaredField("f_135345_");
                } catch (NoSuchFieldException dev) {
                    itemsField = SynchedEntityData.class.getDeclaredField("itemsById");
                }
                itemsField.setAccessible(true);
            }
            Object table = itemsField == null ? null : itemsField.get(data);
            if (!(table instanceof Map<?, ?> map)) {
                return null;
            }
            Object item = map.get(Integer.valueOf(key.getId()));
            return HealthFieldProbe.dataItemValue(item);
        } catch (Throwable t) {
            itemsBroken = true;
            SilentWatch.note("ReadLayerPin.rawValue", t);
            return null;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "读层锚定=" + FIXED.get() + "/查" + CHECKS.get();
    }

    /** 测试隔离用。 */
    public static void reset() {
        FIXED.set(0L);
        CHECKS.set(0L);
    }
}
