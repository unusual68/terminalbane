package com.terminalbane.agent;

/**
 * 【修312 · 规则台账（自证）】把 agent 当前装的规则与「即时封印」清单落盘，供 mod 侧自检/人查对账。
 *
 * <p>为什么需要：mixin 被对手 coremod 拔掉后（实测自检 `7/15`、`28/49`），我们**没有任何地方能对账**
 * “哪些功能已经靠不依赖注入的链兑着、哪些是真静默失效”。本类补上这个账本：
 * <ul>
 *   <li>{@link #PATH}：启动摘要（开关/规则条数），覆盖写；</li>
 *   <li>{@link #SEAL_LOG}：每次「即时封印」（修311）追加一行 —— 用于证明补丁器确实在**加载期**被掐掉。</li>
 * </ul>
 */
public final class RulesDigest {

    public static final String PATH = "/storage/emulated/0/FCL/terminalbane-agent-rules.txt";
    public static final String SEAL_LOG = "/storage/emulated/0/FCL/terminalbane-instant-seal.log";

    private RulesDigest() {
    }

    /** 【修329-B】台账增量化：保存配置引用，供「即时封印 / 重扫」时刷新。 */
    private static volatile AgentConfig CFG_REF = null;
    /** 【修329-B】本次 JVM 内「即时封印」累计次数。 */
    private static final java.util.concurrent.atomic.AtomicInteger INSTANT =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 【修329-B】最近即时封印条目（最多 40 条，落进主台账便于人查）。 */
    private static final java.util.List<String> RECENT = new java.util.ArrayList<String>();
    private static volatile long lastRefresh = 0L;

    /** 启动时写一份摘要（覆盖）。 */
    public static void write(AgentConfig cfg) {
        CFG_REF = cfg;
        writeInternal(cfg);
    }

    /** 【修329-B】把「加载期即时封印 / 世界就绪重扫」产生的新增封印刷进主台账（**节流 2 秒**）。
     *  <p>为什么需要：主台账原来只在启动时写一次，而修311/326/328/329 的封印**大多发生在启动之后**
     *  ⇒ 台账一直显示 {@code sealClasses=6}，和真实状态对不上（人无法对账）。
     */
    public static void refresh(AgentConfig cfg) {
        try {
            if (cfg == null) {
                cfg = CFG_REF;
            }
            if (cfg == null) {
                return;
            }
            CFG_REF = cfg;
            long now = TrustedClock.monoMillis();
            if (now - lastRefresh < 2000L) {
                return;
            }
            lastRefresh = now;
            writeInternal(cfg);
        } catch (Throwable ignored) {
        }
    }

    /** 【修1081-H5】synchronized：refresh 的 2 秒节流是 check-then-act，appendInstantSeal 会在
     *  多个 transform 线程并发触发，两个 PrintWriter 以覆盖模式并发写同一文件 ⇒ 台账交错乱码。 */
    private static synchronized void writeInternal(AgentConfig cfg) {
        try {
            if (cfg == null) {
                return;
            }
            java.io.PrintWriter w = new java.io.PrintWriter(new java.io.OutputStreamWriter(
                    new java.io.FileOutputStream(PATH, false), "UTF-8"));
            try {
                w.println("# TerminalBane agent 规则台账（修312；修329-B 增量化）");
                w.println("time=" + new java.util.Date());
                w.println("tableSilence=" + cfg.tableSilence
                        + " renderSilence=" + cfg.renderSilence
                        + " patcherSilence=" + cfg.patcherSilence
                        + " vanillaThirdPartyNeuter=" + cfg.vanillaThirdPartyNeuter);
                w.println("sealClasses=" + cfg.sealClasses.size()
                        + " sealTargets=" + cfg.sealTargets.size()
                        + " callFixes=" + cfg.callFixes.size()
                        + " sealMethods=" + cfg.sealMethods.size());
                // 【修329-B】即时封印（加载期 / 重扫）—— 这一行才是「现在真实封了多少」的证据
                w.println("instantSeals=" + INSTANT.get()
                        + "（加载期 + 世界就绪重扫 累计） sealClassesNow=" + cfg.sealClasses.size()
                        + " sealTargetsNow=" + cfg.sealTargets.size());
                w.println("instantSealLog=" + SEAL_LOG);
                // 【修348-W14】动态调用点（invokedynamic）累计 —— 静态替换够不着它们，至少让它们**可观测**
                try {
                    w.println("indyDynamic=" + BytecodeEditor.indySeen());
                } catch (Throwable ignored) {
                }
                int n = 0;
                for (int i = 0; i < cfg.sealClasses.size() && n < 40; i++, n++) {
                    w.println("sealClass[" + n + "]=" + cfg.sealClasses.get(i));
                }
                synchronized (RECENT) {
                    for (int i = 0; i < RECENT.size() && i < 40; i++) {
                        w.println("instant[" + i + "]=" + RECENT.get(i));
                    }
                }
            } finally {
                w.flush();
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 「即时封印」时追加一行（供对账：哪些补丁器/靶类在**加载期**被掐掉）。
     *  【修329-B】同时：内存计数 ++、记入最近列表、按 5 条节流把主台账刷新一次。
     *  【修399 降噪】★★去重 + 限流★★：同名类**一个会话只写一行**（原来同一类会按方法重复写，
     *  实测该文件一局涨到 768KB/5106 行，全是重复类名）；去重命中只累加计数；
     *  文件超过 {@link #SEAL_LOG_CAP} 行后不再写、只计数（由台账里的 folded 汇总体现）。 */
    public static void appendInstantSeal(String className, String shape) {
        try {
            INSTANT.incrementAndGet();
            // ① 去重：同名类只落一次盘（首次的 shape 最有信息量）
            if (className != null) {
                if (!SEEN.add(className)) {
                    FOLDED.incrementAndGet();
                    return;
                }
            }
            // ② 限流：超过上限后只计数
            if (LINES.get() >= SEAL_LOG_CAP) {
                FOLDED.incrementAndGet();
                return;
            }
            LINES.incrementAndGet();
            // 【修422】文件级轮转：去重/限流只控「单会话」，跨会话累积实测涨到 7926 行/1.2MB
            //   ⇒ 超过 256KB 时把旧文件挪到 `.1`（只留一份历史，体积封顶）。
            rotateIfBig();
            String line = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
                    .format(new java.util.Date()) + " | " + className + " | " + shape;
            java.io.FileWriter fw = new java.io.FileWriter(SEAL_LOG, true);
            try {
                fw.write(line + "\n");
            } finally {
                fw.close();
            }
            synchronized (RECENT) {
                RECENT.add(line);
                while (RECENT.size() > 40) {
                    RECENT.remove(0);
                }
            }
            if (INSTANT.get() % 5 == 0) {
                refresh(CFG_REF);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修399】封印日志去重/限流状态（跨会话不需要持久，进程内即可）。 */
    private static final java.util.Set<String> SEEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.atomic.AtomicLong LINES =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong FOLDED =
            new java.util.concurrent.atomic.AtomicLong(0L);
    /** 【修422】封印台账单文件体积上限（超过即轮转到 .1；防跨会话无限膨胀）。 */
    private static final long SEAL_LOG_BYTES = 256L * 1024L;
    private static volatile boolean rotatedOnce = false;

    /** 【修422】超过体积上限 ⇒ 旧文件改名为 `.1`（覆盖式，只留一份）。 */
    private static void rotateIfBig() {
        try {
            java.io.File f = new java.io.File(SEAL_LOG);
            if (!f.isFile() || f.length() < SEAL_LOG_BYTES) {
                return;
            }
            if (rotatedOnce) {
                // 本会话已轮转过一次：直接清空当前文件，避免每次都改名
                java.io.FileWriter fw = new java.io.FileWriter(SEAL_LOG, false);
                fw.close();
                return;
            }
            rotatedOnce = true;
            java.io.File bak = new java.io.File(SEAL_LOG + ".1");
            if (bak.isFile()) {
                bak.delete();
            }
            if (!f.renameTo(bak)) {
                java.io.FileWriter fw = new java.io.FileWriter(SEAL_LOG, false);
                fw.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修399】封印日志单会话最多落盘行数（去重后的上限）。 */
    private static final long SEAL_LOG_CAP = 800L;

    /** 【修399】降噪成绩单（一行，供统计/台账）。 */
    public static String sealNoiseLine() {
        return "封印日志去重=落盘" + LINES.get() + "行/折叠" + FOLDED.get() + "条（上限" + SEAL_LOG_CAP + "）";
    }
}