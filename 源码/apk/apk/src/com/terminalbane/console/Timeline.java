package com.terminalbane.console;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 跨源时间线（修789）：把 mod / agent / APK 三份日志按时间合并成一条流。
 *
 * <p>不改任何写入点，只在**读侧**合并——零风险。三份日志的时间格式不一样：
 * <pre>
 *   tb-console.log    11-24 03:39:42.473 [panel] ...
 *   agent.log         [11-24 03:39:42] [INFO] ...
 *   latest_game.log   [03:39:42] [Server thread/INFO]: ...
 * </pre>
 * 统一成 {@code MM-dd HH:mm:ss}（game 日志只有时分秒，补当天日期）。
 */
public final class Timeline {

    /** 一条合并后的记录。 */
    public static final class Entry {
        public long ts;
        public String src = "";
        public String text = "";

        Entry(long ts, String src, String text) {
            this.ts = ts;
            this.src = src;
            this.text = text;
        }
    }

    private static final Pattern P_FULL = Pattern.compile("^(?:\\[)?(\\d{2}-\\d{2}) (\\d{2}:\\d{2}:\\d{2})");
    private static final Pattern P_TIME = Pattern.compile("^(?:\\[)?(\\d{2}:\\d{2}:\\d{2})");

    private Timeline() {
    }

    /**
     * 合并三份日志的尾部。
     *
     * @param perSource 每份取多少行（默认 200）
     * @param max       合并后最多返回多少条
     */
    public static List<Entry> merge(int perSource, int max) {
        List<Entry> all = new ArrayList<Entry>();
        addFrom(all, TbPaths.agentLog(), "A", perSource);
        addFrom(all, TbPaths.gameLog(), "M", perSource);
        addFrom(all, new File(TbPaths.fclRoot(), "tb-console.log"), "C", perSource);
        Collections.sort(all, new java.util.Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return a.ts == b.ts ? 0 : (a.ts < b.ts ? -1 : 1);
            }
        });
        if (all.size() > max) {
            return new ArrayList<Entry>(all.subList(all.size() - max, all.size()));
        }
        return all;
    }

    private static void addFrom(List<Entry> out, File f, String src, int perSource) {
        if (f == null || !f.isFile()) {
            return;
        }
        List<String> lines = LogReader.tail(f, perSource);
        for (String line : lines) {
            long ts = parseTs(line);
            if (ts < 0) {
                continue;
            }
            out.add(new Entry(ts, src, clip(stripTs(line), 160)));
        }
    }

    /** 解析时间戳成可排序的毫秒（无日期时补今天）。 */
    static long parseTs(String line) {
        if (line == null || line.length() < 8) {
            return -1;
        }
        try {
            Matcher m = P_FULL.matcher(line);
            if (m.find()) {
                String md = m.group(1);
                String hms = m.group(2);
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss", java.util.Locale.US);
                String year = new java.text.SimpleDateFormat("yyyy", java.util.Locale.US)
                        .format(new java.util.Date());
                return f.parse(year + "-" + md + " " + hms).getTime();
            }
            Matcher t = P_TIME.matcher(line);
            if (t.find()) {
                String hms = t.group(1);
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss", java.util.Locale.US);
                String day = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                        .format(new java.util.Date());
                return f.parse(day + " " + hms).getTime();
            }
        } catch (Throwable ignored) {
            /* 允许：解析失败的行直接丢弃（时间线只收带时间戳的） */
        }
        return -1;
    }

    static String stripTs(String line) {
        String s = line;
        if (s.startsWith("[")) {
            int close = s.indexOf(']');
            if (close > 0 && close < 24) {
                s = s.substring(close + 1).trim();
            }
        } else {
            int sp = s.indexOf(' ');
            if (sp > 0 && sp < 24) {
                s = s.substring(sp + 1).trim();
            }
        }
        return s;
    }

    static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    /** 渲染成多行文本（来源用 A/M/C 前缀，界面按来源着色）。 */
    public static List<String[]> render(List<Entry> list) {
        List<String[]> out = new ArrayList<String[]>();
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US);
        for (Entry e : list) {
            out.add(new String[]{e.src, f.format(new java.util.Date(e.ts)), e.text});
        }
        return out;
    }

    /** 一句话统计（给界面标题）。 */
    public static String summary(List<Entry> list) {
        int a = 0;
        int m = 0;
        int c = 0;
        for (Entry e : list) {
            if ("A".equals(e.src)) {
                a++;
            } else if ("M".equals(e.src)) {
                m++;
            } else {
                c++;
            }
        }
        return "共 " + list.size() + " 条（A=agent " + a + " / M=mod " + m + " / C=APK " + c + "）";
    }
}
