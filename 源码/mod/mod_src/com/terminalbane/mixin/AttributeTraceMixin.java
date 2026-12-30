package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【车45DE · 修577】<b>属性写取证</b>（观测；不改行为）。
 *
 * <p>注入 {@code AttributeInstance.setBaseValue}（SRG {@code m_22100_}）的 HEAD：
 * 先过 {@code TracePoint.sample} 节流（2s），采样放行且栈里是**第三方**时，
 * 记一条 {@code [车45DE 写入者取证] 属性写：setBaseValue=… attr=…｜写入者=类#方法:行}。
 * 开关 {@code writerTrace}；默认每 60s 打一次 AppliedMark 代表本 mixin 真跑过。
 */
@Mixin(value = net.minecraft.world.entity.ai.attributes.AttributeInstance.class, remap = false)
public class AttributeTraceMixin {

    @Inject(method = "m_22100_", at = @At("HEAD"), remap = false)
    private void terminalbane$traceSetBase(double v, CallbackInfo ci) {
        try {
            if (com.terminalbane.core.TracePoint.sample("mark:attr", 60000L)) {
                com.terminalbane.core.AppliedMark.hit("AttributeTraceMixin#terminalbane$traceSetBase");
            }
            String attr = "?";
            try {
                attr = ((net.minecraft.world.entity.ai.attributes.AttributeInstance) (Object) this)
                        .getAttribute().getDescriptionId();
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:AttributeTraceMixin#1", ignored);}
            com.terminalbane.core.TracePoint.noteThirdParty("属性写", "setBaseValue=" + v + " attr=" + attr,
                    "attr", 2000L, com.terminalbane.core.TracePoint.ATTR);
            // 【修626-AK】"进背包就改护甲/属性"的也算死亡物品特征 ⇒ 学习 + 若是我方剑持有者就当场清
            try {
                // 【接手轮 · 复核 P1-3】同上：属性写是热路径（每次 setBaseValue），抓栈要采样
                String w626ak = com.terminalbane.core.TracePoint.sample("attrTrace626ak", 250L)
                        ? com.terminalbane.core.SpillGate.thirdPartyCaller() : null;
                if (w626ak != null) {
                    // 客户端不能动背包 ⇒ 投递待清队列，由服务端每秒的扫描立刻执行（学到 + 清掉）
                    com.terminalbane.core.ItemQuarantine.queueOffender(w626ak, "进背包就改你的属性");
                }
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:AttributeTraceMixin#2", ignored);}
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:AttributeTraceMixin#3", ignored);}
    }
}