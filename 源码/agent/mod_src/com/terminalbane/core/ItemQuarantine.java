package com.terminalbane.core;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AI · 2026-10-11】**拦截后清包**：谁动我的背包，就把**它那个物品**从我背包里清出去。
 *
 * <p><b>用户需求原文</b>：「拦住后把调用者物品从我背包清除出去」。
 *
 * <p><b>为什么需要</b>：实机里 `<modid>.procedures.<Procedure>` 一次爆发
 * （`/kill`、写血量、把护甲写成 -Infinity、清背包、开界面）——我们都拦住了，但**那个物品还待在背包里**，
 * 于是下一次它还会再来一轮（1800 次拦截就是它每 tick 重试）。把物品清掉 ⇒ **断根**，不用一直拦。
 *
 * <p><b>凭什么认定"是它"</b>（调用者 → 物品的两条判据，任一命中即可）：
 * <ol>
 *   <li>**类名前缀**：调用者类名（如 {@code com.example.mod.item.第三方物品#m_6883_}）
 *       的前缀匹配背包物品的**类名**（{@code Item#getClass().getName()}）；</li>
 *   <li>**命名空间**：调用者类名的包段（如 {@code 外部模组…} ⇒ {@code sword}）
 *       匹配物品的**注册命名空间**（{@code sword:deadgorin} ⇒ {@code sword}）。</li>
 * </ol>
 *
 * <p><b>安全边界**：① 原版物品（{@code minecraft}）与我方物品（{@code terminalbane}）**永不**清；
 * ② 单次事件最多清 {@link #MAX_PER_EVENT} 格；③ 清之前先记账 + 聊天栏明说"清了什么、为什么"；
 * ④ 开关 {@code itemQuarantine}（默认开）。</p>
 */
public final class ItemQuarantine {

    /** 【修626-AY · F4】落盘节流用。 */
    private static volatile boolean SAVE_DIRTY = false;
    private static volatile long LAST_SAVE = 0L;

    /** 累计清除的物品数。 */
    public static final AtomicLong REMOVED = new AtomicLong();
    /** 【修718】“证据环”：key=物品注册名，value=最近一次被**第三方写进背包**的时刻（ms）。
     *  清包只清证据新鲜的物品；玩家自己捡的（没有第三方 setItem 调用栈）不会被清。 */
    private static final java.util.Map<String, Long> EVIDENCE =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    /** 【修718】证据有效期（ms）。 */
    private static final long EVIDENCE_MS = 60_000L;
    /** 【修718】因“没有证据”而跳过的清除次数（自证/界面用）。 */
    public static final AtomicLong SKIP_NO_EVIDENCE = new AtomicLong();
    /** 单次事件最多清几格（防误伤一大片）。 */
    private static final int MAX_PER_EVENT = 8;
    private static volatile String lastNote = "无";

    private ItemQuarantine() {
    }

    /** 从调用者类名推出候选前缀（类名前缀 + 包段命名空间）。 */
    public static List<String> candidates(String caller) {
        List<String> out = new ArrayList<String>();
        try {
            if (caller == null || caller.length() < 4 || AllyMods.isAlly(caller)) {
                return out;   // 【修662】盟友调用者没有"它的物品"要清
            }
            String cls = caller;
            int hash = cls.indexOf('#');
            if (hash > 0) {
                cls = cls.substring(0, hash);
            }
            String dotted = cls.replace('/', '.');
            out.add(dotted);
            String[] seg = dotted.split("\\.");
            // 形如 外部模组.procedures.X ⇒ 取第 3 段（net/mcreator/<modid>）与 modid 本身
            if (seg.length >= 3) {
                out.add(seg[0] + "." + seg[1] + "." + seg[2]);
                // 【修717】删掉 "." + seg[2] + "." 的包段模糊匹配：它会把“类名里恰好含 .xxx. 段”的
                //   其它 mod 物品也算成“调用者的物品”（11-15 09:59 局误清异次元の神木/全知の刃的嫌疑之一）。
            }
            if (seg.length >= 4) {
                out.add(seg[0] + "." + seg[1] + "." + seg[2] + "." + seg[3]);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 【修696c】用户明确要保留的物品（按显示名 contains；默认「外部武器/外部模组」）。
     * 【修721】改为 public：死亡物品自动清（DeathItemSweep/DeathItemGuard）也走同一份保留名单，
     * 否则"清包保留名单"管得住清包、管不住每秒扫描的死亡物品判据（外部模组 物品一进背包就被清）。
     */
    /**
     * 【修1229】内核保底保留名单：用户明确要拿在手里用的武器，永不被死亡物品判据误清。
     * <p>硬编码且优先于配置文件——老存档 itemQuarantineKeep 是旧值时也能保住这些物品。
     * 典型：参考实现的「强制死亡」剑，显示名含单字"死/亡"，旧判据每 tick 把它 setCount(0)。
     */
    // 【2026-12-13】把自伤测试用的死亡物品也列进内核保底名单：任何清除/隔离路径都不动它
    private static final String[] BUILTIN_KEEP = {"强制死亡", "死亡物品"};

    public static boolean keep(ItemStack st) {
        try {
            if (st == null || st.isEmpty()) {
                return false;
            }
            String name = st.getHoverName().getString();
            if (name == null || name.isEmpty()) {
                return false;
            }
            // 【修1229】内核保底名单最优先（不受配置/老存档影响）
            for (String b : BUILTIN_KEEP) {
                if (b != null && name.contains(b)) {
                    return true;
                }
            }
            String keep = BaneConfig.itemQuarantineKeep;
            if (keep == null || keep.trim().isEmpty()) {
                return false;
            }
            // 【修717】"*" = 全部放行（用户想“先都捡起来”时一键关清包，不用改 itemQuarantine 总闸）
            if ("*".equals(keep.trim())) {
                return true;
            }
            for (String s : keep.split("[,，\\s]+")) {
                if (s != null && !s.isEmpty() && name.contains(s)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            /* 允许：保留名单判定失败按“不保留”走，仍由清包主逻辑决定 */
        }
        return false;
    }

    /** 【修718】记录证据：这个物品刚被**第三方**写进背包（调用方负责先判第三方）。 */
    public static void noteSeen(ItemStack st) {
        try {
            if (st == null || st.isEmpty()) {
                return;
            }
            net.minecraft.resources.ResourceLocation rl =
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem());
            String key = rl != null ? rl.toString() : st.getItem().getClass().getName();
            EVIDENCE.put(key, com.terminalbane.core.TrustedClock.monoMillis());
            if (EVIDENCE.size() > 256) {
                long cut = com.terminalbane.core.TrustedClock.monoMillis() - EVIDENCE_MS;
                EVIDENCE.entrySet().removeIf(e -> e.getValue() == null || e.getValue() < cut);
            }
        } catch (Throwable ignored) {
            /* 允许：证据记录失败只影响“是否清”，不影响其它防线 */
        }
    }

    /** 【修718】这个物品在 60 秒内有没有“第三方写入”的证据。 */
    private static boolean evidenceFresh(ItemStack st) {
        try {
            if (st == null || st.isEmpty()) {
                return false;
            }
            net.minecraft.resources.ResourceLocation rl =
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem());
            String key = rl != null ? rl.toString() : st.getItem().getClass().getName();
            Long at = EVIDENCE.get(key);
            return at != null && com.terminalbane.core.TrustedClock.monoMillis() - at <= EVIDENCE_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修718】证据环大小（自证用）。 */
    public static int evidenceCount() {
        return EVIDENCE.size();
    }

    /** 【修719】最近的证据（按时间倒序，最多 n 条；给 /tbk timeline 用）。 */
    public static java.util.List<String> recentEvidence(int n) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        try {
            java.util.List<java.util.Map.Entry<String, Long>> list =
                    new java.util.ArrayList<java.util.Map.Entry<String, Long>>(EVIDENCE.entrySet());
            list.sort((a, b) -> Long.compare(b.getValue() == null ? 0L : b.getValue(),
                    a.getValue() == null ? 0L : a.getValue()));
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            for (int i = 0; i < list.size() && i < n; i++) {
                java.util.Map.Entry<String, Long> e = list.get(i);
                long at = e.getValue() == null ? 0L : e.getValue();
                out.add(e.getKey() + "（" + Math.max(0L, now - at) / 1000L + " 秒前）");
            }
        } catch (Throwable ignored) {
            /* 允许：证据列表失败只影响展示 */
        }
        return out;
    }

    /**
     * 按调用者把"它的物品"从玩家背包清出去（背包 + 护甲 + 副手）。
     *
     * @param player 目标玩家（通常是"我"）
     * @param caller 第三方调用者（{@code 类#方法} 或类名）
     * @param why    为什么清（会写进给玩家看的提示，例如"想清你的背包"）
     * @return 清掉的格数
     */
    public static int purgeFrom(Player player, String caller, String why) {
        // 【修718】默认要求“证据新鲜”：只清第三方刚写进背包的物品，不去清玩家自己捡的战利品。
        return purgeFrom(player, caller, why, true);
    }

    /**
     * 【修718】按证据清包。
     *
     * @param requireEvidence true = 只清证据环里 60 秒内出现过的物品（玩家自己捡的不会被清）；
     *                        false = 明确破坏场景（对手清背包/外抛）的反制，不要求证据。
     */
    public static int purgeFrom(Player player, String caller, String why, boolean requireEvidence) {
        try {
            if (ModeGate.observationOnly()) { ActionLedger.record("safeMode", "安全模式：跳过清包 " + why); return 0; }
            if (!BaneConfig.itemQuarantine || player == null || caller == null) {
                return 0;
            }
            // 【修662】盟友 mod 的调用不是"动了我方"；不清包、不记前科（否则友军物品会被反复自动清）
            if (AllyMods.isAlly(caller)) {
                return 0;
            }
            // 【修626-AY · F4】★只服务端★：客户端改的是本地副本（会失步），而且不能离线程写配置
            if (player.level() == null || player.level().isClientSide()) {
                return 0;
            }
            List<String> cand = candidates(caller);
            if (cand.isEmpty()) {
                return 0;
            }
            List<ItemStack> all = new ArrayList<ItemStack>();
            net.minecraft.world.entity.player.Inventory inv = player.getInventory();
            all.addAll(inv.items);
            all.addAll(inv.armor);
            all.addAll(inv.offhand);
            int removed = 0;
            List<String> removedNames = new ArrayList<String>();
            rememberOffender(caller);   // 【修626-AJ】记下这个调用者（以后同类物品一进背包就自动清）
            for (ItemStack st : all) {
                if (removed >= MAX_PER_EVENT) {
                    break;
                }
                if (st == null || st.isEmpty()) {
                    continue;
                }
                if (keep(st)) {
                    continue; // 【修696c】用户点名的保留物品（外部武器/外部模组）
                }
                if (!belongsTo(st, cand)) {
                    continue;
                }
                if (requireEvidence && !evidenceFresh(st)) {
                    SKIP_NO_EVIDENCE.incrementAndGet();
                    continue;
                }
                String name = st.getHoverName().getString();
                int n = st.getCount();
                try {
                    st.setCount(0);   // 直接清掉（不丢地上）
                } catch (Throwable ignored) {
                }
                removed++;
                REMOVED.incrementAndGet();
                if (removedNames.size() < 6) {
                    removedNames.add(name + "×" + n);
                }
            }
            if (removed > 0) {
                lastNote = caller + " ⇒ 清 " + removed + " 格 " + removedNames;
                try {
                    if (player instanceof net.minecraft.server.level.ServerPlayer sp) {
                        sp.inventoryMenu.broadcastChanges();   // 让客户端立刻同步（否则格子看着还在）
                    }
                } catch (Throwable ignored) {
                }
                try {
                    ActionLedger.record("itemQuarantine", "拦截后清包：调用者=" + caller
                            + "｜原因=" + why + "｜清掉 " + removed + " 格 " + removedNames);
                } catch (Throwable ignored) {
                }
                try {
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                            "§5[元设定权柄] §c已从背包清除对手物品 §f" + removedNames
                                    + " §7（它想" + why + "）"), false);
                } catch (Throwable ignored) {
                }
            }
            return removed;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 【修626-AJ】通用：按任意判据清理玩家背包（主背包+护甲+副手），返回清掉格数。 */
    public static int purgeIf(Player player, java.util.function.Predicate<ItemStack> pred, String why) {
        try {
            // 【修1081-低危11】与 purgeFrom 同口径：观察档不动作（此前只靠上游闸，直调时安全模式仍清包）。
            if (ModeGate.observationOnly()) {
                ActionLedger.record("safeMode", "安全模式：跳过 quarantine 清包 " + why);
                return 0;
            }
            if (!BaneConfig.itemQuarantine || player == null || pred == null) {
                return 0;
            }
            if (player.level() == null || player.level().isClientSide()) {
                return 0;   // 【修626-AY · F4】只服务端
            }
            List<ItemStack> all = new ArrayList<ItemStack>();
            net.minecraft.world.entity.player.Inventory inv = player.getInventory();
            all.addAll(inv.items);
            all.addAll(inv.armor);
            all.addAll(inv.offhand);
            int removed = 0;
            List<String> names = new ArrayList<String>();
            for (ItemStack st : all) {
                if (removed >= 8 || st == null || st.isEmpty()) {
                    continue;
                }
                if (keep(st)) {
                    continue; // 【修696c】保留名单
                }
                boolean hit;
                try {
                    hit = pred.test(st);
                } catch (Throwable t) {
                    hit = false;
                }
                if (!hit) {
                    continue;
                }
                String nm = st.getHoverName().getString();
                int n = st.getCount();
                try {
                    st.setCount(0);
                } catch (Throwable ignored) {
                }
                removed++;
                REMOVED.incrementAndGet();
                if (names.size() < 6) {
                    names.add(nm + "×" + n);
                }
            }
            if (removed > 0) {
                lastNote = why + " ⇒ 清 " + removed + " 格 " + names;
                try {
                    if (player instanceof net.minecraft.server.level.ServerPlayer sp) {
                        sp.inventoryMenu.broadcastChanges();
                    }
                } catch (Throwable ignored) {
                }
                try {
                    ActionLedger.record("itemQuarantine", why + "｜清掉 " + removed + " 格 " + names);
                } catch (Throwable ignored) {
                }
                try {
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                            "§5[元设定权柄] §c已自动清除 " + names + " §7（" + why + "）"), false);
                } catch (Throwable ignored) {
                }
            }
            return removed;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 【修626-AK】"待清队列"：客户端侧发现的可疑调用者（客户端不能动背包）⇒ 交给服务端扫描立刻清。 */
    private static final java.util.Map<String, String> QUEUE =
            new java.util.concurrent.ConcurrentHashMap<String, String>();

    /** 【修626-AK】客户端侧投递：这个调用者动了我们（原因），请服务端立刻清它的物品。 */
    public static void queueOffender(String caller, String why) {
        try {
            if (caller == null || caller.length() < 6) {
                return;
            }
            QUEUE.put(caller, why == null ? "动了我方" : why);
        } catch (Throwable ignored) {
        }
    }

    /** 【修626-AK】服务端取走待清队列（取完即空）。 */
    public static java.util.Map<String, String> drainQueue() {
        try {
            java.util.Map<String, String> copy = new java.util.HashMap<String, String>(QUEUE);
            QUEUE.clear();
            return copy;
        } catch (Throwable t) {
            return new java.util.HashMap<String, String>();
        }
    }

    /** 【修626-AJ】记下"这个物品类/包曾经动过我们"（持久化）⇒ 以后一进背包就自动清。 */
    public static void rememberOffender(String classOrPkg) {
        try {
            if (classOrPkg == null || classOrPkg.length() < 6) {
                return;
            }
            String v = classOrPkg.replace('/', '.');
            String cur = BaneConfig.deathItemOffenders;
            if (cur == null) {
                cur = "";
            }
            for (String one : cur.split("[,;\\s]+")) {
                if (one.equals(v)) {
                    return;
                }
            }
            BaneConfig.deathItemOffenders = cur.length() == 0 ? v : (cur + "," + v);
            // 【修626-AY · F4】落盘节流：原来每次调用都 save()（可能在客户端线程、可能一秒几十次）
            SAVE_DIRTY = true;
            long now = System.currentTimeMillis();
            if (now - LAST_SAVE > 5000L) {
                LAST_SAVE = now;
                SAVE_DIRTY = false;
                BaneConfig.save();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 这个物品是否属于调用者（类名前缀 或 命名空间匹配）。 */
    private static boolean belongsTo(ItemStack st, List<String> cand) {
        try {
            Class<?> cls = st.getItem().getClass();
            String cn = cls.getName();
            String slash = cn.replace('.', '/');
            if (cn.startsWith("net.minecraft.") || cn.startsWith("com.terminalbane.")) {
                return false;                       // 原版 / 我方：永不清
            }
            if (AllyMods.isAlly(cn)) {
                return false;                       // 【修662】盟友 mod 的物品：永不清
            }
            for (String c : cand) {
                if (c == null || c.length() < 3) {
                    continue;
                }
                if (cn.startsWith(c) || slash.startsWith(c.replace('.', '/'))) {
                    return true;
                }
                // 【修717】不再支持 ".段." 模糊 contains 匹配（误伤面太大）。
            }
            net.minecraft.resources.ResourceLocation rl =
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem());
            if (rl != null) {
                String ns = rl.getNamespace();
                if ("minecraft".equals(ns) || "terminalbane".equals(ns)) {
                    return false;
                }
                for (String c : cand) {
                    if (c == null) {
                        continue;
                    }
                    String cc = c.startsWith(".") ? c.substring(1, c.length() - 1) : c;
                    int dot = cc.lastIndexOf('.');
                    String tail = (dot >= 0 && dot + 1 < cc.length()) ? cc.substring(dot + 1) : cc;
                    if (ns.equals(tail) || ns.equals(cc)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 一行摘要（体检页）。 */
    public static String line() {
        return "拦截后清包=已清" + REMOVED.get() + "格/证据跳过" + SKIP_NO_EVIDENCE.get()
                + "（证据环" + EVIDENCE.size() + "；最近：" + lastNote + "）";
    }
}
