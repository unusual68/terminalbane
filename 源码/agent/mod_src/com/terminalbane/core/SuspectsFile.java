package com.terminalbane.core;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45DK · 修582（P1）】<b>嫌疑板（mod 侧写入器）</b>——与 agent 侧 {@code Suspects} 同格式、同文件。
 *
 * <p>为什么分两份代码：mod 与 agent 是两个编译域（mod 编译不了 agent 类），但**同一 JVM**；
 * 两边各自追加同一个文件（`/storage/emulated/0/FCL/terminalbane-suspects.txt`，行格式
 * {@code ts|source|root|detail}），mod 侧「嫌疑」页统一读取。
 *
 * <p>纪律：只记账不自动下刀；同 source+root 60s 去重；256KB 轮转；全部 try/catch。
 */
public final class SuspectsFile {

    /** 嫌疑板文件（与 agent 侧 Suspects.FILE 相同）。 */
    public static final String FILE = "/storage/emulated/0/FCL/terminalbane-suspects.txt";

    private static final ConcurrentHashMap<String, Long> LAST = new ConcurrentHashMap<String, Long>();
    private static final AtomicLong NOTES = new AtomicLong();

    private SuspectsFile() {
    }

    /** 已记录条数。 */
    public static long count() {
        return NOTES.get();
    }

    /** 自证行片段。 */
    public static String line() {
        return "嫌疑板M=" + NOTES.get();
    }

    /** 从斜杠/点号名推「两段根包」（斜杠式）；不合法返回 ""。 */
    public static String rootOf(String name) {
        try {
            if (name == null) {
                return "";
            }
            String s = name.replace('.', '/');
            String[] seg = s.split("/");
            if (seg.length < 2) {
                return "";
            }
            String root = seg[0] + "/" + seg[1] + "/";
            if (root.length() < 8) {
                return "";
            }
            String low = root.toLowerCase(java.util.Locale.ROOT);
            if (low.startsWith("net/minecraft") || low.startsWith("java/") || low.startsWith("javax/")
                    || low.startsWith("jdk/") || low.startsWith("sun/") || low.startsWith("com/mojang")
                    || low.startsWith("org/spongepowered") || low.startsWith("cpw/mods")
                    || low.startsWith("com/terminalbane") || low.startsWith("org/lwjgl")
                    || low.startsWith("it/unimi") || low.startsWith("io/netty")) {
                return "";
            }
            return root;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 记录一条（同 source+root 60s 去重）。 */
    public static void note(String source, String detail, String root) {
        try {
            String src = source == null ? "?" : source;
            String rt = root == null ? "" : root;
            long now = TrustedClock.monoMillis();
            String key = src + "|" + rt;
            Long last = LAST.get(key);
            long win = StealthMode.active() ? 180000L : 60000L; // 【车45EM ·修602】隐忍档：写盘密度 60s→180s
            if (last != null && now - last.longValue() < win) {
                return;
            }
            if (LAST.size() > 256) {
                LAST.clear();
            }
            LAST.put(key, Long.valueOf(now));
            NOTES.incrementAndGet();
            append(now + "|" + src + "|" + rt + "|"
                    + (detail == null ? "" : detail.replace('\n', ' ').replace('|', '/').replace('\r', ' ')));
        } catch (Throwable ignored) {
        }
    }

    private static void append(String line) {
        try {
            java.io.File f = new java.io.File(FILE);
            if (f.length() > 262144L) {
                java.io.File old = new java.io.File(FILE + ".old");
                old.delete();
                f.renameTo(old);
            }
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            try {
                w.write(line + "\n");
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }
}