package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修737 · 通用做法：zeroBounds】把处决目标的碰撞箱清零。
 *
 * <p><b>用途</b>：对"删不掉但还站在那儿"的目标，清零碰撞箱之后它抓不到人、打不到人、
 * 射线点选不到它（无需改实体表，也就不会把别人的 tick 循环弄出 null）。
 *
 * <p><b>实现</b>：直接写 {@code Entity.bb} 字段（运行时 SRG 名 {@code f_19828_}）。
 * 按**类型扫描**取字段（{@code AABB}），不写死名字 —— 映射换代时自动跟得上；
 * 名字匹配只做兜底。失败一律返回 false，调用方继续走别的收尾手段。
 *
 * <p><b>边界</b>：只对处决目标调用；<b>不碰</b>我方实体/玩家（否则会破坏我们自己的护体逻辑）。
 * 与 外部模组 同款：零体积包围盒会被我们自己的 {@code RawIdentity.boxSane} 判坏 —— 那是**给
 * 我方实体用的**判据，这里作用对象是第三方目标，互不干扰。
 */
public final class ZeroBounds {

    private static volatile Field BB;
    private static volatile boolean failed;
    public static final AtomicLong ZEROED = new AtomicLong();

    private ZeroBounds() {
    }

    public static boolean zero(Entity target) {
        if (!BaneConfig.zeroBounds || target == null) {
            return false;
        }
        // 我方实体绝不清零：零体积碰撞箱会被 RawIdentity.boxSane 判坏，也会破坏我们自己的护体/拾取。
        if (CallbackGuard.isProtected(target)) {
            return false;
        }
        try {
            Field f = bbField();
            if (f == null) {
                return false;
            }
            Vec3 p = target.position();
            f.set(target, new AABB(p.x, p.y, p.z, p.x, p.y, p.z));
            ZEROED.incrementAndGet();
            return true;
        } catch (Throwable t) {
            SilentWatch.count("ZeroBounds#zero", t);
            return false;
        }
    }

    private static Field bbField() {
        Field f = BB;
        if (f != null || failed) {
            return f;
        }
        try {
            for (Field x : Entity.class.getDeclaredFields()) {
                if (Modifier.isStatic(x.getModifiers()) || x.getType() != AABB.class) {
                    continue;
                }
                String n = x.getName();
                if (n == null) {
                    continue;
                }
                x.setAccessible(true);
                if (n.equals("bb") || n.equals("f_19828_") || n.toLowerCase(java.util.Locale.ROOT).equals("bb")) {
                    BB = x;
                    return x;
                }
                if (BB == null) {
                    BB = x; // 兜底：Entity 里类型为 AABB 的实例字段就是碰撞箱
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("ZeroBounds#field", t);
        }
        if (BB == null) {
            failed = true;
        }
        return BB;
    }

    public static String summary() {
        return "零碰撞箱：已清零 " + ZEROED.get() + " 次" + (BaneConfig.zeroBounds ? "" : "（已关）");
    }
}
