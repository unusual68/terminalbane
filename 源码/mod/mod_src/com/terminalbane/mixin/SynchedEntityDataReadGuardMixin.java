package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.HolderWard;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.ReadLayerPin;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修690 D6】**同步读层守卫**：受保护玩家的健康槽被第三方 mixin 改写时，返回 DataItem 的原始值。
 *
 * <p>对手证据：外部生命实现 {@code SynchedDataMixin.onGet} 在 {@code get} 的 RETURN 上对 Float 减 1000。
 * <p>边界：只对 Player 且 HolderWard.structuralActive 为真的目标；只锚 health 槽；
 * 读原始值失败就放行；不写任何字段。注入点 SRG 由 tools/mixin-audit.sh 核对。
 */
@Mixin(value = SynchedEntityData.class, priority = 500, remap = false)
public class SynchedEntityDataReadGuardMixin {

    @Shadow @Final private Entity f_135344_;

    @Inject(method = "m_135370_(Lnet/minecraft/network/syncher/EntityDataAccessor;)Ljava/lang/Object;",
            at = @At("RETURN"), cancellable = true, remap = false)
    private void terminalbane$readGuard(EntityDataAccessor<?> key, CallbackInfoReturnable<Object> cir) {
        // 【性能】`get` 是超热路径：先做最便宜的槽位判断（缓存 accessor id + 开关），
        //   绝大多数 get 不是 health 槽 ⇒ 连 MixinGate/AppliedMark/护体判据都不用跑。
        if (!ReadLayerPin.isHealthKey(key)) {
            return;
        }
        if (!MixinGate.allow("SynchedEntityDataReadGuardMixin#terminalbane$readGuard")) {
            return;
        }
        AppliedMark.hit("SynchedEntityDataReadGuardMixin#terminalbane$readGuard");
        if (!com.terminalbane.core.DefenseSeal.dataWriteGuard()) {
            return;
        }
        try {
            Entity owner = f_135344_;
            // 【2026-12-14】剑御靶子（TestDummy dummySwordWard）非 Player，但同样要锚 health 同步槽：
            //   attack 的 entity_data_health/traverse_modify 直接写同步槽，绕过实体类里的 hurt()/die()。
            boolean playerWard = (owner instanceof Player) && HolderWard.structuralActive(owner);
            if (!playerWard && !HolderWard.dummySwordWardActive(owner)) {
                return;
            }
            ReadLayerPin.CHECKS.incrementAndGet();
            Object raw = ReadLayerPin.rawValue(owner.getEntityData(), key);
            Object cur = cir.getReturnValue();
            if (raw instanceof Float rf && cur instanceof Float cf
                    && Math.abs(rf.floatValue() - cf.floatValue()) > 0.001F) {
                ReadLayerPin.FIXED.incrementAndGet();
                cir.setReturnValue(raw);
            }
        } catch (Throwable ignored) { /* 允许：读层修正失败放行原值 */ com.terminalbane.core.SilentWatch.note("mixin:SynchedEntityDataReadGuardMixin#1", ignored);}
    }
}
