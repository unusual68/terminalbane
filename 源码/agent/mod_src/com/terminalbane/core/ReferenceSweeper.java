package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Map;

/**
 * 【第32轮修218】**引用面清尾**（攻防推演 v2 第 ④ 条口子的补法·上）。
 * <p>
 * 攻方手法：把目标引用藏在我们**反射扫静态字段够不到**的地方 ——
 * 最典型是 {@code ThreadLocal<Entity>}（引用在 {@code Thread.threadLocals} 的 Map 里，
 * 不在类的静态字段里）⇒ 我们清完静态表，它靠这个引用**再把它重建回来**；
 * 其次还有"集合 / Map 里装着目标"这种一层包装。
 * <p>
 * 反制：清场时（{@link DeepCleanup#onRemoved}）**顺带扫全部线程的 ThreadLocal**，
 * 凡是指向目标（或装着目标的集合 / Map）的条目 → 从 ThreadLocalMap 里移除。
 * <p>
 * 实现说明：{@code ThreadLocalMap.Entry} 继承 {@code WeakReference<ThreadLocal>}
 * ⇒ key（ThreadLocal 本体）= {@code WeakReference.get(entry)}，value = 字段 {@code value}。
 * 全程反射、异常吞掉、有上限（防卡顿）。
 */
public final class ReferenceSweeper {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger("TerminalBane-RefSweep");

    /** 【第32轮修227】一趟最多检查多少线程（原来是 96 —— 太贵，降到 24）。 */
    private static final int MAX_THREADS = 24;
    /** 【第32轮修227】全局限频：最快 3 秒扫一趟（原来每次清场都扫 = 拉锯时把服务端拖停）。 */
    private static final long GLOBAL_MIN_MS = 3_000L;
    /** 一趟最多移除多少条目。 */
    private static final int MAX_REMOVE = 64;

    private static volatile int totalRemoved = 0;

    private ReferenceSweeper() {
    }

    /** 清场时调用：把"藏在 ThreadLocal 里的目标引用"清掉。 */
    public static void sweep(Entity target) {
        try {
            if (!BaneConfig.refSweep || target == null) {
                return;
            }
            // 【第32轮修227】全局限频：重清场时同一秒可能来很多次，没必要每趟都扫所有线程
            if (!Suppressor.rateLimit("refsweep:global", GLOBAL_MIN_MS)) {
                return;
            }
            // 【第32轮修227】关键性能修复：原来用 Thread.getAllStackTraces() ——
            // 那个 API 会**为每个线程捕获完整调用栈**（线程一多就是灾难，实测能把服务端 tick 拖停十几秒）。
            // 改成 ThreadGroup.enumerate：只拿线程对象，不捕获栈。
            Thread[] threads;
            try {
                ThreadGroup root = Thread.currentThread().getThreadGroup();
                ThreadGroup top = root;
                while (top != null && top.getParent() != null) {
                    top = top.getParent();
                }
                int est = Math.max(16, top.activeCount() + 8);
                Thread[] buf = new Thread[est];
                int n = top.enumerate(buf, true);
                threads = new Thread[n];
                System.arraycopy(buf, 0, threads, 0, n);
            } catch (Throwable t) {
                return;
            }
            int removed = 0;
            int checked = 0;
            for (int i = 0; i < threads.length && checked < MAX_THREADS && removed < MAX_REMOVE; i++) {
                Thread th = threads[i];
                if (th == null) {
                    continue;
                }
                checked++;
                removed += sweepThread(th, target, MAX_REMOVE - removed);
            }
            if (removed > 0) {
                totalRemoved += removed;
                LOG.info("[TerminalBane] 【引用面清尾】已从 ThreadLocal 移除指向目标的引用 ×{}（累计 {}）", removed, totalRemoved);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int sweepThread(Thread th, Entity target, int budget) {
        int removed = 0;
        try {
            for (int pass = 0; pass < 2; pass++) {
                String fieldName = pass == 0 ? "threadLocals" : "inheritableThreadLocals";
                Field f;
                try {
                    f = Thread.class.getDeclaredField(fieldName);
                } catch (Throwable t) {
                    continue;
                }
                f.setAccessible(true);
                Object map = f.get(th);
                if (map == null) {
                    continue;
                }
                Field tableF = map.getClass().getDeclaredField("table");
                tableF.setAccessible(true);
                Object tableObj = tableF.get(map);
                if (!(tableObj instanceof Object[])) {
                    continue;
                }
                Object[] table = (Object[]) tableObj;
                for (int i = 0; i < table.length && removed < budget; i++) {
                    Object entry = table[i];
                    if (entry == null) {
                        continue;
                    }
                    Object value;
                    try {
                        Field vf = entry.getClass().getDeclaredField("value");
                        vf.setAccessible(true);
                        value = vf.get(entry);
                    } catch (Throwable t) {
                        continue;
                    }
                    if (!holds(value, target)) {
                        continue;
                    }
                    Object key = null;
                    try {
                        // Entry extends WeakReference<ThreadLocal> ⇒ get() 就是 key
                        key = ((java.lang.ref.WeakReference<?>) entry).get();
                    } catch (Throwable ignored) {
                    }
                    if (key == null) {
                        continue;
                    }
                    try {
                        java.lang.reflect.Method rm = map.getClass().getDeclaredMethod("remove",
                                java.lang.ThreadLocal.class);
                        rm.setAccessible(true);
                        rm.invoke(map, key);
                    } catch (Throwable t) {
                        try {
                            java.lang.reflect.Method rm2 = map.getClass().getDeclaredMethod("remove", Object.class);
                            rm2.setAccessible(true);
                            rm2.invoke(map, key);
                        } catch (Throwable t2) {
                            continue;
                        }
                    }
                    removed++;
                }
            }
        } catch (Throwable ignored) {
        }
        return removed;
    }

    /** 值是否"指向目标"（本体 / 集合含它 / Map 的键或值含它）。 */
    private static boolean holds(Object value, Entity target) {
        try {
            if (value == null) {
                return false;
            }
            if (value == target) {
                return true;
            }
            if (value instanceof Collection) {
                return ((Collection<?>) value).contains(target);
            }
            if (value instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) value;
                return m.containsKey(target) || m.containsValue(target);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 统计一行。 */
    public static String summaryLine() {
        return "已移除 ThreadLocal 引用×" + totalRemoved;
    }
}