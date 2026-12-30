package com.terminalbane.mixin;

import com.terminalbane.core.Suppressor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * **压制中的生物不许跑自己的 tick**（第31轮修40）。
 * <p>
 * 为什么还需要这一层：{@code EntityTickGateMixin} 注入的是 {@code Entity.tick()}，
 * 而**几乎每个生物都 override 了 {@code LivingEntity.tick()}** —— 覆盖之后，
 * 父类那份被注入的 {@code tick} 根本不会被执行 ⇒ 上一版的"冻 tick"对生物等于没生效。
 * <p>
 * 这一版补上 {@code LivingEntity.m_8119_()}（javap 实测存在）：
 * 压制期内直接取消，它的 AI / 自愈 / 重新注册逻辑一行都跑不到。
 * 判据只看"是否在压制名单 / 生成封印内"，真玩家永不误伤。
 */
@Mixin(value = LivingEntity.class, remap = false)
public class LivingEntityTickGateMixin {

    @Inject(method = "m_8119_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeLivingTick(CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LivingEntityTickGateMixin#terminalbane$freezeLivingTick");
        try {
            Entity self = (Entity) (Object) this;
            // 【P0-2026-10-30 实机】LivingEntity 覆写了 Entity.tick，旧判据只查 Suppressor，
            //   时序删去对“有自己 tick 的生物”完全不生效（按住右键怪照走 AI）。
            // 【修1093·审查】修1091 的 opponentTickFreeze 只注入了 Entity.tick()，
            //   而**每个生物都 override 了 LivingEntity.tick()** ⇒ AI/自愈/药水 tick 一行没停，
            //   "点名对手整 tick 短路"实际只短路了父类那一小段。这里补上同一判据。
            boolean oppFreeze = com.terminalbane.core.BaneConfig.opponentTickFreeze
                    && com.terminalbane.core.OpponentLedger.active()
                    && !(self instanceof net.minecraft.world.entity.player.Player)
                    && com.terminalbane.core.OpponentLedger.isOpponent(self)
                    && !com.terminalbane.core.AllReturnActions.isProtected(self);
            boolean freeze = oppFreeze || Suppressor.isSuppressed(self)
                    || com.terminalbane.core.TimeStall.isFrozen(self)
                    || com.terminalbane.core.TimeStop.isFrozen(self)
                    || com.terminalbane.core.SpawnField.isSuppressed(self);
            // 【P0-4-2026-10-30 实机】"改血"的目标必须让 baseTick→tickDeath 跑：
            //   否则 deathTime 恒 0，20 tick 的原版移除永远等不到，只能靠 30 tick 兜底强杀。
            if (freeze && com.terminalbane.core.HealthOnlyAttack.pinnedFor(self)) {
                freeze = false;
            }
            // 【修1093·审查】已死/血 0 一律放行：tickDeath、deathTime 递增、掉落、
            //   移除都在这条路径上。修1089 只给 Entity 层加了放行，LivingEntity 层一直没加 ——
            //   目标若同时落在 Suppressor 名单里，尸体会永远停在 deathTime<20。
            if (freeze && self instanceof net.minecraft.world.entity.LivingEntity leDead
                    && (leDead.isDeadOrDying() || leDead.getHealth() <= 0.0F)) {
                freeze = false;
            }
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.LIVING_TICK, freeze)) {
                // 【修1093·审查】在这里取消时，Entity.tick() 的 HEAD/RETURN 都不会执行，
                //   修1088 放在那边的上下清理也就不会发生 ⇒ 上一轮的距离污染标记可能残留。
                //   取消前自己清一次，保证 ThreadLocal 不会跨实体泄漏。
                try {
                    com.terminalbane.core.SpoofContext.exit();
                } catch (Throwable ignored) { /* 允许：清理失败不影响冻结 */ com.terminalbane.core.SilentWatch.note("mixin:LivingEntityTickGateMixin#1", ignored);}
                ci.cancel();
            }
            // 【车45EH ·修598】持剑神躯·死亡计时锁：死亡计时恒 0（写侧兜底；读侧由 isDeadOrDying 恒 false 覆盖）
            // 【CR88h】这是**直接写实体状态**，必须过运行期闸门：原来没有任何 safeMode/labMode 判断，
            // 运行中切安全模式后仍会把 deathTime 按住（FreezeDeny 只管上面的 cancel，管不到这一行）。
            if (com.terminalbane.core.MixinGate.allow(
                    "LivingEntityTickGateMixin#terminalbane$freezeLivingTick")) {
                // 【修667 · 2026-11-08】★档位无关★：旧判据只有 readActive（要求 damageMode=0 金身档），
                //   护盾档（本局 damageMode=1）整段不生效 ⇒ 对手模组 killPlayer 直写 deathTime=20 后
                //   原版 tickDeath 跑完、实体被移除。改按免死判据 deathActive（它本来就是档位无关的）。
                LivingEntity self667 = (LivingEntity) (Object) this;
                if (!com.terminalbane.core.WardPass.ownHitRecent(self667)     // 自家剑打死的放行
                        && com.terminalbane.core.PlayerWardPolicy.lockDeathTime(
                                com.terminalbane.core.HolderWard.readActive(self667),
                                com.terminalbane.core.HolderWard.deathActive(self667))) {
                    self667.deathTime = 0;
                }
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingEntityTickGateMixin#2", ignored);}
    }
}