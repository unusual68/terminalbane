package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 【修626-AP · C】**部件图处理**（PartEntity / 乘客 / 载具链）。
 *
 * <p><b>要治的病</b>：多部件生物（末影龙那种 {@code PartEntity}）与"载具/骑乘链"有一个共同点：
 * **我们打死的那个可能只是外壳**（部件或乘客），杀完内核立刻重生 ⇒ 看着"打不死"。
 *
 * <p><b>做法</b>：把一个实体展开成它所在的**部件图**（父部件 ↔ 自身 ↔ 乘客 ↔ 载具 ↔ 根载具），
 * 上限 {@link #MAX} 个实体、深度 {@link #MAX_DEPTH} —— 击杀与摘除时**整图一起处理**。
 */
public final class PartGraph {

    private static final int MAX = 48;   // 【修626-AS · G】32 → 48（部件更多的生物也整图收尾）
    private static final int MAX_DEPTH = 5;   // 【修626-AS · G】4 → 5

    private PartGraph() {
    }

    /** 展开为一个实体图（含自身；按同一性去重、上限封顶）。 */
    public static List<Entity> expand(Entity root) {
        List<Entity> out = new ArrayList<Entity>();
        try {
            if (root == null) {
                return out;
            }
            Map<Entity, Boolean> seen = new IdentityHashMap<Entity, Boolean>();
            List<Entity> queue = new ArrayList<Entity>();
            queue.add(root);
            seen.put(root, Boolean.TRUE);
            out.add(root);
            int depth = 0;
            while (!queue.isEmpty() && out.size() < MAX && depth++ < MAX_DEPTH) {
                List<Entity> next = new ArrayList<Entity>();
                for (Entity e : queue) {
                    if (e == null) {
                        continue;
                    }
                    // 部件 ↔ 本体的父/子
                    try {
                        Entity parent = e.getVehicle();
                        collect(parent, seen, out, next);
                    } catch (Throwable ignored) {
                    }
                    try {
                        for (Entity p : e.getPassengers()) {
                            collect(p, seen, out, next);
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        Entity holder = e.getRootVehicle();
                        if (holder != null && holder != e) {
                            collect(holder, seen, out, next);
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        // PartEntity: getParent() 是 PartEntity 专有 ⇒ 反射取（避免强依赖）
                        Object parent = e.getClass().getMethod("getParent").invoke(e);
                        if (parent instanceof Entity pe) {
                            collect(pe, seen, out, next);
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        Object parts = e.getClass().getMethod("getParts").invoke(e);
                        if (parts instanceof Iterable<?> it) {
                            for (Object o : it) {
                                if (o instanceof Entity pe) {
                                    collect(pe, seen, out, next);
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    if (out.size() >= MAX) {
                        break;
                    }
                }
                queue = next;
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void collect(Entity e, Map<Entity, Boolean> seen, List<Entity> out, List<Entity> next) {
        try {
            if (e == null || out.size() >= MAX || seen.containsKey(e)) {
                return;
            }
            seen.put(e, Boolean.TRUE);
            out.add(e);
            next.add(e);
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要。 */
    public static String line() {
        return "部件图=展开上限" + MAX + "个/深度" + MAX_DEPTH;
    }
}
