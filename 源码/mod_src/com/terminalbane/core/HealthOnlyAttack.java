package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR85s · 2026-10-23】左键攻击方式之一：**只改血**（{@link BaneConfig.LeftClickMode#HEALTH_ONLY}）。
 *
 * <p><b>为什么要这个模式</b>：面对「血量被藏在别处 / 死亡链被架空」的对手（本轮测试靶
 * healthtestentity 的 Tier1~4 就是这样：getHealth/isAlive/isDeadOrDying 全被 mixin 接管，
 * hurt 每次最多扣 10 且每 10 tick 只能挨一下、最低 1 点），全链处决会把「拆甲 / 破壁 / 写血 / die / 除名」
 * 一次性全打出去——**打死了也说不清是哪一步起的作用**。只改血把变量收到一个：
 * 只写血量，然后看 getHealth 读不回 0，就知道「血压根没写进去」；读回 0 却不死，
 * 就知道「血写进去了、死亡链被架空」。
 *
 * <p><b>纪律</b>：
 * <ul>
 *   <li>只做血量写入（{@code setHealth} + {@link HealthFieldProbe} 行为指纹字段写）；
 *       不 {@code die()}、不除名、不拆甲、不触发掉落/死亡事件；</li>
 *   <li>写自己人/对手都要过 {@link Suppressor#enterBypass()}（否则被自家血量闸门取消）；</li>
 *   <li>未就绪（{@link ReadyGate#lethalOk()} 假）时不写——与全链处决同口径；</li>
 *   <li>异常一律吞掉并计数，绝不把异常抛回 tick 路径。</li>
 * </ul>
 */
public final class HealthOnlyAttack {

    /** 只改血命中次数（自证）。 */
    private static final AtomicLong HITS = new AtomicLong();
    /** 只改血判定为「已死」的次数。 */
    private static final AtomicLong DEAD = new AtomicLong();
    private static volatile String last = "无";

    private HealthOnlyAttack() {
    }

    /**
     * 对目标执行一次「只改血」。
     *
     * @return true = 写完血后读回 ≤ 0 或已进入死亡态（血生效）；false = 血没落下去/不适用
     */
    public static boolean strike(Entity entity, Player player) {
        if (!(entity instanceof LivingEntity living)) {
            return false;
        }
        float before = 0.0F;
        float after = 0.0F;
        int fields = 0;
        byte[] prev = Suppressor.enterBypass();
        try {
            if (!ReadyGate.lethalOk()) {
                GuardEvents.reportThrottled("healthOnlyNotReady",
                        "[只改血] 游戏尚未就绪 ⇒ 本次不写血（与全链处决同口径）");
                return false;
            }
            before = living.getHealth();
            try {
                living.setHealth(0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.setHealth", t);
            }
            // 行为指纹：不点名任何对手，试探哪个字段/同步项真的驱动 getHealth，然后把它写成 0
            try {
                fields = HealthFieldProbe.writeHealth(living, 0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.probe", t);
            }
            after = living.getHealth();
            boolean dead = after <= 0.0F || living.isDeadOrDying() || living.isRemoved();
            HITS.incrementAndGet();
            if (dead) {
                DEAD.incrementAndGet();
            }
            last = typeName(living) + " 血 " + trim(before) + "→" + trim(after)
                    + "（字段写 " + fields + "）" + (dead ? "｜已死" : "｜仍活");
            GuardEvents.reportThrottled("healthOnlyHit", "[只改血] " + last);
            return dead;
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.strike", t);
            return false;
        } finally {
            Suppressor.exitBypass(prev);
        }
    }

    public static String line() {
        return "只改血=中" + HITS.get() + "/死" + DEAD.get() + "（最近：" + last + "）";
    }

    private static String typeName(LivingEntity e) {
        try {
            return String.valueOf(e.getType().toShortString());
        } catch (Throwable ignored) {
            return "?";
        }
    }

    private static String trim(float v) {
        try {
            return String.format(java.util.Locale.ROOT, "%.1f", Float.valueOf(v));
        } catch (Throwable ignored) {
            return String.valueOf(v);
        }
    }
}
