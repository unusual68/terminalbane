package net.minecraft;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;

public class Util {
    // 不启动常驻线程。故意扣住任务，测试主线程没有等待或重复提交。
    public static final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
    public static Executor ioPool() { return jobs::add; }
}
