package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingHealEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1086】**结算独占**：带剑玩家打第三方实体时，伤害数值由我们最后裁定。
 *
 * <h2>为什么需要它（12-03 局复盘结论）</h2>
 * 旧攻击链是「读血 → 血钉直写 → 归零 → 摘除」。这条链有一个致命前提：
 * <b>血量读数可信</b>。而对手（第三方终端 / ThirdParty）把 {@code getHealth()} override 成
 * Infinity 或恒 20 时，读数是假的，整条链的判据跟着假 —— 12-03 局 160 条"守护证据"刷屏、
 * 目标却一直站着，就是这个原因。
 *
 * <p>结算独占换一个维度：<b>不比谁改得快，直接不让对手的免伤/减伤/无敌判定上桌</b>。
 * 伤害事件链的最后一个说话者是我们（{@link EventPriority#LOWEST} + {@code receiveCanceled}）：
 * <ul>
 *   <li>{@link LivingHurtEvent}：记下原始伤害（HIGHEST），最后强制写回「原始伤害 × 1.6 + 6」；</li>
 *   <li>被对手 cancel 的伤害 <b>强制解除取消</b> 并写回数值（这就是"封印被架空"的证据）；</li>
 *   <li>{@link LivingDamageEvent}：扣血前再裁定一次（对手常在 hurt 之后、damage 里再削一刀）；</li>
 *   <li>{@link LivingHealEvent}：点名对手的回血直接取消（运行期"回血封印"通道）。</li>
 * </ul>
 *
 * <h2>边界（刻意收窄，避免误伤整合包）</h2>
 * <ul>
 *   <li>只对「目标是非原版、非我方的第三方实体」+「攻击者是我方带剑玩家」生效；</li>
 *   <li>不打玩家、不打我方实体、不打原版怪（原版怪走正常伤害）；</li>
 *   <li>数值只上不下：{@code max(原始×1.6+6, 当前值)} —— 对手把伤害抬高我们不压；</li>
 *   <li>全部异常吞掉并计数（事件在 tick 路径上，抛出去会连累整条伤害链）。</li>
 * </ul>
 *
 * <p>与 agent 侧的双通道：agent 对对手 {@code hurt/actuallyHurt} 入口做字节码封印（修1086-agent），
 * 这里是运行期通道。CFLH 被打哑时本类仍然工作；本类被对手用事件优先级架空时 agent 通道仍在。
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class SettlementTakeover {

    /** 伤害倍率：对手减伤再狠，也至少吃 1.6 倍原始伤害。 */
    private static final float MULT = 1.6F;
    /** 固定穿透：低伤害武器（空手/木剑）也能破防。 */
    private static final float PIERCE = 6.0F;
    /** 数值上限（防 float 溢出成 Infinity 又把对手打成"血量非法"）。 */
    private static final float CAP = 1.0E6F;

    private static final AtomicLong HURT_TAKEN = new AtomicLong();
    private static final AtomicLong DAMAGE_TAKEN = new AtomicLong();
    private static final AtomicLong UNSEALED = new AtomicLong();
    private static final AtomicLong HEAL_BLOCKED = new AtomicLong();
    private static final AtomicLong RESURRECT_BLOCKED = new AtomicLong();
    private static final AtomicLong ERRORS = new AtomicLong();

    /** HIGHEST 记下的原始伤害（每事件一次；LOWEST 取走并清）。 */
    private static final ThreadLocal<float[]> ORIG = new ThreadLocal<>();

    private SettlementTakeover() {
    }

    /** 第一道：抢在所有人之前记录原始伤害（对手的 HIGHEST 还没机会削）。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onHurtCapture(LivingHurtEvent event) {
        try {
            if (!BaneConfig.settlementTakeover) {
                return;
            }
            if (!takeover(event.getEntity(), event.getSource())) {
                return;
            }
            ORIG.set(new float[]{Math.max(0.0F, event.getAmount())});
            // 【修1091】它还手的那一下，先把它的抗性/吸收/再生剥掉——
            //   否则我们的反打会先被抗性砍 80%、再被吸收吃掉。只碰点名对手。
            try {
                Entity src = event.getSource() == null ? null : event.getSource().getEntity();
                if (src instanceof LivingEntity sle && OpponentLedger.isOpponent(sle)) {
                    EffectStrip.strip(sle);
                }
            } catch (Throwable ignored) {
                /* 允许：剥离失败不影响伤害裁定 */
            }
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SettlementTakeover.capture", t);
        }
    }

    /** 最后一道：不管对手怎么削/怎么取消，最终数值由这里写定。 */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onHurtLast(LivingHurtEvent event) {
        if (!BaneConfig.settlementTakeover) {
            return;
        }
        try {
            // 【20261223-4】CausalMirror 刚把本次伤害转给攻击者 ⇒ 让路（否则会翻回取消并改写金额）。
            if (CausalMirror.skipSettlement(event.getEntity())) {
                return;
            }
            if (!takeover(event.getEntity(), event.getSource())) {
                return;
            }
            float[] orig = ORIG.get();
            ORIG.remove();
            float base = orig != null ? orig[0] : Math.max(0.0F, event.getAmount());
            boolean canceled = event.isCanceled();
            float now = event.getAmount();
            float finalAmount = settle(base, now);
            if (finalAmount <= 0.0F) {
                return;
            }
            // 对手把伤害削到 0 / 直接 cancel ⇒ 记一次"封印被架空"证据，然后强行写回
            if (canceled || now + 1.0E-4F < finalAmount * 0.5F) {
                long n = UNSEALED.incrementAndGet();
                GuardEvents.reportThrottled("settleUnsealed:" + event.getEntity().getClass().getName(),
                        "[修1086 结算独占] " + event.getEntity().getClass().getSimpleName()
                                + " 的免伤/减伤把伤害压到 " + fmt(now) + "（取消=" + canceled
                                + "，原始=" + fmt(base) + "）⇒ 已强行接管为 " + fmt(finalAmount)
                                + "（第 " + n + " 次）");
            }
            if (canceled) {
                event.setCanceled(false);
            }
            event.setAmount(finalAmount);
            HURT_TAKEN.incrementAndGet();
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SettlementTakeover.hurt", t);
        } finally {
            ORIG.remove();
        }
    }

    /** 扣血前再裁定一次：对手常见手法是 hurt 放行、damage 里再削。 */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onDamageLast(LivingDamageEvent event) {
        if (!BaneConfig.settlementTakeover) {
            return;
        }
        try {
            if (!takeover(event.getEntity(), event.getSource())) {
                return;
            }
            float now = Math.max(0.0F, event.getAmount());
            float finalAmount = settle(now, now);
            if (finalAmount <= 0.0F) {
                return;
            }
            if (event.isCanceled()) {
                event.setCanceled(false);
                UNSEALED.incrementAndGet();
            }
            if (finalAmount > now) {
                event.setAmount(finalAmount);
            }
            DAMAGE_TAKEN.incrementAndGet();
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SettlementTakeover.damage", t);
        }
    }

    /**
     * 回血封印的运行期通道：点名对手的回血一律取消。
     *
     * <p>这是"CFLH 哑掉时仍有效"的那条通道——字节码封印挂掉后，对手的
     * {@code heal()} 仍会走到这里，血钉就不会被它自己回满。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onHeal(LivingHealEvent event) {
        if (!BaneConfig.sealOpponentHeal) {
            return;
        }
        try {
            Entity e = event.getEntity();
            if (!(e instanceof LivingEntity le) || le.level() == null || le.level().isClientSide()) {
                return;
            }
            if (BaneCore.isRealPlayer(le) || !OpponentLedger.isOpponent(le)) {
                return;
            }
            if (event.isCanceled()) {
                return;
            }
            event.setCanceled(true);
            long n = HEAL_BLOCKED.incrementAndGet();
            if (n <= 40L || n % 200L == 0L) {
                GuardEvents.report("[修1086 回血封印] 已取消 " + le.getClass().getSimpleName()
                        + " 的回血 " + fmt(event.getAmount()) + "（累计 " + n + " 次）");
            }
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SettlementTakeover.heal", t);
        }
    }

    // ---------------------------------------------------------------- 内部

    /**
     * 复活封印的运行期通道：点名对手的「死亡被取消」一律驳回。
     *
     * <p>对手最常见的复活手法不是重建实体，而是监听 {@code LivingDeathEvent} 后
     * {@code setCanceled(true)} + 回血 —— 实体从头到尾没离开世界，我们的摘除链也就无从下手。
     * 这里在最后一环驳回取消：死亡就是死亡，复活交给它自己的重建逻辑（那会被
     * {@link SemanticKill} 与轻档摘除接住）。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onDeathLast(net.minecraftforge.event.entity.living.LivingDeathEvent event) {
        if (!BaneConfig.sealOpponentRespawn) {
            return;
        }
        try {
            Entity e = event.getEntity();
            if (!(e instanceof LivingEntity le) || le.level() == null || le.level().isClientSide()) {
                return;
            }
            if (!OpponentLedger.isOpponent(le) || !event.isCanceled()) {
                return;
            }
            event.setCanceled(false);
            long n = RESURRECT_BLOCKED.incrementAndGet();
            GuardEvents.reportThrottled("respawnSeal:" + le.getClass().getName(),
                    "[修1086 复活封印] " + le.getClass().getSimpleName()
                            + " 的死亡被对手取消 ⇒ 已驳回（累计 " + n + " 次；重建由摘除链接管）");
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SettlementTakeover.death", t);
        }
    }

    /** 是否属于"我方带剑玩家 → 第三方实体"这一场景。 */
    private static boolean takeover(Entity target, DamageSource source) {
        if (!(target instanceof LivingEntity le)) {
            return false;
        }
        if (le.level() == null || le.level().isClientSide()) {
            return false;
        }
        if (BaneCore.isRealPlayer(le)) {
            return false;
        }
        String cls = le.getClass().getName();
        if (cls.startsWith("net.minecraft.") || cls.startsWith("com.terminalbane.")) {
            return false;
        }
        // 【修1244】误伤否决：玩家自己放的靶子/宠物/NPC 不该被伤害接管与 1.6 倍加成。
        //   ① 盟友命名空间（用户 allyMods 白名单）一律不碰；
        //   ② 刚生成（<100 tick）或 noAi 的中立实体不碰（刷怪蛋刚放的第三方生物）。
        if (isAllyClass1244(cls)) {
            return false;
        }
        if (le.tickCount < 100) {
            return false;
        }
        if (le instanceof net.minecraft.world.entity.Mob mob && mob.isNoAi()) {
            return false;
        }
        Player attacker = attackerOf(source);
        return attacker != null && BaneGuard.protectedNow(attacker);
    }

    /** 【修1244】目标类是否属于盟友命名空间（BaneConfig.allyMods 子串匹配，与 HookBridge 同口径）。 */
    private static boolean isAllyClass1244(String cls) {
        try {
            String csv = BaneConfig.allyMods;
            if (csv == null || csv.isEmpty() || cls == null) {
                return false;
            }
            String n = cls.replace('/', '.').toLowerCase(java.util.Locale.ROOT);
            for (String raw : csv.split("[,;\\s]+")) {
                String p = raw == null ? "" : raw.trim().replace('/', '.').toLowerCase(java.util.Locale.ROOT);
                if (p.length() < 4 || p.contains("terminalbane")) {
                    continue;
                }
                if (n.startsWith(p) || n.contains("." + p + ".") || n.endsWith("." + p)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static Player attackerOf(DamageSource source) {
        if (source == null) {
            return null;
        }
        Entity direct = source.getEntity();
        if (direct instanceof Player p) {
            return p;
        }
        Entity caused = source.getDirectEntity();
        if (caused instanceof Player p) {
            return p;
        }
        try {
            if (caused instanceof net.minecraft.world.entity.projectile.Projectile pr
                    && pr.getOwner() instanceof Player p) {
                return p;
            }
        } catch (Throwable ignored) {
            /* 允许：老版本/自定义投射物没有 owner */
        }
        return null;
    }

    /** 只上不下：至少 1.6 倍原始 + 6 点穿透，且不低于当前值。 */
    private static float settle(float base, float now) {
        float b = Float.isFinite(base) ? Math.max(0.0F, base) : 0.0F;
        float n = Float.isFinite(now) ? Math.max(0.0F, now) : 0.0F;
        float v = Math.max(b * MULT + PIERCE, n);
        if (!Float.isFinite(v) || v > CAP) {
            v = CAP;
        }
        return v;
    }

    private static String fmt(float v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    /** 供桥/APK 健康面板读取的一行摘要。 */
    public static String summary() {
        return "结算接管=" + HURT_TAKEN.get() + "｜扣血层=" + DAMAGE_TAKEN.get()
                + "｜强行解除取消=" + UNSEALED.get() + "｜回血封印=" + HEAL_BLOCKED.get()
                + "｜复活驳回=" + RESURRECT_BLOCKED.get()
                + (ERRORS.get() > 0L ? "｜异常=" + ERRORS.get() : "");
    }

    /** 计数快照（桥用）：[接管, 扣血层, 解除取消, 回血封印, 复活驳回, 异常]。 */
    public static long[] stats() {
        return new long[]{HURT_TAKEN.get(), DAMAGE_TAKEN.get(), UNSEALED.get(),
                HEAL_BLOCKED.get(), RESURRECT_BLOCKED.get(), ERRORS.get()};
    }
}
