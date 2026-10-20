package com.terminalbane.mixin;
import com.terminalbane.core.StoragePurger;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.function.Consumer;

/**
 * **实体 tick 循环的空指针护栏**（第31轮修41）。
 * <p>
 * 事故现场（crash-2026-09-19_12.56.15-client.txt）：
 * <pre>
 * NullPointerException: Cannot invoke "Entity.m_213877_()" because "p_194183_" is null
 *   at ClientLevel.m_194182_(ClientLevel.java:255)          ← 被喂了 null 实体
 *   at EntityTickList.m_156910_(EntityTickList.java:54)      ← tick 循环的 forEach
 * </pre>
 * 也就是说：**某个第三方 mixin 往实体 tick 循环里塞了 null**，原版拿到 null 直接 NPE 崩客户端。
 * <p>
 * 这个护栏只做一件事：给 {@code forEach} 的 {@link Consumer} 包一层 —— **null 实体直接跳过**，
 * 游戏不崩；正常实体行为完全不变。判据只看"是不是 null"，不针对任何 mod。
 * <p>
 * SRG 核对：{@code EntityTickList.m_156910_(Ljava/util/function/Consumer;)V}（javap 实测）。
 */
@Mixin(value = EntityTickList.class, remap = false)
public class EntityTickListNullGuardMixin {

    @ModifyVariable(method = "m_156910_(Ljava/util/function/Consumer;)V",
            at = @At("HEAD"), argsOnly = true, remap = false)
    private Consumer<Entity> terminalbane$skipNulls(Consumer<Entity> consumer) {
        com.terminalbane.core.AppliedMark.hit("EntityTickListNullGuardMixin#terminalbane$skipNulls");
        if (consumer == null) {
            return null;
        }
        return entity -> {
            if (entity != null) {
                // 【第32轮修239】遍历中标记：tick 遍历期间 StoragePurger 的容器手术一律延迟到遍历外执行，
                // 防"边遍历边改容器" → ConcurrentModificationException（crash-2026-09-22_13.50.51 教训）。
                int[] depth = StoragePurger.TICK_TRAVERSAL.get();
                depth[0]++;
                try {
                    consumer.accept(entity);
                } finally {
                    depth[0]--;
                }
            }
        };
    }
}