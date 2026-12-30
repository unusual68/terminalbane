package com.terminalbane.core;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261224 · 改血读锁表】服务端目标被我们钉到 0 血时，把"读口径"也钉住。
 *
 * <p>为什么需要：外部实体的 {@code getHealth/isAlive/isDeadOrDying} 常自己覆写，
 * 或把读取层包成常量/假血表；只写字段/同步槽时，原版死亡链和第三方调用点仍会读到旧血。
 * 本表只做"我现在正把这只目标按 0 血钉住"这一件事，供 HookBridge 的读桥与 agent 的 getter 入口闸查询。
 *
 * <p>两路来源用掩码并存（互不吞掉）：
 * <ul>
 *   <li>{@link #SOURCE_SYNC}=SyncHealthPin 判死钉；</li>
 *   <li>{@link #SOURCE_TAKEOVER}=HealthTakeover 钉死接管。</li>
 * </ul>
 * 对象锁用弱引用按身份保存（热路径只查这一张表，不查 UUID）；另维护一张 UUID 锁表，
 * 仅给 {@link #isZeroLockedOrUuid(Object)}（事件拦截/新建同 UUID 实体）使用：目标被重建、
 * 换对象复活时，UUID 仍在锁上也能按 0 血口径处理。
 * 不读血量、不写字段、不抛异常。
 */
public final class HealthLockTable {

    public static final int SOURCE_SYNC = 1;
    public static final int SOURCE_TAKEOVER = 2;
    /** 【20261224】剑命中/右键蓄力直接套上的读锁来源（SwordHealthGate；getter 闸与改调用的剑侧接线）。 */
    public static final int SOURCE_SWORD = 4;
    /** UUID 锁表上限（防长期运行残留；超限整表清空，下一次起钉会重新登记）。 */
    private static final int MAX_UUID_LOCKS = 1024;

    private static final Map<Object, Integer> LOCKS =
            Collections.synchronizedMap(new WeakHashMap<Object, Integer>());
    /** UUID 键的并集来源位；只给事件/重建对象等冷路径查，不参与 getHealth 热路径。 */
    private static final Map<UUID, Integer> UUID_LOCKS = new ConcurrentHashMap<UUID, Integer>();
    private static final Map<Class<?>, Method> UUID_METHODS = new ConcurrentHashMap<Class<?>, Method>();
    private static final Method NO_UUID = null;
    private static final AtomicLong UUID_CACHE_MISS = new AtomicLong();
    private static volatile boolean ARMED = false;

    private static final AtomicLong LOCKED = new AtomicLong();
    private static final AtomicLong UNLOCKED = new AtomicLong();

    private HealthLockTable() {
    }

    /** 给实体的读锁加一个来源位。 */
    public static void lock(Object entity, int source) {
        if (entity == null || source == 0) {
            return;
        }
        try {
            synchronized (LOCKS) {
                Integer cur = LOCKS.get(entity);
                int next = (cur == null ? 0 : cur.intValue()) | source;
                LOCKS.put(entity, Integer.valueOf(next));
                ARMED = true;
            }
            LOCKED.incrementAndGet();
        } catch (Throwable ignored) {
            /* 允许：读锁失败至多退回旧路径 */
        }
        try {
            UUID id = uuidOf(entity);
            if (id != null) {
                if (UUID_LOCKS.size() >= MAX_UUID_LOCKS && !UUID_LOCKS.containsKey(id)) {
                    UUID_LOCKS.clear();
                }
                UUID_LOCKS.merge(id, Integer.valueOf(source), (a, b) -> Integer.valueOf(a.intValue() | b.intValue()));
                ARMED = true;
            }
        } catch (Throwable ignored) {
            /* 允许：UUID 锁只是增强，失败不影响对象身份锁 */
        }
    }

    /** 去掉一个来源位；没有其它来源位后条目移除。 */
    public static void unlock(Object entity, int source) {
        if (entity == null) {
            return;
        }
        boolean any = false;
        try {
            synchronized (LOCKS) {
                Integer cur = LOCKS.get(entity);
                if (cur != null) {
                    int next = cur.intValue() & ~source;
                    if (next == 0) {
                        LOCKS.remove(entity);
                    } else {
                        LOCKS.put(entity, Integer.valueOf(next));
                    }
                }
                for (Integer v : LOCKS.values()) {
                    if (v != null && v.intValue() != 0) {
                        any = true;
                        break;
                    }
                }
            }
            UNLOCKED.incrementAndGet();
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            // UUID 锁是对象锁的派生索引：按当前仍存活的对象锁重算该 UUID 的并集来源位。
            //   （旧实现按 source 逐位扣，容易在“同一对象两路来源”/“同 UUID 多对象”时残留。
            //   这一步只在解锁冷路径跑，对象锁数量很小。）
            UUID id = uuidOf(entity);
            if (id != null) {
                int mask = 0;
                synchronized (LOCKS) {
                    for (Map.Entry<Object, Integer> en : LOCKS.entrySet()) {
                        Object k = en.getKey();
                        Integer v = en.getValue();
                        if (k == null || v == null || v.intValue() == 0) {
                            continue;
                        }
                        UUID ku = uuidOf(k);
                        if (id.equals(ku)) {
                            mask |= v.intValue();
                        }
                    }
                }
                if (mask == 0) {
                    UUID_LOCKS.remove(id);
                } else {
                    UUID_LOCKS.put(id, Integer.valueOf(mask));
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            boolean uuidAny = false;
            for (Integer v : UUID_LOCKS.values()) {
                if (v != null && v.intValue() != 0) {
                    uuidAny = true;
                    break;
                }
            }
            ARMED = any || uuidAny;
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /**
     * 快速判据：该实体当前是否被我们按 0 血读锁（按对象身份；false 时全链路零开销）。
     * 热路径（getHealth 入口闸/读桥）只用这一条，不做 UUID 反射。
     */
    public static boolean isZeroLocked(Object entity) {
        if (!ARMED || entity == null) {
            return false;
        }
        try {
            synchronized (LOCKS) {
                Integer v = LOCKS.get(entity);
                return v != null && v.intValue() != 0;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【20261224】冷路径判据：对象身份锁或 UUID 锁任一命中即 true。
     * 用于事件拦截（新建同 UUID 实体/复活体）等场景；getHealth 热路径不要用。
     */
    public static boolean isZeroLockedOrUuid(Object entity) {
        if (!ARMED || entity == null) {
            return false;
        }
        if (isZeroLocked(entity)) {
            return true;
        }
        try {
            UUID id = uuidOf(entity);
            if (id == null) {
                return false;
            }
            Integer v = UUID_LOCKS.get(id);
            return v != null && v.intValue() != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 对象上取 UUID（只读、缓存 getUUID/m_20148_ 方法；失败返回 null）。 */
    public static UUID uuidOf(Object entity) {
        if (entity == null) {
            return null;
        }
        if (entity instanceof UUID u) {
            return u;
        }
        try {
            Class<?> c = entity.getClass();
            Method m = UUID_METHODS.get(c);
            if (m == null) {
                try {
                    m = c.getMethod("getUUID");
                } catch (Throwable ignored) {
                    try {
                        m = c.getMethod("m_20148_");
                    } catch (Throwable ignored2) {
                        m = null;
                    }
                }
                if (m == null) {
                    UUID_CACHE_MISS.incrementAndGet();
                    return null;
                }
                try {
                    m.setAccessible(true); // 非 public 实体类/隐藏类上的 public getUUID 也能调
                } catch (Throwable ignored) {
                    /* 模块/安全限制下失败就保持原样 */
                }
                UUID_METHODS.put(c, m);
            }
            Object r = m.invoke(entity);
            return r instanceof UUID ? (UUID) r : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 当前对象身份读锁条目数。 */
    public static int size() {
        try {
            synchronized (LOCKS) {
                return LOCKS.size();
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 当前 UUID 读锁条目数。 */
    public static int uuidSize() {
        return UUID_LOCKS.size();
    }

    /** 当前是否至少有一条读锁。 */
    public static boolean armed() {
        return ARMED;
    }

    public static void clearAll() {
        try {
            synchronized (LOCKS) {
                LOCKS.clear();
            }
            UUID_LOCKS.clear();
            ARMED = false;
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    public static String line() {
        return "读锁=在册" + size() + "/UUID" + uuidSize() + "/加" + LOCKED.get() + "/解" + UNLOCKED.get();
    }
}
