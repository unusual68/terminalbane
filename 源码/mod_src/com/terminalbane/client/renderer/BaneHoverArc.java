package com.terminalbane.client.renderer;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.TerminalBaneMod;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 「元设定权柄」鼠标悬停渲染（第31轮修70，仿 ArcaneVortex 的物品悬停特效）：
 * <p>
 * 当鼠标停在**装着这把剑的物品格**上时，在格子外圈画一圈**旋转的电弧光环**
 * （青白/蓝紫交替 + 随机闪烁），让它在背包/箱子里一眼就能认出来。
 * <p>
 * 纯 {@code GuiGraphics#fill} 实现（没有自定义缓冲、没有 shader、没有新贴图）——
 * 手机上零额外开销；任何异常都只是「这一帧不画」。
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class BaneHoverArc {

    /** 光环段数（越大越圆滑，越费；24 在手机上刚好）。 */
    private static final int SEGMENTS = 24;
    private static final int CORE_A = 0x7CE7FF;   // 青白
    private static final int CORE_B = 0xB69CFF;   // 蓝紫

    private BaneHoverArc() {
    }

    @SubscribeEvent
    public static void onScreenRenderPost(ScreenEvent.Render.Post event) {
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
        try {
            if (!BaneConfig.fancyUi || !BaneConfig.swordHoverArc) {
                return;
            }
            Screen screen = event.getScreen();
            if (!(screen instanceof AbstractContainerScreen<?> container)) {
                return;
            }
            Slot slot = container.getSlotUnderMouse();
            if (slot == null || !slot.hasItem()) {
                return;
            }
            ItemStack stack = slot.getItem();
            if (stack.isEmpty() || !stack.is(TerminalBaneMod.BANE_SWORD.get())) {
                return;
            }
            int sx = container.getGuiLeft() + slot.x;
            int sy = container.getGuiTop() + slot.y;
            drawArcRing(event.getGuiGraphics(), sx, sy, 16);
        } catch (Throwable ignored) {
        }
    }

    /** 在 16×16 的格子外圈画一圈旋转电弧。 */
    private static void drawArcRing(GuiGraphics graphics, int slotX, int slotY, int size) {
        int cx = slotX + size / 2;
        int cy = slotY + size / 2;
        float rx = size / 2.0F + 3.0F;
        float ry = size / 2.0F + 3.0F;
        float t = TrustedClock.monoMillis() / 1000.0F;
        int lit = 0;
        for (int i = 0; i < SEGMENTS; i++) {
            float ang = (float) ((i / (double) SEGMENTS) * Math.PI * 2.0D + t * 1.7D);
            // 电流感：只有一部分段亮，且闪
            float flick = (float) (0.5D + 0.5D * Math.sin(t * 9.0D + i * 1.9D));
            if (flick < 0.35F) {
                continue;
            }
            int alpha = (int) (40 + 170 * flick);
            int rgb = (i % 2 == 0) ? CORE_A : CORE_B;
            int color = (alpha << 24) | rgb;
            int px = cx + (int) Math.round(Math.cos(ang) * rx);
            int py = cy + (int) Math.round(Math.sin(ang) * ry);
            int r = flick > 0.8F ? 1 : 0;
            graphics.fill(px - r, py - r, px + r + 1, py + r + 1, color);
            lit++;
        }
        // 边缘补一点“通电辉光”（很淡，让光环更明显）
        if (lit > 0) {
            int glow = (0x22 << 24) | CORE_A;
            graphics.fill(slotX - 1, slotY - 1, slotX + size + 1, slotY, glow);
            graphics.fill(slotX - 1, slotY + size, slotX + size + 1, slotY + size + 1, glow);
            graphics.fill(slotX - 1, slotY, slotX, slotY + size, glow);
            graphics.fill(slotX + size, slotY, slotX + size + 1, slotY + size, glow);
        }
    }
}