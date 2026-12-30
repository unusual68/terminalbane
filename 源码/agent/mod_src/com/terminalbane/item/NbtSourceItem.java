package com.terminalbane.item;

import com.terminalbane.core.BaneConfig;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/**
 * 【修662 · 2026-11-04】**无限 NBT 获取器**（{@code terminalbane:nbt_source}）。
 *
 * <h3>它是什么</h3>
 * 一件工具：右键打开输入界面，填「注册名 + 可选 SNBT」，就能拿到**任何 mod 的任何物品**，
 * 并且 NBT 由你写。研究台需要它 —— 测一把对手的剑、一个没进创造栏的物品、一段特定的
 * {@code display/AttributeModifiers/BlockEntityTag}，都不必再去翻创造栏或背指令语法。
 *
 * <h3>为什么服务端 use() 不做事</h3>
 * 界面是客户端的东西。这里（服务端也会跑）**只返回 pass**，真正的动作在
 * {@code client/NbtSourceScreen} 里由玩家点按钮触发 ⇒ 服务端类永远不会碰到客户端类
 * （"服务端加载客户端类直接崩"是本工程踩过的老坑，见 TerminalBaneMod 构造器的注释）。
 *
 * <h3>四个入口（都能拿到同一件东西）</h3>
 * <ol>
 *   <li>右键获取器 ⇒ 打开输入界面；</li>
 *   <li>潜行 + 右键 ⇒ 直接把**主手那件物品连同全部 NBT**复制一份（最快的"我要这个"）；</li>
 *   <li>{@code /tbk nbt <注册名> [数量] [SNBT]} ⇒ 命令行版（手机打字不方便时的退路）；</li>
 *   <li>界面里的「最近用过」列表 ⇒ 一次点击重复上次的结果。</li>
 * </ol>
 *
 * <p>开关 {@link BaneConfig#nbtSourceEnabled}；上限 {@link BaneConfig#nbtSourceMaxCount}。
 */
public class NbtSourceItem extends Item {

    public NbtSourceItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        // 服务端：什么都不做（界面与发放都在客户端 → 服务端线程的路径上，
        // 见 client/NbtSourceScreen；这样专用服务器加载本类时不会解析到任何客户端类型）。
        if (!level.isClientSide()) {
            return InteractionResultHolder.pass(stack);
        }
        try {
            if (!BaneConfig.nbtSourceEnabled) {
                player.displayClientMessage(Component.literal(
                        "§5[元设定权柄] §cNBT 获取器已被配置关闭（nbtSourceEnabled=false）"), true);
                return InteractionResultHolder.pass(stack);
            }
            // 潜行右键 = 直接复制主手（界面对"我就想要这个"太慢）
            if (player.isShiftKeyDown()) {
                com.terminalbane.core.NbtSourceClientBridge.duplicateHeld();
                return InteractionResultHolder.success(stack);
            }
            com.terminalbane.core.NbtSourceClientBridge.open();
            return InteractionResultHolder.success(stack);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("NbtSourceItem.use", t);
            return InteractionResultHolder.pass(stack);
        }
    }

    /** 服务端发放的薄封装（供指令 / 界面回传使用；两端都不引用客户端类型）。 */
    public static String grantTo(ServerPlayer player, String itemId, String snbt, int count) {
        com.terminalbane.core.NbtSource.Result r =
                com.terminalbane.core.NbtSource.grant(player, itemId, snbt, count);
        return r.message;
    }
}
