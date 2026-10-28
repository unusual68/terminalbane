package com.terminalbane.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import com.terminalbane.core.BaneConfig;

/**
 * 「元设定权柄」按钮 v3（第30轮修1）——**换风格**：从「玻璃 + 流动彩虹 + 扫光」
 * 改成**纯色扁平 + 青蓝描边**（终端/全息感）：
 * <ul>
 *   <li>底：深蓝实色；悬停：亮一档 + 青色 1px 描边 + 左侧 2px 强调条；</li>
 *   <li>按下：整块下沉 1px（有反馈）；禁用：暗底暗字；</li>
 *   <li>没有扫光、没有彩虹（用户不喜欢这套）。</li>
 * </ul>
 */
public class BaneButton extends Button {

    private final boolean accentHover;
    /** 【修647】主按钮（婉月皮肤下画成近黑实心；保存/主操作用它）。 */
    private boolean primary;

    public BaneButton(int x, int y, int width, int height, Component message, OnPress onPress) {
        this(x, y, width, height, message, onPress, true);
    }

    public BaneButton(int x, int y, int width, int height, Component message, OnPress onPress, boolean accentHover) {
        super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
        this.accentHover = accentHover;
    }

    public static BaneButton of(int x, int y, int width, int height, Component message, OnPress onPress) {
        return new BaneButton(x, y, width, height, message, onPress);
    }

    /** 【修647】标记成主按钮（婉月皮肤下 = 近黑实心 + 白字）。 */
    public BaneButton primary(boolean value) {
        this.primary = value;
        return this;
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // 【修647】婉月皮肤优先：浅灰胶囊（主按钮=近黑，由 accentHover 之外的口径决定，见下）
        if (WanyueSkin.active()) {
            boolean hovered = this.isHoveredOrFocused() && this.active;
            boolean pressed = hovered && Minecraft.getInstance().mouseHandler.isLeftPressed();
            boolean primary = this.primary;
            WanyueSkin.button(graphics, getX(), getY(), getWidth(), getHeight(),
                    hovered, pressed, this.active, primary);
            String label = getMessage().getString();
            Font font = Minecraft.getInstance().font;
            int color = !this.active ? WanyueSkin.TEXT_MUTED : (primary ? 0xFFFFFFFF : WanyueSkin.TEXT);
            WanyueSkin.centered(graphics, font, label, getX() + getWidth() / 2,
                    getY() + (getHeight() - 8) / 2, color, false);
            return;
        }
        // 【第32轮修93】MC 原版风格：直接回退到原版按钮绘制（扁平灰按钮 + 原版悬停高亮）
        if (BaneConfig.vanillaUi) {
            super.renderWidget(graphics, mouseX, mouseY, partialTick);
            return;
        }
        Font font = Minecraft.getInstance().font;
        try {
            boolean hovered = this.isHoveredOrFocused() && this.active;
            boolean pressed = hovered && Minecraft.getInstance().mouseHandler.isLeftPressed();
            float radius = 4.0F;
            int x = getX();
            int y = getY() + (pressed ? 1 : 0);
            int w = getWidth();
            int h = getHeight();

            if (this.active) {
                RoundedRectRenderer.fillRounded(graphics, x, y, w, h, radius, null,
                        hovered ? 0xFF1E3152 : 0xFF16233A);
                RoundedRectRenderer.borderRounded(graphics, x, y, w, h, radius, null,
                        hovered && accentHover ? BaneTheme.ACCENT : 0xFF2C4160, 1);
                if (hovered && accentHover) {
                    RoundedRectRenderer.fillRounded(graphics, x + 2.0F, y + 3.0F, 2.0F, h - 6.0F, 1.0F,
                            null, BaneTheme.ACCENT);
                }
            } else {
                RoundedRectRenderer.fillRounded(graphics, x, y, w, h, radius, null, 0x66101420);
                RoundedRectRenderer.borderRounded(graphics, x, y, w, h, radius, null, 0x33FFFFFF, 1);
            }

            int color = this.active ? (hovered ? 0xFFFFFFFF : 0xFFDCE8FF) : 0xFF7C86A0;
            graphics.drawCenteredString(font, getMessage(), x + w / 2, y + (h - 8) / 2, color);
        } catch (Throwable t) {
            super.renderWidget(graphics, mouseX, mouseY, partialTick);
        }
    }
}