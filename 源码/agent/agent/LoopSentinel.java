package com.terminalbane.agent;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修412 · 取长补短】我方**循环哨兵**（吸收外部模组 1.1 {@code core/LoopController} +
 * {@code InfiniteLoopInterceptor} 的计数/阈值设计，改成我方"防自己冻结"的用法）。
 *
 * <p><b>对手的原技</b>：外部模组有一个 {@code LoopController}（{@code GLOBAL_ENABLED} +
 * {@code METHOD_SWITCHES} + {@code LOOP_COUNTERS}），配 {@code InfiniteLoopInterceptor} 往方法里插
 * {@code shouldBreakLoop(类,方法)}——**对指定方法限次，超了就退出**（它用它防别人卡死它）。
 *
 * <p><b>我方吸收（补短）</b>：我方巡检/扫描是**热点循环**（逐个已加载类、逐个 transformer、
 * 逐个实体…），一旦某个坏类把单次循环撑到百万次，就会**把我方自己拖成冻结**（修339-W7 冻结哨兵
 * 只能事后报警）。本类给这些循环一个**主动闸**：
 * <pre>
 *   for (X x : xs) {
 *       if (LoopSentinel.guard("InjectSweep.pass")) break;   // 超限 ⇒ 直接收工，下一轮再来
 *       ...
 *   }
 * </pre>
 *
 * <p><b>与外部模组的区别（诚实）</b>：
 * <ul>
 *   <li>它靠**字节码插桩**（能掐别人的循环）；我方本类是**协作式**——只对"我方主动调用 guard 的循环"
 *       生效，**掐不了第三方方法里的死循环**（那需要自研 back-edge 插桩器，本车不做，见卡里的遗留）；</li>
 *   <li>默认**未 arm 的 id 一律放行（零开销）**，只有显式 {@link #arm(String, long)} 后才计数——
 *       避免"哨兵自己变成性能问题"（修404 的 O(N²) 教训）。</li>
 * </ul>
 */
public final class LoopSentinel {

    /** 已 arm 的 id → 次数上限。 */
    private static final Map<String, Long> ARMED = new ConcurrentHashMap<String, Long>();
    /** id → [窗口内计数, 窗口起点毫秒]。 */
    private static final Map<String, long[]> COUNTERS = new ConcurrentHashMap<String, long[]>();
    /** 全局开关（一键关掉所有哨兵）。 */
    private static volatile boolean enabled = true;
    /** 默认窗口：1 秒。 */
    private static final long WINDOW_MS = 1000L;
    /** 累计 bail 次数（= 救回来的卡死循环次数）。 */
    public static final AtomicLong BAILS = new AtomicLong();
    private static final Set<String> BAILED_IDS = Collections.synchronizedSet(new HashSet<String>());
    public static volatile String last = "未触发";

    private LoopSentinel() {
    }

    /** arm 一个循环（默认上限 20 万次/秒；这是"真卡死"的量级，正常巡检远达不到）。 */
    public static void arm(String id) {
        arm(id, 200_000L);
    }

    /** arm 一个循环并指定上限。 */
    public static void arm(String id, long limitPerSecond) {
        if (id == null) {
            return;
        }
        ARMED.put(id, Long.valueOf(limitPerSecond <= 0L ? 200_000L : limitPerSecond));
    }

    /** 撤掉（恢复零开销）。 */
    public static void disarm(String id) {
        ARMED.remove(id);
        COUNTERS.remove(id);
    }

    /** 一键关闭/开启全部哨兵。 */
    public static void setEnabled(boolean v) {
        enabled = v;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static boolean isArmed(String id) {
        return ARMED.containsKey(id);
    }

    /**
     * 循环内调用：true = **该收工了**（超限），调用方应立刻 {@code break}/{@code return}。
     *
     * <p>未 arm 的 id ⇒ 恒 false（零开销路径，只有一次 ConcurrentHashMap.get）。
     */
    public static boolean guard(String id) {
        if (!enabled || id == null) {
            return false;
        }
        Long limit = ARMED.get(id);
        if (limit == null) {
            return false;
        }
        long now = TrustedClock.monoMillis();
        long[] cell = COUNTERS.get(id);
        if (cell == null) {
            cell = new long[]{0L, now};
            COUNTERS.put(id, cell);
        }
        // 窗口滚动
        if (now - cell[1] >= WINDOW_MS) {
            cell[0] = 0L;
            cell[1] = now;
        }
        cell[0]++;
        if (cell[0] > limit.longValue()) {
            BAILS.incrementAndGet();
            if (BAILED_IDS.add(id)) {
                AgentLog.warn("[修412 循环哨兵] " + id + " 单窗口迭代超 " + limit
                        + " 次 ⇒ 已令其收工（防我方自冻结；下一窗口自动复位）");
            }
            cell[0] = 0L; // 复位，避免每轮都报
            cell[1] = now;
            last = id + " 超 " + limit;
            return true;
        }
        return false;
    }

    /**
     * 【修413】插桩探针落点：由 {@link LoopWeaver} 在每个**回边**前插入调用（无分支、不改语义）。
     *
     * <p>只做三件事：①按 id 计数（窗口 1 秒）；②超阈值 ⇒ 记入 {@link #HOT} 并**只报一次**；
     * ③**不抛异常、不跳转**——真正"掐死"交给既有刀（我方 {@code AllReturn.silence}），
     * 这样插桩器永远不承担"安全退出"的高危语义。
     */
    public static void probe(String id) {
        if (!enabled || id == null) {
            return;
        }
        long now = TrustedClock.monoMillis();
        long[] cell = COUNTERS.get(id);
        if (cell == null) {
            cell = new long[]{0L, now};
            COUNTERS.put(id, cell);
        }
        if (now - cell[1] >= WINDOW_MS) {
            cell[0] = 0L;
            cell[1] = now;
        }
        cell[0]++;
        long limit = HOT_LIMIT;
        if (cell[0] > limit) {
            BAILS.incrementAndGet();
            if (BAILED_IDS.add(id)) {
                HOT.add(id);
                writeHotLedger(id, cell[0]);
                AgentLog.warn("[修413 回边探针] " + id + " 单窗口迭代超 " + limit
                        + " 次 ⇒ 判" + "为死循环热点（已记入 HOT 并落台账，等 mod 侧 LoopHotArbiter 封印）");
            }
            cell[0] = 0L;
            cell[1] = now;
            last = id + " 超 " + limit;
        }
    }

    /** 超阈值（默认）：5,000,000 次/秒 —— 正常代码绝无可能，只有真死循环。 */
    private static volatile long HOT_LIMIT = 5_000_000L;

    /** 设为死循环热点的 id（策略层据此调用 AllReturn.silence）。 */
    public static final Set<String> HOT = Collections.synchronizedSet(new HashSet<String>());

    public static void setHotLimit(long v) {
        if (v > 0L) {
            HOT_LIMIT = v;
        }
    }

    /** 【修414】热点台账（mod 侧 LoopHotArbiter 读它 ⇒ AllReturn.silence；文件桥，跨类加载域）。 */
    private static final String HOT_LEDGER = "/storage/emulated/0/FCL/terminalbane-loop-hot.log";
    private static final Set<String> HOT_WRITTEN = Collections.synchronizedSet(new HashSet<String>());

    /** 落一行热点台账：{@code MM-dd HH:mm:ss | <id> | 超<N>次}。 */
    private static void writeHotLedger(String id, long n) {
        try {
            if (!HOT_WRITTEN.add(id)) {
                return;
            }
            String line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss")
                    .format(new java.util.Date()) + " | " + id + " | 超" + n + "次";
            java.io.FileWriter fw = new java.io.FileWriter(HOT_LEDGER, true);
            try {
                fw.write(line + "\n");
            } finally {
                fw.close();
            }
        } catch (Throwable t) { AgentLog.count("LoopSentinel 静默异常");
        }
    }

    /** 当前窗口计数（供体检/离线测）。 */
    public static long countOf(String id) {
        long[] cell = COUNTERS.get(id);
        return cell == null ? 0L : cell[0];
    }

    /** 统计一行。 */
    public static String summaryLine() {
        long b = BAILS.get();
        if (b <= 0L) {
            return "";
        }
        return "｜修412 循环哨兵 bail " + b + " 次（最近：" + last + "）";
    }
}