package com.terminalbane.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修944】**重复 UUID 插入闸**（治"闪退/日志爆量"）。
 *
 * <p>实机（00:35 局）：`星辉哈基米91`（ds）被守卫每 tick 重挂，日志在 3 秒内刷了 **219 条**
 * `UUID of added entity already exists`，服务器 `Running 2011ms behind` ⇒ 进程被杀（闪退）。
 *
 * <p>我们的 `EntityManagerAddGuardMixin` 只挂在 `m_157538_`（外层），而这条 WARN 实际打在内层
 * `m_157557_`（真正做"UUID 去重 + 入表"的地方），所以风暴闸没机会触发。
 *
 * <p>本 Mixin 直接挂在**内层**：同 UUID 且**已存在活实体**（不是同一个实例）⇒ 判定重复插入：
 * 交给 {@code UuidStormGuard} 计数，命中风暴就取消插入并永久（本局）封杀。
 */
@Mixin(value = PersistentEntitySectionManager.class, remap = false)
public class DuplicateUuidAddGuardMixin {

    @Inject(method = "m_157557_(Lnet/minecraft/world/level/entity/EntityAccess;)Z",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardDuplicateUuid(EntityAccess access, CallbackInfoReturnable<Boolean> cir) {
        com.terminalbane.core.AppliedMark.hit("DuplicateUuidAddGuardMixin#terminalbane$guardDuplicateUuid");
        try {
            // 【修953】安全模式/防御总闸下不干预；同时支持单项关闭（mixinGateOff）。
            if (!com.terminalbane.core.MixinGate.allow(
                    "DuplicateUuidAddGuardMixin#terminalbane$guardDuplicateUuid")) {
                return;
            }
            if (!com.terminalbane.core.DefenseSeal.enabled()) {
                return;
            }
            if (!(access instanceof Entity e) || e.level() == null || e.level().isClientSide()) {
                return;
            }
            net.minecraft.server.level.ServerLevel sl = (net.minecraft.server.level.ServerLevel) e.level();
            Entity existing = sl.getEntity(e.getUUID());
            if (existing == null) {
                return;   // 首次插入
            }
            // 【修946】同一实例反复 re-add 也会触发 vanilla 的 duplicate UUID WARN；
            //   不能只拦"不同实例"，ds 的 ensureManaged 正是同实例重复插入。
            if (com.terminalbane.core.HardBan.hit(e)
                    || com.terminalbane.core.UuidStormGuard.hitStorm(e, "重复UUID插入")) {
                cir.setReturnValue(false);
                com.terminalbane.core.GuardEvents.reportThrottled("dupUuid:" + e.getUUID(),
                        "[修944 重复UUID闸] 已拦下重复插入并封杀｜目标="
                                + e.getName().getString() + "｜已存在=" + existing.getId());
            }
        } catch (Throwable ignored) { /* 允许：闸门异常不影响原版插入 */ com.terminalbane.core.SilentWatch.note("mixin:DuplicateUuidAddGuardMixin#1", ignored);}
    }
}
