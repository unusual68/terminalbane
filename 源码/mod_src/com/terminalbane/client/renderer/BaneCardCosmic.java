package com.terminalbane.client.renderer;

import net.minecraft.client.gui.GuiGraphics;

/**
 * 「元设定权柄」提示卡的**星空 / 宇宙底纹**（第31轮修72，仿 ArcaneVortex 的 cosmic 星空层）。
 * <p>
 * 它家的做法是**raymarch 星空着色器**（`cosmic_neo.fsh` + 星图集 + 相机 yaw/pitch），对 GUI 里一张
 * 小提示卡来说太重了；这里用**程序化星空**把“宇宙感”搬过来（纯 {@code GuiGraphics#fill}）：
 * <ul>
 *   <li>底：深空蓝黑 → 紫罗兰的竖向渐变（几条半透明带叠出来）；</li>
 *   <li>星云：2~3 团缓慢漂移的软斑（青 / 品红，低透明度多层矩形）；</li>
 *   <li>星星：按卡片尺寸生成一次的固定星表（约 48 颗），各自呼吸闪烁；</li>
 *   <li>亮星：3 颗带十字光芒；</li>
 *   <li>流星：每约 6 秒划过一颗（一串逐渐变淡的点）。</li>
 * </ul>
 * 全部用 scissor 裁进卡片圆角矩形内；任何异常都只是「这一帧不画底纹」。
 */
public final class BaneCardCosmic {

    /** 【第31轮修73】星野贴图（离线生成；照它家“底纹用贴图”的思路）。 */
    private static final net.minecraft.resources.ResourceLocation TEX =
            new net.minecraft.resources.ResourceLocation("terminalbane", "textures/gui/tooltip_cosmic.png");
    private static final int TILE = 64;

    /** 星表（x/y 为 0~1 相对坐标）。 */
    private static float[] starX = new float[0];
    private static float[] starY = new float[0];
    private static float[] starPhase = new float[0];
    private static float[] starSpeed = new float[0];
    private static int[] starRgb = new int[0];
    private static int[] starTier = new int[0];
    private static int cachedW = -1;
    private static int cachedH = -1;
    private static final int STAR_COUNT = 48;

    private static final int SPACE_TOP = 0x3706122B;
    private static final int SPACE_BOTTOM = 0x4A1B0B33;
    private static final int NEBULA_A = 0x1E2AB6C8; // 青
    private static final int NEBULA_B = 0x1CAF2AC8; // 品红
    private static final int STAR_WHITE = 0xE8F4FF;
    private static final int STAR_CYAN = 0x9FE8FF;
    private static final int STAR_VIOLET = 0xC9B6FF;

    private BaneCardCosmic() {
    }

    /** 在卡片区域内画星空底纹（x/y/w/h 为卡片矩形）。 */
    public static void draw(GuiGraphics graphics, int x, int y, int w, int h, long timeMillis) {
        if (w <= 2 || h <= 2) {
            return;
        }
        try {
            graphics.enableScissor(x, y, x + w, y + h);
            float t = timeMillis / 1000.0F;

            // ---------- 0) 贴图底纹（第31轮修73：完全照它家思路 —— 底纹用**贴图**平铺） ----------
            blitTiled(graphics, x, y, w, h);

            // ---------- 1) 深空渐变（几条横带叠出来，比逐行 fill 便宜） ----------
            int bands = 6;
            for (int i = 0; i < bands; i++) {
                int y0 = y + (int) (h * (i / (float) bands));
                int y1 = y + (int) (h * ((i + 1) / (float) bands)) + 1;
                float mix = i / (float) (bands - 1);
                graphics.fill(x, y0, x + w, Math.min(y1, y + h), lerpArgb(SPACE_TOP, SPACE_BOTTOM, mix));
            }

            // ---------- 2) 星云（缓慢漂移的软斑） ----------
            blob(graphics, x, y, w, h, t, 0.22F, 0.30F, NEBULA_A, 0.9F, 0.6F);
            blob(graphics, x, y, w, h, t, 0.80F, 0.24F, NEBULA_B, 0.8F, 0.5F);
            blob(graphics, x, y, w, h, t, 0.55F, 0.82F, NEBULA_A, 0.7F, 0.45F);

            // ---------- 3) 星星 ----------
            ensureStars(w, h);
            for (int i = 0; i < starX.length; i++) {
                float sx = x + starX[i] * w;
                float sy = y + starY[i] * h;
                float breathe = 0.55F + 0.45F * (float) Math.sin(t * starSpeed[i] + starPhase[i]);
                int alpha = (int) (60 + 155 * breathe);
                int px = (int) sx;
                int py = (int) sy;
                graphics.fill(px, py, px + 1, py + 1, (alpha << 24) | starRgb[i]);
                if (starTier[i] >= 1) {
                    int glow = ((int) (alpha * 0.35F) << 24) | starRgb[i];
                    graphics.fill(px - 1, py, px + 2, py + 1, glow);
                    graphics.fill(px, py - 1, px + 1, py + 2, glow);
                }
                if (starTier[i] >= 2) {
                    // 亮星：小十字光芒
                    int ray = ((int) (alpha * 0.5F) << 24) | starRgb[i];
                    graphics.fill(px - 2, py, px + 3, py + 1, ray);
                    graphics.fill(px, py - 2, px + 1, py + 3, ray);
                }
            }

            // ---------- 4) 流星（每 ~6 秒一颗） ----------
            float period = 6.0F;
            float phase = t % period;
            if (phase < 1.1F) {
                float p = phase / 1.1F;
                float bx = x + w * (0.9F - 0.75F * p);
                float by = y + h * (0.12F + 0.62F * p);
                int tail = 7;
                for (int k = 0; k < tail; k++) {
                    float f = k / (float) tail;
                    int alpha = (int) ((1.0F - f) * (1.0F - p) * 190);
                    int px = (int) (bx + k * 1.6F);
                    int py = (int) (by - k * 1.0F);
                    graphics.fill(px, py, px + 1, py + 1, (alpha << 24) | STAR_WHITE);
                }
            }
            graphics.disableScissor();
        } catch (Throwable ignored) {
            try {
                graphics.disableScissor();
            } catch (Throwable ignored2) {
            }
        }
    }

    /** 【第31轮修73】把星野贴图（128×128）按 64×64 平铺到卡片里（照它家“底纹贴图”的做法）。 */
    private static void blitTiled(GuiGraphics graphics, int x, int y, int w, int h) {
        try {
            for (int ty = 0; ty < h; ty += TILE) {
                for (int tx = 0; tx < w; tx += TILE) {
                    int dw = Math.min(TILE, w - tx);
                    int dh = Math.min(TILE, h - ty);
                    graphics.blit(TEX, x + tx, y + ty, 0, 0, dw, dh, TILE, TILE);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 一团软星云：多层递减透明度的矩形，模拟模糊。 */
    private static void blob(GuiGraphics graphics, int x, int y, int w, int h,
                             float t, float cx, float cy, int rgb, float scale, float speed) {
        float drift = (float) Math.sin(t * 0.18F * speed + cx * 6.0F) * 0.04F;
        float px = x + (cx + drift) * w;
        float py = y + (cy + drift * 0.6F) * h;
        float rw = w * 0.42F * scale;
        float rh = h * 0.34F * scale;
        int layers = 5;
        for (int i = layers; i >= 1; i--) {
            float k = i / (float) layers;
            int alpha = (int) (0x22 * (1.0F - k + 0.25F));
            int x0 = (int) (px - rw * k);
            int y0 = (int) (py - rh * k);
            int x1 = (int) (px + rw * k);
            int y1 = (int) (py + rh * k);
            graphics.fill(x0, y0, x1, y1, (alpha << 24) | rgb);
        }
    }

    private static void ensureStars(int w, int h) {
        if (cachedW == w && cachedH == h && starX.length == STAR_COUNT) {
            return;
        }
        java.util.Random rnd = new java.util.Random(0x5EEDL ^ (w * 31L) ^ (h * 131L));
        starX = new float[STAR_COUNT];
        starY = new float[STAR_COUNT];
        starPhase = new float[STAR_COUNT];
        starSpeed = new float[STAR_COUNT];
        starRgb = new int[STAR_COUNT];
        starTier = new int[STAR_COUNT];
        for (int i = 0; i < STAR_COUNT; i++) {
            starX[i] = rnd.nextFloat();
            starY[i] = rnd.nextFloat();
            starPhase[i] = rnd.nextFloat() * 6.283F;
            starSpeed[i] = 0.6F + rnd.nextFloat() * 2.2F;
            int pick = rnd.nextInt(10);
            starRgb[i] = pick < 6 ? STAR_WHITE : (pick < 9 ? STAR_CYAN : STAR_VIOLET);
            starTier[i] = rnd.nextInt(12) == 0 ? 2 : (rnd.nextInt(4) == 0 ? 1 : 0);
        }
        cachedW = w;
        cachedH = h;
    }

    private static int lerpArgb(int a, int b, float t) {
        int aa = (a >>> 24) & 0xFF;
        int ar = (a >> 16) & 0xFF;
        int ag = (a >> 8) & 0xFF;
        int ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF;
        int br = (b >> 16) & 0xFF;
        int bg = (b >> 8) & 0xFF;
        int bb = b & 0xFF;
        int ra = (int) (aa + (ba - aa) * t);
        int rr = (int) (ar + (br - ar) * t);
        int rg = (int) (ag + (bg - ag) * t);
        int rb = (int) (ab + (bb - ab) * t);
        return (ra << 24) | (rr << 16) | (rg << 8) | rb;
    }
}