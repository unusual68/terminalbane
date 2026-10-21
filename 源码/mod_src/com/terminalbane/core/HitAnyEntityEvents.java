package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【第32轮修139】左键击中**任何实体**（学「永爱之刃」左键：对任意实体生效）。
 * <p>
 * 原版 {@code Player.attack} 只对 {@code isAttackable()==true} 的实体走完整流程（物品的
 * {@code onLeftClickEntity} 也在其中）——所以**掉落物 / 经验球 / 船 / 矿车 / 画 / TNT 等"打不到"**。
 * <p>
 * 本监听挂在 Forge 的 {@link AttackEntityEvent}（在 {@code isAttackable} 判定**之前**触发）：
 * 把"不可攻击目标"补上——**清除 + 雷电 + 取消**；生物仍走原来的 {@code onLeftClickEntity} 处决链
 * （这里检测到 {@code isAttackable()} 直接跳过，避免重复）。
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class HitAnyEntityEvents {

    private HitAnyEntityEvents() {
    }

    @SubscribeEvent
    public static void onAttackEntity(AttackEntityEvent event) {
        try {
            // 【2026-10-21 · 评审 P0-1】安全/研究档：不删实体（只记账“被模式跳过”）。
            if (ModeGate.skip("HitAnyEntity")) {
                return;
            }
            if (!BaneConfig.combatMaster || !BaneConfig.leftClickKill || !BaneConfig.leftClickHitAny) {
                return;
            }
            Player player = event.getEntity();
            if (player == null || player.level().isClientSide()) {
                return;
            }
            Entity target = event.getTarget();
            if (target == null || target == player || target instanceof Player) {
                return; // 玩家之间的攻击仍走原版 / 原有路径
            }
            if (target.isAttackable()) {
                return; // 生物 / 铠甲架等：交给 onLeftClickEntity（原有处决链）
            }
            ItemStack held = player.getMainHandItem();
            if (held.isEmpty() || !held.is(TerminalBaneMod.BANE_SWORD.get())) {
                return; // 手里是别的 → 不干预
            }
            event.setCanceled(true);
            BaneCore.hitBolts(target); // 雷电（学永爱"左键击中 → 劈雷"）
            try {
                target.discard();
                StoragePurger.purge(player.level(), target);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }
}