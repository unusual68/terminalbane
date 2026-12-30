package com.terminalbane.core;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 【修759】一键取证包：把"这一局到底发生了什么"需要的文件压成一个 zip。
 *
 * <p>内容：agent.log 尾 2MB、动作台账尾 1MB、嫌疑板尾 512KB、装机 md5、桥配置（**token 脱敏**）、
 * crash-capture 最近 3 个、以及 mod/agent jar 的 md5 与大小。
 *
 * <p>为什么必须脱敏 token：这个包是要拿出去看的（贴群/发人），token 等于遥控钥匙。
 */
public final class BaneForensics {

    public static final String ROOT = "/storage/emulated/0/FCL";
    public static final String MOD_JAR =
            "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar";

    private static final long TAIL_LOG = 2L * 1024 * 1024;
    private static final long TAIL_LEDGER = 1024L * 1024;
    private static final long TAIL_SUSPECT = 512L * 1024;

    private BaneForensics() {
    }

    /** 结果。 */
    public static final class Result {
        public final boolean ok;
        public final String path;
        public final long size;
        public final int entries;
        public final String err;

        Result(boolean ok, String path, long size, int entries, String err) {
            this.ok = ok;
            this.path = path;
            this.size = size;
            this.entries = entries;
            this.err = err;
        }

        public String toJson() {
            return "{\"ok\":" + ok + ",\"path\":\"" + BaneBridgeCore.jsonEscape(path)
                    + "\",\"size\":" + size + ",\"entries\":" + entries
                    + (err == null ? "" : ",\"err\":\"" + BaneBridgeCore.jsonEscape(err) + "\"") + "}";
        }
    }

    /** 打包到 {@code /storage/emulated/0/FCL/terminalbane-forensics-<时间戳>.zip}。 */
    public static Result pack(String tag) {
        return pack(new File(ROOT), tag);
    }

    /** 可注入根目录的版本（离线测试用；线上仍是 ROOT）。 */
    public static Result pack(File root, String tag) {
        String stamp = String.valueOf(System.currentTimeMillis());
        File dir = root != null ? root : new File(ROOT);
        File out = new File(dir, "terminalbane-forensics-" + stamp + ".zip");
        ZipOutputStream zos = null;
        int n = 0;
        try {
            if (!dir.isDirectory()) {
                return new Result(false, "", 0, 0, "FCL 目录不存在");
            }
            zos = new ZipOutputStream(new FileOutputStream(out));
            n += entry(zos, "meta.txt", meta(tag));
            n += tailEntry(zos, "agent.log.tail", new File(dir, "terminalbane-agent.log"), TAIL_LOG);
            n += tailEntry(zos, "actions.log.tail", new File(dir, "terminalbane-actions.log"), TAIL_LEDGER);
            n += tailEntry(zos, "suspects.tail", new File(dir, "terminalbane-suspects.txt"), TAIL_SUSPECT);
            n += textEntry(zos, "bridge.properties.redacted",
                    redact(readText(new File(dir, "terminalbane-bridge.properties"), 64 * 1024)));
            n += recentCrash(zos, new File(dir, "crash-capture"), 3);
            zos.finish();
            zos.close();
            zos = null;
            return new Result(true, out.getAbsolutePath(), out.length(), n, null);
        } catch (Throwable t) {
            return new Result(false, out.getAbsolutePath(), out.length(), n, String.valueOf(t));
        } finally {
            if (zos != null) {
                try {
                    zos.close();
                } catch (Throwable ignored) {
                    /* 允许：关闭失败不影响已写出的部分 */
                }
            }
        }
    }

    static String meta(String tag) {
        StringBuilder sb = new StringBuilder();
        sb.append("# TerminalBane 取证包\n");
        sb.append("time=").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date())).append('\n');
        sb.append("tag=").append(tag == null ? "" : tag).append('\n');
        sb.append("mod=").append(md5(MOD_JAR)).append(" size=").append(size(MOD_JAR)).append('\n');
        sb.append("agent=").append(md5(ROOT + "/terminalbane-agent.jar"))
                .append(" size=").append(size(ROOT + "/terminalbane-agent.jar")).append('\n');
        sb.append("bridge=").append(BaneBridge.line()).append('\n');
        sb.append("java=").append(System.getProperty("java.version")).append('\n');
        sb.append("os=").append(System.getProperty("os.name")).append(' ')
                .append(System.getProperty("os.version")).append('\n');
        sb.append("memUsedMb=").append(memUsedMb()).append('\n');
        return sb.toString();
    }

    /** token 行脱敏（保留键名，值换成 ***）。 */
    static String redact(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.startsWith("token=")) {
                sb.append("token=***\n");
            } else {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    static int tailEntry(ZipOutputStream zos, String name, File f, long max) throws Exception {
        if (f == null || !f.isFile()) {
            return 0;
        }
        byte[] data = tail(f, max);
        zos.putNextEntry(new ZipEntry(name));
        zos.write(("== " + f.getAbsolutePath() + " (" + f.length() + " B, 取尾 "
                + data.length + " B) ==\n").getBytes("UTF-8"));
        zos.write(data);
        zos.closeEntry();
        return 1;
    }

    static int textEntry(ZipOutputStream zos, String name, String text) throws Exception {
        if (text == null || text.length() == 0) {
            return 0;
        }
        zos.putNextEntry(new ZipEntry(name));
        zos.write(text.getBytes("UTF-8"));
        zos.closeEntry();
        return 1;
    }

    static int entry(ZipOutputStream zos, String name, String text) throws Exception {
        return textEntry(zos, name, text);
    }

    static int recentCrash(ZipOutputStream zos, File dir, int max) throws Exception {
        if (dir == null || !dir.isDirectory()) {
            return 0;
        }
        File[] fs = dir.listFiles();
        if (fs == null) {
            return 0;
        }
        List<File> keep = new ArrayList<File>();
        for (File f : fs) {
            if (f.isFile() && f.length() > 0) {
                keep.add(f);
            }
        }
        Collections2.sortByMtimeDesc(keep);
        int n = 0;
        for (File f : keep) {
            if (n >= max) {
                break;
            }
            n += tailEntry(zos, "crash/" + f.getName(), f, 512 * 1024);
        }
        return n;
    }

    static long size(String path) {
        try {
            File f = new File(path);
            return f.isFile() ? f.length() : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    static String md5(String path) {
        FileInputStream in = null;
        try {
            File f = new File(path);
            if (!f.isFile()) {
                return "----";
            }
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            in = new FileInputStream(f);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder(32);
            for (byte x : d) {
                String h = Integer.toHexString(x & 0xFF);
                if (h.length() == 1) {
                    sb.append('0');
                }
                sb.append(h);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "----";
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
                /* 允许：取证包是旁路功能，单个文件读不到不阻断整体 */
            }
        }
    }

    static long memUsedMb() {
        try {
            Runtime r = Runtime.getRuntime();
            return (r.totalMemory() - r.freeMemory()) / (1024 * 1024);
        } catch (Throwable t) {
            return -1;
        }
    }

    static byte[] tail(File f, long max) throws Exception {
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            long start = Math.max(0, len - max);
            raf.seek(start);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = raf.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            try {
                if (raf != null) {
                    raf.close();
                }
            } catch (Throwable ignored) {
                /* 允许：取证包是旁路功能，单个文件读不到不阻断整体 */
            }
        }
    }

    static String readText(File f, long max) {
        if (f == null || !f.isFile()) {
            return "";
        }
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null && sb.length() < max) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
                /* 允许：取证包是旁路功能，单个文件读不到不阻断整体 */
            }
        }
    }

    /** 小工具：按 mtime 倒序（避免依赖 Comparator 的 lambda，保持 --release 8）。 */
    static final class Collections2 {
        static void sortByMtimeDesc(List<File> list) {
            java.util.Collections.sort(list, new java.util.Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    long x = a.lastModified();
                    long y = b.lastModified();
                    return x == y ? 0 : (x < y ? 1 : -1);
                }
            });
        }
    }
}
