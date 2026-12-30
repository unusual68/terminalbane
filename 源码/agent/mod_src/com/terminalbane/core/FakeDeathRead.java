package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修737 · 通用做法】假死读数：让目标"读血量恒为 0"，由引擎自己走死亡流程。
 *
 * <p><b>为什么值得学</b>：它**不改目标的任何真实状态**，只让 {@code getHealth()} 返回 0
 * （由 {@code FakeDeathReadMixin} 在 HEAD 处返回）。引擎因此判它已死 → {@code tickDeath → remove}，
 * 整条路径都在原版里跑，不经过目标的 {@code hurt / die / setHealth}，所以"免伤/免死事件取消"
 * 这类防御对它无效（外部模组 {@code ZeroHealthMixin} + {@code HealthPower} 同款思路）。
 *
 * <p><b>边界</b>：只对**处决链点名过的目标**标记；真玩家不标；TTL 到期自动失效；
 * 关掉 {@code fakeDeathRead} 立即整体失效（mixin 每帧只做一次静态布尔 + 空表判断）。
 */
public final class FakeDeathRead {

    private static final TtlRegistry REG = new TtlRegistry(4096);
    public static final AtomicLong MARKS = new AtomicLong();
    public static final AtomicLong HITS = new AtomicLong();
    public static final AtomicLong SKIPPED_PLAYER = new AtomicLong();
    public static final AtomicLong SKIPPED_OURS = new AtomicLong();

    private FakeDeathRead() {
    }

    /** 标记目标"接下来 N tick 读血量恒为 0"。 */
    public static void mark(LivingEntity target) {
        if (!BaneConfig.fakeDeathRead || target == null) {
            return;
        }
        try {
            if (BaneCore.isRealPlayer(target)) {
                SKIPPED_PLAYER.incrementAndGet();
                return;
            }
            // 我方受保护实体（归零兽/剑御傀儡/假人/真·假玩家）绝不入册：
            // 一旦把自家实体读成 0 血，引擎会把它判死 —— 那是自伤，不是处决。
            if (CallbackGuard.isProtected(target)) {
                SKIPPED_OURS.incrementAndGet();
                return;
            }
            REG.mark(target.getUUID(), now(target), BaneConfig.fakeDeathReadTicks);
            MARKS.incrementAndGet();
        } catch (Throwable ignored) {
            SilentWatch.count("FakeDeathRead#mark", ignored);
        }
    }

    /** getHealth 的 HEAD 会调这里；必须极快：先看开关、再看空表。 */
    public static boolean readsZero(LivingEntity target) {
        if (!BaneConfig.fakeDeathRead || REG.size() == 0 || target == null) {
            return false;
        }
        try {
            boolean r = REG.reads(target.getUUID(), now(target));
            if (r) {
                HITS.incrementAndGet();
            }
            return r;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static long now(LivingEntity target) {
        try {
            return target.level().getGameTime();
        } catch (Throwable t) {
            return System.currentTimeMillis() / 50L;
        }
    }

    public static int active() {
        return REG.size();
    }

    public static String summary() {
        return "假死读数：标记 " + MARKS.get() + " / 命中 " + HITS.get()
                + " / 跳过玩家 " + SKIPPED_PLAYER.get() + " / 在册 " + REG.size()
                + (BaneConfig.fakeDeathRead ? "" : "（已关）");
    }
}
