package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1034】**硬时间预算**（纯逻辑，可离线真值表）：给"总攻/深清"这类遍历容器/实体表的链路
 * 一个 deadline，超时立即放弃剩余工作（partial），由调用方下一轮续做。
 *
 * <p>为什么：21:39:53–21:40:48 出现约 55 秒没有任何 ServerTickHandler 输出的真实硬卡，
 * 期间"资源哨兵：tick 连续超时（本次 58935ms）"；候选全是无界遍历（ContainerSweep/StoragePurger
 * 的反射容器扫描、TypePurge/KillFinish/AssaultKit 的批量清理）。用户要求"禁止再出现 >2s 的服务端阻塞"，
 * 所以所有批量清理都必须带**纳秒级 deadline + 每 N 个元素检查一次可取消**。
 *
 * <p>纪律：本类只做算术，不持有线程/不 sleep；调用方在循环里自带 `if (TimeBudget.expired(d)) break;`。
 */
public final class TimeBudget {

    /** 默认单段预算（ms）：批量清根 ≤3ms，深清/摘表 ≤8ms（一 tick 里多段叠加仍远小于 50ms）。 */
    public static final int DEFAULT_MS = 3;
    /** 超过该值的耗时记一次"预算截断"（诊断用，不参与控制流）。 */
    public static final long TRIP_MS = 2L;

    private static final AtomicLong TRIPS = new AtomicLong();
    private static final AtomicLong CHECKS = new AtomicLong();
    private static volatile String last = "-";

    /** 嵌套作用域：[deadline, depth]（ThreadLocal，只在本线程批量清理里用）。 */
    private static final ThreadLocal<long[]> SCOPE = ThreadLocal.withInitial(() -> new long[2]);

    private TimeBudget() {
    }

    /** 进入一段带硬预算的批量工作（嵌套安全；最外层才算 deadline）。 */
    public static void beginScope(int ms) {
        long[] s = SCOPE.get();
        if (s[1] == 0) {
            s[0] = deadline(ms);
        }
        s[1]++;
    }

    /** 退出作用域（必须在 finally 调用；嵌套安全）。 */
    public static void endScope() {
        long[] s = SCOPE.get();
        if (s[1] > 0 && --s[1] == 0) {
            s[0] = 0L;
        }
    }

    /** 当前作用域是否到期（没有作用域 ⇒ false，旧调用不受影响）。 */
    public static boolean scopeExpired() {
        long[] s = SCOPE.get();
        return s[1] > 0 && s[0] > 0L && expired(s[0]);
    }

    /** 开一个 deadline（毫秒预算 ≤0 时按 1ms 处理，避免"永久不过期"）。 */
    public static long deadline(int ms) {
        int use = ms <= 0 ? 1 : ms;
        return System.nanoTime() + use * 1_000_000L;
    }

    /** 默认预算的 deadline。 */
    public static long deadline() {
        return deadline(DEFAULT_MS);
    }

    /** 是否到期（语义：到期=必须停下）。deadline<=0 视为不到期（兼容旧调用）。 */
    public static boolean expired(long deadline) {
        if (deadline <= 0L) {
            return false;
        }
        CHECKS.incrementAndGet();
        return System.nanoTime() - deadline >= 0L;
    }

    /** 剩余毫秒（可为负；诊断用）。 */
    public static long remainingMs(long deadline) {
        if (deadline <= 0L) {
            return -1L;
        }
        return (deadline - System.nanoTime()) / 1_000_000L;
    }

    /** 记一次"本段被预算截断"（调用方在 break 时调；进自证行）。 */
    public static void trip(String where) {
        try {
            TRIPS.incrementAndGet();
            last = where == null ? "?" : where;
        } catch (Throwable t) {
            // 纯逻辑类不依赖日志门面（selfcheck ④x 会单编它跑真值表）；异常只吞一次计数的场景不存在。
            last = "trip-error";
        }
    }

    /** 自证行：检查次数/截断次数/最近截断点。 */
    public static String line() {
        return "时间预算=检" + CHECKS.get() + "/截断" + TRIPS.get() + "（" + last + "）";
    }
}
