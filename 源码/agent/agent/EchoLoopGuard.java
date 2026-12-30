package com.terminalbane.agent;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261224 · 回响对等】循环守卫（学习自 某外部实现 EchoLoopGuard / 某外部守护LoopGuard）：
 * 每 60 秒对全部线程采样一次栈指纹（前 3 帧 class+method+line 哈希）；同一线程名连续 3 次采样指纹相同
 * 且线程状态 RUNNABLE ⇒ 记 WARN（**只告警，绝不终止/中断线程**——默认安全档；开关 echoLoopGuard）。
 *
 * <p>纯 JDK；采样成本常数级；任何异常静默。由 {@link EchoIntercept#maintain} 在心跳线程按 60s 节流调用。
 */
final class EchoLoopGuard {

    private EchoLoopGuard() {
    }

    private static final int STUCK_THRESHOLD = 3;
    /** 【20261227 热修】原 60s 采样 × 3 次才判定，长达 3 分钟才看到循环；缩到 15s（约 45s 内识别）。 */
    private static final long SAMPLE_INTERVAL_NS = 15_000_000_000L;
    private static final long AUTO_SEAL_INTERVAL_NS = 5_000_000_000L;
    private static final int LOG_LIMIT = 30;
    private static final int MAX_AUTO_SEALS = 12;
    private static final AtomicLong AUTO_SEALS = new AtomicLong();
    private static final AtomicLong AUTO_SEAL_SKIPS = new AtomicLong();
    private static volatile long lastAutoSealNs = 0L;
    private static final Set<String> AUTO_SEALED = ConcurrentHashMap.newKeySet();

    private static final class Probe {
        int hash;
        int sameCount;
        String topFrame;
    }

    private static final Map<String, Probe> PROBES = new HashMap<String, Probe>();
    private static final AtomicLong SAMPLES = new AtomicLong();
    private static final AtomicLong STUCK_HITS = new AtomicLong();
    private static final AtomicLong REPORTED = new AtomicLong();
    private static final AtomicLong LAST_SAMPLE_NS = new AtomicLong();
    private static volatile String lastNote = "-";

    /** 心跳线程调用：按开关 + 60s 节流采样（首调立即采一次）。 */
    static void maybeSample(AgentConfig cfg) {
        try {
            if (cfg == null || !cfg.enabled || !cfg.echoLoopGuard) {
                return;
            }
            long now = System.nanoTime();
            long last = LAST_SAMPLE_NS.get();
            if (last != 0L && now - last < SAMPLE_INTERVAL_NS) {
                return;
            }
            if (!LAST_SAMPLE_NS.compareAndSet(last, now)) {
                return;
            }
            sampleOnce();
        } catch (Throwable ignored) {
        }
    }

    /** 采样一次（也供测试调用）。 */
    static synchronized void sampleOnce() {
        try {
            SAMPLES.incrementAndGet();
            Thread current = Thread.currentThread();
            Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            if (all == null) {
                return;
            }
            for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                Thread th = e.getKey();
                if (th == null || th == current || !th.isAlive()) {
                    continue;
                }
                String name = null;
                try {
                    name = th.getName();
                } catch (Throwable ignored) {
                }
                if (name == null || isFrameworkThreadName(name)) {
                    continue;
                }
                StackTraceElement[] stack = e.getValue();
                if (stack == null || stack.length == 0) {
                    continue;
                }
                if (observe(name, stack, th.getState())) {
                    long n = REPORTED.incrementAndGet();
                    if (n <= LOG_LIMIT || n % 100 == 0L) {
                        Probe p = PROBES.get(name);
                        AgentLog.warn("[回响拦截·循环守卫] 线程疑似死循环 " + name
                                + "（连续 " + (p == null ? STUCK_THRESHOLD : p.sameCount) + " 次采样同栈，栈顶 "
                                + topFrame(stack) + "；仅告警，不终止线程；累计=" + STUCK_HITS.get() + "）");
                    }
                    // 【20261227 热修】同一栈连续多次仍 RUNNABLE ⇒ 不再只告警：把该线程栈顶的
                    //   第三方业务方法封成默认返回（同栈空转的“重复动作”当场哑火）。
                    //   只在“连续 3 次相同栈”且是第三方 mod 类时才动手；默认开，可用 -Dtb.echoLoopSeal=0 关。
                    try {
                        autoSeal(name, stack, th);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (PROBES.size() > 256) {
                Iterator<Map.Entry<String, Probe>> it = PROBES.entrySet().iterator();
                int remove = PROBES.size() - 128;
                for (int i = 0; i < remove && it.hasNext(); i++) {
                    it.next();
                    it.remove();
                }
            }
        } catch (Throwable ignored) {
            // 诊断失败不影响主流程
        }
    }

    /**
     * 观察一次栈样本（可单测）：同一 name 指纹连续相同 ≥3 且 state==RUNNABLE ⇒ true（疑似死循环）。
     * 只读/只计数，不触碰线程。
     */
    static synchronized boolean observe(String name, StackTraceElement[] stack, Thread.State state) {
        try {
            if (name == null || stack == null || stack.length == 0) {
                return false;
            }
            int hash = fingerprint(stack);
            Probe p = PROBES.get(name);
            if (p == null) {
                p = new Probe();
                PROBES.put(name, p);
            }
            if (hash == p.hash) {
                p.sameCount++;
            } else {
                p.hash = hash;
                p.sameCount = 1;
            }
            p.topFrame = topFrame(stack);
            lastNote = name + "×" + p.sameCount + "@" + p.topFrame;
            if (p.sameCount >= STUCK_THRESHOLD && state == Thread.State.RUNNABLE) {
                STUCK_HITS.incrementAndGet();
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【20261227 热修】自动封印开关（默认开；-Dtb.echoLoopSeal=0 可关）。 */
    private static boolean autoSealEnabled() {
        try {
            String v = System.getProperty("tb.echoLoopSeal", "1");
            return !("0".equals(v) || "false".equalsIgnoreCase(v) || "off".equalsIgnoreCase(v));
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * 对“连续同栈仍 RUNNABLE”的第三方线程做精准哑火：只选栈顶前 16 帧中来源在 mods/ 或可写目录的类，
     * 且同名方法全部为 void/原始类型/可返回空集合的接口；每 5 秒最多一次、会话内最多 12 个目标。
     * 不改原版/Forge/我方类；不动线程本身（不 interrupt）。
     */
    private static void autoSeal(String threadName, StackTraceElement[] stack, Thread th) {
        try {
            if (!autoSealEnabled()) {
                return;
            }
            long now = System.nanoTime();
            if (AUTO_SEALS.get() >= MAX_AUTO_SEALS) {
                return;
            }
            if (lastAutoSealNs != 0L && now - lastAutoSealNs < AUTO_SEAL_INTERVAL_NS) {
                return;
            }
            ClassLoader cl = null;
            try {
                cl = th.getContextClassLoader();
            } catch (Throwable ignored) {
            }
            if (cl == null) {
                cl = TBAgent.class.getClassLoader();
            }
            List<String> targets = new ArrayList<String>();
            // 【20261227 热修】优先外层（离线程入口近）的第三方帧：外层方法才是循环控制器；
            //   内层查询/判断被单独封未必能终止循环。从深到浅扫前 48 帧。
            int lim = Math.min(stack.length, 48);
            for (int i = lim - 1; i >= 0 && targets.size() < 2; i--) {
                StackTraceElement f = stack[i];
                if (f == null) {
                    continue;
                }
                String cn = f.getClassName();
                String mn = f.getMethodName();
                if (cn == null || mn == null || !isThirdPartyName(cn)) {
                    continue;
                }
                if (mn.startsWith("<") || mn.startsWith("lambda$") || cn.contains("$$Lambda$")
                        || cn.indexOf("/0x") >= 0) {
                    continue;
                }
                String target = safeSealTarget(cn, mn, cl);
                if (target == null) {
                    continue;
                }
                String key = target.toLowerCase(Locale.ROOT);
                if (!AUTO_SEALED.contains(key) && !targets.contains(target)) {
                    targets.add(target);
                }
            }
            if (targets.isEmpty()) {
                AUTO_SEAL_SKIPS.incrementAndGet();
                return;
            }
            int r = TBAgent.sealTargetsNow(targets);
            if (r >= 0) {
                for (String t : targets) {
                    AUTO_SEALED.add(t.toLowerCase(Locale.ROOT));
                }
                lastAutoSealNs = now;
                AUTO_SEALS.addAndGet(targets.size());
                AgentLog.warn("[回响拦截·循环守卫] 线程 " + threadName + " 反复同栈 RUNNABLE ⇒ 已请求精准封印："
                        + targets + "（agent 返回=" + r + "；自动封印累计=" + AUTO_SEALS.get() + "）");
            } else {
                AUTO_SEAL_SKIPS.incrementAndGet();
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isThirdPartyName(String cn) {
        if (cn == null || cn.isEmpty()) {
            return false;
        }
        if (cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("jdk.")
                || cn.startsWith("sun.") || cn.startsWith("com.sun.") || cn.startsWith("net.minecraftforge.")
                || cn.startsWith("cpw.") || cn.startsWith("org.spongepowered.") || cn.startsWith("com.mojang.")
                || cn.startsWith("io.netty.") || cn.startsWith("it.unimi.") || cn.startsWith("org.objectweb.")
                || cn.startsWith("org.apache.") || cn.startsWith("com.google.") || cn.startsWith("org.lwjgl.")
                || cn.startsWith("kotlin.") || cn.startsWith("oshi.") || cn.startsWith("org.slf4j.")
                || cn.startsWith("com.terminalbane.") || cn.startsWith("org.jetbrains.")
                || cn.startsWith("scala.") || cn.startsWith("org.openjdk.") || cn.startsWith("mio.")
                || cn.startsWith("com.tungsten.")) {
            return false;
        }
        return true;
    }

    private static String safeSealTarget(String cn, String mn, ClassLoader cl) {
        try {
            String simple = cn.substring(cn.lastIndexOf('.') + 1);
            String sl = simple.toLowerCase(Locale.ROOT);
            if (simple.startsWith("__") || sl.contains("asmeventhandler")) {
                return null;
            }
            // 容器/数据面/遍历面方法不自动封（与 BytecodeEditor.dataPlane626 同口径；避免把循环里的集合通道封砖）。
            if (mn.equals("add") || mn.equals("addAll") || mn.equals("remove") || mn.equals("removeAll")
                    || mn.equals("retainAll") || mn.equals("clear") || mn.equals("put") || mn.equals("putAll")
                    || mn.equals("putIfAbsent") || mn.equals("offer") || mn.equals("poll") || mn.equals("push")
                    || mn.equals("pop") || mn.equals("set") || mn.equals("get") || mn.equals("getOrDefault")
                    || mn.equals("contains") || mn.equals("containsKey") || mn.equals("containsValue")
                    || mn.equals("containsAll") || mn.equals("isEmpty") || mn.equals("size")
                    || mn.equals("iterator") || mn.equals("listIterator") || mn.equals("toArray")
                    || mn.equals("keySet") || mn.equals("values") || mn.equals("entrySet")
                    || mn.equals("compute") || mn.equals("computeIfAbsent") || mn.equals("computeIfPresent")
                    || mn.equals("merge") || mn.equals("replace") || mn.equals("replaceAll")
                    || mn.equals("sort") || mn.equals("removeIf") || mn.equals("forEach")
                    || mn.equals("equals") || mn.equals("hashCode") || mn.equals("spliterator")
                    || mn.equals("stream") || mn.equals("parallelStream") || mn.equals("clone")) {
                return null;
            }
            Class<?> c = null;
            // 【20261227 热修】优先从 agent 的“已加载类”索引取（游戏类在子 classloader 里，
            //   线程上下文加载器不一定看得见；索引只读、不触发新类加载）。
            try {
                c = TBAgent.loadedBySlashName(cn.replace('.', '/'));
            } catch (Throwable ignored) {
            }
            if (c == null) {
                try {
                    c = Class.forName(cn, false, cl);
                } catch (Throwable t) {
                    try {
                        c = Class.forName(cn, false, ClassLoader.getSystemClassLoader());
                    } catch (Throwable t2) {
                        return null;
                    }
                }
            }
            boolean third = false;
            try {
                third = ClassOrigin.fromMods(c.getProtectionDomain()) || ClassOrigin.fromWritable(c.getProtectionDomain());
            } catch (Throwable ignored) {
            }
            if (!third) {
                return null;
            }
            boolean found = false;
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(mn)) {
                    continue;
                }
                found = true;
                if (Modifier.isNative(m.getModifiers()) || !safeReturn(m.getReturnType())) {
                    return null;
                }
            }
            return found ? (cn + "#" + mn) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean safeReturn(Class<?> rt) {
        try {
            if (rt == null) {
                return false;
            }
            // 【安全】与 mod 侧重口径：自动封只接受 void 与 boolean；数值返回/其它引用返回不自动封。
            if (rt == Void.TYPE || rt == Boolean.TYPE) {
                return true;
            }
            return rt == java.util.List.class || rt == java.util.Collection.class
                    || rt == java.lang.Iterable.class || rt == java.util.Set.class
                    || rt == java.util.Map.class || rt == java.util.Optional.class;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int fingerprint(StackTraceElement[] stack) {
        int h = 17;
        for (int i = 0; i < Math.min(3, stack.length); i++) {
            StackTraceElement f = stack[i];
            if (f == null) {
                continue;
            }
            h = 31 * h + f.getClassName().hashCode();
            h = 31 * h + f.getMethodName().hashCode();
            h = 31 * h + f.getLineNumber();
        }
        return h;
    }

    private static String topFrame(StackTraceElement[] stack) {
        StackTraceElement f = stack[0];
        return f == null ? "?" : f.getClassName() + "." + f.getMethodName();
    }

    private static boolean isFrameworkThreadName(String name) {
        return name.contains("Render") || name.contains("Server") || name.contains("main")
                || name.contains("Reference Handler") || name.contains("Finalizer")
                || name.contains("Signal Dispatcher") || name.contains("Common-Cleaner")
                || name.contains("Notification Thread") || name.contains("Attach Listener")
                || name.contains("Worker") || name.contains("worker")
                || name.contains("ForkJoinPool") || name.contains("CommonPool")
                || name.contains("modloading") || name.contains("Netty")
                || name.contains("terminalbane") || name.contains("tb-")
                || name.contains("DestroyJavaVM");
    }

    static String summaryLine() {
        return "循环守卫=样本" + SAMPLES.get() + "/疑似" + STUCK_HITS.get() + "/告警" + REPORTED.get()
                + "/自动封" + AUTO_SEALS.get() + "/跳过" + AUTO_SEAL_SKIPS.get()
                + "（最近：" + lastNote + "）";
    }
}
