package com.terminalbane.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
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
    /** 【修1032】有序阶段列表（给战斗诊断 [攻] 步骤链用；mark 时同步追加）。 */
    private final List<String> stageList = new ArrayList<String>(16);
    /** 【修1218】阶段到达时间线（相对 begin 的毫秒）：慢刀时直接看哪一段吃掉了时间。 */
    private final List<String> timeline = new ArrayList<String>(16);
    private static final int MAX_TIMELINE = 32;
    private static final ThreadLocal<KillTrace> CUR = new ThreadLocal<KillTrace>();

    private KillTrace(String target) {
        this.target = target == null ? "null" : target;
    }

    public static KillTrace begin(Entity target) {
        TOTAL.incrementAndGet();
        KillTrace t = new KillTrace(target == null ? "null" : target.getClass().getName());
        CUR.set(t);
        return t;
    }

    /** 【修1032】当前线程这次处决已走过的阶段（拷贝；没有则 null）。 */
    public static List<String> currentStages() {
        KillTrace t = CUR.get();
        if (t == null) {
            return null;
        }
        synchronized (t.stageList) {
            return t.stageList.isEmpty() ? null : new ArrayList<String>(t.stageList);
        }
    }

    /** 【修1032】顶层处决链结束时清理线程局部（由 BaneCore.execute 出口调用）。 */
    public static void clearCurrent() {
        CUR.remove();
    }

    /** 打一个阶段点（同一段重复打点只记一次）。 */
    public void mark(String stage) {
        try {
            if (stage == null || stage.isEmpty()) {
                return;
            }
            // 【修1131】同步给动作上下文：这样 [攻] 行/诊断行能直接说"卡在第几段"，
            //   不用再从 KillTrace 的段列表里反推（两者原本各记各的，没有共同关联键）。
            KillContext.noteStage(stage);
            if (stages.indexOf("[" + stage + "]") >= 0) {
                return;
            }
            stages.append('[').append(stage).append(']');
            long atMs = (System.nanoTime() - t0) / 1_000_000L;
            synchronized (stageList) {   // 【修1032】有序列表（给 [攻] 步骤链）
                stageList.add(stage);
                if (timeline.size() < MAX_TIMELINE) {
                    timeline.add(stage + "@" + atMs + "ms");
                }
            }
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
                    + " hurt=" + hurt + " removed=" + removed + " 耗时=" + ms + "ms"
                    + " 时间线=" + timelineText();
            last = line;
            // 【修976】★结构化回放★：一行可解析记录（ts|target|hurt|removed|ms|段）
            //   以前"为什么这刀没打死"只能翻日志猜；现在直接按 target/耗时排序看表。
            appendStructured(hurt, removed, ms);
            try {
                ActionLedger.record("killTrace", line);
            } catch (Throwable ignored) {
            /* 允许：观测/清理失败不影响主流程 */
            }
        } catch (Throwable ignored) {
        /* 允许：观测/清理失败不影响主流程 */
        }
    }

    /** 【修976】结构化回放文件（append，超 1MB 停写；每局最多 5000 行）。 */
    private static final String DUMP = "/storage/emulated/0/FCL/terminalbane-killtrace.txt";
    private static final java.util.concurrent.atomic.AtomicLong DUMPS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final int MAX_DUMPS = 5000;

    private void appendStructured(boolean hurt, boolean removed, long ms) {
        try {
            if (DUMPS.incrementAndGet() > MAX_DUMPS) {
                return;
            }
            java.io.File f = new java.io.File(DUMP);
            if (f.isFile() && f.length() > 1024L * 1024L) {
                return;
            }
            String seg = stages.length() == 0 ? "-" : stages.toString().replace('|', '/');
            // 【修995】补上位：动作 ID / 触发类型 / 最终四态 / 政策原因（老字段位置不动，新字段追加在末尾）
            String extra = "|-";
            try {
                KillContext c = KillContext.current();
                if (c != null) {
                    extra = "|action=" + c.actionId + "|trigger=" + c.trigger
                            + "|outcome=" + c.outcome + "|policy=" + c.policy;
                }
            } catch (Throwable ignored) {
                /* 允许：取证字段失败不影响原格式 */
            }
            String row = System.currentTimeMillis() + "|" + target + "|hurt=" + hurt
                    + "|removed=" + removed + "|ms=" + ms + "|" + seg + extra
                    + "|marks=" + timelineText().replace('|', '/') + "\n";
            java.io.FileOutputStream o = new java.io.FileOutputStream(f, true);
            try {
                o.write(row.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } finally {
                o.close();
            }
        } catch (Throwable ignored) {
            /* 允许：落盘失败不影响处决 */
        }
    }

    /** 【修1218】时间线文本（拷一份，避免与 mark 并发修改）。 */
    private String timelineText() {
        try {
            synchronized (stageList) {
                if (timeline.isEmpty()) {
                    return "无";
                }
                StringBuilder sb = new StringBuilder();
                for (String s : timeline) {
                    if (sb.length() > 0) {
                        sb.append('>');
                    }
                    sb.append(s);
                }
                return sb.toString();
            }
        } catch (Throwable ignored) {
            return "?";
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
