package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EI · 修599】攻击端 · **拆甲窗口**（“两段式”的第一段：先让目标可受伤，再由压制/语义击杀判死）。
 *
 * <p>背景：不少对手自带“读取层护体”——{@code isInvulnerableTo()} 恒 true（全免疫）或
 * {@code isDeadOrDying()} 恒 true（原版 {@code hurt} 见它 true 会直接 return false ⇒ 打不中）——
 * 这时我们后面的写血 / die / 摘容器阶梯根本落不了地（God 那种就是活例子）。
 *
 * <p>本类维护一个**按 UUID 的短暂窗口**（处决链开窗，默认 6~8 秒，自动过期）：
 * <ul>
 *   <li>{@code TargetArmorBreakMixin} 在 {@code Entity.isInvulnerableTo} 上读到窗口内目标 ⇒ 一律 false；</li>
 *   <li>{@code LivingSemanticsMixin} 在 {@code LivingEntity.isDeadOrDying} 上读到窗口内目标 ⇒ 一律 false。</li>
 * </ul>
 * 于是“我们的刀”能真正落到它身上；打死之后再进既有的压制 / 语义击杀（第二段）。
 *
 * <p>纪律：只看“我们正在打它”这一客观事实（处决链开窗），**不认名字、不认 mod**；窗口自动过期；
 * 真玩家永不开窗（{@code BaneCore.execute} 已在更前面拒绝）。开关：{@code armorBreak}。
 */
public final class ArmorBreak {

    /** 窗口：UUID → [到期时刻 ms]。 */
    private static final Map<UUID, long[]> OPEN = new ConcurrentHashMap<UUID, long[]>();
    /** 开窗次数（自证）。 */
    public static final AtomicLong OPENED = new AtomicLong();
    /** 窗口内被读到的次数（自证）。 */
    public static final AtomicLong READS = new AtomicLong();

    private ArmorBreak() {
    }

    /** 玩家生命周期切换时不得继承拆甲窗口。 */
    public static void forget(UUID id) {
        if (id != null) OPEN.remove(id);
    }

    /** 开（或续）一个拆甲窗口。 */
    public static void open(Entity e, long ms) {
        try {
            if (e == null || !BaneConfig.armorBreak) {
                return;
            }
            // 【修608 · 借刀面】开窗=攻击性操作：只认本域调用
            //   （防第三方给剑御傀儡/我们开窗 ⇒ 破其 isInvulnerableTo 免疫）
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.ArmorBreak")) {
                CallerGuard.report("ArmorBreak.open", e.getClass().getSimpleName());
                return;
            }
            long until = TrustedClock.monoMillis() + Math.max(500L, ms);
            long[] rec = OPEN.get(e.getUUID());
            if (rec == null) {
                OPEN.put(e.getUUID(), new long[]{until});
                OPENED.incrementAndGet();
            } else {
                rec[0] = until;
            }
            if (OPEN.size() > 512) {
                prune();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 目标是否处在“拆甲窗口”内。 */
    public static boolean active(Entity e) {
        try {
            if (e == null || !BaneConfig.armorBreak) {
                return false;
            }
            long[] rec = OPEN.get(e.getUUID());
            if (rec == null) {
                return false;
            }
            if (rec[0] < TrustedClock.monoMillis()) {
                OPEN.remove(e.getUUID());
                return false;
            }
            READS.incrementAndGet();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void prune() {
        try {
            long now = TrustedClock.monoMillis();
            OPEN.entrySet().removeIf(en -> en.getValue()[0] < now);
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "拆甲=开" + OPENED.get() + "/读" + READS.get();
    }
}
