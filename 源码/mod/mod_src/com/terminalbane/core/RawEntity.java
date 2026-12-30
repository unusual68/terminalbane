package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Entity.RemovalReason;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修703】**原生字段真值层**：不经过 {@code remove/setRemoved/moveTo/setPos} 这些方法钩子，
 * 直接读/写 {@code Entity.removalReason} 与实体坐标。
 *
 * <h2>为什么必须再有这一层（本局实证）</h2>
 * <pre>
 *   22:50:52  [归零兽] remove client=false reason=DISCARDED ... => BLOCKED   ← 方法钩子说拦住了
 *   22:50:52  [归零兽] 检测到缺失：removed=true reason=DISCARDED ...        ← 字段说已经进移除态
 *   22:50:53  [归零兽] addFreshEntity 未成功（返回 false）⇒ 坐标 (NaN, NaN, NaN)
 * </pre>
 * 结论：**方法钩子只能证明“方法路径被拦”**，证明不了“字段没被直写”（{@code Unsafe.put*} 看不见），
 * 也证明不了“我们的修复动作真的写进去了”（{@code moveTo} 会被我方 {@code CompanionAnchor} 闸 cancel）。
 * 所以：
 * <ul>
 *   <li>判据读**字段/只读 getter**：{@code removalReason} 走反射字段，坐标走 {@code getX/getY/getZ}
 *       （这三个是 {@code final}，换类桩也压不掉）；</li>
 *   <li>修复写**不经闸的入口**：{@code setPosRaw} 是 {@code final}；{@code removalReason} 用字段直写；
 *       两者都在 {@link Reentry} 修复作用域内执行，并**写后读回自证**。</li>
 * </ul>
 *
 * <p><b>诚实边界</b>：字段直写能把“移除态/坐标”改回来，但改不回对手已经从网络/实体表里摘掉的副本；
 * 那部分由 {@code AnnihilationBeast} 的再入世界链与客户端锚兜。
 */
public final class RawEntity {

    /** removalReason 被清零次数（自证）。 */
    public static final AtomicLong CLEARED = new AtomicLong();
    /** 坐标被强制写回且读回一致次数（自证）。 */
    public static final AtomicLong POS_FIXED = new AtomicLong();
    /** 反射/写入失败次数（自证：静默失效必须可数）。 */
    public static final AtomicLong MISS = new AtomicLong();
    /** 最近一次动作（自证行用）。 */
    private static volatile String last = "-";

    private static volatile boolean resolved;
    private static Field removalField;

    private RawEntity() {
    }

    /** 读 {@code removalReason} 字段（不回退到可能被换类压掉的方法）。 */
    public static RemovalReason removal(Entity e) {
        try {
            Field f = removalField();
            if (f == null || e == null) {
                return e == null ? null : e.getRemovalReason();
            }
            return (RemovalReason) f.get(e);
        } catch (Throwable t) {
            SilentWatch.note("RawEntity.removal", t);
            return null;
        }
    }

    /**
     * 把实体从移除态拉回来：字段直写 null + 读回自证。
     *
     * <p>不能用 {@code setRemoved(null)}：1.20.1 的 {@code setRemoved} 第一行是
     * “{@code if (removalReason == null) removalReason = reason;}”，**已经非空时它不会清零**，
     * 而且还会调 {@code levelCallback.onRemove(...)} 再通知一遍。
     *
     * @return true = 现在确实是 null（真的清掉了）
     */
    public static boolean clearRemoval(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            Field f = removalField();
            if (f == null) {
                MISS.incrementAndGet();
                return false;
            }
            RemovalReason before = removal(e);
            if (before == null) {
                return true;
            }
            Reentry.enter();
            try {
                if (!UnsafeKit.setObjectField(e, f, null)) {
                    // 反射被模块系统挡住时，Unsafe 通路已在 setObjectField 内部兜过；到这说明两条都不行
                    MISS.incrementAndGet();
                    last = "removal 写入失败";
                    return false;
                }
            } finally {
                Reentry.exit();
            }
            boolean ok = removal(e) == null;
            if (ok) {
                CLEARED.incrementAndGet();
                last = "removal " + before + " ⇒ null";
            } else {
                MISS.incrementAndGet();
                last = "removal 写回后仍非空";
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("RawEntity.clearRemoval", t);
            MISS.incrementAndGet();
            return false;
        }
    }

    /** 读坐标：{@code getX/getY/getZ} 都是 final ⇒ 换类桩压不掉。 */
    /**
     * 【修1218】直接写 removalReason 到指定值（绕过所有 setRemoved/remove 闸）。
     * 用于重生自愈清理"同 UUID 残留实例"——走公开 API 会被自家防御闸 cancel，
     * 结果名单清了、实体段还挂着旧实体。
     */
    public static boolean setRemovalRaw(Entity e, RemovalReason reason) {
        try {
            if (e == null) {
                return false;
            }
            Field f = removalField();
            if (f == null) {
                MISS.incrementAndGet();
                return false;
            }
            Reentry.enter();
            try {
                if (!UnsafeKit.setObjectField(e, f, reason)) {
                    MISS.incrementAndGet();
                    last = "removal 写入失败";
                    return false;
                }
            } finally {
                Reentry.exit();
            }
            boolean ok = removal(e) == reason;
            if (ok) {
                CLEARED.incrementAndGet();
                last = "removal ⇒ " + (reason == null ? "null" : reason.name());
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("RawEntity.setRemovalRaw", t);
            MISS.incrementAndGet();
            return false;
        }
    }

    public static double[] pos(Entity e) {
        try {
            if (e == null) {
                return null;
            }
            return new double[]{e.getX(), e.getY(), e.getZ()};
        } catch (Throwable t) {
            SilentWatch.note("RawEntity.pos", t);
            return null;
        }
    }

    /**
     * 坐标是否可用。
     *
     * <p>【修734】委托 {@link PoseSanity}：旧判据只拦 -999 哨兵，**拦不住 -999999**
     * （2026-11-17 03:07 局：归零兽被写到 (-999999,-999999,-999999) 后判“合法”，
     * 于是坐标修复一次都不触发；世界外坐标又让它不再 tick ⇒ 选择器/渲染/碰撞箱全消失）。
     * 现在把“有限 + 世界边界内 + 非 -999 哨兵”统一成一条判据，所有调用点同口径。
     */
    public static boolean posFinite(double x, double y, double z) {
        return PoseSanity.sane(x, y, z);
    }

    public static boolean posFinite(Entity e) {
        double[] p = pos(e);
        return p != null && posFinite(p[0], p[1], p[2]);
    }

    /**
     * 强制把坐标写回并读回自证。
     *
     * <p>顺序：先用 {@code moveTo}（会顺带归位 {@code xo/yo/zo}），读回不一致再退
     * {@code setPosRaw}（{@code final}，换类/桩都改不了）+ {@code setBoundingBox}。
     * 两条都在 {@link Reentry} 作用域内 —— 我方自己的写入闸（{@code CompanionAnchor}）不得 cancel 修复动作。
     */
    public static boolean forcePos(Entity e, double x, double y, double z) {
        try {
            if (e == null || !posFinite(x, y, z)) {
                return false;
            }
            Reentry.enter();
            try {
                try {
                    e.moveTo(x, y, z);
                } catch (Throwable ignored) {
                    /* 允许：换类桩/钩子异常时落到下面的 final 入口 */
                }
                boolean ok = near(e.getX(), x) && near(e.getY(), y) && near(e.getZ(), z);
                if (!ok) {
                    e.setPosRaw(x, y, z);
                    try {
                        e.setBoundingBox(e.getDimensions(e.getPose()).makeBoundingBox(x, y, z));
                    } catch (Throwable ignored) {
                        /* 允许：包围盒重建失败不影响位置真的写进去了 */
                    }
                    ok = near(e.getX(), x) && near(e.getY(), y) && near(e.getZ(), z);
                }
                if (ok) {
                    POS_FIXED.incrementAndGet();
                    last = "pos (" + fmt(x) + "," + fmt(y) + "," + fmt(z) + ")";
                } else {
                    MISS.incrementAndGet();
                    last = "pos 写回后读回不一致";
                }
                return ok;
            } finally {
                Reentry.exit();
            }
        } catch (Throwable t) {
            SilentWatch.note("RawEntity.forcePos", t);
            MISS.incrementAndGet();
            return false;
        }
    }

    private static boolean near(double a, double b) {
        return Double.isFinite(a) && Math.abs(a - b) < 0.01D;
    }

    private static String fmt(double v) {
        return String.format("%.1f", v);
    }

    /** 反射定位 {@code removalReason}（官方名 + SRG {@code f_146795_}，沿类链找）。 */
    private static Field removalField() {
        if (resolved) {
            return removalField;
        }
        synchronized (RawEntity.class) {
            if (resolved) {
                return removalField;
            }
            try {
                for (Class<?> c = Entity.class; c != null && c != Object.class; c = c.getSuperclass()) {
                    for (String n : new String[]{"removalReason", "f_146795_"}) {
                        try {
                            Field f = c.getDeclaredField(n);
                            f.setAccessible(true);
                            removalField = f;
                            break;
                        } catch (NoSuchFieldException ignored) {
                            /* 换下一个候选名/上一层 */
                        }
                    }
                    if (removalField != null) {
                        break;
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("RawEntity.field", t);
            }
            resolved = true;
            if (removalField == null) {
                MISS.incrementAndGet();
            }
            return removalField;
        }
    }

    /** 自证行（GuardPulse / 归零兽日志用）。 */
    public static String line() {
        return "原生字段=清" + CLEARED.get() + "/位" + POS_FIXED.get() + "/失" + MISS.get()
                + (last.equals("-") ? "" : "（" + last + "）");
    }
}