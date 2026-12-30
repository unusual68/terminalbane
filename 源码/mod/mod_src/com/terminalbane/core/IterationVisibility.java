package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

/**
 * 【修690 A6】**迭代面可见性对账**：实体"表里有、遍历看不见"时以表为准。
 *
 * <p>对手可以不删表，只把遍历/消费者包一层过滤（第三方的 {@code HiddenFilteredList} /
 * {@code SkipHidden*}；SoA 直接替换 {@code EntityTickList.forEach}）⇒ 我们的扫描以为它已消失，
 * 实际还在 byId 表里。{@link StoragePurger} 走表，没问题；但 {@code stillInLevel} 的兜底、
 * {@code GhostGate}、部分扫描走遍历。
 *
 * <p>本类只读：
 * <ul>
 *   <li>{@code tableHas}：直接读 {@code EntityLookup.byId}（服务端 {@code visibleEntityStorage}，客户端 {@code entityStorage}）；</li>
 *   <li>{@code iterHas}：只在判死/收尾时遍历一次；</li>
 *   <li>表有、遍历没有 ⇒ 计 {@code 迭代面隐藏}，以表为准。</li>
 * </ul>
 * 开关 {@link BaneConfig#iterationVisibility}（默认 true）；不在 tick 热路径调用。
 */
public final class IterationVisibility {

    /** 表里有、遍历看不见的次数。 */
    public static final AtomicLong HIDDEN = new AtomicLong();
    /** 对账次数。 */
    public static final AtomicLong CHECKS = new AtomicLong();

    private IterationVisibility() {
    }

    /** 直接读实体表（byId）判断"这个实例还在不在"；不走任何 forEach/iterator。 */
    public static boolean tableHas(Level level, Entity entity) {
        if (level == null || entity == null) {
            return false;
        }
        try {
            Object manager;
            Object lookup;
            String lookupField;
            if (level instanceof net.minecraft.server.level.ServerLevel sl) {
                manager = readField(sl, "f_143244_");
                lookup = readField(manager, "f_157494_");
                lookupField = "f_156807_";
            } else if (level instanceof net.minecraft.client.multiplayer.ClientLevel cl) {
                manager = readField(cl, "f_171631_");
                lookup = readField(manager, "f_157637_");
                lookupField = "f_156807_";
            } else {
                return false;
            }
            Object byId = readField(lookup, lookupField);
            if (!(byId instanceof Map<?, ?> map)) {
                return false;
            }
            Object found = map.get(entity.getId());
            return found == entity;
        } catch (Throwable t) {
            SilentWatch.note("IterationVisibility.tableHas", t);
            return false;
        }
    }

    /** 遍历一次（低频）。失败返回 false，不装懂。 */
    public static boolean iterHas(Level level, Entity entity) {
        try {
            if (level == null || entity == null) {
                return false;
            }
            if (level instanceof net.minecraft.server.level.ServerLevel sl) {
                for (Entity e : sl.getAllEntities()) {
                    if (e == entity) {
                        return true;
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("IterationVisibility.iterHas", t);
        }
        return false;
    }

    /**
     * 【快路径】只看 byId 表：表里有 ⇒ 视为在场（以表为准）。
     * <p>**不要在这里遍历全维度实体**：`stillInLevel` 在处决/补刀/半幽灵/清场链上会被高频调用，
     * 一次 O(N) 遍历会把 FPS 直接打下去（用户 2026-11-09 "agent 开销很大/很卡" 的同类风险）。
     * 深度对账（表有、遍历没有）只放在显式低频审计 {@link #deepCheck} 里。
     */
    public static boolean tableSaysPresent(Level level, Entity entity) {
        if (!BaneConfig.iterationVisibility) {
            return false;
        }
        CHECKS.incrementAndGet();
        return tableHas(level, entity);
    }

    /**
     * 【慢路径】表中有、遍历没有 ⇒ 记"迭代面隐藏"，返回 true（以表为准）。
     * <p>**只允许在低频审计/手动排查里调用**；绝不能接 tick/处决/补刀热路径（O(N) 遍历）。
     */
    public static boolean deepCheck(Level level, Entity entity) {
        if (!BaneConfig.iterationVisibility || !tableSaysPresent(level, entity)) {
            return false;
        }
        boolean iter = iterHas(level, entity);
        if (!iter) {
            long n = HIDDEN.incrementAndGet();
            if (n <= 5L) {
                GuardEvents.reportThrottled("iterHidden:" + entity.getId(),
                        "[修690 A6] 迭代面隐藏：表里有、遍历看不见（" + entity.getClass().getSimpleName()
                                + " #" + entity.getId() + "）⇒ 以表为准");
            }
            return true;
        }
        return false;
    }

    private static Object readField(Object owner, String name) {
        if (owner == null) {
            return null;
        }
        for (Class<?> c = owner.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(owner);
            } catch (NoSuchFieldException ignored) {
                /* 继续父类 */
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    /** 自证行片段。 */
    public static String line() {
        return "迭代面=查" + CHECKS.get() + "/隐" + HIDDEN.get();
    }

    /** 测试隔离用。 */
    public static void reset() {
        HIDDEN.set(0L);
        CHECKS.set(0L);
    }
}
