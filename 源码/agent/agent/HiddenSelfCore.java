package com.terminalbane.agent;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.URL;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 【20261225 · 隐藏类自救核心】只在密文里存在、运行时由 {@link HiddenSelfGuard} 以
 * {@code Lookup.defineHiddenClass} 定义成隐藏类的后台自愈核心。
 *
 * <p><b>为什么藏在隐藏类里</b>：现有 {@code protectSelf} / {@code KeepAlive} / {@code Heartbeat}
 * 都是可见的普通类 —— 对手只要绕过 protectSelf（例如先把可见类方法体清空，或走它没覆盖到的路径）
 * 就能继续改写/重定义我方类。隐藏类不进 {@code Class.forName} 的名字表、不可按名查、不能
 * {@code retransform}，被攻击面小得多；即使可见防线全部哑掉，这里每约 20s 仍能把 jar 基线顶回去。
 *
 * <p><b>做法（每轮）</b>：
 * <ol>
 *   <li>在 {@code synchronized (TBAgent.class)} 下工作（与全返回/隐藏类重转换共用同一把锁，串行）；</li>
 *   <li>核对关键 CFT（主外壳、重转换桥、血闸、捕获器）是否仍在管道名录；不在则 {@code addTransformer(.., true)}
 *       重挂（先用 {@link TransformerEvictor#contains} 判，避免重复加）；</li>
 *   <li>对 18 个候选（agent 核心 + mod 核心）逐个：用普通捕获 CFT + retransform 抓
 *       "被重定义进去的原始字节" → <b>首次捕获即建立"观测基线"</b>（以我方/Forge 合法变换后的当前
 *       字节为监控/治愈基线）并纳入监控；jar 原字节只用于参考日志/计数，不再因为"首捕≠jar"而跳过
 *       （否则我方所有被合法 transform 过的类都会被跳过 = 核心形同虚设）；</li>
 *   <li>已监控类后续某轮抓到的字节 ≠ 观测基线 ⇒ {@code redefineClasses(观测基线)} 顶回，计数 healed。
 *       每轮每类最多一次 redefine；失败只计数、下一轮再说，绝不在本轮循环重试；</li>
 *   <li>绝不 retransform/redefine 隐藏类（{@code isHidden()} / 类名 / {@code LoadedIndex} 三重判），
 *       只碰已加载、可修改、通过 {@link LoadedIndex#retransformAllowed} 的普通类。</li>
 * </ol>
 *
 * <p><b>隐藏类纪律</b>：本类不 new 自己、不引用自己的 Class 字面量、不使用 lambda/匿名内部类
 * （否则会生成解析不到的自引用类名或额外类文件）；starter 用反射实例化并起线程。编译产物只有
 * 一个 {@code HiddenSelfCore.class}，由构建脚本加密成 {@code com/terminalbane/enc/e<N>.enc}。
 *
 * <p><b>诚实边界</b>：对手有 native 能力时隐藏类同样可被解锁/直接改内存；这不是绝对安全，
 * 只是把"绕过 protectSelf 后没人管"的空窗补上。详见 docs/hidden-selfguard-agent-20261225.md。
 */
public final class HiddenSelfCore implements Runnable {

    /** 首轮延迟（ms）。 */
    static final long FIRST_DELAY_MS = 10000L;
    /** 轮间隔（ms）。 */
    static final long INTERVAL_MS = 20000L;
    /** 实机 14 轮约 319 秒。世界就绪后的全量重转换改为低频，避免每 20 秒集中停顿。 */
    static final long PLAY_INTERVAL_MS = 120000L;
    /** 每多少轮打一条摘要。 */
    static final long SUMMARY_EVERY = 15L;
    /** 类与类之间的喘息（ms；避免连续 STW 把游戏卡住）。 */
    static final long GAP_MS = 12L;

    /** 监控名单：agent 核心（明文，jar 内有基线资源）+ mod 核心（关键防线）。 */
    static final String[] WATCH = {
            "com.terminalbane.agent.BaneTransformer",
            "com.terminalbane.agent.TransformerProxy",
            "com.terminalbane.agent.KeepAlive",
            "com.terminalbane.agent.Heartbeat",
            "com.terminalbane.agent.TBAgent",
            "com.terminalbane.agent.HiddenTransformer",
            "com.terminalbane.agent.RetransformBridge",
            "com.terminalbane.agent.HiddenAccess",
            "com.terminalbane.agent.NativeBridge",
            "com.terminalbane.agent.HiddenSelfGuard",
            "com.terminalbane.agent.HiddenSelfCapture",
            "com.terminalbane.core.HookBridge",
            "com.terminalbane.core.DefenseSeal",
            "com.terminalbane.core.HealthLockTable",
            "com.terminalbane.core.SwordHealthGate",
            "com.terminalbane.core.BaneModRegistry",
            "com.terminalbane.core.HealthOnlyAttack",
            "com.terminalbane.core.SyncHealthPin"
    };

    private static volatile Instrumentation INST;
    private static volatile ClassFileTransformer[] CRITICAL = new ClassFileTransformer[0];
    private static volatile ClassFileTransformer CAPTURE;
    /** 仅测试/诊断用：-Dtb.hiddenSelfExtraWatch=a.B,c.D 追加监控类（生产默认空）。 */
    private static volatile String[] WATCH_ALL;

    private static final AtomicLong ROUNDS = new AtomicLong();
    private static final AtomicLong MONITORED_TOTAL = new AtomicLong();
    private static final AtomicLong SKIPPED_TOTAL = new AtomicLong();
    private static final AtomicLong HEALED = new AtomicLong();
    private static final AtomicLong HEAL_FAIL = new AtomicLong();
    private static final AtomicLong READD = new AtomicLong();
    private static final AtomicLong READD_FAIL = new AtomicLong();
    private static final AtomicLong CAP_MISS = new AtomicLong();
    private static final AtomicLong CAP_ERRORS = new AtomicLong();
    /** 参考计数：首捕字节与 jar 原字节一致 / 不一致 / jar 不可读（仅作日志与取证；不作跳过条件）。 */
    private static final AtomicLong JAR_SAME = new AtomicLong();
    private static final AtomicLong JAR_DIFF = new AtomicLong();
    private static final AtomicLong JAR_MISS = new AtomicLong();
    private static final AtomicLong UNRESOLVED = new AtomicLong();
    private static final AtomicLong GATE_SKIP = new AtomicLong();
    private static final AtomicLong HIDDEN_SKIP = new AtomicLong();
    private static final AtomicLong NOT_MODIFIABLE = new AtomicLong();
    private static final AtomicLong NOT_READY = new AtomicLong();
    private static final AtomicLong ERRORS = new AtomicLong();

    /** 已解析的 Class（只增；只对已加载类生效）。 */
    private static final Map<String, Class<?>> RESOLVED = new HashMap<String, Class<?>>();
    /** 已纳入监控的类名（点分）。 */
    private static final Set<String> MONITORED = new HashSet<String>();
    /** 永久跳过的类名（不可用/不可改等；首捕≠jar 不再跳过）。 */
    private static final Set<String> SKIPPED = new HashSet<String>();
    /** 观测基线缓存（点分名 → 首次捕获到的运行期字节；监控/治愈都用它）。 */
    private static final Map<String, byte[]> OBSERVED = new HashMap<String, byte[]>();

    private static volatile String lastNote = "未启动";

    /** 隐藏核心的入口（starter 反射调用；幂等）。 */
    public static void init(Instrumentation inst, ClassFileTransformer[] critical, ClassFileTransformer capture) {
        try {
            INST = inst;
            int n = 0;
            ClassFileTransformer[] crit = new ClassFileTransformer[critical == null ? 0 : critical.length];
            if (critical != null) {
                for (int i = 0; i < critical.length; i++) {
                    if (critical[i] != null) {
                        crit[n++] = critical[i];
                    }
                }
            }
            if (n != crit.length) {
                crit = Arrays.copyOf(crit, n);
            }
            CRITICAL = crit;
            CAPTURE = capture;
            lastNote = "已初始化";
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            lastNote = "init 异常:" + t.getClass().getSimpleName();
        }
    }

    @Override
    public void run() {
        try {
            Thread.sleep(FIRST_DELAY_MS);
        } catch (InterruptedException ie) {
            return;
        } catch (Throwable ignored) {
            // 允许：sleep 失败也继续跑
        }
        for (;;) {
            try {
                checkNow();
            } catch (Throwable t) {
                ERRORS.incrementAndGet();
                lastNote = "轮异常:" + t.getClass().getSimpleName();
            }
            try {
                Thread.sleep(ROUNDS.get() > 0L && !TestMode.on() ? PLAY_INTERVAL_MS : INTERVAL_MS);
            } catch (InterruptedException ie) {
                return;
            } catch (Throwable ignored) {
                // 允许
            }
        }
    }

    /**
     * 立即执行一轮（隐藏核心后台线程 / starter 的测试入口共用；同一把 TBAgent.class 锁串行）。
     * 返回 false 仅表示 Instrumentation 为空或本轮外层异常。
     */
    public static boolean checkNow() {
        try {
            Instrumentation in = INST;
            if (in == null) {
                lastNote = "未初始化";
                return false;
            }
            synchronized (TBAgent.class) {
                // 1) 关键 CFT 重挂（不做字节码作业，就绪前也能做）
                ensureCfts(in);
                // 2) 启动静默门：静默期不做 retransform（与心跳/看门狗同口径，防启动期死锁）
                if (BootQuiet.enabled && !BootQuiet.done()) {
                    NOT_READY.incrementAndGet();
                    lastNote = "等待启动静默门";
                    return true;
                }
                // 【修1320 · 装模期死锁】BootQuiet 的 Minecraft 类标记在 mod 构造完成前就会出现
                //   （02:19 实测 21s 打开静默门，Forge 02:20:07 才初始化，mod 构造仍在进行）。
                //   此时对已加载类 retransform 会与 modloading-worker 的类加载/转换互相等待：
                //   02:19:xx 本线程刚给 core.DefenseSeal 建观测基线，worker 立刻停摆 80s+（22:33 局同点直接退出）。
                //   非测试态下把自救监控推迟到 mod 通过内存通道确认 world=1；测试态保持原行为。
                if (!TestMode.on() && !TBAgent.gameReadyConfirmed()) {
                    NOT_READY.incrementAndGet();
                    lastNote = "等待世界就绪（装模期不做 retransform）";
                    return true;
                }
                long round = ROUNDS.incrementAndGet();
                long began = System.nanoTime();
                doChecks(in, round);
                long elapsed = (System.nanoTime() - began) / 1_000_000L;
                if (elapsed >= 250L) {
                    AgentLog.info("[周期自检耗时] 轮=" + round + " 总墙钟=" + elapsed + "ms（含等待，非单帧耗时）");
                }
                return true;
            }
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            lastNote = "本轮异常:" + t.getClass().getSimpleName();
            AgentLog.throttled("hsc-round-err", "[隐藏类·自救核心] 本轮异常（不退出，下轮再试）：" + t);
            return false;
        }
    }

    /** 当前已监控类名（逗号分隔；starter 反射读取，供测试/诊断）。 */
    public static String monitoredNames() {
        try {
            synchronized (TBAgent.class) {
                StringBuilder sb = new StringBuilder();
                for (String n : MONITORED) {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(n);
                }
                return sb.toString();
            }
        } catch (Throwable t) {
            return "";
        }
    }

    /** 一行摘要（starter 反射读取；stats hiddenSelf= 用）。 */
    public static String summary() {
        try {
            return "轮=" + ROUNDS.get()
                    + " 监控=" + MONITORED_TOTAL.get()
                    + " 跳过=" + SKIPPED_TOTAL.get()
                    + " 治愈=" + HEALED.get() + "/失败=" + HEAL_FAIL.get()
                    + " 重挂=" + READD.get() + "/失败=" + READD_FAIL.get()
                    + " 捕获失败=" + CAP_MISS.get() + "/错=" + CAP_ERRORS.get()
                    + " 首捕异jar=" + JAR_DIFF.get() + "/jar缺=" + JAR_MISS.get()
                    + " 未加载=" + UNRESOLVED.get()
                    + " 等待就绪=" + NOT_READY.get()
                    + " 门禁=" + GATE_SKIP.get()
                    + " 隐藏跳过=" + HIDDEN_SKIP.get()
                    + " 错误=" + ERRORS.get()
                    + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "summary 异常:" + t.getClass().getSimpleName();
        }
    }

    // ── 关键 CFT 重挂 ──────────────────────────────────────────────────────

    private static void ensureCfts(Instrumentation in) {
        ClassFileTransformer[] crit = CRITICAL;
        boolean mainReadded = false;
        for (int i = 0; i < crit.length; i++) {
            ClassFileTransformer cft = crit[i];
            if (cft == null) {
                continue;
            }
            try {
                if (TransformerEvictor.contains(in, cft)) {
                    continue;
                }
                in.addTransformer(cft, true);
                READD.incrementAndGet();
                mainReadded = true;
                AgentLog.info("[隐藏类·自救核心] 关键 CFT 不在名录 ⇒ 已重挂：" + cft.getClass().getName()
                        + "（累计重挂=" + READD.get() + "）");
            } catch (Throwable t) {
                READD_FAIL.incrementAndGet();
                AgentLog.throttled("hsc-readd-fail:" + cft.getClass().getName(),
                        "[隐藏类·自救核心] 关键 CFT 重挂失败：" + cft.getClass().getName() + " ⇒ " + t);
            }
        }
        ClassFileTransformer cap = CAPTURE;
        if (cap != null) {
            try {
                if (!TransformerEvictor.contains(in, cap)) {
                    in.addTransformer(cap, true);
                    READD.incrementAndGet();
                    AgentLog.info("[隐藏类·自救核心] 捕获 CFT 不在名录 ⇒ 已重挂：" + cap.getClass().getName()
                            + "（累计重挂=" + READD.get() + "；注意：重挂后排在主外壳之后，"
                            + "主外壳自保生效时会先看到还原后的字节）");
                }
            } catch (Throwable t) {
                READD_FAIL.incrementAndGet();
                AgentLog.throttled("hsc-readd-fail-cap", "[隐藏类·自救核心] 捕获 CFT 重挂失败 ⇒ " + t);
            }
        }
        if (mainReadded) {
            // 主外壳/桥重挂后在末尾 ⇒ 让血闸重新排到主回调之后（顺序与 TBAgent 现有约束一致）。
            try {
                TBAgent.ensureHealthAfterMain(in, "hiddenSelf-readd");
            } catch (Throwable ignored) {
                AgentLog.count("silent:hiddenSelf");
            }
        }
    }

    // ── 一轮检查 ───────────────────────────────────────────────────────────

    /** 监控名单 + 可选的测试追加类（-Dtb.hiddenSelfExtraWatch，逗号分隔；生产默认空 = 原名单）。 */
    private static String[] watchAll() {
        String[] w = WATCH_ALL;
        if (w != null) {
            return w;
        }
        try {
            String extra = System.getProperty("tb.hiddenSelfExtraWatch", "");
            if (extra == null || extra.trim().isEmpty()) {
                WATCH_ALL = WATCH;
                return WATCH;
            }
            String[] parts = extra.split(",");
            String[] all = Arrays.copyOf(WATCH, WATCH.length + parts.length);
            int n = WATCH.length;
            for (int i = 0; i < parts.length; i++) {
                String s = parts[i] == null ? "" : parts[i].trim();
                if (!s.isEmpty()) {
                    all[n++] = s;
                }
            }
            if (n != all.length) {
                all = Arrays.copyOf(all, n);
            }
            WATCH_ALL = all;
            return all;
        } catch (Throwable t) {
            WATCH_ALL = WATCH;
            return WATCH;
        }
    }

    private static void doChecks(Instrumentation in, long round) {
        String[] watch = watchAll();
        int newMon = 0;
        int newSkip = 0;
        int unresolved = 0;
        int gate = 0;
        int capMiss = 0;
        int nonMod = 0;
        int hidden = 0;
        int newJarDiff = 0;
        int newJarMiss = 0;
        StringBuilder monNames = new StringBuilder();
        StringBuilder skipNames = new StringBuilder();
        StringBuilder jarDiffNames = new StringBuilder();
        Map<String, Class<?>> loaded = null;

        for (int i = 0; i < watch.length; i++) {
            String dot = watch[i];
            if (SKIPPED.contains(dot)) {
                continue;
            }
            Class<?> c = RESOLVED.get(dot);
            if (c == null) {
                if (loaded == null) {
                    try {
                        loaded = indexLoaded(in.getAllLoadedClasses());
                    } catch (Throwable t) {
                        loaded = new HashMap<String, Class<?>>();
                    }
                }
                c = loaded.get(dot);
                if (c == null) {
                    unresolved++;
                    UNRESOLVED.incrementAndGet();
                    continue;
                }
                if (unusable(c)) {
                    markSkipped(dot);
                    newSkip++;
                    appendName(skipNames, dot);
                    continue;
                }
                RESOLVED.put(dot, c);
            }
            try {
                if (unusable(c) || hiddenNow(c)) {
                    hidden++;
                    HIDDEN_SKIP.incrementAndGet();
                    continue;   // 绝不对隐藏类 retransform/redefine
                }
                if (!in.isModifiableClass(c)) {
                    nonMod++;
                    NOT_MODIFIABLE.incrementAndGet();
                    continue;
                }
                if (!LoadedIndex.retransformAllowed(c)) {
                    gate++;
                    GATE_SKIP.incrementAndGet();
                    continue;
                }
                byte[] observed = OBSERVED.get(dot);
                if (observed == null) {
                    // 首次捕获：以当前运行期字节为「观测基线」（已含我方/Forge 合法变换）并纳入监控。
                    byte[] first = capture(in, c, dot);
                    if (first == null) {
                        capMiss++;
                        CAP_MISS.incrementAndGet();
                        continue;   // 捕获不到：下轮重试
                    }
                    OBSERVED.put(dot, first);
                    if (MONITORED.add(dot)) {
                        MONITORED_TOTAL.incrementAndGet();
                        newMon++;
                        appendName(monNames, dot);
                    }
                    // jar 原字节只做参考（合法 transform 过的类会不一致；不影响观测基线，不据此顶回/跳过）
                    byte[] jar = jarBaselineOf(c, dot);
                    if (jar == null) {
                        JAR_MISS.incrementAndGet();
                        newJarMiss++;
                    } else if (Arrays.equals(first, jar)) {
                        JAR_SAME.incrementAndGet();
                    } else {
                        JAR_DIFF.incrementAndGet();
                        newJarDiff++;
                        appendName(jarDiffNames, dot);
                        AgentLog.detail("hiddenSelfJarDiff",
                                "[隐藏类·自救核心] 首捕≠jar（以观测基线监控，不按 jar 顶回）：" + dot);
                    }
                } else {
                    byte[] got = capture(in, c, dot);
                    if (got == null) {
                        capMiss++;
                        CAP_MISS.incrementAndGet();
                        continue;   // 捕获不到：下轮重试
                    }
                    if (!Arrays.equals(got, observed)) {
                        heal(in, c, dot, observed);   // 每轮每类最多一次 redefine 回观测基线
                    }
                }
            } catch (Throwable t) {
                ERRORS.incrementAndGet();
                AgentLog.throttled("hsc-class:" + dot,
                        "[隐藏类·自救核心] 检查异常（跳过本类，下轮再试）：" + dot + " ⇒ " + t);
            }
            try {
                Thread.sleep(GAP_MS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        if (newMon > 0) {
            AgentLog.info("[隐藏类·自救核心] " + (round == 1L ? "首轮" : "本轮") + "新纳入监控 " + newMon
                    + " 类（累计 " + MONITORED_TOTAL.get() + "；首捕建立观测基线）：" + monNames);
            AgentLog.info("[隐藏类·自救核心] 观测基线 vs jar 参考：一致=" + JAR_SAME.get()
                    + " 不一致=" + JAR_DIFF.get() + " jar不可读=" + JAR_MISS.get()
                    + (newJarDiff > 0 ? "；本轮不一致=" + jarDiffNames : "")
                    + "（不一致不影响监控：以观测基线自愈，丢掉合法变换会误伤）");
        }
        if (newSkip > 0) {
            AgentLog.throttled("hsc-skip-sum",
                    "[隐藏类·自救核心] 本轮跳过 " + newSkip + " 个不可用类（接口/数组/隐藏/不可改等）：" + skipNames);
        }
        lastNote = "轮=" + round + " 监控=" + MONITORED_TOTAL.get() + " 未加载=" + unresolved
                + " 门禁=" + gate + " 捕获失败=" + capMiss + " 不可改=" + nonMod + " 隐藏=" + hidden
                + " jar不一致=" + JAR_DIFF.get();
        if (round == 1L) {
            AgentLog.info("[隐藏类·自救核心] 首轮完成：" + summary());
        } else if (round % SUMMARY_EVERY == 0L) {
            AgentLog.info("[隐藏类·自救核心] 摘要：" + summary());
        }
    }

    private static void markSkipped(String dot) {
        if (SKIPPED.add(dot)) {
            SKIPPED_TOTAL.incrementAndGet();
        }
    }

    /** 抓一次运行期"被重定义进去的原始字节"（capture 排在主外壳之前；详见 HiddenSelfCapture）。 */
    private static byte[] capture(Instrumentation in, Class<?> c, String dot) {
        byte[] got = null;
        boolean marked = false;
        try {
            try {
                HiddenSelfCapture.setExpected(dot.replace('.', '/'));
                BaneTransformer.enterSelfTransform();
                marked = true;
                in.retransformClasses(c);
            } catch (Throwable t) {
                CAP_ERRORS.incrementAndGet();
                AgentLog.throttled("hsc-cap-err:" + dot,
                        "[隐藏类·自救核心] retransform 捕获异常：" + dot + " ⇒ " + t);
            } finally {
                if (marked) {
                    try {
                        BaneTransformer.exitSelfTransform();
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:hiddenSelf");
                    }
                }
            }
        } finally {
            got = HiddenSelfCapture.take();
        }
        return got;
    }

    /** 与基线不一致：顶回 jar 基线（每轮每类只调一次；失败只计数）。 */
    private static void heal(Instrumentation in, Class<?> c, String dot, byte[] base) {
        boolean marked = false;
        try {
            BaneTransformer.enterSelfTransform();
            marked = true;
            in.redefineClasses(new ClassDefinition(c, base));
            long n = HEALED.incrementAndGet();
            lastNote = "治愈:" + dot + "#" + n;
            AgentLog.warn("[隐藏类·自救核心] 监控类 " + dot + " 运行期字节≠观测基线 ⇒ 已 redefine 回观测基线"
                    + "（累计治愈=" + n + "）");
        } catch (Throwable t) {
            HEAL_FAIL.incrementAndGet();
            lastNote = "治愈失败:" + dot;
            AgentLog.throttled("hsc-heal-fail:" + dot,
                    "[隐藏类·自救核心] 治愈失败：" + dot + " ⇒ " + t + "（累计失败=" + HEAL_FAIL.get() + "）");
        } finally {
            if (marked) {
                try {
                    BaneTransformer.exitSelfTransform();
                } catch (Throwable ignored) {
                    AgentLog.count("silent:hiddenSelf");
                }
            }
        }
    }

    private static Map<String, Class<?>> indexLoaded(Class<?>[] all) {
        String[] watch = watchAll();
        Map<String, Class<?>> m = new HashMap<String, Class<?>>();
        if (all == null) {
            return m;
        }
        for (int i = 0; i < all.length; i++) {
            Class<?> c = all[i];
            if (c == null || c.isArray() || c.isPrimitive() || c.isInterface()) {
                continue;
            }
            String n = c.getName();
            if (n == null) {
                continue;
            }
            for (int j = 0; j < watch.length; j++) {
                if (watch[j].equals(n)) {
                    if (!m.containsKey(n)) {
                        m.put(n, c);
                    }
                    break;
                }
            }
        }
        return m;
    }

    private static boolean unusable(Class<?> c) {
        try {
            return c == null || c.isArray() || c.isPrimitive() || c.isInterface();
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean hiddenNow(Class<?> c) {
        try {
            if (c == null) {
                return true;
            }
            if (HiddenAccess.isHiddenName(c.getName())) {
                return true;
            }
            return HiddenAccess.isHiddenNow(c);
        } catch (Throwable t) {
            return true;   // 判不了就当作隐藏类，宁可不碰
        }
    }

    // ── 基线读取 ───────────────────────────────────────────────────────────

    /**
     * jar 原字节（仅参考/取证用；监控与治愈用首次捕获的观测基线）：
     * 优先按该类的 CodeSource（真实来源 jar/目录）读取；其次按该类自己的 ClassLoader 资源；
     * agent 类最后回退 starter 的加载器。
     *
     * <p>为什么优先 CodeSource：mod 核心类与 agent jar 里的影子类同名，ClassLoader 资源是父优先，
     * 可能先命中 agent jar 里的编译影子（不是 mod jar 原字节）。
     */
    private static byte[] jarBaselineOf(Class<?> c, String dot) {
        String slash = dot.replace('.', '/');
        byte[] b = null;
        try {
            b = fromCodeSource(c, slash);
        } catch (Throwable ignored) {
            b = null;
        }
        if (usableBaseline(b)) {
            return b;
        }
        try {
            b = readResource(c.getClassLoader(), slash + ".class");
        } catch (Throwable ignored) {
            b = null;
        }
        if (usableBaseline(b)) {
            return b;
        }
        if (dot.startsWith("com.terminalbane.agent.")) {
            try {
                ClassLoader own = HiddenSelfGuard.class.getClassLoader();
                if (own != null && own != c.getClassLoader()) {
                    b = readResource(own, slash + ".class");
                    if (usableBaseline(b)) {
                        return b;
                    }
                }
            } catch (Throwable ignored) {
                // 允许
            }
        }
        return null;
    }

    private static boolean usableBaseline(byte[] b) {
        return b != null && b.length >= 8
                && (b[0] & 0xFF) == 0xCA && (b[1] & 0xFF) == 0xFE
                && (b[2] & 0xFF) == 0xBA && (b[3] & 0xFF) == 0xBE;
    }

    private static byte[] fromCodeSource(Class<?> c, String slash) {
        try {
            ProtectionDomain pd = c.getProtectionDomain();
            CodeSource cs = pd == null ? null : pd.getCodeSource();
            URL loc = cs == null ? null : cs.getLocation();
            if (loc == null) {
                return null;
            }
            String s = loc.toString();
            if (s.startsWith("jar:")) {
                URL u = new URL(loc, slash + ".class");
                InputStream in = u.openStream();
                return readAll(in);
            }
            if (!s.startsWith("file:")) {
                return null;
            }
            File f = new File(loc.toURI());
            if (f.isDirectory()) {
                File ef = new File(f, slash.replace('/', File.separatorChar) + ".class");
                if (!ef.isFile()) {
                    return null;
                }
                long len = ef.length();
                if (len <= 0L || len > 16L * 1024L * 1024L) {
                    return null;
                }
                return readAll(new FileInputStream(ef));
            }
            if (f.isFile()) {
                ZipFile zf = new ZipFile(f);
                try {
                    ZipEntry ze = zf.getEntry(slash + ".class");
                    if (ze == null) {
                        return null;
                    }
                    return readAll(zf.getInputStream(ze));
                } finally {
                    try {
                        zf.close();
                    } catch (Throwable ignored) {
                        // 允许
                    }
                }
            }
        } catch (Throwable ignored) {
            return null;
        }
        return null;
    }

    private static byte[] readResource(ClassLoader cl, String path) {
        if (cl == null) {
            return null;
        }
        try {
            InputStream in = cl.getResourceAsStream(path);
            return readAll(in);
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] readAll(InputStream in) {
        if (in == null) {
            return null;
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 16 * 1024 * 1024) {
                    return null;
                }
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
                // 允许
            }
        }
    }

    private static void appendName(StringBuilder sb, String dot) {
        try {
            if (sb.length() > 0) {
                sb.append(',');
            }
            if (sb.length() < 240) {
                sb.append(dot.startsWith("com.terminalbane.") ? dot.substring("com.terminalbane.".length()) : dot);
            }
        } catch (Throwable ignored) {
            // 允许
        }
    }
}
