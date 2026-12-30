package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【车45DN · 修584】<b>命令面取证</b>（观测；不改行为）——P2 观测面扩到 8 点的第 8 点。
 *
 * <p>挂在 {@code Commands#performCommand}（SRG {@code m_242674_}）的 HEAD：
 * 任何命令的最终执行点（玩家聊天命令／命令方块／函数文件／其它 mod 的 execute 都会汇入）。
 * 2s 节流 × 仅第三方才记 {@code [车45DE 写入者取证] 命令：cmd=…｜写入者=类#方法:行}。
 * 开关 {@code writerTrace}；默认每 60s 打一次 AppliedMark 代表本 mixin 真跑过。
 */
@Mixin(value = net.minecraft.commands.Commands.class, remap = false)
public class CommandTraceMixin {

    @Inject(method = "m_242674_(Lcom/mojang/brigadier/ParseResults;Ljava/lang/String;)I",
            at = @At("HEAD"), remap = false)
    private void terminalbane$tracePerform(com.mojang.brigadier.ParseResults parse, String command,
                                           CallbackInfoReturnable<Integer> cir) {
        try {
            if (com.terminalbane.core.TracePoint.sample("mark:cmd", 60000L)) {
                com.terminalbane.core.AppliedMark.hit("CommandTraceMixin#terminalbane$tracePerform");
            }
            String c = command;
            if (c == null || c.isEmpty()) {
                try {
                    c = parse.getReader().getString();
                } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:CommandTraceMixin#1", ignored);}
            }
            if (c == null) {
                c = "?";
            }
            if (c.length() > 120) {
                c = c.substring(0, 120);
            }
            com.terminalbane.core.TracePoint.noteThirdParty("命令", "cmd=" + c,
                    "cmd", 2000L, com.terminalbane.core.TracePoint.CMD);
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:CommandTraceMixin#2", ignored);}
    }
}