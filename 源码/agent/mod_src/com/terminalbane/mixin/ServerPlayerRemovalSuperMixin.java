package com.terminalbane.mixin;

import com.terminalbane.core.RemovalContract;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;

/**
 * 【20261226 · 学 某外部实现 的类级删除契约】{@code ServerPlayer} 的**软覆写**移除闸。
 *
 * <p><b>为什么必须用同名方法而不是 @Inject</b>：{@code Entity.setRemoved} 是移除链最终汇合点，
 * 以前所有闸都是 Entity 上的 {@code @Inject(HEAD)}。只要对手（如 某外部实现 的
 * {@code ServerPlayerRemovalSuperMixin}）在 ServerPlayer 上以同名方法软覆写、走自己的 remove 实现，
 * 虚分派就落到 ServerPlayer 的实现，Entity 上的 HEAD 注入**根本不会执行**。本类同样在
 * ServerPlayer 上声明 {@code m_142467_}（AT 已把 Entity 的同名方法去 final），把判据放到
 * 虚分派目标本身：任何调用方、任何注入优先级、任何子类覆写都绕不过。
 *
 * <p><b>实现</b>：全部逻辑委托 {@link RemovalContract#serverPlayerSetRemoved}：
 * 先按现有三道移除闸（EntityRemovedGuard/HolderWard/PlayerRemoveGuard）的语义判定；拦下则 return；
 * 放行则经 {@code SuperCalls.directSetRemoved} 调原版 {@code Entity.setRemoved}（非虚分派、不递归；
 * {@code reason==null} 合法）。判据异常 fail-open 并留痕；正常登出/重生/换维/卸载/停服/死亡流程
 * 全部走放行路径（allowDeathProgress / UNLOADED_* / 非第三方 CHANGED_DIMENSION 等）。
 *
 * <p>本类**不覆写** {@code isRemoved}/{@code getRemovalReason}：读侧仍由现有多道 HEAD 注入与 agent
 * 调用点重定向负责（见 HolderWardEntityMixin#wardIsRemoved）。客户端 LocalPlayer 不在本类范围
 * （仍走 PlayerRemoveGuardMixin）。
 */
// 【20261226】priority=MAX：与高优先级对手的 ServerPlayer 同名软覆写并列时，只有先到者能留下；
//   TB 自身 config priority 仅 2000，若被 某外部实现 等 MAX 优先级 Mixin 抢先合并，本类会被
//   "Method overwrite conflict ... Skipping method" 丢掉（某外部实现 的 ServerPlayerRemovalSuperMixin 正是 MAX）。
//   这里单独把本 mixin 提到 MAX；不抬高全局 config 优先级，避免和普通模组无谓抢序。
@Mixin(value = ServerPlayer.class, priority = Integer.MAX_VALUE, remap = false)
public abstract class ServerPlayerRemovalSuperMixin {

    /** 与 {@code Entity.m_142467_(RemovalReason)} 同名同描述符的软覆写（AT 去 final 后才合法）。 */
    public void m_142467_(Entity.RemovalReason reason) {
        try {
            RemovalContract.serverPlayerSetRemoved((ServerPlayer) (Object) this, reason);
        } catch (Throwable t) {
            // 【保守】新契约自身出任何意外：退回原版流程（不拦），并留痕。
            com.terminalbane.core.SilentWatch.note("mixin:ServerPlayerRemovalSuperMixin#setRemoved", t);
            try {
                if (!RemovalContract.applyOriginalSetRemoved((ServerPlayer) (Object) this, reason,
                        "ServerPlayer.setRemoved/catch")) {
                    com.terminalbane.core.SilentWatch.count("ServerPlayerRemovalSuperMixin.fallbackFail");
                }
            } catch (Throwable t2) {
                com.terminalbane.core.SilentWatch.note("mixin:ServerPlayerRemovalSuperMixin#fallback", t2);
            }
        }
    }
}
