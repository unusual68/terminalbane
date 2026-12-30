package com.terminalbane.core;

import java.lang.ref.WeakReference;
import java.util.Map;

/**
 * 【修934】**对象头 mark word 只读检测**（最硬一级里唯一"只读不写"的安全用法）。
 *
 * <p>为什么只读：改 mark word 的风险极高（锁状态/偏向撤销/GC 年龄都靠它），一不小心就崩 JVM。
 * 但**读**它是安全的，而且能发现两类攻击痕迹：
 * <ul>
 *   <li><b>identityHashCode 被换</b>：hash 存在 mark word 里，换了 klass 或对象头就会变；</li>
 *   <li><b>意外加锁</b>：我们从不 `synchronized` 的对象突然出现 monitor（tag bits = 10）⇒ 有人在对它加锁，
 *       常见于对手想阻塞我们的关键路径。</li>
 * </ul>
 *
 * <p>登记对象：护体玩家、我方假人、我方关键单例。每 10 秒校验一次（`EntityPurge` 驱动）。
 */
public final class MarkWordWatch {

    private static final int MAX = 128;

    private static final class Entry {
        final WeakReference<Object> ref;
        final int hash;
        final String tag;

        Entry(Object o, int hash, String tag) {
            this.ref = new WeakReference<Object>(o);
            this.hash = hash;
            this.tag = tag;
        }
    }

    private static final Map<Integer, Entry> WATCHED =
            new java.util.concurrent.ConcurrentHashMap<Integer, Entry>();
    private static final java.util.concurrent.atomic.AtomicLong HASH_HITS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong LOCK_HITS =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";
    /** 【修935】Unsafe.getLong 缓存（旧实现每次校验都 getMethod）。 */
    private static volatile java.lang.reflect.Method GET_LONG;
    private static volatile Object unsafe;
    private static volatile boolean unsafeTried;

    private MarkWordWatch() {
    }

    private static Object unsafe() {
        if (!unsafeTried) {
            unsafeTried = true;
            try {
                Class<?> uc = Class.forName("sun.misc.Unsafe");
                java.lang.reflect.Field f = uc.getDeclaredField("theUnsafe");
                f.setAccessible(true);
                unsafe = f.get(null);
            } catch (Throwable t) {
                SilentWatch.note("MarkWordWatch.unsafe", t);
            }
        }
        return unsafe;
    }

    /** 登记一个对象（记基线 hash）。 */
    public static void watch(Object o, String tag) {
        try {
            if (o == null) {
                return;
            }
            if (WATCHED.size() >= MAX) {
                WATCHED.clear();
            }
            WATCHED.put(Integer.valueOf(System.identityHashCode(o)),
                    new Entry(o, System.identityHashCode(o), tag == null ? "?" : tag));
        } catch (Throwable t) {
            SilentWatch.note("MarkWordWatch.watch", t);
        }
    }

    /** 周期校验（只读）。 */
    public static void tick() {
        try {
            if (WATCHED.isEmpty()) {
                return;
            }
            Object u = unsafe();
            for (Map.Entry<Integer, Entry> en : WATCHED.entrySet()) {
                Entry e = en.getValue();
                Object o = e.ref.get();
                if (o == null) {
                    WATCHED.remove(en.getKey());
                    continue;
                }
                // ① hash 变了 ⇒ mark word 被动过（或对象被替换）
                int now = System.identityHashCode(o);
                if (now != e.hash) {
                    HASH_HITS.incrementAndGet();
                    last = e.tag + "：hash " + Integer.toHexString(e.hash) + "→" + Integer.toHexString(now);
                    GuardEvents.reportThrottled("markHash:" + e.tag + en.getKey(),
                            "[修934 markword 检测] " + last + " ⇒ 对象头被改写（或对象被替换）");
                    continue;
                }
                // ② 意外 monitor（tag bits = 10 或 00 且 lock word 非 0）
                if (u != null) {
                    try {
                        if (GET_LONG == null) {
                            GET_LONG = u.getClass().getMethod("getLong", Object.class, long.class);
                        }
                        long mw = ((Number) GET_LONG.invoke(u, o, Long.valueOf(0L))).longValue();
                        // 【修935】只认"monitor 标记"：tag bits = 10。
                        //   旧判据里的 `tag == 0 && ... && (mw & 0x2) != 0` 自相矛盾（既 0 又 2），
                        //   而且会把"未加锁但带 mark word 哈希"的正常对象误报。
                        int tag = (int) (mw & 0x3L);
                        if (tag == 2) {
                            LOCK_HITS.incrementAndGet();
                            last = e.tag + "：markword=0x" + Long.toHexString(mw);
                            GuardEvents.reportThrottled("markLock:" + e.tag + en.getKey(),
                                    "[修934 markword 检测] " + last + " ⇒ 该对象被意外加锁（有人在锁我们）");
                        }
                    } catch (Throwable ignored) {
                        /* 读不到就跳过 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("MarkWordWatch.tick", t);
        }
    }

    public static String line() {
        return "markword检测=在册" + WATCHED.size() + "/hash异常" + HASH_HITS.get()
                + "/意外加锁" + LOCK_HITS.get() + "（末次 " + last + "）";
    }
}
