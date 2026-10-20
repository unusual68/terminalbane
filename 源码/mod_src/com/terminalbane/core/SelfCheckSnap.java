package com.terminalbane.core;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45DQ · 修587】<b>P5：自证行快照对账</b>（防「防线静默变零 / 消失」）。
 *
 * <p>每 300s 采样一次「自证行集合」= ①mod：{@link GuardPulse#lines()}（六行大串）
 * ②agent：读 {@code terminalbane-agent-stats.txt} 的 {@code key=value} 行（renderChain/suspects/ffmForm…）。
 * 写入 {@code FCL/terminalbane-selfcheck-snapshot.txt}（覆盖；旧内容先备份 {@code .prev.txt}）。
 *
 * <p><b>对比规则（上一份 vs 本次）</b>：
 * <ol>
 *   <li><b>面消失</b>：上一份有的键、本次没有（防线/计数面可能被摘）；</li>
 *   <li><b>疑归零</b>：同进程内、同键的值从「含非零」→「全零」（跨进程首采样不做此判，避免新局误报）。</li>
 * </ol>
 * 差异 ⇒ 追加 {@code FCL/terminalbane-selfcheck-diff.txt} ＋台账 {@code [车45DQ 自证快照]}；
 * 自证行 {@code 快照=采N/差M}。开关 {@code true}（默认 true）。
 *
 * <p><b>只提示、不断言</b>：本局确无相关事件时零计数属正常；差异清单供人复核（同类去重、有上限）。
 */
public final class SelfCheckSnap {

    /** 采样次数 / 有差异次数。 */
    public static final AtomicLong SNAPS = new AtomicLong();
    public static final AtomicLong DIFFS = new AtomicLong();

    private static final String SNAP = "/storage/emulated/0/FCL/terminalbane-selfcheck-snapshot.txt";
    private static final String PREV = "/storage/emulated/0/FCL/terminalbane-selfcheck-snapshot.prev.txt";
    private static final String DIFF = "/storage/emulated/0/FCL/terminalbane-selfcheck-diff.txt";
    private static final String AGENT_STATS = "/storage/emulated/0/FCL/terminalbane-agent-stats.txt";
    private static final long PERIOD_MS = 300_000L;

    private static volatile long lastCheck;

    private SelfCheckSnap() {
    }

    /** 自证行片段。 */
    public static String line() {
        return "快照=采" + SNAPS.get() + "/差" + DIFFS.get();
    }

    /** 由 mod 侧 tick 调用（内部 300 秒节流）。 */
    public static void tick() {
        try {
            // 【修626-BW】原为 "if (!<常量>) { … }" 的死块（常量恒真 ⇒ 永不执行），已移除
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < PERIOD_MS) {
                return;
            }
            lastCheck = now;
            String cur = build();
            String prev = read(SNAP);
            SNAPS.incrementAndGet();
            if (prev != null && !prev.trim().isEmpty()) {
                String d = analyze(prev, cur);
                if (d != null && !d.isEmpty()) {
                    DIFFS.incrementAndGet();
                    append(DIFF, System.currentTimeMillis() + " | " + pid() + " | " + d);
                    GuardEvents.reportThrottled("snapdiff587",
                            "[车45DQ 自证快照] 与上一份相异：" + d
                                    + "（只提示不断言：若本局确无相关事件则属正常）");
                }
                write(PREV, prev);
            }
            write(SNAP, cur);
        } catch (Throwable ignored) {
        }
    }

    /** 组本次快照文本：mod 六行 + agent 成绩单键行。 */
    private static String build() {
        StringBuilder sb = new StringBuilder();
        sb.append("# selfcheck-snapshot ts=").append(System.currentTimeMillis())
                .append(" pid=").append(pid()).append('\n');
        try {
            String[] ls = GuardPulse.lines();
            if (ls != null) {
                for (int i = 0; i < ls.length; i++) {
                    sb.append("[MOD] ").append(ls[i] == null ? "" : ls[i]).append('\n');
                }
            }
        } catch (Throwable ignored) {
        }
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(AGENT_STATS), "UTF-8"));
            String ln;
            int n = 0;
            while ((ln = r.readLine()) != null && n < 80) {
                if (ln.isEmpty() || ln.startsWith("#") || ln.indexOf('=') < 0) {
                    continue;
                }
                sb.append("[AGENT] ").append(ln).append('\n');
                n++;
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
            }
        }
        return sb.toString();
    }

    /** 差异分析（去重；只输出简短列表）。 */
    private static String analyze(String prev, String cur) {
        try {
            Map<String, String> pm = parse(prev);
            Map<String, String> cm = parse(cur);
            boolean samePid = pidOf(prev).equals(pidOf(cur));
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (Map.Entry<String, String> e : pm.entrySet()) {
                if (n >= 24) {
                    sb.append("…");
                    break;
                }
                String k = e.getKey();
                String cv = cm.get(k);
                if (cv == null) {
                    sb.append("面消失(").append(k).append(") ");
                    n++;
                    continue;
                }
                if (samePid && nonZero(e.getValue()) && !nonZero(cv)) {
                    sb.append("疑归零(").append(k).append(": ").append(shrink(e.getValue()))
                            .append("→").append(shrink(cv)).append(") ");
                    n++;
                }
            }
            return sb.toString().trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 解析快照文本里的「键=值」（仅 [MOD]/[AGENT] 前缀行；键≤24 字符；同名取首个）。 */
    private static Map<String, String> parse(String text) {
        Map<String, String> m = new HashMap<String, String>();
        try {
            String[] lines = text.split("\n");
            for (int i = 0; i < lines.length; i++) {
                String s = lines[i];
                if (s.startsWith("[MOD]")) {
                    s = s.substring(5);
                } else if (s.startsWith("[AGENT]")) {
                    s = s.substring(7);
                } else {
                    continue;
                }
                String[] tks = s.split("[｜|]+");
                for (int j = 0; j < tks.length; j++) {
                    String tk = tks[j];
                    int eq = tk.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String k = tk.substring(0, eq).trim();
                    if (k.isEmpty() || k.length() > 24 || k.indexOf(' ') >= 0) {
                        continue;
                    }
                    if (!m.containsKey(k)) {
                        m.put(k, tk.substring(eq + 1).trim());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return m;
    }

    /** 值里是否含非零数字（粗判「有活动」）。 */
    private static boolean nonZero(String v) {
        if (v == null) {
            return false;
        }
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c >= '1' && c <= '9') {
                return true;
            }
        }
        return false;
    }

    private static String shrink(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 42 ? s.substring(0, 42) + "…" : s;
    }

    private static String pid() {
        try {
            return java.lang.management.ManagementFactory.getRuntimeMXBean().getName();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String pidOf(String snap) {
        try {
            int i = snap.indexOf("pid=");
            if (i < 0) {
                return "?";
            }
            int j = snap.indexOf('\n', i);
            String s = j > 0 ? snap.substring(i + 4, j) : snap.substring(i + 4);
            return s.trim();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String read(String path) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(path), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String ln;
            while ((ln = r.readLine()) != null && sb.length() < 131072) {
                sb.append(ln).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void write(String path, String text) {
        try {
            FileWriter w = new FileWriter(path);
            try {
                w.write(text);
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void append(String path, String line) {
        try {
            FileWriter w = new FileWriter(path, true);
            try {
                w.write(line + "\n");
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }
}