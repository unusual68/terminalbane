package com.terminalbane.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;

/**
 * 【修818】每局摘要（补"一局结束就什么都不剩"）。
 *
 * <p>事件流是 240 条环形、台账是 8 KB 缓冲——一局打完就没了。本类在服务端启动/停止各打一点，
 * 收局时把关键统计落成 {@code FCL/tb-sessions/<yyyyMMdd-HHmmss>.json}：
 * 时长、事件总数、按 tag 的 top、能力自证、幽灵/停摆/native/阶段。
 */
public final class SessionSummary {

    private static volatile long startMs;
    private static volatile boolean started;

    private SessionSummary() {
    }

    /** 开局。 */
    public static void begin() {
        try {
            startMs = System.currentTimeMillis();
            started = true;
            ActionLedger.record("修818 开局", "session 开始");
        } catch (Throwable t) {
            SilentWatch.note("SessionSummary.begin", t);
        }
    }

    /** 收局：落一份 JSON，返回文件名。 */
    public static String finish() {
        if (!started) {
            return "";
        }
        started = false;
        try {
            long now = System.currentTimeMillis();
            long durSec = Math.max(0, (now - startMs) / 1000L);
            StringBuilder sb = new StringBuilder();
            sb.append("{\n  \"start\": ").append(startMs)
                    .append(",\n  \"end\": ").append(now)
                    .append(",\n  \"durationSec\": ").append(durSec)
                    .append(",\n  \"events\": ").append(EventStream.seq());
            sb.append(",\n  \"byTag\": ");
            try {
                sb.append(EventStream.countByTagJson(12));
            } catch (Throwable t) {
                sb.append("[]");
            }
            sb.append(",\n  \"proof\": \"").append(BaneBridgeCore.jsonEscape(CapabilityProof.line())).append('"');
            sb.append(",\n  \"ghosts\": \"").append(BaneBridgeCore.jsonEscape(HiddenEntityScanner.line())).append('"');
            sb.append(",\n  \"tickStall\": \"").append(BaneBridgeCore.jsonEscape(TickAttributor.line())).append('"');
            sb.append(",\n  \"native\": \"").append(BaneBridgeCore.jsonEscape(NativeWatcher.line())).append('"');
            sb.append(",\n  \"escalation\": \"").append(EscalationLevel.describe()).append('"');
            sb.append("\n}\n");

            File dir = new File("/storage/emulated/0/FCL/tb-sessions");
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return "目录创建失败";
            }
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",
                    java.util.Locale.US);
            File out = new File(dir, f.format(new java.util.Date(startMs)) + ".json");
            FileOutputStream os = null;
            try {
                os = new FileOutputStream(out);
                OutputStreamWriter w = new OutputStreamWriter(os, "UTF-8");
                w.write(sb.toString());
                w.flush();
            } finally {
                if (os != null) {
                    try {
                        os.close();
                    } catch (Throwable ignored) {
                        /* 允许：关闭失败无副作用 */
                    }
                }
            }
            ActionLedger.record("修818 收局", "session 摘要 " + out.getName() + "（" + durSec + "s）");
            return out.getName();
        } catch (Throwable t) {
            SilentWatch.note("SessionSummary.finish", t);
            return "失败：" + t;
        }
    }

    /** 最近 N 份摘要（给 APK）。 */
    public static String listJson(int max) {
        StringBuilder sb = new StringBuilder("[");
        try {
            File dir = new File("/storage/emulated/0/FCL/tb-sessions");
            File[] fs = dir.listFiles();
            if (fs != null) {
                java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        return Long.compare(b.lastModified(), a.lastModified());
                    }
                });
                int n = 0;
                for (File f : fs) {
                    if (n >= max) {
                        break;
                    }
                    if (n > 0) {
                        sb.append(',');
                    }
                    sb.append("{\"name\":\"").append(BaneBridgeCore.jsonEscape(f.getName()))
                            .append("\",\"size\":").append(f.length())
                            .append(",\"mtime\":").append(f.lastModified()).append('}');
                    n++;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SessionSummary.list", t);
        }
        sb.append(']');
        return sb.toString();
    }
}
