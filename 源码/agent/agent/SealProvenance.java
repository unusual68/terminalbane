package com.terminalbane.agent;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修650 · 2026-10-29】**这条 sealClasses 是谁加进来的** —— 用户配的，还是我们自动加的？
 *
 * <h2>为什么必须分开（本局 10-29 15:42 局实锤）</h2>
 * 实体护栏（{@link EntityGuard}）对"用户显式点名"放行是**对的**：那条护栏治的是
 * "自动判据把实体误判成对手"，不是"不许手动封一个实体类"。
 * 但护栏判断"这是用户点名"时读的是 {@code cfg.sealClasses} —— 而 **那个集合是混的**：
 * <pre>
 *   配置文件里写的 1 条（WardentitanEntity）      ← 真·用户意图
 *   指纹追封 / 前置规则 / 补丁器 / 表哑火 … 自动加进去的 192 条   ← 自动判据
 * </pre>
 * 于是自动判据只要把类塞进 {@code sealClasses}，护栏下次看到它就是
 * {@code namedByUser=true} ⇒ **一路放行** ⇒ 实体照样被整类封印 ⇒
 * 用户报的「模组生物看不见、/say @e 搜不到、/forge entity list 能搜到」原样复发。
 *
 * <p>本局日志把它拍得清清楚楚（143 条 `isEntity=true namedByUser=true ⇒ 放行`，
 * 而 `[修642 实体类护栏] 拒绝整类封印` **0 条**）：
 * <pre>
 *   [修644 整类封印来源] example.othermod.entities.examplemod.某实体模组 ← sealClasses 条目
 *                        [example.othermod.entities.examplemod.某实体模组]（共 193 条）
 *   [修644 护栏判定]     …某实体模组#m_21133_ seal=true namedByUser=true isEntity=true ⇒ 放行
 * </pre>
 * 配置文件里的 {@code sealClasses} 只有 1 条 ⇒ 那 193 条**全是运行时加上去的**。
 *
 * <h2>这一轮的做法（不是再给护栏加条件）</h2>
 * 护栏的输入被污染了，就在**源头**把它分开：只有**配置文件里写死的**条目才记进
 * {@link #CONFIGURED}；护栏问"是不是用户点名"时问这个集合，而不是问那个混的列表。
 * 自动路径照旧能加（该封的对手还是要封），但它们**不能再冒充用户意图**。
 *
 * <p>这就是账本 L-21 的第三次同族复发：上一轮修的是"入口有 9 处"，
 * 这一轮的真凶是"**同一个集合同时承担了两个语义**"。补路修不了它，只能把语义拆开。
 *
 * <h2>诚实边界</h2>
 * 用户在界面上**手动批准**的条目（{@code terminalbane-approved.txt}）算不算"用户意图"？
 * 算 —— 但那是用户点过按钮的东西，{@link Proposals} 会把它们也登记进这里。
 * 而**自动判据**（指纹追封、前置规则、补丁器、表哑火、重建链…）永远不登记。
 */
public final class SealProvenance {

    /** 配置文件里写死的 sealClasses 条目（归一化后）。这是**唯一**算"用户点名"的来源。 */
    private static final Set<String> CONFIGURED = ConcurrentHashMap.newKeySet();
    /** 【修652】批准来源独立存放：撤销批准不抹掉配置文件仍持有的授权。 */
    private static final Set<String> APPROVED = ConcurrentHashMap.newKeySet();

    /** 统计：本局自动路径加过多少条（自检行用，纯只读展示）。 */
    private static final Set<String> AUTO = ConcurrentHashMap.newKeySet();

    /**
     * 【修654 · 2026-10-29】**每类只算一次**的意图缓存。
     *
     * <p>为什么必须加：本局 193 条 sealClasses × 1145 次护栏判定 ⇒ {@link #isUserIntent} 每次都把
     * 193 个条目 {@code trim().replace().toLowerCase()} 再 {@code contains} 一遍 —— 22 万次临时字符串，
     * 在类加载/重转换的 JVM 回调里做，纯属白烧 CPU。判定输入只有「类名 + 当前授权集合」，
     * 同一个类在一次 transform 里不会变 ⇒ 预计算一次即可，语义完全不变。
     *
     * <p>失效条件：授权来源（CONFIGURED/APPROVED）变化才可能改变结果。自动判据往
     * {@code sealClasses} 里加条目**不会**改变结果（自动条目本来就不在来源集合里），但列表长度会变；
     * 为了防"批准条目先登记、列表后追加"的窗口，缓存同时记 entries.size()，长度变了就重算。
     * 最坏情况只是多算一次，不会给出旧结论。
     */
    private static final Map<String, CachedIntent> INTENT_CACHE = new ConcurrentHashMap<String, CachedIntent>();
    private static final AtomicLong INTENT_REVISION = new AtomicLong();
    private static final AtomicLong INTENT_COMPUTES = new AtomicLong();
    private static final int INTENT_CACHE_MAX = 8192;

    /** 本局真正命中过（被某个类匹配到）的批准条目（归一化）。体检用，纯只读。 */
    private static final Set<String> APPROVED_HIT = ConcurrentHashMap.newKeySet();
    /** 命中的批准条目里，至少有一个类是实体类的（归一化）。体检用，纯只读。 */
    private static final Set<String> APPROVED_ENTITY = ConcurrentHashMap.newKeySet();

    private static final class CachedIntent {
        final long revision;
        final int entriesSize;
        final boolean value;
        final String hitEntry;

        CachedIntent(long revision, int entriesSize, boolean value, String hitEntry) {
            this.revision = revision;
            this.entriesSize = entriesSize;
            this.value = value;
            this.hitEntry = hitEntry;
        }
    }

    private SealProvenance() {
    }

    /** 归一化：小写 + 点号转斜杠。与 {@link NameMatch#norm} 同口径。 */
    private static String norm(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim().replace('.', '/').toLowerCase(Locale.ROOT);
        int hash = t.indexOf('#');
        return hash >= 0 ? t.substring(0, hash) : t;
    }

    /** 【配置载入期】**配置文件里写死的**条目 ⇒ 记为用户意图。 */
    static void noteConfigured(String entry) {
        String n = norm(entry);
        if (n.length() >= 3) {
            CONFIGURED.add(n);
        }
    }

    /**
     * 【配置载入期】把整份配置里的 sealClasses 重建成"配置写死的"集合。
     *
     * <p>★必须在载入时就做★：这份配置对象之后会被自动判据塞满，
     * 等到护栏去问的时候已经分不清谁是谁了。
     */
    static void snapshotConfigured(java.util.Collection<String> entries) {
        CONFIGURED.clear();
        INTENT_CACHE.clear();
        INTENT_REVISION.incrementAndGet();
        if (entries == null) {
            return;
        }
        for (String e : entries) {
            noteConfigured(e);
        }
    }

    /** 【运行期】**界面批准**的条目 ⇒ 算用户意图（用户真的点过按钮）。 */
    static void noteApprovedByUser(String entry) {
        String n = norm(entry);
        if (n.length() >= 3 && APPROVED.add(n)) {
            INTENT_REVISION.incrementAndGet();
        }
    }

    /** 【运行期】**自动判据**加进来的条目 ⇒ 只记账，**不算**用户意图。 */
    static void noteAuto(String entry, String reason) {
        String n = norm(entry);
        if (n.length() >= 3 && !CONFIGURED.contains(n)) {
            AUTO.add(n);
        }
    }

    /**
     * 【修650】撤销一条"用户意图"。
     *
     * <p>为什么不撤不行（L-27 同族）：{@code terminalbane-approved.txt} 里的条目被删掉之后，
     * {@link Proposals#revokeGone} 会把它从 {@code sealClasses} 撤掉，但如果这里的标记还在，
     * 下一轮它万一被自动判据重新加回名单 —— 就又会冒充"用户意图"被护栏放行。
     * 撤销必须是**彻底的**：名单与来源标记一起撤。
     *
     * @return true = 这条确实在配置/批准里（被撤掉了）
     */
    static boolean forgetUserIntent(String entry) {
        String n = norm(entry);
        if (n.length() < 3) {
            return false;
        }
        if (APPROVED.remove(n)) {
            AUTO.remove(n);
            APPROVED_HIT.remove(n);
            APPROVED_ENTITY.remove(n);
            INTENT_CACHE.clear();
            INTENT_REVISION.incrementAndGet();
            AgentLog.warn("[修652 撤销批准来源] " + entry + " 批准已撤（配置自身的来源独立保留）");
            return true;
        }
        return false;
    }

    /**
     * 这个类是不是**用户意图**点名。
     *
     * @param classSlash 类的斜杠名
     * @param entries    当前的 sealClasses（**混的**，用来做匹配但不用来判来源）
     * @return true 仅当命中的条目**来自配置文件或界面批准**
     */
    static boolean isUserIntent(String classSlash, java.util.Collection<String> entries) {
        return userIntentHit(classSlash, entries) != null;
    }

    /**
     * 【修654】返回命中的**来源条目原文**（没命中 ⇒ null）。
     *
     * <p>和 {@link #isUserIntent} 同一判据，只是把"命中了哪一条"带出来给体检/日志用；
     * 顺手记录该批准条目本局命中过（纯计数，不参与裁决）。
     */
    static String userIntentHit(String classSlash, java.util.Collection<String> entries) {
        try {
            String cls = norm(classSlash);
            if (cls.isEmpty() || entries == null) {
                return null;
            }
            for (String raw : entries) {
                String e = norm(raw);
                if (e.length() < 3) {
                    continue;
                }
                boolean hit = e.endsWith("*") ? cls.startsWith(e.substring(0, e.length() - 1))
                        : cls.contains(e);
                if (hit && (CONFIGURED.contains(e) || APPROVED.contains(e))) {
                    if (APPROVED.contains(e)) {
                        APPROVED_HIT.add(e);
                    }
                    return raw;
                }
            }
            return null;
        } catch (Throwable t) {
            return null;   // 【修650】判据出错 ⇒ **不算**用户意图（护栏继续拦，安全侧）
        }
    }

    /**
     * 【修654】**每类只算一次**的 {@link #isUserIntent}。
     *
     * <p>调用点：{@code BytecodeEditor} 在类级预计算一次，{@code processMethod} 的所有方法共用结果。
     * 语义与 {@link #isUserIntent} 完全相同；缓存只按「类名 + 授权版本 + entries.size()」失效，
     * 任何授权集合变化都会 bump 版本并清空缓存（见 {@link #noteApprovedByUser} 等）。
     */
    static boolean isUserIntentCached(String classSlash, java.util.Collection<String> entries) {
        try {
            String cls = norm(classSlash);
            if (cls.isEmpty() || entries == null) {
                return false;
            }
            long rev = INTENT_REVISION.get();
            int size = entries.size();
            CachedIntent c = INTENT_CACHE.get(cls);
            if (c != null && c.revision == rev && c.entriesSize == size) {
                return c.value;
            }
            String hit = userIntentHit(cls, entries);
            INTENT_COMPUTES.incrementAndGet();
            if (INTENT_CACHE.size() > INTENT_CACHE_MAX) {
                INTENT_CACHE.clear();
            }
            INTENT_CACHE.put(cls, new CachedIntent(rev, size, hit != null, hit));
            return hit != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修654】缓存里这个类命中的来源条目（仅诊断；没有 ⇒ null）。 */
    static String cachedHitEntry(String classSlash) {
        try {
            CachedIntent c = INTENT_CACHE.get(norm(classSlash));
            return c == null ? null : c.hitEntry;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 【修654 · 批准来源体检】记录"某个批准条目命中了一个类，这个类是不是实体类"。
     *
     * <p>只读统计：不改变授权、不删条目、不影响护栏裁决。给 {@code SealAudit} 的自证行用。
     */
    static void noteApprovedClassSeen(String entry, boolean entity) {
        try {
            String n = norm(entry);
            if (n.length() < 3 || !APPROVED.contains(n)) {
                return;
            }
            APPROVED_HIT.add(n);
            if (entity) {
                APPROVED_ENTITY.add(n);
            }
        } catch (Throwable ignored) {
            /* 允许：这里只做只读体检统计，失败绝不能影响授权判定 */
        }
    }

    /** 【修654】批准条目数（归一化去重）。 */
    static int approvedCount() {
        return APPROVED.size();
    }

    /** 【修654】本局命中过的批准条目数（归一化去重）。 */
    static int approvedHitCount() {
        return APPROVED_HIT.size();
    }

    /** 【修654】命中的批准条目里，至少命中过一个实体类的条数。 */
    static int approvedEntityCount() {
        return APPROVED_ENTITY.size();
    }

    /** 【修654】本局已算过多少次意图（自证缓存真的生效：一个类 N 个方法应只 +1）。 */
    static long intentComputations() {
        return INTENT_COMPUTES.get();
    }

    /** 【测试/自检】配置里到底有几条是用户写的。 */
    static int configuredCount() {
        return CONFIGURED.size();
    }

    /** 【测试/自检】自动判据加过几条。 */
    static int autoCount() {
        return AUTO.size();
    }

    /** 【测试用】清空（不带 tb.stateDir 的测试会互相串）。 */
    static void reset() {
        CONFIGURED.clear();
        APPROVED.clear();
        AUTO.clear();
        APPROVED_HIT.clear();
        APPROVED_ENTITY.clear();
        INTENT_CACHE.clear();
        INTENT_REVISION.incrementAndGet();
        INTENT_COMPUTES.set(0L);
    }

    /** 自检行用的摘要。 */
    static String summary() {
        return "封印来源=配置" + CONFIGURED.size() + "条/自动" + AUTO.size() + "条"
                + "｜批准=" + APPROVED.size() + "条/本局命中=" + APPROVED_HIT.size() + "条";
    }
}
