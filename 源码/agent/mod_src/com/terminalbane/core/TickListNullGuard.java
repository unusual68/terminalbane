package com.terminalbane.core;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * 【修1043】**EntityTickList null 条目护栏**（21:44 崩溃暴露面）。
 *
 * <p>崩溃栈：`ServerLevel.m_184063_`（ticks entities）里 `EntityTickList.forEach` 把 **null 实体**
 * 喂给 tick 消费器 ⇒ NPE，Suspected Mod=全知之刃 `EntityTickListMixin`。发生在我们「全维度清除」5 连发/
 * 深度清理期间 ⇒ 批量摘除会暴露第三方 tick 表里遗留的 null 条目（我们只删键、他们按索引读）。
 *
 * <p>做法：每 tick（{@link #tick(MinecraftServer)}，由 EntityPurge END 开头调用）反射扫
 * `ServerLevel.entityTickList`（含第三方代理/替换表，递归一层）的 Map/Set/Int2ObjectMap，
 * 把 **value==null** 的条目删掉；累计计数并 `[修1043] tick表null清理 N`（≤1/5s 留痕）。
 * O(实体数)，实体 <31 时成本可忽略；拿不到字段/不可写 ⇒ 静默跳过（绝不阻断 tick）。
 */
public final class TickListNullGuard {

    public static final AtomicLong TICKS = new AtomicLong();
    public static final AtomicLong CLEANED = new AtomicLong();
    private static volatile long lastLogMs;
    private static volatile String last = "-";

    // 只缓存字段，不缓存世界、tick 表或其中的 Map；换维度、换表后仍读取当拍实例。
    private static final ClassValue<Field[]> FIELDS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            ArrayList<Field> fields = new ArrayList<>();
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                    try {
                        if (!f.trySetAccessible()) continue;
                        // 标准 ServerLevel 优先读声明为 EntityTickList 的字段，代理仍有运行时类型兜底。
                        if (f.getType().getName().endsWith("EntityTickList")) fields.add(0, f);
                        else fields.add(f);
                    } catch (SecurityException ignored) {
                        // 无权读取的字段不加入巡检计划。
                    }
                }
            }
            return fields.toArray(Field[]::new);
        }
    };

    private TickListNullGuard() {
    }

    /** 每 tick 由 EntityPurge.onServerTick（END）开头调用。 */
    public static void tick(MinecraftServer server) {
        try {
            if (server == null || !server.isSameThread() || server.isStopped()) {
                return;
            }
            TICKS.incrementAndGet();
            int n = 0;
            // HashSet 会隐式遍历 Map 计算 hashCode，甚至调用实体或代理的 equals/hashCode。
            IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<>(8);
            for (ServerLevel lv : server.getAllLevels()) {
                try {
                    Object tick = findTickList(lv);
                    if (tick != null) {
                        visited.clear();
                        n += purgeNulls(tick, 2, visited);
                    }
                } catch (Throwable t) {
                    SilentWatch.note("TickListNullGuard.level", t);
                }
            }
            if (n > 0) {
                CLEANED.addAndGet(n);
                last = "清理=" + n + "/累计=" + CLEANED.get();
                long now = TrustedClock.monoMillis();
                if (now - lastLogMs > 5000L) {
                    lastLogMs = now;
                    GuardEvents.reportThrottled("tickListNull1043",
                            "[修1043] tick表null清理 " + n + "（累计 " + CLEANED.get()
                                    + "；防第三方 EntityTickListMixin 把 null 喂给 tick 消费器 NPE）");
                    ActionLedger.record("修1043 tick表null", last);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("TickListNullGuard.tick", t);
        }
    }

    /** 包装层最多向下两层；容器本身是叶子，不继续反射其 entrySet、键表等内部视图。 */
    private static int purgeNulls(Object o, int depth, IdentityHashMap<Object, Boolean> visited) {
        if (o == null || visited.put(o, Boolean.TRUE) != null) return 0;
        int n = 0;
        try {
            if (o instanceof Map<?, ?> || o instanceof Set<?>) {
                // 第三方容器可能覆写 iterator/remove，不能调用，亦不绕过其封装修改底层表。
                String name = o.getClass().getName();
                if (!name.startsWith("java.") && !name.startsWith("it.unimi.")) return 0;
                if (o instanceof Int2ObjectMap<?> im) {
                    // Int2ObjectMap 同时也是 Map。只走一次 fastIterator，避免每个实体分配一个 Entry。
                    if (im.isEmpty()) return 0;
                    var it = Int2ObjectMaps.fastIterator(im);
                    while (it.hasNext()) {
                        var entry = it.next();
                        if (entry == null || entry.getValue() == null) {
                            it.remove();
                            n++;
                        }
                    }
                } else if (o instanceof Map<?, ?> map) {
                    int before = map.size();
                    map.entrySet().removeIf(en -> en == null || en.getValue() == null);
                    n = before - map.size();
                } else if (o instanceof Set<?> set) {
                    int before = set.size();
                    set.removeIf(v -> v == null);
                    n = before - set.size();
                }
            } else if (depth > 0) {
                for (Field f : FIELDS.get(o.getClass())) {
                    try {
                        n += purgeNulls(f.get(o), depth - 1, visited);
                    } catch (IllegalAccessException ignored) {
                        // 单个字段不可读仍要处理其它表。
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("TickListNullGuard.purge", t);
        }
        return n;
    }

    private static Object findTickList(ServerLevel level) throws IllegalAccessException {
        for (Field f : FIELDS.get(level.getClass())) {
            Object value = f.get(level);
            if (value instanceof net.minecraft.world.level.entity.EntityTickList
                    || (value != null && value.getClass().getName().contains("EntityTickList"))) {
                return value;
            }
        }
        return null;
    }

    public static String line() {
        return "[修1043] tick表null护栏=扫" + TICKS.get() + "/清" + CLEANED.get() + "（" + last + "）";
    }
}
