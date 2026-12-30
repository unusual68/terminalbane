package com.terminalbane.core;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1118】**服务端确认过**的实体名册（客户端侧）。
 *
 * <p>背景：对手可以把实体<b>只 spawn 在客户端</b>（本地 {@code ClientLevel.addFreshEntity}），
 * 服务端根本没有它。这种实体：
 * <ul>
 *   <li>{@code /say @e}、{@code /forge entity list} 都搜不到；</li>
 *   <li>攻击包发过去，服务端 {@code getEntityOrPart(id)} 找不到 ⇒ 直接丢弃，打不死；</li>
 *   <li>但客户端有模型、有碰撞箱、有 {@code getHealth()} ⇒ 准星能选中、血条能读数。</li>
 * </ul>
 *
 * <p>本类只做一件事：记录"这个 entityId 是服务端通过 {@code ClientboundAddEntityPacket} /
 * {@code ClientboundAddPlayerPacket} 告诉过我们的"，并在 {@code ClientboundRemoveEntitiesPacket}
 * 时划掉。血条只对名册内的实体出读数，纯客户端幽灵一律不画。
 *
 * <p><b>降级</b>：{@link #known(int)} 在 {@link #HOOKED} 为 false（mixin 没注入成功、
 * 或还没收到过任何 add 包）时<b>放行</b>。宁可多画一条血条，也不能因为名册失效把血条全灭。
 *
 * <p>线程：全部在客户端主线程（网络包处理与渲染同线程），用并发集合只为免疫极端重入。
 */
public final class ServerEntityRoster {

    private ServerEntityRoster() {
    }

    private static final Set<Integer> SEEN = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean HOOKED = new AtomicBoolean(false);
    private static final AtomicLong PHANTOM = new AtomicLong();
    private static final AtomicLong ADDED = new AtomicLong();
    private static final AtomicLong REMOVED = new AtomicLong();

    /** 由 mixin 在首次收到 add 包时调用。 */
    public static void hook() {
        HOOKED.set(true);
    }

    public static void mark(int id) {
        if (id > 0) {
            SEEN.add(id);
            ADDED.incrementAndGet();
        }
    }

    public static void unmark(int id) {
        if (SEEN.remove(id)) {
            REMOVED.incrementAndGet();
        }
    }

    public static void clear() {
        SEEN.clear();
    }

    /**
     * 这个 id 是否是服务端确认过的实体。
     *
     * @return true = 名册里有（或名册未启用）⇒ 允许出读数
     */
    public static boolean known(int id) {
        if (!HOOKED.get()) {
            return true;
        }
        return SEEN.contains(id);
    }

    /** 血条因"服务端没有它"而拦下一次。 */
    public static void notePhantom() {
        PHANTOM.incrementAndGet();
    }

    public static long phantoms() {
        return PHANTOM.get();
    }

    public static int size() {
        return SEEN.size();
    }

    public static String line() {
        return "服务端实体 " + SEEN.size() + "｜累计加入 " + ADDED.get() + "｜移除 " + REMOVED.get()
                + "｜幽灵读数拦下 " + PHANTOM.get();
    }
}
