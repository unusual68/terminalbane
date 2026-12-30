package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.core.BaneConfig;

/**
 * 「我方闪电」登记 + 配色（第31轮修36）。
 * <p>
 * 用户要求：**直接改闪电本身的颜色**（不是加粒子）⇒ 做法是给 {@code LightningBoltRenderer}
 * 一个 {@code @ModifyArg} 把顶点颜色换掉；但只换**我们自己劈的**那几道（否则连下雨天的自然雷也变色）。
 * <p>
 * 识别方式：{@code BaneCore.effects} 生成闪电后调用 {@link #mark(int)} 记下实体 id（单机环境服务端/客户端同 JVM），
 * 渲染端用 {@link #isMarked(int)} 判定，登记 3 秒后自动过期。
 */
public final class ColoredBolts {

    private static final java.util.Map<Integer, Long> MARK = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long TTL_MS = 3000L;

    private ColoredBolts() {
    }

    /** 登记一道"我方闪电"（按实体 id）。 */
    public static void mark(int entityId) {
        try {
            MARK.put(entityId, TrustedClock.monoMillis() + TTL_MS);
        } catch (Throwable ignored) {
        }
    }

    /** 这道闪电是不是我们劈的（且还没过期）。 */
    public static boolean isMarked(int entityId) {
        try {
            Long t = MARK.get(entityId);
            if (t == null) {
                return false;
            }
            if (TrustedClock.monoMillis() > t) {
                MARK.remove(entityId);
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 当前主题色的 RGB（0-255 × 3）；OFF / 异常 → null（保持原版白）。 */
    public static int[] rgb() {
        try {
            switch (BaneConfig.lightningColor) {
                case CYAN_VIOLET:
                    return channels(0.64F);
                case VIOLET:
                    return channels(0.80F);
                case BLUE:
                    return channels(0.60F);
                case GOLD:
                    return channels(0.13F);
                case RED:
                    return channels(0.99F);
                case RAINBOW:
                    return channels(0.72F);
                default:
                    return null; // OFF
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int[] channels(float hue) {
        int rgb = hsbToRgb(hue, 0.85F, 1.0F);
        return new int[]{(rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF};
    }

    /** 手写 HSB→RGB（避免引入 java.awt）。 */
    public static int hsbToRgb(float h, float s, float b) {
        h = h - (float) Math.floor(h);
        float r;
        float g;
        float bl;
        if (s <= 0.0F) {
            r = g = bl = b;
        } else {
            int i = (int) (h * 6.0F);
            float f = h * 6.0F - i;
            float p = b * (1.0F - s);
            float q = b * (1.0F - s * f);
            float t = b * (1.0F - s * (1.0F - f));
            switch (i % 6) {
                case 0 -> {
                    r = b;
                    g = t;
                    bl = p;
                }
                case 1 -> {
                    r = q;
                    g = b;
                    bl = p;
                }
                case 2 -> {
                    r = p;
                    g = b;
                    bl = t;
                }
                case 3 -> {
                    r = p;
                    g = q;
                    bl = b;
                }
                case 4 -> {
                    r = t;
                    g = p;
                    bl = b;
                }
                default -> {
                    r = b;
                    g = p;
                    bl = q;
                }
            }
        }
        return (((int) (r * 255.0F) & 0xFF) << 16) | (((int) (g * 255.0F) & 0xFF) << 8)
                | ((int) (bl * 255.0F) & 0xFF);
    }
}