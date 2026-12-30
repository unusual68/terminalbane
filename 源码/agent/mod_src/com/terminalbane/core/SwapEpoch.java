package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1097】**换类纪元**：每一次"实体 klass 被换掉"（孪生替换 / 降级）就 +1。
 *
 * <p>问题（本轮审查发现）：{@link HealthFieldProbe} 按 {@code Class<?>} 缓存 {@code Field[]}，
 * 孪生替换或 {@code ClassDowngrade} 成功后，实体的 {@code getClass()} 变了、但缓存里还是**旧类的 Field**——
 * 用旧 Field 去读新对象要么抛 {@code IllegalArgumentException}（字段不属于该类），要么读到错位的槽位，
 * 于是"写血"整段静默失效，日志却只在 {@code silent:} 里记一笔。
 *
 * <p>做法：换类成功的落点统一 {@link #bump(String)}；所有按类缓存字段的组件在取缓存前比一次 epoch，
 * 变了就整体丢弃重建。成本是换类后第一轮多几次反射，换类本身已经是最重的手术，这点可以忽略。
 */
public final class SwapEpoch {

    private static final AtomicLong EPOCH = new AtomicLong();
    private static volatile String last = "-";

    private SwapEpoch() {
    }

    public static long get() {
        return EPOCH.get();
    }

    /** 换类成功：推进纪元（调用方已确认目标类的确变了）。 */
    public static void bump(String why) {
        long v = EPOCH.incrementAndGet();
        last = why + " ⇒ epoch=" + v;
        try {
            ActionLedger.record("修1097 换类纪元", last);
        } catch (Throwable ignored) {
            /* 允许：台账失败不影响换类 */
        }
    }

    public static String line() {
        return "换类纪元=" + EPOCH.get() + "（末次 " + last + "）";
    }
}
