package com.terminalbane.core;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修803】幽灵实体巡检（学自对手的 {@code HiddenEntityScanner}）。
 *
 * <p>对手的思路是"扫隐藏实体"，但那个能力靠 native/深度反射。本类只做**公开 API 能确证的两类**：
 * <ol>
 *   <li><b>半幽灵</b>：{@code isRemoved()} 为真、但实体仍在 level 里（`levelCallback` 被换空的经典后果）；</li>
 *   <li><b>死而不消</b>：血量 ≤ 0 却 `isRemoved()` 仍为假、还在 tick（被拦了死亡/移除）。</li>
 * </ol>
 * 这两类正是"我方显示已杀了、对方还在动"的直接原因，也是 {@code KillService} 反复重试的对象。
 *
 * <p>本类**只统计 + 记账**，不动手（动手在 `KillService` / `StoragePurger`，避免两处同时改状态）。
 * 周期由 {@code GuardTicker} 每 5 秒调一次。
 */
public final class HiddenEntityScanner {

    public static final AtomicLong HALF_GHOST = new AtomicLong();
    public static final AtomicLong UNDEAD = new AtomicLong();
    public static final AtomicLong ROUNDS = new AtomicLong();
    /** 单轮扫描上限（防对手用实体洪水把巡检自己拖死）。 */
    private static final int MAX_SCAN = 4000;

    private HiddenEntityScanner() {
    }

    /** 扫一个服务端维度；返回本轮发现的可疑实体数。 */
    public static int scan(ServerLevel level) {
        if (level == null || ModeGate.observationOnly()) {
            return 0;
        }
        int found = 0;
        int n = 0;
        try {
            for (Entity e : level.getAllEntities()) {
                if (++n > MAX_SCAN) {
                    break;
                }
                if (e == null) {
                    continue;
                }
                boolean inLevel = BaneCore.stillInLevel(e);
                if (!inLevel) {
                    continue;
                }
                String kind = null;
                if (e.isRemoved()) {
                    kind = "半幽灵";
                    HALF_GHOST.incrementAndGet();
                } else if (e instanceof LivingEntity le && le.getHealth() <= 0.0F && le.isAlive()) {
                    kind = "死而不消";
                    UNDEAD.incrementAndGet();
                }
                if (kind == null) {
                    continue;
                }
                found++;
                if (found <= 3) {
                    ActionLedger.record("修803 幽灵实体", kind + "：" + e.getType().toShortString()
                            + " id=" + e.getId() + " 位置=" + e.blockPosition());
                }
            }
            ROUNDS.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("HiddenEntityScanner.scan", t);
        }
        return found;
    }

    public static String line() {
        return "幽灵巡检：半幽灵 " + HALF_GHOST.get() + " ｜ 死而不消 " + UNDEAD.get()
                + " ｜ 轮次 " + ROUNDS.get();
    }
}
