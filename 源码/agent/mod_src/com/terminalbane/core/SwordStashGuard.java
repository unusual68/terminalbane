package com.terminalbane.core;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.terminalbane.TerminalBaneMod;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/**
 * 【P0 · 2026-10-19】**「剑可能被正常存起来了」的统一判据**——补剑/写回前的最后一道闸。
 *
 * <p><b>为什么需要</b>：{@link SwordGuard}（佩剑守护）与 {@code BaneGuard.refillTick}（补剑）
 * 原来各自用「背包里没有 + 附近没有掉落物」推断“剑被第三方清了”。但**缺剑 ≠ 被清剑**：
 * <ul>
 *   <li>把剑放进箱子/熔炉/末影箱/交易槽 —— 背包里没有、地上也没有 ⇒ 旧判据会**凭空写回一把**（复制）；</li>
 *   <li>放进展示框（右键放，不经过容器菜单）—— 同上；</li>
 *   <li>存入后关闭界面，下一拍扫描时容器已关 —— 只看“当前是否开着容器”也会漏。</li>
 * </ul>
 * <p><b>刀法</b>：把“可能被正常存起来”的所有客观形态收成一处，两个调用点共用同一判据：
 * <ol>
 *   <li>正开着容器（{@code containerMenu != inventoryMenu}）⇒ 立即记为“最近动过容器”；</li>
 *   <li>最近 {@link #CONTAINER_GRACE_MS} 内动过容器（覆盖“存完就关界面”的竞态）；</li>
 *   <li>创造模式（玩家自己清包是正常操作，不去跟玩家对着干）；</li>
 *   <li>背包（含副手/护甲槽）里已有本剑；</li>
 *   <li>16 格内有**自己丢的**剑（{@code ItemEntity.getOwner() == 自己}）；</li>
 *   <li>3 格内有任何本剑掉落（原判据，保留）；</li>
 *   <li>8 格内的展示框里挂着本剑（{@link ItemFrame}）。</li>
 * </ol>
 * <p><b>失败方向</b>：判定异常 ⇒ 保守返回 true（**宁可不补一次，也不复制一把**）并记 {@link SilentWatch}。
 *
 * <p>判据全是**状态**，不点名任何第三方 mod；不写背包、不生成物品，纯查询。
 */
public final class SwordStashGuard {

    /** 最近一次“动过容器”的记忆（UUID → 关闭后的时刻也用这个时间）。 */
    private static final com.terminalbane.core.CanonicalMap<Long> LAST_CONTAINER = new com.terminalbane.core.CanonicalMap<Long>();
    /** 关掉容器后的宽限期：覆盖“存完剑 → 关界面 → 下一拍扫描”的竞态。 */
    private static final long CONTAINER_GRACE_MS = 5000L;

    private SwordStashGuard() {
    }

    /**
     * 剑是否**可能**被玩家正常存到了别处（容器/背包/掉落/展示框/创造模式）。
     *
     * @return true = 不要补剑、不要写回（否则会复制/覆盖）
     */
    /**
     * 【修1084】硬闸（容器宽限 / 创造模式）：补剑**永远**要守的两条，无论顶替签名与否。
     *  供 SwordGuard 的「剑顶替签名」路径单独调用 —— 那条路径不再遵守
     *  ⑤⑥（脚边掉落豁免，掉落本身就是对手顶替手法的一部分），但硬闸不可绕。
     */
    public static boolean containerOrCreative(ServerPlayer sp) {
        if (sp == null) {
            return true;
        }
        try {
            long now = TrustedClock.monoMillis();
            // ① 正开着容器 ⇒ 剑可能就在里面
            try {
                if (sp.containerMenu != null && sp.containerMenu != sp.inventoryMenu) {
                    LAST_CONTAINER.put(sp.getUUID(), Long.valueOf(now));
                    return true;
                }
            } catch (Throwable ignored) {
                return true; // 读不到菜单 ⇒ 保守不补
            }
            // ② 刚关掉容器（5 秒宽限）
            Long t = LAST_CONTAINER.get(sp.getUUID());
            if (t != null && now - t.longValue() < CONTAINER_GRACE_MS) {
                return true;
            }
            // ③ 创造模式：玩家自己能清包/扔包，补剑只会变成“无限刷剑”
            try {
                if (sp.isCreative()) {
                    return true;
                }
            } catch (Throwable ignored) {
                /* 允许：读不到模式就继续走后面的客观判据 */
            }
            return false;
        } catch (Throwable t) {
            try {
                SilentWatch.note("SwordStashGuard.containerOrCreative", t);
            } catch (Throwable ignored) {
            }
            return true; // 判定异常 ⇒ 保守不补
        }
    }

    public static boolean looksStored(ServerPlayer sp) {
        if (sp == null) {
            return true;
        }
        try {
            long now = TrustedClock.monoMillis();
            // 【修1084】①②③ 收口到 containerOrCreative（同一判据两个入口共用，防漂移）
            if (containerOrCreative(sp)) {
                return true;
            }
            // ④ 背包（含副手/护甲槽）已有一把
            Inventory inv = sp.getInventory();
            if (inv != null) {
                int size = inv.getContainerSize();
                for (int i = 0; i < size; i++) {
                    if (isSword(inv.getItem(i))) {
                        return true;
                    }
                }
            }
            // ⑤ 自己丢的剑（16 格内，owner 判据）
            try {
                if (!sp.level().getEntitiesOfClass(ItemEntity.class,
                        sp.getBoundingBox().inflate(16.0D),
                        e -> SwordTech.isSwordDrop(e) && sp.getUUID().equals(e.getOwner())).isEmpty()) {
                    return true;
                }
            } catch (Throwable ignored) {
                /* 允许：查不到就继续走“脚边掉落”判据 */
            }
            // ⑥ 脚边任何本剑掉落（3 格，原判据；防止“丢出去还没落地”被误判为被清）
            try {
                if (!sp.level().getEntitiesOfClass(ItemEntity.class,
                        sp.getBoundingBox().inflate(3.0D), SwordTech::isSwordDrop).isEmpty()) {
                    return true;
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            // ⑦ 展示框里挂着本剑（右键放入不经过容器菜单）
            try {
                if (!sp.level().getEntitiesOfClass(ItemFrame.class,
                        sp.getBoundingBox().inflate(8.0D),
                        f -> isSword(f.getItem())).isEmpty()) {
                    return true;
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("SwordStashGuard.looksStored", t);
            return true; // 失败即保守：宁可少补一次，不可复制
        }
    }

    /**
     * 【P0 · 2026-10-19】**容器开/关事件打点**（由 {@code InventoryGuard} 的 PlayerContainerEvent 监听调用）。
     *
     * <p>为什么不只靠 tick 轮询：剑放进箱子可能“秒开秒关”，而 SwordGuard 是 1 秒一拍、
     * refillTick 是 5 tick 一拍 —— 极端情况下两次采样都落在容器打开之前 / 关闭之后。
     * 事件打点不看轮询节奏，能把这个窗口彻底补上。
     */
    public static void noteContainer(net.minecraft.world.entity.player.Player player) {
        try {
            if (player != null) {
                LAST_CONTAINER.put(player.getUUID(), Long.valueOf(TrustedClock.monoMillis()));
            }
        } catch (Throwable ignored) {
            /* 允许：打点失败只会退回 tick 判据，不影响主流程 */
        }
    }

    private static boolean isSword(ItemStack st) {
        try {
            return st != null && !st.isEmpty() && st.is(TerminalBaneMod.BANE_SWORD.get());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 换世界/退出时清记忆（由 InventoryGuard 的 forget 链调用）。 */
    public static void forget(UUID id) {
        try {
            LAST_CONTAINER.remove(id);
        } catch (Throwable ignored) {
        /* 允许：观测/清理失败不影响主流程 */
        }
    }

    /** 清空全部记忆。 */
    public static void forgetAll() {
        try {
            LAST_CONTAINER.clear();
        } catch (Throwable ignored) {
        /* 允许：观测/清理失败不影响主流程 */
        }
    }
}
