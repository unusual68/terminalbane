package com.terminalbane.core;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-M · 2026-10-11】**我方剑→我方傀儡 的豁免通道**（用户指令：让我的剑能打傀儡）。
 *
 * <p>背景：傀儡（{@code SwordWarden}）是"站桩测试靶"，它有一整套防御
 * （{@code isInvulnerableTo=true}、{@code guardAttack/Hurt/Death}、{@code HolderWard.puppetLock} 的
 * 读取/移除/死亡闸）——这些是对**外敌**用的，但也把**自家剑**一起挡住了。
 *
 * <p>本类给出唯一判据：**目标是我方傀儡 ＋ 攻击者是"带我方剑的玩家"＋ 开关 {@code puppetSwordHit}**
 * ⇒ 这一击属"自伤测试"，全部门禁放行（伤害进得去、血能掉、能被打死）。
 *
 * <p>为什么还要 {@link #ownHitRecent}：部分闸（{@code tickDeath}/{@code setHealth}/移除链）**拿不到
 * DamageSource**，所以在我方剑命中时就打一个 500ms 的时间戳，那些闸据此放行。
 */
public final class WardPass {

    /** 我方剑命中次数（自证）。 */
    public static final AtomicLong HITS = new AtomicLong();
    /** 傀儡 UUID → 最近一次被"我方剑"命中的时刻（单调钟）。 */
    private static final com.terminalbane.core.CanonicalMap<Long> LAST_HIT = new com.terminalbane.core.CanonicalMap<Long>();
    /** 时间戳有效期。 */
    private static final long WINDOW_MS = 500L;

    private WardPass() {
    }

    /** 是不是"带我方剑的玩家"（主手或副手）。 */
    public static boolean swordHolder(Entity e) {
        try {
            if (!(e instanceof Player p)) {
                return false;
            }
            ItemStack m = p.getMainHandItem();
            if (m != null && !m.isEmpty() && m.is(com.terminalbane.TerminalBaneMod.BANE_SWORD.get())) {
                return true;
            }
            ItemStack o = p.getOffhandItem();
            return o != null && !o.isEmpty() && o.is(com.terminalbane.TerminalBaneMod.BANE_SWORD.get());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 是不是我方傀儡。 */
    public static boolean ourWarden(Entity e) {
        try {
            return e != null && e.getClass().getName().startsWith("com.terminalbane.entity.SwordWarden");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 这一击是否"我方剑打我方傀儡"（唯一豁免判据）。 */
    public static boolean ownSwordHit(Entity target, DamageSource src) {
        try {
            if (target == null || src == null || !BaneConfig.puppetSwordHit || !ourWarden(target)) {
                return false;
            }
            Entity a = src.getEntity();
            if (a == null) {
                a = src.getDirectEntity();
            }
            return swordHolder(a);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 记一笔"我方剑命中"（供拿不到 DamageSource 的闸使用）。 */
    public static void noteOwnHit(Entity target) {
        try {
            if (target == null) {
                return;
            }
            HITS.incrementAndGet();
            LAST_HIT.put(target.getUUID(), Long.valueOf(TrustedClock.monoMillis()));
            if (LAST_HIT.size() > 256) {
                LAST_HIT.clear();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 近 {@link #WINDOW_MS} 内是否被我方剑打过。 */
    public static boolean ownHitRecent(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            Long t = LAST_HIT.get(e.getUUID());
            return t != null && TrustedClock.monoMillis() - t.longValue() < WINDOW_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "自伤豁免=" + HITS.get();
    }
}
