package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【第32轮修291 · 取长补短⑥世界覆盖渲染】帧末覆盖层（MC 渲染完成后、系统 swap 前的最后一层）。
 * <p>
 * 手段背景：对手可以在「正常渲染完成后、系统级 swapbuffer 执行前」插入自己的渲染，控制最终画面
 * （例如盖住 HUD、伪造界面）。我方在**同一个位置**装一层自己的覆盖层，用来：
 * <ul>
 *   <li>证明「画面最后一道是我们画的」——状态条自证；</li>
 *   <li>为对手的覆盖/换皮提供对照（它盖我们，我们仍在最后一层补一条真话）。</li>
 * </ul>
 * 实现对等物：Forge 的 GUI 帧末事件（{@code RenderGuiEvent.Post}）+ {@link GuiGraphics} 自绘；
 * 250ms 节流，避免每帧重绘的开销。
 */
// 【修848】★不能用 @Mod.EventBusSubscriber★：
//   FML 的注解自动注册会 `eventClass.getDeclaredConstructor().newInstance()` 去算 listenerList，
//   而 Forge 的 RenderGuiEvent.Pre/Post **没有无参构造器**（只有 (Window, GuiGraphics, float)）
//   ⇒ 启动期 NoSuchMethodException ⇒ CONSTRUCT 生命周期失败 ⇒ 进不去游戏。
//   改成手动 EventBus.register（只扫 @SubscribeEvent 方法，不实例化事件类），见 TerminalBaneMod。
//@Mod.EventBusSubscriber(modid = com.terminalbane.TerminalBaneMod.MODID, value = Dist.CLIENT,
//        bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class SwapOverlay {

    private static long lastDraw;
    private static long drawn;

    @SubscribeEvent
    public static void onGuiPost(RenderGuiEvent.Post event) {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            if (!BaneConfig.swapOverlay) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastDraw < 250L) {
                return;
            }
            lastDraw = now;
            drawn++;
            GuiGraphics g = event.getGuiGraphics();
            String text = "TB \u258d \u8986\u76d6\u5c42\u5728\u7ebf \u00b7 " + mc.getFps() + "fps"
                    + (BaneGuard.holding(mc.player) ? " \u00b7 \u91d1\u8eab" : "");
            g.drawString(mc.font, text, 4, 4, 0xFF35E0FF, true);
        } catch (Throwable ignored) {
        }
    }

    public static String stats() {
        return "swapOverlay[drawn=" + drawn + "]";
    }

    private SwapOverlay() {
    }
}