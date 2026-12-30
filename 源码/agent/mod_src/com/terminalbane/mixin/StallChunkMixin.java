package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.TimeStall;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修919】**时停也冻方块层**：随机刻（作物/树叶）、计划刻（红石/水流/沙砾）、方块实体 tick
 * 全部经 {@code ServerLevel.tickChunk}。时停激活且同维度 ⇒ 直接跳过这个 chunk 的 tick。
 *
 * <p>只影响"时停开着的那几秒 + 那一个维度"；不碰游戏时间、不碰区块加载。
 */
@Mixin(value = ServerLevel.class, remap = false)
public class StallChunkMixin {

    @Inject(method = "m_8714_(Lnet/minecraft/world/level/chunk/LevelChunk;I)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$stallChunk(LevelChunk chunk, int tickSpeed, CallbackInfo ci) {
        AppliedMark.hit("StallChunkMixin#terminalbane$stallChunk");
        if (!MixinGate.allow("StallChunkMixin#terminalbane$stallChunk")) {
            return;
        }
        try {
            if (!TimeStall.isActive()) {
                return;
            }
            ServerLevel self = (ServerLevel) (Object) this;
            String dim = String.valueOf(self.dimension().location());
            if (!dim.equals(TimeStall.dimension())) {
                return;   // 只冻持剑者所在维度
            }
            ci.cancel();
        } catch (Throwable ignored) { /* 允许：冻结失败不影响正常 tick */ com.terminalbane.core.SilentWatch.note("mixin:StallChunkMixin#1", ignored);}
    }
}
