package com.terminalbane.core;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修1017】UUID 集合的规范键包装（语义同 {@link CanonicalMap}）。
 * <p>【修1023】contains/remove 在当前根 miss 时兜底查退役旧根；add 一律落在当前根。
 */
public final class CanonicalSet {

    private final Set<UUID> inner = ConcurrentHashMap.newKeySet();

    public boolean add(UUID k) {
        UUID c = Identity.canonical(k);
        return c != null && inner.add(c);
    }

    public boolean remove(UUID k) {
        UUID c = Identity.canonical(k);
        if (c == null) {
            return false;
        }
        boolean hit = inner.remove(c);
        // 与 CanonicalMap.remove 一致；若刚发生并组，仍以新根重查。
        if (!IdentityGraph.hasRetired(c) && c.equals(Identity.canonical(k))) {
            return hit;
        }
        for (UUID old : Identity.readRoots(k)) {
            if (old != null && !old.equals(c)) {
                hit = inner.remove(old) || hit;
            }
        }
        return hit;
    }

    public boolean contains(UUID k) {
        UUID c = Identity.canonical(k);
        if (c == null) {
            return false;
        }
        if (inner.contains(c)) {
            return true;
        }
        if (!IdentityGraph.hasRetired(c)) {
            return false;   // 【修1023】无常态退根 ⇒ O(1) 返回，不做 DFS/分配
        }
        for (UUID old : Identity.readRoots(k)) {
            if (old != null && !old.equals(c) && inner.contains(old)) {
                return true;
            }
        }
        return false;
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

    public Set<UUID> raw() {
        return inner;
    }
}
