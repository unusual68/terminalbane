package com.terminalbane.agent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.FileReader;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修994】模块基线巡检（通用做法某内容模组 的 {@code MyWatcher.getProcessModules()}）：
 * 启动时给 {@code /proc/self/maps} 拍基线，之后每 30 秒 diff；新增映射里"来自下载/临时目录"的
 * 记成可疑并落台账。
 *
 * <p>与对手的区别（刻意不去学的地方）：**只记账，不动手**。他们检测到就 {@code System.exit}，
 * 那是把玩家游戏干掉；我们只留证，动作交给上层闸门。
 *
 * <p>平台：Android/Linux 读 {@code /proc/self/maps}；Windows/macOS 没有这个文件 ⇒ 静默跳过。
 */
public final class ModuleMapWatch {

    private static final String LEDGER = "/storage/emulated/0/FCL/terminalbane-module-watch.log";
    private static final AtomicLong NEW_MODULES = new AtomicLong();
    private static final AtomicLong SUSPECT = new AtomicLong();
    private static volatile Set<String> baseline = null;
    private static volatile Thread worker = null;
    private static volatile String lastLine = "-";

    private ModuleMapWatch() {
    }

    /** agent 启动时调一次（配置 moduleWatch=false 则不启）。 */
    public static void start(AgentConfig cfg) {
        try {
            if (cfg == null || !cfg.moduleWatch) {
                return;
            }
            if (worker != null) {
                return;
            }
            baseline = snapshot();
            if (baseline == null || baseline.isEmpty()) {
                AgentLog.info("[修994 模块映射巡检] /proc/self/maps 不可用 ⇒ 跳过（非 Linux/受限环境）");
                return;
            }
            AgentLog.info("[修994 模块巡检] 基线 " + baseline.size() + " 个映射，每 30 秒 diff 一次（只记账）");
            Thread t = new Thread(ModuleMapWatch::loop, "tb-modulewatch");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            worker = t;
            t.start();
        } catch (Throwable th) {
            AgentLog.count("silent:ModuleMapWatch.start");
        }
    }

    private static void loop() {
        while (true) {
            try {
                Thread.sleep(30000L);
            } catch (InterruptedException ie) {
                return;
            }
            try {
                Set<String> now = snapshot();
                if (now == null) {
                    continue;
                }
                Set<String> base = baseline;
                if (base == null) {
                    baseline = now;
                    continue;
                }
                Set<String> added = new HashSet<String>(now);
                added.removeAll(base);
                if (added.isEmpty()) {
                    continue;
                }
                NEW_MODULES.addAndGet(added.size());
                int bad = 0;
                StringBuilder sb = new StringBuilder();
                for (String p : added) {
                    if (suspicious(p)) {
                        bad++;
                        sb.append(" 可疑=").append(p).append('\n');
                    }
                }
                if (bad > 0) {
                    SUSPECT.addAndGet(bad);
                    lastLine = "新增" + added.size() + "/可疑" + bad;
                    AgentLog.warn("[修994 模块巡检] 新增映射 " + added.size() + " 个，其中可疑 " + bad
                            + " 个（下载/临时目录）｜" + lastLine);
                    write(LEDGER, System.currentTimeMillis() + " 新增=" + added.size()
                            + " 可疑=" + bad + "\n" + sb);
                }
                baseline = now;   // 收编，避免下一轮重复报同一批
            } catch (Throwable t) {
                AgentLog.count("silent:ModuleMapWatch.loop");
            }
        }
    }

    /** 读 /proc/self/maps 的映射路径集合（读不到返回 null）。 */
    private static Set<String> snapshot() {
        File f = new File("/proc/self/maps");
        if (!f.isFile()) {
            return null;
        }
        Set<String> out = new HashSet<String>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader(f));
            String ln;
            int n = 0;
            while ((ln = r.readLine()) != null && n++ < 8000) {
                int sp = ln.lastIndexOf(' ');
                if (sp <= 0 || sp + 1 >= ln.length()) {
                    continue;
                }
                String p = ln.substring(sp + 1).trim();
                if (p.isEmpty() || p.charAt(0) != '/' || p.startsWith("/dev/") || p.startsWith("/memfd")) {
                    continue;
                }
                out.add(p);
            }
            return out;
        } catch (Throwable t) {
            return null;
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

    /** 可疑：来自下载/临时目录，或 .so 落在非系统前缀。 */
    private static boolean suspicious(String path) {
        try {
            String p = path.toLowerCase(Locale.ROOT);
            if (p.contains("/download/") || p.contains("/sdcard/download")
                    || p.contains("/data/local/tmp/") || p.startsWith("/tmp/")) {
                return true;
            }
            if (!p.endsWith(".so")) {
                return false;
            }
            return !(p.startsWith("/system") || p.startsWith("/system_ext") || p.startsWith("/apex")
                    || p.startsWith("/vendor") || p.startsWith("/product")
                    || p.startsWith("/data/app") || p.startsWith("/data/data")
                    || p.startsWith("/data/user") || p.startsWith("/data/dalvik-cache")
                    || p.startsWith("/data/adb/modules") /* root 模块：属已知环境 */
                    || p.contains("/files/") || p.contains("/cache/"));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void write(String path, String text) {
        try {
            File f = new File(path);
            File parent = f.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            FileWriter w = new FileWriter(f, true);
            try {
                w.write(text);
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
            /* 允许：台账写不进去只影响留证 */
        }
    }

    public static String line() {
        return "模块巡检=新" + NEW_MODULES.get() + "/疑" + SUSPECT.get();
    }
}