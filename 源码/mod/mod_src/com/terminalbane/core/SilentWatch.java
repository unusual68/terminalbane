package com.terminalbane.core;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修331-H · 静默异常收敛（可视化优先）】
 *
 * <p>定因：全工程 {@code catch (Throwable ignored) {}} 存量 **1283 处**（TBAgent 82 / Suppressor 77 /
 * EntityPurge 64 / BaneCore 55 / DeepCleanup 50 / BaneGuard 50 / AgentConfig 50 / HookBridge 46 …）。
 * 一次性全改**不可控**（会改变大量防线的失败语义：很多点是「尽力而为，失败就跳过」的刻意设计）。
 * 所以本类先解决**最要命的一半**：让「被吞掉的异常」**可计数、可看见** ——
 *
 * <ul>
 *   <li>关键路径逐步把 {@code catch (Throwable ignored) {}} 换成
 *       {@code catch (Throwable t) { SilentWatch.note("点位名", t); }}（**语义完全不变**：依旧吞掉、依旧继续）；</li>
 *   <li>计数与最近条目经 {@link AgentLedger} 出现在**自检行**与 **K 菜单页 11**
 *       ⇒ {@code >0} 就说明「有链在静默失败」，不必翻日志。</li>
 * </ul>
 *
 * <p>节流：同一「点位名」最多每 5 秒记一次日志（计数照加），避免刷屏。
 */
public final class SilentWatch {

    private static final AtomicLong COUNT = new AtomicLong();
    private static final Map<String, Integer> BY_WHERE = new ConcurrentHashMap<String, Integer>();
    private static final Map<String, Long> LOG_AT = new ConcurrentHashMap<String, Long>();
    private static final List<String> RECENT = new java.util.ArrayList<String>();

    // ── 【CR85e · 带因定因】每一轮评分提升里的「可观测」第一刀 ────────────────────────
    //   背景：实机只看到 EntityPurge=439，但 439 是**几十个 catch 共用的桶名**，不知道抛什么、
    //   不知道哪一行。现在每个 tag 第一次出现时留一份「异常类 + 栈顶 8 帧」，之后只计数
    //   （热路径成本不变：一次 containsKey），内存有界：每 tag 一份、最多 64 个 tag。
    private static final int MAX_TAGS = 256;      // 点位名已按方法细分（EntityPurge#onServerTick 这类），64 会不够
    private static final int STACK_FRAMES = 8;
    private static final int DETAIL_MAX_CHARS = 260; // 上限 ≈ 256 条 × 260 字符 ≈ 65KB，够小且有界
    private static final Map<String, String> DETAIL = new ConcurrentHashMap<String, String>();
    private static final AtomicLong DROPPED_TAGS = new AtomicLong();
    /**
     * 【修1094】真正抛过异常的点位（{@link #count(String, Throwable)} / {@link #note}）。
     * <p>W31 用「点位计数增量 ≥20」判"守卫被打崩"，但 {@link #count(String)} 也被用于**正常节流计数**
     * （12-03 局实证：{@code KillService#eraseUnverifiedDup} 只是"同 id 5s 内只记一条"的 else 分支，
     * 每 30 秒稳定 +23，被 W31 连续误报成"该守卫每次都抛异常"）。
     * 这里把"抛过异常"和"纯计数"分开，W31 只看前者。
     */
    private static final java.util.Set<String> THROWN = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private SilentWatch() {
    }

    /** 记一次「被吞掉的异常」（语义与 catch(Throwable ignored) 完全一致，只是留痕）。 */
    public static void note(String where, Throwable t) {
        try {
            long n = COUNT.incrementAndGet();
            String key = where == null ? "?" : where;
            if (t != null) {
                THROWN.add(key); // 【修1094】真异常点位，W31 只认这些
                // 【修1102 · 审查 P1-2】mixin 包内的 catch 直接喂给注入器对账：
                //   tag 形如 "mixin:FooMixin#7" ⇒ 记到 FooMixin 的异常桶，
                //   SelfCheck 用「该类进入 - 该类异常」算成功（覆盖全部 handler，无需逐个插 ok）。
                if (key.length() > 6 && key.charAt(0) == 'm' && key.startsWith("mixin:")) {
                    int h = key.indexOf('#', 6);
                    String cls = h > 6 ? key.substring(6, h) : key.substring(6);
                    AppliedMark.errByClass(cls);
                }
            }
            BY_WHERE.merge(key, 1, (a, b) -> a + b); // 【审查P2-6】原子累加：并发下 get+put 会丢更新，漏报"守卫被打崩"
            detail(key, t); // 【CR85e】note 的点位也进定因榜（异常类 + 栈顶）
            String msg = key + " · " + shortOf(t);
            synchronized (RECENT) {
                RECENT.add(msg);
                while (RECENT.size() > 16) {
                    RECENT.remove(0);
                }
            }
            long now = TrustedClock.monoMillis();
            Long last = LOG_AT.get(key);
            if (last == null || now - last > 5000L) {
                LOG_AT.put(key, now);
                try {
                    // 【修1063 可观测性】debug → info：此前 258 个文件接入的留痕体系在生产日志
                    //   （INFO 级）里一条都看不到，"防线为何静默失效"翻日志查不到现场。
                    //   刷屏风险已由上方 5 秒/点位节流兜住（最坏 60 点位 × 12 条/分钟，可接受）。
                    org.apache.logging.log4j.LogManager.getLogger("TerminalBane")
                            .info("[修331 静默异常#" + n + "] " + msg + "（已吞掉，继续）");
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【接手轮 · 2026-10-15】**廉价计数**：只累加计数，不拼字符串、不进最近队列、不打日志。
     *
     * <p>给**逐 tick 的热路径**（Suppressor / EntityPurge 这类）用：那些地方的空 catch 一旦改成
     * {@link #note} 会引入字符串拼接 + 同步队列开销；但"什么都不记"又正是"防线静默失效"的温床。
     * 折中：这里只做两次 ConcurrentHashMap 累加（与 agent 侧 {@code AgentLog.count} 同口径），
     * 计数进 {@link #summary()} / {@link #snapshot()}，需要细节时再用 {@link #note}。
     */
    public static void count(String where) {
        try {
            // 【修895】★纯计数不进"定因榜"★
            //   这里**没有异常对象**，原实现却调 detail(bump(where), null) ⇒ 每个计数点位都会印一条
            //   "[CR85e 静默定因] xxx 首次：无异常对象"，看起来像"发生了静默异常"，实际只是计数器。
            //   17:25 那局的三条假警报（BaneCore.halfGhost / Suppressor#ghostRegister /
            //   HurtLedger.stage2.stillThere）就是这么来的。要异常细节请用 count(where, t)。
            bump(where);
        } catch (Throwable ignored) {
            // 允许：连计数都失败时保持静默（绝不能因为记录把游戏搞崩）
        }
    }

    /**
     * 【CR85e · 带因计数】热路径专用：**必须**把 catch 到的异常传进来。
     *
     * <p>和 {@link #count(String)} 的差别只有一条：这个 tag **第一次**出现时，把
     * 「异常类 + 消息 + 栈顶 8 帧」记下来并 {@code warn} 一次 ⇒ 实机上的
     * {@code EntityPurge=439} 直接能定位到「抛什么 / 哪一行」，不用再猜、不用翻三份日志。
     *
     * <p>成本：第一次 = 一次栈帧读取 + 一行日志；之后 = 一次 {@code containsKey}。
     * 语义与原写法**完全一致**：异常依旧被吞掉、流程依旧继续（只是留下了一份可查的定因）。
     */
    public static void count(String where, Throwable t) {
        try {
            String key = bump(where);
            if (t != null) {
                THROWN.add(key); // 【修1094】只有"带异常"的计数才进 W31 热点
            }
            detail(key, t);
        } catch (Throwable ignored) {
            // 允许：连计数都失败时保持静默（绝不能因为记录把游戏搞崩）
        }
    }

    /** 计数本体（两个入口共用）：返回归一化后的 tag。 */
    private static String bump(String where) {
        COUNT.incrementAndGet();
        String key = where == null ? "?" : where;
        BY_WHERE.merge(key, 1, (a, b) -> a + b); // 【审查P2-6】原子累加，避免并发丢更新
        return key;
    }

    /** 每 tag 只留第一份详情；满了就丢弃并只累加 {@link #droppedTags()}（不无界增长）。 */
    private static void detail(String key, Throwable t) {
        if (key == null || DETAIL.containsKey(key)) {
            return;
        }
        if (DETAIL.size() >= MAX_TAGS) {
            DROPPED_TAGS.incrementAndGet();
            return;
        }
        String text = detailText(t);
        if (DETAIL.putIfAbsent(key, text) != null) {
            return;
        }
        try {
            org.apache.logging.log4j.LogManager.getLogger("TerminalBane")
                    .warn("[CR85e 静默定因] " + key + " 首次：" + text + "（此后同类只计数）");
        } catch (Throwable ignored) {
            // 允许：日志系统不可用时仍要完成计数（绝不能因为记录把游戏搞崩）
        }
    }

    /** 「异常类: 消息 @ 调用点 ← 调用者…」（无异常对象时只记调用栈，从第一个外部帧开始）。 */
    private static String detailText(Throwable t) {
        StringBuilder sb = new StringBuilder(160);
        try {
            if (t != null) {
                sb.append(shortOf(t)).append(" @ ");
            } else {
                sb.append("无异常对象 @ ");
            }
            StackTraceElement[] frames = t == null ? new Throwable().getStackTrace() : t.getStackTrace();
            int from = 0;
            while (t == null && from < frames.length
                    && frames[from].getClassName().startsWith("com.terminalbane.core.SilentWatch")) {
                from++;
            }
            for (int i = from; i < frames.length && i - from < STACK_FRAMES; i++) {
                if (i > from) {
                    sb.append(" ← ");
                }
                sb.append(frames[i].getClassName()).append('.').append(frames[i].getMethodName())
                        .append(':').append(frames[i].getLineNumber());
                if (sb.length() >= DETAIL_MAX_CHARS) {
                    sb.append('…');
                    break;
                }
            }
        } catch (Throwable ignored) {
            // 允许：取栈本身失败时给占位符，绝不反过来抛
            sb.append("?");
        }
        return sb.length() == 0 ? "?" : sb.toString();
    }

    /** 累计次数。 */
    public static long count() {
        return COUNT.get();
    }

    /** 【修365-W31】点位异常计数快照（供 {@code GuardPulse} 做「同一守卫异常率」增量判定）。 */
    public static Map<String, Integer> snapshot() {
        Map<String, Integer> out = new java.util.HashMap<String, Integer>();
        try {
            out.putAll(BY_WHERE);
        } catch (Throwable t) {
            note("SilentWatch.snapshot", t);
        }
        return out;
    }

    /**
     * 【修1094】只含**真抛过异常**的点位快照（W31 用这个）。
     * <p>纯 {@link #count(String)} 的节流计数（如 KillService#eraseUnverifiedDup）不再被误判成"守卫被打崩"。
     */
    public static Map<String, Integer> snapshotThrown() {
        Map<String, Integer> out = new java.util.HashMap<String, Integer>();
        try {
            for (Map.Entry<String, Integer> e : BY_WHERE.entrySet()) {
                if (THROWN.contains(e.getKey())) {
                    out.put(e.getKey(), e.getValue());
                }
            }
        } catch (Throwable t) {
            note("SilentWatch.snapshotThrown", t);
        }
        return out;
    }

    /** 当前异常最多的点位（形如 {@code 点位×次数}；无则空串）。 */
    public static String topTag() {
        try {
            String best = "";
            int bc = 0;
            for (Map.Entry<String, Integer> e : BY_WHERE.entrySet()) {
                Integer v = e.getValue();
                if (v != null && v.intValue() > bc) {
                    bc = v.intValue();
                    best = e.getKey();
                }
            }
            return best.isEmpty() ? "" : best + "×" + bc;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 【CR85e】某 tag 的首次定因详情（异常类 + 栈顶 8 帧）；没记到则空串。 */
    public static String detailOf(String tag) {
        String v = DETAIL.get(tag == null ? "?" : tag);
        return v == null ? "" : v;
    }

    /** 【CR85e】因 tag 上限被丢弃详情的新 tag 数（>0 说明该调大 MAX_TAGS 或先收敛点位名）。 */
    public static long droppedTags() {
        return DROPPED_TAGS.get();
    }

    /**
     * 【CR85e】热点定因榜：按次数降序，每条形如
     * {@code EntityPurge×439 → NullPointerException: … @ com.x.Y.z:53 ← …}。
     *
     * <p>这是给「自检页 / 守卫异常告警」用的一行结论：**次数 + 抛什么 + 哪一行** 同时可见。
     *
     * @param n 最多几条（<=0 时取 1）
     */
    public static String hotspotText(int n) {
        try {
            int lim = n <= 0 ? 1 : n;
            java.util.List<Map.Entry<String, Integer>> all =
                    new java.util.ArrayList<Map.Entry<String, Integer>>(BY_WHERE.entrySet());
            java.util.Collections.sort(all, new java.util.Comparator<Map.Entry<String, Integer>>() {
                @Override
                public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                    int va = a.getValue() == null ? 0 : a.getValue().intValue();
                    int vb = b.getValue() == null ? 0 : b.getValue().intValue();
                    return Integer.compare(vb, va);
                }
            });
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < all.size() && i < lim; i++) {
                Map.Entry<String, Integer> e = all.get(i);
                if (sb.length() > 0) {
                    sb.append(" ｜ ");
                }
                sb.append(e.getKey()).append('×').append(e.getValue()).append(" → ")
                        .append(shorten(detailOf(e.getKey())));
            }
            if (DROPPED_TAGS.get() > 0 && sb.length() > 0) {
                sb.append(" ｜ 另有 ").append(DROPPED_TAGS.get()).append(" 个点位未记详情（上限 ")
                        .append(MAX_TAGS).append("）");
            }
            return sb.toString();
        } catch (Throwable t) {
            note("SilentWatch.hotspotText", t);
            return "";
        }
    }

    /** 【CR87b】紧凑 topN：只给"点位×次数"，不带异常详情（给一屏体检用，避免一行 600 字）。 */
    public static String topTags(int n) {
        try {
            int lim = n <= 0 ? 1 : n;
            java.util.List<Map.Entry<String, Integer>> all =
                    new java.util.ArrayList<Map.Entry<String, Integer>>(BY_WHERE.entrySet());
            java.util.Collections.sort(all, new java.util.Comparator<Map.Entry<String, Integer>>() {
                @Override
                public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                    int va = a.getValue() == null ? 0 : a.getValue().intValue();
                    int vb = b.getValue() == null ? 0 : b.getValue().intValue();
                    return Integer.compare(vb, va);
                }
            });
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < all.size() && i < lim; i++) {
                Map.Entry<String, Integer> e = all.get(i);
                if (sb.length() > 0) {
                    sb.append('、');
                }
                sb.append(e.getKey()).append('×').append(e.getValue());
            }
            return sb.toString();
        } catch (Throwable t) {
            note("SilentWatch.topTags", t);
            return "";
        }
    }

    private static String shorten(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= 120 ? s : s.substring(0, 120) + "…";
    }

    /** 一行摘要（可视面用）：{@code 静默异常=N（最近：点位 · 异常类）}。 */
    public static String summary() {
        try {
            long n = COUNT.get();
            if (n == 0L) {
                return "静默异常=0";
            }
            String last = "";
            synchronized (RECENT) {
                if (!RECENT.isEmpty()) {
                    last = RECENT.get(RECENT.size() - 1);
                }
            }
            return "静默异常=" + n + "（最近：" + last + "）";
        } catch (Throwable t) {
            return "静默异常=?";
        }
    }

    private static String shortOf(Throwable t) {
        try {
            if (t == null) {
                return "null";
            }
            String m = t.getMessage();
            String cn = t.getClass().getSimpleName();
            if (m == null || m.length() == 0) {
                return cn;
            }
            if (m.length() > 60) {
                m = m.substring(0, 60) + "…";
            }
            return cn + ": " + m;
        } catch (Throwable ignored) {
            return "Throwable";
        }
    }
}