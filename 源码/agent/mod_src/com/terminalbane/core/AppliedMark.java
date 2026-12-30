package com.terminalbane.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 防线 APPLIED 自证（第32轮修246）——专治「静默失败」的第二层。
 * <p>
 * 三层区分（缺一层都可能骗过人眼）：
 * <ol>
 *   <li><b>没挂上</b>：mixin 注入失败 ⇒ 由 {@code defaultRequire: 1} 报错 + SelfCheck 挂载对账点名；</li>
 *   <li><b>挂了没跑</b>：注入成功但 handler 从未被调用 ⇒ 本类记账为 0 命中；</li>
 *   <li><b>真跑过</b>：handler 首次进入时 {@link #hit} 打标，日志留一行 <code>[APPLIED] …</code>。</li>
 * </ol>
 * 历史教训：修228 瞄错方法、闸门"存在但从未生效"——存在性证明不了有效性，
 * 必须有"确实执行过"的证据链。每个 mixin handler 首行打标，就是这证据链的落点。
 */
public final class AppliedMark {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** id（mixin#handler）→ 命中计数。 */
    private static final Map<String, AtomicLong> HITS = new ConcurrentHashMap<>();

    /** 【修1101 · 审查 P1-2】进入 → 成功 / 异常 双计数：
     *  旧 {@link #hit} 只证明"进入过"，handler 内部抛异常时日志仍是 [APPLIED]，
     *  看起来"跑了"其实"每次都炸"。这两个表让"跑成功"和"跑炸了"分开。 */
    private static final Map<String, AtomicLong> OKS = new ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> ERRS = new ConcurrentHashMap<>();
    /** 【修1102 · 审查 P1-2】**按 mixin 类**聚合的异常计数：key = mixin 简单类名。
     *  <p>为什么要这一层：{@link #hit} 的 id 是 {@code 类#handler}，而 mixin 包里的 catch 只知道
     *  「我这一处 catch 属于哪个类」（{@code SilentWatch} 的 tag 形如 {@code mixin:FooMixin#7}）。
     *  有了这两张表就能算「该类进入 N 次 / 抛异常 M 次 ⇒ 成功 N-M」——**无需给 196 个 handler
     *  逐个插 ok()**，且新加 handler 自动纳入统计（不会漏）。 */
    private static final Map<String, AtomicLong> ERRS_BY_CLASS = new ConcurrentHashMap<>();

    /**
     * 【审查P3-2】注入点命中自检：把"命中 handler 种类数"从二值（有/无）升级成连续量。
     * 每次 summary() 把本轮命中种类数写进状态文件；若低于上一次的 95%，说明有若干注入点
     * 静默失效（MC/Forge 补丁改了 SRG 名、require=0 吞掉失败等），游戏照常启动但防线缺角。
     * 只对"种类数"设阈值，不对绝对次数（随玩法波动），避免误报。
     *
     * <p>【20261224】世界就绪门槛：标题界面/进世界前只有极少数客户端 mixin 触发过（实测 6/98），
     * 与上次"世界内"基线不可比，既会误报、又会把基线覆盖成 6。现在未就绪时只输出事实计数，
     * 不告警、不读/写基线；等服务端就绪（{@link ReadyGate#ready()}）后再核对并写基线。
     */
    private static final String HIT_KINDS_FILE = "terminalbane-applied-hit-kinds.txt";
    private static final double HIT_KINDS_RATIO = 0.95;

    /** 【20261224】漂移核对/基线写入是否已到"世界就绪"阶段（标题界面/加载/未进世界 ⇒ false）。 */
    private static boolean worldReadyForDrift() {
        try {
            return ReadyGate.ready();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private AppliedMark() {
    }

    /** 【审查P3-2】读上次启动记录的命中种类数（无文件/读不懂 ⇒ -1，视为无基线）。 */
    private static long readLastHitKinds() {
        try {
            java.io.File f = StateDir.file(HIT_KINDS_FILE);
            if (f == null || !f.isFile()) {
                return -1L;
            }
            String s = new String(java.nio.file.Files.readAllBytes(f.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            return Long.parseLong(s);
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    /** 【审查P3-2】写回本轮命中种类数（失败不影响主流程）。 */
    private static void writeHitKinds(long kinds) {
        try {
            java.io.File f = StateDir.file(HIT_KINDS_FILE);
            if (f == null) {
                return;
            }
            java.nio.file.Files.write(f.toPath(), Long.toString(kinds).getBytes(
                    java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            /* 允许：基线写不进去只影响下次自检 */
        }
    }

    /** 【修1102】从 id（{@code 类#handler}）取类名部分；无 {@code #} 时返回原串。 */
    private static String classOf(String id) {
        if (id == null) {
            return "?";
        }
        int h = id.indexOf('#');
        if (h <= 0) {
            return id;
        }
        String c = id.substring(0, h);
        int dot = c.lastIndexOf('.');
        return dot >= 0 ? c.substring(dot + 1) : c;
    }

    /** 【修1102】mixin 包内某处 catch 真抛了异常（由 {@link SilentWatch} 自动调用）。 */
    public static void errByClass(String mixinClass) {
        bump(ERRS_BY_CLASS, mixinClass == null || mixinClass.length() == 0 ? "?" : mixinClass);
    }

    private static void bump(Map<String, AtomicLong> map, String id) {
        try {
            AtomicLong c = map.get(id);
            if (c == null) {
                AtomicLong fresh = new AtomicLong();
                AtomicLong prev = map.putIfAbsent(id, fresh);
                c = (prev != null) ? prev : fresh;
            }
            c.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

    /** handler 正常走完一次（在方法末尾调用；与 {@link #hit} 配对）。 */
    public static void ok(String id) {
        bump(OKS, id);
    }

    /** handler 抛异常（在 catch 里调用；只记计数，不重复打日志）。 */
    public static void err(String id, Throwable t) {
        bump(ERRS, id);
    }

    public static long okCount(String id) {
        AtomicLong c = OKS.get(id);
        return c == null ? 0L : c.get();
    }

    public static long errCount(String id) {
        AtomicLong c = ERRS.get(id);
        return c == null ? 0L : c.get();
    }

    /** 【修1101】一行对账：进入 / 成功 / 异常（异常>0 的点位点名，最多 3 个）。
     *  <p>【修1102 · 审查 P1-2】成功数不再依赖逐步插桩的 {@link #ok}：
     *  按类聚合 {@code 进入 - 异常}（异常来自 mixin 包内 catch 的 {@link #errByClass}），
     *  因此**每一个**有 {@link #hit} 的 handler 都被覆盖；{@link #ok} 仍保留给新代码做精确统计。 */
    public static String summary() {
        try {
            long enter = 0L;
            long okExplicit = 0L;
            long err = 0L;
            long kindCount = 0L; // 【审查P3-2】本轮"命中过的 handler 种类数"
            // 按类聚合 hit（每 30 秒一次、≤200 个 key，成本可忽略；hot path 不加表）
            Map<String, Long> hitByClass = new java.util.HashMap<String, Long>();
            for (Map.Entry<String, AtomicLong> e : HITS.entrySet()) {
                long v = e.getValue().get();
                if (v > 0L) {
                    kindCount++; // 【审查P3-2】只数"击中过"的种类，不数次数
                }
                enter += v;
                String c = classOf(e.getKey());
                Long prev = hitByClass.get(c);
                hitByClass.put(c, Long.valueOf((prev == null ? 0L : prev.longValue()) + v));
            }
            for (AtomicLong c : OKS.values()) {
                okExplicit += c.get();
            }
            // 成功 = Σ max(0, 该类进入 - 该类异常)；再加上显式 ok（不重复计入已按类配对的部分）
            long ok = 0L;
            for (Map.Entry<String, Long> e : hitByClass.entrySet()) {
                AtomicLong ec = ERRS_BY_CLASS.get(e.getKey());
                long errC = ec == null ? 0L : ec.get();
                long good = e.getValue().longValue() - errC;
                ok += good > 0L ? good : 0L;
            }
            StringBuilder bad = new StringBuilder();
            int n = 0;
            for (Map.Entry<String, AtomicLong> e : ERRS_BY_CLASS.entrySet()) {
                long v = e.getValue().get();
                if (v <= 0L) {
                    continue;
                }
                err += v;
                if (n++ < 3) {
                    bad.append(bad.length() > 0 ? "、" : "").append(e.getKey()).append('=').append(v);
                }
            }
            // 显式 err（id 级，旧路径）：没有对应类聚合时不重复计入
            for (Map.Entry<String, AtomicLong> e : ERRS.entrySet()) {
                long v = e.getValue().get();
                if (v > 0L && !ERRS_BY_CLASS.containsKey(classOf(e.getKey()))) {
                    err += v;
                }
            }
            // 【审查P3-2】注入点命中种类数 vs 上次启动基线：低于 95% ⇒ 有注入点静默失效
            // 【20261224】标题界面/未进世界阶段先不告警也不写基线：此时客户端只触发过个位数 mixin（实测 6/98），
            //   拿它和上次"世界内"基线比必然误报；若把 6 写回基线，之后世界内的真实下降也发现不了。
            //   现在只在世界就绪后核对/写基线；未就绪时 summary 行仍保留"命中种类N"事实计数（仅加延后标注）。
            String driftNote = "";
            if (worldReadyForDrift()) {
                long last = readLastHitKinds();
                if (last > 0L && kindCount > 0L && kindCount < last * HIT_KINDS_RATIO) {
                    driftNote = " ⚠命中种类" + kindCount + "/" + last + " 跌破95%⇒疑有注入点静默失效";
                    LOG.warn("[TerminalBane][审查P3-2] 注入点命中种类 {} < 上次 {} 的95% ⇒ 疑有 mixin 静默失效（查 SRG 名/require=0）",
                            kindCount, last);
                    SilentWatch.count("AppliedMark.hitKindsDrift");
                }
                if (kindCount > 0L) {
                    writeHitKinds(kindCount);
                }
            } else {
                // 标题界面/加载中/未进世界：只延后，不报警、不覆盖基线（避免把 6 写成新基线）
                driftNote = "（未进世界：命中种类漂移核对与基线写入延后）";
            }
            return "注入器对账=进入" + enter + "/成功" + ok + "/异常" + err
                    + "/命中种类" + kindCount
                    + (okExplicit > 0L ? "/显式成功" + okExplicit : "")
                    + (bad.length() > 0 ? "（" + bad + "…）" : "")
                    + driftNote;
        } catch (Throwable t) {
            return "注入器对账=?";
        }
    }

    /** handler 首行打标：记一次命中；首次命中打一行 [APPLIED] 自证日志（每 id 只打一次）。 */
    public static void hit(String id) {
        try {
            // [626-CQ] Hot path: this runs from 96 mixin injection points, i.e. on every
            // hooked call. computeIfAbsent() takes a bin lock and allocates a lambda each
            // time, so use a plain get() fast path and only allocate on the first miss.
            AtomicLong c = HITS.get(id);
            if (c == null) {
                AtomicLong fresh = new AtomicLong();
                AtomicLong prev = HITS.putIfAbsent(id, fresh);
                c = (prev != null) ? prev : fresh;
            }
            if (c.incrementAndGet() == 1L) {
                LOG.info("[TerminalBane] [APPLIED] {}", id);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【车45EJ ·修600】取某 handler 的命中计数（自证/冻结判据用）。 */
    public static long count(String id) {
        try {
            AtomicLong c = HITS.get(id);
            return c == null ? 0L : c.get();
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 该 id 是否真跑过。 */
    public static boolean fired(String id) {
        AtomicLong c = HITS.get(id);
        return c != null && c.get() > 0L;
    }

    /** 已自证（真跑过）的注入器个数。 */
    public static int firedCount() {
        int n = 0;
        for (AtomicLong c : HITS.values()) {
            if (c.get() > 0L) {
                n++;
            }
        }
        return n;
    }
}
