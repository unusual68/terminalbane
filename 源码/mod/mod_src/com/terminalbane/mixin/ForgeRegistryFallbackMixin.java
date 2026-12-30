package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.RegistrySelfHeal;
import com.terminalbane.core.SilentWatch;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * 注册表查询回退（ForgeRegistry 层）。
 *
 * <p>Forge 1.20.1 的 {@code BuiltInRegistries.ITEM} 等注册表由 NamespacedWrapper 持有并委托到
 * ForgeRegistry，物品栈/命令/模型解析都走这里。仅按"同一实例 / 同 id / 同 key"回退到我方自有
 * 注册项（全部 {@code terminalbane} 命名空间的物品/实体类型）；其余查询返回 null，原方法继续执行。
 * 是否启用由 {@link com.terminalbane.core.BaneConfig#registryQueryFallback} 控制，关闭时 fallback*
 * 返回未命中，本 Mixin 不改变任何查询结果。方法名与描述符为 Forge 公共/稳定名（remap=false）；
 * 版本漂移时 require=0 跳过，不会拖垮启动。
 */
@Mixin(value = ForgeRegistry.class, priority = 12000, remap = false)
public class ForgeRegistryFallbackMixin {

    private static final String GATE = "ForgeRegistryFallbackMixin#fallback";

    // 解冻期间 Forge.add 用 getRaw 判断是否已登记，不能提前返回旧快照。
    @org.spongepowered.asm.mixin.Unique
    private boolean terminalbane$registryLocked() {
        return ((ForgeRegistry<?>) (Object) this).isLocked();
    }

    @Inject(method = "getRaw(Lnet/minecraft/resources/ResourceLocation;)Ljava/lang/Object;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getRaw(ResourceLocation id, CallbackInfoReturnable<Object> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Object v = RegistrySelfHeal.fallbackForgeRaw((Object) this, id);
            if (v != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(v);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getRaw", t);
        }
    }

    @Inject(method = "getValue(Lnet/minecraft/resources/ResourceLocation;)Ljava/lang/Object;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getValueByName(ResourceLocation id, CallbackInfoReturnable<Object> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Object v = RegistrySelfHeal.fallbackForgeRaw((Object) this, id);
            if (v != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(v);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getValueByName", t);
        }
    }

    @Inject(method = "getKey(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getKey(Object value, CallbackInfoReturnable<ResourceLocation> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            ResourceLocation id = RegistrySelfHeal.fallbackForgeKey((Object) this, value);
            if (id != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(id);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getKey", t);
        }
    }

    @Inject(method = "getResourceKey(Ljava/lang/Object;)Ljava/util/Optional;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getResourceKey(Object value, CallbackInfoReturnable<Optional<ResourceKey<?>>> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Optional<ResourceKey<?>> key = RegistrySelfHeal.fallbackForgeResourceKey((Object) this, value);
            if (key != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(key);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getResourceKey", t);
        }
    }

    @Inject(method = "containsKey(Lnet/minecraft/resources/ResourceLocation;)Z",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$containsKey(ResourceLocation id, CallbackInfoReturnable<Boolean> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Boolean hit = RegistrySelfHeal.fallbackForgeContains((Object) this, id);
            if (Boolean.TRUE.equals(hit)) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(hit);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#containsKey", t);
        }
    }

    @Inject(method = "getID(Ljava/lang/Object;)I",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getId(Object value, CallbackInfoReturnable<Integer> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            int id = RegistrySelfHeal.fallbackForgeId((Object) this, value);
            if (id >= 0) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(id);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getId", t);
        }
    }

    @Inject(method = "getID(Lnet/minecraft/resources/ResourceLocation;)I",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getIdByName(ResourceLocation id, CallbackInfoReturnable<Integer> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            int num = RegistrySelfHeal.fallbackForgeIdByName((Object) this, id);
            if (num >= 0) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(num);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getIdByName", t);
        }
    }

    @Inject(method = "getValue(I)Ljava/lang/Object;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getValueById(int id, CallbackInfoReturnable<Object> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Object v = RegistrySelfHeal.fallbackForgeValueById((Object) this, id);
            if (v != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(v);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getValueById", t);
        }
    }

    @Inject(method = "getKey(I)Lnet/minecraft/resources/ResourceKey;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getKeyById(int id, CallbackInfoReturnable<ResourceKey<?>> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            ResourceKey<?> key = RegistrySelfHeal.fallbackForgeKeyById((Object) this, id);
            if (key != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(key);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getKeyById", t);
        }
    }

    @Inject(method = "getDelegate(Ljava/lang/Object;)Ljava/util/Optional;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getDelegate(Object value, CallbackInfoReturnable<Optional<Holder.Reference<?>>> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Optional<Holder.Reference<?>> holder = RegistrySelfHeal.fallbackForgeDelegate((Object) this, value);
            if (holder != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(holder);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getDelegate", t);
        }
    }

    @Inject(method = "getDelegateOrThrow(Ljava/lang/Object;)Lnet/minecraft/core/Holder$Reference;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getDelegateOrThrow(Object value, CallbackInfoReturnable<Holder.Reference<?>> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Holder.Reference<?> holder = RegistrySelfHeal.fallbackForgeDelegateOrThrow((Object) this, value);
            if (holder != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(holder);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getDelegateOrThrow", t);
        }
    }

    @Inject(method = "getDelegate(Lnet/minecraft/resources/ResourceLocation;)Ljava/util/Optional;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getDelegateByName(ResourceLocation id, CallbackInfoReturnable<Optional<Holder.Reference<?>>> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Optional<Holder.Reference<?>> holder = RegistrySelfHeal.fallbackForgeDelegateByName((Object) this, id);
            if (holder != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(holder);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getDelegateByName", t);
        }
    }

    @Inject(method = "getDelegateOrThrow(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/core/Holder$Reference;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getDelegateOrThrowByName(ResourceLocation id, CallbackInfoReturnable<Holder.Reference<?>> cir) {
        if (!terminalbane$registryLocked() || !MixinGate.allow("ForgeRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Holder.Reference<?> holder = RegistrySelfHeal.fallbackForgeDelegateOrThrowByName((Object) this, id);
            if (holder != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(holder);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ForgeRegistryFallbackMixin#getDelegateOrThrowByName", t);
        }
    }
}
