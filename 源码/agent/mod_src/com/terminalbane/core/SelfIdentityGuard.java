package com.terminalbane.core;

import java.lang.ref.WeakReference;
import java.util.Map;

/**
 * 【修932】**我方对象身份自检**（防对手用"孪生替换/klass 替换"反过来打我们）。
 *
 * <p>攻击侧我们已经能用 klass 替换把目标变成哑类；同理，对手也能把我们自己的对象
 * （假人、剑灵、召唤物、账本引用）的 klass 换掉，让我们的判据读到假类。
 * 现有防御只覆盖**玩家实体**（{@code EntityIdentityGuard}/{@code PlayerAnchor}），
 * 这里补上"我方任意关键对象"的指纹校验。
 *
 * <p>做法：
 * <ul>
 *   <li>{@link #watch(Object, String)} 记下"期望类 + 弱引用"（≤{@value #MAX} 条，不拖内存）；</li>
 *   <li>{@link #tick()}（由 EntityPurge 每 10 秒驱动）校验实际类；不一致 ⇒ 报警 + 尝试 `KlassPtr.swap` 换回；</li>
 *   <li>对象已被 GC ⇒ 自动摘除。</li>
 * </ul>
 */
public final class SelfIdentityGuard {

    private static final int MAX = 128;
    private static final Map<Integer, Entry> WATCHED =
            new java.util.concurrent.ConcurrentHashMap<Integer, Entry>();
    private static final java.util.concurrent.atomic.AtomicLong CHECKS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SWAPPED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong RESTORED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private static final class Entry {
        final WeakReference<Object> ref;
        final Class<?> expected;
        final String tag;

        Entry(Object o, Class<?> expected, String tag) {
            this.ref = new WeakReference<Object>(o);
            this.expected = expected;
            this.tag = tag;
        }
    }

    private SelfIdentityGuard() {
    }

    /** 登记一个要保护的我方对象。 */
    public static void watch(Object o, String tag) {
        try {
            if (o == null) {
                return;
            }
            if (WATCHED.size() >= MAX) {
                WATCHED.clear();
            }
            WATCHED.put(Integer.valueOf(System.identityHashCode(o)),
                    new Entry(o, o.getClass(), tag == null ? "?" : tag));
        } catch (Throwable t) {
            SilentWatch.note("SelfIdentityGuard.watch", t);
        }
    }

    /** 周期校验（EntityPurge 每 10 秒调一次）。 */
    public static void tick() {
        try {
            if (WATCHED.isEmpty()) {
                return;
            }
            for (Map.Entry<Integer, Entry> en : WATCHED.entrySet()) {
                Entry e = en.getValue();
                Object o = e.ref.get();
                if (o == null) {
                    WATCHED.remove(en.getKey());
                    continue;
                }
                CHECKS.incrementAndGet();
                Class<?> now = o.getClass();
                if (now == e.expected) {
                    continue;
                }
                SWAPPED.incrementAndGet();
                last = e.tag + "：" + e.expected.getSimpleName() + "→" + now.getSimpleName();
                boolean fixed = false;
                try {
                    fixed = KlassPtr.swapRestore(o, e.expected) && o.getClass() == e.expected;
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                if (fixed) {
                    RESTORED.incrementAndGet();
                }
                GuardEvents.reportThrottled("selfId:" + e.tag + en.getKey(),
                        "[修932 我方身份自检] " + last + (fixed ? " ⇒ 已换回原类" : " ⇒ 换回失败（对象已弃用）"));
                try {
                    ActionLedger.cause("修932 我方身份自检", e.tag, last);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SelfIdentityGuard.tick", t);
        }
    }

    public static String line() {
        return "我方身份=在册" + WATCHED.size() + "/被换" + SWAPPED.get()
                + "/已换回" + RESTORED.get() + "（末次 " + last + "）";
    }
}
