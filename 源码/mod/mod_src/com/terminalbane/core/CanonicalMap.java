package com.terminalbane.core;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修1017 · 统一迁移】UUID 键表的**规范键**包装：写/查/删一律先过 {@link Identity#canonical(UUID)}。
 *
 * <p>为什么用包装而不是逐处改调用：本工程有 ~70 个文件、上百个 UUID 键表，逐处改必然漏。
 * 把声明换成 {@code CanonicalMap<V>}，调用点的 {@code get/put/remove/containsKey/computeIfAbsent/
 * entrySet/values/size/clear} 全部保持同名，语义自动变成"同一实体的所有 UUID 都命中同一个键"。
 *
 * <p>【修1023】重根/退根兜底：换 UUID 时 {@link IdentityGraph#alias} 保证旧根不被顶掉；
 * 若极端场景下根仍被合并（两组各自已有历史键），读取侧在当前根 miss 时会再试
 * {@link Identity#readRoots} 给出的退役旧根 —— 保证 union 之后"新/旧 UUID"的 get 都命中历史值。
 * 写入一律落在当前规范根（新键总是可读）；遗留旧根条目只影响 size/遍历口径，不影响命中。
 *
 * <p>线程语义与 {@link ConcurrentHashMap} 一致（内部就是它）；{@code null} 键一律拒绝（返回 null/false）。
 */
public final class CanonicalMap<V> {

    private final ConcurrentHashMap<UUID, V> inner = new ConcurrentHashMap<UUID, V>();

    /** 【修1023】读兜底：当前规范根 → 退役旧根（只在当前根 miss 时走，热路径无额外分配）。 */
    private V read(UUID k) {
        UUID c = Identity.canonical(k);
        if (c == null) {
            return null;
        }
        V v = inner.get(c);
        if (v != null) {
            return v;
        }
        // 【修1023】没有发生过"合并退根"（常态）⇒ 不分配列表/不做 DFS，miss 仍是 O(1)
        if (!IdentityGraph.hasRetired(c)) {
            return null;
        }
        for (UUID old : Identity.readRoots(k)) {
            if (old == null || old.equals(c)) {
                continue;
            }
            V hit = inner.get(old);
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    public V get(UUID k) {
        try {
            return read(k);
        } catch (Throwable t) {
            SilentWatch.note("CanonicalMap.get", t);
            return null;
        }
    }

    public V put(UUID k, V v) {
        UUID c = Identity.canonical(k);
        return c == null ? null : inner.put(c, v);
    }

    public V putIfAbsent(UUID k, V v) {
        UUID c = Identity.canonical(k);
        if (c == null) {
            return null;
        }
        V old = read(k);   // 【修1023】退役旧根上已有值 ⇒ 视为已存在
        return old != null ? old : inner.putIfAbsent(c, v);
    }

    public V remove(UUID k) {
        UUID c = Identity.canonical(k);
        if (c == null) {
            return null;
        }
        V first = inner.remove(c);
        // 【修1219】与 read() 同款短路：绝大多数 key 从未发生合并退根，不必每次删除都做 DFS
        if (!IdentityGraph.hasRetired(c)) {
            return first;
        }
        // 【修1023】退役旧根上的历史条目一并摘掉（否则 remove 后 read 还可能命中旧值）
        for (UUID old : Identity.readRoots(k)) {
            if (old == null || old.equals(c)) {
                continue;
            }
            V hit = inner.remove(old);
            if (first == null) {
                first = hit;
            }
        }
        return first;
    }

    /** 兼容 {@code Map.remove(key, value)} 的调用点。 */
    public boolean remove(UUID k, V v) {
        UUID c = Identity.canonical(k);
        if (c == null) {
            return false;
        }
        boolean hit = inner.remove(c, v);
        // 【修1219】同上：没有退役根就别扫历史键
        if (!IdentityGraph.hasRetired(c)) {
            return hit;
        }
        // 【修1023】历史键也要按值删（调用方用 remove(key,value) 做"仅删自己的条目"）
        for (UUID old : Identity.readRoots(k)) {
            if (old != null && !old.equals(c)) {
                hit = inner.remove(old, v) || hit;
            }
        }
        return hit;
    }

    public boolean containsKey(UUID k) {
        return get(k) != null;
    }

    public V computeIfAbsent(UUID k, java.util.function.Function<? super UUID, ? extends V> f) {
        UUID c = Identity.canonical(k);
        if (c == null) {
            return null;
        }
        V old = read(k);   // 【修1023】退役旧根上已有值 ⇒ 直接返回，不重复计算
        if (old != null) {
            return old;
        }
        return inner.computeIfAbsent(c, f);
    }

    public V getOrDefault(UUID k, V d) {
        V v = get(k);
        return v == null ? d : v;
    }

    public int size() {
        return inner.size();
    }

    public boolean isEmpty() {
        return inner.isEmpty();
    }

    public void clear() {
        inner.clear();
    }

    public Set<UUID> keySet() {
        return inner.keySet();
    }

    public Collection<V> values() {
        return inner.values();
    }

    public Set<Map.Entry<UUID, V>> entrySet() {
        return inner.entrySet();
    }
}
