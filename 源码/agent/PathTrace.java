package com.terminalbane.agent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修294 · 分级留痕】agent 侧关键路径异常露头。
 * <p>
 * 原则与 mod 侧 {@code com.terminalbane.core.PathTrace} 一致：
 * 防御段/探针保持静默（不能被一个探针异常掀翻），但**主入口**（premain）、**transformer**、
 * **运行期看门狗**这类关键路径必须留痕 —— 首次必打，之后同一处每 30 秒最多一条（带累计次数）。
 * 这是修282「K 键被饿死」教训的通用化：**静默吞异常 = 排障盲区**。
 */
public final class PathTrace {

    /** where → [累计次数, 上次打印时间(ms)]。 */
    private static final Map<String, long[]> STAT = new ConcurrentHashMap<>();

    public static void fail(String where, Throwable t) {
        try {
            long now = TrustedClock.monoMillis();
            long[] s = STAT.computeIfAbsent(where == null ? "?" : where, k -> new long[]{0L, 0L});
            s[0]++;
            if (s[0] == 1L || now - s[1] >= 30000L) {
                s[1] = now;
                AgentLog.warn("[路径留痕] " + where + " 抛出异常（累计 " + s[0] + " 次，每 30 秒最多一条）：" + t);
            }
        } catch (Throwable ignored) {
        }
    }

    public static String stats() {
        try {
            StringBuilder sb = new StringBuilder("路径留痕[");
            for (Map.Entry<String, long[]> e : STAT.entrySet()) {
                sb.append(e.getKey()).append('=').append(e.getValue()[0]).append(' ');
            }
            return sb.append(']').toString();
        } catch (Throwable t) {
            return "路径留痕[?]";
        }
    }

    private PathTrace() {
    }
}