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
import com.terminalbane.core.ChainPresets;
import com.terminalbane.core.RuntimeCapabilityMatrix;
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
        host.add(new LabelOption("§7用法：§f左键 §7= 处决或改血；§f按住右键 §7= 蓄力，§f松开 §7= 全维度清除。全返回由独立开关控制。"
                + "§8本页把处决、强化、命中表现与全维清除放在一起；数值参数紧跟对应开关。"));
        host.add(new CategoryOption("处决与暴击"));
        host.add(new BooleanOption("「悖论裁定」左键处决 / 改血", "关闭后左键交回原版，同时停用左键收容、挥剑判定和单机广播。右键松开仍会全维度清除。", () -> BaneConfig.leftClickKill, v -> BaneConfig.leftClickKill = v));
        host.add(new BooleanOption("剑 · 字段回溯模式", "出手前恢复「上一次出手后」的我方静态快照，再拍新快照 ⇒ 对手在两刀之间的字段回滚会被覆盖回来；"
                        + "只守 Suppressor/HardBan/ErasedState/GhostRegistry/Encounter/RenderHazard/TypePurge", () -> BaneConfig.fieldBacktrack, v -> BaneConfig.fieldBacktrack = v));
        host.add(new ButtonOption("剑 · 锁定准星目标（/tb aim）", "按准星射线找目标（默认 128 格）并交给处决链；也可在聊天栏输入 /tb aim", "锁定", b -> {
                    try {
                        net.minecraft.client.Minecraft mcAim = net.minecraft.client.Minecraft.getInstance();
                        if (mcAim != null && mcAim.player != null && mcAim.player.connection != null) {
                            mcAim.player.connection.sendCommand("tb aim");
                        }
                    } catch (Throwable ignored) {
                        
                    }
                }));
        host.add(new EnumOption<>("左键攻击方式（点击切换）",
                "全链处决=拆甲→死卡→破壁→真伤→写血→die→移除；"
                        + "改血=命中即全量改血并立即起钉/读锁（每 tick 持续写 0，getHealth 读取归零），"
                        + "随后走完整处决链但跳过底层强摘，死因按血量归零",
                () -> BaneConfig.leftClickMode, v -> { BaneConfig.leftClickMode = v; BaneConfig.syncModeCompat(); }, BaneConfig.LeftClickMode.class));
        host.add(new BooleanOption("血量读写接管（单一真值源）", "打开后：被「改血」起钉的实体，getHealth/setHealth/heal/isAlive/isDeadOrDying 全部走我们的表；"
                        + "对手自己的自愈/NBT 回写不再能覆盖；关闭则完全走旧路径", () -> BaneConfig.healthTakeover, v -> BaneConfig.healthTakeover = v));
        host.add(new BooleanOption("剑自带判定（挥剑补选）", "左键挥剑优先命中准星指向的可见碰撞箱，没对准时补选前方近敌。命中头、翼等部位按本体结算。"
                        + "§7沿用左键模式，每人独立冷却 150 毫秒。同一 tick 同一目标只结算一次。", () -> BaneConfig.swordSweep, v -> BaneConfig.swordSweep = v));
        host.add(new DoubleSliderOption("准星补选距离（格）", "默认 6 格。直指目标时量到碰撞箱表面，未直指时量到目标中心。不改变扇形半径和原版攻击距离。",
                        () -> BaneConfig.sweepRange, v -> BaneConfig.sweepRange = v, 2.0D, 64.0D, 1.0D, true));
        host.add(new BooleanOption("挥剑扇形横扫", "需开启剑自带判定。额外命中水平扇形内的多个目标，不检查方块遮挡。关闭只停扇形，不关闭单机挥剑广播。",
                        () -> BaneConfig.swordSectorSweep, v -> BaneConfig.swordSectorSweep = v));
        host.add(new CategoryOption("强化"));
        host.add(new BooleanOption("击杀回满血", "每处决一个目标立刻回满生命（默认开）", () -> BaneConfig.lifesteal, v -> BaneConfig.lifesteal = v));
        host.add(new BooleanOption("攻击零冷却（刀刀满蓄力）", "持剑时攻击蓄力始终满格——没有挥砍冷却", () -> BaneConfig.zeroCooldown, v -> BaneConfig.zeroCooldown = v));
        host.add(new DoubleSliderOption("剑 · 面板伤害加成", "默认 20（研究档也会设为 20；旧版写死 999）。用来做「数值 vs 链路」的 A/B 对照。", () -> BaneConfig.swordTierDamage, v -> BaneConfig.swordTierDamage = v, 0.0D, 2000.0D, 50.0D, true));
        host.add(new BooleanOption("单机挥剑广播", "左键挥剑时额外攻击周围的多个目标。仅限单机，独立于挥剑补选与扇形；测试准星补选时可关闭。",
                        () -> BaneConfig.swordSwingBroadcast, v -> BaneConfig.swordSwingBroadcast = v));
        host.add(new DoubleSliderOption("挥剑广播半径（格）", "单机挥剑时发攻击包的半径（多人服不再发；默认 32）。", () -> BaneConfig.swordSwingBroadcastRange, v -> BaneConfig.swordSwingBroadcastRange = v, 8.0D, 64.0D, 8.0D, true));
        host.add(new DoubleSliderOption("挥剑广播目标数", "单次最多对几个目标发攻击包（默认 16）。", () -> (double) BaneConfig.swordSwingBroadcastMax, v -> BaneConfig.swordSwingBroadcastMax = (int) Math.round(v), 1.0D, 64.0D, 4.0D, true));
        host.add(new CategoryOption("命中表现"));
        host.add(new BooleanOption("命中暴击表现", "击退 + 音效；暴击粒子见本组「暴击粒子」开关", () -> BaneConfig.critEffect, v -> BaneConfig.critEffect = v));
        host.add(new EnumOption<>("暴击强度", "LOW=少量粒子；MID=标准；HIGH=全特效",
                () -> BaneConfig.critStrength, v -> BaneConfig.critStrength = v, BaneConfig.CritStrength.class));
        host.add(new BooleanOption("暴击粒子", "命中时喷暴击粒子（默认开）；关掉则命中不喷暴击粒子", () -> BaneConfig.critParticles, v -> BaneConfig.critParticles = v));
        host.add(new BooleanOption("命中粒子效果", "剑击中时的粒子飞溅（暴击粒子 / 灵魂火 / 末地烛）；默认关", () -> BaneConfig.hitParticles, v -> BaneConfig.hitParticles = v));
        host.add(new BooleanOption("屏蔽全部粒子（客户端）", "开启后客户端不显示任何粒子；默认关，关闭时按本组其它开关控制", () -> BaneConfig.blockParticles, v -> BaneConfig.blockParticles = v));
        host.add(new CategoryOption("处决收尾"));
        host.add(new BooleanOption("右键实体 · 处决入口", "右键点生物也走处决链；关掉后右键只走原版交互。默认开。", () -> BaneConfig.swordInteractKill, v -> BaneConfig.swordInteractKill = v));
        host.add(new BooleanOption("收尾 · 硬移除（包/离开事件）", "收尾时补移除包 + EntityLeaveLevelEvent + 假玩家血量/经验包。默认开。", () -> BaneConfig.killFinishHard, v -> BaneConfig.killFinishHard = v));
        host.add(new BooleanOption("收尾 · 伪造死亡事件（危险）", "收尾后对非玩家目标 post 一次 LivingDeathEvent，让只监听死亡事件的模组也走收尾。默认关（会惊动其他模组）。", () -> BaneConfig.killFinishEcho, v -> BaneConfig.killFinishEcho = v));
        host.add(new CategoryOption("处决后移除包重播"));
        host.add(new BooleanOption("移除包节拍重播", "处决移除后按服务端 tick 的 1/2/3/5/8/13/21/34/55 重播原版移除包（128 id 一片），"
                        + "仅对仍处于 ERASED 或幽灵名单的目标发送；有队列上限、去重与每 tick 预算，换世界/停服清空。默认开。",
                () -> BaneConfig.removalReplay, v -> BaneConfig.removalReplay = v));
        host.add(new DoubleSliderOption("重播队列上限（目标数）", "默认 256（16~1024）。", () -> (double) BaneConfig.removalReplayMaxTargets, v -> BaneConfig.removalReplayMaxTargets = (int) Math.round(v), 16.0D, 1024.0D, 16.0D, true));
        host.add(new DoubleSliderOption("重播每 tick 包预算", "默认 8 包/tick（1~32）；每包最多 128 个实体 id。", () -> (double) BaneConfig.removalReplayPacketsPerTick, v -> BaneConfig.removalReplayPacketsPerTick = (int) Math.round(v), 1.0D, 32.0D, 1.0D, true));
        host.add(new CategoryOption("事务 / 事件门"));
        host.add(new BooleanOption("处决事务 · 合并 / 租约 / 1-5-20 tick 复核", "同一对象的多次命中合并进一个事务，记录尝试/合并次数与身份依据；尝试后 1/5/20 tick 复核实体表，最终写一行「战斗事务」动作台账。只观测/合并，不改变处决链本身；默认开。", () -> BaneConfig.executionTxn, v -> BaneConfig.executionTxn = v));
        host.add(new BooleanOption("事件门 · 全局旧档（摘全部第三方监听）", "关（默认·更安全）=按住剑时只摘“已交战目标根包”的事件监听，未交战模组与用户显式放行的命名空间保持注册；开=旧行为，摘真总线上全部第三方监听。目标回血/免死/加入/传送等仍由 12 类按目标事件监听拦截。", () -> BaneConfig.swordEventGateGlobal, v -> BaneConfig.swordEventGateGlobal = v));
        host.add(new CategoryOption("无穷湮灭（连锁）"));
        host.add(new BooleanOption("无穷湮灭（一刀一片）", "处决一个目标后，自动波及半径内的其他敌人（最多 16 个）", () -> BaneConfig.chainKill, v -> BaneConfig.chainKill = v));
        host.add(new DoubleSliderOption("无穷湮灭半径（格）", "1~16 格，默认 4", () -> BaneConfig.chainRange, v -> BaneConfig.chainRange = v, 1.0D, 16.0D, 0.5D, false));
        host.add(new CategoryOption("斩杀闪电（表现）"));
        host.add(new BooleanOption("斩杀闪电（纯视觉）", "手动处决时，目标位置劈下一道（不引燃、不伤害的）视觉闪电", () -> BaneConfig.slayLightning, v -> BaneConfig.slayLightning = v));
        host.add(new DoubleSliderOption("斩杀闪电概率（%）", "每次击杀劈闪电的概率（0=不劈，100=每次都劈；默认 35）", () -> (double) BaneConfig.slayLightningPercent, v -> BaneConfig.slayLightningPercent = (int) Math.round(v), 0.0D, 100.0D, 5.0D, false));
        host.add(new DoubleSliderOption("斩杀闪电间隔（毫秒）", "全局节流：连杀时最多多久劈一道（0=不限制；默认 1200）", () -> (double) BaneConfig.slayLightningMinMs, v -> BaneConfig.slayLightningMinMs = (int) Math.round(v), 0.0D, 5000.0D, 100.0D, false));
        host.add(new EnumOption<>("彩色闪电（颜色）",
                "斩杀闪电的配色：CYAN_VIOLET=青→紫→品红（推荐）/ VIOLET / BLUE / GOLD / RED / RAINBOW（彩虹）/ OFF=原版白闪电。只改颜色，形状与雷声保留。",
                () -> BaneConfig.lightningColor, v -> BaneConfig.lightningColor = v, BaneConfig.LightningColor.class));
        host.add(new CategoryOption("右键 · 全维度清除"));
        host.add(new BooleanOption("右键 = 全维度清除（含非生物）", "蓄力松开右键：先按原逻辑做半径斩杀，再对该维度所有已加载实体（等价于 /forge entity list 能列出的）分帧清除；含掉落物 / 箭 / 船 / 画 / 方块实体载体等非生物。"
                        + "§7真玩家与自家实体永不处理；关掉则退回原半径行为。", () -> BaneConfig.swordRightClickAll, v -> BaneConfig.swordRightClickAll = v));
        host.add(new DoubleSliderOption("全维度清除强度（0=普通 / 1=强）", "普通：每个生物只调一次处决，非生物 discard+purge，不复核。"
                        + "强：每批末复核；没清掉的目标自动升级到既有强杀链（清洁移除 → 压制阶梯 → 压制名单），聊天栏汇总「强杀升级 Z / 失败 W」。", () -> (double) BaneConfig.swordRightClickPower, v -> BaneConfig.swordRightClickPower = (int) Math.round(v), 0.0D, 1.0D, 1.0D, true));
    }
    // ------------------------------------------------------------------ 观测页（自检 › 观测）

    /** 只读观测页：原「攻击」页里的审计开关与血量诊断，统一收进「自检 › 观测」。 */
    public static void buildObservationPage(BaneConfigScreen host) {
        host.add(new LabelOption("§7本页是观测/诊断项：除「读陷阱定位」会写试探值并立即回填外，其余只读、不改变处决链。"));
        host.add(new CategoryOption("只读观测"));
        host.add(new BooleanOption("事件取消镜像", "关键事件被 HIGHEST 取消时记一条（不取消、不改事件）", () -> BaneConfig.eventCancelAudit, v -> BaneConfig.eventCancelAudit = v));
        host.add(new BooleanOption("datapack tag 哨兵", "启动后扫描 replace:true + bypasses_* 的可疑标签文件", () -> BaneConfig.tagSentinel, v -> BaneConfig.tagSentinel = v));
        host.add(new BooleanOption("tag 哨兵 · 正向面（底牌还在不在）", "按资源路径核对 4 个 bypasses_* 标签里 terminalbane:tb_death_card 还在不在（注册表直读；"
                        + "拿不到注册表记「未核」且不当通过），并核对伤害类型文件是否被删/换。只写台账/嫌疑板/聊天，不改数据包", () -> BaneConfig.tagSentinelPositive, v -> BaneConfig.tagSentinelPositive = v));
        host.add(new BooleanOption("Capability 审计", "记录实体/物品上挂载的 capability（只读）", () -> BaneConfig.capabilityAudit, v -> BaneConfig.capabilityAudit = v));
        host.add(new BooleanOption("Capability 分级（扩展面）", "判「目标是不是我方保护对象 × provider 是不是能影响血量/伤害/移除的形态」："
                        + "只台账 / 进嫌疑板 / 写「建议点名」（只建议不拒，不取消 attach）", () -> BaneConfig.capabilityAuditScore, v -> BaneConfig.capabilityAuditScore = v));
        host.add(new BooleanOption("事件对账", "固定 10 秒窗口对账事件投递与我方处理器执行；只记账/提示，不取消、不重投、不自动处置", () -> BaneConfig.eventArbiter, v -> BaneConfig.eventArbiter = v));
        host.add(new BooleanOption("引用身份校验", "比对玩家背包列表/同步数据 map 的对象身份（只读）", () -> BaneConfig.identityAudit, v -> BaneConfig.identityAudit = v));
        host.add(new BooleanOption("入口探针", "记录谁在调处决/接管/清场/对账登记（采样，不插字节码）", () -> BaneConfig.entryProbe, v -> BaneConfig.entryProbe = v));
        host.add(new CategoryOption("血量诊断"));
        host.add(new BooleanOption("多路对账（只读观测）", "对登记过的目标，同时用 getHealth / 反射直读字段 / 同步层三条路径读血量：不一致就记一条「对账」；"
                        + "顺便零成本定位「getter 读的是哪个字段」。对账本身只读；若开「读陷阱定位」，"
                        + "会在字段背离后短暂写试探值并回填（每目标只探一次），不是零写入", () -> BaneConfig.fieldReconcile, v -> BaneConfig.fieldReconcile = v));
        host.add(new BooleanOption("读陷阱定位（试探值）", "只在「多路对账」发现「getHealth 与所有字段都不一致」时触发：写 cur±1 → 读 getter 看是否跟随 →"
                        + "立即回填原值，用来定位真正的血量字段/同步槽。只探数字字段，跳过时间/坐标类字段；净副作用为零", () -> BaneConfig.readTrap, v -> BaneConfig.readTrap = v));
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
        host.add(new ButtonOption("刷新", "重新读战报台账并刷新本页（不重置记录）", "刷新", b -> {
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
        // 【修654】性能一屏：FPS / tick 间隔 / 我方分项耗时（都来自哨兵自己的计数器，不依赖日志）。
        host.add(new CategoryOption("性能 · 本局实时"));
        host.add(new LabelOption("FPS=" + com.terminalbane.client.FpsSampler.clientFps()
                + "（-1 = 还没采到；agent/mod 两侧都会写 fps 文件）"));
        host.add(new LabelOption("tick 间隔：均" + com.terminalbane.core.LagLedger.avgMs()
                + "ms｜峰" + com.terminalbane.core.LagLedger.peakMs()
                + "ms｜样本" + com.terminalbane.core.LagLedger.sampleCount()
                + "（50ms = 20TPS；这是间隔不是耗时）"));
        host.add(new LabelOption(shorten(com.terminalbane.core.Prof.line())));
        host.add(new LabelOption(shorten(com.terminalbane.core.Qos.line())));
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
        host.add(new ButtonOption("清屏模式（J 键）", "开启后：别的模组弹出来的界面、以及挡在屏幕上的第三方信息条一律消失（原版界面和我们自己的菜单照常）", "开/关", b -> {
                    com.terminalbane.client.ScreenPurge.toggle();
                    b.setMessage(net.minecraft.network.chat.Component.literal(
                            com.terminalbane.core.BaneConfig.screenPurge ? "§a已开" : "§c已关"));
                }));
        host.add(new ButtonOption("刷新", "重新读一遍（agent 侧计数为实时值）", "刷新", b -> {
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
        host.add(new LabelOption("§7参照「全知之刃」的 ProtectList 护体思路：对带剑的你做 §f读取层 / 移除层 / 硬免疫§7 三处加固。§8原有金身（免伤/免死/回血/清负面）仍由「总开关」页管。"));
        host.add(new CategoryOption("持剑神躯 · 读取层 / 移除层"));
        host.add(new BooleanOption("持剑神躯（总开关）", "带剑（含背包、10 秒宽限）时启用下面整套“神躯”防护", () -> BaneConfig.holderWard, v -> BaneConfig.holderWard = v));
        host.add(new BooleanOption("读取锚定（血量 / 生死判定）", "血量读作 ≥1；isAlive=true；isDeadOrDying=false；死亡计时恒 0（治“面板外破防 / 假死 / 读作 0 判死”）", () -> BaneConfig.holderWardRead, v -> BaneConfig.holderWardRead = v));
        host.add(new BooleanOption("移除闸（不许被清场 / 踢出世界）", "玩家的 setRemoved / setLevelCallback 一律取消（正常死亡 KILLED 仍放行）", () -> BaneConfig.holderWardNoRemove, v -> BaneConfig.holderWardNoRemove = v));
        host.add(new BooleanOption("硬免疫（连 /kill 也免疫）", "isInvulnerableTo=true（虚空仍可跳、不会死）；格挡 / 碰剑者死等挂钩不受影响", () -> BaneConfig.holderWardInvuln, v -> BaneConfig.holderWardInvuln = v));
        host.add(new CategoryOption("神躯 · 自检 / 免死反制 / 档案"));
        host.add(new BooleanOption("神躯·免死反制（死亡界面/重生链）", "带剑时拦下死亡；死亡界面被接管/假死界面 ⇒ 强关；久濒死 ⇒ 发一次重生请求（逃生阀）", () -> BaneConfig.wardDeathGuard, v -> BaneConfig.wardDeathGuard = v));
        host.add(new BooleanOption("真死界面也吞掉（持剑）", "默认开：只要此刻手里/背包里有我方剑，连服务端确认的真死界面也一并关闭，并把血钉回、不自动重生（服务端 die 同步被否决）。"
                        + "§7关 = 服务端真死时正常显示死亡界面，保留重生入口。"
                        + "§c联机到未装本模组的服务器时，若服务端已判死，吞界面可能让你卡在无界面状态；遇到就关掉。", () -> BaneConfig.swallowRealDeath, v -> BaneConfig.swallowRealDeath = v));
        host.add(new BooleanOption("档案哨兵（存档层）", "玩家关键档案（血/位/物品/经验/维度/剑数）基线＋每分钟比对，异常即台账告警", () -> BaneConfig.profileSentinel, v -> BaneConfig.profileSentinel = v));
        host.add(new BooleanOption("傀儡/宠物轻神躯（含剑御傀儡）", "读取层＋移除层外扩：剑御傀儡与被驯服宠物不吃「数据/移除」类架空（默认开）", () -> BaneConfig.puppetWard, v -> BaneConfig.puppetWard = v));
        host.add(new BooleanOption("剑御傀儡·哨兵重建", "登记剑御傀儡；被全清场/移除后自动重建（最快 1s 内回来；默认开）", () -> BaneConfig.wardenKeeper, v -> BaneConfig.wardenKeeper = v));
    }


    public static void buildDefensePage(BaneConfigScreen host) {
        host.add(new StatusOption(() -> com.terminalbane.core.DefensePolicy.status(
                net.minecraft.client.Minecraft.getInstance().player)));
        host.add(new BooleanOption("防御总开关（带剑生效）", "身上带着「元设定权柄」时才触发防御", () -> BaneConfig.defenseEnabled, v -> BaneConfig.defenseEnabled = v));
        host.add(new CategoryOption("金身 · 生存"));
        host.add(new BooleanOption("免饥饿", "持剑时饥饿值恒满（不饿、可自然回血）", () -> BaneConfig.hungerFree, v -> BaneConfig.hungerFree = v));
        // 【修381】回血速度紧跟它的开关（带剑回血这一组：免饥饿 → 回血速度）；顺带补回缩进
        host.add(new DoubleSliderOption("回血速度 /tick", "0~2，默认 0.5；0=不回血", () -> (double) BaneConfig.regenPerTick, v -> BaneConfig.regenPerTick = v.floatValue(), 0.0D, 2.0D, 0.05D, false));
        host.add(new CategoryOption("反伤 · 免疫"));
        host.add(new BooleanOption("「源初否定」碰剑者死", "金身挡下伤害时，反杀攻击你的生物（非玩家；受友军保护的不杀）", () -> BaneConfig.reflectSlay, v -> BaneConfig.reflectSlay = v));
        host.add(new BooleanOption("持续清负面效果", "中毒 / 凋零 / 饥饿 / 反胃 / 缓慢 / 虚弱 / 挖疲 / 失明 / 黑暗", () -> BaneConfig.clearEffects, v -> BaneConfig.clearEffects = v));
        host.add(new BooleanOption("免摔 / 免燃 / 免溺水", "fallDistance 归零 + 火灭 + 补氧", () -> BaneConfig.fallFireImmune, v -> BaneConfig.fallFireImmune = v));
    }

    // ================================================================== 【车45DK · 修582】哨兵矩阵 / 嫌疑与点名

    /**
     * 【车45DK · 修582（N5）】哨兵矩阵页：把各哨兵/降载的**自证行**汇成一页（只读）。
     * <p>定位：一屏看清「谁在跑、谁在降载」。降载开关在「全开」页（{@code loadShedEnabled}）。
     */
    public static void buildSentinelMatrixPage(BaneConfigScreen host) {
        host.add(new CategoryOption("哨兵矩阵 · 心跳与降载（读自检行）"));
        host.add(new LabelOption("§7一行一哨兵；数值随对局增长。§8「降载中」=堆≥90%时自动跳过重活（LoadShed）。"
                + "§7其余自证行在「取证」页。"));
        host.add(new LabelOption("§f" + com.terminalbane.core.LoadShed.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ResourceSentry.summary()));
        host.add(new LabelOption("§f" + com.terminalbane.core.TickSentry.summary()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ClientSentry.summary()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ThirdPartyThreadWatch.summary()));
        host.add(new LabelOption("§f" + com.terminalbane.core.CounterLevel.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.ServiceLedger.line()));
        host.add(new LabelOption("§f" + com.terminalbane.core.MixinPresence.line()));
        host.add(new LabelOption("§8↓ 反制/取证类哨兵（16 行）在「取证」页。"));
    }

    /**
     * 【车45EX · 修614】**哨兵矩阵 II**：矩阵页原 26 行（≈572px，手机一屏放不下、要滑）
     * ⇒ 把「反制/取证类哨兵」拆到本页；两页各自都在一屏内。
     */
    public static void buildSentinelMatrix2Page(BaneConfigScreen host) {
        host.add(new CategoryOption("哨兵矩阵 II · 反制 / 取证（读自检行）"));
        host.add(new LabelOption("§7本页与「心跳」页同源（都是实时自检行），只是拆开显示。"));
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
        // 【tbred B1】数据面：底牌 bypass 面（扫/疑/缺/未核）+ 最近一轮归因
        host.add(new LabelOption("§f" + com.terminalbane.core.DatapackTagSentinel.line()
                + "｜数据面=" + com.terminalbane.core.DatapackTagSentinel.lastSummary()));
        // 【tbred B2】扩展面：Capability 分级计数（记/种/疑/挂）
        host.add(new LabelOption("§f" + com.terminalbane.core.CapabilityAudit.line()
                + "｜建议点名=" + com.terminalbane.core.CapabilityAudit.adviceCount()));
        host.add(new LabelOption("§f" + com.terminalbane.core.EventArbitration.line()));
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
     * 【修415 · 取长补短】审计规则页（吸收对手模组 1.1 {@code RuleConfigManager + RuleConfigurationGUI} 的思路：
     * 把"检测/防护规则"集中成一页可配置清单，而不是散在各页）。
     *
     * <p>每项规则都能**单独关**（=它的 ActionMode 只有"开/关"两种，够用且不会误配）；
     * 末尾一行是**实时战果**（各审计线的命中数），呼应它 GUI 里的规则风险分级展示。
     */


    // ------------------------------------------------------------------ 页 3：强化



    // ------------------------------------------------------------------ 页 4：追猎

    public static void buildHuntPage(BaneConfigScreen host) {
        host.add(new CategoryOption("类型追猎"));
        host.add(new BooleanOption("「叙事删除」复活压制（类型追猎）", "被处决过的实体类型：60 秒内在处置点附近（半径内）新出现的个体直接被拦截", () -> BaneConfig.typeHunt, v -> BaneConfig.typeHunt = v));
        host.add(new DoubleSliderOption("追猎半径（格）", "16~128 格，默认 64；处决过的类型在范围内新出现会被拦截", () -> BaneConfig.typeHuntRadius, v -> BaneConfig.typeHuntRadius = v, 16.0D, 128.0D, 8.0D, true));
        // 第31轮修33：通用压制 / 反击阶梯（不认名字、不看 mod，只看"是不是我刚处决过的那个实体"）
        host.add(new CategoryOption("压制链（越打越狠）"));
        host.add(new BooleanOption("「永寂宣告」压制到底", "被处决了却没死透/又被加回来的实体（按 UUID 认）→ 压制期内持续按阶梯处理：拆无敌→剥正面效果→压血量上限→写血0→die→setRemoved→全维度容器深摘→断开骑乘。每被救回 3 次升一级", () -> BaneConfig.suppressKill, v -> BaneConfig.suppressKill = v));
        host.add(new BooleanOption("「权限凌驾」因果反噬（谁打我我打谁）", "对我造成过伤害的实体也进压制名单（同样是那套阶梯）；纯按「它打了我」判定，没有任何名字/名单", () -> BaneConfig.retaliateLadder, v -> BaneConfig.retaliateLadder = v));
        host.add(new BooleanOption("压制到“真的消失”为止", "§7原来的压制期是固定秒数（到点放手，对手往往又冒出来）。开了本项：过期不放手，"
                        + "只要它还在就每轮续 3 秒；连续 3 秒完全看不到它 = 真消失 → 报“压制成功”并放行。"
                        + "§7兜底：单个目标最多粘 10 分钟（不会永久锁死名单）", () -> BaneConfig.suppressUntilGone, v -> BaneConfig.suppressUntilGone = v));
        host.add(new BooleanOption("「模因终焉」越打越多就灭它全族", "专治“怎么都杀不死、还越打越多”的类型："
                        + "阶梯爬到 L5、或 60 秒内被清 8 次仍在刷 ⇒ 把该类型拉进“类型清场”："
                        + "§7全维度全灭 + 「加入世界」直接拒绝（优先于“不打动物/命名生物”的安全阀）+ 每 tick 清理，"
                        + "5 分钟有效（命中续期）。§7判据仍客观：这个类型是我们亲手处决过的。", () -> BaneConfig.typeConsecrate, v -> BaneConfig.typeConsecrate = v));
        host.add(new CategoryOption("处决点封禁（邻接豁免 + 下一 tick 扫尾）"));
        host.add(new BooleanOption("处决点封禁", "处决收尾登记处决点：同 EntityType 或同精确类的非豁免新副本在一 tick 内被扫尾、"
                        + "窗口内拒绝加入/扫尾/冻结；登记时已在场的同族（上限 64）记入豁免，不误伤围观同类。默认开。",
                () -> BaneConfig.killSiteSeal, v -> BaneConfig.killSiteSeal = v));
        host.add(new DoubleSliderOption("处决点封禁半径（格）", "默认 12 格（2~32）。", () -> BaneConfig.killSiteSealRadius, v -> BaneConfig.killSiteSealRadius = v, 2.0D, 32.0D, 1.0D, false));
        host.add(new DoubleSliderOption("处决点封禁时长（毫秒）", "默认 30000ms（1000~600000）。", () -> (double) BaneConfig.killSiteSealTtlMs, v -> BaneConfig.killSiteSealTtlMs = (int) Math.round(v), 1000.0D, 600000.0D, 1000.0D, true));
        host.add(new DoubleSliderOption("处决点扫尾每 tick 上限", "默认 4 个目标/tick（1~16）。", () -> (double) BaneConfig.killSiteSealSweepPerTick, v -> BaneConfig.killSiteSealSweepPerTick = (int) Math.round(v), 1.0D, 16.0D, 1.0D, true));
    }

    // ------------------------------------------------------------------ 页 5：神剑

    public static void buildSwordPage(BaneConfigScreen host) {
        host.add(new CategoryOption("耐久与光环"));
        host.add(new BooleanOption("永不磨损", "剑的耐久始终满（每 20 tick 修复）",
                () -> BaneConfig.unbreakableSword, v -> BaneConfig.unbreakableSword = v));
        host.add(new BooleanOption("持剑光环", "持剑时自动获得：力量V / 速度II / 抗性III / 夜视 / 幸运V（无粒子）",
                () -> BaneConfig.buffAura, v -> BaneConfig.buffAura = v));
        host.add(new BooleanOption("剑·溢出属性（五维 +∞）",
                "主手持有本剑时，攻击伤害 / 攻击速度 / 幸运 / 实体交互距离 / 方块交互距离五个属性全部 +∞"
                        + "（原版/Forge 各自上限：伤害 2048、攻速 1024、幸运 1024、距离 1024）。"
                        + "§7关闭即恢复普通剑属性；物品栏中不持有时不生效。",
                () -> BaneConfig.swordOverflowAttributes, v -> BaneConfig.swordOverflowAttributes = v));
        host.add(new CategoryOption("附魔"));
        host.add(new BooleanOption("满配附魔",
                "剑自动补满：锋利/亡灵/节肢/击退/火焰/抢夺/耐久/修补/横扫（10 级、无视上限）。"
                        + "§7关掉「满配附魔」不会清掉你自己附的魔（见下一项「保留玩家附魔」）。",
                () -> BaneConfig.swordEnchants, v -> BaneConfig.swordEnchants = v));
        host.add(new BooleanOption("保留玩家附魔",
                "开着：附魔台/铁砧/指令给剑附的魔照常保留并生效（默认开）。"
                        + "§7关掉＝切回旧行为：满配附魔关闭时，把剑上的附魔一并清掉。",
                () -> BaneConfig.swordKeepEnchants, v -> BaneConfig.swordKeepEnchants = v));
        host.add(new BooleanOption("附魔光效（会挡星空）",
                "原版的附魔紫光（glint）。§7默认关——紫光会盖在剑身星空上。"
                        + "§7附魔本身一直生效，这一项只管“显不显示光效”。",
                () -> BaneConfig.swordGlint, v -> BaneConfig.swordGlint = v));
        host.add(new CategoryOption("剑典 · 概念武装"));
        host.add(new BooleanOption("剑·底层重定义（∞速度 + 一切方块掉落）",
                "拿剑挖任何方块都瞬破且都掉落（石头、矿也能挖下来）。"
                        + "§7关掉恢复原版剑的挖掘手感（只有蜘蛛网/植物之类能挖）。",
                () -> BaneConfig.swordOmniTool, v -> BaneConfig.swordOmniTool = v));
        host.add(new BooleanOption("剑·自我本源（掉出去的剑不会没）",
                "剑不小心丢出去：爆不掉、烧不掉、仙人掌扎不掉，且右键清场时不会把自己的剑清掉。"
                        + "§7关掉恢复普通物品规则。",
                () -> BaneConfig.swordDropGuard, v -> BaneConfig.swordDropGuard = v));
        host.add(new BooleanOption("剑·因果断绝（射来的箭弹回去）",
                "持剑时把 10 格内射来的箭 / 雪球 / 药水原路弹回，且弹回去的算你的伤害。",
                () -> BaneConfig.swordArrowReflect, v -> BaneConfig.swordArrowReflect = v));
        host.add(new BooleanOption("「虚妄成真」处决必掉",
                "处决「写 0 血仍读回 > 0」的架空目标时，手动补跑一遍掉落表与经验（专治「被打死却不掉东西」；正常死亡的目标不会多掉）。",
                () -> BaneConfig.swordForceDrop, v -> BaneConfig.swordForceDrop = v));
        host.add(new LabelOption("§7以上对「背包 / 手持」中的剑自动生效；附魔台 / 铁砧 / 指令附魔都可以，附魔不会掉（除非关掉「保留玩家附魔」）。"));
    }



    // ------------------------------------------------------------------ 页 25：附魔（第32轮修83）
    /** 【第32轮修83】「剑可以被附魔」：附魔保留 / 满配附魔 / 光效 三项。 */


    // ------------------------------------------------------------------ 页 26：全返回（第32轮修92）
    /** 【第32轮修92】「全返回」开关：agent 侧结构全返回 + 热重载触发（剑的控制台里直接开）。 */
    public static void buildAllReturnPage(BaneConfigScreen host) {
        host.add(new CategoryOption("开关（全局全返回开启时自动打开）"));
        host.add(new BooleanOption("结构全返回（Agent 侧）", "命中「目标」类里的 void / boolean 方法 → 恒返回默认值（跳过 init/register/creative/spawn/loot/config 关键词方法）。"
                        + "§7全局全返回开启时，启动会自动打开本项；关掉会清空目标列表（=立即撤销全部显式目标）。"
                        + "§7改完 10 秒内 agent 热重载；已加载的类会在就绪后重写生效。", () -> AgentBridge.allReturnStructural(), v -> {
                    AgentBridge.setAllReturnStructural(v);
                    if (!v) {
                        AgentBridge.setStructuralTargets("");
                        AgentBridge.touchReload();
                    }
                }));
        host.add(new LabelOption("§7目标（类名子串，逗号分隔）：§f"
                + (AgentBridge.structuralTargets().isEmpty() ? "（空 = 不打任何类）" : AgentBridge.structuralTargets())
                + "§7写法：改 §f" + AgentBridge.CFG_PATH + "§7 的 §fstructuralTargets=§7（填类名子串，逗号分隔）。"));
        host.add(new ButtonOption("触发 agent 重载（≤10 秒）", "刷新 agent 配置文件的 mtime，让 10 秒轮询重载配置；已经加载的类不会因此立刻重写，要立即重写请用下方「立即对已加载目标生效」。", "触发重载", b -> AgentBridge.touchReload()));
        // 【修1289】点名即生效：上面的"重载"只是刷新配置，真正让已加载类变哑火的是 agent 的
        //   "封印急救重写"（原来是名单 diff 或就绪时触发）。这个按钮直接走内存通道喊它一次。
        host.add(new ButtonOption("立即对已加载目标生效", "不等 10 秒轮询：直接让 agent 按当前「目标」名单把已经加载的命中类重写一遍"
                        + "（走同一套分批/上限；详见 agent 日志）。", "立即生效", b -> AgentBridge.applyStructuralNow("K界面")));
        // 【修1292】整族封印：按基类+子类一起 retransform —— 一次封一族。
        host.add(new ButtonOption("整族封印 · 准星目标", "取准星实体 → 向上找到它所在模组的基类 → 把该基类及所有已加载子类写进「目标」并立即重写。"
                        + "§7结构全返回按类匹配，点名基类只封基类本身；这个按钮一把封掉整个家族（上限 64 类）。", "整族封印", b -> {
                    String msg = sealCrosshairFamily();
                    try {
                        net.minecraft.client.Minecraft mcF = net.minecraft.client.Minecraft.getInstance();
                        if (mcF != null && mcF.player != null) {
                            mcF.player.displayClientMessage(
                                    net.minecraft.network.chat.Component.literal(msg), false);
                        }
                    } catch (Throwable ignored) {
                        
                    }
                }));
        host.add(new LabelOption("§7字节源：§f" + com.terminalbane.core.RuntimeBytes.line()));
        host.add(new LabelOption("§7" + AgentBridge.statusText()));
    }

    /**
     * 【修1292】整族封印（准星目标）：取准星实体 → 沿父类链找到第一个"非框架类"的基类 →
     * 让 agent 把该类及所有已加载子类一起封掉。
     *
     * <p>为什么要"向上找基类"：直接封实体自己的类只覆盖那一个类；对手的 Boss/怪物通常共享一个
     * 模组基类（例如 {@code entities.base.BossEntity}），封基类+子类才是"整族"。
     *
     * @return 一行给玩家看的结果
     */
    public static String sealCrosshairFamily() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return "§c没有玩家";
            }
            // 用 hitResult 而不是 crosshairPickEntity：与 AnyEntityAttackClient 的既有写法一致，
            //   也避免不同映射下字段名差异。
            net.minecraft.world.entity.Entity e = mc.hitResult instanceof net.minecraft.world.phys.EntityHitResult ehr
                    ? ehr.getEntity() : null;
            if (e == null) {
                return "§c准星没有对准实体";
            }
            if (e == mc.player) {
                return "§c目标是自己";
            }
            Class<?> top = e.getClass();
            for (Class<?> k = top.getSuperclass(); k != null && !frameworkClass(k.getName()); k = k.getSuperclass()) {
                top = k;
            }
            String cls = top.getName();
            if (frameworkClass(cls)) {
                return "§c目标是原版/框架类，不封：" + cls;
            }
            int n = AgentBridge.sealFamily(cls);
            if (n > 0) {
                return "§b[终端禁令]§r 整族封印：§e" + cls + "§r（家族 " + n + " 类）⇒ 已登记并立即重写";
            }
            if (n == 0) {
                return "§e[终端禁令]§r 整族封印：§e" + cls + "§r 没有可封的已加载子类";
            }
            if (n == -2) {
                return "§c[终端禁令] 整族封印：基类尚未加载：" + cls + "（让目标出现后再点一次）";
            }
            return "§c[终端禁令] 整族封印失败（agent 未挂或拒调用）";
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("BanePages.sealCrosshairFamily", t);
            return "§c整族封印异常：" + t.getClass().getSimpleName();
        }
    }

    /** 【修1292】框架/我方类判据（纯类名前缀，不加载类）。 */
    private static boolean frameworkClass(String name) {
        return name == null
                || name.startsWith("net.minecraft.")
                || name.startsWith("net.minecraftforge.")
                || name.startsWith("cpw.mods.")
                || name.startsWith("com.mojang.")
                || name.startsWith("java.")
                || name.startsWith("javax.")
                || name.startsWith("com.terminalbane.");
    }

    // ------------------------------------------------------------------ 页：常用（修719）
    /** 【修719】常用开关聚合页：把最常改的几组集中一屏，手机上少翻页。 */
    public static void buildRecentPage(BaneConfigScreen host) {
        host.add(new CategoryOption("全返回"));
        host.add(new BooleanOption("全返回开关（全局一键）", "§a全局全返回§r：开＝一键对所有已加载外部模组类（含隐藏类）结构全返回并立即生效；"
                        + "关＝恢复所有被自动改写的类并清空显式结构目标。"
                        + "§7不经过「反制 › 回响」页的全局软空壳（它需单独开；关闭本开关会顺带清掉它）；G 键/控制器右键同语义。"
                        + "§e若发现某模组异常（如生物 0 血），按同一键关闭即恢复（无需重启）。", () -> BaneConfig.allReturnEnabled, v -> {
            com.terminalbane.core.AllReturnActions.setEnabled(v, "K界面(常用页)");
            host.reloadCurrent();
        }));
        host.add(new LabelOption("§7档位（H 键循环）：§f" + com.terminalbane.core.AllReturn.levelLabel()));
        host.add(new ButtonOption("循环全返回档位", "当前：" + com.terminalbane.core.AllReturn.levelLabel()
                        + "§8｜点一次循环 1→2→3→4→1（游戏内：H；开关：G；剑左右键均已接入）", "循环切换档位", b -> {
            com.terminalbane.core.AllReturn.cycleLevel();
            try {
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
            host.reloadCurrent();
        }));
        host.add(new BooleanOption("结构全返回（按名单点名生效）", "只对名单里点名的类生效的『方法一律直接返回默认值』；关掉会清空目标列表（等于立即撤销全部）。"
                        + "§7全局全返回（控制器右键/G 键）开时也会把 agent allReturnStructural 置 true，"
                        + "但不会把全部第三方/自动目标写进名单；本项只管显式名单。", () -> AgentBridge.allReturnStructural(), v -> {
                    AgentBridge.setAllReturnStructural(v);
                    if (!v) {
                        AgentBridge.setStructuralTargets("");
                        AgentBridge.touchReload();
                    }
                }));
        host.add(new LabelOption("§7targets：§f" + (AgentBridge.structuralTargets().isEmpty()
                ? "（空）" : AgentBridge.structuralTargets())));

        host.add(new CategoryOption("自愈 / 不死收容（P0）"));
        host.add(new LabelOption("§7" + com.terminalbane.core.NeutralizeSession.line()));
        host.add(new LabelOption("§7" + com.terminalbane.core.ExtinctionStore.line()));
        host.add(new LabelOption("§7" + com.terminalbane.core.KeepAliveSever.line()
                + "｜" + com.terminalbane.core.KeepAliveSever.fieldScanLine()));
        host.add(new ButtonOption("清除灭绝与自愈类名单", "等同 /tbk unban：清空类型/类/命名空间/包/自愈类/玩家名单（自愈类 24h 记录一并清；渲染/可见性 1~2 秒内还原）", "清除名单", b -> {
            try {
                com.terminalbane.core.ExtinctionStore.clear();
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
            host.reloadCurrent();
        }));

        host.add(new CategoryOption("假玩家 / 归零兽"));
        host.add(new BooleanOption("假玩家·无敌+渲染保护", "关掉后假玩家能被当活靶打，也不再兜底自绘", () -> BaneConfig.fakeHolderInvulnerable, v -> BaneConfig.fakeHolderInvulnerable = v));
        host.add(new LabelOption("§7归零兽：§f" + com.terminalbane.entity.AnnihilationBeast.statusLine()));

        host.add(new CategoryOption("性能"));
        host.add(new BooleanOption("冻结动画纹理", "低帧止血：水/岩浆/火焰/模组动画不再逐帧上传。", () -> BaneConfig.freezeAnimatedTextures, v -> BaneConfig.freezeAnimatedTextures = v));

        host.add(new CategoryOption("清包（证据化）"));
        host.add(new BooleanOption("拦截后清包", "只清“第三方刚写进背包”的物品（60 秒证据）", () -> BaneConfig.itemQuarantine, v -> BaneConfig.itemQuarantine = v));
        host.add(new LabelOption("§7保留名单：§f" + BaneConfig.itemQuarantineKeep + "§7（* = 全部放行）"));
        host.add(new LabelOption("§7" + com.terminalbane.core.ItemQuarantine.line()));

        host.add(new CategoryOption("最近 agent 写入（台账）"));
        host.add(new LabelOption("§7" + recentAgentWrites(8)));
    }

    /** 读 agent 开关台账尾部 n 行（读不到给“-”）。 */
    private static String recentAgentWrites(int n) {
        try {
            java.io.File f = new java.io.File("/storage/emulated/0/FCL/terminalbane-agent-switch-ledger.txt");
            if (!f.isFile()) {
                return "（无台账）";
            }
            java.util.List<String> lines = java.nio.file.Files.readAllLines(f.toPath(),
                    java.nio.charset.StandardCharsets.UTF_8);
            int from = Math.max(0, lines.size() - n);
            StringBuilder b = new StringBuilder();
            for (int i = from; i < lines.size(); i++) {
                b.append(lines.get(i)).append('\n');
            }
            return b.toString();
        } catch (Throwable t) {
            return "（读取失败：" + t + "）";
        }
    }

    // ------------------------------------------------------------------ 页 27：手段（第32轮修95）
    /** 【第32轮修95】把「之前的手段」收进一页：顽固清扫 / agent 自保护 / 命令哑火 / 屏幕白闪抑制。 */
    public static void buildMeansPage(BaneConfigScreen host) {
        host.add(new CategoryOption("底层否决"));
        host.add(new BooleanOption("「底层否决」顽固三连扫（值/旗标/集合）", "组合拳：被处决 / 被连坐的目标 ——"
                        + "①把“数值等于旧血量”的字段改写 0；②它自己类的 boolean 旗标全置 false；"
                        + "③把它从自己类的静态存活名单里摘掉。"
                        + "§7只扫 mod 自己的类层级（不动原版字段），玩家永远跳过。", () -> BaneConfig.stubbornScrub, v -> BaneConfig.stubbornScrub = v));
        host.add(new CategoryOption("agent 面"));
        host.add(new BooleanOption("agent 自保护（防别人改我们的防线）", "任何第三方对 §bcom.terminalbane.*§7 的重定义 / 重转换一律拒绝（agent 级）——"
                        + "§7对手想用同样的 agent / 字节码手段反手改我们时，改不动。", () -> AgentBridge.getBool("protectSelf", true), v -> AgentBridge.setBool("protectSelf", v)));
        host.add(new CategoryOption("事件面"));
        host.add(new BooleanOption("命令使其失效（第三方取消命令 → 使其失效）", "把任何人调用 §bCommandEvent.setCanceled§7 的行为在字节码层哑火 —— /say 等命令不再被第三方吞掉。"
                        + "§7配合 mod 侧「命令解锁」双保险；对本局已加载的类需重启才生效。", () -> AgentBridge.getBool("blockCommandCancel", true), v -> AgentBridge.setBool("blockCommandCancel", v)));
        host.add(new BooleanOption("屏幕白闪抑制（全屏白覆盖 → 使其失效）", "对手会把整个屏幕刷成白色时：把任何 ScreenFlash 类的 §bsetScreenFlash§7 调用在字节码层哑火 ⇒ 白闪不再出现。"
                        + "§7判据 = 类名 / 方法名模式（不点名任何 mod）；对新加载的类生效（建议重启一次）。", () -> AgentBridge.getBool("screenFlashGuard", true), v -> AgentBridge.setBool("screenFlashGuard", v)));
        host.add(new LabelOption("§7后三项走 agent（terminalbane-agent.properties），改完 10 秒内热重载；"
                + "§7若“已加载的类”不受影响，重启一次游戏即全部生效。"));
    }


    // ------------------------------------------------------------------ 页 28：剑技（第32轮修101）
    /** 【第32轮修101】通用做法的加强剑手段：底层重定义 / 自我本源 / 因果断绝。 */



    // 【修278】剑技II 已删（锁定目标=纯辅助下线；处决必掉 → 剑典）

    // 【修278】剑技III 已删（信息归寂=纯便利下线）

    // ------------------------------------------------------------------ 页 31：底层（第32轮修105）
    /** 【第32轮修105】通用做法的对抗/底层：幽灵渲染隐藏 / 封锁第三方 Unsafe / 封印急救。 */
    public static void buildLowLevelPage(BaneConfigScreen host) {
        host.add(new CategoryOption("幽灵渲染"));
        host.add(new BooleanOption("幽灵渲染隐藏（残留/重加的模型不再画）", "被处决过的目标若还在客户端渲染（残影 / 被重加），直接取消它的实体渲染 + 名牌（判据 = 我们登记过的幽灵名）。", () -> BaneConfig.ghostRenderHide, v -> BaneConfig.ghostRenderHide = v));
        host.add(new ButtonOption("⚡ 触发 agent 重载（≤10 秒）", "刷新 agent 配置文件的 mtime，让 10 秒轮询重载 sealTargets 配置；要立即重写已加载类，请用「底层代码 › 全返回」页的「立即对已加载目标生效」。", "触发重载", b -> {
            AgentBridge.touchReload();
            b.setMessage(Component.literal("§a已请求 agent 重载（看 agent 日志）"));
        }));
        host.add(new CategoryOption("实验（默认关）"));
        host.add(new BooleanOption("封锁第三方 Unsafe（实验，默认关）", "把第三方类里获取 Unsafe 的两个入口（getUnsafe() 调用 / theUnsafe 字段读取）哑火。"
                        + "§c默认关：有的 mod 正当使用 Unsafe，开启后可能让它崩（对之后加载的第三方类生效）。", () -> AgentBridge.getBool("blockThirdPartyUnsafe", false), v -> AgentBridge.setBool("blockThirdPartyUnsafe", v)));
        host.add(new LabelOption("§7用法：编辑 properties 的 sealTargets=com/xxx/Foo#bar → 保存/重载 → 10 秒内 agent 日志出现「封印急救：…」；删除条目 = 当场恢复。"));
    }


    // 【修278】剑技IV 空壳页已删（277 删命中碎片/守卫光球后）

    // ------------------------------------------------------------------ 页 34：剑技V（第32轮修114）
    /** 【第32轮修114】新页：剑技V —— 蓄力时序删去斩（按住右键 = 举剑 + 时序删去；松开 = 发动）。 */

    // ------------------------------------------------------------------ 页 34：攻防（第32轮修148；第32轮修159 拆分）
    /** 【第32轮修148/159】通用做法的模组攻防手段：死循环 / 反射链 / attach / 原版类审计 / 实体表放行。（进阶 5 开关见【容器】页） */
    public static void buildGuardTechPage(BaneConfigScreen host) {
        host.add(new CategoryOption("循环 / 反射调用 / attach"));
        host.add(new BooleanOption("「逻辑坍缩」死循环拦截（无出口回环→打破）", "参考通用做法 InfiniteLoopInterceptor（等长版）：对「来自 mods 目录的第三方类」扫描出"
                        + "“无任何出口”的死循环 → 就地等长改写（GOTO→返回默认值 / 条件跳转→直行），"
                        + "恶意死循环再也卡不住游戏。§7不改原版 / 框架 / 我们的类；加载期生效（对新加载的类）。", () -> AgentBridge.getBool("interceptWhile", true), v -> AgentBridge.setBool("interceptWhile", v)));
        host.add(new BooleanOption("「观测否决」拦截反射调用", "forName/theUnsafe→使其失效：参考通用做法 ClassProtected 规则库（等长版）：对第三方类里的"
                        + "“Class.forName(\"java.lang.Runtime\"/\"sun.misc.Unsafe\"/\"…VirtualMachine\")”入口、"
                        + "“getDeclaredField(\"theUnsafe\")”链、以及“\"halt\"/\"loadAgent\" 字符串 + getMethod + invoke”反射链，"
                        + "把关键调用点就地哑火（返回 null）—— 反射 exit / halt / Unsafe / attach 攻击链直接断掉。"
                        + "§7只打“精确到字面量”的危险名；不碰正常反射。", () -> AgentBridge.getBool("reflectGuard", true), v -> AgentBridge.setBool("reflectGuard", v)));
        host.add(new BooleanOption("attach 链拦截", "JavaAgent 附加 / 装 agent → 使其失效：参考通用做法 JavaAgent Attach 防护：对第三方类里对"
                        + "“com.sun.tools.attach.VirtualMachine.attach / loadAgent / loadAgentLibrary / loadAgentPath”的"
                        + "直接调用 → 调用点哑火（对方没法往 JVM 里附加 / 装 agent）。§7纯 JDK 类名判据，无 mod 名单；随 agent 生效。", () -> AgentBridge.getBool("attachGuard", true), v -> AgentBridge.setBool("attachGuard", v)));
        host.add(new CategoryOption("原版类与实体表"));
        host.add(new BooleanOption("原版类审计（net.minecraft.* 引用非框架类 → 记日志）", "参考通用做法 ReplaceClass 的检测面：原版类（net.minecraft.*）加载时，"
                        + "若常量表里出现“非框架类”引用（= 被第三方改写 / 注入 / 整体替换的强迹象）→ 记一条日志"
                        + "（审计 / 情报；不改字节）。§7默认开，可关。", () -> AgentBridge.getBool("vanillaRefAudit", true), v -> AgentBridge.setBool("vanillaRefAudit", v)));
        host.add(new BooleanOption("实体表保护·允许通过", "canRemoveEntity → 恒真：挖到它家“实体表保护”的核心：Protected 容器用 canRemoveEntity(Object) 挡住对实体表的“移除”。"
                        + "开着：第三方类里对 canRemoveEntity(Object) 的调用 → 哑火且恒真（= 它的保护判定失效，实体可正常移除）。"
                        + "§7纯签名判据（方法名+描述符），无 mod 名单；随 agent 生效。", () -> AgentBridge.getBool("entityGuardBypass", true), v -> AgentBridge.setBool("entityGuardBypass", v)));
    }
    // ------------------------------------------------------------------ 页 36：攻防II（第32轮修159 拆分）
    /** 【第32轮修159】攻防 II·进阶：容器绕过 / 隐藏类 / 记账 / 还原器封印（每页≤6行排版律拆分）。 */
    public static void buildGuardTech2Page(BaneConfigScreen host) {
        host.add(new CategoryOption("容器与隐藏类"));
        host.add(new BooleanOption("容器阻断自动使其失效", "继承容器 → 使其失效其阻断判断：把“继承 JDK / fastutil 容器的第三方类”里、它自己的阻断判断（返回 boolean 的自调用）自动哑火 ——"
                        + "§7结构性判据，无 mod 名单；随 agent 生效（已加载类需重启）。", () -> AgentBridge.getBool("autoWrapGuard", true), v -> AgentBridge.setBool("autoWrapGuard", v)));
        host.add(new BooleanOption("隐藏类/引导域审计", "defineHiddenClass / bootstrap 域 → 记日志：参考通用做法 HiddenClassTransformer 的“隐藏类管道”检测面："
                        + "① 第三方类创建隐藏类（defineHiddenClass）② 无名字节（隐藏类）嗅探成功 ③ bootstrap 域出现非框架类"
                        + "→ 各记一条日志（审计 / 情报；不改字节）。§7默认开，可关；随 agent 生效。", () -> AgentBridge.getBool("hiddenAudit", true), v -> AgentBridge.setBool("hiddenAudit", v)));
        host.add(new CategoryOption("账本与写守卫"));
        host.add(new BooleanOption("攻击者账本（谁攻击了你 → 记账）", "攻击者记账：任何实体 / 玩家攻击你时记一条（类型 + 名字 + 次数）；"
                        + "“刷新体检”第 5 行可见。§7情报向；不改变战斗逻辑。", () -> BaneConfig.attackerLedger, v -> BaneConfig.attackerLedger = v));
        host.add(new BooleanOption("玩家数据写守卫", "第三方写玩家同步数据 → 取消：血量劫持的反面：第三方类写“我方玩家的同步数据（SynchedEntityData）”"
                        + "→ 取消 + 记账；原版 / Forge / 我们自己不受影响。§7随代码对抗总开关。", () -> BaneConfig.dataWriteGuard, v -> BaneConfig.dataWriteGuard = v));
        host.add(new BooleanOption("外部还原器封印", "restore 链 → 恒空：反制外部“类还原”：第三方模组在加载完成 / 命令里会用 类字节还原器 + 底层内存改写"
                        + "（仪器接口.redefineClass）把被改的类还原回去。开着：把它的还原入口方法体封成恒返回"
                        + "—— 它的类还原链 = 空转；§7 随 agent 生效（已加载类需重启）。", () -> AgentBridge.getBool("restorerSeal", true), v -> AgentBridge.setBool("restorerSeal", v)));
    }
    // ------------------------------------------------------------------ 页 37：攻防III（第32轮修167/168）
    /** 【第32轮修167/168】攻防 III：线程池守卫 / 文件护卫 / 仪器面封锁（agent 侧新防护的界面开关）。 */
    public static void buildGuardTech3Page(BaneConfigScreen host) {
        host.add(new CategoryOption("IO 面封锁"));
        host.add(new BooleanOption("线程池守卫（第三方线程池调用 → 哑火）", "防对手借“线程池”绕过线程拦截：第三方类里对 Executors.new* 工厂、"
                        + "ForkJoinPool.execute/submit/invoke 的调用 → 调用点哑火。§7默认开；伤到正常 mod 可关。", () -> AgentBridge.getBool("poolGuard", true), v -> AgentBridge.setBool("poolGuard", v)));
        host.add(new BooleanOption("文件护卫（删/移我方文件 → 拦）", "第三方类通过 Files.delete/deleteIfExists/move 删除或移动"
                        + "“terminalbane / tb_*”相关文件 → 直接拦下（其余文件照常，只审计）。§7默认开。", () -> AgentBridge.getBool("fileGuard", true), v -> AgentBridge.setBool("fileGuard", v)));
        host.add(new BooleanOption("「规则剥离」仪器面封锁（仪器接口→使其失效）", "第三方类对 仪器接口 的 addTransformer/removeTransformer/"
                        + "retransformClasses/redefineClasses/redefineModule/setNativeMethodPrefix 调用 → 调用点哑火；"
                        + "§7默认开（对方再想拆我们的变压器 / 动类定义 / 开模块都够不着）。", () -> AgentBridge.getBool("instrGuard", true), v -> AgentBridge.setBool("instrGuard", v)));
        host.add(new CategoryOption("自我基线与类定义"));
        host.add(new BooleanOption("自我基线（我方类被加载期改写 → 还原原版字节）", "对手若在“类加载期”改写我方 core 类（掏空守卫等）→ 加载时直接比对 jar 原版字节，"
                        + "不一致就当场还原（带 事件总线订阅注解 的类自动放行给 Forge）。§7默认开。", () -> AgentBridge.getBool("selfBaseline", true), v -> AgentBridge.setBool("selfBaseline", v)));
        host.add(new BooleanOption("「脚本抹除」类定义封锁", "defineClass 全形态→拦：第三方类想“运行时造类”（ClassLoader.defineClass 各形态）→ 一律拦下（返回 null + 日志）；"
                        + "§7默认开；伤到正常 mod 可关。", () -> AgentBridge.getBool("defineGuard", true), v -> AgentBridge.setBool("defineGuard", v)));
    }
    // ------------------------------------------------------------------ 页 38：视觉II（第32轮修171）
    /** 【CR85c】视觉 II：2D 寰宇模型固定 / 蓄力举剑 / 被击弹刀。 */
    public static void buildVisual2Page(BaneConfigScreen host) {
        host.add(new CategoryOption("模型与姿态"));
        host.add(new LabelOption("§7剑模型：旧 2D 星空外观（「剑的华丽渲染」）或三维像素模型；此页只影响客户端显示，不改碰撞与伤害。"));
        host.add(new BooleanOption("蓄力举剑（按住右键把剑举到面前）", "开 = 按住右键时出现“防砍 / 格挡”举剑姿态；关 = 无姿态（格挡机制本身保留：仍会挡下伤害、停住攻击者）。默认开。", () -> BaneConfig.swordBlockAnim, v -> BaneConfig.swordBlockAnim = v));
        host.add(new BooleanOption("屏蔽所有模组生物渲染", "只影响客户端「画不画」，不动服务端实体、不影响碰撞与攻击判定（还能盲打）。"
                        + "判据：实体注册命名空间不是 minecraft/terminalbane，或实体类来自 mods 目录 ⇒ 模型与名牌一起隐藏。"
                        + "§7玩家、我方召唤物/傀儡/裸靶永不隐藏。", () -> BaneConfig.hideModMobRender, v -> BaneConfig.hideModMobRender = v));
        host.add(new CategoryOption("性能"));
        host.add(new BooleanOption("着色器懒加载（省显存）", "只注册当前配置用得上的 shader；关 = 全量注册。默认开。", () -> BaneConfig.shaderLazyLoad, v -> BaneConfig.shaderLazyLoad = v));
    }

    // ------------------------------------------------------------------ 页 41：攻防V（第32轮修217）
    /** 【第32轮修217】攻防 V · 反侦察 / 隐忍（攻防推演 ③ 的补法）。 */
    public static void buildGuardTech5Page(BaneConfigScreen host) {
        host.add(new CategoryOption("反侦察与隐忍"));
        host.add(new BooleanOption("空转期巡查（隐忍型：不冒头也盯着）", "攻防推演第 ③ 条口子：对手先探测我们在不在，确认后转入隐身（不复活、不生成、不表现）"
                        + "—— 而我们的判据全靠“行为”，它不冒头我们就无从判定。"
                        + "开着：只要隔离名单里还有在案目标，就每 5 秒做一次低强度巡查（只遍历实体表、只比对类型/UUID）："
                        + "仍见冒头 → 记“它在反复试探”；连续静默 ≈60 秒 → 记“已静默 N 轮”（这条本身就是情报：它在潜伏，不是我们漏了）。§7只读无副作用。", () -> BaneConfig.idlePatrol, v -> BaneConfig.idlePatrol = v));
        host.add(new BooleanOption("引用面清尾（ThreadLocal 里的目标引用 → 清掉）", "攻防推演第 ④ 条口子：对手把目标引用藏在我们反射扫静态字段够不到的地方" + "（最典型 ThreadLocal<Entity>，引用在 Thread.threadLocals 的 Map 里）——我们清完静态表，它靠这个引用把目标重建回来。开着：清场时顺带扫全部线程的 ThreadLocal，凡指向目标（或装着目标的集合/Map）的条目 → 从 ThreadLocalMap 移除。§7反射实现、有上限、异常吞掉。", () -> BaneConfig.refSweep, v -> BaneConfig.refSweep = v));
        host.add(new CategoryOption("资源与原生层"));
        host.add(new BooleanOption("资源哨兵（tick 超时 → 自动降级重手段）", "攻防推演第 ④ 条口子（资源战）：它不需要打赢我们的判定，只要让我们的判定跑不完（tick 重活 / 无界线程 / OOM）⇒ 同船沉没。开着：按 tick 间隔做粗体检，连续 3 次 ≥2 秒 ⇒ 自动把重手段推后 10 秒（保命优先于清场），并记线程数与堆占用。", () -> BaneConfig.resourceSentry, v -> BaneConfig.resourceSentry = v));
        host.add(new BooleanOption("原生层拦截（可写目录的 .so → 进不来）", "把原生层从“只审计”升级为“可拦”：①进不来的路 —— 第三方类的 System.load(绝对路径)"
                        + "被 agent 重定向到 HookBridge.tbLoad，路径落在可写目录（/sdcard、/storage、/mnt、/data/local/tmp、/tmp、/var/tmp）"
                        + "且不是宿主私有目录（FCL/Operit/app_runtime）⇒ 直接拒绝；Runtime.load0 / ClassLoader.findNative / JNA load/loadLibrary/getInstance → 调用点哑火。"
                        + "②已经进来的 —— 审计“可写目录 / (deleted)”的已加载 .so → 不信任名单 + 日志（无法卸载，只能定性）。§7纯路径判据，无 mod 名单。", () -> BaneConfig.nativeDeny, v -> {
                    BaneConfig.nativeDeny = v;
                    
                    
                    try {
                        com.terminalbane.core.HookBridge.setNativeDeny(v);
                    } catch (Throwable t) {
                        com.terminalbane.core.SilentWatch.note("BanePages.nativeDenyPush", t);
                    }
                }));
        host.add(new BooleanOption("反探测记账（第三方类含我方标识 → 记来源）", "检测面覆盖我方所有标识串：com/terminalbane、terminalbane-agent、"
                        + "terminalbane-lifesources / -quarantine / -agent-stats、tb_game_ready、TerminalBane ——"
                        + "第三方类常量池里一旦出现这些，就记一条（带来源类）。探测这件事本身会留下痕迹。§7随 agent 生效。", () -> AgentBridge.getBool("antiProbe", true), v -> AgentBridge.setBool("antiProbe", v)));
    }
    // ------------------------------------------------------------------ 页 40：攻防IV（第32轮修214）
    /** 【第32轮修214】攻防 IV · 跨会话口子：存档哨兵 / 隔离落盘 / 放行前复核（攻防推演 ① 的补法）。 */
    public static void buildGuardTech4Page(BaneConfigScreen host) {
        host.add(new CategoryOption("存档面"));
        host.add(new BooleanOption("「世界注销」存档哨兵", "存档数据 重生→当场丢掉：攻防推演第 ① 条口子：对手不打内存战，改把自己写进区块 NBT / 结构 / 刷怪笼，"
                        + "等区块重载 / 退出重进时由反序列化重建（新 UUID、新对象 ⇒ 我们内存态名单一条都不认）。"
                        + "开着：在“NBT → 实体”的唯一出口（EntityType.loadEntityRecursive）拦一道，"
                        + "命中在案的实体当场不返回 —— 连“注册进它自家复活表”的机会都没有。§7纯结构判据，无 mod 名单。", () -> BaneConfig.storeSentinel, v -> BaneConfig.storeSentinel = v));
        host.add(new BooleanOption("隔离期落盘（重启 / 崩后不清空隔离期）", "隔离与类型清场的状态写盘，启动时回灌进既有闸门："
                        + "对手那条“崩你一下 / 让你重开就逃出隔离”的路径被掐掉。"
                        + "档案文件：/storage/emulated/0/FCL/terminalbane-quarantine.dat。", () -> BaneConfig.storePersist, v -> BaneConfig.storePersist = v));
        host.add(new BooleanOption("承载物保活源定位", "物品 tick / capability / 调度器：攻防推演第 ② 条口子：保活源不在实体上 —— 对手把“永远活着”挂在物品 tick、capability、方块实体、调度器上，我们杀实体它立刻重造，看起来像复活环却抓不到源头。开着：所有“重新加入”闸门都是现场，在那里拍栈取“第一个非实体/非框架帧”= 承载物；同一承载物 60 秒内反复出现 ≥8 次 ⇒ 判定为保活源，落日志并写盘 /storage/emulated/0/FCL/terminalbane-lifesources.txt，agent 侧会据此把这些类整体按第三方处理（从上游掐保活源）。§7纯结构判据，无 mod 名单。", () -> BaneConfig.lifeSourceTrace, v -> BaneConfig.lifeSourceTrace = v));
        host.add(new CategoryOption("观察窗 / 判断条件"));
        host.add(new BooleanOption("「万理失效」Overwrite 封堵", "切它在原版里的手：啃最后一块硬骨头：我们的封印只认 sponge 的 handler$ 调用点，"
                        + "而 @Overwrite / 合并方法 / 自研注入根本不产生 handler$。"
                        + "换角度：合并进原版的方法体必然留下指向它自己 mod 的调用点，这就是结构性暴露面。"
                        + "开着：认出这种形态 → 推出它的注入源根包 → 安装一条只作用于目标侧（原版/Forge/sponge 类）的规则："
                        + "凡调用点 owner 含该根包 ⇒ 等长哑火。不碰它自己内部调用、不影响其它 mod。§7纯形态+调用关系判据，无 mod 名单。", () -> AgentBridge.getBool("overwriteSeal", true), v -> AgentBridge.setBool("overwriteSeal", v)));
        host.add(new BooleanOption("允许通过前复核（观察窗 60 秒）", "隔离期满不再“无条件放行”：最近 60 秒内还见过它就继续隔离（观察窗），"
                        + "一直不见才真放行 —— 防它靠“卡着隔离期的尾巴”复活。", () -> BaneConfig.storeObserve, v -> BaneConfig.storeObserve = v));
    }
    // ------------------------------------------------------------------ 页 39：应急（第32轮修177）
    /** 【第32轮修177】应急工具箱：出问题时一键关闭最新激进拦截 / 一键恢复。 */

    // 【修278】剑技VI 空壳页已删（277 删绝对观测/公理改写后）
    // ------------------------------------------------------------------ 页 33：体检（第32轮修107）
    /** 【第32轮修107】通用做法：外部防打击实现的防打击体系：防线一览 / 一键全开 / 血量哨兵。 */

    /** 体检用：绿=开 / 红=关。 */
    static String yn(boolean v, String name) {
        return (v ? "§a" : "§c") + name + "§7·";
    }

    // ------------------------------------------------------------------ 页 6：法则

    public static void buildLawPage(BaneConfigScreen host) {
                host.add(new BooleanOption("时间停滞", "daylightCycle=false（时间不再流逝；关掉恢复）", () -> BaneConfig.lockTime, v -> BaneConfig.lockTime = v));
        host.add(new BooleanOption("天气锁晴", "停止天气循环 + 清掉当前雨 / 雷暴", () -> BaneConfig.lockWeather, v -> BaneConfig.lockWeather = v));
        host.add(new BooleanOption("禁止刷怪", "doMobSpawning=false（已存在的怪不受影响）", () -> BaneConfig.noMobSpawn, v -> BaneConfig.noMobSpawn = v));
        host.add(new BooleanOption("拾取光环", "持剑时自动吸收周围 8 格的掉落物", () -> BaneConfig.haloPickup, v -> BaneConfig.haloPickup = v));
        host.add(new LabelOption("§7法则全部经游戏规则实现，由规则守护同步保障；开关即时生效、切换即恢复。"));
    }

    // ------------------------------------------------------------------ 页 7：世界

    public static void buildWorldPage(BaneConfigScreen host) {
        host.add(new CategoryOption("世界与死亡"));
        host.add(new BooleanOption("死亡保护（死亡结算）", "死后物品 / 经验不掉（keepInventory 强制；关掉时恢复原值）", () -> BaneConfig.noDeathPenalty, v -> BaneConfig.noDeathPenalty = v));
        host.add(new BooleanOption("区块护航（世界更新）", "玩家周围 3×3 区块定期保活；并把玩家塞回 tick 表（防走不动）", () -> BaneConfig.chunkHeartbeat, v -> BaneConfig.chunkHeartbeat = v));
        host.add(new BooleanOption("虚空救援（半空卡死自动拉回）",
                "超平坦/虚空世界里：半空卡死超过 4 秒、或掉出平台面 → 自动把你传回平台石头上（治“虚空里 /tp 到半空后原地卡死”）。",
                () -> BaneConfig.voidRescue, v -> BaneConfig.voidRescue = v));
        host.add(new CategoryOption("守护型规则"));
        host.add(new BooleanOption("游戏规则守护", "keepInventory / 昼夜 / 天气 / 随机刻等关键规则被改 → 写回", () -> BaneConfig.gameruleGuard, v -> BaneConfig.gameruleGuard = v));
        host.add(new BooleanOption("属性守护", "移速 / 攻击 / 血上限 / 攻速 / 护甲 / 攻距等被改 → 写回", () -> BaneConfig.attrGuard, v -> BaneConfig.attrGuard = v));
        host.add(new BooleanOption("字段回溯（经验）", "玩家经验 / 等级被清零 → 回滚到快照（正常升级 / 花经验不受影响）", () -> BaneConfig.fieldRollback, v -> BaneConfig.fieldRollback = v));
        host.add(new CategoryOption("死亡判定"));
        host.add(new BooleanOption("语义击杀（“已死”判定归我们管）", "被我们亲手处决过（或类型被连坐）的实体，在 getHealth()=0 / isAlive()=false / isDeadOrDying()=true 上统一汇报“已死”——"
                        + "§7原版 AI、渲染以及对手自己的“保护 / 复活”逻辑都会认为它已经死了。"
                        + "§7只对“我们亲手处置过”的生效，玩家绝不受影响。", () -> BaneConfig.semanticKill, v -> BaneConfig.semanticKill = v));
    }


    // ------------------------------------------------------------------ 页 8：对抗

    public static void buildCounterPage(BaneConfigScreen host) {
        host.add(new CategoryOption("审计规则 · 按风险分级"));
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
        
        host.add(new CategoryOption("代码与字节"));
        host.add(new BooleanOption("字节码防御（总）", "线程拦截 / 类加载器守护 / 看门狗 / 危险技术审计的总开关", () -> BaneConfig.bytecodeGuardEnabled, v -> BaneConfig.bytecodeGuardEnabled = v));
        host.add(new BooleanOption("看门狗（死循环防护）", "主逻辑长时间无心跳 → 报警 + 写线程快照", () -> BaneConfig.watchdog, v -> BaneConfig.watchdog = v));
        host.add(new BooleanOption("第三方线程拦截", "调用栈里出现『第三方』帧的线程 → 打断。默认关：它会误伤启动器 cacio 的显示/输入事件泵与 authlib-injector 的本地认证代理（表现：动不了 / 认证超时）；开了也只放行这些基础设施栈、同一线程 60 秒最多打断一次", () -> BaneConfig.threadIntercept, v -> BaneConfig.threadIntercept = v));
        host.add(new BooleanOption("类加载器守护", "Server / Render / main 线程的 contextClassLoader 被换成第三方 → 写回", () -> BaneConfig.tcclGuard, v -> BaneConfig.tcclGuard = v));
        host.add(new CategoryOption("审计与命令守卫"));
        host.add(new BooleanOption("危险技术审计", "扫 JNA / ASM / Javassist / Unsafe / Mixin 痕迹并记录来源", () -> BaneConfig.techScan, v -> BaneConfig.techScan = v));
        // 【382】从【系统信息】页迁来：这 4 项本质是**防护开关**（不是“信息”），归到对抗页更合逻辑
        host.add(new BooleanOption("属性基线校验", "max_health 被改则还原：对手改小玩家 max_health 的 base 值 ⇒ 我方「补血到满」变成补到 1（金身变薄）"
                        + "⇒ 本项每秒校验并把基线还原为 20。§7若整合包里有合法改血量的 mod，关掉本项＝只告警。", () -> BaneConfig.attrBaselineFix, v -> BaneConfig.attrBaselineFix = v));
        host.add(new BooleanOption("命令守卫（非玩家危险命令告警）", "非玩家发起的危险命令（/clear、/kill、/tp、/attribute、/gamemode…）且目标含选择器"
                        + "⇒ 聊天栏告警 §8（命令层是绕开所有 Java 防线的官方后门；本类以前只做「解锁」，不做「防用」）", () -> BaneConfig.commandGuard, v -> BaneConfig.commandGuard = v));
        host.add(new BooleanOption("命令守卫·拦截档（默认关）", "上面命中时直接取消该命令。§c默认关：防误伤命令方块机关与正常玩法§7；"
                        + "确认环境里没有良性命令机关时可开。", () -> BaneConfig.commandGuardBlock, v -> BaneConfig.commandGuardBlock = v));
        host.add(new CategoryOption("外部命令护栏（非玩家来源）"));
        host.add(new BooleanOption("外部命令护栏", "§7只要在线有受保护玩家，非玩家来源（命令方块/控制台/函数等）发起的外部根命令直接取消；"
                        + "玩家自己敲的命令永远放行。默认开；与上面的危险命令告警/致命命令闸并行。",
                () -> BaneConfig.externalCommandGuard, v -> BaneConfig.externalCommandGuard = v));
        host.add(new StringOption("外部命令护栏·根命令", "逗号分隔的外部根命令名（默认 clear,give,kill）。",
                () -> BaneConfig.externalCommandRoots, v -> BaneConfig.externalCommandRoots = v, "例如 clear,give,kill"));
        host.add(new StringOption("外部命令护栏·放行源", "逗号分隔的命令源/实体名子串（留空=不放行任何来源）；仅用于你自己的命令方块/函数名。",
                () -> BaneConfig.externalCommandGuardAllow, v -> BaneConfig.externalCommandGuardAllow = v, "例如 my_command_block"));
    }

    // ------------------------------------------------------------------ 页 9：防线

    public static void buildLinePage(BaneConfigScreen host) {
        host.add(new CategoryOption("对象与实体守护"));
        host.add(new BooleanOption("客户端对象守护", "本地玩家 / 世界 / 字体对象被第三方掉包 → 立即写回", () -> BaneConfig.clientObjectGuard, v -> BaneConfig.clientObjectGuard = v));
        host.add(new BooleanOption("防踢 / 防断", "第三方发起的踢出 / 断开被取消（自己退出不受影响）", () -> BaneConfig.kickGuard, v -> BaneConfig.kickGuard = v));
        host.add(new BooleanOption("实体列表守护", "世界的实体管理器被换 → 写回（含把玩家塞回 tick 表）", () -> BaneConfig.entityListGuard, v -> BaneConfig.entityListGuard = v));
        host.add(new BooleanOption("坐标守护", "同维度异常大位移（被第三方拉走）→ 拉回原位", () -> BaneConfig.positionGuard, v -> BaneConfig.positionGuard = v));
        host.add(new BooleanOption("总线写回", "事件总线被换成假总线 → 写回真总线", () -> BaneConfig.blockBusSwap, v -> BaneConfig.blockBusSwap = v));
        host.add(new CategoryOption("背包与数据守护"));
        host.add(new BooleanOption("防清包", "第三方发起的清空背包被取消；背包被掉包时自动还原", () -> BaneConfig.invGuard, v -> BaneConfig.invGuard = v));
        host.add(new CategoryOption("注册表自愈（只守我方条目）"));
        host.add(new BooleanOption("自有注册项内存自愈", "我方注册的物品/实体类型被删改/顶替时在内存中原地回写（只恢复自有条目，不动其他条目）；默认开。",
                () -> BaneConfig.registrySelfHeal, v -> BaneConfig.registrySelfHeal = v));
        host.add(new BooleanOption("注册表查询回退", "异常窗口内，只对我方对象的键/实例/数字 ID 查询返回快照；正常查询与其他条目不受影响；默认开。",
                () -> BaneConfig.registryQueryFallback, v -> BaneConfig.registryQueryFallback = v));
        host.add(new BooleanOption("锁剑模式（默认关）", "开关后：受保护玩家用容器时不能把剑放进外部容器（箱子/熔炉/末影箱/合成格等）；"
                        + "玩家自己的背包/副手/丢弃/整理不受影响，内部补剑与清场走豁免。默认关，确认需要再开。",
                () -> BaneConfig.swordLock, v -> BaneConfig.swordLock = v));
        host.add(new BooleanOption("佩剑守护", "主手剑被第三方物品顶替 / 剑被凭空抹掉 → 自动写回（剑刚丢在附近地上时不干预，避免复制）", () -> BaneConfig.swordGuard, v -> BaneConfig.swordGuard = v));
        host.add(new BooleanOption("数据包守护", "第三方伪造「位置同步包」硬拉你 → 取消这个包（原版同步 / 反作弊一律放行）", () -> BaneConfig.packetGuard, v -> BaneConfig.packetGuard = v));
        host.add(new BooleanOption("槽位级背包回溯", "某槽被「凭空出现的第三方物品」顶替（原物既不在背包也没掉地上）→ 写回原物品", () -> BaneConfig.slotRollback, v -> BaneConfig.slotRollback = v));
        host.add(new CategoryOption("界面防护"));
        host.add(new BooleanOption("封禁反复弹出的第三方界面", "默认开：同一第三方界面 5 秒内弹出第 2 次，或「持剑 + 5 秒内出现过死亡态」时由 mod 的 tick / 脚本推屏 ⇒ 本会话内封禁该类：不再创建、不再绘制、挡在屏上的直接关掉。"
                        + "§7治「死亡界面一直闪」：对手每 200ms 推一次、我们每 200ms 关一次，开关打开后第一次就锁门。"
                        + "§7只碰第三方界面；原版 / Forge / 我方 / 盟友界面与按键打开的界面一律放行。重启客户端恢复。", () -> BaneConfig.screenBanGuard, v -> BaneConfig.screenBanGuard = v));
    }


    // ------------------------------------------------------------------ 页 10：护体（第31轮修10）

    public static void buildShieldPage(BaneConfigScreen host) {
        host.add(new CategoryOption("字节与对象级 · 反侵入"));
        host.add(new BooleanOption("「真理矢贯」反注入（字节码还原）", "agent 侧缓存基准字节码：被注入 / 重定义时还原（写 agent 配置，重启生效）", () -> BaneConfig.restoreClasses, v -> {
            BaneConfig.restoreClasses = v;
            AgentBridge.setBool("restoreClasses", v);
        }));
        host.add(new BooleanOption("类指针守护", "玩家 / 世界对象的「类」被换（类指针劫持）→ 告警 + 记录", () -> BaneConfig.klassGuard, v -> BaneConfig.klassGuard = v));
        host.add(new BooleanOption("类指针还原（把被换的类改回原版）", "确认是第三方子类换指针 ⇒ 改回原版类（每位置最多 3 次）。§7关掉后只告警、不还原。", () -> BaneConfig.klassGuardRestore, v -> BaneConfig.klassGuardRestore = v));
        host.add(new CategoryOption("世界行为级 · 防被动手脚"));
        host.add(new BooleanOption("传送守护", "第三方发起的「玩家传送」→ 取消（防被拉走 / 拉进虚空）", () -> BaneConfig.teleportGuard, v -> BaneConfig.teleportGuard = v));
        host.add(new BooleanOption("方块保护", "第三方（无玩家参与）的方块破坏 → 取消（防拆家；装了机械 mod 请自行关）", () -> BaneConfig.blockGuard, v -> BaneConfig.blockGuard = v));
        host.add(new BooleanOption("虚空出生平台守护", "接管原版 void_start_platform（修整型溢出）＋平台缺失时只补空气格地补齐 33×33 石头；只作用于超平坦/虚空世界", () -> BaneConfig.voidPlatformFix, v -> BaneConfig.voidPlatformFix = v));
        host.add(new LabelOption("§7已加载第三方 mod：" + modCountText() + "§8" + modListText(0)));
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
        host.add(new LabelOption("§7选择剑能作用的目标：除生物外，还可处理以下实体 / 掉落物 / 方块实体 / 假玩家。"));
        host.add(new BooleanOption("攻击·其他实体", "范围斩（右键 / 潜行）同时清除非生物实体：铠甲架 / 画 / 矿车 / 船 / 展示框 / 箭…", () -> BaneConfig.attackOtherEntities, v -> BaneConfig.attackOtherEntities = v));
        host.add(new BooleanOption("攻击·掉落物与经验", "右键蓄力释放（全维度清除）时顺便清除经验球；地上掉落物由「范围」页的「右键顺手清掉落物」单独控制", () -> BaneConfig.clearOrbs, v -> BaneConfig.clearOrbs = v));
        host.add(new BooleanOption("攻击·方块实体", "右键清除附近「第三方方块实体」所在的方块（原版方块实体不碰）", () -> BaneConfig.attackBlockEntities, v -> BaneConfig.attackBlockEntities = v));
        host.add(new BooleanOption("攻击·假玩家", "目标是 Player 但不是真玩家（没有连接 / 不在玩家列表 = 召唤出来的玩家人形）→ 当普通怪物处理：可处决、可移除、进压制名单；真玩家依旧完全保护", () -> BaneConfig.attackFakePlayers, v -> BaneConfig.attackFakePlayers = v));
        host.add(new LabelOption("§7以上为「靶向」扩展：让剑能作用于这些非生物目标。"));
    }


    // ------------------------------------------------------------------ 页 12：清场（第31轮修12 · B/C 组）

    public static void buildPurgePage(BaneConfigScreen host) {
        host.add(new CategoryOption("清场"));
        host.add(new BooleanOption("清·非原版实体", "持剑时每 2 秒清除周围 24 格内的「第三方实体」（类名不是 net.minecraft / forge / 我们的）", () -> BaneConfig.purgeForeignEntities, v -> BaneConfig.purgeForeignEntities = v));
        host.add(new BooleanOption("清·非原版方块", "持剑时每 3 秒扫描周围（±16 格 / Y±8）移除「第三方方块」（单次预算 4096，防卡顿）", () -> BaneConfig.purgeForeignBlocks, v -> BaneConfig.purgeForeignBlocks = v));
        host.add(new BooleanOption("持剑领域净化", "更小（8 格）更高频（每 1 秒）的领域净化——默认关；开了就是「剑的领域寸草不生」", () -> BaneConfig.fieldPurge, v -> BaneConfig.fieldPurge = v));
        host.add(new CategoryOption("可见性"));
        host.add(new BooleanOption("看不见就打不到（拾取同步）", "默认开：凡是客户端已经不该存在的目标（已被摘除 / 幽灵名或类型被压制 / 服务端根本没有的幽灵），"
                        + "准星也不再选中它、右键/左键都不再向服务端发交互包。"
                        + "§7治「生物被剑打没了，右键还能打到它」：渲染和判定用同一套判据。"
                        + "§7关掉 = 看不见但原版射线仍能选中。玩家永久豁免；判据读不到时按「看得见」放行。"
                        + "§7注意：不含「屏蔽所有模组生物渲染」——那个开关的语义是「不画但还能盲打」，不受本开关影响。", () -> BaneConfig.pickInvisibleGuard, v -> BaneConfig.pickInvisibleGuard = v));
        host.add(new CategoryOption("备刀（默认关 · 慎用）"));
        host.add(new BooleanOption("All-return 备刀（高危，默认关）", "清场在案类型时，额外对实体做「换 Twin 类 ＋ 方法体封印」。"
                        + "§c历史结论：A 路线会被 checkcast / instanceof / EntityType 反查撕碎 ⇒ 平时别开；"
                        + "§7只在「常规清场 ＋ 2 秒持续清场都清不掉、它总能自我复活」时开；出异常就关掉（不动 jar / 存档）。", () -> BaneConfig.allReturnSwap, v -> BaneConfig.allReturnSwap = v));
        host.add(new BooleanOption("实体全返回实验（高危，默认关）", "关闭结构路线时，控制器/剑命中实体把该类临时加入实验白名单，让 silence() 真正换 Twin 类——"
                        + "§c⚠ 换实体类会被渲染/存档/序列化强转 CCE，只用于复现/验证；"
                        + "§7控制器与剑共用同一入口；重启/退世界自动清除白名单。", () -> BaneConfig.allReturnEntityExperiment, v -> BaneConfig.allReturnEntityExperiment = v));
        host.add(new BooleanOption("控制器·结构全返回登记（默认开）", "控制器左键/剑左键命中/剑右键解除已交战第三方目标时，把该类名写进 agent 的 structuralTargets 并打开结构全返回："
                        + "agent 对该类的 void/boolean 方法在字节码层恒返回默认值（不换类、不崩）。"
                        + "§7隐藏类（名字带 /0x…/+0x…）按归一化基类斜杠名登记，由 agent 清隐藏位后重转换。"
                        + "§7代价：类级——同类所有实例一起哑火；位置/血量/UUID 返回值不动。"
                        + "§7注意：这个名单只放用户显式点名的目标；全局全返回（右键/G 键）不会把全部第三方类或自动目标批量写进来。"
                        + "§7控制器潜行左键实体 = 撤销该类登记（剑左键始终登记，不撤销）。", () -> BaneConfig.allReturnStructuralTargeting, v -> BaneConfig.allReturnStructuralTargeting = v));
        host.add(new CategoryOption("一键清理（慎用）"));
        host.add(new ButtonOption("清除禁生成", "把「类型清场 / 禁止再生」名单全部解禁：被禁的生物/对手都能重新生成。"
                + "§7渲染器与可见性会在 1~2 秒内自动还原。", "清除禁生成", b -> {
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
        host.add(new ButtonOption("一念删档", "立即清扫全维度：敌对生物 + 全部掉落物（单次上限 256；结果回显在按钮和聊天栏）", "一念删档（敌怪 + 掉落物）", b -> {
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
        host.add(new CategoryOption("第三方 mod 画像（只读 · 共" + com.terminalbane.core.AuditLog.modCount() + "个）"));
        java.util.List<String> profiles = com.terminalbane.core.AuditLog.modProfiles(3);
        if (profiles.isEmpty()) {
            host.add(new LabelOption("§7（未发现第三方 mod；modList 清单在「护体」页尾部）"));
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
        host.add(new BooleanOption("婉月皮肤（石墨控制台）",
                "整张控制台使用石墨深色圆角面板 + 青紫强调色 + 便于触屏的开关/滑条。"
                        + "§7优先于「原版风格界面」与「华丽界面」；关掉后才回到原版控件皮肤或终端·全息皮肤。",
                () -> BaneConfig.wanyueUi, v -> BaneConfig.wanyueUi = v));
        host.add(new DoubleSliderOption("婉月皮肤 · 文字放大（0~3档）",
                "只放大文字，不改面板几何。档位 0/1/2/3 ⇒ 1.00 / 1.15 / 1.30 / 1.45 倍；默认 2（1.30 倍）。拖动即时生效。",
                () -> (double) BaneConfig.wanyueTextScale, v -> BaneConfig.wanyueTextScale = (int) Math.round(v), 0.0D, 3.0D, 1.0D, true));
        host.add(new BooleanOption("华丽界面", "深色终端风：纯色面板 + 青蓝描边 + 拨动开关 + 剑的自定义提示卡；仅在关闭「婉月皮肤」后生效。",
                () -> BaneConfig.fancyUi, v -> BaneConfig.fancyUi = v));
        host.add(new CategoryOption("界面配色（拖动即时生效）"));
        host.add(new LabelOption("§7色块底下的棋盘格表示透明：alpha 越低，格子露得越多。数值 0~255；R/G/B/A = 红/绿/蓝/透明度。"));
        host.add(new ModernOptions.ColorOption("面板底色",
                "§7整张控制台的面板底色。默认 0xFA171B24（石墨蓝黑，几乎不透明）。§8想更透一点就把 A 拉低（比如 0xC0）。",
                () -> BaneConfig.uiPanelColor, v -> BaneConfig.uiPanelColor = v));
        host.add(new ModernOptions.ColorOption("面板描边色",
                "§7面板外圈那 1px 描边。默认 0xFF3B465B。§8拉低 A 会变得若有若无。",
                () -> BaneConfig.uiPanelBorderColor, v -> BaneConfig.uiPanelBorderColor = v));
        host.add(new ModernOptions.ColorOption("主文字色",
                "§7标题、开关名称这类最重要的字。默认 0xFFF1F5FC（冷白）。§8深底上可保持高亮度。",
                () -> BaneConfig.uiTextColor, v -> BaneConfig.uiTextColor = v));
        host.add(new ModernOptions.ColorOption("次要文字色", "§7说明、副标题。默认 0xFFC4CEDD。",
                () -> BaneConfig.uiTextDimColor, v -> BaneConfig.uiTextDimColor = v));
        host.add(new ModernOptions.ColorOption("更淡文字色", "§7页脚、提示这类最不重要的字。默认 0xFF9AAAC0。",
                () -> BaneConfig.uiTextMutedColor, v -> BaneConfig.uiTextMutedColor = v));
        host.add(new ModernOptions.ColorOption("强调色（按钮/选中项）",
                "§7悬停、选中、主操作按钮的叠加色。默认 0x007363CD（只有 RGB，透明度由控件自己叠）。",
                () -> BaneConfig.uiAccentColor, v -> BaneConfig.uiAccentColor = v));
        host.add(new ModernOptions.ColorOption("页签选中底色", "§7左侧/顶部选中的那块底色。默认 0xFF233F4B。",
                () -> BaneConfig.uiTabSelectedColor, v -> BaneConfig.uiTabSelectedColor = v));
        host.add(new ModernOptions.ColorOption("页签悬停底色", "§7鼠标/手指划过时的底色。默认 0xFF293345。",
                () -> BaneConfig.uiTabHoverColor, v -> BaneConfig.uiTabHoverColor = v));
        host.add(new ModernOptions.ColorOption("开关轨道色（关）", "§7开关没打开时的轨道色。默认 0xFF48556B。",
                () -> BaneConfig.uiTrackColor, v -> BaneConfig.uiTrackColor = v));
        host.add(new ModernOptions.ColorOption("开关/滑条圆钮色", "§7开关与滑条上的圆钮色。默认 0xFFF1F5FC。",
                () -> BaneConfig.uiKnobColor, v -> BaneConfig.uiKnobColor = v));
        host.add(new ModernOptions.ColorOption("状态条底色", "§7顶部状态条（面包屑 / 页码 / 项数）的胶囊底色。默认 0xFF222B39。",
                () -> BaneConfig.uiSearchColor, v -> BaneConfig.uiSearchColor = v));
        host.add(new ButtonOption("全部恢复默认配色", "§7把上面 11 个颜色一次性恢复为石墨默认配色（面板、文字、页签、开关、状态条）。", "恢复默认", b -> {
                    BaneConfig.uiPanelColor = 0xFA171B24;
                    BaneConfig.uiPanelBorderColor = 0xFF3B465B;
                    BaneConfig.uiTextColor = 0xFFF1F5FC;
                    BaneConfig.uiTextDimColor = 0xFFC4CEDD;
                    BaneConfig.uiTextMutedColor = 0xFF9AAAC0;
                    BaneConfig.uiAccentColor = 0x007363CD;
                    BaneConfig.uiTabSelectedColor = 0xFF233F4B;
                    BaneConfig.uiTabHoverColor = 0xFF293345;
                    BaneConfig.uiTrackColor = 0xFF48556B;
                    BaneConfig.uiKnobColor = 0xFFF1F5FC;
                    BaneConfig.uiSearchColor = 0xFF222B39;
                    com.terminalbane.client.ui.WanyueSkin.applyPalette();
                    BaneConfig.save();
                }));
        host.add(new CategoryOption("剑与画面表现"));
        host.add(new BooleanOption("剑的华丽渲染（旧 2D 外观）",
                "§7开 = 旧 2D 三层（16×144 动画底图 + cosmic 星空层，默认开）；§7关 = 三维像素模型。",
                () -> BaneConfig.fancySword, v -> BaneConfig.fancySword = v));
        host.add(new BooleanOption("剑身闪电层",
                "§7剑闪电：贴图只当剑身 mask，电弧（主干+分叉+涌动）由 §b自研 core shader bane_lightning §7程序化算出来"
                        + "§7——青白核心→蓝紫外缘、每秒 8 次重新抖动，附加混合真发光。",
                () -> BaneConfig.swordLightning, v -> BaneConfig.swordLightning = v));
        host.add(new BooleanOption("鼠标悬停渲染",
                "§7鼠标停在装着这把剑的物品格上时，格子外圈画一圈旋转电弧（青白/蓝紫交替+闪烁）；提示卡外圈也会加一层光环。",
                () -> BaneConfig.swordHoverArc, v -> BaneConfig.swordHoverArc = v));
        host.add(new BooleanOption("提示卡星空底纹",
                "§7程序化星空底纹：深空蓝黑→紫罗兰渐变 + 缓慢漂移的星云（青/品红）+ 呼吸的星星 + 亮星十字光芒 + 每约 6 秒一颗流星。§8不用贴图、不用 shader。",
                () -> BaneConfig.tooltipCosmic, v -> BaneConfig.tooltipCosmic = v));
        host.add(new LabelOption("§7剑的辉光 / 星空 / 闪电层用 §b自研 core shader§7（加载失败只会“少一层特效”，不会崩）；其余视觉特效走轻量绘制。"));
            host.add(new CategoryOption("性能"));
        host.add(new BooleanOption("流畅模式（界面少特效保帧率）",
                "默认开：悬停剑的提示卡只画 1 张静态小背景（不再 3 份旋转大图）、双环采样 72→28 步、描边与渐变走纯色廉价路径。"
                        + "§7关掉＝满特效画法。§7剑身星空/闪电等 3D 渲染不受这一项影响。",
                () -> BaneConfig.uiSmooth, v -> BaneConfig.uiSmooth = v));
    }


    // ------------------------------------------------------------------ 页 17/18/19：MC 系统（第31轮修32）
    /** 页 17 · MC生存：死亡不掉落 / 允许刷怪 / 关闭摔落伤害 / 关闭自然回血。 */


    /** 页 18 · MC世界：生物破坏 / 火蔓延 / 幻翼 / 立即重生。 */


    /** 页 20 · 硬拦截 agent：自动检测模组 / 自动拦字节码 / 拦截 Mixin（第31轮修46 · 修51）。 */
    public static void buildAgentPage(BaneConfigScreen host) {
        host.add(new CategoryOption("硬拦截 agent · 自动检测 · 拦截 Mixin"));
        RuntimeCapabilityMatrix.Snapshot capabilities = RuntimeCapabilityMatrix.snapshot();
        host.add(new LabelOption("§7" + capabilities));
        host.add(new LabelOption("§7" + capabilities.diagnosticsLine()));
        host.add(new LabelOption("§7" + AgentBridge.statusText()
                + "§7| 自动检测：" + AgentBridge.autoWrapSummary()
                + "§7| 拦截Mixin：" + AgentBridge.mixinGuardSummary()));
        host.add(new BooleanOption("agent 总开关", "关掉 = agent 完全不动字节码（所有硬拦截失效）。默认开", () -> AgentBridge.enabled(), v -> AgentBridge.setEnabled(v)));
        host.add(new CategoryOption("自动检测与严格模式"));
        host.add(new BooleanOption("自动检测模组 · 自动拦字节码", "§7结构性判据：凡是直接继承容器（Map/Set/List/fastutil/多值容器）的类，"
                        + "自动把它内部「返回 boolean 的阻断判断」哑火 —— 它就再也拦不住移除 / 写入。"
                        + "§7不含任何 mod 名字、不含任何方法名 ⇒ 通用、不针对", () -> AgentBridge.autoWrapGuard(), v -> AgentBridge.setAutoWrapGuard(v)));
        host.add(new BooleanOption("自动检测日志", "agent 日志里为每个被自动处理的类打一行（含继承的容器 / 被拦的 Mixin），便于审计“到底动了谁”", () -> AgentBridge.autoWrapLog(), v -> AgentBridge.setAutoWrapLog(v)));
        host.add(new BooleanOption("严格阻断模式", "危险项（反射改原版 / 动态类加载等）直接拒绝执行。默认关——开了可能影响部分模组", () -> AgentBridge.strictBlock(), v -> AgentBridge.setStrictBlock(v)));
        // 【修617】开关生效说明 + 「立即应用」
        host.add(new CategoryOption("开关怎么生效"));
        host.add(new LabelOption("§7agent 开关【默认只对「之后新加载的类」生效】"
                + "（已加载的类行为不变 ⇒ 看着像“改了没用”）。要立刻作用到已加载的类 ⇒ 点下面按钮。"
                + "§8改动本身是即时写盘的（文件=真源）；本页底部会打回执：文件OK/运行期OK。"));
        host.add(new ButtonOption("立即应用（重转换已加载类）", "重读 agent 配置 + 对已加载的原版关键类做一次 retransform（当场生效）。", "立即应用", b -> {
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
                + "§8改动台账：" + AgentBridge.ledgerPath()));
    }
    /**
     * 页 21 ·「拦截」：退出 / 线程 / 反注入 / 守卫范围（第31轮修53 · 审计后补齐的守卫入口）。
     * <p>审计发现：这些守卫原先只在"命中名单"的类里生效，而修8 之后没有名单 ⇒ 实际没生效；
     * 修53 改成**结构性判据**（来自 mods 目录的类）后就真的能干活了，所以这里要有开关与状态显示。
     */
    public static void buildInterceptPage(BaneConfigScreen host) {
        host.add(new CategoryOption("拦截 · 退出 / 线程 / 注入 / 守卫范围"));
        host.add(new LabelOption("§7" + AgentBridge.statusText() + "§7| 线程：" + AgentBridge.threadSummary()
                + "§7反注入：" + AgentBridge.watchSummary()
                + "§8（这些守卫作用于类加载时：改完开关要重启才对新类生效；日志 terminalbane-agent.log）"));
        host.add(new CategoryOption("退出与线程"));
        host.add(new BooleanOption("拦退出（System.exit / Runtime.halt）", "§7第三方类想关掉游戏 → 直接吞掉并记日志", () -> AgentBridge.exitGuard(), v -> AgentBridge.setExitGuard(v)));
        host.add(new BooleanOption("拦线程（Thread.start）", "§7第三方类想开线程 → 不启动 + 记日志 ⇒ 专门挡对手那种“守护线程”（就是它在把自己的实体往回塞）。"
                        + "§7判据是类来源（来自 mods 目录的类），不看线程名", () -> AgentBridge.threadBlock(), v -> AgentBridge.setThreadBlock(v)));
        host.add(new BooleanOption("只标记不拦（线程标记）", "§7线程照常启动，只登记名字 + 发起者（排查时用；结果在上面的状态行显示）", () -> AgentBridge.threadMark(), v -> AgentBridge.setThreadMark(v)));
        host.add(new CategoryOption("守卫范围"));
        host.add(new BooleanOption("自动扩大守卫范围关键）", "§7把“来自 mods 目录的类”自动纳入退出 / 线程 / 技术守卫 —— 不需要任何 mod 名单。"
                        + "§7关掉它，上面的“拦退出 / 拦线程”就会退回“只对名单内类生效”=基本不生效", () -> AgentBridge.autoScope(), v -> AgentBridge.setAutoScope(v)));
    }
    /**
     * 页 22 ·「封印」：字节码层面的**注入拦截 / 方法体封印 / 还原**（第31轮修58 新增）。
     * <p>从「硬拦截」页拆出来 —— 那边原来 10 行会压到底部按钮；这里专管"改别人字节码"的开关：
     * 拦截 Mixin 注入 / 封印处理器方法体 / 封印每 tick 回调 / 反注入还原。
     */
    public static void buildSealPage(BaneConfigScreen host) {
        host.add(new CategoryOption("注入与方法体封印"));
        host.add(new BooleanOption("拦截 Mixin 注入", "§7把第三方 mixin 注入到原版类里的 {@code handler$*} 处理器调用哑火（堆栈等价的 no-op）"
                        + "⇒ 那个 mixin 的逻辑等于没执行（连它的 @Inject cancel 也失效）。"
                        + "§7只保留名字含 terminalbane/tb 的（= 我们自己）；可在 config 的 mixinGuardAllow 改。", () -> AgentBridge.mixinGuard(), v -> AgentBridge.setMixinGuard(v)));
        host.add(new BooleanOption("封印 Mixin 处理器方法体（关键）", "§7上面那项的“调用点哑火”是原地等长替换（只能塞 3 字节），处理器实参多时会失败"
                        + "（例如 handler$…$<mixinkey>$preventSetPosRaw(DDDCallbackInfo) = 5 槽）⇒ 那个 mixin 仍是活的。"
                        + "§7本项把处理器方法体本身重写成“恒返回默认值”：不受实参数量限制、也不用重算 StackMapTable。"
                        + "§7只对名字里不含 terminalbane/tb/fcl/forge/minecraft 的第三方 handler 生效。", () -> AgentBridge.mixinSeal(), v -> AgentBridge.setMixinSeal(v)));
        host.add(new BooleanOption("封印“每 tick 事件回调”", "§7判据（无 mod 名单）：方法的参数类型里出现 §7net.minecraftforge/event/TickEvent§7（= 每 tick 那一类事件）"
                        + "⇒ 把该方法体重写成“恒返回默认值”，它不再每 tick 执行。"
                        + "§7专治“每 tick 扫世界 / 清实体 / 自我修复”这类反扑；放过名单见 config 的 modTickSealAllow（默认 terminalbane,tb,fcl）。"
                        + "§c注意：其它 mod 的每 tick 逻辑也会一起被封印（可随时关掉本项）", () -> AgentBridge.modTickSeal(), v -> AgentBridge.setModTickSeal(v)));
        host.add(new LabelOption("§8以上都作用于类加载时：改完开关要重启才对新类生效（已加载的类不会重来）。"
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
                "启动约 20 秒后，枚举所有已加载的 net.minecraft.* 类并分批 retransform ——retransform 一定会走我们的 transformer，就能拿到“注入之后”的字节码，"
                        + "就地封印对方的 handler / 每 tick 工作方法（专治“类加载时漏看的”那些类）。之后每 60 秒复查一次。",
                () -> AgentBridge.retrofitVanilla(), v -> AgentBridge.setRetrofitVanilla(v)));
        host.add(new BooleanOption("只在“游戏就绪”后补课",
                "就绪判据：不依赖会被 SRG 改名的成员名——① Forge 框架钩子 ServerLifecycleHooks.getCurrentServer() 非空；"
                        + "② 客户端 Minecraft 的世界字段（SRG 名 f_91073_ / 官方名 level）非空；③ 兜底扫字段，类型为 ClientLevel 且非空。"
                        + "§7为什么必须有这道门：在加载期就 retransform 原版类，曾导致 Forge 计算事件监听表时初始化失败、mod 加载崩溃。§7关掉 = 回到那个危险行为，建议保持开启。",
                () -> AgentBridge.retrofitRequireWorld(), v -> AgentBridge.setRetrofitRequireWorld(v)));
        host.add(new LabelOption("§7只补“真的带第三方注入”的类：先反射调用看它有没有 handler$… 方法，没有就完全不动它。"
                + "§8改完开关要重启才生效；补课进度看上面那行（也可看 terminalbane-agent.log 的「全量补课」行）。"));
    }


    /** 页 19 · MC杂项：掉落 / 藤蔓 / 命中粒子 / 彩色闪电。 */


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

    /** 【2026-10-20 · O5】**首屏总闸**：五组元开关；预设集中在「档位」页，高级键仍在各自页面。 */
    public static void buildMetaPage(BaneConfigScreen host) {
        host.add(new LabelOption("§7本页只放五组总闸：先决定「打多狠 / 保不保命 / 修不修世界」，细节再去各页改。"
                + "§8剑的三档预设与全局档位统一在「档位」页。所有总闸都只改已有键，可逆，随时可在对应页面细调。"));
        host.add(new CategoryOption("五组总闸（可逆）"));
        host.add(new BooleanOption("攻击总闸", "左键处决 / 挥剑自瞄 / 无穷湮灭 / 死卡 / 右键清场 / 蓄力 —— 全开或全关", com.terminalbane.core.MetaSwitches::combat, com.terminalbane.core.MetaSwitches::combat));
        host.add(new BooleanOption("大范围总闸", "范围 64/128/256（开）↔ 16/32/64（关）", com.terminalbane.core.MetaSwitches::range, com.terminalbane.core.MetaSwitches::range));
        host.add(new BooleanOption("防御总闸", "防御总闸 / 金身 / 免死 / 补剑 / 护剑 / 剑契 / 格挡 / 防清包 —— 全开或全关", com.terminalbane.core.MetaSwitches::defense, com.terminalbane.core.MetaSwitches::defense));
        host.add(new BooleanOption("世界修复总闸", "虚空平台 / 平台下方救援（持剑虚空放行是独立开关）", com.terminalbane.core.MetaSwitches::worldRepair, com.terminalbane.core.MetaSwitches::worldRepair));
        host.add(new BooleanOption("观测总闸", "guardPulse / 世界读取 / 世界生成告警（只影响台账与告警）", com.terminalbane.core.MetaSwitches::diagnostics, com.terminalbane.core.MetaSwitches::diagnostics));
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
        host.add(new LabelOption("§7本页集中全部一键预设：上半是「剑」的三档行为（立即生效；原护盾档与实战档同参，已并入实战档），下半是 mod + agent 的全局档位（agent 侧重启后生效）。"));
        host.add(new CategoryOption("剑的预设（3 档 · 立即生效）"));
        host.add(new ButtonOption("研究档（普通剑基线）", "labMode=true、防御档=2（关）、面板伤害 20、范围 16；剑不处决/不免疫/不免死/不加光环，用于 A/B 对照。", "切换", b -> applySwordPreset(b, com.terminalbane.core.BanePreset.RESEARCH)));
        host.add(new ButtonOption("实战档（护盾池 80）", "防御档=1：护盾池 80、范围 16/64/64、剑契 15 秒、面板伤害 20；带剑仍免死但会掉血。", "切换", b -> applySwordPreset(b, com.terminalbane.core.BanePreset.COMBAT)));
        host.add(new ButtonOption("极限档（慎用）", "金身 + 范围 64/128/256 + 挥剑广播 64 格 / 32 目标 + 剑契 40 秒 + 面板伤害 999；只在明确的极限测试里用。", "切换", b -> applySwordPreset(b, com.terminalbane.core.BanePreset.LIMIT)));
        host.add(new CategoryOption("对照模式"));
        host.add(new BooleanOption("剑 · 对照模式（labMode）", "开着时剑只当普通武器：不处决 / 不免疫 / 不免死 / 不补剑 / 不加光环。做 A/B 对照用（默认关）。", () -> BaneConfig.labMode, v -> BaneConfig.labMode = v));
        host.add(new CategoryOption("全局档位（mod 立即生效 · agent 重启后生效）"));
        host.add(new ButtonOption("① 保守", "保命全开、少动手：关掉 agent 的行为追封 / 指纹追封 / 就绪前防线（封印只针对点名目标）。适合「只想安稳玩」。", "应用", b -> applyPreset(b, "conservative")));
        host.add(new ButtonOption("② 标准（推荐）", "agent 的追封与防线都开，封印只针对点名目标；演练靶只放过渲染 / 物品 / 界面。平常用这个。", "应用", b -> applyPreset(b, "standard")));
        host.add(new ButtonOption("③ 激进", "agent 全力打：封印不再限点名、连演练靶的渲染链也打；保命照旧全开。", "应用", b -> applyPreset(b, "aggressive")));
        host.add(new ButtonOption("④ 纯靶（安全模式）", "mod 与 agent 两侧都只台账不干预——用来「看着它干活」或排查崩溃；保证能进游戏。", "应用", b -> applyPreset(b, "range")));
        host.add(new LabelOption("§8全局档位的 mod 侧即时生效；agent 侧写入配置文件，重启后生效。"));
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

    // ------------------------------------------------------------------ 页：链路与档位（修1078）

    /** 自定义档位槽选择（EnumOption 需要 enum；toString 决定按钮文案）。 */
    public enum ChainSlot {
        S1, S2, S3, S4, S5, S6;

        @Override
        public String toString() {
            return "槽" + (ordinal() + 1);
        }

        /** 1 起的槽位号（ChainPresets 用）。 */
        public int idx() {
            return ordinal() + 1;
        }
    }

    /** 当前选中的操作槽位（本页内共享）。 */
    private static ChainSlot selSlot = ChainSlot.S1;
    /** 档位名输入框内容。 */
    private static String presetNameInput = "";

    /**
     * 【修1078】「链路与档位」页：攻击链九段 + 防御链各线逐项开关；自定义档位 6 槽保存/载入/清空。
     */
    public static void buildChainPage(BaneConfigScreen host) {
        host.add(new LabelOption("§7用法：§f攻击链/防御链的每一段都能单独关（关掉的段在处决台账里标「(关)」）。"
                + "§8全关任何一段都不影响其余段继续执行；安全闸（玩家/借刀/我方实体闸）不在此列——那是底线，不可关。"));
        host.add(new CategoryOption("攻击链分段（左键处决按序经过）"));
        host.add(new BooleanOption("① 拆甲窗口（6s 破防）", "处决时让目标的 isInvulnerableTo/isDeadOrDying 读取层失效；关=保留对手的免伤甲", () -> BaneConfig.armorBreak, v -> BaneConfig.armorBreak = v));
        host.add(new BooleanOption("② 死卡伤害（tb_death_card 全 bypass）", "处决用我方声明的伤害类型（无敌/护甲/抗性/冷却全 bypass）；关=改用原版 genericKill", () -> BaneConfig.deathCard, v -> BaneConfig.deathCard = v));
        host.add(new BooleanOption("③ 剥保命壳（无敌帧/药水/吸收）", "setInvulnerable(false)+清全部效果+吸收归 0；关=保留壳，供 A/B 对照", () -> BaneConfig.atkPeelShell, v -> BaneConfig.atkPeelShell = v));
        host.add(new BooleanOption("④ 破壁（清自定义无敌墙/面板外血量）", "CustomDefenseBreaker + PanelHealthBreaker：对手自己实现的“无敌表/血量表”也清掉", () -> BaneConfig.atkWallBreak, v -> BaneConfig.atkWallBreak = v));
        host.add(new BooleanOption("⑤ 真伤轮（20000 真伤+类型轮换）", "hurt 20000 + ForceHurt 手搓扣血 + DamageRotation 换伤害类型；关=直接落到写血/die 段", () -> BaneConfig.atkTrueDamage, v -> BaneConfig.atkTrueDamage = v));
        host.add(new BooleanOption("⑥ 兜底写血（血归零三通道）", "setHealth(0)+HealthFieldProbe 字段直写+SyncHealthPin 钉 0；关=血保持原样（诊断“血被谁写走”）", () -> BaneConfig.atkHealthWrite, v -> BaneConfig.atkHealthWrite = v));
        host.add(new BooleanOption("⑦ 强制死亡（forceDrops+die+SpecialDie）", "die() + findSpecial 绕子类覆写；关=目标只靠真伤/写血走原版死亡流程", () -> BaneConfig.atkForceDeath, v -> BaneConfig.atkForceDeath = v));
        host.add(new BooleanOption("⑧ 强制移除/底层除名（存储强摘）", "KillService.erase + StoragePurge 掏存储 + 拆代理支柱；关=常规路径与收尾幽灵清扫都不摘存储（移除包仍发）", () -> BaneConfig.atkForceErase, v -> BaneConfig.atkForceErase = v));
        host.add(new BooleanOption("⑨ 压制登记（漏网阶梯补刀）", "Suppressor 对“处决了却还活着”的目标每 100ms 阶梯升级；关=不补刀（研究它自己会怎么复活）", () -> BaneConfig.atkSuppressRegister, v -> BaneConfig.atkSuppressRegister = v));
        host.add(new BooleanOption("⑩ 欠账补刀（HurtLedger 记账追杀）", "没打成的刀每 tick 记账，前 3 次重放真伤+写 0 血，之后硬摘；关=不再欠账追杀——做全链 A/B 对照时必关（旧版它不受任何开关管，全关也会杀）", () -> BaneConfig.atkLedgerOwe, v -> BaneConfig.atkLedgerOwe = v));
        host.add(new BooleanOption("⑪ 深层改血覆盖（⑥写血的增强）", "通用做法：VarHandle/Capability对象图/持久数据三路写血，覆盖血藏在非标准位置的自定义 Boss；"
                        + "接在⑥写血、改血、钉血三处。关=只用原写血通道（有开销，诊断掉帧时可关）", () -> BaneConfig.deepHealthCoverage, v -> BaneConfig.deepHealthCoverage = v));
        host.add(new BooleanOption("⑫ 深层移除覆盖（⑧移除的增强）", "通用做法：逐个 RemovalReason 回调 + levelCallback 直调 + fastutil 槽位删除，补强\"移除被架空\"的目标；"
                        + "接在⑧强摘成功后。关=只用原 StoragePurger 手术", () -> BaneConfig.deepRemovalCoverage, v -> BaneConfig.deepRemovalCoverage = v));
        host.add(new CategoryOption("防御链分段"));
        host.add(new StatusOption(() -> "防御总档：§e"
                + (BaneConfig.damageMode == 0 ? "金身" : BaneConfig.damageMode == 1 ? "护盾池" : "关")
                + "§7（血量恒满+免死 / " + (int) BaneConfig.shieldPoints + " 点盾+免死 / 只关免死干预——写血闸与回填仍在，血仍被锁住）"));
        host.add(new ButtonOption("切换防御总档", "金身 → 护盾池 → 关 循环；注意「关」只关免死/免伤干预，写血闸与 RESTORE 回填不受总档控制（血被外部写低仍会被拦+回填）", "切换", b -> {
                    BaneConfig.damageMode = (BaneConfig.damageMode + 1) % 3;
                    BaneConfig.save();
                }));
        host.add(new BooleanOption("清压制效果（每 tick 十种）", "中毒/凋零/饥饿/失明/黑暗/缓慢/虚弱/挖掘减速/反胃/漂浮；关=效果照常生效", () -> BaneConfig.defBadEffectsClear, v -> BaneConfig.defBadEffectsClear = v));
        host.add(new BooleanOption("复活粉碎（处决登记+复活补刀）", "确认死亡/移除后登记坟位，对手原地复活 2 秒内被自动补刀（每坟 3 次/每轮 4 个/5 分钟过期）；关=登记端与消费端一起关", () -> BaneConfig.respawnCrusherEnabled, v -> BaneConfig.respawnCrusherEnabled = v));
        host.add(new BooleanOption("全清哨兵（实体骤降反击）", "WipeSentinel：实体总数跌破高水位 30% ⇒ 点名 killAll 反击；关=不再监测", () -> BaneConfig.wipeSentinelEnabled, v -> BaneConfig.wipeSentinelEnabled = v));
        host.add(new BooleanOption("防御心跳（周期体检+应急驱动）", "DefenseHeartbeat：事件链停摆时 driveEmergency 顶上；关=只靠事件链本身，且停摆将无告警（应急驱动不受影响）", () -> BaneConfig.defHeartbeat, v -> BaneConfig.defHeartbeat = v));
        host.add(new BooleanOption("补剑（剑没了自动回背包）", "swordRefill：5 tick 节流+防误补判据+空槽优先；关=剑被拿走就真没了", () -> BaneConfig.swordRefill, v -> BaneConfig.swordRefill = v));
        host.add(new BooleanOption("按回去（通用保活）", "swordPressBack：剑在背包任意格即每 tick 强按回——满血/revive 清死亡位/清火补氧清摔落/饱食 20/"
                        + "abilities invulnerable+mayfly+mayBuild+instabuild；三路驱动：剑 inventoryTick、"
                        + "玩家 tick、独立 30ms 守护线程（server.execute 回主线程）。缺剑复用 swordRefill 防复制补剑。"
                        + "§7安全/研究/观察档自动让路；关=停止按回，AbilityBaseline 会把能力的值还原回基线", () -> BaneConfig.swordPressBack, v -> BaneConfig.swordPressBack = v));
        host.add(new BooleanOption("BlockEntity 执法（容器/方块清场）", "objectPurge：2 秒扫玩家周围点名前缀的方块实体并移除；注意与桥端点是「任一为真即执法」（双源或，本键关不掉桥端点）；半径 / 上限对应配置键 objectPurgeRadiusChunks / objectPurgeMaxPerRound", () -> BaneConfig.objectPurgeEnabled, v -> BaneConfig.objectPurgeEnabled = v));
        host.add(new CategoryOption("自定义档位（6 槽，存的是本页全部开关+模式键）"));
        host.add(new EnumOption<>("操作槽位", "选择 6 个槽位之一；保存 / 载入 / 清空只对所选槽位生效", () -> selSlot, v -> selSlot = v, ChainSlot.class));
        host.add(new StringOption("档位名（保存时用；空=自动叫「档位N」）", "例如：纯诊断、轻装巡猎、全开实战", () -> presetNameInput, v -> presetNameInput = v, "输入名字…"));
        host.add(new ButtonOption("保存当前配置到所选槽位", "快照本页攻击链 12 段 + 防御链各线 + 模式键（共 32 键）到 config/terminalbane-chain-presets.txt", "保存", b -> tellChain(ChainPresets.save(selSlot.idx(), presetNameInput))));
        host.add(new ButtonOption("载入所选槽位（立即生效）", "逐键应用并立即落盘主配置；空槽会提示先保存", "载入", b -> tellChain(ChainPresets.load(selSlot.idx()))));
        host.add(new ButtonOption("清空所选槽位", "把该槽恢复为空（不影响当前生效的配置）", "清空", b -> tellChain(ChainPresets.clear(selSlot.idx()))));
        host.add(new StatusOption(() -> {
            StringBuilder sb = new StringBuilder(256);
            for (int i = 1; i <= ChainPresets.SLOTS; i++) {
                sb.append(ChainPresets.describe(i)).append('\n');
            }
            return sb.toString();
        }));
        host.add(new LabelOption("§8剑预设（研究 / 实战 / 极限）与全局四档已统一在「常用 › 档位」页；此处槽位互不影响。"));
            host.add(new CategoryOption("链图编排（全屏拖拽）"));
        host.add(new LabelOption("§7链图：§f攻击链 10 段、防御链 6 线，再加「收尾」「防御总档」「回填」3 个节点，共 19 个节点。"
                + "左键点节点=开/关（防御总档循环三态）；按住拖动=移动摆位（自动保存，删布局文件即还原）。金色节点=安全底线（收尾/回填），不可关；停用节点灰底「⊘」。"));
        host.add(new ButtonOption("打开链图编排（全屏拖拽视图）", "链图覆盖上方攻击链①~⑩、防御链 6 线、防御总档与收尾/回填；⑪深层改血、⑫深层移除、按回去等仍用本页上方开关", "打开", b -> ChainFlowScreen.open(null)));
        host.add(new StatusOption(() -> {
            StringBuilder sb = new StringBuilder(160);
            long offAtk = BaneConfig.armorBreak ? 0 : 1;
            offAtk += BaneConfig.deathCard ? 0 : 1;
            offAtk += BaneConfig.atkPeelShell ? 0 : 1;
            offAtk += BaneConfig.atkWallBreak ? 0 : 1;
            offAtk += BaneConfig.atkTrueDamage ? 0 : 1;
            offAtk += BaneConfig.atkHealthWrite ? 0 : 1;
            offAtk += BaneConfig.atkForceDeath ? 0 : 1;
            offAtk += BaneConfig.atkForceErase ? 0 : 1;
            offAtk += BaneConfig.atkSuppressRegister ? 0 : 1;
            offAtk += BaneConfig.atkLedgerOwe ? 0 : 1;
            long offDef = BaneConfig.defBadEffectsClear ? 0 : 1;
            offDef += BaneConfig.defHeartbeat ? 0 : 1;
            offDef += BaneConfig.swordRefill ? 0 : 1;
            offDef += BaneConfig.respawnCrusherEnabled ? 0 : 1;
            offDef += BaneConfig.wipeSentinelEnabled ? 0 : 1;
            offDef += BaneConfig.objectPurgeEnabled ? 0 : 1;
            String tier = BaneConfig.damageMode == 0 ? "金身" : BaneConfig.damageMode == 1 ? "护盾池" : "关";
            sb.append("当前：防御总档 §e").append(tier)
                    .append("§7｜攻击链停用 ").append(offAtk).append("/10")
                    .append("｜防御链停用 ").append(offDef).append("/6");
            if (offAtk == 0 && offDef == 0) {
                sb.append(" §a（全链启用）");
            } else {
                sb.append("§8（明细见上方分段或链图屏底部预览）");
            }
            return sb.toString();
        }));
        host.add(new LabelOption("§8链图状态里的「攻击链 /10」「防御链 /6」只统计链图覆盖的分段；⑪⑫、按回去、复活粉碎等以本页上方开关为准。布局文件：config/terminalbane-chain-layout.txt（每行 id=x,y；删掉即还原默认）。"));
    }

    /**
     * 【修1079】「链图」页：进入拖拽编排屏的入口。
     *
     * <p>开关表（本类 buildChainPage）适合精确调参，但看不出「链」的形状——
     * 这里单独给一个全屏视图：攻击链/防御链各画成从左到右一条链，节点可点击开关、
     * 可按住拖动摆位（布局落盘 {@code ChainLayout}），底部实时预览「将跳过」清单。
     */


    /** 链路档位操作的结果反馈到聊天栏（K 界面按钮统一走 UiAction，这里再补一条明细）。 */
    private static void tellChain(String msg) {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                mc.player.displayClientMessage(Component.literal("§b[链路档位]§r " + msg), false);
            }
        } catch (Throwable ignored) {
            /* 允许：提示失败不影响操作本身 */
        }
    }

}
