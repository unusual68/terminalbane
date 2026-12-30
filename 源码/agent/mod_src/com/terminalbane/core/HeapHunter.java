package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * 【修930】**堆扫描兜底**：从目标实体出发做**限深对象图遍历**，找"没有静态入口、也没有字段名线索"的账本。
 *
 * <p>为什么需要：`ModuleIndex` 只能看到静态成员；`FieldMirrorAdapter` 只能按字段名匹配。
 * 如果对手把血量塞进「实体 → 某个附件对象 → 一个 Map」这种结构里，前两条都摸不到。
 *
 * <p>做法（严格限流，绝不影响 tick）：
 * <ul>
 *   <li>BFS 深度 ≤ {@value #DEPTH}，节点上限 {@value #CAP}，跳过 JDK/我方/原版包；</li>
 *   <li>命中条件：Map/Set/Collection 里出现目标实体、UUID 或 id ⇒ 清零或摘除；</li>
 *   <li>对象自身带 `setHealth(float)` 且 `id()` 与目标一致 ⇒ 写 0；</li>
 *   <li>按目标类节流（10 秒一次），失败静默。</li>
 * </ul>
 */
public final class HeapHunter {

    private static final int DEPTH = 2;
    private static final int CAP = 400;
    private static final long THROTTLE_MS = 10_000L;
    private static final Map<Class<?>, Long> LAST =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, Long>();
    private static final java.util.concurrent.atomic.AtomicLong HIT =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private HeapHunter() {
    }

    /** 兜底：在对象图里找账本并把目标清零/摘掉。 */
    public static boolean hunt(Entity target) {
        try {
            if (target == null || !BaneConfig.heapHunt) {
                return false;
            }
            Class<?> c = target.getClass();
            Long at = LAST.get(c);
            long now = TrustedClock.monoMillis();
            if (at != null && now - at.longValue() < THROTTLE_MS) {
                return false;
            }
            LAST.put(c, Long.valueOf(now));

            UUID id = target.getUUID();
            Integer numId = Integer.valueOf(target.getId());
            IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<Object, Boolean>();
            ArrayDeque<Object[]> queue = new ArrayDeque<Object[]>();
            queue.add(new Object[]{target, Integer.valueOf(0)});
            seen.put(target, Boolean.TRUE);
            int visited = 0;
            boolean fired = false;
            while (!queue.isEmpty() && visited < CAP) {
                Object[] cur = queue.poll();
                Object o = cur[0];
                int d = ((Integer) cur[1]).intValue();
                visited++;
                // ① 容器：包含目标 ⇒ 清零/摘除
                try {
                    if (o instanceof Map<?, ?> rawMap) {
                        @SuppressWarnings("unchecked")
                        Map<Object, Object> m = (Map<Object, Object>) rawMap;
                        for (Object k : new Object[]{target, id, numId, String.valueOf(numId)}) {
                            try {
                                if (!m.containsKey(k)) {
                                    continue;
                                }
                                Object v = m.get(k);
                                if (v instanceof Number) {
                                    // 【修1096】按原类型写零。旧实现把 Float 写成 Double，对手
                                    //   tickDeath 里 (Float) 强转 ⇒ ClassCastException ⇒ 服务端 tick 崩。
                                    Object z = NumZero.zeroLike(v);
                                    if (z != null) {
                                        m.put(k, z);
                                        fired = true;
                                    }
                                } else {
                                    m.remove(k);
                                    fired = true;
                                }
                            } catch (Throwable ignored) {
                                /* 换下一个键 */
                            }
                        }
                    } else if (o instanceof Collection<?> rawCol) {
                        @SuppressWarnings("unchecked")
                        Collection<Object> col = (Collection<Object>) rawCol;
                        try {
                            if (col.remove(target) || col.remove(id) || col.remove(numId)) {
                                fired = true;
                            }
                        } catch (Throwable ignored) {
                            /* 允许 */
                        }
                    }
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                // ② 自身带 setHealth 且 id 匹配 ⇒ 写 0
                if (!fired && o != target) {
                    try {
                        Object oid = o.getClass().getMethod("id").invoke(o);
                        if (id.equals(oid)) {
                            o.getClass().getMethod("setHealth", float.class).invoke(o, Float.valueOf(0.0F));
                            fired = true;
                        }
                    } catch (Throwable ignored) {
                        /* 没有 id/setHealth */
                    }
                }
                if (d >= DEPTH) {
                    continue;
                }
                // ③ 展开字段
                for (Class<?> k = o.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                    String kn = k.getName();
                    // 【修935】跳过 JDK **与原版/Forge**：实体的 `level` 字段会一路走到整个世界
                    //   （chunkSource/entityManager/玩家表），400 节点上限会被瞬间吞掉且毫无意义。
                    if (kn.startsWith("java.") || kn.startsWith("jdk.") || kn.startsWith("sun.")
                            || kn.startsWith("net.minecraft.") || kn.startsWith("net.minecraftforge.")
                            || kn.startsWith("cpw.mods.") || kn.startsWith("com.mojang.")) {
                        break;
                    }
                    Field[] fs;
                    try {
                        fs = k.getDeclaredFields();
                    } catch (Throwable t) {
                        continue;
                    }
                    for (Field f : fs) {
                        try {
                            if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                                continue;
                            }
                            f.setAccessible(true);
                            Object v = f.get(o);
                            if (v == null || seen.containsKey(v)) {
                                continue;
                            }
                            seen.put(v, Boolean.TRUE);
                            queue.add(new Object[]{v, Integer.valueOf(d + 1)});
                        } catch (Throwable ignored) {
                            /* 单个字段失败继续 */
                        }
                    }
                }
            }
            if (fired) {
                HIT.incrementAndGet();
                last = target.getClass().getSimpleName() + "#" + target.getId() + "(visited=" + visited + ")";
                GuardEvents.reportThrottled("heapHunt:" + target.getUUID(),
                        "[修930 堆扫描] 在对象图里找到账本并已清零/摘除｜" + last);
                try {
                    ActionLedger.cause("修930 堆扫描", "对象图命中", last);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                try {
                    // 【修1105】就绪门（修422 纪律补齐）：写血 0 ⇒ die→loot，资源未就绪时只留非致命路径
                    if (target instanceof LivingEntity le && com.terminalbane.core.ReadyGate.lethalOk()) {
                        le.setHealth(0.0F);
                    } else if (target instanceof LivingEntity) {
                        com.terminalbane.core.ReadyGate.noteBlocked();
                    }
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
            return fired;
        } catch (Throwable t) {
            SilentWatch.note("HeapHunter.hunt", t);
            return false;
        }
    }

    public static String line() {
        return "堆扫描=命中" + HIT.get() + "（末次 " + last + "）";
    }
}
