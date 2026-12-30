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
        if (!com.terminalbane.core.MixinGate.allow("TickFreezeMixin#terminalbane$freezeScheduledTicks")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("TickFreezeMixin#terminalbane$freezeScheduledTicks");
        try {
            // 【修1025 · M3】同 ChunkLoadFreezeMixin：只冻结时停维度的方块刻/流体刻/计划刻
            //   （按当前 ServerLevel.tick 维度判；旧版全局 ⇒ 别维度红石/作物也被停）。
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.LEVEL_TICKS,
                    TimeStall.isActiveForTickingLevel())) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:TickFreezeMixin#1", ignored);}
    }
}