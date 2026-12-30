package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SelectorHide;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

/**
 * 【修737 · 通用做法：EntitySelectorHideMixin】把处决目标从指令选择器结果里摘掉。
 *
 * <p>切断对手用 {@code /kill @e}、{@code execute as @e}、{@code /data get entity @e}
 * 把目标"找回来"或拿选择器当判据的路径。只过滤 {@link SelectorHide} 名册里的非玩家目标，
 * TTL 到期自动恢复；不动实体表、不发包，渲染/碰撞不受影响。
 */
@Mixin(value = EntitySelector.class, remap = false)
public class EntitySelectorHideMixin {

    @Inject(method = "m_121160_(Lnet/minecraft/commands/CommandSourceStack;)Ljava/util/List;",
            at = @At("RETURN"), cancellable = true, remap = false)
    private void terminalbane$hideFromEntities(CommandSourceStack source,
                                               CallbackInfoReturnable<List<? extends Entity>> cir) {
        if (!MixinGate.allow("EntitySelectorHideMixin#findEntities")) {
            return;
        }
        filterEntities(cir);
    }

    @Inject(method = "m_121166_(Lnet/minecraft/commands/CommandSourceStack;)Ljava/util/List;",
            at = @At("RETURN"), cancellable = true, remap = false)
    private void terminalbane$hideFromPlayers(CommandSourceStack source,
                                              CallbackInfoReturnable<List<? extends Player>> cir) {
        if (!MixinGate.allow("EntitySelectorHideMixin#findPlayers")) {
            return;
        }
        try {
            List<? extends Player> list = cir.getReturnValue();
            if (list == null || list.isEmpty()) {
                return;
            }
            ArrayList<Player> kept = new ArrayList<Player>(list.size());
            boolean changed = false;
            for (Player p : list) {
                if (SelectorHide.hidden(p)) {
                    changed = true;
                    continue;
                }
                kept.add(p);
            }
            if (changed) {
                AppliedMark.hit("EntitySelectorHideMixin#findPlayers");
                cir.setReturnValue(kept);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntitySelectorHideMixin#1", ignored);}
    }

    private void filterEntities(CallbackInfoReturnable<List<? extends Entity>> cir) {
        try {
            List<? extends Entity> list = cir.getReturnValue();
            if (list == null || list.isEmpty()) {
                return;
            }
            ArrayList<Entity> kept = new ArrayList<Entity>(list.size());
            boolean changed = false;
            for (Entity e : list) {
                if (SelectorHide.hidden(e)) {
                    changed = true;
                    continue;
                }
                kept.add(e);
            }
            if (changed) {
                AppliedMark.hit("EntitySelectorHideMixin#findEntities");
                cir.setReturnValue(kept);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntitySelectorHideMixin#2", ignored);}
    }
}
