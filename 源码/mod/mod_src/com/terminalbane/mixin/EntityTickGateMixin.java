package com.terminalbane.mixin;

import com.terminalbane.core.Suppressor;
import com.terminalbane.core.TimeStall;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * **压制中的实体不许跑自己的 tick**（第31轮修39）。
 * <p>
 * 为什么需要：目标"打不死"的本质是**它自己的代码在保护它**（自我回血 / 重新注册）。
 * 把它的 {@code tick()} 直接短路，它的自愈逻辑就永远不执行 —— 这是最通用的一级：
 * 不认名字、不认 mod、不认类型名单，只看"它是否落在压制名单 / 生成封印内"。
 * <p>
 * 【第32轮修114】再叠加「蓄力时序删去」：持剑按住右键期间，周围非玩家实体也走这里短路
 * （{@link TimeStall#isFrozen(Entity)}）——即"按住右键 → 停各种东西（包括代码）"。
 *
 * <p>【修1088】**距离污染上下文的唯一设置点**：每次实体 tick 的 HEAD 先清空，
 * 只有点名对手才 {@code enter(self)}；tick 正常结束（RETURN）或提前 cancel 都会清空。
 * 这样 {@code DistanceSpoofMixin} 的影响面严格锁在"对手 tick 这一小段"，渲染与同步不受影响。
 *
 * <p>SRG 核对：{@code Entity.m_8119_()V} = {@code tick()}（javap 实测）。
 * 真玩家永不误伤：两处判定都显式排除真玩家。
 */
@Mixin(value = Entity.class, remap = false)
public class EntityTickGateMixin {

    @Inject(method = "m_8119_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeTick(CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("EntityTickGateMixin#terminalbane$freezeTick");
        try {
            Entity self = (Entity) (Object) this;
            // 【修1088】上下文：每个实体 tick 先清空，再只对点名对手设置。
            //   必须放在空集短路之前——对手 tick 即使没有压制目标，也要有污染上下文。
            com.terminalbane.core.SpoofContext.exit();
            if (com.terminalbane.core.BaneConfig.distanceSpoof
                    && com.terminalbane.core.OpponentLedger.isOpponent(self)) {
                com.terminalbane.core.SpoofContext.enter(self);
            }
            // 【CR88m】先做两张表的空集短路：没有压制目标、也不在时序删去时，
            //   不取 UUID、不做类型名匹配、不走 sealHit。
            // 【修1091】点名对手默认整 tick 短路（自愈/反击/复活逻辑一行都不跑）；
            //   真玩家显式排除；只冻活体（投掷物/掉落物照常走自然消失，避免世界里的残留实体永不清）。
            // 【修1093·审查】先问 active()：名单为空时不做任何类名匹配。
            //   此前这段放在空集短路之前，一局上千实体 × 20 tick/s 都在白跑字符串比较。
            boolean oppFreeze = com.terminalbane.core.BaneConfig.opponentTickFreeze
                    && com.terminalbane.core.OpponentLedger.active()
                    && self instanceof net.minecraft.world.entity.LivingEntity
                    && !(self instanceof net.minecraft.world.entity.player.Player)
                    && com.terminalbane.core.OpponentLedger.isOpponent(self)
                    && !com.terminalbane.core.AllReturnActions.isProtected(self);
            if (!oppFreeze && !Suppressor.any() && !TimeStall.any()
                    && !com.terminalbane.core.TimeStop.any()
                    && !com.terminalbane.core.SpawnField.any()) {
                return;
            }
            // 【修1089】已死实体不冻结：冻结会连 deathTime 递增与移除逻辑一起停 ⇒
            //   尸体不消失、不掉落、死了还挡路。死亡流程必须让原版跑完。
            if (self instanceof net.minecraft.world.entity.LivingEntity le
                    && (le.isDeadOrDying() || le.getHealth() <= 0.0F)) {
                return;
            }
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.ENTITY_TICK,
                    oppFreeze || Suppressor.isSuppressed(self) || TimeStall.isFrozen(self)
                            || com.terminalbane.core.TimeStop.isFrozen(self)
                            || com.terminalbane.core.SpawnField.isSuppressed(self))) {
                com.terminalbane.core.SpoofContext.exit();
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityTickGateMixin#1", ignored);}
    }

    /** 【修1088】正常 tick 结束也要清上下文，防止同一 tick 内后续逻辑读到过期标记。 */
    @Inject(method = "m_8119_()V", at = @At("RETURN"), remap = false)
    private void terminalbane$clearSpoof(CallbackInfo ci) {
        try {
            com.terminalbane.core.SpoofContext.exit();
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityTickGateMixin#2", ignored);}
    }
}
