package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【车45EL · 修601】存档层写入者取证（PlayerDataStorage.save，只取证不拦）。
 */
@Mixin(value = net.minecraft.world.level.storage.PlayerDataStorage.class, remap = false)
public class ArchiveWriterTracePdsMixin {

    @Inject(method = "m_78433_(Lnet/minecraft/world/entity/player/Player;)V", at = @At("HEAD"), remap = false)
    private void terminalbane$traceSave(net.minecraft.world.entity.player.Player p, CallbackInfo ci) {
        try {
            com.terminalbane.core.AppliedMark.hit("ArchiveWriterTracePdsMixin#terminalbane$traceSave");
            com.terminalbane.core.ArchiveWriterTrace.note("PlayerDataStorage.save");
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ArchiveWriterTracePdsMixin#1", ignored);}
    }
}
