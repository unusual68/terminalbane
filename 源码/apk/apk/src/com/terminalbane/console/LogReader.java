package com.terminalbane.console;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/**
 * 日志读取：只取尾部 N 行（agent.log 可以到 1MB+，整读会卡 UI 线程）。
 */
public final class LogReader {

    private LogReader() {
    }

    public static List<String> tail(File f, int maxLines) {
        List<String> out = new ArrayList<String>();
        if (f == null || !f.isFile()) {
            return out;
        }
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            int guess = Math.max(256, maxLines * 160);
            long start = Math.max(0, len - guess);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            String text = new String(buf, "UTF-8");
            if (start > 0) {
                int nl = text.indexOf('\n');
                if (nl >= 0) {
                    text = text.substring(nl + 1);
                }
            }
            String[] lines = text.split("\n");
            int from = Math.max(0, lines.length - maxLines);
            for (int i = from; i < lines.length; i++) {
                String s = lines[i];
                if (s.endsWith("\r")) {
                    s = s.substring(0, s.length() - 1);
                }
                if (s.length() > 0) {
                    out.add(s);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：读不到就返回已读到的部分 */
        } finally {
            try {
                if (raf != null) {
                    raf.close();
                }
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用，读到的部分结果已返回 */
            }
        }
        return out;
    }

    public static List<String> filter(List<String> src, String keyword) {
        List<String> out = new ArrayList<String>();
        if (keyword == null || keyword.length() == 0) {
            return new ArrayList<String>(src);
        }
        String k = keyword.toLowerCase(LocaleHolder.L);
        for (String s : src) {
            if (s.toLowerCase(LocaleHolder.L).indexOf(k) >= 0) {
                out.add(s);
            }
        }
        return out;
    }

    public static int count(List<String> src, String keyword) {
        int n = 0;
        String k = keyword.toLowerCase(LocaleHolder.L);
        for (String s : src) {
            if (s.toLowerCase(LocaleHolder.L).indexOf(k) >= 0) {
                n++;
            }
        }
        return n;
    }

    /** 避免每行都 new Locale。 */
    static final class LocaleHolder {
        static final java.util.Locale L = java.util.Locale.US;
    }

    /** 最近一条包含关键字的行（从尾往前找）。 */
    public static String last(List<String> src, String keyword) {
        String k = keyword.toLowerCase(LocaleHolder.L);
        for (int i = src.size() - 1; i >= 0; i--) {
            String s = src.get(i);
            if (s.toLowerCase(LocaleHolder.L).indexOf(k) >= 0) {
                return s;
            }
        }
        return "";
    }
}
