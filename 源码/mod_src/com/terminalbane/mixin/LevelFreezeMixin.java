package com.terminalbane.mixin;

import com.terminalbane.core.TimeStall;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【第32轮修125】时序删去 · 方块实体冻结：短路 {@code Level.tickBlockEntities}（SRG {@code m_46463_()}，
 * CFR 实锤：方法体遍历 tickingBlockEntities 逐个 tick）。
 * <p>
 * 效果：熔炉 / 刷怪笼 / 漏斗 / 酿造台等所有方块实体在时序删去期间不 tick；解冻恢复。
 * 注入 Level 基类（双端），客户端/服务端各自按本侧 TimeStall 状态判断。
 */
@Mixin(value = Level.class, remap = false)
public class LevelFreezeMixin {

    @Inject(method = "m_46463_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeBlockEntities(CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LevelFreezeMixin#terminalbane$freezeBlockEntities");
        try {
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.LEVEL_TICK, TimeStall.isActive())) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}