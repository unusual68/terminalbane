package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneModRegistry;
import com.terminalbane.core.GuardEvents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 背包守护（第27轮修2）：注入 {@code Inventory.clear()}（SRG：{@code m_6211_}）——
 * 仅当"调用栈里出现对手模组"（= 对手发起的清包，如"结构之神"那种）时取消；玩家自己清包 / 正常逻辑不受影响。
 * （defaultRequire=0：目标名变化时静默跳过，不影响游戏。）
 */
@Mixin(value = net.minecraft.world.entity.player.Inventory.class, remap = false)
public class InventoryGuardMixin {

    @Inject(method = "m_6211_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardClear(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("InventoryGuardMixin#terminalbane$guardClear")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("InventoryGuardMixin#terminalbane$guardClear");
        try {
            // 第31轮修7：通用判定——不看是哪家 mod，只看"是不是第三方发起的清包"
            if (!com.terminalbane.core.DefenseSeal.invGuard()) {
                return;
            }
            if (BaneModRegistry.fromThirdParty(com.terminalbane.core.BaneModRegistry.snapshotStack())) {
                ci.cancel();
                // 【修626-AH】★补调用者★：原来这条日志不带调用者 ⇒ 排查时只能靠时间猜
                //   （实机教训：16:08 那 1800 次清包，我先猜成篡改型Boss，实际是 外部模组 的死亡程序）。
                String caller626ah = com.terminalbane.core.SpillGate.thirdPartyCaller();
                GuardEvents.report("背包守护：拦截了一次第三方清包"
                        + (caller626ah == null ? "" : "（调用者=" + caller626ah + "）"));
                try {
                    com.terminalbane.core.ActionLedger.record("invClear",
                            "拦下第三方清包" + (caller626ah == null ? "（调用者未知）" : "｜调用者=" + caller626ah));
                } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#1", ignored);}
                // 【修626-AI】拦下之后**把它的物品从我背包里清出去**（用户需求：断根，别一直拦）
                try {
                    // 【2026-10-21 · 专用服定因】不能符号引用 Minecraft：生产专用服会在 Mixin
                    //   preprocess 阶段尝试解析 client 类 ⇒ ClassMetadataNotFoundException 崩启动。
                    //   ClientReflect 在专用服直接返回 null（不加载 client 类）。
                    Object pl626ai = com.terminalbane.core.ClientReflect.player();
                    if (pl626ai instanceof net.minecraft.world.entity.player.Player p) {
                        com.terminalbane.core.ItemQuarantine.purgeFrom(p, caller626ah, "清你的背包", false); // 【修718】反制不要求证据
                    }
                } catch (Throwable ignored) { /* 允许：拿不到客户端玩家时只跳过“清物品”，不影响拦包 */ com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#2", ignored);}
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#3", ignored);}
    }

    /**
     * 【车45DE · 修577】槽位写取证（观测；不改行为）：
     * {@code setItem}（SRG {@code m_6836_}）HEAD ⇒ 2s 节流 + 第三方判定 ⇒
     * {@code [车45DE 写入者取证] 槽位写：setItem(slot=…, …)｜写入者=类#方法:行}。
     */
    @Inject(method = "m_6836_", at = @At("HEAD"), remap = false)
    private void terminalbane$traceSetItem(int slot, net.minecraft.world.item.ItemStack stack, CallbackInfo ci) {
        try {
            String it = (stack == null || stack.isEmpty())
                    ? "空"
                    : ("x" + stack.getCount() + " " + stack.getItem().getClass().getSimpleName());
            com.terminalbane.core.TracePoint.noteThirdParty("槽位写", "setItem(slot=" + slot + ", " + it + ")",
                    "slot", 2000L, com.terminalbane.core.TracePoint.SLOT);
            // 【修718】第三方写槽 ⇒ 记“证据”：后续清包只清证据新鲜（60 秒）的物品，
            //   玩家自己捡的战利品（没有第三方 setItem 调用栈）不再被连带清掉。
            if (com.terminalbane.core.BaneModRegistry.fromThirdParty(
                    com.terminalbane.core.BaneModRegistry.snapshotStack())) {
                com.terminalbane.core.ItemQuarantine.noteSeen(stack);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#4", ignored);}
    }
}
