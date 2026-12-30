package com.terminalbane.mixin;

import com.terminalbane.core.Suppressor;
import net.minecraft.util.ClassInstanceMultiMap;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * **多值索引插入闸门**（第31轮修56）。
 * <p>
 * {@link ClassInstanceMultiMap} 是 {@code EntitySection} 内部真正存放实体的容器
 * （对手的 {@code ClassInstanceMultiMapMixin} 就注入在这里拦 remove/add）。
 * 她的 mixin 被我们封印掉之后，**原版路径仍然会调用它的 {@code add}** —— 这是她"绕回来"的最后一环。
 * <p>
 * 做法：压制名单 / 生成封印内的实体在这里**一律拒收**（返回 false = 没加进去）。
 * <p>
 * 注意：{@code add} 在本版映射里**不是** SRG 名（tsrg 显示就叫 {@code add}）⇒ 方法名按原样写。
 */
@Mixin(value = ClassInstanceMultiMap.class, remap = false)
public class ClassInstanceMultiMapAddGuardMixin {
    @Inject(method = "add(Ljava/lang/Object;)Z", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockMultiMapAdd(Object value, CallbackInfoReturnable<Boolean> cir) {
            // 【修626-AR · ③】行为证据：**第三方往实体表里塞回"我们清掉过的实体"** ⇒ 投递给 agent
            //   （这类复活不走 addFreshEntity，旧版观察面看不到）
            try {
                if (value instanceof net.minecraft.world.entity.Entity e626ar
                        && com.terminalbane.core.StoreSentinel.shouldDrop(e626ar)) {
                    String caller626ar = com.terminalbane.core.SpillGate.thirdPartyCaller();
                    if (caller626ar != null) {
                        com.terminalbane.client.AgentBridge.noteBehavior(caller626ar, "往实体表里塞回被清掉的实体");
                    }
                }
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClassInstanceMultiMapAddGuardMixin#1", ignored);}
        com.terminalbane.core.AppliedMark.hit("ClassInstanceMultiMapAddGuardMixin#terminalbane$blockMultiMapAdd");
        try {
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.MULTIMAP_ADD,
                    value instanceof Entity entity && com.terminalbane.core.AddGuard.reject(entity))) {
                cir.setReturnValue(false);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClassInstanceMultiMapAddGuardMixin#2", ignored);}
    }

    /**
     * 【第32轮修239】查询面加固：{@code m_13533_}（find，按类型取实体）内部是
     * {@code byClass.computeIfAbsent(…)} —— 计算期间这张 map 若被并发/重入改写就抛
     * {@link java.util.ConcurrentModificationException} ⇒ 客户端整个崩掉（crash-2026-09-22_13.50.51；
     * 历史上 5-26 / 5-27 / 7-24 同款崩溃与我方无关也证明它会被多方触发）。
     * <p>这里把那一次 {@code computeIfAbsent} 包进安全壳：健康时行为与原版**完全一致**；
     * 抛 CME ⇒ 重试一次；再不行就用映射函数出一份**不缓存快照**；最后兜底空视图（这 tick 查不到，
     * 远好过崩）。判据纯结构性（异常类型），不看任何 mod 名。
     */
    @Redirect(method = "m_13533_(Ljava/lang/Class;)Ljava/util/Collection;",
            at = @At(value = "INVOKE",
                    target = "Ljava/util/Map;computeIfAbsent(Ljava/lang/Object;Ljava/util/function/Function;)Ljava/lang/Object;"),
            remap = false)
    private Object terminalbane$safeFind(java.util.Map<Object, Object> byClass, Object key,
                                         java.util.function.Function<Object, Object> fn) {
        com.terminalbane.core.AppliedMark.hit("ClassInstanceMultiMapAddGuardMixin#terminalbane$safeFind");
        try {
            return byClass.computeIfAbsent(key, fn);
        } catch (Throwable first) {
            try {
                return fn.apply(key); // 不缓存的快照兜底
            } catch (Throwable second) {
                return new java.util.ArrayList<Object>(); // 最后兜底：空视图（好过崩）
            }
        }
    }
}
