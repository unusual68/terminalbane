package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修737 · 通用做法：SelectorHide】让处决目标对指令选择器隐形。
 *
 * <p><b>为什么值得学</b>：删不掉/还站着的目标如果仍出现在 {@code @e} 里，对手可以用
 * {@code /kill @e}、{@code execute as @e}、{@code /data get entity @e} 把它"找回来"，
 * 或拿选择器结果当反作弊判据。把它从选择器结果里摘掉，能切断这一整类恢复/探测路径。
 *
 * <p><b>边界</b>：只对处决链点名过的非玩家目标；TTL 到期自动恢复；不动实体表、不发任何包，
 * 因此不影响渲染/碰撞（与 外部模组 的 select-hidden 同口径）。真玩家永不入册
 * （避免把玩家从 {@code @a} 这类选择器里摘掉，造成误伤）。
 */
public final class SelectorHide {

    private static final TtlRegistry REG = new TtlRegistry(4096);
    public static final AtomicLong HIDES = new AtomicLong();
    public static final AtomicLong FILTERED = new AtomicLong();

    private SelectorHide() {
    }

    public static void hide(Entity target) {
        if (!BaneConfig.selectorHide || target == null) {
            return;
        }
        try {
            if (target instanceof Player) {
                return;
            }
            // 我方实体不藏：归零兽/傀儡要能被 /say @e、execute as @e 找到（我们自己的救援/诊断依赖它）。
            if (CallbackGuard.isProtected(target)) {
                return;
            }
            REG.mark(target.getUUID(), now(target), BaneConfig.selectorHideTicks);
            HIDES.incrementAndGet();
        } catch (Throwable ignored) {
            SilentWatch.count("SelectorHide#hide", ignored);
        }
    }

    /** 供 EntitySelector 的 RETURN 过滤器调用。 */
    public static boolean hidden(Entity target) {
        if (!BaneConfig.selectorHide || target == null) {
            return false;
        }
        try {
            if (KillStateTable.isErased(target)) {
                FILTERED.incrementAndGet();
                return true;
            }
            if (REG.size() == 0) {
                return false;
            }
            boolean r = REG.reads(target.getUUID(), now(target));
            if (r) {
                FILTERED.incrementAndGet();
            }
            return r;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static long now(Entity target) {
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
        return "选择器隐形：标记 " + HIDES.get() + " / 已过滤 " + FILTERED.get()
                + " / 在册 " + REG.size() + (BaneConfig.selectorHide ? "" : "（已关）");
    }
}
