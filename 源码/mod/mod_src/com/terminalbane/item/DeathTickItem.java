package com.terminalbane.item;

import java.util.List;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.DeathTickSweep;
import com.terminalbane.core.SilentWatch;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

/**
 * 【新增 · 2026-12-13 / 同日改写为自伤测试型】**死亡物品**（{@code terminalbane:death_tick_item}）。
 *
 * <p>把它放在背包里（不用手持），后端 {@link DeathTickSweep} 每 tick 把**持有者自己**打进死亡链
 * —— 对标对手“第三方覆盖层物品”在背包里每 tick 调 killPlayer 的机制。只杀持有者，
 * 不打其他玩家、不打生物、不打我方实体。
 *
 * <h3>操作</h3>
 * <ul>
 *   <li><b>右键</b>：切换开关（{@link BaneConfig#deathTickItemEnabled}），会落盘；</li>
 *   <li><b>放进背包</b>：按 {@link BaneConfig#deathTickItemPeriodMs} 周期自伤；</li>
 *   <li><b>加强</b>：破持剑/金身免死闸、每 tick 多段强杀、全档位生效、禁止丢弃。</li>
 * </ul>
 *
 * <p>全档位生效；只伤持有者，其他玩家/生物/我方实体不受影响。
 */
public class DeathTickItem extends Item {

    public DeathTickItem(Properties properties) {
        super(properties);
    }

    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        try {
            if (level == null || level.isClientSide()) {
                return;
            }
            if (!(entity instanceof ServerPlayer sp)) {
                return;
            }
            DeathTickSweep.onInventoryTick(sp);
        } catch (Throwable t) {
            SilentWatch.note("DeathTickItem.inventoryTick", t);
        }
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) {
            return InteractionResultHolder.pass(stack);
        }
        try {
            BaneConfig.deathTickItemEnabled = !BaneConfig.deathTickItemEnabled;
            if (!BaneConfig.deathTickItemEnabled) {
                // 关掉物品才撤销自伤会话；否则重生后玩家闸会重新拦住处决链
                com.terminalbane.core.SelfKillPass.leaveSession(player);
                // 【2026-12-15】关掉物品同时清掉本玩家的节流/退避状态，下次开启从零开始
                // 【2026-12-16】并取回“持有即保护”被暂离的第三方物品（丢在脚边的那些）
                if (player instanceof ServerPlayer spRel) {
                    DeathTickSweep.release(spRel);
                }
                // 清掉自伤过程中被 KillRecheck 误登记的自己（日志实证会封自己 UUID 并落盘）
                com.terminalbane.core.HardBan.clearUuid(player.getUUID());
            } else if (player instanceof ServerPlayer spArm) {
                // 【2026-12-16】重新开启：清掉重生宽限，立即生效
                DeathTickSweep.arm(spArm);
            }
            BaneConfig.save();
            player.displayClientMessage(Component.literal(
                    "§5[元设定权柄] §7背包死亡物品（加强自伤）：§"
                            + (BaneConfig.deathTickItemEnabled ? "a开" : "c关")
                            + "§7（周期 " + BaneConfig.deathTickItemPeriodMs + " ms"
                            + "｜全档位｜破免死｜多段强杀）"), false);
            return InteractionResultHolder.success(stack);
        } catch (Throwable t) {
            SilentWatch.note("DeathTickItem.use", t);
            return InteractionResultHolder.pass(stack);
        }
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.literal("§c在背包里：每 tick 把持有者自己打进死亡链（多段强杀）"));
        tooltip.add(Component.literal("§7右键：切换开关（默认开，会落盘）"));
        tooltip.add(Component.literal("§7全档位生效／破持剑金身免死／不可丢弃"));
        tooltip.add(Component.literal("§8周期 deathTickItemPeriodMs=0 即每次 tick；只伤持有者"));
    }
}
