package com.terminalbane.mixin;

import com.terminalbane.core.RemoveGuard;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【第32轮修284 缺口⑦】存在抹除**汇合点**守卫。
 * <p>
 * 逆向实锤（外部模组 removeOnServer 字节码）：第三方绕过死亡事件、先直抠
 * {@code EntityLookup}/{@code SectionStorage} 的 fastutil map（不触发段回调 Callback.onRemove），
 * <b>最后仍会调 {@code Entity.setRemoved(DISCARDED)}</b>（SRG {@code m_142467_}，对手字节码 #558 实锤）
 * 置移除态——这是「存在抹除」所有路径的最终汇合点。
 * <p>
 * HEAD 拦截条件 = {@code reason==DISCARDED} + 我方目标（{@link RemoveGuard}：我方玩家 /
 * 剑掉落物 / com.terminalbane.* 实体）+ 第三方栈 + true 开 ⇒ 实体不进移除态。
 * 与段回调守卫（SectionRemoveGuard*，修156）纵深互补：map 直抠不触发 Callback，但必走到 setRemoved。
 * <p>
 * 只拦 DISCARDED（实锤手法）：正常死亡 KILLED / 区块卸载 UNLOADED / 池化 REMOVED_TO_POOL 不受影响；
 * 我方客户端幽灵清扫（EntityPurge 自己调 setRemoved）是我方栈 ⇒ RemoveGuard 放行，不误拦。
 * <p>defaultRequire=1（mixins.json 全局）：目标方法名变化会 fail-fast 暴露，不静默丢防线。
 */
@Mixin(value = Entity.class, remap = false)
public class EntityRemovedGuardMixin {

    @Inject(method = "m_142467_(Lnet/minecraft/world/entity/Entity$RemovalReason;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardSetRemoved(Entity.RemovalReason reason, CallbackInfo ci) {
        // 【修1216】清除移除态（reason==null）永远放行，主权封印也不能拦：
        //   否则重生后清不掉 removed 标记，玩家不 tick、动不了。
        if (reason == null) {
            return;
        }
        // 【修751】主权封印：被盖章期间拒绝第三方 setRemoved。
        if (com.terminalbane.core.SovereigntySeal.protects((Entity) (Object) this)) {
            ci.cancel();
            return;
        }
        if (!com.terminalbane.core.MixinGate.allow("EntityRemovedGuardMixin#terminalbane$guardSetRemoved")) {
            return;
        }
        // 【修703】①只读取证：每次 setRemoved 尝试都进内存环（reason/实体/调用者），
        //   供 RawEntity 的“字段变了但环里没有记录 ⇒ 判定为直写字段”对账。
        //   ②修复作用域旁路：我们自己的 RawEntity.clearRemoval / 再入世界必须能写进去，
        //   否则“清移除态”会被自己的闸 cancel（修703 实机：moveTo 就是这么被拦掉且不留痕的）。
        try {
            net.minecraft.world.entity.Entity t703self = (net.minecraft.world.entity.Entity) (Object) this;
            String t703cn = t703self.getClass().getName();
            // 只给我方实体留痕（抓栈很贵；别让这条取证把普通生物的移除路径变慢）
            if (t703cn.startsWith("com.terminalbane.")) {
                com.terminalbane.core.ActionLedger.noteRemovalAttempt("实体=" + t703cn
                        + " id=" + t703self.getId() + " reason=" + reason
                        + " caller=" + com.terminalbane.core.Exterminate.firstRealFrame());
            }
        } catch (Throwable ignored) { /* 允许：取证失败不影响闸本身 */ com.terminalbane.core.SilentWatch.note("mixin:EntityRemovedGuardMixin#1", ignored);}
        if (com.terminalbane.core.Reentry.inside()) {
            return;
        }
            // 【修626-AS · D】行为证据：**第三方来改"我们按住/清掉的实体"的移除状态** ⇒ 投递证据
            try {
                net.minecraft.world.entity.Entity self626d = (net.minecraft.world.entity.Entity) (Object) this;
                if (com.terminalbane.core.StoreSentinel.shouldDrop(self626d)
                        || com.terminalbane.core.TypePurge.typeBannedLoose(self626d.getClass().getName())) {
                    String caller626d = com.terminalbane.core.SpillGate.thirdPartyCaller();
                    if (caller626d != null) {
                        com.terminalbane.client.AgentBridge.noteBehavior(caller626d, "改我们清掉的实体的移除状态");
                    }
                }
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityRemovedGuardMixin#2", ignored);}
        com.terminalbane.core.AppliedMark.hit("EntityRemovedGuardMixin#terminalbane$guardSetRemoved");
        try {
            // 【车45DE ·修577】写入者取证（观测面）：任何 setRemoved 都采样一次“谁在移除”（2s 节流+仅第三方）
            com.terminalbane.core.TracePoint.noteThirdParty("移除",
                    "实体=" + ((Entity) (Object) this).getClass().getSimpleName() + " reason=" + reason,
                    "remove", 2000L, com.terminalbane.core.TracePoint.REMOVE);
            Entity self = (Entity) (Object) this;
            // 【修724】归零兽：任何 reason（含 UNLOADED/CHUNK）都拦到显式退场/服停为止。
            if (com.terminalbane.core.BeastWard.blocked(self)) {
                com.terminalbane.core.GuardEvents.reportThrottled("beastrm724:" + self.getId(),
                        "[修724 归零兽] 已拦 setRemoved reason=" + reason + "（无条件存活）");
                ci.cancel();
                return;
            }
            // 【P0-8】不只 DISCARDED：第三方用 KILLED 摘我方目标同样要拦；
            // UNLOADED_*/CHANGED_DIMENSION 是良性卸载/换维度，必须放行（否则登出/换维度卡死）。
            if (reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                    || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK
                    || reason == Entity.RemovalReason.CHANGED_DIMENSION) {
                return;
            }
            // 【修663e】★我方假玩家：**不看调用者**，一律不许被置移除态★（唯一例外＝用户点移除，removing()）。
            //   2026-11-06 00:2x 局实证：它们是被**vanilla 栈**摘掉的（对手让它像"断线玩家"⇒ PlayerList.remove），
            //   而 RemoveGuard 是按"第三方栈"判的 ⇒ 放行 ⇒ 实体进 removed 态，只能靠"换新"复活（用户不要）。
            if (com.terminalbane.core.FakeHolderWard.preventRemoval(self, reason)) {
                com.terminalbane.core.HolderWard.noteBlocked();
                com.terminalbane.core.GuardEvents.reportThrottled("fakerm:" + self.getId(),
                        "假玩家神躯：已拦下一次移除（reason=" + reason + "）");
                ci.cancel();
                return;
            }
            // 【修700】归零兽也必须走 preventRemoval：14:26 局服务端 setRemoved(DISCARDED)
            //   来自 vanilla 包/直写路径，栈里没有第三方 ⇒ RemoveGuard.shouldGuard 放行，
            //   ACTIVE 被摘掉后 ensurePresent 只能空转。这里与 SectionRemoveGuard 两条路统一。
            if ("com.terminalbane.entity.AnnihilationBeast".equals(self.getClass().getName())
                    && com.terminalbane.core.FakeHolderWard.preventRemoval(self, reason)) {
                com.terminalbane.core.GuardEvents.reportThrottled("beastrm:" + self.getId(),
                        "[归零兽] 已拦 setRemoved reason=" + reason + "（不让移除态落地）");
                ci.cancel();
                return;
            }
            if (RemoveGuard.shouldGuard(self)) {
                // shouldGuard 内部已 reportThrottled「深层免删」留痕
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityRemovedGuardMixin#3", ignored);}
    }
}
