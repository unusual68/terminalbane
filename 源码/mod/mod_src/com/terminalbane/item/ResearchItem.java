package com.terminalbane.item;

import com.terminalbane.core.AttackGeometry;
import com.terminalbane.core.BaneCore;
import com.terminalbane.core.ClassOrigin;
import com.terminalbane.core.StoreSentinel;
import com.terminalbane.core.Suppressor;
import com.terminalbane.core.SwordSoulbound;
import com.terminalbane.core.TimelineRecorder;
import com.terminalbane.core.TrueHealth;
import com.terminalbane.core.TypePurge;
import net.minecraft.network.chat.Component;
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
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * 研究台七件套（通用版）。
 *
 * <p>七件物品共用一条实现，靠 {@link Kind} 分派；全部只在服务端动手，客户端只做交互预测。
 * 统一纪律：只读观察类不写实体状态；主动作类必须明确指向当前目标或类型，不提供全维度清场入口。
 */
public class ResearchItem extends Item {

    public enum Kind {
        SOULBOUND_SHEATH,
        CAUSAL_PRISM,
        ANCHOR_BREAKER,
        REVIVE_SUPPRESSOR,
        GEOMETRY_CALIBRATOR,
        TABLE_LENS,
        TIMELINE_RECORDER
    }

    private final Kind kind;

    public ResearchItem(Kind kind, Properties properties) {
        super(properties);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) {
            return InteractionResultHolder.pass(stack);
        }
        if (!(player instanceof ServerPlayer sp)) {
            return InteractionResultHolder.pass(stack);
        }
        switch (kind) {
            case SOULBOUND_SHEATH -> {
                SwordSoulbound.remember(sp);
                say(sp, "§5[元设定权柄] §a魂绑剑鞘：已记住你拥有过我方剑；复活/重进后只恢复这一把，不凭空发剑。");
            }
            case TABLE_LENS -> {
                int n = 0;
                if (sp.level() instanceof ServerLevel sl) {
                    for (Entity ignored : sl.getEntities().getAll()) {
                        n++;
                    }
                }
                say(sp, "§5[元设定权柄] §b实体表透视镜：服务端 getAll=" + n
                        + "；右键实体看 id/uuid/表/移除/半幽灵。");
            }
            case TIMELINE_RECORDER -> say(sp, "§5[元设定权柄] §e事件时间线：右键一个生物开始记录 60 秒。");
            case ANCHOR_BREAKER -> say(sp, "§5[元设定权柄] §c处决短刃：右键一个目标实体，走通用处决链处理。");
            case REVIVE_SUPPRESSOR -> say(sp, "§5[元设定权柄] §d复活抑制符：右键一个目标生物，按住它的类型 30 分钟。");
            case GEOMETRY_CALIBRATOR -> say(sp, "§5[元设定权柄] §a几何校准器：右键生物显示距离/朝向/遮挡判定。");
            case CAUSAL_PRISM -> say(sp, "§5[元设定权柄] §b因果棱镜：右键实体只读显示真血/容器/表/身份。");
        }
        return InteractionResultHolder.success(stack);
    }

    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target,
                                                  InteractionHand hand) {
        if (player == null || target == null || target == player) {
            return InteractionResult.PASS;
        }
        if (player.level().isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        if (!(player instanceof ServerPlayer sp)) {
            return InteractionResult.PASS;
        }
        switch (kind) {
            case CAUSAL_PRISM -> reportPrism(sp, target, false);
            case TABLE_LENS -> reportPrism(sp, target, true);
            case GEOMETRY_CALIBRATOR -> reportGeometry(sp, target);
            case REVIVE_SUPPRESSOR -> suppress(sp, target);
            case ANCHOR_BREAKER -> breakAnchor(sp, target);
            case TIMELINE_RECORDER -> {
                if (TimelineRecorder.start(sp, target)) {
                    say(sp, "§5[元设定权柄] §e开始记录：" + target.getType().toShortString()
                            + "（60 秒后输出 CSV）");
                } else {
                    say(sp, "§5[元设定权柄] §c记录失败：目标无效或同时在录目标过多。");
                }
            }
            default -> say(sp, "§5[元设定权柄] §7右键空气使用。");
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.literal(switch (kind) {
            case SOULBOUND_SHEATH -> "§7右键：记住并恢复我方剑（不凭空发剑）";
            case CAUSAL_PRISM -> "§7右键实体：真血/容器/表/身份（只读）";
            case ANCHOR_BREAKER -> "§7右键实体：走通用处决链处理目标";
            case REVIVE_SUPPRESSOR -> "§7右键目标生物：类型按住 30 分钟";
            case GEOMETRY_CALIBRATOR -> "§7右键生物：距离/朝向/遮挡";
            case TABLE_LENS -> "§7右键：原始实体表计数；右键实体：表/身份";
            case TIMELINE_RECORDER -> "§7右键生物：记录 60 秒事件到 CSV";
        }));
    }

    private static void reportPrism(ServerPlayer sp, LivingEntity target, boolean tableOnly) {
        try {
            String cls = target.getClass().getName();
            boolean byId = target.level().getEntity(target.getId()) == target;
            ServerLevel sl = target.level() instanceof ServerLevel s ? s : null;
            boolean byUuid = sl != null && sl.getEntity(target.getUUID()) == target;
            boolean table = false;
            int n = 0;
            if (sl != null) {
                for (Entity e : sl.getEntities().getAll()) {
                    n++;
                    if (e == target) {
                        table = true;
                    }
                }
            }
            String head = "§5[元设定权柄] §b" + (tableOnly ? "透视镜：" : "因果棱镜：")
                    + "§f" + target.getType().toShortString() + " §7(" + cls + ")";
            say(sp, head);
            if (!tableOnly) {
                TrueHealth.Reading r = TrueHealth.read(target);
                say(sp, "§7真血：api=" + fmt(r.api) + " field=" + fmt(r.field)
                        + " sync=" + fmt(r.sync) + " chosen=" + fmt(r.chosen)
                        + (r.diverged ? " §c分歧" : ""));
            }
            say(sp, "§7表：id=" + target.getId() + " uuid=" + target.getUUID()
                    + " byId=" + byId + " byUuid=" + byUuid + " getAll=" + table
                    + " removed=" + target.isRemoved() + " stillInLevel=" + BaneCore.stillInLevel(target)
                    + " 总数=" + n);
            say(sp, "§7身份：self=" + ClassOrigin.isSelfClass(target.getClass())
                    + " suppressed=" + Suppressor.isSuppressed(target)
                    + " typeBanned=" + TypePurge.typeBanned(cls));
        } catch (Throwable t) {
            say(sp, "§c读取失败：" + t);
        }
    }

    private static void reportGeometry(ServerPlayer sp, LivingEntity target) {
        try {
            Vec3 eye = sp.getEyePosition();
            Vec3 look = sp.getLookAngle();
            double dx = target.getX() - eye.x;
            double dy = (target.getY() + target.getBbHeight() * 0.5D) - eye.y;
            double dz = target.getZ() - eye.z;
            double d2 = AttackGeometry.distanceSq(dx, dy, dz);
            double dot = AttackGeometry.facingDot(dx, dy, dz, look.x, look.y, look.z);
            double blockD2 = -1.0D;
            Vec3 end = eye.add(dx, dy, dz);
            BlockHitResult bh = sp.level().clip(new ClipContext(eye, end,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp));
            if (bh != null && bh.getType() == HitResult.Type.BLOCK) {
                blockD2 = bh.getLocation().distanceToSqr(eye);
            }
            boolean path = AttackGeometry.clearPath(blockD2, d2);
            say(sp, "§5[元设定权柄] §a几何：距离=" + fmt(Math.sqrt(d2))
                    + " 朝向dot=" + fmt(dot) + " 方块挡=" + (!path)
                    + "（阈值 dot≥" + AttackGeometry.DEFAULT_MIN_DOT + "，遮挡容差="
                    + AttackGeometry.PATH_EPS_SQ + "）");
        } catch (Throwable t) {
            say(sp, "§c几何读取失败：" + t);
        }
    }

    private static void suppress(ServerPlayer sp, LivingEntity target) {
        try {
            String cls = target.getClass().getName();
            if (ClassOrigin.isSelfType(cls)) {
                say(sp, "§c拒绝：这是自家类型（魂绑/假玩家/傀儡不吃复活抑制）。");
                return;
            }
            if (TypePurge.isVanillaType(cls)) {
                say(sp, "§c拒绝：原版类型不做全局压制。");
                return;
            }
            long ms = 30L * 60L * 1000L;
            long until = System.currentTimeMillis() + ms;
            StoreSentinel.persistType(cls, ms);
            Suppressor.sweepType(cls, ms);
            Suppressor.recallType(cls, until);
            say(sp, "§5[元设定权柄] §d复活抑制：" + cls + " §7按住 30 分钟（内存+档案）。");
        } catch (Throwable t) {
            say(sp, "§c压制失败：" + t);
        }
    }

    private static void breakAnchor(ServerPlayer sp, LivingEntity target) {
        try {
            boolean ok = BaneCore.execute(target, sp);
            say(sp, ok ? "§5[元设定权柄] §c已按通用处决链处理：" + target.getType().toShortString()
                    : "§e通用处决链未确认移除：" + target.getType().toShortString());
        } catch (Throwable t) {
            say(sp, "§c处理失败：" + t);
        }
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    private static void say(ServerPlayer sp, String s) {
        try {
            sp.displayClientMessage(Component.literal(s), false);
        } catch (Throwable ignored) {
            /* 允许：聊天失败不影响动作 */
        }
    }
}
