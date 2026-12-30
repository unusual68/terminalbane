package com.terminalbane.core;

/** Pure lifecycle predicates shared by the server coordinator and offline regression tests. */
public final class PlayerLifecyclePolicy {
    private PlayerLifecyclePolicy() { }

    public static boolean shouldBlockDeath(boolean serverPlayer, boolean online,
                                           boolean ownSwordHit, boolean defenseEnabled,
                                           boolean hasPact, boolean protectedNow) {
        return serverPlayer && online && !ownSwordHit && defenseEnabled && hasPact && protectedNow;
    }

    /** FakePlayer 防护：无连接、持我方剑、防御开 ⇒ 走受控恢复；不进入在线会话状态机。 */
    public static boolean shouldBlockFakePlayerDeath(boolean fakePlayer, boolean defenseEnabled,
                                                     boolean holdingSword, boolean protectedNow) {
        return fakePlayer && defenseEnabled && holdingSword && protectedNow;
    }

    /**
     * 【修1018】**裸靶带剑＝已武装**（把修1014 的语义接到死亡总闸上）。
     *
     * <p>背景（2026-11-29 11:57 局实测）：修1014 只放开了 {@code HolderWard.bareWithoutSword}
     * 这一个"裸装排除点"，而死亡链还写死着"裸装假玩家一律放行"：
     * {@code allowDeathProgress} 与 {@code shouldBlockDeath} 的修862 early-return 都不看剑 ⇒
     * 裸靶背包里放着 {@code terminalbane:bane_sword}，被外部模组一刀照样击杀（修834 摘除）。
     *
     * @param ours        登记表认出是我方假人（UUID/档案 UUID/数字 id，不靠类）
     * @param bareStrict  严格裸靶（修1015：名字前缀 + 登记/数字 id）
     * @param hasOurSword 背包里确实有 {@code terminalbane:bane_sword}（{@code FakeHolderSwordWard.hasSword}）
     * @param featureOn   {@code BaneConfig.bareSwordWard} 总开关（默认开）
     */
    public static boolean bareSwordWard(boolean ours, boolean bareStrict, boolean hasOurSword,
                                        boolean featureOn) {
        return ours && bareStrict && hasOurSword && featureOn;
    }

    /**
     * 【修1018】裸靶是否仍按"裸装可杀"放行**真实死亡推进**（修663e/修862 的入口）。
     *
     * <p>带我方剑的裸靶返回 {@code false}：不许 die/死亡事件/护体链提前让路，
     * 否则修1014 放开的 HolderWard 层永远走不到。
     */
    public static boolean bareAllowsDeathProgress(boolean ours, boolean bareStrict,
                                                  boolean bareSwordWard) {
        return ours && bareStrict && !bareSwordWard;
    }

    public static boolean rejectRespawn(boolean sameSession, boolean removed, boolean ownSwordHit,
                                       boolean protectedDying, boolean lifecycleTransition,
                                       boolean lateProtectedGrace, boolean respawnRequestedRecently) {
        return sameSession && !removed && !ownSwordHit
                && (protectedDying || lifecycleTransition || lateProtectedGrace || respawnRequestedRecently);
    }

    public static boolean rejectRespawnWithDeadSignal(boolean sameSession, boolean removed, boolean deadSignal,
                                                       boolean ownSwordHit, boolean protectedDying,
                                                       boolean lifecycleTransition, boolean lateProtectedGrace,
                                                       boolean respawnRequestedRecently) {
        if (!sameSession || removed) return false;
        if (!deadSignal) return true;
        return !ownSwordHit && (protectedDying || lifecycleTransition
                || lateProtectedGrace || respawnRequestedRecently);
    }

    public static boolean autoRespawn(boolean dying, boolean serverWard,
                                      boolean protectedPending, boolean realDead) {
        return dying && !serverWard && !protectedPending;
    }

    public static boolean closeDeathScreen(boolean deathScreen, boolean protectedPending) {
        return deathScreen && protectedPending;
    }

    public static boolean shouldBlockRespawnPacket(boolean sameSession, boolean removed, boolean deadSignal,
                                                   boolean ownSwordHit, boolean protectedPhase,
                                                   boolean transition, boolean grace,
                                                   boolean duplicateRequest) {
        return rejectRespawnWithDeadSignal(sameSession, removed, deadSignal, ownSwordHit,
                protectedPhase, transition, grace, duplicateRequest);
    }

    /**
     * 【修1033】处决链入口"是否按自家实体处理"：我方实体 = 是；裸靶**只有已武装**（带我方剑/最近持剑宽限）
     * 才算自家实体（破坏性链跳过），空手裸靶仍按可打目标走全链（反面对照）。
     */
    public static boolean treatAsOwnEntity(boolean ours, boolean bare, boolean armed) {
        return ours && (!bare || armed);
    }

    public static double safeMaxHealth(double actualBase, double attributeDefault) {
        double fallback = Double.isFinite(attributeDefault) && attributeDefault > 0.0D
                ? Math.min(1024.0D, attributeDefault) : 20.0D;
        return Double.isFinite(actualBase) && actualBase > 0.0D && actualBase <= 1024.0D
                ? actualBase : fallback;
    }
}
