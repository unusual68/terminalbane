package com.terminalbane.mixin;

import com.terminalbane.core.Suppressor;
import com.terminalbane.core.TimeStall;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【P0-2026-10-30 实机 · 时序删去】**实体 tick 的分发点**。
 *
 * <p>为什么必须挂这里：`EntityTickGateMixin` 注入的是 {@code Entity.tick()}，
 * 但 TNT / 落沙 / 矿车 / 画 等**根本不调 super.tick()**（javap 实测 0 次 invoke）⇒ 注入点进不去；
 * 而 {@code Mob.tick()} 在 super 之后仍会跑 {@code serverAiStep}，取消 {@code LivingEntity.tick}
 * 也挡不住 AI。唯一可靠的位置是服务端逐个分发实体的这个入口。
 *
 * <p>安全：玩家永不冻（ServerPlayer 不走这条 non-passenger 分发），安全/研究档由 FreezeDeny 兜底。
 */
@Mixin(value = ServerLevel.class, remap = false)
public class ServerLevelTickDispatchMixin {

    @Inject(method = "m_8647_(Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$stallDispatch(Entity entity, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ServerLevelTickDispatchMixin#terminalbane$stallDispatch")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ServerLevelTickDispatchMixin#terminalbane$stallDispatch");
        try {
            if (entity == null) {
                return;
            }
            // 【20261223】不再无条件跳过玩家：owner 由 TimeStall.isFrozen 排除；其它玩家是否冻由 swordStallFreezePlayers 决定。
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.ENTITY_TICK,
                    Suppressor.isSuppressed(entity) || TimeStall.isFrozen(entity))) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：冻结判据失败时放行，不影响世界 tick */ com.terminalbane.core.SilentWatch.note("mixin:ServerLevelTickDispatchMixin#1", ignored);}
    }

    /**
     * 【20261223 · 加强时停】骑乘乘客 tick 也要冻结：{@code tickNonPassenger} 只覆盖非乘客实体；
     * 乘客（骑在其它实体上的生物/玩家）由 {@code ServerLevel.tickPassenger(m_8662_)} 单独 tick。
     * 车/乘客任一在时停圈内 ⇒ 取消本次乘客 tick（避免“骑乘状态免疫时停”）。
     */
    @Inject(method = "m_8662_(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$stallPassenger(Entity vehicle, Entity passenger, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ServerLevelTickDispatchMixin#terminalbane$stallPassenger")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ServerLevelTickDispatchMixin#terminalbane$stallPassenger");
        try {
            boolean frozen = (passenger != null && TimeStall.isFrozen(passenger))
                    || (vehicle != null && TimeStall.isFrozen(vehicle));
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.ENTITY_TICK, frozen)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:ServerLevelTickDispatchMixin#passenger", ignored);
        }
    }
}
