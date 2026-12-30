package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * 【20261227】SwordLockGate 离线自测：纯判定矩阵 + 桩集成（不启动游戏）。
 *
 * <p>覆盖：锁剑开关关/开、是否受保护、自有剑/普通物品、自己背包槽/外部容器槽、点击边界
 * （含嵌套与 null）、内部豁免（含 runExempt 异常恢复）、第三方替换装备槽剑、非手部槽放剑、
 * 主手/副手正常切换放行、日志异常不影响拦截、判定异常 fail-open + SilentWatch、line()/reset()。
 */
public final class SwordLockSelfTest {

    private static int passed = 0;

    private SwordLockSelfTest() {
    }

    public static void main(String[] args) {
        try {
            pureDecisionMatrix();
            boundaryAndExemption();
            mayPlaceIntegration();
            setItemSlotIntegration();
            failOpenMatrix();
            statsLineAndReset();
            System.out.println("[SwordLockSelfTest] PASS " + passed + " checks");
        } catch (Throwable t) {
            System.err.println("[SwordLockSelfTest] FAIL after " + passed + " checks: " + t);
            t.printStackTrace();
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ 断言

    private static void check(boolean cond, String what) {
        if (!cond) {
            throw new AssertionError(what);
        }
        passed++;
    }

    private static void eq(long actual, long expected, String what) {
        if (actual != expected) {
            throw new AssertionError(what + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    // ------------------------------------------------------------------ 夹具

    private static void resetAll() {
        BaneConfig.swordLock = false;
        BaneGuard.reset();
        SpillGate.reset();
        SilentWatch.reset();
        GuardEvents.reset();
        ActionLedger.reset();
        ItemStack.reset();
        SwordLockGate.reset();
        for (int i = 0; i < 8; i++) {
            SwordLockGate.exitClick();
        }
        for (int i = 0; i < 8 && SwordLockGate.isExempt(); i++) {
            SwordLockGate.exitExempt();
        }
    }

    private static ItemStack sword() {
        return new ItemStack(TerminalBaneMod.BANE_SWORD.get(), 1);
    }

    private static ItemStack dirt() {
        return new ItemStack("普通物品", 5);
    }

    // ------------------------------------------------------------------ 纯判定矩阵

    private static void pureDecisionMatrix() {
        // decideMayPlace：只有全部条件齐备才拦
        check(SwordLockGate.decideMayPlace(true, false, true, true, true, false), "mayPlace: all conditions");
        check(!SwordLockGate.decideMayPlace(false, false, true, true, true, false), "mayPlace: lock off");
        check(!SwordLockGate.decideMayPlace(true, true, true, true, true, false), "mayPlace: exempt");
        check(!SwordLockGate.decideMayPlace(true, false, false, true, true, false), "mayPlace: no click boundary");
        check(!SwordLockGate.decideMayPlace(true, false, true, false, true, false), "mayPlace: not protected");
        check(!SwordLockGate.decideMayPlace(true, false, true, true, false, false), "mayPlace: not own sword");
        check(!SwordLockGate.decideMayPlace(true, false, true, true, true, true), "mayPlace: own inventory slot");

        // decideNarrowReplace：与锁剑开关无关；豁免优先
        check(SwordLockGate.decideNarrowReplace(false, true, false, true), "narrow: sword -> non-sword by third party");
        check(!SwordLockGate.decideNarrowReplace(true, true, false, true), "narrow: exempt");
        check(!SwordLockGate.decideNarrowReplace(false, false, false, true), "narrow: old not sword");
        check(!SwordLockGate.decideNarrowReplace(false, true, true, true), "narrow: new still sword");
        check(!SwordLockGate.decideNarrowReplace(false, true, false, false), "narrow: not third party");

        // decideLockEquip：仅非手部槽 + 受保护 + 自有剑 + 非豁免
        check(SwordLockGate.decideLockEquip(true, false, true, true, false), "lockEquip: non-hand sword protected");
        check(!SwordLockGate.decideLockEquip(false, false, true, true, false), "lockEquip: lock off");
        check(!SwordLockGate.decideLockEquip(true, true, true, true, false), "lockEquip: exempt");
        check(!SwordLockGate.decideLockEquip(true, false, false, true, false), "lockEquip: not sword");
        check(!SwordLockGate.decideLockEquip(true, false, true, false, false), "lockEquip: not protected");
        check(!SwordLockGate.decideLockEquip(true, false, true, true, true), "lockEquip: hand slot allowed");

        // decideSetItemSlot：两条分支的并集
        check(SwordLockGate.decideSetItemSlot(false, false, true, false, true, false, true),
                "setItemSlot: narrow blocks even when lock off and hand slot");
        check(SwordLockGate.decideSetItemSlot(true, false, false, true, false, true, false),
                "setItemSlot: lock blocks non-hand sword");
        check(!SwordLockGate.decideSetItemSlot(true, false, false, true, false, true, true),
                "setItemSlot: lock allows hand sword");
        check(!SwordLockGate.decideSetItemSlot(true, false, true, false, false, true, true),
                "setItemSlot: player normal swap allowed");
        check(!SwordLockGate.decideSetItemSlot(true, true, true, false, true, true, false),
                "setItemSlot: exempt");
        check(!SwordLockGate.decideSetItemSlot(false, false, true, false, false, false, true),
                "setItemSlot: lock off narrow needs third party");
    }

    // ------------------------------------------------------------------ 边界 / 豁免

    private static void boundaryAndExemption() {
        resetAll();
        Player a = new Player("A");
        Player b = new Player("B");

        check(SwordLockGate.currentPlayer() == null, "boundary: none initially");
        SwordLockGate.enterClick(a);
        check(SwordLockGate.currentPlayer() == a, "boundary: enter A");
        SwordLockGate.enterClick(b);
        check(SwordLockGate.currentPlayer() == b, "boundary: nested B on top");
        SwordLockGate.exitClick();
        check(SwordLockGate.currentPlayer() == a, "boundary: exit restores A");
        SwordLockGate.enterClick(null);
        check(SwordLockGate.currentPlayer() == null, "boundary: null layer shadows outer");
        SwordLockGate.exitClick();
        check(SwordLockGate.currentPlayer() == a, "boundary: exit null layer restores A");
        SwordLockGate.exitClick();
        check(SwordLockGate.currentPlayer() == null, "boundary: outer exit clears");
        SwordLockGate.exitClick();
        check(SwordLockGate.currentPlayer() == null, "boundary: extra exit is safe");

        check(!SwordLockGate.isExempt(), "exempt: false initially");
        SwordLockGate.enterExempt();
        SwordLockGate.enterExempt();
        SwordLockGate.exitExempt();
        check(SwordLockGate.isExempt(), "exempt: nested depth still > 0 after one exit");
        SwordLockGate.exitExempt();
        check(!SwordLockGate.isExempt(), "exempt: cleared after matching exits");
        SwordLockGate.exitExempt();
        check(!SwordLockGate.isExempt(), "exempt: extra exit is safe");

        SilentWatch.reset();
        final boolean[] seen = new boolean[1];
        SwordLockGate.runExempt(() -> {
            seen[0] = SwordLockGate.isExempt();
            throw new IllegalStateException("stub-runexempt-boom");
        });
        check(seen[0], "runExempt: exempt inside");
        check(!SwordLockGate.isExempt(), "runExempt: restores after exception");
        check(SilentWatch.hasNote("SwordLockGate#runExempt"), "runExempt: exception noted");
        SwordLockGate.runExempt(null);
        check(!SwordLockGate.isExempt(), "runExempt: null action safe");
    }

    // ------------------------------------------------------------------ Slot.mayPlace 集成

    private static void mayPlaceIntegration() {
        resetAll();
        Player p = new Player("P1");
        Slot ownSlot = new Slot(new Inventory(p));
        Container external = new Container() { };
        Slot externalSlot = new Slot(external);
        ItemStack sword = sword();
        ItemStack normal = dirt();

        BaneGuard.protectedValue = true;
        BaneConfig.swordLock = false;
        check(!SwordLockGate.shouldBlockMayPlace(externalSlot, sword), "mayPlace: no boundary => allow");
        SwordLockGate.enterClick(p);
        check(!SwordLockGate.shouldBlockMayPlace(externalSlot, sword), "mayPlace: lock off => allow");
        eq(BaneGuard.protectedCalls, 0, "mayPlace: lock off skips protectedNow");
        BaneConfig.swordLock = true;
        check(!SwordLockGate.shouldBlockMayPlace(ownSlot, sword), "mayPlace: own inventory slot => allow");
        check(!SwordLockGate.shouldBlockMayPlace(externalSlot, normal), "mayPlace: normal item => allow");
        eq(BaneGuard.protectedCalls, 0, "mayPlace: own slot / normal item skip protectedNow");
        BaneGuard.protectedValue = false;
        check(!SwordLockGate.shouldBlockMayPlace(externalSlot, sword), "mayPlace: unprotected => allow");
        BaneGuard.protectedValue = true;

        check(SwordLockGate.shouldBlockMayPlace(externalSlot, sword), "mayPlace: protected external slot => block");
        eq(SwordLockGate.BLOCKED_MAYPLACE.get(), 1L, "mayPlace: BLOCKED_MAYPLACE=1");
        check(SwordLockGate.line().contains("放剑拦截=1"), "mayPlace: line shows count");
        check(GuardEvents.hasReport("swordLock:place|"), "mayPlace: reportThrottled key");
        check(ActionLedger.hasRecord("swordLock|"), "mayPlace: ActionLedger tag");
        check(ActionLedger.hasRecord("swordLock|拦下把自有剑放入外部容器"), "mayPlace: ledger text");
        check(SilentWatch.notes.isEmpty(), "mayPlace: no SilentWatch on normal block");

        SwordLockGate.enterExempt();
        check(!SwordLockGate.shouldBlockMayPlace(externalSlot, sword), "mayPlace: exempt => allow");
        SwordLockGate.exitExempt();

        check(!SwordLockGate.shouldBlockMayPlace(null, sword), "mayPlace: null slot safe");
        check(!SwordLockGate.shouldBlockMayPlace(externalSlot, null), "mayPlace: null stack safe");

        SwordLockGate.enterClick(new Player("P2"));
        check(SwordLockGate.shouldBlockMayPlace(externalSlot, sword), "mayPlace: nested clicker protected => block");
        SwordLockGate.exitClick();
        check(SwordLockGate.currentPlayer() == p, "mayPlace: nested exit restores P1");
        SwordLockGate.exitClick();
        check(SwordLockGate.currentPlayer() == null, "mayPlace: boundary cleared");
        check(!SwordLockGate.shouldBlockMayPlace(externalSlot, sword), "mayPlace: after exit => allow");
        SwordLockGate.enterClick(null);
        check(!SwordLockGate.shouldBlockMayPlace(externalSlot, sword), "mayPlace: null clicker => allow");
        SwordLockGate.exitClick();
    }

    // ------------------------------------------------------------------ Player.setItemSlot 集成

    private static void setItemSlotIntegration() {
        resetAll();
        Player p = new Player("P1");
        BaneGuard.protectedValue = true;
        ItemStack sword = sword();
        ItemStack normal = dirt();

        // 锁剑关：玩家自己在主手换下剑（非第三方）放行
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, normal, sword),
                "setItemSlot: lock off normal swap allowed");
        eq(SpillGate.lookups, 1, "setItemSlot: narrow branch looked up caller once");

        // 锁剑关：第三方替换旧剑（含手部槽）也拦
        SpillGate.caller = "tbtest#evil";
        check(SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, normal, sword),
                "setItemSlot: third-party swap out blocked");
        eq(SwordLockGate.BLOCKED_SETSLOT.get(), 1L, "setItemSlot: total=1");
        eq(SwordLockGate.BLOCKED_SETSLOT_THIRD.get(), 1L, "setItemSlot: third=1");
        eq(SwordLockGate.BLOCKED_SETSLOT_LOCK.get(), 0L, "setItemSlot: lock=0");
        check(GuardEvents.hasReport("swordLock:setItemSlot|"), "setItemSlot: report key");
        check(ActionLedger.hasRecord("swordLock|"), "setItemSlot: ledger tag");
        check(ActionLedger.hasRecord("swordLock|拦下第三方替换装备槽中的自有剑"), "setItemSlot: third ledger text");

        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, sword, sword),
                "setItemSlot: third-party same sword allowed");
        check(SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, ItemStack.EMPTY, sword),
                "setItemSlot: third-party empties sword blocked");
        eq(SwordLockGate.BLOCKED_SETSLOT_THIRD.get(), 2L, "setItemSlot: third=2");

        int lookupsBefore = SpillGate.lookups;
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, normal, normal),
                "setItemSlot: third-party normal item allowed");
        eq(SpillGate.lookups, lookupsBefore, "setItemSlot: old non-sword skips caller lookup");

        // 锁剑开：受保护玩家把剑放进非手部槽 ⇒ 拦
        SpillGate.caller = null;
        BaneConfig.swordLock = true;
        check(SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.HEAD, sword, ItemStack.EMPTY),
                "setItemSlot: lock head blocked");
        check(SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.CHEST, sword, normal),
                "setItemSlot: lock chest over normal blocked");
        eq(SwordLockGate.BLOCKED_SETSLOT_LOCK.get(), 2L, "setItemSlot: lock=2");
        check(SwordLockGate.line().contains("非手部=2"), "setItemSlot: line shows lock count");
        check(ActionLedger.hasRecord("swordLock|拦下把自有剑放入非手部装备槽"), "setItemSlot: lock ledger text");

        // 主手/副手正常切换、玩家自己把剑换下/丢弃：放行
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, sword, ItemStack.EMPTY),
                "setItemSlot: lock mainhand equip allowed");
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.OFFHAND, sword, normal),
                "setItemSlot: lock offhand equip allowed");
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, normal, sword),
                "setItemSlot: lock player switch out allowed");
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, ItemStack.EMPTY, sword),
                "setItemSlot: lock player drop sword allowed");
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.OFFHAND, ItemStack.EMPTY, sword),
                "setItemSlot: lock offhand switch allowed");

        // 未受保护 / 普通物品 / 豁免
        BaneGuard.protectedValue = false;
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.HEAD, sword, ItemStack.EMPTY),
                "setItemSlot: lock unprotected head allowed");
        BaneGuard.protectedValue = true;
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.LEGS, normal, ItemStack.EMPTY),
                "setItemSlot: lock non-sword armor allowed");
        SwordLockGate.enterExempt();
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.HEAD, sword, ItemStack.EMPTY),
                "setItemSlot: exempt lock allowed");
        SpillGate.caller = "tbtest#evil";
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, normal, sword),
                "setItemSlot: exempt third-party replacement allowed");
        SwordLockGate.exitExempt();
        SpillGate.caller = null;

        // null 安全
        check(!SwordLockGate.shouldBlockSetItemSlot(null, EquipmentSlot.HEAD, sword, ItemStack.EMPTY),
                "setItemSlot: null player safe");
        check(!SwordLockGate.shouldBlockSetItemSlot(p, null, sword, ItemStack.EMPTY),
                "setItemSlot: null slot safe");
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.HEAD, null, sword),
                "setItemSlot: null new stack with lock allowed");
        SpillGate.caller = "tbtest#evil";
        check(SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, null, sword),
                "setItemSlot: third-party null new stack blocked");
        SpillGate.caller = null;
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, sword, sword),
                "setItemSlot: same sword mainhand allowed");
    }

    // ------------------------------------------------------------------ 异常 fail-open / 日志失败不影响拦截

    private static void failOpenMatrix() {
        Player p = new Player("P1");
        Container external = new Container() { };

        // protectedNow 抛异常 ⇒ fail-open + 留痕
        resetAll();
        BaneConfig.swordLock = true;
        BaneGuard.protectedValue = true;
        SwordLockGate.enterClick(p);
        BaneGuard.throwOnProtected = true;
        SilentWatch.reset();
        check(!SwordLockGate.shouldBlockMayPlace(new Slot(external), sword()),
                "fail-open: protectedNow throws");
        check(SilentWatch.hasNote("SwordLockGate#isProtected"), "fail-open: protectedNow noted");
        eq(GuardEvents.reports.size(), 0, "fail-open: protectedNow throws -> no report");
        BaneGuard.reset();
        SwordLockGate.exitClick();

        // 物品判据抛异常 ⇒ fail-open + 留痕
        resetAll();
        BaneConfig.swordLock = true;
        BaneGuard.protectedValue = true;
        SwordLockGate.enterClick(p);
        ItemStack bad = sword();
        ItemStack.throwOnIs = true;
        SilentWatch.reset();
        check(!SwordLockGate.shouldBlockMayPlace(new Slot(external), bad),
                "fail-open: isOwnSword throws");
        check(SilentWatch.hasNote("SwordLockGate#isOwnSword"), "fail-open: isOwnSword noted");
        ItemStack.reset();
        SwordLockGate.exitClick();

        // 第三方调用栈判定抛异常 ⇒ fail-open + 留痕
        resetAll();
        SpillGate.throwOnLookup = true;
        SilentWatch.reset();
        check(!SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.MAINHAND, dirt(), sword()),
                "fail-open: thirdPartyCaller throws");
        check(SilentWatch.hasNote("SwordLockGate#shouldBlockSetItemSlot"),
                "fail-open: shouldBlockSetItemSlot noted");
        SpillGate.reset();

        // 日志异常不能把已决定的拦截变成放行
        resetAll();
        BaneConfig.swordLock = true;
        BaneGuard.protectedValue = true;
        SwordLockGate.enterClick(p);
        GuardEvents.throwOnReport = true;
        ActionLedger.throwOnRecord = true;
        SilentWatch.reset();
        check(SwordLockGate.shouldBlockMayPlace(new Slot(external), sword()),
                "logging failure: mayPlace still blocks");
        check(SilentWatch.hasNote("SwordLockGate#report"), "logging failure: report noted");
        check(SilentWatch.hasNote("SwordLockGate#ledger"), "logging failure: ledger noted");
        GuardEvents.reset();
        ActionLedger.reset();
        SwordLockGate.exitClick();

        resetAll();
        BaneConfig.swordLock = true;
        BaneGuard.protectedValue = true;
        GuardEvents.throwOnReport = true;
        ActionLedger.throwOnRecord = true;
        SilentWatch.reset();
        check(SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.HEAD, sword(), ItemStack.EMPTY),
                "logging failure: setItemSlot still blocks");
        check(SilentWatch.hasNote("SwordLockGate#report"), "logging failure: setItemSlot report noted");
        check(SilentWatch.hasNote("SwordLockGate#ledger"), "logging failure: setItemSlot ledger noted");
        GuardEvents.reset();
        ActionLedger.reset();
    }

    // ------------------------------------------------------------------ line() / reset()

    private static void statsLineAndReset() {
        resetAll();
        Player p = new Player("P1");
        Container external = new Container() { };
        BaneConfig.swordLock = true;
        BaneGuard.protectedValue = true;
        SwordLockGate.enterClick(p);
        check(SwordLockGate.shouldBlockMayPlace(new Slot(external), sword()), "stats: mayPlace block");
        SwordLockGate.exitClick();
        check(SwordLockGate.shouldBlockSetItemSlot(p, EquipmentSlot.HEAD, sword(), ItemStack.EMPTY),
                "stats: setItemSlot block");

        String line = SwordLockGate.line();
        check(line.contains("锁剑=开"), "line: shows lock on");
        check(line.contains("放剑拦截=1"), "line: mayPlace=1");
        check(line.contains("装备槽拦截=1"), "line: setItemSlot=1");
        check(line.contains("第三方替换=0"), "line: third=0");
        check(line.contains("非手部=1"), "line: lock=1");
        check(line.contains("最近："), "line: has last note");

        SwordLockGate.reset();
        eq(SwordLockGate.BLOCKED_MAYPLACE.get(), 0L, "reset: mayPlace");
        eq(SwordLockGate.BLOCKED_SETSLOT.get(), 0L, "reset: setItemSlot");
        eq(SwordLockGate.BLOCKED_SETSLOT_THIRD.get(), 0L, "reset: third");
        eq(SwordLockGate.BLOCKED_SETSLOT_LOCK.get(), 0L, "reset: lock");
        check(SwordLockGate.line().contains("最近：无"), "reset: last note cleared");
        BaneConfig.swordLock = false;
        check(SwordLockGate.line().contains("锁剑=关"), "line: shows lock off");
    }
}
