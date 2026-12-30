package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.CommandWindow;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SilentWatch;
import com.mojang.brigadier.ParseResults;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【2026-12-18 · 通用做法 P0-1】命令执行入口：打开 {@link CommandWindow} 短窗口。
 * 只做墙钟 250ms 自愈窗口，不依赖 try/finally，异常不泄漏。
 */
@Mixin(targets = "com.mojang.brigadier.CommandDispatcher", remap = false)
public class CommandDispatcherWindowMixin {

    @Inject(method = "execute(Lcom/mojang/brigadier/ParseResults;)I", at = @At("HEAD"), remap = false)
    private void terminalbane$openCommandWindow(ParseResults<?> parse,
                                                CallbackInfoReturnable<Integer> cir) {
        if (!MixinGate.allow("CommandDispatcherWindowMixin#execute")) {
            return;
        }
        AppliedMark.hit("CommandDispatcherWindowMixin#execute");
        try {
            CommandWindow.open();
        } catch (Throwable t) {
            SilentWatch.note("mixin:CommandDispatcherWindowMixin#1", t);
        }
    }
}
