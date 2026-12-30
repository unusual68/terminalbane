package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修1247】同步槽缺槽 NPE 免疫盾（getHealth 崩溃链的根治层）。
 *
 * <p>现场（2026-12-11 局，反复崩溃）：外部模组 用 mixin 在 getHealth 里读它自己的血量增量
 * accessor，但该 accessor 从未 define ⇒ {@code SynchedEntityData.get()} 里
 * {@code m_135379_(key)} 返回 null、紧接 {@code DataItem.m_135403_()} 抛 NPE。某状态模组 又把
 * getHealth 重定向到它的桥，参考实现的剑技触发 getHealth —— 于是断线清理、存盘、攻击
 * 判定、各处 tick 只要读血就炸，最终 crash report 生成时二次 NPE（getFileName()==null）⇒ 崩。
 *
 * <p>为什么上层 shield（HealthNpeShieldMixin）拦不住：它的 rawHealth 也走同一个 get()，
 * 缺槽时同样抛 NPE 被 catch 成 NaN ⇒ 判定"读不到"而放行原版 ⇒ 还是炸。所以必须下沉到
 * get() 源头：所有调用方（外部模组/某状态模组/外部实现/rawHealth/crash report）都经过这里。
 *
 * <p>做法：在 {@code get()} 的 HEAD 检查该 accessor 槽是否已 define；缺槽时直接返回安全
 * 默认值（Float=0f，其余=null），不让原版方法体走到 NPE。槽正常时零行为变化。
 * 超热路径：一次 map.get + 一次开关判断，无反射、无异常构造、无逐次日志。
 */
@Mixin(value = SynchedEntityData.class, remap = false, priority = 15000)
public abstract class SynchedEntityDataNullGuardMixin {

    /** SRG 字段名（remap=false，运行期 srg 环境；mojmap 名为 itemsById）。 */
    @Shadow private it.unimi.dsi.fastutil.ints.Int2ObjectMap<SynchedEntityData.DataItem<?>> f_135345_;

    @Inject(method = "m_135370_(Lnet/minecraft/network/syncher/EntityDataAccessor;)Ljava/lang/Object;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$nullGuard(EntityDataAccessor<?> key, CallbackInfoReturnable<Object> cir) {
        try {
            if (key == null || f_135345_ == null) {
                return;
            }
            // 槽未 define ⇒ 原版 m_135379_(key) 会返回 null、m_135403_() 抛 NPE。
            if (f_135345_.get(key.getId()) == null) {
                if (!MixinGate.allow("SynchedEntityDataNullGuardMixin#terminalbane$nullGuard")) {
                    return;
                }
                AppliedMark.hit("SynchedEntityDataNullGuardMixin#terminalbane$nullGuard");
                // 只兜底缺槽：Float（health/血量增量）返回 0f；其余类型返回 null。
                cir.setReturnValue(key.getSerializer() == EntityDataSerializers.FLOAT
                        ? Float.valueOf(0.0F) : null);
            }
        } catch (Throwable ignored) {
            /* 允许：盾本身失败就不干预（正常游戏不会走到缺槽分支） */
        }
    }
}
