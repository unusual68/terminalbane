package com.terminalbane.item;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.core.KillContext; // 【修1131】出手来源标注
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.ModeGate;
import com.terminalbane.core.BaneCore;
import com.terminalbane.core.BaneGuard;
import com.terminalbane.core.SwordEntry;
import com.terminalbane.core.HealthOnlyAttack;
import com.terminalbane.core.MassKill;
import com.google.common.collect.HashMultimap;
import com.google.common.collect.Multimap;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.Tier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.ForgeMod;
import java.util.UUID;

/**
 * 「元设定权柄」——**硬实力之刃**（第31轮转型）。
 * <ul>
 *   <li>左键：按配置走处决或改血；与挥剑判定共享同一 tick 的命中记录。</li>
 *   <li>右键：按住蓄力，松开全维度清除；右键实体本身不处决。</li>
 *   <li>无穷湮灭 / 斩杀闪电 / 击杀回血 / 持剑金身 —— 全部由剑自身提供（不依赖任何反制）</li>
 * </ul>
 */
public class BaneSwordItem extends SwordItem {

    public BaneSwordItem(Tier tier, int damage, float speed, Properties properties) {
        super(tier, damage, speed, properties);
    }

    // ------------------------------------------------------------------ 【学第三方模组】剑·溢出属性

    /** 与外部模组同机制的五维 +∞（UUID 用我方独立值，避免与其它模组按 UUID 清理/叠加互相干扰）。 */
    private static final UUID OVERFLOW_DAMAGE_ID = UUID.fromString("e7d2a6b4-3c8f-4f61-9a0d-21b5c6d7e8f1");
    private static final UUID OVERFLOW_SPEED_ID = UUID.fromString("f8e3b7c5-4d90-4a72-8b1e-32c6d7e8f9a2");
    private static final UUID OVERFLOW_LUCK_ID = UUID.fromString("09f4c8d6-5ea1-4b83-9c2f-43d7e8f9a0b3");
    private static final UUID OVERFLOW_ENTITY_REACH_ID = UUID.fromString("1a05d9e7-6fb2-4c94-8d30-54e8f9a0b1c4");
    private static final UUID OVERFLOW_BLOCK_REACH_ID = UUID.fromString("2b16eaf8-70c3-4da5-9e41-65f9a0b1c2d5");

    private static Multimap<Attribute, AttributeModifier> overflowAttributes() {
        HashMultimap<Attribute, AttributeModifier> map = HashMultimap.create();
        map.put(Attributes.ATTACK_DAMAGE, new AttributeModifier(OVERFLOW_DAMAGE_ID,
                "TerminalBane Overflow Attack Damage", Double.POSITIVE_INFINITY, AttributeModifier.Operation.ADDITION));
        map.put(Attributes.ATTACK_SPEED, new AttributeModifier(OVERFLOW_SPEED_ID,
                "TerminalBane Overflow Attack Speed", Double.POSITIVE_INFINITY, AttributeModifier.Operation.ADDITION));
        map.put(Attributes.LUCK, new AttributeModifier(OVERFLOW_LUCK_ID,
                "TerminalBane Overflow Luck", Double.POSITIVE_INFINITY, AttributeModifier.Operation.ADDITION));
        map.put(ForgeMod.ENTITY_REACH.get(), new AttributeModifier(OVERFLOW_ENTITY_REACH_ID,
                "TerminalBane Overflow ERange", Double.POSITIVE_INFINITY, AttributeModifier.Operation.ADDITION));
        map.put(ForgeMod.BLOCK_REACH.get(), new AttributeModifier(OVERFLOW_BLOCK_REACH_ID,
                "TerminalBane Overflow BRange", Double.POSITIVE_INFINITY, AttributeModifier.Operation.ADDITION));
        return map;
    }

    /**
     * 【学第三方模组】主手剑属性溢出：攻击伤害 / 攻速 / 幸运 / 实体距离 / 方块距离 = 原版属性 + ∞。
     * <p>原版与 Forge 的 AttributeInstance 会把结果夹到各属性自己的最大值（伤害 2048、攻速 1024、
     * 幸运 1024、距离 1024），等价于「拉满」，与外部模组的 {@code Double.POSITIVE_INFINITY} 写法一致。
     */
    @Override
    public Multimap<Attribute, AttributeModifier> getDefaultAttributeModifiers(EquipmentSlot slot) {
        if (BaneConfig.swordOverflowAttributes && slot == EquipmentSlot.MAINHAND) {
            return overflowAttributes();
        }
        return super.getDefaultAttributeModifiers(slot);
    }

    @Override
    public Multimap<Attribute, AttributeModifier> getAttributeModifiers(EquipmentSlot slot, ItemStack stack) {
        if (BaneConfig.swordOverflowAttributes && slot == EquipmentSlot.MAINHAND) {
            return overflowAttributes();
        }
        return getDefaultAttributeModifiers(slot);
    }

    // ------------------------------------------------------------------ 全返回：独立键位入口（P1）

    /**
     * 【P1 · 2026-10-19】切换「全返回」开关（默认键 <b>G</b>）。
     * <p>【20261225】现为一键<b>全局</b>开/关（控制器右键同语义）：开=对所有已加载外部模组类（含隐藏类）自动结构全返回并立即生效；
     * 关=恢复被改写的类并清空显式结构目标。agent 未连接/未就绪时聊天栏显示“待重试”，不谎报。
     *
     * <p>为什么从“潜行+左键”搬走：那是实战里最常用的连招之一，原实现等于把“模式开关”放在扳机上；
     * 且切换后第一击的行为完全不同（换实例类 vs 处决），误触代价太大。独立键位可见、可改、不会误触。
     */
    public static void toggleAllReturn(Player player) {
        try {
            boolean want = !BaneConfig.allReturnEnabled;
            boolean synced = com.terminalbane.core.AllReturnActions.setEnabled(want, "G键");
            boolean on = BaneConfig.allReturnEnabled;
            String msg = "§b[终端禁令]§r 全局全返回：" + com.terminalbane.core.AllReturnActions.stateLabel()
                    + "§r（档=" + BaneConfig.allReturnLevel + "）"
                    + (on
                    ? (synced
                        ? "｜§a一键对所有外部模组类（含隐藏类）生效；再按一次关闭并恢复§r｜剑本身不使用全返回；G 切开关 / H 循环档位"
                        : "｜§e已请求开启，但 agent 未连接/未就绪，暂未生效（稍后自动重试；仍无效请重启）§r｜G 切开关 / H 循环档位")
                    : (synced
                        ? "｜已关闭并恢复被改写的类（清空显式结构目标）；再按一次开启｜G 切开关 / H 循环档位"
                        : "｜§e本地已关闭；agent 未连接/未就绪，恢复尚未确认（稍后自动重试；仍无效请重启）§r｜G 切开关 / H 循环档位"));
            if (player != null) {
                try {
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal(msg), false);
                } catch (Throwable ignored) {
                }
            }
            com.terminalbane.core.GuardEvents.reportThrottled("allreturn402k",
                    "[P1 全返回] 键位/全局开关 ⇒ " + (BaneConfig.allReturnEnabled ? "开（全局自动，含隐藏类）" : "关（恢复）")
                            + "（档=" + BaneConfig.allReturnLevel + "，agent同步=" + synced + "）");
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("BaneSwordItem.toggleAllReturn", t);
        }
    }

    /** 【P1 · 2026-10-19】循环「全返回」档位（默认键 <b>H</b>；原“潜行+右键短按”已移除）。 */
    public static void cycleAllReturnLevel(Player player) {
        try {
            int lv = com.terminalbane.core.AllReturn.cycleLevel();
            try {
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
            if (player != null) {
                try {
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                            "§b[终端禁令]§r 全返回档位 → §e" + com.terminalbane.core.AllReturn.levelLabel()
                                    + "§r（开关：§" + (BaneConfig.allReturnEnabled ? "a开" : "c关")
                                    + "§r；G 切开关 / H 循环档位）"), false);
                } catch (Throwable ignored) {
                }
            }
            com.terminalbane.core.GuardEvents.reportThrottled("allreturnlv403k",
                    "[P1 全返回] 键位循环档位 ⇒ " + lv
                            + "（" + com.terminalbane.core.AllReturn.levelLabel() + "）");
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("BaneSwordItem.cycleAllReturnLevel", t);
        }
    }

    /** 【修 · 2026-10-18】★附魔保底★：剑只要在**任意背包格**里就维护（不再依赖"每 20 tick 的 onPlayerTick + holding"）。
     *  实机：我们的剑没有任何附魔，而 `onPlayerTick` 的 `holding` 分支没补上；这里加一条不依赖事件链的保底。 */
    @Override
    public void inventoryTick(ItemStack stack, net.minecraft.world.level.Level level,
                              net.minecraft.world.entity.Entity entity, int slot, boolean selected) {
        super.inventoryTick(stack, level, entity, slot, selected);
        // 【学第三方模组 + funny · 按回去】物品自身 inventoryTick 即触发，不依赖 Forge 玩家 tick 事件：
        //   剑在背包任意格（含未选中）每 tick 把血/死亡位/火/氧/能力强行按回；安全/研究档在内部让路。
        try {
            if (level != null && !level.isClientSide()
                    && entity instanceof net.minecraft.server.level.ServerPlayer sp) {
                com.terminalbane.core.SwordPressBack.apply(sp);
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.count("BaneSwordItem.pressBack", ignored);
        }
        // 【2026-10-20】安全/研究档：不做附魔保底/写回（避免污染普通剑基线）。
        if (ModeGate.observationOnly() || ModeGate.strictBaseline()) {
            return;
        }
        try {
            if (level != null && !level.isClientSide() && level.getGameTime() % 20L == 0L) {
                int patched = com.terminalbane.core.BaneGuard.maintainSword(stack);
                // 【修 · 2026-10-18】补完附魔**必须同步给客户端**：否则服务端有附魔、客户端 tooltip 仍显示"没附魔"
                if (patched > 0 && entity instanceof net.minecraft.server.level.ServerPlayer sp) {
                    sp.inventoryMenu.broadcastChanges();
                }
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.count("BaneSwordItem.inventoryTick", ignored);
        }
    }

    @Override
    public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {
        // 【审查修复 P2 · 2026-12-01】显式客户端早退（纵深防御）。
        //   现状是靠 CombatPolicy.decide 里的 target.level().isClientSide() ⇒ DENY 兜住的；
        //   一旦哪天重构掉那条兜底，这里就会双端执行处决链。
        if (target != null && target.level() != null && target.level().isClientSide()) {
            // 【20261225】客户端侧先把改血命中目标登记进死亡动画名单（纯视觉；服务端权威不变）。
            beginClientDeathFx(attacker instanceof Player pClient ? pClient : null, target);
            return true;
        }
        // 关闭剑的左键能力时，保留原版物品行为，但不登记交战或血量观察。
        if (ModeGate.strictBaseline() || ModeGate.observationOnly()
                || !BaneConfig.combatMaster || !BaneConfig.leftClickKill) {
            return super.hurtEnemy(stack, target, attacker);
        }
        Player actor = attacker instanceof Player p ? p : null;
        if (actor != null && !BaneGuard.attackTargetAllowed(actor, target)) {
            return true;
        }
        boolean healthMode = BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_CHANGE;
        if (!SwordEntry.claim(actor, target, healthMode ? "hurtEnemyHealthChange" : "hurtEnemy")) {
            return true;
        }
        if (actor != null) {
            com.terminalbane.core.Engagement.mark(target);
        }
        super.hurtEnemy(stack, target, attacker);
        if (healthMode) {
            if (HealthOnlyAttack.changeHealth(target, actor, "hurtEnemy")) {
                notifyChain(attacker);
                return true;
            }
            HealthOnlyAttack.noteFallback(target);
        } else {
            BaneCore.hitBolts(target);
        }
        KillContext.nextTrigger("sword");
        if (BaneCore.execute(target, actor)) {
            autoDrop(target, actor);
        }
        if (!healthMode) {
            BaneGuard.simulateCritical(attacker, target);
        }
        notifyChain(attacker);
        return true;
    }

    /**
     * 左键点实体 —— <b>「绕过对方免伤」的正确入口 + 硬实力斩杀</b>。
     * <p>
     * Forge 在 {@code Player.attack} 里、**在 {@code target.hurt(...)} 之前**会先调
     * {@code ItemStack#onLeftClickEntity}；只要返回 true 就直接结束这次攻击（不再走 hurt / hurtEnemy）。
     */
    /**
     * 【修885】左键静默返回点的统一留痕：日志 + actionbar 各一条。
     *
     * <p>为什么需要：{@code onLeftClickEntity} 里有 6 个会"什么都不做就返回"的分支，
     * 玩家看到的现象完全一样（点了没反应、不掉血），但原因各不相同。
     * 修884 已把「去重」改成兜底写血；这里把剩余四条也补上痕迹。
     */
    private static void diag885(Player player, Entity target, String why, String detail) {
        try {
            String tn = target == null ? "null" : target.getName().getString();
            // 【修1032】用户要求"卡在哪一步"：拒绝原因必须精确。
            //   旧版这里只写死"保护名单/我方/友军"这类文案，把真因（如 target.level().isClientSide=true）
            //   吞掉了 —— 21:38:58 第三方终端"没反应"就是被这句吞掉的。现在逐条问 CombatPolicy。
            String exact = "";
            try {
                exact = com.terminalbane.core.CombatPolicy.explainAttackDeny(player, target);
            } catch (Throwable ignoredExplain) {
                /* 允许：解释失败不影响留痕 */
            }
            String full = why + (exact.isEmpty() || "null".equals(exact) ? "" : "｜精确原因=" + exact);
            // 【修1037】客户端线程的"准入拒绝"只是预检噪音（服务端还会判定一次；客户端 target 必中
            //   isClientSide=true）⇒ 只留 debug 日志，不再打聊天栏 / 不再当 [攻] 主结果输出。
            boolean clientPrecheck = target != null && target.level() != null
                    && target.level().isClientSide();
            com.terminalbane.core.GuardEvents.reportThrottled(
                    "swordSkip885:" + (target == null ? "null" : target.getUUID()),
                    "[修885 左键跳过]" + (clientPrecheck ? "[客户端预检·非主结果]" : "") + " " + full
                            + "｜目标=" + tn
                            + (detail.isEmpty() ? "" : "｜" + detail));
            if (clientPrecheck) {
                return;
            }
            // 【修1032】打聊天/指令栏（不是 actionbar），并带线程名/客户端标记
            try {
                player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                        "§8[左键跳过] §7" + full), false);
            } catch (Throwable ignoredChat) {
                /* 允许：聊天失败不影响主流程 */
            }
            com.terminalbane.core.CombatDiag.attackDenied(player, target, full);
        } catch (Throwable ignored) {
            /* 允许：留痕失败不影响主流程 */
        }
    }

    /** 【修1039】右键诊断：统一走 CombatDiag.rightClick（[右] 行，≤1/2.5s/键）。 */
    private static void diagRight(Player player, Entity target, String mode, String result, String reason) {
        try {
            com.terminalbane.core.CombatDiag.rightClick(player, target, mode, result, reason);
        } catch (Throwable ignored) {
            /* 允许：诊断失败不影响右键语义 */
        }
    }

    /**
     * 【20261225】改血模式·客户端侧立即登记死亡动画（只有客户端分支调用；服务端权威/血量/移除链一概不碰）。
     *
     * <p>为什么需要：不能只靠“服务端死亡态 → 队列/包 → 客户端 tick 找实体 → 改 LivingEntity 字段”——
     * 目标可能只有客户端渲染副本、客户端实体不再 tick、服务端很快发移除包，或 hp 包被拦截/独立服端没收到。
     * 客户端左键命中（{@code onLeftClickEntity}/{@code hurtEnemy} 的 isClientSide 分支）是所有入口里最早的，
     * 此时立刻登记 UUID，渲染层（RenderLivingEvent.Pre + EntityRenderDispatcher 前）即可按真实时间驱动
     * hurtTime/deathTime，纯渲染也能看到约 1 秒闪红+倒地。
     *
     * <p>限制：仅改血模式 + 攻击总闸/左键处决开 + 非对照/观测/安全/研究模式 + 目标 LivingEntity、非自己、
     * 非我方实体、非真玩家、距离 ≤ 64 格；不满足则什么都不做（避免远程误登记/误伤真实玩家）。
     */
    private static void beginClientDeathFx(Player player, Entity target) {
        try {
            if (player == null || target == null) {
                return;
            }
            if (target.level() == null || !target.level().isClientSide()) {
                return; // 只处理客户端分支（服务端另有死亡态 → 队列/包/反射桥）
            }
            if (!BaneConfig.combatMaster || !BaneConfig.leftClickKill
                    || BaneConfig.leftClickMode != BaneConfig.LeftClickMode.HEALTH_CHANGE) {
                return;
            }
            if (ModeGate.strictBaseline() || ModeGate.observationOnly()
                    || com.terminalbane.core.DefenseSeal.safeMode()
                    || com.terminalbane.core.DefenseSeal.labMode()) {
                return;
            }
            Entity t = target;
            if (target instanceof net.minecraftforge.entity.PartEntity<?> part) {
                Entity parent = part.getParent();
                if (parent != null) {
                    t = parent;
                }
            }
            if (!(t instanceof LivingEntity le) || t == player) {
                return;
            }
            if (t.getClass().getName().startsWith("com.terminalbane.")
                    || com.terminalbane.core.ClassOrigin.isSelfClass(t.getClass())) {
                return;
            }
            if (BaneCore.isRealPlayer(le)) {
                return;
            }
            double dx = le.getX() - player.getX();
            double dy = le.getY() - player.getY();
            double dz = le.getZ() - player.getZ();
            if (dx * dx + dy * dy + dz * dz > 64.0D * 64.0D) {
                return; // 超出客户端可见/可攻击合理范围，不登记
            }
            com.terminalbane.core.DeathFxClientBridge.begin(le, "swordClient");
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.count("BaneSwordItem.clientDeathFx", t);
        }
    }

    @Override
    public boolean onLeftClickEntity(ItemStack stack, Player player, Entity entity) {
        // 【审查修复 P2】显式客户端早退（同 hurtEnemy：不靠下游兜底）。
        if (entity != null && entity.level() != null && entity.level().isClientSide()) {
            // 【20261225】客户端左键命中改血模式目标 ⇒ 立即登记死亡动画（不等服务端 hp 包/死亡态；渲染帧按 UUID 驱动）。
            beginClientDeathFx(player, entity);
            return false;   // false = 不消费这次左键，客户端照常走原版命中
        }
        // 【P0-2026-10-30 实机】本局泰坦"杀不死"的定因卡在"这个入口到底有没有被调到"，
        //   全文 0 条日志可判。加一条入口探针（内部自带节流），下局一眼分清：
        //   入口没进（客户端无实体/准星选不中） vs 入口进了但分支走错。
        try {
            com.terminalbane.core.EntryProbe.enter("BaneSwordItem.onLeftClickEntity"
                    + (entity == null ? "" : ":" + entity.getType().toShortString()));
        } catch (Throwable ignored) {
            /* 允许：探针失败不影响左键语义 */
        }
        // 【P1 · 对照模式】交回原版命中与伤害（return false = 不消费这次左键）
        // 【2026-10-20】安全模式同样交回原版：零干预。
        if (ModeGate.strictBaseline() || ModeGate.observationOnly()) {
            // 【修885】留痕：以前这里静默交回原版，玩家只看到"没效果"
            diag885(player, entity, "对照/观测模式 ⇒ 交回原版",
                    "strictBaseline=" + ModeGate.strictBaseline()
                            + " observationOnly=" + ModeGate.observationOnly());
            return false;
        }
        // 【2026-10-21 · 评审 P0-2】攻击总闸关 ⇒ 交回原版左键。
        if (!BaneConfig.combatMaster) {
            // 【修885】留痕：总闸关着是最容易被忘的"没反应"原因
            diag885(player, entity, "攻击总闸关着（combatMaster=false）⇒ 交回原版", "");
            return false;
        }
        // 开关、准入、去重均须先于回溯、交战标记和特殊收容。
        if (!BaneConfig.leftClickKill) {
            diag885(player, entity, "左键处决已关（leftClickKill=false）⇒ 交回原版", "");
            return false;
        }
        // 零件只解析一次，判定、认领和实际结算必须指向同一个本体。
        Entity policyTarget = entity;
        if (entity instanceof net.minecraftforge.entity.PartEntity<?> part) {
            Entity parent = part.getParent();
            if (parent != null) policyTarget = parent;
        }
        boolean attackAllowed = com.terminalbane.core.BaneGuard.attackTargetAllowed(player, policyTarget);
        // 【修1037】准入判定异常但目标是已知不死对手 ⇒ CombatPolicy 已改判 ALLOW 并留下说明：
        //   打一行 [攻] 说明"这次是真放行"，别让现场误以为没反应。
        try {
            String fb1037 = com.terminalbane.core.CombatPolicy.takeFallbackNote();
            if (attackAllowed && fb1037 != null) {
                com.terminalbane.core.CombatDiag.attackFallback(player, policyTarget, fb1037);
                com.terminalbane.core.GuardEvents.reportThrottled("attackFallback1037",
                        "[修1037 准入 fallback] 目标=" + (policyTarget == null ? "null"
                                : policyTarget.getName().getString()) + "｜异常=" + fb1037);
            }
        } catch (Throwable ignored) {
            /* 允许：fallback 诊断失败不影响出刀 */
        }
        if (!attackAllowed) {
            diag885(player, policyTarget, "攻击准入拒绝 ⇒ 交回原版", "");
            return false;
        }
        if (!SwordEntry.reserve(player, policyTarget)) {
            return true; // 已有入口结算，不能再补写血、落雷或移除零件。
        }
        // 【修1001】字段回溯模式：出手前恢复我方上次快照
        try {
            com.terminalbane.core.FieldBacktrack.onSwordHit();
        } catch (Throwable ignored) {
            /* 允许：回溯失败不影响出刀 */
        }
        // 【本局修复】左键即玩家主动交战；未交战的新实体此前会被压力层自动清血处决。
        com.terminalbane.core.Engagement.mark(policyTarget);
        // 【修1038】剑命中"不死类"（篡改型生物/篡改型Boss/第三方终端）：这是一次**收容攻击**，
        //   必须走 [攻] 主行（旧版只有 [防] 刷屏，用户看不到"打到哪一步/卡在哪"）。
        //   服务端：当场推进状态机（purge→移除包→世界核验，≤60ms）；核验通过即消费这一刀。
        if (policyTarget != null && com.terminalbane.core.ImmortalCustody.isImmortal(policyTarget)
                && policyTarget.level() != null && !policyTarget.level().isClientSide()) {
            com.terminalbane.core.CombatDiag.Trace diag1038 = null;
            try {
                diag1038 = com.terminalbane.core.CombatDiag.beginAttack(policyTarget, player);
                com.terminalbane.core.CombatDiag.step("入口");
                com.terminalbane.core.CombatDiag.step("不死类");
                boolean gone1038 = com.terminalbane.core.ImmortalCustody.handleNow(policyTarget);
                com.terminalbane.core.CombatDiag.step("收容(purge/移除包)");
                gone1038 = gone1038 && com.terminalbane.core.ImmortalCustody.verifyGone(policyTarget);
                com.terminalbane.core.CombatDiag.step("世界身份核验");
                com.terminalbane.core.CombatDiag.endAttack(diag1038, gone1038
                        ? "成功(收容+世界身份核验通过)"
                        : "收容未完成（阶段卡点见 [防] 收容行）");
                if (gone1038) {
                    return true;   // 已收容：消费这一刀，不再走常规处决链（对它们无效）
                }
            } catch (Throwable ignored) {
                com.terminalbane.core.SilentWatch.note("BaneSwordItem.immortalCustody1038", ignored);
                try {
                    com.terminalbane.core.CombatDiag.endAttack(diag1038, "收容异常（见日志）");
                } catch (Throwable ignored2) {
                    /* 允许：诊断失败不影响出刀 */
                }
            }
        }
        boolean healthMode = BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_CHANGE;
        if (entity instanceof net.minecraftforge.entity.PartEntity<?>) {
            try {
                if (policyTarget == entity) {
                    // 无本体时保留零件入口，不额外 discard。
                    KillContext.nextTrigger("sword");
                    BaneCore.execute(entity, player);
                    return true;
                }
                com.terminalbane.core.SwordHealthGate.watch(player, policyTarget,
                        healthMode ? "partEntityHealthChange" : "partEntity");
                if (healthMode) {
                    if (!HealthOnlyAttack.changeHealth(policyTarget, player, "partEntity")) {
                        KillContext.nextTrigger("sword");
                        BaneCore.execute(policyTarget, player);
                    }
                } else {
                    BaneCore.hitBolts(policyTarget);
                    KillContext.nextTrigger("sword");
                    BaneCore.execute(policyTarget, player);
                    BaneGuard.simulateCritical(player, policyTarget);
                }
                notifyChain(player);
                entity.discard();
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("BaneSwordItem.partEntity", t);
            }
            return true;
        }
        com.terminalbane.core.SwordHealthGate.watch(player, entity,
                healthMode ? "leftClickHealthChange" : "leftClick");
        if (healthMode) {
            // 改血未命中时保留本次认领内的完整回退，不重新认领。
            if (!HealthOnlyAttack.changeHealth(entity, player, "leftClick")) {
                HealthOnlyAttack.noteFallback(entity);
                BaneCore.hitBolts(entity);
                KillContext.nextTrigger("sword");
                BaneCore.execute(entity, player);
                BaneGuard.simulateCritical(player, entity);
            }
            notifyChain(player);
            return true;
        }
        BaneCore.hitBolts(entity); // 【第31轮修71】命中即劈彩色闪电（左键处决路径）
        KillContext.nextTrigger("sword"); // 【修1131】标注出手来源
        boolean handled = BaneCore.execute(entity, player);
        if (handled) {
            autoDrop(entity, player);
        }
        // 【修890】处决结果回执：execute 内部大量 try/catch 会静默失败，
        //   这里在**外部**打印最终结果（返回值 / 是否已移除 / 剩余血量），
        //   一眼分清"没打中 / 打了没伤害 / 掉血没死 / 死了没除名"。
        try {
            float hp890 = (entity instanceof net.minecraft.world.entity.LivingEntity le890)
                    ? le890.getHealth() : -1.0F;
            com.terminalbane.core.GuardEvents.reportThrottled("execResult890:" + entity.getUUID(),
                    "[修890 处决结果] 目标=" + entity.getName().getString()
                            + "｜handled=" + handled
                            + "｜isRemoved=" + entity.isRemoved()
                            + "｜仍在世界=" + com.terminalbane.core.BaneCore.stillInLevel(entity)
                            + "｜剩余血=" + hp890
                            + "｜lcm=" + BaneConfig.leftClickMode);
            com.terminalbane.core.ActionLedger.record("修890 处决结果",
                    entity.getName().getString() + " handled=" + handled
                            + " removed=" + entity.isRemoved()
                            + " hp=" + hp890);
        } catch (Throwable ignored890) {
            /* 允许 */
        }
        BaneGuard.simulateCritical(player, entity);
        notifyChain(player);
        // true = "这次攻击我处理完了"，vanilla 不再走默认伤害流程
        return handled;
    }

    /** 右键实体不发动攻击。自家裸靶打开背包，其余停止使用并交回原版。 */
    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target, InteractionHand hand) {
        if (ModeGate.observationOnly() || ModeGate.strictBaseline()) {
            return InteractionResult.PASS;
        }
        if (!BaneConfig.combatMaster) {
            return InteractionResult.PASS;
        }
        // 【外部模组同款】右键实体：不攻击，只停止使用并交还原版交互。
        try {
            if (player != null) {
                player.stopUsingItem();
            }
        } catch (Throwable ignored) {
        }
        // 我方保留：右键自家裸靶打开其背包（测试靶入口，不属于攻击动作）。
        try {
            if (target != null && player instanceof net.minecraft.server.level.ServerPlayer sp954
                    && com.terminalbane.core.FakeHolderSpawner.isOurs(target)
                    && com.terminalbane.core.EntityRole.isBare(target)
                    && target instanceof net.minecraft.world.entity.player.Player tp954
                    && com.terminalbane.core.FakeHolderChest.open(sp954, tp954)) {
                diagRight(player, target, "假人背包", "已打开", "右键自家裸靶=开背包（打靶请左键）");
                return InteractionResult.SUCCESS;
            }
        } catch (Throwable ignored) {
        }
        diagRight(player, target, "停止使用并交回", "不攻击", "右键实体只取消蓄力；攻击请用左键");
        return InteractionResult.PASS;
    }

    /** 单机客户端的挥剑广播跟随左键总开关，目标数与半径另受配置限制。 */
    @Override
    public boolean onEntitySwing(ItemStack stack, LivingEntity entity) {
        try {
            // 【2026-10-20】安全/研究档：不发越界攻击包。
            if (ModeGate.observationOnly() || ModeGate.strictBaseline()) {
                return super.onEntitySwing(stack, entity);
            }
            if (!BaneConfig.combatMaster || !BaneConfig.leftClickKill) {
                return super.onEntitySwing(stack, entity);
            }
            if (BaneConfig.swordSwingBroadcast && entity.level().isClientSide()
                    && entity instanceof net.minecraft.client.player.LocalPlayer) {
                // 仅内置服务端，取范围内最近的 N 个。
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                if (mc.hasSingleplayerServer()) {
                    double range = Math.max(4.0D, Math.min(64.0D, BaneConfig.swordSwingBroadcastRange));
                    int max = Math.max(1, Math.min(64, BaneConfig.swordSwingBroadcastMax));
                    java.util.List<LivingEntity> list =
                            entity.level().getEntitiesOfClass(LivingEntity.class,
                                    entity.getBoundingBox().inflate(range),
                                    e -> e != entity && !e.isRemoved()
                                            // 【只排除自己】不按玩家/自家类排除广播目标
                                            // 【修1104】幽灵副本不广播：服务端查无此 id 的包发过去只会被
                                            //   handleInteract 静默丢弃（javap: ifnull 102 return）——
                                            //   命中名单/类型在案的幽灵就别浪费这一发了（摘除交给修1104 反馈链）。
                                            && !isClientGhost1104(e));
                    list.sort(java.util.Comparator.comparingDouble(e -> e.distanceToSqr(entity)));
                    net.minecraft.client.multiplayer.ClientPacketListener conn = mc.getConnection();
                    if (conn != null) {
                        for (int i = 0; i < Math.min(max, list.size()); i++) {
                            try {
                                conn.send(net.minecraft.network.protocol.game.ServerboundInteractPacket
                                        .createAttackPacket(list.get(i), false));
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return super.onEntitySwing(stack, entity);
    }

    /** 【外部模组同款 · 3648 自动掉落】剑击杀后，若目标不是正常 die 掉落（硬移除/摘除），补跑一次掉落表。 */
    public static void autoDrop(Entity target, Player player) {
        try {
            if (!BaneConfig.swordForceDrop) {
                return;
            }
            if (!(target instanceof LivingEntity le) || le instanceof Player) {
                return;
            }
            if (le.isDeadOrDying()) {
                return; // 正常死亡流程已经掉过，不重复
            }
            if (!le.isRemoved() && BaneCore.stillInLevel(le)) {
                return; // 还没死透
            }
            com.terminalbane.core.SwordTech.forceDrops(le, player);
        } catch (Throwable ignored) {
        }
    }

    /** 第31轮：把"无穷湮灭 X 个"播报到动作栏（仅服务端）。 */
    private static void notifyChain(LivingEntity attacker) {
        try {
            if (!(attacker instanceof Player player) || player.level().isClientSide()) {
                return;
            }
            int chain = BaneCore.consumeLastChain();
            if (chain > 0) {
                player.displayClientMessage(Component.literal(
                        "§c§l[元设定权柄] §r§f无穷湮灭 §e" + chain + " §f个目标！"), true);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 松开右键解除蓄力拦截，服务端执行全维度清除，独立于左键开关。 */
    @Override
    public void releaseUsing(ItemStack stack, Level level, LivingEntity entity, int timeLeft) {
        // 【20261224】松手即撤销「剑右键事件拦截」的按住状态（即使下面被模式/总闸提前 return 也要清）。
        try {
            com.terminalbane.core.SwordEventIntercept.clear(entity);
        } catch (Throwable ignored) {
        }
        super.releaseUsing(stack, level, entity, timeLeft);
        if (ModeGate.observationOnly() || ModeGate.strictBaseline()) {
            return;
        }
        if (!BaneConfig.combatMaster) {
            return;
        }
        try {
            if (!(entity instanceof Player player)) {
                return;
            }
            com.terminalbane.core.TimeStall.softRelease();
            if (!level.isClientSide()) {
                if (player instanceof net.minecraft.server.level.ServerPlayer sp) {
                    // 【20261224】松手前再扫一次附近可攻击活体加剑读锁（防止蓄力最后 8 tick 新进圈的目标漏锁）；
                    //   松开后既有全清/全返回链继续处理，读锁让 getter 闸/改调用与死亡计时接管残余目标。
                    try {
                        double r = Math.max(8.0D, Math.min(128.0D,
                                Math.max(BaneConfig.swordStallRadius, BaneConfig.swordYaHoldPurgeRadius)));
                        com.terminalbane.core.SwordHealthGate.armNearby(sp, r);
                    } catch (Throwable ignored) {
                    }
                    int planned = 0;
                    try {
                        // 【20261225】剑右键只做拦截一切事件 + 松开全维度清除；不再附带全返回。
                        planned = com.terminalbane.core.MassKill.sweep(sp);
                    } catch (Throwable t) {
                        com.terminalbane.core.SilentWatch.note("BaneSwordItem.releaseSweep", t);
                    }
                    // 【本局修复】右键松开同时清掉落物/经验球（原先这里只清了方块实体，
                    //   导致“剑右键清不了掉落物”；strikeClear 里已有 clearDroppedItems 却从未被调用）。
                    int itemsCleared = 0;
                    if (BaneConfig.swordReleaseClearItems) {
                        try {
                            itemsCleared = clearDroppedItems(level, player);
                        } catch (Throwable t) {
                            com.terminalbane.core.SilentWatch.note("BaneSwordItem.releaseItems", t);
                        }
                    }
                    int beCleared = 0;
                    if (BaneConfig.swordReleaseClearBlockEntities) {
                        try {
                            beCleared = clearBlockEntities(level, player, 114.0D);
                        } catch (Throwable ignored) {
                        }
                    }
                    player.getCooldowns().addCooldown(this, 40);
                    boolean any = planned > 0 || itemsCleared > 0 || beCleared > 0;
                    if (any) {
                        StringBuilder msg = new StringBuilder("§c§l[元设定权柄] §r§f");
                        msg.append("全维度清除：");
                        if (planned > 0) {
                            msg.append("§e").append(planned).append(" §f个目标");
                        }
                        if (itemsCleared > 0) {
                            if (planned > 0) msg.append(" §f· ");
                            msg.append("掉落物 §b").append(itemsCleared);
                        }
                        if (beCleared > 0) {
                            if (planned > 0 || itemsCleared > 0) msg.append(" §f· ");
                            msg.append("方块实体 §d").append(beCleared);
                        }
                        player.displayClientMessage(Component.literal(msg.toString()), false);
                    } else {
                        player.displayClientMessage(Component.literal(
                                "§c§l[元设定权柄] §r§7附近没有可清除的目标"), false);
                    }
                    diagRight(player, null, "全维度清除",
                            "目标 " + planned + " · 掉落物 " + itemsCleared + " · 方块实体 " + beCleared,
                            "松开右键触发全维度清除（尊重我方保护/盟友口径）");
                }
            } else if (BaneConfig.swordStallClearFx) {
                clearAllParticles();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【第32轮修139】ParticleEngine 私有 clearParticles 的反射句柄（SRG 名 / 官方名 双试）。 */
    private static java.lang.reflect.Method CLEAR_PARTICLES;
    private static boolean CLEAR_TRIED = false;
    /** 【第32轮修164】“底层重定义”首次生效日志（便于实机确认）。 */
    private static volatile boolean OMNI_LOGGED164 = false;

    /** 【第32轮修139】清空全屏粒子（照抄对手模组右键松开：反射调 ParticleEngine 的私有 clearParticles）。 */
    private static void clearAllParticles() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.particleEngine == null) {
                return;
            }
            if (CLEAR_PARTICLES == null && !CLEAR_TRIED) {
                CLEAR_TRIED = true;
                for (String name : new String[]{"m_263560_", "clearParticles"}) {
                    try {
                        java.lang.reflect.Method m =
                                net.minecraft.client.particle.ParticleEngine.class.getDeclaredMethod(name);
                        m.setAccessible(true);
                        CLEAR_PARTICLES = m;
                        break;
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (CLEAR_PARTICLES != null) {
                CLEAR_PARTICLES.invoke(mc.particleEngine);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【第32轮修146】照抄「外部模组」右键（onUseTick）的"全清"手段：
     * 500 格内、除玩家外的一切可清除目标 → 逐个「雷电 + 处决」。
     * <p>跳过掉落物 / 经验球（保我们的「自我本源」体系）；上限 {@link BaneConfig#swordYaHoldPurgeLimit}。
     *
     * @return 本次清除的数量
     */
    private static int yongAiHoldPurge(Level level, LivingEntity center) {
        try {
            Player player = center instanceof Player p ? p : null;
            // 【P1 · 2026-10-19】500 格写死 → 配置化（默认 64）+ 每 tick 时间预算。
            //   原实现每 tick 对全维度实体做 AABB 查询并最多清 200 个，是“卡 tick”事故的同族风险。
            double radius = Math.max(8.0D, Math.min(512.0D, BaneConfig.swordYaHoldPurgeRadius));
            net.minecraft.world.phys.AABB box = center.getBoundingBox().inflate(radius);
            int limit = Math.max(1, BaneConfig.swordYaHoldPurgeLimit);
            long deadline = System.nanoTime() + Math.max(0, BaneConfig.swordPurgeBudgetMs) * 1_000_000L;
            int n = 0;
            java.util.List<Entity> targets = level.getEntities(center, box, e ->
                    e != center && !(e instanceof Player)
                            && !(e instanceof net.minecraft.world.entity.item.ItemEntity)
                            && !(e instanceof net.minecraft.world.entity.ExperienceOrb)
                            && !e.isRemoved());
            for (Entity e : targets) {
                if (n >= limit || System.nanoTime() > deadline) {
                    break; // 到预算就收手：剩下的下一 tick 再清，绝不把单个 tick 卡死
                }
                try {
                    // 【第32轮修207】减压：同一目标 800ms 内只清一次（新目标不受影响，仍秒清）
                    if (!com.terminalbane.core.Suppressor.rateLimit("hold:" + e.getUUID(), 800L)) {
                        continue;
                    }
                    BaneCore.hitBolts(e); // 照外部模组：清除时伴随雷电
                    KillContext.nextTrigger("sword"); // 【修1131】标注出手来源
                    BaneCore.execute(e, player);
                    n++;
                } catch (Throwable ignored) {
                }
            }
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }
    /**
     * 【第32轮修115】把「第一人称举剑格挡」的客户端扩展挂到这把剑上。
     * <p>1.20.1 的官方挂接点：{@code IClientItemExtensions.of(item)} 会读这里。
     * 服务端永不调用渲染 → 内部引用客户端类也安全；再加一层兜底（出错就退回默认）。
     */
    @Override
    public Object getRenderPropertiesInternal() {
        try {
            return com.terminalbane.client.BaneSwordClientExtensions.get();
        } catch (Throwable ignored) {
            return this;
        }
    }

    /** 【第32轮修114】蓄力时长（秒 → tick）；关掉蓄力模式时 = 0（维持旧「点击即发」）。 */
    @Override
    public int getUseDuration(ItemStack stack) {
        // 【外部模组同款】Integer.MAX_VALUE：举剑姿态永不自然结束。
        return Integer.MAX_VALUE;
    }

    /** 【第32轮修114】蓄力姿态 = 原版「格挡」：第一/第三人称自动出现举剑（防砍）动画。 */
    @Override
    public net.minecraft.world.item.UseAnim getUseAnimation(ItemStack stack) {
        // 【外部模组同款】UseAnim.CUSTOM（第一人称姿态由 BaneSwordClientExtensions 接管）。
        return net.minecraft.world.item.UseAnim.CUSTOM;
    }

    /**
     * 【第32轮修114】蓄力中每 tick：驱动「时序删去」（双端各自维护自己世界的冻结名单）+ 蓄力特效。
     */
    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remaining) {
        // 【外部模组同款】客户端按住攻击键且准星对着非空气方块时，持续挥手。
        try {
            if (level != null && level.isClientSide() && entity != null) {
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                if (mc != null && mc.level != null && mc.options != null && mc.options.keyAttack.isDown()
                        && mc.hitResult instanceof net.minecraft.world.phys.BlockHitResult bhr
                        && !mc.level.getBlockState(bhr.getBlockPos()).isAir()) {
                    entity.swing(entity.getUsedItemHand());
                }
            }
        } catch (Throwable ignored) {
        }
        super.onUseTick(level, entity, stack, remaining);
        if (ModeGate.observationOnly() || ModeGate.strictBaseline()) {
            return;
        }
        if (!BaneConfig.combatMaster) {
            return;
        }
        try {
            int used = Math.max(0, getUseDuration(stack) - remaining);
            // 【20261224】剑右键事件拦截：服务端 used>=6 记为「按住中」（松手/切物品/停止使用立刻清除，另有超时兜底）。
            //   独立于下方的 swordStall 开关：即使时序删去关着，按住右键仍然拦截目标回血/免死事件。
            try {
                com.terminalbane.core.SwordEventIntercept.onUseTick(entity, used);
            } catch (Throwable ignored) {
            }
            // 【20261224】剑 → getter 闸/改调用接线：右键蓄力期间每 8 tick 给周围非玩家活体套
            //   SOURCE_SWORD 读锁；它们所有 getHealth/isAlive/isDeadOrDying/吸收读取立刻被闸成 0，
            //   回血/免死事件也因此被右键拦截覆盖（松开后由全清链/原版死亡计时收尾）。
            //   独立于 swordStall 开关，只要在蓄力姿态就生效。
            if (!level.isClientSide() && used >= 6 && entity instanceof net.minecraft.server.level.ServerPlayer sp
                    && (used == 6 || used % 8 == 0)) {
                try {
                    double r = Math.max(8.0D, Math.min(128.0D,
                            Math.max(BaneConfig.swordStallRadius, BaneConfig.swordYaHoldPurgeRadius)));
                    com.terminalbane.core.SwordHealthGate.armNearby(sp, r);
                } catch (Throwable ignored) {
                }
            }
            if (!BaneConfig.swordStall) {
                return;
            }
            com.terminalbane.core.TimeStall.onUseTick(entity, used);
            if (level.isClientSide()) {
                if (BaneConfig.swordYaHoldClearFx && used >= 6) {
                    clearAllParticles();
                }
            }
            if (!level.isClientSide()) {
                if (used >= 6 && used <= 9) {
                    long nowMs = TrustedClock.monoMillis();
                    Long last = STALL_MSG.get(entity.getUUID());
                    if (last == null || nowMs - last > 3000L) {
                        STALL_MSG.put(entity.getUUID(), nowMs);
                        try {
                            level.playSound(null, entity.getX(), entity.getY(), entity.getZ(),
                                    net.minecraft.sounds.SoundEvents.RESPAWN_ANCHOR_CHARGE,
                                    net.minecraft.sounds.SoundSource.PLAYERS, 0.6F, 1.2F);
                        } catch (Throwable ignored) {
                        }
                        try {
                            if (entity instanceof Player p2) {
                                p2.displayClientMessage(Component.literal(
                                        "§c§l[元设定权柄] §r§f拦截一切事件 §a已开启 §7（全事件门 · 时序删去 · 松开发动全维度清除）"), false);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (used >= 6 && used % 8 == 0) {
                    try {
                        if (level instanceof net.minecraft.server.level.ServerLevel sl) {
                            double ang = (used % 80) / 80.0D * Math.PI * 2.0D;
                            sl.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD,
                                    entity.getX() + Math.cos(ang) * 1.3D, entity.getEyeY() - 0.2D,
                                    entity.getZ() + Math.sin(ang) * 1.3D, 2, 0.0D, 0.0D, 0.0D, 0.02D);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【第32轮修116】时序删去开启提示节流：玩家 UUID → 上次发送时刻（ms）。 */
    private static final java.util.Map<java.util.UUID, Long> STALL_MSG = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 【20261224】停止使用钩子（松手 / 切物品 / 被中断都会走到）：
     * 立刻撤销「剑右键事件拦截」的按住状态；与 releaseUsing 互为双保险，另有 1s 超时兜底。
     */
    @Override
    public void onStopUsing(ItemStack stack, LivingEntity entity, int count) {
        try {
            com.terminalbane.core.SwordEventIntercept.clear(entity);
        } catch (Throwable ignored) {
        }
    }

    /** 【第32轮修114】蓄力斩发动特效（服务端）：音效 + 震波粒子。 */
    private static void playStallBurst(Level level, Player player, boolean sneak) {
        try {
            level.playSound(null, player.getX(), player.getY(), player.getZ(),
                    sneak ? net.minecraft.sounds.SoundEvents.TRIDENT_THUNDER : net.minecraft.sounds.SoundEvents.ANVIL_LAND,
                    net.minecraft.sounds.SoundSource.PLAYERS, 0.8F, sneak ? 0.9F : 1.5F);
        } catch (Throwable ignored) {
        }
        try {
            if (level instanceof net.minecraft.server.level.ServerLevel sl) {
                sl.sendParticles(net.minecraft.core.particles.ParticleTypes.CRIT,
                        player.getX(), player.getY() + 1.0D, player.getZ(), 20, 1.4D, 1.0D, 1.4D, 0.3D);
                sl.sendParticles(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK,
                        player.getX(), player.getY() + 1.0D, player.getZ(), 12, 1.0D, 0.8D, 1.0D, 0.2D);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (ModeGate.observationOnly() || ModeGate.strictBaseline()) {
            diagRight(player, null, "交回原版", "未处理", "观测/研究档（右键零干预）");
            return InteractionResultHolder.pass(stack);
        }
        if (!BaneConfig.combatMaster) {
            diagRight(player, null, "交回原版", "未处理", "攻击总闸 combatMaster=false");
            return InteractionResultHolder.pass(stack);
        }
        // 【外部模组同款】按下右键 = startUsingItem + consume（无冷却限制、无即时范围斩）。
        player.startUsingItem(hand);
        diagRight(player, null, "蓄力(按住)", "已进入", "按住右键蓄力（时序删去/全清），松开发动全维度清除");
        return InteractionResultHolder.consume(stack);
    }

    /**
     * 【修921】**攻击落下时的清场**：掉落物 + 经验球 + 第三方方块实体 + PurgeKit 扫除。
     *
     * <p>时机纪律：只在"这一剑真的打出去"的那一帧调用
     * （蓄力模式 = {@code releaseUsing}；旧模式 = {@code use}）。按住蓄力阶段一律不清，
     * 避免"只想时停却先把地上的东西清光"。
     */
    private static void strikeClear(Level level, Player player) {
        try {
            if (level.isClientSide() || player == null) {
                return;
            }
            int items = clearDroppedItems(level, player);
            int beCount = clearBlockEntities(level, player);
            int purgeEnt = 0;
            int purgeBlk = 0;
            if (player instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
                int[] swept = com.terminalbane.core.PurgeKit.sweepOnce(serverPlayer);
                purgeEnt = swept[0];
                purgeBlk = swept[1];
            }
            if (items > 0 || beCount > 0 || purgeEnt > 0 || purgeBlk > 0) {
                player.displayClientMessage(Component.literal("§c§l[元设定权柄] §r§f代码根除：掉落物 §b" + items
                        + " §f· 方块实体 §d" + beCount + " §f· 清场 §a" + purgeEnt + "§f/§a" + purgeBlk), true);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("BaneSwordItem.strikeClear", t);
        }
    }

    /**
     * 清除玩家周围（{@link BaneConfig#attackRange} 半径）的**掉落物 + 经验球**（第31轮修11 起含经验球）。
     * <p>
     * 只动**地上的物品实体 / 经验球**，不碰玩家背包/箱子；
     * 要保留的东西请先捡起来（或用 GUI 关掉对应的开关）。
     *
     * @return 清除的数量
     */
    public static int clearDroppedItems(Level level, Player player) {
        try {
            // 【修1284】清场半径收敛到 4 格：原来是 max(4, attackRange=16) ⇒ 一次右键把 16 格内
            //   所有掉落物/经验球扫光（含玩家自己的死亡掉落）。
            double radius = 4.0D;
            int n = 0;
            // 掉落物
            if (BaneConfig.rightClickClearItems) {
                for (Entity entity : level.getEntities(player, player.getBoundingBox().inflate(radius),
                        e -> e instanceof net.minecraft.world.entity.item.ItemEntity item
                                // 【第32轮修101】剑·自我本源：右键清场不把自己的剑清掉
                                && !(BaneConfig.swordDropGuard && item.getItem().getItem() instanceof BaneSwordItem))) {
                    try {
                        // 【修1284】只走原版移除：`discard()` 会照常通知客户端删掉这一只。
                        //   以前还叠了 StoragePurger.purge + rememberGhost ⇒ 服务端表与客户端不同步，
                        //   地上的东西变成"看得见、捡不到"的幽灵（用户实机反馈）。
                        entity.discard();
                        com.terminalbane.core.GuardPulse.DROP.incrementAndGet();
                        n++;
                    } catch (Throwable ignored) {
                    }
                }
            }
            // 第31轮修11：经验球
            if (BaneConfig.clearOrbs) {
                for (Entity entity : level.getEntities(player, player.getBoundingBox().inflate(radius),
                        e -> e instanceof net.minecraft.world.entity.ExperienceOrb)) {
                    try {
                        entity.discard(); // 【修1284】同上：只走原版移除，不摘表、不记幽灵
                        com.terminalbane.core.GuardPulse.ORB.incrementAndGet();
                        n++;
                    } catch (Throwable ignored) {
                    }
                }
            }
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * 【第32轮修82】**只取已经加载在内存里的区块**（{@code getChunkNow}，非阻塞）。
     * <p>
     * 旧代码用的是 {@code ServerLevel#getChunk(x, z)} —— 那是**阻塞式**的：
     * 区块没加载/没生成完就会在服务端线程当场生成，把 tick 卡死几十秒
     * （线程快照实证：2026-09-19 20:31 服务端 tick 停 32s，栈顶就是本方法的上游）。
     * 拿不到（未加载）返回 {@code null}，调用方跳过即可。
     */
    private static net.minecraft.world.level.chunk.LevelChunk loadedChunk(
            net.minecraft.server.level.ServerLevel server, int cx, int cz) {
        try {
            return server.getChunkSource().getChunkNow(cx, cz);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 第31轮修11：靶向·方块实体 —— 清除附近「**第三方方块实体**」所在的方块
     * （原版方块实体 = 类名以 {@code net.minecraft} 开头 → 一律不碰）。
     */
    public static int clearBlockEntities(Level level, Player player) {
        return clearBlockEntities(level, player, Math.max(4.0D, BaneConfig.attackRange));
    }

    /** 【外部模组同款】按指定半径清除第三方方块实体（第三方模组 onStopUse 用 114 格）。 */
    public static int clearBlockEntities(Level level, Player player, double radius) {
        try {
            if (!BaneConfig.attackBlockEntities || !(level instanceof net.minecraft.server.level.ServerLevel server)) {
                return 0;
            }
            double r = Math.max(4.0D, Math.min(256.0D, radius));
            int n = 0;
            int cx = player.getBlockX() >> 4;
            int cz = player.getBlockZ() >> 4;
            int rad = (int) Math.ceil(r / 16.0D) + 1;
            for (int dx = -rad; dx <= rad; dx++) {
                for (int dz = -rad; dz <= rad; dz++) {
                    try {
                        net.minecraft.world.level.chunk.LevelChunk chunk = loadedChunk(server, cx + dx, cz + dz);
                        if (chunk == null) {
                            // 【第32轮修82】区块还没加载 → 跳过（旧写法 server.getChunk 是阻塞式，
                            // 会在服务端线程当场生成区块 ⇒ tick 卡死几十秒）
                            continue;
                        }
                        for (net.minecraft.world.level.block.entity.BlockEntity be :
                                new java.util.ArrayList<>(chunk.getBlockEntities().values())) {
                            try {
                                String cls = be.getClass().getName();
                                if (cls.startsWith("net.minecraft")) {
                                    continue;
                                }
                                if (be.getBlockPos().distToCenterSqr(player.getX(), player.getY(), player.getZ()) > r * r) {
                                    continue;
                                }
                                server.removeBlock(be.getBlockPos(), false);
                                n++;
                                com.terminalbane.core.GuardEvents.reportThrottled("be:" + cls,
                                        "方块实体清除：" + cls);
                            } catch (Throwable ignored) {
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * 【第32轮修101】通用做法的「剑 = 万能工具」：挖掘速度直接拉满 ⇒ 碰什么都是瞬破。
     * <p>开关：{@link BaneConfig#swordOmniTool}（默认开；关掉恢复原版剑的手感）。
     */
    @Override
    public float getDestroySpeed(ItemStack stack, BlockState state) {
        // 【2026-10-21】研究档/安全模式必须是“普通剑”基线：不能还有 1000 挖掘速度。
        if (ModeGate.observationOnly() || ModeGate.strictBaseline()) {
            return super.getDestroySpeed(stack, state);
        }
        if (BaneConfig.swordOmniTool) {
            if (!OMNI_LOGGED164) {
                OMNI_LOGGED164 = true;
                com.terminalbane.TerminalBaneMod.LOGGER.info("[底层重定义] 生效中：挖掘速度=1000（首次触发）");
            }
            return Float.POSITIVE_INFINITY;
        }
        return super.getDestroySpeed(stack, state);
    }

    /** 【第32轮修101】剑 = 万能正确工具：任何方块都"掉"（不只是蜘蛛网/植物）。 */
    @Override
    public boolean isCorrectToolForDrops(BlockState state) {
        if (ModeGate.observationOnly() || ModeGate.strictBaseline()) {
            return super.isCorrectToolForDrops(state);
        }
        return BaneConfig.swordOmniTool || super.isCorrectToolForDrops(state);
    }
    /**
     * 【第32轮修185】创造模式也能用剑挖方块。
     * <p>原版 {@code SwordItem#canAttackBlock} = {@code !player.isCreative()}（创造模式禁止剑破坏方块——
     * “空手能挖、剑不能挖”的根因）；开启底层重定义时覆盖为允许（生存模式不受影响）。
     */
    @Override
    public boolean canAttackBlock(BlockState state, net.minecraft.world.level.Level level,
                                  net.minecraft.core.BlockPos pos, net.minecraft.world.entity.player.Player player) {
        if (ModeGate.observationOnly() || ModeGate.strictBaseline()) {
            return super.canAttackBlock(state, level, pos, player);
        }
        if (BaneConfig.swordOmniTool) {
            // 【外部模组同款】第三方模组 canAttackBlock 也直接 destroyBlock 并返回 true。
            instantBreak(level, pos, player);
            return true;
        }
        return super.canAttackBlock(state, level, pos, player);
    }

    /** 【外部模组同款】mineBlock：挖完方块的瞬间直接破坏并掉落。 */
    @Override
    public boolean mineBlock(ItemStack stack, Level level, BlockState state, net.minecraft.core.BlockPos pos,
                             LivingEntity entity) {
        if (ModeGate.observationOnly() || ModeGate.strictBaseline()) {
            return super.mineBlock(stack, level, state, pos, entity);
        }
        if (BaneConfig.swordOmniTool && BaneConfig.swordBlockInstantBreak) {
            if (entity instanceof Player p) {
                instantBreak(level, pos, p);
            }
            return true;
        }
        return super.mineBlock(stack, level, state, pos, entity);
    }

    /** 【外部模组同款】onBlockStartBreak：开始挖方块的瞬间直接破坏并掉落。 */
    @Override
    public boolean onBlockStartBreak(ItemStack stack, net.minecraft.core.BlockPos pos,
                                     net.minecraft.world.entity.player.Player player) {
        if (ModeGate.observationOnly() || ModeGate.strictBaseline()
                || !BaneConfig.swordOmniTool || !BaneConfig.swordBlockInstantBreak) {
            return false;
        }
        try {
            if (player == null || pos == null || player.level() == null) {
                return false;
            }
            if (player.level().isClientSide) {
                return true;
            }
            instantBreak(player.level(), pos, player);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【外部模组同款】公共瞬间破坏：服务端 destroyBlock(pos,true,player)；客户端只返回 true 阻止本地继续挖。
     *
     * @return 是否执行/允许破坏（服务端真破坏了 或 客户端放行）
     */
    public static boolean instantBreak(Level level, net.minecraft.core.BlockPos pos, Player player) {
        try {
            if (level == null || pos == null || player == null) {
                return false;
            }
            if (ModeGate.observationOnly() || ModeGate.strictBaseline()
                    || !BaneConfig.swordOmniTool || !BaneConfig.swordBlockInstantBreak) {
                return false;
            }
            if (level.isClientSide) {
                return true;
            }
            BlockState st = level.getBlockState(pos);
            if (!st.isAir() && st.getDestroySpeed(level, pos) >= 0.0F) {
                level.destroyBlock(pos, true, player);
                return true;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        // 【第32轮修83】剑**可以被附魔**：这里只决定「显示不显示附魔光效（glint）」。
        // glint 会盖在剑身星空上（用户此前反馈「星空被挡住了」）⇒ 默认不显示；
        // 想要原版那种紫色光效，把配置 swordGlint 打开即可（附魔本身一直生效）。
        return BaneConfig.swordGlint && stack.isEnchanted();
    }

    /**
     * 说明文字（第29轮）—— 这些行会被 {@code BaneTooltipRenderer} 渲染成
     * 「深色玻璃卡 + 流动彩虹描边 + 彩虹标题」的自定义提示。
     */
    @Override
    public void appendHoverText(ItemStack stack, net.minecraft.world.level.Level level,
                                java.util.List<net.minecraft.network.chat.Component> tooltip,
                                net.minecraft.world.item.TooltipFlag flag) {
        super.appendHoverText(stack, level, tooltip, flag);
        for (String line : tooltipLines()) {
            tooltip.add(Component.literal(line));
        }
    }

    /**
     * 说明文字（单一来源）：客户端 {@code BaneTooltipRenderer} 用它画出
     * 「深色玻璃卡 + 流动彩虹描边 + 彩虹标题」的自定义提示。
     */
    public static java.util.List<String> tooltipLines() {
        java.util.List<String> lines = new java.util.ArrayList<>();
        // 【修275】用户：「提示卡里加入一些比较帅和强的词」⇒ 概念级铭文重新上卡
        lines.add("§f§o✦ §b万物虚妄，§d唯有此刃 §f§o自证永恒§r§f§o ✦");
        lines.add("§8「§f逻辑 §7在此 §c坍缩§8，§f公理 §7由我 §d改写§8」");
        lines.add("§8「§7观测即 §b否决§8，§7概念即 §d覆写§8，§7存在即 §c归零§8」");
        lines.add("§8「§f所指 §7皆 §c断绝§8，§f所示 §7皆 §b虚妄§8」");
        lines.add("§5§o叙事之外，无物可逃——此刃所指，故事终结。");
        lines.addAll(controlLines());
        return lines;
    }

    /** 普通提示和自定义卡片的 Shift 详情共用，按当前生效的开关而不是仅按已选档位显示。 */
    public static java.util.List<String> controlLines() {
        String disabled = ModeGate.observationOnly() ? "观测模式"
                : ModeGate.strictBaseline() ? "研究模式"
                : !BaneConfig.combatMaster ? "攻击总闸已关" : null;
        if (disabled != null) {
            return java.util.List.of("§e" + disabled, "§7左键 / 右键：§f原版交互");
        }
        String left = BaneConfig.leftClickKill
                ? (BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_CHANGE ? "§b改血" : "§c处决")
                : "§f普通攻击";
        if (BaneConfig.leftClickKill && BaneConfig.swordSweep) {
            left += BaneConfig.swordSectorSweep ? " §7· 准星优先＋扇形横扫" : " §7· 准星优先";
        }
        return java.util.List.of("§7左键：" + left, "§7按住右键：§f蓄力拦截", "§7松开右键：§c全维度清除");
    }

    /**
     * 【修1104】幽灵副本判据（挥剑广播链专用）：压制名单 UUID / 10 分钟幽灵名单 / 类型在案。
     * 判定失败一律按"不是幽灵"返回（宁可多发一包被服务端丢弃，不可漏掉真目标）。
     */
    private static boolean isClientGhost1104(LivingEntity e) {
        try {
            if (com.terminalbane.core.Suppressor.isClientGhostOnly(e)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            return com.terminalbane.core.TypePurge.typeBanned(e.getClass().getName());
        } catch (Throwable ignored) {
            return false;
        }
    }
}