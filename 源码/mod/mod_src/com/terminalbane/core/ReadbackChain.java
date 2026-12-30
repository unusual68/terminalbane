package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1274 · 通用做法生命实现】读回验证策略链：写血不是"并列全跑"，而是**按序尝试 + 每步读回判定**。
 *
 * <p>外部生命实现（1.20.1 Forge, MIT）的核心纪律：每次写血后读回 {@code getHealth()} 判定成败，
 * 失败就自动降级到下一步；不猜字段名、不点名 mod。本类把这套纪律移植为纯 Java：
 * <ol>
 *   <li>写前先读基线 {@code before}（{@link TrueHealth#health} 三路对账）；</li>
 *   <li>按顺序跑各策略，每跑一步读回：若读数显著下降 ⇒ 判成功收工；否则降级下一策略；</li>
 *   <li>策略顺序：深改血(通用字段/对象图/附着状态/持久数据) → 字段试探 → 同步槽扣减 → 钉零 → 降上限；</li>
 *   <li>全程仍活着 ⇒ 交给 {@link SustainedPressure} 做按回填速率的持续施压（不在这里自旋）。</li>
 * </ol>
 *
 * <p>对比加强：我方原 {@link DeepHealthCoverage#apply} 是"四路全跑、失败只记账"，不知道哪路真正生效；
 * 本链把它变成"第一步 + 读回验证"，读不回才动用更激进的后续手段，省预算且能自证。
 *
 * <p>安全边界：只服务端、非真玩家；每步 try/catch；开关 {@link BaneConfig#readbackChain}。
 */
public final class ReadbackChain {

    public static final AtomicLong RUNS = new AtomicLong();
    public static final AtomicLong STEP_OK = new AtomicLong();
    public static final AtomicLong HANDOFF_PRESSURE = new AtomicLong();

    /** 读回判定：读数比基线下降超过该值即视为"这一刀生效"。 */
    private static final float VERIFY_EPS = 0.01F;

    private ReadbackChain() {
    }

    /**
     * 对已判死目标跑读回验证策略链。返回 true = 至少一步把读数写下去（或已确认离场）。
     * 全失败时入持续施压队列并返回 false。
     */
    public static boolean apply(LivingEntity target) {
        if (!BaneConfig.readbackChain || target == null || target.level() == null
                || target.level().isClientSide()) {
            return false;
        }
        if (target instanceof Player p && BaneCore.isRealPlayer(p)) {
            return false;
        }
        RUNS.incrementAndGet();
        try {
            if (target.isRemoved()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        float before = TrueHealth.health(target);
        // 策略1：深层改血（VarHandle/Cap/附着状态/持久）——最通用，先试
        if (step(target, before, 1)) {
            return true;
        }
        // 策略2：行为指纹字段试探写 0
        if (step(target, before, 2)) {
            return true;
        }
        // 策略3：同步槽扣减（外部同步数据 式）
        if (step(target, before, 3)) {
            return true;
        }
        // 策略4：降 maxHealth 上限（血被钉在上限时的替代路，外部生命实现 MAX_HEALTH）
        if (step(target, before, 4)) {
            return true;
        }
        // 全失败 ⇒ 持续施压（按对方回填速率走），不在这里自旋
        try {
            if (SustainedPressure.enroll(target)) {
                HANDOFF_PRESSURE.incrementAndGet();
            }
        } catch (Throwable t) {
            SilentWatch.count("ReadbackChain.pressure", t);
        }
        return false;
    }

    /** 跑一步并读回判定：读数相对基线显著下降即成功。 */
    private static boolean step(LivingEntity target, float before, int which) {
        try {
            boolean acted = false;
            switch (which) {
                case 1:
                    acted = DeepHealthCoverage.apply(target);
                    break;
                case 2:
                    acted = HealthFieldProbe.writeHealth(target, 0.0F) > 0;
                    break;
                case 3:
                    acted = HealthFieldProbe.debitByDataItem(target, Math.max(1.0F, before)) > 0.0F;
                    break;
                case 4:
                    acted = MaxHealthTactic.lowerCap(target);
                    break;
                default:
                    return false;
            }
            if (!acted) {
                return false;
            }
            float after = TrueHealth.health(target);
            // 读回判定：显著下降，或已确认离场
            if (after + VERIFY_EPS < before || after <= VERIFY_EPS || target.isRemoved()) {
                STEP_OK.incrementAndGet();
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.count("ReadbackChain.step" + which, t);
        }
        return false;
    }

    public static String line() {
        return "读回链=跑" + RUNS.get() + "/成" + STEP_OK.get() + "/转压" + HANDOFF_PRESSURE.get();
    }
}
