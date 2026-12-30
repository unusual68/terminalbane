package com.terminalbane.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import com.terminalbane.core.BaneConfig;
/**
 * 「元设定权柄」页签控件（第31轮修13）：用于控制台的 <b>大类页签</b> 与 <b>页片</b>。
 * <ul>
 *   <li>选中：青色胶囊描边 + 底部高亮条（当前所在大类 / 当前页）；</li>
 *   <li>未选中：暗描边，悬停变亮 + 白字；</li>
 *   <li>选中态由调用方设置 {@code active=false} 使其不可再点，避免"点当前大类跳回本类第一页"的误触。</li>
 * </ul>
 * 样式与 {@link BaneTheme#capsule} 一致（纯色扁平，无彩虹/无扫光）。
 */
public class BaneTab extends Button {

    /** 是否是当前选中的页签 / 页片。 */
    private final boolean selected;

    public BaneTab(int x, int y, int width, int height, Component message, boolean selected, OnPress onPress) {
        super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
        this.selected = selected;
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // 【修648】婉月皮肤优先：**参照物的页签**（选中 = 淡灰底 0x1434383F + 细边；未选中不铺底，只有文字），
        //   不是修647 那种实心近黑块 —— 那种在浅色面板上太重，和参照物差得远。
        if (WanyueSkin.active()) {
            boolean hovered = this.isHoveredOrFocused();
            WanyueSkin.tab(graphics, getX(), getY(), getWidth(), getHeight(), this.selected, hovered);
            Font font = Minecraft.getInstance().font;
            String label = getMessage().getString();
            // 【修649】两种缩放要**叠加**：全局文字放大（WanyueSkin.textScale）× 放不下时的自适应缩小。
            //   顺序很重要：先按“基础字号宽度 × 全局放大”判断放不放得下，否则字一放大就溢到页签外面。
            float baseW = font.width(WanyueSkin.plain(WanyueSkin.tone(label)));
            float textScale = WanyueSkin.textScale();
            float drawnW = baseW * textScale;
            float avail = getWidth() - 6.0F;
            float fit = drawnW > avail && drawnW > 0.0F ? Math.max(0.62F, avail / drawnW) : 1.0F;
            float total = textScale * fit;
            var pose = graphics.pose();
            pose.pushPose();
            pose.translate(getX() + getWidth() / 2.0F, getY() + (getHeight() - 8 * total) / 2.0F, 0.0F);
            pose.scale(total, total, 1.0F);
            int color = this.selected ? WanyueSkin.TEXT : (hovered ? WanyueSkin.TEXT : WanyueSkin.TEXT_DIM);
            graphics.drawString(font, WanyueSkin.component(label, false), -Math.round(baseW / 2.0F), 0, color, false);
            pose.popPose();
            return;
        }
        // 【第32轮修93】MC 原版风格：回退到原版按钮绘制（页签 = 小号灰按钮）
        if (BaneConfig.vanillaUi) {
            super.renderWidget(graphics, mouseX, mouseY, partialTick);
            return;
        }
        Font font = Minecraft.getInstance().font;
        try {
            boolean hovered = this.isHoveredOrFocused();
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            if (selected) {
                // 【修409】★“我在哪一页”——当前项用**近黑底 + 青色描边 + 顶部粗条**做醒目标记
                //   （用户反馈：原来选中态太淡，看不出自己在那页）
                graphics.fill(x, y, x + w, y + h, 0xE6000000);          // 近黑底（不遮文字）
                graphics.fill(x, y, x + w, y + 1, BaneTheme.ACCENT);     // 上描边
                graphics.fill(x, y + h - 1, x + w, y + h, BaneTheme.ACCENT);
                graphics.fill(x, y, x + 1, y + h, BaneTheme.ACCENT);     // 左描边
                graphics.fill(x + w - 1, y, x + w, y + h, BaneTheme.ACCENT);
                // 顶部粗条（高 3px）——一眼就能定位
                graphics.fill(x, y, x + w, y + 3, 0xFFFFC400);
            } else {
                BaneTheme.capsule(graphics, x, y, w, h, false, hovered ? 0xCC1B2A44 : 0x88101A2C);
            }
            int color = selected ? 0xFFFFE082 : (hovered ? 0xFFFFFFFF : BaneTheme.TEXT_DIM);
            // 【第32轮修248】窄页片（<40px）文字缩放到 0.8 并保证至少 0.65——名字不截断
            String label = getMessage().getString();
            if (selected) {
                label = "▍" + label; // 【修409】当前项前缀标记
            }
            float tw = font.width(label);
            float avail = w - 4.0F;
            float scale = tw > avail ? Math.max(0.65F, avail / tw) : 1.0F;
            var pose = graphics.pose();
            pose.pushPose();
            pose.translate(x + w / 2.0F, y + (h - 8 * scale) / 2.0F, 0.0F);
            pose.scale(scale, scale, 1.0F);
            graphics.drawString(font, label, -Math.round(tw / 2.0F), 0, color, false);
            pose.popPose();
        } catch (Throwable t) {
            super.renderWidget(graphics, mouseX, mouseY, partialTick);
        }
    }
}
