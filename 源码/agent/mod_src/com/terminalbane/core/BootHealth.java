package com.terminalbane.core;

/**
 * 【审查修复 P0-3】**注册健康**：safeRegister 失败不再只写一条台账。
 *
 * <p>背景：87 个 mixin + 多个事件注册点，任何一个注册失败都只损失那一个监听器，
 * 而 mod 照常装载、界面照常显示“已加载” ⇒ 能力缺一块却没人知道。
 * 这里把失败累计成可读状态，供启动日志与自检页读取。
 *
 * <p>纪律：只记账，不改装载流程（注册失败仍继续，避免整局崩）。
 */
public final class BootHealth {

    private static final java.util.concurrent.atomic.AtomicInteger FAILED =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private static final java.util.Set<String> NAMES =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile String last = "";

    private BootHealth() {
    }

    /** 记录一次注册失败（target 可为 Class 或实例）。 */
    public static void fail(Object target, Throwable t) {
        try {
            FAILED.incrementAndGet();
            String n = target instanceof Class ? ((Class<?>) target).getName() : String.valueOf(target);
            if (NAMES.size() < 32) {
                NAMES.add(n);
            }
            last = n + " :: " + (t == null ? "?" : String.valueOf(t));
        } catch (Throwable ignored) {
            /* 允许：健康计数失败不能反过来影响注册流程 */
        }
    }

    public static int failed() {
        return FAILED.get();
    }

    /** 自证行片段：注册失败=N｜last=...；全绿时也给 0。 */
    public static String summary() {
        int n = FAILED.get();
        if (n == 0) {
            return "注册失败=0";
        }
        return "注册失败=" + n + "｜last=" + last + "｜样例=" + NAMES;
    }

    /** 测试隔离用。 */
    public static void reset() {
        FAILED.set(0);
        NAMES.clear();
        last = "";
    }
}
