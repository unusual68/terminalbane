package com.terminalbane.mixin;

import com.terminalbane.core.HolderWard;
import com.terminalbane.core.PlayerWardPolicy;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修667 · 2026-11-08】**UUID 换绑闸**：护体目标的 UUID 一旦被第三方改写，后面所有判据都会"看不见"它。
 *
 * <p>2026-11-08 00:43 局反编译实证（外部模组 2.6 {@code 第三方工具.killPlayer}）：
 * 处置玩家时依次做 {@code setHealth(0)}、直写 {@code deathTime=20}、{@code onRemovedFromWorld()}、
 * {@code ClassUtils.replaceClass(entity, DeathServerPlayer.class)}，最后还
 * <b>{@code entity.m_20084_(UUID.randomUUID())}</b>（= {@code Entity.setUUID}）。
 *
 * <p>为什么必须单独拦这一条：{@code setUUID} 一执行，玩家名单（按 UUID）、生命周期会话、剑契、持剑缓存、
 * 我方各类 uuid 级弱引用表**全部对不上** ⇒ 之后每次读 {@code HolderWard.deathActive} / {@code protectedNow}
 * 都判 false，表现就是"带着剑照样死"（本局 00:43:09 之后的三次死亡即此形状）。
 *
 * <p>口径：**只拦"改成不同 UUID"**（老 UUID 已经拿不到，无法还原；能做的就是不让它发生）。
 * 我方自己的移除流程（{@code FakeHolderSpawner.removing()}）、真实死亡流程
 * （{@code allowDeathProgress}）、以及新实体的正常初始化（原 UUID 为 null）一律放行。
 */
@Mixin(value = Entity.class, remap = false)
public class WardUuidGuardMixin {

    @Inject(method = "m_20084_(Ljava/util/UUID;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardUuid(java.util.UUID next, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("WardUuidGuardMixin#terminalbane$wardUuid");
        if (!com.terminalbane.core.MixinGate.allow("WardUuidGuardMixin#terminalbane$wardUuid")) {
            return;
        }
        try {
            Entity self = (Entity) (Object) this;
            java.util.UUID cur = self.getUUID();
            boolean warded = HolderWard.deathActive(self) || HolderWard.noRemoveActive(self);
            if (!PlayerWardPolicy.rejectUuidChange(warded, java.util.Objects.equals(cur, next))) {
                return;
            }
            ci.cancel();
            HolderWard.noteBlocked();
            com.terminalbane.core.GuardEvents.reportThrottled("warduuid:" + System.identityHashCode(self),
                    "持剑神躯：已拦下一次换 UUID（" + cur + " → " + next
                            + "；换掉之后名单/会话/剑契全部对不上）");
        } catch (Throwable ignored) { /* 允许：判据异常时放行原版语义 */ com.terminalbane.core.SilentWatch.note("mixin:WardUuidGuardMixin#1", ignored);}
    }
}
