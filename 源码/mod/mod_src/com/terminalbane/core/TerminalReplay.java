package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1090】**终态回放**——字段回溯机制唯一的击杀用法。
 *
 * <h2>先回答"字段回溯能不能击杀"</h2>
 * <b>纯回溯不能。</b>回溯的定义是"把字段写回旧值"，旧值若是活着的状态，回放多少次都还是活着；
 * 它能做的是**保住击杀链的状态**（封印表/擦除表/幽灵表不被对手一刀抹掉）。
 *
 * <p>但把"回溯"的目标从"旧值"换成"死亡终态"，它就变成了击杀：
 * 先拍一份**已经死透的实体**的字段组合（血量 0 / dead=true / deathTime=20 / 无受击动画），
 * 再把这组值原样"回放"到目标身上。对手自己的 {@code isDeadOrDying()} / 复活判定 /
 * 受伤动画会同时短路——它被自己的逻辑判死，而不是被我们"打"死。
 *
 * <h2>顺序不能反</h2>
 * <ol>
 *   <li><b>先把血写成 0 并验证</b>（{@link HealthFieldProbe} 多路写入）；</li>
 *   <li>血没写动 ⇒ <b>立即放弃</b>，绝不置 {@code dead=true}——
 *       活实体 {@code dead=true} 会让 {@code hurt()} 早退，反而变成无敌（修1089 踩过）；</li>
 *   <li>血确认 ≤0 ⇒ {@link SemanticKill#applyTerminal} 补齐终态 + 发移除包 + discard。</li>
 * </ol>
 *
 * <h2>能力边界</h2>
 * <ul>
 *   <li>只对 {@link OpponentLedger#isOpponent} 点名的第三方实体生效，不碰玩家/友军/原版怪；</li>
 *   <li>{@code getHealth()} 被 override 成 Infinity 的目标：以"血项写进去几项"为准，
 *       写不动就放弃（不会出现"标记了但没死"）；</li>
 *   <li>不触发 {@code die()} 的战利品链（我们只写字段 + discard），所以不会刷掉落；</li>
 *   <li>对手若在自己的 tick 里把 {@code dead} 冲回 false，下一轮会再回放一次（计数可见）。</li>
 * </ul>
 */
public final class TerminalReplay {

    private static final AtomicLong KILLED = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();
    private static final AtomicLong SKIPPED = new AtomicLong();
    /** 【安全】血量读数为非有限（Infinity/NaN）⇒ 不置 dead，改走摘除链。 */
    private static final AtomicLong NONFINITE = new AtomicLong();

    /**
     * 【修1100】同一目标的终态回放冷却（5 秒）。
     * <p>12-03 局实证：外部实体 id=599 血量写不动 ⇒ 每 tick 走一次
     * {@code applyTerminal}，5 秒内刷 10 行"已按终态移除（累计 7/8/9…）"，KILLED 计数也被灌水。
     * 终态字段写一次就够；对手若冲回 false，5 秒后再补一次即可，不需要每 tick 重放。
     */
    private static final java.util.Map<java.util.UUID, Long> TERMINAL_AT =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<java.util.UUID, Long>() {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<java.util.UUID, Long> eldest) {
                    return size() > 256;
                }
            });
    /** 终态重放冷却（毫秒）。 */
    private static final long TERMINAL_GAP_MS = 5000L;

    private TerminalReplay() {
    }

    /**
     * 对点名对手执行终态回放。
     *
     * @return true = 血已归零且终态字段至少写成功一个（目标进入死亡/移除路径）
     */
    public static boolean kill(LivingEntity le) {
        if (!BaneConfig.terminalReplay || le == null) {
            return false;
        }
        try {
            if (le.level() == null || le.level().isClientSide()) {
                return false;
            }
            if (le instanceof net.minecraft.server.level.ServerPlayer) {
                return false;
            }
            if (!OpponentLedger.isOpponent(le)) {
                SKIPPED.incrementAndGet();
                return false;
            }
            // 【修1100】同一目标 5 秒内只回放一次终态（见 TERMINAL_AT 注释）。
            final java.util.UUID uid = le.getUUID();
            final long nowMs = TrustedClock.monoMillis();
            Long lastTerm = TERMINAL_AT.get(uid);
            if (lastTerm != null && nowMs - lastTerm.longValue() < TERMINAL_GAP_MS) {
                return true;
            }

            // ① 血：已经是 0 就跳过；否则多路写 0
            boolean hpZero = false;
            try {
                float before = le.getHealth();
                hpZero = Float.isFinite(before) && before <= 0.0F;
            } catch (Throwable ignored) {
                /* 允许：读不到就当没归零 */
            }
            int wrote = 0;
            if (!hpZero) {
                try {
                    wrote = HealthFieldProbe.writeHealth(le, 0.0F);
                } catch (Throwable ignored) {
                    /* 允许：换硬写 */
                }
                if (wrote == 0) {
                    try {
                        wrote = HealthFieldProbe.hardWriteByValueMatch(le, 0.0F);
                    } catch (Throwable ignored) {
                        /* 允许：下面统一验证 */
                    }
                }
                try {
                    float after = le.getHealth();
                    if (!Float.isFinite(after)) {
                        // 【修1095】★NaN / Infinity 不再"跳过"，改为直接终态移除★
                        //   12-03 局实证：第三方终端实体 血量读数是 NaN。旧实现判"非有限 ⇒ 跳过回放"，
                        //   结果它一局都杀不掉 —— 因为 NaN 参与任何比较都是 false（NaN <= 0 恒 false），
                        //   血量路径对它**永远不可能生效**。
                        //   NaN 本身是比 0 更强的"非活"证据：正常活体不可能把血量算成 NaN。
                        //   这里不再验证血量，直接写终态（dead/deathTime）+ 移除包 + discard ——
                        //   这条路不依赖血量读数，是 NaN 目标唯一的出路。
                        NONFINITE.incrementAndGet();
                        boolean nanOk = SemanticKill.applyTerminal(le);
                        if (nanOk) {
                            TERMINAL_AT.put(uid, Long.valueOf(nowMs));
                            long n = KILLED.incrementAndGet();
                            if (n <= 30L || n % 20L == 0L) {
                                GuardEvents.report("[修1095 非有限终态] " + le.getClass().getSimpleName()
                                        + " id=" + le.getId() + " 血量=" + after
                                        + " ⇒ 已按终态移除（不依赖血量；累计 " + n + "）");
                            }
                            return true;
                        }
                        GuardEvents.reportThrottled("terminal:nonfinite",
                                "[修1095 非有限终态] " + le.getClass().getSimpleName()
                                        + " 血量=" + after + " 且终态字段一个都写不动 ⇒ 交给摘除链（累计 "
                                        + NONFINITE.get() + "）");
                        return false;
                    }
                    hpZero = after <= 0.0F;
                } catch (Throwable ignored) {
                    hpZero = wrote > 0;
                }
            }

            // ② 血没写动 ⇒ 绝不置 dead（否则 hurt() 早退 = 无敌）
            if (!hpZero) {
                long f = FAILED.incrementAndGet();
                // 【修1095】★写不动血的分级升级★
                //   12-03 局实证：外部实体 写入项=0（血量存在自定义容器里，反射一路都够不着），
                //   旧实现每次只打一行日志然后放弃 ⇒ 目标整局站着不掉血。
                //   现在按"同一目标连续失败次数"升级：
                //     第 1~2 次：只记日志（可能只是被对手那一 tick 挡了一下）；
                //     第 3 次起 ：判定"血量路径彻底不通" ⇒ 直接写终态 + 移除包 + discard。
                //   为什么第 3 次才动：applyTerminal 会置 dead=true，活实体 dead=true 会让 hurt() 早退；
                //   只有确认"血量写了一条路都不通"才值得用这条路（否则就是把它变成无敌）。
                int streak = bumpFailStreak(le);
                if (streak >= 3) {
                    boolean term = SemanticKill.applyTerminal(le);
                    if (term) {
                        TERMINAL_AT.put(uid, Long.valueOf(nowMs));
                        long n = KILLED.incrementAndGet();
                        GuardEvents.report("[修1095 写不动升级终态] " + le.getClass().getSimpleName()
                                + " id=" + le.getId() + " 血量连续 " + streak + " 次写不动（写入项=" + wrote
                                + "）⇒ 已按终态移除（累计 " + n + "）");
                        return true;
                    }
                }
                if (f <= 10L || f % 50L == 0L) {
                    GuardEvents.reportThrottled("terminal:fail",
                            "[修1090 终态回放] " + le.getClass().getSimpleName() + " id=" + le.getId()
                                    + " 血量写不动（写入项=" + wrote + "，连续 " + streak
                                    + " 次）⇒ 放弃，不置 dead（累计失败 " + f + "）");
                }
                return false;
            }
            clearFailStreak(le);

            // ③ 终态字段 + 移除通知
            boolean ok = SemanticKill.applyTerminal(le);
            if (!ok) {
                FAILED.incrementAndGet();
                return false;
            }
            long n = KILLED.incrementAndGet();
            TERMINAL_AT.put(uid, Long.valueOf(nowMs));
            if (n <= 30L || n % 20L == 0L) {
                GuardEvents.report("[修1090 终态回放] " + le.getClass().getSimpleName()
                        + " id=" + le.getId() + " ⇒ 血归零+终态字段已回放（对手死亡判定应短路；累计 "
                        + n + "）");
            }
            return true;
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.note("TerminalReplay.kill", t);
            return false;
        }
    }

    public static String summary() {
        return "终态回放=" + KILLED.get()
                + (FAILED.get() > 0L ? "｜失败=" + FAILED.get() : "")
                + (NONFINITE.get() > 0L ? "｜非有限终态=" + NONFINITE.get() : "")
                + (SKIPPED.get() > 0L ? "｜非点名跳过=" + SKIPPED.get() : "");
    }

    /** 【修1095】同一目标的"血量写不动"连续次数（弱引用，实体被 GC 后自动消失）。 */
    private static final java.util.Map<LivingEntity, Integer> FAIL_STREAK =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<LivingEntity, Integer>());

    private static int bumpFailStreak(LivingEntity le) {
        try {
            Integer cur = FAIL_STREAK.get(le);
            int v = (cur == null ? 0 : cur.intValue()) + 1;
            FAIL_STREAK.put(le, Integer.valueOf(v));
            return v;
        } catch (Throwable t) {
            return 1;
        }
    }

    private static void clearFailStreak(LivingEntity le) {
        try {
            FAIL_STREAK.remove(le);
        } catch (Throwable ignored) {
            /* 允许：清理失败只影响下一次的分级判定 */
        }
    }

    public static long killed() {
        return KILLED.get();
    }
}
