package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修1032】**战斗诊断输出到指令栏**（用户 21:29 局要求）。
 *
 * <p>为什么：用户看不到"我方这一刀走到哪一步、卡在哪"，也看不到"我受到了什么攻击、哪层防御拦下的"。
 * 本类把两件事做成聊天栏/指令栏的一行：
 * <ul>
 *   <li><b>[攻]</b>：{@link #beginAttack}/{@link #step}/{@link #endAttack} 在一次处决链的顶层记录
 *       步骤链（入口→闸门→适配→计划→真伤→写血→直杀→移除→深清→复核），最后一行给结果；
 *       链中途 return（没打死）时"步骤"最后一项就是卡点，配合结果里的 removed/在表 可直接定位。</li>
 *   <li><b>[防]</b>：{@link #defense} 在死亡事件/写血闸/移除闸/假人神躯拦截时打一行
 *       "来源 + 类型 + 防御 + 结果（拦下/放行）"。</li>
 * </ul>
 *
 * <p>纪律：
 * <ul>
 *   <li>只在**服务端主线程**发送（{@code displayClientMessage(Component.literal, false)} = 聊天栏）；</li>
 *   <li>按目标/来源节流（默认 2.5 秒同键一条），攻击链只在顶层结束时发一条；</li>
 *   <li>开关 {@code combatDiag}（默认开）；关闭时本类全部方法 O(1) 早退；</li>
 *   <li>只观测、不参与任何控制流判断（判定仍在 BaneCore/防御各层）。</li>
 * </ul>
 */
public final class CombatDiag {

    /** 同键节流窗口（毫秒）：同一目标/同一来源 2.5 秒最多一条。 */
    private static final long THROTTLE_MS = 2500L;
    /** 节流键上限（防对手刷不同 UUID 把 map 撑爆）。 */
    private static final int MAX_KEYS = 512;
    /** 诊断行发送计数（自证/体检页用）。 */
    private static final AtomicLong SENT = new AtomicLong();
    private static final AtomicLong SKIPPED = new AtomicLong();
    /** 键 → 上次发送时刻（final 容器：对手只回滚 static 非 final 字段）。 */
    private static final Map<String, Long> LAST = new ConcurrentHashMap<String, Long>();
    private static final ThreadLocal<Trace> CUR = new ThreadLocal<Trace>();
    private static final ThreadLocal<int[]> DEPTH = new ThreadLocal<int[]>();

    private CombatDiag() {
    }

    /** 一次处决链的顶层诊断轨迹。 */
    public static final class Trace {
        final String target;
        final Player attacker;
        final List<String> steps = new ArrayList<String>(CombatDiagFmt.MAX_STEPS + 2);
        boolean ended;

        Trace(String target, Player attacker) {
            this.target = target;
            this.attacker = attacker;
        }
    }

    /** 开关（配置异常按关处理，绝不影响战斗）。 */
    public static boolean enabled() {
        try {
            return BaneConfig.combatDiag;
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.enabled", t);
            return false;
        }
    }

    /**
     * 顶层进入处决链时调用（{@link BaneCore#execute} 顶层）。关闭/嵌套时返回 null，
     * 之后所有 step 自动变成空操作。
     */
    public static Trace beginAttack(Entity target, Player attacker) {
        try {
            if (!enabled()) {
                return null;
            }
            int[] d = DEPTH.get();
            if (d == null) {
                d = new int[]{0};
                DEPTH.set(d);
            }
            d[0]++;
            if (d[0] != 1) {
                return null;   // 内层（AbsolutePriority/重入）不重复开链/不重复发
            }
            String name = "-";
            try {
                name = target == null ? "null" : target.getName().getString();
            } catch (Throwable t) {
                SilentWatch.note("CombatDiag.targetName", t);
            }
            Trace trace = new Trace(name, attacker);
            CUR.set(trace);
            return trace;
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.beginAttack", t);
            return null;
        }
    }

    /** 记录一步（只有顶层 Trace 存在时才记；相邻同名自动去重）。 */
    public static void step(String stage) {
        try {
            Trace t = CUR.get();
            if (t == null || t.ended || stage == null) {
                return;
            }
            if (!t.steps.isEmpty() && stage.equals(t.steps.get(t.steps.size() - 1))) {
                return;
            }
            t.steps.add(stage);
        } catch (Throwable e) {
            SilentWatch.note("CombatDiag.step", e);
        }
    }

    /** 【修1032】把处决链真实阶段（KillTrace 的 mark 顺序）灌进 Trace（end 之前调用）。 */
    public static void replaySteps(Trace trace, java.util.List<String> stages) {
        try {
            if (trace == null || stages == null) {
                return;
            }
            for (String s : stages) {
                step(s);
            }
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.replaySteps", t);
        }
    }

    /**
     * 顶层结束：拼一行 [攻] 发给攻击者（拿不到攻击者时发给所有真人玩家）。
     *
     * @param result 结果短语（如 "ERASED" / "卡在移除｜removed=false 在表=true"）
     */
    public static void endAttack(Trace trace, String result) {
        try {
            int[] d = DEPTH.get();
            if (d != null && d[0] > 0) {
                d[0]--;
                if (d[0] == 0) {
                    DEPTH.remove();
                }
            }
            if (trace == null || trace.ended) {
                return;
            }
            trace.ended = true;
            if (CUR.get() == trace) {
                CUR.remove();
            }
            if (!enabled()) {
                SKIPPED.incrementAndGet();
                return;
            }
            String line = CombatDiagFmt.attackLine(trace.target, trace.steps, result);
            if (trace.attacker instanceof ServerPlayer sp) {
                sendTo(sp, line, "attack:" + trace.target);
            } else {
                broadcast(line, "attack:" + trace.target);
            }
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.endAttack", t);
        }
    }

    /** [防] 一行：来源/类型/防御/结果，按 victim+来源+类型 节流。 */
    public static void defense(Entity victim, String source, String type, String defense,
                               boolean blocked, String detail) {
        try {
            if (!enabled()) {
                return;
            }
            // 【2026-12-13】自伤测试期间不再打 [防] 行：那几行是防御审计口径，
            //   看着像"防住了"，实际此时 shouldBlockDeath=false、死亡已放行，容易误判。
            if (SelfKillPass.active(victim)) {
                return;
            }
            String key = "def:" + (victim == null ? "-" : victim.getUUID()) + ":" + source + ":" + type;
            if (!allow(key, THROTTLE_MS)) {
                SKIPPED.incrementAndGet();
                return;
            }
            String line = CombatDiagFmt.defenseLine(source, type, defense, blocked, detail);
            // 【修1032】我方假人（含裸靶）没有真连接：displayClientMessage 到它会丢包，
            //   改为广播给真人玩家（通常就 1 个），用户才看得到"[防]"行。
            if (victim instanceof ServerPlayer sp && !FakeHolderSpawner.isOurs(sp)) {
                sendTo(sp, line, key);
            } else {
                broadcast(line, key);
            }
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.defense", t);
        }
    }

    /**
     * 【20261222】**[收容] 行**：不死/自愈目标的收容状态。旧版复用 [防] 格式，打出来是
     * “拦下（…结果=收容成功）”，玩家容易误读成“又被攻击了”；现在改成 [收容] 短句。
     * 节流由调用方 {@code ImmortalCustody.printStage}（成功 30s/类、失败 5s/Job）负责。
     */
    public static void custody(Entity target, boolean ok, String detail) {
        try {
            if (!enabled()) {
                return;
            }
            String name = "-";
            try {
                name = target == null ? "-" : target.getName().getString();
            } catch (Throwable ignored) {
            }
            String line = "[收容] 目标=" + CombatDiagFmt.shortOf(name, CombatDiagFmt.MAX_FIELD)
                    + (ok ? " 结果=已收容（世界身份核验通过）" : " 结果=收容中（下轮续做）")
                    + (detail == null || detail.isEmpty() ? "" : "（" + CombatDiagFmt.shortOf(detail, 120) + "）");
            String key = "custody:" + (target == null ? "-" : target.getUUID());
            if (target instanceof ServerPlayer sp && !FakeHolderSpawner.isOurs(sp)) {
                sendTo(sp, line, key);
            } else {
                broadcast(line, key);
            }
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.custody", t);
        }
    }

    /**
     * 【修1032】[攻] 拒绝行：把"卡在哪一步/为什么拒绝"精确打到聊天栏。
     *
     * <p>为什么必须有：21:38:58 第三方终端那一刀，旧版 修885 用**硬编码文案**"攻击准入拒绝"吞掉了真因
     * （`CombatPolicy` 的 `target.level().isClientSide()` 静默 DENY），用户/审计都看不到"为什么"。
     * 这里输出：精确原因 + 线程名 + 客户端标记（同机/双端问题一眼分清）。
     */
    public static void attackDenied(Player actor, Entity target, String reason) {
        try {
            if (!enabled()) {
                return;
            }
            String name = "-";
            String type = "-";
            boolean clientSide = false;
            try {
                if (target != null) {
                    name = target.getName().getString();
                    type = target.getType().toShortString();
                    clientSide = target.level() != null && target.level().isClientSide();
                }
            } catch (Throwable t) {
                SilentWatch.note("CombatDiag.denyName", t);
            }
            String line = CombatDiagFmt.attackLine(name, java.util.Collections.singletonList("入口"),
                    "拒绝｜原因=" + CombatDiagFmt.shortOf(reason, 120)
                            + "｜类型=" + type
                            + "｜线程=" + Thread.currentThread().getName()
                            + "｜客户端=" + clientSide);
            String key = "deny:" + name + ":" + CombatDiagFmt.shortOf(reason, 48);
            if (!allow(key, THROTTLE_MS)) {
                SKIPPED.incrementAndGet();
                return;
            }
            try {
                if (actor instanceof ServerPlayer sp) {
                    sendTo(sp, line, key);
                } else if (actor != null) {
                    // 客户端线程（LocalPlayer）：displayClientMessage 直接进本地聊天栏（1.20.1 LocalPlayer 实现）
                    actor.displayClientMessage(Component.literal("§b" + line), false);
                    SENT.incrementAndGet();
                }
            } catch (Throwable t) {
                SilentWatch.note("CombatDiag.denySend", t);
            }
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.attackDenied", t);
        }
    }

    /**
     * 【修1037】[攻] 准入异常 fallback 行：目标 + "准入fallback放行(异常)" + 异常详情。
     *
     * <p>为什么要有：02:22 局篡改型生物的 `[攻]` 只有一行"拒绝｜精确原因=判定过程中的异常"，
     * 看不到异常是什么、也看不到链其实被自己挡掉了。现在判定异常对已知不死对手改判 ALLOW，
     * 同时打这行说明"这一刀是真的放行了"。
     */
    public static void attackFallback(Player actor, Entity target, String reason) {
        try {
            if (!enabled()) {
                return;
            }
            String name = target == null ? "-" : target.getName().getString();
            String line = CombatDiagFmt.attackLine(name, java.util.Collections.singletonList("入口"),
                    "准入fallback放行(异常)｜原因=" + CombatDiagFmt.shortOf(reason, 140)
                            + "｜线程=" + Thread.currentThread().getName());
            String key = "fallback:" + name;
            if (!allow(key, THROTTLE_MS)) {
                SKIPPED.incrementAndGet();
                return;
            }
            if (actor instanceof ServerPlayer sp) {
                sendTo(sp, line, key);
            } else if (actor != null) {
                actor.displayClientMessage(Component.literal("§b" + line), false);
                SENT.incrementAndGet();
            }
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.attackFallback", t);
        }
    }

    /**
     * 【修1039】`[右]` 右键诊断行：目标/模式/结果/原因（用户 13:51 局"在篡改型Boss区块按右键没反应"）。
     *
     * <p>纪律：≤1 条/2.5 秒/键；只在**服务端线程**打聊天栏（客户端线程只记账，避免同一条出现两遍）。
     */
    public static void rightClick(Player actor, Entity target, String mode, String result, String reason) {
        try {
            if (!enabled()) {
                return;
            }
            String name = "(空气/方块)";
            String type = "-";
            boolean clientSide = false;
            try {
                if (target != null) {
                    name = target.getName().getString();
                    type = target.getType().toShortString();
                }
                if (actor != null && actor.level() != null) {
                    clientSide = actor.level().isClientSide();
                }
            } catch (Throwable t) {
                SilentWatch.note("CombatDiag.rightName", t);
            }
            String line = "[右] 目标=" + CombatDiagFmt.shortOf(name, CombatDiagFmt.MAX_FIELD)
                    + " 模式=" + CombatDiagFmt.shortOf(mode, CombatDiagFmt.MAX_FIELD)
                    + " 结果=" + CombatDiagFmt.shortOf(result, CombatDiagFmt.MAX_FIELD)
                    + " 原因=" + CombatDiagFmt.shortOf(reason, 120)
                    + "（类型=" + CombatDiagFmt.shortOf(type, 24) + "）";
            String key = "right:" + name + ":" + mode;
            if (!allow(key, THROTTLE_MS)) {
                SKIPPED.incrementAndGet();
                return;
            }
            if (!clientSide && actor instanceof ServerPlayer sp) {
                sendTo(sp, line, key);
            } else {
                // 客户端线程：只进日志（服务端会用同样的键打一条聊天行）
                GuardEvents.reportThrottled("rightDiag1039:" + key, line + "｜线程=" + Thread.currentThread().getName());
                SKIPPED.incrementAndGet();
            }
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.rightClick", t);
        }
    }

    /** [防] 的"来源"字段：伤害源实体名（拿不到给类名/消息 id）。 */
    public static String sourceOf(DamageSource source) {
        try {
            if (source == null) {
                return "未知(空)";
            }
            Entity e = source.getEntity();
            if (e == null) {
                e = source.getDirectEntity();
            }
            if (e != null) {
                String n = e.getName().getString();
                return n + "@" + e.getClass().getSimpleName();
            }
            return "msg:" + source.getMsgId();
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.sourceOf", t);
            return "?";
        }
    }

    /** 节流：同键窗口内只放一次；map 超上限时整体清（宁可多发一条，不背无限内存）。 */
    private static boolean allow(String key, long windowMs) {
        try {
            if (key == null) {
                return true;
            }
            long now = TrustedClock.monoMillis();
            Long last = LAST.get(key);
            if (!CombatDiagFmt.canSend(now, last == null ? 0L : last.longValue(), windowMs)) {
                return false;
            }
            if (LAST.size() > MAX_KEYS) {
                LAST.clear();
            }
            LAST.put(key, Long.valueOf(now));
            return true;
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.allow", t);
            return false;
        }
    }

    /** 只发聊天栏（false = 聊天栏；actionbar 会被玩家忽略，用户要求"指令栏"）。 */
    private static void sendTo(ServerPlayer sp, String line, String key) {
        try {
            if (sp == null || sp.connection == null) {
                return;
            }
            MinecraftServer server = sp.getServer();
            if (server == null || !server.isSameThread()) {
                SKIPPED.incrementAndGet();   // 只在服务端主线程发；其它线程的调用只记账
                return;
            }
            sp.displayClientMessage(Component.literal("§b" + line), false);
            SENT.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.sendTo", t);
        }
    }

    /** 目标不是玩家（如自家假人被打）时发给所有在线真人；仍是每键节流后的低频。 */
    private static void broadcast(String line, String key) {
        try {
            MinecraftServer server = lastServer();
            if (server == null || !server.isSameThread()) {
                SKIPPED.incrementAndGet();
                return;
            }
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                if (sp != null && sp.connection != null) {
                    sp.displayClientMessage(Component.literal("§b" + line), false);
                }
            }
            SENT.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.broadcast", t);
        }
    }

    /** 缓存最近一次能拿到的 server（由 GuardTicker 每 tick 喂；拿不到时降级为丢弃）。 */
    private static volatile MinecraftServer LAST_SERVER;

    public static void bindServer(MinecraftServer server) {
        try {
            if (server != null) {
                LAST_SERVER = server;
            }
        } catch (Throwable t) {
            SilentWatch.note("CombatDiag.bindServer", t);
        }
    }

    private static MinecraftServer lastServer() {
        MinecraftServer s = LAST_SERVER;
        return s == null || s.isStopped() || !s.isRunning() ? null : s;
    }

    public static String line() {
        return "战斗诊断=发" + SENT.get() + "/节流" + SKIPPED.get() + "/键" + LAST.size();
    }
}
