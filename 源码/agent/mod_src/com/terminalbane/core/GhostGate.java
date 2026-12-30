package com.terminalbane.core;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-T · 2026-10-11】**半幽灵闸**——治用户实机反馈：
 * 「篡改型生物渲染没了、{@code /say @e} 与 {@code /forge entity list} 都搜不到他，**但剑还能攻击他**」。
 *
 * <p><b>这是什么状态</b>：目标已经从**世界的实体清单**（命令选择器用的那份）里出去了，
 * 但我们的记忆里还抱着它：{@link KillFinish} 会按类型 + UUID **长期按住**
 * （{@code TypePurge.sweepType} / {@code StoreSentinel.persistUuid}），于是清场链一遍遍"重打"
 * 一个**已经不存在的目标**（日志实证：`类型清场 ×60`、`命中闪电 ×33`、抹消文案反复刷）。
 *
 * <p><b>两道处理</b>：
 * <ol>
 *   <li>{@link #isHalfGhost(Entity)}：还在我们手里、未 {@code isRemoved}，但实体清单里查不到 ⇒ 半幽灵；</li>
 *   <li>{@link #finishHalfGhost(Entity)}：把它从**全部容器**摘掉（{@link StoragePurger#purge}）、
 *       调一次 {@code discard/remove}、并**解除**对它的类型/UUID 按住 ⇒ 我们不再对幽灵输出。</li>
 * </ol>
 *
 * <p>自证 {@code line()}；台账 tag {@code ghostFinish}。
 */
public final class GhostGate {

    /** 半幽灵摘除次数（自证）。 */
    public static final AtomicLong HALF_GHOST = new AtomicLong();
    private static volatile String lastNote = "无";
    private static volatile long lastLog = 0L;

    private GhostGate() {
    }

    /** 半幽灵判据：**命令搜不到，但我们的攻击还能打到**。 */
    public static boolean isHalfGhost(Entity e) {
        try {
            if (e == null
                    || e instanceof net.minecraft.world.entity.item.ItemEntity
                    || e instanceof net.minecraft.world.entity.ExperienceOrb) {
                return false; // 【修1284】掉落物/经验球不按半幽灵处理（会被 discard ⇒ 永远捡不起来）
            }
            // 【P0-2】两种都要收：①字段已 removed 但仍在 level（半幽灵）；②字段未 removed 但命令搜不到。
            boolean inLevel = BaneCore.stillInLevel(e);
            return e.isRemoved() ? inLevel : !inLevel;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 收尾：全容器摘除 + 解除按住（不再对幽灵输出）。 */
    public static boolean finishHalfGhost(Entity e) {
        try {
            long n = HALF_GHOST.incrementAndGet();
            Level lv = e.level();
            String type = null;
            String cls = "?";
            try {
                type = e.getClass().getName();
                cls = e.getType().toString();
            } catch (Throwable ignored) {
            }
            boolean purged = false;
            try {
                if (lv != null) {
                    purged = StoragePurger.purge(lv, e);
                }
            } catch (Throwable ignored) {
            }
            try {
                e.discard();
            } catch (Throwable ignored) {
            }
            try {
                e.remove(Entity.RemovalReason.KILLED);
            } catch (Throwable ignored) {
            }
            // 关键：解除我们对它的"按住"，否则类型清场会一代代重打这个已经不存在的目标
            try {
                StoreSentinel.releaseUuid(e.getUUID());
            } catch (Throwable ignored) {
            }
            if (type != null) {
                try {
                    TypePurge.sweepType(type, 0L);
                } catch (Throwable ignored) {
                }
            }
            boolean gone = !BaneCore.stillInLevel(e);
            lastNote = cls + "（第 " + n + " 次，容器摘除=" + (purged ? "是" : "否") + "，离表=" + (gone ? "是" : "否") + "）";
            try {
                ActionLedger.record("ghostFinish", "半幽灵收尾：" + cls
                        + "｜命令搜不到但仍在我们的记忆里 ⇒ 已全容器摘除 + 解除按住（不再对幽灵输出）");
            } catch (Throwable ignored) {
            }
            long now = TrustedClock.monoMillis();
            if (now - lastLog > 3000L) {
                lastLog = now;
                GuardEvents.reportThrottled("ghostFinish:" + cls,
                        "[修626-T 半幽灵收尾] " + cls + " 已不在世界实体清单（命令搜不到），但我们的攻击仍能取到它"
                                + " ⇒ 已从全部容器摘除 + 解除类型/UUID 按住（停止对幽灵输出；第 " + n + " 次）");
            }
            return gone;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 一行摘要（core 侧反射读取）。 */
    public static String line() {
        return "半幽灵收尾=" + HALF_GHOST.get() + "（最近：" + lastNote + "）";
    }
}
