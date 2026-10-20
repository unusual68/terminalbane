package com.terminalbane.agent;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** 【修626-H】线程面池化测试：① 12 条规则解析与匹配；② 哑火池语义（不建线程 / 已完成 Future / 拆弹放行）。 */
public class TestPool626H {
    public static void main(String[] args) throws Exception {
        int fail = 0;
        // ---- ① 规则解析与匹配 ----
        for (String r : AgentConfig.THREAD_FACE_POOL_BLOCKS) {
            CallFix fx = CallFix.parse(r);
            if (fx == null || !fx.usable()) { System.out.println("FAIL 规则不可用: " + r); fail++; }
        }
        System.out.println("规则条数 = " + AgentConfig.THREAD_FACE_POOL_BLOCKS.length + "（应 22）");
        CallFix newPool = CallFix.parse(AgentConfig.THREAD_FACE_POOL_BLOCKS[0]);
        System.out.println("匹配 Executors.newFixedThreadPool(I) = "
                + newPool.matchesCall("java/util/concurrent/Executors", "newFixedThreadPool", "(I)Ljava/util/concurrent/ExecutorService;")
                + "（应 true）");
        System.out.println("误匹配 Executors.newFixedThreadPool 之外的方法 = "
                + newPool.matchesCall("java/util/concurrent/Executors", "newSingleThreadExecutor", "()Ljava/util/concurrent/ExecutorService;")
                + "（应 false）");
        CallFix exec = CallFix.parse(AgentConfig.THREAD_FACE_POOL_BLOCKS[7]);
        System.out.println("匹配 Executor.execute(Runnable) = "
                + exec.matchesCall("java/util/concurrent/Executor", "execute", "(Ljava/lang/Runnable;)V") + "（应 true）");
        // 家族矩阵逐条验证（实测定因：CallFix 按调用点 owner 匹配 ⇒ 具体类声明的必须单列规则）
        String[][] cases = {
            {"java/util/concurrent/ThreadPoolExecutor", "execute", "(Ljava/lang/Runnable;)V", "TPE.execute"},
            {"java/util/concurrent/ThreadPoolExecutor", "submit", "(Ljava/lang/Runnable;)Ljava/util/concurrent/Future;", "TPE.submit(R)"},
            {"java/util/concurrent/ThreadPoolExecutor", "submit", "(Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Future;", "TPE.submit(C)"},
            {"java/util/concurrent/ScheduledExecutorService", "submit", "(Ljava/lang/Runnable;)Ljava/util/concurrent/Future;", "SES.submit(R)"},
            {"java/util/concurrent/ScheduledExecutorService", "schedule", "(Ljava/lang/Runnable;JLjava/util/concurrent/TimeUnit;)Ljava/util/concurrent/ScheduledFuture;", "SES.schedule(R)"},
            {"java/util/concurrent/ScheduledExecutorService", "scheduleAtFixedRate", "(Ljava/lang/Runnable;JJLjava/util/concurrent/TimeUnit;)Ljava/util/concurrent/ScheduledFuture;", "SES.scheduleAtFixedRate"},
            {"java/util/concurrent/ScheduledExecutorService", "scheduleWithFixedDelay", "(Ljava/lang/Runnable;JJLjava/util/concurrent/TimeUnit;)Ljava/util/concurrent/ScheduledFuture;", "SES.scheduleWithFixedDelay"},
            {"java/util/concurrent/ForkJoinPool", "execute", "(Ljava/util/concurrent/ForkJoinTask;)V", "FJP.execute"},
            {"java/util/concurrent/AbstractExecutorService", "submit", "(Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Future;", "AES.submit(C)"}
        };
        java.util.List<CallFix> all = new java.util.ArrayList<CallFix>();
        for (String r : AgentConfig.THREAD_FACE_POOL_BLOCKS) { all.add(CallFix.parse(r)); }
        for (String[] c : cases) {
            boolean hit = false;
            for (CallFix fx : all) { if (fx != null && fx.usable() && fx.matchesCall(c[0], c[1], c[2])) { hit = true; break; } }
            System.out.println((hit ? "OK   " : "FAIL ") + c[3] + " 命中=" + hit);
            if (!hit) fail++;
        }

        // ---- ② 哑火池语义（与 HookBridge.DeadPool 同一份逻辑的独立复刻，只为离线验证语义）----
        beforeThreads = Thread.activeCount();
        ScheduledExecutorService p = PoolMirror.deadPool();
        Future<?> f1 = p.submit(new Runnable() { public void run() { ran.incrementAndGet(); } });
        Future<?> f2 = p.submit(new Callable<Object>() { public Object call() { ran.incrementAndGet(); return "x"; } });
        p.execute(new Runnable() { public void run() { ran.incrementAndGet(); } });
        p.schedule(new Runnable() { public void run() { ran.incrementAndGet(); } }, 1, TimeUnit.MILLISECONDS);
        Thread.sleep(120);
        System.out.println("任务实际执行次数 = " + ran.get() + "（应 0）");
        System.out.println("提交后线程数变化 = " + (Thread.activeCount() - beforeThreads) + "（应 0）");
        System.out.println("submit(...).isDone() = " + f1.isDone() + "（应 true）");
        System.out.println("submit(...).get() = " + f2.get(50, TimeUnit.MILLISECONDS) + "（应 null，且不抛）");
        System.out.println("schedule(...) 返回类型 = " + p.schedule(new Runnable() { public void run() { } }, 1, TimeUnit.MILLISECONDS).getClass().getSimpleName());
        if (ran.get() != 0) fail++;
        if (!f1.isDone()) fail++;
        System.out.println(fail == 0 ? "== 全部通过 ==" : ("== 失败 " + fail + " 项 =="));
    }

    static final AtomicInteger ran = new AtomicInteger();
    static int beforeThreads;

    /** 与 HookBridge.DeadPool 同语义的最小复刻（离线验证用；正式实现在 HookBridge 内）。 */
    static final class PoolMirror {
        static ScheduledExecutorService deadPool() { return new Dead(); }
        static final class Dead implements ScheduledExecutorService {
            public void execute(Runnable r) { }
            public void shutdown() { }
            public java.util.List<Runnable> shutdownNow() { return new java.util.ArrayList<Runnable>(); }
            public boolean isShutdown() { return false; }
            public boolean isTerminated() { return false; }
            public boolean awaitTermination(long t, TimeUnit u) { return true; }
            public <T> Future<T> submit(Callable<T> t) { return new D<T>(null); }
            public <T> Future<T> submit(Runnable t, T v) { return new D<T>(v); }
            public Future<?> submit(Runnable t) { return new D<Object>(null); }
            public <T> java.util.List<Future<T>> invokeAll(java.util.Collection<? extends Callable<T>> ts) {
                java.util.List<Future<T>> o = new java.util.ArrayList<Future<T>>();
                if (ts != null) for (int i = 0; i < ts.size(); i++) o.add(new D<T>(null));
                return o;
            }
            public <T> java.util.List<Future<T>> invokeAll(java.util.Collection<? extends Callable<T>> ts, long to, TimeUnit u) { return invokeAll(ts); }
            public <T> T invokeAny(java.util.Collection<? extends Callable<T>> ts) { return null; }
            public <T> T invokeAny(java.util.Collection<? extends Callable<T>> ts, long to, TimeUnit u) { return null; }
            public ScheduledFuture<?> schedule(Runnable r, long d, TimeUnit u) { return new D<Object>(null); }
            public <V> ScheduledFuture<V> schedule(Callable<V> c, long d, TimeUnit u) { return new D<V>(null); }
            public ScheduledFuture<?> scheduleAtFixedRate(Runnable r, long i, long p, TimeUnit u) { return new D<Object>(null); }
            public ScheduledFuture<?> scheduleWithFixedDelay(Runnable r, long i, long d, TimeUnit u) { return new D<Object>(null); }
        }
        static final class D<V> implements ScheduledFuture<V> {
            final V v; D(V v) { this.v = v; }
            public long getDelay(TimeUnit u) { return 0L; }
            public int compareTo(Delayed o) { return 0; }
            public boolean cancel(boolean b) { return false; }
            public boolean isCancelled() { return false; }
            public boolean isDone() { return true; }
            public V get() { return v; }
            public V get(long t, TimeUnit u) { return v; }
        }
    }
}
