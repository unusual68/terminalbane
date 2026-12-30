package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.entity.Entity;

/**
 * 【修688】<b>交战命名空间台账</b>：谁在打我们、我们在打谁。
 *
 * <h2>为什么需要它</h2>
 * agent 侧的「玩家在用物品豁免」（修451/{@code HeldExempt}）会对**玩家身上第三方物品的命名空间**
 * 整类不封印 —— 这是为了保住"你正在用的武器 mod"。但对手可以**利用**它：
 * 往你背包里塞一个它的物品（反编译实证：对手模组会把 {@code 第三方生物蛋} 蛋放进你的快捷栏/主手），
 * 你的上报就把它的整个命名空间豁免掉，封印链当场空转。
 * 2026-11-09 17:05:01 同一秒的铁证：
 * <pre>
 * [修451 武器豁免] 上报玩家在用的第三方物品命名空间
 * [修341-W9 剑身份] 背包槽里有一把「像剑但不是我们的剑」
 * </pre>
 *
 * <h2>判据（用户 2026-11-09 18:31 明确要求）</h2>
 * <ul>
 *   <li><b>正在攻击我方</b>的命名空间 ⇒ 不豁免；</li>
 *   <li><b>我方正在攻击</b>的命名空间 ⇒ 不豁免。</li>
 * </ul>
 * 判据是"类名里是否出现该命名空间串"（与 agent 侧 {@code HeldExempt.matchesAny} 的字节直搜同口径），
 * 不解析类层次、不点名任何 mod。
 *
 * <p>记录有 TTL（默认 60 秒）：交战结束、冷却过后自动恢复豁免，避免"打过一次就永久封"。</p>
 */
public final class CombatNamespaces {

    /** 交战记录的存活时间：过期即撤（避免永久封）。 */
    public static final long TTL_MS = 60_000L;

    /** 正在攻击我方：调用者类名（如 {@code com.example.ExternalEntity}）→ 过期时刻。 */
    private static final Map<String, Long> ATTACKING_US = new ConcurrentHashMap<>();
    /** 我方正在攻击：目标类名 → 过期时刻。 */
    private static final Map<String, Long> WE_ATTACK = new ConcurrentHashMap<>();

    private CombatNamespaces() {
    }

    /** 写血/数据守卫拦下第三方写时调用；{@code caller} 形如 {@code com.x.y.ExternalEntity#m_8119_}。 */
    public static void noteAttacker(String caller) {
        try {
            if (caller == null || caller.isEmpty()) {
                return;
            }
            String cls = caller;
            int hash = cls.indexOf('#');
            if (hash > 0) {
                cls = cls.substring(0, hash);
            }
            put(ATTACKING_US, cls);
        } catch (Throwable t) {
            SilentWatch.note("CombatNamespaces.attacker", t);
        }
    }

    /** 我方处决/攻击某个实体时调用（KillService 的唯一入口）。 */
    public static void noteTarget(Entity entity) {
        try {
            if (entity == null) {
                return;
            }
            put(WE_ATTACK, entity.getClass().getName());
        } catch (Throwable t) {
            SilentWatch.note("CombatNamespaces.target", t);
        }
    }

    private static void put(Map<String, Long> map, String cls) {
        long now = TrustedClock.monoMillis();
        map.put(cls, Long.valueOf(now + TTL_MS));
        if (map.size() > 256) {
            map.entrySet().removeIf(e -> e.getValue().longValue() <= now);
            if (map.size() > 256) {
                map.clear();
            }
        }
    }

    /** 这个命名空间是否正在交战（打我们 或 被我们打）。 */
    public static boolean inCombat(String namespace) {
        try {
            if (namespace == null || namespace.isEmpty()) {
                return false;
            }
            String ns = namespace.toLowerCase(java.util.Locale.ROOT);
            long now = TrustedClock.monoMillis();
            return hit(ATTACKING_US, ns, now) || hit(WE_ATTACK, ns, now);
        } catch (Throwable t) {
            SilentWatch.note("CombatNamespaces.inCombat", t);
            return false;
        }
    }

    private static boolean hit(Map<String, Long> map, String ns, long now) {
        boolean found = false;
        java.util.Iterator<Map.Entry<String, Long>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> e = it.next();
            if (e.getValue().longValue() <= now) {
                it.remove();
                continue;
            }
            if (e.getKey().toLowerCase(java.util.Locale.ROOT).contains(ns)) {
                found = true;
            }
        }
        return found;
    }

    /** 清空（换世界/登出）。 */
    public static void clear() {
        ATTACKING_US.clear();
        WE_ATTACK.clear();
    }

    /**
     * 【20261225】这个类所属命名空间是否正在交战（打我们 或 被我们打）。
     * 用于渲染回调审计：不在交战中的第三方渲染回调只审计、不摘除（避免把玩家正在用的
     * 某实体模组 SSEvents$Client 在刷怪前就 unregister，导致 BossBar/LevelStage 渲染消失）。
     */
    public static boolean inCombatClass(String className) {
        try {
            if (className == null || className.isEmpty()) {
                return false;
            }
            String lower = className.toLowerCase(java.util.Locale.ROOT);
            long now = TrustedClock.monoMillis();
            return hitClass(ATTACKING_US, lower, now) || hitClass(WE_ATTACK, lower, now);
        } catch (Throwable t) {
            SilentWatch.note("CombatNamespaces.inCombatClass", t);
            return false;
        }
    }

    private static boolean hitClass(Map<String, Long> map, String lowerClass, long now) {
        java.util.Iterator<Map.Entry<String, Long>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> e = it.next();
            if (e.getValue().longValue() <= now) {
                it.remove();
                continue;
            }
            String cls = e.getKey();
            if (cls == null) {
                continue;
            }
            String low = cls.toLowerCase(java.util.Locale.ROOT);
            if (lowerClass.contains(low)) {
                return true;
            }
            // 【20261227 热修】同一模组根包也视为交战：noteTarget/noteAttacker 记的是实体/攻击者的完整类名，
            //   而渲染回调类往往是同模组的另一个类（如 client 包的 *Renderer / *Events）；
            //   旧判据只比"完整类名包含"⇒ 渲染审计永远判不到它的渲染回调，无法在交战时摘除/哑火。
            String root = modRoot(low);
            if (!root.isEmpty() && root.equals(modRoot(lowerClass))) {
                return true;
            }
        }
        return false;
    }

    /** 类名所属模组根包：TLD 开头（com./net./org. 等）取前三段，否则取前两段；仅用于同模组归属比较。 */
    private static String modRoot(String name) {
        try {
            if (name == null || name.isEmpty()) {
                return "";
            }
            String n = name.replace('/', '.').toLowerCase(java.util.Locale.ROOT);
            String[] parts = n.split("\\.");
            if (parts.length < 2) {
                return n;
            }
            String first = parts[0];
            boolean tld = "com".equals(first) || "net".equals(first) || "org".equals(first)
                    || "io".equals(first) || "me".equals(first) || "cn".equals(first)
                    || "de".equals(first) || "fr".equals(first) || "jp".equals(first)
                    || "dev".equals(first) || "app".equals(first) || "top".equals(first)
                    || "xyz".equals(first) || "cc".equals(first);
            int take = tld ? Math.min(3, parts.length) : Math.min(2, parts.length);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < take; i++) {
                if (i > 0) {
                    sb.append('.');
                }
                sb.append(parts[i]);
            }
            return sb.toString();
        } catch (Throwable t) {
            SilentWatch.note("CombatNamespaces.modRoot", t);
            return "";
        }
    }

    /** 自证行片段。 */
    public static String line() {
        long now = TrustedClock.monoMillis();
        long a = ATTACKING_US.values().stream().filter(v -> v.longValue() > now).count();
        long w = WE_ATTACK.values().stream().filter(v -> v.longValue() > now).count();
        return "交战命名空间=打我们" + a + "/我们在打" + w;
    }
}
