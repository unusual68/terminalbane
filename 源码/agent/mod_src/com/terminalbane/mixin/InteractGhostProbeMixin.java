package com.terminalbane.mixin;

import com.terminalbane.core.MixinGate;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修1104 · 幽灵实锤探针】**服务端收到攻击/交互包、却按 entityId 查无此实体**的那一瞬间。
 *
 * <p>用户实感：「屏幕上有生物（有渲染、有碰撞箱、准心能选中变红），我方剑打不中，
 * {@code /say @e} 和 forge 实体列表也都搜不到它」。
 *
 * <p>服务端链路（javap SRG jar 反编译铁证，1.20.1）：
 * {@code ServerGamePacketListenerImpl.m_6946_}（handleInteract）第 20-25 字节调用
 * {@code packet.m_179603_(level)}（getTarget —— 按 entityId 查实体表），
 * 随后 {@code ifnull 102} —— **查无此实体时直接 return，零日志、零反馈**。
 * 客户端那边副本还在（对手假包/我方绕过移除路径的残留）⇒ 客户端 raytrace 照样选中它 ⇒
 * 玩家一剑一剑挥过去，每一剑都被服务端静默丢弃 —— 这就是"看得见、打不中、还无声无息"的完整闭环。
 *
 * <p>本探针不动原版任何行为（不 cancel、不改返回值，仍是观测类）：
 * 仅当返回值为 null 且 entityId &gt; 0 时，向全部在线真玩家广播一条
 * {@link com.terminalbane.net.GhostMissPacket}；客户端收到后按 id 找本地副本，
 * 命中即整摘（渲染+判定箱一起下线，{@code ClientGhostDrop.drop}）。
 * 谁打了幽灵，谁的幽灵就地消失 —— 不用再等扫描名单命中。
 *
 * <p>SRG 核对（javap + output.tsrg 双证）：
 * <ul>
 *   <li>{@code m_179603_(Lnet/minecraft/server/level/ServerLevel;)Lnet/minecraft/world/entity/Entity;}
 *       = {@code getTarget}（全 jar 仅 handleInteract 一处调用 ⇒ 语义干净）；</li>
 *   <li>{@code f_134030_} = {@code entityId} 私有字段。</li>
 * </ul>
 */
@Mixin(value = ServerboundInteractPacket.class, remap = false)
public class InteractGhostProbeMixin {

    /** 【修1104】@Shadow 拿私有 entityId：mixin 编译期即绑定，无需反射。 */
    @Shadow
    private int f_134030_;

    @Inject(method = "m_179603_(Lnet/minecraft/server/level/ServerLevel;)Lnet/minecraft/world/entity/Entity;",
            at = @At("RETURN"), cancellable = false, remap = false)
    private void terminalbane$ghostMissProbe(net.minecraft.server.level.ServerLevel level,
                                             CallbackInfoReturnable<net.minecraft.world.entity.Entity> cir) {
        if (!MixinGate.allow("InteractGhostProbeMixin#ghostMissProbe")) {
            return;
        }
        try {
            if (cir.getReturnValue() != null) {
                return; // 服务端有这个实体：正常路径，不做任何事
            }
            int eid = this.f_134030_;
            if (eid <= 0) {
                return;
            }
            com.terminalbane.net.GhostNet.broadcastGhostMiss(eid);
        } catch (Throwable ignored) { /* 允许：探针失败绝不能影响攻击/交互主链路 */ com.terminalbane.core.SilentWatch.note("mixin:InteractGhostProbeMixin#1", ignored);}
    }
}
