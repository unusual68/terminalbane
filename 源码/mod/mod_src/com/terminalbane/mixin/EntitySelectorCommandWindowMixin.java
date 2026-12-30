package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.CommandWindow;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SilentWatch;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collections;
import java.util.List;

/**
 * 【2026-12-18 · 通用做法 P0-1】命令窗口内让实体选择器失明。
 *
 * <p>覆盖 {@code EntitySelector#findEntities} 与 {@code findPlayers}；窗口由
 * {@link CommandDispatcherWindowMixin} 在命令执行 HEAD 打开（墙钟 250ms 自愈）。
 * 与既有 {@code EntitySelectorHideMixin}（只摘在册目标）互补。</p>
 */
@Mixin(value = EntitySelector.class, remap = false)
public class EntitySelectorCommandWindowMixin {

    @Inject(method = "m_121160_(Lnet/minecraft/commands/CommandSourceStack;)Ljava/util/List;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockEntitiesInCommand(CommandSourceStack source,
                                                     CallbackInfoReturnable<List<? extends Entity>> cir) {
        if (!MixinGate.allow("EntitySelectorCommandWindowMixin#findEntities")) {
            return;
        }
        try {
            if (CommandWindow.active()) {
                AppliedMark.hit("EntitySelectorCommandWindowMixin#findEntities");
                CommandWindow.noteBlocked();
                cir.setReturnValue(Collections.emptyList());
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:EntitySelectorCommandWindowMixin#1", t);
        }
    }

    @Inject(method = "m_121166_(Lnet/minecraft/commands/CommandSourceStack;)Ljava/util/List;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockPlayersInCommand(CommandSourceStack source,
                                                    CallbackInfoReturnable<List<? extends Player>> cir) {
        if (!MixinGate.allow("EntitySelectorCommandWindowMixin#findPlayers")) {
            return;
        }
        try {
            if (CommandWindow.active()) {
                AppliedMark.hit("EntitySelectorCommandWindowMixin#findPlayers");
                CommandWindow.noteBlocked();
                cir.setReturnValue(Collections.emptyList());
            }
        } catch (Throwable t) {
            SilentWatch.note("mixin:EntitySelectorCommandWindowMixin#2", t);
        }
    }
}
