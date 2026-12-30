package com.terminalbane.item;

import java.util.List;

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

/**
 * 【修1098】**因果戳**（{@code terminalbane:tb_impl_field_stamp}）：字段指纹与差异报告。
 *
 * <h2>两个入口</h2>
 * <ol>
 *   <li><b>右键实体</b>：第一次拍指纹；再右键同一目标 ⇒ 出差异报告（指纹保留，可反复比）；</li>
 *   <li><b>右键空气</b>：清空全部指纹。</li>
 * </ol>
 *
 * <p>报告会明确区分"能下结论的"和"不能下结论的"：{@code health} 变了而我方写血计数没涨 ⇒
 * 高置信外源；其余字段只报差异，不硬编归因。这是刻意的——见
 * {@link com.terminalbane.core.FieldStamp} 的类注释。
 *
 * <p>只读，不写任何字段；实现在 {@link com.terminalbane.core.FieldStamp}。
 */
public class FieldStampItem extends Item {

    public FieldStampItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target,
                                                  InteractionHand hand) {
        if (player == null || target == null) {
            return InteractionResult.PASS;
        }
        if (player.level().isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        if (!(player instanceof ServerPlayer sp)) {
            return InteractionResult.PASS;
        }
        say(sp, com.terminalbane.core.FieldStamp.stampOrDiff(sp, target));
        return InteractionResult.SUCCESS;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) {
            return InteractionResultHolder.pass(stack);
        }
        if (!(player instanceof ServerPlayer sp)) {
            return InteractionResultHolder.pass(stack);
        }
        say(sp, com.terminalbane.core.FieldStamp.clearAll(sp));
        return InteractionResultHolder.success(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.literal("§7右键实体：拍指纹 / 再右键出差异报告"));
        tooltip.add(Component.literal("§7右键空气：清空全部指纹"));
        tooltip.add(Component.literal("§8只读，不写任何字段"));
    }

    private static void say(ServerPlayer sp, String s) {
        try {
            sp.displayClientMessage(Component.literal(s), false);
        } catch (Throwable ignored) {
            /* 允许：聊天失败不影响动作 */
        }
    }
}
