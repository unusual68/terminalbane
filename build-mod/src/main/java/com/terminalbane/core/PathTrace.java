package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修294 · 分级留痕】关键路径异常露头。
 * <p>
 * 审查发现：源码里 {@code catch (Throwable ignored)} 有 1400+ 处 —— 防御段静默是**设计需要**
 * （不能让一个探针异常掀翻主流程），但**关键路径**（tick 主循环、交互入口、清场/守护核心）静默
 * 会制造排障盲区：修282 的「K 键被饿死」就是这类（前面一步抛异常 → K 处理整段失效且无痕）。
 * <p>
 * 分级原则：
 * <ul>
 *   <li><b>防御段/探针</b>：保持静默（不改）；</li>
 *   <li><b>关键路径</b>：换成本类 —— 首次必打一条 error，之后同一处每 30 秒最多一条（带累计次数），
 *       既不刷屏、又留下「哪条路径在抛、抛了多少次」的证据。</li>
 * </ul>
 * 与修282 的 K 键做法（{@code [修282 K键] 打开失败（异常露头）}）同一策略，只是把口径统一到这里。
 */
public final class PathTrace {

    /** where → [累计次数, 上次打印时间(ms)]。 */
    private static final Map<String, long[]> STAT = new ConcurrentHashMap<>();

    /** 关键路径的 catch 里调用：分级留痕（首条必打，之后 30 秒最多一条）。 */
    public static void fail(String where, Throwable t) {
        try {
            long now = TrustedClock.monoMillis();
            long[] s = STAT.computeIfAbsent(where == null ? "?" : where, k -> new long[]{0L, 0L});
            s[0]++;
            if (s[0] == 1L || now - s[1] >= 30000L) {
                s[1] = now;
                TerminalBaneMod.LOGGER.error("[路径留痕] {} 抛出异常（累计 {} 次，每 30 秒最多一条）：{}",
                        where, s[0], String.valueOf(t));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 体检用概览。 */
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