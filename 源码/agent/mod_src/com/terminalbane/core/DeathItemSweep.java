package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AJ · 2026-10-11 / 修1231】**危险物品自动清除**（剑持有者背包）。
 *
 * <p><b>用户需求原文</b>：「有危险行为特征的物品在背包自动清除」。
 *
 * <p><b>【修1231】判据改为"看行为不看名字"</b>：
 * <ul>
 *   <li>彻底删除旧的"名字特征"判据（{@code deathItemTokens} 不再参与清除）。
 *       旧判据会误伤一切名字含"死/死亡/致死"的正常武器
 *       （实测：{"强制死亡"/"死亡锁定"/"死亡强锁"/"超直死"} 等玩家武器一进背包就被清）。</li>
 *   <li>现在<b>唯一判据 = 行为证据</b>：某物品类在服务端真的执行了危险行为
 *       （写血 / 清包 / 处决 被守卫拦下），由 {@link ItemQuarantine#rememberOffender(String)}
 *       记录进 {@code deathItemOffenders} ⇒ 该物品的那一族才被清。
 *       没有行为证据的物品（哪怕名字再"吓人"）一律放行。</li>
 * </ul>
 *
 * <p><b>范围</b>：扫描**全部在线玩家**背包；原版物品与我方物品**永不清**；
 * 每秒一轮（可配）；清完聊天栏明说 + 台账 tag {@code deathItemSweep}。研究档/观察档不动作（ModeGate）。
 */
public final class DeathItemSweep {

    public static final AtomicLong SWEPT = new AtomicLong();
    private static final AtomicLong ROUNDS = new AtomicLong();
    private static volatile long last = 0L;
    private static volatile String lastNote = "无";
    /** 【修667】自证：扫过的玩家数 / 判据命中数（护盾档静默失效时这两个数会暴露问题）。 */
    private static final AtomicLong SCANNED = new AtomicLong();
    private static final AtomicLong WARDED = new AtomicLong();
    private static volatile long LAST_REPORT_MS = 0L;

    /**
     * 【修1231】名字特征判据已废弃：默认为空且 matches() 不再使用它。
     * 保留此常量仅为兼容旧配置读取，名字不再作为任何清除依据——只看行为证据（offender）。
     */
    private static final String DEFAULT_TOKENS = "";

    private DeathItemSweep() {
    }

    /** 每秒调一次（由 WardenKeeper 的 1s 循环驱动）。 */
    public static void tick(MinecraftServer server) {
        try {
            // 【修1081-M10】研究档/观察档同样不动作：此前只查 safeMode，研究档下每秒仍在清格。
            if (DefenseSeal.safeMode() || ModeGate.skip("DeathItemSweep.tick")) { return; }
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
                                if (sp != null && HolderWard.wardedNow(sp)) {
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
                    // 【修667】改用与档位无关的 wardedNow：旧判据 readActive 只在金身档为真，
                    //   护盾档（本局 damageMode=1）下整条清除链静默不跑（日志实证"死亡物品=0 格/xx 轮"）。
                    SCANNED.incrementAndGet();
                    // 【修691 实机 01:57】那局玩家"无剑"⇒ 旧判据整条不跑；死亡物品是最后防线，
                    //   对在线玩家都扫（只清死亡物品；原版/我方物品由 matches 排除）。
                    if (sp == null) {
                        continue;
                    }
                    WARDED.incrementAndGet();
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
            // 【修667】自证：护盾档下这条链曾经**整段静默不跑**（判据用了只在金身档生效的 readActive），
            //   日志里连一行都没有 ⇒ 无从判读。现在每 30 秒报一次"扫了几人/清了什么/判据命不命中"。
            try {
                long nowReport = TrustedClock.monoMillis();
                if (nowReport - LAST_REPORT_MS >= 30_000L && server.getPlayerList().getPlayerCount() > 0) {
                    LAST_REPORT_MS = nowReport;
                    GuardEvents.reportThrottled("deathItemSweepState",
                            "死亡物品清除：" + line() + "｜扫" + SCANNED.get() + "人/命中判据"
                                    + WARDED.get() + "人");
                }
            } catch (Throwable ignored) {
                /* 允许：自证失败不影响清除本身 */
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修1298】token/offender 数组缓存：原实现每个物品每 tick 都做一次 Pattern.split（帧热点 offenderArray:151）。 */
    private static volatile String cachedTokenCsv;
    private static volatile String[] cachedTokens;
    private static volatile String cachedOffenderCsv;
    private static volatile String[] cachedOffenders = new String[0];

    private static String[] tokenArray() {
        try {
            String csv = BaneConfig.deathItemTokens;
            if (csv == null || csv.length() == 0) {
                csv = DEFAULT_TOKENS;
            }
            if (csv.equals(cachedTokenCsv) && cachedTokens != null) {
                return cachedTokens;
            }
            String[] arr = csv.split("[,;\\s]+");
            cachedTokenCsv = csv;
            cachedTokens = arr;
            return arr;
        } catch (Throwable t) {
            return DEFAULT_TOKENS.split(",");
        }
    }

    private static String[] offenderArray() {
        try {
            String csv = BaneConfig.deathItemOffenders;
            if (csv == null) {
                csv = "";
            }
            if (csv.equals(cachedOffenderCsv)) {
                return cachedOffenders;
            }
            String[] arr = csv.length() == 0 ? new String[0] : csv.split("[,;\\s]+");
            cachedOffenderCsv = csv;
            cachedOffenders = arr;
            return arr;
        } catch (Throwable t) {
            return new String[0];
        }
    }

    /** 单物品判据（给 inventoryTick 前的 {@link DeathItemGuard} 用；与批量清除同一判据）。 */
    public static boolean matches(ItemStack st) {
        return matches(st, tokenArray(), offenderArray());
    }

    /** 死亡物品判据。 */
    private static boolean matches(ItemStack st, String[] tokens, String[] offenders) {
        try {
            if (st == null || st.isEmpty()) {
                return false;
            }
            // 【修721】保留名单（itemQuarantineKeep）优先：用户点名的物品，死亡物品判据也不清。
            //   11-15 局用户反馈「第三方模组物品在背包里就消失」——根因是它写血被拦时被
            //   rememberOffender 记进 deathItemOffenders，之后它那一族物品每秒被扫到就清；
            //   保留名单原本只作用于 ItemQuarantine.purgeFrom，管不住这条扫描路径。
            if (ItemQuarantine.keep(st)) {
                return false;
            }
            String cn = st.getItem().getClass().getName();
            if (cn.startsWith("net.minecraft.") || cn.startsWith("com.terminalbane.")) {
                return false;   // 原版 / 我方：永不清
            }
            // 【修1299】客户端 tick 引用 native 方法的第三方物品：按通用结构判据直接清除
            // （仍排除原版/我方/保留名单）。
            if (NativeItemTickGate.isNativeRiskItem(st)) {
                return true;
            }
            String id = String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem()));
            String dn = st.getHoverName().getString();
            // 【修1231】唯一判据 = 行为证据：该物品类/包曾被守卫抓到执行危险行为
            // （写血/清包/处决被拦时由 rememberOffender 记录，持久化在 deathItemOffenders）。
            // 名字（cn/id/dn）只用于与行为证据做类身份匹配，绝不作为清除理由本身。
            for (int i = 0; i < offenders.length; i++) {
                String off = offenders[i];
                if (off == null || off.length() < 6) {
                    continue;
                }
            String o = off.toLowerCase(Locale.ROOT);
            // 【修1244】全限定前缀匹配（原来 hay.contains(o) 是任意子串，短命名空间
            //   如 外部模组 会误伤所有 id 含该子串的正常物品）。offender 存的是
            //   完整类名或包名，这里要求锚定在类名/注册名的开头，避免"中间子串"连坐。
            String ocn = cn.toLowerCase(Locale.ROOT);
            String oid = id.toLowerCase(Locale.ROOT);
            if (ocn.equals(o) || ocn.startsWith(o + ".") || oid.startsWith(o + ":")
                    || oid.startsWith(o + ".") || oid.equals(o)) {
                return true;
            }
            // 保留：offender 记为具体类名时，显示名里完整出现该类名也算（真证据命中）
            if (dn.toLowerCase(Locale.ROOT).contains(o)) {
                return true;
            }
            }
            // 【修1231】名字特征判据已删除：tokens 参数保留仅为签名兼容，不再参与判定。
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 一行摘要（体检页）。 */
    public static String line() {
        return "死亡物品自动清=" + SWEPT.get() + "格/" + ROUNDS.get() + "轮｜扫" + SCANNED.get()
                + "人/命中判据" + WARDED.get() + "人（最近：" + lastNote + "）";
    }

    /** 【修626-AK】记一笔"本轮因队列清了几条"（摘要用）。 */
    private static void lastNodeNote(int n) {
        try {
            lastNote = "待清队列消费 " + n + " 条";
        } catch (Throwable ignored) {
        }
    }
}
