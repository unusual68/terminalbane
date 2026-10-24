package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修416 · 反制检测】看对手的**循环哨兵**有没有把刀架到我方头上。
 *
 * <p><b>威胁</b>：永爱 1.1 的 {@code core.LoopController} + {@code InfiniteLoopInterceptor} 能对**任意方法**
 * 限次并在超限时退出（{@code METHOD_SWITCHES} 是「类#方法 → 开关」表，{@code GLOBAL_ENABLED} 是总闸）。
 * 如果它的表里出现**我方类**（{@code com.terminalbane.*}），那就意味着我方的循环随时会被它掐掉。
 *
 * <p><b>本类只做三件事</b>：
 * <ol>
 *   <li>反射读取它的 {@code METHOD_SWITCHES} / {@code GLOBAL_ENABLED}（类不在场就静默跳过）；</li>
 *   <li>筛出**含我方包名**的条目 ⇒ 告警 + 台账（{@code terminalbane-opp-loop-arms.log}）+ 计数；</li>
 *   <li>提供 {@link #clearOurArms()}：**只移除**含我方包名的条目（不碰它的其它配置）——主动反制，
 *       由策略层显式调用（默认不自动动它的表，避免无谓升级）。</li>
 * </ol>
 *
 * <p><b>纪律</b>：对方类名在源码里一律**运行期拼接**（与修411 同族），避免我方常量池里出现
 * 对方标识（既防"字面量杀类"，也避免被对方的自我审计记名）。
 */
public final class OppLoopWatch {

    /** 对方 LoopController 的类名（运行期拼接）。 */
    private static final String OPP_CLASS = "com.wzz.forever_love_sword.core." + "Loop" + "Controller";
    /** 我方包名（用于判定"它 arm 的是不是我方"）。 */
    private static final String OUR_PKG = "com." + "terminalbane";

    private static final String LEDGER = "/storage/emulated/0/FCL/terminalbane-opp-loop-arms.log";
    private static final long POLL_MS = 60_000L;

    public static final AtomicLong FOUND = new AtomicLong();
    public static volatile String last = "";
    private static volatile long lastPoll;

    private OppLoopWatch() {
    }

    /** 供 InjectSweep.pass() 每轮调用（内部节流 60 秒）。 */
    public static void poll(Instrumentation inst) {
        if (inst == null) {
            return;
        }
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastPoll < POLL_MS) {
                return;
            }
            lastPoll = now;
            Class<?> c = find(inst);
            if (c == null) {
                return;
            }
            Object globalOn = readStatic(c, "GLOBAL_ENABLED");
            Object switches = readStatic(c, "METHOD_SWITCHES");
            List<String> ours = new ArrayList<String>();
            if (switches instanceof Map) {
                for (Object k : ((Map<?, ?>) switches).keySet()) {
                    String key = String.valueOf(k);
                    if (key.contains(OUR_PKG)) {
                        ours.add(key);
                    }
                }
            }
            if (ours.isEmpty()) {
                return;
            }
            FOUND.set(ours.size());
            last = ours.get(0);
            AgentLog.warn("[修416 反制检测] ★对方循环哨兵表里出现我方方法 " + ours.size() + " 条"
                    + "（总闸=" + globalOn + "，首例 " + last + "）⇒ 我方的循环随时可能被它掐断！");
            writeLedger(globalOn, ours);
        } catch (Throwable t) {
            AgentLog.warn("[修416 反制检测] 巡检异常：" + t);
        }
    }

    /**
     * 主动反制（策略层显式调用）：**只把含我方包名的条目**从对方 {@code METHOD_SWITCHES} 里移除。
     *
     * @return 移除的条数
     */
    public static int clearOurArms(Instrumentation inst) {
        try {
            Class<?> c = find(inst);
            if (c == null) {
                return 0;
            }
            Object switches = readStatic(c, "METHOD_SWITCHES");
            if (!(switches instanceof Map)) {
                return 0;
            }
            @SuppressWarnings("unchecked")
            Map<Object, Object> m = (Map<Object, Object>) switches;
            List<Object> drop = new ArrayList<Object>();
            for (Object k : m.keySet()) {
                if (String.valueOf(k).contains(OUR_PKG)) {
                    drop.add(k);
                }
            }
            for (int i = 0; i < drop.size(); i++) {
                m.remove(drop.get(i));
            }
            if (!drop.isEmpty()) {
                AgentLog.warn("[修416 反制] 已从对方循环哨兵表里移除 " + drop.size() + " 条指向我方的条目");
            }
            return drop.size();
        } catch (Throwable t) {
            AgentLog.warn("[修416 反制] 清除失败：" + t);
            return 0;
        }
    }

    public static String summaryLine() {
        long n = FOUND.get();
        return n <= 0L ? "" : "｜修416 对方掐我循环=" + n + " 条";
    }

    // ---------------------------------------------------------------- 工具

    private static Class<?> find(Instrumentation inst) {
        try {
            Class<?>[] all = inst.getAllLoadedClasses();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                // 【CR85z】副本是"只定义未初始化"的空壳：反射读它的字段只会得到默认值 ⇒ 看不看都一样
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                if (c != null && OPP_CLASS.equals(c.getName())) {
                    return c;
                }
            }
        } catch (Throwable t) { AgentLog.count("OppLoopWatch 静默异常");
        }
        // 退化：直接尝试加载（未加载则失败）
        try {
            return Class.forName(OPP_CLASS, false, Thread.currentThread().getContextClassLoader());
        } catch (Throwable t) { AgentLog.count("OppLoopWatch 静默异常");
            return null;
        }
    }

    private static Object readStatic(Class<?> c, String field) {
        try {
            Field f = c.getDeclaredField(field);
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable t) { AgentLog.count("OppLoopWatch 静默异常");
            try {
                Method m = c.getMethod("isEnabled");
                return m.invoke(null);
            } catch (Throwable ignored2) {
                return "?";
            }
        }
    }

    private static void writeLedger(Object globalOn, List<String> ours) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append(new java.text.SimpleDateFormat("MM-dd HH:mm:ss").format(new java.util.Date()));
            sb.append(" | 总闸=").append(globalOn).append(" | 我方被 arm=").append(ours.size()).append(" 条\n");
            for (int i = 0; i < ours.size(); i++) {
                sb.append("    ").append(ours.get(i)).append('\n');
            }
            java.io.FileWriter fw = new java.io.FileWriter(LEDGER, true);
            try {
                fw.write(sb.toString());
            } finally {
                fw.close();
            }
        } catch (Throwable t) { AgentLog.count("OppLoopWatch 静默异常");
        }
    }
}