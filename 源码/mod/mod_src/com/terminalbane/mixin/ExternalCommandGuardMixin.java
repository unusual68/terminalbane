package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.ExternalCommandGuard;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SilentWatch;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【20261227 · C-C】外部命令护栏的 {@code Commands} 级兜底。
 *
 * <p>挂点：{@code Commands.performPrefixedCommand}(SRG {@code m_230957_}) 的 HEAD。
 * 它是“带 / 前缀命令串”进入服务端命令系统的共同入口（聊天命令、命令方块、函数、其他模组直接调用）；
 * 在 Forge 的 {@code CommandEvent} 触发之前先做一次非玩家来源判定，命中直接返回 0 吞掉整条命令。
 *
 * <p>与 {@code CommandUnblock.commandGuard(CommandEvent)} 共用 {@link ExternalCommandGuard} 同一判定；
 * 命中后只记账一次（{@code event} 路径不会再看到被本处吞掉的命令）。
 *
 * <p>{@code require = 0}：SRG 方法名已写死，注入点缺失时静默跳过、不制造启动崩溃；
 * 即使此兜底失效，事件层与选择器/致命命令规则仍独立工作。
 *
 * <p>Gate：{@code ExternalCommandGuardMixin#guardPrefixed}（Lead 已登记清单）。
 */
@Mixin(value = Commands.class, remap = false)
public class ExternalCommandGuardMixin {

    @Inject(method = "m_230957_(Lnet/minecraft/commands/CommandSourceStack;Ljava/lang/String;)I",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$guardPrefixed(CommandSourceStack source, String command,
                                            CallbackInfoReturnable<Integer> cir) {
        if (!MixinGate.allow("ExternalCommandGuardMixin#guardPrefixed")) {
            return;
        }
        try {
            AppliedMark.hit("ExternalCommandGuardMixin#guardPrefixed");
            if (ExternalCommandGuard.shouldBlock(source, command)) {
                ExternalCommandGuard.recordBlocked(command);
                cir.setReturnValue(0);
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:ExternalCommandGuardMixin#guardPrefixed", t);
        }
    }
}
