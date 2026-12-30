package com.terminalbane.core;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修812】只读巡检本进程已加载的非系统 native 库。
 * /proc/self/maps 在 Android 上曾单次占用服务端 648ms。复用 MC 的 I/O 池，
 * 后台只读文件、去重；在之后的服务端 tick 发布结果，不把世界或玩家交给工作线程。
 */
public final class NativeWatcher {
    private static final String[] SYSTEM = {
            "/system/", "/apex/", "/vendor/", "/odm/", "/product/", "/data/app/",
            "/data/dalvik-cache/", "/memfd:", "/dev/ashmem/", "linux-vdso", "[", "anon_inode"
    };

    public static final AtomicLong ROUNDS = new AtomicLong();
    public static final AtomicLong SUSPECT = new AtomicLong();
    private static volatile String lastSummary = "非系统 native：无";

    // 以下三个字段只由 GuardTicker 所在的服务端线程读写。最多一个任务在途，不积压。
    private static CompletableFuture<Scan> pending;
    private static long lastStartMs;
    private static boolean slow;

    private record Scan(Set<String> paths, long elapsedNs) {}

    private NativeWatcher() {
    }

    static void tick(long nowMs, boolean throttled) {
        CompletableFuture<Scan> job = pending;
        if (job != null) {
            if (!job.isDone()) return;
            pending = null; // 异常完成也要释放，下一周期仍能提交。
            long start = Prof.begin();
            try {
                Scan result = job.getNow(null);
                slow = result.elapsedNs() > 40_000_000L;
                publish(result.paths());
            } finally {
                // 不把后台耗时计入服务端分段预算。
                Prof.end("GT:native发布", start);
                GuardProfiler.record("nativePublish", System.nanoTime() - start);
            }
            return;
        }
        long interval = (throttled || slow) ? 180_000L : 30_000L;
        if (nowMs - lastStartMs < interval) return;
        lastStartMs = nowMs;
        long start = Prof.begin();
        try {
            pending = CompletableFuture.supplyAsync(NativeWatcher::readMaps, net.minecraft.Util.ioPool());
        } finally {
            Prof.end("GT:native提交", start);
        }
    }

    private static Scan readMaps() {
        long start = System.nanoTime();
        Set<String> found = new LinkedHashSet<>();
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/self/maps"))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.contains(".so")) continue;
                int sp = line.indexOf('/');
                if (sp < 0) continue;
                String path = line.substring(sp).trim();
                if (!isSystem(path)) found.add(path);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new Scan(found, System.nanoTime() - start);
    }

    /** 兼容原同步入口；主 tick 只调用非阻塞的 tick()。 */
    public static int scan() {
        try {
            return publish(readMaps().paths());
        } catch (Throwable t) {
            SilentWatch.note("NativeWatcher.scan", t);
            return 0;
        }
    }

    private static int publish(Set<String> found) {
        ROUNDS.incrementAndGet();
        if (found.isEmpty()) {
            lastSummary = "非系统 native：无";
            return 0;
        }
        SUSPECT.addAndGet(found.size());
        StringBuilder sample = new StringBuilder();
        StringBuilder names = new StringBuilder();
        int i = 0;
        for (String path : found) {
            if (i >= 5) break;
            sample.append(path).append("  ");
            if (i < 3) names.append(path.substring(path.lastIndexOf('/') + 1)).append(' ');
            i++;
        }
        lastSummary = "非系统 native " + found.size() + " 个：" + names;
        ActionLedger.record("修812 非系统native", "已加载 " + found.size() + " 个：" + sample);
        GuardEvents.reportThrottled("native",
                "【修812】发现 " + found.size() + " 个非系统 native 库（mod 带入）：" + sample);
        return found.size();
    }

    static boolean isSystem(String path) {
        for (String p : SYSTEM) {
            if (path.startsWith(p)) return true;
        }
        return false;
    }

    /** 一行状态（给 /tb/state）。 */
    public static String line() {
        return lastSummary + " ｜ 轮次 " + ROUNDS.get();
    }
}
