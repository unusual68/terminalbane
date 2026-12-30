package com.terminalbane.item;

import com.terminalbane.core.DimensionSpike;
import com.terminalbane.core.HolderWard;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SovereigntySeal;
import com.terminalbane.core.TrueHealth;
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
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 【修751】强力研究物品（主权印章/全知之眼/时间回溯/维度监狱/规则否决/模组降维诊断）。 */
public final class PowerItem extends Item {

    public enum Kind {
        SOVEREIGNTY_SEAL,
        OMNISCIENT_EYE,
        TIME_REWIND,
        DIMENSION_PRISON,
        RULE_VETO,
        MOD_DOWNGRADER
    }

    /**
     * 【修870】能力件的外观标识：与禁物区分开——禁物是"改写现实"（冷色/尖角），
     * 能力件是"守住自己"（暖色/圆滑）。
     */
    public String axisLabel() {
        return switch (kind) {
            case SOVEREIGNTY_SEAL -> "§a◉ 护盾轴";
            case OMNISCIENT_EYE -> "§f◉ 观测轴";
            case TIME_REWIND -> "§e↺ 回溯轴";
            case DIMENSION_PRISON -> "§3◉ 空间轴";
            case RULE_VETO -> "§6✖ 否决轴";
            case MOD_DOWNGRADER -> "§4✂ 剥夺轴";
        };
    }

    public String subtitle() {
        return switch (kind) {
            case SOVEREIGNTY_SEAL -> "盖章后我方拦截一切写血/移除/死亡";
            case OMNISCIENT_EYE -> "64 格实体透视 + 写入者追踪";
            case TIME_REWIND -> "记录并恢复自己的血/坐标";
            case DIMENSION_PRISON -> "禁止目标跨维度 5 分钟";
            case RULE_VETO -> "附近我方实体 10 秒否决";
            case MOD_DOWNGRADER -> "能力清单 + 能降级什么";
        };
    }

    private static final class Snap {
        final float health;
        final double x, y, z;
        final String dim;
        Snap(ServerPlayer p) {
            this.health = p.getHealth();
            this.x = p.getX(); this.y = p.getY(); this.z = p.getZ();
            this.dim = p.level().dimension().location().toString();
        }
    }

    private static final Map<UUID, Snap> SNAPS = new ConcurrentHashMap<UUID, Snap>();
    private final Kind kind;

    public PowerItem(Kind kind, Properties properties) {
        super(properties);
        this.kind = kind;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) return InteractionResultHolder.pass(stack);
        if (!(player instanceof ServerPlayer sp)) return InteractionResultHolder.pass(stack);
        switch (kind) {
            case OMNISCIENT_EYE -> eye(sp);
            case TIME_REWIND -> {
                if (sp.isShiftKeyDown()) {
                    Snap s = SNAPS.get(sp.getUUID());
                    if (s == null) {
                        SNAPS.put(sp.getUUID(), new Snap(sp));
                        say(sp, "§5[元设定权柄] §d回溯：没有旧快照，已记录一次；再潜行右键恢复。");
                    } else {
                        sp.setHealth(Math.min(sp.getMaxHealth(), s.health));
                        sp.teleportTo(s.x, s.y, s.z);
                        SNAPS.remove(sp.getUUID());
                        say(sp, "§5[元设定权柄] §d回溯：血/坐标已恢复一次（维度=" + s.dim + "；背包不恢复）");
                    }
                } else {
                    SNAPS.put(sp.getUUID(), new Snap(sp));
                    say(sp, "§5[元设定权柄] §d回溯：已记录血/坐标；潜行右键恢复一次（背包不恢复）。");
                }
            }
            case RULE_VETO -> veto(sp);
            case MOD_DOWNGRADER -> {
                // 【修868】能力清单：不只报 MixinGate，还给"能降级什么"的结论
                String mixin = MixinGate.summary();
                String strip = com.terminalbane.core.ModStripperReport.inspect(sp);
                say(sp, "§5[元设定权柄] §6降维诊断：" + mixin);
                say(sp, "§7自身能力面：" + strip);
                fingerprint(sp);
            }
            case SOVEREIGNTY_SEAL -> say(sp, "§5[元设定权柄] §e主权印章：右键一个实体，30 秒内否决第三方写血/移除/死亡。");
            case DIMENSION_PRISON -> say(sp, "§5[元设定权柄] §e维度监狱：右键实体，5 分钟禁止跨维度。");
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
            case SOVEREIGNTY_SEAL -> {
                // 【修868】批量 + 延长 + 可见：潜行右键 ⇒ 周围 16 格全部盖章；普通右键 ⇒ 单个，30 秒
                int sealed = 0;
                if (sp.isShiftKeyDown() && target.level() instanceof net.minecraft.server.level.ServerLevel sl868) {
                    for (net.minecraft.world.entity.Entity e868 : sl868.getEntities().getAll()) {
                        if (e868 == sp || e868 == target) {
                            continue;
                        }
                        if (e868.distanceToSqr(sp) > 16.0D * 16.0D) {
                            continue;
                        }
                        SovereigntySeal.protect(e868, 30_000L);
                        glow(e868);
                        sealed++;
                    }
                }
                SovereigntySeal.protect(target, 30_000L);
                glow(target);
                say(sp, "§5[元设定权柄] §e主权印章：已盖 " + target.getType().toShortString()
                        + " 30 秒" + (sealed > 0 ? "｜周边另盖 " + sealed + " 个" : "")
                        + " §7（右键实体盖章；潜行右键=批量）");
            }
            case DIMENSION_PRISON -> {
                DimensionSpike.anchor(target, 5L * 60L * 1000L);
                SovereigntySeal.protect(target, 5L * 60L * 1000L);
                say(sp, "§5[元设定权柄] §e维度监狱：已钉 " + target.getType().toShortString() + " 5 分钟。");
            }
            case OMNISCIENT_EYE, TIME_REWIND, RULE_VETO, MOD_DOWNGRADER -> say(sp, "§7右键空气使用。");
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.literal(axisLabel()));
        tooltip.add(Component.literal("§8" + subtitle()));
        tooltip.add(Component.literal(switch (kind) {
            case SOVEREIGNTY_SEAL -> "§7右键实体：30 秒主权封印";
            case OMNISCIENT_EYE -> "§7右键：64 格实体透视（只读）";
            case TIME_REWIND -> "§7右键记录血/坐标；潜行右键恢复";
            case DIMENSION_PRISON -> "§7右键实体：5 分钟维度监狱";
            case RULE_VETO -> "§7右键：附近我方实体 10 秒否决";
            case MOD_DOWNGRADER -> "§7右键：降维诊断（只读，不自动关）";
        }));
    }

    /** 【修868】盖章可见：给目标加发光，一眼看出哪些被盖了。 */
    private static void glow(net.minecraft.world.entity.Entity e) {
        try {
            if (e instanceof net.minecraft.world.entity.LivingEntity le) {
                le.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                        net.minecraft.world.effect.MobEffects.GLOWING, 600, 0, false, false, false));
            }
        } catch (Throwable ignored) {
            /* 允许：加不上就不显 */
        }
    }

    private static void eye(ServerPlayer sp) {
        if (!(sp.level() instanceof ServerLevel sl)) return;
        int n = 0;
        StringBuilder sb = new StringBuilder();
        for (Entity e : sl.getEntities().getAll()) {
            if (e == sp || e.distanceToSqr(sp) > 64.0D * 64.0D || !(e instanceof LivingEntity le)) continue;
            n++;
            if (n <= 8) {
                TrueHealth.Reading h = TrueHealth.read(le);
                // 【修868】写入者追踪：最近谁改过它
                String writer = null;
                try {
                    writer = com.terminalbane.core.SpillGate.thirdPartyCaller();
                } catch (Throwable ignored) {
                    /* 允许：追踪失败不显示 */
                }
                boolean byId = sl.getEntity(e.getId()) == e;
                sb.append(e.getType().toShortString()).append("[hp=").append(h.chosen)
                        .append(",removed=").append(e.isRemoved()).append(",byId=").append(byId).append("]; ");
            }
        }
        say(sp, "§5[元设定权柄] §b全知之眼：64 格内生物 " + n + " 只" + (sb.length() > 0 ? "：" + sb : ""));
    }

    private static void veto(ServerPlayer sp) {
        if (!(sp.level() instanceof ServerLevel sl)) return;
        int n = 0;
        for (Entity e : sl.getEntities().getAll()) {
            if (e == sp || e.distanceToSqr(sp) > 16.0D * 16.0D) continue;
            boolean own = e.getClass().getName().startsWith("com.terminalbane")
                    || (e instanceof Player) || HolderWard.active(e);
            if (own) {
                SovereigntySeal.protect(e, 10_000L);
                n++;
            }
        }
        say(sp, "§5[元设定权柄] §e规则否决：已给附近 " + n + " 个我方实体 10 秒否决。");
    }

    private static void fingerprint(ServerPlayer sp) {
        int n = 0;
        for (Thread t : com.terminalbane.core.ThreadStackSampler.capture(160, 4).keySet()) {
            String name = t.getName();
            if (name == null) continue;
            String low = name.toLowerCase(java.util.Locale.ROOT);
            if (looksThirdPartyThread(low)) {
                n++;
            }
        }
        say(sp, "§7指纹：可疑线程 " + n + " 个；降维器只报告，不自动关（防误关主线程）。");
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
