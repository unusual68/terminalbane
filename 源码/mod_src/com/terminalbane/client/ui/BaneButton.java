package com.terminalbane.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import com.terminalbane.core.BaneConfig;

/**
 * 「元设定权柄」按钮 v4（第30轮修1 建立；2026-10-29 修648 增婉月皮肤）。
 *
 * <p>三套外观并存，判定顺序固定为 <b>婉月 → 原版 → 终端</b>：
 * <ul>
 *   <li>婉月：参照物那套“半透明叠加胶囊”（底是 {@code alpha<<24|0x00272A30}，边 {@code 0x22FFFFFF}），
 *       {@link #flat(boolean)} = 顶栏那种小胶囊（无左侧强调条），{@link #strong(boolean)} = 主操作（更深的叠加）；</li>
 *   <li>原版：直接回退到 {@code super.renderWidget}（扁平灰按钮）；</li>
 *   <li>终端：纯色深蓝 + 青蓝描边 + 左侧强调条。</li>
 * </ul>
 */
public class BaneButton extends Button {

    private final boolean accentHover;
    /** 【修647】主按钮标记（婉月皮肤下画成更深的叠加）。 */
    private boolean primary;
    /** 【修648】顶栏小胶囊形态（参照物里 46×18 那种，不带左侧强调条、圆角 = 高/2）。 */
    private boolean flat;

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

    /** 【修647】标记成主按钮。 */
    public BaneButton primary(boolean value) {
        this.primary = value;
        return this;
    }

    /** 【修648】标记成“顶栏胶囊”形态（婉月皮肤下才有效）。 */
    public BaneButton flat(boolean value) {
        this.flat = value;
        return this;
    }

    /** 【修648】标记成主操作（更深的叠加）；与原 {@link #primary(boolean)} 同义，名字更贴近参照物。 */
    public BaneButton strong(boolean value) {
        this.primary = value;
        return this;
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // 【修648】婉月皮肤优先（顺序见类注释；L-29：排在 vanillaUi 后面 = 永远走不到）
        if (WanyueSkin.active()) {
            boolean hovered = this.isHoveredOrFocused() && this.active;
            boolean pressed = hovered && Minecraft.getInstance().mouseHandler.isLeftPressed();
            Font font = Minecraft.getInstance().font;
            int color = !this.active ? WanyueSkin.TEXT_MUTED
                    : (this.primary ? 0xFFFFFFFF : WanyueSkin.TEXT);
            if (this.flat) {
                WanyueSkin.headerButton(graphics, getX(), getY(), getWidth(), getHeight(), hovered, this.primary);
            } else {
                WanyueSkin.button(graphics, getX(), getY(), getWidth(), getHeight(), hovered, pressed, this.active);
            }
            WanyueSkin.centered(graphics, font, getMessage().getString(), getX() + getWidth() / 2,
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
