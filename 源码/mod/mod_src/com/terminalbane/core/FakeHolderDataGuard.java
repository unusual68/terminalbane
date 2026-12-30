package com.terminalbane.core;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/** 修664：按真实 health accessor 绑定原对象，不猜槽号、不按数值碰巧相同匹配。 */
public final class FakeHolderDataGuard {
    private static final Map<Object, WeakReference<Entity>> ITEMS =
            Collections.synchronizedMap(new WeakHashMap<Object, WeakReference<Entity>>());
    private static volatile EntityDataAccessor<Float> healthKey;
    private static volatile Field itemsField;

    private FakeHolderDataGuard() { }

    @SuppressWarnings("unchecked")
    private static EntityDataAccessor<Float> key() throws ReflectiveOperationException {
        if (healthKey == null) {
            Field f;
            try { f = LivingEntity.class.getDeclaredField("f_20961_"); }
            catch (NoSuchFieldException dev) { f = LivingEntity.class.getDeclaredField("DATA_HEALTH_ID"); }
            f.setAccessible(true);
            healthKey = (EntityDataAccessor<Float>) f.get(null);
        }
        return healthKey;
    }

    public static boolean bind(LivingEntity entity) {
        try {
            EntityDataAccessor<Float> k = key();
            if (itemsField == null) {
                Field f;
                try { f = SynchedEntityData.class.getDeclaredField("f_135345_"); }
                catch (NoSuchFieldException dev) { f = SynchedEntityData.class.getDeclaredField("itemsById"); }
                f.setAccessible(true);
                itemsField = f;
            }
            Object table = itemsField.get(entity.getEntityData());
            if (!(table instanceof Map<?, ?> map)) throw new IllegalStateException("health table is not a map");
            Object item = map.get(Integer.valueOf(k.getId()));
            if (item == null) throw new IllegalStateException("health item missing");
            ITEMS.put(item, new WeakReference<Entity>(entity));
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            SilentWatch.note("FakeHolderDataGuard.bind", failure);
            return false;
        }
    }

    /** 正常 set/force set：在第三方分类、缓存及 Reentry 判断之前执行。 */
    public static boolean block(Entity owner, EntityDataAccessor<?> accessor, Object value) {
        if (!(owner instanceof LivingEntity living) || !FakeHolderWard.active(owner)) return false;
        try {
            if (accessor != key()) return false;
            float current = living.getEntityData().get(key());
            boolean deny = !(value instanceof Float next) || !Float.isFinite(next)
                    || next <= 0.0F || next < current;
            if (deny) FakeHolderWard.blocked("health-data", owner);
            return deny;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            SilentWatch.note("FakeHolderDataGuard.block", failure);
            return false;
        }
    }

    /** 对手绕开 setHealth/set，直接调用 DataItem.setValue 时仍在写入前拒绝。 */
    public static boolean blockItem(Object item, Object value) {
        WeakReference<Entity> ref = ITEMS.get(item);
        Entity owner = ref == null ? null : ref.get();
        if (owner == null) return false;
        try {
            // 【修969c】★归零兽走这条底层路★
            //   `SynchedEntityData$DataItem#setValue` 是**绕过 SynchedEntityData.set** 的写入面（同步包 assignValues 也走它）。
            //   实机（11-27 16:17 局）：普通剑打归零兽掉不了血（hurt() 恒 false），唯独无尽混沌剑能清零 ——
            //   它写的就是这一层。SynchedEntityDataGuardMixin 拦 m_276349_ 管不到这里。
            if (com.terminalbane.core.DefensePolicy.blockDataWrite(owner, key(), value)
                    || com.terminalbane.core.BeastWard.blockSynchedWrite(owner, key(), value)) {
                try {
                    com.terminalbane.core.GuardEvents.reportThrottled("beastDataWrite:" + owner.getId(),
                            "[修969c 归零兽·数据项写] 拦下对归零兽的数据项直写（绕开 set 的底层路径）｜值="
                                    + value + "｜来源层=DataItem.setValue");
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                return true;
            }
            return block(owner, key(), value);
        }
        catch (ReflectiveOperationException failure) {
            SilentWatch.note("FakeHolderDataGuard.item", failure);
            return false;
        }
    }

    /** 写回真实同步槽（锚定用；只写原值，不写“满血”）。 */
    public static boolean writeRaw(LivingEntity entity, float value) {
        // 【修693】公开 API 也是借刀入口：只允许我方内部调用，第三方（含反射）一律拒绝。
        if (!CallerGuard.isImmediateInternalCaller()) {
            CallerGuard.report("FakeHolderDataGuard.writeRaw", "外部写玩家原始血量槽");
            return false;
        }
        if (entity == null || !Float.isFinite(value)) return false;
        try {
            Reentry.enter();
            try {
                entity.getEntityData().set(key(), value);
            } finally {
                Reentry.exit();
            }
            return Math.abs(entity.getEntityData().get(key()) - value) < 0.001F;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            SilentWatch.note("FakeHolderDataGuard.writeRaw", failure);
            return false;
        }
    }

    /** 只读真实同步槽，避免“读锚定显示健康”掩盖已写入的坏值。 */
    public static float rawHealth(LivingEntity entity) {
        try { return entity.getEntityData().get(key()); }
        catch (ReflectiveOperationException | RuntimeException failure) {
            SilentWatch.note("FakeHolderDataGuard.raw", failure);
            return Float.NaN;
        }
    }
}
