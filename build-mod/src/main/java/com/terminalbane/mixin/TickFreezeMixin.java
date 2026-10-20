package com.terminalbane.mixin;

import com.terminalbane.core.TimeStall;
import net.minecraft.world.ticks.LevelTicks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.BiConsumer;

/**
 * 【第32轮修125】时序删去 · 调度 tick 冻结：短路 {@code LevelTicks.tick}（SRG {@code m_193225_}）。
 * <p>
 * 效果：方块 tick / 流体 tick 的调度在时序删去期间全部停摆 —— 红石、植物生长、水流更新等都停；
 * 解冻后按原队列继续（可能有一小段积压，自然消化）。
 */
@Mixin(value = LevelTicks.class, remap = false)
public class TickFreezeMixin {

    @Inject(method = "m_193225_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeScheduledTicks(long gameTime, int max, BiConsumer<?, ?> consumer, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("TickFreezeMixin#terminalbane$freezeScheduledTicks");
        try {
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.LEVEL_TICKS, TimeStall.isActive())) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}