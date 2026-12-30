package com.terminalbane.core;

import net.minecraft.world.entity.player.Player;

/**
 * P1 防御裁决单源：把安全/研究/总闸/档位的执行语义集中起来。
 * 事件、Mixin 和自检都应先问这里，再决定是否执行性防护。
 */
public final class DefensePolicy {
    public enum Decision { ALLOW, IMMUNE, SHIELD, OBSERVE_ONLY }

    private DefensePolicy() {}

    /** 执行性防御总闸；安全/研究档永远让原版行为通过。 */
    public static boolean enabled() {
        return DefenseSeal.enabled();
    }

    /** 当前玩家防御裁决，不包含 holding/武器维护等观测语义。 */
    public static Decision decide(Player player) {
        if (player == null || !enabled()) return Decision.ALLOW;
        if (DefenseSeal.damageMode() == 1) return Decision.SHIELD;
        if (DefenseSeal.damageMode() == 2) return Decision.OBSERVE_ONLY;
        CombatPolicy.Decision decision = CombatPolicy.decide(player, CombatPolicy.Intent.DEFEND_DAMAGE, player);
        if (decision == CombatPolicy.Decision.SHIELD) return Decision.SHIELD;
        if (decision == CombatPolicy.Decision.OBSERVE) return Decision.OBSERVE_ONLY;
        if (decision == CombatPolicy.Decision.IMMUNE) return Decision.IMMUNE;
        return Decision.ALLOW;
    }

    public static boolean allowsDamageBlock(Player player) {
        return CombatPolicy.mayBlockDamage(player);
    }

    public static boolean allowsDeathBlock(Player player) {
        return CombatPolicy.mayBlockDeath(player);
    }

    /** Whether this mode authorizes health restoration, rather than observation only. */
    public static boolean allowsRecoveryWrites() {
        if (!enabled()) return false;
        if (DefenseSeal.damageMode() == 1) return true;
        if (DefenseSeal.damageMode() != 0 || !DefenseSeal.immuneDamage()) return false;
        return true;
    }

    // ------------------------------------------------------------------ 【修974】三面统一裁决
    //
    // 为什么要这几行：防御判据原本散在 DeathGuard / HolderWard / LivingWard / BeastWard /
    // FakeHolderDataGuard 五个地方（全工程 129 个文件引用），同类 bug 反复复发（修639→642→950 三次）。
    // 现在给出"移除 / 写血 / 数据写"三个统一出口：mixin 和事件只问这里，
    // 新增一类需要守的实体 = 调一次 registerGuarded，不再各处打补丁。

    /** 需要守护的实体登记（弱引用，避免拖住 GC）。 */
    private static final java.util.Map<net.minecraft.world.entity.Entity, String> GUARDED =
            java.util.Collections.synchronizedMap(
                    new java.util.WeakHashMap<net.minecraft.world.entity.Entity, String>());

    /** 【修974】把一个实体登记进"数据/血量/移除三面都要守"的名单。 */
    public static void registerGuarded(net.minecraft.world.entity.Entity e, String kind) {
        try {
            if (e != null) {
                GUARDED.put(e, kind == null ? "?" : kind);
                // 【20261218 · P0-1】统一状态表同步 PROTECTED（与 ERASED 互斥，后写覆盖）
                KillStateTable.markProtected(e, kind);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 该实体是否在守护名单里。 */
    public static boolean isGuarded(net.minecraft.world.entity.Entity e) {
        try {
            if (e != null && AttackScope.isAttackTarget(e)) {
                return false; // 【只排除自己】显式攻击目标不走守护豁免
            }
            return e != null && GUARDED.containsKey(e);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修974】数据面写拦截（{@code SynchedEntityData.set} 与 {@code DataItem.setValue} 共用一个判据）。
     * <p>服务端才拦（客户端要收同步包）；我方修复在 {@link Reentry} 内放行；安全/研究档一律放行原版。
     */
    public static boolean blockDataWrite(net.minecraft.world.entity.Entity e, Object key, Object value) {
        try {
            if (AttackScope.isAttackTarget(e)) {
                return false; // 【只排除自己】攻击目标的数据写入不拦
            }
            if (!enabled() || e == null || !isGuarded(e)) {
                return false;
            }
            // 【修1055】消费 dataWriteGuard 开关：该键在封条快照里（DefenseSeal.dataWriteGuard），
            //   但旧实现从不读它 ⇒ 配置页里这个开关是死键（关了也照样拦）。
            if (!com.terminalbane.core.DefenseSeal.dataWriteGuard()) {
                return false;
            }
            net.minecraft.world.level.Level lv = e.level();
            if (lv == null || lv.isClientSide()) {
                return false;
            }
            if (Reentry.inside()) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            // 【修1030】留痕必做（否则防线失效无人知道）。
            // 【修1080】异常改 fail-closed（拦）——与 blockHealthWrite 同口径（修1055）：数据面
            //   （SynchedEntityData）是护体玩家的血量/状态承载层，异常时放行 = 数据面静默失效。
            //   宁拦勿放：误拦的我方内部写面走 Reentry.inside() 早退，不会打到自己。
            SilentWatch.note("DefensePolicy.blockDataWrite", t);
            GuardEvents.reportThrottled("dpDataFailClosed",
                    "【修1080】数据写闸异常 → fail-closed 拦截（与写血面同口径）：" + t);
            // 【2026-12-16】fail-closed 只对玩家/受守护实体：对任意实体全局拦截会冻结原版与其他模组的数据写。
            try {
                if (e instanceof Player || isGuarded(e)) {
                    return true;
                }
            } catch (Throwable t2) {
                SilentWatch.note("DefensePolicy.blockDataWrite.failClosed", t2);
            }
            return false;
        }
    }

    /** 【修974】移除面统一出口（委托 DeathGuard；护体玩家/受守护实体都走它）。 */
    public static boolean blockRemoval(net.minecraft.world.entity.Entity e, String where) {
        try {
            if (AttackScope.isAttackTarget(e)) {
                return false; // 【只排除自己】攻击目标的移除不拦
            }
            if (!enabled() || e == null) {
                return false;
            }
            if (isGuarded(e) && !(Reentry.inside()) && !FakeHolderSpawner.removing()) {
                // 【修1032】[防] 移除面：只报"我拦下了"这一类（放行不刷屏，节流在 CombatDiag 内）
                CombatDiag.defense(e, "(" + (where == null ? "-" : where) + ")",
                        "移除", "移除闸", true, "isGuarded");
                return true;
            }
            boolean guardedRemoval = DeathGuard.shouldBlockRemoval(e, where);
            if (guardedRemoval) {
                CombatDiag.defense(e, "(" + (where == null ? "-" : where) + ")",
                        "移除", "DeathGuard", true, "reason=" + where);
            }
            return guardedRemoval;
        } catch (Throwable t) {
            // 【修1030】同上：移除面读不到就放行必须留痕。
            SilentWatch.note("DefensePolicy.blockRemoval", t);
            // 【2026-12-15】异常方向对齐写血/数据面：玩家/受守护实体在判据抛异常时保守拦截
            //   （旧实现一律 fail-open ⇒ 判据一炸，任何目标都能被移除）。
            try {
                if (e instanceof Player || isGuarded(e)) {
                    GuardEvents.reportThrottled("dpRemoveFailClosed",
                            "[修20261215 移除闸异常] 判据抛异常 ⇒ 保守拦截（玩家/受守护实体）：" + t);
                    return true;
                }
            } catch (Throwable t2) {
                SilentWatch.note("DefensePolicy.blockRemoval.failClosed", t2);
            }
            return false;
        }
    }

    /** 【修974】写血面统一出口（委托 DeathGuard；守护实体写低一律拒）。 */
    public static boolean blockHealthWrite(net.minecraft.world.entity.Entity e, float newValue) {
        try {
            if (AttackScope.isAttackTarget(e)) {
                return false; // 【只排除自己】攻击目标的写血不拦
            }
            if (!enabled() || e == null) {
                return false;
            }
            // 【2026-12-13 · 去针对化】自伤窗口内只拒绝"把濒死/0血的持有者拉回满血"的第三方写血。
            //   不再拦 20→20 这类无意义写入，也不影响正常治疗（血>0 时的加血放行）。
            if (SelfKillPass.active(e) && !Suppressor.bypassOn()
                    && e instanceof net.minecraft.world.entity.LivingEntity leSk) {
                // 【2026-12-15】读真同步槽，别信可被覆写的 getHealth()；取不到才回退虚拟读数
                float curSk = FakeHolderDataGuard.rawHealth(leSk);
                if (Float.isNaN(curSk)) {
                    curSk = leSk.getHealth();
                }
                if ((leSk.isDeadOrDying() || curSk <= 0.0F) && newValue > curSk + 0.01F) {
                    GuardEvents.reportThrottled("selfKillHealthBlock:" + e.getUUID(),
                            "§5[元设定权柄] §c自伤测试：拒绝第三方把濒死持有者拉回 "
                                    + curSk + "→" + newValue);
                    return true;
                }
            }
            if (isGuarded(e) && !(Reentry.inside())) {
                float cur;
                try {
                    // 【2026-12-15】受守护实体的当前血量同样优先读真同步槽
                    cur = FakeHolderDataGuard.rawHealth((net.minecraft.world.entity.LivingEntity) e);
                    if (Float.isNaN(cur)) {
                        cur = ((net.minecraft.world.entity.LivingEntity) e).getHealth();
                    }
                } catch (Throwable t) {
                    SilentWatch.note("DefensePolicy.blockHealthWrite.cur", t);
                    return true;   // 读不到 ⇒ 保守拒
                }
                if (newValue < cur - 0.01F) {
                    // 【修1032】[防] 直写血被拦
                    CombatDiag.defense(e, "(写血调用点)", "直写血", "写血闸", true,
                            cur + "→" + newValue);
                    return true;
                }
            }
            boolean guardedWrite = DeathGuard.shouldBlockHealthWrite(e, newValue);
            if (guardedWrite) {
                CombatDiag.defense(e, "(写血调用点)", "直写血", "DeathGuard", true, "value=" + newValue);
            }
            return guardedWrite;
        } catch (Throwable t) {
            // 【修1055】fail-closed + 留痕（原实现静默 return false ⇒ 判据一炸，外部直写血
            //   全部放行，防御闸形同虚设）。口径与 DeathGuard 一致：异常时保守拒绝（true=拦）。
            SilentWatch.note("DefensePolicy.blockHealthWrite", t);
            GuardEvents.reportThrottled("dpHealthFailClosed",
                    "[修1055 写血闸异常] 判据抛异常 ⇒ 保守拒绝写血（fail-closed）：" + t);
            // 【2026-12-16】同上：只对玩家/受守护实体 fail-closed，别冻结全服所有实体的 setHealth。
            try {
                if (e instanceof Player || isGuarded(e)) {
                    return true;
                }
            } catch (Throwable t2) {
                SilentWatch.note("DefensePolicy.blockHealthWrite.failClosed", t2);
            }
            return false;
        }
    }

    /** 一行摘要（现场按钮/自检用）。 */
    public static String guardedLine() {
        try {
            return "受守护实体=" + GUARDED.size();
        } catch (Throwable t) {
            return "受守护实体=?";
        }
    }

    public static String status(Player player) {
        Decision d = decide(player);
        return "防御裁决=" + d + "｜总闸=" + (enabled() ? "开" : "关")
                + "｜damageMode=" + DefenseSeal.damageMode();
    }
}
