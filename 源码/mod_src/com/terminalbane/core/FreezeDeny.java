package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-BM】**"冻结/拒绝"家族的统一模块**（14 个 mixin 共用一个判据出口 + 一处记账）。
 *
 * <p><b>为什么要它</b>：逐文件读源码后发现，14 个 mixin 表达的是**同一件事** ——
 * "别让它动"（6 个冻结：Level/Tick/ServerLevel/自然刷怪/区块加载/粒子；6 个实体表插入闸；
 * 2 个 tick 闸）。它们各自的判据不同（`TimeStall.isActive()` / `Suppressor.shouldReject(...)`），
 * 但**语义相同、配置相同、状态该一起看**。此前它们散在 14 个文件里，谁在冻结什么只能靠翻代码 ✗。
 *
 * <p><b>边界（诚实）**：Mixin 一个类只能有一个目标 ⇒ **注入点仍然是 14 个**，
 * 这里统一的是**判据出口 / 记账 / 可读性**，不是"把 14 个注入点合成 1 个"（那做不到）。
 * 每个注入点仍保留自己的原生判据（作为参数传进来），**行为不变**；安全模式下这些 mixin 本就被跳过，
 * 这里的检查是第二道保险。
 */
public final class FreezeDeny {

    /** 家族成员：谁在冻结/拒绝什么。 */
    public enum Kind {
        LEVEL_TICK("方块实体不 tick（时序删去期）"),
        LEVEL_TICKS("计划刻不跑"),
        SERVER_LEVEL("服务端世界 tick 停"),
        NATURAL_SPAWN("自然刷怪停"),
        CHUNK_LOAD("区块加载停"),
        PARTICLE("粒子不生成"),
        ENTITY_TICK("被压制的实体不 tick"),
        LIVING_TICK("被压制的生物不 tick"),
        TABLE_LOOKUP("实体表查询拒绝"),
        TICKLIST_ADD("tick 表插入拒绝"),
        SECTION_ADD("空间分区插入拒绝"),
        MULTIMAP_ADD("多值索引插入拒绝"),
        ENTITY_MANAGER_ADD("实体管理器插入拒绝"),
        TRANSIENT_ADD("瞬态实体表插入拒绝");

        public final String desc;

        Kind(String desc) {
            this.desc = desc;
        }
    }

    private static final AtomicLong[] COUNT = new AtomicLong[Kind.values().length];
    private static final AtomicLong SKIPPED = new AtomicLong();

    static {
        for (int i = 0; i < COUNT.length; i++) {
            COUNT[i] = new AtomicLong();
        }
    }

    private FreezeDeny() {
    }

    /**
     * 统一出口：各注入点把自己的**原生判据**传进来，这里只做兜底与记账。
     *
     * @return true = 照旧拒绝/冻结（与不接本模块时的行为一致）
     */
    public static boolean deny(Kind kind, boolean condition) {
        try {
            if (!condition || kind == null) {
                return false;
            }
            if (BaneConfig.safeMode || BaneConfig.labMode) {
                SKIPPED.incrementAndGet();
                return false;   // 安全模式/研究档：即使 mixin 被注入也不动手（第二道保险）
            }
            COUNT[kind.ordinal()].incrementAndGet();
            return true;
        } catch (Throwable t) {
            return condition;   // 记账出错绝不改变行为
        }
    }

    public static long countOf(Kind k) {
        try {
            return COUNT[k.ordinal()].get();
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 一行摘要：整个"冻结/拒绝家族"的实时计数（体检页/统计页显示）。 */
    public static String summary() {
        long total = 0;
        StringBuilder top = new StringBuilder();
        int shown = 0;
        for (Kind k : Kind.values()) {
            long c = countOf(k);
            total += c;
            if (c > 0 && shown < 4) {
                if (shown > 0) {
                    top.append('、');
                }
                top.append(k.name()).append('=').append(c);
                shown++;
            }
        }
        return "冻结/拒绝家族=共" + total + " 次" + (shown == 0 ? "（本局还没冻过东西）" : "（" + top + "…）")
                + (SKIPPED.get() > 0 ? "；安全模式拦下" + SKIPPED.get() : "");
    }
}
