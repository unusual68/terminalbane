package com.terminalbane.agent;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 【修742】封印/来源台账的 TOP-N 格式化（从 {@code BytecodeEditor.SealTrace} 拆出来）。
 *
 * <h2>为什么单独一个类</h2>
 * <ol>
 *   <li><b>单文件规模棘轮</b>（tools/complexity-report.py --check）：BytecodeEditor 只许变小；</li>
 *   <li><b>transform 路径禁止造类</b>：这里用定长数组插入排序，**不 new Comparator**。
 *       2026-11-18 22:02 的加载死锁就是 transform 回调里首次加载匿名 Comparator 触发的
 *       （详见 docs/123-修742-transform期惰性类加载.md）。</li>
 * </ol>
 *
 * <p>行为与旧实现一致：值降序、同值按 key 升序，取前 max 个。
 */
final class TraceTopN {

    private TraceTopN() {
    }

    static void appendRuleMap(StringBuilder sb, String prefix,
                              Map<String, AtomicInteger> rules,
                              Map<String, AtomicInteger> blocked,
                              Map<String, AtomicInteger> allowed,
                              int max) {
        if (rules.isEmpty() || max <= 0) {
            return;
        }
        String[] names = new String[max];
        int[] vals = new int[max];
        int n = fill(names, vals, rules, max);
        sb.append("｜").append(prefix);
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append("，");
            }
            String k = names[i];
            AtomicInteger b = blocked.get(k);
            AtomicInteger al = allowed.get(k);
            sb.append(k).append("×").append(vals[i])
                    .append("(拦").append(b == null ? 0 : b.get())
                    .append("/放").append(al == null ? 0 : al.get()).append(")");
        }
    }

    static void appendMapInline(StringBuilder sb, Map<String, AtomicInteger> map, int max) {
        if (map.isEmpty() || max <= 0) {
            return;
        }
        String[] names = new String[max];
        int[] vals = new int[max];
        int n = fill(names, vals, map, max);
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append("，");
            }
            sb.append(names[i]).append("×").append(vals[i]);
        }
    }

    private static int fill(String[] names, int[] vals, Map<String, AtomicInteger> map, int max) {
        int n = 0;
        for (Map.Entry<String, AtomicInteger> e : map.entrySet()) {
            AtomicInteger a = e.getValue();
            n = insertTop(names, vals, n, max, e.getKey(), a == null ? 0 : a.get());
        }
        return n;
    }

    /** 插入 TOP-N（值降序、同值按 key 升序）；返回更新后的 n。 */
    private static int insertTop(String[] names, int[] vals, int n, int max, String k, int v) {
        int pos = n;
        while (pos > 0 && (vals[pos - 1] < v || (vals[pos - 1] == v && names[pos - 1].compareTo(k) > 0))) {
            pos--;
        }
        if (pos >= max) {
            return n;
        }
        int end = n < max ? n : max - 1;
        for (int i = end; i > pos; i--) {
            names[i] = names[i - 1];
            vals[i] = vals[i - 1];
        }
        names[pos] = k;
        vals[pos] = v;
        return n < max ? n + 1 : n;
    }
}
