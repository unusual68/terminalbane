package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * 【修691】死亡物品 **tick 前拦截**：治"第三方覆盖层物品"一类物品。
 *
 * <p>反编译实证（外部模组 {@code ItemDead.m_6883_} = {@code Item.inventoryTick}）：
 * 物品只要在玩家背包里，**每 tick** 都会调 {@code 第三方工具.killPlayer(player)}；
 * 原来的 {@link DeathItemSweep} 每秒才扫一次 ⇒ 从"进背包"到"被清"之间它已经开杀。
 * 2026-11-10 00:36:50 局：玩家在 00:36:50 死亡，{@code 第三方覆盖层物品×1} 到 00:37:10 才被清掉。
 *
 * <p>本类在 {@code ItemStack.m_41666_}（inventoryTick）入口先判：
 * <ul>
 *   <li>服务端 + 目标是我方受保护玩家（{@link HolderWard#wardedNow}）；</li>
 *   <li>物品命中 {@link DeathItemSweep#matches(ItemStack)} 的判据
 *       （【修1231】只认行为证据 offender，名字不再作为清除理由）；</li>
 *   <li>⇒ 把这一格 {@code setCount(0)} 并取消 tick（killPlayer 根本没机会跑）。</li>
 * </ul>
 *
 * <p>只处理有危险行为证据的物品；原版/我方物品与名字吓人但无行为的武器一律放行。
 * 开关沿用 {@link BaneConfig#deathItemSweep}。
 */
public final class DeathItemGuard {

    /** 在 inventoryTick 入口拦下的次数。 */
    public static final AtomicLong BLOCKED = new AtomicLong();
    /** 因拦截而实际清零的格数。 */
    public static final AtomicLong CLEARED = new AtomicLong();
    /** 直接取消对手 killPlayer 的次数。 */
    public static final AtomicLong KILL_CANCEL = new AtomicLong();

    private DeathItemGuard() {
    }

    /** 【修691】护体判据：持剑神躯 **或** 魂绑（跨夺剑）。 */
    public static boolean protectedPlayer(Player player) {
        try {
            return player != null && (HolderWard.wardedNow(player) || SwordSoulbound.isBound(player.getUUID()));
        } catch (Throwable t) {
            SilentWatch.note("DeathItemGuard.protectedPlayer", t);
            return false;
        }
    }

    /** inventoryTick HEAD 调用；true = 已拦下并清掉这一格。 */
    public static boolean block(ItemStack stack, Entity entity) {
        try {
            if (!BaneConfig.deathItemSweep || stack == null || stack.isEmpty()) {
                return false;
            }
            if (!(entity instanceof Player player) || player.level() == null) {
                return false;
            }
            // 【修691 实机 01:57】那局玩家是"无剑→快捷栏0"：原来只保护持剑/魂绑玩家，
            //   死亡物品 tick 守卫直接放行。死亡物品是**最后防线**，不再要求此刻持剑；
            //   只清死亡物品（原版/我方物品由 DeathItemSweep.matches 排除）。
            //   killPlayer 的硬取消仍由 protectedPlayer 控制。
            if (player == null) {
                return false;
            }
            if (!DeathItemSweep.matches(stack)) {
                return false;
            }
            boolean clientSide = player.level().isClientSide();
            long n = BLOCKED.incrementAndGet();
            String name = "?";
            int count = 0;
            try {
                name = stack.getHoverName().getString();
                count = stack.getCount();
                stack.setCount(0);
                CLEARED.incrementAndGet();
            } catch (Throwable ignored) {
                /* 允许：清不掉也至少取消这次 tick */
            }
            if (n <= 8L) {
                GuardEvents.reportThrottled("deathItemTick:" + player.getUUID(),
                        "§5[元设定权柄] §c死亡物品 tick 拦截：" + name + "×" + count
                                + (clientSide ? "（客户端副本同步清零）" : "（在它调 killPlayer 之前已清零）"));
            }
            ActionLedger.record("deathItemTick",
                    "死亡物品 tick 拦截：" + name + "×" + count + (clientSide ? "（客户端）" : "（护体玩家）"));
            return true;
        } catch (Throwable t) {
            SilentWatch.note("DeathItemGuard.block", t);
            return false;
        }
    }

    /** 硬拦 killPlayer 的一次（由 mixin 调用）。 */
    public static void noteKillCancelled(Player player) {
        try {
            long n = KILL_CANCEL.incrementAndGet();
            if (n <= 8L) {
                GuardEvents.reportThrottled("killPlayerCancel",
                        "§5[元设定权柄] §c已取消对手 killPlayer（护体/魂绑玩家）");
            }
            ActionLedger.record("killPlayerCancel", "取消第三方 killPlayer（护体/魂绑）");
        } catch (Throwable t) {
            SilentWatch.note("DeathItemGuard.noteKillCancelled", t);
        }
    }

    /** 自证行片段。 */
    public static String line() {
        // 【修697】Mixin 在 第三方类加载器 下挂不上（20:00 局自检实证），真正的闸在 agent
        //   KillPlayerGuard 的方法体入口；这里同时显示两条路径，避免“mixin 拦0”被误读成没防线。
        String agent = "1".equals(System.getProperty("terminalbane.killPlayerGate")) ? "agent" : "未挂";
        String agentEntity = "1".equals(System.getProperty("terminalbane.killEntityGate")) ? "agent" : "未挂";
        return "死亡物品tick=拦" + BLOCKED.get() + "/清" + CLEARED.get()
                + "/killEntity闸=" + agentEntity
                + "/killPlayer闸=" + agent + "(mixin" + KILL_CANCEL.get() + ")";
    }

    /** 测试隔离用。 */
    public static void reset() {
        BLOCKED.set(0L);
        CLEARED.set(0L);
    }
}
