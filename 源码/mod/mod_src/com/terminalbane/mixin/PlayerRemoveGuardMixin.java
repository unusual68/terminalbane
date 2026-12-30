package com.terminalbane.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修906 · 补1】**移除面闸门**：外部来源想把护体玩家 remove/discard/kill 掉 ⇒ 拒绝。
 *
 * <p>为什么必须有：直杀 API 不经过 {@code hurt}，我们所有伤害闸门都不触发；
 * 以前只有 {@code DirectKillProbe} 事后探测，挡不住。
 *
 * <p>注入点（javap 实锤）：{@code Entity.m_142687_(RemovalReason)} / {@code m_146870_()} discard /
 * {@code m_6074_()} kill。判据在 {@link com.terminalbane.core.DeathGuard}，
 * 内部调用与"正在清假人"永远放行。
 *
 * <h2>【修1115 · 2026-12-07】两处缺口</h2>
 * <ol>
 *   <li><b>客户端本地玩家没闸</b>：{@code DeathGuard.isProtectedPlayer} 第一行
 *       {@code if (!(e instanceof ServerPlayer)) return false} ⇒ {@code LocalPlayer} 直接放行。
 *       12-07 13:57 局：对手把 {@code source_of_annihilation:sile} 塞进客户端背包，
 *       它在 {@code onInventoryTick} 里每 tick 调一次 {@code remove(CHANGED_DIMENSION)} ⇒
 *       客户端 {@code LocalPlayer.removalReason} 被写成 CHANGED_DIMENSION ⇒
 *       {@code ClientLevel} 每 tick 报 "wasn't found in section (destroying)"（2189 条）⇒
 *       {@code 修676 回插} 每 tick 补一次 ⇒ 实体表抖动 + 帧 509ms。
 *       客户端换维度是重建 {@code LocalPlayer}，不走 {@code remove}，所以这里拦 CHANGED_DIMENSION 安全。</li>
 *   <li><b>服务端良性理由被对手当移除手段</b>：{@code HolderWardEntityMixin.wardNoRemove} 明确放行
 *       UNLOADED/CHANGED_DIMENSION（修598 事故：拦了会登出/换维度卡死），但本类不看 reason、
 *       一律走 {@code blockRemoval} ⇒ 两个 mixin 同一方法互相打架，真换维度会被这里 cancel。
 *       现在：UNLOADED_* 直接放行（良性卸载）；CHANGED_DIMENSION 只在**第三方栈**时拦。
 *       判据用 {@code BaneModRegistry.fromThirdParty}（与 KickGuardMixin 同口径）。</li>
 * </ol>
 */
@Mixin(value = Entity.class, remap = false)
public class PlayerRemoveGuardMixin {

    /** 客户端本地玩家（含子类 DeathLocalPlayer）：按类名判，避免 core 包引用 client-only 类。 */
    private static boolean terminalbane$isLocalClientPlayer(Entity e) {
        try {
            String cn = e.getClass().getName();
            return cn.startsWith("net.minecraft.client.") && cn.contains("LocalPlayer");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 客户端本地玩家在护体态 ⇒ 拦（客户端这条链没有 DeathGuard 的 ServerPlayer 判据）。 */
    private static boolean terminalbane$blockClientLocal(Entity self, String where) {
        try {
            if (!terminalbane$isLocalClientPlayer(self)) {
                return false;
            }
            if (!com.terminalbane.core.HolderWard.noRemoveActive(self)) {
                return false;
            }
            com.terminalbane.core.DeathGuard.noteRemovalBlocked(self, where);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 良性理由放行（与 {@code HolderWardEntityMixin.wardNoRemove} 同口径）：
     * <ul>
     *   <li>UNLOADED_*：玩家退出 / 区块卸载的存盘路径。修598 事故：拦住它们 ⇒ 登出流程走不完 ⇒ 被踢；</li>
     *   <li>CHANGED_DIMENSION：原版换维度原样放行；只有**第三方栈**拿它当移除手段时才继续走闸。</li>
     * </ul>
     * 栈判异常时按"原版流程"放行（宁可换维度成功，也不能把玩家卡在维度门里）。
     */
    private static boolean terminalbane$benignReason(Entity self, Entity.RemovalReason reason) {
        try {
            if (!(self instanceof net.minecraft.server.level.ServerPlayer)) {
                return false;
            }
            if (reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                    || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK) {
                return true;
            }
            if (reason != Entity.RemovalReason.CHANGED_DIMENSION) {
                return false;
            }
            return !com.terminalbane.core.BaneModRegistry.fromThirdParty(
                    com.terminalbane.core.BaneModRegistry.snapshotStack());
        } catch (Throwable t) {
            return true;
        }
    }

    @Inject(method = "m_142687_(Lnet/minecraft/world/entity/Entity$RemovalReason;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardRemove(Entity.RemovalReason reason, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("PlayerRemoveGuardMixin#terminalbane$guardRemove")) {
            return;
        }
        Entity self = (Entity) (Object) this;
        if (terminalbane$blockClientLocal(self, "client-remove(" + reason + ")")) {
            ci.cancel();
            return;
        }
        if (terminalbane$benignReason(self, reason)) {
            return;
        }
        if (com.terminalbane.core.DefensePolicy.blockRemoval(self, "remove")) {
            com.terminalbane.core.DeathGuard.noteRemovalBlocked(self, "remove(" + reason + ")");
            ci.cancel();
        }
    }

    @Inject(method = "m_142467_(Lnet/minecraft/world/entity/Entity$RemovalReason;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardSetRemoved(Entity.RemovalReason reason, CallbackInfo ci) {
        // 【修1214】reason==null = 清除移除态（unsetRemoved），必须无条件放行：
        //   重生自愈要靠它把"卡在 removed 态的本地玩家"救回来，拦了就等于自己锁死自己。
        if (reason == null) {
            return;
        }
        if (!com.terminalbane.core.MixinGate.allow("PlayerRemoveGuardMixin#terminalbane$guardSetRemoved")) {
            return;
        }
        Entity self = (Entity) (Object) this;
        if (terminalbane$blockClientLocal(self, "client-setRemoved(" + reason + ")")) {
            ci.cancel();
            return;
        }
        if (terminalbane$benignReason(self, reason)) {
            return;
        }
        if (com.terminalbane.core.DefensePolicy.blockRemoval(self, "setRemoved")) {
            com.terminalbane.core.DeathGuard.noteRemovalBlocked(self, "setRemoved(" + reason + ")");
            ci.cancel();
        }
    }

    @Inject(method = "m_146870_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardDiscard(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("PlayerRemoveGuardMixin#terminalbane$guardDiscard")) {
            return;
        }
        Entity self = (Entity) (Object) this;
        if (terminalbane$blockClientLocal(self, "client-discard()")) {
            ci.cancel();
            return;
        }
        if (com.terminalbane.core.DefensePolicy.blockRemoval(self, "discard")) {
            com.terminalbane.core.DeathGuard.noteRemovalBlocked(self, "discard()");
            ci.cancel();
        }
    }

    @Inject(method = "m_6074_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardKill(CallbackInfo ci) {
        Entity self = (Entity) (Object) this;
        // 【修975】补上运行期闸门（安全模式/研究档下不干预；单项关闭见 MixinIds）
        if (!com.terminalbane.core.MixinGate.allow("PlayerRemoveGuardMixin#terminalbane$guardKill")) {
            return;
        }
        if (terminalbane$blockClientLocal(self, "client-kill()")) {
            ci.cancel();
            return;
        }
        if (com.terminalbane.core.DefensePolicy.blockRemoval(self, "kill")) {
            com.terminalbane.core.DeathGuard.noteRemovalBlocked(self, "kill()");
            ci.cancel();
        }
    }
}
