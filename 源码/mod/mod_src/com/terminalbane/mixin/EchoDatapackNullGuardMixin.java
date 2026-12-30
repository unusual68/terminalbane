package com.terminalbane.mixin;

import net.minecraft.resources.ResourceKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【20261223 · 回响物语对等 / datapackNullKeyGuard】数据包注册空 key 守卫（默认关，{@link com.terminalbane.core.BaneConfig#echoDatapackNullGuard}）。
 *
 * <p>第三方模组在 {@code DataPackRegistryEvent.NewRegistry} 里传入 null 的 {@code ResourceKey} / {@code Codec}
 * 时，Forge 的注册表构建会抛 NPE 把整局拉崩；开此开关后直接取消该次注册（只跳过这一条坏注册，不影响其它注册）。
 * 实现参照回响物的 {@code datapackNullKeyGuard}，但用 Mixin 在事件对象层拦截（不改 Forge 字节码）。
 */
@Mixin(value = net.minecraftforge.registries.DataPackRegistryEvent.NewRegistry.class, remap = false)
public class EchoDatapackNullGuardMixin {

    @Inject(method = "dataPackRegistry(Lnet/minecraft/resources/ResourceKey;Lcom/mojang/serialization/Codec;)V",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$guardNullKey1(ResourceKey<?> key, com.mojang.serialization.Codec<?> codec, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("EchoDatapackNullGuardMixin#terminalbane$guardNullKey1")) {
            return;
        }
        if (guard("EchoDatapackNullGuardMixin#terminalbane$guardNullKey1", key, codec, "2")) {
            ci.cancel();
        }
    }

    @Inject(method = "dataPackRegistry(Lnet/minecraft/resources/ResourceKey;Lcom/mojang/serialization/Codec;Lcom/mojang/serialization/Codec;)V",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$guardNullKey2(ResourceKey<?> key, com.mojang.serialization.Codec<?> codec,
                                            com.mojang.serialization.Codec<?> networkCodec, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("EchoDatapackNullGuardMixin#terminalbane$guardNullKey2")) {
            return;
        }
        if (guard("EchoDatapackNullGuardMixin#terminalbane$guardNullKey2", key, codec != null ? codec : networkCodec, "3")) {
            ci.cancel();
        }
    }

    private static boolean guard(String handlerId, ResourceKey<?> key, com.mojang.serialization.Codec<?> codec, String which) {
        try {
            if (!com.terminalbane.core.BaneConfig.echoDatapackNullGuard) {
                return false;
            }
            com.terminalbane.core.AppliedMark.hit(handlerId);
            if (key == null || codec == null) {
                com.terminalbane.core.GuardEvents.reportThrottled("echoDatapackNullGuard:" + which,
                        "[回响·datapack 空key守卫] 已跳过第三方空 key 注册（重载=" + which + "参；key="
                                + (key == null ? "null" : key.location()) + "）");
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
