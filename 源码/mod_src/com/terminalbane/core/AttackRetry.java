package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.Entity;

/**
 * 【A1 · 2026-10-19】**失败归因驱动升级**：同一类目标连续打不死时，下一刀先换招，而不是重复同一条链。
 *
 * <p>背景：{@code BaneCore.execute} 是“拆壳→伤害→移除→收尾”的固定顺序；如果对手恰好卡在某一层
 * （比如 hurt 被取消、removed 被拦），下一刀还是同一顺序 ⇒ 永远卡在同一层。
 *
 * <p>做法（只加“换招”，不加伤害）：
 * <ul>
 *   <li>每次 {@code execute} 结束按三态记账：KILLED 清零；DAMAGED（打伤未杀）/ NO_EFFECT 累计（15 秒窗口）；</li>
 *   <li>同类目标累计失败 ≥2 ⇒ 下一次处决**先调 {@link Suppressor#hardAssault}**（总攻：拆回调/拆登记/换容器），
 *       再走常规链；</li>
 *   <li>这条只在“已经证明打不死”时触发，正常目标零开销。</li>
 * </ul>
 */
public final class AttackRetry {

    private static final long WINDOW_MS = 15_000L;
    private static final int THRESHOLD = 2;
    /** 类名 → [失败次数, 最近失败时刻]。 */
    private static final Map<String, long[]> FAILS = new ConcurrentHashMap<>();
    public static final AtomicLong PREEMPTED = new AtomicLong();
    public static final AtomicLong FAIL_NOTED = new AtomicLong();
    // 【2026-10-20】A1 计量：预置总攻的成败/耗时/连续失败暂停（不再只记“预置了几次”）。
    public static final AtomicLong PREEMPT_OK = new AtomicLong();
    public static final AtomicLong PREEMPT_FAIL = new AtomicLong();
    public static final AtomicLong PREEMPT_MS = new AtomicLong();
    public static final AtomicLong PREEMPT_BLOCKED = new AtomicLong();
    /** 【2026-10-21】打伤但没杀死次数（A1 三态的中间态；不再当成功）。 */
    public static final AtomicLong DAMAGE_ONLY = new AtomicLong();
    /** 类名 → [连续预置失败次数, 最近时刻, 暂停到ms]。 */
    private static final Map<String, long[]> PREEMPT_FAILS = new ConcurrentHashMap<>();
    private static final int PREEMPT_FAIL_LIMIT = 3;
    private static final long PREEMPT_COOLDOWN_MS = 60_000L;

    private AttackRetry() {
    }

    public static boolean shouldPreempt(Entity target) {
        try {
            if (target == null) {
                return false;
            }
            String key = target.getClass().getName();
            long now = TrustedClock.monoMillis();
            // 【2026-10-20】连续 3 次“预置总攻仍失败” ⇒ 该类暂停 60 秒，不再无限重试同一条升级路。
            long[] pf = PREEMPT_FAILS.get(key);
            if (pf != null && pf[2] > now) {
                PREEMPT_BLOCKED.incrementAndGet();
                return false;
            }
            if (pf != null && pf[2] != 0L && now >= pf[2]) {
                pf[0] = 0L;
                pf[2] = 0L;
            }
            long[] v = FAILS.get(key);
            if (v == null) {
                return false;
            }
            return v[0] >= THRESHOLD && now - v[1] <= WINDOW_MS;
        } catch (Throwable ignored) {
            return false; // 失败即不预置（保守：不额外动刀）
        }
    }

    public static void noteFailure(Entity target) {
        try {
            if (target == null) {
                return;
            }
            String key = target.getClass().getName();
            long now = TrustedClock.monoMillis();
            long[] v = FAILS.computeIfAbsent(key, k -> new long[]{0L, now});
            if (now - v[1] > WINDOW_MS) {
                v[0] = 0L;
            }
            v[0]++;
            v[1] = now;
            FAIL_NOTED.incrementAndGet();
            if (v[0] >= THRESHOLD && v[0] == THRESHOLD) {
                GuardEvents.reportThrottled("attackRetry:" + key,
                        "[A1 失败归因] " + key + " 连续 " + THRESHOLD + " 次处决未成功 ⇒ 下一刀先总攻拆基础设施");
            }
            if (FAILS.size() > 128) {
                FAILS.entrySet().removeIf(e -> now - e.getValue()[1] > WINDOW_MS);
            }
        } catch (Throwable ignored) {
            /* 允许：记账失败不影响处决链 */
        }
    }

    public static void noteSuccess(Entity target) {
        try {
            if (target != null) {
                FAILS.remove(target.getClass().getName());
            }
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响处决链 */
        }
    }

    /** 预置总攻发生次数（自证用）。 */
    public static void notePreempted() {
        PREEMPTED.incrementAndGet();
    }

    /** 【2026-10-21】记一次“打伤但没杀死”（A1 三态中间态）。 */
    public static void noteDamaged() {
        DAMAGE_ONLY.incrementAndGet();
    }

    /** 【2026-10-20】预置总攻的结果记账：成功清零，连续 3 次失败 ⇒ 该类暂停 60 秒。 */
    public static void notePreemptResult(Entity target, boolean success, double elapsedMs) {
        try {
            if (target == null) {
                return;
            }
            if (elapsedMs > 0.0D && elapsedMs < 60_000.0D) {
                PREEMPT_MS.addAndGet((long) elapsedMs);
            }
            String key = target.getClass().getName();
            if (success) {
                PREEMPT_OK.incrementAndGet();
                PREEMPT_FAILS.remove(key);
                return;
            }
            PREEMPT_FAIL.incrementAndGet();
            long now = TrustedClock.monoMillis();
            long[] pf = PREEMPT_FAILS.computeIfAbsent(key, k -> new long[]{0L, now, 0L});
            pf[0]++;
            pf[1] = now;
            if (pf[0] >= PREEMPT_FAIL_LIMIT) {
                pf[2] = now + PREEMPT_COOLDOWN_MS;
                GuardEvents.reportThrottled("attackRetryPause:" + key,
                        "[A1 失败归因] " + key + " 连续 " + PREEMPT_FAIL_LIMIT
                                + " 次预置总攻仍未成功 ⇒ 暂停该类总攻 60 秒（换类型/点名策略，不再无限重试）");
            }
            if (PREEMPT_FAILS.size() > 128) {
                PREEMPT_FAILS.entrySet().removeIf(e -> now - e.getValue()[1] > WINDOW_MS * 4);
            }
        } catch (Throwable ignored) {
            /* 允许：计量失败不影响处决链 */
        }
    }

    public static String line() {
        try {
            long n = PREEMPTED.get();
            long avg = n <= 0 ? 0L : PREEMPT_MS.get() / Math.max(1L, PREEMPT_OK.get() + PREEMPT_FAIL.get());
            return "失败升级=预置" + n + "/成功" + PREEMPT_OK.get() + "/失败" + PREEMPT_FAIL.get()
                    + "/打伤未杀" + DAMAGE_ONLY.get()
                    + "/均" + avg + "ms/暂停" + PREEMPT_BLOCKED.get()
                    + "（在案 " + FAILS.size() + " 类/记账" + FAIL_NOTED.get() + "）";
        } catch (Throwable t) {
            return "失败升级=?";
        }
    }
}
