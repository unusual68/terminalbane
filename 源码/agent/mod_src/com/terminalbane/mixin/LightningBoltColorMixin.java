package com.terminalbane.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.terminalbane.client.ColoredBolts;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.LightningBoltRenderer;
import net.minecraft.world.entity.LightningBolt;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * **直接改闪电的颜色**（第31轮修36 建立 / 修38 修正注入签名）。
 * <p>
 * 修38 修掉的坑：`@ModifyArg` 的处理器**只能接"被修改的那一个参数"**，
 * 不能顺带接原方法（{@code render}）的参数 ⇒ 上一版写 {@code (float, LightningBolt)} 被 Mixin 拒绝：
 * {@code InvalidInjectionException … expected (F…)} ⇒ 注入静默失败 ⇒ 闪电一直是白的。
 * <p>
 * 现在的做法：
 * <ol>
 *   <li>{@code render}({@code m_7392_}) 的 HEAD/RETURN 里维护一个**渲染线程本地的静态标志**
 *       {@code ours}（这道闪电是不是我方登记过的 —— 渲染是单线程，静态变量够用）；</li>
 *   <li>三条 {@code @ModifyArg(index=7/8/9)}（r/g/b，签名 {@code (F)F}）按标志换色 —— 双保险之一；</li>
 *   <li>私有静态助手 {@code m_115272_} 内部对 {@code VertexConsumer.m_85950_}(color(FFFF)) 的调用
 *       做 {@code @Redirect}（同样按标志换色）—— 双保险之二（只按标志判定，不带 bolt 参数）。</li>
 * </ol>
 * 只影响**我方劈的**闪电（按实体 id 登记，见 {@link ColoredBolts}）；{@code lightningColor=OFF} 保持原版白。
 */
@Mixin(value = LightningBoltRenderer.class, remap = false)
public class LightningBoltColorMixin {

    private static final String RENDER =
            "m_7392_(Lnet/minecraft/world/entity/LightningBolt;FFLcom/mojang/blaze3d/vertex/PoseStack;"
                    + "Lnet/minecraft/client/renderer/MultiBufferSource;I)V";
    private static final String VERTEX_HELPER =
            "Lnet/minecraft/client/renderer/entity/LightningBoltRenderer;m_115272_(Lorg/joml/Matrix4f;"
                    + "Lcom/mojang/blaze3d/vertex/VertexConsumer;FFIFFFFFFFZZZZ)V";
    private static final String COLOR_CALL =
            "Lcom/mojang/blaze3d/vertex/VertexConsumer;m_85950_(FFFF)Lcom/mojang/blaze3d/vertex/VertexConsumer;";

    /** 当前正在渲染的闪电是不是我方劈的（渲染线程单线程 ⇒ 静态足够）。 */
    /**
     * 【接手轮 · 复核结论：该静态标志**是安全的**，勿再按"异常残留"改】
     *
     * <p>复核曾提"异常路径不做 RETURN ⇒ {@code ours} 残留 true ⇒ 误染原版闪电"。**经核对不成立**：
     * HEAD 处理器（{@code terminalbane$markHead}）对**每一道**闪电渲染都会**重新计算** {@code ours}
     * （{@code ours = BoltColorState.active() || ColoredBolts.isMarked(bolt.getId())}，异常时还会置 false），
     * 而渲染是单线程、按闪电逐个进入 ⇒ 不存在"上一条残留、下一条误用"的窗口。
     * （之所以不能像别处那样改成"现算"：{@code @Redirect} 与 {@code channel(...)} 这两处
     *   **拿不到 bolt 实例**，只能靠跨回调的静态标志。）
     */
    private static boolean ours;

    @Inject(method = RENDER, at = @At("HEAD"), remap = false)
    private void terminalbane$markHead(LightningBolt bolt, float yaw, float partial,
                                       PoseStack pose, MultiBufferSource buffer, int light, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LightningBoltColorMixin#terminalbane$markHead");
        try {
            // 【第31轮修74】我们自己的闪电实体（TerminalBolt）走专属渲染器，它会先 BoltColorState.begin(...)
            // ⇒ 这里优先用它的配色（支持“彩虹”：逐顶点换色）。
            ours = com.terminalbane.client.BoltColorState.active()
                    || (bolt != null && ColoredBolts.isMarked(bolt.getId()));
        } catch (Throwable ignored) {
            ours = false;
        }
    }

    @Inject(method = RENDER, at = @At("RETURN"), remap = false)
    private void terminalbane$markReturn(LightningBolt bolt, float yaw, float partial,
                                         PoseStack pose, MultiBufferSource buffer, int light, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LightningBoltColorMixin#terminalbane$markReturn");
        ours = false;
    }

    // ---------- 双保险一：改调用参数里的 r/g/b（index 7/8/9，处理器只接一个 float）----------
    @ModifyArg(method = RENDER, at = @At(value = "INVOKE", target = VERTEX_HELPER), index = 7, remap = false)
    private float terminalbane$red(float r) {
        com.terminalbane.core.AppliedMark.hit("LightningBoltColorMixin#terminalbane$red");
        return channel(0, r);
    }

    @ModifyArg(method = RENDER, at = @At(value = "INVOKE", target = VERTEX_HELPER), index = 8, remap = false)
    private float terminalbane$green(float g) {
        com.terminalbane.core.AppliedMark.hit("LightningBoltColorMixin#terminalbane$green");
        return channel(1, g);
    }

    @ModifyArg(method = RENDER, at = @At(value = "INVOKE", target = VERTEX_HELPER), index = 9, remap = false)
    private float terminalbane$blue(float b) {
        com.terminalbane.core.AppliedMark.hit("LightningBoltColorMixin#terminalbane$blue");
        return channel(2, b);
    }

    // ---------- 双保险二：助手内部真正写颜色的那一次调用 ----------
    @Redirect(method = "m_115272_(Lorg/joml/Matrix4f;Lcom/mojang/blaze3d/vertex/VertexConsumer;FFIFFFFFFFZZZZ)V",
            at = @At(value = "INVOKE", target = COLOR_CALL), remap = false)
    private static VertexConsumer terminalbane$color(VertexConsumer vc, float r, float g, float b, float a) {
        com.terminalbane.core.AppliedMark.hit("LightningBoltColorMixin#terminalbane$color");
        try {
            int[] rgb = ours ? color() : null;
            if (rgb == null) {
                return vc.color(r, g, b, a);
            }
            return vc.color(rgb[0] / 255.0F, rgb[1] / 255.0F, rgb[2] / 255.0F, a);
        } catch (Throwable ignored) {
            return vc.color(r, g, b, a);
        }
    }

    /**
     * 【第31轮修74】取当前该用的颜色：
     * <ul>
     *   <li>正在画我们自己的闪电（{@code BoltColorState.active()}）⇒ 问它要（支持彩虹逐顶点换色）；</li>
     *   <li>否则回退到“标记式主题色”（{@link ColoredBolts#rgb()}）。</li>
     * </ul>
     */
    private static int[] color() {
        try {
            if (com.terminalbane.client.BoltColorState.active()) {
                return com.terminalbane.client.BoltColorState.nextRgb();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LightningBoltColorMixin#1", ignored);}
        try {
            return ColoredBolts.rgb();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 取主题色第 i 个通道（0-2）；不是我方闪电 / OFF / 出错 → 原值。 */
    private static float channel(int i, float fallback) {
        try {
            if (!ours) {
                return fallback;
            }
            int[] rgb = color();
            if (rgb == null) {
                return fallback;
            }
            return rgb[i] / 255.0F;
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}