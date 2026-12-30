package com.terminalbane.mixin;

import com.terminalbane.core.EntityReadFilter;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.Suppressor;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityLookup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * **实体表插入闸门**（第31轮修50）。
 * <p>
 * 背景：日志里她已经能被我们成功移除（`#remove成功`），但**马上又被塞回来**
 * （同时出现 `Duplicate entity UUID … 外部模组`）——原因是对手不经过
 * {@code ServerLevel.addFreshEntity}（那里我们第38轮就加了闸门），
 * 而是**直接往实体存储结构里插**（她的 mixin 覆盖了 EntitySectionStorage /
 * ClassInstanceMultiMap / PersistentEntitySectionManager 等 18 个原版类）。
 * <p>
 * 做法：在**存储层最底层**的入口 {@link EntityLookup#add} 上再放一道闸门 ——
 * 压制名单 / 生成封印内的实体，**一律不许进入实体表** ⇒ 它就不会出现在 {@code /say @e} 里，
 * 也不会被渲染 / 被 tick。
 * <p>
 * SRG 核对：{@code EntityLookup.m_156814_(Lnet/minecraft/world/level/entity/EntityAccess;)V} = {@code add}（javap+tsrg 双证）。
 * 判据只看"是否在压制名单 / 生成封印内"，真玩家永不拦。
 */
@Mixin(value = EntityLookup.class, remap = false)
public abstract class EntityLookupGuardMixin {
    /** 【第32轮修212】按 UUID 查实体（SRG 名原样，remap=false；拿不到就是 null）。 */
    @Shadow
    public abstract net.minecraft.world.level.entity.EntityAccess m_156819_(java.util.UUID id);

    @Inject(method = "m_156814_(Lnet/minecraft/world/level/entity/EntityAccess;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockAdd(EntityAccess access, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("EntityLookupGuardMixin#terminalbane$blockAdd")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("EntityLookupGuardMixin#terminalbane$blockAdd");
        try {
            if (access instanceof Entity entity
                    && com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.TABLE_LOOKUP, true)) {
                if (com.terminalbane.core.AddGuard.reject(entity)) {
                    ci.cancel();
                    return;
                }
                // 【第32轮修212】重复添加（UUID 已在实体表）：原版只会打一条 “Duplicate entity UUID” 然后原样返回；
                // 对手的“保活循环”每 tick 空转会把日志刷爆（实测单局 1.4 万条）——静默吞掉，不改变任何状态。
                try {
                    com.terminalbane.core.EntityReadFilter.enterBypass();
                    try {
                        if (m_156819_(entity.getUUID()) != null) {
                            ci.cancel();
                        }
                    } finally {
                        com.terminalbane.core.EntityReadFilter.exitBypass();
                    }
                } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityLookupGuardMixin#1", ignored);}
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityLookupGuardMixin#2", ignored);}
    }

    @Inject(method = "m_156812_(I)Lnet/minecraft/world/level/entity/EntityAccess;",
            at = @At("RETURN"), cancellable = true, remap = false)
    private void terminalbane$filterGetId(int id, CallbackInfoReturnable<EntityAccess> cir) {
        if (!MixinGate.allow("EntityLookupGuardMixin#terminalbane$filterGetId")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("EntityLookupGuardMixin#terminalbane$filterGetId");
        try {
            if (cir.getReturnValue() instanceof Entity e && EntityReadFilter.shouldHide(e)) {
                cir.setReturnValue(null);
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:EntityLookupGuardMixin#getId", ignored);
        }
    }

    @Inject(method = "m_156819_(Ljava/util/UUID;)Lnet/minecraft/world/level/entity/EntityAccess;",
            at = @At("RETURN"), cancellable = true, remap = false)
    private void terminalbane$filterGetUuid(java.util.UUID id, CallbackInfoReturnable<EntityAccess> cir) {
        if (!MixinGate.allow("EntityLookupGuardMixin#terminalbane$filterGetUuid")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("EntityLookupGuardMixin#terminalbane$filterGetUuid");
        try {
            if (cir.getReturnValue() instanceof Entity e && EntityReadFilter.shouldHide(e)) {
                cir.setReturnValue(null);
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:EntityLookupGuardMixin#getUuid", ignored);
        }
    }

    @Inject(method = "m_156811_()Ljava/lang/Iterable;",
            at = @At("RETURN"), cancellable = true, remap = false)
    private void terminalbane$filterAll(CallbackInfoReturnable<Iterable> cir) {
        if (!MixinGate.allow("EntityLookupGuardMixin#terminalbane$filterAll")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("EntityLookupGuardMixin#terminalbane$filterAll");
        try {
            Iterable<?> raw = cir.getReturnValue();
            if (raw != null) {
                cir.setReturnValue(EntityReadFilter.filterAllRaw(raw));
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:EntityLookupGuardMixin#getAll", ignored);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @ModifyVariable(method = "m_260822_(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/util/AbortableIterationConsumer;)V",
            at = @At("HEAD"), argsOnly = true, index = 2, remap = false)
    private AbortableIterationConsumer terminalbane$filterTypeTest(AbortableIterationConsumer consumer) {
        if (consumer == null || !MixinGate.allow("EntityLookupGuardMixin#terminalbane$filterTypeTest")) {
            return consumer;
        }
        com.terminalbane.core.AppliedMark.hit("EntityLookupGuardMixin#terminalbane$filterTypeTest");
        try {
            return EntityReadFilter.filterAbortable(consumer);
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:EntityLookupGuardMixin#typeTest", ignored);
            return consumer;
        }
    }
}