package com.terminalbane.core;

import net.minecraftforge.event.CommandEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR88d · K5】**事件取消镜像**：只读观测“谁在关键事件上把事件取消了”。
 *
 * <p>为什么需要它：{@link BusGuard} 已经能发现“事件总线被替换 / 我方监听器被摘”，
 * 但对手更常见的手法是**不换总线，只在 HIGHEST 把自己的监听器插进来并 {@code setCanceled(true)}**。
 * 我们的 HIGHEST 监听器如果排在它后面，就会看到“事件已经被取消”，但不知道是谁、在哪个事件层取消的。
 *
 * <p>做法：在关键事件上挂一个 {@code priority=LOWEST, receiveCanceled=true} 的**纯观察**监听器。
 * 它不取消、不改事件，只在 {@code isCanceled()} 为真时记一条（事件类 + 出现次数）。
 * 这不是“抓到取消者”（Forge 事件不暴露 setCanceled 的调用者），但能把“哪类事件被掐、掐得多频繁”
 * 从推测变成日志证据；配合 {@link BusGuard} 的替换/摘线记录可以区分“换总线”与“单事件取消”。
 *
 * <p>纪律：只读、不取消、不改事件；每个事件类首次出现 + 每 30 秒最多一条；开关
 * {@code eventCancelAudit}（默认开）。
 */
public final class EventCancelAudit {

    private static final AtomicLong TOTAL = new AtomicLong();
    private static final Map<String, AtomicLong> BY_EVENT = new ConcurrentHashMap<String, AtomicLong>();
    private static final Map<String, Long> LAST_REPORT = new ConcurrentHashMap<String, Long>();

    private EventCancelAudit() {
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onAttackEntity(AttackEntityEvent event) {
        EventArbitration.observe(EventArbitration.Surface.ATTACK_ENTITY,
                EventArbitrationEligibility.attack(event));
        audit(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onLivingAttack(LivingAttackEvent event) {
        audit(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onLivingHurt(LivingHurtEvent event) {
        EventArbitration.observe(EventArbitration.Surface.LIVING_HURT,
                EventArbitrationEligibility.hurt(event));
        audit(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onLivingDamage(LivingDamageEvent event) {
        audit(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onLivingDeath(LivingDeathEvent event) {
        audit(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onPlayerInteract(PlayerInteractEvent event) {
        audit(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        audit(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        // 【修703】只读归因：我方实体的 EntityJoinLevelEvent 被取消时，把“实体 + 第一个真实调用者帧”留在内存环里。
        //   22:50:53 局实证：addFreshEntity 失败与一条 EntityJoinLevelEvent 取消同一秒出现，
        //   但旧日志只有“事件类 + 次数”，无法回答“是谁取消的、取消的是谁”。
        try {
            if (event != null && event.isCanceled() && event.getEntity() != null) {
                String cn = event.getEntity().getClass().getName();
                if (cn.startsWith("com.terminalbane.")) {
                    String caller = Exterminate.firstRealFrame();
                    ActionLedger.noteJoinCancel("实体=" + cn + " id=" + event.getEntity().getId() + " 调用者=" + caller);
                    GuardEvents.reportThrottled("joinCancel:" + cn,
                            "[修703 事件归因] 我方实体 " + cn + " 的 EntityJoinLevelEvent 被取消｜第三方调用者=" + caller);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：归因失败不影响只读镜像 */
        }
        audit(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onCommand(CommandEvent event) {
        audit(event);
    }

    /** 统一记录：只在事件真的被取消时计数/留痕。 */
    private static void audit(Event event) {
        try {
            if (!BaneConfig.eventCancelAudit || event == null || !event.isCanceled()) {
                return;
            }
            String key = event.getClass().getName();
            TOTAL.incrementAndGet();
            AtomicLong n = BY_EVENT.get(key);
            if (n == null) {
                BY_EVENT.putIfAbsent(key, new AtomicLong());
                n = BY_EVENT.get(key);
            }
            long count = n == null ? 0L : n.incrementAndGet();
            long now = TrustedClock.monoMillis();
            Long last = LAST_REPORT.get(key);
            if (last == null || now - last.longValue() > 30_000L) {
                LAST_REPORT.put(key, Long.valueOf(now));
                String msg = "[CR88d 事件取消] " + event.getClass().getSimpleName()
                        + " 被取消（该类累计 " + count + " 次）";
                GuardEvents.reportThrottled("eventCancel:" + key, msg);
                ActionLedger.record("eventCancel", msg);
            }
        } catch (Throwable t) {
            SilentWatch.note("EventCancelAudit.audit", t);
        }
    }

    /** 自证行片段：总取消次数 / 事件类数 / 最多的一类。 */
    public static String line() {
        String top = "无";
        long best = 0L;
        try {
            for (Map.Entry<String, AtomicLong> en : BY_EVENT.entrySet()) {
                long v = en.getValue() == null ? 0L : en.getValue().get();
                if (v > best) {
                    best = v;
                    top = en.getKey().substring(en.getKey().lastIndexOf('.') + 1) + "×" + v;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：自证行统计失败不影响主功能 */
        }
        return "事件取消=" + TOTAL.get() + "/类" + BY_EVENT.size() + "/top" + top;
    }

    /** 清空统计（测试隔离用）。 */
    public static void reset() {
        TOTAL.set(0L);
        BY_EVENT.clear();
        LAST_REPORT.clear();
    }
}
