package com.terminalbane.agent;

/** 【接手轮 · 2026-10-17】线程名三档判据测试（治"把 JDK 线程当对手"的误报）。 */
public class TestThreadNaming {
    private static int pass = 0;
    private static int fail = 0;

    private static void check(String what, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("  PASS " + what);
        } else {
            fail++;
            System.out.println("  FAIL " + what);
        }
    }

    public static void main(String[] args) {
        // ① JDK 自带：完全跳过（实测本局误报的两个就在里面）
        check("Signal Dispatcher 是 JDK 线程", ThreadGuard.jdkThread("Signal Dispatcher"));
        check("Notification Thread 是 JDK 线程", ThreadGuard.jdkThread("Notification Thread"));
        check("Reference Handler 是 JDK 线程", ThreadGuard.jdkThread("Reference Handler"));
        check("Finalizer/Common-Cleaner", ThreadGuard.jdkThread("Finalizer")
                && ThreadGuard.jdkThread("Common-Cleaner"));
        check("主线程/游戏线程", ThreadGuard.jdkThread("main") && ThreadGuard.jdkThread("Render thread")
                && ThreadGuard.jdkThread("Server thread"));
        check("★我方自建线程不是 JDK 线程★", !ThreadGuard.jdkThread("threadguard")
                && !ThreadGuard.jdkThread("wp-2225-Worker") && !ThreadGuard.jdkThread("tb-frame-hotspot-Worker"));
        check("null/空串安全", !ThreadGuard.jdkThread(null) && !ThreadGuard.jdkThread(""));

        // ② 通用名：仍点名，但**不许**说成对手特征
        check("Thread-18 是通用名", ThreadGuard.genericThread("Thread-18"));
        check("pool-3-thread-1 是通用名", ThreadGuard.genericThread("pool-3-thread-1"));
        check("Timer-0 是通用名", ThreadGuard.genericThread("Timer-0"));
        check("★有名字的线程不是通用名★", !ThreadGuard.genericThread("threadguard")
                && !ThreadGuard.genericThread("Signal Dispatcher"));

        // ③ 对手守护线程：确证
        check("Yukari-Guardian-1 是对手线程", ThreadGuard.opponentThread("Yukari-Guardian-1"));
        check("YukariGuardian（无连字符）", ThreadGuard.opponentThread("YukariGuardian"));
        check("大小写不敏感", ThreadGuard.opponentThread("yukari-guardian"));
        check("★不误伤普通线程★", !ThreadGuard.opponentThread("Render thread")
                && !ThreadGuard.opponentThread("Thread-18"));

        System.out.println("== 线程名三档判据：通过 " + pass + " / 失败 " + fail + " ==");
        System.exit(fail == 0 ? 0 : 1);
    }
}
