package com.terminalbane.core;

import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * 【修626-CS32 · 2026-10-13】**异步文件写**：把"我方台账写盘"从**游戏线程**挪到后台守护线程。
 *
 * <p><b>实测依据</b>：CS29 的卡顿溯源台账在 11:36 那局抓到每个卡顿（324–946ms）的重叠活动里都有
 * {@code 台账写盘}，时长 **10–646ms**；帧热点里也看到
 * {@code com.terminalbane.core.GuardTicker#tick ← FileOutputStream#open0}
 * ⇒ **我方在服务端 tick 线程上直接写文件**（Android 的 FUSE/sdcardfs 上尤其慢），
 * 这就是"我方自己制造的周期性尖峰"。同一问题在 {@link HitchLedger} 里更糟：它在**渲染线程**上写文件。
 *
 * <p><b>做法</b>：调用方只把行丢进无界队列（纳秒级），真正的 open/write/flush 在
 * {@code tb-filewriter-Worker} 守护线程里做；同时负责"文件超限压缩"。
 */
public final class AsyncFileWriter {

    /** {path, line} 二元组；line 为 null 表示"请求压缩该文件"。 */
    private static final BlockingQueue<String[]> Q = new LinkedBlockingQueue<String[]>();
    private static final int MAX_LINES_BEFORE_COMPACT = 400;
    private static final long COMPACT_BYTES = 200_000L;

    private static volatile boolean started;

    private AsyncFileWriter() {
    }

    /** 入队一行（非阻塞、不落盘；纳秒级）。 */
    public static void append(String path, String line) {
        start();
        Q.offer(new String[]{path, line});
    }

    private static synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        Thread t = new Thread(AsyncFileWriter::loop, "tb-filewriter-Worker");
        t.setDaemon(true);
        try {
            t.setPriority(Thread.MIN_PRIORITY);
        } catch (Throwable ignored) {
            /* 允许：设不了优先级也照常写 */
        }
        t.start();
    }

    private static void loop() {
        while (true) {
            try {
                String[] job = Q.take();
                String path = job[0];
                String line = job[1];
                File f = new File(path);
                if (line != null) {
                    try (FileWriter w = new FileWriter(f, true)) {
                        w.write(line);
                        w.write('\n');
                        w.flush();
                    }
                }
                if (f.length() > COMPACT_BYTES) {
                    compact(f);
                }
            } catch (InterruptedException ie) {
                return;
            } catch (Throwable ignored) {
                /* 允许：写失败只是少一份取证，绝不能影响游戏 */
            }
        }
    }

    /** 文件超限：保留最后 MAX_LINES_BEFORE_COMPACT 行。 */
    private static void compact(File f) {
        try {
            List<String> all = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            if (all.size() > MAX_LINES_BEFORE_COMPACT) {
                List<String> keep = all.subList(all.size() - MAX_LINES_BEFORE_COMPACT, all.size());
                Files.write(f.toPath(), keep, StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            /* 允许：压缩失败只影响文件体积 */
        }
    }

    /** 队列积压（自证用）。 */
    public static int backlog() {
        return Q.size();
    }
}
