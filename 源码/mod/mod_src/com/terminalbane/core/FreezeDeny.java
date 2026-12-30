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
        LEVEL_TICK("方块实体不 tick（时序删去期）", true),
        LEVEL_TICKS("计划刻不跑", true),
        SERVER_LEVEL("服务端世界 tick 停", true),
        NATURAL_SPAWN("自然刷怪停", true),
        CHUNK_LOAD("区块加载停", true),
        PARTICLE("粒子不生成", false),
        ENTITY_TICK("被压制的实体不 tick", true),
        LIVING_TICK("被压制的生物不 tick", true),
        TABLE_LOOKUP("实体表查询拒绝", false),
        TICKLIST_ADD("tick 表插入拒绝", false),
        SECTION_ADD("空间分区插入拒绝", false),
        MULTIMAP_ADD("多值索引插入拒绝", false),
        ENTITY_MANAGER_ADD("实体管理器插入拒绝", false),
        TRANSIENT_ADD("瞬态实体表插入拒绝", false);

        public final String desc;
        /** 【修1101 · 审查 P1-1】是否计入"每 tick 冻结上限"（只算真正冻结世界的项）。 */
        public final boolean freezesWorld;

        Kind(String desc, boolean freezesWorld) {
            this.desc = desc;
            this.freezesWorld = freezesWorld;
        }
    }

    /** 【修1101】每 tick 冻结上限：超过后只记账、不再冻结（防止判据错误直接把整个世界停死）。 */
    private static final int TICK_CAP = 2048;

    private static final AtomicLong[] COUNT = new AtomicLong[Kind.values().length];
    private static final AtomicLong SKIPPED = new AtomicLong();
    /** 本 tick 已冻结次数（{@link #beginTick()} 清零）。 */
    private static final AtomicLong TICK_FREEZE = new AtomicLong();
    private static final AtomicLong CAPPED = new AtomicLong();
    private static final AtomicLong GATE_SKIPPED = new AtomicLong();

    /** 【修1101】每个 Kind 的闸门判定缓存（1 秒），避免在实体表插入热路径上反复走 MixinGate。 */
    private static final long[] GATE_AT = new long[Kind.values().length];
    private static final boolean[] GATE_OK = new boolean[Kind.values().length];

    static {
        for (int i = 0; i < COUNT.length; i++) {
            COUNT[i] = new AtomicLong();
            GATE_OK[i] = true;
        }
    }

    private FreezeDeny() {
    }

    /** 【修1101】每 tick 开头调用（EntityPurge.onServerTick 的 START 阶段）——清本 tick 冻结计数。 */
    public static void beginTick() {
        try {
            TICK_FREEZE.set(0L);
        } catch (Throwable t) {
            SilentWatch.note("FreezeDeny.beginTick", t);
        }
    }

    /** 【修1101】单项闸门：配置 mixinGateOff 写 "FreezeDeny#LEVEL_TICK" 即可单独关掉该项。 */
    private static boolean gateOk(Kind kind) {
        int i = kind.ordinal();
        long now = TrustedClock.monoMillis();
        if (now - GATE_AT[i] < 1000L) {
            return GATE_OK[i];
        }
        boolean ok;
        try {
            ok = MixinGate.allow("FreezeDeny#" + kind.name());
        } catch (Throwable t) {
            ok = true;   // 闸门本身出错时保持原行为（不因记账把防线关掉）
        }
        GATE_OK[i] = ok;
        GATE_AT[i] = now;
        if (!ok) {
            GATE_SKIPPED.incrementAndGet();
        }
        return ok;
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
            // 【修698】模式读封条：第三方改 BaneConfig 字段不再能让冻结层整体停手。
            if (DefenseSeal.safeMode() || DefenseSeal.labMode()) {
                SKIPPED.incrementAndGet();
                return false;   // 安全模式/研究档：即使 mixin 被注入也不动手（第二道保险）
            }
            // 【修1101 · 审查 P1-1】单项闸门：mixinGateOff 可逐项关（例如 FreezeDeny#SERVER_LEVEL）
            if (!gateOk(kind)) {
                return false;
            }
            // 【修1101】每 tick 冻结上限：超过只记账、不冻结。
            //   判据一错（或对手构造大量实体）时，最多冻 2048 次/ tick，不会把整个世界停死。
            if (kind.freezesWorld && TICK_FREEZE.incrementAndGet() > TICK_CAP) {
                long n = CAPPED.incrementAndGet();
                if (n <= 5 || n % 200 == 0) {
                    com.terminalbane.TerminalBaneMod.LOGGER.warn(
                            "[修1101 冻结上限] 本 tick 冻结超过 {} 次 ⇒ 后续只记账不冻结（累计 {} 次，最近项={}）",
                            TICK_CAP, n, kind.name());
                }
                return false;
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
                + (SKIPPED.get() > 0 ? "；安全模式拦下" + SKIPPED.get() : "")
                + (GATE_SKIPPED.get() > 0 ? "；单项关闭跳过" + GATE_SKIPPED.get() : "")
                + (CAPPED.get() > 0 ? "；⚠ 每tick上限截断" + CAPPED.get() + "次" : "");
    }
}
