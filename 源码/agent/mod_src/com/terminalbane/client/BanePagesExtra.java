package com.terminalbane.client;

import com.terminalbane.client.ModernOptions.BooleanOption;
import com.terminalbane.client.ModernOptions.ButtonOption;
import com.terminalbane.client.ModernOptions.CategoryOption;
import com.terminalbane.client.ModernOptions.DoubleSliderOption;
import com.terminalbane.client.ModernOptions.EnumOption;
import com.terminalbane.client.ModernOptions.LabelOption;
import com.terminalbane.client.ModernOptions.ModernOption;
import com.terminalbane.client.ModernOptions.StatusOption;
import com.terminalbane.client.ModernOptions.StringOption;
import com.terminalbane.client.ui.BaneButton;
import com.terminalbane.client.ui.BaneTab;
import com.terminalbane.client.ui.BaneTheme;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.SilentWatch;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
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
        host.add(new BooleanOption("剑 · 蓄力时序删去斩", "持剑按住右键 = 举剑（格挡姿态）并把实体「停住」（AI / 物理 / 全部代码停摆；默认全维度冻结，含其它玩家与骑乘乘客；持剑者本人除外；新生成/进圈实体实时冻结）。"
                        + "松开 = 时序删去斩 + 全维度清除（尊重我方保护/盟友口径；开启全返回时走全返回解除）。", () -> BaneConfig.swordStall, v -> BaneConfig.swordStall = v));
        host.add(new BooleanOption("时停 · 全维度冻结", "开=时序删去期间整个维度所有非持剑者实体（含远处 Boss/掉落物/箭/其它玩家）全部停 tick；关=只冻持剑者半径内（旧半径模式）。默认开；全维度会波及同维度其它内容。", () -> BaneConfig.swordStallWholeDimension, v -> {
            BaneConfig.swordStallWholeDimension = v;
            try {
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
            host.reloadCurrent();
        }));
        host.add(new BooleanOption("时停 · 冻结其它玩家（除持剑者外）", "开=时序删去范围内除持剑者本人外的其它玩家（含真玩家/假玩家）也停 tick；关=只冻非玩家实体（联机怕误冻队友时关）。默认开。", () -> BaneConfig.swordStallFreezePlayers, v -> {
            BaneConfig.swordStallFreezePlayers = v;
            try {
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
            host.reloadCurrent();
        }));
        host.add(new DoubleSliderOption("时序删去半径（格）", "按住右键时被「停住」的范围；越大越壮观、开销越高（默认 16）。", () -> BaneConfig.swordStallRadius, v -> BaneConfig.swordStallRadius = v, 8.0D, 48.0D, 4.0D, true));
        host.add(new DoubleSliderOption("最长蓄力 / 总时长（秒）", "按住右键期间会自动续期、不会到点失效；此值是松开/切剑后仍保留的总上限（默认 300 秒，范围 30~600）。", () -> BaneConfig.swordStallSeconds, v -> BaneConfig.swordStallSeconds = v, 30.0D, 600.0D, 30.0D, true));
        host.add(new CategoryOption("② 格挡防砍"));
        host.add(new BooleanOption("剑 · 时序删去格挡「防砍」", "时序删去举剑中被正面攻击 → 取消伤害 + 弹刀演出（音效 / 横扫粒子 / 第一人称弹刀动画），并把攻击者「停住」：普通 1.5 秒 / 完美 3 秒。"
                        + "完美窗口 = 进入时序删去 0.6 秒内被砍（另给 1 秒无敌）。", () -> BaneConfig.swordParry, v -> BaneConfig.swordParry = v));
        host.add(new DoubleSliderOption("格挡冻结（秒）", "格挡成功把攻击者停住多久；衔尾裁决 = 双倍。", () -> BaneConfig.swordParryFreezeSeconds, v -> BaneConfig.swordParryFreezeSeconds = v, 0.5D, 5.0D, 0.5D, true));
        host.add(new BooleanOption("衔尾裁决 · 完美格挡反击", "完美格挡（进入时序删去窗口内被正面攻击）时，对 16 格内非玩家攻击者自动发动一次完整处决链（走真值解析/事务/1-5-20 tick 复核；不另写伤害）。反击链内不会递归触发第二次反击。", () -> BaneConfig.swordParryRiposte, v -> BaneConfig.swordParryRiposte = v));
        host.add(new LabelOption("§7用法：按住右键 = 时序删去蓄力（默认全维度冻结；持剑者除外），松开 = 时序删去斩 + 全维度清除（全返回开启时走全返回解除）。"
                + "时序删去中被正面攻击 = 自动格挡；完美窗口内触发「衔尾裁决」反击。"));
        host.add(new LabelOption("§8全维度清除的开关与强度在「攻击」页；防御档位/护盾/剑契在「防御档位」页；一键预设与对照模式在「档位」页。"));
    }
    // ------------------------------------------------------------------ 防御档位（保命 › 防御档位）

    /** 防御档位页：把原「蓄力斩」页尾的护盾池 / 剑契等保命参数移到这里，和「保命」类放在一起。 */
    public static void buildDefenseModePage(BaneConfigScreen host) {
        host.add(new LabelOption("§7本页管「带剑时怎么挨打」：防御档位、护盾池参数与离线剑契。剑的预设见「常用 › 档位」。"));
        host.add(new CategoryOption("防御档位 / 护盾池"));
        host.add(new DoubleSliderOption("防御档位（0金身 / 1护盾池 / 2关）", "0=金身（全免疫，默认）；1=护盾池（伤害先扣护盾池，破盾后短暂脆弱，仍免死但会掉血）；2=关（不免疫、会死）。", () -> (double) BaneConfig.damageMode, v -> BaneConfig.damageMode = (int) Math.round(v), 0.0D, 2.0D, 1.0D, true));
        host.add(new DoubleSliderOption("护盾池上限（点）", "仅防御档=1 生效。默认 80；极限档会设为 240，可手动调高。", () -> BaneConfig.shieldPoints, v -> BaneConfig.shieldPoints = v, 60.0D, 600.0D, 20.0D, true));
        host.add(new DoubleSliderOption("护盾回复（点/秒）", "仅防御档=1 生效。默认 12 点/秒。", () -> BaneConfig.shieldRegen, v -> BaneConfig.shieldRegen = v, 0.0D, 50.0D, 2.0D, true));
        host.add(new DoubleSliderOption("破盾脆弱期（秒）", "护盾破后这期间金身/护盾都不生效（伤害按原版）。默认 2 秒。", () -> BaneConfig.shieldBreakSeconds, v -> BaneConfig.shieldBreakSeconds = v, 0.5D, 5.0D, 0.5D, true));
        host.add(new DoubleSliderOption("破盾后回盾等待（秒）", "破盾后多久开始回盾。默认 5 秒。", () -> BaneConfig.shieldRefillSeconds, v -> BaneConfig.shieldRefillSeconds = v, 1.0D, 15.0D, 1.0D, true));
        host.add(new LabelOption("§8「防御档位」切换后立刻生效；护盾参数只在档位=1（护盾池）时生效。"));
        host.add(new CategoryOption("剑契（离线金身）"));
        host.add(new BooleanOption("剑契（离线金身）", "身上有剑就续一条 N 秒契约：剑被清后金身仍按契约维持，补剑只负责把剑还你。默认开，20 秒。", () -> BaneConfig.swordPact, v -> BaneConfig.swordPact = v));
        host.add(new DoubleSliderOption("剑契时长（秒）", "0 = 关剑契（退回“背包有剑才算”）。默认 20 秒；实战预设设为 15 秒，极限档 40 秒。", () -> BaneConfig.swordPactSeconds, v -> BaneConfig.swordPactSeconds = v, 0.0D, 120.0D, 5.0D, true));
        host.add(new BooleanOption("剑契·本局绑定（粘性）", "拿过一次剑 ⇒ 本局一直算“自己人”，剑被清后仍保护并自动补剑。默认开。", () -> BaneConfig.swordPactSticky, v -> BaneConfig.swordPactSticky = v));
    }



    public static void buildSuspectsPage(BaneConfigScreen host) {
        host.add(new CategoryOption("嫌疑与点名 · 只记账，人按才生效"));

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
            host.add(new LabelOption("§c[" + en.source + "] §f" + rootShow + "§8 —" + det));
            if (!en.dotRoot().isEmpty()) {

                host.add(new ButtonOption("除根：" + en.dotRoot() + "（含反境界两条破法）", "一键除根（7 链：点名/类封印/包闸/渲染链/命令面/类型清场/跨局登记；逐项台账，可撤单）。", "一键除根", b -> {
                        try {
                            
                            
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
                host.add(new ButtonOption("点名：" + en.dotRoot(), "把" + en.dotRoot() + "追加进 drillTargets（随后 agent 热重载）", "加入点名", b -> {
                            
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
                ? "当前读的是 agent 私有目录（可信）：批量动作可用。"
                : "当前只读到了公共镜像（外部 App 可写 ⇒ 不可信）：批量动作已禁用；"
                + "把文件复制到 /data/user/0/com.tungsten.fcl/files/terminalbane/ 后重开本页即可恢复。", "知道了", b -> {
                }));
        host.add(new ButtonOption("🔄 刷新说明", "本页在打开时读取嫌疑板；看完新命中后重新打开本页即可刷新。", "重新打开=刷新", b -> {
                    try {
                        net.minecraft.client.Minecraft mc0 = net.minecraft.client.Minecraft.getInstance();
                        if (mc0 != null && mc0.player != null) {
                            mc0.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                                    "[嫌疑板] 关闭本页再打开 = 重新读取；文件：FCL/terminalbane-suspects.txt"), false);
                        }
                    } catch (Throwable ignored) {
                    }
                }));
        host.add(new ButtonOption("撤单（撤销最近一次除根）", "移除最近一次除根的点名／类封印（跨局登记保留，防复发）。", "撤销最近", b -> {
                    try {
                        String msg = com.terminalbane.core.Exterminate.revokeLast();
                        net.minecraft.client.Minecraft mc0 = net.minecraft.client.Minecraft.getInstance();
                        if (mc0 != null && mc0.player != null) {
                            mc0.player.displayClientMessage(net.minecraft.network.chat.Component.literal(msg), false);
                        }
                    } catch (Throwable ignored) {
                    }
                }));
        host.add(new ButtonOption("一键采纳全部建议", "把板上所有「建议点名」批量加入 drillTargets（上限 10 条；agent 10 秒内热重载）。要求来源可信（见页内说明）。", "采纳全部", b -> {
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
        host.add(new CategoryOption("状态与纠正"));
        host.add(new ButtonOption("🩺 刷新体检（防线状态发到聊天栏）", "把 mod 侧 + agent 侧的防线开关汇总成 6 行（含攻击者账本 + 拦截计数），发到聊天栏（§a绿=开 / §c红=关）。", "刷新", b -> {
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
                
                String ledger154 = com.terminalbane.core.AttackerLedger.summary(5);
                String line5 = ledger154.isEmpty()
                        ? "§b[账本]§r最近无人攻击你"
                        : "§b[账本]§r最近攻击者：§e" + ledger154;
                if (line5.length() > 160) {
                    line5 = line5.substring(0, 160) + "…";
                }
                
                String line6 = "§b[拦截]§r " + AgentBridge.interceptCounts();
                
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
        host.add(new StatusOption(() -> "§b[防御裁决]§r " + com.terminalbane.core.DefensePolicy.status(
                net.minecraft.client.Minecraft.getInstance().player)));
        host.add(new StatusOption(() -> "§b[本局体检]§r 静默=" + com.terminalbane.core.SilentWatch.count()
                + " ｜ top5：" + com.terminalbane.core.SilentWatch.topTags(5)
                + " ｜ tick 均=" + com.terminalbane.core.LagLedger.avgMs()
                + "ms 峰=" + com.terminalbane.core.LagLedger.peakMs()
                + "ms ｜ " + com.terminalbane.core.SessionDigest.line()));
        host.add(new BooleanOption("血量哨兵（被写血 → 立即纠正 + 记账）", "参考通用做法防打击体系：带剑时血量被外部异常改写（NaN / 超上限 / 被归零）→ 立即回写正常值，并记一条事件（控制台可见）。", () -> BaneConfig.swordBloodSentinel, v -> BaneConfig.swordBloodSentinel = v));
        host.add(new CategoryOption("黑名单与大动作"));
        host.add(new ButtonOption("🧹 清理禁生成（黑名单）", "把「类型连坐」与「类型追猎」积累的名单一次清空 —— 被误伤的生物类型立刻恢复正常生成（开关本身不受影响）。", "清理", b -> {
            int a = com.terminalbane.core.Suppressor.clearTypeSweep();
            int c = com.terminalbane.core.BaneCore.clearTypeHunt();
            b.setMessage(Component.literal("§a已清理：连坐 " + a + " 个类型 · 追猎 " + c + " 个"));
        }));
        // 【修1238】对手黑名单清理：类级别点名会连坐（曾打过某类 ⇒ 该类此后每只都被当敌人），
        //   玩家自己放的同类生物会被误封回血/终态移除。此键一次清空并落盘，立即恢复中立生物。
        host.add(new ButtonOption("🧹 清理对手黑名单（误伤修复）", "清空「对手点名」名单（config/terminalbane-opponents.txt）：解决『曾经打过某类生物 ⇒ 后来自己放的同类也被当成敌人而掉血/消失』的连坐问题。清空后不再对这些类做终态回放/回血封印；下次实战命中会重新学习。", "清空对手", b -> {
            int n = com.terminalbane.core.OpponentLedger.clearAll();
            b.setMessage(Component.literal("§a已清空对手黑名单 " + n + " 类（含配置文件）"));
        }));
        host.add(new ButtonOption("🛡 一键全开防线", "把关键防线全部置为开启（mod 侧直接写盘 + agent 侧写 properties，10 秒内热重载）。", "全开", b -> {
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
        host.add(new CategoryOption("防御自检（仅单机）"));
        host.add(new ButtonOption("防御自检 · 状态断言", "零实体、零副作用：断言 保护判定 / 读取锚定 / 剑契 / 监听器 / 心跳 全在线；异常会当场补注册 + 兜底维持。仅单机。", "运行断言", b -> {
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
        host.add(new ButtonOption("防御自检 · 假人实弹", "生成一个手持我方剑的假玩家：先无剑挨一刀（对照）、再有剑挨一刀（测试），随后移除。仅单机。", "实弹测试", b -> {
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

    public static void buildSpawnPage(BaneConfigScreen host) {
        // 【修697】归零兽：状态 + 召唤 + 一键退场。
        //   安全闸在实体侧（safeMode/labMode/combatMaster），这里只给运维入口，不新增配置键。
        host.add(new CategoryOption("归零兽 · 全维度清场（安全模式/研究档/攻击总闸关时停手）"));
        host.add(new LabelOption("§7" + com.terminalbane.entity.AnnihilationBeast.statusLine()));
        host.add(new ButtonOption("召唤归零兽", "生成到身边；释放者=你；默认每 1 秒清场一次（真玩家/我方/盟友豁免）。"
                        + "安全模式、研究档或攻击总闸关闭时不会清场/近战。", "召唤", b -> BanePages.spawnEntity(
                new net.minecraft.resources.ResourceLocation("terminalbane", "annihilation_beast"), 1, b)));
        host.add(new ButtonOption("让全部归零兽退场", "立即收尾（不再自愈、不再清场）；也可由释放者潜行右键单只收尾。仅单人/本地服务端可用。", "退场", b -> {
                    boolean ok = com.terminalbane.entity.AnnihilationBeast.dismissAllAsync();
                    b.setMessage(Component.literal(ok
                            ? "§a已请求全部归零兽退场（服务端线程）"
                            : "§c仅单人存档可用"));
                }));
        // 【修626-AV】假玩家：玩家形态（玩家模型 + 默认皮肤）＋ 手里拿着我方剑
        host.add(new CategoryOption("假玩家 · 手持我方剑（诱饵 / 活靶）"));
        host.add(new ButtonOption("生成【真·假玩家】", "生成一个没人操作的玩家（不是怪，是真的玩家对象），他手里拿着我们的剑。测试「保命效果」要用它：我们的免伤/免死只对真玩家生效。"
                        + "（说明：它会出现在画面里；只会站着，不会自己动。）", "生成", b -> {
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
                        
                        net.minecraft.server.level.ServerPlayer sp =
                                srv.getPlayerList().getPlayer(mc.player.getUUID());
                        if (sp == null) {
                            b.setMessage(Component.literal("§c拿不到服务端玩家对象"));
                            return;
                        }
                        java.util.UUID ownerId = mc.player.getUUID();
                        b.setMessage(Component.literal("§e已排队（服务端线程）"));
                        srv.execute(() -> {
                            net.minecraft.server.level.ServerPlayer owner = srv.getPlayerList().getPlayer(ownerId);
                            net.minecraft.server.level.ServerPlayer fp = com.terminalbane.core.FakeHolderSpawner.spawn(owner);
                            mc.execute(() -> {
                                b.setMessage(Component.literal(fp == null ? "§c生成失败" : "§a已生成"));
                                if (mc.player != null) mc.player.displayClientMessage(Component.literal(fp == null
                                        ? "§5[元设定权柄] §c真·假玩家生成失败"
                                        : "§5[元设定权柄] §f已生成真·假玩家（原实例保护，不复活）"), false);
                            });
                        });
                    } catch (Throwable t) {
                        try {
                            b.setMessage(Component.literal("§c生成失败"));
                        } catch (Throwable ignored) {
                        }
                    }
                }));
        host.add(new ButtonOption("移除全部假玩家", "把本功能生成的真·假玩家全部清掉", "移除", b -> {
                    
                    
                    com.terminalbane.core.FakeHolderSpawner.removeAllAsync();
                    b.setMessage(Component.literal("§a已请求清理（服务端线程）"));
                }));
        host.add(new ButtonOption("生成可视诱饵（玩家外观的实体）", "生成一个「长得像玩家」的假人（名字「" + BaneConfig.fakeHolderName + "<你的名字>」），手里拿着我们的剑。它只是怪、不是真玩家，"
                        + "所以「保命效果」不会作用在它身上；当诱饵/活靶用。", "生成", b -> BanePages.spawnFakeHolder(b)));
        host.add(new CategoryOption("召唤 · 其他模组的生物"));
        host.add(new BooleanOption("只看非原版（其他模组）", "开：只列第三方模组的生物（命名空间 != minecraft）；关：连原版一起列", () -> BaneConfig.spawnOnlyModded, v -> BaneConfig.spawnOnlyModded = v));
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
                host.add(new ButtonOption("[" + ns + "]" + id.getPath(), "实体类型" + id + "（点「召唤」就地生成；Shift 点 = 5 只）", "召唤", b -> BanePages.spawnEntity(fid, net.minecraft.client.gui.screens.Screen.hasShiftDown() ? 5 : 1, b)));
            }
            host.add(new LabelOption("共显示" + shown + "/" + total + "个实体类型"
                    + (shown >= BanePages.SPAWN_PAGE_CAP ? "（本页上限" + BanePages.SPAWN_PAGE_CAP + "）" : "")
                    + "｜ 命名空间 [xxx] = 它来自哪个模组"));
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
        host.add(new LabelOption("§7全返回命中 §f"
                + com.terminalbane.core.AllReturnLedger.summary()));
        host.add(new LabelOption("§7我方全返回 §f"
                + com.terminalbane.core.AllReturn.statusLine()
                + "§8（G/控制器右键=一键全局开/关；H 循环档位；左键=对目标施放/登记；剑不使用）"));
        host.add(new LabelOption("§8全返回的开关与档位切换已统一在「常用」与「底层代码 › 全返回」页；本页只读统计。"));
        // 全返回开关与档位统一在「常用」与「底层代码 › 全返回」页；本页只保留统计与台账。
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
            host.add(new LabelOption(BanePages.shorten("① 待批提议 =" + (prop < 0 ? "?" : prop)
                    + "条（agent 想封但先问你的数量；太多 ⇒ 提议制不实用，该关 proposeOnly）")));
            host.add(new LabelOption(BanePages.shorten("② 已批准 =" + (appr < 0 ? "?" : appr)
                    + "条（批准率 =" + BanePages.rate(appr, prop) + "）；批准过的类下次会自动生效")));
            host.add(new LabelOption(BanePages.shorten("③ 崩溃报告 =" + crash
                    + "份（本局是否崩过决定「稳不稳」；崩溃数一直在涨 ⇒ 该开安全模式排查）")));
        } catch (Throwable ignored) {
        }
}

    public static void buildGatesPage(BaneConfigScreen host) {

        // 【修626-BL】mixin 决策：每个我方 mixin 都有类别，可按类别单独关（**重启生效**）
        try {
            host.add(new CategoryOption("注入点决策（mod 侧 54 个注入点）"));
            host.add(new LabelOption(BanePages.shorten(com.terminalbane.core.MixinPolicy.summary())));
            host.add(new LabelOption(BanePages.shorten(com.terminalbane.core.FreezeDeny.summary())));
            host.add(new CategoryOption("按类别关闭（改了就写入配置，下次启动生效）"));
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
            host.add(new ButtonOption("当前档位：" + BaneConfig.interceptionTierLabel(), "0 观测：攻/防类 mixin 都不动手，只保留观测；1 防御：只保护我方，不主动让对手失效；2 标准：攻+防+观测全开。"
                            + "只改 Mixin 类别，不动剑/世界修复。", "循环切换", b -> {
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
        host.add(new LabelOption("§f" + com.terminalbane.core.EntityIdentityGuard.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ProbeHeartbeat.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.SelfCheckSnap.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.CrossSession.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.SuspectsFile.line()));
        // 【tbred B1】数据面（只读）：底牌 bypass 面 + 伤害类型面
        host.add(new LabelOption("§f" + com.terminalbane.core.DatapackTagSentinel.line()
                + "｜数据面=" + com.terminalbane.core.DatapackTagSentinel.lastSummary()));
        // 【tbred B2】扩展面（只读）：Capability 分级 + 建议点名次数
        host.add(new LabelOption("§f" + com.terminalbane.core.CapabilityAudit.line()
                + "｜建议点名=" + com.terminalbane.core.CapabilityAudit.adviceCount()));
        host.add(new LabelOption("§f" + com.terminalbane.core.Qos.line() + "｜" + com.terminalbane.core.StealthMode.line()));
        host.add(new BooleanOption("QoS 自动降载", "巡检簇总耗时连续超阈（>80ms×3）⇒ 自动降非核心巡检（保命核心集照跑；逃生闸）", () -> BaneConfig.qosAuto, v -> BaneConfig.qosAuto = v));
        host.add(new ButtonOption("一键隐忍（10 分钟）", "短时降低我方探针/写盘/痕迹密度（核心链照跑；开始/结束都留「证据断点」）", "一键隐忍", b -> {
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
        host.add(new CategoryOption("保命措施"));
        host.add(new com.terminalbane.client.ModernOptions.BooleanOption("安全模式（只记录不干预）",
                "【修626-BI · 3】打开后 mod 侧所有主动干预（清包/摘容器/收尾/清屏/语义击杀）只记录不执行；"
                        + "agent 侧同名开关负责字节层（需在档位页或配置里打开）。进不了游戏/排查崩溃时用它。",
                () -> BaneConfig.safeMode, v -> {
            BaneConfig.safeMode = v;
            BaneConfig.save();
        }));
        host.add(new CategoryOption("启动安全模式（连续快启自动兜底）"));
        host.add(new LabelOption("§7闭环：连续快启达到阈值（默认 3 次；每次距上次启动 <90 秒）⇒ agent 自动写安全标记（已有不覆盖），"
                + "本次与之后启动都会进入只观测安全模式（mixin 全跳过 / agent 不装干预 transformer / 运行期只观测）。"
                + "§7恢复：点下面『恢复正常启动』——同时删除安全标记与快启计数，并关闭配置里的 safeMode，随后重启；"
                + "§c只删标记不删计数，90 秒内重启会被旧计数再次写回。"
                + "§8自动安全可用 -Dtb.boot.autoSafe=0 关闭，阈值用 -Dtb.boot.autoSafeCount=N。"));
        host.add(new StatusOption(() -> {
            File marker = tbSafeMarkerFile();
            File count = tbBootFastCountFile();
            int n = tbReadBootFastCount(count);
            int limit = tbBootFastThreshold();
            boolean markerOn = marker != null && marker.isFile();
            return "§7安全标记=" + (markerOn ? "§a在（下次启动生效）" : "§7无")
                    + "§7｜连续快启计数=" + (n < 0 ? "§c?" : ("§b" + n + "§7/" + limit))
                    + "§7｜配置 safeMode=" + (BaneConfig.safeMode ? "§c开" : "§7关")
                    + "§8（计数文件：" + (count == null ? "?" : count.getName()) + "）";
        }));
        host.add(new ButtonOption("下次启动进入安全模式（写安全标记）", "只写安全标记文件（与 SafeMode 同一路径，已有不覆盖），不新增/不改配置字段；下一次启动时 mod mixin、agent、运行期三层一起进入只观测安全模式。"
                        + "§7本局游戏内不会立即切换；要恢复请点下方『恢复正常启动』。", "写安全标记", b -> {
            try {
                File marker = tbSafeMarkerFile();
                boolean ok = tbWriteSafeMarker(marker);
                if (ok) {
                    b.setMessage(Component.literal("§a已写入"));
                    tbSafeChat(host, "§a[TB] 已写安全标记：下次启动进入安全模式（恢复：应急页『恢复正常启动』）");
                } else if (marker != null && marker.isFile()) {
                    b.setMessage(Component.literal("§e已存在"));
                    tbSafeChat(host, "§e[TB] 安全标记已存在（未覆盖）：" + marker.getPath());
                } else {
                    b.setMessage(Component.literal("§c失败"));
                    tbSafeChat(host, "§c[TB] 写安全标记失败（路径不可写？）：" + (marker == null ? "?" : marker.getPath()));
                }
                host.reloadCurrent();
            } catch (Throwable t) {
                SilentWatch.note("BanePagesExtra.uiWriteSafeMarker", t);
                tbSafeChat(host, "§c[TB] 写安全标记异常：" + t.getClass().getSimpleName());
            }
        }));
        host.add(new ButtonOption("恢复正常启动（删安全标记+快启计数）", "同时删除安全标记与快启计数文件，并关闭配置里的 safeMode；随后重启即恢复正常启动。"
                        + "§7仅删标记不删计数会被旧计数再次写回；若手动改过 terminalbane-agent.properties 的 safeMode=true，还需改回 false。", "恢复正常", b -> {
            try {
                File marker = tbSafeMarkerFile();
                File count = tbBootFastCountFile();
                boolean markerDel = marker != null && marker.isFile() && marker.delete();
                boolean countDel = count != null && count.isFile() && count.delete();
                boolean cfgWas = BaneConfig.safeMode;
                boolean cfgSaved = true;
                if (BaneConfig.safeMode) {
                    BaneConfig.safeMode = false;
                    cfgSaved = BaneConfig.save();
                }
                b.setMessage(Component.literal((markerDel || countDel || cfgWas) ? "§a已恢复" : "§7本来就正常"));
                tbSafeChat(host, "§a[TB] 已恢复正常启动：安全标记" + (markerDel ? "已删" : "本就不在")
                        + "，快启计数" + (countDel ? "已删" : "本就不在")
                        + (cfgWas ? ("，配置 safeMode " + (cfgSaved ? "已关" : "写回失败（见日志）")) : "")
                        + "；请重启游戏。");
                host.reloadCurrent();
            } catch (Throwable t) {
                SilentWatch.note("BanePagesExtra.uiRecoverSafe", t);
                tbSafeChat(host, "§c[TB] 恢复失败：" + t.getClass().getSimpleName());
            }
        }));
        host.add(new CategoryOption("诊断"));
        host.add(new ButtonOption("🛡 看最近拦截（记录发聊天栏）", "把 agent 侧最近 8 条拦截/审计事件发到聊天栏（线程 / 文件 / 句柄 / 类定义 / 反侦察等）。", "查看", b -> {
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
        host.add(new ButtonOption("暂停三项拦截（线程池 / 仪器面 / 类定义）", "把三项拦截（poolGuard / instrGuard / defineGuard）写为 false（10 秒内热载），用于确认某模组冲突时快速降噪。"
                        + "§7确认后可在「反制 › 线程文件」页逐项开回；整层只观测请用「下次启动进入安全模式」。", "暂停三项", b -> {
            try {
                AgentBridge.setBool("poolGuard", false);
                AgentBridge.setBool("instrGuard", false);
                AgentBridge.setBool("defineGuard", false);
                b.setMessage(Component.literal("§a已关（3 项）"));
            } catch (Throwable ignored) {
            }
        }));
        host.add(new ButtonOption("恢复三项拦截（开回）", "把 poolGuard / instrGuard / defineGuard 写回 true（10 秒内热载）。", "恢复", b -> {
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
        host.add(new CategoryOption("诊断"));
        host.add(new BooleanOption("移动体检（诊断）",
                "每秒在日志打一行：客户端坐标 / 输入轴 / 是否卡方块 / 当前界面 / 鼠标抓取 / FPS + 服务端坐标与两个守护的拉回计数。"
                        + "用来定位“动不了”卡在哪一层（输入没进来 / 客户端卡住 / 服务端卡住 / 只是卡顿）。",
                () -> BaneConfig.moveDiag, v -> BaneConfig.moveDiag = v));
        host.add(new LabelOption("§8虚空救援在「世界」页；流畅模式在「画面 › 界面」页。"));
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
                return "§7agent 台账：" + com.terminalbane.core.AgentLedger.text()
                        + " §8（即时封印 = 加载期 / 世界就绪重扫在字节形状上封掉的对手类；"
                        + ">0 ⇒ 正在掐对手；封印类/方法级 = 当前生效总量）";
            } catch (Throwable t) {
                return "§7agent 台账：—";
            }
        }));
        host.add(new CategoryOption("防线自检（6 组）"));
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
        host.add(new LabelOption("§7硬拦截 agent：" + AgentBridge.statusText()
                + "§7| 每 30 秒校准 11 个原版关键类；未知 javaagent 会点名。"));
        host.add(new LabelOption("§7本 mod 已去针对化：不含任何「特定 mod」名单 / 特判 / 注入 ——"
                + "防护 = 来源判定（第三方）；剑 = 通用硬实力；接管 = 通用系统开关。"));
    }


    public static void buildRangePage(BaneConfigScreen host) {
        host.add(new CategoryOption("封印半径 · 右键斩杀"));
        host.add(new DoubleSliderOption("封印半径（普通）", "右键斩杀：普通目标扫描半径（默认 16）", () -> BaneConfig.attackRange, v -> BaneConfig.attackRange = v, 8.0D, 64.0D, 1.0D, true));
        host.add(new DoubleSliderOption("封印半径（强敌）", "右键斩杀：强敌（怪物 / 高血生物）狙击半径（默认 64）", () -> BaneConfig.specialRange, v -> BaneConfig.specialRange = v, 16.0D, 128.0D, 1.0D, true));
        host.add(new CategoryOption("清场行为"));
        host.add(new BooleanOption("右键顺手清掉落物", "右键蓄力释放（全维度清除）时，顺便清除半径内的地上掉落物", () -> BaneConfig.rightClickClearItems, v -> BaneConfig.rightClickClearItems = v));
        host.add(new LabelOption("§8经验球开关在「打什么」页；清场开关、可见性与「一键清理」（清除禁生成 / 一念删档）在「清场」页。"));
    }


    public static void buildProposalPage(BaneConfigScreen host) {
        java.util.List<String> lines = BanePages.readList("/data/user/0/com.tungsten.fcl/files/terminalbane/terminalbane-proposals.txt");
        if (lines.isEmpty()) {
            lines = BanePages.readList("/data/data/com.tungsten.fcl/files/terminalbane/terminalbane-proposals.txt");
        }
        final java.util.List<String> linesFinal = java.util.Collections.unmodifiableList(new java.util.ArrayList<String>(lines));
        host.add(new CategoryOption("提议 · agent 想封但先问你（共" + linesFinal.size() + "条）"));
        host.add(new CategoryOption("说明：自动判断条件（指纹/行为/重建链）默认只提议。批准 ⇒ 写入批准名单，agent 10 秒内纳入封印；"
                + "想恢复「自动直接封」就把 agent 的 proposeOnly 设为 false。"));
        int show = Math.min(linesFinal.size(), 12);
        for (int i = 0; i < show; i++) {
            final String ln = linesFinal.get(i);
            String cls = ln.split("\\|")[0];
            host.add(new ButtonOption("批准：" + BanePages.shorten(cls), "把这条加入批准名单（agent 会在 10 秒内开始封印它）。原始记录：" + BanePages.shorten(ln), "批准", b -> {
                boolean ok = BanePages.appendLine("/data/user/0/com.tungsten.fcl/files/terminalbane/terminalbane-approved.txt", cls);
                if (!ok) {
                    ok = BanePages.appendLine("/data/data/com.tungsten.fcl/files/terminalbane/terminalbane-approved.txt", cls);
                }
                b.setMessage(Component.literal(ok ? "§a已批准" : "§c写入失败"));
            }));
        }
        if (linesFinal.size() > show) {
            host.add(new CategoryOption("（只显示前" + show + "条，共" + linesFinal.size() + "条）"));
        }
        host.add(new ButtonOption("全部批准", "把当前所有提议一次写进批准名单（谨慎：这些是启发式判断的结果）", "全部批准", b -> {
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
        host.add(new ButtonOption("清空提议列表", "把提议文件清空（不改动批准名单）", "清空", b -> {
            boolean ok = BanePages.writeText("/data/user/0/com.tungsten.fcl/files/terminalbane/terminalbane-proposals.txt", "");
            if (!ok) {
                ok = BanePages.writeText("/data/data/com.tungsten.fcl/files/terminalbane/terminalbane-proposals.txt", "");
            }
            b.setMessage(Component.literal(ok ? "§a已清空" : "§c写入失败"));
        }));
    }

    // ------------------------------------------------------------------ 【修662】盟友 mod + NBT 获取器

    /**
     * 【修662 · 2026-11-04】**盟友 mod** 页：把"我方不要拦它"的 mod 写进一张名单。
     *
     * <p>为什么单独一页、而不是塞进"高级"里自动枚举：这是一个**名单**键（字符串 CSV），
     * 自动枚举页只列布尔/数值；而且它和"清场/包闸/渲染哑火/来源判定"五条链都相关，
     * 使用者需要看到"写进去以后哪些行为会变"的说明，而不是一个光秃秃的输入框。
     */
    public static void buildAllyPage(BaneConfigScreen host) {
        host.add(new CategoryOption("盟友 mod · 我方不拦它"));
        host.add(new LabelOption("§7把 modid（或包名）写进下面这张表，§f我方就整包放过它§7："
                + "不清它的实体/方块/物品、不拦它的界面与网络包、不给它挂渲染哑火、"
                + "不把它当「第三方调用者」去拦（传送/踢人/方块保护那一整套来源判据都放行）。"));
        host.add(new LabelOption("§8与「演练靶」的区别：靶只放过渲染 / 物品 / 界面（复活 / 守护链照打）；盟友是整包放过。装载器 / 内置库不归本表管（碰了游戏起不来）。"));
        host.add(new StringOption("盟友 mod 名单（逗号分隔；写 modid 或包名都认）", "例：examplemod 或 com.example.examplemod 都会命中它整包。"
                        + "默认空；清空即可恢复拦截。"
                        + "写 terminalbane 会被拒绝（那等于把本 mod 关掉）。改动即时生效。"
                        + "当前值：" + (BaneConfig.allyMods == null || BaneConfig.allyMods.isEmpty()
                        ? "（空）" : BaneConfig.allyMods), () -> BaneConfig.allyMods, v -> {
                    BaneConfig.allyMods = v;
                    BaneConfig.save();   
                }, "例如 examplemod,com.example.friendmod"));
        host.add(new StatusOption(() -> com.terminalbane.core.AllyMods.line()));
        host.add(new ButtonOption("清空盟友名单", "一次性清掉（回到「第三方照旧可打」）", "清空", b -> {
                    BaneConfig.allyMods = "";
                    BaneConfig.save();
                    host.reloadCurrent();
                }));
        host.add(new LabelOption("§7提示：agent 侧另有一个同名键（§fterminalbane-agent.properties§7 的 §fallyMods§7），"
                + "那边管的是字节层（不封印/不剥覆写/不追封）。两张表各管一半，要全放行就两边都写。"
                + "本页只管 mod 侧；agent 侧那半在「高级 › 规则文本」页也能改。"));

        host.add(new CategoryOption("无限 NBT 获取器 · 物品与上限"));
        host.add(new LabelOption("§7物品 §f元设定权柄 · 无限 NBT 获取器§7（创造栏里；也可 §f/give @s terminalbane:nbt_source§7）。"
                + "右键 = 输入界面；潜行右键 = 复制主手（含全部 NBT）；命令行退路 §f/tbk nbt <注册名> [数量] [SNBT]§7。"));
        host.add(new BooleanOption("获取器可用", "关掉后物品仍在，但右键只提示「已被配置关闭」。", () -> BaneConfig.nbtSourceEnabled, v -> BaneConfig.nbtSourceEnabled = v));
        host.add(new DoubleSliderOption("单次堆叠上限", "获取器一次最多给多少个（1~64）。默认 64。", () -> (double) BaneConfig.nbtSourceMaxCount, v -> BaneConfig.nbtSourceMaxCount = (int) Math.max(1, Math.min(64, Math.round(v))), 1.0D, 64.0D, 1.0D, true));
        host.add(new LabelOption("§8SNBT 写法示例：§7{Damage:0,Unbreakable:1b}§8 · §7{display:{Name:'\"测试\"'}}§8 ·"
                + "§7{AttributeModifiers:[{AttributeName:\"minecraft:generic.attack_damage\",Amount:100,Operation:0,"
                + "UUID:[I;1,2,3,4],Slot:\"mainhand\"}]}"));
    }

    /** 【修756】研究台开关：主权封印/tick冻结/归零兽光环/危险物品。 */
    public static void buildResearchPage(BaneConfigScreen host) {
        host.add(new CategoryOption("研究台 · 新增强力内容开关"));
        host.add(new BooleanOption("主权封印", "主权印章/规则否决/因果编辑器/世界规则笔/维度监狱/归零兽光环共用的短时写面否决。关掉 = 这些封印不再生效。", () -> BaneConfig.sovereigntySealEnabled, v -> BaneConfig.sovereigntySealEnabled = v));
        host.add(new BooleanOption("时间暂停（tick 冻结）", "处决控制器的时间暂停模式。关掉 = 不再冻结目标实体 tick；已冻结目标到期自动恢复。", () -> BaneConfig.timeStopEnabled, v -> BaneConfig.timeStopEnabled = v));
        host.add(new BooleanOption("归零兽光环", "归零兽·完全体/守表巨像/世界树苗/归零兽·神的主权光环总开关。关掉 = 光环不再给附近我方实体盖章。", () -> BaneConfig.nullifierAuraEnabled, v -> BaneConfig.nullifierAuraEnabled = v));
        host.add(new BooleanOption("归零兽·完全体可行动", "关掉后生成即退场（保留物品/模式，方便紧急停用）。", () -> BaneConfig.nullifierPrimeEnabled, v -> BaneConfig.nullifierPrimeEnabled = v));
        host.add(new BooleanOption("归零兽·神可行动", "关掉后生成即退场（保留物品/模式，方便紧急停用）。", () -> BaneConfig.nullifierGodEnabled, v -> BaneConfig.nullifierGodEnabled = v));
        host.add(new BooleanOption("危险研究物品", "因果编辑器/灵魂备份/绝对优先权/口袋维度/时间暂停/世界规则笔/剥离诊断的总闸。关掉后这些模式只提示，不执行。", () -> BaneConfig.dangerousResearchEnabled, v -> BaneConfig.dangerousResearchEnabled = v));
        host.add(new CategoryOption("性能诊断 · 卡顿时可逐项关闭"));
        host.add(new BooleanOption("渲染对象守护", "第三方换 gameRenderer/levelRenderer 时反换回。关掉可测是否由反换回造成卡顿，但可能黑屏/不画实体。", () -> BaneConfig.renderObjectGuard, v -> BaneConfig.renderObjectGuard = v));
        host.add(new BooleanOption("自定义网络包闸", "拒收/记录 外部生物模组 等自定义包洪泛。关掉可测包洪泛是否拖慢，但对手的包会进入客户端。", () -> BaneConfig.customPayloadGate, v -> BaneConfig.customPayloadGate = v));
        host.add(new BooleanOption("防线自证播报", "30 秒对账/10 分钟摘要。关掉只减少日志与字符串开销，不停探针；卡顿时可先关它看帧率。", () -> BaneConfig.guardPulseReport, v -> BaneConfig.guardPulseReport = v));
        host.add(new LabelOption("§7这些开关写入 config/terminalbane.properties；改完返回会自动保存。"
                + "§8 §7边界：主权封印只否决短时写面；tick 冻结只停实体 tick，不停世界 tick。"));
    }

    /**
     * 【20261223 · 全局拦截开关页（通用）】
     * 把通用全局拦截能力做成开关。原有全局项默认关（逐项风险自负）；
     * 【20261224 · task-11】通用兜底拦截 5 项（clinitCatch/fmlSink/modelFallback/fieldProtect/loopGuard）默认开。
     */
    public static void buildEchoPage(BaneConfigScreen host) {
        host.add(new LabelOption("§c§l全局拦截开关（通用） §7（原有全局项默认关；通用兜底拦截 5 项默认开；全局项会波及所有其它 mod）"));
        host.add(new LabelOption("§8我方原有防御/清理链不受这些开关关闭影响；它们只决定是否追加通用的“全局处理/全局闸门/完整拦截”。"));
        host.add(new CategoryOption("① 全局掏空（softShell / allReturn / purgeEnemyMethods）"));
        host.add(new BooleanOption("全局软空壳（ALL：所有第三方类方法体→默认返回）", "开=agent allReturnAuto=true + structuralMode=ALL，对已加载的第三方 mod 类立即重转换；"
                        + "保留结构/注册/实体可杀性/物品交互/渲染兼容库等白名单。"
                        + "关=退出 ALL、恢复 V,Z：控制器全局全返回开着时保留全局（不会把控制器开关顺带关掉），否则全关并恢复。"
                        + "§c会大面积瘫痪其它内容 mod，默认关。", () -> BaneConfig.echoSoftShell, v -> {
            com.terminalbane.core.EchoSwitches.setSoftShell(v, "K界面(全局拦截页)");
            host.reloadCurrent();
        }));
        host.add(new LabelOption("§7软空壳档位：§f" + com.terminalbane.client.AgentBridge.get("structuralMode", "?") + "§7｜agent.allReturnAuto=§f" + com.terminalbane.client.AgentBridge.allReturnAuto()));
        host.add(new BooleanOption("全局 Mixin 处理器抹除（handler$/mixin$/foreign$）", "开=agent globalMixinStrip：第三方 Mixin 处理器（含原版宿主 LivingEntity/Entity 等里的 handler）方法体一律封成默认返回；"
                        + "立即扫描并重转换已加载宿主（上限 64 类/轮）。关=重转换恢复。§c会拔掉所有第三方 Mixin 注入，默认关。", () -> BaneConfig.echoGlobalMixinStrip, v -> {
            com.terminalbane.core.EchoSwitches.setGlobalMixinStrip(v, "K界面(全局拦截页)");
            host.reloadCurrent();
        }));
        host.add(new CategoryOption("② 全局事件闸门"));
        host.add(new BooleanOption("全局第三方事件监听清除", "开=每 500ms 摘除 MinecraftForge.EVENT_BUS 上所有非框架/非我方监听（只保留 JDK/MC/Forge/ModLauncher/渲染库/我方/FCL）；"
                        + "§c会连其它内容 mod 的交互事件一起跳过（它们的物品/事件会失效），默认关。", () -> BaneConfig.echoGlobalEventGate, v -> {
            com.terminalbane.core.EchoSwitches.setGlobalEventGate(v, "K界面(全局拦截页)");
            host.reloadCurrent();
        }));
        host.add(new LabelOption("§8我方会话级事件闸门（自愈根包 Tick/Render，250ms，双端）始终生效，不受本开关影响。"));
        host.add(new CategoryOption("③ 全局调用剥除（反射 / Unsafe / 线程 / 字节码 API / 文件 IO / 退出）"));
        host.add(new BooleanOption("全局调用剥除（一键预设）", "开=记录当前值后强制打开 agent 的 reflectGuard/fileGuard/blockThirdPartyUnsafe/threadBlock/threadMark/interceptWhile/exitGuard/autoScope；"
                        + "这些多数默认已是 true，本开关用于一键确认/强化并对新加载类生效。关=恢复开之前保存的值。", () -> BaneConfig.echoGlobalCallStrip, v -> {
            com.terminalbane.core.EchoSwitches.setGlobalCallStrip(v, "K界面(全局拦截页)");
            host.reloadCurrent();
        }));
        host.add(new CategoryOption("④ 处决·全布尔清零（writeBooleanFields 对等）"));
        host.add(new BooleanOption("除名阶段全 boolean 清零", "开=处决链除名阶段把目标类继承链上所有实例 boolean 字段置 false；"
                        + "§c较激进：可能清掉实体内部状态位；默认关。", () -> BaneConfig.scrubEntityBooleans, v -> {
            BaneConfig.scrubEntityBooleans = v;
            try {
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
            host.reloadCurrent();
        }));
        host.add(new CategoryOption("⑤ 坏数据/坏注册兜底（metadata 守卫对等）"));
        host.add(new BooleanOption("datapack 空 key 守卫", "开=DataPackRegistryEvent.NewRegistry 的 dataPackRegistry 收到 null ResourceKey/Codec 时取消该次坏注册（防第三方空 key 把注册表构建拉崩）；默认关。", () -> BaneConfig.echoDatapackNullGuard, v -> {
            BaneConfig.echoDatapackNullGuard = v;
            try {
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
            host.reloadCurrent();
        }));
        host.add(new CategoryOption("⑥ 通用兜底拦截（clinitCatch / fmlSink / modelFallback / fieldProtect / loopGuard）"));
        host.add(new BooleanOption("类初始化异常吞噬（clinitCatch）", "开=agent 把第三方类静态初始化（<clinit>）抛出的异常吞掉并继续加载；"
                        + "关=异常照常抛出。§e默认开；可能让坏类带着半初始化状态继续运行。", () -> BaneConfig.echoClinitCatch, v -> {
            com.terminalbane.core.EchoSwitches.setClinitCatch(v, "K界面(全局拦截页)");
            host.reloadCurrent();
        }));
        host.add(new BooleanOption("FML 构造/事件/方块烘焙异常兜底（fmlSink）", "开=全局吞掉 FML 构造/事件/block-bake 异常并继续；关=异常照常抛。"
                        + "§e默认开；可能掩盖真实报错（排查时建议临时关）。", () -> BaneConfig.echoFmlSink, v -> {
            com.terminalbane.core.EchoSwitches.setFmlSink(v, "K界面(全局拦截页)");
            host.reloadCurrent();
        }));
        host.add(new BooleanOption("模型兜底（modelFallback）", "开=客户端模型层取不到/抛异常时回落空 ModelPart（ModelFallbackSupport，含常见部件名）；"
                        + "关=模型异常照常。§e默认开；可能显示空模型。", () -> BaneConfig.echoModelFallback, v -> {
            com.terminalbane.core.EchoSwitches.setModelFallback(v, "K界面(全局拦截页)");
            host.reloadCurrent();
        }));
        host.add(new BooleanOption("字段保护（EVENT_BUS / removalReason 写入保护）", "开=agent 在第三方类里剥除对 MinecraftForge.EVENT_BUS 与 Entity.removalReason 的 PUTFIELD/PUTSTATIC 写入"
                        + "；关=不剥除。§e默认开。", () -> BaneConfig.echoFieldProtect, v -> {
            com.terminalbane.core.EchoSwitches.setFieldProtect(v, "K界面(全局拦截页)");
            host.reloadCurrent();
        }));
        host.add(new BooleanOption("循环保护（loopGuard：线程栈采样告警）", "开=agent 周期性采样线程栈，对疑似死循环发出告警（杀线程默认关闭，仅告警）；"
                        + "关=不采样告警。§e默认开。", () -> BaneConfig.echoLoopGuard, v -> {
            com.terminalbane.core.EchoSwitches.setLoopGuard(v, "K界面(全局拦截页)");
            host.reloadCurrent();
        }));
        host.add(new LabelOption("§7以上 5 项经 EchoSwitches runtimeOnly 热写 agent 同名 CFG（不写 agent 文件/不触发重载）；"
                + "agent 心跳/脉冲检测到翻转后热重转换 FML/模型/clinit/字段/循环目标。"
                + "§8模型兜底辅助类：com.terminalbane.core.ModelFallbackSupport（仅客户端加载）。"));
        host.add(new CategoryOption("状态 / 一键安全档"));
        host.add(new LabelOption("§7" + com.terminalbane.core.EchoSwitches.line()));
        host.add(new ButtonOption("刷新状态", "重新读取 agent/config 当前值并重建本页", "刷新", b -> {
            com.terminalbane.core.EchoSwitches.applyNow("K界面(刷新)");
            host.reloadCurrent();
        }));
        host.add(new ButtonOption("关闭全部全局拦截开关（恢复安全档）", "把本页全部全局拦截开关关掉：软空壳/Mixin 抹除/全局事件闸门/全局调用剥除/全布尔清零/datapack 守卫 + 完整拦截 5 项"
                        + "（clinitCatch/fmlSink/modelFallback/fieldProtect/loopGuard）；不影响我方原有防御。", "全部关闭", b -> {
            com.terminalbane.core.EchoSwitches.setAll(false, "K界面(全部关闭)");
            host.reloadCurrent();
        }));
        host.add(new ButtonOption("开启全部全局拦截开关（完整全局拦截）", "一键开启本页全部全局拦截开关：全局软空壳 + 全局 Mixin 抹除 + 全局事件闸门 + 全局调用剥除 + 全布尔清零 +"
                        + "datapack 守卫 + 完整拦截 5 项。§c会大面积瘫痪/改写其它内容 mod（含构造/事件/模型/字段/循环），仅在需要通用全局兜底时开启"
                        + "对抗时使用；可随时点“全部关闭”恢复安全档。", "全部开启", b -> {
            com.terminalbane.core.EchoSwitches.setAll(true, "K界面(全部开启)");
            host.reloadCurrent();
        }));
        host.add(new LabelOption("§8仍未移植（平台/架构不适用或未做）：Windows JVMTI/GDI/native daemon 原生层、"
                + "ModLauncher service guard/cleaner、Marker 占 id 顶替、agent-args 审计。详见交接 §23。"));
        host.add(new LabelOption("§8已覆盖映射：shell / allReturn / purgeEnemyMethods ⇒ ①echoSoftShell；"
                + "reflect / unsafe / thread / threadCall / bytecode / file / exit ⇒ ③echoGlobalCallStrip；"
                + "ASMEventHandler 事件闸门 ⇒ ②echoGlobalEventGate；"
                + "clinitCatch / fmlSink / modelFallback / fieldProtect / loopGuard ⇒ ⑥ 5 个开关；"
                + "datapack null-key ⇒ ⑤echoDatapackNullGuard；writeBooleanFields ⇒ ④scrubEntityBooleans。"));
        host.add(new LabelOption("§7所有开关均写入 config/terminalbane.properties；APK 也可通过 /tb/tune 调同名键。"));
    }

    // ------------------------------------------------------------------ 启动安全模式闭环（20261226）
    // 说明：mod 侧禁止新增硬编码根路径字面量（C10 棘轮）；路径一律从 SafeMode.MARKER/属性派生。

    /** 安全标记文件：与 SafeMode 同一路径（可用 -Dtb.safemode.marker 覆盖，测试用）。 */
    private static File tbSafeMarkerFile() {
        try {
            return new File(com.terminalbane.core.SafeMode.markerPath());
        } catch (Throwable t) {
            SilentWatch.note("BanePagesExtra.safeMarkerFile", t);
            return new File(com.terminalbane.core.SafeMode.MARKER);
        }
    }

    /** 快启计数文件：默认在 SafeMode.MARKER 同目录，文件名 terminalbane-bootfast.count（不写死绝对路径）。 */
    private static File tbBootFastCountFile() {
        try {
            String p = System.getProperty("tb.boot.fastCountFile", "");
            if (p != null && p.trim().length() > 0) {
                return new File(p.trim());
            }
            File marker = new File(com.terminalbane.core.SafeMode.MARKER);
            return new File(marker.getParentFile(), "terminalbane-bootfast.count");
        } catch (Throwable t) {
            SilentWatch.note("BanePagesExtra.bootFastCountFile", t);
            return null;
        }
    }

    /** 与 agent BootLedger 同口径的阈值（默认 3，夹 1..50；-Dtb.boot.autoSafeCount / -Dtb.boot.fastThreshold）。 */
    private static int tbBootFastThreshold() {
        String[] keys = {"tb.boot.autoSafeCount", "tb.boot.fastThreshold"};
        for (int i = 0; i < keys.length; i++) {
            try {
                String v = System.getProperty(keys[i]);
                if (v != null && v.trim().length() > 0) {
                    int n = Integer.parseInt(v.trim());
                    return Math.max(1, Math.min(50, n));
                }
            } catch (Throwable t) {
                SilentWatch.note("BanePagesExtra.bootFastThreshold", t);
            }
        }
        return 3;
    }

    private static int tbReadBootFastCount(File f) {
        if (f == null || !f.isFile()) {
            return 0;
        }
        try {
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            try {
                int len = (int) Math.min(32L, raf.length());
                if (len <= 0) {
                    return 0;
                }
                byte[] buf = new byte[len];
                raf.readFully(buf);
                String s = new String(buf, java.nio.charset.StandardCharsets.US_ASCII).trim();
                int nl = s.indexOf('\n');
                if (nl >= 0) {
                    s = s.substring(0, nl).trim();
                }
                return Integer.parseInt(s);
            } finally {
                raf.close();
            }
        } catch (Throwable t) {
            SilentWatch.note("BanePagesExtra.readBootFastCount", t);
            return -1;
        }
    }

    private static boolean tbWriteSafeMarker(File marker) {
        try {
            if (marker == null) {
                return false;
            }
            File parent = marker.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.isDirectory()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            if (marker.exists()) {
                return false; // 已有不覆盖
            }
            if (!marker.createNewFile()) {
                return false; // 并发出现 ⇒ 不覆盖
            }
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
            String text = "TerminalBane 安全模式标记（由游戏内『应急』页写入，下次启动生效）\n"
                    + "时间=" + ts + "\n"
                    + "原因=玩家在配置界面主动要求下次启动进入安全模式\n"
                    + "恢复=游戏内『应急』页点『恢复正常启动』（同时删除本标记与快启计数）；或手动同时删除本文件与同目录 terminalbane-bootfast.count\n"
                    + "关闭自动安全：-Dtb.boot.autoSafe=0；调整阈值：-Dtb.boot.autoSafeCount=N（默认 3）\n";
            OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(marker, false), "UTF-8");
            try {
                w.write(text);
            } finally {
                w.close();
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("BanePagesExtra.writeSafeMarker", t);
            return false;
        }
    }

    private static void tbSafeChat(BaneConfigScreen host, String msg) {
        try {
            net.minecraft.client.Minecraft mc = host == null ? null : host.mc();
            if (mc != null && mc.player != null) {
                mc.player.displayClientMessage(Component.literal(msg), false);
            }
        } catch (Throwable t) {
            SilentWatch.note("BanePagesExtra.safeChat", t);
        }
    }
}
