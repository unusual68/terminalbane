package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【第31轮修73】命中即劈闪电的**兜底入口**（仿 外部模组 的 FoxBlade 攻击召唤闪电）。
 * <p>
 * 为什么还要这一层：剑的处决路径有好几条（左键 onLeftClickEntity、hurtEnemy、剑自带判定 / 无穷湮灭），
 * 只在其中两条里调 {@link BaneCore#hitBolts} 容易漏（用户实测“击中生物的闪电不行”）。
 * 这里直接挂 {@code LivingHurtEvent}：**只要攻击者手里是我们的剑**，任何命中都会劈闪电。
 * <p>
 * 只在服务端生效；{@code hitBolts} 内部会再判 config（数量 / visualOnly / 是否开启）。
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class HitLightningEvents {

    private HitLightningEvents() {
    }

    @SubscribeEvent
    public static void onLivingHurt(LivingHurtEvent event) {
        // 入口计数必须先于 ModeGate/config return；eligible 与 LOWEST 镜像共用同一判据。
        final boolean eligible = EventArbitrationEligibility.hurt(event);
        if (eligible) {
            EventArbitration.markOursEntry(EventArbitration.Surface.LIVING_HURT);
        } else {
            EventArbitration.markOursEntry(EventArbitration.Surface.LIVING_HURT, false);
        }
        try {
            // 【2026-10-21 · 评审 P0-1】安全/研究档：不生成闪电实体/粒子。
            if (ModeGate.skip("HitLightning")) {
                return;
            }
            if (!BaneConfig.combatMaster || !BaneConfig.hitLightning) {
                return;
            }
            LivingEntity target = event.getEntity();
            if (target == null || target.level().isClientSide()) {
                return;
            }
            Entity src = event.getSource() == null ? null : event.getSource().getEntity();
            if (!(src instanceof Player player)) {
                return;
            }
            ItemStack held = player.getMainHandItem();
            if (held.isEmpty() || !held.is(TerminalBaneMod.BANE_SWORD.get())
                    || !CombatPolicy.mayAttack(player, target)) {
                return;
            }
            BaneCore.hitBolts(target);
            EventArbitration.markAction(EventArbitration.Surface.LIVING_HURT);
        } catch (Throwable t) {
            SilentWatch.note("HitLightningEvents.onLivingHurt", t);
        }
    }
}
