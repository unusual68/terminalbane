package com.terminalbane.core;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修737 · 通用做法：TTL 名册】UUID + tick 的到期表（纯逻辑、无 MC 依赖，可离线测）。
 *
 * <p>用途：假死读数（{@link FakeDeathRead}）与选择器隐形（{@link SelectorHide}）都只需要
 * "某目标在接下来 N tick 内处于某状态"，用同一份实现避免两套计时/清理各写一遍。
 *
 * <p>纪律：
 * <ul>
 *   <li>读路径必须是**空表快速返回**（getHealth 每帧都会被调，不能有额外分配）；</li>
 *   <li>过期条目在读写时就地摘除，表超上限时整体清（宁可漏一次，不背无限内存）；</li>
 *   <li>不持有 Entity 引用（只存 UUID），不会吊住实体。</li>
 * </ul>
 */
public final class TtlRegistry {

    private final com.terminalbane.core.CanonicalMap<Long> until = new com.terminalbane.core.CanonicalMap<Long>();
    private final int max;

    public TtlRegistry(int max) {
        this.max = max > 0 ? max : 1024;
    }

    /** 标记：{@code now} 是当前 tick，{@code ttl} 是持续 tick 数。 */
    public void mark(UUID id, long now, int ttl) {
        if (id == null || ttl <= 0) {
            return;
        }
        if (until.size() > max) {
            until.clear();
        }
        until.put(id, Long.valueOf(now + ttl));
    }

    /** 是否仍在窗口内（顺带惰性清理过期条目）。 */
    public boolean reads(UUID id, long now) {
        if (id == null || until.isEmpty()) {
            return false;
        }
        Long u = until.get(id);
        if (u == null) {
            return false;
        }
        if (now > u.longValue()) {
            until.remove(id);
            return false;
        }
        return true;
    }

    public int size() {
        return until.size();
    }

    public void clear() {
        until.clear();
    }
}
