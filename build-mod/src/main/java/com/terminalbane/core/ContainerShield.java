package com.terminalbane.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.AbstractMap;
import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * 容器保护壳（【修412 · 取长补短】吸收永爱 1.1 的 {@code list/Protected*} 思路，用在我方名单表上）。
 *
 * <p><b>对手的原技</b>：永爱把 {@code ServerLevel.entityManager} 等 35 个原版容器字段换成
 * {@code ProtectedList / ProtectedMap / ProtectedEntityTickList}… 代理壳，壳里的 {@code remove()} 先问
 * {@code EntityListHandler.canRemoveEntity(...)}——**从"非信任调用栈"来的删除一律无效**（信任前缀
 * {@code net.minecraft / net.minecraftforge / cpw.mods / java. / sun. / com.wzz}）。
 *
 * <p><b>我方吸收（补短）</b>：我方名单/台账容器（封印台账、压制名单…）此前是**裸的** {@code ConcurrentHashMap}
 * ——对手只要拿到字段并 {@code clear()}，我方的封印/压制就**一次性全忘**。本类给它们套同一层壳：
 * <ul>
 *   <li><b>读全放行</b>（我方逻辑与渲染路径不受影响）；</li>
 *   <li><b>擦除类写操作</b>（{@code clear / remove / removeAll / retainAll}）按<b>调用栈</b>判定：
 *       来自信任前缀 ⇒ 放行；否则 ⇒ <b>拒绝 + 记账</b>（{@link GuardEvents}）。</li>
 * </ul>
 *
 * <p><b>诚实边界（写清楚，不吹）</b>：
 * <ol>
 *   <li>挡不住"**直接反射改字段值**"（把整个 Map 换成空 Map）——那条线归 W48 体级 diff / 字段快照；
 *   <li>{@code entrySet()/values()/keySet()} 返回的视图是<b>原容器的</b>视图，其 {@code iterator().remove()}
 *       不经本壳（已在 javadoc 标注，属已知口子）；</li>
 *   <li>信任判定按<b>前缀</b>，若有对手把自己伪装成 {@code net.minecraft.*}（改包名）即可绕过——
 *       但这需要它先改自己的类名，属高成本动作，且会被我方其它线（类来源审计）看到。</li>
 * </ol>
 */
public final class ContainerShield {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** 信任前缀（沿用永爱同款的"调用栈信任"思路，换成我方版本）。 */
    private static final String[] TRUSTED = {
            "net.minecraft", "net.minecraftforge", "cpw.mods", "com.mojang",
            "com.terminalbane", "java.", "javax.", "jdk.", "sun.", "org.slf4j",
    };

    private ContainerShield() {
    }

    /**
     * 当前调用栈是否可信。
     *
     * <p><b>【修419 · 缺口修复】</b>原实现只看"第一个非本类帧"——若对手把自己包在我方的回调里
     * （栈：{@code ContainerShield → 我方Lambda → 对手类}）就会被**放行**（借用我方栈绕过）。
     * 现在改为**扫全栈**：只要出现一个"既不是信任前缀、也不是本壳自己"的帧 ⇒ 直接判不可信
     * （与永爱 {@code EntityListHandler.findMaliciousCallerInStack} 同族的做法）。
     */
    public static boolean callerTrusted() {
        try {
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            for (int i = 0; i < st.length; i++) {
                String cn = st[i].getClassName();
                if (cn == null || cn.startsWith("com.terminalbane.core.ContainerShield")) {
                    continue;
                }
                if (!isTrustedName(cn)) {
                    return false; // 全栈里只要有一个第三方帧 ⇒ 不可信
                }
            }
        } catch (Throwable ignored) {
        }
        return true; // 判不出来 ⇒ 放行（宁漏勿错，避免把正常逻辑挡死）
    }

    /** 【修419】单个类名是否属于信任前缀。 */
    private static boolean isTrustedName(String cn) {
        for (int j = 0; j < TRUSTED.length; j++) {
            if (cn.startsWith(TRUSTED[j])) {
                return true;
            }
        }
        return false;
    }

    /** 一次被拒的擦除尝试：记账 + 节流上报。 */
    private static void deny(String name, String op) {
        try {
            String caller = "?";
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            for (int i = 0; i < st.length; i++) {
                String cn = st[i].getClassName();
                if (cn != null && !cn.startsWith("com.terminalbane.core.ContainerShield")
                        && !cn.startsWith("java.")) {
                    caller = cn;
                    break;
                }
            }
            LOG.warn("[TerminalBane] 容器保护壳：拒绝 {} 对 {} 的 {}（疑似对手擦除）", caller, name, op);
            GuardEvents.reportThrottled("shield:" + name + ":" + op,
                    "容器保护壳：拒绝 " + caller + " 对 " + name + " 的 " + op);
        } catch (Throwable ignored) {
        }
    }

    /** 把 Map 套上保护壳。 */
    public static <K, V> Map<K, V> map(final Map<K, V> backing, final String name) {
        if (backing == null) {
            return null;
        }
        return new AbstractMap<K, V>() {
            @Override
            public Set<Entry<K, V>> entrySet() {
                return backing.entrySet();
            }

            @Override
            public V put(K k, V v) {
                return backing.put(k, v);
            }

            @Override
            public void putAll(Map<? extends K, ? extends V> m) {
                backing.putAll(m);
            }

            @Override
            public V get(Object k) {
                return backing.get(k);
            }

            @Override
            public boolean containsKey(Object k) {
                return backing.containsKey(k);
            }

            @Override
            public boolean containsValue(Object v) {
                return backing.containsValue(v);
            }

            @Override
            public int size() {
                return backing.size();
            }

            @Override
            public boolean isEmpty() {
                return backing.isEmpty();
            }

            @Override
            public V remove(Object k) {
                if (!callerTrusted()) {
                    deny(name, "remove");
                    return null;
                }
                return backing.remove(k);
            }

            @Override
            public void clear() {
                if (!callerTrusted()) {
                    deny(name, "clear");
                    return;
                }
                backing.clear();
            }

            @Override
            public Collection<V> values() {
                return backing.values();
            }

            @Override
            public Set<K> keySet() {
                return backing.keySet();
            }

            // ------------------------------------------------------------------
            // 【修419 · bug 修复】AbstractMap **不实现** Map 的默认方法（merge/compute/putIfAbsent…），
            //   其默认实现会直接抛 UnsupportedOperationException。
            //   实证：`EntityPurge` 里 `GHOST_TRIES.merge(uuid, 1, Integer::sum)` 在修413 加壳后
            //   每次都抛 UOE（被 catch(Throwable) 吞掉）⇒ **幽灵复活计数静默失效**。
            //   这里把"穿透型默认方法"全部显式转发给 backing。
            // ------------------------------------------------------------------

            @Override
            public V getOrDefault(Object k, V def) {
                return backing.getOrDefault(k, def);
            }

            @Override
            public V putIfAbsent(K k, V v) {
                return backing.putIfAbsent(k, v);
            }

            @Override
            public boolean remove(Object k, Object v) {
                if (!callerTrusted()) {
                    deny(name, "remove(k,v)");
                    return false;
                }
                return backing.remove(k, v);
            }

            @Override
            public boolean replace(K k, V oldV, V newV) {
                return backing.replace(k, oldV, newV);
            }

            @Override
            public V replace(K k, V v) {
                return backing.replace(k, v);
            }

            @Override
            public void replaceAll(java.util.function.BiFunction<? super K, ? super V, ? extends V> f) {
                backing.replaceAll(f);
            }

            @Override
            public V computeIfAbsent(K k, java.util.function.Function<? super K, ? extends V> f) {
                return backing.computeIfAbsent(k, f);
            }

            @Override
            public V computeIfPresent(K k,
                                      java.util.function.BiFunction<? super K, ? super V, ? extends V> f) {
                return backing.computeIfPresent(k, f);
            }

            @Override
            public V compute(K k, java.util.function.BiFunction<? super K, ? super V, ? extends V> f) {
                return backing.compute(k, f);
            }

            @Override
            public V merge(K k, V v, java.util.function.BiFunction<? super V, ? super V, ? extends V> f) {
                return backing.merge(k, v, f);
            }

            @Override
            public void forEach(java.util.function.BiConsumer<? super K, ? super V> action) {
                backing.forEach(action);
            }
        };
    }

    /** 把 Set 套上保护壳。 */
    public static <E> Set<E> set(final Set<E> backing, final String name) {
        if (backing == null) {
            return null;
        }
        return new java.util.AbstractSet<E>() {
            @Override
            public java.util.Iterator<E> iterator() {
                return backing.iterator();
            }

            @Override
            public int size() {
                return backing.size();
            }

            @Override
            public boolean add(E e) {
                return backing.add(e);
            }

            @Override
            public boolean contains(Object o) {
                return backing.contains(o);
            }

            @Override
            public boolean remove(Object o) {
                if (!callerTrusted()) {
                    deny(name, "remove");
                    return false;
                }
                return backing.remove(o);
            }

            @Override
            public void clear() {
                if (!callerTrusted()) {
                    deny(name, "clear");
                    return;
                }
                backing.clear();
            }
        };
    }
}