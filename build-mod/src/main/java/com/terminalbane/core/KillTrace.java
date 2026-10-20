package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.Entity;

/**
 * 【P2 · 2026-10-19】**处决链结构化记录**：一次处决到底走到第几段、结果如何、耗时多少。
 *
 * <p><b>要治的病</b>：{@code BaneCore.execute} 是一条 7 段、约 300 行的“拆壳→伤害→移除→收尾”链，
 * 出问题（打不死 / 该掉的不掉 / 播报两次）时只能翻 {@code ActionLedger}/击杀播报/压制计数几个台账去拼。
 *
 * <p><b>做法</b>（只观测，不改控制流）：在链上打点（拆甲/死卡/破壁/真伤/写血/die/移除/存储/压制/收尾），
 * 结束时写**一行**：目标类、走到的段、{@code hurt}/{@code removed}/是否仍活着、耗时。
 * 为了不刷屏：只有“失败（没 hurt 或没 removed）”或“耗时 ≥8ms”才落账；全量只进计数器，自证行可看。
 *
 * <p>为什么不做成“每段返回 DONE/FAIL 的 Pipeline”：那等于重写一条**已经在实战里跑通**的杀伤链，
 * 风险远大于收益。这里先把“不可观测”这个真问题解决，等有单测夹具再谈结构重排。
 */
public final class KillTrace {

    public static final AtomicLong TOTAL = new AtomicLong();
    public static final AtomicLong SLOW = new AtomicLong();
    public static final AtomicLong FAIL = new AtomicLong();
    private static volatile String last = "";

    private final long t0 = System.nanoTime();
    private final String target;
    private final StringBuilder stages = new StringBuilder();

    private KillTrace(String target) {
        this.target = target == null ? "null" : target;
    }

    public static KillTrace begin(Entity target) {
        TOTAL.incrementAndGet();
        return new KillTrace(target == null ? "null" : target.getClass().getName());
    }

    /** 打一个阶段点（同一段重复打点只记一次）。 */
    public void mark(String stage) {
        try {
            if (stage == null || stage.isEmpty()) {
                return;
            }
            if (stages.indexOf("[" + stage + "]") >= 0) {
                return;
            }
            stages.append('[').append(stage).append(']');
        } catch (Throwable ignored) {
        /* 允许：观测/清理失败不影响主流程 */
        }
    }

    /** 结束：失败/慢请求落一行账。 */
    public void finish(boolean hurt, boolean removed) {
        try {
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            boolean bad = !hurt || !removed || ms >= 8L;
            if (ms >= 8L) {
                SLOW.incrementAndGet();
            }
            if (!hurt || !removed) {
                FAIL.incrementAndGet();
            }
            if (!bad) {
                return;
            }
            String line = "目标=" + target + " 段=" + (stages.length() == 0 ? "无" : stages)
                    + " hurt=" + hurt + " removed=" + removed + " 耗时=" + ms + "ms";
            last = line;
            try {
                ActionLedger.record("killTrace", line);
            } catch (Throwable ignored) {
            /* 允许：观测/清理失败不影响主流程 */
            }
        } catch (Throwable ignored) {
        /* 允许：观测/清理失败不影响主流程 */
        }
    }

    /** 自证行片段。 */
    public static String line() {
        try {
            String l = last;
            return "处决记录=总" + TOTAL.get() + "/慢" + SLOW.get() + "/失败" + FAIL.get()
                    + (l.isEmpty() ? "" : "（最近：" + l + "）");
        } catch (Throwable t) {
            return "处决记录=?";
        }
    }
}
