package com.terminalbane.mixin;

import com.terminalbane.core.EntityReadFilter;
import com.terminalbane.core.MixinGate;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.level.entity.EntitySectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * 【20261222 · 建议 7.2】空间分区读面过滤。
 *
 * <p>{@code LevelEntityGetterAdapter} 的 AABB 查询直接调用 {@code EntitySectionStorage}，
 * 不经过 {@code EntityLookup}；对手也可以直接拿 sectionStorage 做范围查询。
 * 这里只包一层 consumer：已抹除/中和目标对第三方枚举不可见，TB 自己（栈识别）仍能看见残影。
 * 不改存储、不改遍历顺序、不删条目。</p>
 */
@Mixin(value = EntitySectionStorage.class, remap = false)
public class EntitySectionStorageFilterMixin {

    @SuppressWarnings({"rawtypes", "unchecked"})
    @ModifyVariable(method = "m_261111_(Lnet/minecraft/world/phys/AABB;Lnet/minecraft/util/AbortableIterationConsumer;)V",
            at = @At("HEAD"), argsOnly = true, index = 2, remap = false)
    private AbortableIterationConsumer terminalbane$filterAabb(AbortableIterationConsumer consumer) {
        if (consumer == null || !MixinGate.allow("EntitySectionStorageFilterMixin#terminalbane$filterAabb")) {
            return consumer;
        }
        com.terminalbane.core.AppliedMark.hit("EntitySectionStorageFilterMixin#terminalbane$filterAabb");
        try {
            return EntityReadFilter.filterAbortable(consumer);
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:EntitySectionStorageFilterMixin#aabb", ignored);
            return consumer;
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @ModifyVariable(method = "m_261191_(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/util/AbortableIterationConsumer;)V",
            at = @At("HEAD"), argsOnly = true, index = 3, remap = false)
    private AbortableIterationConsumer terminalbane$filterAabbType(AbortableIterationConsumer consumer) {
        if (consumer == null || !MixinGate.allow("EntitySectionStorageFilterMixin#terminalbane$filterAabbType")) {
            return consumer;
        }
        com.terminalbane.core.AppliedMark.hit("EntitySectionStorageFilterMixin#terminalbane$filterAabbType");
        try {
            return EntityReadFilter.filterAbortable(consumer);
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:EntitySectionStorageFilterMixin#aabbType", ignored);
            return consumer;
        }
    }
}
