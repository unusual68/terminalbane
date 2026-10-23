package com.terminalbane.item;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneCore;
import com.terminalbane.core.BaneGuard;
import com.terminalbane.core.SwordEntry;
import com.terminalbane.core.HealthOnlyAttack;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.Tier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 「元设定权柄」——**硬实力之刃**（第31轮转型）。
 * <ul>
 *   <li>左键：单体必杀（命中即斩）</li>
 *   <li>右键：范围斩杀（附近清场 + 强敌狙击）</li>
 *   <li>潜行右键：连坐处决（**假玩家**；带连接的真玩家受保护，不会被我方剑处决）</li>
 *   <li>无穷湮灭 / 斩杀闪电 / 击杀回血 / 持剑金身 —— 全部由剑自身提供（不依赖任何反制）</li>
 * </ul>
 */
public class BaneSwordItem extends SwordItem {

    public BaneSwordItem(Tier tier, int damage, float speed, Properties properties) {
        super(tier, damage, speed, properties);
    }

    // ------------------------------------------------------------------ 全返回：独立键位入口（P1）

    /**
     * 【P1 · 2026-10-19】切换「全返回」开关（默认键 <b>G</b>）。
     *
     * <p>为什么从“潜行+左键”搬走：那是实战里最常用的连招之一，原实现等于把“模式开关”放在扳机上；
     * 且切换后第一击的行为完全不同（换实例类 vs 处决），误触代价太大。独立键位可见、可改、不会误触。
     */
    public static void toggleAllReturn(Player player) {
        try {
            BaneConfig.allReturnEnabled = !BaneConfig.allReturnEnabled;
            try {
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
            String msg = "§b[终端禁令]§r 全返回（All-Return）：§"
                    + (BaneConfig.allReturnEnabled ? "a开" : "c关")
                    + "§r（档=" + BaneConfig.allReturnLevel + "）"
                    + (BaneConfig.allReturnEnabled
                    ? "｜左键命中＝把目标实例换成“所有方法空返回”的副本（不改对手类）"
                    : "｜已恢复普通处决");
            if (player != null) {
                try {
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal(msg), false);
                } catch (Throwable ignored) {
                }
            }
            com.terminalbane.core.GuardEvents.reportThrottled("allreturn402k",
                    "[P1 全返回] 键位切换开关 ⇒ " + (BaneConfig.allReturnEnabled ? "开" : "关")
                            + "（档=" + BaneConfig.allReturnLevel + "）");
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
        // 【2026-10-20】安全/研究档：不做附魔保底/写回（避免污染普通剑基线）。
        if (BaneConfig.safeMode || BaneConfig.labMode) {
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
        super.hurtEnemy(stack, target, attacker);
        // 【P1 · 对照模式】只走原版伤害：不处决/不雷电/不暴击演出（研究档要能测“普通剑”基线）
        // 【2026-10-20】安全模式同样只走原版。
        if (BaneConfig.labMode || BaneConfig.safeMode) {
            return true;
        }
        // 【2026-10-21 · 评审 P0-2】攻击总闸关 ⇒ 只走原版伤害。
        if (!BaneConfig.combatMaster) {
            return true;
        }
        // 【CR85 · 顺手修】`hurtEnemy` 原来不读 leftClickKill：关掉“左键必杀”后，
        //   onLeftClickEntity 返回 false → 原版 hurt 仍会走到这里 → 仍然处决。现在与入口同口径。
        if (!BaneConfig.leftClickKill) {
            return true;
        }
        // 【CR85s】左键攻击方式=只改血 / 只改血·钉死：只写血，不走处决链（不 die/不除名/不拆甲）
        if (BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_ONLY
                || BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_PIN) {
            if (SwordEntry.claim(attacker instanceof Player p3 ? p3 : null, target, "hurtEnemyHealthOnly")) {
                Player pp = attacker instanceof Player p2 ? p2 : null;
                if (BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_PIN) {
                    HealthOnlyAttack.strikePin(target, pp);
                } else {
                    HealthOnlyAttack.strike(target, pp);
                }
                notifyChain(attacker);
            }
            return true;
        }
        // 【CR85 · 取长补短】同一 tick 内 leftClick/hurtEnemy/右键实体 可能都进来 ⇒ 只放行一次
        if (!SwordEntry.claim(attacker instanceof Player p ? p : null, target, "hurtEnemy")) {
            return true;
        }
        BaneCore.hitBolts(target); // 【第31轮修71】命中即劈彩色闪电（仿 ArcaneVortex）
        BaneCore.execute(target, attacker instanceof Player player ? player : null);
        // 暴击表现（击退 0.8 + 上抛 0.2 + 20 粒子 + 暴击音效）
        BaneGuard.simulateCritical(attacker, target);
        notifyChain(attacker);
        return true;
    }

    /**
     * 左键点实体 —— <b>「绕过对方免伤」的正确入口 + 硬实力斩杀</b>。
     * <p>
     * Forge 在 {@code Player.attack} 里、**在 {@code target.hurt(...)} 之前**会先调
     * {@code ItemStack#onLeftClickEntity}；只要返回 true 就直接结束这次攻击（不再走 hurt / hurtEnemy）。
     */
    @Override
    public boolean onLeftClickEntity(ItemStack stack, Player player, Entity entity) {
        // 【P1 · 对照模式】交回原版命中与伤害（return false = 不消费这次左键）
        // 【2026-10-20】安全模式同样交回原版：零干预。
        if (BaneConfig.labMode || BaneConfig.safeMode) {
            return false;
        }
        // 【2026-10-21 · 评审 P0-2】攻击总闸关 ⇒ 交回原版左键。
        if (!BaneConfig.combatMaster) {
            return false;
        }
        // 【P1 · 2026-10-19】★全返回开关已移出战斗键位★
        //   原实现：潜行（Shift）+ 左键 = 切换全返回。潜行攻击是实战里极常见的动作，
        //   等于把“模式切换”放在扳机上（按一下就把杀人模式换成哑火模式，且只在聊天栏提示）。
        //   现在改为独立键位：G（开关）/ H（循环档位），见 {@link #toggleAllReturn}/{@link #cycleAllReturnLevel}。
        // 【修402】开启全返回时：左键命中 ⇒ 对该实例施放“全返回”（不杀死）
        try {
            if (BaneConfig.allReturnEnabled && entity != null && entity != player) {
                boolean ok = com.terminalbane.core.AllReturn.silence(entity, BaneConfig.allReturnLevel);
                com.terminalbane.core.AllReturn.noteUse(entity.getType().toShortString()
                        + (ok ? "✔" : "✘"));
                com.terminalbane.core.GuardEvents.reportThrottled("allreturncast402",
                        "[修402 全返回] 对 " + entity.getType().toShortString() + " 施放"
                                + (ok ? "成功"
                                : "失败（" + (com.terminalbane.core.AllReturn.lastRefusalLabel().isEmpty()
                                ? "拿不到字节/不适用"
                                : "★修426 已拒施放：" + com.terminalbane.core.AllReturn.lastRefusalLabel())
                                + "）")
                                + "（档=" + BaneConfig.allReturnLevel + "）");
                if (ok) {
                    return true; // 哑火即算“处理完了”，不再走处决
                }
            }
        } catch (Throwable ignored) {
        }
        if (!BaneConfig.leftClickKill) {
            return false;
        }
        // 【CR85s】左键攻击方式=只改血 / 只改血·钉死：只写血，消费这次左键（不让原版再补一次伤害）
        if (BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_ONLY
                || BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_PIN) {
            if (SwordEntry.claim(player, entity, "leftClickHealthOnly")) {
                if (BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_PIN) {
                    HealthOnlyAttack.strikePin(entity, player);
                } else {
                    HealthOnlyAttack.strike(entity, player);
                }
                notifyChain(player);
            }
            return true;
        }
        // 【第32轮修146】照抄「永爱之刃」左键：命中时播一次攻击音效
        try {
            player.playSound(net.minecraft.sounds.SoundEvents.PLAYER_ATTACK_STRONG, 1.0F, 1.0F);
        } catch (Throwable ignored) {
        }
        // 【第32轮修146】照抄「永爱之刃」左键：打中"多部件实体"的零件 → 杀本体 + 摘零件
        if (entity instanceof net.minecraftforge.entity.PartEntity<?> part) {
            try {
                Entity parent = part.getParent();
                if (parent != null && parent != player
                        && SwordEntry.claim(player, parent, "partEntity")) {
                    BaneCore.hitBolts(parent);
                    BaneCore.execute(parent, player);
                    BaneGuard.simulateCritical(player, parent);
                }
            } catch (Throwable ignored) {
            }
            try {
                entity.discard();
            } catch (Throwable ignored) {
            }
            notifyChain(player);
            return true;
        }
        // 【CR85】全交互去重：左键 + hurtEnemy 同 tick 只打一条链
        if (!SwordEntry.claim(player, entity, "leftClick")) {
            return true;
        }
        BaneCore.hitBolts(entity); // 【第31轮修71】命中即劈彩色闪电（左键处决路径）
        boolean handled = BaneCore.execute(entity, player);
        BaneGuard.simulateCritical(player, entity);
        notifyChain(player);
        // true = "这次攻击我处理完了"，vanilla 不再走默认伤害流程
        return handled;
    }

    /**
     * 【CR85 · 取长补短】右键点实体也走处决入口（HMB 的“任何交互都是入口”）。
     * <p>HMB 在 {@code interactLivingEntity} 里直接 {@code ObjectDestroy.doInteract}；我们补上这条入口，
     * 但保留 TerminalBane 的闸：安全/研究档、攻击总闸关、配置关 ⇒ 完全交回原版交互。
     * <p>去重：同一 tick 已经由左键/hurtEnemy 处理过 ⇒ 直接返回 SUCCESS，不再杀第二遍。
     */
    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target, InteractionHand hand) {
        if (BaneConfig.safeMode || BaneConfig.labMode || !BaneConfig.combatMaster
                || !BaneConfig.swordInteractKill) {
            return InteractionResult.PASS;
        }
        if (player == null || target == null || target == player) {
            return InteractionResult.PASS;
        }
        if (!SwordEntry.claim(player, target, "rightClickEntity")) {
            return InteractionResult.SUCCESS;
        }
        try {
            BaneCore.hitBolts(target);
            boolean handled = BaneCore.execute(target, player);
            BaneGuard.simulateCritical(player, target);
            notifyChain(player);
            return handled ? InteractionResult.SUCCESS : InteractionResult.PASS;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("BaneSwordItem.interactLivingEntity", t);
            return InteractionResult.PASS;
        }
    }
    /**
     * 【第32轮修146】照抄「永爱之刃」左键（onEntitySwing）：
     * 每次挥剑 → 把 100 格内所有活体逐个"发攻击包"给服务端（服务端走左键链：清除 + 雷电）。
     * <p>仅客户端执行（照永爱）；开关 {@link BaneConfig#swordSwingBroadcast}。
     */
    @Override
    public boolean onEntitySwing(ItemStack stack, LivingEntity entity) {
        try {
            // 【2026-10-20】安全/研究档：不发越界攻击包。
            if (BaneConfig.safeMode || BaneConfig.labMode) {
                return super.onEntitySwing(stack, entity);
            }
            if (!BaneConfig.combatMaster) {
                return super.onEntitySwing(stack, entity);
            }
            if (BaneConfig.swordSwingBroadcast
                    && entity instanceof net.minecraft.client.player.LocalPlayer
                    && entity.level().isClientSide()) {
                // 【P1 · 2026-10-19】原实现：100 格内**所有活体**逐包发（含玩家/自家傀儡），且不限环境。
                //   多人服上发越界攻击包 = 必被反作弊踢/封；单机上也纯属刷屏。
                //   现在：只在**单机（内置服务端）**生效 + 最近 N 个 + 排除玩家/自家实体。
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                if (mc.hasSingleplayerServer()) {
                    double range = Math.max(4.0D, Math.min(64.0D, BaneConfig.swordSwingBroadcastRange));
                    int max = Math.max(1, Math.min(64, BaneConfig.swordSwingBroadcastMax));
                    java.util.List<LivingEntity> list =
                            entity.level().getEntitiesOfClass(LivingEntity.class,
                                    entity.getBoundingBox().inflate(range),
                                    e -> e != entity && !e.isRemoved()
                                            && !(e instanceof net.minecraft.world.entity.player.Player)
                                            && !com.terminalbane.core.ClassOrigin.isSelfClass(e.getClass()));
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

    /**
     * 松开右键（或蓄力到时长上限）。
     * <p>【第32轮修114】蓄力模式（默认）：先解除「时序删去」，随后——
     * <ul>
     *   <li>不潜行 → 「时序删去斩」：形而上否决；</li>
     *   <li>潜行 → 「连坐处决」（含玩家，PVP；原 use() 潜行语义统一到这里）。</li>
     * </ul>
     * 关掉蓄力模式时，保留原「潜行松开 = 大范围连坐处决」。
     */
    @Override
    public void releaseUsing(ItemStack stack, Level level, LivingEntity entity, int timeLeft) {
        super.releaseUsing(stack, level, entity, timeLeft);
        // 【2026-10-20】安全/研究档：不走任何自定义释放逻辑（清场/时序删去/边界拆解都关）。
        if (BaneConfig.safeMode || BaneConfig.labMode) {
            return;
        }
        // 【2026-10-21 · 评审 P0-2】攻击总闸关 ⇒ 不发动任何自定义释放。
        if (!BaneConfig.combatMaster) {
            return;
        }
        try {
            if (!(entity instanceof Player player)) {
                return;
            }
            // 【第32轮修124】切换武器 ≠ 结束：本次释放时手里已不是剑 → 保持时序删去、不发动、不解除。
            //（等玩家再拿剑蓄力 / 或总时长到，才收尾）
            if (!(player.getMainHandItem().getItem() instanceof BaneSwordItem)) {
                return;
            }
            // 无论走哪条分支，先把「时序删去」解除（幂等；三层安全阀之①）
            com.terminalbane.core.TimeStall.clear();
            // 【P1 · 2026-10-19】★档位循环也已移出战斗键位★（原：潜行 + 右键短按）。
            //   现在用独立键 H 循环，见 {@link #cycleAllReturnLevel}；潜行 + 长按松手仍是「连坐处决」。
            if (BaneConfig.swordStall) {
                if (!level.isClientSide()) {
                    boolean sneak = player.isShiftKeyDown();
                    int count = BaneCore.domain(level, player, sneak);
                    if (count <= 0 && player instanceof net.minecraft.server.level.ServerPlayer sp) {
                        // 第31轮修49 的兜底：视线扇形再试一次（治"选不中"）
                        if (com.terminalbane.core.SwordSweep.sweepNow(sp)) {
                            count = 1;
                        }
                    }
                    player.getCooldowns().addCooldown(this, 40);
                    playStallBurst(level, player, sneak);
                    String head = sneak ? "连坐处决" : "时序删去斩";
                    // 【第32轮修115】聊天栏：时序删去解除提示（含结果）
                    player.displayClientMessage(Component.literal(count > 0
                            ? "§c§l[元设定权柄] §r§7时序删去 §c已解除 §f· " + head + "：§e" + count + " §f个目标"
                            : "§c§l[元设定权柄] §r§7时序删去 §c已解除 §f· " + head + "：附近没有目标"), false);
                } else {
                    // 【第32轮修139】参考「永爱之刃」右键松开的动画：全屏粒子净空（它的 attackParticle）。
                    if (BaneConfig.swordStallClearFx) {
                        clearAllParticles();
                    }
                }
                return;
            }
            // ===== 旧模式（swordStall 关）：保留原「潜行松开 = 大范围连坐」 =====
            if (!BaneConfig.sneakReleaseSweep || !player.isShiftKeyDown()) {
                return;
            }
            int count = BaneCore.domain(level, player, false);
            if (!level.isClientSide()) {
                player.displayClientMessage(Component.literal(count > 0
                        ? "§c§l[元设定权柄] §r§f松开右键：形而上否决 §e" + count + " §f个目标。"
                        : "§c§l[元设定权柄] §r§7附近没有可处决的目标。"), true);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【第32轮修139】ParticleEngine 私有 clearParticles 的反射句柄（SRG 名 / 官方名 双试）。 */
    private static java.lang.reflect.Method CLEAR_PARTICLES;
    private static boolean CLEAR_TRIED = false;
    /** 【第32轮修164】“底层重定义”首次生效日志（便于实机确认）。 */
    private static volatile boolean OMNI_LOGGED164 = false;

    /** 【第32轮修139】清空全屏粒子（照抄永爱右键松开：反射调 ParticleEngine 的私有 clearParticles）。 */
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
     * 【第32轮修146】照抄「永爱之刃」右键（onUseTick）的"全清"手段：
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
                    BaneCore.hitBolts(e); // 照永爱：清除时伴随雷电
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
        if (!BaneConfig.swordStall) {
            return 0;
        }
        return (int) (Math.max(3.0D, BaneConfig.swordStallSeconds) * 20.0D);
    }

    /** 【第32轮修114】蓄力姿态 = 原版「格挡」：第一/第三人称自动出现举剑（防砍）动画。 */
    @Override
    public net.minecraft.world.item.UseAnim getUseAnimation(ItemStack stack) {
        if (!BaneConfig.swordStall) {
            return super.getUseAnimation(stack);
        }
        return net.minecraft.world.item.UseAnim.BLOCK;
    }

    /**
     * 【第32轮修114】蓄力中每 tick：驱动「时序删去」（双端各自维护自己世界的冻结名单）+ 蓄力特效。
     */
    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remaining) {
        // 【2026-10-20】安全/研究档：不启动时序删去，也不做蓄力全清。
        if (BaneConfig.safeMode || BaneConfig.labMode) {
            return;
        }
        if (!BaneConfig.combatMaster) {
            return;
        }
        try {
            if (!BaneConfig.swordStall) {
                return;
            }
            int used = Math.max(0, getUseDuration(stack) - remaining);
            com.terminalbane.core.TimeStall.onUseTick(entity, used);
            // —— 【第32轮修146】照抄「永爱之刃」右键（onUseTick；时序删去逻辑本身不动）——
            // ① 客户端：按住期间"粒子净空"（它家 attackParticle = 每 tick clearParticles）
            if (level.isClientSide()) {
                if (BaneConfig.swordYaHoldClearFx && used >= 6) {
                    clearAllParticles();
                }
            } else if (BaneConfig.swordYaHoldPurge && used >= 6) {
                // ② 服务端：500 格全清（除玩家；间隔可调；逐目标「雷电 + 处决」）
                //    注：门槛 6 tick = 与时序删去启动对齐（照抄更猛可把 6 改 0）。
                int interval = Math.max(1, BaneConfig.swordYaHoldPurgeInterval);
                if (used % interval == 0) {
                    yongAiHoldPurge(level, entity);
                }
            }
            if (!level.isClientSide()) {
                // 【第32轮修116】开启提示：节流式（used>=6 起，同一玩家 3 秒内只发一次；防 tick 跳跃错过）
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
                        // 聊天栏：时序删去开启提示
                        try {
                            if (entity instanceof Player p2) {
                                p2.displayClientMessage(Component.literal(
                                        "§c§l[元设定权柄] §r§f时序删去 §a已开启 §7（周围已停住 · 松开发动）"), false);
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
        // 【2026-10-20】安全/研究档：右键清场（掉落物/方块实体/第三方实体）与蓄力全部关掉，
        //   否则 safeMode 仍会拆世界、研究档 A/B 仍被清场污染。
        if (BaneConfig.safeMode || BaneConfig.labMode) {
            return InteractionResultHolder.pass(stack);
        }
        // 【2026-10-21 · 评审 P0-2】攻击总闸关 ⇒ 右键不拆世界、不蓄力、不斩杀。
        if (!BaneConfig.combatMaster) {
            return InteractionResultHolder.pass(stack);
        }
        if (player.getCooldowns().isOnCooldown(this)) {
            return InteractionResultHolder.fail(stack);
        }
        // 右键（服务端）清除半径内的掉落物 / 经验球 / 第三方方块实体 —— 可在【范围】【靶向】页关闭
        int items = 0;
        int beCount = 0;
        // 第31轮修12（C 组）：右键顺手清一次「非原版实体 + 非原版方块」（【清场】页可关）
        int purgeEnt = 0;
        int purgeBlk = 0;
        if (!level.isClientSide()) {
            items = clearDroppedItems(level, player);
            beCount = clearBlockEntities(level, player);
            if (player instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
                int[] swept = com.terminalbane.core.PurgeKit.sweepOnce(serverPlayer);
                purgeEnt = swept[0];
                purgeBlk = swept[1];
            }
            if (items > 0 || beCount > 0 || purgeEnt > 0 || purgeBlk > 0) {
                player.displayClientMessage(Component.literal("§c§l[元设定权柄] §r§f代码根除：掉落物 §b" + items
                        + " §f· 方块实体 §d" + beCount + " §f· 清场 §a" + purgeEnt + "§f/§a" + purgeBlk), true);
            }
        }
        // 【第32轮修114】蓄力模式：按住右键 = 举剑 + 时序删去；松开 = 发动（见 releaseUsing）。
        if (BaneConfig.swordStall) {
            // 【第32轮修116】关键修复：服务端也要进入"使用中"。
            // 原版弓就是在 use() 里自己调 startUsingItem —— 服务端 ServerPlayerGameMode 并不代劳；
            // 不调的话：服务端 onUseTick 永不执行 ⇒ 时序删去不喂名单、聊天栏提示永不出现。
            // 客户端重复调用是幂等的（已在使用时直接跳过），两端都安全。
            player.startUsingItem(hand);
            return InteractionResultHolder.consume(stack);
        }
        // ===== 旧模式（swordStall 关）：按下即范围斩杀 =====
        boolean includePlayers = player.isShiftKeyDown();
        int count = BaneCore.domain(level, player, includePlayers);
        // 第31轮修49：半径扫描一个都没命中时 → 用**剑自带判定**（视线扇形）再试一次。
        // 用来治"对手让原版选不中 / 让半径扫描过滤掉它"⇒ 剑打不中她。
        if (!level.isClientSide() && count <= 0 && player instanceof net.minecraft.server.level.ServerPlayer sp) {
            if (com.terminalbane.core.SwordSweep.sweepNow(sp)) {
                count = 1;
            }
        }
        player.getCooldowns().addCooldown(this, 40);
        if (!level.isClientSide()) {
            player.displayClientMessage(Component.literal(count > 0
                    ? "§c§l[元设定权柄] §r§f已处决 §e" + count + " §f个目标。"
                    : "§c§l[元设定权柄] §r§7附近没有可处理的目标。"), true);
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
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
            double radius = Math.max(4.0D, BaneConfig.attackRange);
            int n = 0;
            // 掉落物
            if (BaneConfig.rightClickClearItems) {
                for (Entity entity : level.getEntities(player, player.getBoundingBox().inflate(radius),
                        e -> e instanceof net.minecraft.world.entity.item.ItemEntity item
                                // 【第32轮修101】剑·自我本源：右键清场不把自己的剑清掉
                                && !(BaneConfig.swordDropGuard && item.getItem().getItem() instanceof BaneSwordItem))) {
                    try {
                        entity.discard();
                        // 【修430】光 discard 不够：补"真移除"（底层容器）+ "客户端幽灵登记"
                        try {
                            com.terminalbane.core.StoragePurger.purge(level, entity);
                        } catch (Throwable ignored) {
                        }
                        com.terminalbane.core.GhostRegistry.rememberGhost(entity);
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
                        entity.discard();
                        // 【修430】光 discard 不够：补"真移除"（底层容器）+ "客户端幽灵登记"
                        try {
                            com.terminalbane.core.StoragePurger.purge(level, entity);
                        } catch (Throwable ignored) {
                        }
                        com.terminalbane.core.GhostRegistry.rememberGhost(entity);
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
        try {
            if (!BaneConfig.attackBlockEntities || !(level instanceof net.minecraft.server.level.ServerLevel server)) {
                return 0;
            }
            double r = Math.max(4.0D, BaneConfig.attackRange);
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
     * 【第32轮修101】学「永爱之刃2.2」的「剑 = 万能工具」：挖掘速度直接拉满 ⇒ 碰什么都是瞬破。
     * <p>开关：{@link BaneConfig#swordOmniTool}（默认开；关掉恢复原版剑的手感）。
     */
    @Override
    public float getDestroySpeed(ItemStack stack, BlockState state) {
        // 【2026-10-21】研究档/安全模式必须是“普通剑”基线：不能还有 1000 挖掘速度。
        if (BaneConfig.safeMode || BaneConfig.labMode) {
            return super.getDestroySpeed(stack, state);
        }
        if (BaneConfig.swordOmniTool) {
            if (!OMNI_LOGGED164) {
                OMNI_LOGGED164 = true;
                com.terminalbane.TerminalBaneMod.LOGGER.info("[底层重定义] 生效中：挖掘速度=1000（首次触发）");
            }
            return 1000.0F;
        }
        return super.getDestroySpeed(stack, state);
    }

    /** 【第32轮修101】剑 = 万能正确工具：任何方块都"掉"（不只是蜘蛛网/植物）。 */
    @Override
    public boolean isCorrectToolForDrops(BlockState state) {
        if (BaneConfig.safeMode || BaneConfig.labMode) {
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
        if (BaneConfig.safeMode || BaneConfig.labMode) {
            return super.canAttackBlock(state, level, pos, player);
        }
        return BaneConfig.swordOmniTool || super.canAttackBlock(state, level, pos, player);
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
        // 【修404】拿着剑就能看到「全返回」的档位/开关（以及快捷键提示）
        try {
            lines.add("§8—— §7取长补短 · 全返回 §8——");
            lines.add("§7开关：§r" + (BaneConfig.allReturnEnabled ? "§a开" : "§c关")
                    + "§7　档位：§e" + com.terminalbane.core.AllReturn.levelLabel()
                    + "§8（施放 " + com.terminalbane.core.AllReturn.uses() + " 次）");
            lines.add("§8快捷键：§7潜行+左键 §8= 开关　§7潜行+右键短按 §8= 切档　§7左键 §8= 对目标施放");
        } catch (Throwable ignored) {
        }
        return lines;
    }
}