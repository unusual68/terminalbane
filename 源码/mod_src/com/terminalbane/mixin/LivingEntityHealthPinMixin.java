package com.terminalbane.mixin;

import com.terminalbane.core.HealthOnlyAttack;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【CR85u · 2026-10-23】**把“钉血”提前到死亡检查之前**。
 *
 * <p>原版事实（javap 核过）：`LivingEntity.baseTick()`（SRG `m_6075_`）里先做
 * `isDeadOrDying() && level.isPositionEntityTicking(this)` ⇒ `tickDeath()`；
 * `tickDeath` 每 tick 把 `deathTime` +1，到 20 ⇒ `remove(KILLED)`。
 *
 * <p>只靠“服务端 tick 末写 0”依赖一个隐含顺序（实体 tick 已跑完、夹回已发生）——
 * 目标自己的 tick 或别的 mod 若在更晚的相位回血，钉血就会漏拍。这里在 **baseTick 的 HEAD**
 * （死亡检查之前）再写一次 0，把顺序问题彻底消掉：
 * 只要目标在钉名单里，每一次死亡检查看到的都是 0 ⇒ deathTime 连续 +1。
 *
 * <p>纪律：只写血（setHealth / 字段指纹 / 目标自己的 writeProtectedHealth / 同步层钉 0），
 * 不调 die / remove —— 移除仍由原版 deathTime 完成。未在钉名单时只做一次空的 Map 查询，
 * 不影响任何正常实体。
 */
@Mixin(value = LivingEntity.class, remap = false)
public class LivingEntityHealthPinMixin {

    @Inject(method = "m_6075_", at = @At("HEAD"), remap = false)
    private void terminalbane$healthPinBeforeBaseTick(CallbackInfo ci) {
        HealthOnlyAttack.beforeBaseTick(this);
    }
}
