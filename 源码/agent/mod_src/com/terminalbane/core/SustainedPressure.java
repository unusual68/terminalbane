package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1274 · 通用做法生命实现 sustained-pressure window】血量层持续施压。
 *
 * <p>问题：对手每 tick 把血回填（"钉血后读回 19.7"）——写一次 0 立刻被拉回。
 * 外部生命实现 的对策：回填到第三个值（每 tick 不变量的签名）时，不硬写一次，而是
 * **按对方自己的回填速率持续施压**，把读数一步步"走"到目标，稳定几 tick 后算成功。
 *
 * <p>本类：{@link #enroll} 登记顽固目标；每 tick 读当前血，写一个递减步长（学外部 EXIT 阶段
 * `maxHealth/60`，下限 1/3），读回验证是否下降；连续若干 tick 稳定下降或归零即摘除登记。
 * 不自旋、不阻塞、每 tick 有总预算上限。
 *
 * <p>对比加强：我方 {@link EntityPressure} 是**属性层**每 16 tick 复核（不动血）；
 * 本类补上**血量层**的按速率施压，两者互补。
 *
 * <p>安全边界：只服务端、非真玩家；弱引用持有目标防泄漏；开关 {@link BaneConfig#sustainedPressure}。
 */
public final class SustainedPressure {

    public static final AtomicLong ENROLLED = new AtomicLong();
    public static final AtomicLong TICKS = new AtomicLong();
    public static final AtomicLong STEPS = new AtomicLong();
    public static final AtomicLong FINISHED = new AtomicLong();

    private static final int MAX_TARGETS = 16;
    private static final int STABLE_TICKS = 3;
    private static final float DECAY_DIV = 60.0F;
    private static final float DECAY_FLOOR = 1.0F / 3.0F;

    private static final class Job {
        final WeakReference<LivingEntity> ref;
        int stable;
        float lastHp = Float.MAX_VALUE;
        /** 【20261223-7】每目标施压间隔：ForceHurt.escalate 整条落地链很重（GT:SustainedPressure 峰 125ms），
         *  此前每 tick 对每个顽固目标都跑；改为 250ms/目标，仍足够压过对方回填。 */
        long lastTryMs;
        Job(LivingEntity e) {
            ref = new WeakReference<LivingEntity>(e);
        }
    }

    private static final List<Job> JOBS = new ArrayList<Job>();

    private SustainedPressure() {
    }

    /** 登记一个顽固目标（写血被回填）。重复登记不叠加。 */
    public static boolean enroll(LivingEntity e) {
        if (!BaneConfig.sustainedPressure || e == null || e.level() == null || e.level().isClientSide()) {
            return false;
        }
        if (e instanceof net.minecraft.world.entity.player.Player p && BaneCore.isRealPlayer(p)) {
            return false;
        }
        synchronized (JOBS) {
            for (Job j : JOBS) {
                if (j.ref.get() == e) {
                    return false;
                }
            }
            if (JOBS.size() >= MAX_TARGETS) {
                return false;
            }
            JOBS.add(new Job(e));
        }
        ENROLLED.incrementAndGet();
        return true;
    }

    /** 每 tick 驱动（GuardTicker 调用）。带总预算，失败/离场即摘除。 */
    public static void tick() {
        if (!BaneConfig.sustainedPressure || JOBS.isEmpty()) {
            return;
        }
        TICKS.incrementAndGet();
        List<Job> snapshot;
        synchronized (JOBS) {
            snapshot = new ArrayList<Job>(JOBS);
        }
        Iterator<Job> it = snapshot.iterator();
        while (it.hasNext()) {
            Job j = it.next();
            LivingEntity e = j.ref.get();
            if (e == null || e.isRemoved() || e.level() == null) {
                remove(j);
                FINISHED.incrementAndGet();
                continue;
            }
            try {
                long nowMs = TrustedClock.monoMillis();
                if (j.lastTryMs != 0L && nowMs - j.lastTryMs < 250L) {
                    continue;
                }
                j.lastTryMs = nowMs;
                // 【20261227】通用手段：若生命真值挂在附着状态对象上，持续施压时同步压它（有则做、无则零成本）。
                try {
                    AttachedStateProbe.suppress(e);
                } catch (Throwable t) {
                    SilentWatch.count("SustainedPressure.attached", t);
                }
                float cur = TrueHealth.health(e);
                if (cur <= 0.01F) {
                    remove(j);
                    FINISHED.incrementAndGet();
                    continue;
                }
                float max = e.getMaxHealth();
                if (Float.isNaN(max) || Float.isInfinite(max) || max <= 0.0F) {
                    max = 20.0F;
                }
                float step = Math.max(DECAY_FLOOR, max / DECAY_DIV);
                // 【20261224 性能】持续施压层自己会每 250ms 再落地一次 ⇒ 关掉本拍的额外连击穿透，
                //   只保留 1 拍（落地链 3 拍 → 1 拍）；避免 16:16 局那样 GT:SustainedPressure 11s/分钟。
                ForceHurt.escalate(e, step, false); // 走完整落地（同步层+字段），不叠连击穿透
                STEPS.incrementAndGet();
                float after = TrueHealth.health(e);
                if (after + 0.01F < cur) {
                    j.stable++;
                    j.lastHp = after;
                } else if (after > j.lastHp + 0.5F) {
                    // 被顶回更高（回填/复活）⇒ 重置稳定计数，继续压
                    j.stable = 0;
                    j.lastHp = after;
                }
                if (j.stable >= STABLE_TICKS) {
                    remove(j);
                    FINISHED.incrementAndGet();
                }
            } catch (Throwable t) {
                SilentWatch.count("SustainedPressure.tick", t);
                remove(j);
            }
        }
    }

    private static void remove(Job j) {
        synchronized (JOBS) {
            JOBS.remove(j);
        }
    }

    public static int pending() {
        synchronized (JOBS) {
            return JOBS.size();
        }
    }

    public static String line() {
        return "持续压=登" + ENROLLED.get() + "/tick" + TICKS.get()
                + "/步" + STEPS.get() + "/成" + FINISHED.get() + "/待" + pending();
    }
}
