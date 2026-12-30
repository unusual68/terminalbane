package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修736 · P0-1/P0-2】transformer **外壳**的构建与热替换。
 *
 * <p><b>为什么单独一层</b>：修736 之前，外壳由 {@code TransformerProxy.wrap} 一次性生成；
 * 心跳哨兵（{@link Heartbeat}）虽然能发现"我方 transformer 不响应"，但自愈链路
 * （{@code KeepAlive.selfHeal} + {@code addTransformer(proxyRef())}）只能把**委托**的字节顶回去 ——
 * 如果被挖空的是外壳本身（外部模组 的 {@code InterceptorNeutralizer} 正是按"实现
 * ClassFileTransformer"这个接口来找目标的），重新注册同一个已经空转的实例没有任何意义。
 *
 * <p><b>本类做两件事</b>：
 * <ol>
 *   <li>{@link #build}：优先用 {@link HiddenTransformer} 造**隐藏类**外壳（不可 retransform、
 *       不进 {@code getAllLoadedClasses}、不过 ClassFileLoadHook）；JDK 不支持时退回 修417 的动态代理；</li>
 *   <li>{@link #swap}：remove 旧外壳 → add 新外壳（canRetransform=true 失败时降级 false），
 *       并把替换次数与最近一次原因记进台账，供自证行读取。</li>
 * </ol>
 *
 * <p><b>纪律</b>：只在心跳线程调用（不在 transform 回调里重建，避免重入）；全程吞异常，
 * 任何一步失败都保留旧外壳，绝不让"自愈"本身把 agent 弄哑。
 */
public final class TransformerHeal {

    private static final AtomicLong SWAPS = new AtomicLong();
    private static final AtomicLong FAILS = new AtomicLong();
    private static volatile String lastNote = "未尝试";
    private static volatile long lastSwapMs = 0L;

    private TransformerHeal() {
    }

    /**
     * 构建一个外壳：隐藏类优先，失败退回动态代理。
     *
     * @return 永远非 null（代理 wrap 也失败时才返回 null）
     */
    public static ClassFileTransformer build(Object delegate) {
        try {
            ClassFileTransformer hidden = HiddenTransformer.create(delegate);
            if (hidden != null) {
                TransformerProxy.adopt(hidden);
                lastNote = "隐藏类外壳";
                return hidden;
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:healBuild");
        }
        try {
            ClassFileTransformer proxy = TransformerProxy.wrap(delegate);
            if (proxy != null) {
                lastNote = "动态代理外壳（JDK 不支持隐藏类）";
            }
            return proxy;
        } catch (Throwable t) {
            AgentLog.warn("[修736 外壳] 动态代理构建失败：" + t);
            return null;
        }
    }

    /**
     * 热替换外壳：先 remove 旧的，再 add 新的。
     *
     * @return true = 新外壳已注册
     */
    public static boolean swap(Instrumentation inst, ClassFileTransformer old, ClassFileTransformer neu) {
        if (inst == null || neu == null) {
            return false;
        }
        if (old != null && old != neu) {
            try {
                inst.removeTransformer(old);
            } catch (Throwable ignored) {
                AgentLog.count("silent:healSwap");
            }
        }
        boolean ok = false;
        try {
            inst.addTransformer(neu, true);
            ok = true;
        } catch (Throwable t) {
            try {
                inst.addTransformer(neu, false);
                ok = true;
            } catch (Throwable t2) {
                FAILS.incrementAndGet();
                lastNote = "注册失败：" + t2.getClass().getSimpleName();
                AgentLog.warn("[修736 外壳] 新外壳注册失败：" + t2);
                return false;
            }
        }
        if (ok) {
            SWAPS.incrementAndGet();
            lastSwapMs = TrustedClock.monoMillis();
            AgentLog.warn("[修736 外壳] 已热替换为 " + describe(neu)
                    + "（累计 " + SWAPS.get() + " 次；旧外壳 "
                    + (old == null ? "null" : describe(old)) + "）");
        }
        return ok;
    }

    /** 是否"抗挖空"的外壳（隐藏类）。 */
    public static boolean isHardened(ClassFileTransformer t) {
        return HiddenTransformer.isHidden(t);
    }

    public static String describe(ClassFileTransformer t) {
        if (t == null) {
            return "null";
        }
        Class<?> c = t.getClass();
        String n = c.getName();
        return HiddenTransformer.isHidden(t) ? (n + "（隐藏类）") : n;
    }

    public static long swaps() {
        return SWAPS.get();
    }

    /** 【修736】仅测试用：把计数归零（生产路径不调用）。 */
    public static void resetForTest() {
        SWAPS.set(0L);
        FAILS.set(0L);
        lastNote = "未尝试";
        lastSwapMs = 0L;
    }

    public static long fails() {
        return FAILS.get();
    }

    public static long lastSwapMs() {
        return lastSwapMs;
    }

    public static String summary() {
        return "外壳替换 " + SWAPS.get() + " 次／失败 " + FAILS.get() + " 次（" + lastNote + "）"
                + "｜" + HiddenTransformer.summary();
    }
}
