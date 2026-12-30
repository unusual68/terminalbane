package com.terminalbane.core;

import java.util.List;
import java.util.Map;

/** 统计口径限于映射表回读，不推定事件分发缓存已经同步。 */
final class ListenerUpdate {
    private ListenerUpdate() {}

    @SuppressWarnings("unchecked")
    static boolean commit(Map<?, ?> map, Object key, List<?> previous, List<?> kept) {
        if (previous == null || kept == null || kept.size() >= previous.size()) return false;
        try {
            Map<Object, Object> target = (Map<Object, Object>) map;
            return target.get(key) == previous && target.replace(key, previous, kept) && target.get(key) == kept;
        } catch (RuntimeException unavailable) {
            return false; // 快照、只读表或并发变化：不计成功，不再尝试强写。
        }
    }

    /** 连续相同规模仅作为负载信号，不当作相同对象；四轮后降低全局扫描频率。 */
    static final class Cadence {
        private int last;
        private int repeats;
        long intervalMs() { return repeats >= 4 ? 3000L : 500L; }
        void record(int count) {
            if (count <= 0) { last = 0; repeats = 0; return; }
            repeats = count == last ? Math.min(4, repeats + 1) : 1;
            last = count;
        }
    }
}
