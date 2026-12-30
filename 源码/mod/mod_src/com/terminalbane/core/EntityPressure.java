package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1088】**实体压力层**：对点名对手做两件"不碰血量"的事——属性压制 + AI 解除。
 *
 * <h2>为什么不用改血</h2>
 * 对手的回血/复活/免伤逻辑全都围着"血量"转；改血是在它的主场跟它抢。
 * 属性和 AI 是它**没设防**的两块：把 ATTACK_DAMAGE 压到 0，它打不动你；
 * 把 MOVEMENT_SPEED 压到 0，它追不上你；把 target 清掉、NoAI 打开，它压根不来。
 * 这三条即使血钉全部失效，也能让玩家活下来。
 *
 * <p>对称性依据：{@link AttributeWard} 的类注释记录了对手用
 * {@code getAttribute(MAX_HEALTH).setBaseValue(0)} 打我们——同一招用回去，只是目标换成它。
 *
 * <h2>频率与边界</h2>
 * 每 16 tick（≈0.8 秒）复核一次，对手自己重置也会被下一次压回去。
 * 只处理 {@link OpponentLedger#isOpponent(Entity)} 为真的非玩家实体；
 * 原版怪、友军、我方实体一律不碰。异常全吞，绝不影响世界 tick。
 */
public final class EntityPressure {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final AtomicLong SUPPRESSED = new AtomicLong();
    private static final AtomicLong DISARMED = new AtomicLong();
    private static final AtomicLong SCANNED = new AtomicLong();

    private EntityPressure() {
    }

    /** GuardTicker 每 tick 调用（内部 16 tick 节流）。 */
    public static void tick() {
        try {
            if (!BaneConfig.attributeSuppress && !BaneConfig.aiDisarm
                    && !BaneConfig.attributePurge && !BaneConfig.effectStrip
                    && !BaneConfig.nbtStateScrub && !BaneConfig.capabilityRecon) {
                return;
            }
            if ((SEQ.incrementAndGet() & 0xF) != 0) {
                return;
            }
            MinecraftServer srv = ServerLifecycleHooks.getCurrentServer();
            if (srv == null) {
                return;
            }
            for (ServerLevel lvl : srv.getAllLevels()) {
                List<Entity> list = new ArrayList<Entity>();
                try {
                    for (Entity e : lvl.getEntities().getAll()) {
                        if (e != null) {
                            list.add(e);
                        }
                    }
                } catch (Throwable ignored) {
                    continue;   // 遍历期结构变化：本轮跳过该维度
                }
                for (int i = 0; i < list.size(); i++) {
                    Entity e = list.get(i);
                    try {
                        if (e == null || e.isRemoved()) {
                            continue;
                        }
                        // 【只排除自己】对手点名压力不再按 Player 类型排除；攻击者本人不会被点名进对手账本。
                        if (!OpponentLedger.isOpponent(e)) {
                            continue;
                        }
                        // 【本局修复】已处于“全返回”保护（实例 Twin 或结构登记类）的目标跳过：
                        //   isOpponent 只代表玩家已交战，不再代表“可以自动清血处决”。
                        if (AllReturnActions.isProtected(e)) {
                            continue;
                        }
                        SCANNED.incrementAndGet();
                        if (BaneConfig.attributeSuppress) {
                            suppress(e);
                        }
                        if (BaneConfig.aiDisarm) {
                            disarm(e);
                        }
                        // 【修1091】同族四个面：效果剥离 / modifier 清剿 / NBT 状态键 / Capability 只读侦察。
                        //   顺序有讲究：先剥效果（抗性/吸收），再清 modifier，最后写 maxHealth——
                        //   maxHealth 归零会让目标立刻进死亡流程，放最后不浪费前面的写入。
                        //   【修1093·审查】此前代码是 purge 在前、strip 在后，与注释相反；
                        //   maxHealth 一开，目标已进死亡流程，后面再剥效果纯属白做。
                        if (e instanceof LivingEntity le && !le.isDeadOrDying()) {
                            if (BaneConfig.effectStrip) {
                                EffectStrip.strip(le);
                            }
                            if (BaneConfig.attributePurge || BaneConfig.attributeMaxHealthZero) {
                                AttributePurge.purge(le);
                            }
                        }
                        if (BaneConfig.nbtStateScrub) {
                            NbtStateScrub.scrub(e);
                        }
                        if (BaneConfig.capabilityRecon) {
                            CapabilityRecon.recon(e);
                        }
                    } catch (Throwable ignored) {
                        /* 单个实体失败不连累其余 */
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：压力层失败只失去这一轮压制 */
        }
    }

    /** 攻击力/护甲/移速归零（只写 base，不动 modifier 列表）。 */
    private static void suppress(Entity e) {
        if (!(e instanceof LivingEntity le)) {
            return;
        }
        boolean any = setBase(le, Attributes.ATTACK_DAMAGE, 0.0D);
        any |= setBase(le, Attributes.ARMOR, 0.0D);
        any |= setBase(le, Attributes.MOVEMENT_SPEED, 0.0D);
        if (any) {
            SUPPRESSED.incrementAndGet();
        }
    }

    private static boolean setBase(LivingEntity le, Attribute attr, double v) {
        try {
            AttributeInstance ai = le.getAttribute(attr);
            if (ai == null) {
                return false;
            }
            if (Math.abs(ai.getBaseValue() - v) < 1.0E-6D) {
                return false;   // 已经是目标值：不重复写，避免每轮都触发属性包
            }
            ai.setBaseValue(v);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 清目标 + 关 AI。 */
    private static void disarm(Entity e) {
        if (!(e instanceof Mob mob)) {
            return;
        }
        boolean acted = false;
        try {
            if (mob.getTarget() != null) {
                mob.setTarget(null);
                acted = true;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (!mob.isNoAi()) {
                mob.setNoAi(true);
                acted = true;
            }
        } catch (Throwable ignored) {
        }
        if (acted) {
            DISARMED.incrementAndGet();
        }
    }

    /** 一行摘要（桥/体检页用）。 */
    public static String summary() {
        return "属性压制=" + SUPPRESSED.get() + "｜AI解除=" + DISARMED.get()
                + "｜扫描=" + SCANNED.get()
                + "｜" + AttributePurge.summary()
                + "｜" + EffectStrip.summary()
                + "｜" + NbtStateScrub.summary()
                + "｜" + CapabilityRecon.summary();
    }
}
