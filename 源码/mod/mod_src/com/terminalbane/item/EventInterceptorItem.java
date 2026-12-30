package com.terminalbane.item;

import com.terminalbane.core.SilentWatch;
import com.terminalbane.core.SwordEventIntercept;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.List;

/**
 * 【20261225】**拦截一切事件**（`terminalbane:event_interceptor`）。
 *
 * <p>与剑右键蓄力共用 {@link SwordEventIntercept} 引擎：按住右键 0.3 秒（6 tick）后进入“拦截一切事件”：
 * <ul>
 *   <li>每 250ms 摘除 Forge 事件总线上的全部第三方监听（只留原版/Forge/我方）；</li>
 *   <li>按住期间对所有非玩家、非我方实体：封回血、驳回免死/免伤/取消攻击、拦加入/复活、禁传送/跨维度；</li>
 *   <li>松手/切物品/停止使用即清除按住状态，事件拦截立即停止（已摘除的第三方监听按原设计不自动回挂）。</li>
 * </ul>
 * 与剑的区别：本物品**不**触发时序删去、不触发松手全维度清除，只做“拦截一切事件”。
 */
public class EventInterceptorItem extends Item {

    /** 长按上限（tick）；实际只需 6 tick 激活。 */
    public static final int USE_TICKS = 72000;

    public EventInterceptorItem(Properties properties) {
        super(properties);
    }

    @Override
    public int getUseDuration(ItemStack stack) {
        return USE_TICKS;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        player.startUsingItem(hand);
        return InteractionResultHolder.consume(stack);
    }

    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remaining) {
        try {
            if (level != null && !level.isClientSide() && entity instanceof Player) {
                int used = Math.max(0, getUseDuration(stack) - remaining);
                SwordEventIntercept.onUseTick(entity, used);
            }
        } catch (Throwable t) {
            SilentWatch.note("EventInterceptorItem.onUseTick", t);
        }
    }

    @Override
    public void releaseUsing(ItemStack stack, Level level, LivingEntity entity, int timeLeft) {
        try {
            SwordEventIntercept.clear(entity);
        } catch (Throwable ignored) {
        }
        super.releaseUsing(stack, level, entity, timeLeft);
    }

    @Override
    public void onStopUsing(ItemStack stack, LivingEntity entity, int count) {
        try {
            SwordEventIntercept.clear(entity);
        } catch (Throwable ignored) {
        }
        super.onStopUsing(stack, entity, count);
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.literal("§7按住右键 0.3 秒：进入「拦截一切事件」"));
        tooltip.add(Component.literal("§7· 每 250ms 摘除 Forge 总线上全部第三方事件监听"));
        tooltip.add(Component.literal("§7· 按住期间封锁一切非玩家、非我方实体的回血/免死/免伤/加入/传送/跨维度"));
        tooltip.add(Component.literal("§7· 松手/切物品/停止使用即停止；不触发时停或全维度清除"));
    }
}
