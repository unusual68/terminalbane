package com.terminalbane.mixin;

import com.terminalbane.client.ClientPickGuard;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修1125】**交互发包闸**：对不可见目标，任何 {@code MultiPlayerGameMode} 交互/攻击都不发包。
 *
 * <p>三个入口（javap 反编译 srg 确认，1.20.1）：
 * <ul>
 *   <li>{@code m_105226_(Player, Entity, InteractionHand)InteractionResult} = {@code interact}（右键点实体）；</li>
 *   <li>{@code m_105230_(Player, Entity, EntityHitResult, InteractionHand)InteractionResult} = {@code interactAt}（右键精确点）；</li>
 *   <li>{@code m_105223_(Player, Entity)void} = {@code attack}（左键）。</li>
 * </ul>
 * 三者最终都发 {@code ServerboundInteractPacket}。目标在客户端已不可见时发这个包，
 * 服务端只会 {@code getEntityOrPart(id)} 查无此人然后静默 return（修1104 探针的日志来源）。
 *
 * <p>为什么有 {@code PickInvisibleGuardMixin} 还要这一层：
 * <ol>
 *   <li>拾取闸依赖 {@code mc.hitResult}，而某些第三方 mod 会绕过 {@code hitResult}
 *       直接调 {@code gameMode.interactAt}（自瞄/连锁交互）；</li>
 *   <li>同一 tick 内"pick 之后、点击之前"实体刚好被摘除 ⇒ 拾取闸来不及；</li>
 *   <li>这里是**唯一**能保证"不发包"的位置，属于最后一道硬闸。</li>
 * </ol>
 *
 * <p>返回值语义：{@code interact/interactAt} 被拦时返回 {@link InteractionResult#PASS}
 * ⇒ 原版继续尝试物品自身的 {@code use}（我们的剑照常进入蓄力），玩家不会感到"右键失灵"；
 * {@code attack} 返回 void，直接 cancel。
 *
 * <p>{@code require = 0}：任一注入点找不到时静默跳过，不影响其余两个。
 */
@Mixin(value = MultiPlayerGameMode.class, remap = false)
public class InteractInvisibleGuardMixin {

    @Inject(method = "m_105226_(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void terminalbane$interact(Player player, Entity target, InteractionHand hand,
                                       CallbackInfoReturnable<InteractionResult> cir) {
        if (!com.terminalbane.core.MixinGate.allow("InteractInvisibleGuardMixin#terminalbane$interact")) {
            return;
        }
        if (blocked(target, "interact")) {
            cir.setReturnValue(InteractionResult.PASS);
        }
    }

    @Inject(method = "m_105230_(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/EntityHitResult;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void terminalbane$interactAt(Player player, Entity target, EntityHitResult hit,
                                         InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
        if (!com.terminalbane.core.MixinGate.allow("InteractInvisibleGuardMixin#terminalbane$interactAt")) {
            return;
        }
        if (blocked(target, "interactAt")) {
            cir.setReturnValue(InteractionResult.PASS);
        }
    }

    @Inject(method = "m_105223_(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void terminalbane$attack(Player player, Entity target, CallbackInfo ci) {
        if (blocked(target, "attack")) {
            ci.cancel();
        }
    }

    /** true = 已拦下（调用方据此取消原方法）。 */
    private static boolean blocked(Entity target, String path) {
        try {
            if (!BaneConfig.pickInvisibleGuard) {
                return false;
            }
            if (!ClientPickGuard.invisible(target)) {
                return false;
            }
            ClientPickGuard.noteInteract(target, ClientPickGuard.reasonOf(target), path);
            return true;
        } catch (Throwable ignored) {
            /* 允许：本闸只做减法，异常时放行原版交互 */
            return false;
        }
    }
}
