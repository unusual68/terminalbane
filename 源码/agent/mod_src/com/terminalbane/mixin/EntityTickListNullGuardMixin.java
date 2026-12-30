package com.terminalbane.mixin;
import com.terminalbane.core.StoragePurger;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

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

    /**
     * 【修720】**实体 tick 内二次遍历保护**。
     *
     * <p>事故现场（crash-2026-11-15_14.20.23-server.txt）：
     * <pre>
     * UnsupportedOperationException: Only one concurrent iteration supported
     *   at EntityTickList.m_156910_(EntityTickList.java:47)          ← 内层 forEach
     *   at IlllIllllII...lIIllIIlIII (全知之刃 6.4.9)                 ← 实体 tick 内又遍历实体表
     *   at LivingEntity.m_8119_ / Mob.m_8119_ / AnnihilationBeast.m_8119_
     * </pre>
     * 原版 {@code EntityTickList} 明确禁止嵌套遍历（第二次进入直接抛异常 ⇒ 崩服）。
     * 这里在“已经在遍历中”时取消内层遍历：外层语义完全不变，把“对手二次遍历导致崩服”
     * 降级成“对手那一步不生效”。判据只认“遍历深度”，不针对任何 mod。
     */
    @Inject(method = "m_156910_(Ljava/util/function/Consumer;)V", at = @At("HEAD"),
            cancellable = true, remap = false)
    private void terminalbane$noNestedIteration(Consumer<Entity> consumer, CallbackInfo ci) {
        // 【修720】行为型 handler 必须有运行期闸门（selfcheck ①i 硬性要求：切 safeMode/labMode 时也要停手）
        if (!com.terminalbane.core.MixinGate.allow(
                "EntityTickListNullGuardMixin#terminalbane$noNestedIteration")) {
            return;
        }
        try {
            com.terminalbane.core.AppliedMark.hit(
                    "EntityTickListNullGuardMixin#terminalbane$noNestedIteration");
            int[] depth = StoragePurger.TICK_TRAVERSAL.get();
            if (depth[0] > 0) {
                StoragePurger.NESTED_TICK_SKIP.incrementAndGet();
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：判据异常时放行（保原版语义） */ com.terminalbane.core.SilentWatch.note("mixin:EntityTickListNullGuardMixin#1", ignored);}
    }

    @ModifyVariable(method = "m_156910_(Ljava/util/function/Consumer;)V",
            at = @At("HEAD"), argsOnly = true, remap = false)
    private Consumer<Entity> terminalbane$skipNulls(Consumer<Entity> consumer) {
        com.terminalbane.core.AppliedMark.hit("EntityTickListNullGuardMixin#terminalbane$skipNulls");
        if (consumer == null) {
            return null;
        }
        return entity -> {
            if (entity != null && !com.terminalbane.core.EntityReadFilter.shouldHide(entity)) {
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