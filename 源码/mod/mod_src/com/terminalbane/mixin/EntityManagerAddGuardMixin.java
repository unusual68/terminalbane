package com.terminalbane.mixin;

import com.terminalbane.core.Suppressor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【第32轮修205】实体管理器“强塞回世界”旁路封堵。
 * <p>
 * 背景（拆 外部生物模组-0.3.5 实证）：这类对手把「移除」整个架空（{@code isRemoved()} 恒 false、
 * {@code setRemoved()} 空实现），被我们从世界摘掉后，用 {@code EntityUtil.forceAddEntity} →
 * {@code PersistentEntitySectionManager#addNewEntityWithoutEvent}（Forge 追加方法，**跳过实体事件与
 * addFreshEntity**）把**同一个实体对象**直接塞回实体管理器 ⇒ 现象＝“杀了又回来”。
 * <p>
 * 原有守卫（addFreshEntity / 实体表 / tick 表 / 空间分区 / 空间索引）都不在这条 Forge 旁路上；
 * 本 mixin 在实体管理器的两个入口兜底拒收：
 * <ol>
 *   <li>{@code addNewEntityWithoutEvent}（Forge 旁路，方法名未重映射，逐字写）；</li>
 *   <li>{@code m_157538_}（带实体事件版本，正常 addNewEntity 的必经点）。</li>
 * </ol>
 * 判据 = {@link Suppressor#shouldReject}（压制名单 / 生成封印 / 类型清场；真玩家与自家实体永不拦）。
 */
@Mixin(value = PersistentEntitySectionManager.class, remap = false)
public abstract class EntityManagerAddGuardMixin {

    @Inject(method = "addNewEntityWithoutEvent", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockBypass(EntityAccess access, CallbackInfoReturnable<Boolean> cir) {
        com.terminalbane.core.AppliedMark.hit("EntityManagerAddGuardMixin#terminalbane$blockBypass");
        try {
            if (access instanceof Entity probe && !com.terminalbane.core.EntityAddProbe.positionOk(probe, "实体管理器旁路")) {
                cir.setReturnValue(false);
                return;
            }
            // 【修626-CA】接入 FreezeDeny（此前这个 Kind 声明了却从未接线 ✗ —— S10 覆盖率断言抓到的）
            if (access instanceof Entity e
                    && com.terminalbane.core.FreezeDeny.deny(
                            com.terminalbane.core.FreezeDeny.Kind.ENTITY_MANAGER_ADD,
                            com.terminalbane.core.AddGuard.reject(e))) {
                Suppressor.logRejected205("实体管理旁路", e);
                cir.setReturnValue(false);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityManagerAddGuardMixin#1", ignored);}
    }

    @Inject(method = "m_157538_(Lnet/minecraft/world/level/entity/EntityAccess;Z)Z",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockAddWithEvent(EntityAccess access, boolean fromLoad, CallbackInfoReturnable<Boolean> cir) {
        if (!com.terminalbane.core.MixinGate.allow("EntityManagerAddGuardMixin#terminalbane$blockAddWithEvent")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("EntityManagerAddGuardMixin#terminalbane$blockAddWithEvent");
        try {
            if (access instanceof Entity probe && !com.terminalbane.core.EntityAddProbe.positionOk(probe, "实体管理器插入")) {
                cir.setReturnValue(false);
                return;
            }
            // 【修913b】同 UUID 反复插入 ⇒ 判定风暴并永久封杀（日志刷屏/卡死的主因）
            if (access instanceof Entity storm && com.terminalbane.core.UuidStormGuard.hitStorm(storm, "实体管理器插入")) {
                cir.setReturnValue(false);
                return;
            }
            if (access instanceof Entity e && com.terminalbane.core.AddGuard.reject(e)) {
                Suppressor.logRejected205("实体管理器", e);
                cir.setReturnValue(false);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityManagerAddGuardMixin#2", ignored);}
    }
}
