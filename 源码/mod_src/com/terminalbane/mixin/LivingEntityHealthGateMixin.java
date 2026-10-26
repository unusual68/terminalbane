package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneModRegistry;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.Suppressor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * **拦死"给它回血"的写入**（第31轮修40）。
 * <p>
 * 背景（日志实锤）：目标被写血 0 之后，**它自己的守护线程/自愈代码每 tick 把血量修回满**
 * （日志里 40 多次 `压制中（等级 4）：… 血量=17.0/17.0 已移除=false`），
 * 于是"血量 0 → 死亡"这条链永远走不完。
 * <p>
 * 做法：压制期间把 {@link LivingEntity#setHealth(float)}（{@code m_21153_}）与
 * {@link LivingEntity#heal(float)}（{@code m_5634_}）在 HEAD 直接取消 —— 谁写的都无效；
 * 我们自己在 {@link Suppressor#escalate} 里写血 0 时用 {@code Suppressor.BYPASS} 放行。
 * <p>
 * 判据只看"是否在压制名单 / 生成封印内"，真玩家永不拦。
 */
@Mixin(value = LivingEntity.class, remap = false)
public class LivingEntityHealthGateMixin {

    @Inject(method = "m_21153_(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockSetHealth(float value, CallbackInfo ci) {
        // 【接手轮 · 复核 P2-5】我方"清脏物"动作（下面 purgeFrom）会再次触发写血 ⇒ 重入时放行，
        //   否则自己的修复会被自己拦掉。
        if (com.terminalbane.core.Reentry.inside()) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("LivingEntityHealthGateMixin#terminalbane$blockSetHealth");
        // 【CR88m】非玩家 + 没有压制目标 ⇒ 后面的 Suppressor 判定必为 false，直接让路。
        if (!(((Object) this) instanceof Player) && !Suppressor.any()) {
            return;
        }
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingEntityHealthGateMixin#terminalbane$blockSetHealth")) {
            return;
        }
        try {
            if (Suppressor.bypassOn()) {
                return;
            }
            Entity self = (Entity) (Object) this;
            // 【第32轮修155】玩家写血守卫（学 diexv PlayerMixin 的反面）：第三方写“我方玩家”血量 → 取消 + 记账
            if (self instanceof Player) {
                // 【接手轮】去掉恒真的 `true &&`（语义不变，只消掉"恒真分支"味道）
                if (BaneConfig.dataWriteGuard
                        && BaneModRegistry.fromThirdParty(com.terminalbane.core.BaneModRegistry.snapshotStack())) {
                    String w626ak = com.terminalbane.core.SpillGate.thirdPartyCaller();
                    // 【2026-10-21 / CR85e】HMB 的剑用 `setHealth` 做“攻击/回血”，全拦会让对手看起来没效果；
                    //   但**按包名前缀全放**等于把“秒杀我们自己”的钥匙也给了它（setHealth(0) 前缀一样对得上）。
                    //   现在走方向性判定：只放行「HMB + 往上写/持平」，往下写（含 0/NaN）照拦。
                    float curH = ((LivingEntity) (Object) this).getHealth();
                    com.terminalbane.core.PlayerHealthWrite.Verdict vh =
                            com.terminalbane.core.PlayerHealthWrite.decide(
                                    BaneConfig.hmbAttackCompat, w626ak, curH, value);
                    if (vh == com.terminalbane.core.PlayerHealthWrite.Verdict.ALLOW) {
                        return;
                    }
                    ci.cancel();
                    GuardEvents.reportThrottled("phealth:" + self.getId(),
                            "玩家写血守卫：拦截一次第三方写玩家血量 "
                                    + com.terminalbane.core.PlayerHealthWrite.describe(vh, w626ak, curH, value));
                    // 【修626-AK】用户追加特征：「进背包就改血量的也是（死亡物品）特征」
                    //   ⇒ ①把调用者学成"抓过的物品"（以后一进背包就自动清）；
                    //     ②若是剑持有者，**当场**把它那个物品从背包清出去。
                    try {
                        if (w626ak != null) {
                            com.terminalbane.core.ItemQuarantine.rememberOffender(w626ak);
                            if (self instanceof net.minecraft.server.level.ServerPlayer sp626ak
                                    && com.terminalbane.core.HolderWard.readActive(sp626ak)) {
                                // 【接手轮 · 复核 P2-5】标记"我们的修复动作"（清脏物会再次写血）
                                com.terminalbane.core.Reentry.enter();
                                try {
                                    com.terminalbane.core.ItemQuarantine.purgeFrom(sp626ak, w626ak,
                                            "进背包就改你的血量");
                                } finally {
                                    com.terminalbane.core.Reentry.exit();
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return;
            }
            if (Suppressor.isSuppressed(self)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "m_5634_(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockHeal(float amount, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LivingEntityHealthGateMixin#terminalbane$blockHeal");
        // 【CR88m】非玩家 + 没有压制目标 ⇒ 后面的 Suppressor 判定必为 false，直接让路。
        if (!(((Object) this) instanceof Player) && !Suppressor.any()) {
            return;
        }
        // 【修626-CS】Mixin 裁决闸：写进 mixinGateOff 可**单独**关掉这一项（回到原版语义）
        if (!com.terminalbane.core.MixinGate.allow("LivingEntityHealthGateMixin#terminalbane$blockHeal")) {
            return;
        }
        try {
            if (Suppressor.bypassOn()) {
                return;
            }
            if (Suppressor.isSuppressed((Entity) (Object) this)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}