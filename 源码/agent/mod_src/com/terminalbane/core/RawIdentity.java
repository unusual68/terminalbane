package com.terminalbane.core;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Field;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修723】实体身份字段真值层（从 RawEntity 拆出，保持 RawEntity 的单测替身可编译）。
 *
 * <p>与 {@link RawEntity} 的分工：RawEntity 只管 removalReason / 坐标；这里只管
 * UUID / type / id / position / blockPosition / chunkPosition / dimensions / bb / xo-yo-zo。
 * 两者都直接读写字段，不经过可能被换类桩压掉的方法。
 */
public final class RawIdentity {

    /** 【修723】身份字段被直写次数（UUID/类型/id/包围盒）。 */
    public static final AtomicLong ID_FIXED = new AtomicLong();
    /** 【修723】包围盒/尺寸被重建次数。 */
    public static final AtomicLong BOX_FIXED = new AtomicLong();
    /** 失败次数（字段缺失/写回不一致）。 */
    public static final AtomicLong FAIL = new AtomicLong();
    /** 最近一次动作。 */
    private static volatile String last = "-";

    private static volatile boolean identityResolved;
    private static Field uuidField;
    private static Field stringUuidField;
    private static Field typeField;
    private static Field idField;
    private static Field positionField;
    private static Field blockPositionField;
    private static Field chunkPositionField;
    private static Field bbField;
    private static Field dimensionsField;
    private static Field xoField;
    private static Field yoField;
    private static Field zoField;
    private static Field levelField;

    // ------------------------------------------------------------------ 【修723】身份字段真值层

    /**
     * 读实体原始 UUID（字段直读）。
     *
     * <p>外部模组 1.6.0 的 {@code reconcile} 会把 {@code uuid/stringUUID} 直写成随机值；
     * 之后按 UUID 的读口（{@code byUuid}、选择器、客户端同步）就全对不上。这里用字段真值
     * 与账本核对，不用可能被换类桩压掉的 getter。
     */
    public static UUID rawUuid(Entity e) {
        try {
            resolveIdentity();
            Object v = uuidField == null || e == null ? null : uuidField.get(e);
            if (v instanceof UUID u) {
                return u;
            }
            return e == null ? null : e.getUUID();
        } catch (Throwable t) {
            SilentWatch.note("RawIdentity.rawUuid", t);
            return null;
        }
    }

    public static int rawId(Entity e) {
        try {
            resolveIdentity();
            if (e == null) {
                return -1;
            }
            return idField == null ? e.getId() : idField.getInt(e);
        } catch (Throwable t) {
            SilentWatch.note("RawIdentity.rawId", t);
            return -1;
        }
    }

    public static EntityType<?> rawType(Entity e) {
        try {
            resolveIdentity();
            Object v = typeField == null || e == null ? null : typeField.get(e);
            if (v instanceof EntityType<?> type) {
                return type;
            }
            return e == null ? null : e.getType();
        } catch (Throwable t) {
            SilentWatch.note("RawIdentity.rawType", t);
            return null;
        }
    }

    public static EntityDimensions rawDimensions(Entity e) {
        try {
            resolveIdentity();
            Object v = dimensionsField == null || e == null ? null : dimensionsField.get(e);
            if (v instanceof EntityDimensions dims
                    && Float.isFinite(dims.width) && Float.isFinite(dims.height)) {
                return dims;
            }
            EntityType<?> t = rawType(e);
            return t == null ? null : t.getDimensions();
        } catch (Throwable t) {
            SilentWatch.note("RawIdentity.rawDimensions", t);
            return null;
        }
    }

    public static boolean identityOk(Entity e, UUID uuid, int id, EntityType<?> type) {
        try {
            if (e == null || uuid == null || type == null) {
                return false;
            }
            return uuid.equals(rawUuid(e)) && id == rawId(e) && type == rawType(e);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 把被直写的身份字段写回：UUID / stringUUID / EntityType / id / 坐标三件套 / 包围盒 / 尺寸。
     *
     * <p>这是“同一实例”的修复，不是复活：只写原对象，不 new、不换 UUID。写入后逐项读回自证；
     * 失败只计 {@link #FAIL}，由调用方决定下一轮是否再来。
     */
    public static boolean restoreIdentity(Entity e, UUID uuid, int id, EntityType<?> type, double x, double y, double z) {
        try {
            if (e == null || uuid == null || type == null || !RawEntity.posFinite(x, y, z)) {
                return false;
            }
            resolveIdentity();
            EntityDimensions dims = type.getDimensions();
            Reentry.enter();
            try {
                boolean ok = true;
                ok &= UnsafeKit.setObjectField(e, uuidField, uuid);
                ok &= UnsafeKit.setObjectField(e, stringUuidField, uuid.toString());
                ok &= UnsafeKit.setObjectField(e, typeField, type);
                if (idField != null) {
                    ok &= UnsafeKit.setIntField(e, idField, id);
                }
                BlockPos bp = BlockPos.containing(x, y, z);
                ok &= UnsafeKit.setObjectField(e, positionField, new Vec3(x, y, z));
                ok &= UnsafeKit.setObjectField(e, blockPositionField, bp);
                ok &= UnsafeKit.setObjectField(e, chunkPositionField, new ChunkPos(bp));
                ok &= UnsafeKit.setObjectField(e, dimensionsField, dims);
                ok &= UnsafeKit.setObjectField(e, bbField, dims.makeBoundingBox(x, y, z));
                ok &= setDouble(e, xoField, x);
                ok &= setDouble(e, yoField, y);
                ok &= setDouble(e, zoField, z);
                boolean back = ok && uuid.equals(rawUuid(e)) && id == rawId(e) && type == rawType(e);
                double[] p = pos(e);
                back &= p != null && RawEntity.posFinite(p[0], p[1], p[2]);
                AABB box = rawBox(e);
                back &= boxSane(box);
                if (back) {
                    ID_FIXED.incrementAndGet();
                    if (!boxSane(box)) {
                        BOX_FIXED.incrementAndGet();
                    }
                    last = "身份 " + shortUuid(uuid) + " id=" + id + " type=" + typeKey(type);
                } else {
                    FAIL.incrementAndGet();
                    last = "身份写回后读回不一致";
                }
                return back;
            } finally {
                Reentry.exit();
            }
        } catch (Throwable t) {
            SilentWatch.note("RawIdentity.restoreIdentity", t);
            FAIL.incrementAndGet();
            return false;
        }
    }

    /**
     * 【修724】把实体挂到 server 当前的 Level 实例上（世界被整只替换/重开时用）。
     * 只改 {@code Entity.level} 字段，不动位置/UUID；随后由 ReadSurfaceAudit 插入新 level 的表。
     */
    public static boolean rehome(Entity e, Level level) {
        try {
            if (e == null || level == null) {
                return false;
            }
            resolveIdentity();
            if (levelField == null) {
                FAIL.incrementAndGet();
                return false;
            }
            if (e.level() == level) {
                return true;
            }
            Reentry.enter();
            try {
                boolean ok = UnsafeKit.setObjectField(e, levelField, level);
                ok &= e.level() == level;
                if (ok) {
                    last = "rehome " + level.dimension().location();
                } else {
                    FAIL.incrementAndGet();
                }
                return ok;
            } finally {
                Reentry.exit();
            }
        } catch (Throwable t) {
            SilentWatch.note("RawIdentity.rehome", t);
            FAIL.incrementAndGet();
            return false;
        }
    }

    /** 只重建包围盒/尺寸（坐标已由 {@link #forcePos} 修好时用）。 */
    public static boolean restoreBox(Entity e, EntityDimensions dims, double x, double y, double z) {
        try {
            if (e == null || dims == null || !RawEntity.posFinite(x, y, z)) {
                return false;
            }
            resolveIdentity();
            Reentry.enter();
            try {
                boolean ok = UnsafeKit.setObjectField(e, dimensionsField, dims);
                ok &= UnsafeKit.setObjectField(e, bbField, dims.makeBoundingBox(x, y, z));
                AABB box = rawBox(e);
                ok &= boxSane(box);
                if (ok) {
                    BOX_FIXED.incrementAndGet();
                    last = "盒 " + fmt(x) + "," + fmt(y) + "," + fmt(z);
                } else {
                    FAIL.incrementAndGet();
                }
                return ok;
            } finally {
                Reentry.exit();
            }
        } catch (Throwable t) {
            SilentWatch.note("RawIdentity.restoreBox", t);
            FAIL.incrementAndGet();
            return false;
        }
    }

    private static boolean setDouble(Entity e, Field f, double v) {
        try {
            if (f == null || e == null) {
                return false;
            }
            f.setDouble(e, v);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读坐标：优先读 {@code position} 字段（对手直写字段/换读口时 getter 可能失真）。 */
    public static double[] pos(Entity e) {
        try {
            if (e == null) {
                return null;
            }
            resolveIdentity();
            if (positionField != null) {
                Object v = positionField.get(e);
                if (v instanceof Vec3 vec && Double.isFinite(vec.x) && Double.isFinite(vec.y)
                        && Double.isFinite(vec.z)) {
                    return new double[]{vec.x, vec.y, vec.z};
                }
            }
            return new double[]{e.getX(), e.getY(), e.getZ()};
        } catch (Throwable t) {
            SilentWatch.note("RawIdentity.pos", t);
            return null;
        }
    }

    private static String fmt(double v) {
        return String.format("%.1f", v);
    }

    private static AABB rawBox(Entity e) {
        try {
            resolveIdentity();
            Object v = bbField == null || e == null ? null : bbField.get(e);
            return v instanceof AABB box ? box : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 包围盒是否有限且**非零体积**（碰撞箱判据；修728：零体积等于碰撞箱消失）。 */
    public static boolean boxOk(Entity e) {
        try {
            AABB b = rawBox(e);
            return boxSane(b);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修735】包围盒是否可用：有限 + 非零体积 + **不巨大** + 不在地图外。
     *
     * <p>修728 只拒绝零体积（碰撞箱被清零）；本局（2026-11-17 12:49）实证另一个方向：
     * 把包围盒写成巨大值后，{@code Entity.move} 会按包围盒范围遍历碰撞/区块，
     * 服务端 tick 停 122 秒（线程快照停在 {@code travel → move → BlockCollisions}）。
     * 因此这里同时给尺寸封顶（64 格，原版最大的末影龙也只有 ~16×8）和世界边界。
     */
    public static boolean boxSane(AABB b) {
        if (b == null) {
            return false;
        }
        // 阈值与纯逻辑在 GuardLimits（可做离线真值表/变异）；这里只做 AABB 拆包。
        return GuardLimits.boxSizeOk(b.maxX - b.minX, b.maxY - b.minY, b.maxZ - b.minZ)
                && GuardLimits.boxBoundsOk(b.minX, b.maxX, b.minY, b.maxY, b.minZ, b.maxZ);
    }

    private static String shortUuid(UUID u) {
        String s = u == null ? "-" : u.toString();
        return s.length() > 8 ? s.substring(0, 8) : s;
    }

    private static String typeKey(EntityType<?> t) {
        try {
            var key = net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(t);
            return key == null ? String.valueOf(t) : key.toString();
        } catch (Throwable ignored) {
            return String.valueOf(t);
        }
    }

    private static void resolveIdentity() {
        if (identityResolved) {
            return;
        }
        synchronized (RawIdentity.class) {
            if (identityResolved) {
                return;
            }
            uuidField = findEntityField("uuid", "f_19820_");
            stringUuidField = findEntityField("stringUUID", "f_19821_");
            typeField = findEntityField("type", "f_19847_");
            idField = findEntityField("id", "f_19848_");
            positionField = findEntityField("position", "f_19825_");
            blockPositionField = findEntityField("blockPosition", "f_19826_");
            chunkPositionField = findEntityField("chunkPosition", "f_185933_");
            bbField = findEntityField("bb", "f_19828_");
            dimensionsField = findEntityField("dimensions", "f_19815_");
            xoField = findEntityField("xo", "f_19854_");
            yoField = findEntityField("yo", "f_19855_");
            zoField = findEntityField("zo", "f_19856_");
            levelField = findEntityField("level", "f_19853_");
            identityResolved = true;
            if (uuidField == null || typeField == null || idField == null
                    || positionField == null || bbField == null || dimensionsField == null) {
                FAIL.incrementAndGet();
            }
        }
    }

    private static Field findEntityField(String... names) {
        try {
            for (Class<?> c = Entity.class; c != null && c != Object.class; c = c.getSuperclass()) {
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
            SilentWatch.note("RawIdentity.findEntityField", t);
        }
        return null;
    }


    /** 自证行（归零兽账本用）。 */
    public static String line() {
        return "身份=修" + ID_FIXED.get() + "/盒" + BOX_FIXED.get() + "/失" + FAIL.get()
                + (last.equals("-") ? "" : "（" + last + "）");
    }
}