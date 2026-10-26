package com.terminalbane.mixin;

import com.terminalbane.core.Suppressor;
import com.terminalbane.core.TimeStall;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * **压制中的实体不许跑自己的 tick**（第31轮修39）。
 * <p>
 * 为什么需要：目标"打不死"的本质是**它自己的代码在保护它**（自我回血 / 重新注册）。
 * 把它的 {@code tick()} 直接短路，它的自愈逻辑就永远不执行 —— 这是最通用的一级：
 * 不认名字、不认 mod、不认类型名单，只看"它是否落在压制名单 / 生成封印内"。
 * <p>
 * 【第32轮修114】再叠加「蓄力时序删去」：持剑按住右键期间，周围非玩家实体也走这里短路
 * （{@link TimeStall#isFrozen(Entity)}）——即"按住右键 → 停各种东西（包括代码）"。
 * <p>
 * SRG 核对：{@code Entity.m_8119_()V} = {@code tick()}（javap 实测）。
 * 真玩家永不误伤：两处判定都显式排除真玩家。
 */
@Mixin(value = Entity.class, remap = false)
public class EntityTickGateMixin {

    @Inject(method = "m_8119_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeTick(CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("EntityTickGateMixin#terminalbane$freezeTick");
        try {
            // 【CR88m】先做两张表的空集短路：没有压制目标、也不在时序删去时，
            //   不取 UUID、不做类型名匹配、不走 sealHit。
            if (!Suppressor.any() && !TimeStall.any()) {
                return;
            }
            Entity self = (Entity) (Object) this;
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.ENTITY_TICK, Suppressor.isSuppressed(self) || TimeStall.isFrozen(self))) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}