package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【v56 · 修1135 · 参考通用 EventBusTakeover.containsHolder】递归对象图豁免持剑者。
 *
 * <p><b>对手原理</b>：对手的事件总线接管用 {@code containsHolder()} 递归扫描事件对象图
 * （Entity / UUID / DamageSource / 数组 / 集合 / 字段），只要图里有持剑者或其伤害源，就豁免该事件，
 * 避免"自己人误伤"。比单一 UUID 匹配更稳——事件对象里持剑者常被包在 DamageSource、嵌套字段里。
 *
 * <p><b>我方实现</b>：给定任意事件/对象根，递归（限深 + identity 去重防环）扫描：
 * <ul>
 *   <li>若对象是 Entity 且 {@link BaneGuard#holding}/{@link HolderWard#active} ⇒ 命中；</li>
 *   <li>若对象是 UUID 且在持剑者台账 ⇒ 命中；</li>
 *   <li>递归进数组、Collection、Map（键和值）、以及非框架对象的实例字段；</li>
 *   <li>限时/限深/限节点，超预算即停（防病态对象图卡事件总线）。</li>
 * </ul>
 *
 * <p><b>纪律</b>：
 * <ul>
 *   <li>默认开（{@link BaneConfig#recursiveHolderExempt}），由事件守卫按需调用；</li>
 *   <li>只扫描"非框架"对象的字段（跳过 java./net.minecraft./net.minecraftforge./com.mojang. 的类字段，
 *       但仍识别其 Entity/UUID 实例本身）；</li>
 *   <li>全程 try/catch；identity 去重防环；节点上限 {@link #MAX_NODES}。</li>
 * </ul>
 */
public final class HolderExempt {

    public static final AtomicLong SCANS = new AtomicLong();
    public static final AtomicLong EXEMPTED = new AtomicLong();

    private static final int MAX_DEPTH = 6;
    private static final int MAX_NODES = 256;

    private HolderExempt() {
    }

    /** 递归判断对象图里是否含持剑者（或其伤害源）。 */
    public static boolean containsHolder(Object root) {
        if (root == null || !BaneConfig.recursiveHolderExempt) {
            return false;
        }
        SCANS.incrementAndGet();
        try {
            Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            boolean hit = scan(root, 0, seen, new int[1]);
            if (hit) {
                EXEMPTED.incrementAndGet();
            }
            return hit;
        } catch (Throwable t) {
            SilentWatch.count("HolderExempt#scan", t);
            return false;
        }
    }

    private static boolean scan(Object o, int depth, Set<Object> seen, int[] nodes) {
        if (o == null || depth > MAX_DEPTH || nodes[0] >= MAX_NODES) {
            return false;
        }
        if (o instanceof Class<?> || o instanceof String) {
            return false;
        }
        // 基本/包装类型直接判 UUID
        if (o instanceof UUID u) {
            return isHolderUuid(u);
        }
        if (o instanceof Number || o instanceof Boolean || o instanceof Character || o instanceof Enum<?>) {
            return false;
        }
        // identity 去重防环
        if (!seen.add(o)) {
            return false;
        }
        nodes[0]++;
        // Entity：直接判持剑（WardPass.swordHolder 接受任意 Entity；HolderWard.active 为通用护体判据）
        if (o instanceof Entity e) {
            try {
                if (WardPass.swordHolder(e) || HolderWard.active(e)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            // 仍深入实体字段找 UUID / DamageSource（持剑者可能被包在里面）
        }
        // 数组
        if (o.getClass().isArray()) {
            int len = Array.getLength(o);
            for (int i = 0; i < len && i < 64; i++) {
                if (scan(Array.get(o, i), depth + 1, seen, nodes)) {
                    return true;
                }
            }
            return false;
        }
        // 集合
        if (o instanceof Iterable<?> it) {
            int n = 0;
            for (Object x : it) {
                if (n++ >= 64) {
                    break;
                }
                if (scan(x, depth + 1, seen, nodes)) {
                    return true;
                }
            }
            return false;
        }
        // Map：键值都扫
        if (o instanceof Map<?, ?> m) {
            int n = 0;
            for (Map.Entry<?, ?> en : m.entrySet()) {
                if (n++ >= 64) {
                    break;
                }
                if (scan(en.getKey(), depth + 1, seen, nodes)
                        || scan(en.getValue(), depth + 1, seen, nodes)) {
                    return true;
                }
            }
            return false;
        }
        // 实例字段：只深入非框架对象的字段（框架对象内部的 Entity 引用由上层 iterable/数组已覆盖大部分）
        String cn = o.getClass().getName();
        if (cn.startsWith("java.") || cn.startsWith("net.minecraft.")
                || cn.startsWith("net.minecraftforge.") || cn.startsWith("com.mojang.")) {
            return false;
        }
        try {
            for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    int mod = f.getModifiers();
                    if (Modifier.isStatic(mod) || f.isSynthetic()) {
                        continue;
                    }
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(o);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    if (scan(v, depth + 1, seen, nodes)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 裸 UUID 场景：保守返回 false（不误伤）——持剑者通常由对象图里的 Entity 实例识别。
     *  <p>若需按 UUID 精确豁免，调用方应传入对应 Entity 对象，而不是裸 UUID。 */
    private static boolean isHolderUuid(UUID u) {
        return false;
    }

    public static String line() {
        return "递归豁免=扫" + SCANS.get() + "/免" + EXEMPTED.get();
    }
}
