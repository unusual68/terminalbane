package com.terminalbane.mixin;

import com.terminalbane.core.HolderWard;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修626-L · 2026-10-11】**神躯 · 生命侧四闸（Mixin 级）**——照对手（第三方模组）的玩法补齐。
 *
 * <p><b>为什么必须上 Mixin 级</b>：我们原有的"不死"是**事件级**（LivingHurt/LivingDeath 等），
 * 而对手（第三方模组）会用 {@code 第三方事件总线 extends EventBus} + 反射改写
 * {@code MinecraftForge.EVENT_BUS} 这个 static final 字段，把事件总线换成它自己的子类
 * ⇒ 事件级防御会被整体绕过（实测我方监听器"被摘／无 listeners 表"）。
 * Mixin 注入在**类加载期**完成，不走事件总线 ⇒ 拔不掉。这正是对手用它保护篡改型生物的原因。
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
@Mixin(value = LivingEntity.class, remap = false, priority = 12000)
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
            // 【修899 · 车C/C1】威胁名单：谁打过我们 → 攻击侧优先处理（护体挡下也算）
            try {
                if (source != null) {
                    com.terminalbane.core.ThreatLedger.note(source.getEntity(), "护体受击");
                }
            } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:LivingWardMixin#1", ignored);}
            // 【修1270 通用做法】受击反伤 + 安全血钳制（各自开关 + 重入闸 + try/catch）。
            //   只在"我方受击者 + 真实伤害来源"上触发；反伤绝不打真玩家；失败绝不影响护体裁决。
            try {
                if (com.terminalbane.core.BaneConfig.superStyleReflect && source != null
                        && source.getEntity() instanceof net.minecraft.world.entity.LivingEntity foe
                        && !(foe instanceof net.minecraft.world.entity.player.Player)) {
                    com.terminalbane.core.AdaptiveCombat.reflectToAttacker(self, foe, amount);
                }
                if (com.terminalbane.core.BaneConfig.superStyleClamp) {
                    com.terminalbane.core.AdaptiveCombat.clampSafeHealth(self, 0.0F);
                }
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingWardMixin#superStyle", ignored);}
            // 【修724】归零兽：无条件免疫，不再区分主人/第三方/调用栈。
            if (com.terminalbane.core.BeastWard.blockHarm(self)) {
                HolderWard.noteBlocked();
                cir.setReturnValue(Boolean.FALSE);
                return;
            }
            // 【修626-M】虚空**不再放行**（用户指令）：免疫覆盖虚空伤害；照 BaneGuard 的既有语义处理
            //   —— voidDescent=true ⇒ 吞掉不拉回（能跳下虚空）；否则吞掉 + 拉回安全点。
            if (source != null && source.is(net.minecraft.world.damagesource.DamageTypes.FELL_OUT_OF_WORLD)) {
                // 【P0-2026-10-30 实机】**虚空改用 structuralActive**：它与 damageMode 无关
                //   （`HolderWard.java` 原文），是"结构性移除级风险"，不该随护盾档让路。
                //   本局 mode1 + 无持剑 ⇒ 旧的 invulnActive||readActive 全 false ⇒ 虚空直落致死。
                //   放在 mixin 层还额外有一个好处：不走 Forge 事件总线（本局总线被反复摘换）。
                if (HolderWard.structuralActive(self) || HolderWard.puppetLock(self)
                        || HolderWard.companion(self)) {
                    HolderWard.noteBlocked();
                    if (self instanceof net.minecraft.world.entity.player.Player pl
                            && !com.terminalbane.core.BaneConfig.voidDescent) {
                        try {
                            com.terminalbane.core.BaneGuard.rescueFromVoid(pl);
                        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingWardMixin#2", ignored);}
                    }
                    cir.setReturnValue(Boolean.FALSE);
                }
                return;
            }
            // 【P0-9】护盾档的事件总线无关兜底：单发伤害超过“护盾池 + 当前血”时，
            //   即使 Forge 事件总线被摘/被换，也不让人被一发秒；正常小伤害仍交给事件层/护盾池。
            if (com.terminalbane.core.DefenseSeal.damageMode() == 1
                    && self instanceof net.minecraft.world.entity.player.Player pl
                    && com.terminalbane.core.BaneGuard.protectedNow(pl)) {
                double pool = com.terminalbane.core.SwordShield.pool(pl);
                float hp = pl.getHealth();
                if (amount > pool + hp + 1.0F) {
                    com.terminalbane.core.SwordShield.absorb(pl, amount);
                    HolderWard.noteBlocked();
                    cir.setReturnValue(Boolean.FALSE);
                    return;
                }
            }
            if (HolderWard.invulnActive(self)) {
                HolderWard.noteBlocked();
                cir.setReturnValue(Boolean.FALSE);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingWardMixin#3", ignored);}
    }

    @Inject(method = "m_6667_(Lnet/minecraft/world/damagesource/DamageSource;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardDie(net.minecraft.world.damagesource.DamageSource source, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LivingWardMixin#terminalbane$wardDie");
        // 【修755】主权封印加强：盖章期间任何 LivingEntity 的 die 都否决。
        if (com.terminalbane.core.SovereigntySeal.protects((net.minecraft.world.entity.LivingEntity) (Object) this)) {
            ci.cancel();
            return;
        }
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardDie")) {
            return;
        }
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            // 【修724】归零兽永不进入死亡。
            if (com.terminalbane.core.BeastWard.blockHarm(self)) {
                ci.cancel();
                return;
            }
            if (!(self instanceof net.minecraft.server.level.ServerPlayer player)) return;
            if (com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(player)) return;
            if (!com.terminalbane.core.PlayerLifecycleCoordinator.shouldBlockDeath(player, source)) {
                return;
            }
            HolderWard.noteBlocked();
            ci.cancel();
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingWardMixin#4", ignored);}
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
            // 【修724】归零兽不跑死亡动画/结算。
            if (com.terminalbane.core.BeastWard.blockHarm(self)) {
                ci.cancel();
                return;
            }
            if (self instanceof net.minecraft.server.level.ServerPlayer sp
                    && com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(sp)) {
                return;
            }
            if (com.terminalbane.core.WardPass.ownHitRecent(self)) {
                return; // 【修626-M】自家剑豁免
            }
            if (!(self instanceof net.minecraft.world.entity.player.Player player)
                    || !com.terminalbane.core.DefensePolicy.allowsDeathBlock(player)) {
                return;   // P1：统一防御裁决关闭时放行原版死亡链
            }
            if (HolderWard.deathActive(self)) {   // 【修626-AU · 3】死亡位/移除闸同样放宽
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingWardMixin#5", ignored);}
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
            // 【修724】归零兽：任何“降低血量”的 setHealth 都驳回（我们的满血写回在 Reentry 内）。
            if (com.terminalbane.core.BeastWard.blockHarm(self)
                    && health < self.getMaxHealth() - 0.01F) {
                ci.cancel();
                return;
            }
            if (com.terminalbane.core.FakeHolderWard.active(self)
                    && com.terminalbane.core.FakeHolderWardPolicy.brokenHealth(health)) {
                com.terminalbane.core.FakeHolderWard.blocked("setHealth", self);
                ci.cancel();
                return;
            }
            if (self instanceof net.minecraft.server.level.ServerPlayer realDead
                    && com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(realDead)) return;
            if (self instanceof net.minecraft.server.level.ServerPlayer serverPlayer && health <= 0.0F
                    && !com.terminalbane.core.PlayerLifecycleCoordinator.shouldBlockDeath(serverPlayer, null)) return;
            if (self instanceof net.minecraft.server.level.ServerPlayer protectedPlayer
                    && com.terminalbane.core.PlayerLifecycleCoordinator.phase(protectedPlayer.getUUID())
                    == com.terminalbane.core.PlayerLifecycleCoordinator.Phase.PROTECTED_DYING
                    && health > 0.0F) return;
            if (health <= 0.0F && com.terminalbane.core.FakeHolderWard.active(self)) {
                // 【修663】假玩家神躯：血写 ≤0 一律驳回。护盾档下 readActive 是关的（要给真人看真实掉血），
                //   所以这里必须**独立判**，不能搭在下面那条 readActive 上。
                com.terminalbane.core.FakeHolderWard.VETOES.incrementAndGet();
                HolderWard.noteBlocked();
                ci.cancel();
                return;
            }
            if (health <= 0.0F && HolderWard.readActive(self)
                    && !com.terminalbane.core.WardPass.ownHitRecent(self)) { // 【修626-M】自家剑豁免
                HolderWard.noteBlocked();
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingWardMixin#6", ignored);}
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
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingWardMixin#7", ignored);}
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
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingWardMixin#8", ignored);}
    }
}
