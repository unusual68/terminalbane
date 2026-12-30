package com.terminalbane.core;

import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修806】防清空的集合（学自对手 `PluginDefender` 的"替身容器"思路，但按我方场景简化）。
 *
 * <p>对方那套要 Unsafe 换 map + 三档轮询写回，是因为它的目标是一个**可被替换的字段**。
 * 我方这三个容器是 {@code static final} 引用（替换不了），真实风险只有一个：
 * **别人调 {@code clear()} / 迭代器 {@code remove()} 把内容清空**——
 * 一旦清空，魂绑（`SwordSoulbound`）、持剑宽限（`LAST_SWORD`）、免死宽限（`LAST_HOLD`）
 * 全部瞬间失效，而且不会报错。
 *
 * <p>所以这里只做两件事：
 * <ol>
 *   <li>{@link #clear()} 一律**拒绝**并计数（外部想清，说明不是正常流程）；</li>
 *   <li>迭代器的 {@code remove()} 同样拒绝（绕不过去）。</li>
 * </ol>
 * 正常换局清理走 {@link #reset()}（内部专用，不拦）。
 *
 * <p>别用 {@code Set.of} / {@code newKeySet} 直接赋值：那样 clear 是通的。
 */
public final class GuardedSet<E> extends AbstractSet<E> implements Set<E> {

    private final Set<E> inner = ConcurrentHashMap.newKeySet();
    /** 被拦下的清空次数（诊断用）。 */
    public final AtomicLong BLOCKED_CLEAR = new AtomicLong();

    @Override
    public boolean add(E e) {
        return inner.add(e);
    }

    @Override
    public boolean remove(Object o) {
        return inner.remove(o);
    }

    @Override
    public boolean contains(Object o) {
        return inner.contains(o);
    }

    @Override
    public int size() {
        return inner.size();
    }

    @Override
    public boolean isEmpty() {
        return inner.isEmpty();
    }

    /** 拒绝外部清空（记账）。 */
    @Override
    public void clear() {
        long n = BLOCKED_CLEAR.incrementAndGet();
        if (n <= 3) {
            SilentWatch.count("GuardedSet.clearBlocked");
            ActionLedger.record("修806 拒绝清空", "有代码试图 clear() 受保护集合（第 " + n + " 次）");
        }
    }

    /** 内部专用：换局/重置时真正清空。 */
    public void reset() {
        inner.clear();
    }

    /** 迭代器：`remove()` 拒绝，其余透传。 */
    @Override
    public Iterator<E> iterator() {
        final Iterator<E> it = inner.iterator();
        return new Iterator<E>() {
            @Override
            public boolean hasNext() {
                return it.hasNext();
            }

            @Override
            public E next() {
                return it.next();
            }

            @Override
            public void remove() {
                long n = BLOCKED_CLEAR.incrementAndGet();
                if (n <= 3) {
                    ActionLedger.record("修806 拒绝迭代删除", "有代码通过迭代器 remove() 动受保护集合");
                }
            }
        };
    }
}
