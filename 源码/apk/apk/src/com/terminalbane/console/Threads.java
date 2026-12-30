package com.terminalbane.console;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 后台线程池（修793）。
 *
 * <p>原来 App 里散着 35 处 `new Thread(...).start()`：每次点按钮、每次刷新都新建一个线程。
 * 连点十几下就是十几个线程同时抢桥（桥侧是 20 次/秒限频），既浪费又让日志时序变乱。
 * 这里统一走一个**有界池**（3 线程，守护线程，命名 tb-worker-N），任务本身都是短活（一次 HTTP 或一次文件读）。
 */
public final class Threads {

    private static final int SIZE = 3;

    private static final ExecutorService POOL = Executors.newFixedThreadPool(SIZE,
            new ThreadFactory() {
                private final AtomicInteger n = new AtomicInteger();

                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "tb-worker-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                }
            });

    private Threads() {
    }

    /** 投递一个后台任务（短活；不要在里面 sleep 很久）。 */
    public static void run(Runnable r) {
        try {
            POOL.execute(r);
        } catch (Throwable t) {
            // 池已关闭（进程退出中）：直接同步跑一次，保证动作不丢
            try {
                r.run();
            } catch (Throwable ignored) {
                /* 允许：退出阶段的收尾失败不影响进程 */
            }
        }
    }
}
