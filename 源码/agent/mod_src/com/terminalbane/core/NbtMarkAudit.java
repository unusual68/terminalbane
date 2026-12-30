package com.terminalbane.core;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修693c · A5】**NBT 保护标记审计 + 精确清除**（处决前）。
 *
 * <p>对手证据（docs/75 §5）：第三方模组会把死亡/守护语义的布尔标记写进实体
 * {@code PersistentData}，用来影响它自己的死亡/护体判定。
 *
 * <p>判据：**键名语义**匹配（含 dead/death/guardian/undying 语义）；对**非玩家**目标：
 * 命中 ⇒ 记台账 + 删键（在写血/死亡链之前，让对方"我已经死了/我被保护"的标记失效）。
 *
 * <p>【修695】对**玩家**目标改为**只读审计**（不删玩家 NBT）：{@link #auditPlayer} 每玩家最多 60s 一次，
 * 命中只记台账 + 告警。理由：玩家自己的存档数据不该由我们擅自改写；而"对手给玩家写保护标记"
 * 这件事必须可见（第三方模组会把保护标记写进玩家 {@code PlayerPersisted}）。
 *
 * <p>诚实边界：自定义 {@code SavedData}、不在实体 {@code PersistentData} 里的保护标记
 * 仍需各自适配（docs/15 §五 E 行）。
 */
public final class NbtMarkAudit {

    private static final AtomicLong CHECKED = new AtomicLong();
    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong CLEARED = new AtomicLong();
    /** 【修695】玩家只读审计：查过多少玩家、命中多少次（0 也显示，证明判据被接线）。 */
    private static final AtomicLong PLAYER_CHECKS = new AtomicLong();
    private static final AtomicLong PLAYER_HITS = new AtomicLong();
    private static final java.util.Map<java.util.UUID, Long> LAST_PLAYER_AUDIT =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();
    private static final long PLAYER_AUDIT_MS = 60000L;

    /** 通用保护标记判据：键名含死亡/守卫/不死语义。 */
    private static boolean looksLikeProtectionMark(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        String k = key.toLowerCase(java.util.Locale.ROOT);
        return k.contains("dead") || k.contains("death") || k.contains("guardian")
                || k.contains("undying");
    }

    /** 收集当前 NBT 里所有符合通用保护标记判据的键。 */
    private static java.util.List<String> markKeys(net.minecraft.nbt.CompoundTag tag) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (tag == null) {
            return out;
        }
        for (String key : tag.getAllKeys()) {
            if (looksLikeProtectionMark(key)) {
                out.add(key);
            }
        }
        return out;
    }

    private NbtMarkAudit() {
    }

    /** 处决前调用：命中已知保护标记 ⇒ 删键 + 记账（只对非玩家；玩家走 {@link #auditPlayer} 只读）。 */
    public static void strike(Entity target) {
        try {
            if (target == null) {
                return;
            }
            if (target instanceof net.minecraft.world.entity.player.Player player) {
                auditPlayer(player);
                return;
            }
            CHECKED.incrementAndGet();
            CompoundTag tag = target.getPersistentData();
            if (tag == null || tag.isEmpty()) {
                return;
            }
            boolean hit = false;
            for (String key : markKeys(tag)) {
                hit = true;
                tag.remove(key);
                CLEARED.incrementAndGet();
            }
            if (hit) {
                HITS.incrementAndGet();
                String cls = target.getClass().getName();
                GuardEvents.reportThrottled("nbtmark:" + cls,
                        "[修693c A5] 目标携带 NBT 保护标记 ⇒ 处决前已清除（" + cls + "）");
                ActionLedger.record("nbtMarkClear", cls);
            }
        } catch (Throwable t) {
            SilentWatch.note("NbtMarkAudit.strike", t);
        }
    }

    /**
     * 【修695】对**玩家**做只读审计（绝不改玩家 NBT）。
     *
     * <p>由 {@code BaneGuard.onPlayerTick} 每 tick 调用，内部按玩家 60s 节流；开销只有一次 UUID map 查找。
     * 命中即记台账 + 告警，让"对手正在给我写保护标记"可见。
     */
    public static void auditPlayer(net.minecraft.world.entity.player.Player p) {
        try {
            if (p == null) {
                return;
            }
            long now = System.currentTimeMillis();
            Long last = LAST_PLAYER_AUDIT.get(p.getUUID());
            if (last != null && now - last.longValue() < PLAYER_AUDIT_MS) {
                return;
            }
            LAST_PLAYER_AUDIT.put(p.getUUID(), Long.valueOf(now));
            PLAYER_CHECKS.incrementAndGet();
            CompoundTag tag = p.getPersistentData();
            if (tag == null || tag.isEmpty()) {
                return;
            }
            boolean hit = false;
            for (String key : markKeys(tag)) {
                hit = true;
                GuardEvents.reportThrottled("nbtmark.player:" + p.getUUID() + ":" + key,
                        "[修695 A5] 护体玩家携带 NBT 保护标记（只审计，不修改）："
                                + p.getName().getString() + " @ " + key);
            }
            if (hit) {
                PLAYER_HITS.incrementAndGet();
                ActionLedger.record("nbtMarkPlayer", "玩家携带 NBT 保护标记（只读）：" + p.getUUID());
            }
        } catch (Throwable t) {
            SilentWatch.note("NbtMarkAudit.auditPlayer", t);
        }
    }

    /** 自证行（每局进世界一行，0 也显示 ⇒ 证明判据被接线）。 */
    public static String line() {
        return "NBT保护标记=查" + CHECKED.get() + "/命中" + HITS.get() + "/清" + CLEARED.get()
                + "/玩家查" + PLAYER_CHECKS.get() + "/玩家命中" + PLAYER_HITS.get();
    }
}
