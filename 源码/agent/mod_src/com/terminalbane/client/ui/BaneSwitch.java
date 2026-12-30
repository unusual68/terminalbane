package com.terminalbane.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import com.terminalbane.core.BaneConfig;

import java.util.function.Supplier;

/**
 * 「元设定权柄」拨动开关 v2（第30轮修1）——**修「开启/关闭重合」**：
 * <ul>
 *   <li><b>不再画内部标签</b>（原来在 68px 里既画「启用」又画「开/关」，两段字叠在一起）；</li>
 *   <li>控件 = 整条行（全宽可点）；右侧是**胶囊轨道 + 圆形滑钮**，轨道左侧留出固定间距画**唯一一个状态字**「开/关」；</li>
 *   <li>文字与轨道之间强制留 6px 间距，任何标签长度都不会撞上；</li>
 *   <li>配色：关=灰蓝；开=青→蓝渐变 + 白滑钮 + 细描边（不再用彩虹）。</li>
 * </ul>
 */
public class BaneSwitch extends Button {

    private static final int TRACK_W = 34;
    private static final int TRACK_H = 14;
    private static final int GAP = 6;

    /** 轨道渐变（第30轮修3：提成常量，别再每帧 new）。 */
    private static final GradientConfig TRACK_GRADIENT = new GradientConfig(
            java.util.List.of(0xFF2FD3F5, 0xFF1E7FB8), 0.0F, GradientConfig.GradientType.VERTICAL);

    private final Supplier<Boolean> state;
    private final java.util.function.Consumer<Boolean> onToggle;

    public BaneSwitch(int x, int y, int width, int height, Component label, Supplier<Boolean> state,
                      java.util.function.Consumer<Boolean> onToggle) {
        super(x, y, width, height, label, b -> {
            onToggle.accept(!Boolean.TRUE.equals(state.get()));
            // 【第32轮修94】MC 原版风格下：按钮文字 = 状态字（开/关），点击后立即刷新
            // （注意：super 参数里的 lambda 不能调用实例方法，所以这里内联表达式）
            if (BaneConfig.vanillaUi) {
                b.setMessage(Component.literal(Boolean.TRUE.equals(state.get()) ? "§a开" : "§c关"));
            }
        }, DEFAULT_NARRATION);
        this.state = state;
        this.onToggle = onToggle;
        // 【第32轮修94】MC 原版风格下：整条按钮平时就显示当前状态字（行名在上方单独显示）
        if (BaneConfig.vanillaUi) {
            setMessage(vanillaStateText());
        }
    }

    /** 【第32轮修94】原版风格下的按钮文案：直接显示当前状态字。 */
    private Component vanillaStateText() {
        return Component.literal(Boolean.TRUE.equals(state.get()) ? "§a开" : "§c关");
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // 【修647】婉月皮肤优先：只画一条圆角轨道 + 圆钮（行卡片与名称由 ModernOptions 画）
        if (WanyueSkin.active()) {
            boolean on = Boolean.TRUE.equals(state.get());
            WanyueSkin.switchTrack(graphics, getX(), getY(), getWidth(), getHeight(), on,
                    this.isHoveredOrFocused() && this.active);
            return;
        }
        // 【第32轮修93】MC 原版风格：回退到原版按钮绘制（开关 = 原版灰按钮，文案「开/关」）
        if (BaneConfig.vanillaUi) {
            super.renderWidget(graphics, mouseX, mouseY, partialTick);
            return;
        }
        Font font = Minecraft.getInstance().font;
        boolean on = Boolean.TRUE.equals(state.get());
        boolean hovered = this.isHoveredOrFocused() && this.active;
        try {
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();

            // 行底（整行可点；与上面的名字行同色系）
            // 第31轮修18（流畅度）：未悬停时不再重复铺一层整行底（上面的 name 行已经铺过了），
            // 只画一条 1px 细线分隔；悬停时才画高亮底 + 描边（每帧最多 1~2 行悬停）。
            if (hovered) {
                RoundedRectRenderer.outlinedRounded(graphics, x, y, w, h, 5.0F,
                        BaneTheme.ROW_BORDER, 0xAA18263E, 1);
            } else {
                graphics.fill(x + 6, y, x + w - 6, y + 1, 0x331E3350);
            }
            // 左侧状态指示条（开=青，关=暗）
            RoundedRectRenderer.fillRounded(graphics, x + 1.0F, y + 2.0F, 2.0F, h - 4.0F, 1.0F, null,
                    on ? BaneTheme.ACCENT : 0x55304060);

            // ── 右侧：轨道 ─────────────────────────────────────────────
            float tx = x + w - TRACK_W - 6.0F;
            float ty = y + (h - TRACK_H) / 2.0F;
            if (on) {
                // 第31轮修18：描边用"外扩一层实心"代替逐段圆弧（顺带保留青→蓝渐变本体）
                RoundedRectRenderer.outlinedRounded(graphics, tx, ty, TRACK_W, TRACK_H, TRACK_H / 2.0F,
                        0xFF63EBFF, TRACK_GRADIENT, 0xFF1E7FB8, 1);
            } else {
                RoundedRectRenderer.outlinedRounded(graphics, tx, ty, TRACK_W, TRACK_H, TRACK_H / 2.0F,
                        0xFF2C4160, 0xFF1B2740, 1);
            }
            // 滑钮
            float knob = TRACK_H - 4.0F;
            float kx = on ? tx + TRACK_W - knob - 2.0F : tx + 2.0F;
            float ky = ty + 2.0F;
            RoundedRectRenderer.outlinedRounded(graphics, kx, ky, knob, knob, knob / 2.0F,
                    on ? 0xFF2FD3F5 : 0xFF4A5A7A,
                    on ? 0xFFFFFFFF : 0xFF95A6C4, 1);

            // ── 状态字（唯一一个；画在轨道左侧，固定 6px 间距，不会重叠）──
            String text = on ? "开" : "关";
            int color = on ? BaneTheme.ACCENT : BaneTheme.TEXT_FAINT;
            graphics.drawString(font, text, (int) (tx - GAP - font.width(text)), y + (h - 8) / 2, color, false);
        } catch (Throwable t) {
            // 兜底：画个简单条（宁可难看也不崩）
            try {
                RoundedRectRenderer.fillRounded(graphics, getX(), getY(), getWidth(), getHeight(), 5.0F,
                        null, 0x66101A2C);
                graphics.drawString(font, state.get() ? "开" : "关", getX() + 6, getY() + (getHeight() - 8) / 2,
                        0xFFFFFFFF, false);
            } catch (Throwable ignored) {
            }
        }
    }
}