package com.terminalbane.mixin;

import com.terminalbane.core.BusGuard;
import com.terminalbane.core.Suppressor;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【第32轮修85】**语义击杀**（借鉴通用做法 的 coremod 手段 —— 直接接管"死没死/多少血"的判定）。
 *
 * <p>对被我们**亲手处决过**（UUID 压制名单）或**类型被连坐**（TYPE_SWEEP）的实体，
 * 在原版三个判定方法上统一汇报"已死"：
 * <pre>
 *   getHealth()     → 0
 *   isAlive()       → false
 *   isDeadOrDying() → true
 * </pre>
 * 这样**所有**调用方（原版 AI/渲染、以及对手自己的"保护 / 复活 / 自我判定"逻辑）都会认为它已经死了，
 * 不用再跟它的各种"不死壳"（假血条 / 重写 isAlive / 复活钩子）硬碰。
 *
 * <p>安全边界：
 * <ul>
 *   <li>只对"我们亲手处置过"的实体生效（客观判据，无名单）；</li>
 *   <li>玩家永远不受影响（{@code isRealPlayer} 直接放过）；</li>
 *   <li>我们自己读写目标时用 {@link Suppressor#enterBypass()} 放行，绝不骗到自己；</li>
 *   <li>总开关：{@code suppressKill}；本招开关：{@code semanticKill}（配置项，默认开）。</li>
 * </ul>
 */
@Mixin(value = LivingEntity.class, priority = 12000, remap = false)
public abstract class LivingSemanticsMixin {

    @Inject(method = "m_21223_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$semanticHealth(CallbackInfoReturnable<Float> cir) {
        com.terminalbane.core.AppliedMark.hit("LivingSemanticsMixin#terminalbane$semanticHealth");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingSemanticsMixin#terminalbane$semanticHealth")) {
            return;
        }
        try {
            if ((Object) this instanceof net.minecraft.server.level.ServerPlayer realDead
                    && com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(realDead)) return;
            // 【第32轮修109】监听器看门狗（此路径不经过事件总线，天然免疫"unregister"；内部 10 秒节流）
            BusGuard.watchdogCheck();
            if (Suppressor.semanticDead((LivingEntity) (Object) this)) {
                cir.setReturnValue(0.0F);
                return;   // 【修1218】已定语义就别再落到下面的 20.0F，避免同一次调用连写两次
            }
            // 【修692】用户要求：受保护玩家血量恒 20（客户端本地玩家也生效；不再受 damageMode 限制）
            if (com.terminalbane.core.BaneCore.healthAlwaysFull((LivingEntity) (Object) this)) {
                cir.setReturnValue(20.0F);
                return;
            }
            // 【车45EH ·修598 / 修1109】持剑神躯·读取锚定改在方法 RETURN 处做（见
            //   terminalbane$anchorHealthAtLeastOne）：旧实现在这里 setReturnValue(1.0F)，
            //   把“读作不低于 1”写成了“恒等于 1” —— 真实 20 血也读成 1。
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingSemanticsMixin#1", ignored);}
    }

    /**
     * 【修1109】**读取锚定 = 只抬底、不压顶**。
     *
     * <p>旧实现（修598）在 HEAD 直接 {@code setReturnValue(1.0F)}：本意是「血量读作不低于 1」，
     * 治“面板外破防/读作 0 判死”；实际效果是**把满血读成 1 点**：
     * <ul>
     *   <li>12-05 局：拿上 {@code terminalbane:bane_sword} 后客户端 HUD 只剩半颗心，
     *       {@code 修354-W21} 每 2 秒报「客户端=1.0 / 服务端=20.0」；</li>
     *   <li>原版 {@code actuallyHurt} 用 {@code getHealth()} 结算：
     *       {@code setHealth(1 - 伤害)} ⇒ 真实血槽被写成负数，等于自己给自己上了一击必杀；</li>
     *   <li>我方 {@code 修906/修959} 写血闸也按 1.0 做“当前值”比较，方向判断全错。</li>
     * </ul>
     *
     * <p>新语义：返回值 &lt; 1（含 0/负数/NaN）才抬到 1；≥ 1 原样返回。
     * 既保留“对手读我们永远是活的”，又让 HUD/伤害结算/我方守卫看到真实血量。
     */
    @Inject(method = "m_21223_", at = @At("RETURN"), cancellable = true, remap = false)
    private void terminalbane$anchorHealthAtLeastOne(CallbackInfoReturnable<Float> cir) {
        com.terminalbane.core.AppliedMark.hit("LivingSemanticsMixin#terminalbane$anchorHealthAtLeastOne");
        if (!com.terminalbane.core.MixinGate.allow("LivingSemanticsMixin#terminalbane$anchorHealthAtLeastOne")) {
            return;
        }
        try {
            LivingEntity self = (LivingEntity) (Object) this;
            // 【2026-12-14 ·剑御靶子读层满血】attack 的 health_return_lock/getter_health 不改真值，
            //   而是把 getHealth() 读层改成 0 ⇒ 旧"抬底到 1"让靶场/HUD 看到 1.0（用户报"剑御被改血"）。
            //   持剑玩家走 healthAlwaysFull 恒 20；剑御靶子非玩家，这里按本地配置 dummyHealth 钉满血，
            //   真值源是 BaneConfig（attack 碰不到），不依赖被改写的 getHealth 返回值。
            if (!(self instanceof net.minecraft.world.entity.player.Player)
                    && (com.terminalbane.core.HolderWard.dummySwordWardActive(self)
                        || com.terminalbane.core.HolderWard.puppetLock(self))) {
                float full = (float) com.terminalbane.core.BaneConfig.dummyHealth;
                if (full > 0.0F) {
                    cir.setReturnValue(Float.valueOf(full));
                    com.terminalbane.core.SilentWatch.count("swordWardDummy.readFull");
                    return;
                }
            }
            if (!com.terminalbane.core.HolderWard.readActive(self)) {
                return;
            }
            float real = cir.getReturnValueF();
            if (!(real >= 1.0F)) {           // false 也覆盖 NaN
                cir.setReturnValue(Float.valueOf(1.0F));
            }
        } catch (Throwable ignored) { /* 允许：判据异常时保留原返回值（真实血量） */ com.terminalbane.core.SilentWatch.note("mixin:LivingSemanticsMixin#2", ignored);}
    }

    @Inject(method = "m_6084_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$semanticAlive(CallbackInfoReturnable<Boolean> cir) {
        com.terminalbane.core.AppliedMark.hit("LivingSemanticsMixin#terminalbane$semanticAlive");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingSemanticsMixin#terminalbane$semanticAlive")) {
            return;
        }
        try {
            if ((Object) this instanceof net.minecraft.server.level.ServerPlayer realDead
                    && com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(realDead)) return;
            if (Suppressor.semanticDead((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.FALSE);
            }
            // 【修692】受保护玩家 isAlive 恒 true（含客户端本地玩家）
            if (com.terminalbane.core.BaneCore.healthAlwaysFull((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.TRUE);
                return;
            }
            // 【车45EH ·修598】持剑神躯·读取锚定：isAlive 恒 true（治“假死”）
            if (com.terminalbane.core.HolderWard.readActive((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.TRUE);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingSemanticsMixin#3", ignored);}
    }

    @Inject(method = "m_21224_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$semanticDeadOrDying(CallbackInfoReturnable<Boolean> cir) {
        com.terminalbane.core.AppliedMark.hit("LivingSemanticsMixin#terminalbane$semanticDeadOrDying");
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingSemanticsMixin#terminalbane$semanticDeadOrDying")) {
            return;
        }
        try {
            if ((Object) this instanceof net.minecraft.server.level.ServerPlayer realDead
                    && com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(realDead)) return;
            // 【车45EI ·修599】攻击端·两段式①：拆甲窗口内 ⇒ 报“未死”
            //（原版 hurt 见 isDeadOrDying=true 会直接 return false ⇒ 我们的刀落不下去）
            if (com.terminalbane.core.ArmorBreak.active((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.FALSE);
            } else if (Suppressor.semanticDead((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.TRUE);
            }
            // 【修692】受保护玩家 isDeadOrDying 恒 false（含客户端本地玩家）
            if (com.terminalbane.core.BaneCore.healthAlwaysFull((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.FALSE);
                return;
            }
            // 【车45EH ·修598】持剑神躯·读取锚定：isDeadOrDying 恒 false（治“假死/死亡判定”）
            if (com.terminalbane.core.HolderWard.readActive((LivingEntity) (Object) this)) {
                cir.setReturnValue(Boolean.FALSE);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingSemanticsMixin#4", ignored);}
    }
}
