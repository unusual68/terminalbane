package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修459 · 取长补短之一：中性化对手 transformer（学「回响物语2.0.0」的 {@code CoreTransformer.purgeTransformer}）】。
 *
 * <p>为什么比"摘掉"更强：对手（如「回响物语2.0.0」的 {@code KillerAgent.purgeTransformerManager} /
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

    private static volatile boolean started = false;
    private static final Map<String, Boolean> DONE = new HashMap<String, Boolean>();

    private Neutralizer() {
    }

    public static void start(final Instrumentation inst, final AgentConfig cfg) {
        if (started || inst == null || cfg == null) {
            return;
        }
        started = true;
        AgentLog.info("[修459 中性化] 已接线（档位=" + CounterLevel.name() + "；每 "
                + (TICK_HARD / 1000L) + "s 复查第三方 transformer，命中即封印其字节）");
        if (CounterLevel.atLeast(CounterLevel.LOCK)) {
            try {
                sweep(inst, cfg); // 锁死档：启动即全量来一次
            } catch (Throwable ignored) {
            }
        }
        ThreadGuard.runLoop("neutralizer", new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        // 【修468】降载时周期放大（它要枚举全部已加载类，最贵）
                        Thread.sleep(LoadShed.period(
                                CounterLevel.atLeast(CounterLevel.LOCK) ? TICK_LOCK : TICK_HARD));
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

    private static void sweep(Instrumentation inst, AgentConfig cfg) {
        ROUNDS.incrementAndGet();
        // 【车45BJ ·修554】开关：neutralizerWatch=false ⇒ 中性化巡检整轮跳过（连“看过名录”那行也不打）
        if (cfg == null || !cfg.neutralizerWatch) {
            return;
        }
        if (!cfg.neutralizeEnemyTransformers || !CounterLevel.atLeast(CounterLevel.HARD)) {
            return;
        }
        // 【修463 补可视】名单为空/被闸门挡住也要留一行：证明它真的看过名录
        //   （以前命中才打印 ⇒ 看不出“看过没”）
        List<Object> entries = roster(inst);
        if (entries.isEmpty()) {
            AgentLog.throttled("neu-empty", "[修459 中性化] 轮 " + ROUNDS.get()
                    + "：本轮名录为空（无 transformer 可查）");
            return;
        }
        AgentLog.throttled("neu-roster", "[修459 中性化] 轮 " + ROUNDS.get()
                + "：本轮名录 " + entries.size() + " 个（已封累计 "
                + NEUTRALIZED.get() + "）");
        int hit = 0;
        for (int i = 0; i < entries.size(); i++) {
            Object t = entries.get(i);
            if (t == null) {
                continue;
            }
            Class<?> c = t.getClass();
            String dot = c.getName();
            if (dot == null || dot.startsWith("com.terminalbane") || CallFix.isFrameworkClass(dot)) {
                continue;
            }
            if (!isThirdPartyLoadLayer(c, dot)) {
                continue;
            }
            // 【车45CO ·修568】点名范围：只中性化**点名目标**的 transformer
            //   （旧行为会把内容 mod / 友军的 transformer 也封掉 ⇒ 它们的注入链静默失效）
            if (!cfg.drillCovers(dot)) {
                AgentLog.throttled("neu-skip568:" + dot,
                        "[修459 中性化] 跳过（不在点名范围）：" + dot);
                // 【修626-I】旁听名单：名单外的第三方 transformer 也写台账 ⇒ 决定要不要加点名/加白
                ActionLedger.record("tfSkip", dot + " ← 不在点名范围，未中性化（可加到 drillTargets）");
                continue;
            }
            if (DONE.containsKey(dot)) {
                continue;
            }
            DONE.put(dot, Boolean.TRUE);
            hit++;
            neutralize(inst, cfg, c, dot);
        }
        if (hit > 0) {
            AgentLog.warn("[修459 中性化] 本轮中性化第三方 transformer " + hit + " 个（累计 "
                    + NEUTRALIZED.get() + "）—— 它们从此不改任何字节，重挂回来也是空壳");
        }
    }

    /** 实际动手：加进封印名单 + retransform（我方 transformer 会把它整类方法体改成"全返回"）。 */
    private static void neutralize(Instrumentation inst, AgentConfig cfg, Class<?> c, String dot) {
        try {
            String lower = dot.toLowerCase(java.util.Locale.ROOT);
            if (!cfg.sealClasses.contains(lower)) {
                cfg.sealClasses.add(lower);
            }
            // 【修638】统一闸门（见 LoadedIndex.retransformAllowed）
            if (!LoadedIndex.retransformAllowed(c)) {
                AgentLog.count("retransformBlocked:neutralizer");
                return;
            }
            inst.retransformClasses(c);
            NEUTRALIZED.incrementAndGet();
            ActionLedger.record("tfEvict", dot + " ← 已整类封印（transform 直接返回 null）");
            AgentLog.warn("[修459 中性化] 已把第三方 transformer「" + dot
                    + "」整类封印（其 transform(...) 现在直接返回 null）——抗“摘了又重挂”");
        } catch (Throwable t) {
            AgentLog.warn("[修459 中性化] 处理 " + dot + " 失败（跳过）：" + t);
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
            String p = cs.getLocation().getPath();
            if (p == null) {
                return false;
            }
            String lower = p.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("/mods/")) {
                return true;
            }
            if (!lower.endsWith(".jar")) {
                return false;
            }
            if (lower.contains("terminalbane")) {
                return false; // 我们自己
            }
            java.util.jar.JarFile jf = new java.util.jar.JarFile(p);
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

    /** 反射读 Instrumentation 的 transformer 名录（不同 JDK 字段名都试）。 */
    private static List<Object> roster(Instrumentation inst) {
        List<Object> out = new ArrayList<Object>();
        try {
            String[] mgrNames = {"mTransformerManager", "mRetransfomableTransformerManager",
                    "mRetransformableTransformerManager", "mRetransformerManager"};
            for (int i = 0; i < mgrNames.length; i++) {
                Object mgr = readField(inst.getClass(), inst, mgrNames[i]);
                if (mgr == null) {
                    continue;
                }
                Object list = readField(mgr.getClass(), mgr, "mTransformerList");
                if (list == null) {
                    list = readField(mgr.getClass(), mgr, "mTransformerSet");
                }
                if (list instanceof java.util.Collection) {
                    java.util.Collection<?> col = (java.util.Collection<?>) list;
                    for (Object info : col) {
                        if (info == null) {
                            continue;
                        }
                        Object t = readField(info.getClass(), info, "mTransformer");
                        if (t == null) {
                            t = readField(info.getClass(), info, "mRawTransformer");
                        }
                        if (t instanceof java.lang.instrument.ClassFileTransformer) {
                            out.add(t);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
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