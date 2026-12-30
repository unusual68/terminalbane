package com.terminalbane.item;

import com.terminalbane.core.DimensionSpike;
import com.terminalbane.core.FakeHolderAnchor;
import com.terminalbane.core.PlayerAnchor;
import com.terminalbane.core.RevivePolicy;
import com.terminalbane.core.StoreSentinel;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 【修750】研究台进阶七件套：维度锚/罗盘/缝针/复活计时/指纹/反制/沙漏。只走服务端。 */
public final class AdvancedResearchItem extends Item {

    public enum Kind {
        DIMENSION_SPIKE,
        ANCHOR_COMPASS,
        TABLE_STITCH,
        REVIVE_TIMER,
        MOD_FINGERPRINT,
        COUNTER_PRISM,
        CAUSAL_HOURGLASS
    }

    private static final Map<UUID, String> SNAPSHOTS = new ConcurrentHashMap<UUID, String>();
    private final Kind kind;

    public AdvancedResearchItem(Kind kind, Properties properties) {
        super(properties);
        this.kind = kind;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) return InteractionResultHolder.pass(stack);
        if (!(player instanceof ServerPlayer sp)) return InteractionResultHolder.pass(stack);
        switch (kind) {
            case ANCHOR_COMPASS -> compass(sp);
            case REVIVE_TIMER -> say(sp, "§5[元设定权柄] §d" + StoreSentinel.summaryLine()
                    + " ｜ " + RevivePolicy.summaryLine());
            case MOD_FINGERPRINT -> fingerprint(sp);
            case COUNTER_PRISM -> say(sp, "§5[元设定权柄] §b反制记录：类指针还原=" + PlayerAnchor.CLASS_RESTORES.get()
                    + " 死亡计时锁定=" + PlayerAnchor.DEATH_LOCKS.get()
                    + " 移除态清回=" + PlayerAnchor.UNSTUCK.get()
                    + " ｜维度锚=" + DimensionSpike.count());
            case CAUSAL_HOURGLASS -> {
                if (SNAPSHOTS.isEmpty()) say(sp, "§7沙漏：暂无快照；右键实体记录。");
                else {
                    say(sp, "§5[元设定权柄] §6因果沙漏快照 " + SNAPSHOTS.size() + " 条（只读）：");
                    int i = 0;
                    for (String s : SNAPSHOTS.values()) {
                        if (i++ >= 5) break;
                        say(sp, "§7" + s);
                    }
                }
            }
            case DIMENSION_SPIKE -> say(sp, "§5[元设定权柄] §e维度锚钉：右键实体钉在当前维度 10 分钟。");
            case TABLE_STITCH -> say(sp, "§5[元设定权柄] §a实体表缝针：右键假玩家（ServerPlayer）补齐 byId/byUuid/段/tick/knownUuids。");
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
        switch (kind) {
            case DIMENSION_SPIKE -> {
                DimensionSpike.anchor(target, 10L * 60L * 1000L);
                say(sp, "§5[元设定权柄] §e维度锚：已钉 " + target.getType().toShortString() + " 10 分钟。");
            }
            case ANCHOR_COMPASS -> compass(sp);
            case TABLE_STITCH -> {
                if (target instanceof ServerPlayer fake) {
                    boolean ok = FakeHolderAnchor.ensureStoredForRealPlayer(fake);
                    say(sp, "§5[元设定权柄] §a缝表：" + (ok ? "已补齐" : "无需/失败") + " " + fake.getGameProfile().getName());
                } else {
                    say(sp, "§c缝表只支持假玩家（ServerPlayer）；普通实体不碰。");
                }
            }
            case REVIVE_TIMER -> say(sp, "§5[元设定权柄] §d" + StoreSentinel.summaryLine()
                    + " ｜ " + RevivePolicy.summaryLine());
            case CAUSAL_HOURGLASS -> {
                String snap = target.getClass().getName() + " hp=" + target.getHealth()
                        + " pos=" + fmt(target.getX()) + "," + fmt(target.getY()) + "," + fmt(target.getZ())
                        + " dim=" + target.level().dimension().location()
                        + " removed=" + target.isRemoved();
                SNAPSHOTS.put(target.getUUID(), snap);
                say(sp, "§5[元设定权柄] §6沙漏已记录（只读，不回滚）：" + snap);
            }
            case MOD_FINGERPRINT, COUNTER_PRISM -> say(sp, "§7右键空气使用。");
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.literal(switch (kind) {
            case DIMENSION_SPIKE -> "§7右键实体：10 分钟禁止跨维度";
            case ANCHOR_COMPASS -> "§7右键：找最近的敌对/非我方活体目标";
            case TABLE_STITCH -> "§7右键假玩家：补全实体表";
            case REVIVE_TIMER -> "§7右键：显示隔离/复活策略余量";
            case MOD_FINGERPRINT -> "§7右键：列出可疑第三方线程";
            case COUNTER_PRISM -> "§7右键：显示类指针/死亡计时反制计数";
            case CAUSAL_HOURGLASS -> "§7右键实体：记录只读快照（不回滚）";
        }));
    }

    private static void compass(ServerPlayer sp) {
        MinecraftServer srv = sp.getServer();
        if (srv == null) return;
        double best = Double.MAX_VALUE;
        String bestName = null;
        for (ServerLevel lv : srv.getAllLevels()) {
            for (Entity e : lv.getEntities().getAll()) {
                // 通用目标选择：活体、非玩家、非我方实体；不解析任何第三方隐藏对象。
                if (!(e instanceof LivingEntity le) || le instanceof Player) continue;
                String cn = e.getClass().getName();
                if (cn.startsWith("com.terminalbane.")) continue;
                double d = e.distanceToSqr(sp);
                if (d < best) {
                    best = d;
                    bestName = cn + " @ " + fmt(e.getX()) + "," + fmt(e.getY()) + "," + fmt(e.getZ());
                }
            }
        }
        if (bestName == null) say(sp, "§5[元设定权柄] §7罗盘：附近没有可追踪的活体目标。");
        else say(sp, "§5[元设定权柄] §b罗盘：最近 " + bestName + " 距离=" + fmt(Math.sqrt(best)));
    }

    private static void fingerprint(ServerPlayer sp) {
        int n = 0;
        StringBuilder sb = new StringBuilder();
        for (Thread t : com.terminalbane.core.ThreadStackSampler.capture(160, 4).keySet()) {
            String name = t.getName();
            if (name == null) continue;
            String low = name.toLowerCase(java.util.Locale.ROOT);
            if (looksThirdPartyThread(low)) {
                n++;
                if (n <= 8) sb.append(name).append("; ");
            }
        }
        say(sp, "§5[元设定权柄] §b指纹：可疑线程 " + n + " 个" + (sb.length() > 0 ? "：" + sb : ""));
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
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
