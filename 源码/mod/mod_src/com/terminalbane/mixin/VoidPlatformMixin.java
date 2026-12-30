package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.VoidPlatformGuard;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.VoidStartPlatformFeature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 虚空出生平台 · 溢出修复（第31轮修14 · **通用**）。
 * <p>
 * 注入原版 {@code VoidStartPlatformFeature#place}（SRG：{@code m_142674_}）的 HEAD：
 * <ul>
 *   <li>先把这次生成交给 {@link VoidPlatformGuard#placeSafe}（全 {@code long} 运算 + 坐标范围校验）；</li>
 *   <li>它说"已接管"（返回 true）→ {@code cir.setReturnValue(true)} 直接 cancel 掉**原版实现**，
 *       于是原版那套会产生 {@code ±2147483648} 坐标的 int 运算路径**根本不会执行**
 *       （就是它曾把平台写到天边、让 Forge 刷 {@code Detected setBlock in a far chunk}）；</li>
 *   <li>开关 {@link BaneConfig#voidPlatformFix} 关掉时 {@code placeSafe} 返回 false → 原版照常跑
 *       （即"完全恢复原版行为"，包括它的 bug，方便对照排查）。</li>
 * </ul>
 * 注意：平台"缺失"（比如上一条所述那次已经被写飞了）由 mod 侧
 * {@code VoidPlatformGuard.tick} 在世界加载后**只补空气格**地兜底补齐。
 */
@Mixin(value = VoidStartPlatformFeature.class, remap = false)
public class VoidPlatformMixin {

    @Inject(method = "m_142674_(Lnet/minecraft/world/level/levelgen/feature/FeaturePlaceContext;)Z",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$safeVoidPlatform(FeaturePlaceContext<NoneFeatureConfiguration> ctx,
                                               CallbackInfoReturnable<Boolean> cir) {
                                                   if (!com.terminalbane.core.MixinGate.allow("VoidPlatformMixin#terminalbane$safeVoidPlatform")) {
                                                       return;
                                                   }
        com.terminalbane.core.AppliedMark.hit("VoidPlatformMixin#terminalbane$safeVoidPlatform");
        try {
            if (ctx == null || ctx.level() == null || ctx.origin() == null) {
                return;
            }
            if (VoidPlatformGuard.placeSafe(ctx.level(), ctx.origin())) {
                cir.setReturnValue(Boolean.TRUE);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:VoidPlatformMixin#1", ignored);}
    }
}
