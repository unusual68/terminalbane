package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AJ · 2026-10-11】**"死亡物品"自动清除**（剑持有者背包）。
 *
 * <p><b>用户需求原文</b>：「有死亡物品特征的物品在剑持有者背包自动清除」。
 *
 * <p><b>两条判据（任一命中就清）**：
 * <ol>
 *   <li>**名字特征**（可配 {@code deathItemTokens}）：物品的**类名 / 注册名 / 显示名**里出现
 *       {@code 死 / 亡 / 殁 / 毙 / 冥 / 魂 / 墓 / 棺 / 杀} 或 {@code dead/death/die/dying/youaredied/
 *       kill/punish/soul/ghost/reaper/grave/coffin} 之类；</li>
 *   <li>**已被抓过**（{@code deathItemOffenders}，由拦截时自动学习并持久化）：
 *       这个物品类/包曾经动过你的背包（例如 {@code net.wzz.chaoswither.item.YouarediedItem}、
 *       {@code net.mcreator.sword}）⇒ 以后**一进背包就清**，不用等它再动手。</li>
 * </ol>
 *
 * <p><b>范围</b>：只对**剑持有者**（{@link HolderWard#readActive} 为真，即神躯生效的我方玩家）执行；
 * 原版物品与我方物品**永不清**；每秒一轮（可配）；清完聊天栏明说 + 台账 tag {@code deathItemSweep}。
 */
public final class DeathItemSweep {

    public static final AtomicLong SWEPT = new AtomicLong();
    private static final AtomicLong ROUNDS = new AtomicLong();
    private static volatile long last = 0L;
    private static volatile String lastNote = "无";

    /** 默认名字特征（大小写不敏感；中文按显示名匹配）。 */
    private static final String DEFAULT_TOKENS =
            "死,亡,殁,毙,冥,魂,墓,棺,杀,诅咒,dead,death,die,dying,youaredied,kill,punish,soul,ghost,reaper,grave,coffin";

    private DeathItemSweep() {
    }

    /** 每秒调一次（由 WardenKeeper 的 1s 循环驱动）。 */
    public static void tick(MinecraftServer server) {
        try {
            if (BaneConfig.safeMode) { return; }   // 【修626-BI · 3】安全模式
            if (!BaneConfig.deathItemSweep || server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            long period = Math.max(500L, BaneConfig.deathItemSweepMs);
            if (now - last < period) {
                return;
            }
            last = now;
            ROUNDS.incrementAndGet();
            // 【修626-AK】先消费"待清队列"：客户端发现的可疑调用者 ⇒ 学到 + 立刻清（用户追加特征：
            //   "进背包就改血量的也算" ⇒ 写血量/写属性 的调用者会投递到这里）
            try {
                java.util.Map<String, String> q = ItemQuarantine.drainQueue();
                if (!q.isEmpty()) {
                    String[] off = offenderArray();
                    for (java.util.Map.Entry<String, String> e : q.entrySet()) {
                        String caller = e.getKey();
                        String why = e.getValue();
                        ItemQuarantine.rememberOffender(caller);
                        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                            try {
                                if (sp != null && HolderWard.readActive(sp)) {
                                    ItemQuarantine.purgeFrom(sp, caller, why);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    lastNodeNote(q.size());
                }
            } catch (Throwable ignored) {
            }
            String[] tokens = tokenArray();
            String[] offenders = offenderArray();
            int total = 0;
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                try {
                    if (sp == null) {
                        continue;
                    }
                    // 只对"剑持有者"（神躯生效）执行 —— 没拿剑/没启用时不动你背包
                    if (!HolderWard.readActive(sp)) {
                        continue;
                    }
                    final String[] tk = tokens;
                    final String[] off = offenders;
                    int n = ItemQuarantine.purgeIf(sp, stack -> matches(stack, tk, off),
                            "死亡物品特征（自动清除）");
                    total += n;
                } catch (Throwable ignored) {
                }
            }
            if (total > 0) {
                SWEPT.addAndGet(total);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String[] tokenArray() {
        try {
            String csv = BaneConfig.deathItemTokens;
            if (csv == null || csv.length() == 0) {
                csv = DEFAULT_TOKENS;
            }
            return csv.split("[,;\\s]+");
        } catch (Throwable t) {
            return DEFAULT_TOKENS.split(",");
        }
    }

    private static String[] offenderArray() {
        try {
            String csv = BaneConfig.deathItemOffenders;
            if (csv == null || csv.length() == 0) {
                return new String[0];
            }
            return csv.split("[,;\\s]+");
        } catch (Throwable t) {
            return new String[0];
        }
    }

    /** 死亡物品判据。 */
    private static boolean matches(ItemStack st, String[] tokens, String[] offenders) {
        try {
            if (st == null || st.isEmpty()) {
                return false;
            }
            String cn = st.getItem().getClass().getName();
            if (cn.startsWith("net.minecraft.") || cn.startsWith("com.terminalbane.")) {
                return false;   // 原版 / 我方：永不清
            }
            String id = String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem()));
            String dn = st.getHoverName().getString();
            String hay = (cn + "|" + id + "|" + dn).toLowerCase(Locale.ROOT);
            // ① 被抓过的物品类/包：优先（证据来自我们自己拦截时的调用者）
            for (int i = 0; i < offenders.length; i++) {
                String off = offenders[i];
                if (off == null || off.length() < 6) {
                    continue;
                }
                String o = off.toLowerCase(Locale.ROOT);
                if (hay.contains(o)) {
                    return true;
                }
                String tail = o.substring(o.lastIndexOf('.') + 1);
                if (tail.length() >= 4 && id.toLowerCase(Locale.ROOT).contains(tail)) {
                    return true;
                }
            }
            // ② 名字特征
            for (int i = 0; i < tokens.length; i++) {
                String t = tokens[i];
                if (t == null || t.length() < 2) {
                    continue;
                }
                if (hay.contains(t.toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 一行摘要（体检页）。 */
    public static String line() {
        return "死亡物品自动清=" + SWEPT.get() + "格/" + ROUNDS.get() + "轮（最近：" + lastNote + "）";
    }

    /** 【修626-AK】记一笔"本轮因队列清了几条"（摘要用）。 */
    private static void lastNodeNote(int n) {
        try {
            lastNote = "待清队列消费 " + n + " 条";
        } catch (Throwable ignored) {
        }
    }
}
