package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【2026-12-18 · 通用做法 P0-1】命令执行窗口隔离。
 *
 * <p>在 {@code CommandDispatcher.execute} 执行命令期间打开一个短窗口（按墙钟 250ms 自愈，
 * 不依赖 try/finally，异常也不会泄漏成永久锁定）；窗口内所有 {@code EntitySelector}
 * 查询一律返回空列表。因此 {@code /kill @e}、{@code /data get entity @e}、
 * {@code /execute as @e}、{@code /tp @e} 等「用指令找回/清洗实体」的路径全部失明。</p>
 *
 * <p>与 {@link SelectorHide}（只摘处决目标名册）互补：本类是全选择器窗口隔离，
 * 不影响 Forge 自带命令直接读实体表的路径（{@code /forge entity list} 仍可用）。</p>
 */
public final class CommandWindow {

    /** 窗口时长（毫秒，墙钟自愈）。 */
    private static final long WINDOW_MS = 250L;

    private static final ThreadLocal<Long> DEADLINE = new ThreadLocal<Long>();
    private static final AtomicLong OPENED = new AtomicLong();
    private static final AtomicLong BLOCKED = new AtomicLong();

    private CommandWindow() {
    }

    /** 命令执行入口调用：打开/续期窗口。 */
    public static void open() {
        try {
            if (!BaneConfig.commandWindowIsolation) {
                return;
            }
            DEADLINE.set(TrustedClock.monoMillis() + WINDOW_MS);
            OPENED.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.count("CommandWindow.open", t);
        }
    }

    /** 选择器层调用：当前线程是否处于命令窗口。 */
    public static boolean active() {
        try {
            if (!BaneConfig.commandWindowIsolation) {
                return false;
            }
            Long d = DEADLINE.get();
            if (d == null) {
                return false;
            }
            if (TrustedClock.monoMillis() > d) {
                DEADLINE.remove();
                return false;
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.count("CommandWindow.active", t);
            return false;
        }
    }

    /** 选择器被窗口拦截时记账。 */
    public static void noteBlocked() {
        try {
            BLOCKED.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.count("CommandWindow.noteBlocked", t);
        }
    }

    public static String line() {
        return "命令窗口=开" + OPENED.get() + "｜拦" + BLOCKED.get();
    }
}
