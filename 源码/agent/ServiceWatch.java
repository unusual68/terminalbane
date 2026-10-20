package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修460 · 取长补短之刀A（agent 侧）：服务表自证 + 被摘找回】。
 *
 * <p>对手实证：「回响物语2.0.0」的 {@code ArtemisExcluder.detachThirdPartyServiceJars()} /
 * {@code excludeThirdPartyMods()} 会**把第三方从加载体系里摘掉**（服务 jar 被 detach、mod 不被加载）。
 * 被摘之后是"静默失效"：没有异常、没有日志，只是桥/封印不再工作。
 *
 * <p>本类做两件事（全结构判据，不点名任何 mod）：
 * <ol>
 *   <li><b>服务表基线</b>：用 {@code getAllLoadedClasses()} 数出"实现了 {@code ITransformationService}
 *       （modlauncher 的加载服务接口）的类"的集合（按类名判接口，跨类加载器也成立）⇒ 基线；
 *       之后每 30s 复查：**数量减少** ⇒ 台账点名"服务被摘/被卸载"；</li>
 *   <li><b>被摘找回</b>：一旦发现服务减少（或由 {@link ReflectSentry} 报桥失效）⇒
 *       调 {@code TBAgent.retrofitClassesByNames(BaneTransformer.VANILLA_WATCH)} **把原版类上的桥/改写重新铺一遍**
 *       （这是"摘了就补"的最小可用形态）；另外档位 ≥2 时每 10 分钟**无条件补课一次**，抵消极安静的剥离。</li>
 * </ol>
 */
public final class ServiceWatch {

    /** 当前服务类数。 */
    public static final AtomicLong SERVICES = new AtomicLong();
    /** 服务数减少（疑似被摘）次数。 */
    public static final AtomicLong DETACHED = new AtomicLong();
    /** 触发补课（找回）次数。 */
    public static final AtomicLong REPAIRS = new AtomicLong();

    private static final long TICK_MS = 30000L;
    private static final long SELF_HEAL_MS = 600000L; // 10 分钟一次无条件补课

    private static volatile boolean started = false;
    private static volatile int baseline = -1;
    /** 【修465】服务类**名单**基线（不再只看数量：能点名「谁不见了」）。 */
    private static volatile java.util.Set<String> baseNames = null;
    private static volatile long lastRepairMs = 0L;

    private ServiceWatch() {
    }

    public static void start(final Instrumentation inst, final AgentConfig cfg) {
        if (started) {
            return;
        }
        started = true;
        ThreadGuard.runLoop("servicewatch", new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(LoadShed.period(TICK_MS)); // 【修468】降载放大
                    } catch (InterruptedException ie) {
                        return;
                    }
                    try {
                        tick(inst, cfg);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        AgentLog.info("[修460 服务表] 已接线（每 30s 复查 modlauncher 服务类；减少 ⇒ 点名 + 补课找回）");
    }

    private static void tick(Instrumentation inst, AgentConfig cfg) {
        // 【修465】取**名单**（不是数量）
        java.util.Set<String> names = serviceClassNames(inst);
        int n = names.size();
        SERVICES.set(n);
        if (n <= 0) {
            // 【修463 补可视】以前这里静默 return ⇒ 看不出它到底跑没跑
            AgentLog.throttled("sw-nosvc", "[修460 服务表] 复查第 " + SERVICES.get()
                    + " 轮：尚未见到 modlauncher 服务类（可能尚未加载完）");
            return;
        }
        if (baseline < 0) {
            baseline = n;
            baseNames = names;
            AgentLog.info("[修460 服务表] 基线：modlauncher 服务类 " + n + " 个（名单已记档）");
            return;
        }
        // 【修465】点名：谁不见了（ServiceGuard / Excluder 类手法会**精确摘某一个**，看数量看不出来）
        java.util.Set<String> gone = new java.util.HashSet<String>(baseNames);
        gone.removeAll(names);
        if (!gone.isEmpty()) {
            DETACHED.incrementAndGet();
            AgentLog.warn("[修460 服务表] 服务类**减少 " + gone.size() + " 个**：" + gone
                    + " ⇒ 疑被对手摘掉/卸载（detachThirdPartyServiceJars / ServiceGuard 类手法）；立即补课找回");
            repair("服务被摘");
        }
        java.util.Set<String> added = new java.util.HashSet<String>(names);
        added.removeAll(baseNames);
        if (!added.isEmpty()) {
            AgentLog.info("[修460 服务表] 服务类新增 " + added.size() + " 个（审计）：" + added);
        }
        baseline = n;
        baseNames = names;
        long now = TrustedClock.monoMillis();
        if (CounterLevel.atLeast(CounterLevel.HARD) && now - lastRepairMs > SELF_HEAL_MS) {
            lastRepairMs = now;
            repair("定期自愈");
        }
    }

    /** 把原版类上的桥/改写重新铺一遍（"被摘找回"）。 */
    static void repair(String why) {
        try {
            int ok = TBAgent.retrofitClassesByNames(BaneTransformer.VANILLA_WATCH);
            REPAIRS.incrementAndGet();
            AgentLog.info("[修460 找回] 已补课原版类 " + ok + "/" + BaneTransformer.VANILLA_WATCH.size()
                    + "（原因：" + why + "；累计 " + REPAIRS.get() + " 次）");
        } catch (Throwable t) {
            AgentLog.warn("[修460 找回] 补课失败：" + t);
        }
    }

    /** 数"实现了 modlauncher 加载服务接口"的已加载类。 */
    private static int countServiceClasses(Instrumentation inst) {
        int n = 0;
        try {
            Class<?>[] all = inst == null ? null : inst.getAllLoadedClasses();
            if (all == null) {
                return 0;
            }
            Set<String> seen = new HashSet<String>();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || c.isInterface() || c.isPrimitive() || c.isArray()) {
                    continue;
                }
                if (implementsLoadService(c) && seen.add(c.getName())) {
                    n++;
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 【修465】服务类**名单**（比数量敏感得多）。 */
    private static java.util.Set<String> serviceClassNames(Instrumentation inst) {
        java.util.Set<String> out = new java.util.HashSet<String>();
        try {
            Class<?>[] all = inst == null ? null : inst.getAllLoadedClasses();
            if (all == null) {
                return out;
            }
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || c.isInterface() || c.isPrimitive() || c.isArray()) {
                    continue;
                }
                if (implementsLoadService(c)) {
                    out.add(c.getName());
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 结构判据：接口链里出现 ITransformationService（不看是哪一家）。 */
    private static boolean implementsLoadService(Class<?> c) {
        try {
            Class<?> k = c;
            while (k != null) {
                Class<?>[] ifs = k.getInterfaces();
                for (int i = 0; i < ifs.length; i++) {
                    Class<?> f = ifs[i];
                    if (f == null) {
                        continue;
                    }
                    String n = f.getName();
                    if (n != null && n.endsWith("ITransformationService")) {
                        return true;
                    }
                    if (implementsLoadService(f)) {
                        return true;
                    }
                }
                k = k.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 自证行片段。 */
    public static String line() {
        return "服务表(agent)=" + SERVICES.get() + "/摘" + DETACHED.get() + "/补" + REPAIRS.get();
    }
}