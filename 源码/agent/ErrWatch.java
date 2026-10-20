package com.terminalbane.agent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修223】**错误可见化（agent 侧）** —— 治体检那条"空 catch 太多 ⇒ 失败不可见"。
 * <p>
 * 项目风格是防御式吞异常（{@code catch (Throwable ignored)}），好处是绝不因小失大；
 * 坏处是**分不清"没命中"和"出错了"**（修221 的补课在测试环境显示 0 就踩过这个坑）。
 * <p>
 * 关键路径统一走 {@link #report(String, Throwable)}：按 tag 计数 + 只打一次明细，
 * 之后由 {@link #summaryLine()} 在统计里给出"N 次失败"。自身吞异常，不可能因它出错。
 */
public final class ErrWatch {

    private static final Map<String, int[]> COUNTS = new ConcurrentHashMap<String, int[]>();
    private static final Map<String, Boolean> LOGGED = new ConcurrentHashMap<String, Boolean>();

    private ErrWatch() {
    }

    /** 记一次失败（同 tag 只打一次明细，之后只累计）。 */
    public static void report(String tag, Throwable t) {
        try {
            String key = tag == null ? "?" : tag;
            int[] c = COUNTS.get(key);
            if (c == null) {
                c = new int[]{0};
                COUNTS.put(key, c);
            }
            synchronized (c) {
                c[0]++;
            }
            if (LOGGED.putIfAbsent(key, Boolean.TRUE) == null) {
                AgentLog.info("[诊断] " + key + " 失败（明细只报一次）："
                        + (t == null ? "null" : t.getClass().getName() + "：" + t.getMessage()));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 某 tag 的失败次数。 */
    public static int count(String tag) {
        try {
            int[] c = COUNTS.get(tag);
            return c == null ? 0 : c[0];
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 统计一行（无失败则报"无"）。 */
    public static String summaryLine() {
        try {
            if (COUNTS.isEmpty()) {
                return "无";
            }
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, int[]> en : COUNTS.entrySet()) {
                if (sb.length() > 0) {
                    sb.append("｜");
                }
                sb.append(en.getKey()).append("=").append(en.getValue()[0]);
                if (sb.length() > 160) {
                    break;
                }
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "不可用";
        }
    }
}