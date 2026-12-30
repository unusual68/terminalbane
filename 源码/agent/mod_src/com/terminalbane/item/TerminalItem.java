package com.terminalbane.item;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.function.Supplier;

/**
 * 【修754】合并终端：右键空气循环模式，潜行右键空气施放，右键实体对目标施放。
 * 底层仍委托原来的 27 件实现；旧物品保留为隐藏别名。
 */
public class TerminalItem extends Item {

    public record Mode(String label, Supplier<Item> item) {}

    private final String title;
    private final List<Mode> modes;

    public TerminalItem(String title, List<Mode> modes, Properties properties) {
        super(properties);
        this.title = title;
        this.modes = List.copyOf(modes);
    }

    /** 【修865】读模式：NBT 有就用 NBT，否则用全局配置（换物品不丢）。 */
    private int index(ItemStack stack) {
        try {
            if (stack != null && stack.hasTag() && stack.getTag() != null
                    && stack.getTag().contains("tbTerminalMode")) {
                return Math.floorMod(stack.getTag().getInt("tbTerminalMode"), this.modes.size());
            }
        } catch (Throwable ignored) {
            /* 允许：NBT 读失败回落到全局 */
        }
        return Math.floorMod(com.terminalbane.core.BaneConfig.terminalModeIndex, this.modes.size());
    }



    private void setIndex(ItemStack stack, int i) {
        int idx = Math.floorMod(i, this.modes.size());
        try {
            stack.getOrCreateTag().putInt("tbTerminalMode", idx);
        } catch (Throwable ignored) {
            /* 允许：写 NBT 失败仍更新全局 */
        }
        // 【修865】同时写全局：换一把终端也记得上次用的模式
        try {
            com.terminalbane.core.BaneConfig.terminalLastIndex = com.terminalbane.core.BaneConfig.terminalModeIndex;
            com.terminalbane.core.BaneConfig.terminalModeIndex = idx;
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 【修865】actionbar 提示：只显示在准星上方，不刷聊天栏。 */
    private static void sayBar(ServerPlayer sp, String msg) {
        try {
            sp.displayClientMessage(net.minecraft.network.chat.Component.literal(msg), true);
        } catch (Throwable ignored) {
            /* 允许：提示失败不影响功能 */
        }
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) return InteractionResultHolder.pass(stack);
        if (!(player instanceof ServerPlayer sp)) return InteractionResultHolder.pass(stack);
        // 【修1030·修死键】潜行右键 = **快速切回上次模式**（兑现 KeyNames 的 terminalLastIndex 承诺）；
        //   不潜行右键 = 施放（最常用）；换模式走 /tbk term <编号>（潜行+右键不再循环）。
        if (sp.isShiftKeyDown()) {
            int last = Math.floorMod(com.terminalbane.core.BaneConfig.terminalLastIndex, modes.size());
            int cur = index(stack);
            if (last != cur) {
                setIndex(stack, last);
                sayBar(sp, "§b" + title + " §7↩ §f" + mode(stack).label()
                        + " §8(已切回上次模式 #" + (last + 1) + "｜/tbk term <编号> 直接跳)");
            } else {
                sayBar(sp, "§7上次模式与当前相同（#" + (last + 1)
                        + "）｜换模式用 /tbk term <编号>");
            }
            return InteractionResultHolder.success(stack);
        }
        // 右键：施放当前模式
        sayBar(sp, "§5施放 §f" + mode(stack).label());
        return mode(stack).item().get().use(level, player, hand);
    }

    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target,
                                                  InteractionHand hand) {
        if (player == null || target == null || player.level().isClientSide()) {
            return InteractionResult.PASS;
        }
        return mode(stack).item().get().interactLivingEntity(stack, player, target, hand);
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.literal("§7当前：§f" + mode(stack).label()));
        tooltip.add(Component.literal("§8右键空气循环 / 潜行右键施放 / 右键实体施放"));
        int i = 0;
        for (Mode m : modes) {
            tooltip.add(Component.literal((i == index(stack) ? "§b▶ " : "§8  ") + m.label()));
            i++;
        }
    }

    private Mode mode(ItemStack stack) {
        return modes.get(index(stack));
    }

    private static void say(ServerPlayer sp, String s) {
        try {
            sp.displayClientMessage(Component.literal(s), false);
        } catch (Throwable ignored) {
            /* 允许：聊天失败不影响动作 */
        }
    }
}
