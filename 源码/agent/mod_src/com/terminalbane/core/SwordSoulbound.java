package com.terminalbane.core;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/** P2：轻量剑绑定；只恢复本局曾确认拥有过的我方剑，不凭空给陌生玩家发剑。 */
public final class SwordSoulbound {
    /** 【修806】守卫容器：外部 clear()/迭代删除一律拒绝，换局走 reset()。 */
    private static final GuardedSet<UUID> BOUND = new GuardedSet<UUID>();
    private SwordSoulbound() {}

    public static void remember(ServerPlayer p) {
        // 【修1080】解除 swordGuard 连带：旧版 remember 检查 DefenseSeal.swordGuard()，关「窄窗写回」
        //   会连带关掉魂绑身份 ⇒ 免死判据 hasPact（PlayerLifecycleCoordinator）与 protectedNow（BaneGuard）
        //   少一条腿——开关连带面用户不知情。魂绑只是记录「本局持过剑」的 GuardedSet，记录本身无风险，
        //   调用方都是低频生命周期点（登录/复活/锚定），不受窄窗写回的节流影响。
        if (p == null) return;
        try {
            for (ItemStack s : p.getInventory().items) {
                if (s != null && !s.isEmpty() && s.getItem() instanceof com.terminalbane.item.BaneSwordItem) {
                    BOUND.add(p.getUUID());
                    return;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordSoulbound.remember", t);
        }
    }

    public static boolean restore(ServerPlayer p) {
        if (p == null || !BOUND.contains(p.getUUID()) || !DefenseSeal.swordGuard()) return false;
        try {
            for (ItemStack s : p.getInventory().items) {
                if (s != null && !s.isEmpty() && s.getItem() instanceof com.terminalbane.item.BaneSwordItem) return false;
            }
            ItemStack sword = new ItemStack(com.terminalbane.TerminalBaneMod.BANE_SWORD.get());
            if (p.getInventory().add(sword)) {
                p.inventoryMenu.sendAllDataToRemote();
                GuardEvents.reportThrottled("soulbound:" + p.getUUID(), "剑绑定：复活/登录后恢复我方剑并同步客户端");
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordSoulbound.restore", t);
        }
        return false;
    }

    /**
     * 【修683】本局**曾确认持有我方剑**的玩家（只读查询）。
     *
     * <p>为什么需要它：对手处置玩家的第一步常常是**把剑/背包清掉**（14:19 局：
     * 修260「无剑｜消失现场 0=air,2=air」、背包被换成 DeathInventory）。而血量复位的判据
     * 原来挂在"此刻是否持剑"上 ⇒ 一旦剑被夺走，判据立刻为假，真血槽被写成 0 也不复位
     * （14:19:58 诊断：真血槽=0.0｜最大生命=20.0｜移除态=null｜实际类=ServerPlayer）。
     * 魂绑记录的是"这个玩家本局拥有过剑"，与此刻手上有没有剑无关 —— 正是这里该用的身份。
     */
    /**
     * 【修1016】别名化：换过 UUID 的玩家（entity uuid 与 profile uuid 不一致）仍认契约。
     *
     * <p>原来只查一个 UUID：对手模组把假人/玩家的 UUID 换掉，`BOUND.contains(id)` 立刻为假 ⇒
     * 魂绑保护、死亡免疫、夺剑后的复位全部同时失效（22:19 那局"真血槽=0 不复位"就是这一类）。
     * 现在把 `Identity.aliasesOf(id)` 里所有别名都查一遍——8 个调用点不用改，语义统一。
     */
    public static boolean isBound(UUID id) {
        if (id == null) {
            return false;
        }
        if (BOUND.contains(id)) {
            return true;
        }
        try {
            for (UUID alias : com.terminalbane.core.Identity.aliasesOf(id)) {
                if (alias != null && !alias.equals(id) && BOUND.contains(alias)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordSoulbound.isBound", t);
        }
        return false;
    }

    public static void clear(UUID id) {
        if (!CallerGuard.isImmediateInternalCaller()) {
            CallerGuard.report("SwordSoulbound.clear", "外部清空魂绑");
            return;
        }
        if (id != null) BOUND.remove(id);
    }

    public static void clearAll() {
        if (!CallerGuard.isImmediateInternalCaller()) {
            CallerGuard.report("SwordSoulbound.clearAll", "外部清空魂绑");
            return;
        }
        BOUND.reset();
    }
}
