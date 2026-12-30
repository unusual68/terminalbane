package com.terminalbane.core;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EM · 修602】<b>自定义伤害底牌</b>（{@code terminalbane:tb_death_card}）。
 *
 * <p>数据面：{@code data/terminalbane/damage_type/tb_death_card.json} ＋ 追加进 minecraft 的
 * {@code bypasses_armor} / {@code bypasses_invulnerability} / {@code bypasses_resistance} 三个标签
 * ⇒ 全 bypass：无敌 / 护甲 / 抗性；“冷却”在 1.20.1 没有对应标签 ⇒ 命中前<b>手动清 invulnerableTime</b> 兜底。
 *
 * <p>用法：处决链（{@code BaneCore.execute}）先开拆甲窗，再 {@link #strike(LivingEntity)} 走原版死亡链
 * （能死就死；死不了还有手搓强制伤兜底）。只对非真玩家生效；开关 {@code deathCard}。
 */
public final class DeathCard {

    public static final AtomicLong STRIKES = new AtomicLong();
    public static final AtomicLong KILLS = new AtomicLong();

    private DeathCard() {
    }

    /** 打一发全 bypass 伤害（返回 hurt 是否放行）。 */
    /**
     * 【修802】构造 {@code terminalbane:tb_death_card} 伤害源（带 8 个 bypass 标签）。
     * 主处决链优先用它：比 {@code genericKill()} 多 bypass 护甲/抗性/冷却/效果/附魔/盾。
     *
     * @return 拿不到注册表时返回 null（调用方回落到 genericKill）
     */
    public static DamageSource source(net.minecraft.world.entity.Entity target) {
        try {
            if (target == null || !(target.level() instanceof net.minecraft.server.level.ServerLevel sl)) {
                return null;
            }
            return new DamageSource(sl.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                    .getHolderOrThrow(ResourceKey.create(Registries.DAMAGE_TYPE,
                            new ResourceLocation("terminalbane", "tb_death_card"))));
        } catch (Throwable t) {
            SilentWatch.note("DeathCard.source", t);
            return null;
        }
    }

    public static boolean strike(LivingEntity target) {
        try {
            // 【修603】调用者验证：只认本域（拦“借刀背锅”）
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.DeathCard")) {
                CallerGuard.report("DeathCard.strike",
                        target == null ? "" : ("target=" + target.getClass().getSimpleName()));
                return false;
            }
            if (target == null) {
                return false;
            }
            if (!(target.level() instanceof ServerLevel sl)) {
                return false;
            }
            if (BaneCore.isRealPlayer(target)) {
                return false;
            }
            STRIKES.incrementAndGet();
            try {
                target.invulnerableTime = 0;
            } catch (Throwable ignored) {
            }
            try {
                target.hurtTime = 0;
            } catch (Throwable ignored) {
            }
            try {
                target.deathTime = 0;
            } catch (Throwable ignored) {
            }
            DamageSource src;
            try {
                src = new DamageSource(sl.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                        .getHolderOrThrow(ResourceKey.create(Registries.DAMAGE_TYPE,
                                new ResourceLocation("terminalbane", "tb_death_card"))));
            } catch (Throwable t) {
                return false;
            }
            boolean ok = false;
            try {
                ok = target.hurt(src, Float.MAX_VALUE);
            } catch (Throwable ignored) {
            }
            try {
                if (target.isDeadOrDying() || target.getHealth() <= 0.0F) {
                    KILLS.incrementAndGet();
                }
            } catch (Throwable ignored) {
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "底牌=击" + STRIKES.get() + "/倒" + KILLS.get();
    }
}
