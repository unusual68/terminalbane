package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1086】**处决分级队列**：预算被打满时，按威胁度而不是先来后到排队。
 *
 * <h2>问题（12-03 局实证）</h2>
 * 旧逻辑 {@code BaneCore.noteReentry(target)} 是 FIFO：一 tick 里 某技能实体 / ThirdParty /
 * 杂兵一起进来，谁先排谁先打。日志里
 * <pre>
 * [修976 攻击预算] 本 tick 已花满 120ms ⇒ 目标排队到下一刀｜目标=某技能实体
 * [修976 攻击预算] 本 tick 已花满 120ms ⇒ 目标排队到下一刀｜目标=ThirdParty
 * </pre>
 * 反复出现——真正威胁玩家的目标被杂兵挤在后面。
 *
 * <h2>做法</h2>
 * <ul>
 *   <li><b>分档</b>：{@code removed=true 但仍在表} / 血量 ≤ 0 ⇒ <b>轻档</b>（只走摘除，成本 μs 级）；
 *       其余 ⇒ <b>重档</b>（全链处决，成本 ms 级）；</li>
 *   <li><b>配额</b>：每 tick 重档 1 个 + 轻档 8 个（轻档不会把预算吃满，重档一个就到 120ms 量级）；</li>
 *   <li><b>排序</b>：威胁分 = 正在攻击玩家(1000) + 玩家距离(0..200) + 残血(0..100) +
 *       点名对手(50) + 等待时长(0..99，防饿死)；</li>
 *   <li><b>寿命</b>：3 秒没人取走就丢（与 {@code BaneCore.REENTRY_TTL_MS} 同口径，防 Entity 强引用常驻）。</li>
 * </ul>
 *
 * <p>由 {@link GuardTicker#tick} 每 tick 驱动；队列本身不持锁、不阻塞，异常全吞。
 */
public final class ExecutionQueue {

    private static final int MAX = 64;
    private static final long TTL_MS = 3000L;
    private static final int HEAVY_PER_TICK = 1;
    private static final int LIGHT_PER_TICK = 8;
    /** 【修1086】重档最小间隔：全链处决单次几十 ms，20 次/s 会把 tick 吃光 ⇒ 最多 4 次/s。 */
    private static final long HEAVY_GAP_MS = 250L;
    /** 同一目标连续重档次数上限：超过就认定"全链打不死"，降级为只摘除（防 250ms 一次的无限循环）。 */
    private static final int HEAVY_MAX_TRIES = 3;

    private static final ConcurrentLinkedQueue<Entry> QUEUE = new ConcurrentLinkedQueue<>();
    private static final java.util.Map<java.util.UUID, Integer> HEAVY_TRIES =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile long nextHeavyAtMs = 0L;
    private static final AtomicLong ENQUEUED = new AtomicLong();
    private static final AtomicLong DROPPED = new AtomicLong();
    private static final AtomicLong HEAVY_DONE = new AtomicLong();
    private static final AtomicLong LIGHT_DONE = new AtomicLong();

    /** 本轮正在执行（防 tick 内递归入队）。 */
    private static final ThreadLocal<Boolean> BUSY = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static final class Entry {
        final Entity target;
        final Player actor;
        final long atMs;
        final int score;
        final boolean heavy;

        Entry(Entity target, Player actor, long atMs, int score, boolean heavy) {
            this.target = target;
            this.actor = actor;
            this.atMs = atMs;
            this.score = score;
            this.heavy = heavy;
        }
    }

    private ExecutionQueue() {
    }

    /**
     * 预算不足时把目标交给我们排队（替代 {@code BaneCore.noteReentry} 的 FIFO）。
     *
     * @param target 目标
     * @param actor  攻击者（可空；轻档不需要）
     */
    public static void defer(Entity target, Player actor) {
        try {
            if (target == null || target.level() == null) {
                return;
            }
            if (QUEUE.size() >= MAX) {
                DROPPED.incrementAndGet();
                return;
            }
            long now = TrustedClock.monoMillis();
            boolean heavy = !isLight(target);
            int score = threatScore(target, actor);
            QUEUE.add(new Entry(target, actor, now, score, heavy));
            ENQUEUED.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("ExecutionQueue.defer", t);
        }
    }

    /** 每 tick 驱动：先清过期，再按配额取最高分执行。 */
    public static void tick() {
        if (QUEUE.isEmpty()) {
            return;
        }
        if (BUSY.get()) {
            return;
        }
        BUSY.set(Boolean.TRUE);
        try {
            long now = TrustedClock.monoMillis();
            pruneExpired(now);
            if (now >= nextHeavyAtMs) {
                for (int i = 0; i < HEAVY_PER_TICK; i++) {
                    Entry heavy = pick(true);
                    if (heavy == null) {
                        break;
                    }
                    runHeavy(heavy);
                    nextHeavyAtMs = TrustedClock.monoMillis() + HEAVY_GAP_MS;
                }
            }
            for (int i = 0; i < LIGHT_PER_TICK; i++) {
                Entry light = pick(false);
                if (light == null) {
                    break;
                }
                runLight(light);
            }
        } catch (Throwable t) {
            SilentWatch.note("ExecutionQueue.tick", t);
        } finally {
            BUSY.set(Boolean.FALSE);
        }
    }

    // ---------------------------------------------------------------- 内部

    private static void pruneExpired(long now) {
        Iterator<Entry> it = QUEUE.iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            if (e.target == null || e.target.level() == null) {
                it.remove();
                DROPPED.incrementAndGet();
                continue;
            }
            if (now - e.atMs > TTL_MS) {
                it.remove();
                DROPPED.incrementAndGet();
            }
        }
    }

    /** 取分数最高的一个（队列 ≤64，线性扫描比堆更简单、无并发坑）。 */
    private static Entry pick(boolean heavy) {
        Entry best = null;
        for (Entry e : QUEUE) {
            if (e.heavy != heavy) {
                continue;
            }
            if (best == null || e.score > best.score) {
                best = e;
            }
        }
        if (best != null) {
            QUEUE.remove(best);
        }
        return best;
    }

    private static void runHeavy(Entry e) {
        try {
            java.util.UUID id = e.target.getUUID();
            int tries = HEAVY_TRIES.merge(id, Integer.valueOf(1), Integer::sum).intValue();
            if (tries > HEAVY_MAX_TRIES) {
                // 连续 3 次全链都没打死 ⇒ 不再重复全链（那是 250ms 一次的空转）。
                // 【修1090】先试"终态回放"（血写 0 验证 + dead/deathTime 整组），
                //   成了就是真击杀；不成再退回语义摘除 + 摘除。
                if (HEAVY_TRIES.size() > 256) {
                    HEAVY_TRIES.clear();
                }
                boolean replayed = false;
                try {
                    if (e.target instanceof net.minecraft.world.entity.LivingEntity le) {
                        replayed = TerminalReplay.kill(le);
                    }
                } catch (Throwable ignored) {
                    /* 允许：回放失败退回旧路径 */
                }
                if (!replayed) {
                    SemanticKill.markDead(e.target);
                }
                KillService.eraseAndReport(e.target, false);
                LIGHT_DONE.incrementAndGet();
                return;
            }
            KillContext.nextTrigger("queue"); // 【修1131】标注出手来源
            boolean ok = BaneCore.execute(e.target, e.actor);
            HEAVY_DONE.incrementAndGet();
            if (!ok) {
                // 全链没打成 ⇒ 至少做一次语义摘除兜底（下一 tick 轻档会收尾）
                SemanticKill.markDead(e.target);
            } else {
                HEAVY_TRIES.remove(id);
            }
        } catch (Throwable t) {
            SilentWatch.note("ExecutionQueue.heavy", t);
        }
    }

    private static void runLight(Entry e) {
        try {
            KillService.eraseAndReport(e.target, false);
            LIGHT_DONE.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("ExecutionQueue.light", t);
        }
    }

    /** 轻档判据：已在移除路径上、或血量已经归零 —— 只差最后一下摘除。 */
    private static boolean isLight(Entity t) {
        try {
            if (t.isRemoved()) {
                return true;
            }
            if (t instanceof LivingEntity le) {
                float hp = le.getHealth();
                return Float.isFinite(hp) && hp <= 0.0F;
            }
        } catch (Throwable ignored) {
            /* 允许：读不到就按重档处理 */
        }
        return false;
    }

    /** 威胁分：谁最可能弄死玩家，谁先挨刀。 */
    private static int threatScore(Entity t, Player actor) {
        int score = 0;
        try {
            if (t instanceof Mob m && m.getTarget() instanceof Player) {
                score += 1000;
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            Player near = actor;
            if (near == null || near.level() != t.level()) {
                near = t.level().getNearestPlayer(t, 24.0D);
            }
            if (near != null) {
                double d = Math.sqrt(Math.max(0.0D, t.distanceToSqr(near)));
                score += (int) Math.max(0.0D, 200.0D * (1.0D - Math.min(d, 24.0D) / 24.0D));
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            if (t instanceof LivingEntity le) {
                float max = Math.max(1.0F, le.getMaxHealth());
                float hp = le.getHealth();
                if (Float.isFinite(hp)) {
                    score += (int) Math.max(0.0F, 100.0F * (1.0F - Math.min(hp, max) / max));
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            if (OpponentLedger.isOpponent(t)) {
                score += 50;
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        score += Math.min(99, Math.max(0, t.tickCount));
        return score;
    }

    /** 供桥/APK 健康面板读取。 */
    public static String summary() {
        return "处决队列=" + QUEUE.size() + "（入队=" + ENQUEUED.get() + "｜重档完成=" + HEAVY_DONE.get()
                + "｜轻档完成=" + LIGHT_DONE.get() + "｜过期/丢弃=" + DROPPED.get() + "）";
    }

    public static int size() {
        return QUEUE.size();
    }

    public static long[] stats() {
        return new long[]{QUEUE.size(), ENQUEUED.get(), HEAVY_DONE.get(), LIGHT_DONE.get(), DROPPED.get()};
    }

    /** 测试/换世界清理。 */
    public static void clear() {
        QUEUE.clear();
    }

    /** 当前排队的快照（诊断用，最多 8 条）。 */
    public static List<String> snapshot() {
        List<String> out = new ArrayList<>();
        try {
            for (Entry e : QUEUE) {
                if (out.size() >= 8) {
                    break;
                }
                out.add((e.heavy ? "重" : "轻") + "｜" + e.score + "｜"
                        + (e.target == null ? "?" : e.target.getName().getString()));
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return out;
    }
}
