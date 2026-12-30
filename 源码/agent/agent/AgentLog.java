package com.terminalbane.agent;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * TerminalBane javaagent 的极简日志（不能依赖游戏日志系统，premain 阶段它们还不存在）。
 * <p>
 * 双写：① System.out（会进 FCL 启动器日志）② 文件（默认 /storage/emulated/0/FCL/terminalbane-agent.log）。
 * 全部方法保证不抛异常（agent 不能弄崩游戏）。
 */
public final class AgentLog {

    // [626-CQ] Shared thread-safe formatter. Was: new SimpleDateFormat per log line.
    private static final java.time.format.DateTimeFormatter TS_FMT =
            java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss");

    private static final Object LOCK = new Object();
    /** 【修375】日志路径：默认设备路径；可用系统属性 {@code -Dtb.logFile=…} 覆盖
     *  （用途：build.sh 跑单元测试时把日志写到 build/ 下，**不再污染设备上的 agent 日志**
     *   —— 实机日志里曾出现 357 行 TestFix/PASS/FAIL 噪音，全是我方构建测试写进去的）。
     *  <p>【接手轮 · 2026-10-15】**兜底放行**：设备端 {@code build.sh} 带了 {@code -Dtb.logFile}，
     *  但容器侧 {@code tools/selfcheck.sh} / {@code tools/mutation-test.sh} 漏了 ⇒ 污染复发，
     *  并已造成一条归档定因站在污染证据上（见 {@code 交接材料/事故-证据污染-容器自检写进设备取证文件.md}）。
     *  现在再过一道 {@link TestMode#redirect}：测试态下**强制**改道 /tmp，忘了传参也污染不了实机。 */
    /** 【CR88h】volatile：配置热重载线程 {@link #setFilePath} 写、其余线程读；原来既非 volatile
     *  也不在锁内，改路径后别的线程可能长期看不到（继续写旧文件）。 */
    private static volatile String filePath = TestMode.redirect(
            System.getProperty("tb.logFile", "/storage/emulated/0/FCL/terminalbane-agent.log"));
    private static volatile boolean verbose = false;   // 【审查 P2-5】跨线程可见性
    /** 【第32轮修208】简洁日志：逐类明细折叠为“汇总行”（默认开；排查时设 false 展开）。 */
    private static volatile boolean quietRewrite = true;
    /** 【第32轮修208】折叠计数器（分类 → 次数）。 */
    /** 【修626-BE】★日志预算★：一局最多写这么多行（超出后只计数，不再刷屏）——
     *  实机教训：我新加的 `[修626-BC 永不触碰]` 每跳过一个类打一条 ⇒ 单局上万条，直接把日志刷爆。
     *  这里做成"全局兜底"：任何日志路径超预算都进静默，并每分钟报一次"已静默 N 条"。 */
    private static final java.util.concurrent.atomic.AtomicLong LINES =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SUPPRESSED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final long DEFAULT_BUDGET = 3000L;
    private static volatile long LOG_BUDGET = DEFAULT_BUDGET;
    /** 【修1024 P2-2】安全类 WARN 独立预算：INFO 被刷爆后，自保护/行为追封/回封等 WARN 不能被一起静默。 */
    private static final long WARN_BUDGET = 800L;
    private static final java.util.concurrent.atomic.AtomicLong WARN_LINES =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong WARN_SUPPRESSED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile long LAST_SUPPRESS_REPORT = 0L;

    /** 【修626-BI · 2】自伤回归测试用：被日志预算拦下的条数。 */
    static long suppressedCount() {
        return SUPPRESSED.get();
    }

    /**
     * 【修1024 P2-2】日志预算语义明确化：
     * <ul>
     *   <li>{@code n > 0}：每局上限 = n；</li>
     *   <li>{@code n == 0}：**默认 3000**（旧实现也是 3000，但没写明 ⇒ 配置写 0 的人以为"不限"）；</li>
     *   <li>{@code n < 0}：不限（仅排查用）。</li>
     * </ul>
     * WARN 另有独立预算（见 {@link #overWarnBudget()}），不受 INFO 刷屏影响。
     */
    static void setBudget(long n) {
        if (n > 0L) {
            LOG_BUDGET = n;
        } else if (n < 0L) {
            LOG_BUDGET = Long.MAX_VALUE;
            AgentLog.write("WARN", "[日志预算] logMaxLines<0 ⇒ 不限（仅排查用；正常局请设正数或 0=默认）");
        } else {
            LOG_BUDGET = DEFAULT_BUDGET;
            AgentLog.write("INFO", "[日志预算] logMaxLines=0 ⇒ 采用默认 " + DEFAULT_BUDGET + " 行/局");
        }
    }

    /** 【修1050】审查 P1-15：WARN 静默期的"已静默 N 条"提示节奏。 */
    private static volatile long LAST_WARN_REPORT = 0L;

    /** 【修1024 P2-2】WARN 级独立预算（默认 800/局；INFO 刷爆不影响安全 WARN）。
     *  <p>【修1050】审查 P1-15：超限后**不再永久无声** —— 每 60s 落一条"已静默 N 条"，
     *  否则"transformer 被摘""自愈空转"这些 warn 会在对抗最激烈时整段消失，日志看起来风平浪静。 */
    private static boolean overWarnBudget() {
        try {
            if (WARN_LINES.incrementAndGet() <= WARN_BUDGET) {
                return false;
            }
            WARN_SUPPRESSED.incrementAndGet();
            long now = System.currentTimeMillis();
            if (now - LAST_WARN_REPORT > 60000L) {
                LAST_WARN_REPORT = now;
                WARN_LINES.set(WARN_BUDGET);   // 不越积越多（下一条仍会触发提示）
                write("WARN", "[日志预算] WARN 已达每局 " + WARN_BUDGET + " 条上限 ⇒ 进入静默（已静默 "
                        + WARN_SUPPRESSED.get() + " 条；本条每 60s 一次）");
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1024 P2-2】预算自证行（A2 自检/诊断读）。 */
    static String budgetLine() {
        return "日志预算=" + (LOG_BUDGET == Long.MAX_VALUE ? "不限" : String.valueOf(LOG_BUDGET))
                + "/已静默" + SUPPRESSED.get() + "｜WARN预算=" + WARN_BUDGET
                + "/已静默" + WARN_SUPPRESSED.get();
    }

    /** @return true = 这条日志应被丢弃（超预算）。 */
    private static boolean overBudget() {
        try {
            if (LINES.incrementAndGet() <= LOG_BUDGET) {
                return false;
            }
            SUPPRESSED.incrementAndGet();
            long now = System.currentTimeMillis();
            if (now - LAST_SUPPRESS_REPORT > 60000L) {
                LAST_SUPPRESS_REPORT = now;
                LINES.set(LOG_BUDGET);   // 不越积越多
                // 【审查修复 · P2-03】预算提示必须进文件：原 raw() 只写 stdout，quietRewrite=true 时
                //   取证日志里永远没有“已静默 N 条”。write() 不受预算判定，正好用来落这一条。
                write("WARN", "[日志预算] 已达每局 " + LOG_BUDGET + " 行上限 ⇒ 进入静默（已静默 "
                        + SUPPRESSED.get() + " 条；要全量请把 logMaxLines 调大）");
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void raw(String level, String msg) {
        // 兜底直写（不再走预算判定）
        try {
            if (!quietRewrite) {
                System.out.println("[TerminalBane-Agent] [" + level + "] " + msg);
            }
        } catch (Throwable ignored) {
        }
    }

    private static final Map<String, java.util.concurrent.atomic.AtomicLong> SUMMARY = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicLong LAST_SUMMARY = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final Map<String, Long> LAST_THROTTLE = new HashMap<String, Long>();

    /** 同一 key 的节流窗口：10 秒。 */
    private static final long THROTTLE_MS = 10_000L;
    /** 日志文件超过 1MB 时滚动到 .old。 */
    private static final long MAX_SIZE = 1024 * 1024L;

    /** 【CR88m】常开 writer：之前每行 new FileWriter→write→close，启动期数千行会把 FUSE 打满。
     *  仍然逐行 flush，保持“崩溃前最后一行可见”的取证语义，只省掉 open/close。 */
    private static FileWriter WRITER = null;
    private static String WRITER_PATH = null;

    static {
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                @Override
                public void run() {
                    closeWriter();
                }
            }, "tb-agentlog-close"));
        } catch (Throwable ignored) {
            /* 允许：关不掉 writer 只是少一次 flush */
        }
    }

    private AgentLog() {
    }

    public static synchronized void setFilePath(String path) {
        if (path != null && path.length() > 0) {
            filePath = path;
            closeWriter();
        }
    }

    /** 【修375】只打一次的 INFO（key 去重）：给「已加载类里未命中…（0 个）」这类
     *  **每轮扫描都会重复**的汇总行用 —— 它们在实机日志里贡献了上百行噪音。 */
    public static void infoOnce(String key, String msg) {
        try {
            if (key == null || !ONCE_KEYS.add(key)) {
                return;
            }
        } catch (Throwable ignored) {
        }
        info(msg);
    }

    /** 【修375】已打印过的一次性 key。 */
    private static final java.util.Set<String> ONCE_KEYS =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    /**
     * 【修399 降噪】按 key **限量**的 INFO：同一 key 最多打 {@code LIMIT} 行，之后只累加计数。
     *
     * <p>实测背景：`[修386-W36 隐藏类] 第三方用 defineHiddenClass…` 单局刷出 196+ 行
     * （同一 owner 反复创建隐藏类），把 415KB 日志里的大头占满。改成限量后，
     * 超出的部分进 {@link #summaryText()} 的折叠计数，既不丢信息又不刷屏。
     */
    public static void infoLimited(String key, String msg) {
        try {
            if (key == null) {
                info(msg);
                return;
            }
            java.util.concurrent.atomic.AtomicLong n =
                    LIMITED.computeIfAbsent(key, k -> new java.util.concurrent.atomic.AtomicLong(0L));
            long c = n.incrementAndGet();
            // 【审查修复 · P2-04】先处理“第 LIMIT+1 条”再判超限：原顺序让它永远不可达。
            if (c == LIMITED_LIMIT + 1L) {
                FOLDED_TOTAL.incrementAndGet();
                info("（同类日志已折叠：key=" + key + " 后续只计数）");
                return;
            }
            if (c > LIMITED_LIMIT) {
                FOLDED_TOTAL.incrementAndGet();
                return;
            }
            info(msg);
        } catch (Throwable t) {
            info(msg);
        }
    }

    private static final java.util.Map<String, java.util.concurrent.atomic.AtomicLong> LIMITED =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>();
    private static final int LIMITED_LIMIT = 2;
    private static final java.util.concurrent.atomic.AtomicLong FOLDED_TOTAL =
            new java.util.concurrent.atomic.AtomicLong(0L);

    /** 【修399】降噪统计（被折叠的行数）。 */
    public static long foldedLines() {
        return FOLDED_TOTAL.get();
    }

    public static void setVerbose(boolean v) {
        verbose = v;
    }

    public static boolean isVerbose() {
        return verbose;
    }

    /** 【第32轮修208】简洁日志开关。 */
    public static void setQuietRewrite(boolean v) {
        quietRewrite = v;
    }

    public static boolean isQuietRewrite() {
        return quietRewrite;
    }

    /** 【第32轮修208】计数 + 明细（非简洁模式才写明细行）。 */
    public static void detail(String cat, String msg) {
        count(cat);
        // 【接手轮 · 复核 P2-4】★先判断这条到底会不会写，只有真要写才扣预算★。
        //   原来先判 overBudget() 再看写不写 ⇒ 被**折叠**（quietRewrite 下不写）的明细也照样扣，
        //   3000 次折叠之后 info/warn 全静默（error 不扣）⇒ 关键取证在最需要的时候消失。
        //   修完后与「预算 = 实写行数」一致。
        // 【修313】明细折叠：quietRewrite=true 时默认不写；**verbose=true 时展开**
        //（修309 把 254 条规则刷屏折进 detail 后，诊断时又完全看不到 ⇒ 这里给回一个开关通道，不必改配置文件）
        if (!quietRewrite || verbose) {
            if (overBudget()) {   // 【接手轮】只有"真要写"的这一支才扣预算
                return;
            }
            write("INFO", msg);
        }
    }

    /** 【第32轮修208】累加一个分类计数。 */
    public static void count(String cat) {
        try {
            SUMMARY.computeIfAbsent(cat, k -> new java.util.concurrent.atomic.AtomicLong()).incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

    private static String summaryText() {
        try {
            StringBuilder sb = new StringBuilder();
            appendCount(sb, "class", "改写类");
            appendCount(sb, "fix", "调用点哑火");
            appendCount(sb, "seal", "方法封印");
            appendCount(sb, "sealMixin", "混入封印");
            appendCount(sb, "mixin", "混入哑火");
            appendCount(sb, "skip", "跳过");
            appendCount(sb, "tickSeal", "tick封印");
            appendCount(sb, "restorerSeal", "还原器封印");
            appendCount(sb, "skipReplace", "替换跳过");
            appendCount(sb, "fixfail", "哑火失败");
            appendCount(sb, "lambda244", "可疑合成类哨兵");
            appendCount(sb, "selfJump", "自跳服务启动期豁免");
            appendCount(sb, "infraExempt", "基础设施豁免");
            // 【接手轮 · 2026-10-15】静默异常汇总：热路径的空 catch 已改成 AgentLog.count("silent:<类>")，
            //   这里把它们聚合成 **TOP3**（否则"计数了但没人看见" = 白改）。
            //   读法：`静默=BaneTransformer:12/SealGate:3` = 这两处吞掉的异常次数；长期为 0 说明路径没走到。
            String silent = silentTop();
            if (silent.length() > 0) {
                if (sb.length() > 0) {
                    sb.append("｜");
                }
                sb.append("静默=").append(silent);
            }
            return sb.length() == 0 ? "无" : sb.toString();
        } catch (Throwable t) {
            return "-";
        }
    }

    /** 【接手轮】把 {@code silent:<类>} 类目聚合成 TOP3（"哪个文件的空 catch 最常被触发"）。 */
    private static String silentTop() {
        try {
            java.util.List<String[]> top = new java.util.ArrayList<String[]>();
            for (Map.Entry<String, java.util.concurrent.atomic.AtomicLong> e : SUMMARY.entrySet()) {
                String k = e.getKey();
                if (k == null || !k.startsWith("silent:")) {
                    continue;
                }
                long v = e.getValue().get();
                if (v > 0L) {
                    top.add(new String[]{k.substring(7), String.valueOf(v)});
                }
            }
            if (top.isEmpty()) {
                return "";
            }
            java.util.Collections.sort(top, new java.util.Comparator<String[]>() {
                @Override
                public int compare(String[] a, String[] b) {
                    return Long.compare(Long.parseLong(b[1]), Long.parseLong(a[1]));
                }
            });
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < top.size() && i < 3; i++) {
                if (sb.length() > 0) {
                    sb.append('/');
                }
                sb.append(top.get(i)[0]).append(':').append(top.get(i)[1]);
            }
            if (top.size() > 3) {
                sb.append("…共").append(top.size()).append("处");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static void appendCount(StringBuilder sb, String key, String label) {
        java.util.concurrent.atomic.AtomicLong v = SUMMARY.get(key);
        long n = v == null ? 0L : v.get();
        if (n <= 0L) {
            return;
        }
        if (sb.length() > 0) {
            sb.append("｜");
        }
        sb.append(label).append("×").append(n);
    }

    /** 【第32轮修208】到点就写一条汇总（简洁模式用；默认 120 秒）。 */
    public static void summaryIfDue(long intervalMs) {
        if (!quietRewrite) {
            return;
        }
        long now = TrustedClock.monoMillis();
        long last = LAST_SUMMARY.get();
        if (now - last < intervalMs || !LAST_SUMMARY.compareAndSet(last, now)) {
            return;
        }
        write("INFO", "汇总（本局累计）：" + summaryText() + "（明细折叠：quietRewriteLogs=false 可展开）");
    }

    /** 【第32轮修208】立即写一条汇总。 */
    public static void summaryNow(String tag) {
        write("INFO", "汇总" + (tag == null || tag.isEmpty() ? "" : "·" + tag) + "（本局累计）：" + summaryText());
    }

    public static void info(String msg) {
        if (overBudget()) {
            return;
        }
        write("INFO", msg);
    }

    public static void warn(String msg) {
        // 【修1024 P2-2】走独立 WARN 预算：INFO 刷屏不得把安全告警一起静默
        if (overWarnBudget()) {
            return;
        }
        write("WARN", msg);
    }

    public static void error(String msg, Throwable t) {
        write("ERROR", msg + (t == null ? "" : (" :: " + t)));
    }

    /** 调试细节（verbose 打开时才写）。 */
    public static void debug(String msg) {
        if (verbose) {
            write("DEBUG", msg);
        }
    }

    /** 【修471 降噪】封印闸门折叠计数（首 5 条 + 每 50 条一条）。 */
    private static final java.util.concurrent.atomic.AtomicInteger GATE370 =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 节流日志：同一 key 至少间隔 10 秒才写一条。 */
    public static void throttled(String key, String msg) {
        // 【修1050】审查 P1-15：**先判"是否真要写"，再扣预算**。
        //   旧实现开头就 overBudget() ⇒ 被节流丢掉的那些调用也照扣 INFO 预算
        //   ⇒ 预算被"空转"提前耗光 ⇒ 后面的汇总行（以及对账单）全被静默。
        // 【修471 降噪】封印闸门（gate370:*）不再“一类一条”（实测一局 18 条纯刷屏）：
        //   首 5 条 + 每 50 条一条进度；明细全量仍进 RulesDigest 台账（appendInstantSeal）。
        if (key != null && key.startsWith("gate370:")) {
            int n = GATE370.incrementAndGet();
            if (n > 5 && n % 50 != 0) {
                return;
            }
            if (overBudget()) {
                return;
            }
            write("INFO", "[修370 封印闸门·折叠] 第 " + n + " 次跳过整类封印｜" + msg);
            return;
        }
        long now = TrustedClock.monoMillis();
        synchronized (LAST_THROTTLE) {
            Long last = LAST_THROTTLE.get(key);
            if (last != null && now - last < THROTTLE_MS) {
                return;
            }
            LAST_THROTTLE.put(key, now);
            if (LAST_THROTTLE.size() > 2000) {
                LAST_THROTTLE.clear();
            }
        }
        if (overBudget()) {
            return;
        }
        write("INFO", msg);
    }

    private static void write(String level, String msg) {
        try {
            // 【第32轮修240 f5】滚动短码前缀（防“预植假日志”骗“防线生效自证”；仅 INFO 起加，启动超早期容忍无码）
            String tag = "";
            try {
                tag = TBKey.minuteTag();
                tag = tag == null || tag.length() == 0 ? "" : "«" + tag + "» ";
            } catch (Throwable ignored) {
            }
            String line = "[" + TS_FMT.format(java.time.LocalDateTime.now()) + "] [" + level + "] "
                    + TestMode.marker() + tag + msg;
            synchronized (LOCK) {
                // 【修399】stdout 也放进锁里：原来只有文件写在锁内 ⇒ 多线程 stdout 交错，
                //   日志里出现“半行 + 半行”拼接（看着像乱码，其实是竞态）。
                System.out.println("[TerminalBane-Agent] [" + level + "] " + msg);
                File f = new File(filePath);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                if (f.length() > MAX_SIZE) {
                    closeWriterLocked();
                    File old = new File(filePath + ".old");
                    old.delete();
                    f.renameTo(old);
                }
                if (WRITER == null || !filePath.equals(WRITER_PATH)) {
                    closeWriterLocked();
                    WRITER = new FileWriter(f, true);
                    WRITER_PATH = filePath;
                }
                WRITER.write(line);
                WRITER.write("\n");
                WRITER.flush();
            }
        } catch (Throwable ignored) {
            // agent 绝不因日志失败而抛错；下次重开 writer
            closeWriter();
        }
    }

    /** 【CR88m】关闭常开 writer（调用方需持有 LOCK，或由 closeWriter 加锁）。 */
    private static void closeWriterLocked() {
        try {
            if (WRITER != null) {
                WRITER.flush();
                WRITER.close();
            }
        } catch (Throwable ignored) {
            /* 允许：关不掉就丢弃句柄 */
        }
        WRITER = null;
        WRITER_PATH = null;
    }

    /** 【CR88m】线程安全的关闭入口（shutdown hook / setFilePath / 异常兜底）。 */
    private static void closeWriter() {
        synchronized (LOCK) {
            closeWriterLocked();
        }
    }
}
