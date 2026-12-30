package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1086】**语义摘除**：让"假死"目标在自己的判定里也是死的。
 *
 * <h2>问题（12-03 局实测）</h2>
 * 日志里反复出现
 * <pre>
 * [击杀回访] ThirdParty ⇒ 假死→补摘成功（removed=false 在表=…）
 * [击杀回访] 某技能实体 ⇒ 假死→补摘成功（removed=false 在表=…）
 * </pre>
 * 含义：我们把它从实体表里摘掉了，但它的 {@code removed} 字段是 false —— 对手的复活/重建
 * 逻辑读到"我还活着"，于是下一 tick 又把自己加回世界。一局 93 次复活，大半是这么来的。
 *
 * <p>反过来，只写 {@code removalReason}（字段级）也不行：对手覆写 {@code isRemoved()} 后
 * 读到 false。真正能让对手"自己认为自己死了"的是 {@link LivingEntity} 的
 * {@code dead} 字段（{@code isDeadOrDying()} 的组成部分）与 {@code deathTime}。
 *
 * <h2>边界（**只在假死现场调用**）</h2>
 * <ul>
 *   <li>本类<b>不</b>在活目标上调用：{@code dead=true} 会让 {@code hurt()} 早退（反而无敌）；</li>
 *   <li>调用点只有 {@link KillService} 的"remove 后仍在表"分支——此时目标已在移除路径上；</li>
 *   <li>不碰血量（掉落链挂在 {@code die()} 上，写血会触发战利品）；</li>
 *   <li>字段名按 1.20.1 的 MCP/SRG 双候选查找，找不到就静默放弃（绝不猜类型）。</li>
 * </ul>
 */
public final class SemanticKill {

    private static final AtomicLong MARKED = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();
    /** 【修1090】终态回放成功次数（与"假死标记"分开计数，便于区分击杀通道）。 */
    private static final AtomicLong TERMINAL = new AtomicLong();

    /** 【修1089】已发过移除通知的实体（弱引用，避免每 tick 复核都发包）。 */
    private static final java.util.Map<Entity, Boolean> NOTIFIED =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Entity, Boolean>());

    /** 反射缓存：{@code dead} 与 {@code deathTime} 字段（null = 已确认不存在）。 */
    private static volatile Field DEAD_FIELD;
    private static volatile Field DEATH_TIME_FIELD;
    /** 【修1090】终态回放补齐：受击计时/无敌帧，避免"死了还在闪红/免疫"。 */
    private static volatile Field HURT_TIME_FIELD;
    private static volatile Field INVULN_FIELD;
    private static volatile boolean resolved = false;

    private SemanticKill() {
    }

    /**
     * 给"假死"目标打上语义死亡标记。幂等、异常全吞。
     *
     * @return true = 至少写成功一个字段（对手的活体判定会读到 dead）
     */
    public static boolean markDead(Entity entity) {
        try {
            if (!(entity instanceof LivingEntity le) || le.level() == null || le.level().isClientSide()) {
                return false;
            }
            // 【修1089】只对"已在移除路径上"的目标动手：活目标写 dead=true 会让 hurt() 早退
            //   （反而无敌）。判据：已移除 / 已死 / 血量非有限（对手 override 成 Infinity 的，
            //   实际多半已在死亡流程里）。ExecutionQueue 的失败兜底也会调到这里，必须挡住活目标。
            float hp = le.getHealth();
            if (!le.isRemoved() && !le.isDeadOrDying() && Float.isFinite(hp) && hp > 0.0F) {
                return false;
            }
            resolve();
            boolean any = false;
            if (DEAD_FIELD != null) {
                any |= set(DEAD_FIELD, le, Boolean.TRUE);
            }
            if (DEATH_TIME_FIELD != null) {
                any |= set(DEATH_TIME_FIELD, le, Integer.valueOf(0));
            }
            if (any) {
                notifyRemoval(le);
                long n = MARKED.incrementAndGet();
                if (n <= 30L || n % 100L == 0L) {
                    GuardEvents.report("[修1086 语义摘除] 已标记 " + le.getClass().getSimpleName()
                            + " id=" + le.getId() + " 为 dead（对手复活逻辑应短路；累计 " + n + "）");
                }
            } else {
                FAILED.incrementAndGet();
            }
            return any;
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.note("SemanticKill.mark", t);
            return false;
        }
    }

    /**
     * 【修1090】**终态回放**：把目标整组写成"已经死透"的状态。
     *
     * <p>与 {@link #markDead} 的区别：markDead 只服务"已在移除路径上"的假死目标（不碰血、不碰
     * hurtTime）；本方法给 {@link TerminalReplay} 用——血量**已经由调用方写成 0 并验证过**，
     * 这里补齐 {@code dead/deathTime/hurtTime/invulnerableTime}，让目标自己的
     * {@code isDeadOrDying}/复活判定/受击动画同时短路。</p>
     *
     * <p><b>调用前提</b>：血量必须已 ≤0。血没写动时绝不能只置 {@code dead=true}
     * （{@code hurt()} 会早退 ⇒ 反而无敌），{@link TerminalReplay#kill} 已做这道闸。</p>
     */
    public static boolean applyTerminal(LivingEntity le) {
        try {
            if (le == null || le.level() == null || le.level().isClientSide()) {
                return false;
            }
            resolve();
            boolean any = false;
            if (DEAD_FIELD != null) {
                any |= set(DEAD_FIELD, le, Boolean.TRUE);
            }
            if (DEATH_TIME_FIELD != null) {
                // 20 = 原版死亡动画走完；比 0 更"像死透"，避免客户端还在画倒地过程。
                any |= set(DEATH_TIME_FIELD, le, Integer.valueOf(20));
            }
            if (HURT_TIME_FIELD != null) {
                any |= set(HURT_TIME_FIELD, le, Integer.valueOf(0));
            }
            if (INVULN_FIELD != null) {
                any |= set(INVULN_FIELD, le, Integer.valueOf(0));
            }
            if (any) {
                notifyRemoval(le);
                TERMINAL.incrementAndGet();
            } else {
                FAILED.incrementAndGet();
            }
            return any;
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.note("SemanticKill.terminal", t);
            return false;
        }
    }

    /** 首次标记：发移除包 + discard（弱引用去重，幂等调用不会每 tick 发包）。 */
    private static void notifyRemoval(LivingEntity le) {
        if (NOTIFIED.put(le, Boolean.TRUE) != null) {
            return;
        }
        try {
            RemovalPacket.broadcast(le.level(), le);
        } catch (Throwable ignored) {
            /* 允许：发不出去不影响标记 */
        }
        try {
            le.discard();
        } catch (Throwable ignored) {
            /* 允许：discard 被对手覆写时只留标记 */
        }
    }

    /** {@link LivingEntity#isDeadOrDying()} 的语义判据（不写任何东西，供调用方决策）。 */
    public static boolean readsDead(LivingEntity le) {
        try {
            resolve();
            if (DEAD_FIELD == null) {
                return false;
            }
            return DEAD_FIELD.getBoolean(le);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void resolve() {
        if (resolved) {
            return;
        }
        synchronized (SemanticKill.class) {
            if (resolved) {
                return;
            }
            try {
                Field dead = findField(LivingEntity.class, boolean.class, "dead", "f_20890_", "isDead");
                // 【修1090】deathTime 的 SRG 是 f_20919_（f_20922_ 是 attackStrengthTicker！
                //   旧实现把攻击强度写成 0，deathTime 从未被置位 ⇒ 语义摘除只成功了一半）。
                Field deathTime = findField(LivingEntity.class, int.class, "deathTime", "f_20919_");
                Field hurtTime = findField(LivingEntity.class, int.class, "hurtTime", "f_20916_");
                Field invuln = findField(net.minecraft.world.entity.Entity.class, int.class,
                        "invulnerableTime", "f_19802_");
                DEAD_FIELD = dead;
                DEATH_TIME_FIELD = deathTime;
                HURT_TIME_FIELD = hurtTime;
                INVULN_FIELD = invuln;
            } catch (Throwable t) {
                SilentWatch.note("SemanticKill.resolve", t);
            } finally {
                resolved = true;
            }
        }
    }

    private static Field findField(Class<?> type, Class<?> fieldType, String... names) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() != fieldType) {
                    continue;
                }
                String n = f.getName();
                for (String candidate : names) {
                    if (n.equals(candidate)) {
                        try {
                            f.setAccessible(true);
                            return f;
                        } catch (Throwable ignored) {
                            /* 允许：找不到就换下一个候选 */
                        }
                    }
                }
            }
        }
        return null;
    }

    private static boolean set(Field f, Object target, Object value) {
        try {
            f.set(target, value);
            return true;
        } catch (Throwable t) {
            try {
                // 反射被对手封掉时走 Unsafe 硬写（工程既有能力；按字段名查找）
                return DarkWrite.setField(target, f.getName(), value);
            } catch (Throwable t2) {
                return false;
            }
        }
    }

    public static String summary() {
        return "语义死亡标记=" + MARKED.get()
                + (TERMINAL.get() > 0L ? "｜终态回放=" + TERMINAL.get() : "")
                + (FAILED.get() > 0L ? "｜失败=" + FAILED.get() : "");
    }

    /** 【修1090】终态回放计数（桥/统计用）。 */
    public static long terminal() {
        return TERMINAL.get();
    }

    public static long marked() {
        return MARKED.get();
    }
}
