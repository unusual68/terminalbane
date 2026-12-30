package com.terminalbane.core;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修867】**反向因果**：给目标盖章后，15 秒内**谁打它，伤害原样转移给攻击者**。
 *
 * <p>语义：把"因果"从"保护它"变成"谁动手谁承担"。技术路径：
 * 监听 {@code LivingHurtEvent}，若受害者身上有章且攻击者存在 ⇒ 取消原伤害，把等量伤害给攻击者。
 *
 * <p>注意：只对"盖章目标"生效，且要避开递归（转移伤害本身可能再次触发本钩子 ⇒ 用 {@link Reentry}）。
 */
public final class CausalMirror {

    private static final com.terminalbane.core.CanonicalMap<Long> ARMED = new com.terminalbane.core.CanonicalMap<Long>();
    private static final com.terminalbane.core.CanonicalMap<String> SNAPSHOT = new com.terminalbane.core.CanonicalMap<String>();

    /**
     * 【修869】★独立重入标记★：不能用 {@code Reentry}（那是别的机制，在 hurt 路径恒为 false）。
     * 没有它，双方都被盖章时会 A→B→A→B 无限互转，直接栈溢出。
     */
    private static final ThreadLocal<Boolean> INSIDE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static final AtomicLong TRANSFERRED = new AtomicLong();
    public static final AtomicLong ARMED_COUNT = new AtomicLong();

    private CausalMirror() {
    }

    /** 给目标装上"反向因果"（到期自动失效）。 */
    public static void arm(Entity target, long ms) {
        try {
            if (target == null) {
                return;
            }
            ARMED.put(target.getUUID(), Long.valueOf(System.currentTimeMillis() + Math.max(250L, ms)));
            ARMED_COUNT.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("CausalMirror.arm", t);
        }
    }

    /** 盖章瞬间的状态留证（血量 + 坐标 + 类名）。 */
    public static void snapshot(Entity target) {
        try {
            if (!(target instanceof LivingEntity le)) {
                return;
            }
            SNAPSHOT.put(le.getUUID(), "hp=" + le.getHealth()
                    + " pos=" + String.format(java.util.Locale.ROOT, "%.1f/%.1f/%.1f", le.getX(), le.getY(), le.getZ())
                    + " cls=" + le.getClass().getName());
        } catch (Throwable t) {
            SilentWatch.note("CausalMirror.snapshot", t);
        }
    }

    public static boolean armed(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            Long until = ARMED.get(e.getUUID());
            if (until == null) {
                return false;
            }
            if (until.longValue() < System.currentTimeMillis()) {
                ARMED.remove(e.getUUID());
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String snapshotOf(Entity e) {
        return e == null ? null : SNAPSHOT.get(e.getUUID());
    }

    /** 【20261223-4】刚被反向因果转移伤害的实体（同一次事件派发内有效，SettlementTakeover LOWEST 读取后清除）。 */
    private static final ThreadLocal<Object[]> SETTLE_SKIP = new ThreadLocal<Object[]>();

    /** 【20261223-4】本次 hurt 事件是否刚被反向因果转移过：是 ⇒ SettlementTakeover 不要翻回/加伤。 */
    public static boolean skipSettlement(Object victim) {
        try {
            Object[] m = SETTLE_SKIP.get();
            if (m == null || m[0] != victim) {
                return false;   // 不是同一事件（如转移后 le.hurt 触发的嵌套 hurt）：不消费外层标记
            }
            SETTLE_SKIP.remove();
            return System.nanoTime() - ((Long) m[1]).longValue() < 200_000_000L;
        } catch (Throwable t) {
            SETTLE_SKIP.remove();
            return false;
        }
    }

    /** 伤害钩子：把盖章目标受到的伤害转移给攻击者。 */
    @SubscribeEvent
    public static void onHurt(LivingHurtEvent event) {
        try {
            LivingEntity victim = event.getEntity();
            if (victim == null) {
                return;
            }
            if (!armed(victim)) {
                return;
            }
            // 【修869】重入直接让路（防双方盖章互转）
            if (Boolean.TRUE.equals(INSIDE.get())) {
                return;
            }
            DamageSource src = event.getSource();
            Entity attacker = src == null ? null : src.getEntity();
            if (attacker == null || attacker == victim || !(attacker instanceof LivingEntity)) {
                return;
            }
            LivingEntity le = (LivingEntity) attacker;
            float amount = event.getAmount();
            if (amount <= 0.0F) {
                return;
            }
            boolean prev = Suppressor.enterBypassFast();
            INSIDE.set(Boolean.TRUE);
            try {
                event.setCanceled(true);          // 原伤害不落
                le.hurt(src, amount);             // 转移给攻击者
                // 【20261223-4】标记"本次事件已被反向因果转移"：SettlementTakeover（LOWEST）据此让路，
                //   否则它会把 canceled 翻回 false 并把金额改成 base*1.6+6，反向因果静默失效/加伤。
                SETTLE_SKIP.set(new Object[]{victim, Long.valueOf(System.nanoTime())});
                TRANSFERRED.incrementAndGet();
                ActionLedger.record("修867 反向因果",
                        victim.getName().getString() + " 受到 " + amount + " ⇒ 已转移给 "
                                + le.getName().getString());
                GuardEvents.reportThrottled("causalMirror:" + victim.getType(),
                        "[修867 反向因果] " + victim.getName().getString() + " 的 " + amount
                                + " 伤害已转移给 " + le.getName().getString());
            } finally {
                INSIDE.set(Boolean.FALSE);
                Suppressor.exitBypass(prev);
            }
        } catch (Throwable t) {
            SilentWatch.note("CausalMirror.onHurt", t);
        }
    }

    public static String line() {
        return "反向因果·已装 " + ARMED_COUNT.get() + "｜已转移 " + TRANSFERRED.get();
    }
}
