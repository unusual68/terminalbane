package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【车45EH · 修598】**持剑神躯**（参照 Source of Annihilation / 全知之刃的 {@code ProtectList} 护体思路）。
 *
 * <p>对「身上带着元设定权柄（含背包；另外保留 10 秒宽限）」的玩家，在**读取层 / 移除层**加固：
 * <ul>
 *   <li><b>读取锚定</b>（{@code holderWardRead}）：{@code getHealth()} 读作 ≥1；{@code isAlive()}=true；
 *       {@code isDeadOrDying()}=false；死亡计时恒 0；</li>
 *   <li><b>移除闸</b>（{@code holderWardNoRemove}）：{@code setRemoved} / {@code setLevelCallback} 一律取消
 *       （正常死亡 {@code KILLED} 仍放行）；</li>
 *   <li><b>硬免疫</b>（{@code holderWardInvuln}）：{@code isInvulnerableTo()}=true（连 /kill 类也免疫；虚空仍放行）。</li>
 * </ul>
 *
 * <p>全部只在「玩家 + 防御总开关开 + 带剑（含 10 秒宽限） + 神躯总开关开 + 对应子开关开」时生效；
 * 其它实体一律不动。挂钩在 {@code LivingSemanticsMixin} / {@code LivingEntityTickGateMixin} /
 * {@code HolderWardEntityMixin} 三处。
 */
public final class HolderWard {

    private HolderWard() {
    }

    /** 总判定：玩家 + 防御总开关 + 带剑（含 10 秒宽限） + 神躯总开关。 */
    /** 【修626-AU · 3】"最近持剑"记忆：uuid → 最后一次处于金身状态的时刻。 */
    private static final java.util.Map<java.util.UUID, Long> LAST_HOLD =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();

    /** 【修626-AU · 3】**死亡免疫判定**：当前金身 或 **刚刚（默认 5 秒内）还持有剑**。
     *  <p>治"换手/开背包/切物品"那零点几秒的裸奔窗口 —— 免伤仍按持剑判定，但**免死**放宽到宽限期。 */
    public static boolean deathActive(Entity e) {
        try {
            if (active(e) || companion(e)) {
                return true;
            }
            if (!(e instanceof Player p)) {
                return false;
            }
            Long t = LAST_HOLD.get(p.getUUID());
            if (t == null) {
                return false;
            }
            return TrustedClock.monoMillis() - t.longValue() <= Math.max(500L, BaneConfig.wardHoldGraceMs);
        } catch (Throwable t) {
            // 【修626-AY · F3】★失败即保守★：判定异常时**保持保护**（旧行为 return false ⇒ 金身被判"没生效"，
            //   保护静默消失 = fail-open，是个洞）。同时记账，便于发现异常来源。
            try {
                SilentWatch.note("HolderWard.failclosed", t);
                ActionLedger.record("wardFailClosed", "金身判定异常 ⇒ 保守判为生效：" + t);
            } catch (Throwable ignored) {
            }
            return true;
        }
    }

    public static boolean active(Entity e) {
        try {
            if (!(e instanceof Player p)) {
                return false;
            }
            if (!BaneConfig.defenseEnabled || !BaneConfig.holderWard) {
                return false;
            }
            // 【D2 · 2026-10-19】护盾档/关闭档：读取锚定 + 移除闸 + 硬免疫整层让路。
            //   不这么做的话，isInvulnerableTo 恒 true ⇒ 伤害永远进不来，护盾池/脆弱期全是摆设。
            if (BaneConfig.damageMode != 0) {
                return false;
            }
            boolean on = BaneGuard.protectedNow(p);
            if (on) {
                try {
                    LAST_HOLD.put(p.getUUID(), Long.valueOf(TrustedClock.monoMillis()));
                } catch (Throwable ignored) {
                }
            }
            return on;
        } catch (Throwable t) {
            // 【修626-AY · F3】★失败即保守★：判定异常时**保持保护**（旧行为 return false ⇒ 金身被判"没生效"，
            //   保护静默消失 = fail-open，是个洞）。同时记账，便于发现异常来源。
            try {
                SilentWatch.note("HolderWard.failclosed", t);
                ActionLedger.record("wardFailClosed", "金身判定异常 ⇒ 保守判为生效：" + t);
            } catch (Throwable ignored) {
            }
            return true;
        }
    }

    /** 读取层是否生效（玩家神躯；【车45EM】含傀儡/宠物轻神躯外扩）。 */
    public static boolean readActive(Entity e) {
        if (active(e)) {
            return BaneConfig.holderWardRead;
        }
        return companion(e);
    }

    /** 移除层是否生效（玩家神躯；【车45EM】含傀儡/宠物轻神躯外扩）。 */
    public static boolean noRemoveActive(Entity e) {
        if (active(e)) {
            return BaneConfig.holderWardNoRemove;
        }
        return companion(e);
    }

    /**
     * 【车45EM ·修602 / 修605】傀儡/宠物**轻神躯**（默认开；【修605】含剑御傀儡）：读取层＋移除层外扩。
     * <p>载体：被驯服的宠物（{@code TamableAnimal} 已驯服，狼/猫/鹦鹉等）；剑御傀儡暂无独立载体，
     * 先覆盖宠物。只做「读取锚定＋移除闸」，**不做硬免疫**（轻档）。
     */
    /** 【修608 · 同伴防删】剑御傀儡专闸：**全理由不可移除**（含 KILLED）；逃生闸＝{@code puppetWard} 关。 */
    public static boolean puppetLock(Entity e) {
        try {
            if (!BaneConfig.puppetWard || e == null) {
                return false;
            }
            // 【接手轮 · 复核 P1-4】同上：这里的返回值直接决定"是否施以神躯保护"
            return e.getClass().getName().startsWith("com.terminalbane.entity.SwordWarden")
                    && com.terminalbane.core.ClassOrigin.isSelfClass(e.getClass());
        } catch (Throwable t) {
            // 【修626-AY · F3】★失败即保守★：判定异常时**保持保护**（旧行为 return false ⇒ 金身被判"没生效"，
            //   保护静默消失 = fail-open，是个洞）。同时记账，便于发现异常来源。
            try {
                SilentWatch.note("HolderWard.failclosed", t);
                ActionLedger.record("wardFailClosed", "金身判定异常 ⇒ 保守判为生效：" + t);
            } catch (Throwable ignored) {
            }
            return true;
        }
    }

    /** 【修608】被拦下的同伴移除次数（自证）。 */
    public static final java.util.concurrent.atomic.AtomicLong BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();

    public static void noteBlocked() {
        try {
            BLOCKED.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "同伴闸=拦" + BLOCKED.get();
    }

    public static boolean companion(Entity e) {
        try {
            if (!BaneConfig.puppetWard || e == null || e instanceof Player) {
                return false;
            }
            // 【修605】剑御傀儡：自家傀儡纳入轻神躯（用户指令「把剑御傀儡的防御打开」）——
            //   读取层（血量读≥1/存活/死亡判定）＋移除层（setRemoved/setLevelCallback 闸）；
            //   它自身的七件套（吞攻击/伤害归零/免死/自保数据）继续叠加，两层互补。
            try {
                if (e.getClass().getName().startsWith("com.terminalbane.entity.SwordWarden")
                        && com.terminalbane.core.ClassOrigin.isSelfClass(e.getClass())) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            if (e instanceof net.minecraft.world.entity.TamableAnimal ta) {
                if (!ta.isTame()) {
                    return false;
                }
                // 【接手轮 · 2026-10-17 · 红队加固②】★只保护"原版/我方的"被驯服宠物★
                //   威胁模型：对手可以让自己的实体表现为"被驯服的宠物"⇒ 白嫖我们的轻神躯
                //   （读取锚定＝血量读作≥1、移除闸＝不许被移除）⇒ **我们的盾反过来保护它**。
                //   口径：我方类 ⇒ 保护；原版类 ⇒ 保护（正常宠物）；**第三方类 ⇒ 不保护**（除非显式点名）。
                if (com.terminalbane.core.ClassOrigin.isSelfClass(e.getClass())
                        || com.terminalbane.core.ClassOrigin.isSelfTypeStrict(e.getClass().getName())) {
                    return true;
                }
                // 【审查 P1-6】原版类也要确认主人：只要主人不是"当前被保护的玩家"（或主人未知），
                //   就不该白拿轻神躯（否则敌方玩家的狼/猫/鹦鹉都打不死）。
                try {
                    java.util.UUID owner = ta.getOwnerUUID();
                    if (owner == null) {
                        return false;
                    }
                    net.minecraft.server.MinecraftServer srv = e.getServer();
                    if (srv != null) {
                        net.minecraft.server.level.ServerPlayer sp =
                                srv.getPlayerList().getPlayer(owner);
                        if (sp != null) {
                            return com.terminalbane.core.BaneGuard.protectedNow(sp);   // 只保护"持剑者自己的"宠物
                        }
                    }
                } catch (Throwable ignored) {
                    /* 允许：主人读不到 ⇒ 不保护（宁可少保一只） */
                }
                return false;   // 【审查 P1-6】原版类但主人不在保护名单 ⇒ 不保护
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 硬免疫是否生效。 */
    public static boolean invulnActive(Entity e) {
        return active(e) && BaneConfig.holderWardInvuln;
    }
}
