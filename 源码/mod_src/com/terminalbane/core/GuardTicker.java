package com.terminalbane.core;

import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import org.slf4j.Logger;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 「守护」后台（第27轮修1）：游戏规则守护 + 危险物品扫描。
 * <p>
 * 从 {@link EntityPurge#onServerTick} 里每 tick 调用（内部自行节流）：
 * <ul>
 *   <li><b>游戏规则守护</b>：进世界时给关键 gamerule 拍快照；每 3 秒对比，被对手改掉就写回；</li>
 *   <li><b>危险物品扫描</b>：每 2 秒扫玩家背包——类名含"对手前缀"的物品（如"死亡物品"）直接清除。</li>
 * </ul>
 */
public final class GuardTicker {

    private static final Logger LOG = LogUtils.getLogger();

    /** 守护的关键规则（官方名）。 */
    private static final GameRules.Key<?>[] GUARDED_RULES = {
            GameRules.RULE_KEEPINVENTORY,
            GameRules.RULE_DAYLIGHT,
            GameRules.RULE_WEATHER_CYCLE,
            GameRules.RULE_RANDOMTICKING,
            GameRules.RULE_MOBGRIEFING,
            GameRules.RULE_NATURAL_REGENERATION,
            GameRules.RULE_FALL_DAMAGE,
            GameRules.RULE_FIRE_DAMAGE,
    };

    private static final Map<GameRules.Key<?>, String> SNAPSHOT = new LinkedHashMap<>();
    /** 【CR85e】属性对账周期（原 5 秒 ⇒ 1 秒：对手每 tick 写 2048 时，5 秒一次永远输）。 */
    private static final long ATTR_CHECK_MS = 1000L;
    private static boolean snapshotted = false;
    private static long lastRuleCheck = 0L;
    private static long lastItemScan = 0L;
    private static long lastAttrCheck = 0L;
    /** 【车45ET · 修610】自家类型存量清洗是否已做（每局一次）。 */
    private static boolean selfTypeCleaned610 = false;

    private GuardTicker() {
    }

    /** 【修458 双驱动】最近一次 tick 时刻（agent 侧看门狗读它判断“事件链是否被剥”）。 */
    public static volatile long lastTickMs = 0L;
    /** 【修458 双驱动】最近一次的 server（供 agent 侧兜底驱动用）。 */
    private static volatile MinecraftServer tbLastServer;
    /** 【修458 双驱动】被 agent 兜底驱动的次数（走 server.execute ⇒ 仍在服务端线程上）。 */
    public static final java.util.concurrent.atomic.AtomicLong AGENT_DRIVEN =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * 【修458 双驱动】由 agent 侧看门狗反射调用的兜底入口：
     * 不依赖 Forge 事件，把 tick **调度到服务端线程**上执行一次。
     */
    public static void tickFromAgent() {
        try {
            final MinecraftServer s = tbLastServer;
            if (s == null) {
                return;
            }
            s.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        AGENT_DRIVEN.incrementAndGet();
                        tick(s);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    public static void tick(MinecraftServer server) {
        // 【修458 双驱动】记心跳（agent 侧看门狗据此判断事件链是否停摆）+ 缓存 server
        try {
            lastTickMs = com.terminalbane.core.TrustedClock.monoMillis();
            tbLastServer = server;
        } catch (Throwable ignored) {
        }
        // 【D5 · 2026-10-20】事件链停摆兜底：agent 双驱动进来时，服务端事件 tick 心跳已老 ⇒ 关键维持
        try {
            if (BusGuard.serverTickAgeMs() > 2000L) {
                BaneGuard.driveEmergency(server);
            }
        } catch (Throwable ignored) {
            /* 允许：兜底维持失败不能连累 tick */
        }
        // 【CR85s】只改血的 2 tick 后复核（诊断：区分“当场写下去”与“下一 tick 被回夹”）
        try {
            HealthOnlyAttack.afterTick(server);
        } catch (Throwable ignored) {
            /* 允许：诊断失败不能连累 tick */
        }
        // 【CR85s2】只改血·钉死：服务端 tick 末把钉住的靶子血写 0（此时实体自己的 tick 已跑完，
        //   下一 tick 的 baseTick 才会看到 0 ⇒ deathTime 连续 +1 ⇒ 20 tick 被原版移除）
        try {
            HealthOnlyAttack.pinTick(server);
        } catch (Throwable ignored) {
            /* 允许：钉血失败不能连累 tick */
        }
        // 【D4 · 2026-10-20】防御有效性自检（内部 60 秒节流；异常会当场补注册 + 兜底维持）
        try {
            DefenseSelfCheck.tick(server);
        } catch (Throwable ignored) {
            /* 允许：自检失败不能连累 tick */
        }
        // 【车45EM ·修602】QoS二期：本拍巡检簇总耗时开测（保命核心集不降）
        long tbQoST0 = com.terminalbane.core.Qos.begin();
        // 【车45EY ·修615】卡顿归因台账：每 tick 记间隔（>500ms 记卡顿；≥1s 抓现场 → FCL/terminalbane-lag-ledger.txt）
        try {
            com.terminalbane.core.LagLedger.tick(server);
        } catch (Throwable ignored) {
        }
        // 【CR86a】一局一行：把 28 个自证类的数字压成一条可对比记录（内部 60s 节流 + 只在服务端）。
        //   为什么放这里：GuardTicker.tick 是唯一"必定每 tick 都在服务端跑"的地方。
        try {
            com.terminalbane.core.SessionDigest.tick();
        } catch (Throwable ignored) {
            /* 允许：摘要写盘失败不能连累 tick（SessionDigest 内部已记账 + 只报一次） */
        }
        // 【车45FB ·修619】配置覆盖自检（首帧一次）：字段在、配置文件没键 ⇒ 告警（防“点了保存没保存”再静默复发）
        try {
            BaneConfig.coverageCheckOnce();
        } catch (Throwable ignored) {
        }
        // 【修459 总档位】首次进世界时应用“档位地板”（只拉高关键防线；观测/常规档不强制）
        try {
            com.terminalbane.core.CounterLevel.applyOnce();
            // 【接手轮 · 复核 P2】改档即时生效（原来改档要重启，而界面却按新档自证）
            com.terminalbane.core.CounterLevel.applyOnChange();
        } catch (Throwable ignored) {
            /* 允许：档位应用失败不能连累 tick */
        }
        // 【修460 刀A】服务表自证：磁盘 mod 数 vs 运行期加载数（差集=jar 在但没被加载 ⇒ 疑被 exclude）
        if (com.terminalbane.core.LoadShed.active() || com.terminalbane.core.Qos.quiet()) { // 【修468/车45EM】降载或隐忍期跳过该高开销巡检
            com.terminalbane.core.LoadShed.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                // 【车45EY ·修615】错峰：服务表 5s 周期、相位 2.5s（与 Mixin面/方法哨兵/快照对账 错开 ⇒ 削同拍尖峰）
                if (com.terminalbane.core.LagLedger.due(5000L, 2500L)) {
                    com.terminalbane.core.ServiceLedger.tick();
                }
            } catch (Throwable ignored) {
            }
            com.terminalbane.core.Qos.note("服务表", tbQ);
        }
        // 【修460 刀B】Mixin 面自证：声明数 vs 实际加载数（配置被剥=静默失效）
        if (com.terminalbane.core.LoadShed.active() || com.terminalbane.core.Qos.quiet()) { // 【修468/车45EM】降载或隐忍期跳过该高开销巡检
            com.terminalbane.core.LoadShed.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                // 【车45EY ·修615】错峰：7s 周期、相位 0
                if (com.terminalbane.core.LagLedger.due(7000L, 0L)) {
                    com.terminalbane.core.MixinPresence.tick();
                }
            } catch (Throwable ignored) {
            }
            com.terminalbane.core.Qos.note("Mixin面", tbQ);
        }
        // 【修461 刀B】总清哨兵：实体总数骤降（疑 killAll 类手法）
        try {
            com.terminalbane.core.WipeSentinel.tick(server);
        } catch (Throwable ignored) {
        }
        // 【修461 刀B】区块身份哨兵：同坐标区块对象被替换（疑 ChunkReset）
        if (com.terminalbane.core.LoadShed.active() || com.terminalbane.core.Qos.quiet()) { // 【修468/车45EM】降载或隐忍期跳过该高开销巡检
            com.terminalbane.core.LoadShed.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                com.terminalbane.core.ChunkIdentityGuard.tick(server);
            } catch (Throwable ignored) {
            }
            com.terminalbane.core.Qos.note("区块身份", tbQ);
        }
        // 【修465】方法哨兵：返回值/副作用探针（抓 allreturn / wrapall 症状）
        if (com.terminalbane.core.LoadShed.active() || com.terminalbane.core.Qos.quiet()) { // 【修468/车45EM】降载或隐忍期跳过该高开销巡检
            com.terminalbane.core.LoadShed.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                // 【车45EY ·修615】错峰：60s 周期、相位 13s（原来与 Mixin面/服务表 同拍叠加）
                if (com.terminalbane.core.LagLedger.due(60_000L, 13_000L)) {
                    com.terminalbane.core.MethodSentinel.tick();
                }
            } catch (Throwable ignored) {
            }
            com.terminalbane.core.Qos.note("方法哨兵", tbQ);
        }
        // 【修466】静态字段哨兵（对 StaticFieldRollback）
        if (com.terminalbane.core.LoadShed.active() || com.terminalbane.core.Qos.quiet()) { // 【修468/车45EM】降载或隐忍期跳过该高开销巡检
            com.terminalbane.core.LoadShed.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                com.terminalbane.core.StaticFieldSentinel.tick();
            } catch (Throwable ignored) {
            }
            com.terminalbane.core.Qos.note("静态字段", tbQ);
        }
        // 【修466】链心跳矩阵（对 ForgeBusTakeover：点名哪条链停了 + 触发 BusGuard 救援）
        try {
            com.terminalbane.core.ChainMatrix.tick();
        } catch (Throwable ignored) {
        }
        // 【修466】静默杀哨兵（对 AttackHandler：死亡但无伤害来源 ⇒ 点名）
        try {
            com.terminalbane.core.SilentDeathWatch.tick(server);
        } catch (Throwable ignored) {
        }

        // 【修429】同上（服务端侧观察位）
        try {
            AgentSilenceWatch.tick();
        } catch (Throwable ignored) {
        }
        // 【车45DO · 修585】反制链 AntiRecur：嫌疑板同源复发 ≥3（30min 窗）⇒ 写「建议点名」（只建议不下刀）
        try {
            AntiRecur.tick();
        } catch (Throwable ignored) {
        }
        // 【车45DQ · 修587】P5 自证行快照对账（每 300s 采一份；与上一份 diff）
        if (com.terminalbane.core.Qos.quiet()) {
            com.terminalbane.core.Qos.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                // 【车45EY ·修615】错峰：300s 周期、相位 47s
                if (com.terminalbane.core.LagLedger.due(300_000L, 47_000L)) {
                    SelfCheckSnap.tick();
                }
            } catch (Throwable ignored) {
            }
            com.terminalbane.core.Qos.note("快照对账", tbQ);
        }
        // 【车45DW · 修590】跨局对账（写/读 store-last 快照；启动一次历史在案 + drill 比对）
        try {
            CrossSession.tick();
        } catch (Throwable ignored) {
        }
        // 【车45ES ·修609】傀儡哨兵：登记 + 被清场/移除后自动重建（内部 1s 自节流；保护性，不降载）
        try {
            WardenKeeper.tick(server);
        } catch (Throwable ignored) {
        }
        // 【车45ET ·修610】自家类型存量清洗（每局一次）：把历史误入「类型清场」名单的 com.terminalbane.* 摘掉
        //   （含跨局档案回灌的条目）⇒ 傀儡/自研闪电不会再被自家类型清场咬住。
        try {
            if (!selfTypeCleaned610) {
                selfTypeCleaned610 = true;
                TypePurge.clearSelfTypes();
            }
        } catch (Throwable ignored) {
        }
        // 【修448-E】停摆归因=第三方扫栈时，我方巡检主动让路（AgentSilenceWatch 仍照常跑）
        if (com.terminalbane.core.Relief.active()) {
            com.terminalbane.core.Relief.noteSkip();
            com.terminalbane.core.Qos.end(tbQoST0); // 【车45EM】让路也要结算本拍耗时
            return;
        }
        // 【修448-B2】跨线程 RNG 取证（20 秒采样非主线程栈）
        if (com.terminalbane.core.Qos.quiet()) {
            com.terminalbane.core.Qos.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                com.terminalbane.core.RngHandAudit.tick();
            } catch (Throwable ignored) {
            }
            com.terminalbane.core.Qos.note("RNG取证", tbQ);
        }
        // 【修457 抗Artemis】配置防改：terminalbane.properties 被改 ⇒ 留证 + 回写
        try {
            com.terminalbane.core.ConfigGuard.tick();
        } catch (Throwable ignored) {
        }
        // 【修451】上报“玩家在用的第三方物品命名空间”（5s 节流）
        if (com.terminalbane.core.Qos.quiet()) {
            com.terminalbane.core.Qos.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                com.terminalbane.core.HeldWeaponReport.tick(server);
            } catch (Throwable ignored) {
            }
            com.terminalbane.core.Qos.note("物品上报", tbQ);
        }
        // 【修450】剑的附魔保全（500ms 一轮；被抹即按 NBT 快照回写）
        try {
            com.terminalbane.core.SwordNbtGuard.tick(server);
        } catch (Throwable ignored) {
        }
        // 【P2 · 2026-10-19】防御心跳停摆检查（每 100 tick = 5 秒一次；只告警，不改行为）
        try {
            if (server.getTickCount() % 100 == 0) {
                DefenseHeartbeat.check(server);
            }
        } catch (Throwable ignored) {
            /* 允许：心跳检查失败不能连累 tick 主链（内部自带 SilentWatch） */
        }
        // 【P2 · 2026-10-19】剑配置漂移自证（每局一次）
        try {
            SwordConfigDrift.checkOnce();
        } catch (Throwable ignored) {
            /* 允许：配置漂移自证失败不影响主链 */
        }
        // 【修448-F】NaN 朝向修正（60 秒一轮）
        try {
            com.terminalbane.core.NanFix.tick(server);
        } catch (Throwable ignored) {
        }
        // 【修431 · 取长补短】伤害记账补刀（每 tick 最多 8 条）
        try {
            HurtLedger.tick(server);
        } catch (Throwable ignored) {
        }
        // 【修432 · 取长补短】血量同步层兜底：每 5 tick 复核"已判死"目标的血并重钉；每 10 tick 守护剑携带者
        try {
            SyncHealthPin.tick(server);
        } catch (Throwable ignored) {
        }
        // 【修434 · 取长补短】"封锁面"自证：Unsafe / IMPL_LOOKUP / defineClass 三面是否还能用（30 秒节流）
        if (com.terminalbane.core.Qos.quiet()) {
            com.terminalbane.core.Qos.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                SurfaceSelfProof.tick();
            } catch (Throwable ignored) {
            }
            com.terminalbane.core.Qos.note("封锁面自证", tbQ);
        }
        // 【修435】经验球自动清扫（每 20 tick，半径 = attackRange；开关 = BaneConfig.clearOrbs）
        try {
            OrbSweep.tick(server);
        } catch (Throwable ignored) {
        }
        try {
            // 通用守护：规则守护 / 属性守护（第31轮修9：物品扫描等「按对手名单」的功能已删除）
            if (true) {   // 恒真：块作用域（仅用于分组，不是分支）
                if (BaneConfig.gameruleGuard) {
                    guardRules(server);
                }
                if (BaneConfig.attrGuard) {
                    guardAttributes(server);
                }
            }
            if (com.terminalbane.core.Qos.quiet()) {
                com.terminalbane.core.Qos.noteSkip();
            } else {
                IdlePatrol.tick(server); // 【第32轮修217】空转期巡查（低强度，内部 5 秒节流）
            }
            ResourceSentinel.tick(server); // 【第32轮修218】资源哨兵（tick 超时 → 自动降级重手段）
            if (com.terminalbane.core.Qos.quiet()) {
                com.terminalbane.core.Qos.noteSkip();
            } else {
                RenderAudit.tick(); // 【第32轮修242 a6】第三方渲染回调审计（内部 60 秒节流）
            }
        } catch (Throwable t) {
            // 【修294 · 分级留痕】服务端 tick 主链是关键路径：异常不再静默
            PathTrace.fail("GuardTicker.tick", t);
        }
        com.terminalbane.core.Qos.end(tbQoST0); // 【车45EM】巡检簇总耗时结算
    }

    // ------------------------------------------------------------------ 游戏规则守护
    /**
     * 第31轮修32：让「规则守护」**重新拍快照**。
     * <p>
     * 我们自己（【MC生存 / MC世界 / MC杂项】页的开关）改了 gamerule 之后必须调用它，
     * 否则规则守护会拿旧快照把我们的修改**改回去**。
     */
    public static void refreshSnapshot(MinecraftServer server) {
        try {
            GameRules rules = server.overworld().getGameRules();
            SNAPSHOT.clear();
            for (GameRules.Key<?> key : GUARDED_RULES) {
                SNAPSHOT.put(key, rules.getRule(key).serialize());
            }
            snapshotted = true;
            // 【修367-W33】规则基线合理性：「玩家=无敌」组合被当基线 ⇒ 投毒告警
            try {
                String fd = "";
                String fire = "";
                String regen = "";
                for (java.util.Map.Entry<GameRules.Key<?>, String> e : SNAPSHOT.entrySet()) {
                    String rid = e.getKey().getId();
                    if ("fallDamage".equals(rid)) {
                        fd = e.getValue();
                    } else if ("fireDamage".equals(rid)) {
                        fire = e.getValue();
                    } else if ("naturalRegeneration".equals(rid)) {
                        regen = e.getValue();
                    }
                }
                BaselineAudit.checkRulesBase(fd, fire, regen);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    private static void guardRules(MinecraftServer server) {
        long now = TrustedClock.monoMillis();
        if (now - lastRuleCheck < 3000L) {
            return;
        }
        lastRuleCheck = now;
        GameRules rules = server.overworld().getGameRules();
if (!snapshotted) {
                for (GameRules.Key<?> key : GUARDED_RULES) {
                    SNAPSHOT.put(key, rules.getRule(key).serialize());
                }
                snapshotted = true;
                // 【修367-W33】规则基线合理性：「玩家=无敌」组合被当基线 ⇒ 投毒告警
                try {
                    String fd = "";
                    String fire = "";
                    String regen = "";
                    for (java.util.Map.Entry<GameRules.Key<?>, String> e : SNAPSHOT.entrySet()) {
                        String rid = e.getKey().getId();
                        if ("fallDamage".equals(rid)) {
                            fd = e.getValue();
                        } else if ("fireDamage".equals(rid)) {
                            fire = e.getValue();
                        } else if ("naturalRegeneration".equals(rid)) {
                            regen = e.getValue();
                        }
                    }
                    BaselineAudit.checkRulesBase(fd, fire, regen);
                } catch (Throwable ignored) {
                }
                return;
            }
        for (GameRules.Key<?> key : GUARDED_RULES) {
            String expect = SNAPSHOT.get(key);
            if (expect == null) {
                continue;
            }
            GameRules.Value<?> current = rules.getRule(key);
            if (expect.equals(current.serialize())) {
                continue;
            }
            // 写回（Value.deserialize 是 protected，改用具体类型的 public set）
            if (current instanceof GameRules.BooleanValue booleanValue) {
                booleanValue.set(Boolean.parseBoolean(expect), server);
            } else if (current instanceof GameRules.IntegerValue integerValue) {
                try {
                    integerValue.set(Integer.parseInt(expect), server);
                } catch (Throwable ignored) {
                }
            }
            LOG.warn("[TerminalBane] 游戏规则守护：{} 被改动，已写回 → {}", key, expect);
                GuardEvents.report("规则守护：" + key + " 被改，已写回");
        }
    }

    // ------------------------------------------------------------------ 危险物品扫描

    /** 第31轮修9：危险物品扫描（按对手名单）已删除 —— 去针对化。 */

    // ------------------------------------------------------------------ 属性守护（第27轮修2）

    /**
     * 【CR85e · roadmap 4.3】属性守护：基线不再"第一次看到就采信"，改由引擎的玩家默认属性表给出
     * （{@link VanillaAttributes}），并把对账周期从 **5 秒缩到 1 秒** —— 对手每 tick 写 2048/1024 时，
     * 5 秒一次的对账永远输，1 秒一次才有机会在它两次写之间把地基按回去。
     */
    private static void guardAttributes(MinecraftServer server) {
        if (!BaneConfig.attrGuard) {
            return; // 【CR85e】attrGuard 从死键变成真闸：关掉=不检测也不写回
        }
        long now = TrustedClock.monoMillis();
        if (now - lastAttrCheck < ATTR_CHECK_MS) {
            return;
        }
        lastAttrCheck = now;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            try {
                checkAttributesFor(player);
            } catch (Throwable t) {
                SilentWatch.count("GuardTicker.guardAttributes", t);
            }
        }
    }

    /**
     * 对**一个玩家**做一轮属性对账（无节流；给 {@link #guardAttributes} 与 GameTest 共用）。
     *
     * @return 本轮写回的属性个数（0 = 地基没被动过）
     */
    public static int checkAttributesFor(Player player) {
        int fixes = 0;
        if (player == null) {
            return 0;
        }
        if (checkAttr(player, Attributes.MOVEMENT_SPEED)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.ATTACK_DAMAGE)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.MAX_HEALTH)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.ATTACK_SPEED)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.ARMOR)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.ARMOR_TOUGHNESS)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.KNOCKBACK_RESISTANCE)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.LUCK)) {
            fixes++;
        }
        // 第31轮修3：攻距（Forge 属性）也守护
        try {
            if (checkAttr(player, net.minecraftforge.common.ForgeMod.ENTITY_REACH.get())) {
                fixes++;
            }
        } catch (Throwable t) {
            SilentWatch.count("GuardTicker.reach", t);
        }
        return fixes;
    }

    /** @return true = 这次对账写回了（基线被改过） */
    private static boolean checkAttr(Player player, Attribute attribute) {
        try {
            AttributeInstance inst = player.getAttribute(attribute);
            if (inst == null) {
                return false;
            }
            double actual = inst.getBaseValue();
            double baseline = VanillaAttributes.playerBaseline(attribute);
            if (!VanillaAttributes.differs(actual, baseline)) {
                return false;
            }
            inst.setBaseValue(baseline);
            if (attribute == Attributes.MAX_HEALTH && player.getHealth() > player.getMaxHealth()) {
                player.setHealth(player.getMaxHealth());
            }
            GuardEvents.report("属性守护：" + attribute.getDescriptionId()
                    + " 被改动，已写回（" + VanillaAttributes.describe(attribute, actual) + "）");
            return true;
        } catch (Throwable t) {
            SilentWatch.count("GuardTicker.checkAttr", t);
            return false;
        }
    }
}