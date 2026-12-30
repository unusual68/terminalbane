package com.terminalbane.mixin;

import com.terminalbane.core.SwordLockGate;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayDeque;

/**
 * 【20261227 · C-B 第二阶段】**玩家容器点击边界**：{@code AbstractContainerMenu.clicked}
 * （SRG {@code m_150399_}）HEAD 进入、RETURN 退出 {@link SwordLockGate} 的 ThreadLocal 玩家边界。
 *
 * <p>用途：让 {@code Slot.mayPlace} 只在"玩家主动点击容器"这段调用内生效——内部补剑、背包整理、
 * 漏斗/发射器/容器扫描等不经过 {@code clicked} 的路径不设边界，天然不受锁剑模式影响。
 *
 * <p>边界平衡：
 * <ul>
 *   <li>每次 HEAD 压入一笔"是否真的压了边界"的线程本地标记，RETURN 只按标记弹出，嵌套调用与
 *       门闸中途翻转都不会多弹外层边界；</li>
 *   <li>压入边界后若打标失败立即回滚；HEAD/RETURN 的异常都只 {@code SilentWatch.note} 留痕，</li>
 *   <li>门闸关闭时 HEAD 仍记一笔 false、RETURN 弹出 false，不碰边界栈。</li>
 * </ul>
 *
 * <p>已知边界：若 {@code clicked} 本体被其它逻辑抛异常/提前取消（没有走到 RETURN），本次边界会滞留到
 * 下一次点击 HEAD 压栈覆盖；这是 RETURN 型注入的固有限制。
 */
@Mixin(value = AbstractContainerMenu.class, remap = false)
public class SwordLockClickMixin {

    /** 每次 {@code clicked} 调用的"是否真正压入了边界"标记栈（线程本地，支持嵌套）。 */
    private static final ThreadLocal<ArrayDeque<Boolean>> terminalbane$clickMarks =
            new ThreadLocal<ArrayDeque<Boolean>>();

    @Inject(method = "m_150399_(IILnet/minecraft/world/inventory/ClickType;Lnet/minecraft/world/entity/player/Player;)V",
            at = @At("HEAD"), require = 0, remap = false)
    private void terminalbane$clickEnter(int slotId, int mouseButton, ClickType clickType, Player player,
                                         CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SwordLockClickMixin#clickBoundary")) {
            terminalbane$pushMark(false);
            return;
        }
        com.terminalbane.core.AppliedMark.hit("SwordLockClickMixin#clickBoundary");
        boolean pushed = false;
        try {
            SwordLockGate.enterClick(player);
            pushed = true;
            if (!terminalbane$pushMark(true)) {
                // 标记没压进去 ⇒ 不能让边界单边滞留，立刻回滚
                SwordLockGate.exitClick();
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("mixin:SwordLockClickMixin#enter", t);
            if (pushed) {
                try {
                    SwordLockGate.exitClick();
                } catch (Throwable t2) {
                    com.terminalbane.core.SilentWatch.note("mixin:SwordLockClickMixin#enterRollback", t2);
                }
            }
            terminalbane$pushMark(false);
        }
    }

    @Inject(method = "m_150399_(IILnet/minecraft/world/inventory/ClickType;Lnet/minecraft/world/entity/player/Player;)V",
            at = @At("RETURN"), require = 0, remap = false)
    private void terminalbane$clickExit(int slotId, int mouseButton, ClickType clickType, Player player,
                                        CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("SwordLockClickMixin#clickBoundary")) {
            // 门闸在本回调期间关闭也要按标记弹栈，避免 HEAD 压入的边界泄漏
            terminalbane$popAndExit();
            return;
        }
        com.terminalbane.core.AppliedMark.hit("SwordLockClickMixin#clickBoundary");
        terminalbane$popAndExit();
    }

    /** 压入一笔调用标记；失败只留痕并返回 false。 */
    private static boolean terminalbane$pushMark(boolean pushed) {
        try {
            ArrayDeque<Boolean> marks = terminalbane$clickMarks.get();
            if (marks == null) {
                marks = new ArrayDeque<Boolean>();
                terminalbane$clickMarks.set(marks);
            }
            marks.push(Boolean.valueOf(pushed));
            return true;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("mixin:SwordLockClickMixin#markPush", t);
            return false;
        }
    }

    /** 弹出本次调用标记；只有真正压过边界才统一退边界（异常只留痕，绝不外抛）。 */
    private static void terminalbane$popAndExit() {
        try {
            ArrayDeque<Boolean> marks = terminalbane$clickMarks.get();
            if (marks == null || marks.isEmpty()) {
                return;
            }
            Boolean pushed = marks.pop();
            if (marks.isEmpty()) {
                terminalbane$clickMarks.remove();
            }
            if (pushed != null && pushed.booleanValue()) {
                try {
                    SwordLockGate.exitClick();
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("mixin:SwordLockClickMixin#exit", t);
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("mixin:SwordLockClickMixin#markPop", t);
        }
    }
}
