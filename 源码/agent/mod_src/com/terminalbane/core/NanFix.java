package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修448-F · NaN 实体朝向修正】。
 *
 * <p><b>为什么</b>：体检在本机日志里抓到
 * {@code [Server thread/ERROR]: Invalid entity rotation: NaN, discarding.} ×2 —— 有实体被写成了
 * NaN 朝向（NaN 朝向会让该实体的渲染/碰撞判定整段发疯，也是"卡顿/幽灵实体"的常见伴生现象）。
 *
 * <p><b>做法</b>：低频（60 秒）扫一遍全维度实体（限量、只碰有限字段），若 {@code yRot/xRot} 不是有限数，
 * 就把它归零并记台账（自证行 {@code NaN修=}）。判据纯数值、不认任何 mod 名。
 */
public final class NanFix {

    /** 修正过的实体数。 */
    public static final AtomicLong FIXED = new AtomicLong();
    /** 扫描轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();
    /** 每轮最多看多少实体（防病态场景）。 */
    private static final int MAX_PER_ROUND = 2000;

    private static volatile long lastMs = 0L;
    private static final long INTERVAL_MS = 60_000L;

    private NanFix() {
    }

    /** 由 GuardTicker 每 tick 调用（内部自带 60 秒节流）。 */
    public static void tick(MinecraftServer server) {
        try {
            if (server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastMs < INTERVAL_MS) {
                return;
            }
            lastMs = now;
            ROUNDS.incrementAndGet();
            int seen = 0;
            int fixed = 0;
            for (ServerLevel lv : server.getAllLevels()) {
                if (lv == null) {
                    continue;
                }
                for (Entity e : lv.getAllEntities()) {
                    if (e == null) {
                        continue;
                    }
                    if (++seen > MAX_PER_ROUND) {
                        break;
                    }
                    boolean bad = false;
                    try {
                        bad = !Float.isFinite(e.getYRot()) || !Float.isFinite(e.getXRot());
                    } catch (Throwable ignored) {
                    }
                    if (!bad) {
                        continue;
                    }
                    try {
                        e.setYRot(0.0F);
                        e.setXRot(0.0F);
                        fixed++;
                        FIXED.incrementAndGet();
                        GuardEvents.reportThrottled("nan448:" + e.getId(),
                                "[修448-F NaN朝向修正] " + e.getType() + " 朝向=NaN ⇒ 已归零（NaN 会让渲染/碰撞判定发疯）");
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (fixed > 0) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                        "[TerminalBane] 【修448-F NaN朝向修正】本轮修正 {} 个实体（共扫 {} 个）", fixed, seen);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "NaN修=" + FIXED.get() + "/扫" + ROUNDS.get();
    }
}