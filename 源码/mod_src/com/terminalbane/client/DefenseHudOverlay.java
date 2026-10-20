package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneGuard;
import com.terminalbane.core.SwordPact;
import com.terminalbane.core.SwordShield;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【2026-10-20 · 防御档 HUD】屏幕左上角常显当前防御档，治「切了模式忘了」。
 *
 * <p>只在客户端画；不读服务端状态、不发包。显示：
 * <ul>
 *   <li>安全模式 / 研究档 / 金身 / 护盾池(剩余) / 关闭；</li>
 *   <li>是否持剑 / 剑契是否还在（带剑时多显示一个点）。</li>
 * </ul>
 *
 * <p>为什么不做成配置键：它只是只读显示，出错也只影响一行字；不再增加 289 键之外的认知负担。
 * 用 {@link BaneConfig#clientHooks} 与「F1 隐藏 GUI」统一让路。
 */
@Mod.EventBusSubscriber(modid = com.terminalbane.TerminalBaneMod.MODID,
        value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class DefenseHudOverlay {

    private DefenseHudOverlay() {
    }

    @SubscribeEvent
    public static void onHudRender(RenderGuiEvent.Post event) {
        try {
            if (!BaneConfig.clientHooks) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null || mc.options == null
                    || mc.options.hideGui || mc.screen != null) {
                return;
            }
            String mode;
            if (BaneConfig.safeMode) {
                mode = "安全模式";
            } else if (BaneConfig.labMode) {
                mode = "研究档";
            } else if (BaneConfig.damageMode == 0) {
                mode = "金身";
            } else if (BaneConfig.damageMode == 1) {
                mode = "护盾池 " + (int) Math.max(0.0D, SwordShield.pool(mc.player));
            } else {
                mode = "防御关";
            }
            boolean sword = BaneGuard.holding(mc.player);
            boolean pact = SwordPact.active(mc.player);
            String text = "§b[剑] §f" + mode + (sword ? " §a●持剑" : pact ? " §e●剑契" : " §7○空手");

            GuiGraphics g = event.getGuiGraphics();
            int x = 4;
            int y = 4;
            int w = mc.font.width(text);
            g.fill(x - 2, y - 2, x + w + 2, y + 10, 0x66000000);
            g.drawString(mc.font, text, x, y, 0xFFFFFF, true);
        } catch (Throwable ignored) {
            /* 允许：HUD 只读显示失败不影响游戏 */
        }
    }
}
