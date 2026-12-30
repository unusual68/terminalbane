package com.terminalbane.client.renderer;

import com.terminalbane.core.TrustedClock;
import com.mojang.blaze3d.systems.RenderSystem;
import com.terminalbane.TerminalBaneMod;
import com.terminalbane.client.ui.ColorHelper;
import com.terminalbane.client.ui.GradientConfig;
import com.terminalbane.client.ui.RoundedRectRenderer;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderTooltipEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;

/**
 * 「元设定权柄」物品提示卡 ——【第31轮修77】**完全照抄 外部模组 的 {@code FoxBladeTooltipRenderer}**：
 * <ol>
 *   <li>外圈两层斜置光环（它家用自定义 cosmic shader 画环；这里用 fill 采样椭圆近似：一层流光环 + 一层星尘环）；</li>
 *   <li>背景图 {@code 第三方武器_bg.png}（同一张图：旋转三份 30% 透明 + 一张满透明度贴合；6 秒一圈）；</li>
 *   <li>卡底：圆角深色底 {@code RGBA(30,15,5,200)} + 半径 12 的**圆形渐变描边**（FoxBlade 8 色调色板）；</li>
 *   <li>光环下半部分（画在卡后、字前，与它家同序）；</li>
 *   <li>标题：**狐火调色板**流动彩虹字（居中）；标题下一条**橙色渐隐分隔线**（255,128,64，左右透明→中间半透明）。</li>
 * </ol>
 * 默认保留标题和分隔线；按住 Shift 时只展开当前操作状态，不恢复长篇介绍。
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class BaneTooltipRenderer {

    /** 背景图（与外部实现同一张：它家 {@code textures/images/第三方武器_bg.png}）。 */
    private static final ResourceLocation FOX_BG =
            new ResourceLocation(TerminalBaneMod.MODID, "textures/images/fox_blade_bg.png");

    /** FoxBlade 调色板（它家 {@code ColorHelper.FoxBlade} 的 8 色，补上不透明通道）。 */
    private static final int[] FOX = {
            0xFFF2FFBE, 0xFFD7FF97, 0xFFF5FF99, 0xFFFAFFD1,
            0xFFFFEED1, 0xFFFBAEAC, 0xFFFAFFDA, 0xFFF2FFBE};

    private static final List<Integer> FOX_LIST = List.of(
            0xFFF2FFBE, 0xFFD7FF97, 0xFFF5FF99, 0xFFFAFFD1,
            0xFFFFEED1, 0xFFFBAEAC, 0xFFFAFFDA, 0xFFF2FFBE);

    /** 圆形渐变描边配置（它家：GradientConfig(FoxBlade, 2.0f, BORDER_CIRCULAR, true)）。 */
    private static final GradientConfig FOX_BORDER =
            new GradientConfig(FOX_LIST, 2.0F, GradientConfig.GradientType.BORDER_CIRCULAR, true);

    private BaneTooltipRenderer() {
    }

    @SubscribeEvent
    public static void onTooltipPre(RenderTooltipEvent.Pre event) {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        if (!BaneConfig.fancyUi) {
            return;
        }
        try {
            ItemStack stack = event.getItemStack();
            if (stack == null || stack.isEmpty() || !stack.is(TerminalBaneMod.BANE_SWORD.get())) {
                return;
            }
            event.setCanceled(true);
            draw(event.getGraphics(), event.getFont(), stack, event.getX(), event.getY());
        } catch (Throwable t) {
            // 宁可退回原版 tooltip，也不能让屏幕崩掉
            try {
                event.setCanceled(false);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 主绘制（布局/顺序照它家 renderCustomTooltip）。 */
    private static void draw(GuiGraphics graphics, Font font, ItemStack stack, int mouseX, int mouseY) {
        try {
            String title = stack.getHoverName().getString();
            int titleW = font.width(title);
            List<String> status = net.minecraft.client.gui.screens.Screen.hasShiftDown()
                    ? com.terminalbane.item.BaneSwordItem.controlLines() : List.of();
            int width = titleW + 40;
            for (String line : status) {
                width = Math.max(width, font.width(line) + 24);
            }
            int height = 32 + status.size() * (font.lineHeight + 2);
            int screenW = graphics.guiWidth();
            int screenH = graphics.guiHeight();
            int x = mouseX + 12;
            int y = mouseY - 12;
            if (x + width > screenW) {
                x = screenW - width - 10;
            }
            if (x < 4) {
                x = 4;
            }
            if (y + height > screenH) {
                y = screenH - height - 10;
            }
            if (y < 4) {
                y = 4;
            }
            float cx = x + width / 2.0F - 5.0F;
            float cy = y + height / 2.0F - 20.0F;

            var pose = graphics.pose();
            pose.pushPose();
            pose.translate(0.0F, 0.0F, 1000.0F);
            try {
                // ① 光环（上半：流光 + 星尘）——画在背景前
                if (BaneConfig.swordHoverArc) {
                    ringHalf(graphics, cx, cy, 230.0F, 190.0F, 0.9F, -35.0F, false, true);
                    ringHalf(graphics, cx, cy, 220.0F, 200.0F, 0.9F, -35.0F, false, false);
                }
                // ② 背景图（旋转三份 30% + 满透明度一份）
                if (BaneConfig.tooltipCosmic) {
                    drawFoxBg(graphics, x - 10, y - 140, 300, 320);
                }
                // ③ 卡底 + 圆形渐变描边（照它家 renderTooltipBackground）
                RoundedRectRenderer.fillRounded(graphics, x, y, width, height, 12.0F, null, 0xC81E0F05);
                RoundedRectRenderer.borderRounded(graphics, x, y, width, height, 12.0F, FOX_BORDER, 0xFFF2FFBE, 1);
                // ④ 光环（下半）——画在卡后、字前（与它家同序）
                if (BaneConfig.swordHoverArc) {
                    ringHalf(graphics, cx, cy, 230.0F, 190.0F, 0.9F, -35.0F, true, true);
                    ringHalf(graphics, cx, cy, 220.0F, 200.0F, 0.9F, -35.0F, true, false);
                }
                // ⑤ 标题（居中、狐火调色板流动）+ 橙色渐隐分隔线
                drawFoxTitle(graphics, font, title, x + (width - titleW) / 2, y + 8);
                drawSeparator(graphics, x + 8, y + 18, width - 16);
                int lineY = y + 24;
                for (String line : status) {
                    graphics.drawString(font, line, x + 12, lineY, 0xFFFFFFFF, false);
                    lineY += font.lineHeight + 2;
                }
            } finally {
                pose.popPose();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 背景图（照它家 renderFoxBackground）：
     * 三份以半径 20、间隔 120° 绕圈、随时间 6 秒转一圈，每份 30% 透明；
     * 最后再画一张满透明度、贴合卡片区的（整图拉伸）。
     */
    private static void drawFoxBg(GuiGraphics graphics, int x, int y, int w, int h) {
        try {
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            // 【第32轮修86】流畅模式：**只画一张静态小图**（旧画法要 3 张旋转大图 + 1 张全透明贴合，
            // 每帧 ~38 万像素的填充率；这里是它的 1/20 左右，外观几乎不变）。
            if (BaneConfig.uiSmooth) {
                try {
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                    graphics.blit(FOX_BG, x + 30, y + 60, 0.0F, 0.0F, Math.max(16, w - 60), Math.max(16, h - 120),
                            Math.max(16, w - 60), Math.max(16, h - 120));
                } finally {
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                }
                return;
            }
            float t = (TrustedClock.monoMillis() % 6000L) / 6000.0F * 360.0F;
            float radius = 20.0F;
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 0.3F);
            var pose = graphics.pose();
            for (int i = 0; i < 3; i++) {
                double ang = Math.toRadians(t + i * 120.0F);
                float dx = (float) (Math.cos(ang) * radius);
                float dy = (float) (Math.sin(ang) * radius);
                pose.pushPose();
                pose.translate(dx, dy, 0.0F);
                graphics.blit(FOX_BG, x, y, 0.0F, 0.0F, w, h, w, h);
                pose.popPose();
            }
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            graphics.blit(FOX_BG, x, y, 0.0F, 0.0F, w, h, w, h);
        } catch (Throwable ignored) {
        } finally {
            try {
                RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                RenderSystem.disableBlend();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 外圈“半环”（它家 renderRingHalf 的 fill 近似）：
     * 椭圆 230×190 / 220×200、整体缩放 0.9、旋转 -35°；上半 / 下半分开画。
     * rainbow=true → FoxBlade 调色板流光；false → 青白紫星尘（随时间闪烁）。
     */
    private static void ringHalf(GuiGraphics graphics, float cx, float cy,
                                 float bw, float bh, float scale, float rotDeg,
                                 boolean bottom, boolean rainbow) {
        try {
            double t = TrustedClock.monoMillis() / 1000.0D;
            float a = bw * 0.5F * scale;
            float b = bh * 0.5F * scale;
            double rot = Math.toRadians(rotDeg);
            double cosR = Math.cos(rot);
            double sinR = Math.sin(rot);
            // 【第32轮修86】流畅模式：采样步数 72 → 28（4 个半环合计 288 → 112 次 fill，外观几乎不变）
            int steps = BaneConfig.uiSmooth ? 28 : 72;
            for (int i = 0; i < steps; i++) {
                double u = i / (double) (steps - 1);
                double ang = u * Math.PI;
                double ex = Math.cos(ang) * a;
                double ey = Math.sin(ang) * b * (bottom ? 1.0D : -1.0D);
                double px = cx + ex * cosR - ey * sinR;
                double py = cy + ex * sinR + ey * cosR;
                int ix = (int) Math.round(px);
                int iy = (int) Math.round(py);
                if (rainbow) {
                    int c = lerpPalette(FOX, (float) ((u * 1.6D + t * 0.35D) % 1.0D));
                    int alpha = (int) (90 + 90 * (0.5 + 0.5 * Math.sin(t * 3.0D + u * 8.0D)));
                    graphics.fill(ix - 1, iy - 1, ix + 1, iy + 1, (alpha << 24) | (c & 0xFFFFFF));
                } else {
                    double h1 = fract(Math.sin(i * 12.9898D + Math.floor(t * 6.0D) * 78.233D) * 43758.5453D);
                    if (h1 < 0.55D) {
                        continue;
                    }
                    int alpha = (int) (40 + 120 * h1);
                    int col = h1 < 0.7D ? 0x7CE7FF : (h1 < 0.85D ? 0xFFFFFF : 0xB69CFF);
                    graphics.fill(ix - 1, iy, ix + 1, iy + 1, (alpha << 24) | col);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 标题：逐字用狐火调色板取色 + 随时间流动（它家 RainbowTextUtil 的等效近似，居中）。 */
    private static void drawFoxTitle(GuiGraphics graphics, Font font, String text, int x, int y) {
        try {
            float time = (TrustedClock.monoMillis() % 100000L) / 1000.0F;
            float cursor = x;
            int n = Math.max(1, text.length());
            for (int i = 0; i < text.length(); i++) {
                String ch = String.valueOf(text.charAt(i));
                float prog = (i / (float) n) * 0.55F + time * 0.12F;
                int c = lerpPalette(FOX, prog % 1.0F);
                graphics.drawString(font, ch, (int) cursor, y, 0xFF000000 | (c & 0xFFFFFF), false);
                cursor += font.width(ch);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 标题下分隔线（照它家 renderSeparatorLine：橙色 255,128,64，两端透明 → 中间半透明）。 */
    private static void drawSeparator(GuiGraphics graphics, int x, int y, int w) {
        try {
            int color = 0xFF8040;
            int segs = BaneConfig.uiSmooth ? 12 : 32; // 【第32轮修86】流畅模式：32 段 → 12 段
            int half = segs / 2;
            for (int i = 0; i < segs; i++) {
                int x0 = x + (int) ((long) w * i / segs);
                int x1 = x + (int) ((long) w * (i + 1) / segs);
                if (x1 <= x0) {
                    x1 = x0 + 1;
                }
                int alpha;
                if (i < half) {
                    alpha = (int) (128.0F * ((i + 1.0F) / half));
                } else {
                    alpha = (int) (128.0F * ((segs - i - 1.0F) / half));
                }
                if (alpha <= 0) {
                    continue;
                }
                graphics.fill(x0, y, x1, y + 2, (alpha << 24) | color);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 在调色板里按进度 0..1 取插值色。 */
    private static int lerpPalette(int[] cols, float p) {
        float scaled = (p % 1.0F) * cols.length;
        if (scaled < 0.0F) {
            scaled += cols.length;
        }
        int i1 = ((int) scaled) % cols.length;
        int i2 = (i1 + 1) % cols.length;
        return ColorHelper.lerp(cols[i1], cols[i2], scaled - (int) scaled);
    }

    private static double fract(double v) {
        return v - Math.floor(v);
    }
}