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
 * 逆向实锤（ManaitaPlus removeOnServer 字节码）：第三方绕过死亡事件、先直抠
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
        if (!com.terminalbane.core.MixinGate.allow("EntityRemovedGuardMixin#terminalbane$guardSetRemoved")) {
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
            } catch (Throwable ignored) {
            }
        com.terminalbane.core.AppliedMark.hit("EntityRemovedGuardMixin#terminalbane$guardSetRemoved");
        try {
            // 【车45DE ·修577】写入者取证（观测面）：任何 setRemoved 都采样一次“谁在移除”（2s 节流+仅第三方）
            com.terminalbane.core.TracePoint.noteThirdParty("移除",
                    "实体=" + ((Entity) (Object) this).getClass().getSimpleName() + " reason=" + reason,
                    "remove", 2000L, com.terminalbane.core.TracePoint.REMOVE);
            if (reason != Entity.RemovalReason.DISCARDED) {
                return;
            }
            Entity self = (Entity) (Object) this;
            if (RemoveGuard.shouldGuard(self)) {
                // shouldGuard 内部已 reportThrottled「深层免删」留痕
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
