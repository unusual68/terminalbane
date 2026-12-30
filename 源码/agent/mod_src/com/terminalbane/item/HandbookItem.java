package com.terminalbane.item;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;

/** 【修754】研究台手册：右键读当前页，潜行右键翻页；内容为分组/组合/边界摘要。 */
public class HandbookItem extends Item {

    private static final List<List<String>> PAGES = List.of(
            List.of(
                    "§5[研究台手册] §f第 1 页：分组",
                    "§7观察：全知终端（棱镜/透视/几何/全知眼）",
                    "§7时间线：时间线记录仪（记录/沙漏）",
                    "§7主权：主权终端（印章/因果/否决/规则）",
                    "§7维度：维度锚定器（锚钉/监狱/口袋）",
                    "§7恢复：灵魂回溯器；复活控制台",
                    "§7战斗：破锚罗盘；处决控制器；模组诊断仪"
            ),
            List.of(
                    "§5[研究台手册] §f第 2 页：推荐组合",
                    "§7观测→拆锚：全知终端找锚 → 破锚罗盘/噬锚兽群",
                    "§7保命→否决：魂绑 → 主权印章 → 规则否决",
                    "§7锚定→收容：维度锚定器 → 收容者 → 时间暂停",
                    "§7记录→复盘：时间线 → 全知快照 → 记录官",
                    "§7反制→诊断：模组诊断仪 → 反制棱镜（只报告）",
                    "§7Boss：因果龙·完全体 + 守表巨像（隔离区）"
            ),
            List.of(
                    "§5[研究台手册] §f第 3 页：边界",
                    "§7观察=只读；封印=短时否决，不是永久无敌",
                    "§7回溯/灵魂备份不恢复附魔/完整玩家数据",
                    "§7时间暂停=强迟滞，不是 tick 冻结",
                    "§7降维/剥离=诊断，不自动关主线程",
                    "§7口袋维度=维度钉+封印，不是独立维度",
                    "§7生物：独立几何但仍是同一 research_mob"
            )
    );

    public HandbookItem(Properties properties) {
        super(properties);
    }

    private int page(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        int i = tag == null ? 0 : tag.getInt("tbHandbookPage");
        return Math.floorMod(i, PAGES.size());
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) return InteractionResultHolder.pass(stack);
        if (!(player instanceof ServerPlayer sp)) return InteractionResultHolder.pass(stack);
        if (sp.isShiftKeyDown()) {
            int next = (page(stack) + 1) % PAGES.size();
            stack.getOrCreateTag().putInt("tbHandbookPage", next);
            sp.displayClientMessage(Component.literal("§5[研究台手册] §7翻到第 " + (next + 1) + " 页"), false);
            return InteractionResultHolder.success(stack);
        }
        for (String line : PAGES.get(page(stack))) {
            sp.displayClientMessage(Component.literal(line), false);
        }
        return InteractionResultHolder.success(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.literal("§7右键读当前页；潜行右键翻页；第 " + (page(stack) + 1) + "/" + PAGES.size() + " 页"));
    }
}
