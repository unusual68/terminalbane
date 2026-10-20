package com.terminalbane.mixin;

import com.terminalbane.core.Suppressor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【第32轮修235】**客户端“登记”闸门（修正版）** —— 治“服务端已没了，客户端渲染还在”。
 *
 * <p>修228 曾经瞄了 {@code ClientLevel.m_183599_(Entity)Z}，**瞄错了**：javap 实测那是个
 * <b>只读的距离/可见性判断</b>（拿实体 ChunkPos 与玩家 ChunkPos 比较后 ireturn），
 * 跟“登记实体”毫无关系 ⇒ 所以日志里从来没有出现过 {@code 已拒绝生成（客户端加入 · …）}。
 *
 * <p>真正的登记链（javap 实测）：
 * <pre>
 *   ClientLevel.m_104627_(int, Entity)     ← 客户端收到实体包时的入口
 *     → m_104739_(int, Entity)
 *        → m_171642_(id, DISCARDED)                       （先摘掉同 network id 的旧实体）
 *        → f_171631_.m_157653_(entity)                    ★ TransientEntitySectionManager.addEntity
 * </pre>
 *
 * <p>本 Mixin 就挂在这个**唯一的登记收口**上：命中压制名单（含“类型清场/连坐”）的实体
 * ⇒ {@code cancel()} ⇒ 客户端**根本不会把它登记进世界**，渲染自然也就不会出现。
 *
 * <p>判据：与所有其它闸门同一套 {@link Suppressor#shouldReject(Entity)}（结构性、零 mod 名单；
 * 真玩家与自家实体内部已排除）。SRG 名不对时注入静默失效（mixins.json 里 {@code defaultRequire=0}），不会崩。
 */
@Mixin(value = net.minecraft.world.level.entity.TransientEntitySectionManager.class, remap = false)
public class TransientEntityAddGuardMixin {

    /** {@code m_157653_(T)}：客户端世界的实体登记入口（泛型擦除后形参为 {@code EntityAccess}）。 */
    @Inject(method = "m_157653_(Lnet/minecraft/world/level/entity/EntityAccess;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$denyClientRegister(EntityAccess access, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("TransientEntityAddGuardMixin#terminalbane$denyClientRegister");
        try {
            if (access instanceof Entity e
                    && com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.TRANSIENT_ADD, true)) {
                if (Suppressor.shouldReject(e, "客户端登记")) {
                    ci.cancel();
                    Suppressor.logClientRegisterRejected(e);
                }
            }
        } catch (Throwable ignored) {
        }
    }
}