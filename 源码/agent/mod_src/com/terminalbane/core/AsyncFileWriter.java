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
    /** 【20261225 内存审计】有界队列：磁盘跟不上/日志洪泛时丢弃最旧一批，而不是无限占堆。 */
    private static final int MAX_QUEUE = 4096;
    private static final java.util.concurrent.atomic.AtomicLong DROPPED = new java.util.concurrent.atomic.AtomicLong();
    private static final int MAX_LINES_BEFORE_COMPACT = 400;
    private static final long COMPACT_BYTES = 200_000L;
    /** 压缩时最多读尾 1MB（旧实现 Files.readAllLines 整个文件：若被外部写到几百 MB 会直接 OOM）。 */
    private static final int MAX_COMPACT_READ_BYTES = 1024 * 1024;

    private static volatile boolean started;

    private AsyncFileWriter() {
    }

    /** 入队一行（非阻塞、不落盘；纳秒级）。 */
    public static void append(String path, String line) {
        start();
        if (Q.size() >= MAX_QUEUE) {
            DROPPED.incrementAndGet();
            return;     // 满则丢弃（取证日志不能反噬游戏内存）
        }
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

    /** 文件超限：只从尾部读最多 1MB，保留最后 MAX_LINES_BEFORE_COMPACT 行（防大文件整读 OOM）。 */
    private static void compact(File f) {
        try {
            long len = f.length();
            if (len <= COMPACT_BYTES) {
                return;
            }
            int readLen = (int) Math.min(len, MAX_COMPACT_READ_BYTES);
            byte[] buf = new byte[readLen];
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
                raf.seek(len - readLen);
                raf.readFully(buf);
            }
            String tail = new String(buf, StandardCharsets.UTF_8);
            String[] lines = tail.split("\\R");
            int keepN = Math.min(lines.length, MAX_LINES_BEFORE_COMPACT);
            StringBuilder sb = new StringBuilder(Math.min(readLen, 200_000));
            for (int i = lines.length - keepN; i < lines.length; i++) {
                if (i < 0 || lines[i] == null) {
                    continue;
                }
                sb.append(lines[i]).append('\n');
            }
            Files.write(f.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            /* 允许：压缩失败只影响文件体积 */
        }
    }

    /** 队列积压（自证用）。 */
    public static int backlog() {
        return Q.size();
    }

    /** 因队列满被丢弃的取证行数（自证用）。 */
    public static long dropped() {
        return DROPPED.get();
    }
}
