package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.TimeStall;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修920】**时停也冻方块实体**（熔炉/漏斗/刷怪笼/活塞类 ticking block entity）。
 *
 * <p>上一版只取消了 {@code ServerLevel.tickChunk}（随机刻+计划刻+流体），但方块实体的 tick 走的是
 * {@code Level.tickBlockEntities()}，不在 tickChunk 里 ⇒ 熔炉还在烧、漏斗还在搬、刷怪笼还在刷。
 * 这里在 `m_46463_`（`tickBlockEntities`）HEAD 直接跳过（仅时停激活 + 同维度）。
 *
 * <p>持剑者本人不受影响（他不在冻结名单里，且这条只冻方块）。
 */
@Mixin(value = Level.class, remap = false)
public class StallBlockEntityMixin {

    @Inject(method = "m_46463_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$stallBlockEntities(CallbackInfo ci) {
        AppliedMark.hit("StallBlockEntityMixin#terminalbane$stallBlockEntities");
        if (!MixinGate.allow("StallBlockEntityMixin#terminalbane$stallBlockEntities")) {
            return;
        }
        try {
            if (!TimeStall.isActive()) {
                return;
            }
            Level self = (Level) (Object) this;
            String dim = String.valueOf(self.dimension().location());
            if (!dim.equals(TimeStall.dimension())) {
                return;
            }
            ci.cancel();
        } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:StallBlockEntityMixin#1", ignored);}
    }
}
