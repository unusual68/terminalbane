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
@Mixin(value = LivingEntity.class, remap = false, priority = 12000)
public class LivingEntityHealthGateMixin {

    @Inject(method = "m_21153_(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockSetHealth(float value, CallbackInfo ci) {
        // 【接手轮 · 复核 P2-5】我方"清脏物"动作（下面 purgeFrom）会再次触发写血 ⇒ 重入时放行，
        //   否则自己的修复会被自己拦掉。
        if (com.terminalbane.core.Reentry.inside()) {
            return;
        }
        // 【修755】主权封印加强：盖章期间所有 setHealth 写入都否决（含第三方治疗/回血）。
        if (com.terminalbane.core.SovereigntySeal.protects((net.minecraft.world.entity.Entity) (Object) this)) {
            ci.cancel();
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
            // 【修1102】★出生血量不是"第三方写血"★
            //   12-03 22:17 局：EpicGodEntity 的构造函数 `setHealth(1024)` 被判"第三方写入"拒绝
            //   3708 次（占整份日志 54%）。后果不只是刷屏 —— 实体一出生血量就是 0/默认值，
            //   客户端渲染器按"已死"处理 ⇒ **看不见**；服务端 tickDeath 也会立刻把它收走 ⇒ **放不出来**。
            //   判据：tickCount <= 0 = 还没跑过一 tick（构造期/首次加入世界前）⇒ 这是初始化，放行。
            if (self.tickCount <= 0) {
                return;
            }
            // 【修998】写血竞赛：已被我方标记(ERASED)/在压制名单的非玩家目标，拒绝
            //   "往上写 / Infinity / NaN"。实机（11-28 14:5x）：某技能实体 反复 setHealth=Infinity。
            if (!(self instanceof Player)
                    && (com.terminalbane.core.ErasedState.isErased(self)
                    || com.terminalbane.core.Suppressor.trackedByGate(self))) {
                boolean bad998 = Float.isNaN(value) || Float.isInfinite(value) || value >= 1.0E6F
                        || value > ((LivingEntity) (Object) this).getHealth();
                if (bad998) {
                    ci.cancel();
                    // 【修1101】去重键从"实体 id"改成"类型＋写入者＋值"。
                    //   12-03 22:17 局：EpicGodEntity 每秒被构造 6~26 次，每次新 id ⇒ 旧键每次都是新 key
                    //   ⇒ 1.5 分钟刷了 3708 行（占整份日志 54%），且每行都要取名字/取调用者。
                    //   同一类同一写入者的同一种坏值，10 秒记一条足够定位；id 仍写进正文。
                    String who998 = com.terminalbane.core.SpillGate.thirdPartyCaller();
                    String type998 = String.valueOf(self.getType());
                    com.terminalbane.core.GuardEvents.reportThrottled(
                            "healthRace998:" + type998 + ":" + who998 + ":" + value,
                            "[修998 写血竞赛] 拒绝第三方写给 " + self.getName().getString()
                                    + "（id=" + self.getId() + "）｜值=" + value + "｜写入者=" + who998);
                    return;
                }
            }
            // 【第32轮修155】玩家写血守卫（通用做法生命实现 PlayerMixin 的反面）：第三方写“我方玩家”血量 → 取消 + 记账
            if (self instanceof Player) {
                // 【修1109】★先放行“有效回血/持平”★
                //   12-05 局实锤：外部工具 防御 procedure 每 tick 写玩家 20.0（客户端 1.0 时也写），
                //   旧逻辑只认 外部模组 前缀 ⇒ 全拦 ⇒ 客户端血量永远卡在 1.0；10 秒拦 800~1200 次，
                //   每次还要扫调用栈，直接把服务端拖到 “Can't keep up 12.8s”。
                //   写血只有两个方向：往下写才可能是伤害/处决（必须走原版 hurt 链），
                //   往上写/持平且有限、不过上限 ⇒ 只能是回血/同步，放行不影响防秒杀。
                //   自家假人/裸靶不走这条（它们要能被“打死”，放行回血会让靶子杀不死）。
                try {
                    LivingEntity selfLe = (LivingEntity) (Object) this;
                    float curH0 = selfLe.getHealth();
                    float maxH0 = selfLe.getMaxHealth();
                    if (!com.terminalbane.core.FakeHolderSpawner.isOurs(self)
                            && com.terminalbane.core.PlayerHealthWrite.benignUpward(curH0, value, maxH0)) {
                        return;
                    }
                } catch (Throwable ignored) { /* 判不了 ⇒ 落到下面原判定（fail-closed） */ com.terminalbane.core.SilentWatch.note("mixin:LivingEntityHealthGateMixin#1", ignored);}
                // 【接手轮】去掉恒真的 `true &&`（语义不变，只消掉"恒真分支"味道）
                if (com.terminalbane.core.DefenseSeal.dataWriteGuard()
                        && BaneModRegistry.fromThirdParty(com.terminalbane.core.BaneModRegistry.snapshotStack())) {
                    String w626ak = com.terminalbane.core.SpillGate.thirdPartyCaller();
                    // 【修688】"正在攻击我方的命名空间"不享受 agent 豁免：每次拦下都记一笔（60s TTL）。
                    com.terminalbane.core.CombatNamespaces.noteAttacker(w626ak);
                    float curH = ((LivingEntity) (Object) this).getHealth();
                    ci.cancel();
                    GuardEvents.reportThrottled("phealth:" + self.getId(),
                            "玩家写血守卫：拦截一次第三方写玩家血量 "
                                    + com.terminalbane.core.PlayerHealthWrite.describe(w626ak, curH, value));
                    // 【修626-AK】用户追加特征：「进背包就改血量的也是（死亡物品）特征」
                    //   ⇒ ①把调用者学成"抓过的物品"（以后一进背包就自动清）；
                    //     ②若是剑持有者，**当场**把它那个物品从背包清出去。
                    try {
                        if (w626ak != null) {
                            com.terminalbane.core.ItemQuarantine.rememberOffender(w626ak);
                            // 【修716】默认不再“写一次血就清一族背包”：只在用户显式打开时才做（见 BaneConfig 注释）。
                            if (com.terminalbane.core.BaneConfig.itemQuarantineOnHealthWrite
                                    && self instanceof net.minecraft.server.level.ServerPlayer sp626ak
                                    && com.terminalbane.core.HolderWard.wardedNow(sp626ak)) {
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
                    } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingEntityHealthGateMixin#2", ignored);}
                }
                return;
            }
            if (Suppressor.isSuppressed(self)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingEntityHealthGateMixin#3", ignored);}
    }

    @Inject(method = "m_5634_(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockHeal(float amount, CallbackInfo ci) {
        if (com.terminalbane.core.SovereigntySeal.protects((net.minecraft.world.entity.Entity) (Object) this)) {
            ci.cancel();
            return;
        }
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
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LivingEntityHealthGateMixin#4", ignored);}
    }
}