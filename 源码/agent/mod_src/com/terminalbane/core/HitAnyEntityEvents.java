package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【第32轮修139】左键击中**任何实体**（通用做法左键：对任意实体生效）。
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
        // 【修1097 去重】正常攻击已到服务端 ⇒ 按“挥击代次”绑定，本次挥击的挥击兜底不再补一次
        //   （同一次左键只处决一遍；不再用 150ms 墙钟窗口，卡顿跨 tick 也不会重复）。
        try {
            SwingStrike.noteRealAttack(event.getEntity());
        } catch (Throwable ignored) {
            /* 允许：登记失败只多一次兜底，不影响正确性 */
        }
        // 入口计数必须先于 ModeGate/config return；eligible 与 LOWEST 镜像共用同一判据。
        final boolean eligible = EventArbitrationEligibility.attack(event);
        if (eligible) {
            EventArbitration.markOursEntry(EventArbitration.Surface.ATTACK_ENTITY);
        } else {
            EventArbitration.markOursEntry(EventArbitration.Surface.ATTACK_ENTITY, false);
        }
        // 【修892】★服务端到底收没收到这次攻击★
        //   空手打裸靶子时 `[修881]` 一条都没有 ⇒ 分不清是"客户端没发"还是"服务端没进 hurt"。
        //   Forge 的 AttackEntityEvent 在 Player.attack 里、isAttackable 判定**之前**触发 ⇒
        //   这一条出现 = 服务端确实收到了攻击（之后没伤害就是链上的问题）；
        //   这一条不出现 = 攻击压根没到服务端（纯客户端/准心问题）。
        try {
            Entity t892 = event.getTarget();
            Player p892 = event.getEntity();
            com.terminalbane.core.GuardEvents.reportThrottled(
                    "atkEvent892:" + (t892 == null ? "null" : t892.getUUID()),
                    "[修892 攻击事件到达] 目标=" + (t892 == null ? "null" : t892.getName().getString())
                            + "｜class=" + (t892 == null ? "null" : t892.getClass().getSimpleName())
                            + "｜isBare=" + FakeHolderSpawner.isBare(t892)
                            + "｜isAttackable=" + (t892 != null && t892.isAttackable())
                            + "｜held=" + (p892 == null ? "?"
                                    : (p892.getMainHandItem().isEmpty() ? "empty"
                                    : String.valueOf(p892.getMainHandItem().getItem()))));
        } catch (Throwable ignored892) {
            /* 允许：诊断失败不影响攻击链 */
        }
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
            if (target == null || target == player
                    || !CombatPolicy.mayAttack(player, target)) {
                return; // 【只排除自己】目标类型不再构成免打闸
            }
            if (target.isAttackable()) {
                return; // 生物 / 铠甲架等：交给 onLeftClickEntity（原有处决链）
            }
            ItemStack held = player.getMainHandItem();
            if (held.isEmpty() || !held.is(TerminalBaneMod.BANE_SWORD.get())) {
                return; // 手里是别的 → 不干预
            }
            event.setCanceled(true);
            if (!SwordEntry.reserve(player, target)) {
                return; // 同 tick 的重复事件仍要取消，但不重复落雷或清除
            }
            BaneCore.hitBolts(target); // 雷电
            EventArbitration.markAction(EventArbitration.Surface.ATTACK_ENTITY);
            try {
                target.discard();
                StoragePurger.purge(player.level(), target);
            } catch (Throwable t) {
                SilentWatch.note("HitAnyEntityEvents.onAttackEntity.discard", t);
            }
        } catch (Throwable t) {
            SilentWatch.note("HitAnyEntityEvents.onAttackEntity", t);
        }
    }
}