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
            // 【修901 诊断】裸靶子到没到客户端：到了就一定会经过这里
            if (access instanceof Entity eDiag901) {
                String nmDiag9 = eDiag901.getName().getString();
                if (nmDiag9 != null && nmDiag9.contains("裸靶子")) {
                    com.terminalbane.core.GuardEvents.reportThrottled("clientReg901:" + eDiag901.getUUID(),
                            "[修901 客户端登记] 收到裸靶：" + nmDiag9 + "｜id=" + eDiag901.getId()
                                    + "｜类=" + eDiag901.getClass().getSimpleName()
                                    + "｜位置=" + eDiag901.blockPosition());
                }
            }
            // 【修942】客户端只收服务端下发的 RemotePlayer —— 绝不能在"插入"这一步拦掉，
            //   否则 AddPlayer 到了、实体却建不出来（裸靶子"收包成功但看不见"的根因之一）。
            // 【修1216】专用服没有 net.minecraft.client.player.RemotePlayer 类，
            //   直接 instanceof 会在解析常量池时 NoClassDefFoundError ⇒ 改走类名继承链判断，
            //   既保留"客户端 RemotePlayer 及其子类放行"的语义，又不让服务端加载客户端类。
            Class<?> kCls = access == null ? null : access.getClass();
            while (kCls != null) {
                if ("net.minecraft.client.player.RemotePlayer".equals(kCls.getName())) {
                    return;
                }
                kCls = kCls.getSuperclass();
            }
            if (access instanceof Entity e
                    && com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.TRANSIENT_ADD, true)) {
                if (com.terminalbane.core.AddGuard.reject(e)) {
                    ci.cancel();
                    Suppressor.logClientRegisterRejected(e);
                }
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:TransientEntityAddGuardMixin#1", ignored);}
    }
}