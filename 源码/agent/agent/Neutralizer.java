package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.io.File;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修459 · 取长补短之一：中性化对手 transformer（通用做法的 {@code CoreTransformer.purgeTransformer}）】。
 *
 * <p>为什么比"摘掉"更强：对手（如「外部模组」的 {@code 外部清理器.purgeTransformerManager} /
 * {@code PhoenixWatchdog}）会**把我们 removeTransformer 掉的 transformer 再挂回来**；
 * 而它的 {@code purgeTransformer(ClassNode)} 思路是**直接把 transformer 类的字节改哑** ——
 * 摘了再挂，挂回来的也是"空壳"。
 *
 * <p>我们的做法（复用我方**已有且已验证**的封印机制，不新造字节手术）：
 * <ol>
 *   <li>枚举 Instrumentation 名录里的**第三方 transformer 实现类**；</li>
 *   <li>结构判据（不点名任何 mod）：<b>非我方</b>（{@code com.terminalbane.}）、<b>非框架</b>
 *       （{@code CallFix.isFrameworkClass}）、且来源是**第三方 javaagent jar**（其 jar 的 MANIFEST 含
 *       {@code Premain-Class}/{@code Agent-Class}）**或**位于 {@code /mods/} 下的 jar；</li>
 *   <li>把该类名加进 {@code cfg.sealClasses} + {@code retransformClasses(该类)} ⇒
 *       我方 transformer 会把它的方法体改成"全返回"（{@code transform(...)} ⇒ 返回 {@code null}
 *       ⇒ 它从此**不改任何字节**）；</li>
 *   <li>类名会一直留在 {@code sealClasses} 里 ⇒ 即使对手重挂/重定义，**再挂回来的还是哑的**（自愈）。</li>
 * </ol>
 * 安全：闸门＝{@link CounterLevel#atLeast(int)}（默认档 2 才动作）；全部 try/catch；只动"对手侧"的 transformer 类。
 */
public final class Neutralizer {

    /** 被中性化的 transformer 类数。 */
    public static final AtomicLong NEUTRALIZED = new AtomicLong();
    /** 巡检轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long TICK_LOCK = 15000L;
    private static final long TICK_HARD = 30000L;
    /** 【20261224】启动后 30 秒内的快扫窗口：对手 agent 往往在 ModLauncher 阶段才 attach，
     *  15/30 秒的常规轮询会错过它改写 Mixin 引擎/vanilla 的第一波；快扫窗口 1s 一轮。 */
    private static final long BOOT_BURST_MS = 1000L;
    private static final long BOOT_WINDOW_MS = 30000L;
    /** 已封类 30 秒后复核一次：对手（回响 FinalSayGate/原生还原）可能把自身类又顶回原版。 */
    private static final long SEAL_RECHECK_MS = 30000L;
    /** 主线程 pulse 的最小间隔（mod 每 500ms 调一次；这里再限到 1.5s，避免每 tick 扫名录）。 */
    private static final long PULSE_MIN_MS = 1500L;
    private static final long STARTED_AT_MS = System.currentTimeMillis();

    private static volatile boolean started = false;
    private static volatile long LAST_PULSE_MS = 0L;
    private static final Map<String, Long> DONE = new ConcurrentHashMap<String, Long>();
    /** 【20261224 性能】主线程脉冲不再每 1.5s 调 getAllLoadedClasses（3 万+ 类、每次分配大数组）：
     *  候选 CFT 类列表缓存 30s；后台中性化线程仍可全量刷新。 */
    private static final long CANDIDATE_TTL_MS = 30000L;
    private static volatile List<Class<?>> CACHED_CANDIDATES = null;
    private static volatile long CANDIDATES_AT_MS = 0L;
    /** 【20261224 性能】"不在点名范围"的类只记账/写日志一次，避免每轮 ~20 条重复写台账。 */
    private static final Set<String> SKIP_NOTE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private Neutralizer() {
    }

    public static void start(final Instrumentation inst, final AgentConfig cfg) {
        if (started || inst == null || cfg == null) {
            return;
        }
        started = true;
        AgentLog.info("[修459 中性化] 已接线（档位=" + CounterLevel.name()
                + "；启动后 30s 内每 1s 快扫，之后每 "
                + (TICK_HARD / 1000L) + "s 复查第三方 transformer，命中即封印其字节）");
        if (CounterLevel.atLeast(CounterLevel.HARD)) {
            try {
                sweep(inst, cfg); // 强硬/锁死档：启动即来一次（以 wm 开关为准）
            } catch (Throwable ignored) {
            }
        }
        ThreadGuard.runLoop("neutralizer", new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        // 【20261224】启动快扫窗口：对手 agent 多在 ModLauncher 阶段才 attach；
                        //   常规 15/30s 轮询会错过它改写 Mixin 引擎/vanilla 的第一波。
                        long now = System.currentTimeMillis();
                        long delay;
                        if (now - STARTED_AT_MS < BOOT_WINDOW_MS) {
                            delay = BOOT_BURST_MS;
                        } else {
                            // 【修468】降载时周期放大（它要枚举全部已加载类，最贵）
                            delay = LoadShed.period(
                                    CounterLevel.atLeast(CounterLevel.LOCK) ? TICK_LOCK : TICK_HARD);
                        }
                        Thread.sleep(delay);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    try {
                        sweep(inst, cfg);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    /** 【20261224】主线程脉冲入口：由 TBAgent.pulseAgentPresence 调用（服务端 tick）。 */
    public static int pulse(Instrumentation inst, AgentConfig cfg) {
        if (!started || inst == null || cfg == null) {
            return 0;
        }
        long now = System.currentTimeMillis();
        if (now - LAST_PULSE_MS < PULSE_MIN_MS) {
            return 0;
        }
        LAST_PULSE_MS = now;
        try {
            return sweep(inst, cfg, false);
        } catch (Throwable t) {
            AgentLog.count("silent:Neutralizer.pulse");
            return 0;
        }
    }

    private static synchronized int sweep(Instrumentation inst, AgentConfig cfg) {
        return sweep(inst, cfg, true);
    }

    private static synchronized int sweep(Instrumentation inst, AgentConfig cfg, boolean allowFullScan) {
        ROUNDS.incrementAndGet();
        // 【车45BJ ·修554】开关：neutralizerWatch=false ⇒ 中性化巡检整轮跳过（连“看过名录”那行也不打）
        if (cfg == null || !cfg.neutralizerWatch) {
            return 0;
        }
        if (!cfg.neutralizeEnemyTransformers || !CounterLevel.atLeast(CounterLevel.HARD)) {
            return 0;
        }
        // 【修463 补可视】名单为空/被闸门挡住也要留一行：证明它真的看过名录
        //   （以前命中才打印 ⇒ 看不出“看过没”）
        // 【20261224 关键修正】JDK 17 每个 -javaagent 各有独立的 InstrumentationImpl/TransformerManager；
        //   读“我方的 instrument 名录”只能看见我方自己的 transformer，看不到回响等其它 agent 的 CFT。
        //   因此以 Instrumentation.getAllLoadedClasses() 里所有 ClassFileTransformer 实现类为主，
        //   再并上本 instrument 名录取到的类，按“类”而不是“实例”去封。
        List<Class<?>> entries = candidatesCached(inst, allowFullScan);
        if (entries.isEmpty()) {
            AgentLog.throttled("neu-empty", "[修459 中性化] 轮 " + ROUNDS.get()
                    + "：本轮未发现第三方 transformer 类（无候选可查）");
            return 0;
        }
        AgentLog.throttled("neu-roster", "[修459 中性化] 轮 " + ROUNDS.get()
                + "：本轮候选类 " + entries.size() + " 个（已封累计 "
                + NEUTRALIZED.get() + "）");
        int hit = 0;
        long now = System.currentTimeMillis();
        for (int i = 0; i < entries.size(); i++) {
            Class<?> c = entries.get(i);
            if (c == null) {
                continue;
            }
            String dot = c.getName();
            if (dot == null || dot.startsWith("com.terminalbane") || CallFix.isFrameworkClass(dot)) {
                continue;
            }
            // 【20261224 性能】先做便宜的点名范围判断，再查加载层（后者对 javaagent jar 要开 JarFile 读
            //   MANIFEST）；旧顺序会对每个不在点名范围的候选每轮都开一次 jar。
            // 【车45CO ·修568】点名范围：只中性化**点名目标**的 transformer
            //   （旧行为会把内容 mod / 友军的 transformer 也封掉 ⇒ 它们的注入链静默失效）
            if (!cfg.drillCovers(dot)) {
                // 【修626-I】旁听名单：名单外的第三方 transformer 也写台账 ⇒ 决定要不要加点名/加白
                // 【20261224 性能】同一类只在首次见到时记一次（旧版每轮 ~20 条重复写台账/日志）。
                if (SKIP_NOTE.add(dot)) {
                    if (SKIP_NOTE.size() > 512) {
                        SKIP_NOTE.clear();
                    }
                    AgentLog.throttled("neu-skip568:" + dot,
                            "[修459 中性化] 跳过（不在点名范围）：" + dot);
                    ActionLedger.record("tfSkip", dot + " ← 不在点名范围，未中性化（可加到 drillTargets）");
                }
                continue;
            }
            if (!isThirdPartyLoadLayer(c, dot)) {
                continue;
            }
            // 【20261224 · 回响物语加强】加载期已被 CftShield 整类封印、且已由 native CFLH 钉住的 CFT：
            //   **不要再次 retransform**。实测对真实回响 某外部守护GuardTransformer 做这轮重转换时，
            //   HotSpot 报 "class redefinition failed: invalid class"（加载期已合法、重转换的输出与
            //   当前类模式不一致）；而它的 transform 早已是空壳、字节已被 native 钉住，重转换只会
            //   反复报错/空转。判定三证：CftShield 点名 + SealGate 已封过 + native 桥在场。
            if (CftShield.isShielded(dot) && NativeBridge.loaded()
                    && SealGate.sealedOnce(c.getName().replace('.', '/'))) {
                DONE.put(dot, Long.valueOf(now));
                AgentLog.throttled("neu-cftskip:" + dot,
                        "[修459 中性化] 跳过重转换（已由 CFT 即时盾加载期封印并由 native 钉住）：" + dot);
                continue;
            }
            // 【20261224】DONE 改为 30 秒 TTL：回响的 FinalSayGate/原生 restore 会把自己类恢复原版，
            //   只封一次不够；30 秒后复核再封（retransform 幂等）。
            Long doneAt = DONE.get(dot);
            if (doneAt != null && now - doneAt.longValue() < SEAL_RECHECK_MS) {
                continue;
            }
            // 【修899 · 车D/B6】dry-run：只点名"本来会被中性化"的目标，不动手。
            //   用 -Dtb.counterDryRun=true 启动即可（默认关）；这是把 counterLevel 从
            //   "观测"升到"执行"之前的安全台阶：先看名单、确认不误伤，再真封。
            if (Boolean.getBoolean("tb.counterDryRun")) {
                hit++;
                AgentLog.warn("[修899 中性化 dry-run] 本应中性化（未动手）：" + dot);
                try {
                    ActionLedger.record("neuDryRun", dot + " ← dry-run 点名（未中性化）");
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                continue;
            }
            if (neutralize(inst, cfg, c, dot)) {
                DONE.put(dot, Long.valueOf(now));
                hit++;
            }
        }
        if (hit > 0) {
            AgentLog.warn("[修459 中性化] 本轮中性化第三方 transformer " + hit + " 个（累计 "
                    + NEUTRALIZED.get() + "）—— 它们从此不改任何字节，重挂回来也是空壳");
        }
        return hit;
    }

    /** 实际动手：加进封印名单 + retransform（我方 transformer 会把它整类方法体改成"全返回"）。 */
    private static boolean neutralize(Instrumentation inst, AgentConfig cfg, Class<?> c, String dot) {
        try {
            String lower = dot.toLowerCase(java.util.Locale.ROOT);
            if (!cfg.sealClasses.contains(lower)) {
                SealProvenance.noteAuto(lower, "仪器面哑火");   // 【修650】自动判据 ⇒ 不算用户意图
                cfg.sealClasses.add(lower);
            }
            // 【20261224 关键】ClassFileTransformer 的 transform(...) 返回 byte[] 引用；
            //   默认 SEAL_NO_REF_RETURN 不封引用返回方法 ⇒ 只加 sealClasses 是“封了类但 transform 原样”！
            //   精确添加 <类>#transform 到 sealTargets（InterventionPolicy/BytecodeEditor 的方法级放行），
            //   只放行 transform 这一个方法，不打开全局 refSealOpponents。
            try {
                String mt = lower + "#transform";
                if (!cfg.sealTargets.contains(mt)) {
                    SealProvenance.noteAuto(mt, "仪器面哑火:transform");
                    cfg.sealTargets.add(mt);
                }
            } catch (Throwable ignored) {
            }
            // 【20261224】显式点名的 javaagent transformer 类（可能由 AppClassLoader 加载）走
            //   “目标类专用闸门”：不能因为 AppClassLoader 就挡住；否则回响的 CFT 永远封不了。
            //   安全闸（隐藏类/隔离副本/父类可解析）仍保留。
            if (!LoadedIndex.retransformAllowedForAgentTarget(c)) {
                AgentLog.count("retransformBlocked:neutralizer");
                AgentLog.throttled("neu-blocked:" + dot,
                        "[修459 中性化] retransform 闸门拒绝（不满足目标类安全闸）：" + dot);
                return false;
            }
            // 【20261224】先确保我方 transformer 还在管道里：回响的 KillerAgent/PremainEater
            //   会周期性摘第三方 transformer；若它刚被摘，直接 retransform 会没有我方回调。
            try {
                java.lang.instrument.ClassFileTransformer ours = TBAgent.proxyTransformer();
                if (ours != null) {
                    TransformerEvictor.ensureLast(inst, ours);
                }
            } catch (Throwable ignored) {
            }
            inst.retransformClasses(c);
            NEUTRALIZED.incrementAndGet();
            ActionLedger.record("tfEvict", dot + " ← 已整类封印（transform 直接返回 null）");
            AgentLog.warn("[修459 中性化] 已把第三方 transformer「" + dot
                    + "」整类封印（其 transform(...) 现在直接返回 null）——抗“摘了又重挂”（30s 后复核）");
            return true;
        } catch (Throwable t) {
            AgentLog.warn("[修459 中性化] 处理 " + dot + " 失败（下轮重试）：" + t);
            return false;
        }
    }

    /** 结构判据：来自第三方 javaagent jar（MANIFEST 含 Premain/Agent-Class）或 /mods/ 下的 jar。 */
    private static boolean isThirdPartyLoadLayer(Class<?> c, String dot) {
        try {
            java.security.CodeSource cs = c.getProtectionDomain() == null
                    ? null : c.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return false;
            }
            File jar = toFile(cs.getLocation());
            if (jar == null) {
                // union:/.../mods/xxx.jar%23N!/ 这类 ModLauncher URL 不一定是 file:；
                // 只要 URL 明示位于 mods 目录，仍按第三方 mod 层处理。
                String raw = cs.getLocation().toString().replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
                return raw.contains("/mods/") || raw.contains("%2fmods%2f") || raw.contains("!/mods/");
            }
            String p = jar.getPath();
            if (p == null) {
                return false;
            }
            String lower = p.replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("/mods/")) {
                return true;
            }
            if (!lower.endsWith(".jar")) {
                return false;
            }
            if (lower.contains("terminalbane")) {
                return false; // 我们自己
            }
            java.util.jar.JarFile jf = new java.util.jar.JarFile(jar);
            try {
                java.util.jar.Manifest mf = jf.getManifest();
                if (mf == null) {
                    return false;
                }
                java.util.jar.Attributes at = mf.getMainAttributes();
                return at.getValue("Premain-Class") != null || at.getValue("Agent-Class") != null;
            } finally {
                jf.close();
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【20261224】把 CodeSource 的 file URL 安全转成 File（%xx、中文/空格、toURI 失败都兜底）。 */
    private static File toFile(URL u) {
        if (u == null) {
            return null;
        }
        try {
            if ("file".equals(u.getProtocol())) {
                return new File(u.toURI());
            }
        } catch (Throwable ignored) {
        }
        try {
            String p = URLDecoder.decode(u.getPath(), "UTF-8");
            return new File(p);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 【20261224】候选 transformer 类：所有已加载的 ClassFileTransformer 实现类 + 本名录里能看到的 CFT 类。
     * 去重按 Class 身份；不加载新类（getAllLoadedClasses 只读已加载集合）。
     * 注意：隐藏类（名字带 /0x）无法 retransform，提前剔除。
     */
    /** 【20261224 性能】主线程 pulse 用缓存（30s 刷新一次）；后台线程保持每轮全量。 */
    private static List<Class<?>> candidatesCached(Instrumentation inst, boolean allowFullScan) {
        long now = System.currentTimeMillis();
        List<Class<?>> cached = CACHED_CANDIDATES;
        if (cached != null && !allowFullScan && now - CANDIDATES_AT_MS < CANDIDATE_TTL_MS) {
            return cached;
        }
        List<Class<?>> fresh = candidates(inst);
        CACHED_CANDIDATES = fresh;
        CANDIDATES_AT_MS = now;
        return fresh;
    }

    private static List<Class<?>> candidates(Instrumentation inst) {
        java.util.LinkedHashSet<Class<?>> out = new java.util.LinkedHashSet<Class<?>>();
        try {
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (c == null || c.isArray() || c.isPrimitive()) {
                    continue;
                }
                try {
                    if (ClassFileTransformer.class.isAssignableFrom(c) && !LoadedIndex.isHiddenClass(c)) {
                        out.add(c);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            List<Object> insts = TransformerEvictor.transformerInstances(inst);
            for (int i = 0; i < insts.size(); i++) {
                Object t = insts.get(i);
                if (t != null) {
                    out.add(t.getClass());
                }
            }
        } catch (Throwable ignored) {
        }
        return new ArrayList<Class<?>>(out);
    }

    private static void collectInfo(Object info, List<Object> out) {
        if (info == null) {
            return;
        }
        Object t = readField(info.getClass(), info, "mTransformer");
        if (t == null) {
            t = readField(info.getClass(), info, "mRawTransformer");
        }
        if (t instanceof java.lang.instrument.ClassFileTransformer) {
            out.add(t);
        }
    }

    private static Object readField(Class<?> cls, Object obj, String name) {
        Class<?> c = cls;
        while (c != null) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (Throwable ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    /** 自证行片段。 */
    public static String line() {
        return "中性化=" + NEUTRALIZED.get() + "/巡" + ROUNDS.get();
    }
}