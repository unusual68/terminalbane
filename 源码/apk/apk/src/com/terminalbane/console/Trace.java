package com.terminalbane.console;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 极简运行日志。
 *
 * <p>【修1025-APK】P2-5：旧版把"点击了哪条命令/给谁发了什么"整串写进公共存储
 * {@code /sdcard/FCL/tb-console.log}，同机应用可读。现在：
 * <ul>
 *   <li>**完整日志**（含动作/命令细节）写到应用私有目录 {@code getFilesDir()/tb-console.log}
 *       （TbApp.onCreate 里 {@link #setPrivateDir(File)}；其他应用不可读）；</li>
 *   <li>公共日志保留运行骨架（启动/服务/异常），动作类 tag 的细节替换为"(细节见私有日志)"。</li>
 * </ul>
 * 这样"发到 Download 的 tb-console.log 仍能排障"，但操作历史不再公开。
 */
public final class Trace {

    public static final String PATH = "/storage/emulated/0/FCL/tb-console.log";
    private static final long MAX = 256 * 1024;

    /** 动作/命令类 tag：完整内容只进私有目录。 */
    private static final String[] ACTION_TAGS = {"main", "panel", "tools", "sword", "session"};

    private static volatile File privateDir;

    /** 【修1081-A3】单线程执行器序列化写盘：原来主线程 + 3 worker 并发 open/write/flush/close
     *  同一批文件，256KB 轮转的 read+setLength+write 非原子 ⇒ 丢行/交叉；主线程做 FUSE IO 有 ANR 风险。
     *  daemon：进程退出不被它拖住。 */
    private static final java.util.concurrent.ExecutorService W =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "tb-trace");
                    t.setDaemon(true);
                    return t;
                }
            });

    private Trace() {
    }

    /** TbApp.onCreate 调用：指定私有日志目录（getFilesDir()）。 */
    public static void setPrivateDir(File dir) {
        privateDir = dir;
    }

    /** 私有日志完整路径（可能为 null）。 */
    public static File privateFile() {
        File d = privateDir;
        return d == null ? null : new File(d, "tb-console.log");
    }

    public static void log(String tag, String msg) {
        String m = msg == null ? "" : msg;
        final String t2 = tag;
        final String pub = publicMessage(tag, m);
        final String full = m;
        W.execute(new Runnable() {
            @Override
            public void run() {
                write(PATH, t2, pub);
                write("/storage/emulated/0/Android/data/com.terminalbane.console/files/tb-console.log",
                        t2, pub);
                File p = privateFile();
                if (p != null) {
                    write(p.getAbsolutePath(), t2, full);
                }
            }
        });
    }

    /** 动作细节是否只应写私有日志。 */
    private static boolean isActionTag(String tag) {
        if (tag == null) {
            return false;
        }
        for (String a : ACTION_TAGS) {
            if (tag.equals(a) || tag.startsWith(a + ".")) {
                return true;
            }
        }
        return tag.indexOf("uncaught") >= 0;
    }

    private static String publicMessage(String tag, String msg) {
        if (!isActionTag(tag)) {
            return msg;
        }
        // 公共侧只留"发生了什么"的类别，不留命令/对象细节。
        String cls = msg;
        int cut = Integer.MAX_VALUE;
        int i = msg.indexOf(' ');
        if (i > 0) {
            cut = Math.min(cut, i);
        }
        if (cls.length() > cut) {
            cls = cls.substring(0, cut);
        }
        return cls + "（细节见私有日志）";
    }

    private static void write(String path, String tag, String msg) {
        try {
            File f = new File(path);
            File parent = f.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            if (f.isFile() && f.length() > MAX) {
                // 超限就先截断到后半段（简单轮转，不丢最近内容）
                RandomAccessFile raf = new RandomAccessFile(f, "rw");
                try {
                    long half = f.length() / 2;
                    raf.seek(half);
                    byte[] buf = new byte[(int) (f.length() - half)];
                    raf.readFully(buf);
                    raf.setLength(0);
                    raf.write(buf);
                } finally {
                    raf.close();
                }
            }
            FileOutputStream os = new FileOutputStream(f, true);
            try {
                String ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
                        .format(new Date());
                os.write((ts + " [" + tag + "] " + msg + "\n").getBytes("UTF-8"));
                os.flush();
            } finally {
                os.close();
            }
        } catch (Throwable ignored) {
            /* 允许：诊断日志写不进去不能反过来影响主流程 */
        }
    }

    public static void error(String tag, Throwable t) {
        log(tag, "EX: " + t + (t == null ? "" : "\n    at " + firstFrame(t)));
    }

    private static String firstFrame(Throwable t) {
        StackTraceElement[] st = t.getStackTrace();
        return (st != null && st.length > 0) ? String.valueOf(st[0]) : "?";
    }

    /** 读尾部若干行（给界面显示）；优先私有完整日志，读不到再退回公共脱敏日志。 */
    public static String tail(int lines) {
        File p = privateFile();
        String s = tailFile(p, lines);
        if (s != null) {
            return s;
        }
        s = tailFile(new File(PATH), lines);
        return s == null ? "（还没有 " + PATH + "）" : s;
    }

    private static String tailFile(File f, int lines) {
        if (f == null || !f.isFile()) {
            return null;
        }
        try {
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            try {
                long len = raf.length();
                long start = Math.max(0, len - lines * 200L);
                raf.seek(start);
                byte[] buf = new byte[(int) (len - start)];
                raf.readFully(buf);
                String s = new String(buf, "UTF-8");
                if (start > 0) {
                    int nl = s.indexOf('\n');
                    if (nl >= 0) {
                        s = s.substring(nl + 1);
                    }
                }
                return s;
            } finally {
                raf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }
}
