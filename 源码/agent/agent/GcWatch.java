package com.terminalbane.agent;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 【20261224 JVM 崩溃取证】GC 次数/耗时 + 各线程分配速率观测。
 *
 * <p>背景：2026-12-24 20:55:26 客户端 JVM 在 GC 线程 SIGSEGV（hs_err_pid19613.log，libjvm.so+0x645c54，
 * G1CollectForAllocation）；当时 GC 日志没开启（FCL 把版本 JSON 里的 -Xlog 参数放到了主类之后，不生效）。
 * hs_err 的 GC Heap History 显示存活集稳定 ~600MB、Young 区每 5–8 秒填满 ~1.2GB 再回收一次，
 * 属于极高临时分配速率。下一次开局必须知道"谁在每秒分配 ~200MB"，否则无法定位崩溃诱因。
 *
 * <p>本类只读观测：每 5 秒把一行写入 `/storage/emulated/0/FCL/terminalbane-gc-watch.txt`：
 * <pre>[HH:mm:ss] gc+N(累计M)/Tms(累计Ums) ｜ 堆=usedM/maxM ｜ 分配总=..MB/s ｜ TOP=线程=..MB/s, ...</pre>
 * GC 数据来自 {@link GarbageCollectorMXBean}；线程分配字节来自
 * `com.sun.management.ThreadMXBean.getThreadAllocatedBytes(id)`（反射调用，不可用则显示"分配=不可用"）。
 * 每次 agent 进程启动覆盖旧文件（避免误读上一局），写入逐行 flush，JVM 崩溃也能保留到最后一拍。
 *
 * <p>无原生代码、无反射写、不参与任何防御决策；线程异常由 {@link ThreadGuard} 重启。
 */
public final class GcWatch {

    private static final String FILE = "/storage/emulated/0/FCL/terminalbane-gc-watch.txt";
    private static final long PERIOD_MS = 5000L;
    private static final int TOP = 8;
    private static final int FILE_MAX_BYTES = 8 * 1024 * 1024;
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean();
    private static final Object WRITE_LOCK = new Object();

    private GcWatch() {
    }

    public static void start() {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        ThreadGuard.runLoop("gcwatch", new Runnable() {
            @Override
            public void run() {
                loop();
            }
        });
        AgentLog.info("[GCWatch] 已接线：每 " + (PERIOD_MS / 1000L) + "s 记录 GC 次数/耗时与线程分配速率 → " + FILE);
    }

    private static void loop() {
        ThreadMXBean tmx = null;
        Method alloc = null;
        try {
            tmx = ManagementFactory.getThreadMXBean();
        } catch (Throwable ignored) {
        }
        if (tmx != null) {
            try {
                Class<?> cm = Class.forName("com.sun.management.ThreadMXBean");
                if (cm.isInstance(tmx)) {
                    Method sup = cm.getMethod("isThreadAllocatedMemorySupported");
                    Object ok = sup.invoke(tmx);
                    if (Boolean.TRUE.equals(ok)) {
                        cm.getMethod("setThreadAllocatedMemoryEnabled", boolean.class).invoke(tmx, Boolean.TRUE);
                        alloc = cm.getMethod("getThreadAllocatedBytes", long.class);
                    }
                }
            } catch (Throwable ignored) {
                alloc = null;
            }
        }
        long prevCount = gcCount();
        long prevTime = gcTime();
        long prevNs = System.nanoTime();
        Map<Long, Long> prevAlloc = new HashMap<Long, Long>();
        Map<Long, String> names = new HashMap<Long, String>();
        baseline(tmx, alloc, prevAlloc, names);
        while (true) {
            try {
                Thread.sleep(PERIOD_MS);
            } catch (InterruptedException ie) {
                return;
            }
            try {
                long nowNs = System.nanoTime();
                double sec = Math.max(0.001D, (nowNs - prevNs) / 1e9D);
                long count = gcCount();
                long gtime = gcTime();
                long dCount = count - prevCount;
                long dTime = gtime - prevTime;
                prevCount = count;
                prevTime = gtime;
                prevNs = nowNs;

                long[] ids = new long[0];
                if (tmx != null) {
                    try {
                        ids = tmx.getAllThreadIds();
                    } catch (Throwable ignored) {
                        ids = new long[0];
                    }
                }
                long totalDelta = 0L;
                List<long[]> top = new ArrayList<long[]>();
                if (alloc != null && tmx != null) {
                    for (int i = 0; i < ids.length; i++) {
                        long id = ids[i];
                        long cur;
                        try {
                            Object v = alloc.invoke(tmx, Long.valueOf(id));
                            if (!(v instanceof Number)) {
                                continue;
                            }
                            cur = ((Number) v).longValue();
                        } catch (Throwable t) {
                            continue;
                        }
                        Long prev = prevAlloc.get(id);
                        prevAlloc.put(Long.valueOf(id), Long.valueOf(cur));
                        if (prev == null) {
                            continue;   // 新线程：这一拍只立基线，下一拍才计增量
                        }
                        long d = cur - prev.longValue();
                        if (d <= 0L) {
                            continue;
                        }
                        totalDelta += d;
                        top.add(new long[]{id, d});
                    }
                    if (prevAlloc.size() > 1024) {
                        Map<Long, Long> fresh = new HashMap<Long, Long>();
                        for (int i = 0; i < ids.length; i++) {
                            Long v = prevAlloc.get(Long.valueOf(ids[i]));
                            if (v != null) {
                                fresh.put(Long.valueOf(ids[i]), v);
                            }
                        }
                        prevAlloc = fresh;
                    }
                }
                Collections.sort(top, new Comparator<long[]>() {
                    @Override
                    public int compare(long[] a, long[] b) {
                        return Long.compare(b[1], a[1]);
                    }
                });
                StringBuilder sb = new StringBuilder();
                sb.append('[').append(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date())).append("] ");
                sb.append("gc+").append(dCount).append("(累计").append(count).append(")/")
                        .append(dTime).append("ms(累计").append(gtime).append("ms)");
                try {
                    MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
                    sb.append(" ｜ 堆=").append(heap.getUsed() / (1024L * 1024L)).append("M/")
                            .append(heap.getMax() / (1024L * 1024L)).append("M");
                } catch (Throwable ignored) {
                }
                if (alloc != null) {
                    sb.append(" ｜ 分配总=").append(rate(totalDelta, sec)).append("MB/s");
                    sb.append(" ｜ TOP=");
                    int n = 0;
                    for (int i = 0; i < top.size() && n < TOP; i++) {
                        long id = top.get(i)[0];
                        long d = top.get(i)[1];
                        String nm = names.get(Long.valueOf(id));
                        if (nm == null) {
                            try {
                                ThreadInfo ti = tmx.getThreadInfo(id, 0);
                                nm = ti == null ? "?" : ti.getThreadName();
                            } catch (Throwable t) {
                                nm = "?";
                            }
                            names.put(Long.valueOf(id), nm);
                        }
                        if (n++ > 0) {
                            sb.append(", ");
                        }
                        sb.append(nm).append('=').append(rate(d, sec)).append("MB/s");
                    }
                } else {
                    sb.append(" ｜ 分配=不可用（com.sun.management.ThreadMXBean 不支持）");
                }
                append(sb.toString());
            } catch (Throwable ignored) {
            }
        }
    }

    private static void baseline(ThreadMXBean tmx, Method alloc, Map<Long, Long> prev, Map<Long, String> names) {
        if (tmx == null || alloc == null) {
            return;
        }
        try {
            long[] ids = tmx.getAllThreadIds();
            for (int i = 0; i < ids.length; i++) {
                long id = ids[i];
                try {
                    Object v = alloc.invoke(tmx, Long.valueOf(id));
                    if (!(v instanceof Number)) {
                        continue;
                    }
                    prev.put(Long.valueOf(id), Long.valueOf(((Number) v).longValue()));
                    ThreadInfo ti = tmx.getThreadInfo(id, 0);
                    if (ti != null) {
                        names.put(Long.valueOf(id), ti.getThreadName());
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static long gcCount() {
        long n = 0L;
        try {
            for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
                long c = b.getCollectionCount();
                if (c > 0L) {
                    n += c;
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    private static long gcTime() {
        long n = 0L;
        try {
            for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
                long t = b.getCollectionTime();
                if (t > 0L) {
                    n += t;
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    private static String rate(long bytes, double sec) {
        return String.format(Locale.ROOT, "%.1f", (bytes / (1024.0D * 1024.0D)) / sec);
    }

    private static void append(String line) {
        synchronized (WRITE_LOCK) {
            Writer w = null;
            try {
                File f = new File(FILE);
                if (INITIALIZED.compareAndSet(false, true)) {
                    f.delete();
                } else if (f.length() > FILE_MAX_BYTES) {
                    File old = new File(FILE + ".old");
                    if (old.exists()) {
                        old.delete();
                    }
                    f.renameTo(old);
                }
                boolean first = f.length() == 0L;
                w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8);
                if (first) {
                    w.write("# TerminalBane GCWatch 5s 采样｜gc+=次数增量｜ms=GC耗时增量｜分配总/TOP=线程分配速率｜"
                            + "冷启动第一拍 TOP 可能混入旧线程基线\n");
                }
                w.write(line);
                w.write('\n');
                w.flush();
            } catch (Throwable ignored) {
            } finally {
                if (w != null) {
                    try {
                        w.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }
}
