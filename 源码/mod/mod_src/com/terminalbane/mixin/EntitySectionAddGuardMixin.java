package com.terminalbane.mixin;

import com.terminalbane.core.Suppressor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * **空间分区插入闸门**（第31轮修56）。
 * <p>
 * 背景（日志实证）：修55 把对手的整套 mixin（含 {@code EntityLookup#preventRemove}、
 * {@code EntitySectionStorage#preventRemove}、{@code preventAddEntity} …）**全部封印成 no-op** 之后，
 * 她**仍然**被塞回世界；而我们的两道既有闸门
 * （{@code EntityLookup.add} / {@code EntityTickList.add}）命中数 = **0** ⇒
 * 说明她走的既不是实体表、也不是 tick 表，而是**空间分区**这条插入路径。
 * <p>
 * 做法：在 {@link EntitySection#add} 上再放一道闸门 —— 压制名单 / 生成封印内的实体**一律拒收**。
 * <p>
 * SRG 核对：{@code EntitySection.m_188346_(Lnet/minecraft/world/level/entity/EntityAccess;)V} = {@code add}
 * （tsrg + javap 双证）。判据只看"是否在压制名单 / 生成封印内"，真玩家永不拦。
 */
@Mixin(value = EntitySection.class, remap = false)
public class EntitySectionAddGuardMixin {
    @Inject(method = "m_188346_(Lnet/minecraft/world/level/entity/EntityAccess;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockSectionAdd(EntityAccess access, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("EntitySectionAddGuardMixin#terminalbane$blockSectionAdd")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("EntitySectionAddGuardMixin#terminalbane$blockSectionAdd");
        try {
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.SECTION_ADD, access instanceof Entity entity && com.terminalbane.core.AddGuard.reject(entity))) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntitySectionAddGuardMixin#1", ignored);}
    }
}
