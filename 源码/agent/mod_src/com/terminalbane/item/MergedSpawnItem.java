package com.terminalbane.item;

import com.terminalbane.entity.ResearchMob;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

import java.util.List;

/** 【修754】合并生物投放器：右键空气循环 Mode，右键方块生成；旧投放器保留为隐藏别名。 */
public class MergedSpawnItem extends Item {

    private final String title;
    private final List<ResearchMob.Mode> modes;

    public MergedSpawnItem(String title, List<ResearchMob.Mode> modes, Properties properties) {
        super(properties);
        this.title = title;
        this.modes = List.copyOf(modes);
    }

    private int index(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        int i = tag == null ? 0 : tag.getInt("tbSpawnMode");
        return Math.floorMod(i, this.modes.size());
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) return InteractionResultHolder.pass(stack);
        if (!(player instanceof ServerPlayer sp)) return InteractionResultHolder.pass(stack);
        int next = index(stack) + 1;
        stack.getOrCreateTag().putInt("tbSpawnMode", Math.floorMod(next, modes.size()));
        sp.displayClientMessage(Component.literal("§5[元设定权柄] §b" + title + " §7→ §f"
                + modes.get(index(stack)).name() + " §7（右键空气循环；右键方块生成）"), false);
        return InteractionResultHolder.success(stack);
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        if (!(ctx.getLevel() instanceof net.minecraft.server.level.ServerLevel)) {
            return InteractionResult.SUCCESS;
        }
        ResearchMob.Mode mode = modes.get(index(ctx.getItemInHand()));
        return new ResearchSpawnItem(mode, new Item.Properties()).useOn(ctx);
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.literal("§7当前：§f" + modes.get(index(stack)).name()));
        int i = 0;
        for (ResearchMob.Mode m : modes) {
            tooltip.add(Component.literal((i == index(stack) ? "§b▶ " : "§8  ") + m.name()));
            i++;
        }
    }
}
