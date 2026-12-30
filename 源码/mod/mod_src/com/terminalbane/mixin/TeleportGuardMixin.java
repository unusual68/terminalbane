package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneModRegistry;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 传送守护（第31轮修10 · **通用**）：注入 {@code Entity#setPos(DDD)}（SRG {@code m_6034_}）。
 * <p>
 * 当且仅当：目标是**玩家**、且调用栈来自**第三方**（{@link BaneModRegistry#fromThirdParty}）→ 取消这次传送。
 * 原版 / Forge / 命令 / 传送门 / 我们自己的栈里没有第三方帧 → 一律放行。
 */
@Mixin(value = Entity.class, remap = false)
public class TeleportGuardMixin {

    @Inject(method = "m_6034_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardTeleport(double x, double y, double z, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("TeleportGuardMixin#terminalbane$guardTeleport")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("TeleportGuardMixin#terminalbane$guardTeleport");
        try {
            if (!BaneConfig.teleportGuard) {
                return;
            }
            if (!((Object) this instanceof Player)) {
                return;
            }
            // 【审查 mixin P1-6】原来对"持剑玩家"**无条件放行** —— 恰好放行唯一要保护的对象
            //   （第三方可把持剑者 setPos 拉进虚空）。改为：只有**我方代码**发起的传送才放行。
            if (com.terminalbane.core.BaneGuard.holding((Player) (Object) this)
                    && com.terminalbane.core.SpillGate.thirdPartyCaller() == null) {
                return;
            }
            if (BaneModRegistry.fromThirdParty(com.terminalbane.core.BaneModRegistry.snapshotStack())) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:TeleportGuardMixin#1", ignored);}
    }
}
