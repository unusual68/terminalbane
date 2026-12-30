package com.terminalbane.console;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 极简键值存储（落在 /storage/emulated/0/FCL/tb-console.conf）。
 *
 * <p>不用 SharedPreferences：那玩意要 Context，测试与纯逻辑校验都不方便；
 * 这里保持"一个文件、可肉眼查看、可被 adb 改"。
 *
 * <p>【修1025-APK】P2：
 * <ul>
 *   <li>缓存按"mtime+长度"失效：用户/adb 改完文件不用重启 App 就能读到新值；</li>
 *   <li>写盘改 tmp → fsync → rename：进程被杀不会把整份配置截成半截；</li>
 *   <li>新增 {@link #putAll(Map)}：拖拽结束一次落盘（旧版拖一次写两遍整文件）。</li>
 * </ul>
 */
public final class Store {

    private static final Object LOCK = new Object();
    private static Map<String, String> cache;
    /** 【修1081-低危7】后台线程会更新此戳，volatile 保证 UI 线程读得到。 */
    private static volatile long cacheStamp = -1L;

    private Store() {
    }

    /** 文件戳（mtime ^ length），用来发现外部改动。 */
    private static long stamp(File f) {
        return f.isFile() ? (f.lastModified() & 0x7FFFFFFFFFFFL) ^ (f.length() << 20) : -1L;
    }

    private static Map<String, String> map() {
        synchronized (LOCK) {
            File f = TbPaths.storeFile();
            long st = stamp(f);
            if (cache == null || st != cacheStamp) {
                cache = load(f);
                cacheStamp = st;
            }
            return cache;
        }
    }

    private static Map<String, String> load(File f) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (!f.isFile()) {
            return m;
        }
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                int i = line.indexOf('=');
                if (i <= 0 || line.startsWith("#")) {
                    continue;
                }
                m.put(line.substring(0, i).trim(), line.substring(i + 1).trim());
            }
        } catch (Throwable ignored) {
            /* 允许：读失败当空表，界面回默认值 */
        } finally {
            close(r);
        }
        return m;
    }

    public static String get(String key, String def) {
        String v = map().get(key);
        return (v == null || v.length() == 0) ? def : v;
    }

    public static String get(String key) {
        return get(key, "");
    }

    public static int getInt(String key, int def) {
        try {
            return Integer.parseInt(get(key, String.valueOf(def)).trim());
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static void put(String key, String value) {
        synchronized (LOCK) {
            map().put(key, value == null ? "" : value);
            save();
        }
    }

    public static void putInt(String key, int value) {
        put(key, String.valueOf(value));
    }

    /** 【修1025-APK】批量写：一次落盘（拖拽结束同时存 x/y/size 等多值时用）。 */
    public static void putAll(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            Map<String, String> m = map();
            for (Map.Entry<String, String> e : values.entrySet()) {
                m.put(e.getKey(), e.getValue() == null ? "" : e.getValue());
            }
            save();
        }
    }

    private static void save() {
        // 【修1081-低危7】写盘（含 fsync）挪后台：putAll/put 常在 UI 回调里触发，主线程 fsync 是 ANR 源。
        //   串行单线程保证多次 save 的先后顺序；cacheStamp 更新随之移入后台（已 volatile）。
        final Runnable io = new Runnable() {
            @Override
            public void run() {
                saveNow();
            }
        };
        EXEC.execute(io);
    }

    private static final java.util.concurrent.ExecutorService EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "tb-store");
                    t.setDaemon(true);
                    return t;
                }
            });

    private static void saveNow() {
        File f = TbPaths.storeFile();
        File dir = f.getParentFile();
        FileOutputStream os = null;
        File tmp = new File(f.getAbsolutePath() + ".tmp-tbconsole");
        try {
            if (dir != null && !dir.isDirectory()) {
                dir.mkdirs();
            }
            os = new FileOutputStream(tmp);
            OutputStreamWriter w = new OutputStreamWriter(os, "UTF-8");
            w.write("# TerminalBane Console 本地设置\n");
            for (Map.Entry<String, String> e : map().entrySet()) {
                w.write(e.getKey() + "=" + e.getValue() + "\n");
            }
            w.flush();
            os.getFD().sync();
        } catch (Throwable ignored) {
            /* 允许：写不进就只影响下次启动的默认值 */
        } finally {
            try {
                if (os != null) {
                    os.close();
                }
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
        try {
            if (!tmp.renameTo(f)) {
                // 极少数文件系统不支持 rename 覆盖：退回直接写（至少保证不丢新值）
                FileOutputStream fallback = new FileOutputStream(f);
                try {
                    fallback.write(serialize().getBytes("UTF-8"));
                    fallback.flush();
                } finally {
                    fallback.close();
                }
            }
        } catch (Throwable ignored) {
            /* 允许：配置落盘失败只影响下次启动默认值 */
        }
        cacheStamp = stamp(f);
    }

    private static String serialize() {
        StringBuilder sb = new StringBuilder("# TerminalBane Console 本地设置\n");
        for (Map.Entry<String, String> e : map().entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        return sb.toString();
    }

    static void close(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
    }
}
