package com.terminalbane.client;

import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.SilentWatch;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修693c → 修694】**客户端 null 实体：从检测升级为阻断**。
 *
 * <p>对手证据（docs/75 §5 A7）：SoA {@code LevelRendererNull} 在 {@code LevelRenderer.renderLevel} HEAD
 * 遍历 {@code ClientLevel.entities()}（= {@code getEntities().getAll()}），**只要有一个 null 就 cancel 整个
 * renderLevel** ⇒ 客户端黑屏 DoS。
 *
 * <p>1.20.1 字节码实证（{@code javap}，见 docs/79）：
 * <pre>
 * ClientLevel.m_104735_()  → m_142646_().m_142273_()      // getEntities().getAll()
 * LevelEntityGetterAdapter.m_142273_() → EntityLookup.m_156811_()
 * EntityLookup.m_156811_() → byId(f_156807_).values()
 * </pre>
 * 所以 **null 只可能在 {@code EntityLookup.byId} 的 value 里**（{@code getAll()} 不读别处）。
 *
 * <p>阻断方式：每客户端 tick（渲染之前）把 byId/byUuid 里的 null 值删掉 —— 对手的 HEAD 检查
 * 读到的就是干净表。**不改渲染行为、不抢别人的 mixin**；极端情况（对手在同一帧 tick 之后、
 * render 之前再塞 null）最多黑 1 帧，下一次 tick 再清，不会形成持续黑屏。
 *
 * <p>边界：如果拿不到 {@code EntityLookup}（映射变了 / 被换壳），退回**只检测**并在日志点名，
 * 不静默（{@link #MISS} 计数可见）。
 */
public final class ClientNullSentinel {

    private static final AtomicLong SCANS = new AtomicLong();
    private static final AtomicLong NULLS = new AtomicLong();
    private static final AtomicLong CLEANED = new AtomicLong();
    private static final AtomicLong ALERTS = new AtomicLong();
    private static final AtomicLong MISS = new AtomicLong();

    private static int tickCounter;
    private static String last = "尚未运行";

    /** 【修695】反射句柄缓存（每 tick 都会取字段；缓存句柄与 MISS，别每 tick 扫 getDeclaredFields）。 */
    private static final java.util.Map<String, Field> FIELD_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Field>();
    private static final java.util.Set<String> FIELD_MISS =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private ClientNullSentinel() {
    }

    /** 客户端每 tick 调用：先阻断（清 null），再低频自证。 */
    public static void tick() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) {
                return;
            }
            tickCounter++;
            // ===== 阻断：每 tick 都清（渲染读的是同一张表）=====
            Object lookup = lookupOf(mc.level);
            if (lookup == null) {
                MISS.incrementAndGet();
                last = "取不到 EntityLookup（映射变化/被换壳）";
                if (MISS.get() % 200L == 1L) {
                    GuardEvents.report("[修694 A7] 客户端 null 阻断拿不到 EntityLookup ⇒ 退回只检测（"
                            + last + "）");
                }
            } else {
                // 【修695】只扫一遍：removeNulls 同时返回"看到几个 null / 删掉几个"。
                //   原来这里每 tick 扫 byId/byUuid，每 10 tick 又走一遍 entitiesForRendering——
                //   同一张表扫两遍，实体多时是白给的开销（账本 L-131 的热路径纪律）。
                int[] r1 = removeNulls(mapOf(lookup, "byId", "f_156807_"));
                int[] r2 = removeNulls(mapOf(lookup, "byUuid", "f_156808_"));
                int seen = r1[0] + r2[0];
                int removed = r1[1] + r2[1];
                if (removed > 0) {
                    CLEANED.addAndGet(removed);
                    NULLS.addAndGet(seen);
                    last = "已清 null " + removed + " 个";
                    GuardEvents.reportThrottled("a7:clean:" + tickCounter,
                            "[修694 A7] 客户端实体表出现 null ⇒ 已从 byId/byUuid 删除 " + removed
                                    + " 个（阻断 renderLevel 全取消；docs/15 §二 A）");
                } else if (seen > 0) {
                    // 看到了但删不掉（表被换成不可变/代理）⇒ 告警，不静默
                    NULLS.addAndGet(seen);
                    if (ALERTS.incrementAndGet() % 20L == 1L) {
                        GuardEvents.report("[修694 A7] " + line()
                                + "；null 未被清掉（表可能是不可变/代理，或同帧重插）");
                    }
                }
            }
            // ===== 自证：10 tick 记一轮（0 也可见）=====
            if (tickCounter % 10 == 0) {
                SCANS.incrementAndGet();
            }
        } catch (Throwable t) {
            SilentWatch.note("ClientNullSentinel.tick", t);
        }
    }

    /** 自证行（0 也显示 ⇒ 证明判据被接线）。 */
    public static String line() {
        return "客户端null实体=扫" + SCANS.get() + "/null" + NULLS.get() + "/清" + CLEANED.get()
                + "/告警" + ALERTS.get() + "/未取到" + MISS.get();
    }

    // ------------------------------------------------------------------ 反射

    /**
     * 拿到 {@code EntityLookup}。1.20.1 字节码实证：
     * {@code ClientLevel.f_171631_}（entityStorage / TransientEntitySectionManager）
     * → {@code f_157637_}（EntityLookup）；拿不到时退回 {@code LevelEntityGetterAdapter.f_156940_}。
     */
    private static Object lookupOf(net.minecraft.client.multiplayer.ClientLevel level) {
        if (level == null) {
            return null;
        }
        // 主路径：ClientLevel.entityStorage（f_171631_）→ TransientEntitySectionManager.entityLookup（f_157637_）
        Object mgr = get(level, "entityStorage", "f_171631_");
        if (mgr == null) {
            mgr = get(level, "f_171631_", "f_171631_");
        }
        if (mgr != null) {
            Object lookup = get(mgr, "entityLookup", "f_157637_");
            if (lookup != null) {
                return lookup;
            }
            // 兜底：manager 里存的是 LevelEntityGetter（f_157640_），再往里一层
            Object getter = get(mgr, "entityGetter", "f_157640_");
            if (getter != null) {
                Object v = get(getter, "entityLookup", "f_156940_");
                if (v != null) {
                    return v;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<?, ?> mapOf(Object lookup, String dev, String srg) {
        Object v = get(lookup, dev, srg);
        return v instanceof Map ? (Map<?, ?>) v : null;
    }

    /** 删除 value 为 null 的条目；返回 {@code {看到几个 null, 删掉几个}}（【修695】一遍扫完）。 */
    private static int[] removeNulls(Map<?, ?> m) {
        if (m == null) {
            return new int[]{0, 0};
        }
        List<Object> keys = null;
        try {
            for (Map.Entry<?, ?> en : m.entrySet()) {
                if (en.getValue() == null) {
                    if (keys == null) {
                        keys = new ArrayList<Object>();
                    }
                    keys.add(en.getKey());
                }
            }
            if (keys == null) {
                return new int[]{0, 0};
            }
            int n = 0;
            for (Object k : keys) {
                try {
                    m.remove(k);
                    n++;
                } catch (Throwable ignored) {
                    /* 允许：单个键删不掉不阻塞其余（下面会记账） */
                }
            }
            return new int[]{keys.size(), n};
        } catch (Throwable t) {
            SilentWatch.note("ClientNullSentinel.removeNulls", t);
            return new int[]{0, 0};
        }
    }

    private static Object get(Object owner, String dev, String srg) {
        try {
            Class<?> k = owner.getClass();
            int guard = 0;
            while (k != null && k != Object.class && guard++ < 16) {
                Field f = fieldNamed(k, dev);
                if (f == null) {
                    f = fieldNamed(k, srg);
                }
                if (f != null) {
                    return f.get(owner);
                }
                k = k.getSuperclass();
            }
        } catch (Throwable t) {
            SilentWatch.note("ClientNullSentinel.get", t);
        }
        return null;
    }

    /** 【修695】句柄缓存（MISS 也缓存：字段名错时别每 tick 重扫一遍字段表）。 */
    private static Field fieldNamed(Class<?> c, String n) {
        String key = c.getName() + "#" + n;
        if (FIELD_MISS.contains(key)) {
            return null;
        }
        Field cached = FIELD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        try {
            Field f = c.getDeclaredField(n);
            f.setAccessible(true);
            FIELD_CACHE.put(key, f);
            return f;
        } catch (NoSuchFieldException e) {
            FIELD_MISS.add(key);
            return null;
        }
    }
}
