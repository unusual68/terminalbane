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
    private static final long PREEMPT_COOLDOWN_MS = 10_000L; // 【修966】60s → 10s：一次失败就把整类封 1 分钟，太难杀的目标会变成"永远不再总攻"
    /** 【修1095】指数退避封顶（2 分钟）：再难杀的目标也要留一条"两分钟后还能再试"的口子。 */
    private static final long PREEMPT_COOLDOWN_MAX_MS = 120_000L;

    private AttackRetry() {
    }

    /** 【修899 · 车A/A5】难杀表（回访失败的目标）：下次遇到同一类时首刀就走总攻。 */
    private static final java.util.Set<String> HARD =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final String HARD_FILE = "/storage/emulated/0/FCL/terminalbane-hardtargets.txt";
    private static final java.util.concurrent.atomic.AtomicLong HARD_HITS =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile boolean hardLoaded = false;

    /** 记一个难杀目标（类名｜名字），并落盘；同一目标只记一次日志。 */
    public static void noteHardTarget(String label, String path) {
        try {
            if (label == null || label.isEmpty()) {
                return;
            }
            boolean added = HARD.add(label);
            HARD_HITS.incrementAndGet();
            if (!added) {
                return;
            }
            try (java.io.FileWriter w = new java.io.FileWriter(HARD_FILE, true)) {
                w.write(System.currentTimeMillis() + "\t" + label + "\t" + (path == null ? "-" : path) + "\n");
            } catch (Throwable ignored) {
                /* 允许：落盘失败不影响内存表 */
            }
            GuardEvents.reportThrottled("hardTarget:" + label,
                    "[修899 难杀表] 新增：" + label + "｜路径=" + path + "（下一刀自动总攻）");
        } catch (Throwable t) {
            SilentWatch.note("AttackRetry.noteHardTarget", t);
        }
    }

    /** 目标是不是历史难杀目标（类名匹配即算）。 */
    public static boolean isHardTarget(Entity target) {
        try {
            if (target == null) {
                return false;
            }
            loadHardOnce();
            String cls = target.getClass().getName();
            if (HARD.contains(cls) || HARD.contains(cls + "｜" + target.getName().getString())) {
                return true;
            }
            for (String k : HARD) {
                if (k != null && k.startsWith(cls + "｜")) {
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("AttackRetry.isHardTarget", t);
        }
        return false;
    }

    private static void loadHardOnce() {
        if (hardLoaded) {
            return;
        }
        hardLoaded = true;
        try {
            java.io.File f = new java.io.File(HARD_FILE);
            if (!f.isFile()) {
                return;
            }
            for (String ln : java.nio.file.Files.readAllLines(f.toPath())) {
                if (ln == null || ln.isEmpty()) {
                    continue;
                }
                String[] parts = ln.split("\t");
                if (parts.length >= 2) {
                    HARD.add(parts[1]);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：读不到就当空表 */
        }
    }

    /** 自证行片段。 */
    public static String hardLine() {
        loadHardOnce();
        return "难杀表=" + HARD.size() + "/命中" + HARD_HITS.get();
    }

    public static boolean shouldPreempt(Entity target) {
        try {
            // 【修899】历史难杀目标：首刀即总攻（不必再等连续失败计数）
            if (isHardTarget(target)) {
                return true;
            }
            // 【修899 · 车B/A2】读血/判死被目标自己覆写 ⇒ 常规链对它无效，首刀即总攻
            if (DamagePlan.hardRead(target)) {
                return true;
            }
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
                // 【修1095】固定 10 秒 → 指数退避（10s→20s→40s→80s→120s 封顶）。
                //   为什么：12-03 局里 ThirdParty / IronGolem 每 10 秒就被重新拉出来"总攻"一次，
                //   每次都走一遍深度清理 + 反射扫（单次几十 ms），却一次都没成功 —— 纯烧 tick。
                //   失败次数越多说明这条路对它是死路，应该把机会留给别的打法，而不是死循环重试。
                int steps = (int) Math.min(4L, (pf[0] - PREEMPT_FAIL_LIMIT) / 3L);
                long cd = Math.min(PREEMPT_COOLDOWN_MAX_MS, PREEMPT_COOLDOWN_MS << steps);
                pf[2] = now + cd;
                if (pf[0] > 64L) {
                    pf[0] = 64L;   // 封顶，防 long 溢出与日志噪声
                }
                GuardEvents.reportThrottled("attackRetryPause:" + key,
                        "[A1 失败归因] " + key + " 连续 " + PREEMPT_FAIL_LIMIT
                                + " 次预置总攻仍未成功 ⇒ 暂停该类总攻 " + (cd / 1000L)
                                + " 秒（累计失败 " + pf[0] + " 次；指数退避，换类型/点名策略）");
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
