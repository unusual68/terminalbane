package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修690 D3】**私生加载器审计**：找出"不是已知加载器、却定义了一堆类"的 ClassLoader。
 *
 * <p>动机（反编译实证）：外部模组 {@code OriginalWeaverLoader} 用
 * {@code jdk.internal.misc.Unsafe.defineClass0} + 自定义 ClassLoader（父 = platform）定义自己的类，
 * 这些类的 jar 里确实有同名 class ⇒ {@link ByteSelfProof} 的"双源一致"会放过它们；
 * {@link ClassOrigin} 只看 codeSource，null 也不判红。这里补**加载器身份**这一路。
 *
 * <p>判据是结构性的：只认已知加载器（bootstrap / app / platform / ModLauncher / 我方）；
 * 其它 loader 只记账，不自动封、不改字节。自证行 {@code 私生加载器=类N/加载器M/可疑K}。
 *
 * <p>开关 {@link AgentConfig#orphanLoaderAudit}（默认 true）；60 秒一轮，只读。
 */
public final class OrphanLoaderAudit {

    /** 非白名单 loader 定义的类数。 */
    public static final AtomicLong CLASSES = new AtomicLong();
    /** 非白名单 loader 数。 */
    public static final AtomicLong LOADERS = new AtomicLong();
    /** 可疑（自定义 ClassLoader + 无 ProtectionDomain/codeSource）的类数。 */
    public static final AtomicLong SUSPECT = new AtomicLong();
    /** 扫描轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    /** 【性能】从 60s 降到 300s：getAllLoadedClasses 全量分组在低端机上是明显尖峰；审计不需要分钟级。 */
    private static final long TICK_MS = 300_000L;
    private static volatile boolean started;
    /** 【修968】已就"该加载器类名"警告过的集合（降噪；只在 suspect 时使用）。 */
    private static final java.util.Set<String> WARNED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile String lastNote = "未测";
    private static volatile long lastRoundMs;

    private OrphanLoaderAudit() {
    }

    /** 启动（幂等）。 */
    public static void start(final Instrumentation inst, final AgentConfig cfg) {
        if (started || inst == null || cfg == null || !cfg.orphanLoaderAudit) {
            return;
        }
        started = true;
        ThreadGuard.runLoop("orphan-loader-audit", new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(TICK_MS);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    try {
                        // 【性能】只在地图就绪后扫；启动/加载期的全类枚举会与类加载抢锁。
                        if (!BootQuiet.done() || !TBAgent.gameReadyConfirmed()) {
                            continue;
                        }
                        scan(inst);
                    } catch (Throwable t) {
                        AgentLog.count("silent:OrphanLoaderAudit");
                    }
                }
            }
        });
    }

    /** 单轮扫描（测试也可直接调）。 */
    public static void scan(Instrumentation inst) {
        if (inst == null) {
            return;
        }
        ROUNDS.incrementAndGet();
        lastRoundMs = TrustedClock.monoMillis();
        Map<ClassLoader, List<Class<?>>> groups = new IdentityHashMap<ClassLoader, List<Class<?>>>();
        Class<?>[] all;
        try {
            all = inst.getAllLoadedClasses();
        } catch (Throwable t) {
            return;
        }
        for (Class<?> c : all) {
            try {
                if (c == null || c.isArray() || c.isPrimitive()) {
                    continue;
                }
                // 【修690 D3】排除我方隔离校验副本：它们不是世界里的真类。
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                ClassLoader loader = c.getClassLoader();
                if (loader != null && IsolationCopies.isCopyLoader(loader)) {
                    continue;
                }
                if (loader == null || isAllowedLoader(loader.getClass().getName())) {
                    continue;
                }
                List<Class<?>> list = groups.get(loader);
                if (list == null) {
                    list = new ArrayList<Class<?>>(8);
                    groups.put(loader, list);
                }
                if (list.size() < 16) {
                    list.add(c);
                }
            } catch (Throwable ignored) {
                /* 允许：单类失败跳过 */
            }
        }
        if (groups.isEmpty()) {
            lastNote = "无（第 " + ROUNDS.get() + " 轮）";
            return;
        }
        long loaders = LOADERS.addAndGet(groups.size());
        for (Map.Entry<ClassLoader, List<Class<?>>> en : groups.entrySet()) {
            ClassLoader loader = en.getKey();
            List<Class<?>> list = en.getValue();
            CLASSES.addAndGet(list.size());
            boolean suspect = false;
            for (Class<?> c : list) {
                try {
                    ProtectionDomain pd = c.getProtectionDomain();
                    if (pd == null || pd.getCodeSource() == null
                            || pd.getCodeSource().getLocation() == null) {
                        suspect = true;
                        break;
                    }
                } catch (Throwable ignored) {
                    suspect = true;
                    break;
                }
            }
            if (suspect) {
                SUSPECT.addAndGet(list.size());
            }
            lastNote = en.getKey().getClass().getName() + "（" + list.size() + " 类）";
            // 【修968】同类加载器只警告一次（原来是每一轮、每一个实例都打 ⇒ 一局几百条）。
            //   计数照旧累加，需要明细时看 summaryLine / 台账。
            boolean firstForThisLoader = suspect && WARNED.add(en.getKey().getClass().getName());
            if (loaders <= 8L || firstForThisLoader) {
                StringBuilder names = new StringBuilder();
                for (int i = 0; i < Math.min(5, list.size()); i++) {
                    if (i > 0) {
                        names.append(',');
                    }
                    names.append(list.get(i).getName());
                }
                AgentLog.warn("[修690 私生加载器] loader=" + en.getKey().getClass().getName()
                        + " parent=" + (en.getKey().getParent() == null ? "null" : en.getKey().getParent().getClass().getName())
                        + " 类数=" + list.size() + " 可疑=" + suspect + " 样本=" + names);
            }
        }
    }

    /** 已知加载器白名单（结构性；不点名 mod）。 */
    static boolean isAllowedLoader(String name) {
        if (name == null) {
            return true;
        }
        return name.equals("jdk.internal.loader.ClassLoaders$AppClassLoader")
                || name.equals("jdk.internal.loader.ClassLoaders$PlatformClassLoader")
                || name.equals("sun.misc.Launcher$AppClassLoader")
                || name.equals("cpw.mods.cl.ModuleClassLoader")
                || name.equals("cpw.mods.modlauncher.TransformingClassLoader")
                || name.startsWith("com.terminalbane.agent.")
                || name.startsWith("com.terminalbane.core.")
                // 【修968】★降噪★：JDK 自己给自己生成的加载器，不是"私生"。
                //   实测（11-27 14:14 局）：349 条 [修690] 里 332 条是
                //   jdk.internal.reflect.DelegatingClassLoader（**每次反射调用**生成一个 MethodAccessor 加载器，
                //   每个实例都"没有 ProtectionDomain" ⇒ 被判 suspect ⇒ 每个都打一条 WARN）。
                //   真正该看的"对手自定义加载器"被埋在这堆噪声里，而且这些 WARN 全写 sdcard 日志。
                || name.startsWith("jdk.internal.reflect.")
                || name.startsWith("sun.reflect.")
                || name.startsWith("jdk.proxy")
                || name.startsWith("com.sun.proxy.$Proxy")
                || name.startsWith("org.openjdk.nashorn.")
                || name.startsWith("jdk.internal.loader.Loader$");
    }

    /** 自证行片段。 */
    public static String summary() {
        return "私生加载器=类" + CLASSES.get() + "/加载器" + LOADERS.get() + "/可疑" + SUSPECT.get()
                + "（" + lastNote + "）";
    }

    /** 测试隔离用。 */
    public static void reset() {
        CLASSES.set(0L);
        LOADERS.set(0L);
        SUSPECT.set(0L);
        ROUNDS.set(0L);
        lastNote = "未测";
    }
}
