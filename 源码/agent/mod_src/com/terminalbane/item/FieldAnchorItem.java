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
 * 【修1098】**回溯锚**（{@code terminalbane:tb_impl_field_anchor}）：字段锚的物品入口。
 *
 * <h2>两个入口（手机上只有"右键实体"和"右键空气"两种手势）</h2>
 * <ol>
 *   <li><b>右键实体</b> ⇒ 拍一张字段底片（存 3 代），并记住"下次右键空气回滚它"；</li>
 *   <li><b>右键空气</b> ⇒ 回滚该玩家 30 秒内最后拍过的目标；超时/目标不在世界会明确拒绝。</li>
 * </ol>
 *
 * <p>为什么"拍"和"回"要物理分离：回滚是危险动作。如果做成"连点两次右键实体 = 回滚"，
 * 手机上双击几乎必然误触；拆成两个手势后，误触最多多拍一张底片（无副作用）。
 *
 * <p>实现全在 {@link com.terminalbane.core.FieldAnchor}；本类只做服务端门禁与聊天栏反馈。
 * 客户端 {@code use()} 直接 pass（单人内置服同 JVM，两端都执行会拍两次）。
 */
public class FieldAnchorItem extends Item {

    public FieldAnchorItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target,
                                                  InteractionHand hand) {
        if (player == null || target == null) {
            return InteractionResult.PASS;
        }
        if (player.level().isClientSide()) {
            // 客户端只回 SUCCESS（摆臂），真正的活服务端干
            return InteractionResult.SUCCESS;
        }
        if (!(player instanceof ServerPlayer sp)) {
            return InteractionResult.PASS;
        }
        say(sp, com.terminalbane.core.FieldAnchor.snap(sp, target));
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
        say(sp, com.terminalbane.core.FieldAnchor.rollbackLast(sp));
        return InteractionResultHolder.success(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.literal("§7右键实体：拍字段底片（3 代）"));
        tooltip.add(Component.literal("§7右键空气：回滚 30 秒内最后拍的目标"));
        tooltip.add(Component.literal("§8只拍数值/布尔/String 字段；身份与运动字段不动"));
    }

    private static void say(ServerPlayer sp, String s) {
        try {
            sp.displayClientMessage(Component.literal(s), false);
        } catch (Throwable ignored) {
            /* 允许：聊天失败不影响动作 */
        }
    }
}
