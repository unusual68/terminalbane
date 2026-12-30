package com.terminalbane.agent;

import java.io.File;
import java.io.FileWriter;

/**
 * 【修994】启动环境指纹（通用做法某内容模组 的 {@code MyCheckB} 环境自检，但只记不判）：
 * JVM 路径/版本、库路径、工作目录、OS/架构、映射条目数，启动时写一行日志 + 一份文件。
 *
 * <p>用途：出"环境被换过/被注入"时，第一现场就在这份指纹里；成本只有一次几毫秒的采集。
 */
public final class BootFingerprint {

    private static final String FILE = "/storage/emulated/0/FCL/terminalbane-boot-fingerprint.txt";
    private static volatile String last = "-";

    private BootFingerprint() {
    }

    /** agent 启动、配置就绪后调一次。 */
    public static void writeOnce() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("java.version=").append(sys("java.version"))
                    .append(" vendor=").append(sys("java.vendor"))
                    .append(" home=").append(sys("java.home"))
                    .append('\n');
            sb.append("os=").append(sys("os.name")).append(' ').append(sys("os.arch"))
                    .append(" user.dir=").append(sys("user.dir")).append('\n');
            sb.append("library.path=").append(sys("java.library.path")).append('\n');
            sb.append("tmpdir=").append(sys("java.io.tmpdir"))
                    .append(" encoding=").append(sys("file.encoding")).append('\n');
            int maps = countMaps();
            sb.append("proc.maps=").append(maps).append(" entries\n");
            sb.append("time=").append(System.currentTimeMillis()).append('\n');
            last = "jvm=" + sys("java.version") + " maps=" + maps;
            AgentLog.info("[修994 环境指纹] " + last + "（完整见 " + FILE + "）");
            try {
                File f = new File(FILE);
                File p = f.getParentFile();
                if (p != null && !p.isDirectory()) {
                    p.mkdirs();
                }
                FileWriter w = new FileWriter(f, false);
                try {
                    w.write("== TerminalBane boot fingerprint ==\n" + sb);
                } finally {
                    w.close();
                }
            } catch (Throwable ignored) {
                /* 允许：写不进去只影响留证 */
            }
        } catch (Throwable t) {
            AgentLog.count("silent:BootFingerprint");
        }
    }

    private static String sys(String k) {
        try {
            String v = System.getProperty(k);
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    private static int countMaps() {
        java.io.BufferedReader r = null;
        try {
            File f = new File("/proc/self/maps");
            if (!f.isFile()) {
                return -1;
            }
            r = new java.io.BufferedReader(new java.io.FileReader(f));
            String ln;
            int n = 0;
            while ((ln = r.readLine()) != null && n < 100000) {
                n++;
            }
            return n;
        } catch (Throwable t) {
            return -1;
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
    }

    public static String line() {
        return "环境指纹=" + last;
    }
}
