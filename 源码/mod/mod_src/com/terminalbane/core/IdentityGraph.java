package com.terminalbane.core;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map; // 【审查P1-3】trimSeqIfNeeded 用 Map.Entry
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1023】UUID 并查集**纯逻辑**内核（不引用任何 Minecraft 类，可离线 javac + 真值表）。
 *
 * <p>背景（2026-11-29 审查 P0）：修1017 把 24 文件/33 处 UUID 表迁到 {@link CanonicalMap} 之后，
 * 换 UUID 时旧键会全部不可达——原 {@code Identity.union(a,b)} 无条件把**新出现的 a 设根**：
 * <pre>
 *   alias(新UUID, 档案UUID) → PARENT.put(旧根, 新UUID)   // 根从"旧实体 UUID"变成"新 UUID"
 *   ⇒ 之前按旧根写进 CanonicalMap/CanonicalSet 的键，canonical(旧UUID)=新UUID，全部 miss。
 * </pre>
 *
 * <p>本类修两件事：
 * <ol>
 *   <li><b>保根</b>：合并两组时按"首次出现序号"选根，**更早出现的根继续做根**，
 *       新 UUID 永远只作为叶子挂进来 ⇒ 换 UUID 不再重根，历史键继续可命中；</li>
 *   <li><b>退根兜底</b>：两组各自已经有历史键时（第三方把两个玩家的 UUID 互换/合并等
 *       异常场景），被挂走的那个根记进 {@link #retiredChildren}；读取侧由 {@link #readRoots}
 *       把"当前根 + 所有退役旧根"都试一遍，保证 union 之后新旧 UUID 的 get 都能命中历史值。</li>
 * </ol>
 *
 * <p>线程：全部 ConcurrentHashMap/AtomicLong，读多写少。热路径只走 {@link #canonical} 的
 * {@code PARENT.get}（与旧实现同量级）；退役根的兜底只在"当前根查不到"的 miss 路径才走。
 */
public final class IdentityGraph {

    /** 并查集父指针：UUID → 父 UUID（根指向自己或不存在）。 */
    private static final java.util.Map<UUID, UUID> PARENT = new ConcurrentHashMap<UUID, UUID>();
    /** 首次出现序号（越小越早）：保根规则用。 */
    private static final java.util.Map<UUID, Long> SEQ = new ConcurrentHashMap<UUID, Long>();
    private static final AtomicLong COUNTER = new AtomicLong();
    /** 合并时被挂走的旧根 → 新根（树形边，只增不改；DFS 可覆盖链式合并）。 */
    private static final java.util.Map<UUID, Set<UUID>> RETIRED_CHILDREN =
            new ConcurrentHashMap<UUID, Set<UUID>>();
    /** readRoots 的 DFS 访问上限（防异常数据把一次读拖成 O(n)）。 */
    private static final int MAX_ROOTS = 64;
    /** 并查集父链深度上限（正常只有几层；异常数据防死循环）。 */
    private static final int MAX_DEPTH = 64;
    /** 【审查P1-3】SEQ 容量上限：每个进过 canonical 的 UUID 永久留一条，无界增长是堆占用 1.2~1.6G 的结构性贡献项。 */
    private static final int MAX_SEQ = 200_000;
    private static final Object TRIM_LOCK = new Object();

    private IdentityGraph() {
    }

    /**
     * 【审查P1-3】超过 {@link #MAX_SEQ} 时按 seq 值淘汰最旧的一半。
     * 只裁 SEQ（保根顺序的来源）；PARENT/RETIRED 不动，避免打断在册的 alias 链。
     * 只在刚插入且到达上限时触发（20 万条一次），摊销成本可忽略。
     */
    private static void trimSeqIfNeeded() {
        if (SEQ.size() < MAX_SEQ) {
            return;
        }
        synchronized (TRIM_LOCK) {
            if (SEQ.size() < MAX_SEQ) {
                return;
            }
            java.util.List<Map.Entry<UUID, Long>> entries =
                    new java.util.ArrayList<Map.Entry<UUID, Long>>(SEQ.entrySet());
            entries.sort(new java.util.Comparator<Map.Entry<UUID, Long>>() {
                @Override
                public int compare(Map.Entry<UUID, Long> a, Map.Entry<UUID, Long> b) {
                    return Long.compare(a.getValue().longValue(), b.getValue().longValue());
                }
            });
            int drop = entries.size() / 2;
            for (int i = 0; i < drop; i++) {
                SEQ.remove(entries.get(i).getKey());
            }
            SilentWatch.count("IdentityGraph.trimSeq"); // 留痕：淘汰发生即记一次（纯计数，无异常对象）
        }
    }

    private static long seq(UUID x) {
        Long s = SEQ.get(x);
        if (s != null) {
            return s.longValue();
        }
        Long fresh = Long.valueOf(COUNTER.incrementAndGet());
        Long old = SEQ.putIfAbsent(x, fresh);
        if (old == null) {
            trimSeqIfNeeded(); // 【审查P1-3】仅新插入命中上限时触发淘汰
            return fresh.longValue();
        }
        return old.longValue();
    }

    /** 找根（带路径压缩；深度上限防异常数据死循环）。 */
    public static UUID find(UUID x) {
        if (x == null) {
            return null;
        }
        seq(x);   // 首次出现即记序号（保根规则的数据来源）
        UUID first = PARENT.get(x);
        if (first == null || first.equals(x)) {
            return x;
        }
        UUID cur = first;
        for (int depth = 1; depth < MAX_DEPTH; depth++) {
            UUID p = PARENT.get(cur);
            if (p == null || p.equals(cur)) {
                break;
            }
            cur = p;
        }
        // 直接挂在根上的别名无需每次读取都锁住同一个桶重写父指针。
        if (cur != first && !cur.equals(x)) {
            PARENT.put(x, cur);
        }
        return cur;
    }

    /** 规范 UUID（同一实体所有别名归一到同一个根）。null 透传 null。 */
    public static UUID canonical(UUID id) {
        return id == null ? null : find(id);
    }

    /**
     * 登记 a、b 是同一实体。**更早出现的根保持为根**（不再让新 UUID 重根）；
     * 被挂走的旧根进退役表，供读取兜底。
     */
    public static void alias(UUID a, UUID b) {
        if (a == null || b == null || a.equals(b)) {
            return;
        }
        UUID ra = find(a);
        UUID rb = find(b);
        if (ra == null || rb == null || ra.equals(rb)) {
            return;
        }
        // 【修1023】关键字：按首次出现顺序保根（旧实现无条件把 a 的根留下 ⇒ 新 UUID 重根）。
        UUID root;
        UUID child;
        if (seq(ra) <= seq(rb)) {
            root = ra;
            child = rb;
        } else {
            root = rb;
            child = ra;
        }
        if (PARENT.put(child, root) != null) {
            return;   // 并发下已被别的线程合并
        }
        try {
            RETIRED_CHILDREN.computeIfAbsent(root, k -> ConcurrentHashMap.newKeySet()).add(child);
        } catch (IllegalStateException e) {
            // 不可能发生（computeIfAbsent 的映射函数不可能是递归更新）；留一句防御，别裸空 catch。
            PARENT.put(child, child);
        }
    }

    /** 该根是否发生过"合并退根"（读取侧 miss 时才需要进一步查）。 */
    public static boolean hasRetired(UUID root) {
        if (root == null) {
            return false;
        }
        Set<UUID> s = RETIRED_CHILDREN.get(root);
        return s != null && !s.isEmpty();
    }

    /** 当前根 + 所有（历史上）被并入它的旧根；第 0 个永远是当前根。 */
    public static List<UUID> readRoots(UUID id) {
        UUID root = canonical(id);
        List<UUID> out = new ArrayList<UUID>(2);
        if (root == null) {
            return out;
        }
        out.add(root);
        Set<UUID> children = RETIRED_CHILDREN.get(root);
        if (children == null || children.isEmpty()) {
            return out;
        }
        // 根只有一个叶子时无需为两条记录建 visited 表。复杂树仍按原顺序 DFS。
        if (children.size() == 1) {
            java.util.Iterator<UUID> it = children.iterator();
            if (it.hasNext()) {
                UUID child = it.next();
                if (!child.equals(root) && !hasRetired(child) && !it.hasNext()) {
                    out.add(child);
                    return out;
                }
            }
        }
        collect(root, out, new HashSet<UUID>());
        return out;
    }

    private static void collect(UUID root, List<UUID> out, Set<UUID> visited) {
        if (out.size() >= MAX_ROOTS || !visited.add(root)) {
            return;
        }
        Set<UUID> children = RETIRED_CHILDREN.get(root);
        if (children == null) {
            return;
        }
        for (UUID child : children) {
            if (child == null || visited.contains(child)) {
                continue;
            }
            out.add(child);
            collect(child, out, visited);
        }
    }

    /** 两组是否已归一（同一根或可通过退役树连到同一根）。 */
    public static boolean sameGroup(UUID a, UUID b) {
        if (a == null || b == null) {
            return false;
        }
        UUID ra = canonical(a);
        UUID rb = canonical(b);
        return ra != null && rb != null && ra.equals(rb);
    }

    /** 自证行片段：组根数/退役边数（诊断用；不参与判据）。 */
    public static String line() {
        int retired = 0;
        try {
            for (Set<UUID> s : RETIRED_CHILDREN.values()) {
                retired += s.size();
            }
        } catch (IllegalStateException e) {
            retired = -1;   // 只影响诊断行，不参与判据
        }
        return "身份图=根" + SEQ.size() + "个/退根" + retired + "条";
    }

    /** 清空（离线测试/整局重置用；运行期不被业务调用）。 */
    public static void clearAll() {
        PARENT.clear();
        SEQ.clear();
        RETIRED_CHILDREN.clear();
        COUNTER.set(0L);
    }
}
