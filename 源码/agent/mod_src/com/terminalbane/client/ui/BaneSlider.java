package com.terminalbane.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.Component;
import com.terminalbane.core.BaneConfig;

/**
 * 「元设定权柄」滑块 v2（第30轮修1）——**换风格**：细轨道 + 青→蓝进度 + 圆形滑钮。
 * <p>
 * 说明：{@code AbstractSliderButton#renderWidget} 是 <b>public</b> 的，所以这里也必须 public
 * 才能覆盖（写成 protected 会报 "cannot override ... weaker access privileges"）。
 * {@code applyValue()} 仍由使用处的匿名子类实现（所以本类是 abstract）。
 */
public abstract class BaneSlider extends AbstractSliderButton {

    /** 进度渐变（第30轮修3：提成常量，避免每帧 new）。 */
    private static final GradientConfig PROGRESS_GRADIENT = new GradientConfig(
            java.util.List.of(BaneTheme.ACCENT, BaneTheme.ACCENT2), 0.0F, GradientConfig.GradientType.HORIZONTAL);

    public BaneSlider(int x, int y, int width, int height, Component message, double value) {
        super(x, y, width, height, message, value);
    }

    @Override
    public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // 【修647】婉月皮肤优先：细轨道 + 深色进度 + 圆钮；数值画在**上一行右端**（与名称同一行）
        if (WanyueSkin.active()) {
            boolean hover = this.isHovered() || this.isFocused();
            WanyueSkin.slider(graphics, getX(), getY(), getWidth(), getHeight(), (float) this.value, hover);
            String text = getMessage().getString();
            int tw = Minecraft.getInstance().font.width(text);
            WanyueSkin.text(graphics, Minecraft.getInstance().font, text,
                    getX() + getWidth() - tw, getY() - 13, WanyueSkin.TEXT_DIM, false);
            return;
        }
        // 【第32轮修93】MC 原版风格：回退到原版滑条绘制（原版滑块条 + 数值文案）
        if (BaneConfig.vanillaUi) {
            super.renderWidget(graphics, mouseX, mouseY, partialTick);
            return;
        }
        Font font = Minecraft.getInstance().font;
        boolean hover = this.isHovered() || this.isFocused();
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();

        // 细轨道（居中，6px 高）
        // 第31轮修18（流畅度）：填充 + 描边合并成 2 次 fill（outlinedRounded）
        float trackH = 6.0F;
        float trackY = y + (h - trackH) / 2.0F;
        float trackX = x + 3.0F;
        float trackW = w - 6.0F;
        RoundedRectRenderer.outlinedRounded(graphics, trackX, trackY, trackW, trackH, 3.0F,
                hover ? BaneTheme.ROW_BORDER : 0xFF24365A,
                hover ? 0xFF182742 : 0xFF121C2E, 1);

        // 进度（青→蓝）
        float filled = trackW * (float) this.value;
        if (filled > 2.0F) {
            RoundedRectRenderer.fillRounded(graphics, trackX + 1.0F, trackY + 1.0F,
                    Math.max(1.0F, filled - 2.0F), trackH - 2.0F, 2.5F,
                    PROGRESS_GRADIENT, BaneTheme.ACCENT);
        }

        // 滑钮（圆形）
        float knob = h - 6.0F;
        float kx = trackX + 1.0F + (trackW - 2.0F - knob) * (float) this.value;
        float ky = y + 3.0F;
        RoundedRectRenderer.outlinedRounded(graphics, kx, ky, knob, knob, knob / 2.0F,
                hover ? BaneTheme.ACCENT : 0xFF5A78A8,
                hover ? 0xFFFFFFFF : 0xFFE2ECFF, 1);

        // 数值（居中，带深色底衬保证可读）
        String text = getMessage().getString();
        int tw = font.width(text);
        int cx = x + w / 2;
        graphics.fill(cx - tw / 2 - 3, y + (h - 8) / 2 - 1, cx + tw / 2 + 3, y + (h - 8) / 2 + 9, 0x66000000);
        graphics.drawCenteredString(font, getMessage(), cx, y + (h - 8) / 2, 0xFFEAF2FF);
    }
}