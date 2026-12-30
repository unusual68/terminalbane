package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.SpoofContext;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修1088】**距离污染**：对手在自己的 tick 内算"它到玩家"的距离时，返回一个远到不可能命中的值。
 *
 * <p>只拦 {@code Entity.distanceToSqr(Entity)}（SRG {@code m_20280_}，javap 实测：
 * {@code public double m_20280_(net.minecraft.world.entity.Entity)}）。
 * 不拦坐标版 {@code m_20275_}——那个被寻路/碰撞/我方自己大量使用，污染会误伤移动与渲染。
 *
 * <p>生效条件（三者同时）：
 * <ol>
 *   <li>{@link SpoofContext#opponent()} 非空 ⇒ 当前线程正处在某个点名对手的 tick 内；</li>
 *   <li>调用双方有一方是那个对手；</li>
 *   <li>另一方是 {@link Player}（我方玩家；单人局只有一个玩家）。</li>
 * </ol>
 *
 * <p>效果：对手的 {@code MeleeAttackGoal} / 远程索敌 / 追击判定全部认为"够不着"，
 * 于是不攻击、不追。渲染与同步读的是位置字段，不经过本方法，画面正常。
 *
 * <p>开关：{@code distanceSpoof}（默认开）。关掉后本 mixin 直接放行。
 */
@Mixin(value = Entity.class, remap = false)
public class DistanceSpoofMixin {

    @Inject(method = "m_20280_(Lnet/minecraft/world/entity/Entity;)D",
            at = @At("RETURN"), cancellable = true, remap = false)
    private void terminalbane$spoofDistance(Entity other, CallbackInfoReturnable<Double> cir) {
        try {
            if (!BaneConfig.distanceSpoof || other == null) {
                return;
            }
            Entity opp = SpoofContext.opponent();
            if (opp == null) {
                return;   // 不在任何对手的 tick 内 ⇒ 绝不干预
            }
            Entity self = (Entity) (Object) this;
            if (self != opp && other != opp) {
                return;   // 与对手无关的距离计算，放行
            }
            Entity player = (self == opp) ? other : self;
            if (!(player instanceof Player) || player == opp) {
                return;
            }
            double d = cir.getReturnValueD();
            // 平方距离 +10000 ⇒ 100 格。近战（3 格）、远程（32~64 格）都判"够不着"。
            cir.setReturnValue(d + 1.0E4D);
            SpoofContext.noteSpoof();
        } catch (Throwable ignored) { /* 允许：判据异常时保留原值，不影响世界 */ com.terminalbane.core.SilentWatch.note("mixin:DistanceSpoofMixin#1", ignored);}
    }
}
