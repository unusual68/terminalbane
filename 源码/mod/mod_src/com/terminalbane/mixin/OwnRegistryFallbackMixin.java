package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.RegistrySelfHeal;
import com.terminalbane.core.SilentWatch;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * 注册表查询回退（MappedRegistry 层）。
 *
 * <p>仅当查询的注册表对象、对象/键/数字 ID 精确指向我方自有注册项（全部
 * {@code terminalbane} 命名空间的物品/实体类型）时，返回 {@link RegistrySelfHeal} 捕获的自有对象；
 * 其他条目一律不干预（返回 null 让原方法继续）。是否启用由
 * {@link com.terminalbane.core.BaneConfig#registryQueryFallback} 控制，关闭时 fallback* 返回未命中，
 * 本 Mixin 不改变任何查询结果。与 {@link RegistrySelfHeal} 的周期回写配合，覆盖"条目刚被移除、
 * 下一拍回写尚未执行"的窗口。
 * 目标为原版/Forge 注册表类，不涉及任何第三方实现；remap=false + SRG 名，版本不符时
 * require=0 静默跳过，由自愈周期继续兜底。
 */
@Mixin(value = MappedRegistry.class, priority = 12000, remap = false)
public class OwnRegistryFallbackMixin {

    private static final String GATE = "OwnRegistryFallbackMixin#fallback";

    @Inject(method = "m_7981_(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getKey(Object value, CallbackInfoReturnable<ResourceLocation> cir) {
        if (!MixinGate.allow("OwnRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            ResourceLocation r = RegistrySelfHeal.fallbackKey((Object) this, value);
            if (r != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(r);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:OwnRegistryFallbackMixin#getKey", t);
        }
    }

    @Inject(method = "m_7745_(Lnet/minecraft/resources/ResourceLocation;)Ljava/lang/Object;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$get(ResourceLocation id, CallbackInfoReturnable<Object> cir) {
        if (!MixinGate.allow("OwnRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Object v = RegistrySelfHeal.fallbackValue((Object) this, id);
            if (v != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(v);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:OwnRegistryFallbackMixin#get", t);
        }
    }

    @Inject(method = "m_7447_(Ljava/lang/Object;)I",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getId(Object value, CallbackInfoReturnable<Integer> cir) {
        if (!MixinGate.allow("OwnRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            int id = RegistrySelfHeal.fallbackId((Object) this, value);
            if (id >= 0) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(id);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:OwnRegistryFallbackMixin#getId", t);
        }
    }

    @Inject(method = "m_7854_(Ljava/lang/Object;)Ljava/util/Optional;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getResourceKey(Object value, CallbackInfoReturnable<Optional<ResourceKey<?>>> cir) {
        if (!MixinGate.allow("OwnRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Optional<ResourceKey<?>> key = RegistrySelfHeal.fallbackResourceKey((Object) this, value);
            if (key != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(key);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:OwnRegistryFallbackMixin#getResourceKey", t);
        }
    }

    @Inject(method = "m_203636_(Lnet/minecraft/resources/ResourceKey;)Ljava/util/Optional;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getHolderByKey(ResourceKey<?> key, CallbackInfoReturnable<Optional<Holder.Reference<?>>> cir) {
        if (!MixinGate.allow("OwnRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Optional<Holder.Reference<?>> holder = RegistrySelfHeal.fallbackHolder((Object) this, key);
            if (holder != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(holder);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:OwnRegistryFallbackMixin#getHolderByKey", t);
        }
    }

    @Inject(method = "m_203300_(I)Ljava/util/Optional;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$getHolderById(int id, CallbackInfoReturnable<Optional<Holder.Reference<?>>> cir) {
        if (!MixinGate.allow("OwnRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Optional<Holder.Reference<?>> holder = RegistrySelfHeal.fallbackHolderById((Object) this, id);
            if (holder != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(holder);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:OwnRegistryFallbackMixin#getHolderById", t);
        }
    }

    @Inject(method = "m_7804_(Lnet/minecraft/resources/ResourceLocation;)Z",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$containsKey(ResourceLocation id, CallbackInfoReturnable<Boolean> cir) {
        if (!MixinGate.allow("OwnRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Boolean hit = RegistrySelfHeal.fallbackContainsKey((Object) this, id);
            if (Boolean.TRUE.equals(hit)) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(hit);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:OwnRegistryFallbackMixin#containsKey", t);
        }
    }

    @Inject(method = "m_7942_(I)Ljava/lang/Object;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$byId(int id, CallbackInfoReturnable<Object> cir) {
        if (!MixinGate.allow("OwnRegistryFallbackMixin#fallback")) {
            return;
        }
        try {
            Object v = RegistrySelfHeal.fallbackById((Object) this, id);
            if (v != null) {
                AppliedMark.hit(GATE);
                cir.setReturnValue(v);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:OwnRegistryFallbackMixin#byId", t);
        }
    }
}
