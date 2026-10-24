package com.terminalbane.client;

import com.terminalbane.client.ModernOptions.BooleanOption;
import com.terminalbane.client.ModernOptions.ButtonOption;
import com.terminalbane.client.ModernOptions.CategoryOption;
import com.terminalbane.client.ModernOptions.DoubleSliderOption;
import com.terminalbane.client.ModernOptions.EnumOption;
import com.terminalbane.client.ModernOptions.LabelOption;
import com.terminalbane.client.ModernOptions.ModernOption;
import com.terminalbane.client.ModernOptions.StatusOption;
import com.terminalbane.client.ui.BaneButton;
import com.terminalbane.client.ui.BaneTab;
import com.terminalbane.client.ui.BaneTheme;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;


/**
 * 【CR85i · roadmap 4.1】{@code BanePages} 的**第二批页面**（从 2271 行的大类里搬出来）。
 *
 * <p>搬的是 10 个页面的构建方法（剑术/疑点/体检/召唤/审计/闸门/应急/信息/范围/提议）。
 * 页面注册表 {@code BaneConfigScreen.PAGE_TABLE} 的引用已同步到这里；
 * 共享控件工厂仍在 {@link BanePages}（本类按 {@code BanePages.xxx(...)} 调用）。
 */
public final class BanePagesExtra {

    private BanePagesExtra() {
    }

    public static void buildSwordTech5Page(BaneConfigScreen host) {
        host.add(new CategoryOption("① 蓄力删去斩"));
        host.add(new BooleanOption("剑 · 蓄力时序删去斩",
                "持剑按住右键 = 举剑（格挡姿态）并把周围非玩家实体「停住」（AI / 物理 / 全部代码停摆）；松开 = 发动形而上否决。潜行松开 = 连坐处决（**真玩家受保护**，只清假玩家）。【第32轮修114；P1 校正】",
                () -> BaneConfig.swordStall, v -> BaneConfig.swordStall = v));
        host.add(new DoubleSliderOption("时序删去半径（格）",
                "按住右键时被「停住」的范围；越大越壮观、开销越高（默认 16）。",
                () -> BaneConfig.swordStallRadius, v -> BaneConfig.swordStallRadius = v, 8.0D, 48.0D, 4.0D, true));
        host.add(new DoubleSliderOption("最长蓄力（秒）",
                "按住右键最多停多久；到点自动发动（默认 60 秒）。",
                () -> BaneConfig.swordStallSeconds, v -> BaneConfig.swordStallSeconds = v, 10.0D, 120.0D, 10.0D, true));
        host.add(new CategoryOption("② 格挡防砍"));
        host.add(new BooleanOption("剑 · 时序删去格挡「防砍」",
                "细节：（学「永爱之刃」）｜时序删去举剑中被**正面**攻击 → 取消伤害 + 弹刀演出（音效 / 横扫粒子 / 第一人称弹刀动画），并把攻击者「停住」：普通 1.5 秒 / 完美 3 秒。完美窗口 = 进入时序删去 0.6 秒内被砍（另给 1 秒无敌）。【第32轮修135】",
                () -> BaneConfig.swordParry, v -> BaneConfig.swordParry = v));
        host.add(new DoubleSliderOption("格挡冻结（秒）",
                "格挡成功把攻击者停住多久；衔尾裁决 = 双倍。",
                () -> BaneConfig.swordParryFreezeSeconds, v -> BaneConfig.swordParryFreezeSeconds = v, 0.5D, 5.0D, 0.5D, true));
        host.add(new LabelOption("§7用法：按住右键（不潜行）= 时序删去蓄力，松开 = 时序删去斩；按住右键（潜行）= 同样时序删去，松开 = 连坐处决（**假玩家**；真玩家受保护）。时序删去中被攻击 = 自动格挡反击（把攻击者停住 + 弹刀动画）。"));

        // 【P1/P2 · 2026-10-19】性能收窄 + 研究档：全部可见、可关（不是藏在 properties 里）
        host.add(new CategoryOption("③ 性能预算 / 研究档"));
        host.add(new BooleanOption("剑 · 对照模式（labMode）",
                "开着时剑只当普通武器：不处决 / 不免疫 / 不免死 / 不补剑 / 不加光环。做 A/B 对照用（默认关）。",
                () -> BaneConfig.labMode, v -> BaneConfig.labMode = v));
        host.add(new DoubleSliderOption("蓄力全清半径（格）",
                "按住右键时全清的半径。原实现写死 500 格 = 每 tick 全维度 AABB 查询（卡 tick 风险）；默认 64。",
                () -> BaneConfig.swordYaHoldPurgeRadius, v -> BaneConfig.swordYaHoldPurgeRadius = v, 8.0D, 256.0D, 8.0D, true));
        host.add(new DoubleSliderOption("蓄力全清预算（ms/tick）",
                "每 tick 最多花多少毫秒清目标；到点收手，剩下的下一 tick 再说（默认 2）。",
                () -> (double) BaneConfig.swordPurgeBudgetMs,
                v -> BaneConfig.swordPurgeBudgetMs = (int) Math.round(v), 0.0D, 10.0D, 1.0D, true));
        host.add(new DoubleSliderOption("挥剑广播半径（格）",
                "单机挥剑时发攻击包的半径（多人服不再发；默认 32）。",
                () -> BaneConfig.swordSwingBroadcastRange, v -> BaneConfig.swordSwingBroadcastRange = v, 8.0D, 64.0D, 8.0D, true));
        host.add(new DoubleSliderOption("挥剑广播目标数",
                "单次最多对几个目标发攻击包（默认 16；原来是无上限）。",
                () -> (double) BaneConfig.swordSwingBroadcastMax,
                v -> BaneConfig.swordSwingBroadcastMax = (int) Math.round(v), 1.0D, 64.0D, 4.0D, true));

        // ================= 【D1/D2/O2 · 2026-10-19】防御档位 + 一键预设 =================
        host.add(new CategoryOption("④ 防御档位 / 一键预设（D1/D2/O2）"));
        host.add(new BooleanOption("剑契（D1 · 离线金身）",
                "身上有剑就续一条 N 秒契约：剑被清后金身仍按契约维持，补剑只负责把剑还你（默认开，20 秒）。",
                () -> BaneConfig.swordPact, v -> BaneConfig.swordPact = v));
        host.add(new DoubleSliderOption("剑契时长（秒）",
                "0 = 关剑契（退回“背包有剑才算”）。（默认 20）",
                () -> BaneConfig.swordPactSeconds, v -> BaneConfig.swordPactSeconds = v, 0.0D, 120.0D, 5.0D, true));
        host.add(new BooleanOption("剑契·本局绑定（粘性）",
                "【CR85】拿过一次剑 ⇒ 本局一直算“自己人”，剑被清后仍保护并自动补剑（HMB FunnyP 的等价物）。默认开。",
                () -> BaneConfig.swordPactSticky, v -> BaneConfig.swordPactSticky = v));
        host.add(new BooleanOption("右键实体·处决入口",
                "【CR85】右键点生物也走处决链（HMB 的“任何交互都是入口”）；关掉右键只走原版交互。默认开。",
                () -> BaneConfig.swordInteractKill, v -> BaneConfig.swordInteractKill = v));
        host.add(new BooleanOption("收尾·硬移除（包/离开事件）",
                "【CR85】收尾时补移除包 + EntityLeaveLevelEvent + 假玩家血量/经验包（HMB 的收尾冗余）。默认开。",
                () -> BaneConfig.killFinishHard, v -> BaneConfig.killFinishHard = v));
        host.add(new BooleanOption("收尾·伪造死亡事件（危险）",
                "【CR85】收尾后对非玩家目标 post 一次 LivingDeathEvent，让只监听死亡事件的模组也走收尾。默认关（会惊动其他模组）。",
                () -> BaneConfig.killFinishEcho, v -> BaneConfig.killFinishEcho = v));
        host.add(new DoubleSliderOption("防御档位（0金身 / 1护盾池 / 2关）",
                "0=全免疫（现状）；1=护盾池（伤害先进池，破盾有 2 秒脆弱期，仍免死但会掉血/有反馈）；2=不免疫（普通武器，会死）。默认 0。",
                () -> (double) BaneConfig.damageMode,
                v -> BaneConfig.damageMode = (int) Math.round(v), 0.0D, 2.0D, 1.0D, true));
        host.add(new DoubleSliderOption("护盾池上限（点）",
                "仅防御档=1 生效。默认 240。",
                () -> BaneConfig.shieldPoints, v -> BaneConfig.shieldPoints = v, 60.0D, 600.0D, 20.0D, true));
        host.add(new DoubleSliderOption("护盾回复（点/秒）",
                "仅防御档=1 生效。默认 12。",
                () -> BaneConfig.shieldRegen, v -> BaneConfig.shieldRegen = v, 0.0D, 50.0D, 2.0D, true));
        host.add(new DoubleSliderOption("破盾脆弱期（秒）",
                "护盾破后这期间金身/护盾都不生效（伤害按原版）。默认 2。",
                () -> BaneConfig.shieldBreakSeconds, v -> BaneConfig.shieldBreakSeconds = v, 0.5D, 5.0D, 0.5D, true));
        host.add(new DoubleSliderOption("破盾后回盾等待（秒）",
                "破盾后多久开始回盾。默认 5。",
                () -> BaneConfig.shieldRefillSeconds, v -> BaneConfig.shieldRefillSeconds = v, 1.0D, 15.0D, 1.0D, true));
        host.add(new ButtonOption("一键预设 · 研究档",
                "剑只当普通武器（不处决/不免疫/不免死），用来做 A/B 对照。",
                "切到研究档", b -> com.terminalbane.core.BanePreset.applyAndTell(
                        net.minecraft.client.Minecraft.getInstance().player, com.terminalbane.core.BanePreset.RESEARCH)));
        host.add(new ButtonOption("一键预设 · 实战档",
                "金身 + 收窄后的范围预算（默认值）。",
                "切实战档", b -> com.terminalbane.core.BanePreset.applyAndTell(
                        net.minecraft.client.Minecraft.getInstance().player, com.terminalbane.core.BanePreset.COMBAT)));
        host.add(new ButtonOption("一键预设 · 护盾档",
                "防御档=1：伤害先进护盾池（240 点），破盾有 2 秒脆弱期；仍免死但会掉血。",
                "切护盾档", b -> com.terminalbane.core.BanePreset.applyAndTell(
                        net.minecraft.client.Minecraft.getInstance().player, com.terminalbane.core.BanePreset.SHIELD)));
        host.add(new ButtonOption("一键预设 · 极限档",
                "保留金身，把攻击距离/全清半径/广播范围拉到显式上限。",
                "切极限档", b -> com.terminalbane.core.BanePreset.applyAndTell(
                        net.minecraft.client.Minecraft.getInstance().player, com.terminalbane.core.BanePreset.LIMIT)));
        host.add(new DoubleSliderOption("剑 · 面板伤害加成",
                "原写死 999（面板约 1007）；研究档会自动设为 20。用来做“数值 vs 链路”的 A/B。",
                () -> BaneConfig.swordTierDamage,
                v -> BaneConfig.swordTierDamage = v, 0.0D, 2000.0D, 50.0D, true));

        // ================= 【D4/D5 · 2026-10-20】防御自检 =================
        host.add(new CategoryOption("⑤ 防御自检（D4/D5）"));
        host.add(new ButtonOption("防御自检 · 状态断言",
                "零实体、零副作用：断言 保护判定/读取锚定/剑契/监听器/心跳 全在线；异常会当场补注册 + 兜底维持。仅单机。",
                "运行断言", b -> {
                    net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                    net.minecraft.client.server.IntegratedServer srv = mc.getSingleplayerServer();
                    final net.minecraft.client.player.LocalPlayer pl = mc.player;
                    if (srv == null) {
                        if (pl != null) {
                            pl.displayClientMessage(net.minecraft.network.chat.Component.literal(
                                    "§c[防御自检] 仅单机内置服务端可用"), false);
                        }
                        return;
                    }
                    srv.execute(() -> {
                        String r = com.terminalbane.core.DefenseSelfCheck.runNow(srv);
                        if (pl != null) {
                            pl.displayClientMessage(net.minecraft.network.chat.Component.literal(
                                    "§b[防御自检]§r " + r), false);
                        }
                    });
                }));
        host.add(new ButtonOption("防御自检 · 假人实弹",
                "生成一个手持我方剑的假玩家：先无剑挨一刀（对照）、再有剑挨一刀（测试），随后移除。仅单机。",
                "实弹测试", b -> {
                    net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                    net.minecraft.client.server.IntegratedServer srv = mc.getSingleplayerServer();
                    final net.minecraft.client.player.LocalPlayer pl = mc.player;
                    if (srv == null) {
                        if (pl != null) {
                            pl.displayClientMessage(net.minecraft.network.chat.Component.literal(
                                    "§c[防御自检] 仅单机内置服务端可用"), false);
                        }
                        return;
                    }
                    srv.execute(() -> {
                        net.minecraft.server.level.ServerPlayer owner =
                                srv.getPlayerList().getPlayers().isEmpty() ? null
                                        : srv.getPlayerList().getPlayers().get(0);
                        String r = com.terminalbane.core.DefenseSelfCheck.runFakeHolderTest(srv, owner);
                        if (owner != null) {
                            owner.displayClientMessage(net.minecraft.network.chat.Component.literal(
                                    "§b[防御自检]§r " + r), false);
                        }
                    });
                }));
    }

    public static void buildSuspectsPage(BaneConfigScreen host) {
        host.add(new CategoryOption("嫌疑与点名 · 只记账，人按才生效"));

        // 【接手轮 · 2026-10-17】反幻想境界小节：这两条破法原来只写在 README 里、代码里没有，
        //   结果 2026-10-17 那局"打了 4 剑、总攻全跑了，八云紫还站着"。放在这一页是因为：
        //   八云紫正是"点名名单"里的常客，而除根链现在也会带上这两条。
        host.add(new CategoryOption("反幻想境界 · 两条破法（缺了它「八云紫」打不死）"));
        host.add(new LabelOption("§7他们：代理容器**覆盖了 remove/clear**（调了等于没调）⇒ 只能「整体换容器」；"
                + "守护线程每 50ms 把实体重建回来 ⇒ 必须**先关开关、再动表**。"));
        host.add(new LabelOption("§7这两条在「总攻」时自动跑（首刀即总攻）；下面是开关与自证数字。"));
        host.add(new StatusOption(() -> com.terminalbane.core.BoundaryPurge.line()
                + "｜" + BoundaryClient.line()));
        host.add(new BooleanOption("反境界·总开关（关 = 两条破法都不做）",
                "回到 2026-10-17 之前的行为。出问题先关它做对照。",
                () -> BaneConfig.boundaryPurge, v -> BaneConfig.boundaryPurge = v));
        host.add(new BooleanOption("① 整体换容器（不调 remove）",
                "把他们代理的实体表（byId/byUUID/knownUuids/区块表/tick 表/ChunkMap 跟踪表）**换成裸容器**，"
                        + "复制时剔除目标 ⇒ 目标在新容器里根本不存在（绕开被覆盖的 remove）。",
                () -> BaneConfig.boundarySwapContainers, v -> BaneConfig.boundarySwapContainers = v));
        host.add(new BooleanOption("③ 先关守护线程开关（+ interrupt 其线程）",
                "把 GuardianThreadManager 的 activated/clientActivated/isResurrecting/clientResurrecting 置 false，"
                        + "并 interrupt 名字含 Yukari-Guardian 的线程。**必须排在换容器之前**。",
                () -> BaneConfig.boundaryGuardianOff, v -> BaneConfig.boundaryGuardianOff = v));
        host.add(new BooleanOption("③b 清复活备份表（YukariList.YUKARI_BACKUP）",
                "它就靠这张表把我们删掉的实体重建回来；清空后重建失去依据。",
                () -> BaneConfig.boundaryClearBackup, v -> BaneConfig.boundaryClearBackup = v));
        host.add(new LabelOption("§7来源：§fFCL/terminalbane-suspects.txt§7（FFM/渲染链/写入者/JVMTI 等探针喂料）。"
                + "§e加入点名§7=把根包追加到 §fdrillTargets§7（其余范围自动推导；agent 10 秒内热重载）。"));
        java.util.List<SuspectsBoard.Entry> list = SuspectsBoard.latest(12);
        if (list.isEmpty()) {
            host.add(new LabelOption("§8暂无嫌疑记录（对局中若有结构性命中会自动出现；先打一局再看）"));
        }
        for (int i = 0; i < list.size(); i++) {
            final SuspectsBoard.Entry en = list.get(i);
            String rootShow = en.slashRoot == null || en.slashRoot.isEmpty() ? "（无根包）" : en.dotRoot();
            String det = en.detail == null ? "" : en.detail;
            if (det.length() > 64) {
                det = det.substring(0, 64) + "…";
            }
            host.add(new LabelOption("§c[" + en.source + "] §f" + rootShow + "§8 — " + det));
            if (!en.dotRoot().isEmpty()) {

                host.add(new ButtonOption("除根：" + en.dotRoot() + "（含反境界两条破法）",
                    "一键除根（7 链：点名/类封印/包闸/渲染链/命令面/类型清场/跨局登记；逐项台账，可撤单）。",
                    "一键除根", b -> {
                        try {
                            // 【接手轮 · 复核 P1〈外部文件信任〉】批量/破坏性动作**必须要求来源可信**：
                            //   公共镜像路径任何 App 都能写 ⇒ 伪造一条就让人一键除根 = 误封无辜模组。
                            if (!SuspectsBoard.isTrusted()) {
                                BanePages.warnUntrusted();
                                return;
                            }
                            String msg = com.terminalbane.core.Exterminate.execute(en.slashRoot);
                            net.minecraft.client.Minecraft mc0 = net.minecraft.client.Minecraft.getInstance();
                            if (mc0 != null && mc0.player != null) {
                                mc0.player.displayClientMessage(net.minecraft.network.chat.Component.literal(msg), false);
                            }
                        } catch (Throwable ignored) {
                        }
                    }));
                host.add(new ButtonOption("点名：" + en.dotRoot(), "把 " + en.dotRoot() + " 追加进 drillTargets（随后 agent 热重载）",
                        "加入点名", b -> {
                            // 【接手轮】单条动作**不硬禁**（人是在看着这一条做决定），但来源不可信时要显式告警
                            if (!SuspectsBoard.isTrusted()) {
                                BanePages.warnUntrusted();
                            }
                            int n = SuspectsBoard.addDrill(en.slashRoot);
                            try {
                                net.minecraft.client.Minecraft mc0 = net.minecraft.client.Minecraft.getInstance();
                                if (mc0 != null && mc0.player != null) {
                                    mc0.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                                            n > 0 ? "[嫌疑板] 已加入点名：" + en.dotRoot() + "（agent 10 秒内热重载）"
                                                    : "[嫌疑板] 已在名单里：" + en.dotRoot()), false);
                                }
                            } catch (Throwable ignored) {
                            }
                        }));
            }
        }
        // 【接手轮 · 复核 P1】来源不可信时的统一告警（页面顶部也挂一行说明）
        host.add(new ButtonOption("⚠ 来源可信性", SuspectsBoard.isTrusted()
                ? "当前读的是 **agent 私有目录**（可信）：批量动作可用。"
                : "当前只读到了**公共镜像**（外部 App 可写 ⇒ 不可信）：批量动作已禁用；"
                + "把文件复制到 /data/user/0/com.tungsten.fcl/files/terminalbane/ 后重开本页即可恢复。",
                "知道了", b -> {
                }));
        host.add(new ButtonOption("🔄 刷新说明", "本页在打开时读取嫌疑板；看完新命中后重新打开本页即可刷新。",
                "重新打开=刷新", b -> {
                    try {
                        net.minecraft.client.Minecraft mc0 = net.minecraft.client.Minecraft.getInstance();
                        if (mc0 != null && mc0.player != null) {
                            mc0.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                                    "[嫌疑板] 关闭本页再打开 = 重新读取；文件：FCL/terminalbane-suspects.txt"), false);
                        }
                    } catch (Throwable ignored) {
                    }
                }));
        host.add(new ButtonOption("撤单（撤销最近一次除根）",
                "移除最近一次除根的点名／类封印（跨局登记保留，防复发）。",
                "撤销最近", b -> {
                    try {
                        String msg = com.terminalbane.core.Exterminate.revokeLast();
                        net.minecraft.client.Minecraft mc0 = net.minecraft.client.Minecraft.getInstance();
                        if (mc0 != null && mc0.player != null) {
                            mc0.player.displayClientMessage(net.minecraft.network.chat.Component.literal(msg), false);
                        }
                    } catch (Throwable ignored) {
                    }
                }));
        host.add(new ButtonOption("一键采纳全部建议", "把板上所有「建议点名」批量加入 drillTargets（上限 10 条；agent 10 秒内热重载）。**要求来源可信**（见页内说明）。",
                "采纳全部", b -> {
                    try {
                        int n = SuspectsBoard.addAllAdvice();
                        net.minecraft.client.Minecraft mc0 = net.minecraft.client.Minecraft.getInstance();
                        if (mc0 != null && mc0.player != null) {
                            mc0.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                                    n > 0 ? "[嫌疑板] 已采纳 " + n + " 条建议（agent 10 秒内热重载）"
                                            : "[嫌疑板] 无新建议可采纳（或已全部在名单里）"), false);
                        }
                    } catch (Throwable ignored) {
                    }
                }));
    }

    public static void buildCheckupPage(BaneConfigScreen host) {
        host.add(new CategoryOption("体检 · 防打击体系一览（学「DiexvDream」）"));
        host.add(new CategoryOption("状态与纠正"));
        host.add(new ButtonOption("🩺 刷新体检（防线状态发到聊天栏）",
                "把 mod 侧 + agent 侧的防线开关汇总成 6 行（含攻击者账本 + 拦截计数），发到聊天栏（§a绿=开 / §c红=关）。",
                "刷新", b -> {
            try {
                if (host.mc() == null || host.mc().player == null) {
                    return;
                }
                String line1 = "§b[体检·主]§r " + BanePages.yn(true, "代码对抗") + BanePages.yn(BaneConfig.bytecodeGuardEnabled, "字节码")
                        + BanePages.yn(BaneConfig.restoreClasses, "类还原") + BanePages.yn(BaneConfig.klassGuard, "类守护") + BanePages.yn(BaneConfig.fieldRollback, "字段回滚");
                String line2 = "§b[体检·防]§r " + BanePages.yn(BaneConfig.invGuard, "背包") + BanePages.yn(BaneConfig.slotRollback, "槽位")
                        + BanePages.yn(BaneConfig.attrGuard, "属性") + BanePages.yn(BaneConfig.positionGuard, "位置") + BanePages.yn(BaneConfig.entityListGuard, "实体表") + BanePages.yn(BaneConfig.fixWorldTables, "世界表");
                String line3 = "§b[体检·agent]§r " + BanePages.yn(AgentBridge.getBool("protectSelf", true), "自保护") + BanePages.yn(AgentBridge.mixinGuard(), "Mixin拦")
                        + BanePages.yn(AgentBridge.modTickSeal(), "tick封") + BanePages.yn(AgentBridge.restoreClasses(), "反注入") + BanePages.yn(AgentBridge.getBool("blockCommandCancel", true), "命令哑火") + BanePages.yn(AgentBridge.getBool("screenFlashGuard", true), "白闪");
                String restoredN = com.terminalbane.core.AuditLog.stat("restoredClasses", "0");
                String recent = com.terminalbane.core.AuditLog.stat("restoredRecent", "");
                String line4 = recent.isEmpty()
                        ? "§b[还原]§r累计 " + restoredN + " 次（近期没有被触碰过）"
                        : "§b[还原]§r累计 §e" + restoredN + " §r次 → 最近被还原：§e" + recent;
                if (line4.length() > 160) {
                    line4 = line4.substring(0, 160) + "…";
                }
                // 【第32轮修154】攻击者账本行
                String ledger154 = com.terminalbane.core.AttackerLedger.summary(5);
                String line5 = ledger154.isEmpty()
                        ? "§b[账本]§r最近无人攻击你"
                        : "§b[账本]§r最近攻击者：§e" + ledger154;
                if (line5.length() > 160) {
                    line5 = line5.substring(0, 160) + "…";
                }
                // 【第32轮修167】拦截计数行（第 6 行）
                String line6 = "§b[拦截]§r " + AgentBridge.interceptCounts();
                // 【CR87b】第 7/8 行：静默 top5 + tick 均/峰 + 会话摘要（一屏回答"这局哪里在悄悄失败"）
                String line7 = "§b[静默]§r 共 " + com.terminalbane.core.SilentWatch.count()
                        + " 次 ｜ top5：" + com.terminalbane.core.SilentWatch.topTags(5);
                String line8 = "§b[性能]§r tick 均 " + com.terminalbane.core.LagLedger.avgMs()
                        + "ms / 峰 " + com.terminalbane.core.LagLedger.peakMs()
                        + "ms / 卡顿 " + com.terminalbane.core.LagLedger.spikeCount()
                        + " ｜ " + com.terminalbane.core.SessionDigest.line();
                host.mc().player.displayClientMessage(Component.literal(line1), false);
                host.mc().player.displayClientMessage(Component.literal(line2), false);
                host.mc().player.displayClientMessage(Component.literal(line3), false);
                host.mc().player.displayClientMessage(Component.literal(line4), false);
                host.mc().player.displayClientMessage(Component.literal(line5), false);
                host.mc().player.displayClientMessage(Component.literal(line6), false);
                host.mc().player.displayClientMessage(Component.literal(line7), false);
                host.mc().player.displayClientMessage(Component.literal(line8), false);
                b.setMessage(Component.literal("§a已发送（看聊天栏）"));
            } catch (Throwable ignored) {
            }
        }));
        // 【CR87b】一屏体检：不点按钮也能看到"静默 top5 / tick 均峰 / 会话摘要"
        host.add(new StatusOption(() -> "§b[本局体检]§r 静默=" + com.terminalbane.core.SilentWatch.count()
                + " ｜ top5：" + com.terminalbane.core.SilentWatch.topTags(5)
                + " ｜ tick 均=" + com.terminalbane.core.LagLedger.avgMs()
                + "ms 峰=" + com.terminalbane.core.LagLedger.peakMs()
                + "ms ｜ " + com.terminalbane.core.SessionDigest.line()));
        host.add(new BooleanOption("血量哨兵（被写血 → 立即纠正 + 记账）",
                "【第32轮修107】学它家防打击体系：带剑时血量被外部异常改写（NaN / 超上限 / 被归零）→ 立即回写正常值，并记一条事件（控制台可见）。",
                () -> BaneConfig.swordBloodSentinel, v -> BaneConfig.swordBloodSentinel = v));
        host.add(new CategoryOption("黑名单与大动作"));
        host.add(new ButtonOption("🧹 清理禁生成（黑名单）",
                "把「类型连坐」与「类型追猎」积累的名单一次清空 —— 被误伤的生物类型立刻恢复正常生成（开关本身不受影响）。",
                "清理", b -> {
            int a = com.terminalbane.core.Suppressor.clearTypeSweep();
            int c = com.terminalbane.core.BaneCore.clearTypeHunt();
            b.setMessage(Component.literal("§a已清理：连坐 " + a + " 个类型 · 追猎 " + c + " 个"));
        }));
        host.add(new ButtonOption("🛡 一键全开防线",
                "把关键防线全部置为开启（mod 侧直接写盘 + agent 侧写 properties，10 秒内热重载）。",
                "全开", b -> {
            try {
                BaneConfig.bytecodeGuardEnabled = true;
                BaneConfig.tcclGuard = true;
                BaneConfig.watchdog = true;
                BaneConfig.clientObjectGuard = true;
                BaneConfig.kickGuard = true;
                BaneConfig.invGuard = true;
                BaneConfig.fixWorldTables = true;
                BaneConfig.blockBusSwap = true;
                BaneConfig.attrGuard = true;
                BaneConfig.teleportGuard = true;
                BaneConfig.blockGuard = true;
                BaneConfig.restoreClasses = true;
                BaneConfig.klassGuard = true;
                BaneConfig.fieldRollback = true;
                BaneConfig.entityListGuard = true;
                BaneConfig.positionGuard = true;
                BaneConfig.slotRollback = true;
                BaneConfig.packetGuard = true;
                BaneConfig.voidRescue = true;
                BaneConfig.fixPlayerBox = true;
                BaneConfig.fixPlayerPos = true;
                BaneConfig.stubbornScrub = true;
                BaneConfig.swordBloodSentinel = true;
                BaneConfig.save();
                for (String k : new String[]{"enabled", "protectSelf", "mixinGuard", "mixinSeal", "modTickSeal", "restoreClasses", "autoScope", "blockCommandCancel", "screenFlashGuard"}) {
                    try {
                        AgentBridge.setBool(k, true);
                    } catch (Throwable ignored) {
                    }
                }
                AgentBridge.touchReload();
                b.setMessage(Component.literal("§a防线已全开（agent 侧 10 秒内热重载）"));
            } catch (Throwable ignored) {
            }
        }));
        host.add(new LabelOption("§7来源：学「DiexvDream」的防打击体系；详细对比见 /sdcard/Download/DiexvDream防打击体系_vs_TerminalBane_对抗底层_写法对比.md"));
    }

    public static void buildSpawnPage(BaneConfigScreen host) {
        // 【修626-AV】假玩家：玩家形态（玩家模型 + 默认皮肤）＋ 手里拿着我方剑
        host.add(new CategoryOption("假玩家 · 手持我方剑（诱饵 / 活靶）"));
        host.add(new ButtonOption("生成【真·假玩家】",
                "生成一个**没人操作的玩家**（不是怪，是真的玩家对象），他手里拿着我们的剑。测试「保命效果」要用它：我们的免伤/免死只对真玩家生效。"
                        + "（说明：它会出现在画面里；只会站着，不会自己动。）",
                "生成", b -> {
                    try {
                        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                        if (mc == null || mc.player == null) {
                            return;
                        }
                        net.minecraft.server.MinecraftServer srv = mc.getSingleplayerServer();
                        if (srv == null) {
                            b.setMessage(Component.literal("§c仅单人存档可用"));
                            return;
                        }
                        // 【修626-AW】客户端 player 是 LocalPlayer ⇒ 必须从**服务端玩家列表**取对应的 ServerPlayer
                        net.minecraft.server.level.ServerPlayer sp =
                                srv.getPlayerList().getPlayer(mc.player.getUUID());
                        if (sp == null) {
                            b.setMessage(Component.literal("§c拿不到服务端玩家对象"));
                            return;
                        }
                        net.minecraft.server.level.ServerPlayer fp =
                                com.terminalbane.core.FakeHolderSpawner.spawn(sp);
                        b.setMessage(Component.literal(fp == null ? "§c生成失败" : "§a已生成"));
                        mc.player.displayClientMessage(Component.literal(fp == null
                                ? "§5[元设定权柄] §c真·假玩家生成失败"
                                : "§5[元设定权柄] §f已生成真·假玩家（无人操作的真玩家 · 手持我方剑）"), false);
                    } catch (Throwable t) {
                        try {
                            b.setMessage(Component.literal("§c生成失败"));
                        } catch (Throwable ignored) {
                        }
                    }
                }));
        host.add(new ButtonOption("移除全部假玩家", "把本功能生成的真·假玩家全部清掉",
                "移除", b -> {
                    // 【2026-10-21】改到服务端线程：旧版在客户端线程直接 discard 服务端实体，
                    //   假玩家/假人经常清不干净（还会留下手里的剑模型）。
                    com.terminalbane.core.FakeHolderSpawner.removeAllAsync();
                    b.setMessage(Component.literal("§a已请求清理（服务端线程）"));
                }));
        host.add(new ButtonOption("生成可视诱饵（玩家外观的实体）",
                "生成一个「长得像玩家」的假人（名字「" + BaneConfig.fakeHolderName + "<你的名字>」），手里拿着我们的剑。它只是怪、不是真玩家，"
                        + "所以「保命效果」不会作用在它身上；当诱饵/活靶用。",
                "生成", b -> BanePages.spawnFakeHolder(b)));
        host.add(new CategoryOption("召唤 · 其他模组的生物"));
        host.add(new BooleanOption("只看非原版（其他模组）",
                "开：只列第三方模组的生物（命名空间 != minecraft）；关：连原版一起列",
                () -> BaneConfig.spawnOnlyModded, v -> BaneConfig.spawnOnlyModded = v));
        host.add(new LabelOption("点「召唤」就地生成到身边（Shift 点 = 5 只）；单人存档直连服务端，多人退化发 /summon"));
        try {
            java.util.List<net.minecraft.resources.ResourceLocation> ids =
                    new java.util.ArrayList<net.minecraft.resources.ResourceLocation>(
                            net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.keySet());
            ids.sort(java.util.Comparator.comparing(net.minecraft.resources.ResourceLocation::toString));
            int shown = 0;
            int total = ids.size();
            for (net.minecraft.resources.ResourceLocation id : ids) {
                if (id == null) {
                    continue;
                }
                String ns = id.getNamespace();
                if (BaneConfig.spawnOnlyModded && "minecraft".equals(ns)) {
                    continue;
                }
                if (shown >= BanePages.SPAWN_PAGE_CAP) {
                    break;
                }
                shown++;
                final net.minecraft.resources.ResourceLocation fid = id;
                host.add(new ButtonOption("[" + ns + "] " + id.getPath(),
                        "实体类型 " + id + "（点「召唤」就地生成；Shift 点 = 5 只）", "召唤",
                        b -> BanePages.spawnEntity(fid, net.minecraft.client.gui.screens.Screen.hasShiftDown() ? 5 : 1, b)));
            }
            host.add(new LabelOption("共显示" + shown + " / " + total + " 个实体类型"
                    + (shown >= BanePages.SPAWN_PAGE_CAP ? "（本页上限 " + BanePages.SPAWN_PAGE_CAP + "）" : "")
                    + " ｜ 命名空间 [xxx] = 它来自哪个模组"));
        } catch (Throwable t) {
            host.add(new LabelOption("实体类型列表读取失败：" + t));
        }
    }

    public static void buildAuditPage(BaneConfigScreen host) {
        com.terminalbane.core.AuditLog.refresh();
        boolean alive = com.terminalbane.core.AuditLog.agentStatsAlive();
        // 【修383】信息层级：① agent 台账（状态+关键计数）② 最近事件；并在顶部给一个「刷新」按钮
        //（原来只有一坨标签行：状态/基线/技术/事件混在一起，且想刷新只能退出重进）。
        host.add(new CategoryOption("agent 记录"));
        host.add(new LabelOption(alive
                ? "§7状态：§a运行中 §7（agent 统计文件每 60 秒刷新）"
                : "§7状态：§c无统计文件 §7⇒ agent 未加载或未产生写入；本页只显示 mod 侧事件"));
        host.add(new LabelOption("§7基线类 §f" + com.terminalbane.core.AuditLog.stat("baselineClasses", "-")
                + "§7 · 已还原 §f" + com.terminalbane.core.AuditLog.stat("restoredClasses", "-")));
        host.add(new LabelOption("§7已改写 §f" + com.terminalbane.core.AuditLog.stat("patchedClasses", "-")
                + "§7 · 危险技术 §f" + com.terminalbane.core.AuditLog.stat("tech", "-")));
        // 【修402】W57「全返回」两行：对手命中（agent 台账）＋我方开关/施放
        host.add(new LabelOption("§7全返回（W57） §f"
                + com.terminalbane.core.AllReturnLedger.summary()));
        host.add(new LabelOption("§7我方全返回 §f"
                + com.terminalbane.core.AllReturn.statusLine()
                + "§8（潜行+左键 切换开关）"));
        // 【修403】全返回：开关 + 档位切换（放审计页 = W57 主场；攻击页已超 470px 预算，不占它的位置）
        host.add(new BooleanOption("全返回（All-Return）开关",
                "开启后：左键命中＝把目标**实例**换成“所有方法空返回”的副本（不杀死、不改对手类）",
                () -> BaneConfig.allReturnEnabled, v -> {
            BaneConfig.allReturnEnabled = v;
            try {
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
        }));
        host.add(new ButtonOption("全返回档位",
                "当前：" + com.terminalbane.core.AllReturn.levelLabel()
                        + "§8｜点一次循环 1→2→3→1（游戏内：潜行+右键 短按）",
                "循环切换档位", b -> {
            com.terminalbane.core.AllReturn.cycleLevel();
            try {
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
            host.reloadCurrent();
        }));
        { // 台账最近 3 条（便于离线复核）
            for (String ln : com.terminalbane.core.AllReturnLedger.recentLines(3)) {
                host.add(new LabelOption("§8" + BanePages.shorten(ln, 46)));
            }
        }
        host.add(new ButtonOption("🔍 立即刷新", "重读 agent 统计文件与事件环，然后重建本页（不用退出重进）", "刷新", b -> {
            try {
                com.terminalbane.core.AuditLog.refresh();
                host.reloadCurrent();
            } catch (Throwable ignored) {
            }
        }));
        host.add(new CategoryOption("最近事件（mod + agent 合并）"));
        java.util.List<String> events = com.terminalbane.core.AuditLog.auditLines(5);
        if (events.isEmpty()) {
            host.add(new LabelOption("§7（暂无事件——一切平静）"));
        } else {
            for (String line : events) {
                host.add(new LabelOption("§8" + BanePages.shorten(line, 46)));
            }
        }
    
        // 【修626-BK · 5】三条曲线（不再新增页面，直接并进本页）：
        //   每一局"提议多少条 / 批准了多少 / 崩了几次" —— 这三个数决定这套东西到底有没有用。
        try {
            int prop = BanePages.countLines("/data/user/0/com.tungsten.fcl/files/terminalbane/terminalbane-proposals.txt");
            if (prop < 0) {
                prop = BanePages.countLines("/data/data/com.tungsten.fcl/files/terminalbane/terminalbane-proposals.txt");
            }
            int appr = BanePages.countLines("/data/user/0/com.tungsten.fcl/files/terminalbane/terminalbane-approved.txt");
            if (appr < 0) {
                appr = BanePages.countLines("/data/data/com.tungsten.fcl/files/terminalbane/terminalbane-approved.txt");
            }
            int crash = BanePages.countCrashReports();
            host.add(new CategoryOption("数据 · 这套东西到底有没有用（提议/批准/崩溃）"));
            host.add(new LabelOption(BanePages.shorten("① 待批提议 = " + (prop < 0 ? "?" : prop)
                    + " 条（agent 想封但先问你的数量；太多 ⇒ 提议制不实用，该关 proposeOnly）")));
            host.add(new LabelOption(BanePages.shorten("② 已批准 = " + (appr < 0 ? "?" : appr)
                    + " 条（批准率 = " + BanePages.rate(appr, prop) + "）；批准过的类下次会自动生效")));
            host.add(new LabelOption(BanePages.shorten("③ 崩溃报告 = " + crash
                    + " 份（本局是否崩过决定「稳不稳」；崩溃数一直在涨 ⇒ 该开安全模式排查）")));
        } catch (Throwable ignored) {
        }
}

    public static void buildGatesPage(BaneConfigScreen host) {

        // 【修626-BL】mixin 决策：每个我方 mixin 都有类别，可按类别单独关（**重启生效**）
        try {
            host.add(new CategoryOption("注入点决策（mod 侧 54 个注入点）"));
            host.add(new LabelOption(BanePages.shorten(com.terminalbane.core.MixinPolicy.summary())));
            host.add(new LabelOption(BanePages.shorten(com.terminalbane.core.FreezeDeny.summary())));
            host.add(new CategoryOption("按类别关闭（改了就写入配置，**下次启动生效**）"));
            host.add(new com.terminalbane.client.ModernOptions.BooleanOption("攻 · 让对手失效的拦截",
                    "守卫/夺血/类型封禁/包闸/移除闸等。关掉 ⇒ 打不动对手，但游戏更「素」。",
                    () -> BaneConfig.mixinAttack, v -> { BaneConfig.mixinAttack = v; BaneConfig.save(); }));
            host.add(new com.terminalbane.client.ModernOptions.BooleanOption("防 · 保护我方",
                    "金身/写血守卫/背包/掉落/命令/位置/防踢等。关掉 ⇒ 你更容易被打死。",
                    () -> BaneConfig.mixinDefense, v -> { BaneConfig.mixinDefense = v; BaneConfig.save(); }));
            host.add(new com.terminalbane.client.ModernOptions.BooleanOption("观测 · 只记账",
                    "只上报不改行为（追踪类）。关掉 ⇒ 台账变少，行为不受影响。",
                    () -> BaneConfig.mixinObserve, v -> { BaneConfig.mixinObserve = v; BaneConfig.save(); }));
            host.add(new LabelOption(BanePages.shorten("未分类的 mixin 视为 core（一律保留，只有安全模式能整体跳过）")));
            host.add(new CategoryOption("拦截档位（运行期即时生效）"));
            host.add(new ButtonOption("当前档位：" + BaneConfig.interceptionTierLabel(),
                    "0 观测：攻/防类 mixin 都不动手，只保留观测；1 防御：只保护我方，不主动让对手失效；2 标准：攻+防+观测全开。"
                            + "只改 Mixin 类别，不动剑/世界修复。",
                    "循环切换", b -> {
                        try {
                            int next = (BaneConfig.interceptionTier + 1) % 3;
                            BaneConfig.applyInterceptionTier(next);
                            b.setMessage(Component.literal("§a已切到 " + BaneConfig.interceptionTierLabel()));
                        } catch (Throwable t) {
                            b.setMessage(Component.literal("§c切换失败"));
                        }
                    }));
        } catch (Throwable ignored) {
        }
        host.add(new CategoryOption("拦截总览 · 谁在动（读实时计数）"));
        host.add(new LabelOption("§7一行一口闸；数值随对局增长。§8收=服务端收包／直=客户端直包／出=客户端出包。"));
        host.add(new LabelOption("§f" + com.terminalbane.core.SyncSlots.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.BossBarGate.line()));
        host.add(new LabelOption("§f" + com.terminalbane.client.ClientDirectGate.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ServerPacketGate.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.OutboundGate.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.TracePoint.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.AntiRecur.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.KlassGuard.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.SelfCheckSnap.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.CrossSession.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.SuspectsFile.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.Qos.line() + "｜" + com.terminalbane.core.StealthMode.line()));
        host.add(new BooleanOption("QoS 自动降载",
                "巡检簇总耗时连续超阈（>80ms×3）⇒ 自动降非核心巡检（保命核心集照跑；逃生闸）",
                () -> BaneConfig.qosAuto, v -> BaneConfig.qosAuto = v));
        host.add(new ButtonOption("一键隐忍（10 分钟）",
                "短时降低我方探针/写盘/痕迹密度（核心链照跑；开始/结束都留「证据断点」）",
                "一键隐忍", b -> {
                    try {
                        String msg = com.terminalbane.core.StealthMode.activate(10);
                        net.minecraft.client.Minecraft mc0 = net.minecraft.client.Minecraft.getInstance();
                        if (mc0 != null && mc0.player != null) {
                            mc0.player.displayClientMessage(net.minecraft.network.chat.Component.literal(msg), false);
                        }
                    } catch (Throwable ignored) {
                    }
                }));
    }

    public static void buildEmergencyPage(BaneConfigScreen host) {
        host.add(new CategoryOption("应急 · 出问题时用"));
        host.add(new CategoryOption("保命措施"));
        host.add(new com.terminalbane.client.ModernOptions.BooleanOption("安全模式（只记录不干预）",
                "【修626-BI · 3】打开后 mod 侧所有主动干预（清包/摘容器/收尾/清屏/语义击杀）只记录不执行；"
                        + "agent 侧同名开关负责字节层（需在档位页或配置里打开）。进不了游戏/排查崩溃时用它。",
                () -> BaneConfig.safeMode, v -> {
            BaneConfig.safeMode = v;
            BaneConfig.save();
        }));
        host.add(new CategoryOption("诊断"));
        host.add(new ButtonOption("🛡 看最近拦截（记录发聊天栏）",
                "把 agent 侧最近 8 条拦截/审计事件发到聊天栏（线程 / 文件 / 句柄 / 类定义 / 反侦察等）。",
                "查看", b -> {
            try {
                java.util.List<String> ev = AgentBridge.agentEvents(8);
                if (host.mc() != null && host.mc().player != null) {
                    if (ev == null || ev.isEmpty()) {
                        host.mc().player.displayClientMessage(Component.literal("§7最近没有拦截事件"), false);
                    } else {
                        for (String s : ev) {
                            host.mc().player.displayClientMessage(Component.literal("§b[拦截]§r " + s), false);
                        }
                    }
                }
                b.setMessage(Component.literal("§a已发送"));
            } catch (Throwable ignored) {
            }
        }));
        host.add(new CategoryOption("一键应急"));
        host.add(new ButtonOption("一键安全模式",
                "细节：（关：线程池 / 仪器面 / 类定义封锁）｜把三项最新拦截（poolGuard / instrGuard / defineGuard）写为 false（10 秒内热载）。"
                        + "§7如果某模组与它们冲突，先用这个降噪；确认后可在【IO面】逐项开回。",
                "安全模式", b -> {
            try {
                AgentBridge.setBool("poolGuard", false);
                AgentBridge.setBool("instrGuard", false);
                AgentBridge.setBool("defineGuard", false);
                b.setMessage(Component.literal("§a已关（3 项）"));
            } catch (Throwable ignored) {
            }
        }));
        host.add(new ButtonOption("一键恢复（三项开回）",
                "把 poolGuard / instrGuard / defineGuard 写回 true（10 秒内热载）。",
                "恢复", b -> {
            try {
                AgentBridge.setBool("poolGuard", true);
                AgentBridge.setBool("instrGuard", true);
                AgentBridge.setBool("defineGuard", true);
                b.setMessage(Component.literal("§a已恢复（3 项）"));
            } catch (Throwable ignored) {
            }
        }));
    }

    public static void buildInfoPage(BaneConfigScreen host) {
        host.add(new CategoryOption("系统信息"));
        host.add(new CategoryOption("诊断与救援"));
        host.add(new BooleanOption("移动体检（诊断）", "每秒在日志打一行：客户端坐标/输入轴/是否卡方块/当前界面/鼠标抓取/FPS + 服务端坐标与两个守护的拉回计数。用来定位“动不了”卡在哪一层（输入没进来 / 客户端卡住 / 服务端卡住 / 只是卡顿）【第31轮修19】",
                () -> BaneConfig.moveDiag, v -> BaneConfig.moveDiag = v));
        host.add(new BooleanOption("虚空救援（半空卡死自动拉回）", "超平坦/虚空世界里：半空卡死超过 4 秒、或掉出平台面 → 自动把你传回平台石头上（治“虚空里 /tp 到半空后原地卡死”）【第31轮修22】",
                () -> BaneConfig.voidRescue, v -> BaneConfig.voidRescue = v));
        host.add(new BooleanOption("流畅模式（界面少特效保帧率）",
                "【第32轮修86】**默认开**。开着：悬停剑的提示卡只画 1 张静态小背景（不再 3 份旋转大图）、"
                        + "双环采样 72→28 步、描边与渐变全部走纯色廉价路径。"
                        + "§7关掉＝满特效（回到修85 之前的画法）。§7剑身星空/闪电等 3D 渲染不受这一项影响。",
                () -> BaneConfig.uiSmooth, v -> BaneConfig.uiSmooth = v));
        host.add(new CategoryOption("实时状态"));
        host.add(new com.terminalbane.client.ModernOptions.StatusOption(() -> {
            try {
                return "§7桥拦截（bridgeGuards）：插入链 §b" + com.terminalbane.core.HookBridge.bridgeInsertCount()
                        + " §7次｜移除链 §b" + com.terminalbane.core.HookBridge.bridgeRemoveCount()
                        + " §7次｜未对上 §e" + com.terminalbane.core.HookBridge.bridgeMissCount()
                        + " §7个 §8（被拔 mixin 的闸门上移到调用点；0 次=场景未触发）";
            } catch (Throwable t) {
                return "§7桥拦截：—";
            }
        }));
        host.add(new com.terminalbane.client.ModernOptions.StatusOption(() -> {
            try {
                return "§7agent 台账（§b修330-C§7）：" + com.terminalbane.core.AgentLedger.text()
                        + " §8（即时封印 = 加载期 / 世界就绪重扫在字节形状上封掉的对手类；"
                        + ">0 ⇒ 正在掐对手；封印类/方法级 = 当前生效总量）";
            } catch (Throwable t) {
                return "§7agent 台账：—";
            }
        }));
        // 【修356】防线自检**分页**：原来是一条超长行（几十个计数挤在一起），现在拆成 5 组、一组一行
        //（与日志里 `[修262 防线自证] 【1/5 自证】…` 完全同款，便于对照）
        host.add(new CategoryOption("防线自检（分页 ·／扩到 6 组）"));
        for (int gi = 0; gi < 6; gi++) {
            final int g = gi;
            host.add(new com.terminalbane.client.ModernOptions.StatusOption(() -> {
                try {
                    String[] ls = com.terminalbane.core.GuardPulse.lines();
                    return "§7" + (g < ls.length ? ls[g] : "—");
                } catch (Throwable t) {
                    return "§7防线自检[" + (g + 1) + "/6]：—";
                }
            }));
        }
        // 【382】这里原有 4 个**防护开关**（属性基线校验 / All-return 备刀 / 命令守卫 ×2）——
        //   它们不是“系统信息”，已移到【对抗】页的「审计与命令守卫」组（并让小屏下本页不再超长）。
        host.add(new LabelOption("§7硬拦截 agent：" + AgentBridge.statusText()
                + " §7| 每 30 秒校准 11 个原版关键类；未知 javaagent 会点名。"));
        host.add(new LabelOption("§7本 mod 已**去针对化**：不含任何「特定 mod」名单 / 特判 / 注入 ——"
                + "防护 = 来源判定（第三方）；剑 = 通用硬实力；接管 = 通用系统开关。"
                + "§8（第31轮修58：23 页收进 4 大类，顶部页签 + 页片点击直达；详见交接卡）"));
    }

    public static void buildRangePage(BaneConfigScreen host) {
        host.add(new CategoryOption("封印半径 · 右键斩杀"));
        host.add(new DoubleSliderOption("封印半径（普通）", "右键斩杀：普通目标扫描半径",
                () -> BaneConfig.attackRange, v -> BaneConfig.attackRange = v, 8.0D, 64.0D, 1.0D, true));
        host.add(new DoubleSliderOption("封印半径（强敌）", "右键斩杀：强敌（怪物 / 高血生物）狙击半径",
                () -> BaneConfig.specialRange, v -> BaneConfig.specialRange = v, 16.0D, 128.0D, 1.0D, true));
        host.add(new CategoryOption("清场行为"));
        host.add(new BooleanOption("潜行松开右键：范围清场", "潜行 + 松开右键 → 大范围连坐处决",
                () -> BaneConfig.sneakReleaseSweep, v -> BaneConfig.sneakReleaseSweep = v));
        host.add(new BooleanOption("右键顺手清掉落物", "右键（范围斩杀）时，顺便清除半径内的地上掉落物",
                () -> BaneConfig.rightClickClearItems, v -> BaneConfig.rightClickClearItems = v));
        // 【修328】清除「禁生成」名单（解禁全部类型）——打完想恢复正常时一键解禁
        host.add(new CategoryOption("一键清理（慎用）"));
        host.add(new ButtonOption("清除禁生成", "把「类型清场 / 禁止再生」名单**全部解禁**：被禁的生物/对手都能重新生成。"
                + "§7渲染器与可见性会在 1~2 秒内自动还原（修303/修325 的出案还原链）。", "清除禁生成", b -> {
            try {
                int n = com.terminalbane.core.TypePurge.clearInCase();
                net.minecraft.client.Minecraft mc0 = net.minecraft.client.Minecraft.getInstance();
                if (mc0 != null && mc0.player != null) {
                    mc0.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                            "§5[元设定权柄] §f已清除禁生成：§b" + n + " §f个类型（现在可以重新生成了）"), false);
                }
            } catch (Throwable ignored) {
            }
        }));
        host.add(new ButtonOption("一念删档", "立即清扫全维度：**敌对生物 + 全部掉落物**（单次上限 256；结果回显在按钮和聊天栏）",
                "一念删档（敌怪 + 掉落物）", b -> {
            try {
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                net.minecraft.server.MinecraftServer server = mc.getSingleplayerServer();
                if (server == null) {
                    b.setMessage(Component.literal("§c仅单人存档可用"));
                    return;
                }
                b.setMessage(Component.literal("§e清扫中…"));
                server.execute(() -> {
                    int[] result = com.terminalbane.core.EntityPurge.scavengeAll(server);
                    mc.execute(() -> {
                        b.setMessage(Component.literal("§a已清扫：敌怪 §e" + result[0] + " §a· 掉落物 §b" + result[1]));
                        if (mc.player != null) {
                            mc.player.displayClientMessage(Component.literal(
                                    "§c§l[元设定权柄] §r§f一念删档：敌怪 §e" + result[0]
                                            + " §f· 掉落物 §b" + result[1]), false);
                        }
                    });
                });
            } catch (Throwable t) {
                b.setMessage(Component.literal("§c清扫失败：" + t.getClass().getSimpleName()));
            }
        }));
    }

    public static void buildProposalPage(BaneConfigScreen host) {
        java.util.List<String> lines = BanePages.readList("/data/user/0/com.tungsten.fcl/files/terminalbane/terminalbane-proposals.txt");
        if (lines.isEmpty()) {
            lines = BanePages.readList("/data/data/com.tungsten.fcl/files/terminalbane/terminalbane-proposals.txt");
        }
        final java.util.List<String> linesFinal = java.util.Collections.unmodifiableList(new java.util.ArrayList<String>(lines));
        host.add(new CategoryOption("提议 · agent 想封但先问你（共" + linesFinal.size() + " 条）"));
        host.add(new CategoryOption("说明：自动判断条件（指纹/行为/重建链）默认**只提议**。批准 ⇒ 写入批准名单，agent 10 秒内纳入封印；"
                + "想恢复「自动直接封」就把 agent 的 proposeOnly 设为 false。"));
        int show = Math.min(linesFinal.size(), 12);
        for (int i = 0; i < show; i++) {
            final String ln = linesFinal.get(i);
            String cls = ln.split("\\|")[0];
            host.add(new ButtonOption("批准：" + BanePages.shorten(cls), "把这条加入批准名单（agent 会在 10 秒内开始封印它）。原始记录：" + BanePages.shorten(ln),
                    "批准", b -> {
                boolean ok = BanePages.appendLine("/data/user/0/com.tungsten.fcl/files/terminalbane/terminalbane-approved.txt", cls);
                if (!ok) {
                    ok = BanePages.appendLine("/data/data/com.tungsten.fcl/files/terminalbane/terminalbane-approved.txt", cls);
                }
                b.setMessage(Component.literal(ok ? "§a已批准" : "§c写入失败"));
            }));
        }
        if (linesFinal.size() > show) {
            host.add(new CategoryOption("（只显示前" + show + " 条，共 " + linesFinal.size() + " 条）"));
        }
        host.add(new ButtonOption("全部批准", "把当前所有提议一次写进批准名单（谨慎：这些是启发式判断的结果）",
                "全部批准", b -> {
            int n = 0;
            for (String ln : linesFinal) {
                String cls = ln.split("\\|")[0];
                if (BanePages.appendLine("/data/user/0/com.tungsten.fcl/files/terminalbane/terminalbane-approved.txt", cls)) {
                    n++;
                } else if (BanePages.appendLine("/data/data/com.tungsten.fcl/files/terminalbane/terminalbane-approved.txt", cls)) {
                    n++;
                }
            }
            b.setMessage(Component.literal("§a已批准 " + n + " 条"));
        }));
        host.add(new ButtonOption("清空提议列表", "把提议文件清空（不改动批准名单）",
                "清空", b -> {
            boolean ok = BanePages.writeText("/data/user/0/com.tungsten.fcl/files/terminalbane/terminalbane-proposals.txt", "");
            if (!ok) {
                ok = BanePages.writeText("/data/data/com.tungsten.fcl/files/terminalbane/terminalbane-proposals.txt", "");
            }
            b.setMessage(Component.literal(ok ? "§a已清空" : "§c写入失败"));
        }));
    }
}
