package com.terminalbane.mixin;

import com.terminalbane.core.HolderWard;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修626-L · 2026-10-11】**神躯 · 生命侧四闸（Mixin 级）**——照对手（幻想境界）的玩法补齐。
 *
 * <p><b>为什么必须上 Mixin 级</b>：我们原有的"不死"是**事件级**（LivingHurt/LivingDeath 等），
 * 而对手（幻想境界）会用 {@code YukariEventBus extends EventBus} + 反射改写
 * {@code MinecraftForge.EVENT_BUS} 这个 static final 字段，把事件总线换成它自己的子类
 * ⇒ 事件级防御会被整体绕过（实测我方监听器"被摘／无 listeners 表"）。
 * Mixin 注入在**类加载期**完成，不走事件总线 ⇒ 拔不掉。这正是对手用它保护八云紫的原因。
 *
 * <p>四闸（全部只在 {@link HolderWard} 判定为"神躯/同伴"时生效，且带 bypass 保护）：
 * <ul>
 *   <li>{@code hurt}（{@code m_6469_}）→ 取消伤害：硬免疫档（玩家 + 带剑 + {@code holderWardInvuln}）；</li>
 *   <li>{@code die}（{@code m_6667_}）→ 取消：神躯/同伴**永不进入死亡**；</li>
 *   <li>{@code tickDeath}（{@code m_6153_}）→ 取消：不跑死亡动画/结算；</li>
 *   <li>{@code setHealth}（{@code m_21153_}）→ 血量 ≤0 的写入一律驳回（保留 ≥1）；
 *       配合 {@code m_21223_} 的读取锚定 ⇒ 对任何"读血量判死"的外部逻辑都表现为不死。</li>
 * </ul>
 *
 * <p>安全边界：只认 {@link HolderWard} 的客观判据（玩家带剑/自家傀儡/已驯服宠物），
 * 我方自己的处置路径用 {@code Suppressor.enterBypass()} 放行，绝不骗到自己。
 */
@Mixin(value = LivingEntity.class, remap = false)
public class LivingWardMixin {

    @Inject(method = "m_6469_(Lnet/minecraft/world/damagesource/DamageSource;F)Z",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardHurt(net.minecraft.world.damagesource.DamageSource source, float amount,
                                       CallbackInfoReturnable<Boolean> cir) {
        com.terminalbane.core.AppliedMark.hit("LivingWardMixin#terminalbane$wardHurt");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardHurt")) {
            return;
        }
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            // 【修626-M】虚空**不再放行**（用户指令）：免疫覆盖虚空伤害；照 BaneGuard 的既有语义处理
            //   —— voidDescent=true ⇒ 吞掉不拉回（能跳下虚空）；否则吞掉 + 拉回安全点。
            if (source != null && source.is(net.minecraft.world.damagesource.DamageTypes.FELL_OUT_OF_WORLD)) {
                if (HolderWard.invulnActive(self) || HolderWard.readActive(self)
                        || HolderWard.puppetLock(self) || HolderWard.companion(self)) {
                    HolderWard.noteBlocked();
                    if (self instanceof net.minecraft.world.entity.player.Player pl
                            && !com.terminalbane.core.BaneConfig.voidDescent) {
                        try {
                            com.terminalbane.core.BaneGuard.rescueFromVoid(pl);
                        } catch (Throwable ignored) {
                        }
                    }
                    cir.setReturnValue(Boolean.FALSE);
                }
                return;
            }
            if (HolderWard.invulnActive(self)) {
                HolderWard.noteBlocked();
                cir.setReturnValue(Boolean.FALSE);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "m_6667_(Lnet/minecraft/world/damagesource/DamageSource;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardDie(net.minecraft.world.damagesource.DamageSource source, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LivingWardMixin#terminalbane$wardDie");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardDie")) {
            return;
        }
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (com.terminalbane.core.WardPass.ownSwordHit(self, source)
                    || com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑打死的，允许真死
            }
            // 【审查 P1-1】`wardDeathGuard=false` ⇒ **允许真正死亡**（原来 mixin 级死亡拦截不受该开关控制，
            //   用户把四闸全关也死不了）。
            if (!com.terminalbane.core.BaneConfig.wardDeathGuard) {
                return;
            }
            if (HolderWard.deathActive(self)) {   // 【修626-AU · 3】含"刚持剑"宽限：换手/开背包不再裸奔
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "m_6153_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardTickDeath(CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LivingWardMixin#terminalbane$wardTickDeath");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardTickDeath")) {
            return;
        }
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑豁免
            }
            if (!com.terminalbane.core.BaneConfig.wardDeathGuard) {
                return;   // 【审查 P1-1】开关关掉 ⇒ 放行原版死亡链
            }
            if (HolderWard.deathActive(self)) {   // 【修626-AU · 3】死亡位/移除闸同样放宽
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "m_21153_(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardSetHealth(float health, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LivingWardMixin#terminalbane$wardSetHealth");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardSetHealth")) {
            return;
        }
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (health <= 0.0F && HolderWard.readActive(self)
                    && !com.terminalbane.core.WardPass.ownHitRecent(self)) { // 【修626-M】自家剑豁免
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修626-P】战利品结算闸（{@code dropAllDeathLoot/m_6668_}）：神躯/傀儡**永不产出掉落物**。
     * <p>为什么必须单独封：对手的"清包"常**先掉落、后移除**——我们只拦住了"死/移除"，
     * 掉落已经落在地上，对手每试一次就多一份（用户实机反馈"每防一次清包地上就多掉落物"）。
     * 在源头掐掉战利品结算，无论谁调这一步都不会再产出。
     */
    @Inject(method = "m_6668_(Lnet/minecraft/world/damagesource/DamageSource;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardNoLoot(net.minecraft.world.damagesource.DamageSource source, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LivingWardMixin#terminalbane$wardNoLoot");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardNoLoot")) {
            return;
        }
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 自家剑打的傀儡：正常掉落（便于取回它的东西）
            }
            if (HolderWard.active(self) || HolderWard.companion(self) || HolderWard.puppetLock(self)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "m_142687_(Lnet/minecraft/world/entity/Entity$RemovalReason;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardRemove(net.minecraft.world.entity.Entity.RemovalReason reason, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LivingWardMixin#terminalbane$wardRemove");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardRemove")) {
            return;
        }
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑打死的，允许被移除
            }
            boolean killLike = reason == net.minecraft.world.entity.Entity.RemovalReason.KILLED
                    || reason == net.minecraft.world.entity.Entity.RemovalReason.DISCARDED;
            if (HolderWard.puppetLock(self)
                    || (killLike && HolderWard.noRemoveActive(self))) {
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
