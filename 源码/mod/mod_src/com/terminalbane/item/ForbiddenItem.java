package com.terminalbane.item;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneCore;
import com.terminalbane.core.DimensionSpike;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SovereigntySeal;
import com.terminalbane.core.TimeStop;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 【修752】危险/强力研究物品；危险项只做短时封印或诊断，避免不可逆全局改写。 */
public final class ForbiddenItem extends Item {

    public enum Kind {
        CAUSAL_EDITOR,
        SOUL_BACKUP,
        ABSOLUTE_PRIORITY,
        POCKET_DIMENSION,
        TIME_STOP,
        MOD_STRIPPER,
        WORLD_RULE_PEN
    }

    /**
     * 【修870】**外观差异化**：每件禁物有自己的「轴 + 配色 + 图标 + 副标题」。
     *
     * <p>原来 7 件全部用 {@code §5[元设定权柄]} 同一前缀、配色随机（黄/红/青/粉/金乱用）
     * ⇒ 看起来是同一样东西。现在按"改写现实的切入轴"分：
     * <ul>
     *   <li>因果轴（紫 §5）：转移、撤销</li>
     *   <li>时间轴（青 §b）：冻结、备份</li>
     *   <li>空间轴（深青 §3）：隔离</li>
     *   <li>剥夺轴（深红 §4）：剥离、降级</li>
     *   <li>权限轴（金 §6）：优先级</li>
     *   <li>世界轴（绿 §2）：规则改写</li>
     * </ul>
     */
    public String axisLabel() {
        return switch (kind) {
            case CAUSAL_EDITOR -> "§5◈ 因果轴";
            case SOUL_BACKUP -> "§b⏱ 时间轴·存档";
            case ABSOLUTE_PRIORITY -> "§6⚔ 权限轴";
            case POCKET_DIMENSION -> "§3⬢ 空间轴";
            case TIME_STOP -> "§b⏸ 时间轴·冻结";
            case MOD_STRIPPER -> "§4✂ 剥夺轴";
            case WORLD_RULE_PEN -> "§2✎ 世界轴";
        };
    }

    /** 该件的副标题（一句话说清它的唯一价值）。 */
    public String subtitle() {
        return switch (kind) {
            case CAUSAL_EDITOR -> "谁打它，伤害原样转移给谁";
            case SOUL_BACKUP -> "存/恢复完整状态（血量·位置·物品·效果）";
            case ABSOLUTE_PRIORITY -> "四路径重试，报告死在第几层";
            case POCKET_DIMENSION -> "传送到未加载区块并禁止回来";
            case TIME_STOP -> "区域冻结＋冻结期写血＋期满引爆";
            case MOD_STRIPPER -> "剥掉第三方注入，输出能力清单";
            case WORLD_RULE_PEN -> "临时改写刷怪/破坏/昼夜";
        };
    }

    private static final class Snap {
        final float health;
        final double x, y, z;
        final ItemStack[] items;
        final List<MobEffectInstance> effects;

        Snap(ServerPlayer p) {
            this.health = p.getHealth();
            this.x = p.getX(); this.y = p.getY(); this.z = p.getZ();
            this.items = new ItemStack[p.getInventory().items.size()];
            for (int i = 0; i < this.items.length; i++) {
                ItemStack s = p.getInventory().items.get(i);
                this.items[i] = s == null ? ItemStack.EMPTY : s.copy();
            }
            this.effects = new ArrayList<>();
            for (MobEffectInstance e : p.getActiveEffects()) this.effects.add(new MobEffectInstance(e));
        }
    }

    private static final Map<UUID, Snap> SOULS = new ConcurrentHashMap<>();

    /** 【修866】延时引爆：冻结后 N 毫秒再处决一次（冻结期目标 tick 不跑，写进去它无法抵抗）。 */
    private static final java.util.List<Bomb> TIME_BOMBS = new java.util.concurrent.CopyOnWriteArrayList<Bomb>();

    private static final class Bomb {
        final net.minecraft.world.entity.LivingEntity target;
        final long at;
        final float before;
        final java.util.UUID actor;

        Bomb(net.minecraft.world.entity.LivingEntity target, long at, float before, java.util.UUID actor) {
            this.target = target;
            this.at = at;
            this.before = before;
            this.actor = actor;
        }
    }

    /**
     * 【修866】由 ServerTickEvent 驱动（挂在 {@code EntityPurge.onServerTick} 之后）。
     * 到点就对该目标的**当前实例**再执行一次改血（换了实例也能命中：按 UUID 重新查）。
     */
    public static void tickBombs(net.minecraft.server.MinecraftServer server) {
        if (TIME_BOMBS.isEmpty() || server == null) {
            return;
        }
        long now = System.currentTimeMillis();
        java.util.Iterator<Bomb> it = TIME_BOMBS.iterator();
        while (it.hasNext()) {
            Bomb b = it.next();
            if (now < b.at) {
                continue;
            }
            it.remove();
            try {
                if (b.target == null || b.target.isRemoved() || b.target.level() == null) {
                    continue;
                }
                float hp = b.target.getHealth();
                boolean ok = com.terminalbane.core.HealthOnlyAttack.strikePin(b.target, null);
                com.terminalbane.core.ActionLedger.record("修866 延时引爆",
                        "目标=" + b.target.getName().getString()
                                + "｜冻结时血=" + b.before + "｜引爆时血=" + hp
                                + "｜起钉=" + (ok ? "成功" : "失败"));
                com.terminalbane.core.GuardEvents.reportThrottled("timeBomb:" + b.target.getType(),
                        "[修866 延时引爆] " + b.target.getName().getString()
                                + " 冻结期满 ⇒ 已起钉（冻结时 " + b.before + " → 引爆时 " + hp + "）");
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("ForbiddenItem.tickBombs", t);
            }
        }
    }
    private final Kind kind;

    public ForbiddenItem(Kind kind, Properties properties) {
        super(properties);
        this.kind = kind;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) return InteractionResultHolder.pass(stack);
        if (!(player instanceof ServerPlayer sp)) return InteractionResultHolder.pass(stack);
        if (!BaneConfig.dangerousResearchEnabled) {
            say(sp, "§c[研究台] 危险研究物品已被配置关闭（dangerousResearchEnabled=false）");
            return InteractionResultHolder.pass(stack);
        }
        switch (kind) {
            case SOUL_BACKUP -> {
                if (sp.isShiftKeyDown()) {
                    Snap s = SOULS.get(sp.getUUID());
                    if (s == null) {
                        SOULS.put(sp.getUUID(), new Snap(sp));
                        say(sp, "§5[元设定权柄] §d灵魂备份：没有旧快照，已记录一次；再潜行右键恢复。");
                    } else {
                        sp.removeAllEffects();
                        for (MobEffectInstance e : s.effects) sp.addEffect(new MobEffectInstance(e));
                        for (int i = 0; i < s.items.length && i < sp.getInventory().items.size(); i++) {
                            sp.getInventory().items.set(i, s.items[i].copy());
                        }
                        sp.setHealth(Math.min(sp.getMaxHealth(), s.health));
                        sp.teleportTo(s.x, s.y, s.z);
                        SOULS.remove(sp.getUUID());
                        say(sp, "§5[元设定权柄] §d灵魂备份：血/坐标/背包/效果已恢复一次。");
                    }
                } else {
                    SOULS.put(sp.getUUID(), new Snap(sp));
                    say(sp, "§5[元设定权柄] §d灵魂备份：已记录；潜行右键恢复一次。");
                }
            }
            case MOD_STRIPPER -> {
                say(sp, "§5[元设定权柄] §6剥离器诊断（不自动关）：" + MixinGate.summary());
                printThreads(sp);
            }
            case TIME_STOP -> say(sp, "§5[元设定权柄] §b时间暂停：右键生物施放 5 秒迟滞。");
            case POCKET_DIMENSION -> say(sp, "§5[元设定权柄] §e口袋维度：右键实体 5 分钟钉维度。");
            case CAUSAL_EDITOR -> say(sp, "§5[元设定权柄] §d因果编辑器：右键实体 15 秒因果锁定（短时否决写面）。");
            case ABSOLUTE_PRIORITY -> say(sp, "§5[元设定权柄] §c绝对优先权：右键实体走一次处决链。");
            case WORLD_RULE_PEN -> say(sp, "§5[元设定权柄] §6世界规则笔：右键实体 15 秒规则封印。");
        }
        return InteractionResultHolder.success(stack);
    }

    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target,
                                                  InteractionHand hand) {
        if (player == null || target == null || target == player || player.level().isClientSide()) {
            return InteractionResult.PASS;
        }
        if (!(player instanceof ServerPlayer sp)) return InteractionResult.PASS;
        // 【修1055】研究台物品也要过安全/研究档与攻击总闸：原实现只查自己的
        //   dangerousResearchEnabled，观测/研究档（严格基线）下照样收容/处决/钉维度，
        //   攻击总闸关着时绝对优先权仍可强杀 —— 与全 mod"零干预/总闸"口径不一致。
        if (com.terminalbane.core.ModeGate.observationOnly() || com.terminalbane.core.ModeGate.strictBaseline()) {
            return InteractionResult.PASS;
        }
        if (!BaneConfig.combatMaster) {
            say(sp, "§c[研究台] 攻击总闸关着（combatMaster=false）⇒ 绝对优先权/处决类不发动");
            return InteractionResult.PASS;
        }
        if (!BaneConfig.dangerousResearchEnabled) {
            say(sp, "§c[研究台] 危险研究物品已被配置关闭（dangerousResearchEnabled=false）");
            return InteractionResult.PASS;
        }
        switch (kind) {
            case CAUSAL_EDITOR -> {
                SovereigntySeal.protect(target, 15_000L);
                // 【修867】反向因果：15 秒内谁打它，伤害原样转移给攻击者
                com.terminalbane.core.CausalMirror.arm(target, 15_000L);
                // 时间线记账：把盖章瞬间的状态存下来，到期可对比
                com.terminalbane.core.CausalMirror.snapshot(target);
                say(sp, "§5[元设定权柄] §d因果编辑器：已锁定 " + target.getType().toShortString()
                        + " 15 秒 §7（反向因果：伤害转移给攻击者｜状态已留证）");
            }
            case ABSOLUTE_PRIORITY -> {
                // 【修867】多路径重试：全链 → 改血 → 兜底 remove → 底层除名，并报告死在第几层
                String route = com.terminalbane.core.AbsolutePriority.strike(target, sp);
                say(sp, "§5[元设定权柄] §c绝对优先权：" + route);
            }
            case POCKET_DIMENSION -> {
                DimensionSpike.anchor(target, 5L * 60L * 1000L);
                SovereigntySeal.protect(target, 5L * 60L * 1000L);
                // 【修867】到期自动结算：5 分钟后自动处决一次（复用延时引爆通道）
                TIME_BOMBS.add(new Bomb(target, System.currentTimeMillis() + 5L * 60L * 1000L,
                        target.getHealth(), sp.getUUID()));
                say(sp, "§5[元设定权柄] §e口袋维度：已钉 " + target.getType().toShortString()
                        + " 5 分钟 §7（到期自动结算）");
            }
            case TIME_STOP -> {
                // 【修916】★玩家闸★：两份外部审计都指出"时间暂停直接 setHealth(0)，没有玩家守卫"。
                //   补上：目标若是 Player（非我方裸靶）⇒ 一律拒绝；其余目标仍要过 BaneGuard 的允许判据。
                if (!com.terminalbane.core.BaneGuard.attackTargetAllowed(sp, target)
                        || (target instanceof net.minecraft.world.entity.player.Player
                        && !com.terminalbane.core.EntityRole.isBare(target))) {
                    say(sp, "§c[元设定权柄] §7目标受玩家闸保护（时间暂停不改写玩家血量）");
                    com.terminalbane.core.GuardEvents.reportThrottled("timestopGate:" + target.getUUID(),
                            "[修916 禁物玩家闸] 时间暂停拒绝改写玩家血量｜目标="
                                    + target.getName().getString());
                    return InteractionResult.FAIL;
                }
                // 【修867】范围冻结：潜行右键 ⇒ 以目标为中心 12 格全冻；普通右键 ⇒ 只冻它
                int frozenOther = 0;
                if (sp.isShiftKeyDown()) {
                    frozenOther = TimeStop.freezeArea(target, 12.0D, 5000L);
                }
                TimeStop.freeze(target, 5000L);
                target.setDeltaMovement(0.0D, 0.0D, 0.0D);
                // 【修866】★冻结期写入★：目标 tick 不跑 ⇒ 此时写血它**完全无法回写**。
                //   这是禁物真正的强点（以前只冻不写，等于白冻）。
                float before = 0.0F;
                try {
                    before = target.getHealth();
                    target.setHealth(0.0F);
                } catch (Throwable ignored) {
                    /* 允许：写不进去还有延时引爆 */
                }
                // 登记 5 秒后引爆（冻结期满再处决一次，防它中途被解冻/换实例）
                TIME_BOMBS.add(new Bomb(target, System.currentTimeMillis() + 5000L, before, sp.getUUID()));
                say(sp, "§5[元设定权柄] §b时间暂停：5 秒冻结＋冻结期写血"
                        + (before > 0 ? "（冻结前 " + before + "）" : "")
                        + "＋期满自动引爆"
                        + (frozenOther > 0 ? "｜周边另冻 " + frozenOther + " 个" : ""));
            }
            case WORLD_RULE_PEN -> {
                // 【修867】真规则写入：临时关掉刷怪/破坏/昼夜，15 秒后自动还原
                String r = com.terminalbane.core.RulePen.apply(target.level(), 15_000L);
                say(sp, "§5[元设定权柄] §6世界规则笔：" + r);
            }
            case MOD_STRIPPER -> {
                // 【修867】★实装★：剥离目标身上的第三方注入 + 输出能力清单
                String rep = com.terminalbane.core.ModStripperReport.inspect(target);
                say(sp, "§5[元设定权柄] §6模组剥离：" + rep);
            }
            case SOUL_BACKUP -> say(sp, "§7右键空气使用。");
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        // 【修870】外观差异化：第一行=轴标签，第二行=该件唯一价值，第三行=用法
        tooltip.add(Component.literal(axisLabel()));
        tooltip.add(Component.literal("§8" + subtitle()));
        tooltip.add(Component.literal(switch (kind) {
            case CAUSAL_EDITOR -> "§7右键实体：15 秒因果锁定";
            case SOUL_BACKUP -> "§7右键记录；潜行右键恢复血/坐标/背包/效果";
            case ABSOLUTE_PRIORITY -> "§7右键实体：走一次处决链";
            case POCKET_DIMENSION -> "§7右键实体：5 分钟维度监狱";
            case TIME_STOP -> "§7右键实体：5 秒 tick 冻结";
            case MOD_STRIPPER -> "§7右键：剥离器诊断（只读）";
            case WORLD_RULE_PEN -> "§7右键实体：15 秒规则封印";
        }));
    }

    private static void printThreads(ServerPlayer sp) {
        int n = 0;
        for (Thread t : com.terminalbane.core.ThreadStackSampler.capture(160, 4).keySet()) {
            String name = t.getName();
            if (name == null) continue;
            String low = name.toLowerCase(java.util.Locale.ROOT);
            if (looksThirdPartyThread(low)) {
                n++;
            }
        }
        say(sp, "§7可疑线程 " + n + " 个；剥离器不自动关（防误关主线程）。");
    }

    /** 【修870】带本件外观标识的提示（不再统一 §5[元设定权柄]）。 */
    private void sayOwn(ServerPlayer sp, String body) {
        say(sp, axisLabel() + " §8· " + body);
    }

    private static boolean looksThirdPartyThread(String low) {
        if (low == null) return false;
        return !low.contains("terminalbane") && !low.contains("terminal") && !low.startsWith("main")
                && !low.contains("server") && !low.contains("render") && !low.contains("netty")
                && !low.contains("worker") && !low.contains("pool") && !low.contains("forkjoin")
                && !low.contains("common") && !low.contains("timer") && !low.contains("gc")
                && !low.contains("reference") && !low.contains("finalizer") && !low.contains("signal")
                && !low.contains("attach") && !low.contains("destructor") && !low.contains("notifier")
                && !low.contains("scheduler");
    }

    private static void say(ServerPlayer sp, String s) {
        try {
            sp.displayClientMessage(Component.literal(s), false);
        } catch (Throwable ignored) {
            /* 允许：聊天失败不影响动作 */
        }
    }
}
