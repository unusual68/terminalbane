package com.terminalbane.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * 【修402】「全返回」命中台账读取器（mod 侧）—— 给审计页与自检行提供一行摘要。
 *
 * <p>数据源：**agent 写入的台账** {@code /storage/emulated/0/FCL/terminalbane-allreturn-hits.log}
 * （格式 {@code 时间 | 类 | 命中方法数 | 首例方法（档位）}；agent 侧 {@code InjectSweep.noteAllReturn()} 去重后追加）。
 *
 * <p>为什么要用文件桥：命中是 agent（javaagent 侧）发现的，而界面在 mod 侧 ⇒ 拿
 * 「FCL 目录下的台账文件」当共享总线（工程里已有 `terminalbane-agent-stats.txt` 同款先例）。
 *
 * <p>读取策略：**10 秒缓存**（界面每次重建页面都会读一次，不做缓存会在窄屏手机上卡）。
 */
public final class AllReturnLedger {

    /** 台账路径（与 agent 侧一致）。 */
    public static final String PATH = "/storage/emulated/0/FCL/terminalbane-allreturn-hits.log";

    private static volatile long lastReadMs;
    private static volatile int count;
    private static volatile String last = "";
    private static volatile String lastLines = "";

    private AllReturnLedger() {
    }

    /** 读取（带 10 秒缓存）；返回是否成功读到文件。 */
    public static boolean refresh() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastReadMs < 10000L && lastReadMs != 0L) {
                return true;
            }
            lastReadMs = now;
            File f = new File(PATH);
            if (!f.isFile()) {
                count = 0;
                last = "";
                lastLines = "";
                return false;
            }
            int n = 0;
            String lastLine = "";
            StringBuilder tail = new StringBuilder();
            BufferedReader br = new BufferedReader(new FileReader(f));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.trim().isEmpty()) {
                        continue;
                    }
                    n++;
                    lastLine = line;
                    tail.append(line).append('\n');
                    if (tail.length() > 3000) {
                        // 只保留末尾若干行（供页面展示最近几条）
                        int cut = tail.indexOf("\n", tail.length() - 1500);
                        if (cut > 0) {
                            tail.delete(0, cut + 1);
                        }
                    }
                }
            } finally {
                br.close();
            }
            count = n;
            last = lastLine;
            lastLines = tail.toString();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 一行摘要（审计页/自检行用）。 */
    public static String summary() {
        try {
            if (!refresh()) {
                return "全返回命中=无台账（agent 未命中或未加载）";
            }
            if (count == 0) {
                return "全返回命中=0";
            }
            return "★全返回命中=" + count + " 条（最近：" + shorten(last) + "）";
        } catch (Throwable t) {
            return "全返回命中=?";
        }
    }

    /** 最近若干行（页面展示）。 */
    public static java.util.List<String> recentLines(int n) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        try {
            refresh();
            String[] all = lastLines.split("\n");
            int start = Math.max(0, all.length - Math.max(1, n));
            for (int i = start; i < all.length; i++) {
                if (!all[i].isEmpty()) {
                    out.add(all[i]);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String shorten(String s) {
        try {
            if (s == null) {
                return "-";
            }
            return s.length() <= 40 ? s : s.substring(0, 40) + "…";
        } catch (Throwable t) {
            return "-";
        }
    }
}