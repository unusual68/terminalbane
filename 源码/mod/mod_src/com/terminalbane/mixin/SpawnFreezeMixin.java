package com.terminalbane.mixin;

import com.terminalbane.core.TimeStall;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【第32轮修125】时序删去 · 自然刷怪冻结：短路 {@code NaturalSpawner.spawnForChunk}（SRG {@code m_47029_}）。
 * <p>
 * 效果：时序删去期间不再自然刷新怪物（已有的都已被冻住）；解冻后恢复。
 * <p>
 * 【第32轮修145】修复：修125 起 handler 为实例方法，而目标 {@code m_47029_} 是 static
 * ⇒ Mixin 注入被拒（'static' modifier of handler method does not match target），
 * 本 mixin 自加入起从未生效；本车补上 {@code static} 修饰符。
 */
@Mixin(value = NaturalSpawner.class, remap = false)
public class SpawnFreezeMixin {

    @Inject(method = "m_47029_", at = @At("HEAD"), cancellable = true, remap = false)
    private static void terminalbane$freezeNaturalSpawn(ServerLevel level, LevelChunk chunk,
                                                 NaturalSpawner.SpawnState state,
                                                 boolean spawnFriendlies, boolean spawnMonsters,
                                                 boolean rare, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SpawnFreezeMixin#terminalbane$freezeNaturalSpawn")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("SpawnFreezeMixin#terminalbane$freezeNaturalSpawn");
        try {
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.NATURAL_SPAWN,
                    TimeStall.isActive(level))) {   // 【20261223】按维度冻结，不再连带别维度刷怪
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:SpawnFreezeMixin#1", ignored);}
    }
}