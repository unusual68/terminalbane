package com.terminalbane.client;

import com.terminalbane.TerminalBaneMod;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【修626-AE】清屏模式的事件接线：
 * <ul>
 *   <li>{@link ScreenEvent.Opening}：第三方界面**根本开不起来**（在 setScreen 之前取消）；</li>
 *   <li>{@link RenderGuiOverlayEvent.Pre}：第三方命名空间的 HUD 叠加层不画；</li>
 *   <li>{@link TickEvent.ClientTickEvent}：读 J 键 + 关掉已经开着的第三方界面。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, value = Dist.CLIENT)
public final class ScreenPurgeEvents {

    private ScreenPurgeEvents() {
    }

    /** 第三方界面：直接不让开（原版 / Forge / 我方的界面照常）。 */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onOpening(ScreenEvent.Opening event) {
        try {
            net.minecraft.client.gui.screens.Screen s = event.getNewScreen();
            if (s != null) {
                // 【修1299】第三方死亡/结算界面：只要持剑/护体，不管清屏模式与 hudRescue，
                //   一帧都不让它开，并当场封禁（后续 setScreen/渲染都拦）。
                String cn1299 = s.getClass().getName();
                if (HostileScreenGuard.deathScreenToMute(cn1299)) {
                    HostileScreenGuard.ban(cn1299, "修1299 第三方死亡界面（Opening 首帧拦截）");
                    HostileScreenGuard.noteCancelled();
                    event.setCanceled(true);
                    return;
                }
            }
            if (!ScreenPurge.on()) {
                return;
            }
            if (ScreenPurge.thirdParty(s)) {
                event.setCanceled(true);
                ScreenPurge.SCREENS_BLOCKED.incrementAndGet();
                com.terminalbane.core.ActionLedger.record("screenPurge",
                        "拦住第三方界面开启：" + s.getClass().getName());
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修1121】**已封禁的界面根本不许开**（与清屏模式无关，独立生效）。
     *
     * <p>兜底层：{@code DeathScreenGateMixin} 在 {@code setScreen} HEAD 取消；若 mixin 被
     * {@code MixinGate} 关掉，这里仍能拦住（Forge 的 Opening 事件在真正赋值前触发）。
     */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onOpeningBan(ScreenEvent.Opening event) {
        try {
            net.minecraft.client.gui.screens.Screen s = event.getNewScreen();
            if (s == null) {
                return;
            }
            if (HostileScreenGuard.banned(s.getClass().getName())) {
                event.setCanceled(true);
                HostileScreenGuard.noteCancelled();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修1121】**已封禁的界面一帧都不画**。
     *
     * <p>为什么还要这一层：对手可能绕过 {@code setScreen} 直接写 {@code Minecraft.screen} 字段
     * （反射/Accessor）。那种情况下"关"要和"写"赛跑，仍会闪；这里在渲染前把整屏取消，
     * 世界照常显示 —— 视觉上等于它从没弹出过。
     */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onScreenRenderPre(ScreenEvent.Render.Pre event) {
        try {
            net.minecraft.client.gui.screens.Screen s = event.getScreen();
            if (s == null) {
                return;
            }
            String cn1299 = s.getClass().getName();
            // 【修1299】对手直写 Minecraft.screen 绕过 Opening：渲染前首帧封禁 + 取消整屏绘制。
            if (HostileScreenGuard.deathScreenToMute(cn1299)) {
                HostileScreenGuard.ban(cn1299, "修1299 第三方死亡界面（渲染前首帧拦截）");
                event.setCanceled(true);
                HostileScreenGuard.noteMuted();
                return;
            }
            if (HostileScreenGuard.muteRender(cn1299)) {
                event.setCanceled(true);
                HostileScreenGuard.noteMuted();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 第三方 HUD 叠加层：不画。 */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onOverlayPre(RenderGuiOverlayEvent.Pre event) {
        try {
            if (!ScreenPurge.on()) {
                return;
            }
            if (com.terminalbane.core.BaneConfig.screenPurgeHideHud) {
                event.setCanceled(true);      // 连原版 HUD 一起藏 ⇒ 真正的干净屏幕
                return;
            }
            if (ScreenPurge.thirdPartyOverlay(event.getOverlay().id())) {
                event.setCanceled(true);
                ScreenPurge.noteOverlay(event.getOverlay().id());
            }
        } catch (Throwable ignored) {
        }
    }

    /** 每 tick：J 键开关 + 关掉已经在屏上的第三方界面。 */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        try {
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            while (ClientInit.PURGE_KEY.consumeClick()) {
                ScreenPurge.toggle();
            }
            ScreenPurge.tick();
        } catch (Throwable ignored) {
        }
    }
}
