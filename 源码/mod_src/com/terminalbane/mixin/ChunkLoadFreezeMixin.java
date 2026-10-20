package com.terminalbane.mixin;

import com.terminalbane.core.TimeStall;
import net.minecraft.server.level.ServerChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.BooleanSupplier;

/**
 * 【第32轮修126】时序删去 · 区块加载冻结：短路 {@code ServerChunkCache.tick}（SRG {@code m_201698_}）。
 * <p>
 * 效果：时序删去期间**不加载 / 不生成 / 不卸载 / 不广播**区块 —— 世界"加载"层面也定格；
 * 已加载的区块照常存在，解冻后恢复正常的加载节奏。
 */
@Mixin(value = ServerChunkCache.class, remap = false)
public class ChunkLoadFreezeMixin {

    @Inject(method = "m_201698_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeChunkLoad(BooleanSupplier hasTimeLeft, boolean tickChunks, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("ChunkLoadFreezeMixin#terminalbane$freezeChunkLoad");
        try {
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.CHUNK_LOAD, TimeStall.isActive())) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}