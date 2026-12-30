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

    // 【perf653】文本缓存（HUD 每帧都画，但 99% 的帧输入完全相同）。
    private static final int MODE_SAFE = 0;
    private static final int MODE_LAB = 1;
    private static final int MODE_GOLD = 2;
    private static final int MODE_SHIELD = 3;
    private static final int MODE_OFF = 4;
    private static String cachedText;
    private static int cachedWidth;
    private static int lastModeId = -1;
    private static int lastPool = Integer.MIN_VALUE;
    private static boolean lastSword;
    private static boolean lastPact;
    private static net.minecraft.client.gui.Font lastFont;

    private DefenseHudOverlay() {
    }

    @SubscribeEvent
    public static void onHudRender(RenderGuiEvent.Post event) {
        try {
            if (!com.terminalbane.core.DefenseSeal.clientHooks()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null || mc.options == null
                    || mc.options.hideGui || mc.screen != null) {
                return;
            }
            int modeId;
            int pool = -1;
            if (BaneConfig.safeMode) {
                modeId = MODE_SAFE;
            } else if (BaneConfig.labMode) {
                modeId = MODE_LAB;
            } else if (BaneConfig.damageMode == 0) {
                modeId = MODE_GOLD;
            } else if (BaneConfig.damageMode == 1) {
                modeId = MODE_SHIELD;
                pool = (int) Math.max(0.0D, SwordShield.pool(mc.player));
            } else {
                modeId = MODE_OFF;
            }
            boolean sword = BaneGuard.holding(mc.player);
            boolean pact = SwordPact.active(mc.player);

            // 【perf653】只在输入真的变化时重建字符串 + 量宽度。
            //   原实现每帧 3 次字符串拼接 + font.width()（≈每帧 100–200B 垃圾），而 HUD 绝大多数帧完全相同。
            //   语义：文本内容/颜色/位置一字不改；font 被资源重载换掉时（font 身份变化）也会重建宽度。
            net.minecraft.client.gui.Font font = mc.font;
            if (cachedText == null || modeId != lastModeId || pool != lastPool
                    || sword != lastSword || pact != lastPact || font != lastFont) {
                String mode;
                switch (modeId) {
                    case MODE_SAFE: mode = "安全模式"; break;
                    case MODE_LAB: mode = "研究档"; break;
                    case MODE_GOLD: mode = "金身"; break;
                    case MODE_SHIELD: mode = "护盾池 " + pool; break;
                    default: mode = "防御关"; break;
                }
                cachedText = "§b[剑] §f" + mode + (sword ? " §a●持剑" : pact ? " §e●剑契" : " §7○空手");
                cachedWidth = font.width(cachedText);
                lastModeId = modeId;
                lastPool = pool;
                lastSword = sword;
                lastPact = pact;
                lastFont = font;
            }

            GuiGraphics g = event.getGuiGraphics();
            int x = 4;
            int y = 4;
            int w = cachedWidth;
            g.fill(x - 2, y - 2, x + w + 2, y + 10, 0x66000000);
            g.drawString(font, cachedText, x, y, 0xFFFFFF, true);
        } catch (Throwable ignored) {
            /* 允许：HUD 只读显示失败不影响游戏 */
        }
    }
}
