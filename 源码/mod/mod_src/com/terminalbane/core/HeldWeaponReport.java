package com.terminalbane.core;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.TreeSet;

/**
 * 【修451 · 上报“玩家在用的第三方物品命名空间”】。
 *
 * <p>为什么：本局 `[修330 攻击/清实体链即时封印] 第三方模组工具类`
 * ⇒ agent 把**用户正拿在手里的那把剑所属 mod 的攻击链整类封印了** ⇒ 对手模组攻击无效。
 * 修法是在 agent 侧按“这件物品的命名空间”做豁免，agent 自己拿不到玩家背包 ⇒ 由 mod 侧上报（内存通道）。
 *
 * <p>做法：每 5s 扫玩家（主手／副手／背包），收集第三方物品的**命名空间**（排除 minecraft / terminalbane），
 * 变化时经 {@link TbMac#notifyHeldNamespaces(String)} 直投 agent 内存（OursOnly 校验调用者）。
 * 判据只用到物品注册表键的命名空间，不涉及任何 mod 名字。
 */
public final class HeldWeaponReport {

    private static volatile long lastMs = 0L;
    private static final long INTERVAL_MS = 5000L;
    private static volatile String lastCsv = "";

    private HeldWeaponReport() {
    }

    /** 由 GuardTicker 每 tick 调用（内部 5 秒节流）。 */
    public static void tick(MinecraftServer server) {
        try {
            if (server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            // 【perf653】相位错峰：5s 周期固定偏移 3.5s，避免与其它 5s 巡检同拍。
            if (lastMs != 0L && !LagLedger.due(INTERVAL_MS, 3500L)) {
                return;
            }
            if (now - lastMs < INTERVAL_MS - 1000L) {
                return; // 同一 200ms 窗口只跑一次
            }
            lastMs = now;
            TreeSet<String> ns = new TreeSet<>();
            try {
                java.util.List<ServerPlayer> players = server.getPlayerList().getPlayers();
                if (players != null) {
                    for (ServerPlayer p : players) {
                        if (p == null) {
                            continue;
                        }
                        collect(p.getMainHandItem(), ns);
                        collect(p.getOffhandItem(), ns);
                        for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                            collect(p.getInventory().getItem(i), ns);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            // 【修688】★交战中的命名空间不享受豁免★（用户 2026-11-09 18:31 明确要求）：
            //   "正在攻击我方的命名空间" 与 "我方正在攻击的命名空间" 都要让 agent 继续封。
            //   否则对手只要往你背包里塞个自己的物品（对手模组塞 第三方生物蛋），
            //   你上报的豁免名单就把它的整个命名空间放行了（17:05:01 铁证，见 CombatNamespaces 注释）。
            try {
                java.util.Iterator<String> it = ns.iterator();
                while (it.hasNext()) {
                    String one = it.next();
                    if (CombatNamespaces.inCombat(one)) {
                        it.remove();
                        GuardEvents.reportThrottled("combatexempt688:" + one,
                                "【修688 豁免撤销】命名空间 " + one
                                        + " 正在交战（打我们 / 被我们打）⇒ 不再豁免整类封印");
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：过滤失败最多维持旧豁免，不影响上报 */
            }
            StringBuilder sb = new StringBuilder();
            for (String s : ns) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(s);
            }
            String csv = sb.toString();
            if (!csv.equals(lastCsv)) {
                lastCsv = csv;
                TbMac.notifyHeldNamespaces(csv);
                if (csv.length() > 0) {
                    GuardEvents.reportThrottled("held451",
                            "[修451 武器豁免] 上报玩家在用的第三方物品命名空间=" + csv
                                    + " ⇒ agent 不再对这些 mod 的类做整类封印（避免砍掉你在用的武器）");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void collect(ItemStack st, TreeSet<String> out) {
        try {
            if (st == null || st.isEmpty()) {
                return;
            }
            // 【车45EW ·修613】Item 级命名空间缓存：原来每个非空堆叠都做一次
            // `BuiltInRegistries.ITEM.getKey(...)` 反查（QoS 峰值 315ms/次，每 5s 一发）。
            // Item 是单例 ⇒ 每个物品只反查一次，之后全是 O(1) 查表。
            String ns = NS_CACHE.computeIfAbsent(st.getItem(), it -> {
                try {
                    ResourceLocation id = BuiltInRegistries.ITEM.getKey(it);
                    return id == null ? "" : String.valueOf(id.getNamespace());
                } catch (Throwable t) {
                    return "";
                }
            });
            if (ns == null || ns.isEmpty() || "minecraft".equals(ns) || "terminalbane".equals(ns)) {
                return;
            }
            out.add(ns);
        } catch (Throwable ignored) {
        }
    }

    /** 【修613】Item→命名空间缓存（查不到给空串；物品单例 ⇒ 一生只算一次）。 */
    private static final java.util.concurrent.ConcurrentHashMap<net.minecraft.world.item.Item, String> NS_CACHE =
            new java.util.concurrent.ConcurrentHashMap<net.minecraft.world.item.Item, String>();

    /** 自证行片段。 */
    public static String line() {
        return "武器豁免名单=" + lastCsv;
    }
}