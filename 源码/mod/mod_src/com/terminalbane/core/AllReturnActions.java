package com.terminalbane.core;

import com.terminalbane.client.AgentBridge;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.entity.PartEntity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 【20261225 · 一键全局】全返回的统一执行入口。
 *
 * <p>{@link #setEnabled(boolean, String)} 是<b>一键全局开关</b>（控制器右键 / G 键 / K 界面共用）：
 * <ul>
 *   <li><b>开</b>：本地 {@code allReturnEnabled=true}，同步 agent {@code structuralMode=V,Z}、
 *       {@code allReturnAuto=true}、{@code allReturnStructural=true}，并 {@code applyAllReturnNow(true)}
 *       立即对<b>所有已加载外部模组类（含隐藏类，由 agent 清隐藏位后重转换）</b>生效；</li>
 *   <li><b>关</b>：本地 {@code allReturnEnabled=false}、无条件清 {@code echoSoftShell=false}，
 *       agent 侧先恢复自动改写过的类（{@code applyAllReturnNow(false)}），再清空显式
 *       {@code structuralTargets} 并触发 unpin/恢复；</li>
 *   <li><b>软空壳不走这个开关</b>：{@code echoSoftShell} 仍只能由 K 界面【高级→回响】单独开；
 *       本开关开启/关闭都会把它置 false（关闭时走 {@code EchoSwitches.applyNow} 的关闭分支）。</li>
 * </ul>
 *
 * <p>单目标施放（{@link #apply(Player, Entity, String)}）仍保留：控制器/剑左键命中时按
 * {@link BaneConfig#allReturnStructuralTargeting} 把<b>用户显式点名</b>的目标类登记进 agent 的
 * {@code structuralTargets}（类级哑火，不换类、不崩），隐藏类按归一化基类名登记（由 agent
 * unhide+retransform）；否则尝试实例级 Twin（{@link AllReturn#silence}）；修426 禁换类的实体按
 * {@code allReturnEntityExperiment} / {@code allReturnControllerEntityFallback} 处理。
 * 开关关闭（{@code allReturnEnabled=false}）时 {@code apply()} 返回 false，调用方继续走普通处决链。
 *
 * <p><b>【20261225 · 护栏约定，与 agent OverrideStripper 对齐】</b>全局开启时这里<b>绝不</b>把全部第三方
 * 类（或“自动目标”）写进 {@code structuralTargets}：{@code structuralTargets} 只放用户显式点名的目标。
 * 纯自动目标（仅由 {@code allReturnAuto} 命中）由 agent 识别，OverrideStripper 对其只剥其余死亡链、
 * <b>不剥</b> getHealth/setHealth/isDeadOrDying/isAlive 等读血/判死覆写，避免 2026-12-25 04:00 局
 * BossEntity 因健康覆写被剥而“新放出生物 0 血”重演。{@link AllReturnAutoTargets} 在全局开启时也不自动填表。
 *
 * <p>被全返回处理的目标会登记到 {@link Engagement}，同时 {@code EntityPressure} 与 tick 冻结
 * 会通过 {@link #isProtected(Entity)} 跳过它们，避免“刚全返回完又被压力层清血处决”。
 */
public final class AllReturnActions {

    /** 来源：控制器物品（潜行左键=撤销登记）。 */
    public static final String SOURCE_CONTROLLER = "controller";
    /** 来源：剑/处决链（始终登记结构目标，不因潜行而撤销）。 */
    public static final String SOURCE_SWORD = "sword";

    /** 【20261225】最近一次全局开关请求仍在等待 agent 就绪（null=无待同步；TRUE=待开；FALSE=待关）。 */
    private static volatile Boolean pendingGlobal = null;
    /** 待同步请求的来源（只进日志）。 */
    private static volatile String pendingGlobalWhy = "";
    /** 待同步重试退避：已重试次数 / 下一次允许重试的单调毫秒（避免 agent 永久不就绪时每 500ms 写盘+热重载）。 */
    private static volatile int pendingAttempts = 0;
    private static volatile long pendingNextTryMs = 0L;

    private AllReturnActions() {
    }

    /**
     * 【20261225 · 一键全局】统一开关入口（G 键 / 控制器右键 / K 界面）。
     *
     * <p>开 = 本地 {@code allReturnEnabled=true}（保存）→ 确保 {@code echoSoftShell=false} →
     * 推给 agent（{@code structuralMode=V,Z}、{@code allReturnAuto=true}、{@code allReturnStructural=true}、
     * {@code touchReload()}）→ {@code applyAllReturnNow(true)} 立即对已加载外部模组类（含隐藏类）生效。
     * 全局自动不依赖 {@code structuralTargets}，因此<b>不清空</b>已有的用户显式目标（不批量写入）。
     *
     * <p>关 = 本地 {@code allReturnEnabled=false}（保存）→ 确保 {@code echoSoftShell=false} 并走
     * {@code EchoSwitches.applyNow} 的软空壳关闭分支（不会按旧值顶回）→ agent 侧
     * {@code setAllReturnAuto(false)} / {@code setAllReturnStructural(false)} →
     * {@code applyAllReturnNow(false)} 先恢复自动改写的类 → 清空显式 {@code structuralTargets} →
     * {@code touchReload()} → {@code applyStructuralNowAsync} 触发 unpinAll + 旧 targets 恢复 →
     * 再 {@code touchReload()} 确保运行期为 false。
     *
     * <p>agent 未加载/未就绪时：本地目标状态照用户意图保存，但会立即在聊天栏/日志标明
     * “agent 未连接/未就绪，暂未生效/恢复未确认”，并把请求记为 pending 由
     * {@link #reconcilePending()}（{@code EchoSwitches.tick} 每 500ms 调）自动补发；绝不谎报成功。
     *
     * @param enabled 目标全局状态（true=一键全局全返回开；false=关闭并恢复）
     * @param source  来源（仅用于日志/聊天反馈）
     * @return true = 已成功调度 agent（applyAllReturnNow 返回 &gt;0）；false = 未连接/未就绪/失败（已记 pending）
     */
    public static boolean setEnabled(boolean enabled, String source) {
        final String why = source == null ? "?" : source;
        boolean synced = false;
        try {
            // ① 本地状态先落地：先置 allReturnEnabled / echoSoftShell=false，避免 EchoSwitches 的
            //    “软空壳关闭”分支按旧 allReturnEnabled 顶回；控制器开关永远不通过软空壳做全局。
            BaneConfig.allReturnEnabled = enabled;
            BaneConfig.echoSoftShell = false;
            try {
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
            // ② 让 EchoSwitches 立即对账软空壳：若上一刻软空壳还开着，会走 applySoftShell(false)。
            //    applySoftShell(false) 按 allReturnEnabled 决定：开 ⇒ 保留控制器全局（V,Z+auto/structural=true）；
            //    关 ⇒ 全关并恢复（不再出现上轮“聊天栏说关、agent 仍 enable=true”的假关）。
            try {
                EchoSwitches.applyNow("全返回开关:" + why);
            } catch (Throwable ignored) {
            }
            // ③ 推给 agent（见 pushGlobalToAgent 的开关顺序与护栏约定）
            synced = pushGlobalToAgent(enabled, why);
        } catch (Throwable t) {
            SilentWatch.note("AllReturnActions.setEnabled", t);
        }
        // ④ pending 记账：失败时不把“失败”说成成功；稍后 agent 就绪自动补发。
        if (synced) {
            pendingGlobal = null;
            pendingAttempts = 0;
        } else {
            pendingGlobal = Boolean.valueOf(enabled);
            pendingGlobalWhy = why;
            pendingAttempts = 0;
            // 首次补发等 2s（给 agent 启动/就绪留时间）；失败后指数退避（见 reconcilePending）
            pendingNextTryMs = TrustedClock.monoMillis() + 2000L;
        }
        try {
            String agentState = !AgentBridge.isLoaded() ? "agent未加载"
                    : (synced ? "已调度" : "未就绪/失败(待重试)");
            GuardEvents.reportThrottled("allreturnEnabled",
                    "[全返回] 全局开关[" + why + "] ⇒ "
                            + (enabled ? "开（全局自动，含隐藏类；再按同键关闭恢复）" : "关（恢复被改写类，清空显式结构目标）")
                            + "｜agent同步=" + agentState
                            + "｜运行期 allReturnAuto=" + AgentBridge.runtimeValue("allReturnAuto", "?")
                            + " allReturnStructural=" + AgentBridge.runtimeValue("allReturnStructural", "?")
                            + " mode=" + AgentBridge.runtimeValue("structuralMode", "?")
                            + "｜软空壳=" + (BaneConfig.echoSoftShell ? "开" : "关")
                            + "｜纯自动目标不写 structuralTargets");
        } catch (Throwable ignored) {
        }
        return synced;
    }

    /**
     * 【20261225】把全局开关推给 agent。返回 true = applyAllReturnNow 已调度（&gt;0）。
     *
     * <p>顺序是执行契约（与 lead / agent 对齐）：
     * <ul>
     *   <li>开：mode=V,Z → allReturnAuto=true → allReturnStructural=true → touchReload → applyAllReturnNow(true)。
     *       不清空/不批量写入 structuralTargets（保留用户显式目标；纯自动目标不写成显式，防绕过只读血覆写护栏）。
     *       若 agent 未加载：<b>不</b>把 true 写进 agent 配置，避免下次带 agent 启动时在启动安全复位之前自动全局压平。</li>
     *   <li>关：setAllReturnAuto(false) / setAllReturnStructural(false) → applyAllReturnNow(false)（先恢复自动目标）→
     *       setStructuralTargets("") → touchReload() → applyStructuralNowAsync（空 targets ⇒ agent unpinAll +
     *       旧 targets 恢复）→ touchReload()（确保配置/运行期为 false）。
     *       agent 未加载时仍把 agent 配置写回全关（安全方向），但不返回成功。</li>
     * </ul>
     */
    private static boolean pushGlobalToAgent(boolean enabled, String why) {
        try {
            boolean loaded = AgentBridge.isLoaded();
            if (enabled) {
                if (!loaded) {
                    return false;
                }
                AgentBridge.setStructuralMode("V,Z");
                // 【20261225】把 V,Z 也落盘：若上一刻软空壳曾把缓存里的 structuralMode=ALL 随某次 flush 写进
                //   agent 文件，hot reload 会把运行期 V,Z 读回 ALL（等于又变相打开软空壳）。dirty 由下次
                //   touchReload 的 flush 写盘；这里紧跟着就会 touchReload，故文件必定是 V,Z。
                AgentBridge.setString("structuralMode", "V,Z");
                AgentBridge.setAllReturnAuto(true);
                AgentBridge.setAllReturnStructural(true);
                // 【护栏】这里绝不调用 setStructuralTargets 批量写类：
                //   全局自动由 agent AllReturnAuto 自己识别；structuralTargets 只放用户显式点名的目标。
                //   否则纯自动目标会被误当成“显式目标”，绕过 agent OverrideStripper 的
                //   “自动目标不剥 getHealth/setHealth/isDeadOrDying/isAlive 覆写”护栏（上轮 0 血事故）。
                AgentBridge.touchReload();
                int r = AgentBridge.applyAllReturnNow(true, why + "·全局全返回开");
                return r > 0;
            }
            // 关闭：先恢复自动目标，再清空显式结构目标并触发 unpinAll/恢复。
            AgentBridge.setStructuralMode("V,Z");
            AgentBridge.setAllReturnAuto(false);
            AgentBridge.setAllReturnStructural(false);
            if (loaded) {
                int r = AgentBridge.applyAllReturnNow(false, why + "·全局全返回关并恢复");
                AgentBridge.setStructuralTargets("");
                AgentBridge.touchReload();
                int st = AgentBridge.applyStructuralNowAsync(why + "·全返回关闭·清空结构目标");
                if (st <= 0) {
                    GuardEvents.reportThrottled("allreturnUnpinPending",
                            "[全返回] 关闭：清空结构目标后的 unpin/恢复未调度（agent 未就绪/旧版）⇒ 等热重载兜底");
                }
                AgentBridge.touchReload();
                return r > 0;
            }
            // agent 未加载：仍把 agent 配置写回全关（安全方向），但不谎报已调度恢复。
            AgentBridge.setStructuralTargets("");
            AgentBridge.touchReload();
            return false;
        } catch (Throwable t) {
            SilentWatch.note("AllReturnActions.pushGlobal", t);
            return false;
        }
    }

    /**
     * 【20261225】延迟对账：setEnabled 时若 agent 未就绪/未连接，记 pending；由
     * {@code EchoSwitches.tick()}（500ms）→ {@code applyNow} 触发补发。
     * 仅当本地开关仍与 pending 期望一致、且软空壳关闭（软空壳接管全局时不应把 mode=ALL 降回 V,Z）时补发。
     *
     * @return true = 本次补发成功
     */
    public static boolean reconcilePending() {
        Boolean pending = pendingGlobal;
        if (pending == null) {
            return false;
        }
        try {
            boolean want = pending.booleanValue();
            if (BaneConfig.allReturnEnabled != want) {
                pendingGlobal = null; // 本地已另有决定：以本地为准
                pendingAttempts = 0;
                return false;
            }
            if (BaneConfig.echoSoftShell) {
                return false; // 软空壳开着：由 EchoSwitches 接管 agent 全局
            }
            if (!AgentBridge.isLoaded()) {
                return false;
            }
            // 【20261225】重试退避：首次 2s，失败后 4s→8s→16s→30s 封顶；避免 agent 永久未就绪时
            //   每 500ms 重复写 agent 配置 + touchReload 触发无意义热重载。
            long now = TrustedClock.monoMillis();
            if (now < pendingNextTryMs) {
                return false;
            }
            pendingAttempts++;
            long backoff = 2000L << Math.min(pendingAttempts, 4);
            pendingNextTryMs = now + Math.min(30000L, backoff);
            if (pushGlobalToAgent(want, (pendingGlobalWhy == null ? "?" : pendingGlobalWhy) + "·延迟重试")) {
                pendingGlobal = null;
                pendingAttempts = 0;
                GuardEvents.reportThrottled("allreturnPendingOk",
                        "[全返回] 延迟同步成功：全局全返回=" + (want ? "开" : "关")
                                + "（agent 已就绪；运行期 allReturnAuto="
                                + AgentBridge.runtimeValue("allReturnAuto", "?") + "）");
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("AllReturnActions.reconcilePending", t);
        }
        return false;
    }

    /**
     * 聊天栏/tooltip 统一的全局状态文本：本地开关 + 是否待 agent 同步。
     * （调用方在 setEnabled 之后立即取用，能得到“开（待 agent 就绪）/关（待 agent 确认恢复）”的真实状态。）
     */
    public static String stateLabel() {
        boolean on = BaneConfig.allReturnEnabled;
        if (pendingGlobal != null) {
            return on ? "§e开（待 agent 就绪）" : "§e关（待 agent 确认恢复）";
        }
        return on ? "§a开" : "§c关";
    }

    /**
     * 当前全返回是否处于“打开即生效”状态（本地开关 + agent 自动模式）。
     * 【20261225】加 isLoaded：agent 未加载时不能因为本地/文件值为 true 就当成 auto 已生效。
     */
    public static boolean isAutoActive() {
        try {
            return AgentBridge.isLoaded()
                    && (BaneConfig.allReturnEnabled || BaneConfig.echoSoftShell)
                    && AgentBridge.allReturnAuto();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 若全返回开启，则对目标施放全返回。
     *
     * @return true = 已处理（调用方应消费这次攻击，不再走处决链）
     */
    public static boolean apply(Player player, Entity target, String source) {
        try {
            if (!BaneConfig.allReturnEnabled) {
                return false;
            }
            if (player == null || target == null || target == player) {
                return false;
            }
            if (target.level() == null || target.level().isClientSide()) {
                return false;
            }
            if (!CombatPolicy.mayAttack(player, target)) {
                return false;
            }
            Entity policy = target;
            if (target instanceof PartEntity<?> part && part.getParent() != null) {
                policy = part.getParent();
            }
            // 玩家主动出手：此后才允许压力层/冻结把这实体当对手。
            Engagement.mark(policy);
            if (BaneCore.isRealPlayer(policy)) {
                player.displayClientMessage(Component.literal(
                        "§c[终端禁令] 目标是真玩家，拒绝施放全返回"), true);
                return false;
            }
            // 【修713】结构全返回：把目标类名登记进 agent 的 structuralTargets（类级哑火，不换类）。
            if (BaneConfig.allReturnStructuralTargeting) {
                String cn = policy.getClass().getName();
                // 【20261225 · 隐藏类支持】归一化为基类斜杠名（去 /0x… 与 +0x…；点号→斜杠）。
                //   例：某外部实现.某实体模组.entity.某实体模组实体/0x0000000800de0000
                //    ⇒ plz/lizi/某实体模组/entity/某实体模组实体；agent 据此匹配隐藏类实例并 unhide+retransform。
                String slash = baseSlashName(policy.getClass());
                boolean hidden = looksHiddenClass(policy.getClass());
                if (SOURCE_CONTROLLER.equals(source) && player.isShiftKeyDown()) {
                    boolean removed = unregisterStructuralTarget(slash);
                    player.displayClientMessage(Component.literal(
                            "§b[终端禁令]§r 结构全返回" + (removed ? "已撤销：§e" : "本来未登记（或 agent 未就绪）：§7")
                                    + (hidden ? slash + "§8（基类名；原始 " + cn + "）" : cn)), false);
                    GuardEvents.reportThrottled("allreturnActionUnreg",
                            "[全返回] 结构登记撤销 ⇒ " + (hidden ? slash + "（隐藏类基类名；原始 " + cn + "）" : cn)
                                    + (removed ? "（已移除）" : "（本未登记）"));
                    return true;
                }
                if (!structuralPossible(policy.getClass())) {
                    // 仅当类名无法归一化（拿不到基类名）才回落；隐藏类不再在这里被拒绝。
                    player.displayClientMessage(Component.literal(
                            "§e[终端禁令]§r 目标类名无法归一化（不是可登记的结构目标）：§7" + cn
                            + "§r ⇒ 改走实例/回落处决"), true);
                    GuardEvents.reportThrottled("allreturnHiddenSkip",
                            "[全返回] 类名无法归一化（非隐藏类限制）⇒ 改走实例/回落： " + cn);
                } else if (hidden && !hiddenRetransformSupported()) {
                    // 【20261225 · 隐藏类能力探测】旧 agent / native 隐藏位解锁不可用：
                    //   不登记（否则写进名单也空转且不回落 = 谎报成功），明确提示并走实例/回落处决。
                    player.displayClientMessage(Component.literal(
                            "§e[终端禁令]§r 当前 agent 不支持隐藏类重转换（需新版 agent 清隐藏位）：§7" + cn
                                    + "§r ⇒ 跳过结构路线，改走实例/回落处决"), true);
                    GuardEvents.reportThrottled("allreturnHiddenUnsupported",
                            "[全返回] 隐藏类目标未登记：agent.hiddenRetransformSupported=false ⇒ 改走实例/回落： " + cn);
                } else {
                    boolean okReg = registerStructuralTarget(slash);
                    if (okReg) {
                        if (hidden) {
                            player.displayClientMessage(Component.literal(
                                    "§b[终端禁令]§r 结构全返回已登记并立即应用（隐藏类→基类）：§e" + slash
                                            + "§r｜§8原始名 " + cn
                                            + "§r｜§7由 agent 清隐藏位后重转换；可用控制器潜行左键撤销"), false);
                            GuardEvents.reportThrottled("allreturnActionReg",
                                    "[全返回] 隐藏类目标登记基类名 " + slash
                                            + "，由 agent unhide+retransform（原始名 " + cn + "）");
                        } else {
                            player.displayClientMessage(Component.literal(
                                    "§b[终端禁令]§r 结构全返回已登记并立即应用：§e" + cn
                                    + "§r｜§7类级：同类所有实例的 void/boolean 方法恒返回默认值（不处决）"
                                    + "；可用控制器潜行左键撤销"), false);
                            GuardEvents.reportThrottled("allreturnActionReg",
                                    "[全返回] 结构登记 ⇒ " + cn + "（成功，已触发立即重写）");
                        }
                        return true;
                    }
                    player.displayClientMessage(Component.literal(
                            "§c[终端禁令] 结构全返回登记失败（agent 未挂/未就绪/配置不可写）："
                                    + (hidden ? slash + "§8（原始 " + cn + "）" : cn)
                                    + "§r ⇒ 改走实例/回落处决"), false);
                    GuardEvents.reportThrottled("allreturnActionReg",
                            "[全返回] 结构登记失败 ⇒ 改走实例/回落： " + (hidden ? slash : cn));
                }
                // 结构路线不可用/失败：继续向下走实例路线与回落处决
            }
            // 实例级路线：修426 禁换类的实体按实验/回落配置处理。
            if (AllReturn.forbidden(policy.getClass())) {
                if (BaneConfig.allReturnEntityExperiment) {
                    AllReturn.allowExperiment(policy.getClass());
                    player.displayClientMessage(Component.literal(
                            "§c[终端禁令·实验] 已临时放行实体类换 Twin：" + policy.getClass().getName()
                                    + "§r ⇒ 若客户端崩溃＝修426 的 CCE 复现；重启/退世界自动清除"), false);
                } else {
                    String why = "全返回不适用于实体（修426 禁换类：会崩客户端）";
                    if (!BaneConfig.allReturnControllerEntityFallback) {
                        player.displayClientMessage(Component.literal(
                                "§c[终端禁令] " + why + "；本次不生效（可开 allReturnControllerEntityFallback 回落处决）"), true);
                        return false;
                    }
                    KillContext.nextTrigger(SOURCE_CONTROLLER.equals(source) ? "controller" : "sword");
                    boolean handled = BaneCore.execute(policy, player);
                    player.displayClientMessage(Component.literal(
                            "§b[终端禁令]§r " + why + " ⇒ 已交常规处决链"
                                    + (handled ? "（已处理）" : "（未确认，可再补一刀）")), false);
                    GuardEvents.reportThrottled("allreturnActionFallback",
                            "[全返回] 实体目标（修426 禁换类）⇒ 回落常规处决链 ⇒ "
                                    + policy.getType().toShortString() + (handled ? " 已处理" : " 未确认"));
                    return handled;
                }
            }
            boolean ok = AllReturn.silence(policy, BaneConfig.allReturnLevel);
            AllReturn.noteUse(policy.getType().toShortString() + (ok ? "✔" : "✘"));
            String tail = ok ? "§a 已施放"
                    : "§c 失败（" + AllReturn.lastRefusalLabel() + "）";
            player.displayClientMessage(Component.literal(
                    "§b[终端禁令]§r 全返回 → " + policy.getType().toShortString() + tail), false);
            GuardEvents.reportThrottled("allreturnActionCast",
                    "[全返回] 左键施放 ⇒ " + policy.getType().toShortString()
                            + (ok ? " 成功" : " 失败：" + AllReturn.lastRefusalLabel()));
            if (!ok && BaneConfig.allReturnControllerEntityFallback) {
                KillContext.nextTrigger(SOURCE_CONTROLLER.equals(source) ? "controller" : "sword");
                boolean handled = BaneCore.execute(policy, player);
                player.displayClientMessage(Component.literal(
                        "§b[终端禁令]§r 全返回失败 ⇒ 已交常规处决链"
                                + (handled ? "（已处理）" : "（未确认）")), false);
                return handled;
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("AllReturnActions.apply", t);
            return false;
        }
    }

    /**
     * 【20261225 · 隐藏类支持】结构路线是否可能：只要能把类名归一化出基类斜杠名就放行（隐藏类也放行）。
     * <p>隐藏类由 agent 侧清 {@code Klass::_access_flags} 隐藏位后 unhide+retransform（见 HiddenTransformer），
     * mod 侧不再调用 {@code Class.isHidden()}（避免低版本 JDK 反射失败），只用类名字符串判断。
     */
    private static boolean structuralPossible(Class<?> c) {
        if (c == null) {
            return false;
        }
        try {
            return !baseSlashName(c).isEmpty();
        } catch (Throwable t) {
            // 归一化异常时不炸；退回旧判据（名字里带隐藏后缀才拒绝，其它按可登记处理）
            try {
                String n = c.getName();
                return n != null && !n.isEmpty() && n.indexOf("/0x") < 0 && n.indexOf("+0x") < 0;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    /**
     * 【20261225】探测当前 agent 是否支持隐藏类 unhide+retransform
     * （{@code com.terminalbane.agent.TBAgent.hiddenRetransformSupported()}，hidden-native 提供的稳定探测点）。
     * 旧 agent 没有该方法（NoSuchMethodException）或 native 解锁不可用 ⇒ 返回 false（按不支持处理并回落）。
     */
    public static boolean hiddenRetransformSupported() {
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false,
                    ClassLoader.getSystemClassLoader());
            Object r = c.getMethod("hiddenRetransformSupported").invoke(null);
            return r instanceof Boolean && ((Boolean) r).booleanValue();
        } catch (Throwable ignored) {
            // 旧 agent / agent 未加载 / 方法缺失：按不支持处理
            return false;
        }
    }

    /** 类名是否像隐藏类（隐藏类名字带 /0x…、+0x… 或 .0x… 后缀；纯字符串判断，不反射）。 */
    public static boolean looksHiddenClass(Class<?> c) {
        try {
            return looksHiddenName(c == null ? null : c.getName());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 名字形态判断隐藏类（点/斜杠混合都认）。 */
    public static boolean looksHiddenName(String name) {
        if (name == null) {
            return false;
        }
        String s = name.replace('.', '/');
        return s.indexOf("/0x") >= 0 || s.indexOf("+0x") >= 0;
    }

    /**
     * 【20261225 · 隐藏类支持】把类名归一化成基类斜杠名：
     * <ul>
     *   <li>点号 → 斜杠（隐藏类名字可能是点+斜杠混合）；</li>
     *   <li>去掉 {@code /0x...} 与 {@code +0x...} 后缀（如
     *       {@code 某外部实现.某实体模组.entity.某实体模组实体/0x0000000800de0000}
     *       ⇒ {@code plz/lizi/某实体模组/entity/某实体模组实体}）；</li>
     *   <li>空/无效返回空串（调用方据此回落）。</li>
     * </ul>
     * 纯字符串处理，不 {@code Class.forName}，不会触发隐藏类加载异常。
     */
    public static String normalizeSlashName(String name) {
        if (name == null) {
            return "";
        }
        String s = name.trim().replace('.', '/');
        int cut = -1;
        int a = s.indexOf("/0x");
        if (a >= 0) {
            cut = a;
        }
        int b = s.indexOf("+0x");
        if (b >= 0 && (cut < 0 || b < cut)) {
            cut = b;
        }
        if (cut > 0) {
            s = s.substring(0, cut);
        } else if (cut == 0) {
            return "";
        }
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        return s.trim();
    }

    /** 取类的基类斜杠名（隐藏类归一到基类名；失败返回空串）。 */
    public static String baseSlashName(Class<?> c) {
        try {
            return normalizeSlashName(c == null ? null : c.getName());
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 剑右键松开时的全维度全返回：把各维度里可处理的活体逐个按当前全返回配置处理，
     * 不调用 {@code BaneCore.execute} 处决（除非显式开了回落且实例路线失败）。
     *
     * @return 已处理的目标数量
     */
    public static int sweep(ServerPlayer player, String source) {
        try {
            if (player == null || !BaneConfig.allReturnEnabled) {
                return 0;
            }
            if (!BaneConfig.combatMaster || !BaneConfig.swordRightClickAll || ModeGate.noIntervention()) {
                return 0;
            }
            MinecraftServer server = player.getServer();
            if (server == null) {
                return 0;
            }
            if (!server.isSameThread()) {
                server.execute(() -> sweep(player, source));
                return 0;
            }
            int applied = 0;
            final int maxTargets = BaneConfig.swordReleaseMaxTargets;
            Set<String> registered = new HashSet<String>();
            long deadline = TimeBudget.deadline(30);
            java.util.List<ServerLevel> levels = new java.util.ArrayList<ServerLevel>();
            if (BaneConfig.swordReleaseCrossDimension) {
                for (ServerLevel l : server.getAllLevels()) {
                    if (l != null) {
                        levels.add(l);
                    }
                }
            } else {
                ServerLevel cur = player.serverLevel();
                if (cur != null) {
                    levels.add(cur);
                }
            }
            outer:
            for (ServerLevel lv : levels) {
                List<Entity> batch;
                try {
                    batch = EntityTablePurge.allEntities(lv);
                } catch (Throwable tt) {
                    batch = new ArrayList<Entity>();
                }
                if (batch.isEmpty()) {
                    try {
                        for (Entity ee : lv.getAllEntities()) {
                            batch.add(ee);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                for (Entity e : batch) {
                    try {
                        if (maxTargets > 0 && applied >= maxTargets) {
                            GuardEvents.reportThrottled("allreturnMaxTargets",
                                    "[20261222 全返回上限] 已达 " + maxTargets + " 个目标，余下跳过（swordReleaseMaxTargets）");
                            break outer;
                        }
                        if (e == null || e == player || e.isRemoved() || !(e instanceof LivingEntity)) {
                            continue;
                        }
                        if (e instanceof Player) {
                            continue;
                        }
                        if (ClassOrigin.isSelfClass(e.getClass())) {
                            continue;
                        }
                        if (!CombatPolicy.mayAttack(player, e)) {
                            continue;
                        }
                        // 【本局修复】右键只解除“玩家已实际出手交战过”的第三方目标：
                        //   1) 不会因右键误伤全图原版生物（原版类不做类级结构哑火）；
                        //   2) 玩家没碰过的刷出实体不会被全返回或处决。
                        if (!Engagement.isEngaged(e)) {
                            continue;
                        }
                        if (e.getClass().getName().startsWith("net.minecraft.")) {
                            continue;
                        }
                        if (TimeBudget.expired(deadline)) {
                            GuardEvents.reportThrottled("allreturnSweepTrunc",
                                    "[全返回·右键] 30ms 预算用尽，本轮已处理 " + applied + " 个目标（余下下轮再按）");
                            break outer;
                        }
                        Engagement.mark(e);
                        if (BaneConfig.allReturnStructuralTargeting && structuralPossible(e.getClass())) {
                            // 【20261225】隐藏类同样归一化成基类斜杠名登记（agent 负责 unhide+retransform）。
                            // 【护栏】全局自动全返回开着时不再把交战目标批量写进 structuralTargets
                            //   （那会把纯自动目标升级成“显式目标”，绕过只读血覆写护栏）；全局 auto 已覆盖它们。
                            if (!isAutoActive()) {
                                String slash = baseSlashName(e.getClass());
                                if (!slash.isEmpty() && registered.add(slash)) {
                                    registerStructuralTarget(slash);
                                }
                            }
                            applied++;
                        } else {
                            if (AllReturn.forbidden(e.getClass()) && BaneConfig.allReturnEntityExperiment) {
                                AllReturn.allowExperiment(e.getClass());
                            }
                            boolean ok = AllReturn.silence(e, BaneConfig.allReturnLevel);
                            if (ok) {
                                applied++;
                            } else if (BaneConfig.allReturnControllerEntityFallback) {
                                KillContext.nextTrigger(SOURCE_CONTROLLER.equals(source) ? "controller" : "sword");
                                if (BaneCore.execute(e, player)) {
                                    applied++;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                        /* 单个实体失败不连累其余 */
                    }
                }
            }
            GuardEvents.reportThrottled("allreturnSweep",
                    "[全返回·右键] 处理 " + applied + " 个目标（结构路线="
                            + BaneConfig.allReturnStructuralTargeting + "；登记类=" + registered.size() + "）");
            return applied;
        } catch (Throwable t) {
            SilentWatch.note("AllReturnActions.sweep", t);
            return 0;
        }
    }

    // ------------------------------------------------------------------ 结构全返回登记（agent 侧）

    /**
     * 把类加入 agent 的 structuralTargets + 打开结构全返回 + 触发热重载（幂等）。
     * 【20261225】输入先归一化成基类斜杠名（隐藏类剥 /0x…、+0x…）；agent 未加载/立即应用未调度时返回
     * false（不谎报成功，让调用方走实例/回落处决）。该名单只放用户显式点名的目标：全局一键开关
     * （setEnabled）绝不批量写它。
     */
    public static boolean registerStructuralTarget(String slashName) {
        try {
            final String norm = normalizeSlashName(slashName);
            if (norm.isEmpty()) {
                return false;
            }
            if (!AgentBridge.isLoaded()) {
                GuardEvents.reportThrottled("allreturnRegNoAgent",
                        "[全返回] 结构登记未执行（agent 未加载）：" + norm);
                return false;
            }
            List<String> list = structuralList();
            boolean exists = false;
            for (String e : list) {
                if (norm.equals(normalizeSlashName(e))) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                list.add(norm);
            }
            AgentBridge.setStructuralTargets(String.join(",", list));
            AgentBridge.setAllReturnStructural(true);
            AgentBridge.touchReload();
            // 【修 · 全返回对实体没生效】以前只等 agent 10 秒 mtime 轮询；点名后立即在后台重写已加载类。
            // 【20261225】隐藏类：agent 按基类名匹配隐藏类实例 → 清隐藏位 → retransform；旧版 agent 返回 -1。
            int r = AgentBridge.applyStructuralNowAsync("结构全返回登记: " + norm);
            if (r <= 0) {
                GuardEvents.reportThrottled("allreturnRegNoApply",
                        "[全返回] 结构登记已写名单但立即应用未调度（agent 未就绪/旧版）⇒ 不谎报成功，交调用方回落："
                                + norm);
                return false;
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("AllReturnActions.registerStructural", t);
            return false;
        }
    }

    /**
     * 撤销登记：按归一化基类名移除该类（隐藏类/点号旧条目一并对齐）；
     * 列表空且全局全返回未开时把结构全返回开关关掉；全局开着时保持 allReturnStructural=true。
     */
    public static boolean unregisterStructuralTarget(String slashName) {
        try {
            final String norm = normalizeSlashName(slashName);
            if (norm.isEmpty()) {
                return false;
            }
            List<String> list = structuralList();
            List<String> kept = new ArrayList<String>();
            List<String> removedEntries = new ArrayList<String>();
            for (String e : list) {
                if (norm.equals(normalizeSlashName(e))) {
                    removedEntries.add(e);
                } else {
                    kept.add(e);
                }
            }
            if (removedEntries.isEmpty()) {
                // 本未登记：也尝试撤销同名的 native 钉住（幂等）
                AgentBridge.unpinClass(norm);
                return false;
            }
            AgentBridge.setStructuralTargets(String.join(",", kept));
            // 【修1295】同步撤销 native 钉住：否则这个类会被原生 CFLH 一直"顶回封印"，撤销等于没撤
            for (String e : removedEntries) {
                AgentBridge.unpinClass(e);
            }
            AgentBridge.unpinClass(norm);
            AgentBridge.unpinClass(slashName);
            // 全局自动全返回（allReturnEnabled）不依赖 targets：清空显式名单不应把 allReturnStructural 关掉。
            if (kept.isEmpty() && !BaneConfig.allReturnEnabled) {
                AgentBridge.setAllReturnStructural(false);
            }
            AgentBridge.touchReload();
            return true;
        } catch (Throwable t) {
            SilentWatch.note("AllReturnActions.unregisterStructural", t);
            return false;
        }
    }

    /** 当前 structuralTargets（逗号分隔 → 列表，去空；读失败返回空表）。 */
    public static List<String> structuralList() {
        List<String> list = new ArrayList<String>();
        try {
            String cur = AgentBridge.structuralTargets();
            if (cur != null) {
                for (String s : cur.split(",")) {
                    s = s.trim();
                    if (!s.isEmpty()) {
                        list.add(s);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("AllReturnActions.structuralList", t);
        }
        return list;
    }

    /**
     * 该实体是否正处于「全返回」保护中（实例 Twin 或所在类已被结构全返回点名）。
     * 压力层/冻结层据此跳过，避免把全返回目标再次自动处决。
     */
    public static boolean isProtected(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            if (AllReturn.isSilenced(e)) {
                return true;
            }
            String autoCls = e.getClass().getName();
            // 【全返回 · 打开即生效】开启自动模式后，外部模组实体都处于全返回保护中：
            //   压力层/冻结层不得把它们当普通对手提前处决（这正是“放出来就死”的教训）。
            if (isAutoActive() && !ClassOrigin.isSelfClass(e.getClass())
                    && !autoCls.startsWith("net.minecraft.") && !autoCls.startsWith("com.mojang.")
                    && !autoCls.startsWith("cpw.mods.") && !autoCls.startsWith("net.minecraftforge.")) {
                return true;
            }
            if (!AgentBridge.allReturnStructural()) {
                return false;
            }
            String raw = AgentBridge.structuralTargets();
            if (raw == null || raw.trim().isEmpty()) {
                return false;
            }
            String cls = e.getClass().getName();
            String dotted = cls.replace('/', '.');
            // 【20261225】隐藏类目标按归一化基类名匹配（structuralTargets 里存基类斜杠名）。
            String normCls = normalizeSlashName(cls);
            for (String s : raw.split(",")) {
                String t = s == null ? "" : s.trim();
                if (t.length() < 4) {
                    continue;
                }
                String td = t.replace('/', '.');
                if (cls.contains(t) || dotted.contains(td)) {
                    return true;
                }
                String tn = normalizeSlashName(t);
                if (tn.length() >= 4 && !normCls.isEmpty() && normCls.contains(tn)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }
}
