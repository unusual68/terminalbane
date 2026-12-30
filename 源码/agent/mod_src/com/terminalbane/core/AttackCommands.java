package com.terminalbane.core;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.event.RegisterCommandsEvent;

/**
 * 【654f · 2026-10-30】**指令式攻击面** —— 手机上不方便按键时的第二入口。
 *
 * <p>用户要求"创造一些现在没有的攻击手段"。本类把 {@link MassKill} 的几种内核挂成
 * {@code /tbk} 子命令，全部走同一条统一内核（快照 / 分帧 / 续跑 / 玩家与自家实体过滤 / 日志台账）：
 *
 * <ul>
 *   <li>{@code /tbk all}                 —— 全维度清除（等价右键；含非生物）</li>
 *   <li>{@code /tbk type <id>}           —— 类型灭绝：只清该 EntityType（如 {@code 外部模组:wardentitan}）</li>
 *   <li>{@code /tbk radius <r>}          —— 球形清除：以玩家为中心 r 格内</li>
 *   <li>{@code /tbk aim [range] [through]} —— 视线锁定：准星指到谁就杀谁，{@code through} 可穿墙</li>
 *   <li>{@code /tbk retaliate}           —— 反击：把攻击者账本里"打过我"的实体全维度清除</li>
 *   <li>{@code /tbk list [top]}          —— 侦察：按类型统计当前维度实体数（/forge entity list 摘要）</li>
 * </ul>
 *
 * <p><b>权限</b>：需要 {@code hasPermission(2)}（单人开作弊 / 管理员）。普通玩家无法用指令绕过战斗。
 *
 * <p><b>纪律</b>：全部闸门沿用 {@link MassKill}（{@code ModeGate}、safeMode/labMode、combatMaster）；
 * 本类只做参数解析与回执，不自己写实体字段。
 */
public final class AttackCommands {

    private AttackCommands() {
    }

    /**
     * 【修996】repairmatrix：本机验证"清除链 + 修复/状态位"的最小探针。
     *
     * <p>做法：造一只测试猪 → 记下加入前状态 → 跑 {@link BaneCore#execute} → 复核五处
     * （ID 查询 / stillInLevel / 全量扫描重复数 / isRemoved / ERASED 状态位）→ 再尝试用同一实例
     * {@code addFreshEntity} 回填一次，确认不会"复活"。
     *
     * <p>只在安全模式/研究模式之外可跑；结果同时写 ActionLedger，便于真机矩阵留证。
     */
    private static int repairMatrix(CommandContext<CommandSourceStack> ctx) {
        try {
            if (com.terminalbane.core.DefenseSeal.safeMode() || com.terminalbane.core.DefenseSeal.labMode()) {
                ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal(
                        "repairmatrix：安全/研究模式下不跑（会真的处决一只测试猪）"));
                return 0;
            }
            net.minecraft.server.level.ServerLevel level = ctx.getSource().getLevel();
            net.minecraft.server.level.ServerPlayer player = ctx.getSource().getPlayerOrException();
            net.minecraft.world.entity.Entity pig = net.minecraft.world.entity.EntityType.PIG.create(level);
            if (pig == null) {
                ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal("repairmatrix：造不出测试实体"));
                return 0;
            }
            pig.moveTo(player.getX() + 1.5D, player.getY(), player.getZ() + 1.5D);
            level.addFreshEntity(pig);
            java.util.UUID id = pig.getUUID();
            boolean before = BaneCore.stillInLevel(pig);
            long t0 = System.nanoTime();
            KillContext.nextTrigger("command"); // 【修1131】标注出手来源
            boolean exec = BaneCore.execute(pig, player);
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            boolean q1 = level.getEntities().get(id) == null;
            boolean q2 = !BaneCore.stillInLevel(pig);
            int dup1 = countUuid(level, id);
            boolean q3 = dup1 == 0;
            boolean q4 = pig.isRemoved();
            boolean q5 = com.terminalbane.core.ErasedState.isErased(id);
            boolean readd;
            try {
                readd = level.addFreshEntity(pig);
            } catch (Throwable t) {
                readd = false;
            }
            int dup2 = countUuid(level, id);
            boolean pass = before && exec && q1 && q2 && q3 && q4 && q5 && dup2 == 0;
            String line = "repairmatrix " + (pass ? "PASS" : "FAIL")
                    + "｜加入前在场=" + before + " 执行=" + exec + " " + ms + "ms"
                    + "｜ID查询空=" + q1 + " 离表=" + q2 + " 重复=" + dup1 + " 已移除=" + q4
                    + " ERASED=" + q5 + "｜回填=" + (readd ? "被接受(疑)" : "被拒/无效果") + " 回填后重复=" + dup2;
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(line), false);
            try {
                com.terminalbane.core.ActionLedger.record("repairMatrix", line);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return pass ? 1 : 0;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal("repairmatrix：异常 " + t));
            return 0;
        }
    }

    /** 全量扫描同 UUID 实体数（重复 = 幂等失败）。 */
    private static int countUuid(net.minecraft.server.level.ServerLevel level, java.util.UUID id) {
        int n = 0;
        try {
            for (net.minecraft.world.entity.Entity e : level.getAllEntities()) {
                try {
                    if (e != null && id.equals(e.getUUID())) {
                        n++;
                    }
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return n;
    }

    /** 【修1009】`/tbk state`：一行 JSON，固定指标（杀/拦/漏/停摆/驱离/账本规模）。 */
    private static int stateJson(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        try {
            StringBuilder sb = new StringBuilder("{\"tb\":\"state\",");
            sb.append("\"pursuit\":").append(BaneCore.pursuitSize()).append(',');
            sb.append("\"removalPacket\":{\"sent\":").append(RemovalPacket.SENT.get())
                    .append(",\"skipped\":").append(RemovalPacket.SKIPPED.get()).append("},");
            sb.append("\"deathItem\":{\"blocked\":").append(DeathItemGuard.BLOCKED.get())
                    .append(",\"cleared\":").append(DeathItemGuard.CLEARED.get()).append("},");
            sb.append("\"guardPulse\":{\"restore\":").append(GuardPulse.RESTORE.get())
                    .append(",\"dualFix\":").append(GuardPulse.DUAL_FIX.get())
                    .append(",\"sealFix\":").append(GuardPulse.SEAL_FIX.get())
                    .append(",\"drop\":").append(GuardPulse.DROP.get())
                    .append(",\"orb\":").append(GuardPulse.ORB.get()).append("},");
            sb.append("\"acl\":\"").append(esc(AccessAcl.line())).append("\",");
            sb.append("\"stack\":\"").append(esc(StackGlass.line())).append("\",");
            sb.append("\"ledger\":\"").append(esc(DecisionLedger.line())).append("\"}");
            final String out = sb.toString();
            src.sendSuccess(() -> Component.literal(out), false);
            return 1;
        } catch (Throwable t) {
            src.sendFailure(Component.literal("§c[state] 生成失败：" + t));
            SilentWatch.note("AttackCommands.stateJson", t);
            return 0;
        }
    }

    /**
     * 【P0-2】`/tbk doctor`：一屏诊断。
     *
     * <p>手机上 `/tbk diag` 的 JSON 全量（200 条 line）太长，先看这一屏：
     * 处决/验收/中和会话/状态表/灭绝/收尾/同步/总线 的自证行，外加
     * 渲染、命中盒、血条绘制三个闸的 {@link AppliedMark} 命中计数与相关开关。
     * 命中计数为 0 说明对应混入没挂上或没被走到（先查 `[APPLIED]` 日志与 mixins.json 登记）。
     */
    private static int doctor(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        try {
            java.util.List<String> out = new java.util.ArrayList<String>();
            out.add("§b[tbk doctor] §f核心自证（全量 JSON 走控制台诊断）");
            out.add("§7" + ErasedState.line());
            out.add("§7" + KillVerifier.line());
            out.add("§7" + NeutralizeSession.line());
            out.add("§7" + KeepAliveSever.line() + "｜" + KeepAliveSever.fieldScanLine());
            out.add("§7" + KillStateTable.line());
            out.add("§7" + ExtinctionStore.line());
            out.add("§7" + KillFinish.line());
            out.add("§7" + com.terminalbane.net.BaneSyncNet.line());
            out.add("§7总线=" + BusGuard.infraLine() + "｜" + BusGuard.pulledLine());
            out.add("§7" + clientDiagLine());
            out.add("§7渲染闸：模型=" + AppliedMark.count("HiddenVisualGuardMixin#terminalbane$hideHiddenRender")
                    + " 命中盒=" + AppliedMark.count("HiddenVisualGuardMixin#terminalbane$hideHiddenHitbox")
                    + " 血条画6=" + AppliedMark.count("BossHealthOverlayGateMixin#terminalbane$hideDrawBar6")
                    + " 血条画4=" + AppliedMark.count("BossHealthOverlayGateMixin#terminalbane$hideDrawBar4")
                    + " 血条包=" + AppliedMark.count("BossHealthOverlayGateMixin#terminalbane$gateUpdate")
                    + " 注入自证=" + AppliedMark.firedCount());
            out.add("§7开关：immortalCustody=" + BaneConfig.immortalCustody
                    + " ghostRenderHide=" + BaneConfig.ghostRenderHide
                    + " pickInvisibleGuard=" + BaneConfig.pickInvisibleGuard
                    + " bossBarGate=" + BaneConfig.bossBarGate
                    + " extinctionPersist=" + BaneConfig.extinctionPersist);
            for (String s : out) {
                final String line = s;
                src.sendSuccess(() -> Component.literal(line), false);
            }
            return 1;
        } catch (Throwable t) {
            src.sendFailure(Component.literal("§c[doctor] 生成失败：" + t));
            SilentWatch.note("AttackCommands.doctor", t);
            return 0;
        }
    }

    /** 【20261222】doctor 用：客户端相机守卫自证（反射取，专用服无客户端类也不报错）。 */
    private static String clientDiagLine() {
        try {
            Class<?> cg = Class.forName("com.terminalbane.client.CameraGuard");
            StringBuilder sb = new StringBuilder();
            sb.append("相机=").append(String.valueOf(cg.getMethod("line").invoke(null)));
            try {
                String ws = String.valueOf(cg.getMethod("lastWriterStack").invoke(null));
                if (ws != null && !ws.isEmpty()) {
                    sb.append("｜最近写入者=").append(ws.length() > 220 ? ws.substring(0, 220) + "…" : ws);
                }
            } catch (Throwable ignored) {
            }
            return sb.toString();
        } catch (Throwable t) {
            return "相机=(不可用)";
        }
    }

    /** 【修1010 D5】`/tbk ab <键> on|off` 的公共出口。 */
    private static int ab(CommandContext<CommandSourceStack> ctx, boolean on) {
        try {
            String key = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "key");
            final String msg = AbHarness.toggle(key, on);
            ctx.getSource().sendSuccess(() -> Component.literal("§e[ab] §f" + msg), false);
            return 1;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(Component.literal("§c[ab] " + t));
            return 0;
        }
    }

    /** JSON 字符串转义（只处理会破结构的几个字符）。 */
    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }

    /** 由 {@code EntityPurge} 的 {@code RegisterCommandsEvent} 调用。 */
    public static void register(RegisterCommandsEvent event) {
        try {
            CommandDispatcher<CommandSourceStack> d = event.getDispatcher();
            d.register(Commands.literal("tbk")
                    .requires(s -> s.hasPermission(2))
                    .then(Commands.literal("all").executes(AttackCommands::all))
                    .then(Commands.literal("type")
                            .then(Commands.argument("id", ResourceLocationArgument.id())
                                    .executes(AttackCommands::type)))
                    .then(Commands.literal("radius")
                            .then(Commands.argument("r", DoubleArgumentType.doubleArg(0.5D, 256.0D))
                                    .executes(AttackCommands::radius)))
                    .then(Commands.literal("aim")
                            .executes(ctx -> aim(ctx, 128.0D, false))
                            .then(Commands.argument("range", DoubleArgumentType.doubleArg(1.0D, 256.0D))
                                    .executes(ctx -> aim(ctx, DoubleArgumentType.getDouble(ctx, "range"), false))
                                    .then(Commands.literal("through")
                                            .executes(ctx -> aim(ctx, DoubleArgumentType.getDouble(ctx, "range"), true)))))
                    .then(Commands.literal("retaliate").executes(AttackCommands::retaliate))
                    // 【修1008】结算断言 + 决策账本（"这刀到底结算没有"不再靠猜）
                    .then(Commands.literal("verify")
                            .then(Commands.argument("key", com.mojang.brigadier.arguments.StringArgumentType.string())
                                    .executes(ctx -> KillVerify.run(ctx.getSource(),
                                            com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "key")))))
                    // 【修1009】一屏 JSON：把"这局好不好"变成固定指标，不再读超长自证串
                    .then(Commands.literal("state").executes(AttackCommands::stateJson))
                    // 【P0-2】一屏诊断：核心自证 + 渲染/命中盒/血条闸命中计数 + 开关（/tbk diag 全量 JSON 的摘要）
                    .then(Commands.literal("doctor").executes(AttackCommands::doctor))
                    // 【修1010 D5】误杀率 A/B：/tbk ab <键> on|off ｜ /tbk ab status
                    .then(Commands.literal("ab")
                            .then(Commands.literal("status").executes(ctx -> {
                                ctx.getSource().sendSuccess(() -> Component.literal(AbHarness.status()), false);
                                return 1;
                            }))
                            .then(Commands.argument("key", com.mojang.brigadier.arguments.StringArgumentType.word())
                                    .then(Commands.literal("on").executes(ctx -> ab(ctx, true)))
                                    .then(Commands.literal("off").executes(ctx -> ab(ctx, false)))))
                    // 【修1010 D3】加载面指纹一行
                    .then(Commands.literal("launch").executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.literal(LaunchFingerprint.line()), false);
                        return 1;
                    }))
                    .then(Commands.literal("why")
                            .then(Commands.argument("key", com.mojang.brigadier.arguments.StringArgumentType.string())
                                    .executes(ctx -> KillVerify.why(ctx.getSource(),
                                            com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "key")))))
                    .then(Commands.literal("list")
                            .executes(ctx -> list(ctx, 10))
                            .then(Commands.argument("top", IntegerArgumentType.integer(1, 50))
                                    .executes(ctx -> list(ctx, IntegerArgumentType.getInteger(ctx, "top")))))
                    // 【修715】一键现场取证包：整局日志 + 运行时快照打成一个 zip 落到 Download/DSHA
                    // 【修827】生成假玩家：/tbk fake（带防御）｜/tbk fake bare（无防御·生存·空背包）
                    .then(Commands.literal("fake")
                            .executes(ctx -> fake(ctx, false))
                            .then(Commands.literal("bare").executes(ctx -> fake(ctx, true)))
                            .then(Commands.literal("info").executes(AttackCommands::fakeInfo))
                            .then(Commands.literal("clear").executes(ctx -> fakeClear(ctx))))
                    // 【修846】背包操作三连：清末影箱 / 强制重同步 / 清隔离物品
                    .then(Commands.literal("unban").executes(AttackCommands::unban))
                    // 【修972】跨 jar 血条清理：杀了怪但屏幕上那条血条不消失（accelerator 的 BAR_DATA 从不删条目）
                    .then(Commands.literal("barburst").executes(AttackCommands::barburst))
                    // 【修973】现场摘要（只读）：停摆/静默杀/永久封杀/最近事件/取证文件
                    .then(Commands.literal("scene").executes(AttackCommands::scene))
                    // 【修996】破坏-修复-复核探针：造测试猪 → 跑完整处决链 → 五处复核 → 再尝试回填
                    .then(Commands.literal("repairmatrix").executes(AttackCommands::repairMatrix))
                    .then(Commands.literal("clearender").executes(AttackCommands::clearEnder))
                    .then(Commands.literal("resync").executes(AttackCommands::resync))
                    .then(Commands.literal("quar").executes(AttackCommands::quar))
                    // 【修865】直接跳到指定终端模式（不用循环 27 次）
                    .then(Commands.literal("term")
                            .then(Commands.argument("n", IntegerArgumentType.integer(0))
                                    .executes(ctx -> term(ctx, IntegerArgumentType.getInteger(ctx, "n")))))
                    .then(Commands.literal("case").executes(AttackCommands::casePack))
                    // 【修719】配置键搜索：/tbk find 关键词（键名/中文说明）
                    .then(Commands.literal("find")
                            .then(Commands.argument("q", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                    .executes(ctx -> find(ctx,
                                            com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "q")))))
                    // 【修717】对手行为时间线：攻击者/交战命名空间/清包/全返回/最近 actions 合成一份文本
                    .then(Commands.literal("timeline")
                            .executes(ctx -> timeline(ctx, 40))
                            .then(Commands.argument("n", IntegerArgumentType.integer(5, 200))
                                    .executes(ctx -> timeline(ctx, IntegerArgumentType.getInteger(ctx, "n")))))
                    // 【修662】无限 NBT 获取器的命令行退路（手机打字不方便 / 界面点不到时的第二入口）
                    .then(Commands.literal("nbt")
                            .then(Commands.argument("id", ResourceLocationArgument.id())
                                    .executes(ctx -> nbt(ctx, 1, ""))
                                    .then(Commands.argument("count", IntegerArgumentType.integer(1, 64))
                                            .executes(ctx -> nbt(ctx, IntegerArgumentType.getInteger(ctx, "count"), ""))
                                            .then(Commands.argument("snbt", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                                    .executes(ctx -> nbt(ctx,
                                                            IntegerArgumentType.getInteger(ctx, "count"),
                                                            com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "snbt"))))))));
        } catch (Throwable t) {
            SilentWatch.note("AttackCommands.register", t);
        }
    }

    // ------------------------------------------------------------------ 子命令

    /** 【修719】{@code /tbk find <关键词>} —— 搜索配置键（键名/中文说明，最多显示 8 条）。 */
    private static int find(CommandContext<CommandSourceStack> ctx, String q) {
        try {
            java.util.List<String> hits = com.terminalbane.client.KeyNames.search(q, 20);
            if (hits == null || hits.isEmpty()) {
                ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                        "§b[修719 搜索] §7没有匹配：“" + q + "”"), false);
                return 0;
            }
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§b[修719 搜索] §f“" + q + "” → " + hits.size() + " 条"), false);
            int shown = Math.min(8, hits.size());
            for (int i = 0; i < shown; i++) {
                final String line = hits.get(i);
                ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal("§7" + line), false);
            }
            if (hits.size() > shown) {
                ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                        "§7…还有 " + (hits.size() - shown) + " 条，请缩小关键词"), false);
            }
            return hits.size();
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal("搜索失败：" + t));
            return 0;
        }
    }

    /** 【修717】{@code /tbk timeline [n]} —— 生成对手行为时间线（写 FCL/terminalbane-timeline.txt）。 */
    private static int timeline(CommandContext<CommandSourceStack> ctx, int n) {
        try {
            String path = com.terminalbane.core.BehaviorTimeline.write(n);
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§b[修717 时间线] §f已生成：" + path + "（最近 " + n + " 条；可用 /tbk case 一起打包）"), false);
            return 1;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal(
                    "时间线生成失败：" + t));
            return 0;
        }
    }

    /** 【修715】{@code /tbk case} —— 一键生成整局取证包（zip）。 */
    /** 【修827】生成假玩家；bare=true ⇒ 无防御/生存/空背包。 */
    private static int fake(CommandContext<CommandSourceStack> ctx, boolean bare) {
        try {
            net.minecraft.server.level.ServerPlayer p = ctx.getSource().getPlayer();
            if (p == null) {
                ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal(
                        "要在游戏里执行（需要玩家本体作为生成锚点）"));
                return 0;
            }
            Object out = bare
                    ? com.terminalbane.core.FakeHolderSpawner.spawnBare(p)
                    : com.terminalbane.core.FakeHolderSpawner.spawn(p);
            String name = "失败";
            if (out instanceof net.minecraft.world.entity.Entity e) {
                name = e.getName().getString() + "  id=" + e.getId();
            }
            final String msg = bare
                    ? "§b[修827] §f已生成无防御假玩家：" + name
                    + "  §7(生存/非无敌/空背包/不套神躯；护体只认 terminalbane:bane_sword，放别人的剑无效)"
                    + "  §7用 /tbk fake info 看状态，右键他打开背包"
                    : "§b[假玩家] §f已生成：" + name;
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(msg), false);
            return 1;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal("失败：" + t));
            return 0;
        }
    }

    /** 【修827】列出我方假玩家及其"背包带剑 / 手上持剑 / 护体 / 无敌 / 模式"。 */
    /** 【修836】清掉场上所有我方假玩家（给面板第三个按钮用）。 */
    /** 【修846】清末影箱（原版 /clear 够不到的地方）。 */
    /** 【修865】/tbk term <n>：直接设终端全局模式并持久化。 */
    private static int term(CommandContext<CommandSourceStack> ctx, int n) {
        try {
            BaneConfig.terminalLastIndex = BaneConfig.terminalModeIndex;
            BaneConfig.terminalModeIndex = Math.max(0, n);
            BaneConfigIO.save();
            final int idx = BaneConfig.terminalModeIndex;
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§5[终端] §f全局模式 → #" + (idx + 1)
                            + " §8（新拿到的终端会用它；已有 NBT 的终端仍用自己的）"), false);
            return 1;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal("失败：" + t));
            return 0;
        }
    }

    /**
     * 【修903】`/tbk unban` —— **一次性清掉"禁生成黑名单"的全部面**。
     *
     * <p>为什么需要：黑名单不是一张表，而是五张：
     * <ol>
     *   <li>{@link TypePurge#clearInCase()}：在案类型（含持久化档案 + 连坐窗口）；</li>
     *   <li>{@link Suppressor#clearTypeSweep()}：连坐类型名单（与①有交集但各自有副本）；</li>
     *   <li>{@link Suppressor#clear()}：压制名单 + 幽灵（10 分钟 UUID 案底）；</li>
     *   <li>{@link HardBan#clear()}：修902 的永久封杀（复活型目标）；</li>
     *   <li>客户端渲染侧：空渲染器/隐形状态 + {@code RenderMuteRegistry}（走 {@code requestRestore()} 异步还原，
     *       从服务端线程直接摸注册表会被 catch 吞掉 —— 这就是"清单清了但生物还是不显示"的根因）。</li>
     * </ol>
     * 少清任何一张，都会出现"世界允许生成了，客户端却把实体挡在登记之外 / 用空渲染器画"⇒ 看不见但存在。
     */
    /** 【修972】把"屏幕上不消失的血条"从**所有**第三方渲染表里摘掉（按在线实体 id/UUID 逐个摘）。 */
    private static int barburst(CommandContext<CommandSourceStack> ctx) {
        int n = 0;
        try {
            net.minecraft.server.MinecraftServer srv = ctx.getSource().getServer();
            for (net.minecraft.server.level.ServerLevel lv : srv.getAllLevels()) {
                for (net.minecraft.world.entity.Entity e : lv.getEntities().getAll()) {
                    try {
                        com.terminalbane.core.ledger.IdTableAdapter.purgeGlobalRenderTables(e);
                                com.terminalbane.core.BossBarPurge.noteDead(e);   // 【修1039】通用血条清理
                        n++;
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                }
            }
            final int total = n;
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§b[修972] 已对 " + total + " 个实体跨 jar 摘血条条目（accelerator/其它 boss 条一并）"), false);
        } catch (Throwable t) {
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§c[修972] 清理异常：" + t), false);
        }
        return n;
    }

    /** 【修973】一屏现场：停摆 / 静默杀 / 永久封杀 / 最近 3 条拦截 / 两份取证文件。 */
    private static int scene(CommandContext<CommandSourceStack> ctx) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("§b[修973 现场] ");
            try {
                sb.append("停摆=").append(com.terminalbane.core.TickSentry.stalls());
            } catch (Throwable ignored) {
                sb.append("停摆=?");
            }
            try {
                sb.append("｜永久封杀=").append(com.terminalbane.core.HardBan.size());
            } catch (Throwable ignored) {
                sb.append("｜永久封杀=?");
            }
            try {
                sb.append("｜").append(com.terminalbane.core.CallerGuard.summary());
            } catch (Throwable ignored) {
                /* 允许 */
            }
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(sb.toString()), false);
            try {
                java.util.List<String> ev = com.terminalbane.core.GuardEvents.recent(3);
                for (String one : ev) {
                    ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal("§7· " + one), false);
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            StringBuilder files = new StringBuilder("§7取证：");
            for (String p : new String[]{
                    "/storage/emulated/0/FCL/terminalbane-stall-runtime.txt",
                    "/storage/emulated/0/FCL/terminalbane-heal-war.txt"}) {
                java.io.File f = new java.io.File(p);
                files.append(f.isFile() ? " §a有" : " §8无").append("§7").append(f.getName()).append(' ');
            }
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(files.toString()), false);
        } catch (Throwable t) {
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§c[修973] 现场摘要异常：" + t), false);
        }
        return 1;
    }

    private static int unban(CommandContext<CommandSourceStack> ctx) {
        try {
            int a = 0;
            int b = 0;
            int c = 0;
            int d = 0;
            try {
                a = com.terminalbane.core.TypePurge.clearInCase();
            } catch (Throwable ignored) {
                /* 允许 */
            }
            try {
                b = com.terminalbane.core.Suppressor.clearTypeSweep();
            } catch (Throwable ignored) {
                /* 允许 */
            }
            try {
                // 【修1101】回显要报"清掉了多少组"，不是"清过没有"（原来写死 c=1，读起来像"还剩1组"）
                c = com.terminalbane.core.Suppressor.trackedUuids().size();
                com.terminalbane.core.Suppressor.clear();
            } catch (Throwable ignored) {
                /* 允许 */
            }
            try {
                d = com.terminalbane.core.HardBan.clear();
            } catch (Throwable ignored) {
                /* 允许 */
            }
            // 【20261222 · P1-5】清黑名单同时撤销灭绝名单（类型/类/命名空间/包/玩家），避免不可逆误伤。
            try {
                int ne = com.terminalbane.core.ExtinctionStore.clear();
                if (ne > 0) d += ne;
            } catch (Throwable ignored) {
                /* 允许 */
            }
            // 【修1101】风暴闸的 1 秒计数窗口一起清：
            //   不清的话，清完名单的**下一次插入**就带着旧计数（6~26 次/秒）直接再判风暴
            //   ⇒ 28 秒内又攒回 6 条 ⇒ 用户看到"清了等于没清"。
            int stormReset = 0;
            try {
                stormReset = com.terminalbane.core.UuidStormGuard.clearSession();
            } catch (Throwable ignored) {
                /* 允许 */
            }
            // 【修1096】清黑名单 = **解除压制**：被钉死/摘出 tick 表的对手会重新 tick。
            //   若本局早些时候旧版把它的血量写成 Double，tickDeath 里的 (Float) 强转
            //   会把服务端 tick 直接打崩（12-03 14:56 局：清完 6 秒 CCE 退出）。
            //   先按原值把类型修回 Float（不改数值），再让它们动。
            int fixedRepair = 0;
            try {
                net.minecraft.server.MinecraftServer srv = ctx.getSource().getServer();
                for (net.minecraft.server.level.ServerLevel sl : srv.getAllLevels()) {
                    fixedRepair += com.terminalbane.core.PanelHealthBreaker
                            .repairHealthMapTypes(sl.getAllEntities());
                }
            } catch (Throwable ignored) {
                /* 允许：修复失败不阻断清黑名单 */
            }
            try {
                com.terminalbane.client.InCaseRendererMute.requestRestore();
            } catch (Throwable ignored) {
                /* 允许：客户端类在专用服上不可用 */
            }
            final int na = a;
            final int nb = b;
            final int nc = c;
            final int nd = d;
            final int nf = fixedRepair;
            final int nStorm = stormReset;
            int left = nd;
            try {
                left = com.terminalbane.core.HardBan.size();
            } catch (Throwable ignored) {
                /* 允许 */
            }
            final int nLeft = left;
            // 【修1101】文案语义纠正：这些数字是"**已清掉**多少"，不是"还剩多少"。
            //   12-03 22:20 局：回显「永久封杀 6 条」被读成"没清掉、还剩 6 条"，
            //   实际是刚清掉 6 条（紧接着被对手重新灌满，那是另一件事）。
            //   现在写成「已清 … ｜现存 0」，并带上风暴窗口重置数。
            final String msg = "§b[修903 清黑名单] §f已清：类型 §e" + na + " §f· 连坐 §e" + nb
                    + " §f· 压制/幽灵 §a" + nc + " §f组 · 永久封杀 §e" + nd
                    + " §f条 §7（现存 §a" + nLeft + " §7条"
                    + (nStorm > 0 ? "；风暴计数窗口重置 §a" + nStorm + " §7项" : "")
                    + "；客户端渲染器已排队还原，1 秒内生效"
                    + (nf > 0 ? "；血表类型修复 §a" + nf + " §7条" : "") + "）";
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(msg), false);
            try {
                com.terminalbane.core.ActionLedger.cause("修903 清黑名单", "命令",
                        "在案=" + na + " 连坐=" + nb + " 压制=" + nc + " 封杀=" + nd + " 类型修复=" + nf);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return na + nb + nd;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal("失败：" + t));
            return 0;
        }
    }

    private static int clearEnder(CommandContext<CommandSourceStack> ctx) {
        try {
            net.minecraft.server.level.ServerPlayer p = ctx.getSource().getPlayerOrException();
            net.minecraft.world.inventory.PlayerEnderChestContainer inv = p.getEnderChestInventory();
            int n = 0;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                if (!inv.getItem(i).isEmpty()) {
                    n++;
                }
            }
            inv.clearContent();
            p.inventoryMenu.sendAllDataToRemote();
            final int cnt = n;
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§b[修846] §f清末影箱：" + cnt + " 格已清空"), false);
            return n;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal("失败：" + t));
            return 0;
        }
    }

    /** 【修846】强制重同步背包（治"背包看得到、实际已丢"的显示不一致）。 */
    private static int resync(CommandContext<CommandSourceStack> ctx) {
        try {
            net.minecraft.server.level.ServerPlayer p = ctx.getSource().getPlayerOrException();
            p.inventoryMenu.sendAllDataToRemote();
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§b[修846] §f已强制重同步背包槽位"), false);
            return 1;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal("失败：" + t));
            return 0;
        }
    }

    /** 【修846】清掉被隔离标记的物品（ItemQuarantine）。 */
    private static int quar(CommandContext<CommandSourceStack> ctx) {
        try {
            net.minecraft.server.level.ServerPlayer p = ctx.getSource().getPlayerOrException();
            int n = com.terminalbane.core.ItemQuarantine.purgeFrom(p, "tbk quar", "手动清理");
            final int cnt = n;
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§b[修846] §f已清隔离物品 " + cnt + " 格"), false);
            return n;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal("失败：" + t));
            return 0;
        }
    }

    private static int fakeClear(CommandContext<CommandSourceStack> ctx) {
        try {
            com.terminalbane.core.FakeHolderSpawner.removeAllAsync();
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§b[修827] §f已请求清理全部假玩家"), false);
            return 1;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal("失败：" + t));
            return 0;
        }
    }

    private static int fakeInfo(CommandContext<CommandSourceStack> ctx) {
        try {
            StringBuilder sb = new StringBuilder("§b[修827 假玩家] ");
            int n = 0;
            for (net.minecraft.server.level.ServerLevel lv : ctx.getSource().getServer().getAllLevels()) {
                for (net.minecraft.world.entity.Entity e : lv.getAllEntities()) {
                    if (!com.terminalbane.core.FakeHolderSpawner.isOurs(e)) {
                        continue;
                    }
                    if (!(e instanceof net.minecraft.world.entity.player.Player pl)) {
                        continue;
                    }
                    n++;
                    sb.append("\n§f").append(pl.getName().getString()).append("§7 id=").append(pl.getId())
                            .append("｜").append(com.terminalbane.core.FakeHolderSwordWard.line(pl))
                            .append("｜护体=").append(com.terminalbane.core.HolderWard.wardedNow(pl))
                            .append("｜无敌=").append(pl.isInvulnerable())
                            .append("｜模式=").append(pl instanceof net.minecraft.server.level.ServerPlayer sp2
                                    ? sp2.gameMode.getGameModeForPlayer() : "?");
                }
            }
            // 【修893 · 审查】裸靶子的 isOurs=false ⇒ 上面这个循环看不到它们，单独报一行。
            try {
                int nb = com.terminalbane.core.FakeHolderSpawner.bareAll().size();
                sb.append("\n§7裸靶子（无防御测试靶）=").append(nb)
                        .append(nb == 0 ? "" : "（isOurs=false，不在上面的清单里；用 /tbk fake clear 清）");
            } catch (Throwable ignored) {
                /* 允许 */
            }
            if (n == 0) {
                sb.append("（场上没有我方假玩家；用 /tbk fake bare 生成）");
            }
            final String msg = sb.toString();
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(msg), false);
            return n;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal("失败：" + t));
            return 0;
        }
    }

    private static int casePack(CommandContext<CommandSourceStack> ctx) {
        try {
            String path = com.terminalbane.core.CasePack.build(ctx.getSource().getServer());
            ctx.getSource().sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§b[修715 取证包] §f已生成：" + path), false);
            return 1;
        } catch (Throwable t) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.literal(
                    "取证包生成失败：" + t));
            return 0;
        }
    }

    private static int all(CommandContext<CommandSourceStack> ctx) {
        ServerPlayer sp = player(ctx);
        if (sp == null) {
            return 0;
        }
        int planned = MassKill.sweep(sp);
        return report(ctx, "全维度清除", planned, sp);
    }

    private static int type(CommandContext<CommandSourceStack> ctx) {
        ServerPlayer sp = player(ctx);
        if (sp == null) {
            return 0;
        }
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
        EntityType<?> et = BuiltInRegistries.ENTITY_TYPE.get(id);
        if (et == null) {
            ctx.getSource().sendFailure(Component.literal("§c未知实体类型：" + id));
            return 0;
        }
        int planned = MassKill.sweepType(sp, et);
        return report(ctx, "类型灭绝 " + id, planned, sp);
    }

    private static int radius(CommandContext<CommandSourceStack> ctx) {
        ServerPlayer sp = player(ctx);
        if (sp == null) {
            return 0;
        }
        double r = DoubleArgumentType.getDouble(ctx, "r");
        int planned = MassKill.sweepRadius(sp, r);
        return report(ctx, "球形清除 r=" + trim(r), planned, sp);
    }

    private static int aim(CommandContext<CommandSourceStack> ctx, double range, boolean through) {
        ServerPlayer sp = player(ctx);
        if (sp == null) {
            return 0;
        }
        int n = MassKill.aim(sp, range, through);
        if (n <= 0) {
            ctx.getSource().sendSuccess(() -> Component.literal(
                    "§c§l[元设定权柄] §r§7视线锁定：未发起（未命中/被拒/闸门拦下）"), false);
        }
        return n;
    }

    private static int retaliate(CommandContext<CommandSourceStack> ctx) {
        ServerPlayer sp = player(ctx);
        if (sp == null) {
            return 0;
        }
        int planned = MassKill.sweepRetaliate(sp);
        return report(ctx, "反击（攻击者账本）", planned, sp);
    }

    private static int list(CommandContext<CommandSourceStack> ctx, int top) {
        try {
            ServerPlayer sp = player(ctx);
            if (sp == null) {
                return 0;
            }
            String s = MassKill.describeTypes(sp, top);
            ctx.getSource().sendSuccess(() -> Component.literal("§b§l[实体清单] §r§f" + s), false);
            return 1;
        } catch (Throwable t) {
            SilentWatch.note("AttackCommands.list", t);
            return 0;
        }
    }

    /** 【修662】{@code /tbk nbt <注册名> [数量] [SNBT]} —— 无限 NBT 获取器的命令行入口。 */
    private static int nbt(CommandContext<CommandSourceStack> ctx, int count, String snbt) {
        try {
            ServerPlayer sp = player(ctx);
            if (sp == null) {
                return 0;
            }
            ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
            NbtSource.Result r = NbtSource.grant(sp, id.toString(), snbt, count);
            ctx.getSource().sendSuccess(() -> Component.literal(
                    (r.ok ? "§a§l[元设定权柄] §r§f" : "§c§l[元设定权柄] §r§c") + r.message), false);
            return r.ok ? 1 : 0;
        } catch (Throwable t) {
            SilentWatch.note("AttackCommands.nbt", t);
            return 0;
        }
    }

    // ------------------------------------------------------------------ 工具

    private static ServerPlayer player(CommandContext<CommandSourceStack> ctx) {
        try {
            return ctx.getSource().getPlayerOrException();
        } catch (Throwable t) {
            ctx.getSource().sendFailure(Component.literal("§c该命令只能由玩家执行"));
            return null;
        }
    }

    private static int report(CommandContext<CommandSourceStack> ctx, String label, int planned, ServerPlayer sp) {
        if (planned <= 0) {
            ctx.getSource().sendSuccess(() -> Component.literal(
                    "§c§l[元设定权柄] §r§7" + label + "：0 个目标（或被闸门拦下）"), false);
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.literal(
                "§c§l[元设定权柄] §r§f" + label + "：已发起 §e" + planned + " §f个目标（分帧清除，完成后再报一行）"), false);
        return planned;
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format(java.util.Locale.ROOT, "%.1f", v);
    }
}
