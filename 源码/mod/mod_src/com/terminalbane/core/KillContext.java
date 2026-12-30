package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修995】一次击杀动作的上下文：动作 ID / 触发类型 / 政策结果 / 最终四态。
 *
 * <p>为什么需要：多入口（左键、右键范围、命令、队列补刀）都会进 {@link BaneCore#execute}，
 * 出问题时日志里只有"目标=xx 段=…"，分不清是哪一次触发、被哪条政策拒的、队列有没有丢。
 *
 * <p>纪律：只在**顶层**进入时创建（内层复用），结束时清除；不参与任何控制流判断。
 */
public final class KillContext {

    private static final AtomicLong SEQ = new AtomicLong();
    private static final ThreadLocal<KillContext> CUR = new ThreadLocal<KillContext>();
    /** 【修1131】调用方声明的"下一次出手来源"（只在还没有上下文时消费）。 */
    private static final ThreadLocal<String> NEXT_TRIGGER = new ThreadLocal<String>();

    public final long actionId;
    public final String trigger;
    public String policy = "-";
    public KillOutcome outcome = KillOutcome.UNKNOWN;
    /** 【修1131】目标身份：UUID 字符串 / 类名 / 维度。顶层创建时定格，内层不改。 */
    public String targetUuid = "-";
    public String targetClass = "-";
    public String targetDim = "-";
    /** 【修1131】最后进入的阶段（由 {@link KillTrace#mark} 顺带写入，便于"卡在哪一段"一眼可见）。 */
    public String stage = "-";

    private KillContext(long id, String trigger) {
        this.actionId = id;
        this.trigger = trigger == null ? "-" : trigger;
    }

    /**
     * 【修1131】声明"接下来这一次出手的来源"。
     *
     * <p>为什么不用改 {@code execute} 签名：31 个入口都在同线程直接调 {@code BaneCore.execute}，
     * 改签名要动 31 处且容易漏；这里让入口先声明一次来源，顶层 {@link #begin} 消费掉。
     * 内层重入不会再消费（{@code begin} 发现已有上下文就直接返回）。
     *
     * <p>纪律：声明只对"紧接着的那一次顶层进入"有效；{@link #begin} 无论是否消费都会清掉，
     * 避免上一次的声明漂到下一次（例如入口声明了 sweep 但这次被政策拒绝、没进 execute）。
     */
    public static void nextTrigger(String trigger) {
        try {
            if (trigger == null || trigger.isEmpty()) {
                NEXT_TRIGGER.remove();
            } else {
                NEXT_TRIGGER.set(trigger);
            }
        } catch (Throwable ignored) {
            /* 允许：声明失败只影响日志里的来源名 */
        }
    }

    /** 顶层进入：没有就建一个（trigger 优先取调用方声明，否则 "attack"）。 */
    public static KillContext begin(String trigger) {
        KillContext c = CUR.get();
        if (c != null) {
            return c;
        }
        String t = trigger;
        try {
            String declared = NEXT_TRIGGER.get();
            if (declared != null && !declared.isEmpty()) {
                t = declared;
            }
        } catch (Throwable ignored) {
            /* 允许 */
        } finally {
            try {
                NEXT_TRIGGER.remove();
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        c = new KillContext(SEQ.incrementAndGet(), t);
        CUR.set(c);
        return c;
    }

    /** 【修1131】顶层进入并定格目标身份（UUID/类名/维度）。 */
    public static KillContext begin(String trigger, net.minecraft.world.entity.Entity target) {
        KillContext c = begin(trigger);
        if (c != null && target != null) {
            try {
                if ("-".equals(c.targetUuid)) {
                    c.targetUuid = String.valueOf(target.getUUID());
                }
                if ("-".equals(c.targetClass)) {
                    c.targetClass = target.getClass().getName();
                }
                if ("-".equals(c.targetDim) && target.level() != null) {
                    c.targetDim = target.level().dimension().location().toString();
                }
            } catch (Throwable ignored) {
                /* 允许：身份定格失败不影响处决 */
            }
        }
        return c;
    }

    /** 【修1131】记一次阶段推进（由 KillTrace 调用，只保留最后一次）。 */
    public static void noteStage(String name) {
        try {
            KillContext c = CUR.get();
            if (c != null && name != null && !name.isEmpty()) {
                c.stage = name;
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    public static KillContext current() {
        return CUR.get();
    }

    /** 【修1131】当前动作号（没有上下文返回 0）——给 KillTrace/诊断做关联键。 */
    public static long currentActionId() {
        KillContext c = CUR.get();
        return c == null ? 0L : c.actionId;
    }

    /** 记政策/拒绝原因（第一条生效，避免被后续覆盖）。 */
    public void note(String why) {
        try {
            if (why != null && !why.isEmpty() && ("-".equals(policy) || policy.isEmpty())) {
                policy = why;
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    public static void end(KillOutcome o) {
        try {
            KillContext c = CUR.get();
            if (c != null && o != null) {
                c.outcome = o;
            }
            CUR.remove();
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    public static String line() {
        KillContext c = CUR.get();
        if (c == null) {
            return "动作=-";
        }
        return "动作=#" + c.actionId + "/" + c.trigger + "/" + c.outcome
                + (c.stage == null || "-".equals(c.stage) ? "" : "/段=" + c.stage)
                + ("-".equals(c.targetClass) ? "" : "/目标=" + c.targetClass);
    }

    /** 【修1131】完整一行（顶层出口落账用）：动作号 + 来源 + 目标 + 阶段 + 结论。 */
    public String describe() {
        return "#" + actionId + "｜来源=" + trigger + "｜目标=" + targetClass + "｜uuid=" + targetUuid
                + "｜维度=" + targetDim + "｜阶段=" + stage + "｜结论=" + outcome;
    }
}
