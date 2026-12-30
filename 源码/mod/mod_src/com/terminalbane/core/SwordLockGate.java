package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261227 · C-B 第二阶段】**锁剑模式**（{@code BaneConfig.swordLock}，默认关）+ 装备槽窄版第三方保护。
 *
 * <p>第一阶段（{@code InventoryGuardMixin}）只拦"第三方调用栈直接清/移自有剑"；本类补的是
 * "玩家容器输入路径"与"装备槽写入路径"上的同步拦截：
 * <ul>
 *   <li>{@code AbstractContainerMenu.clicked} 打开/关闭一个 ThreadLocal 的"玩家容器输入边界"；</li>
 *   <li>{@code Slot.mayPlace}：边界内、受保护玩家把自有剑放进非自己背包的槽位（外部容器/合成格/
 *       末影箱等）⇒ 拒绝（仅锁剑模式开启时）；</li>
 *   <li>{@code Player.setItemSlot}：第三方替换装备槽里的自有剑（窄版，与锁剑开关无关，默认生效）；
 *       锁剑模式开启时，受保护玩家把自有剑放进非手部装备槽 ⇒ 拒绝。主手/副手正常切换、玩家自己把剑
 *       换下/丢弃都不拦。</li>
 * </ul>
 *
 * <p>侧别说明：本类只依赖双端共有的 {@code Player}/{@code Slot}/{@code Inventory}/{@code ItemStack} 与静态配置，
 * 不引用任何客户端专用类；客户端容器预测与服务端走同一判定（服务端始终是最终裁决方），专用服不会加载客户端类。
 *
 * <p>边界与安全阀：
 * <ul>
 *   <li>{@link #shouldBlockMayPlace} 只在玩家点击边界内生效：内部补剑/整理等流程不设边界，天然不受影响；</li>
 *   <li>{@link #runExempt(Runnable)} / {@link #enterExempt()} 提供内部显式豁免（可嵌套）；</li>
 *   <li>任何判定异常一律 fail-open（放行原版）并 {@link SilentWatch#note} 留痕；命中记数 + 限流日志 + 台账。</li>
 * </ul>
 */
public final class SwordLockGate {

    /** {@code Slot.mayPlace}：锁剑模式拦下把自有剑放进外部容器/合成格/末影箱的次数。 */
    public static final AtomicLong BLOCKED_MAYPLACE = new AtomicLong();
    /** {@code Player.setItemSlot}：拦下的总次数（= 第三方替换 + 锁剑非手部槽）。 */
    public static final AtomicLong BLOCKED_SETSLOT = new AtomicLong();
    /** {@code Player.setItemSlot}：其中"第三方替换装备槽自有剑"的次数（锁剑开关无关）。 */
    public static final AtomicLong BLOCKED_SETSLOT_THIRD = new AtomicLong();
    /** {@code Player.setItemSlot}：其中"锁剑模式拦下非手部装备槽放剑"的次数。 */
    public static final AtomicLong BLOCKED_SETSLOT_LOCK = new AtomicLong();

    private static volatile String lastNote = "无";

    /** 玩家容器输入边界：保存上一层玩家，支持嵌套；下一层为空表示没有边界。 */
    private static final ThreadLocal<Boundary> CLICK = new ThreadLocal<Boundary>();

    /** 内部豁免深度（可嵌套；只本线程可见）。 */
    private static final ThreadLocal<int[]> EXEMPT = ThreadLocal.withInitial(() -> new int[1]);

    private SwordLockGate() {
    }

    /** 边界栈节点：player 可以为 null（仍占一层，保证嵌套进出平衡）。 */
    private static final class Boundary {
        final Player player;
        final Boundary prev;

        Boundary(Player player, Boundary prev) {
            this.player = player;
            this.prev = prev;
        }
    }

    // ------------------------------------------------------------------ 判据

    /** 是否为我方剑：非空且注册项等于 {@code TerminalBaneMod.BANE_SWORD}。 */
    public static boolean isOwnSword(ItemStack stack) {
        try {
            return stack != null && !stack.isEmpty() && stack.is(TerminalBaneMod.BANE_SWORD.get());
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#isOwnSword", t);
            return false;
        }
    }

    /** 受保护判据（转调 {@link BaneGuard#protectedNow(Player)}，异常 fail-open 并留痕）。 */
    public static boolean isProtected(Player player) {
        try {
            return player != null && BaneGuard.protectedNow(player);
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#isProtected", t);
            return false;
        }
    }

    // ------------------------------------------------------------------ 玩家点击边界（ThreadLocal，支持嵌套）

    /** 进入玩家容器点击边界；保存上一层的玩家，exitClick 时恢复。 */
    public static void enterClick(Player player) {
        try {
            CLICK.set(new Boundary(player, CLICK.get()));
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#enterClick", t);
        }
    }

    /** 退出玩家容器点击边界并恢复上一层（无边界时安全空操作）。 */
    public static void exitClick() {
        try {
            Boundary cur = CLICK.get();
            if (cur == null) {
                return;
            }
            if (cur.prev == null) {
                CLICK.remove();
            } else {
                CLICK.set(cur.prev);
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#exitClick", t);
        }
    }

    /** 当前线程的玩家点击边界内的玩家；不在边界内返回 null（热路径，无边界时立即返回）。 */
    public static Player currentPlayer() {
        try {
            Boundary cur = CLICK.get();
            return cur == null ? null : cur.player;
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#currentPlayer", t);
            return null;
        }
    }

    // ------------------------------------------------------------------ 内部豁免（ThreadLocal 深度，支持嵌套）

    /** 进入内部豁免区（+1）。 */
    public static void enterExempt() {
        try {
            int[] depth = EXEMPT.get();
            depth[0] = depth[0] + 1;
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#enterExempt", t);
        }
    }

    /** 退出内部豁免区（-1，最低到 0，并清理 ThreadLocal）。 */
    public static void exitExempt() {
        try {
            int[] depth = EXEMPT.get();
            if (depth[0] > 0) {
                depth[0] = depth[0] - 1;
            }
            if (depth[0] <= 0) {
                EXEMPT.remove();
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#exitExempt", t);
        }
    }

    /** 当前线程是否处于内部豁免区。 */
    public static boolean isExempt() {
        try {
            int[] depth = EXEMPT.get();
            return depth != null && depth[0] > 0;
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#isExempt", t);
            return false;
        }
    }

    /** 在内部豁免区内执行一段逻辑（try/finally 保证退出；异常只留痕，不影响后续流程）。 */
    public static void runExempt(Runnable action) {
        if (action == null) {
            return;
        }
        enterExempt();
        try {
            action.run();
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#runExempt", t);
        } finally {
            exitExempt();
        }
    }

    // ------------------------------------------------------------------ 纯判定核心（无 MC 依赖，便于离线自测）

    /**
     * 纯判定核心：{@code Slot.mayPlace} 是否应拦下。
     *
     * @param swordLock        锁剑模式是否开启
     * @param exempt           当前线程是否处于内部豁免区
     * @param clicking         是否存在玩家容器点击边界（当前点击玩家非空）
     * @param protectedPlayer  点击玩家是否受保护
     * @param ownSword         待放入物品是否为我方剑
     * @param ownInventorySlot 目标槽位是否属于该玩家自己的背包（{@code Inventory.player == 点击玩家}）
     * @return true = 拦下本次放置
     */
    public static boolean decideMayPlace(boolean swordLock, boolean exempt, boolean clicking,
                                         boolean protectedPlayer, boolean ownSword, boolean ownInventorySlot) {
        return swordLock && !exempt && clicking && protectedPlayer && ownSword && !ownInventorySlot;
    }

    /**
     * 纯判定核心：第三方替换装备槽里的自有剑（窄版保护，与锁剑开关无关但尊重内部豁免）。
     *
     * @param exempt       当前线程是否处于内部豁免区
     * @param oldOwnSword  槽位旧值是否为我方剑
     * @param newOwnSword  写入的新值是否为我方剑
     * @param thirdParty   调用栈第一帧非框架类是否来自第三方
     */
    public static boolean decideNarrowReplace(boolean exempt, boolean oldOwnSword, boolean newOwnSword,
                                             boolean thirdParty) {
        return !exempt && oldOwnSword && !newOwnSword && thirdParty;
    }

    /**
     * 纯判定核心：锁剑模式下受保护玩家把自有剑放进非手部装备槽。
     *
     * @param swordLock       锁剑模式是否开启
     * @param exempt          当前线程是否处于内部豁免区
     * @param newOwnSword     写入的新值是否为我方剑
     * @param protectedPlayer 玩家是否受保护
     * @param handSlot        目标是否手部槽（主手/副手）
     */
    public static boolean decideLockEquip(boolean swordLock, boolean exempt, boolean newOwnSword,
                                          boolean protectedPlayer, boolean handSlot) {
        return swordLock && !exempt && newOwnSword && protectedPlayer && !handSlot;
    }

    /** 纯判定核心：{@code Player.setItemSlot} 是否应拦下（第三方替换 ∪ 锁剑非手部槽）。 */
    public static boolean decideSetItemSlot(boolean swordLock, boolean exempt, boolean oldOwnSword, boolean newOwnSword,
                                            boolean thirdParty, boolean protectedPlayer, boolean handSlot) {
        return decideNarrowReplace(exempt, oldOwnSword, newOwnSword, thirdParty)
                || decideLockEquip(swordLock, exempt, newOwnSword, protectedPlayer, handSlot);
    }

    // ------------------------------------------------------------------ Slot.mayPlace 判定

    /**
     * 槽位放置判定（仅在玩家容器点击边界内生效）。
     *
     * <p>命中条件：锁剑模式开 + 非豁免 + 当前点击玩家非空且受保护 + 待放物品是自有剑 +
     * 槽位容器不是该玩家自己的 {@link Inventory}。外部容器/合成格/末影箱一律拦。
     * 全部异常 fail-open 返回 false。
     */
    public static boolean shouldBlockMayPlace(Slot slot, ItemStack stack) {
        try {
            Player clicker = currentPlayer();
            if (clicker == null) {
                return false; // 热路径：不在玩家点击边界内（内部补剑/整理等流程）
            }
            if (!BaneConfig.swordLock) {
                return false;
            }
            if (slot == null || stack == null) {
                return false;
            }
            boolean exempt = isExempt();
            boolean ownSword = isOwnSword(stack);
            Object container = slot.container;
            boolean ownInventory = container instanceof Inventory inv && inv.player == clicker;
            boolean prot = !exempt && ownSword && !ownInventory && isProtected(clicker);
            if (!decideMayPlace(true, exempt, true, prot, ownSword, ownInventory)) {
                return false;
            }
            String who = playerLabel(clicker);
            String box = containerLabel(container);
            BLOCKED_MAYPLACE.incrementAndGet();
            lastNote = "放剑入外部容器｜玩家=" + who + "｜容器=" + box;
            report("swordLock:place",
                    "锁剑模式：拦下把自有剑放入外部容器/合成格/末影箱（玩家=" + who + "，容器=" + box + "）");
            ledger("拦下把自有剑放入外部容器｜玩家=" + who + "｜容器=" + box);
            return true;
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#shouldBlockMayPlace", t);
            return false;
        }
    }

    // ------------------------------------------------------------------ Player.setItemSlot 判定

    /**
     * 装备槽写入判定（{@code Player.setItemSlot} HEAD 调用）。
     *
     * <p>两条独立分支：
     * <ol>
     *   <li><b>窄版第三方替换</b>（与 {@code swordLock} 开关无关）：旧值是自有剑、新值不是自有剑、
     *       {@code SpillGate.thirdPartyCaller() != null} ⇒ 拦；</li>
     *   <li><b>锁剑模式</b>：开关开、受保护玩家、新值是自有剑、目标是头/胸/腿/脚等非手部装备槽 ⇒ 拦。
     *       主手/副手（{@code HAND}）以及玩家自己把剑换下/丢弃都放行。</li>
     * </ol>
     * 内部豁免（{@link #runExempt}）对两条分支都生效；全部异常 fail-open 返回 false。
     */
    public static boolean shouldBlockSetItemSlot(Player player, EquipmentSlot slot, ItemStack newStack,
                                                 ItemStack current) {
        try {
            if (player == null || slot == null) {
                return false;
            }
            if (isExempt()) {
                return false;
            }
            boolean oldOwn = isOwnSword(current);
            boolean newOwn = isOwnSword(newStack);
            boolean handSlot = slot.getType() == EquipmentSlot.Type.HAND;
            boolean third = false;
            String caller = null;
            if (oldOwn && !newOwn) {
                caller = SpillGate.thirdPartyCaller();
                third = caller != null;
            }
            boolean lock = BaneConfig.swordLock;
            boolean prot = false;
            if (lock && newOwn && !handSlot) {
                prot = isProtected(player);
            }
            if (!decideSetItemSlot(lock, false, oldOwn, newOwn, third, prot, handSlot)) {
                return false;
            }
            String who = playerLabel(player);
            BLOCKED_SETSLOT.incrementAndGet();
            if (third) {
                BLOCKED_SETSLOT_THIRD.incrementAndGet();
                lastNote = "第三方替换装备槽剑｜玩家=" + who + "｜槽=" + slot.name();
                report("swordLock:setItemSlot",
                        "锁剑/剑槽守护：拦下第三方替换装备槽中的自有剑（调用者=" + caller
                                + "，玩家=" + who + "，槽=" + slot.name() + "）");
                ledger("拦下第三方替换装备槽中的自有剑｜玩家=" + who
                        + "｜槽=" + slot.name() + "｜调用者=" + caller);
            } else {
                BLOCKED_SETSLOT_LOCK.incrementAndGet();
                lastNote = "锁剑：非手部槽放剑｜玩家=" + who + "｜槽=" + slot.name();
                report("swordLock:setItemSlot",
                        "锁剑模式：拦下把自有剑放入非手部装备槽（玩家=" + who + "，槽=" + slot.name() + "）");
                ledger("拦下把自有剑放入非手部装备槽｜玩家=" + who + "｜槽=" + slot.name());
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#shouldBlockSetItemSlot", t);
            return false;
        }
    }

    // ------------------------------------------------------------------ 观测 / 日志

    private static String playerLabel(Player player) {
        try {
            return player == null ? "?" : player.getScoreboardName();
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#playerLabel", t);
            return "?";
        }
    }

    private static String containerLabel(Object container) {
        try {
            return container == null ? "?" : container.getClass().getSimpleName();
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#containerLabel", t);
            return "?";
        }
    }

    private static void report(String key, String msg) {
        try {
            GuardEvents.reportThrottled(key, msg);
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#report", t);
        }
    }

    private static void ledger(String msg) {
        try {
            ActionLedger.record("swordLock", msg);
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#ledger", t);
        }
    }

    /** 一行摘要（自检/诊断页用）。 */
    public static String line() {
        try {
            return "锁剑=" + (BaneConfig.swordLock ? "开" : "关")
                    + "｜放剑拦截=" + BLOCKED_MAYPLACE.get()
                    + "｜装备槽拦截=" + BLOCKED_SETSLOT.get()
                    + "（第三方替换=" + BLOCKED_SETSLOT_THIRD.get()
                    + "/非手部=" + BLOCKED_SETSLOT_LOCK.get() + "）"
                    + "｜最近：" + lastNote;
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#line", t);
            return "锁剑统计=?";
        }
    }

    /** 清空统计（不动线程边界/豁免栈；自测与诊断用）。 */
    public static void reset() {
        try {
            BLOCKED_MAYPLACE.set(0L);
            BLOCKED_SETSLOT.set(0L);
            BLOCKED_SETSLOT_THIRD.set(0L);
            BLOCKED_SETSLOT_LOCK.set(0L);
            lastNote = "无";
        } catch (Throwable t) {
            SilentWatch.note("SwordLockGate#reset", t);
        }
    }
}
