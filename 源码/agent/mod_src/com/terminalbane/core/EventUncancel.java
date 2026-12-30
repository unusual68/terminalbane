package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.eventbus.api.Event;

/**
 * 【修690 D5】**事件反取消**：关键生存事件被第三方取消、而目标是我方受保护对象时，把取消复位。
 *
 * <p>为什么需要它：Forge 默认**不把已取消的事件**投给 {@code receiveCanceled=false} 的监听器。
 * 对手在 {@code HIGHEST} 且注册比我们早时先 {@code setCanceled(true)}，我们的
 * {@code BaneGuard.onHurt/onDeath} 根本收不到 —— 日志上表现为"防线在，但没动手"。
 *
 * <p>边界（严格）：
 * <ul>
 *   <li>只对**我方受保护对象**（{@link HolderWard#structuralActive} / 假玩家 / 傀儡）生效；
 *   <li>{@code safeMode/labMode}、{@link KillFinish#isEchoing()} 一律不碰；
 *   <li>只复位，不写血、不移除、不改事件金额；
 *   <li>真死要认：保护窗口外（{@code PlayerLifecycleCoordinator.allowDeathProgress}）不复位。
 * </ul>
 *
 * <p>开关：{@link BaneConfig#eventUncancelGuard}（默认 true）；计数进 {@link #line()}。
 */
public final class EventUncancel {

    /** 成功复位次数。 */
    public static final AtomicLong RESTORED = new AtomicLong();
    /** 看到"被取消且目标受保护"的次数（含复位失败/安全模式跳过）。 */
    public static final AtomicLong SEEN = new AtomicLong();

    private EventUncancel() {
    }

    /**
     * 若事件已被取消、目标是受保护对象，则复位。
     *
     * @return true = 本次真的复位了；false = 不该碰/不是受保护目标/未取消
     */
    public static boolean restore(Event event, Entity target, String where) {
        try {
            if (event == null || !event.isCanceled()) {
                return false;
            }
            if (!DefenseSeal.eventUncancelGuard() || DefenseSeal.safeMode() || DefenseSeal.labMode()) {
                return false;
            }
            if (KillFinish.isEchoing()) {
                return false;
            }
            if (!protectedTarget(target)) {
                return false;
            }
            SEEN.incrementAndGet();
            event.setCanceled(false);
            RESTORED.incrementAndGet();
            GuardEvents.reportThrottled("eventUncancel:" + where + ":" + target.getUUID(),
                    "事件反取消：受保护目标的事件被第三方取消 ⇒ 已复位（" + where + "）");
            return true;
        } catch (Throwable t) {
            SilentWatch.note("EventUncancel.restore", t);
            return false;
        }
    }

    /** 只认我方受保护对象；普通实体/真玩家之外一律不动。 */
    public static boolean protectedTarget(Entity target) {
        try {
            if (target == null) {
                return false;
            }
            if (target instanceof Player) {
                return HolderWard.structuralActive(target);
            }
            return target instanceof LivingEntity
                    && (HolderWard.companion(target) || HolderWard.puppetLock(target));
        } catch (Throwable t) {
            SilentWatch.note("EventUncancel.protectedTarget", t);
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "事件反取消=" + RESTORED.get() + "/见" + SEEN.get();
    }

    /** 测试隔离用。 */
    public static void reset() {
        RESTORED.set(0L);
        SEEN.set(0L);
    }
}
