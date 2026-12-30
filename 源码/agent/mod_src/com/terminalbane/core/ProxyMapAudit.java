package com.terminalbane.core;

import java.util.Map;

/**
 * 【修993】代理容器审计 + "删除是否真的删掉"的校验（通用做法：MyInt2ObjectOpenHashMap）。
 *
 * <p>对手的典型手法：继承 fastutil/{@code HashMap} 覆写 {@code remove}，目标实体就删不掉，
 * 但 {@code remove()} 仍可能返回一个非 null 值 ⇒ 只看返回值就会"账上删了、实际还在"。
 *
 * <p>本类只做两件事：
 * <ol>
 *   <li>{@link #isProxy(Map)}：容器类不是 JDK/fastutil 的规范实现，且不在兼容白名单里 ⇒ 可疑（记账）；</li>
 *   <li>{@link #removeVerified(Map, Object)}：删完用 {@code containsKey}+{@code size} 复核，**只认复核结果**。</li>
 * </ol>
 * 不重建容器、不碰第三方数据；判定失败一律按"没删掉"处理（让上层走底层手术）。
 */
public final class ProxyMapAudit {

    private static final java.util.concurrent.atomic.AtomicLong PROXY_SEEN =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong REMOVE_LIED =
            new java.util.concurrent.atomic.AtomicLong();

    /** 规范实现（出现这些类名就不算代理）。 */
    private static final String[] CANON = {
            "java.util.HashMap", "java.util.LinkedHashMap", "java.util.TreeMap",
            "java.util.Hashtable", "java.util.concurrent.ConcurrentHashMap",
            "java.util.concurrent.ConcurrentSkipListMap",
            "it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap",
            "it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap",
            "it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap",
            "it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap",
            "it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap",
            "it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap"
    };

    private ProxyMapAudit() {
    }

    /** 容器类是不是"陌生实现"（可能是对手的代理）。 */
    public static boolean isProxy(Map<?, ?> m) {
        try {
            if (m == null) {
                return false;
            }
            String n = m.getClass().getName();
            for (String c : CANON) {
                if (c.equals(n)) {
                    return false;
                }
            }
            if (CompatAllowlist.isKnownCompatClass(n)) {
                return false;   // 优化/渲染库合法替换
            }
            boolean proxy = !n.startsWith("java.util.");
            if (proxy) {
                long k = PROXY_SEEN.incrementAndGet();
                GuardEvents.reportThrottled("proxyMap993:" + n,
                        "[修993 代理容器] 陌生 Map 实现=" + n + "（累计 " + k
                                + "）；删除将按 containsKey/size 复核，不看返回值");
            }
            return proxy;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 删除一个键并**复核**：{@code containsKey} 变 false 或 size 变小才算删掉。
     * 对手覆写 remove 返回假成功时，这里返回 false（上层可转底层手术）。
     */
    public static boolean removeVerified(Map<Object, Object> m, Object key) {
        try {
            if (m == null || key == null) {
                return false;
            }
            int before = m.size();
            boolean had = m.containsKey(key);
            try {
                m.remove(key);
            } catch (Throwable ignored) {
                /* 允许：先记后判 */
            }
            boolean gone = !m.containsKey(key);
            boolean shrank = m.size() < before;
            if (!gone && !shrank) {
                if (had) {
                    REMOVE_LIED.incrementAndGet();
                    GuardEvents.reportThrottled("removeLied993:" + m.getClass().getName(),
                            "[修993 删除被吞] " + m.getClass().getSimpleName() + " 声称删除但键仍在（累计 "
                                    + REMOVE_LIED.get() + "）");
                }
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String line() {
        return "代理容器=" + PROXY_SEEN.get() + "/删除被吞" + REMOVE_LIED.get();
    }
}
