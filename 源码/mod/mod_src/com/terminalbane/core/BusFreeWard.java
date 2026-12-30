package com.terminalbane.core;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【P0-2026-12-22】**免伤/护盾/虚空主路径脱钩 Forge 事件总线（兜底层）**。
 *
 * <h2>问题</h2>
 * 外部模组会把 {@code MinecraftForge.EVENT_BUS} 换成自己的子类或摘掉我方监听器（日志
 * “事件总线被换走/摘线”）。此时 {@code BaneGuard.onAttack / onHurt / onLivingDamage} 收不到
 * {@code LivingAttackEvent / LivingHurtEvent / LivingDamageEvent}，免伤、护盾池、虚空保护、
 * 碰剑反杀整段失效，直到 5 秒巡检把监听器补回；对手正好在这个窗口里秒人。
 *
 * <h2>做法</h2>
 * 在 {@code LivingEntity.hurt/actuallyHurt} 与 {@code Player.hurt/actuallyHurt} 里，用混入把
 * 对 {@code ForgeHooks.onLivingAttack/onPlayerAttack/onLivingHurt/onLivingDamage} 的调用重定向到
 * 本类 {@code forgeOn*}：
 * <ol>
 *   <li>先照常调用真正的 ForgeHooks —— 总线活着时由 BaneGuard 的监听器照旧裁决，并调用
 *       {@link #noteBusHandled(int)} 给当前阶段打标；</li>
 *   <li>若本次事件没有任何我方监听器打标（总线被换/监听器被摘/事件被吞），就按与 BaneGuard
 *       同一套判据兜底：免伤、虚空保护、护盾池吸收、碰剑反杀、持剑生物免伤。</li>
 * </ol>
 * 总线正常时兜底不触发，行为与旧版完全一致；总线失效时仍能挡伤害。
 *
 * <h2>边界</h2>
 * 只复制“执行性防御”判据（免伤/护盾/虚空/反杀/持剑生物），不复制观演项
 * （HitCounter、攻击者账本、格挡演出 parry、日志）——那些仍留在总线层。
 * 反杀与 {@link BaneGuard#reflectKill} 是同一个方法，判据不漂移。
 * 失败方向：兜底自身异常一律放行（返回原伤害），绝不误伤玩家。
 */
public final class BusFreeWard {

    /** 阶段：LivingAttackEvent / LivingHurtEvent / LivingDamageEvent。 */
    public static final int STAGE_ATTACK = 0;
    public static final int STAGE_HURT = 1;
    public static final int STAGE_DAMAGE = 2;
    private static final int STAGES = 3;

    /** 兜底接管计数（诊断/自证用）。 */
    public static final AtomicLong FALLBACKS = new AtomicLong();
    public static final AtomicLong ATTACK_BLOCKED = new AtomicLong();
    public static final AtomicLong HURT_BLOCKED = new AtomicLong();
    public static final AtomicLong DAMAGE_BLOCKED = new AtomicLong();

    private static final Loggerless LOG = new Loggerless();

    /** 线程内阶段栈：嵌套 hurt（如反杀时攻击者挨打）时外层标记不被内层覆盖。 */
    private static final ThreadLocal<Marks> MARKS = ThreadLocal.withInitial(Marks::new);

    private static final class Marks {
        final ArrayList<Boolean>[] st;

        @SuppressWarnings("unchecked")
        Marks() {
            st = new ArrayList[STAGES];
            for (int i = 0; i < STAGES; i++) {
                st[i] = new ArrayList<Boolean>();
            }
        }
    }

    private BusFreeWard() {
    }

    /** 仅用于一次性自证日志，避免直接依赖日志门面。 */
    private static final class Loggerless {
        private boolean logged;

        void once(String msg) {
            if (logged) {
                return;
            }
            logged = true;
            try {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").info(msg);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void begin(int stage) {
        try {
            MARKS.get().st[stage].add(Boolean.FALSE);
        } catch (Throwable ignored) {
        }
    }

    private static void end(int stage) {
        try {
            ArrayList<Boolean> l = MARKS.get().st[stage];
            if (!l.isEmpty()) {
                l.remove(l.size() - 1);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean handled(int stage) {
        try {
            ArrayList<Boolean> l = MARKS.get().st[stage];
            return !l.isEmpty() && l.get(l.size() - 1).booleanValue();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 总线监听器入口调用：声明“本次事件已被总线链处理”。
     *
     * <p>{@code BaneGuard.onAttack/onHurt/onLivingDamage} 在入口调用；没有正在进行的兜底阶段时忽略
     * （事件由别的路径直接 post 时不会误标）。
     */
    public static void noteBusHandled(int stage) {
        try {
            ArrayList<Boolean> l = MARKS.get().st[stage];
            if (!l.isEmpty()) {
                l.set(l.size() - 1, Boolean.TRUE);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ ForgeHooks 重定向入口

    /** 重定向：{@code LivingEntity.hurt} 里的 {@code ForgeHooks.onLivingAttack}。返回 true=允许本次伤害。 */
    public static boolean forgeOnLivingAttack(LivingEntity self, DamageSource source, float amount) {
        begin(STAGE_ATTACK);
        try {
            boolean ok = net.minecraftforge.common.ForgeHooks.onLivingAttack(self, source, amount);
            if (!ok) {
                return false;
            }
            if (handled(STAGE_ATTACK)) {
                return true;
            }
            FALLBACKS.incrementAndGet();
            return onAttack(self, source);
        } catch (Throwable t) {
            SilentWatch.note("BusFreeWard.forgeOnLivingAttack", t);
            return true;
        } finally {
            end(STAGE_ATTACK);
        }
    }

    /** 重定向：{@code Player.hurt} 里的 {@code ForgeHooks.onPlayerAttack}。返回 true=允许本次伤害。 */
    public static boolean forgeOnPlayerAttack(LivingEntity self, DamageSource source, float amount) {
        begin(STAGE_ATTACK);
        try {
            boolean ok = net.minecraftforge.common.ForgeHooks.onPlayerAttack(self, source, amount);
            if (!ok) {
                return false;
            }
            if (handled(STAGE_ATTACK)) {
                return true;
            }
            FALLBACKS.incrementAndGet();
            return onAttack(self, source);
        } catch (Throwable t) {
            SilentWatch.note("BusFreeWard.forgeOnPlayerAttack", t);
            return true;
        } finally {
            end(STAGE_ATTACK);
        }
    }

    /** 重定向：{@code actuallyHurt} 里的 {@code ForgeHooks.onLivingHurt}。返回 0=取消本次伤害。 */
    public static float forgeOnLivingHurt(LivingEntity self, DamageSource source, float amount) {
        begin(STAGE_HURT);
        try {
            float r = net.minecraftforge.common.ForgeHooks.onLivingHurt(self, source, amount);
            if (r <= 0.0F) {
                return 0.0F;
            }
            if (handled(STAGE_HURT)) {
                return r;
            }
            FALLBACKS.incrementAndGet();
            return onHurt(self, source, r);
        } catch (Throwable t) {
            SilentWatch.note("BusFreeWard.forgeOnLivingHurt", t);
            return amount;
        } finally {
            end(STAGE_HURT);
        }
    }

    /** 重定向：{@code actuallyHurt} 里的 {@code ForgeHooks.onLivingDamage}。返回 0=取消本次伤害。 */
    public static float forgeOnLivingDamage(LivingEntity self, DamageSource source, float amount) {
        begin(STAGE_DAMAGE);
        try {
            float r = net.minecraftforge.common.ForgeHooks.onLivingDamage(self, source, amount);
            if (r <= 0.0F) {
                return 0.0F;
            }
            if (handled(STAGE_DAMAGE)) {
                return r;
            }
            FALLBACKS.incrementAndGet();
            return onDamage(self, source, r);
        } catch (Throwable t) {
            SilentWatch.note("BusFreeWard.forgeOnLivingDamage", t);
            return amount;
        } finally {
            end(STAGE_DAMAGE);
        }
    }

    // ------------------------------------------------------------------ 兜底判据（与 BaneGuard 同口径）

    /** 对应 {@code BaneGuard.onAttack}：返回 true=允许伤害，false=取消。 */
    private static boolean onAttack(LivingEntity self, DamageSource source) {
        try {
            if (DefenseSeal.labMode() || DefenseSeal.safeMode()) {
                return true;
            }
            if (!BaneGuard.defenseActive()) {
                return true;
            }
            if (!(self instanceof Player player)) {
                if (HolderWard.mobSwordWard(self)) {
                    DefenseHeartbeat.beatDamage("mobAttack");
                    ATTACK_BLOCKED.incrementAndGet();
                    return false;
                }
                return true;
            }
            CombatPolicy.Decision decision = CombatPolicy.decide(
                    player, CombatPolicy.Intent.DEFEND_DAMAGE, player);
            if (decision == CombatPolicy.Decision.ALLOW
                    || decision == CombatPolicy.Decision.OBSERVE) {
                return true;
            }
            if (source != null && source.is(DamageTypes.FELL_OUT_OF_WORLD) && !player.isSpectator()) {
                boolean keepFalling = BaneConfig.voidDescent && BaneGuard.holding(player);
                if (BaneConfig.voidNoRescue && !BaneGuard.holding(player)) {
                    return true;
                }
                if (!keepFalling && !BaneConfig.voidNoRescue) {
                    BaneGuard.rescueFromVoid(player);
                }
                DefenseHeartbeat.beatDamage("void");
                GuardEvents.reportThrottled("voidguard2026",
                        "[脱钩兜底] 虚空保护：已拦下掉出世界伤害（持剑=" + BaneGuard.holding(player) + "）");
                ATTACK_BLOCKED.incrementAndGet();
                return false;
            }
            if (!BaneGuard.protectedNow(player)) {
                return true;
            }
            if (DefenseSeal.damageMode() == 1 || DefenseSeal.damageMode() == 2) {
                return true;
            }
            DefenseHeartbeat.beatDamage("attack");
            ATTACK_BLOCKED.incrementAndGet();
            LOG.once("[TerminalBane] [P0-1 脱钩兜底] 事件总线未处理本次攻击 ⇒ 按 BaneGuard 同口径免伤生效");
            BaneGuard.reflectKill(source, player);
            return false;
        } catch (Throwable t) {
            SilentWatch.note("BusFreeWard.onAttack", t);
            return true;
        }
    }

    /** 对应 {@code BaneGuard.onHurt}：返回 0=取消，否则为放行金额。 */
    private static float onHurt(LivingEntity self, DamageSource source, float amount) {
        try {
            if (!BaneGuard.defenseActive()) {
                return amount;
            }
            if (!(self instanceof Player player)) {
                if (HolderWard.mobSwordWard(self)) {
                    DefenseHeartbeat.beatDamage("mobHurt");
                    HURT_BLOCKED.incrementAndGet();
                    return 0.0F;
                }
                return amount;
            }
            CombatPolicy.Decision decision = CombatPolicy.decide(
                    player, CombatPolicy.Intent.DEFEND_DAMAGE, player);
            if (decision == CombatPolicy.Decision.ALLOW
                    || decision == CombatPolicy.Decision.OBSERVE) {
                return amount;
            }
            if (source != null && source.is(DamageTypes.FELL_OUT_OF_WORLD) && !player.isSpectator()) {
                boolean keepFalling = BaneConfig.voidDescent && BaneGuard.holding(player);
                if (BaneConfig.voidNoRescue && !BaneGuard.holding(player)) {
                    return amount;
                }
                if (!keepFalling && !BaneConfig.voidNoRescue) {
                    BaneGuard.rescueFromVoid(player);
                }
                DefenseHeartbeat.beatDamage("void");
                GuardEvents.reportThrottled("voidguard2026h",
                        "[脱钩兜底] 虚空保护(hurt)：已拦下掉出世界伤害（持剑=" + BaneGuard.holding(player) + "）");
                HURT_BLOCKED.incrementAndGet();
                return 0.0F;
            }
            if (BaneGuard.protectedNow(player)) {
                if (source != null && source.is(DamageTypes.FELL_OUT_OF_WORLD)) {
                    if (BaneConfig.voidDescent && BaneGuard.holding(player)) {
                        HURT_BLOCKED.incrementAndGet();
                        return 0.0F;
                    }
                    if (BaneConfig.voidNoRescue && !BaneGuard.holding(player)) {
                        return amount;
                    }
                    BaneGuard.rescueFromVoid(player);
                    HURT_BLOCKED.incrementAndGet();
                    return 0.0F;
                }
                if (DefenseSeal.damageMode() == 1 || DefenseSeal.damageMode() == 2) {
                    return amount;
                }
                DefenseHeartbeat.beatDamage("hurt");
                HURT_BLOCKED.incrementAndGet();
                LOG.once("[TerminalBane] [P0-1 脱钩兜底] 事件总线未处理本次受击 ⇒ 按 BaneGuard 同口径免伤生效");
                BaneGuard.reflectKill(source, player);
                if (SwordTech.stormShieldActive(player)) {
                    try {
                        if (source != null && source.getEntity() instanceof LivingEntity src) {
                            BaneCore.hitBolts(src);
                            src.knockback(1.2D, player.getX() - src.getX(), player.getZ() - src.getZ());
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return 0.0F;
            }
            return amount;
        } catch (Throwable t) {
            SilentWatch.note("BusFreeWard.onHurt", t);
            return amount;
        }
    }

    /** 对应 {@code BaneGuard.onLivingDamage}：护盾池按最终伤害吸收。返回 0=取消，否则为剩余伤害。 */
    private static float onDamage(LivingEntity self, DamageSource source, float amount) {
        try {
            if (!BaneGuard.defenseActive()) {
                return amount;
            }
            if (!(self instanceof Player player)) {
                if (HolderWard.mobSwordWard(self)) {
                    DAMAGE_BLOCKED.incrementAndGet();
                    return 0.0F;
                }
                return amount;
            }
            if (CombatPolicy.decide(player, CombatPolicy.Intent.DEFEND_DAMAGE, player)
                    != CombatPolicy.Decision.SHIELD) {
                return amount;
            }
            if (!BaneGuard.protectedNow(player)) {
                return amount;
            }
            if (amount <= 0.0F) {
                return amount;
            }
            double left = SwordShield.absorb(player, amount);
            if (left <= 0.0D) {
                DefenseHeartbeat.beatDamage("shield");
                DAMAGE_BLOCKED.incrementAndGet();
                BaneGuard.reflectKill(source, player);
                return 0.0F;
            }
            return (float) left;
        } catch (Throwable t) {
            SilentWatch.note("BusFreeWard.onDamage", t);
            return amount;
        }
    }

    /** 诊断行（/tbk doctor 用）。 */
    public static String line() {
        return "脱钩兜底=接管" + FALLBACKS.get()
                + "/攻拦" + ATTACK_BLOCKED.get()
                + "/伤拦" + HURT_BLOCKED.get()
                + "/终拦" + DAMAGE_BLOCKED.get();
    }
}
