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
        // 【CR88m】没有钉血目标时直接让路：以前每个生物每 tick 都要先过 MixinGate，
        //   而 beforeBaseTick 内部本来就会先判 PINS.isEmpty()。
        if (!com.terminalbane.core.HealthOnlyAttack.armed()) {
            return;
        }
        // 【CR88h】补运行期闸门：这条路径会**直接写目标血量**，原来没有 MixinGate/safeMode 判断
        // ⇒ 运行中切 safeMode 后，已登记的目标仍会被每 tick 写成 0。
        if (!com.terminalbane.core.MixinGate.allow(
                "LivingEntityHealthPinMixin#terminalbane$healthPinBeforeBaseTick")) {
            return;
        }
        HealthOnlyAttack.beforeBaseTick(this);
    }

    /**
     * 【CR87f】再补一道 `LivingEntity.tick()`（SRG `m_8119_`）的 HEAD：
     * 目标（healthtestentity Tier2~4）是在自己的 `m_8119_` 里、`super.m_8119_()` **之后**
     * 才把血夹回 ≥1；在 super 的 HEAD 先写 0，能保证这次 super 里的 baseTick 看到 0，
     * 即使 `m_6075_` 的注入因映射/其他 mixin 顺序没跑到，deathTime 也能继续推进。
     * 只写血，不调 die/remove；不在钉名单时只做一次空 Map 查询。
     */
    @Inject(method = "m_8119_", at = @At("HEAD"), remap = false)
    private void terminalbane$healthPinBeforeTick(CallbackInfo ci) {
        // 【CR88m】同上：没有钉血目标时直接让路。
        if (!com.terminalbane.core.HealthOnlyAttack.armed()) {
            return;
        }
        // 【CR88h】同上：写血路径必须有运行期闸门。
        if (!com.terminalbane.core.MixinGate.allow(
                "LivingEntityHealthPinMixin#terminalbane$healthPinBeforeTick")) {
            return;
        }
        HealthOnlyAttack.beforeBaseTick(this);
    }
}
