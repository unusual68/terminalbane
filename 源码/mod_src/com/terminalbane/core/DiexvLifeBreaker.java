package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * 【CR87h】Diexv 系“自定义生命静态锁”收口。
 *
 * <p>{@code DiexvCreeperEntity} 的 {@code haveDiexv()} 在 {@code DiexvUtil.GetHealth=true} 时**恒返回 1000**；
 * 它自己的 Swing 窗口有“血量锁定”按钮。{@code DiexvUtil.revive=true} 时，
 * {@code DiexvCreeperReviveMixin} 会在世界里没有 creeper 时重新生成一个。
 * 这两个开关不关，改血/清自定义血都会被顶回去。
 *
 * <p>另外 {@code DiexvUtil.lifeLockedEntities} 里的实体会被 {@code LifeLockMixin} 取消
 * {@code setHealth}/{@code heal}；这里顺手把目标从该表移除。
 *
 * <p>这是**兼容性收口**，和 {@link OmniHealthBreaker} 对 omnimobs 的处理同性质；
 * 只对 {@code net.diexv.diexvcreeper} 前缀的实体生效，其它实体零开销。
 */
final class DiexvLifeBreaker {

    private static final String PREFIX = "net.diexv.diexvcreeper";
    private static final String UTIL = "net.diexv.diexvcreeper.util.DiexvUtil";

    private DiexvLifeBreaker() {
    }

    static boolean tryDisable(LivingEntity e) {
        try {
            if (e == null || !e.getClass().getName().startsWith(PREFIX)) {
                return false;
            }
            Class<?> util = Class.forName(UTIL, false, e.getClass().getClassLoader());
            boolean changed = false;
            changed |= setStaticFalse(util, "GetHealth");
            changed |= setStaticFalse(util, "revive");
            changed |= removeLocked(util, e);
            // 【2026-10-26 CR88l】CustomLifeProbe 可能因 haveDiexv/haveBigDiexv 选错而拿不到 writer；
            //   这里直接写实体自己的 diexv 字段兜底（DiexvCreeperEntity 的 haveDiexv() 读它）。
            changed |= zeroInstanceFloat(e, "diexv");
            if (changed) {
                GuardEvents.reportThrottled("diexvLocks:" + e.getUUID(),
                        "[Diexv] 已关静态锁 GetHealth/revive，移除 lifeLocked 并清 diexv 字段：" + e.getUUID());
            }
            return changed;
        } catch (Throwable ignored) {
            /* 允许：不是 Diexv / 字段改名就静默 */
            return false;
        }
    }

    private static boolean setStaticFalse(Class<?> util, String name) {
        try {
            Field f = util.getDeclaredField(name);
            if (f.getType() != boolean.class) {
                return false;
            }
            f.setAccessible(true);
            if (!f.getBoolean(null)) {
                return false;
            }
            f.setBoolean(null, false);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【2026-10-26 CR88l】直接清实体自己的自定义血字段（DiexvCreeperEntity.diexv）。 */
    private static boolean zeroInstanceFloat(LivingEntity e, String name) {
        try {
            for (Field f : e.getClass().getDeclaredFields()) {
                if (f.getType() == float.class
                        && f.getName().toLowerCase(java.util.Locale.ROOT).contains(name)) {
                    f.setAccessible(true);
                    f.setFloat(e, 0.0F);
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：字段改名/不可写就交给其它层 */
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static boolean removeLocked(Class<?> util, LivingEntity e) {
        try {
            Field f = util.getDeclaredField("lifeLockedEntities");
            f.setAccessible(true);
            Object v = f.get(null);
            if (v instanceof Map<?, ?> m) {
                return ((Map<Object, Object>) m).remove(e) != null;
            }
        } catch (Throwable ignored) {
            /* 允许：字段改名/非 Map 就跳过 */
        }
        return false;
    }
}
