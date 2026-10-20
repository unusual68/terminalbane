package com.terminalbane.core;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修331-H · 静默异常收敛（可视化优先）】
 *
 * <p>定因：全工程 {@code catch (Throwable ignored) {}} 存量 **1283 处**（TBAgent 82 / Suppressor 77 /
 * EntityPurge 64 / BaneCore 55 / DeepCleanup 50 / BaneGuard 50 / AgentConfig 50 / HookBridge 46 …）。
 * 一次性全改**不可控**（会改变大量防线的失败语义：很多点是「尽力而为，失败就跳过」的刻意设计）。
 * 所以本类先解决**最要命的一半**：让「被吞掉的异常」**可计数、可看见** ——
 *
 * <ul>
 *   <li>关键路径逐步把 {@code catch (Throwable ignored) {}} 换成
 *       {@code catch (Throwable t) { SilentWatch.note("点位名", t); }}（**语义完全不变**：依旧吞掉、依旧继续）；</li>
 *   <li>计数与最近条目经 {@link AgentLedger} 出现在**自检行**与 **K 菜单页 11**
 *       ⇒ {@code >0} 就说明「有链在静默失败」，不必翻日志。</li>
 * </ul>
 *
 * <p>节流：同一「点位名」最多每 5 秒记一次日志（计数照加），避免刷屏。
 */
public final class SilentWatch {

    private static final AtomicLong COUNT = new AtomicLong();
    private static final Map<String, Integer> BY_WHERE = new ConcurrentHashMap<String, Integer>();
    private static final Map<String, Long> LOG_AT = new ConcurrentHashMap<String, Long>();
    private static final List<String> RECENT = new java.util.ArrayList<String>();

    private SilentWatch() {
    }

    /** 记一次「被吞掉的异常」（语义与 catch(Throwable ignored) 完全一致，只是留痕）。 */
    public static void note(String where, Throwable t) {
        try {
            long n = COUNT.incrementAndGet();
            String key = where == null ? "?" : where;
            Integer c = BY_WHERE.get(key);
            BY_WHERE.put(key, c == null ? 1 : c + 1);
            String msg = key + " · " + shortOf(t);
            synchronized (RECENT) {
                RECENT.add(msg);
                while (RECENT.size() > 16) {
                    RECENT.remove(0);
                }
            }
            long now = TrustedClock.monoMillis();
            Long last = LOG_AT.get(key);
            if (last == null || now - last > 5000L) {
                LOG_AT.put(key, now);
                try {
                    org.apache.logging.log4j.LogManager.getLogger("TerminalBane")
                            .debug("[修331 静默异常#" + n + "] " + msg + "（已吞掉，继续）");
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【接手轮 · 2026-10-15】**廉价计数**：只累加计数，不拼字符串、不进最近队列、不打日志。
     *
     * <p>给**逐 tick 的热路径**（Suppressor / EntityPurge 这类）用：那些地方的空 catch 一旦改成
     * {@link #note} 会引入字符串拼接 + 同步队列开销；但"什么都不记"又正是"防线静默失效"的温床。
     * 折中：这里只做两次 ConcurrentHashMap 累加（与 agent 侧 {@code AgentLog.count} 同口径），
     * 计数进 {@link #summary()} / {@link #snapshot()}，需要细节时再用 {@link #note}。
     */
    public static void count(String where) {
        try {
            COUNT.incrementAndGet();
            String key = where == null ? "?" : where;
            Integer c = BY_WHERE.get(key);
            BY_WHERE.put(key, c == null ? 1 : c + 1);
        } catch (Throwable ignored) {
            // 允许：连计数都失败时保持静默（绝不能因为记录把游戏搞崩）
        }
    }

    /** 累计次数。 */
    public static long count() {
        return COUNT.get();
    }

    /** 【修365-W31】点位异常计数快照（供 {@code GuardPulse} 做「同一守卫异常率」增量判定）。 */
    public static Map<String, Integer> snapshot() {
        Map<String, Integer> out = new java.util.HashMap<String, Integer>();
        try {
            out.putAll(BY_WHERE);
        } catch (Throwable t) {
            note("SilentWatch.snapshot", t);
        }
        return out;
    }

    /** 当前异常最多的点位（形如 {@code 点位×次数}；无则空串）。 */
    public static String topTag() {
        try {
            String best = "";
            int bc = 0;
            for (Map.Entry<String, Integer> e : BY_WHERE.entrySet()) {
                Integer v = e.getValue();
                if (v != null && v.intValue() > bc) {
                    bc = v.intValue();
                    best = e.getKey();
                }
            }
            return best.isEmpty() ? "" : best + "×" + bc;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 一行摘要（可视面用）：{@code 静默异常=N（最近：点位 · 异常类）}。 */
    public static String summary() {
        try {
            long n = COUNT.get();
            if (n == 0L) {
                return "静默异常=0";
            }
            String last = "";
            synchronized (RECENT) {
                if (!RECENT.isEmpty()) {
                    last = RECENT.get(RECENT.size() - 1);
                }
            }
            return "静默异常=" + n + "（最近：" + last + "）";
        } catch (Throwable t) {
            return "静默异常=?";
        }
    }

    private static String shortOf(Throwable t) {
        try {
            if (t == null) {
                return "null";
            }
            String m = t.getMessage();
            String cn = t.getClass().getSimpleName();
            if (m == null || m.length() == 0) {
                return cn;
            }
            if (m.length() > 60) {
                m = m.substring(0, 60) + "…";
            }
            return cn + ": " + m;
        } catch (Throwable ignored) {
            return "Throwable";
        }
    }
}