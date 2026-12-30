package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;

/** MC-facing adapters for the pure {@link EventArbitration} accounting core. */
public final class EventArbitrationEligibility {

    private EventArbitrationEligibility() {
    }

    /**
     * Eligibility deliberately excludes config and mode switches: those switches
     * may short-circuit the feature after the handler has been entered, and that
     * entry must remain observable rather than becoming a false starvation alarm.
     */
    public static boolean attack(AttackEntityEvent event) {
        try {
            if (event == null) {
                return false;
            }
            Player player = event.getEntity();
            Entity target = event.getTarget();
            if (player == null || target == null || target == player || target instanceof Player
                    || player.level() == null || player.level().isClientSide()) {
                return false;
            }
            ItemStack held = player.getMainHandItem();
            return held != null && !held.isEmpty()
                    && held.is(TerminalBaneMod.BANE_SWORD.get())
                    && CombatPolicy.mayAttack(player, target);
        } catch (Throwable t) {
            SilentWatch.note("EventArbitrationEligibility.attack", t);
            return false;
        }
    }

    /** Same eligibility predicate as the LivingHurt handler and its mirror. */
    public static boolean hurt(LivingHurtEvent event) {
        try {
            if (event == null) {
                return false;
            }
            LivingEntity target = event.getEntity();
            Entity source = event.getSource() == null ? null : event.getSource().getEntity();
            if (target == null || source == null || !(source instanceof Player)
                    || target.level() == null || target.level().isClientSide()) {
                return false;
            }
            Player player = (Player) source;
            ItemStack held = player.getMainHandItem();
            return held != null && !held.isEmpty()
                    && held.is(TerminalBaneMod.BANE_SWORD.get())
                    && CombatPolicy.mayAttack(player, target);
        } catch (Throwable t) {
            SilentWatch.note("EventArbitrationEligibility.hurt", t);
            return false;
        }
    }
}
