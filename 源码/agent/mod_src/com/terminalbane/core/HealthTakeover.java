package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR85x3 · 2026-10-24】**血量读写接管**（单一真值源）。
 *
 * <p>思路来自评审：把「读血量 / 写血量」两个入口都接到同一张表上——读只取表、写只进表，
 * 目标自己的心跳/自愈/NBT 载入写回来的值不再能覆盖我们的值。
 *
 * <p>但评审方案里有几处与 1.20.1 事实不符，这里按修正后的口径实现：
 * <ol>
 *   <li>**默认值不是写死 200**：用实体自己的 {@code getMaxHealth()}（不同 mod 不一样）；</li>
 *   <li>**写路径「帮我们维持」不成立**：它的 tick 写的是 {@code max(1, 当前值)}，表里 0 会被写成 1
 *       ⇒ 真正让 deathTime 走满的仍是 {@link HealthOnlyAttack} 的「tick 末 ε / baseTick 前 0」两段式；</li>
 *   <li>**isAlive 不能不管**：原版 {@code isAlive = health > 0}，血=0 会让很多 mod 的 tick 整段早退
 *       ⇒ 所以本类只接管「血量值」，判活仍交给对方（与评审第 8 步的结论相反，但与本工程实测一致）；</li>
 *   <li>**只在服务端接管**：客户端一律放行（否则出现过的“残影/打空气”会重现）；</li>
 *   <li>**默认关**：{@code healthTakeover} 开关，形状不符/未登记实体一律 fail-open（返回原值）。</li>
 * </ol>
 *
 * <p>作用于实体 API 边界（{@code LivingEntity.getHealth/setHealth/heal}），
 * 不做“改调用点/改实体类”那种侵入式字节改写 —— 那既不通用，也更容易被对方完整性自检抓到。
 */
public final class HealthTakeover {

    /** 接管中的实体：UUID → 值（服务端唯一真值）。 */
    private static final com.terminalbane.core.CanonicalMap<Float> TABLE = new com.terminalbane.core.CanonicalMap<Float>();
    /** 【CR87g】pin-only：钉血目标集合。命中后 getHealth 恒 0、setHealth 回填被拒。 */
    private static final java.util.Set<UUID> PINNED =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<UUID, Boolean>());
    /**
     * 【修855】**按对象引用**的钉住表（抗"改 UUID 绕过"）。
     *
     * <p>原来 {@link #pinned} 只查 {@code PINNED.contains(e.getUUID())} ⇒ 对手只要调
     * {@code Entity.setUUID(新值)} 就能让钉血判据失效。这里同时用 {@link IdentityHashMap}
     * 记住**对象本身**，两路命中任意一路即视为钉住。
     */
    private static final java.util.Map<LivingEntity, Boolean> PINNED_OBJ =
            // 【修1089】IdentityHashMap → WeakHashMap：Entity 未 override equals/hashCode，
            //   两者判等语义等价；但 WeakHashMap 的 key 是弱引用，对手高频重建实体时
            //   旧对象能被 GC 回收，不再依赖 5 秒一次的 removeIf 清理。
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<LivingEntity, Boolean>());
    /** 【CR87g】pin-only 的廉价热路径开关（避免每次 getHealth 都查 BaneConfig / 集合）。 */
    private static volatile boolean PIN_ARMED;
    /** 累计接管读/写次数（自证）。 */
    private static final AtomicLong READS = new AtomicLong();
    private static final AtomicLong WRITES = new AtomicLong();
    /** 上限（防表无限增长）。 */
    private static final int MAX = 64;

    private HealthTakeover() {
    }

    /** 全局开关（原有语义）。 */
    public static boolean enabled() {
        return BaneConfig.healthTakeover;
    }

    /**
     * 【CR87g】热路径短路：全局接管开着，或至少有一个钉血目标。
     * <p>注意：mixin 的五个 handler 都用这个，而不是 {@link #enabled()}——
     * 否则 `healthTakeover=false` 时 pin-only 永远进不去。
     */
    public static boolean armed() {
        return BaneConfig.healthTakeover || PIN_ARMED;
    }

    /**
     * 【CR87g】pin-only 接管：只给“改血”的目标用。
     * <p>表值直接 0；同时进 {@link #PINNED}，使 {@link #write} 拒绝目标自己
     * 在 `m_8119_` 里的 `setHealth(1)` 回填。
     */
    public static void beginPin(LivingEntity e) {
        try {
            // 【2026-12-14 自伤放行】死亡物品全档位生效：自伤窗口内即使攻击档关闭也允许起接管钉。
            boolean selfKill = e != null && SelfKillPass.active(e);
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.HealthTakeover")
                    || (!ModeSession.allowed(ModeSession.Scope.ATTACK) && !selfKill)
                    || e == null || e.level() == null || e.level().isClientSide()) {
                return;
            }
            // 【CR88f · M-2】超过上限只逐出最老/任意若干条，不再整表清空（旧版会把仍在世目标全部解除 pin）。
            while (TABLE.size() > MAX) {
                java.util.Iterator<UUID> it = TABLE.keySet().iterator();
                if (!it.hasNext()) {
                    break;
                }
                UUID old = it.next();
                it.remove();
                PINNED.remove(old);
                evictLock(old);
            }
            UUID id = e.getUUID();
            if (id == null) {
                return;
            }
            TABLE.put(id, Float.valueOf(0.0F));
            PINNED.add(id);
            PINNED_OBJ.put(e, Boolean.TRUE);   // 【修855】对象引用也登记（抗改 UUID）
            // 【20261224】读口径锁定：agent getter 入口闸 + HookBridge 读桥据此直接返回 0/false/true。
            HealthLockTable.lock(e, HealthLockTable.SOURCE_TAKEOVER);
            PIN_ARMED = true;
        } catch (Throwable ignored) {
            /* 允许：pin 接管失败就当没接管 */
        }
    }

    /** 开始接管一个实体（值取它当前血量）。 */
    public static void begin(LivingEntity e) {
        try {
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.HealthTakeover")
                    || e == null || !enabled() || e.level() == null || e.level().isClientSide()) {
                return;
            }
            // 【CR88h · M-2 补】与 beginPin 同口径：超上限逐条逐出，**不整表清空**。
            // 整表清空会把仍在世/仍 pinned 的目标一起丢掉 ⇒ TABLE 与 PINNED 不一致、
            // PIN_ARMED 永真（armed() 一直为真，语义层继续按"已接管"汇报）。
            while (TABLE.size() > MAX) {
                java.util.Iterator<UUID> it = TABLE.keySet().iterator();
                if (!it.hasNext()) {
                    break;
                }
                UUID old = it.next();
                it.remove();
                PINNED.remove(old);
                evictLock(old);
            }
            TABLE.put(e.getUUID(), Float.valueOf(clamp(e, e.getHealth())));
        } catch (Throwable ignored) {
            /* 允许：接管失败就当没接管 */
        }
    }

    /** 停止接管（实体被移除/换维度）。 */
    public static void end(Entity e) {
        // 【修855】按对象直接摘（最快路径）
        try {
            if (e instanceof LivingEntity le) {
                PINNED_OBJ.remove(le);
                HealthLockTable.unlock(le, HealthLockTable.SOURCE_TAKEOVER);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            if (e != null) {
                end(e.getUUID());
            }
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响主流程 */
        }
    }

    /** 停止接管（按 UUID；实体已消失时用）。 */
    public static void end(UUID id) {
        try {
            if (id != null) {
                TABLE.remove(id);
                PINNED.remove(id);
                // 【修855】对象引用表同步清理（否则 IdentityHashMap 会一直持有已结束的目标）
                try {
                    java.util.Iterator<LivingEntity> it = PINNED_OBJ.keySet().iterator();
                    while (it.hasNext()) {
                        LivingEntity k = it.next();
                        if (k == null || k.isRemoved() || id.equals(k.getUUID())) {
                            HealthLockTable.unlock(k, HealthLockTable.SOURCE_TAKEOVER);
                            it.remove();
                        }
                    }
                } catch (Throwable ignored855) {
                    /* 允许：清理失败最多多留一条弱引用 */
                }
                if (PINNED.isEmpty() && TABLE.isEmpty() && PINNED_OBJ.isEmpty()) {
                    PIN_ARMED = false;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响主流程 */
        }
    }

    public static boolean active(LivingEntity e) {
        try {
            if (e == null) {
                return false;
            }
            UUID id = e.getUUID();
            if (id == null) {
                return false;
            }
            // 【修855】两路判钉：对象引用优先（抗改 UUID）
            boolean pinnedById = PINNED.contains(id);
            boolean pinnedByObj = PINNED_OBJ.containsKey(e);
            boolean pinned = pinnedById || pinnedByObj;
            return (pinned || enabled()) && (TABLE.containsKey(id) || pinnedByObj);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 是否 pin-only 接管（供诊断/日志用）。 */
    public static boolean pinned(LivingEntity e) {
        try {
            if (e == null) {
                return false;
            }
            // 【修855】先查对象引用（抗改 UUID），再查 UUID
            if (PINNED_OBJ.containsKey(e)) {
                return true;
            }
            return PINNED.contains(e.getUUID());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【20261224】是否属于"按 0 血钉住"的读锁目标（供 HookBridge 读桥 / agent getter 闸 / 右键事件拦截查询）。
     * 只看钉住登记，不调 getHealth、不写字段、不抛。
     */
    /** 逐出旧 pin 时同步摘掉它的读锁与对象引用，防旧目标被 stale-lock。 */
    private static void evictLock(UUID old) {
        if (old == null) {
            return;
        }
        try {
            java.util.Iterator<LivingEntity> it = PINNED_OBJ.keySet().iterator();
            while (it.hasNext()) {
                LivingEntity k = it.next();
                if (k != null && old.equals(k.getUUID())) {
                    HealthLockTable.unlock(k, HealthLockTable.SOURCE_TAKEOVER);
                    it.remove();
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 是否处于 pin-only 武装态（给读锁桥做无锁快速短路）。 */
    public static boolean pinArmed() {
        return PIN_ARMED;
    }

    public static boolean zeroPinned(Object e) {
        if (e == null) {
            return false;
        }
        try {
            if (e instanceof LivingEntity le) {
                if (PINNED_OBJ.containsKey(le)) {
                    return true;
                }
                UUID id = le.getUUID();
                if (id != null && PINNED.contains(id)) {
                    // 同时有 0 值或对象登记才认；纯 PINNED 与 TABLE 一致，值本来就固定 0。
                    Float v = TABLE.get(id);
                    return v != null && v.floatValue() <= 0.0F;
                }
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 读接管：返回 null = 不接管（调用方走原逻辑）。 */
    public static Float read(LivingEntity e) {
        try {
            if (!active(e)) {
                return null;
            }
            // 【CR88m】入口探针只在“真接管”时打点：以前每个 getHealth 都先探针，
            //   单局 541,100 次（大多 inactive），仅计数/采样就吃掉热路径预算。
            EntryProbe.enter("HealthTakeover.read");
            Float v = TABLE.get(e.getUUID());
            if (v == null) {
                return null;
            }
            READS.incrementAndGet();
            return v;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 写接管：true = 已接住（调用方取消原写入）。 */
    public static boolean write(LivingEntity e, float value) {
        try {
            if (!active(e) || !Float.isFinite(value) || e.level() == null || e.level().isClientSide()) {
                return false;
            }
            EntryProbe.enter("HealthTakeover.write");
            UUID id = e.getUUID();
            // 【CR87g】pin-only：目标自己的 m_8119_ 会调 super.setHealth(1) 回填；
            //   这里必须“接住但拒绝改值”，否则 isDeadOrDying 又变 false、deathTime 停表。
            if (PINNED.contains(id)) {
                WRITES.incrementAndGet();
                return true;
            }
            TABLE.put(id, Float.valueOf(clamp(e, value)));
            WRITES.incrementAndGet();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 直接设定（供钉血两段式使用；不受 write 的客户端限制影响，但调用方保证服务端）。 */
    public static void set(Entity e, float value) {
        try {
            // 【2026-12-14 自伤放行】自伤窗口内即使攻击档关闭也允许写接管表。
            boolean selfKill = e != null && SelfKillPass.active(e);
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.HealthTakeover")
                    || (!ModeSession.allowed(ModeSession.Scope.ATTACK) && !selfKill)
                    || e == null || !armed() || e.level() == null || e.level().isClientSide()) {
                return;
            }
            if (TABLE.containsKey(e.getUUID()) && e instanceof LivingEntity le) {
                // pin-only 目标：set() 是“我们自己的写”，允许改表（通常是 0）；write() 才是拒绝目标回填。
                TABLE.put(e.getUUID(), Float.valueOf(clamp(le, value)));
            }
        } catch (Throwable ignored) {
            /* 允许：设定失败不影响其它写血路径 */
        }
    }

    private static float clamp(LivingEntity e, float v) {
        float max = 20.0F;
        try {
            float m = e.getMaxHealth();
            if (Float.isFinite(m) && m > 0.0F) {
                max = m;
            }
        } catch (Throwable ignored) {
            /* 允许：取不到上限就用 20 */
        }
        if (v < 0.0F) {
            return 0.0F;
        }
        return v > max ? max : v;
    }

    public static String line() {
        return "血接管=表" + TABLE.size() + "/钉" + PINNED.size() + "/读" + READS.get() + "/写" + WRITES.get();
    }
}
