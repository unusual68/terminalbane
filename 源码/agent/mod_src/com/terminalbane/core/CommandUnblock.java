package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraftforge.event.CommandEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【第32轮修89】**命令解锁**：把第三方"取消命令"的手拿开。
 *
 * <p>实测（反编译证据）：外部模组mod 的 {@code MyHelper#onCommand(CommandEvent)} 会在
 * 「服务器负载重」或「命令来自其它模组」时，直接 {@code event.setCanceled(true)} ——
 * 结果玩家在聊天栏敲的 {@code /say} 等命令**直接没反应**（日志里一条都不留）。
 * 它还会在「查实体」类命令（{@code say @e[type=…]}）前先把它自己藏进实体表的内层。
 *
 * <p>做法（两重、都是通用判据，不认名字、不针对任何 mod）：
 * <ol>
 *   <li>本类：以**最低优先级**（在所有人之后）再检查一次事件；只要发现"被取消了"，
 *       就把那个取消**撤销**（{@code setCanceled(false)}）。</li>
 *   <li>agent 侧：{@code blockCommandCancel}（默认开）会把「任何人对 {@code CommandEvent.setCanceled}
 *       的调用」在字节码层哑火 —— 从源头让这种"吞命令"的写法失效。</li>
 * </ol>
 * 开关：{@code true}（默认开，【MC世界】页有 UI）。
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class CommandUnblock {

    private CommandUnblock() {
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onCommand(CommandEvent event) {
        try {
            if (event == null) {
                return;
            }
            if (event.isCanceled()) {
                event.setCanceled(false);
                GuardEvents.reportThrottled("cmd-unblock", "命令解锁：已把一条被第三方取消的命令恢复");
            }
        } catch (Throwable t) {
            SilentWatch.note("CommandUnblock.onCommand", t);
        }
        // 【修340-W10 命令守卫】（红队第三轮 W10）——与上面的「解锁」**反方向**：
        //   危险命令（原版命令）＋ 目标含选择器 ＋ **发起者不是玩家** ⇒ 告警（可配置拦截）。
        //   为什么需要：命令层是「绕开所有 Java 防线」的官方后门（/clear 清包、/kill、/tp、/attribute…），
        //   原来的本类只做「解封」、完全不做「防用」⇒ 这条面是敞开的。
        try {
            commandGuard(event);
        } catch (Throwable t) {
            SilentWatch.note("CommandUnblock.guard", t);
        }
    }

    /** 【修340-W10】危险命令名单（原版命令的「能伤害玩家」子集；判据客观、不点名任何 mod）。 */
    private static final String[] DANGEROUS_CMDS = {
            "clear", "kill", "tp", "teleport", "attribute", "gamemode", "effect", "damage",
            "ban", "ban-ip", "kick", "op", "deop", "item", "ride", "give", "fill", "setblock",
            "summon", "difficulty", "weather", "time", "spreadplayers", "worldborder", "forceload"
    };

    private static final java.util.concurrent.atomic.AtomicLong CMD_GUARD_ALERTS =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【修340-W10】守卫告警累计（自检行 / 页 11 用）。 */
    public static long commandGuardAlerts() {
        return CMD_GUARD_ALERTS.get();
    }

    /** 【修340-W10】危险命令守卫：全反射取「命令串 / 目标选择器 / 发起者」，避免 Forge API 版本差异。 */
    private static void commandGuard(CommandEvent event) {
        try {
            // 【接手轮 · 复核 P1】★不能只看 commandGuard★：
            //   `lethalCommandBlock`（默认 true，docs/20 承诺的"护命闸"）在**同一个方法体内**，
            //   原来被这行早退连坐 —— 只要界面上把 commandGuard 关掉，护命闸就整段不可达（静默失去保护）。
            //   现在：两个开关都关才早退；下面各自管各自那段（通用守卫看 commandGuard，护命闸看 lethalCommandBlock）。
            if (event == null || !(BaneConfig.commandGuard || BaneConfig.lethalCommandBlock)) {
                return;
            }
            Object prs = null;
            try {
                prs = event.getClass().getMethod("getParseResults").invoke(event);
            } catch (Throwable ignored) {
            }
            if (prs == null) {
                return;
            }
            String raw = null;
            try {
                Object reader = prs.getClass().getMethod("getReader").invoke(prs);
                if (reader != null) {
                    Object s = reader.getClass().getMethod("getString").invoke(reader);
                    raw = s == null ? null : String.valueOf(s);
                }
            } catch (Throwable ignored) {
            }
            if (raw == null || raw.trim().isEmpty()) {
                return;
            }
            String low = raw.trim().toLowerCase(java.util.Locale.ROOT);
            if (low.startsWith("/")) {
                low = low.substring(1);
            }
            int sp = low.indexOf(' ');
            String cmd = (sp > 0 ? low.substring(0, sp) : low).trim();
            if (!isDangerous(cmd)) {
                return;
            }
            boolean hasTarget = low.contains("@a") || low.contains("@p") || low.contains("@s")
                    || low.contains("@r") || low.contains("@e");
            if (!hasTarget) {
                return; // 只关心"点名玩家/全体"的命令
            }
            // 发起者：玩家本人自己敲的命令不拦（防误伤正常玩法）；命令方块 / 控制台 / 函数 ⇒ ent == null
            //
            // 【修844】★三态判定★：原来只有"拿到实体"和"没拿到"两态，而**反射链任何一步失败**也会落到
            //   `ent == null` ⇒ 玩家自己敲的 `/kill @e` 被当成"非玩家发起的危险命令"整条取消
            //   （实测：玩家杀不了任何生物，日志 `[修340-W10] **非玩家**发起的危险命令`）。
            //   现在把"探不到执行者"和"确实没有执行者"分开：探不到 ⇒ **放行**（fail-open），
            //   因为真正的保护在 die/remove 语义层，命令层宁可放过也不误伤玩家。
            Boolean callerIsPlayer = null;   // null = 探不到
            try {
                // 【修1100】★MCP 名反射在实机必失败★
                //   12-03 局实证：`NoSuchMethodException: CommandSourceStack.getEntity()`（修331 静默异常#3），
                //   因为玩家装 jar 后运行时是 SRG 名（getEntity → m_81373_）。旧代码三步全反射，
                //   第三步必抛 ⇒ callerIsPlayer 恒 null ⇒ 命令守卫**整条 fail-open**（等于没开）。
                //   getContext/getSource 是 Brigadier 的库方法（不混淆），保留反射；
                //   getEntity 是 Minecraft 方法，改成直接调用（编译期由 ForgeGradle 重映射成 m_81373_）。
                Object ctx = prs.getClass().getMethod("getContext").invoke(prs);
                if (ctx != null) {
                    Object src = ctx.getClass().getMethod("getSource").invoke(ctx);
                    if (src instanceof net.minecraft.commands.CommandSourceStack css) {
                        callerIsPlayer = Boolean.valueOf(css.getEntity() != null);
                    }
                }
            } catch (Throwable t844) {
                SilentWatch.note("CommandUnblock.resolveCaller", t844);
            }
            if (callerIsPlayer == null) {
                // 探不到执行者 ⇒ 放行（不再把"探不到"当成"非玩家"）
                ActionLedger.record("修844 命令守卫放行",
                        "探不到执行者 ⇒ 放行：/" + raw + "（fail-open；保护在 die/remove 层）");
                return;
            }
            if (callerIsPlayer.booleanValue()) {
                return;
            }
            // ── 通用守卫段（受 commandGuard 管辖）：只在 commandGuard=true 时计数/取证/播报/取消 ──
            if (BaneConfig.commandGuard) {
                long n = CMD_GUARD_ALERTS.incrementAndGet();
                // 【修626-AS · D】行为证据：第三方用 **/summon** 重建实体 ⇒ 投递给 agent（不需要任何名单）
                try {
                    if (raw != null && raw.contains("summon")) {
                        String caller626d = SpillGate.thirdPartyCaller();
                        if (caller626d != null) {
                            com.terminalbane.client.AgentBridge.noteBehavior(caller626d, "用 /summon 重建实体");
                        }
                    }
                } catch (Throwable ignored) {
                    /* 允许：行为取证失败不影响拦不拦这条命令 */
                }
                String msg = "[修340-W10 命令守卫] **非玩家**发起的危险命令（第 " + n + " 次）：/" + raw;
                GuardEvents.reportThrottled("cmdguard:" + cmd, msg);
                if (BaneConfig.commandGuardBlock) {
                    event.setCanceled(true);
                    GuardEvents.reportThrottled("cmdguardB:" + cmd, msg + " ⇒ 已拦截（commandGuardBlock=true）");
                }
            }
            // 【修626-AU · 1】★按目标拦截★：命令**指向我方玩家**且属于"致死/缴械/位移"类 ⇒ **一律取消**
            //   （治最实用的一条杀法：非玩家来源 `/clear @s` 拿走剑 ⇒ 金身失效 ⇒ `/kill @s` 杀你）
            try {
                if (BaneConfig.lethalCommandBlock && isLethalForHolder(low, cmd)) {
                    event.setCanceled(true);
                    LETHAL_BLOCKED.incrementAndGet();
                    ActionLedger.record("lethalCmd", "拦下致命命令：/" + raw + "（非玩家来源、指向我方玩家）");
                    GuardEvents.reportThrottled("lethalCmd:" + cmd,
                            "[修626-AU 致命命令] 已拦下 /" + cmd + " ⇒ 目标是我方玩家（原命令：/" + raw + "）");
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            SilentWatch.note("CommandUnblock.guardCheck", t);
        }
    }

    /** 命令名是否在危险名单（忽略命名空间前缀，如 minecraft:clear）。 */
    private static boolean isDangerous(String cmd) {
        try {
            if (cmd == null || cmd.isEmpty()) {
                return false;
            }
            String c = cmd;
            int colon = c.indexOf(':');
            if (colon >= 0 && colon + 1 < c.length()) {
                c = c.substring(colon + 1); // 去命名空间
            }
            for (int i = 0; i < DANGEROUS_CMDS.length; i++) {
                if (DANGEROUS_CMDS[i].equals(c)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【修626-AU · 1】这条命令是不是"指向我方玩家"的致死/缴械/位移命令。 */
    private static boolean isLethalForHolder(String low, String cmd) {
        try {
            if (low == null || cmd == null) {
                return false;
            }
            boolean lethal = false;
            String csv = BaneConfig.lethalCommands;
            if (csv == null || csv.length() == 0) {
                csv = "kill,clear,damage,attribute,effect,spreadplayers,data,execute";
            }
            for (String one : csv.split("[,;\\s]+")) {
                String t = one == null ? "" : one.trim().toLowerCase(java.util.Locale.ROOT);
                if (t.length() >= 3 && t.equals(cmd)) {
                    lethal = true;
                    break;
                }
            }
            if (!lethal) {
                return false;
            }
            // 目标判定：选择器指向玩家/全体，或直接点名我方玩家名
            // 【修626-CA】补 @e：/kill @e、/clear @e 一样会作用到我们身上（此前漏了 ✗）
            boolean targeted = low.contains("@a") || low.contains("@p") || low.contains("@s")
                    || low.contains("@r") || low.contains("@e") || low.contains("player") || low.contains("玩家");
            String nm = ClientReflect.playerName();
            if (nm != null && nm.length() >= 3 && low.contains(nm.toLowerCase(java.util.Locale.ROOT))) {
                targeted = true;
            }
            // execute 这类"包着的"命令：只有里面出现致命子命令才算
            if ("execute".equals(cmd)) {
                boolean inner = low.contains("kill") || low.contains("clear") || low.contains("damage")
                        || low.contains("attribute") || low.contains("effect") || low.contains("spreadplayers");
                return targeted && inner;
            }
            return targeted;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修626-AU】致命命令拦下的次数（体检页）。 */
    public static final java.util.concurrent.atomic.AtomicLong LETHAL_BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();

    /** 一行摘要（体检页）。 */
    public static String line() {
        return "命令守卫=告警" + CMD_GUARD_ALERTS.get() + "／致命命令拦" + LETHAL_BLOCKED.get();
    }
}
