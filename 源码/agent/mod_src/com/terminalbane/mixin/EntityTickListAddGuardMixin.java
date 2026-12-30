package com.terminalbane.mixin;

import com.terminalbane.core.Suppressor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * **tick 表插入闸门**（第31轮修50）。
 * <p>
 * 与 {@link EntityLookupGuardMixin} 同一目的：对手会绕过
 * {@code ServerLevel.addFreshEntity} 直接把实体塞回**tick 表**，
 * 于是它又能跑自己的 tick（自我回血 / 自我重新注册）。
 * <p>
 * 这里在 {@code EntityTickList.add} 上拦一道：压制名单 / 生成封印内的实体**不许进 tick 表**。
 * <p>
 * SRG 核对：{@code EntityTickList.m_156908_(Lnet/minecraft/world/entity/Entity;)V} = {@code add}（修20 起就在用，实测有效）。
 */
@Mixin(value = EntityTickList.class, remap = false)
public class EntityTickListAddGuardMixin {

    @Inject(method = "m_156908_(Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockTickAdd(Entity entity, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("EntityTickListAddGuardMixin#terminalbane$blockTickAdd")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("EntityTickListAddGuardMixin#terminalbane$blockTickAdd");
        try {
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.TICKLIST_ADD, com.terminalbane.core.AddGuard.reject(entity))) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityTickListAddGuardMixin#1", ignored);}
    }
}