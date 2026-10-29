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

/** 【第32轮修245 拆巨石】42 个页面构建器（原 BaneConfigScreen.buildXxxPage）；s=宿主 Screen（add/minecraft 能力）。 */
public final class BanePages {
    private BanePages() {
    }
    // ------------------------------------------------------------------ 页 0：攻击

    public static void buildAttackPage(BaneConfigScreen host) {
        // 【修381】页首先给“怎么用 + 参数在哪”：本页每项的**数值参数紧跟在该项开关的下一行**
        //（暴击强度跟「命中暴击表现」、湮灭半径跟「无穷湮灭」、闪电概率/间隔跟「斩杀闪电」）。
        host.add(new LabelOption("§7用法：§f左键 §7= 单体处决（悖论裁定）；§f右键 §7= 范围斩杀（半径在【范围】页）。"
                + "§8本页每项的数值参数都紧跟在该项开关的下一行。"));
        host.add(new CategoryOption("处决与暴击"));
        host.add(new BooleanOption("「悖论裁定」一刀必杀（左键直接处决）", "onLeftClickEntity → 直接处决；面板伤害 1008，普通生物一剑即死",
                () -> BaneConfig.leftClickKill, v -> BaneConfig.leftClickKill = v));
        // 【CR85s · 2026-10-23】左键攻击方式：全链处决 ⇄ 只改血（点一下切换，立即生效）
        host.add(new EnumOption<>("左键攻击方式（点击切换）",
                "全链处决=拆甲→死卡→破壁→真伤→写血→die→移除（现状）；"
                        + "只改血=只写血量（setHealth + 行为指纹血量字段），不 die/不除名/不拆甲 —— "
                        + "用来判断「打不死」是血没写进去，还是血写了但目标死不了",
                () -> BaneConfig.leftClickMode, v -> BaneConfig.leftClickMode = v, BaneConfig.LeftClickMode.class));
        // 【CR85x3】血量读写接管：钉血期间读/写/判活全部走我们的表（默认关，开了才接管）
        host.add(new BooleanOption("血量读写接管（单一真值源）",
                "打开后：被「只改血·钉死」起钉的实体，getHealth/setHealth/heal/isAlive/isDeadOrDying 全部走我们的表；"
                        + "对手自己的自愈/NBT 回写不再能覆盖；关闭则完全走旧路径",
                () -> BaneConfig.healthTakeover, v -> BaneConfig.healthTakeover = v));
        // 【CR88a · A6】多路对账：只读观测（getter / 字段直读 / 同步层三路比数），用来判断"血到底被谁接管了"
        host.add(new BooleanOption("多路对账（只读观测）",
                "对登记过的目标，同时用 getHealth / 反射直读字段 / 同步层三条路径读血量：不一致就记一条【对账】；"
                        + "顺便零成本定位「getter 读的是哪个字段」。对账本身只读；若开【读陷阱定位】，"
                        + "会在字段背离后短暂写试探值并回填（每目标只探一次），不是零写入",
                () -> BaneConfig.fieldReconcile, v -> BaneConfig.fieldReconcile = v));
        // 【CR88b · A5】读陷阱：A6 发现字段背离时，用试探值定位 getter 真正读取的字段（写后必回填）
        host.add(new BooleanOption("读陷阱定位（试探值）",
                "只在【多路对账】发现「getHealth 与所有字段都不一致」时触发：写 cur±1 → 读 getter 看是否跟随 → "
                        + "立即回填原值，用来定位真正的血量字段/同步槽。只探数字字段，跳过时间/坐标类字段；净副作用为零",
                () -> BaneConfig.readTrap, v -> BaneConfig.readTrap = v));
        // 【CR88d】纯观测四条：只记账，不改战斗链
        host.add(new CategoryOption("只读观测（CR88d）"));
        host.add(new BooleanOption("事件取消镜像", "关键事件被 HIGHEST 取消时记一条（不取消、不改事件）",
                () -> BaneConfig.eventCancelAudit, v -> BaneConfig.eventCancelAudit = v));
        host.add(new BooleanOption("datapack tag 哨兵", "启动后扫描 replace:true + bypasses_* 的可疑标签文件",
                () -> BaneConfig.tagSentinel, v -> BaneConfig.tagSentinel = v));
        host.add(new BooleanOption("Capability 审计", "记录实体/物品上挂载的 capability（只读）",
                () -> BaneConfig.capabilityAudit, v -> BaneConfig.capabilityAudit = v));
        host.add(new BooleanOption("引用身份校验", "比对玩家背包列表/同步数据 map 的对象身份（只读）",
                () -> BaneConfig.identityAudit, v -> BaneConfig.identityAudit = v));
        host.add(new BooleanOption("入口探针（B6）", "记录谁在调处决/接管/清场/对账登记（采样，不插字节码）",
                () -> BaneConfig.entryProbe, v -> BaneConfig.entryProbe = v));
        host.add(new BooleanOption("命中暴击表现", "击退 + 音效（粒子在【神剑】页的「暴击粒子」开关）",
                () -> BaneConfig.critEffect, v -> BaneConfig.critEffect = v));
        host.add(new EnumOption<>("暴击强度", "LOW=少量粒子；MID=标准；HIGH=全特效",
                () -> BaneConfig.critStrength, v -> BaneConfig.critStrength = v, BaneConfig.CritStrength.class));
        host.add(new CategoryOption("无穷湮灭（连锁）"));
        host.add(new BooleanOption("无穷湮灭（一刀一片）", "处决一个目标后，自动波及半径内的其他敌人（最多 16 个）",
                () -> BaneConfig.chainKill, v -> BaneConfig.chainKill = v));
        host.add(new DoubleSliderOption("无穷湮灭半径（格）", "无穷湮灭的波及半径",
                () -> BaneConfig.chainRange, v -> BaneConfig.chainRange = v, 1.0D, 16.0D, 0.5D, false));
        host.add(new CategoryOption("斩杀闪电（表现）"));
        host.add(new BooleanOption("斩杀闪电（纯视觉）", "手动处决时，目标位置劈下一道（不引燃、不伤害的）视觉闪电",
                () -> BaneConfig.slayLightning, v -> BaneConfig.slayLightning = v));
        // 【修313】击杀闪电降量（修310 遗留：这两个数值以前只能改配置文件，UI 里没有入口）
        host.add(new DoubleSliderOption("斩杀闪电概率（%）", "每次击杀劈闪电的概率（0=不劈，100=每次都劈；默认 35）",
                () -> (double) BaneConfig.slayLightningPercent,
                v -> BaneConfig.slayLightningPercent = (int) Math.round(v), 0.0D, 100.0D, 5.0D, false));
        host.add(new DoubleSliderOption("斩杀闪电间隔（毫秒）", "全局节流：连杀时最多多久劈一道（0=不限制；默认 1200）",
                () -> (double) BaneConfig.slayLightningMinMs,
                v -> BaneConfig.slayLightningMinMs = (int) Math.round(v), 0.0D, 5000.0D, 100.0D, false));
    }

    // ------------------------------------------------------------------ 页 1：范围

    /**
     * 【修626-R · 2026-10-11】**召唤页**：列出**其他模组**的生物，点一下就地生成。
     *
     * <p>做法：单人存档**直连服务端**（{@code mc.getSingleplayerServer()} ⇒ 玩家所在维度
     * {@code addFreshEntity}）—— 不需要 OP、不需要开作弊；多人/无服务端时退化为发
     * {@code /summon <id> ~ ~ ~} 指令。
     *
     * <p>列表来源：{@code BuiltInRegistries.ENTITY_TYPE} 全量实体类型；默认**只看非原版**
     * （命名空间 != {@code minecraft}）⇒ 一眼就能找到各个模组的生物。上限 {@link #SPAWN_PAGE_CAP} 条。
     * 按住 Shift 点 = 一次 5 只。
     */

    /** 召唤页单页上限（防页面过长卡顿）。 */
    static final int SPAWN_PAGE_CAP = 240;

    /** 【修626-R】就地召唤：单人存档直连服务端；否则发指令。 */
    static void spawnEntity(final net.minecraft.resources.ResourceLocation id, final int count,
                                    final net.minecraft.client.gui.components.Button b) {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            net.minecraft.world.entity.EntityType<?> type =
                    net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.get(id);
            if (type == null) {
                b.setMessage(Component.literal("§c未知实体"));
                return;
            }
            net.minecraft.server.MinecraftServer server = mc.getSingleplayerServer();
            if (server != null) {
                net.minecraft.server.level.ServerLevel lv = server.getLevel(mc.player.level().dimension());
                if (lv == null) {
                    lv = server.overworld();
                }
                // 【接手轮 · 复核 P1】★改到服务端线程★：原来这段在**客户端线程**直接对 ServerLevel
                //   调 type.create(lv) + lv.addFreshEntity(e) —— 与服务端 tick 并发写实体表
                //   （CME/丢实体/崩）。同文件 340-350 的"一念删档"本来就是这么写的（server.execute），
                //   这里是漏改。坐标先在客户端线程取好，避免在服务端线程读 mc.player。
                final net.minecraft.server.level.ServerLevel lvF = lv;
                final net.minecraft.world.entity.EntityType<?> typeF = type;
                final int countF = count;
                final net.minecraft.resources.ResourceLocation idF = id;
                final double px = mc.player.getX();
                final double py = mc.player.getY();
                final double pz = mc.player.getZ();
                final float yRot = mc.player.getYRot();
                server.execute(() -> {
                    int ok = 0;
                    for (int i = 0; i < countF; i++) {
                        net.minecraft.world.entity.Entity e = typeF.create(lvF);
                        if (e == null) {
                            break;
                        }
                        double ang = Math.random() * Math.PI * 2.0D;
                        double r = 1.5D + Math.random() * 1.5D;
                        e.moveTo(px + Math.cos(ang) * r, py, pz + Math.sin(ang) * r, yRot, 0.0F);
                        if (lvF.addFreshEntity(e)) {
                            ok++;
                        }
                    }
                    final int okF = ok;
                    mc.execute(() -> {
                        b.setMessage(Component.literal("§a已召唤 §b" + okF));
                        if (mc.player != null) {
                            mc.player.displayClientMessage(Component.literal(
                                    "§5[元设定权柄] §f召唤 §b" + idF + " §f× §b" + okF), false);
                        }
                    });
                });
            } else {
                mc.player.connection.sendCommand("summon " + id + " ~ ~ ~");
                b.setMessage(Component.literal("§e已发指令"));
                mc.player.displayClientMessage(Component.literal(
                        "§5[元设定权柄] §f已发 /summon " + id + "（多人存档需要 OP/允许作弊）"), false);
            }
        } catch (Throwable t) {
            try {
                b.setMessage(Component.literal("§c召唤失败"));
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 【修626-Y · E4】**战报页**：一页看清"这一局谁动了什么"。
     *
     * <p>数据来自**共享台账**（agent 与 mod 写同一份 {@code FCL/terminalbane-actions.log}）：
     * 上半是**按 tag 计数**（谁动得最多），下半是**最近 25 条**原始记录（含时间戳）。
     * 所有新机制都写台账：{@code prefixSeal}（前缀封印）、{@code stripOverrides}（剥覆写）、
     * {@code netGate}（包闸）、{@code ghostFinish}（半幽灵收尾）、{@code memoryReconcile}（记忆对账）、
     * {@code spillGate}（背包外抛）、{@code threadChurn}（线程收敛）、{@code busSwap}（总线替换）…
     */
    public static void buildBattleReportPage(BaneConfigScreen host) {
        host.add(new CategoryOption("战报 · 这一局谁动了什么（共享记录）"));
        host.add(new ButtonOption("刷新", "重新读一遍台账文件", "刷新",
                b -> {
                    try {
                        host.reloadCurrent();
                    } catch (Throwable ignored) {
                    }
                }));
        try {
            host.add(new LabelOption("按来源计数：" + com.terminalbane.core.ActionLedger.countByTag()));
        } catch (Throwable t) {
            host.add(new LabelOption("计数读取失败：" + t));
        }
        host.add(new CategoryOption("最近 25 条"));
        try {
            java.util.List<String> lines = com.terminalbane.core.ActionLedger.tail(25);
            if (lines == null || lines.isEmpty()) {
                host.add(new LabelOption("（记录还是空的：说明本局还没有触发任何哨兵）"));
            } else {
                for (String ln : lines) {
                    String show = ln == null ? "" : ln;
                    if (show.length() > 150) {
                        show = show.substring(0, 150) + "…";
                    }
                    host.add(new LabelOption(show));
                }
            }
        } catch (Throwable t) {
            host.add(new LabelOption("读取失败：" + t));
        }
        host.add(new LabelOption("记录文件：FCL/terminalbane-actions.log（agent 与 mod 共用同一份）"));
    }

    /**
     * 【修626-Z】**防线体检页**（用户要求：把新防线汇成一页，一屏看全）。
     *
     * <p>上半是 agent 侧（A2 防线自检 = 哪些保护在生效/哪些闸门在推迟；A1 封印对账单 = 点名了但没有封到）；
     * 下半是 mod 侧各条新防线的一行自证：包闸 / 半幽灵 / 记忆对账 / 线程收敛 / 总线替换 / 掉落去重 /
     * 假界面 / 背包外抛。数据都来自各哨兵自己的计数器，**不依赖日志**。
     */
    public static void buildDefenseCheckupPage(BaneConfigScreen host) {
        host.add(new CategoryOption("防线体检 · agent 侧"));
        host.add(new LabelOption(shorten(AgentBridge.agentSummary("defenseSelfCheck", "（agent 未接线：A2 防线自检）"))));
        host.add(new LabelOption(shorten(AgentBridge.agentSummary("sealAuditSummary", "（agent 未接线：A1 封印对账单）"))));
        // 【2026-10-21】静默失败面板：吞掉的异常可计数、可看 Top 点位
        host.add(new LabelOption(shorten(com.terminalbane.core.SilentWatch.summary())));
        host.add(new LabelOption("静默最忙=" + shorten(com.terminalbane.core.SilentWatch.topTag())));
        host.add(new CategoryOption("防线体检 · 包闸与幽灵"));
        host.add(new LabelOption(shorten(com.terminalbane.core.NetGates.line())));
        host.add(new LabelOption(shorten(com.terminalbane.core.GhostGate.line())));
        host.add(new LabelOption(shorten(com.terminalbane.core.MemoryReconcile.line())));
        host.add(new CategoryOption("防线体检 · 线程与总线"));
        host.add(new LabelOption(shorten(com.terminalbane.core.ThreadChurn.line())));
        host.add(new LabelOption("总线替换=" + com.terminalbane.core.BusGuard.BUS_SWAPS.get()
                + "（替换者类名/形态/拉锯见台账 busSwap）"));
        host.add(new CategoryOption("防线体检 · 掉落与界面"));
        host.add(new LabelOption(shorten(com.terminalbane.core.DropDedupe.line())));
        host.add(new LabelOption(shorten(com.terminalbane.core.SpillGate.line())));
        host.add(new LabelOption(shorten(com.terminalbane.client.DeathScreenWatch.summary())));
        host.add(new LabelOption(shorten(com.terminalbane.core.CompanionAnchor.line())));
        host.add(new LabelOption(shorten(com.terminalbane.core.CommandUnblock.line())));
        host.add(new LabelOption(shorten(com.terminalbane.client.ScreenPurge.line())));
        host.add(new LabelOption(shorten(com.terminalbane.core.ItemQuarantine.line())));
        host.add(new LabelOption(shorten(com.terminalbane.core.DeathItemSweep.line())));
        host.add(new LabelOption(shorten(com.terminalbane.core.ContainerSweep.line())));
        host.add(new LabelOption(shorten(com.terminalbane.core.CustomPayloadGate.line())));
        host.add(new ButtonOption("清屏模式（J 键）", "开启后：别的模组弹出来的界面、以及挡在屏幕上的第三方信息条一律消失（原版界面和我们自己的菜单照常）",
                "开/关", b -> {
                    com.terminalbane.client.ScreenPurge.toggle();
                    b.setMessage(net.minecraft.network.chat.Component.literal(
                            com.terminalbane.core.BaneConfig.screenPurge ? "§a已开" : "§c已关"));
                }));
        host.add(new ButtonOption("刷新", "重新读一遍（agent 侧计数为实时值）", "刷新",
                b -> {
                    try {
                        host.reloadCurrent();
                    } catch (Throwable ignored) {
                    }
                }));
    }

    /** 界面上过长的行裁一下，别把版面撑爆。 */
    static String shorten(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 180 ? s.substring(0, 180) + "…" : s;
    }

    // ------------------------------------------------------------------ 页 2：防御

    // ================================================================== 【车45EH ·修598】持剑神躯（参照「全知之刃」ProtectList）
    /**
     * 【车45EH ·修598】持剑神躯页：参照 Source of Annihilation（全知之刃）那份“保护名单”的护体思路，
     * 给「身上带剑的玩家」在 **读取层 / 移除层 / 硬免疫** 三处加固。
     */
    public static void buildWardPage(BaneConfigScreen host) {
        host.add(new LabelOption("§7参照「全知之刃」（Source of Annihilation）的 §fProtectList§7 护体思路："
                + "对带剑的你做 §f读取层 / 移除层 / 硬免疫§7 三处加固。§8原有金身（免伤/免死/回血/清负面）仍由「防御」页管。"));
        host.add(new CategoryOption("持剑神躯 · 读取层 / 移除层"));
        host.add(new BooleanOption("持剑神躯（总开关）",
                "带剑（含背包、10 秒宽限）时启用下面整套“神躯”防护",
                () -> BaneConfig.holderWard, v -> BaneConfig.holderWard = v));
        host.add(new BooleanOption("读取锚定（血量 / 生死判定）",
                "血量读作 ≥1；isAlive=true；isDeadOrDying=false；死亡计时恒 0"
                        + "（治“面板外破防 / 假死 / 读作 0 判死”）",
                () -> BaneConfig.holderWardRead, v -> BaneConfig.holderWardRead = v));
        host.add(new BooleanOption("移除闸（不许被清场 / 踢出世界）",
                "玩家的 setRemoved / setLevelCallback 一律取消（正常死亡 KILLED 仍放行）",
                () -> BaneConfig.holderWardNoRemove, v -> BaneConfig.holderWardNoRemove = v));
        host.add(new BooleanOption("硬免疫（连 /kill 也免疫）",
                "isInvulnerableTo=true（虚空仍可跳、不会死）；格挡 / 碰剑者死等挂钩不受影响",
                () -> BaneConfig.holderWardInvuln, v -> BaneConfig.holderWardInvuln = v));
        host.add(new CategoryOption("神躯 · 自检 / 免死反制 / 档案"));
        
        host.add(new BooleanOption("神躯·免死反制（死亡界面/重生链）",
                "带剑时拦下死亡；死亡界面被接管/假死界面 ⇒ 强关；久濒死 ⇒ 发一次重生请求（逃生阀）",
                () -> BaneConfig.wardDeathGuard, v -> BaneConfig.wardDeathGuard = v));
        host.add(new BooleanOption("档案哨兵（存档层）",
                "玩家关键档案（血/位/物品/经验/维度/剑数）基线＋每分钟比对，异常即台账告警",
                () -> BaneConfig.profileSentinel, v -> BaneConfig.profileSentinel = v));
        host.add(new BooleanOption("傀儡/宠物轻神躯（含剑御傀儡）",
                "读取层＋移除层外扩：剑御傀儡与被驯服宠物不吃「数据/移除」类架空（【修605】默认开）",
                () -> BaneConfig.puppetWard, v -> BaneConfig.puppetWard = v));
        host.add(new BooleanOption("剑御傀儡·哨兵重建",
                "登记剑御傀儡；被全清场/移除后自动重建（最快 1s 内回来；【修609】默认开）",
                () -> BaneConfig.wardenKeeper, v -> BaneConfig.wardenKeeper = v));
    }

    public static void buildDefensePage(BaneConfigScreen host) {
        host.add(new BooleanOption("防御总开关（带剑生效）", "身上带着「元设定权柄」时才触发防御",
                () -> BaneConfig.defenseEnabled, v -> BaneConfig.defenseEnabled = v));
        host.add(new CategoryOption("金身 · 生存"));
        host.add(new BooleanOption("免饥饿", "持剑时饥饿值恒满（不饿、可自然回血）",
                () -> BaneConfig.hungerFree, v -> BaneConfig.hungerFree = v));
        // 【修381】回血速度紧跟它的开关（带剑回血这一组：免饥饿 → 回血速度）；顺带补回缩进
        host.add(new DoubleSliderOption("回血速度 /tick", "带剑时的回血速度（0=不回血）",
                () -> (double) BaneConfig.regenPerTick, v -> BaneConfig.regenPerTick = v.floatValue(),
                0.0D, 2.0D, 0.05D, false));
        host.add(new CategoryOption("反伤 · 免疫"));
        host.add(new BooleanOption("「源初否定」碰剑者死", "金身挡下伤害时，反杀攻击你的生物（非玩家；受友军保护的不杀）",
                () -> BaneConfig.reflectSlay, v -> BaneConfig.reflectSlay = v));
        host.add(new BooleanOption("持续清负面效果", "中毒 / 凋零 / 饥饿 / 反胃 / 缓慢 / 虚弱 / 挖疲 / 失明 / 黑暗",
                () -> BaneConfig.clearEffects, v -> BaneConfig.clearEffects = v));
        host.add(new BooleanOption("免摔 / 免燃 / 免溺水", "fallDistance 归零 + 火灭 + 补氧",
                () -> BaneConfig.fallFireImmune, v -> BaneConfig.fallFireImmune = v));
    }

    // ================================================================== 【车45DK · 修582】哨兵矩阵 / 嫌疑与点名

    /**
     * 【车45DK · 修582（N5）】哨兵矩阵页：把各哨兵/降载的**自证行**汇成一页（只读）。
     * <p>定位：一屏看清「谁在跑、谁在降载」。降载开关在「全开」页（{@code loadShedEnabled}）。
     */
    public static void buildSentinelMatrixPage(BaneConfigScreen host) {
        host.add(new CategoryOption("哨兵矩阵 · 心跳与降载（读自检行）"));
        host.add(new LabelOption("§7一行一哨兵；数值随对局增长。§8「降载中」=堆≥90%时自动跳过重活（LoadShed）。"
                + "§7其余自证行在【矩II】页（【修614】拆页：一页不再塞 26 行、不用滑）。"));
        host.add(new LabelOption("§f" + com.terminalbane.core.LoadShed.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ResourceSentry.summary()));
        host.add(new LabelOption("§f" + com.terminalbane.core.TickSentry.summary()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ClientSentry.summary()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ThirdPartyThreadWatch.summary()));
        host.add(new LabelOption("§f" + com.terminalbane.core.CounterLevel.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ServiceLedger.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.MixinPresence.line()));
        host.add(new LabelOption("§8↓ 反制/取证类哨兵（16 行）在【矩II】页。"));
    }

    /**
     * 【车45EX · 修614】**哨兵矩阵 II**：矩阵页原 26 行（≈572px，手机一屏放不下、要滑）
     * ⇒ 把「反制/取证类哨兵」拆到本页；两页各自都在一屏内。
     */
    public static void buildSentinelMatrix2Page(BaneConfigScreen host) {
        host.add(new CategoryOption("哨兵矩阵 II · 反制 / 取证（读自检行）"));
        host.add(new LabelOption("§7本页与【矩阵】页同源（都是实时自检行），只是拆开显示。"));
        host.add(new LabelOption("§f" + com.terminalbane.core.WipeSentinel.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ChunkIdentityGuard.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.MethodSentinel.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.StaticFieldSentinel.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ChainMatrix.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.SilentDeathWatch.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.NativeProbe.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.TypePurge.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ClientHalf.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ConfigGuard.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.SurfaceSelfProof.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.SyncSlots.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.BossBarGate.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.TracePoint.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.SuspectsFile.line()));
        host.add(new LabelOption("§f" + com.terminalbane.client.ClientDirectGate.line()));
    }

    /**
     * 【车45DK · 修582（P1）】嫌疑与一键点名页：读嫌疑板（agent探针＋写入者取证喂料），
     * 每个有根包的条目给一个「加入点名」按钮——把根包追加到 agent 的 {@code drillTargets}
     * （Mixin 守卫 / 攻击面键的范围都从它推导；agent 10 秒内热重载）。
     * <p>纪律：**不自动下刀**，人按才生效。
     */

    // ------------------------------------------------------------------ 页 · 闸门总览（车45DY · 修591）

    /**
     * 【车45DY · 修591（V3-6）】闸门总览页：把「挡/放/记」三条链的闸门自证行聚成一页
     * （同步槽/血条/直包/收包/出包/取证/反制链/换类/快照/跨局档/嫌疑板）——谁在动、动了多少，一眼清楚。
     */

    // ------------------------------------------------------------------ 页 · 审计规则（修415）

    /**
     * 【修415 · 取长补短】审计规则页（吸收永爱 1.1 {@code RuleConfigManager + RuleConfigurationGUI} 的思路：
     * 把"检测/防护规则"集中成一页可配置清单，而不是散在各页）。
     *
     * <p>每项规则都能**单独关**（=它的 ActionMode 只有"开/关"两种，够用且不会误配）；
     * 末尾一行是**实时战果**（各审计线的命中数），呼应它 GUI 里的规则风险分级展示。
     */
    public static void buildAuditRulesPage(BaneConfigScreen host) {
        // 【修418】按**风险级**展示（吸收永爱 RuleConfigManager 的 RuleConfiguration/RiskLevel 思路）：
        //   总览一行 + 四级各一行 + 4 个最关键的 CRIT 开关（其余规则仍在各自页里可调）
        host.add(new CategoryOption("审计规则 · 按风险分级（对手同款思路）"));
        host.add(new StatusOption(() -> com.terminalbane.core.RuleCatalog.riskSummary()
                + "｜闭环封印=" + com.terminalbane.core.LoopHotArbiter.SILENCED.get()
                + "｜全返回施放=" + com.terminalbane.core.AllReturn.uses()));
        host.add(new LabelOption("CRIT（夺舍/清空核心）："
                + com.terminalbane.core.RuleCatalog.groupLine(com.terminalbane.core.RuleCatalog.CRIT)));
        host.add(new LabelOption("HIGH（某条防线使其失效）："
                + com.terminalbane.core.RuleCatalog.groupLine(com.terminalbane.core.RuleCatalog.HIGH)));
        host.add(new LabelOption("MED（干扰/误报）："
                + com.terminalbane.core.RuleCatalog.groupLine(com.terminalbane.core.RuleCatalog.MED)));
        host.add(new LabelOption("LOW（情报级）："
                + com.terminalbane.core.RuleCatalog.groupLine(com.terminalbane.core.RuleCatalog.LOW)));
        host.add(new CategoryOption("CRIT 开关（先保这几条）"));
        host.add(new BooleanOption("类指针还原 · CRIT/还原",
                "确认是第三方子类换指针 ⇒ 改回原版类（每位置最多 3 次）",
                () -> BaneConfig.klassGuardRestore, v -> BaneConfig.klassGuardRestore = v));
        host.add(new BooleanOption("字节层守护 · CRIT/还原",
                "类加载期比对 jar 原版字节，不一致即还原",
                () -> BaneConfig.bytecodeGuardEnabled, v -> BaneConfig.bytecodeGuardEnabled = v));
        host.add(new BooleanOption("反注入·字节层还原 · CRIT/还原",
                "基准字节码被改写 ⇒ 还原（agent 侧执行）",
                () -> BaneConfig.restoreClasses, v -> BaneConfig.restoreClasses = v));
        host.add(new BooleanOption("实体列表守护 · CRIT/还原",
                "世界的实体管理器 / tick 表字段被换 ⇒ 写回",
                () -> BaneConfig.entityListGuard, v -> BaneConfig.entityListGuard = v));
    }

    // ------------------------------------------------------------------ 页 3：强化

    public static void buildStrengthenPage(BaneConfigScreen host) {
        host.add(new CategoryOption("硬实力强化"));
                        host.add(new CategoryOption("强化"));
                        host.add(new BooleanOption("击杀回满血", "每处决一个目标，立刻回满生命",
                () -> BaneConfig.lifesteal, v -> BaneConfig.lifesteal = v));
        host.add(new CategoryOption("补刀与冷却"));
        
        host.add(new BooleanOption("攻击零冷却（刀刀满蓄力）", "持剑时攻击蓄力始终满格——没有挥砍冷却",
                () -> BaneConfig.zeroCooldown, v -> BaneConfig.zeroCooldown = v));
    }

    // ------------------------------------------------------------------ 页 4：追猎

    public static void buildHuntPage(BaneConfigScreen host) {
        host.add(new CategoryOption("类型追猎"));
        host.add(new BooleanOption("「叙事删除」复活压制（类型追猎）", "被处决过的实体类型：60 秒内在处置点附近（半径内）新出现的个体直接被拦截",
                () -> BaneConfig.typeHunt, v -> BaneConfig.typeHunt = v));
        host.add(new DoubleSliderOption("追猎半径（格）", "类型追猎生效的距离范围",
                () -> BaneConfig.typeHuntRadius, v -> BaneConfig.typeHuntRadius = v, 16.0D, 128.0D, 8.0D, true));
        // 第31轮修33：通用压制 / 反击阶梯（不认名字、不看 mod，只看"是不是我刚处决过的那个实体"）
        host.add(new CategoryOption("压制链（越打越狠）"));
        host.add(new BooleanOption("「永寂宣告」压制到底", "被处决了**却没死透/又被加回来**的实体（按 UUID 认）→ 压制期内持续按阶梯处理：拆无敌→剥正面效果→压血量上限→写血0→die→setRemoved→**全维度**容器深摘→断开骑乘。每被救回 3 次升一级【第31轮修33】",
                () -> BaneConfig.suppressKill, v -> BaneConfig.suppressKill = v));
        host.add(new BooleanOption("「权限凌驾」因果反噬（谁打我我打谁）", "**对我造成过伤害**的实体也进压制名单（同样是那套阶梯）；纯按「它打了我」判定，没有任何名字/名单【第31轮修33】",
                () -> BaneConfig.retaliateLadder, v -> BaneConfig.retaliateLadder = v));
        host.add(new BooleanOption("压制到“真的消失”为止",
                "§7原来的压制期是**固定秒数**（到点放手，对手往往又冒出来）。开了本项：过期**不放手**，"
                        + "只要它还在就每轮续 3 秒；连续 3 秒完全看不到它 = 真消失 → 报“压制成功”并放行。"
                        + "§7兜底：单个目标最多粘 10 分钟（不会永久锁死名单）【第31轮修56】",
                () -> BaneConfig.suppressUntilGone, v -> BaneConfig.suppressUntilGone = v));
        host.add(new BooleanOption("「模因终焉」越打越多就灭它全族",
                "【第32轮修83/84】专治“怎么都杀不死、还越打越多”的类型："
                        + "阶梯爬到 L5、或 60 秒内被清 8 次仍在刷 ⇒ 把该**类型**拉进“类型清场”："
                        + "§7全维度全灭 + 「加入世界」直接拒绝（优先于“不打动物/命名生物”的安全阀）+ 每 tick 清理，"
                        + "5 分钟有效（命中续期）。§7判据仍客观：这个类型是**我们亲手处决过**的。",
                () -> BaneConfig.typeConsecrate, v -> BaneConfig.typeConsecrate = v));
    }

    // ------------------------------------------------------------------ 页 5：神剑

    public static void buildSwordPage(BaneConfigScreen host) {
        host.add(new CategoryOption("神剑强化（耐久 / 光环）"));
        // 【第32轮修83】「满配附魔」搬到新的【附魔】页（那里还有“保留玩家附魔 /附魔光效”）
        host.add(new CategoryOption("耐久与光环"));
        host.add(new BooleanOption("永不磨损", "剑的耐久始终满（每 20 tick 修复）",
                () -> BaneConfig.unbreakableSword, v -> BaneConfig.unbreakableSword = v));
        host.add(new BooleanOption("持剑光环", "持剑时自动获得：力量V / 速度II / 抗性III / 夜视 / 幸运V（无粒子）",
                () -> BaneConfig.buffAura, v -> BaneConfig.buffAura = v));
        // 第31轮修34：只保留暴击粒子（用户要求；夜视"不闪"也在持剑光环里生效）
        host.add(new CategoryOption("粒子表现"));
        host.add(new BooleanOption("暴击粒子", "命中时喷暴击粒子（默认**开**＝你要求的「只保留暴击粒子」）；关掉则命中完全无粒子【第31轮修34】",
                () -> BaneConfig.critParticles, v -> BaneConfig.critParticles = v));
        host.add(new LabelOption("§7以上对「背包 / 手持」中的剑自动生效；关掉即停止维护。"));
    }

    // ------------------------------------------------------------------ 页 25：附魔（第32轮修83）
    /** 【第32轮修83】「剑可以被附魔」：附魔保留 / 满配附魔 / 光效 三项。 */
    public static void buildEnchantPage(BaneConfigScreen host) {
        host.add(new CategoryOption("附魔（剑可以被附魔）"));
        host.add(new CategoryOption("附魔"));
        host.add(new BooleanOption("满配附魔",
                "剑自动补满：锋利/亡灵/节肢/击退/火焰/抢夺/耐久/修补/横扫（10 级、无视上限）。"
                        + "§7关掉它**不会**清掉你自己附的魔（见下一项）【第31轮修5 · 第32轮修83】",
                () -> BaneConfig.swordEnchants, v -> BaneConfig.swordEnchants = v));
        host.add(new BooleanOption("保留玩家附魔",
                "开着：附魔台/铁砧/指令给剑附的魔**照常保留并生效**（默认开）【第32轮修83】。"
                        + "§7关掉＝回到修77 的老行为：满配附魔关闭时，把剑上的附魔一并清掉。",
                () -> BaneConfig.swordKeepEnchants, v -> BaneConfig.swordKeepEnchants = v));
        host.add(new CategoryOption("光效"));
        host.add(new BooleanOption("附魔光效（会挡星空）",
                "原版的附魔紫光（glint）。§7默认**关**——那道紫光会盖在剑身星空上、把星空挡住。"
                        + "§7附魔本身一直生效，这一项只管“显不显示光效”【第32轮修83】",
                () -> BaneConfig.swordGlint, v -> BaneConfig.swordGlint = v));
        host.add(new LabelOption("§7附魔台 / 铁砧 / 指令附魔都可以，附魔不会掉（除非关掉「保留玩家附魔」）。"));
    }

    // ------------------------------------------------------------------ 页 26：全返回（第32轮修92）
    /** 【第32轮修92】「全返回」开关：agent 侧结构全返回 + 热重载触发（剑的控制台里直接开）。 */
    public static void buildAllReturnPage(BaneConfigScreen host) {
        host.add(new CategoryOption("全返回（agent · 结构判断条件 · 热重载）"));
        host.add(new CategoryOption("开关（默认关）"));
        host.add(new BooleanOption("结构全返回（默认关）",
                "【修91】命中「目标」类里的 **void / boolean** 方法 → **恒返回默认值**"
                        + "（跳过 init/register/creative/spawn/loot/config 关键词方法）。"
                        + "§7改完 **10 秒内** agent 自动热重载（对之后新加载的类生效；已加载的类需重启）【修91/修92】",
                () -> AgentBridge.allReturnStructural(), v -> AgentBridge.setAllReturnStructural(v)));
        host.add(new LabelOption("§7目标（类名子串，逗号分隔）：§f"
                + (AgentBridge.structuralTargets().isEmpty() ? "（空 = 不打任何类）" : AgentBridge.structuralTargets())
                + "\n§7写法：改 §f" + AgentBridge.CFG_PATH + "§7 的 §fstructuralTargets=§7（填类名子串，逗号分隔）。"));
        host.add(new ButtonOption("立即触发 agent 重载", "把 agent 配置的 mtime 刷新一下 → agent 的 10 秒轮询会立刻重载配置。",
                "立即重载", b -> AgentBridge.touchReload()));
        host.add(new LabelOption("§7" + AgentBridge.statusText()));
    }

    // ------------------------------------------------------------------ 页 27：手段（第32轮修95）
    /** 【第32轮修95】把「之前的手段」收进一页：顽固清扫 / agent 自保护 / 命令哑火 / 屏幕白闪抑制。 */
    public static void buildMeansPage(BaneConfigScreen host) {
        host.add(new CategoryOption("手段 · 已落地的对抗手段"));
        host.add(new CategoryOption("攻击侧 · 拆甲（读取层）"));
        host.add(new BooleanOption("拆甲窗口（读取层）",
                "处决链开一个 6~8 秒窗口：窗口内目标的 isInvulnerableTo→false、isDeadOrDying→false"
                        + "（治“打不动 / 假死免疫”）；打完照旧走压制与语义击杀（两段式）",
                () -> BaneConfig.armorBreak, v -> BaneConfig.armorBreak = v));
        host.add(new CategoryOption("底层否决"));
        host.add(new BooleanOption("「底层否决」顽固三连扫（值/旗标/集合）",
                "【第32轮修90】学 ArcaneVortex 的“组合拳”：被处决 / 被连坐的目标 ——"
                        + "①把“数值等于旧血量”的字段改写 0；②它自己类的 boolean 旗标全置 false；"
                        + "③把它从自己类的静态存活名单里摘掉。"
                        + "§7只扫 mod 自己的类层级（不动原版字段），玩家永远跳过。",
                () -> BaneConfig.stubbornScrub, v -> BaneConfig.stubbornScrub = v));
        host.add(new CategoryOption("agent 面"));
        host.add(new BooleanOption("agent 自保护（防别人改我们的防线）",
                "【第32轮修88】任何第三方对 §bcom.terminalbane.*§7 的重定义 / 重转换一律拒绝（agent 级）——"
                        + "§7对手想用同样的 agent / 字节码手段反手改我们时，改不动。",
                () -> AgentBridge.getBool("protectSelf", true), v -> AgentBridge.setBool("protectSelf", v)));
        host.add(new CategoryOption("事件面"));
        host.add(new BooleanOption("命令使其失效（第三方取消命令 → 使其失效）",
                "【第32轮修89】把**任何人**对 §bCommandEvent.setCanceled§7 的调用在字节码层哑火 —— /say 等命令不再被第三方吞掉。"
                        + "§7配合 mod 侧「命令解锁」双保险；对本局已加载的类需重启才生效。",
                () -> AgentBridge.getBool("blockCommandCancel", true), v -> AgentBridge.setBool("blockCommandCancel", v)));
        host.add(new BooleanOption("屏幕白闪抑制（全屏白覆盖 → 使其失效）",
                "【第32轮修95】有对手会把整个屏幕刷成白色（全屏白覆盖，糊脸）。开着：把**任何 ScreenFlash 类**的"
                        + " §bsetScreenFlash§7 调用在字节码层哑火 ⇒ 白闪直接不再出现。"
                        + "§7判据 = 类名 / 方法名模式（不点名任何 mod）；对新加载的类生效（建议重启一次）。",
                () -> AgentBridge.getBool("screenFlashGuard", true), v -> AgentBridge.setBool("screenFlashGuard", v)));
        host.add(new LabelOption("§7后三项走 agent（terminalbane-agent.properties），改完 10 秒内热重载；"
                + "§7若“已加载的类”不受影响，重启一次游戏即全部生效。"));
    }

    // ------------------------------------------------------------------ 页 28：剑技（第32轮修101）
    /** 【第32轮修101】学「永爱之刃2.2」的加强剑手段：底层重定义 / 自我本源 / 因果断绝。 */
    public static void buildSwordTechPage(BaneConfigScreen host) { // 【修278】剑典 = 原剑技 I~III 合并（锁定目标/信息归寂已删）
        host.add(new CategoryOption("剑典 · 概念武装全录"));
        host.add(new CategoryOption("① 底层与本源"));
        host.add(new BooleanOption("剑·底层重定义（∞速度 + 一切方块掉落）",
                "【第32轮修101】学它家「剑 = 万能工具」：拿剑挖任何方块都是瞬破、且都掉（石头/矿也能挖下来）。"
                        + "§7关掉恢复原版剑的手感（只有蜘蛛网/植物之类能挖）。",
                () -> BaneConfig.swordOmniTool, v -> BaneConfig.swordOmniTool = v));
        host.add(new BooleanOption("剑·自我本源（掉出去的剑不会没）",
                "【第32轮修101】学它家「物品永存」：剑不小心丢出去 —— 爆不掉、烧不掉、仙人掌扎不掉；"
                        + "且右键清场时不会把自己的剑清掉。§7（「掉落物永生」在【世界】页，管的是不随时间消失。）",
                () -> BaneConfig.swordDropGuard, v -> BaneConfig.swordDropGuard = v));
        host.add(new CategoryOption("② 因果与掉落"));
        host.add(new BooleanOption("剑·因果断绝（射来的箭弹回去）",
                "【第32轮修101】学它家「ArrowReflector」：持剑时把 10 格内射来的箭/雪球/药水原路弹回，"
                        + "且弹回去的算你的伤害。",
                () -> BaneConfig.swordArrowReflect, v -> BaneConfig.swordArrowReflect = v));
        host.add(new BooleanOption("「虚妄成真」处决必掉（死了不掉？我来催）",
                "【第32轮修102】学它家 forceDropLoot：处决「写 0 血仍读回 > 0」的架空目标时，"
                        + "§7手动补跑一遍掉落表 + 经验（专治「被打死却不掉东西」；正常死亡的目标不会多掉）。",
                () -> BaneConfig.swordForceDrop, v -> BaneConfig.swordForceDrop = v));
        host.add(new LabelOption("§7剑典 = 全部概念武装总览；时序系在【时序】页。来源：永爱之刃2.2 / 超现实幻想。"));
    }

    // 【修278】剑技II 已删（锁定目标=纯辅助下线；处决必掉 → 剑典）

    // 【修278】剑技III 已删（信息归寂=纯便利下线）

    // ------------------------------------------------------------------ 页 31：底层（第32轮修105）
    /** 【第32轮修105】学「超现实幻想」的对抗/底层：幽灵渲染隐藏 / 封锁第三方 Unsafe / 封印急救。 */
    public static void buildLowLevelPage(BaneConfigScreen host) {
        host.add(new CategoryOption("底层 · 学「超现实幻想」的对抗/底层手段"));
        host.add(new CategoryOption("幽灵渲染"));
        host.add(new BooleanOption("幽灵渲染隐藏（残留/重加的模型不再画）",
                "【第32轮修105】学它家「RenderHideHandler」：被处决过的目标名字若还在客户端渲染（残影 / 被重加），"
                        + "§7直接取消它的实体渲染 + 名牌（判据 = 我们登记过的幽灵名）。",
                () -> BaneConfig.ghostRenderHide, v -> BaneConfig.ghostRenderHide = v));
        host.add(new ButtonOption("⚡ 立即触发 agent 重载",
                "细节：（应用封印改动）｜把 terminalbane-agent.properties 的 sealTargets（「类#方法」）改动立刻生效：封印 / 撤销当场重写已加载类（「封印急救」，学「超现实幻想」的「运行时可断」）。",
                "立即重载", b -> {
            AgentBridge.touchReload();
            b.setMessage(Component.literal("§a已请求 agent 重载（看 agent 日志）"));
        }));
        host.add(new CategoryOption("实验（默认关）"));
        host.add(new BooleanOption("封锁第三方 Unsafe（实验，默认关）",
                "【第32轮修105】学它家「AntiUNSAFE」：把**第三方类**里拿到 Unsafe 的两个门（getUnsafe() 调用 / theUnsafe 字段读取）哑火。"
                        + "§c默认关：有的 mod 正当使用 Unsafe，开启后可能让它崩（对之后加载的第三方类生效）。",
                () -> AgentBridge.getBool("blockThirdPartyUnsafe", false),
                v -> AgentBridge.setBool("blockThirdPartyUnsafe", v)));
        host.add(new LabelOption("§7用法：编辑 properties 的 sealTargets=com/xxx/Foo#bar → 保存/重载 → 10秒内 agent 日志出现「封印急救：…」；删除条目 = 当场恢复。"));
    }

    // 【修278】剑技IV 空壳页已删（277 删命中碎片/守卫光球后）

    // ------------------------------------------------------------------ 页 34：剑技V（第32轮修114）
    /** 【第32轮修114】新页：剑技V —— 蓄力时序删去斩（按住右键 = 举剑 + 时序删去；松开 = 发动）。 */

    // ------------------------------------------------------------------ 页 34：攻防（第32轮修148；第32轮修159 拆分）
    /** 【第32轮修148/159】学「永爱之刃2.6」的模组攻防手段：死循环 / 反射链 / attach / 原版类审计 / 实体表放行。（进阶 5 开关见【容器】页） */
    public static void buildGuardTechPage(BaneConfigScreen host) {
        host.add(new CategoryOption("循环 · 死循环拦截 / 反射调用 / attach（学「永爱之刃2.6」）"));
        host.add(new CategoryOption("循环 / 反射调用 / attach"));
        host.add(new BooleanOption("「逻辑坍缩」死循环拦截（无出口回环→打破）",
                "【第32轮修148】学它家 InfiniteLoopInterceptor（等长版）：对「来自 mods 目录的第三方类」扫描出"
                        + "“无任何出口”的死循环 → 就地等长改写（GOTO→返回默认值 / 条件跳转→直行），"
                        + "恶意死循环再也卡不住游戏。§7不改原版 / 框架 / 我们的类；加载期生效（对新加载的类）。",
                () -> AgentBridge.getBool("interceptWhile", true), v -> AgentBridge.setBool("interceptWhile", v)));
        host.add(new BooleanOption("「观测否决」拦截反射调用",
                "细节：（forName/theUnsafe→使其失效）｜【第32轮修148/149】学它家 ClassProtected 规则库（等长版）：对第三方类里的"
                        + "“Class.forName(\"java.lang.Runtime\"/\"sun.misc.Unsafe\"/\"…VirtualMachine\")”入口、"
                        + "“getDeclaredField(\"theUnsafe\")”链、以及“\"halt\"/\"loadAgent\" 字符串 + getMethod + invoke”反射链，"
                        + "把关键调用点就地哑火（返回 null）—— 反射 exit / halt / Unsafe / attach 攻击链直接断掉。"
                        + "§7只打“精确到字面量”的危险名；不碰正常反射。",
                () -> AgentBridge.getBool("reflectGuard", true), v -> AgentBridge.setBool("reflectGuard", v)));
        host.add(new BooleanOption("attach 链拦截",
                "细节：（JavaAgent 附加 / 装 agent → 使其失效）｜【第32轮修149】学它家 JavaAgent Attach 防护：对第三方类里对"
                        + "“com.sun.tools.attach.VirtualMachine.attach / loadAgent / loadAgentLibrary / loadAgentPath”的"
                        + "直接调用 → 调用点哑火（对方没法往 JVM 里附加 / 装 agent）。§7纯 JDK 类名判据，无 mod 名单；随 agent 生效。",
                () -> AgentBridge.getBool("attachGuard", true), v -> AgentBridge.setBool("attachGuard", v)));
        host.add(new CategoryOption("原版类与实体表"));
        host.add(new BooleanOption("原版类审计（net.minecraft.* 引用非框架类 → 记日志）",
                "【第32轮修150】学它家 ReplaceClass 的检测面：原版类（net.minecraft.*）加载时，"
                        + "若常量表里出现“非框架类”引用（= 被第三方改写 / 注入 / 整体替换的强迹象）→ 记一条日志"
                        + "（审计 / 情报；不改字节）。§7默认开，可关。",
                () -> AgentBridge.getBool("vanillaRefAudit", true), v -> AgentBridge.setBool("vanillaRefAudit", v)));
        host.add(new BooleanOption("实体表保护·允许通过",
                "细节：（canRemoveEntity → 恒真）｜【第32轮修151】挖到它家“实体表保护”的核心：Protected 容器用 canRemoveEntity(Object) 挡住对实体表的“移除”。"
                        + "开着：第三方类里对 canRemoveEntity(Object) 的调用 → 哑火且恒真（= 它的保护判定失效，实体可正常移除）。"
                        + "§7纯签名判据（方法名+描述符），无 mod 名单；随 agent 生效。",
                () -> AgentBridge.getBool("entityGuardBypass", true), v -> AgentBridge.setBool("entityGuardBypass", v)));
    }
    // ------------------------------------------------------------------ 页 36：攻防II（第32轮修159 拆分）
    /** 【第32轮修159】攻防 II·进阶：容器绕过 / 隐藏类 / 记账 / 还原器封印（每页≤6行排版律拆分）。 */
    public static void buildGuardTech2Page(BaneConfigScreen host) {
        host.add(new CategoryOption("容器 · 阻断 / 隐藏类 / 记账 / 还原器封印"));
        host.add(new CategoryOption("容器与隐藏类"));
        host.add(new BooleanOption("容器阻断自动使其失效",
                "细节：（继承容器 → 使其失效其阻断判断）｜【第31轮修46】把“继承 JDK / fastutil 容器的第三方类”里、它自己的阻断判断（返回 boolean 的自调用）自动哑火 ——"
                        + "§7结构性判据，无 mod 名单；随 agent 生效（已加载类需重启）。",
                () -> AgentBridge.getBool("autoWrapGuard", true), v -> AgentBridge.setBool("autoWrapGuard", v)));
        host.add(new BooleanOption("隐藏类/引导域审计",
                "细节：（defineHiddenClass / bootstrap 域 → 记日志）｜【第32轮修152】学它家 HiddenClassTransformer 的“隐藏类管道”检测面："
                        + "① 第三方类创建隐藏类（defineHiddenClass）② 无名字节（隐藏类）嗅探成功 ③ bootstrap 域出现非框架类"
                        + "→ 各记一条日志（审计 / 情报；不改字节）。§7默认开，可关；随 agent 生效。",
                () -> AgentBridge.getBool("hiddenAudit", true), v -> AgentBridge.setBool("hiddenAudit", v)));
        host.add(new CategoryOption("账本与写守卫"));
        host.add(new BooleanOption("攻击者账本（谁攻击了你 → 记账）",
                "【第32轮修154】学 diexv 的“攻击者记账”：任何实体 / 玩家攻击你时记一条（类型 + 名字 + 次数）；"
                        + "“刷新体检”第 5 行可见。§7情报向；不改变战斗逻辑。",
                () -> BaneConfig.attackerLedger, v -> BaneConfig.attackerLedger = v));
        host.add(new BooleanOption("玩家数据写守卫",
                "细节：（第三方写玩家同步数据 → 取消）｜【第32轮修154】学 diexv“血量劫持”的反面：第三方类写“我方玩家的同步数据（SynchedEntityData）”"
                        + "→ 取消 + 记账；原版 / Forge / 我们自己不受影响。§7随代码对抗总开关。",
                () -> BaneConfig.dataWriteGuard, v -> BaneConfig.dataWriteGuard = v));
        host.add(new BooleanOption("HMB 对手攻击兼容",
                "只放行 §ecom.hnhn.hmb.* §7写玩家血量（HMB 剑用 setHealth 做攻击/回血）；其余第三方仍由数据写守卫拦截",
                () -> BaneConfig.hmbAttackCompat, v -> BaneConfig.hmbAttackCompat = v));
        host.add(new BooleanOption("永爱还原器封印",
                "细节：（restore 链 → 恒空）｜【第32轮修159】反制它的“类还原”：永爱在加载完成 / 命令里会用 类字节还原器 + WzzNative"
                        + "（仪器接口.redefineClass）把被改的类还原回去。开着：把它的还原入口方法体封成恒返回"
                        + " —— 它的类还原链 = 空转；§7 随 agent 生效（已加载类需重启）。",
                () -> AgentBridge.getBool("restorerSeal", true), v -> AgentBridge.setBool("restorerSeal", v)));
    }
    // ------------------------------------------------------------------ 页 37：攻防III（第32轮修167/168）
    /** 【第32轮修167/168】攻防 III：线程池守卫 / 文件护卫 / 仪器面封锁（agent 侧新防护的界面开关）。 */
    public static void buildGuardTech3Page(BaneConfigScreen host) {
        host.add(new CategoryOption("IO面 · 线程池 / 文件 / 仪器面"));
        host.add(new CategoryOption("IO 面封锁"));
        host.add(new BooleanOption("线程池守卫（Executors.new* / ForkJoinPool 提交 → 使其失效）",
                "【第32轮修167】防对手借“线程池”绕过线程拦截：第三方类里对 Executors.new* 工厂、"
                        + "ForkJoinPool.execute/submit/invoke 的调用 → 调用点哑火。§7默认开；伤到正常 mod 可关。",
                () -> AgentBridge.getBool("poolGuard", true), v -> AgentBridge.setBool("poolGuard", v)));
        host.add(new BooleanOption("文件护卫（删/移我方文件 → 拦）",
                "【第32轮修166】第三方类通过 Files.delete/deleteIfExists/move 删除或移动"
                        + "“terminalbane / tb_*”相关文件 → 直接拦下（其余文件照常，只审计）。§7默认开。",
                () -> AgentBridge.getBool("fileGuard", true), v -> AgentBridge.setBool("fileGuard", v)));
        host.add(new BooleanOption("「规则剥离」仪器面封锁（仪器接口→使其失效）",
                "【第32轮修168】第三方类对 仪器接口 的 addTransformer/removeTransformer/"
                        + "retransformClasses/redefineClasses/redefineModule/setNativeMethodPrefix 调用 → 调用点哑火；"
                        + "§7默认开（对方再想拆我们的变压器 / 动类定义 / 开模块都够不着）。",
                () -> AgentBridge.getBool("instrGuard", true), v -> AgentBridge.setBool("instrGuard", v)));
        host.add(new CategoryOption("自我基线与类定义"));
        host.add(new BooleanOption("自我基线（我方类被加载期改写 → 还原原版字节）",
                "【第32轮修169】对手若在“类加载期”改写我方 core 类（掏空守卫等）→ 加载时直接比对 jar 原版字节，"
                        + "不一致就当场还原（带 事件总线订阅注解 的类自动放行给 Forge）。§7默认开。",
                () -> AgentBridge.getBool("selfBaseline", true), v -> AgentBridge.setBool("selfBaseline", v)));
        host.add(new BooleanOption("「脚本抹除」类定义封锁",
                "细节：（defineClass 全形态→拦）｜【第32轮修170】第三方类想“运行时造类”（ClassLoader.defineClass 各形态）→ 一律拦下（返回 null + 日志）；"
                        + "§7默认开；伤到正常 mod 可关。",
                () -> AgentBridge.getBool("defineGuard", true), v -> AgentBridge.setBool("defineGuard", v)));
    }
    // ------------------------------------------------------------------ 页 38：视觉II（第32轮修171）
    /** 【CR85c】视觉 II：2D 寰宇模型固定 / 蓄力举剑 / 被击弹刀。 */
    public static void buildVisual2Page(BaneConfigScreen host) {
        host.add(new CategoryOption("视觉II · 2D 模型与姿态"));
        host.add(new CategoryOption("模型与姿态"));
        host.add(new LabelOption("§7剑模型：§f2D 手持 + 寰宇同款 cosmic mask（3D OBJ 已停用）"));
        host.add(new BooleanOption("蓄力举剑（按住右键把剑举到面前）",
                "【第32轮修115/171/183】开 = 按住右键时出现“防砍 / 格挡”举剑姿态；"
                        + "关 = 无姿态（§7格挡机制本身保留§7：仍会挡下伤害、停住攻击者）。当前默认：开。",
                () -> BaneConfig.swordBlockAnim, v -> BaneConfig.swordBlockAnim = v));
                host.add(new CategoryOption("性能"));
                host.add(new BooleanOption("着色器懒加载（省显存）",
                "§7只注册当前配置用得上的 shader；关=全量注册【修247】",
                () -> BaneConfig.shaderLazyLoad, v -> BaneConfig.shaderLazyLoad = v));
    }
    // ------------------------------------------------------------------ 页 41：攻防V（第32轮修217）
    /** 【第32轮修217】攻防 V · 反侦察 / 隐忍（攻防推演 ③ 的补法）。 */
    public static void buildGuardTech5Page(BaneConfigScreen host) {
        host.add(new CategoryOption("侦察 · 反侦察 / 隐忍"));
        host.add(new CategoryOption("反侦察与隐忍"));
        host.add(new BooleanOption("空转期巡查（隐忍型：不冒头也盯着）",
                "【第32轮修217】攻防推演第 ③ 条口子：对手先探测我们在不在，确认后**转入隐身**（不复活、不生成、不表现）"
                        + "—— 而我们的判据全靠“行为”，它不冒头我们就无从判定。"
                        + "开着：只要隔离名单里还有在案目标，就每 5 秒做一次低强度巡查（只遍历实体表、只比对类型/UUID）："
                        + "仍见冒头 → 记“它在反复试探”；连续静默 ≈60 秒 → 记“已静默 N 轮”（这条本身就是情报：它在潜伏，不是我们漏了）。§7只读无副作用。",
                () -> BaneConfig.idlePatrol, v -> BaneConfig.idlePatrol = v));
        host.add(new BooleanOption("引用面清尾（ThreadLocal 里的目标引用 → 清掉）",
                "【第32轮修218】攻防推演第 ④ 条口子：对手把目标引用藏在我们反射扫静态字段够不到的地方" + "（最典型 ThreadLocal<Entity>，引用在 Thread.threadLocals 的 Map 里）——我们清完静态表，它靠这个引用把目标重建回来。开着：清场时顺带扫全部线程的 ThreadLocal，凡指向目标（或装着目标的集合/Map）的条目 → 从 ThreadLocalMap 移除。§7反射实现、有上限、异常吞掉。",
                () -> BaneConfig.refSweep, v -> BaneConfig.refSweep = v));
        host.add(new CategoryOption("资源与原生层"));
        host.add(new BooleanOption("资源哨兵（tick 超时 → 自动降级重手段）",
                "【第32轮修218】攻防推演第 ④ 条口子（资源战）：它不需要打赢我们的判定，只要让我们的判定跑不完（tick 重活 / 无界线程 / OOM）⇒ 同船沉没。开着：按 tick 间隔做粗体检，连续 3 次 ≥2 秒 ⇒ 自动把重手段推后 10 秒（保命优先于清场），并记线程数与堆占用。",
                () -> BaneConfig.resourceSentry, v -> BaneConfig.resourceSentry = v));
        host.add(new BooleanOption("原生层拦截（可写目录的 .so → 进不来）",
                "【第32轮修219】把原生层从“只审计”升级为“可拦”：①进不来的路 —— 第三方类的 System.load(绝对路径)"
                        + "被 agent 重定向到 HookBridge.tbLoad，路径落在可写目录（/sdcard、/storage、/mnt、/data/local/tmp、/tmp、/var/tmp）"
                        + "且不是宿主私有目录（FCL/Operit/app_runtime）⇒ 直接拒绝；Runtime.load0 / ClassLoader.findNative / JNA load/loadLibrary/getInstance → 调用点哑火。"
                        + "②已经进来的 —— 审计“可写目录 / (deleted)”的已加载 .so → 不信任名单 + 日志（无法卸载，只能定性）。§7纯路径判据，无 mod 名单。",
                () -> BaneConfig.nativeDeny, v -> BaneConfig.nativeDeny = v));
        host.add(new BooleanOption("反探测记账（第三方类含我方标识 → 记来源）",
                "【第32轮修217】把修173 的检测面**扩到我方所有标识串**：com/terminalbane、terminalbane-agent、"
                        + "terminalbane-lifesources / -quarantine / -agent-stats、tb_game_ready、TerminalBane —— "
                        + "第三方类常量池里一旦出现这些，就记一条（带来源类）。**探测这件事本身会留下痕迹。**§7随 agent 生效。",
                () -> AgentBridge.getBool("antiProbe", true), v -> AgentBridge.setBool("antiProbe", v)));
    }
    // ------------------------------------------------------------------ 页 40：攻防IV（第32轮修214）
    /** 【第32轮修214】攻防 IV · 跨会话口子：存档哨兵 / 隔离落盘 / 放行前复核（攻防推演 ① 的补法）。 */
    public static void buildGuardTech4Page(BaneConfigScreen host) {
        host.add(new CategoryOption("存档 · 跨会话口子：存档哨兵 / 观察窗"));
        host.add(new CategoryOption("存档面"));
        host.add(new BooleanOption("「世界注销」存档哨兵",
                "细节：（存档数据 重生→当场丢掉）｜【第32轮修214】攻防推演第 ① 条口子：对手不打内存战，改把自己写进区块 NBT / 结构 / 刷怪笼，"
                        + "等区块重载 / 退出重进时由反序列化重建（新 UUID、新对象 ⇒ 我们内存态名单一条都不认）。"
                        + "开着：在“NBT → 实体”的唯一出口（EntityType.loadEntityRecursive）拦一道，"
                        + "命中在案的实体当场不返回 —— 连“注册进它自家复活表”的机会都没有。§7纯结构判据，无 mod 名单。",
                () -> BaneConfig.storeSentinel, v -> BaneConfig.storeSentinel = v));
        host.add(new BooleanOption("隔离期落盘（重启 / 崩后不清空隔离期）",
                "【第32轮修214】隔离（修200）与类型清场（修83）的状态写盘，启动时回灌进既有闸门："
                        + "对手那条“崩你一下 / 让你重开就逃出隔离”的路径被掐掉。"
                        + "档案文件：/storage/emulated/0/FCL/terminalbane-quarantine.dat。",
                () -> BaneConfig.storePersist, v -> BaneConfig.storePersist = v));
        host.add(new BooleanOption("承载物保活源定位",
                "细节：（物品 tick / capability / 调度器）｜【第32轮修216】攻防推演第 ② 条口子：保活源不在实体上 —— 对手把“永远活着”挂在物品 tick、capability、方块实体、调度器上，我们杀实体它立刻重造，看起来像复活环却抓不到源头。开着：所有“重新加入”闸门都是现场，在那里拍栈取“第一个非实体/非框架帧”= 承载物；同一承载物 60 秒内反复出现 ≥8 次 ⇒ 判定为保活源，落日志并写盘 /storage/emulated/0/FCL/terminalbane-lifesources.txt，agent 侧会据此把这些类整体按第三方处理（从上游掐保活源）。§7纯结构判据，无 mod 名单。",
                () -> BaneConfig.lifeSourceTrace, v -> BaneConfig.lifeSourceTrace = v));
        host.add(new CategoryOption("观察窗 / 判断条件"));
        host.add(new BooleanOption("「万理失效」Overwrite 封堵",
                "细节：（切它在原版里的手）｜【第32轮修220】啃最后一块硬骨头：我们的封印只认 sponge 的 handler$ 调用点，"
                        + "而 @Overwrite / 合并方法 / 自研注入根本不产生 handler$（实测 chaoswither 的 11 个 Mixin 全是这个形态）。"
                        + "换角度：合并进原版的方法体**必然留下指向它自己 mod 的调用点**，这就是结构性暴露面。"
                        + "开着：认出这种形态 → 推出它的注入源根包 → 安装一条**只作用于目标侧（原版/Forge/sponge 类）**的规则："
                        + "凡调用点 owner 含该根包 ⇒ 等长哑火。不碰它自己内部调用、不影响其它 mod。§7纯形态+调用关系判据，无 mod 名单。",
                () -> AgentBridge.getBool("overwriteSeal", true), v -> AgentBridge.setBool("overwriteSeal", v)));
        host.add(new BooleanOption("允许通过前复核（观察窗 60 秒）",
                "【第32轮修214】隔离期满不再“无条件放行”：最近 60 秒内还见过它就继续隔离（观察窗），"
                        + "一直不见才真放行 —— 防它靠“卡着隔离期的尾巴”复活。",
                () -> BaneConfig.storeObserve, v -> BaneConfig.storeObserve = v));
    }
    // ------------------------------------------------------------------ 页 39：应急（第32轮修177）
    /** 【第32轮修177】应急工具箱：出问题时一键关闭最新激进拦截 / 一键恢复。 */

    // 【修278】剑技VI 空壳页已删（277 删绝对观测/公理改写后）
    // ------------------------------------------------------------------ 页 33：体检（第32轮修107）
    /** 【第32轮修107】学「DiexvDream」的防打击体系：防线一览 / 一键全开 / 血量哨兵。 */

    /** 体检用：绿=开 / 红=关。 */
    static String yn(boolean v, String name) {
        return (v ? "§a" : "§c") + name + "§7·";
    }

    // ------------------------------------------------------------------ 页 6：法则

    public static void buildLawPage(BaneConfigScreen host) {
                host.add(new BooleanOption("时间停滞", "daylightCycle=false（时间不再流逝；关掉恢复）",
                () -> BaneConfig.lockTime, v -> BaneConfig.lockTime = v));
        host.add(new BooleanOption("天气锁晴", "停止天气循环 + 清掉当前雨 / 雷暴",
                () -> BaneConfig.lockWeather, v -> BaneConfig.lockWeather = v));
        host.add(new BooleanOption("禁止刷怪", "doMobSpawning=false（已存在的怪不受影响）",
                () -> BaneConfig.noMobSpawn, v -> BaneConfig.noMobSpawn = v));
        host.add(new BooleanOption("拾取光环", "持剑时自动吸收周围 8 格的掉落物",
                () -> BaneConfig.haloPickup, v -> BaneConfig.haloPickup = v));
        host.add(new LabelOption("§7法则全部经游戏规则实现，由规则守护同步保障；开关即时生效、切换即恢复。"));
    }

    // ------------------------------------------------------------------ 页 7：世界

    public static void buildWorldPage(BaneConfigScreen host) {
        host.add(new CategoryOption("世界与死亡"));
        host.add(new BooleanOption("死亡保护（死亡结算）", "死后物品 / 经验不掉（keepInventory 强制；关掉时恢复原值）",
                () -> BaneConfig.noDeathPenalty, v -> BaneConfig.noDeathPenalty = v));
        host.add(new BooleanOption("区块护航（世界更新）", "玩家周围 3×3 区块定期保活；并把玩家塞回 tick 表（防走不动）",
                () -> BaneConfig.chunkHeartbeat, v -> BaneConfig.chunkHeartbeat = v));
        
        host.add(new CategoryOption("守护型规则"));
        host.add(new BooleanOption("游戏规则守护", "keepInventory / 昼夜 / 天气 / 随机刻等关键规则被改 → 写回",
                () -> BaneConfig.gameruleGuard, v -> BaneConfig.gameruleGuard = v));
        host.add(new BooleanOption("属性守护", "移速 / 攻击 / 血上限 / 攻速 / 护甲 / 攻距等被改 → 写回",
                () -> BaneConfig.attrGuard, v -> BaneConfig.attrGuard = v));
        host.add(new BooleanOption("字段回溯（经验）", "玩家经验 / 等级被清零 → 回滚到快照（正常升级 / 花经验不受影响）【第31轮修11】",
                () -> BaneConfig.fieldRollback, v -> BaneConfig.fieldRollback = v));
    }

    // ------------------------------------------------------------------ 页 8：对抗

    public static void buildCounterPage(BaneConfigScreen host) {
        
        host.add(new CategoryOption("代码与字节"));
        host.add(new BooleanOption("字节码防御（总）", "线程拦截 / 类加载器守护 / 看门狗 / 危险技术审计的总开关",
                () -> BaneConfig.bytecodeGuardEnabled, v -> BaneConfig.bytecodeGuardEnabled = v));
        host.add(new BooleanOption("看门狗（死循环防护）", "主逻辑长时间无心跳 → 报警 + 写线程快照",
                () -> BaneConfig.watchdog, v -> BaneConfig.watchdog = v));
        host.add(new BooleanOption("第三方线程拦截", "调用栈里出现『第三方』帧的线程 → 打断。第31轮修16 起**默认关**：它会误伤启动器 cacio 的显示/输入事件泵与 authlib-injector 的本地认证代理（表现：动不了 / 认证超时）；开了也只放行这些基础设施栈、同一线程 60 秒最多打断一次",
                () -> BaneConfig.threadIntercept, v -> BaneConfig.threadIntercept = v));
        host.add(new BooleanOption("类加载器守护", "Server / Render / main 线程的 contextClassLoader 被换成第三方 → 写回",
                () -> BaneConfig.tcclGuard, v -> BaneConfig.tcclGuard = v));
        host.add(new CategoryOption("审计与命令守卫"));
        host.add(new BooleanOption("危险技术审计", "扫 JNA / ASM / Javassist / Unsafe / Mixin 痕迹并记录来源",
                () -> BaneConfig.techScan, v -> BaneConfig.techScan = v));
        // 【382】从【系统信息】页迁来：这 4 项本质是**防护开关**（不是“信息”），归到对抗页更合逻辑
        host.add(new BooleanOption("属性基线校验",
                "细节：（max_health 被改则还原）｜【修344-W13】对手改小玩家 max_health 的 base 值 ⇒ 我方「补血到满」变成补到 1（金身变薄）"
                        + "⇒ 本项每秒校验并把基线还原为 20。§7若整合包里有合法改血量的 mod，关掉本项＝只告警。",
                () -> BaneConfig.attrBaselineFix, v -> BaneConfig.attrBaselineFix = v));
        host.add(new BooleanOption("命令守卫（非玩家危险命令告警）",
                "【修340-W10】**非玩家**发起的危险命令（/clear、/kill、/tp、/attribute、/gamemode…）且目标含选择器 "
                        + "⇒ 聊天栏告警 §8（命令层是绕开所有 Java 防线的官方后门；本类以前只做「解锁」，不做「防用」）",
                () -> BaneConfig.commandGuard, v -> BaneConfig.commandGuard = v));
        host.add(new BooleanOption("命令守卫·拦截档（默认关）",
                "【修340-W10】上面命中时**直接取消**该命令。§c默认关：防误伤命令方块机关与正常玩法§7；"
                        + "确认环境里没有良性命令机关时可开。",
                () -> BaneConfig.commandGuardBlock, v -> BaneConfig.commandGuardBlock = v));
    }

    // ------------------------------------------------------------------ 页 9：防线

    public static void buildLinePage(BaneConfigScreen host) {
        host.add(new BooleanOption("客户端对象守护", "本地玩家 / 世界 / 字体对象被第三方掉包 → 立即写回",
                () -> BaneConfig.clientObjectGuard, v -> BaneConfig.clientObjectGuard = v));
        host.add(new BooleanOption("防踢 / 防断", "第三方发起的踢出 / 断开被取消（自己退出不受影响）",
                () -> BaneConfig.kickGuard, v -> BaneConfig.kickGuard = v));
        host.add(new BooleanOption("防清包", "第三方发起的清空背包被取消；背包被掉包时自动还原",
                () -> BaneConfig.invGuard, v -> BaneConfig.invGuard = v));
        host.add(new BooleanOption("实体列表守护", "世界的实体管理器被换 → 写回（含把玩家塞回 tick 表）【第31轮修11】",
                () -> BaneConfig.entityListGuard, v -> BaneConfig.entityListGuard = v));
        host.add(new BooleanOption("坐标守护", "同维度异常大位移（被第三方拉走）→ 拉回原位【第31轮修11】",
                () -> BaneConfig.positionGuard, v -> BaneConfig.positionGuard = v));
        host.add(new BooleanOption("总线写回", "事件总线被换成假总线 → 写回真总线",
                () -> BaneConfig.blockBusSwap, v -> BaneConfig.blockBusSwap = v));
    }

    // ------------------------------------------------------------------ 页 10：护体（第31轮修10）

    public static void buildShieldPage(BaneConfigScreen host) {
        host.add(new CategoryOption("字节与对象级 · 反侵入"));
        host.add(new BooleanOption("「真理矢贯」反注入（字节码还原）", "agent 侧缓存基准字节码：被注入 / 重定义时还原（写 agent 配置，重启生效）【第31轮修11】",
                () -> BaneConfig.restoreClasses, v -> {
            BaneConfig.restoreClasses = v;
            AgentBridge.setBool("restoreClasses", v);
        }));
        host.add(new BooleanOption("类指针守护", "玩家 / 世界对象的「类」被换（类指针劫持）→ 告警 + 记录【第31轮修11】",
                () -> BaneConfig.klassGuard, v -> BaneConfig.klassGuard = v));
        host.add(new CategoryOption("世界行为级 · 防被动手脚"));
        host.add(new BooleanOption("传送守护", "第三方发起的「玩家传送」→ 取消（防被拉走 / 拉进虚空）【第31轮修10】",
                () -> BaneConfig.teleportGuard, v -> BaneConfig.teleportGuard = v));
        host.add(new BooleanOption("方块保护", "第三方（无玩家参与）的方块破坏 → 取消（防拆家；装了机械 mod 请自行关）【第31轮修10】",
                () -> BaneConfig.blockGuard, v -> BaneConfig.blockGuard = v));
        host.add(new BooleanOption("虚空出生平台守护", "接管原版 void_start_platform（修整型溢出）＋平台缺失时只补空气格地补齐 33×33 石头；只作用于超平坦/虚空世界【第31轮修14】",
                () -> BaneConfig.voidPlatformFix, v -> BaneConfig.voidPlatformFix = v));
        host.add(new LabelOption("§7已加载第三方 mod：" + modCountText() + " §8" + modListText(0)));
    }

    /** 第三方 mod 名单（只读展示 —— 去针对化后仅作信息用途）。 */
    static java.util.List<String> thirdPartyModNames() {
        java.util.List<String> names = new java.util.ArrayList<>();
        try {
            for (net.minecraftforge.forgespi.language.IModInfo info : net.minecraftforge.fml.ModList.get().getMods()) {
                String id = info.getModId();
                if ("minecraft".equals(id) || "forge".equals(id) || "terminalbane".equals(id)) {
                    continue;
                }
                String name = info.getDisplayName();
                if (name != null && name.length() > 14) {
                    name = name.substring(0, 14) + "…";
                }
                names.add(name + "(" + id + ")");
            }
        } catch (Throwable ignored) {
        }
        return names;
    }

    static String modCountText() {
        try {
            int n = thirdPartyModNames().size();
            return n == 0 ? "无（只有 元设定权柄）" : (n + " 个");
        } catch (Throwable ignored) {
            return "（读取失败）";
        }
    }

    static String modListText(int part) {
        try {
            java.util.List<String> names = thirdPartyModNames();
            if (names.isEmpty()) {
                return part == 0 ? "（无第三方 mod）" : "";
            }
            int per = 6;
            int from = part * per;
            int to = Math.min(from + per, names.size());
            if (from >= names.size()) {
                return "";
            }
            StringBuilder b = new StringBuilder();
            for (int i = from; i < to; i++) {
                if (b.length() > 0) {
                    b.append(" · ");
                }
                b.append(names.get(i));
            }
            if (to < names.size()) {
                b.append(" …");
            }
            return b.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    // ------------------------------------------------------------------ 页 11：靶向（第31轮修11）

    public static void buildTargetPage(BaneConfigScreen host) {
        host.add(new BooleanOption("攻击·其他实体", "范围斩（右键 / 潜行）同时清除非生物实体：铠甲架 / 画 / 矿车 / 船 / 展示框 / 箭…",
                () -> BaneConfig.attackOtherEntities, v -> BaneConfig.attackOtherEntities = v));
        host.add(new BooleanOption("攻击·掉落物与经验", "右键顺手清除掉落物与经验球（掉落物开关在【范围】页）",
                () -> BaneConfig.clearOrbs, v -> BaneConfig.clearOrbs = v));
        host.add(new BooleanOption("攻击·方块实体", "右键清除附近「第三方方块实体」所在的方块（原版方块实体不碰）",
                () -> BaneConfig.attackBlockEntities, v -> BaneConfig.attackBlockEntities = v));
        host.add(new BooleanOption("攻击·粒子效果", "屏蔽全部粒子（客户端；默认关，开了就是“没有粒子”的世界）",
                () -> BaneConfig.blockParticles, v -> BaneConfig.blockParticles = v));
        // 第31轮修34：假玩家也打（通用判定 —— 只看"是不是真玩家"，不看名字/不看 mod）
        host.add(new BooleanOption("攻击·假玩家", "目标是 Player 但**不是真玩家**（没有连接 / 不在玩家列表 = 召唤出来的玩家人形）→ 当普通怪物处理：可处决、可移除、进压制名单；**真玩家依旧完全保护**【第31轮修34】",
                () -> BaneConfig.attackFakePlayers, v -> BaneConfig.attackFakePlayers = v));
        host.add(new LabelOption("§7以上为「靶向」扩展：让剑能作用于这些非生物目标。"));
    }

    // ------------------------------------------------------------------ 页 12：清场（第31轮修12 · B/C 组）

    public static void buildPurgePage(BaneConfigScreen host) {
        host.add(new CategoryOption("清场"));
        host.add(new BooleanOption("清·非原版实体", "持剑时每 2 秒清除周围 24 格内的「第三方实体」（类名不是 net.minecraft / forge / 我们的）【修12】",
                () -> BaneConfig.purgeForeignEntities, v -> BaneConfig.purgeForeignEntities = v));
        host.add(new BooleanOption("清·非原版方块", "持剑时每 3 秒扫描周围（±16 格 / Y±8）移除「第三方方块」（单次预算 4096，防卡顿）【修12】",
                () -> BaneConfig.purgeForeignBlocks, v -> BaneConfig.purgeForeignBlocks = v));
        host.add(new BooleanOption("持剑领域净化", "更小（8 格）更高频（每 1 秒）的领域净化——默认关；开了就是「剑的领域寸草不生」【修12】",
                () -> BaneConfig.fieldPurge, v -> BaneConfig.fieldPurge = v));
        host.add(new CategoryOption("背包与数据"));
        host.add(new BooleanOption("佩剑守护", "主手剑被第三方物品顶替 / 剑被凭空抹掉 → 自动写回（剑刚丢在附近地上时不干预，避免复制）【修12】",
                () -> BaneConfig.swordGuard, v -> BaneConfig.swordGuard = v));
        host.add(new BooleanOption("数据包守护", "第三方伪造「位置同步包」硬拉你 → 取消这个包（原版同步 / 反作弊一律放行）【修12】",
                () -> BaneConfig.packetGuard, v -> BaneConfig.packetGuard = v));
        host.add(new BooleanOption("槽位级背包回溯", "某槽被「凭空出现的第三方物品」顶替（原物既不在背包也没掉地上）→ 写回原物品【修12】",
                () -> BaneConfig.slotRollback, v -> BaneConfig.slotRollback = v));
        // 【382】从【系统信息】/【对抗】页迁来：它本来就是「清场清不掉时的最后一刀」，归清场页最贴切
        host.add(new CategoryOption("备刀（默认关 · 慎用）"));
        host.add(new BooleanOption("All-return 备刀（高危，默认关）",
                "【修332-F】清场在案类型时，额外对实体做「换 Twin 类 ＋ 方法体封印」。"
                        + "§c历史结论：A 路线会被 checkcast / instanceof / EntityType 反查撕碎 ⇒ 平时别开；"
                        + "§7只在「常规清场 ＋ 2 秒持续清场都清不掉、它总能自我复活」时开；出异常就关掉（不动 jar / 存档）。",
                () -> BaneConfig.allReturnSwap, v -> BaneConfig.allReturnSwap = v));
    }

    // ------------------------------------------------------------------ 页 13：审计（第31轮修12 · B 组 9）

    // ------------------------------------------------------------------ 页 14：情报（第31轮修12 · D 组）

    public static void buildIntelPage(BaneConfigScreen host) {
        com.terminalbane.core.AuditLog.refresh();
        // 【修383】信息层级：① 危险技术排行 ② 第三方 mod 画像 ③ 刷新；空态写清「为什么没有 / 怎样才有」
        host.add(new CategoryOption("危险技术排行（agent 侧累计 · 按次数）"));
        java.util.List<String> danger = com.terminalbane.core.AuditLog.dangerRank(3);
        if (danger.isEmpty()) {
            host.add(new LabelOption("§7（暂无数据：agent 加载后，第三方一旦用到危险 API）"));
            host.add(new LabelOption("§7（Unsafe / ASM / Mixin / JNA / 反射调用改字段… 就会上榜）"));
        } else {
            for (String line : danger) {
                host.add(new LabelOption(shorten(line, 46)));
            }
        }
        host.add(new CategoryOption("第三方 mod 画像（只读 · 共" + com.terminalbane.core.AuditLog.modCount() + " 个）"));
        java.util.List<String> profiles = com.terminalbane.core.AuditLog.modProfiles(3);
        if (profiles.isEmpty()) {
            host.add(new LabelOption("§7（未发现第三方 mod；modList 清单在【护体】页尾部）"));
        } else {
            for (String line : profiles) {
                host.add(new LabelOption("§8" + shorten(line, 46)));
            }
        }
        host.add(new ButtonOption("🔍 立即刷新", "重读 agent 统计文件与 mod 画像，然后重建本页（不用退出重进）", "刷新", b -> {
            try {
                com.terminalbane.core.AuditLog.refresh();
                host.reloadCurrent();
            } catch (Throwable ignored) {
            }
        }));
    }

    /** 截断过长的行（保证在手机上不超屏）。 */
    static String shorten(String text, int max) {
        try {
            if (text == null) {
                return "";
            }
            return text.length() <= max ? text : text.substring(0, max) + "…";
        } catch (Throwable ignored) {
            return "";
        }
    }

    // ------------------------------------------------------------------ 页 15：视觉

    public static void buildVisualPage(BaneConfigScreen host) {
        host.add(new CategoryOption("界面"));
        // 【修647】婉月皮肤开关放在最前面：它是当前实际生效的那套外观，关掉才轮到这里下面两项
        host.add(new BooleanOption("婉月皮肤（纯白圆角）",
                "整张控制台换成纯白圆角面板 + 深色文字 + 胶囊页签 + 圆角开关/滑条。"
                        + "§7它优先于「原版风格界面」；关掉它才回到原版控件皮肤或下面的终端·全息皮肤。§8【修647】",
                () -> BaneConfig.wanyueUi, v -> BaneConfig.wanyueUi = v));
        // 【修649】文字放大：用户反馈“看不清”——参照物是 PC 字号，手机上要能放大
        host.add(new DoubleSliderOption("婉月皮肤·文字放大（0原始 → 3最大）",
                "§7只放大**文字**、不动面板几何（改比例就和参照物不像了）。"
                        + "§8档位 0/1/2/3 ⇒ 1.00/1.15/1.30/1.45 倍。拖动即时生效。",
                () -> (double) BaneConfig.wanyueTextScale,
                v -> BaneConfig.wanyueTextScale = (int) Math.round(v), 0.0D, 3.0D, 1.0D, true));
        host.add(new BooleanOption("华丽界面", "深色终端风：纯色面板 + 青蓝描边 + 拨动开关 + 剑的自定义提示卡",
                () -> BaneConfig.fancyUi, v -> BaneConfig.fancyUi = v));
        host.add(new CategoryOption("剑与画面表现"));
        host.add(new BooleanOption("剑的华丽渲染", "2D 寰宇同款：16×144 动画底图 + cosmic mask 星空层（附加混合）。关掉就只看原版平面渲染",
                () -> BaneConfig.fancySword, v -> BaneConfig.fancySword = v));
        host.add(new BooleanOption("剑身闪电层",
                "§7仿 ArcaneVortex 的剑闪电：贴图只当**剑身 mask**，电弧（主干+分叉+涌动）由 §b自研 core shader bane_lightning §7程序化算出来"
                        + "§7——青白核心→蓝紫外缘、每秒 8 次重新抖动，附加混合真发光。§8不吃新贴图、手机零成本【第31轮修70】",
                () -> BaneConfig.swordLightning, v -> BaneConfig.swordLightning = v));
        host.add(new BooleanOption("鼠标悬停渲染",
                "§7鼠标停在**装着这把剑的物品格**上时，格子外圈画一圈旋转电弧（青白/蓝紫交替+闪烁）；提示卡外圈也会加一层光环。"
                        + "§7纯 §bGuiGraphics.fill§7 实现，无自定义缓冲【第31轮修70】",
                () -> BaneConfig.swordHoverArc, v -> BaneConfig.swordHoverArc = v));
        host.add(new BooleanOption("提示卡星空底纹",
                "§7仿 ArcaneVortex 的 cosmic 星空层，把“宇宙感”搬到提示卡背景：**深空蓝黑→紫罗兰渐变 + 2~3 团缓慢漂移的星云（青/品红）"
                        + " + 48 颗各自呼吸的星星 + 亮星十字光芒 + 每约 6 秒一颗流星**。§8全部是 §bGuiGraphics.fill§7 的程序化绘制，不用贴图/不用 shader，手机零成本【第31轮修72】",
                () -> BaneConfig.tooltipCosmic, v -> BaneConfig.tooltipCosmic = v));
        host.add(new LabelOption("§7视觉特效全部走 §bGuiGraphics 填充§7——手机上也稳，帧率无感；"
                + "§7剑的辉光 / 星空 / 闪电层用 §b自研 core shader§7（加载失败只会“少一层特效”，不会崩）。"));
    }

    // ------------------------------------------------------------------ 页 17/18/19：MC 系统（第31轮修32）
    /** 页 17 · MC生存：死亡不掉落 / 允许刷怪 / 关闭摔落伤害 / 关闭自然回血。 */
    public static void buildMcSurvivalPage(BaneConfigScreen host) {
        host.add(new CategoryOption("MC 系统 · 生存"));
        host.add(new CategoryOption("生存规则"));
        
        host.add(new CategoryOption("刷怪与击杀"));
        
        
        
        host.add(new BooleanOption("语义击杀（“已死”判定归我们管）",
                "【第32轮修85】学 Secret 的 coremod 手段：被我们**亲手处决过**（或类型被连坐）的实体，"
                        + "在 getHealth()=0 / isAlive()=false / isDeadOrDying()=true 上统一汇报“已死”——"
                        + "§7原版 AI、渲染、以及对手自己的“保护 / 复活”逻辑都会认为它已经死了。"
                        + "§7只对“我们亲手处置过”的生效，玩家绝不受影响。",
                () -> BaneConfig.semanticKill, v -> BaneConfig.semanticKill = v));
    }

    /** 页 18 · MC世界：生物破坏 / 火蔓延 / 幻翼 / 立即重生。 */
    public static void buildMcWorldPage(BaneConfigScreen host) {
        host.add(new CategoryOption("MC 系统 · 世界"));
        host.add(new CategoryOption("世界规则"));
        
        
        
        host.add(new CategoryOption("重生与命令"));
        
        
    }

    /** 页 20 · 硬拦截 agent：自动检测模组 / 自动拦字节码 / 拦截 Mixin（第31轮修46 · 修51）。 */
    public static void buildAgentPage(BaneConfigScreen host) {
        host.add(new CategoryOption("硬拦截 agent · 自动检测 · 拦截 Mixin"));
        host.add(new LabelOption("§7" + AgentBridge.statusText()
                + " §7| 自动检测：" + AgentBridge.autoWrapSummary()
                + " §7| 拦截Mixin：" + AgentBridge.mixinGuardSummary()));
        host.add(new BooleanOption("agent 总开关", "关掉 = agent 完全不动字节码（所有硬拦截失效）。默认开【第26轮】",
                () -> AgentBridge.enabled(), v -> AgentBridge.setEnabled(v)));
        host.add(new CategoryOption("自动检测与严格模式"));
        host.add(new BooleanOption("自动检测模组 · 自动拦字节码",
                "§7结构性判据：凡是**直接继承容器（Map/Set/List/fastutil/多值容器）的类**，"
                        + "自动把它内部「返回 boolean 的阻断判断」哑火 —— 它就再也拦不住移除 / 写入。"
                        + "§7不含任何 mod 名字、不含任何方法名 ⇒ 通用、不针对【第31轮修46】",
                () -> AgentBridge.autoWrapGuard(), v -> AgentBridge.setAutoWrapGuard(v)));
        host.add(new BooleanOption("自动检测日志",
                "agent 日志里为每个被自动处理的类打一行（含继承的容器 / 被拦的 Mixin），便于审计“到底动了谁”【第31轮修46】",
                () -> AgentBridge.autoWrapLog(), v -> AgentBridge.setAutoWrapLog(v)));
        host.add(new BooleanOption("严格阻断模式",
                "危险项（反射改原版 / 动态类加载等）直接拒绝执行。默认**关**——开了可能影响部分模组【第26轮】",
                () -> AgentBridge.strictBlock(), v -> AgentBridge.setStrictBlock(v)));
        // 【修617】开关生效说明 + 「立即应用」
        host.add(new CategoryOption("开关怎么生效"));
        host.add(new LabelOption("§7agent 开关【默认只对「之后新加载的类」生效】"
                + "（已加载的类行为不变 ⇒ 看着像“改了没用”）。要立刻作用到已加载的类 ⇒ 点下面按钮。\n"
                + "§8改动本身是即时写盘的（文件=真源）；本页底部会打回执：文件OK/运行期OK。"));
        host.add(new ButtonOption("立即应用（重转换已加载类）",
                "重读 agent 配置 + 对已加载的原版关键类做一次 retransform（当场生效；用 agent 的修617 入口）。",
                "立即应用", b -> {
                    try {
                        String msg = AgentBridge.applyNow();
                        net.minecraft.client.Minecraft mc0 = net.minecraft.client.Minecraft.getInstance();
                        if (mc0 != null && mc0.player != null) {
                            mc0.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                                    "§5[agent] §f" + msg), false);
                        }
                    } catch (Throwable ignored) {
                    }
                }));
        host.add(new LabelOption("§7" + AgentBridge.line()
                + "  §8改动台账：" + AgentBridge.ledgerPath()));
    }
    /**
     * 页 21 ·「拦截」：退出 / 线程 / 反注入 / 守卫范围（第31轮修53 · 审计后补齐的守卫入口）。
     * <p>审计发现：这些守卫原先只在"命中名单"的类里生效，而修8 之后没有名单 ⇒ 实际没生效；
     * 修53 改成**结构性判据**（来自 mods 目录的类）后就真的能干活了，所以这里要有开关与状态显示。
     */
    public static void buildInterceptPage(BaneConfigScreen host) {
        host.add(new CategoryOption("拦截 · 退出 / 线程 / 注入 / 守卫范围"));
        host.add(new LabelOption("§7" + AgentBridge.statusText() + " §7| 线程：" + AgentBridge.threadSummary()
                + "\n§7反注入：" + AgentBridge.watchSummary()
                + "§8（这些守卫作用于**类加载时**：改完开关要**重启**才对新类生效；日志 terminalbane-agent.log）"));
        host.add(new CategoryOption("退出与线程"));
        host.add(new BooleanOption("拦退出（System.exit / Runtime.halt）",
                "§7第三方类想关掉游戏 → **直接吞掉**并记日志【第28轮】",
                () -> AgentBridge.exitGuard(), v -> AgentBridge.setExitGuard(v)));
        host.add(new BooleanOption("拦线程（Thread.start）",
                "§7第三方类想开线程 → **不启动** + 记日志 ⇒ 专门挡对手那种“守护线程”（就是它在把自己的实体往回塞）。"
                        + "§7判据是**类来源**（来自 mods 目录的类），不看线程名【第27轮 · 修53】",
                () -> AgentBridge.threadBlock(), v -> AgentBridge.setThreadBlock(v)));
        host.add(new BooleanOption("只标记不拦（线程标记）",
                "§7线程照常启动，只登记**名字 + 发起者**（排查时用；结果在上面的状态行显示）【第27轮】",
                () -> AgentBridge.threadMark(), v -> AgentBridge.setThreadMark(v)));
        host.add(new CategoryOption("守卫范围"));
        host.add(new BooleanOption("自动扩大守卫范围关键）",
                "§7把“**来自 mods 目录的类**”自动纳入退出 / 线程 / 技术守卫 —— **不需要任何 mod 名单**。"
                        + "§7关掉它，上面的“拦退出 / 拦线程”就会退回“只对名单内类生效”=基本不生效【第31轮修53】",
                () -> AgentBridge.autoScope(), v -> AgentBridge.setAutoScope(v)));
    }
    /**
     * 页 22 ·「封印」：字节码层面的**注入拦截 / 方法体封印 / 还原**（第31轮修58 新增）。
     * <p>从「硬拦截」页拆出来 —— 那边原来 10 行会压到底部按钮；这里专管"改别人字节码"的开关：
     * 拦截 Mixin 注入 / 封印处理器方法体 / 封印每 tick 回调 / 反注入还原。
     */
    public static void buildSealPage(BaneConfigScreen host) {
        host.add(new CategoryOption("封印 · 注入拦截 / 方法体封印 / 还原"));
        host.add(new CategoryOption("注入与方法体封印"));
        host.add(new BooleanOption("拦截 Mixin 注入",
                "§7把**第三方 mixin** 注入到原版类里的 {@code handler$*} 处理器调用**哑火**（堆栈等价的 no-op）"
                        + " ⇒ 那个 mixin 的逻辑等于没执行（连它的 @Inject cancel 也失效）。"
                        + "§7只保留名字含 terminalbane/tb 的（= 我们自己）；可在 config 的 mixinGuardAllow 改。【第31轮修51】",
                () -> AgentBridge.mixinGuard(), v -> AgentBridge.setMixinGuard(v)));
        host.add(new BooleanOption("封印 Mixin 处理器方法体（关键）",
                "§7上面那项的“调用点哑火”是**原地等长替换（只能塞 3 字节）**，处理器实参多时会**失败**"
                        + "（例如 handler$…$yukari$preventSetPosRaw(DDDCallbackInfo) = 5 槽）⇒ 那个 mixin 仍是活的。"
                        + "§7本项把**处理器方法体本身**重写成“恒返回默认值”：不受实参数量限制、也不用重算 StackMapTable。"
                        + "§7只对名字里不含 terminalbane/tb/fcl/forge/minecraft 的第三方 handler 生效。【第31轮修55】",
                () -> AgentBridge.mixinSeal(), v -> AgentBridge.setMixinSeal(v)));
        host.add(new BooleanOption("封印“每 tick 事件回调”",
                "§7判据（**无 mod 名单**）：方法的参数类型里出现 §7net.minecraftforge/event/TickEvent§7（= 每 tick 那一类事件）"
                        + " ⇒ 把该方法体重写成“恒返回默认值”，它**不再每 tick 执行**。"
                        + "§7专治“每 tick 扫世界 / 清实体 / 自我修复”这类反扑；放过名单见 config 的 modTickSealAllow（默认 terminalbane,tb,fcl）。"
                        + "§c注意：其它 mod 的每 tick 逻辑也会一起被封印（可随时关掉本项）【第31轮修58】",
                () -> AgentBridge.modTickSeal(), v -> AgentBridge.setModTickSeal(v)));
        host.add(new CategoryOption("字节码还原"));
        host.add(new BooleanOption("「真理矢贯」反注入（字节码还原）",
                "§7缓存关键类的基准字节码；被重定义 / 注入 → **还原为基准**【第31轮修11】",
                () -> AgentBridge.restoreClasses(), v -> AgentBridge.setRestoreClasses(v)));
        host.add(new LabelOption("§8以上都作用于**类加载时**：改完开关要**重启**才对新类生效（已加载的类不会重来）。"
                + "§8配置：§7/storage/emulated/0/FCL/terminalbane-agent.properties"));
    }
    /**
     * 页 23 ·「补课」：让 agent **看到所有原版类**（第31轮修60）。
     * <p>根因：javaagent 在类加载时不保证看到每个类（实测 `MinecraftServer` 漏了，
     * 她的 mi xin 注入进 `tickServer` 的 handler 一直在跑）。解法：把所有已加载的
     * `net.minecraft.*` 类**分批 retransform**（retransform 一定会走我们的 transformer）。
     */
    public static void buildRetrofitPage(BaneConfigScreen host) {
        host.add(new CategoryOption("补课 · 让 agent 看到所有原版类"));
        host.add(new LabelOption("§7" + AgentBridge.retrofitSummary()));
        host.add(new CategoryOption("补课开关"));
        host.add(new BooleanOption("全量原版补课（retransform）",
                "§7启动约 20 秒后，枚举**所有已加载的 §7net.minecraft.*§7 类**并分批 retransform —— "
                        + "retransform 一定会走我们的 transformer ⇒ 就能拿到“注入之后”的字节码，"
                        + "就地封印对方的 handler / 每 tick 工作方法（专治“类加载时漏看的”那些类）。之后每 60 秒复查一次。"
                        + "§7★理论依据：仪器接口 在类加载时**不保证**看到每个类（实测 MinecraftServer 就漏了）【第31轮修60】",
                () -> AgentBridge.retrofitVanilla(), v -> AgentBridge.setRetrofitVanilla(v)));
        host.add(new BooleanOption("只在“游戏就绪”后补课",
                "§7就绪判据（修62 改真：**不依赖会被 SRG 改名的成员名**）：① Forge 框架钩子 §7ServerLifecycleHooks.getCurrentServer()§7 非空；② 客户端 §7Minecraft§7 的世界字段（SRG 名 §7f_91073_§7 / 官方名 §7level§7）非空；③ 兜底判据**完全不看方法名** —— 扫字段，类型为 §7ClientLevel§7 且非空。"
                        + "§8★修61 写的是 §7getInstance()§7/§7getServer()§7 —— Forge 生产环境跑 SRG 名（实测崩溃报告里是 §7Block.m_49916_§7），这俩方法**不存在** ⇒ 判据永远 false ⇒ 补课被卡到 10 分钟超时【第31轮修62】。"
                        + "§7为什么必须有这道门：**修60 就是在 mod 加载期（启动 20 秒）就 retransform 原版类，"
                        + "结果 Forge 算事件监听表时 ExceptionInInitializerError，mod 加载直接崩**（crash-2026-09-19_15.13.31-fml）。"
                        + "§7关掉=回到那个危险行为，别关【第31轮修61】",
                () -> AgentBridge.retrofitRequireWorld(), v -> AgentBridge.setRetrofitRequireWorld(v)));
        host.add(new LabelOption("§7只补“**真的带第三方注入**”的类：先反射调用看它有没有 §7handler$…§7 方法，没有就完全不动它"
                + "（打击面从 256 个原版类缩到她真正注入过的那十几个）§8【第31轮修61】"));
        host.add(new LabelOption("§8改完开关要**重启**才生效；补课进度看上面那行（也可看 §7terminalbane-agent.log§8 的「全量补课」行）。"));
    }
    /** 页 19 · MC杂项：掉落 / 藤蔓 / 命中粒子 / 彩色闪电。 */
    public static void buildMcMiscPage(BaneConfigScreen host) {
        host.add(new CategoryOption("MC 系统 · 杂项与特效"));
        host.add(new CategoryOption("掉落与植被"));
        
        
        host.add(new CategoryOption("命中表现"));
        host.add(new BooleanOption("命中粒子效果", "剑击中时的粒子飞溅（暴击粒子 / 灵魂火 / 末地烛）。默认**关**——你要求「剑击中不再有粒子效果」【第31轮修32】",
                () -> BaneConfig.hitParticles, v -> BaneConfig.hitParticles = v));
        host.add(new EnumOption<>("彩色闪电（颜色）", "斩杀闪电的配色：CYAN_VIOLET=青→紫→品红（推荐，像魔法闪电）/ VIOLET / BLUE / GOLD / RED / RAINBOW（彩虹）/ OFF=原版白闪电。改的是**颜色**，形状与雷声保留【第31轮修35】",
                () -> BaneConfig.lightningColor, v -> BaneConfig.lightningColor = v, BaneConfig.LightningColor.class));
        host.add(new CategoryOption("判定"));
        host.add(new BooleanOption("剑自带判定（打不中也算打中）",
                "§7不依赖原版命中判定：只要手里是这把剑，**挥剑就一定按视线找目标**并直接处决；右键斩杀半径扫描落空时也会兜底一次。"
                        + "§7专治「剑打不中她」—— 对手让自己不可拾取 / 判定箱为 0 / 取消 hurt 时，原版连攻击包都不会发。"
                        + "§8搜索半径 6 格、视线 ±60°（在 config 的 sweepRange 可调）【第31轮修49】",
                () -> BaneConfig.swordSweep, v -> BaneConfig.swordSweep = v));
    }

    // ------------------------------------------------------------------ 页 11：系统（信息）

    /** 【修626-AV】生成"假玩家"（玩家形态 + 手持我方剑）。单人存档直连服务端；多人退化为发指令。 */
    static void spawnFakeHolder(net.minecraft.client.gui.components.Button b) {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            net.minecraft.server.MinecraftServer server = mc.getSingleplayerServer();
            if (server == null) {
                mc.player.connection.sendCommand("summon terminalbane:fake_holder ~ ~ ~");
                b.setMessage(Component.literal("§e已发指令"));
                return;
            }
            net.minecraft.server.level.ServerLevel lv = server.getLevel(mc.player.level().dimension());
            if (lv == null) {
                lv = server.overworld();
            }
            com.terminalbane.entity.FakeHolder fh =
                    new com.terminalbane.entity.FakeHolder(com.terminalbane.TerminalBaneMod.FAKE_HOLDER.get(), lv);
            fh.moveTo(mc.player.getX() + 1.5D, mc.player.getY(), mc.player.getZ(), mc.player.getYRot(), 0.0F);
            try {
                String nm = mc.player.getGameProfile().getName();
                fh.setCustomName(Component.literal("§7" + BaneConfig.fakeHolderName + "§f" + nm));
                fh.setCustomNameVisible(true);
            } catch (Throwable ignored) {
            }
            try {
                net.minecraft.world.entity.ai.attributes.AttributeInstance hp = fh.getAttribute(
                        net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
                if (hp != null) {
                    hp.setBaseValue((double) BaneConfig.fakeHolderHealth);
                }
                fh.setHealth((float) BaneConfig.fakeHolderHealth);
            } catch (Throwable ignored) {
            }
            try {
                // 【2026-10-21】带标记：假玩家死后掉出的剑可被「移除全部假玩家」单独清掉。
                fh.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND,
                        com.terminalbane.core.FakeHolderSpawner.fakeSword());
            } catch (Throwable ignored) {
            }
            if (!lv.addFreshEntity(fh)) {
                b.setMessage(Component.literal("§c生成被拒（可能被本体防线拦下）"));
                return;
            }
            com.terminalbane.core.FakeHolderSpawner.trackVisual(fh);
            b.setMessage(Component.literal("§a已生成"));
            try {
                mc.player.displayClientMessage(Component.literal(
                        "§5[元设定权柄] §f已生成假玩家 §b" + BaneConfig.fakeHolderName
                                + mc.player.getGameProfile().getName() + " §7（玩家形态 · 手持我方剑）"), false);
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            try {
                b.setMessage(Component.literal("§c生成失败"));
            } catch (Throwable ignored) {
            }
        }
    }

    /** 【2026-10-20 · O5】**首屏总闸**：六组元开关 + 四套预设；高级键仍在各自页面。 */
    public static void buildMetaPage(BaneConfigScreen host) {
        host.add(new LabelOption("§7首屏只放总闸：先决定「打多狠 / 保不保命 / 修不修世界」，细节再去各页改。"
                + "§8 所有总闸都只改已有键，随时可在对应页面细调。"));
        host.add(new CategoryOption("六组总闸（可逆）"));
        host.add(new BooleanOption("攻击总闸", "左键处决 / 挥剑自瞄 / 无穷湮灭 / 死卡 / 右键清场 / 蓄力 —— 全开或全关",
                com.terminalbane.core.MetaSwitches::combat, com.terminalbane.core.MetaSwitches::combat));
        host.add(new BooleanOption("大范围总闸", "64/128/256（开）↔ 16/32/64（关）",
                com.terminalbane.core.MetaSwitches::range, com.terminalbane.core.MetaSwitches::range));
        host.add(new BooleanOption("防御总闸", "防御总闸 / 金身 / 免死 / 补剑 / 护剑 / 剑契 / 格挡 / 防清包 —— 全开或全关",
                com.terminalbane.core.MetaSwitches::defense, com.terminalbane.core.MetaSwitches::defense));
        host.add(new BooleanOption("世界修复总闸", "虚空平台 / 平台下方救援（持剑虚空放行是独立开关）",
                com.terminalbane.core.MetaSwitches::worldRepair, com.terminalbane.core.MetaSwitches::worldRepair));
        host.add(new BooleanOption("观测总闸", "guardPulse / 世界读取 / 世界生成告警（只影响台账与告警）",
                com.terminalbane.core.MetaSwitches::diagnostics, com.terminalbane.core.MetaSwitches::diagnostics));

        host.add(new CategoryOption("剑的预设（立即生效）"));
        host.add(new ButtonOption("研究档（普通剑基线）", "labMode=true、防御关、面板 20；用于 A/B 对照（世界修复仍保留，防掉虚空）",
                "切换", b -> applySwordPreset(b, com.terminalbane.core.BanePreset.RESEARCH)));
        host.add(new ButtonOption("实战档（金身）", "金身 + 32/128/256 + 20 秒剑契；日常用这个",
                "切换", b -> applySwordPreset(b, com.terminalbane.core.BanePreset.COMBAT)));
        host.add(new ButtonOption("护盾档（会掉血）", "护盾池 240，破盾有脆弱期；想「会掉血但不易死」用这个",
                "切换", b -> applySwordPreset(b, com.terminalbane.core.BanePreset.SHIELD)));
        host.add(new ButtonOption("极限档（慎用）", "金身 + 64/128/256 + 64 格广播；只在明确的极限测试里用",
                "切换", b -> applySwordPreset(b, com.terminalbane.core.BanePreset.LIMIT)));

        host.add(new StatusOption(com.terminalbane.core.MetaSwitches::line));
    }

    static void applySwordPreset(net.minecraft.client.gui.components.Button b, int preset) {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            com.terminalbane.core.BanePreset.applyAndTell(mc == null ? null : mc.player, preset);
            b.setMessage(Component.literal("§a已切换"));
        } catch (Throwable t) {
            try {
                b.setMessage(Component.literal("§c切换失败"));
            } catch (Throwable ignored) {
                /* 允许：按钮文案更新失败不影响预设应用 */
            }
        }
    }

    /** 【修626-BI · 4】档位页：四档 + 安全模式，一屏决定"打多狠"。 */
    public static void buildPresetPage(BaneConfigScreen host) {
        host.add(new CategoryOption("档位 · 一屏决定打多狠（当前：" + Presets.current() + "）"));
        host.add(new CategoryOption("mod 侧立即生效；agent 侧写进配置文件，**重启后生效**"));
        host.add(new ButtonOption("① 保守", "保命全开、少动手：关掉行为追封/指纹追封/就绪前防线（封印只针对点名目标）。适合「只想安稳玩」。" + "",
                "应用", b -> applyPreset(b, "conservative")));
        host.add(new ButtonOption("② 标准（推荐）", "追封与防线都开，封印只针对点名目标；对练靶只放过渲染/物品/界面。平常用这个。",
                "应用", b -> applyPreset(b, "standard")));
        host.add(new ButtonOption("③ 激进", "全力打：封印不再限点名、连对练靶的渲染链也打；保命照旧全开。",
                "应用", b -> applyPreset(b, "aggressive")));
        host.add(new ButtonOption("④ 纯靶（安全模式）", "**只台账不干预**（agent+mod 两侧）—— 用来「看着它干活」或排查崩溃；保证能进游戏。",
                "应用", b -> applyPreset(b, "range")));
    }

    static void applyPreset(net.minecraft.client.gui.components.Button b, String name) {
        try {
            String r = Presets.apply(name);
            b.setMessage(Component.literal("§a已应用"));
            if (net.minecraft.client.Minecraft.getInstance().player != null) {
                net.minecraft.client.Minecraft.getInstance().player.displayClientMessage(
                        Component.literal("§5[元设定权柄] §f档位「" + name + "」：" + r), false);
            }
        } catch (Throwable t) {
            try { b.setMessage(Component.literal("§c失败")); } catch (Throwable ignored) { }
        }
    }

    /** 【修626-BJ · 4】提议页：agent 想封但没动手的类，等你点头。 */

    static java.util.List<String> readList(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.isFile()) {
                return new java.util.ArrayList<String>();
            }
            java.util.List<String> out = new java.util.ArrayList<String>();
            for (String ln : java.nio.file.Files.readAllLines(f.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                String t = ln == null ? "" : ln.trim();
                if (t.length() > 4 && !t.startsWith("#")) {
                    out.add(t);
                }
            }
            return out;
        } catch (Throwable t) {
            return new java.util.ArrayList<String>();
        }
    }

    static boolean appendLine(String path, String line) {
        try {
            java.io.File f = new java.io.File(path);
            String old = f.isFile() ? new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8) : "";
            if (old.contains("\n" + line + "\n") || old.startsWith(line + "\n")) {
                return true;
            }
            java.nio.file.Files.write(f.toPath(), (old + line + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean writeText(String path, String text) {
        try {
            java.nio.file.Files.write(new java.io.File(path).toPath(), text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static int countLines(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.isFile()) {
                return -1;
            }
            int n = 0;
            for (String ln : java.nio.file.Files.readAllLines(f.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                if (ln != null && ln.trim().length() > 4) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            return -1;
        }
    }

    static int countCrashReports() {
        try {
            java.io.File d = new java.io.File("/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/crash-reports");
            java.io.File[] fs = d.listFiles();
            int n = 0;
            if (fs != null) {
                for (java.io.File f : fs) {
                    if (f != null && f.getName().endsWith(".txt")) {
                        n++;
                    }
                }
            }
            return n;
        } catch (Throwable t) {
            return -1;
        }
    }

    static String rate(int a, int b) {
        if (a < 0 || b <= 0) {
            return "无数据";
        }
        return String.format(java.util.Locale.ROOT, "%.0f%%", 100.0 * a / b);
    }
    /** 【接手轮 · 复核 P1】来源不可信时的统一提示（写聊天栏 + 台账）。 */
    static void warnUntrusted() {
        try {
            com.terminalbane.core.ActionLedger.record("suspectsUntrusted",
                    "嫌疑板来源=公共镜像（外部可写）⇒ 已阻止批量/破坏性动作");
        } catch (Throwable ignored) {
            /* 允许：台账失败不影响拦截本身 */
        }
        try {
            net.minecraft.client.Minecraft mc0 = net.minecraft.client.Minecraft.getInstance();
            if (mc0 != null && mc0.player != null) {
                mc0.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                        "§c[嫌疑板] 来源不可信（公共镜像可被任意 App 伪造）⇒ 已阻止该动作；"
                                + "把文件放进 agent 私有目录后再试。"), false);
            }
        } catch (Throwable ignored) {
            /* 允许：提示失败不影响拦截 */
        }
    }

}
