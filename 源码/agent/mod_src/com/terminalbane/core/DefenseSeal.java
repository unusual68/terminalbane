package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修693】**防御封条**：死亡/护体关键开关的**运行期权威快照**。
 *
 * <p>要治的病（账本 L-135）：{@code BaneConfig} 里的 {@code defenseEnabled/damageMode/wardDeathGuard/...}
 * 都是 public static，任何同 JVM 的第三方 mod 直接赋值就能把护体关掉；而 {@code shouldBlockDeath}
 * 每 tick 读的正是这些可变字段。只加 API 闸门不够 —— 对方可以不调 API，直接改字段再 die。
 *
 * <p>做法：把**死亡/护体判据**实际读取的开关复制到本类私有快照；运行期第三方改 {@code BaneConfig}
 * 不会改变封条。只有我方配置/界面/预设写入后调 {@link #refresh()} 才更新快照，且 refresh 有过
 * {@link CallerGuard} 调用者闸（外部调用一律拒绝并记账）。
 *
 * <p>边界：这是**运行期**防改写，不是编译期不可变；反射写私有字段仍可能在 refresh 前生效
 * （本类会让 {@code shouldBlockDeath} 不读那些字段）。真正的不可变需要把字段 private 化，本类
 * 先保证"改字段不能立刻关掉死亡闸"。
 */
public final class DefenseSeal {

    /** 【修952】封条字段名集合（供桥/UI 写面拒绝"改防御键"）。 */
    private static final java.util.Set<String> SEALED_KEYS = buildSealedKeys();
    private static final AtomicLong REFRESHES = new AtomicLong();
    private static final AtomicLong REJECTED = new AtomicLong();
    private static volatile long lastRefreshMs = 0L;

    private static volatile boolean defenseEnabled = true;
    private static volatile boolean safeMode = false;
    private static volatile boolean labMode = false;
    private static volatile int damageMode = 0;
    private static volatile boolean wardDeathGuard = true;
    private static volatile boolean holderWard = true;
    private static volatile boolean holderWardRead = true;
    private static volatile boolean holderWardNoRemove = true;
    private static volatile boolean holderWardInvuln = true;
    private static volatile boolean healthAlwaysFull = false;
    /** 【修695】友军保护（safeSlay）也要进封条：它是"自动斩杀不杀村民/宠物"的唯一开关，
     *  而 BaneConfig.safeSlay 是 public static —— 同 JVM 第三方改 false 后诱导范围斩 = 借刀杀友军。 */
    private static volatile boolean safeSlay = true;
    private static volatile boolean immuneDamage = true;
    private static volatile boolean immuneDeath = true;
    private static volatile boolean swordPact = true;
    private static volatile boolean swordPactSticky = true;
    private static volatile double swordPactSeconds = 20.0D;
    private static volatile boolean swordGuard = true;
    /** 【修696】把剩余“直读 BaneConfig”的防御子层也纳入封条：
     *  剑格挡 / 补剑 / 背包防御。它们不是死亡闸，但外部改字段同样能静默关掉一层保护。 */
    private static volatile boolean swordParry = true;
    private static volatile boolean swordRefill = true;
    private static volatile boolean invGuard = true;
    private static volatile boolean dataWriteGuard = true;
    private static volatile boolean eventUncancelGuard = true;
    private static volatile boolean attrBaselineFix = true;
    /** 【修698】客户端对抗总闸：36 处客户端防御判据原本直读 public 字段，
     *  第三方一次反射字段写就能关掉死亡界面清除/客户端血量/渲染输入守护。 */
    private static volatile boolean clientHooks = true;
    /** 【修698】假玩家神躯开关（FakeHolderWard/FakeHolder/FakeHolderSpawner 的决策读）。 */
    private static volatile boolean fakeHolderInvulnerable = false;
    /** 【修698】假玩家是否可打：目标判定（isRealPlayer/CombatPolicy）的信任输入。 */
    private static volatile boolean attackFakePlayers = false;
    private static volatile boolean attackRealPlayers = false;
    private static volatile boolean attackOwnEntities = false;
    /** 【修698】逐项关闭 Mixin 的名单。原先是 public String，第三方写 "terminalbane" 命中全部 handler。
     *  现在封条读 + MixinGate 宽度校验（命中过多 token 拒绝）。 */
    private static volatile String mixinGateOff = "";
    /** 【修698】盟友名单。第三方把自己命名空间加进来即可让归零兽/范围斩豁免它。 */
    private static volatile String allyMods = "";
    /** 【车B-3】隔离档案落盘总闸：StoreSentinel 原读 public 字段 ⇒ 第三方改 false 就能让档案不落盘/不回灌。 */
    private static volatile boolean storePersist = true;
    /** 【修953】补 6 个"防御判据直读键"：护盾池/脆弱/回充、魂绑宽限、弹反窗口、主权封印。 */
    private static volatile double shieldPoints = 80.0D;
    private static volatile double shieldBreakSeconds = 2.0D;
    private static volatile double shieldRefillSeconds = 5.0D;
    private static volatile int wardHoldGraceMs = 5000;
    private static volatile double swordParryJustSeconds = 0.6D;
    private static volatile boolean sovereigntySealEnabled = true;
    /** 【修1021】修1018 的"裸靶带剑免死"总开关也必须进封条：它是 public static 且被
     *  `/tb/toggle` 动态白名单放行过 ⇒ 同机进程能把免死一键关掉。这里由 DefenseSeal 持有权威值，
     *  死判据只读本封条快照（桥写不改它）。 */
    private static volatile boolean bareSwordWard = true;

    static {
        // 类初始化时没有调用者栈可查（是 JVM 初始化），直接取当前配置作为初值。
        refreshSilent();
    }

    private DefenseSeal() {
    }

    /** 【修952】按 DefenseSeal 自身的非 final 静态字段生成"被封条保护的键名"。 */
    private static java.util.Set<String> buildSealedKeys() {
        java.util.Set<String> set = new java.util.HashSet<String>();
        try {
            for (java.lang.reflect.Field f : DefenseSeal.class.getDeclaredFields()) {
                int m = f.getModifiers();
                if (java.lang.reflect.Modifier.isStatic(m)
                        && !java.lang.reflect.Modifier.isFinal(m)) {
                    set.add(f.getName());
                }
            }
        } catch (Throwable ignored) {
            /* 允许：生成失败时退化为空集，调用方仍会走其它判据 */
        }
        return set;
    }

    /** 【修952】这个 BaneConfig 键是否被防御封条保护（桥/APK 不得通过 HTTP 改）。 */
    public static boolean isSealedKey(String key) {
        return key != null && SEALED_KEYS.contains(key);
    }

    /**
     * 我方配置/界面/预设写入后调用：把当前 {@code BaneConfig} 值封进快照。
     *
     * <p>外部第三方调用会被 {@link CallerGuard} 拒绝 —— 否则"改字段 + 调 refresh"仍是一条链。
     */
    public static void refresh() {
        try {
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.DefenseSeal")) {
                REJECTED.incrementAndGet();
                CallerGuard.report("DefenseSeal.refresh", "外部改写防御封条");
                return;
            }
            refreshSilent();
        } catch (Throwable t) {
            SilentWatch.note("DefenseSeal.refresh", t);
        }
    }

    private static void refreshSilent() {
        defenseEnabled = BaneConfig.defenseEnabled;
        safeMode = BaneConfig.safeMode;
        labMode = BaneConfig.labMode;
        damageMode = BaneConfig.damageMode;
        wardDeathGuard = BaneConfig.wardDeathGuard;
        holderWard = BaneConfig.holderWard;
        holderWardRead = BaneConfig.holderWardRead;
        holderWardNoRemove = BaneConfig.holderWardNoRemove;
        holderWardInvuln = BaneConfig.holderWardInvuln;
        healthAlwaysFull = BaneConfig.healthAlwaysFull;
        safeSlay = BaneConfig.safeSlay;
        immuneDamage = BaneConfig.immuneDamage;
        immuneDeath = BaneConfig.immuneDeath;
        swordPact = BaneConfig.swordPact;
        swordPactSticky = BaneConfig.swordPactSticky;
        swordPactSeconds = BaneConfig.swordPactSeconds;
        swordGuard = BaneConfig.swordGuard;
        swordParry = BaneConfig.swordParry;
        swordRefill = BaneConfig.swordRefill;
        invGuard = BaneConfig.invGuard;
        dataWriteGuard = BaneConfig.dataWriteGuard;
        eventUncancelGuard = BaneConfig.eventUncancelGuard;
        attrBaselineFix = BaneConfig.attrBaselineFix;
        clientHooks = BaneConfig.clientHooks;
        fakeHolderInvulnerable = BaneConfig.fakeHolderInvulnerable;
        attackFakePlayers = BaneConfig.attackFakePlayers;
        attackRealPlayers = BaneConfig.attackRealPlayers;
        attackOwnEntities = BaneConfig.attackOwnEntities;
        mixinGateOff = BaneConfig.mixinGateOff == null ? "" : BaneConfig.mixinGateOff;
        allyMods = BaneConfig.allyMods == null ? "" : BaneConfig.allyMods;
        storePersist = BaneConfig.storePersist;
        shieldPoints = BaneConfig.shieldPoints;
        shieldBreakSeconds = BaneConfig.shieldBreakSeconds;
        shieldRefillSeconds = BaneConfig.shieldRefillSeconds;
        wardHoldGraceMs = BaneConfig.wardHoldGraceMs;
        swordParryJustSeconds = BaneConfig.swordParryJustSeconds;
        sovereigntySealEnabled = BaneConfig.sovereigntySealEnabled;
        bareSwordWard = BaneConfig.bareSwordWard; // 【修1021】裸靶带剑免死（封条快照）
        lastRefreshMs = TrustedClock.monoMillis();
        REFRESHES.incrementAndGet();
    }

    /** 执行性防御总闸（原 {@code DefensePolicy.enabled()} 的口径）。 */
    public static boolean enabled() {
        return defenseEnabled && !safeMode && !labMode;
    }

    public static boolean defenseEnabled() {
        return defenseEnabled;
    }

    /** 【车B-3】隔离档案落盘的运行期权威值。 */
    public static boolean storePersist() {
        return storePersist;
    }

    public static boolean safeMode() {
        return safeMode;
    }

    public static boolean labMode() {
        return labMode;
    }

    public static int damageMode() {
        return damageMode;
    }

    public static boolean wardDeathGuard() {
        return wardDeathGuard;
    }

    public static boolean holderWard() {
        return holderWard;
    }

    public static boolean holderWardRead() {
        return holderWardRead;
    }

    public static boolean holderWardNoRemove() {
        return holderWardNoRemove;
    }

    public static boolean holderWardInvuln() {
        return holderWardInvuln;
    }

    public static boolean healthAlwaysFull() {
        return healthAlwaysFull;
    }

    /** 【修695】友军保护的运行期权威值（第三方改 BaneConfig.safeSlay 不改变它）。 */
    public static boolean safeSlay() {
        return safeSlay;
    }

    public static boolean immuneDamage() {
        return immuneDamage;
    }

    public static boolean immuneDeath() {
        return immuneDeath;
    }

    public static boolean swordPact() {
        return swordPact;
    }

    public static boolean swordPactSticky() {
        return swordPactSticky;
    }

    public static double swordPactSeconds() {
        return swordPactSeconds;
    }

    public static boolean swordGuard() {
        return swordGuard;
    }

    public static boolean swordParry() {
        return swordParry;
    }

    public static boolean swordRefill() {
        return swordRefill;
    }

    public static boolean invGuard() {
        return invGuard;
    }

    public static boolean dataWriteGuard() {
        return dataWriteGuard;
    }

    public static boolean eventUncancelGuard() {
        return eventUncancelGuard;
    }

    public static boolean attrBaselineFix() {
        return attrBaselineFix;
    }

    /** 【修698】客户端对抗总闸（封条值；第三方改 BaneConfig.clientHooks 不改变它）。 */
    public static boolean clientHooks() {
        return clientHooks;
    }

    /** 【修698】假玩家神躯开关（封条值）。 */
    public static boolean fakeHolderInvulnerable() {
        return fakeHolderInvulnerable;
    }

    /** 【修698】假玩家是否可打（封条值；目标判定用）。 */
    /** 【修918】是否允许攻击真玩家（快照）。 */
    public static boolean attackRealPlayers() {
        return attackRealPlayers;
    }

    /** 【修918】是否允许攻击我方实体（快照）。 */
    public static boolean attackOwnEntities() {
        return attackOwnEntities;
    }

    public static boolean attackFakePlayers() {
        return attackFakePlayers;
    }

    /** 【修698】Mixin 逐项关闭名单（封条值；MixinGate 用）。 */
    public static String mixinGateOff() {
        return mixinGateOff;
    }

    /** 【修698】盟友 mod 名单（封条值；AllyMods 用）。 */
    public static String allyMods() {
        return allyMods;
    }

    /** 本轮/累计刷新次数（自证）。 */
    public static long refreshes() {
        return REFRESHES.get();
    }

    /** 外部试图改封条被拒次数（自证）。 */
    public static long rejected() {
        return REJECTED.get();
    }

    /** 一行摘要。 */
    public static String line() {
        return "防御封条=刷" + REFRESHES.get() + "/拒" + REJECTED.get()
                + "｜总闸=" + (enabled() ? "开" : "关")
                + "｜档=" + damageMode
                + "｜免死=" + wardDeathGuard
                + "｜神躯=" + holderWard
                + "｜客户端钩子=" + (clientHooks ? "开" : "关")
                + "｜假玩家=" + (fakeHolderInvulnerable ? "开" : "关")
                + "｜逐项关=" + tokenCount(mixinGateOff)
                + "｜盟友=" + tokenCount(allyMods);
    }

    /** 【修698】只报条目数，不在 A2 行打印名单原文（防刷屏/防泄露）。 */
    private static int tokenCount(String csv) {
        try {
            if (csv == null || csv.trim().isEmpty()) {
                return 0;
            }
            int n = 0;
            for (String s : csv.split("[,;，；、\\s]+")) {
                if (s != null && !s.trim().isEmpty()) {
                    n++;
                }
            }
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }
    /** 【修953】护盾池上限（防御判据只读快照）。 */
    public static double shieldPoints() {
        return shieldPoints;
    }

    /** 【修953】护盾破碎后的脆弱秒数。 */
    public static double shieldBreakSeconds() {
        return shieldBreakSeconds;
    }

    /** 【修953】护盾回充秒数。 */
    public static double shieldRefillSeconds() {
        return shieldRefillSeconds;
    }

    /** 【修953】魂绑/持剑宽限毫秒。 */
    public static int wardHoldGraceMs() {
        return wardHoldGraceMs;
    }

    /** 【修953】弹反"完美窗口"秒数。 */
    public static double swordParryJustSeconds() {
        return swordParryJustSeconds;
    }

    /** 【修953】主权封印总闸。 */
    public static boolean sovereigntySealEnabled() {
        return sovereigntySealEnabled;
    }

    /** 【修1021】裸靶带剑免死的运行期权威值（桥/第三方改 BaneConfig 不改变它）。 */
    public static boolean bareSwordWard() {
        return bareSwordWard;
    }

}
