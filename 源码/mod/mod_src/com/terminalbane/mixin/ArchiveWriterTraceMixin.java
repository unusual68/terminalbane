package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【车45EL · 修601】存档层写入者取证（NbtIo 写侧，只取证不拦）。
 */
@Mixin(value = net.minecraft.nbt.NbtIo.class, remap = false)
public class ArchiveWriterTraceMixin {

    @Inject(method = "m_128944_(Lnet/minecraft/nbt/CompoundTag;Ljava/io/File;)V", at = @At("HEAD"), remap = false)
    private static void terminalbane$traceNbt1(net.minecraft.nbt.CompoundTag tag, java.io.File f, CallbackInfo ci) {
        try {
            com.terminalbane.core.AppliedMark.hit("ArchiveWriterTraceMixin#terminalbane$traceNbt1");
            com.terminalbane.core.ArchiveWriterTrace.note("NbtIo.writeCompressed(File)");
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ArchiveWriterTraceMixin#1", ignored);}
    }

    @Inject(method = "m_128947_(Lnet/minecraft/nbt/CompoundTag;Ljava/io/OutputStream;)V", at = @At("HEAD"), remap = false)
    private static void terminalbane$traceNbt2(net.minecraft.nbt.CompoundTag tag, java.io.OutputStream out, CallbackInfo ci) {
        try {
            com.terminalbane.core.AppliedMark.hit("ArchiveWriterTraceMixin#terminalbane$traceNbt2");
            com.terminalbane.core.ArchiveWriterTrace.note("NbtIo.writeCompressed(Stream)");
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ArchiveWriterTraceMixin#2", ignored);}
    }

    @Inject(method = "m_128941_(Lnet/minecraft/nbt/CompoundTag;Ljava/io/DataOutput;)V", at = @At("HEAD"), remap = false)
    private static void terminalbane$traceNbt3(net.minecraft.nbt.CompoundTag tag, java.io.DataOutput out, CallbackInfo ci) {
        try {
            com.terminalbane.core.AppliedMark.hit("ArchiveWriterTraceMixin#terminalbane$traceNbt3");
            com.terminalbane.core.ArchiveWriterTrace.note("NbtIo.write(DataOutput)");
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ArchiveWriterTraceMixin#3", ignored);}
    }

    @Inject(method = "m_128955_(Lnet/minecraft/nbt/CompoundTag;Ljava/io/File;)V", at = @At("HEAD"), remap = false)
    private static void terminalbane$traceNbt4(net.minecraft.nbt.CompoundTag tag, java.io.File f, CallbackInfo ci) {
        try {
            com.terminalbane.core.AppliedMark.hit("ArchiveWriterTraceMixin#terminalbane$traceNbt4");
            com.terminalbane.core.ArchiveWriterTrace.note("NbtIo.write(File)");
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ArchiveWriterTraceMixin#4", ignored);}
    }
}
