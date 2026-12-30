package com.terminalbane.core;

import com.terminalbane.item.BaneSwordItem;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * 【20261222 · 参照回响物语 handleInteract 拦截】**我方剑的攻击包接管**（服务端）。
 *
 * <p>原版 {@code ServerGamePacketListenerImpl.m_6946_}(handleInteract) 做两件会挡路的事：
 * <ul>
 *   <li>先按 6 格交互距离过滤：超过 {@code Mth.square(6.0)} 的攻击包直接静默丢弃 ——
 *       我方剑的攻击距离属性是溢出值，客户端可合法发出更远的左键攻击包，但服务端会把它丢掉；</li>
 *   <li>攻击目标若是掉落物/经验球/箭（{@code ItemEntity/ExperienceOrb/AbstractArrow}），
 *       其内部攻击回调会直接 {@code disconnect("multiplayer.disconnect.invalid_entity_attacked")} 踢人。</li>
 * </ul>
 * <p>本类只在“原版会拒绝/丢弃”的边界接管：主手我方剑、总闸/对照模式允许、目标是攻击包、
 * 目标不是玩家/自己；普通近战目标（6 格内、非掉落物等）不接管，仍走原版 Player.attack 与其它 mod 的交互链。
 * 超距上限 max(64, specialRange) 格，避免无上限越界。
 */
public final class SwordInteractGate {

    private static final java.util.concurrent.atomic.AtomicLong INVALID_TAKEOVER =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong FAR_TAKEOVER =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong CANCELLED =
            new java.util.concurrent.atomic.AtomicLong();

    private SwordInteractGate() {
    }

    /** 返回 true = 本包已被接管，需要 cancel 原版 handleInteract。 */
    public static boolean handle(ServerPlayer sp, ServerboundInteractPacket packet, ServerLevel level) {
        try {
            if (sp == null || packet == null || level == null || sp.level() != level || sp.isSpectator()) {
                return false;
            }
            if (ModeGate.strictBaseline() || ModeGate.observationOnly()) {
                return false;
            }
            if (!BaneConfig.combatMaster || !BaneConfig.leftClickKill) {
                return false;
            }
            ItemStack stack = sp.getMainHandItem();
            if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof BaneSwordItem sword)) {
                return false;
            }
            Entity target = packet.getTarget(level);
            if (target == null || target == sp || target instanceof Player) {
                return false;
            }
            final boolean[] attack = {false};
            try {
                packet.dispatch(new ServerboundInteractPacket.Handler() {
                    @Override
                    public void onInteraction(InteractionHand hand) {
                    }

                    @Override
                    public void onInteraction(InteractionHand hand, Vec3 pos) {
                    }

                    @Override
                    public void onAttack() {
                        attack[0] = true;
                    }
                });
            } catch (Throwable ignored) {
                return false;
            }
            if (!attack[0]) {
                return false;
            }
            boolean invalidTarget = target instanceof ItemEntity || target instanceof ExperienceOrb
                    || target instanceof AbstractArrow;
            // 原版 f_215198_ = Mth.square(6.0)：AABB 到眼睛的距离平方 ≥ 36 就会被静默丢弃。
            boolean vanillaTooFar = target.getBoundingBox().distanceToSqr(sp.getEyePosition()) >= 36.0D;
            if (!invalidTarget && !vanillaTooFar) {
                return false;   // 普通近战：交回原版
            }
            double maxRange = Math.max(64.0D, Math.min(512.0D, BaneConfig.specialRange));
            double d2 = target.distanceToSqr(sp);
            if (d2 > maxRange * maxRange) {
                // 超距太远：若原版会踢人（非法目标）也必须取消；否则交回原版静默丢弃
                if (invalidTarget) {
                    CANCELLED.incrementAndGet();
                    return true;
                }
                return false;
            }
            if (invalidTarget) {
                boolean handled = false;
                try {
                    handled = sword.onLeftClickEntity(stack, sp, target);
                } catch (Throwable ignored) {
                }
                if (!handled && BaneConfig.attackOtherEntities) {
                    try {
                        Engagement.mark(target);
                        if (SwordEntry.claim(sp, target, "swordInteractGate")) {
                            KillContext.nextTrigger("sword");
                            handled = BaneCore.execute(target, sp);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                CANCELLED.incrementAndGet();
                if (handled) {
                    INVALID_TAKEOVER.incrementAndGet();
                }
                GuardEvents.reportThrottled("swordInteractGate:invalid",
                        "[剑·攻击包接管] 非法攻击目标已走我方处决链（避免原版 invalid_entity_attacked 踢出）：目标="
                                + target.getClass().getSimpleName() + "｜handled=" + handled
                                + "｜累计=" + INVALID_TAKEOVER.get());
                return true;   // 无论是否击杀都取消：原版对这类目标会直接 disconnect
            }
            // 超出原版 6 格交互距离的活体目标：走剑的完整准入/处决/收容链
            boolean handled = false;
            try {
                handled = sword.onLeftClickEntity(stack, sp, target);
            } catch (Throwable ignored) {
            }
            if (handled) {
                FAR_TAKEOVER.incrementAndGet();
                GuardEvents.reportThrottled("swordInteractGate:far",
                        "[剑·攻击包接管] 超距攻击包已走我方处决链：目标=" + target.getClass().getSimpleName()
                                + "｜距离=" + String.format(java.util.Locale.ROOT, "%.1f", Math.sqrt(d2))
                                + "格｜累计=" + FAR_TAKEOVER.get());
            }
            return handled;    // 未通过我方准入 ⇒ 交回原版（原版会静默丢弃，不额外改变行为）
        } catch (Throwable t) {
            SilentWatch.note("SwordInteractGate.handle", t);
            return false;
        }
    }

    public static String line() {
        return "剑攻击包接管=非法" + INVALID_TAKEOVER.get() + "/超距" + FAR_TAKEOVER.get() + "/取消" + CANCELLED.get();
    }
}
