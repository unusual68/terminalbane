package com.terminalbane.item;

import java.util.List;

import com.terminalbane.core.SilentWatch;
import com.terminalbane.entity.SwordWarden;
import com.terminalbane.TerminalBaneMod;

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
 * 【新增 · 2026-12-14】**血量防御测试靶投放器**（{@code terminalbane:health_test_target}）。
 *
 * <p>右键空气：在面前生成一只带自定义命源 {@code haveTestHealth()} 的 SwordWarden
 * （普通 setHealth/hurt/die 全部无效）。
 * 右键已有 SwordWarden：把它武装成测试靶。
 *
 * <p>用途：验证死亡链的“自定义命源”适配器（{@code CustomLifeProbe.zero}）是否还能击穿；
 * 若打不死，说明对方用了新的自定义血槽命名，需要加新适配器。
 */
public class HealthTestTargetItem extends Item {

    public HealthTestTargetItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target,
                                                  InteractionHand hand) {
        if (player == null || target == null || player.level().isClientSide()) {
            return InteractionResult.PASS;
        }
        if (!(target instanceof SwordWarden warden)) {
            say(player, "§c[血量测试靶] 只能武装 SwordWarden（剑御傀儡）");
            return InteractionResult.PASS;
        }
        try {
            warden.armHealthDummy();
            say(player, "§a[血量测试靶] 已武装：自定义命源 haveTestHealth=4096（常规改血/伤害/死亡全无效）");
            return InteractionResult.SUCCESS;
        } catch (Throwable t) {
            SilentWatch.note("HealthTestTargetItem.arm", t);
            return InteractionResult.PASS;
        }
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) {
            return InteractionResultHolder.pass(stack);
        }
        try {
            if (!(player instanceof ServerPlayer sp)) {
                return InteractionResultHolder.pass(stack);
            }
            SwordWarden warden = TerminalBaneMod.SWORD_WARDEN.get().create(level);
            if (warden == null) {
                say(player, "§c[血量测试靶] 生成失败");
                return InteractionResultHolder.pass(stack);
            }
            net.minecraft.world.phys.Vec3 pos = player.getEyePosition().add(
                    player.getLookAngle().scale(3.0D));
            warden.setPos(pos.x, pos.y - 1.0D, pos.z);
            level.addFreshEntity(warden);
            warden.armHealthDummy();
            say(player, "§a[血量测试靶] 已生成：haveTestHealth=4096（测试死亡链自定义命源适配器）");
            return InteractionResultHolder.success(stack);
        } catch (Throwable t) {
            SilentWatch.note("HealthTestTargetItem.use", t);
            return InteractionResultHolder.pass(stack);
        }
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.literal("§c右键空气：生成血量防御测试靶"));
        tooltip.add(Component.literal("§7右键剑御傀儡：把它武装成测试靶"));
        tooltip.add(Component.literal("§8自定义命源 haveTestHealth=4096，常规改血无效"));
    }

    private static void say(Player player, String text) {
        try {
            player.displayClientMessage(Component.literal(text), false);
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }
}
