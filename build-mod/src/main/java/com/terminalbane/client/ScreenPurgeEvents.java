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
            if (!ScreenPurge.on()) {
                return;
            }
            net.minecraft.client.gui.screens.Screen s = event.getNewScreen();
            if (ScreenPurge.thirdParty(s)) {
                event.setCanceled(true);
                ScreenPurge.SCREENS_BLOCKED.incrementAndGet();
                com.terminalbane.core.ActionLedger.record("screenPurge",
                        "拦住第三方界面开启：" + s.getClass().getName());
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
