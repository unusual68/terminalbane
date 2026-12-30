package com.terminalbane.core;

import java.util.AbstractMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修806】防清空的映射（同 {@link GuardedSet} 的思路，用于持剑/免死宽限表）。
 *
 * <p>差别：{@code remove(key)} **允许**（玩家退出、单条过期都要用它），
 * 只拦 {@link #clear()} 与迭代器删除——那两种只可能是"有人想一次抹掉全部记忆"。
 */
public final class GuardedMap<K, V> extends AbstractMap<K, V> implements Map<K, V> {

    private final Map<K, V> inner = new ConcurrentHashMap<K, V>();
    public final AtomicLong BLOCKED_CLEAR = new AtomicLong();

    @Override
    public V get(Object k) {
        return inner.get(k);
    }

    @Override
    public V put(K k, V v) {
        return inner.put(k, v);
    }

    @Override
    public V remove(Object k) {
        return inner.remove(k);
    }

    @Override
    public boolean containsKey(Object k) {
        return inner.containsKey(k);
    }

    @Override
    public int size() {
        return inner.size();
    }

    @Override
    public boolean isEmpty() {
        return inner.isEmpty();
    }

    @Override
    public Set<Map.Entry<K, V>> entrySet() {
        return inner.entrySet();
    }

    /** 拒绝外部清空（记账）。 */
    @Override
    public void clear() {
        long n = BLOCKED_CLEAR.incrementAndGet();
        if (n <= 3) {
            SilentWatch.count("GuardedMap.clearBlocked");
            ActionLedger.record("修806 拒绝清空", "有代码试图 clear() 受保护映射（第 " + n + " 次）");
        }
    }

    /** 内部专用：换局时真正清空。 */
    public void reset() {
        inner.clear();
    }

    /** key 集合的删除也要拦（`keySet().clear()` 会绕过 Map.clear）。 */
    @Override
    public Set<K> keySet() {
        final Set<K> ks = inner.keySet();
        return new java.util.AbstractSet<K>() {
            @Override
            public Iterator<K> iterator() {
                final Iterator<K> it = ks.iterator();
                return new Iterator<K>() {
                    @Override
                    public boolean hasNext() {
                        return it.hasNext();
                    }

                    @Override
                    public K next() {
                        return it.next();
                    }

                    @Override
                    public void remove() {
                        BLOCKED_CLEAR.incrementAndGet();
                    }
                };
            }

            @Override
            public int size() {
                return ks.size();
            }

            @Override
            public void clear() {
                GuardedMap.this.clear();
            }
        };
    }
}
