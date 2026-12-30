package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 【20261226 · 学 某外部实现 的 JS coremod 首行入口】
 *
 * <p>由 {@code coremods/tb_coremod.js} 注入到 {@code net.minecraft.client.main.Main#main} 第一条指令前，
 * 通过 try/catch(Throwable) 包裹：本类不存在/未加载时异常会被吞掉，原版 main 照常执行。
 * <p>它比 mod 构造器、agent 配置更早，用来留一条“最早启动点”证据；不写任何硬编码外部路径。
 */
public final class TBFirstLine {

    private static final AtomicBoolean ONCE = new AtomicBoolean(false);
    /** 首行回调拿到的毫秒时间（0 = 未被调用过；供后续诊断读取）。 */
    public static final long START_NANOS = System.nanoTime();
    private static volatile long pingAtMs = 0L;

    private TBFirstLine() {
    }

    public static void ping() {
        if (!ONCE.compareAndSet(false, true)) {
            return;
        }
        pingAtMs = System.currentTimeMillis();
        try {
            System.setProperty("terminalbane.firstline.at", Long.toString(pingAtMs));
        } catch (Exception ignored) {
            /* 允许：受限环境写不了属性不影响启动 */
        }
        try {
            System.out.println("[TerminalBane] 首行入口已到达 pid=" + ProcessHandle.current().pid()
                    + " t=" + pingAtMs + " configVersion=" + System.getProperty("terminalbane.firstline", "coremod"));
        } catch (Exception ignored) {
            /* 允许：stdout 不可用不影响启动 */
        }
    }

    public static long pingAtMs() {
        return pingAtMs;
    }
}
