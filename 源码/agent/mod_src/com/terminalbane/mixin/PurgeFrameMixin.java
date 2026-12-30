package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修845】清屏模式第四层：**拦"直接画到屏幕上的"东西**（自定义 GLSL / 自绘 quad）。
 *
 * <p>要治的对手：外部模组的死亡物品会推一层**假死亡界面**，但它**不走 {@code setScreen}**，
 * 而是用自己的渲染器把 GLSL 直接画到屏幕上 ⇒ 前三层（拦 Opening / 关已开界面 / 拦 HUD overlay 事件）
 * 全部够不着。
 *
 * <p>做法：在 {@code GameRenderer.render} 的**最后**（世界+HUD 都画完）：
 * <ol>
 *   <li>{@code RenderSystem.clear(COLOR)} —— 把这一帧的画面（含对手自绘的）全部抹掉；</li>
 *   <li>**立刻重画原版 HUD**（{@code Gui.render}），这样血条/准星/物品栏还在。</li>
 * </ol>
 *
 * <p><b>【修1087】默认不再抹帧</b>。实机事故（用户报障）：「按 J 开关屏幕全黑了」——
 * 清屏一开，世界画面被本层 clear 掉，只剩 HUD 或纯黑。拦第三方不等于把玩家弄瞎，
 * 因此本层改为**独立开关** {@code screenPurgeFrameClear}（默认 false）；
 * J 键只做前三层，世界照常显示。真遇到 GLSL 画屏的对手再单独打开。
 *
 * <p><b>【修1087】纯黑自愈</b>：即使显式开了第四层，若 HUD 重画连续失败 30 帧
 * （典型：渲染状态被对手破坏、GuiGraphics 在 TAIL 处 flush 异常），自动把开关关掉并停止 clear，
 * 最坏黑 0.5 秒，不会锁死。字段与方法按 Mixin 0.8.5 规则**必须是 private**。
 */
@Mixin(value = GameRenderer.class, remap = false)
public class PurgeFrameMixin {

    /** 清掉的帧数（自证）。【修947】Mixin 禁 public static 字段（启动时报
     *  "contains non-private static field PURGED" ⇒ 整个 PurgeFrameMixin 没应用），改 private。 */
    private static final AtomicLong PURGED = new AtomicLong();
    private static final AtomicLong REDRAW_FAIL = new AtomicLong();
    /** 【修1087】连续重画失败帧数；成功一帧即归零。 */
    private static final AtomicInteger REDRAW_FAIL_RUN = new AtomicInteger();
    /** 【修1087】判定"纯黑锁死"的阈值（帧）。30 帧 ≈ 0.5 秒。 */
    private static final int MAX_FAIL_RUN = 30;

    @Inject(method = "m_109093_(FJZ)V", at = @At("TAIL"), remap = false)
    private void terminalbane$purgeFrame(float partialTick, long nanoTime, boolean renderLevel,
                                         CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("PurgeFrameMixin#terminalbane$purgeFrame")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("PurgeFrameMixin#terminalbane$purgeFrame");
        try {
            // 【修1087】默认不抹帧：必须 screenPurge 与 screenPurgeFrameClear 同时开。
            if (!BaneConfig.screenPurge || !BaneConfig.screenPurgeFrameClear) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.screen != null || mc.options == null || mc.options.hideGui) {
                return;   // 有界面 / F1 隐藏 HUD 时不干预
            }
            // 【修1087】纯黑自愈：连续重画失败到阈值 ⇒ 自动关第四层，本帧也不再 clear。
            if (REDRAW_FAIL_RUN.get() >= MAX_FAIL_RUN) {
                BaneConfig.screenPurgeFrameClear = false;
                try {
                    BaneConfig.save();
                } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:PurgeFrameMixin#1", ignored);}
                com.terminalbane.core.GuardEvents.reportThrottled("purgeBlackout",
                        "[修1087 清屏·纯黑自愈] HUD 重画连续失败 " + REDRAW_FAIL_RUN.get()
                                + " 帧 ⇒ 已自动关闭「抹帧」开关（screenPurgeFrameClear=false），世界画面恢复；"
                                + "清屏前三层仍生效");
                return;
            }
            // 1) 抹掉这一帧（含对手自绘的 GLSL）
            RenderSystem.clear(0x4000 /* GL_COLOR_BUFFER_BIT */, Minecraft.ON_OSX);
            // 2) 重画原版 HUD，避免整屏黑
            try {
                GuiGraphics gg = new GuiGraphics(mc, mc.renderBuffers().bufferSource());
                mc.gui.render(gg, partialTick);
                gg.flush();
                REDRAW_FAIL_RUN.set(0);
            } catch (Throwable t) {
                REDRAW_FAIL.incrementAndGet();
                REDRAW_FAIL_RUN.incrementAndGet();
                com.terminalbane.core.SilentWatch.note("PurgeFrameMixin.redraw", t);
            }
            PURGED.incrementAndGet();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("PurgeFrameMixin.purge", t);
        }
    }

    /**
     * 【日志审查修复 · 2026-12-01】必须 **private**。
     * <p>Mixin 0.8.5 的 {@code MixinApplicatorStandard.checkMethodVisibility} 规定：mixin 类里的
     * 静态方法只能是 private，否则整类拒绝。实机 14:35:37 的铁证：
     * <pre>
     * Mixin apply failed terminalbane.mixins.json:PurgeFrameMixin -&gt; net.minecraft.client.renderer.GameRenderer:
     *   InvalidMixinException: Mixin ... contains non-private static method line()Ljava/lang/String;
     * </pre>
     * 后果不是“少一个功能”，而是**整个 PurgeFrameMixin 一条注入都没挂**（清屏第四层全丢）。
     * 修947 当时只把字段改成 private，漏了这个方法 —— 同类事故不要再来第三次。
     * <p>本方法没有任何调用方（全仓已核），保留只为让计数器可读。
     */
    private static String line() {
        return "清屏 " + PURGED.get() + " 帧｜重画失败 " + REDRAW_FAIL.get()
                + "｜连续失败 " + REDRAW_FAIL_RUN.get();
    }
}
