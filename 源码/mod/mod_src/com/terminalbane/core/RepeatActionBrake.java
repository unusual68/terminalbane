package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225】**重复动作闸（通用，不点名 mod）**。
 *
 * <p>本局实机：第三方自愈/清场/回响循环把服务端 tick 拖到几十秒甚至不再前进；只封 `void` 方法不够
 * （旧版只选一个层，而且选中非 void 就放弃）。【20261227 热修】：
 * <ul>
 *   <li>触发：服务端 tick 过慢/停滞/日志洪泛；单机暂停/加载期不触发（避免把暂停当卡死）；</li>
 *   <li>采样：服务端线程 150ms 间隔，统计**栈内所有**第三方帧（不只最外/最内层），
 *       这样被 LambdaForm/JDK 反射隔开的调用方也能被看到；</li>
 *   <li>选择：按出现频率排序，跳过 Forge 自动生成的事件 tick 包装、lambda/隐藏类/构造器；
 *       每窗口最多封 {@link #MAX_TARGETS_PER_WINDOW} 个，总上限 {@link #MAX_SEALS}；</li>
 *   <li>安全默认：只有 void、boolean，以及 List/Collection/Iterable/Set/Map/Optional 这类
 *       “空集合即安全”的返回类型可自动封（agent 侧会把它们写成新建空集合，不送 null）；
 *       int/long/float/double 等数值返回与其它引用返回一律拒绝（避免把对手缓存/索引逻辑打崩）；</li>
 *   <li>重试：同一目标 30 秒内不重复请求，超过可重试（对手可能重定义还原）；</li>
 *   <li>暂停：{@link ClientPause#paused()} 或加载期直接跳过，并重置计时。</li>
 * </ul>
 * 边界：本类只读栈、只请求 agent 做方法级默认返回；不改原版/框架/我方类。
 */
public final class RepeatActionBrake {

    private static final long SAMPLE_GAP_MS = 150L;
    private static final int MAX_SAMPLES = 22;
    private static final long MIN_SAMPLE_MS = 1500L;
    private static final int MIN_HITS = 8;
    private static final double MIN_SHARE = 0.35D;
    private static final long COOLDOWN_MS = 12_000L;
    private static final long RETRY_MS = 30_000L;
    private static final int MAX_SEALS = 24;
    private static final int MAX_TARGETS_PER_WINDOW = 3;
    private static final float SLOW_TICK_MS = 200.0F;
    private static final long SLOW_HOLD_MS = 1500L;
    private static final long LOG_FLOOD_BYTES_PER_SEC = 64L * 1024L;

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean SAMPLING = new AtomicBoolean(false);
    private static final AtomicLong SEALS = new AtomicLong();
    private static final AtomicLong DETECTIONS = new AtomicLong();
    private static final AtomicLong SAMPLES = new AtomicLong();
    private static volatile long lastSealMs = 0L;
    private static volatile long lastServerTickMs = 0L;
    private static volatile Thread serverThread;
    private static volatile ClassLoader serverLoader;
    private static volatile MinecraftServer serverRef;
    private static volatile String lastNote = "尚未触发";

    /** 已请求过的方法（小写 class#method）→ 上次请求时刻；30 秒后允许重试。 */
    private static final Map<String, Long> SEAL_REQ_AT = new ConcurrentHashMap<String, Long>();
    /** 类 → 是否来自第三方 mod/可写目录（加载一次，缓存）。 */
    private static final Map<String, Boolean> MOD_CACHE = new ConcurrentHashMap<String, Boolean>();

    private RepeatActionBrake() {
    }

    /** 由 GuardTicker 每个服务端 tick 开头调用（O(1)，只更新时间戳/线程引用）。 */
    public static void onServerTick(MinecraftServer server) {
        try {
            lastServerTickMs = System.currentTimeMillis();
            serverRef = server;
            Thread t = Thread.currentThread();
            serverThread = t;
            serverLoader = t.getContextClassLoader();
            if (BaneConfig.repeatActionBrake) {
                ensureStarted();
            }
        } catch (Throwable ignored) {
            /* 允许：采样器启动失败不能影响 tick */
        }
    }

    private static void ensureStarted() {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        try {
            Thread t = new Thread(RepeatActionBrake::loop, "tb-repeat-brake");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
            GuardEvents.reportThrottled("repeatBrakeStart",
                    "[20261225 重复动作闸] 已启动（通用：tick 过慢/停滞/日志洪泛 ⇒ 采样服务端线程 ⇒ 自动封反复执行的第三方方法）");
        } catch (Throwable t) {
            STARTED.set(false);
            SilentWatch.note("RepeatActionBrake.ensureStarted", t);
        }
    }

    private static void loop() {
        long lastLen = -1L;
        double bytesPerSecEma = 0.0D;
        long slowSince = 0L;
        long floodSince = 0L;
        while (true) {
            try {
                Thread.sleep(250L);
                if (!BaneConfig.repeatActionBrake) {
                    lastLen = -1L;
                    bytesPerSecEma = 0.0D;
                    slowSince = 0L;
                    floodSince = 0L;
                    continue;
                }
                long now = System.currentTimeMillis();
                // 【20261227 热修】单机暂停/世界加载期：服务端本来就不 tick，不能把暂停当循环来封方法。
                if (ClientPause.paused() || ClientPause.loading()) {
                    lastServerTickMs = now;
                    slowSince = 0L;
                    floodSince = 0L;
                    lastLen = -1L;
                    bytesPerSecEma = 0.0D;
                    continue;
                }
                String reason = null;

                // ① 日志洪泛（按 250ms 采样长度，EMA 换算成 B/s）
                long len = logLength();
                if (len >= 0L) {
                    if (lastLen >= 0L && len >= lastLen) {
                        double inst = (len - lastLen) * 4.0D;
                        bytesPerSecEma = bytesPerSecEma * 0.65D + inst * 0.35D;
                        if (bytesPerSecEma > LOG_FLOOD_BYTES_PER_SEC) {
                            if (floodSince == 0L) {
                                floodSince = now;
                            } else if (now - floodSince >= 1000L) {
                                reason = "日志洪泛 " + ((long) bytesPerSecEma / 1024L) + "KB/s";
                            }
                        } else if (now - floodSince >= 3000L) {
                            floodSince = 0L;
                        }
                    } else {
                        lastLen = len;
                    }
                }
                lastLen = len;

                // ② 服务端 tick 过慢 / 停滞
                long lastTick = lastServerTickMs;
                if (lastTick > 0L && serverThread != null && serverThread.isAlive()) {
                    long age = now - lastTick;
                    if (age >= 1500L) {
                        reason = "服务端 tick 停滞 " + age + "ms";
                    } else {
                        MinecraftServer srv = serverRef;
                        float avg = -1.0F;
                        try {
                            if (srv != null) {
                                avg = srv.getAverageTickTime();
                            }
                        } catch (Throwable ignored) {
                        }
                        if (avg > SLOW_TICK_MS) {
                            if (slowSince == 0L) {
                                slowSince = now;
                            } else if (now - slowSince >= SLOW_HOLD_MS) {
                                reason = "服务端 tick 过慢 " + String.format(java.util.Locale.ROOT, "%.0f", avg) + "ms";
                            }
                        } else {
                            slowSince = 0L;
                        }
                    }
                }

                if (reason == null) {
                    continue;
                }
                if (now - lastSealMs < COOLDOWN_MS || SEALS.get() >= MAX_SEALS) {
                    continue;
                }
                if (!SAMPLING.compareAndSet(false, true)) {
                    continue;
                }
                try {
                    sampleAndSeal(reason);
                    floodSince = 0L;
                    slowSince = 0L;
                } finally {
                    SAMPLING.set(false);
                }
            } catch (InterruptedException ie) {
                return;
            } catch (Throwable t) {
                SilentWatch.note("RepeatActionBrake.loop", t);
            }
        }
    }

    private static long logLength() {
        try {
            File f = new File(System.getProperty("user.dir", "."), "logs/latest.log");
            if (!f.isFile()) {
                f = new File("logs/latest.log");
            }
            return f.isFile() ? f.length() : -1L;
        } catch (Throwable t) {
            return -1L;
        }
    }

    /** 采一个窗口的服务端线程栈，选出反复出现的第三方入口并请 agent 精准哑火。 */
    private static void sampleAndSeal(String reason) {
        try {
            Thread st = serverThread;
            if (st == null || !st.isAlive()) {
                return;
            }
            long start = System.currentTimeMillis();
            Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
            Map<String, Integer> depth = new LinkedHashMap<String, Integer>();
            int samples = 0;
            while (samples < MAX_SAMPLES) {
                try {
                    StackTraceElement[] stack = st.getStackTrace();
                    if (stack != null && stack.length > 0) {
                        samples++;
                        SAMPLES.incrementAndGet();
                        countModFrames(stack, counts, depth);
                    }
                } catch (Throwable ignored) {
                    /* 允许：线程已退出/不可读 */
                }
                if (samples >= MAX_SAMPLES) {
                    break;
                }
                Thread.sleep(SAMPLE_GAP_MS);
                if (System.currentTimeMillis() - start > 5000L) {
                    break;
                }
            }
            if (samples < 4) {
                return;
            }
            int need = Math.max(MIN_HITS, (int) Math.ceil(samples * MIN_SHARE));
            final Map<String, Integer> fDepth = depth;
            List<String> ordered = new ArrayList<String>(counts.keySet());
            Collections.sort(ordered, new Comparator<String>() {
                @Override
                public int compare(String a, String b) {
                    int ca = counts.containsKey(a) ? counts.get(a).intValue() : 0;
                    int cb = counts.containsKey(b) ? counts.get(b).intValue() : 0;
                    if (ca != cb) {
                        return Integer.compare(cb, ca);
                    }
                    // 【20261227 热修】同样出现次数时优先“外层（离入口近）”的调用者：
                    //   外层业务方法才是循环控制器；内层查询/判断被单独封未必能终止循环。
                    int da = fDepth.containsKey(a) ? fDepth.get(a).intValue() : 0;
                    int db = fDepth.containsKey(b) ? fDepth.get(b).intValue() : 0;
                    return Integer.compare(db, da);
                }
            });
            long now = System.currentTimeMillis();
            List<String> targets = new ArrayList<String>();
            for (String frame : ordered) {
                if (targets.size() >= MAX_TARGETS_PER_WINDOW) {
                    break;
                }
                Integer cc = counts.get(frame);
                if (cc == null || cc.intValue() < need) {
                    continue;
                }
                if (isGeneratedEventTickHandler(frame)) {
                    continue;
                }
                String target = resolveSealableTarget(frame);
                if (target == null || targets.contains(target)) {
                    continue;
                }
                String key = target.toLowerCase(java.util.Locale.ROOT);
                Long at = SEAL_REQ_AT.get(key);
                if (at != null && now - at.longValue() < RETRY_MS) {
                    continue;
                }
                targets.add(target);
            }
            if (targets.isEmpty()) {
                if (DETECTIONS.incrementAndGet() <= 3L) {
                    GuardEvents.reportThrottled("repeatBrakeMiss",
                            "[20261225 重复动作闸] 触发（" + reason + "）但未选出可封第三方方法（采样=" + samples
                                    + "，候选=" + topCandidates(ordered, counts, 6) + "）");
                }
                return;
            }
            DETECTIONS.incrementAndGet();
            boolean ok = AgentSealRequest.sealTargets(targets);
            if (ok) {
                for (String target : targets) {
                    SEAL_REQ_AT.put(target.toLowerCase(java.util.Locale.ROOT), Long.valueOf(now));
                }
                lastSealMs = now;
                long n = SEALS.addAndGet(targets.size());
                lastNote = targets + "（" + reason + "，采样 " + samples + "，命中 " + need + "+）";
                GuardEvents.reportThrottled("repeatBrakeSeal:" + targets.get(0),
                        "[20261225 重复动作闸] 第三方方法反复执行 ⇒ 已请求 agent 精准哑火：" + targets
                                + "（" + reason + "；服务端线程采样 " + samples + " 次；累计 " + n + " 个）");
                ActionLedger.record("repeatBrake", "方法=" + targets + "｜" + reason + "｜采样=" + samples);
            } else {
                GuardEvents.reportThrottled("repeatBrakeFail:" + targets.get(0),
                        "[20261225 重复动作闸] 请求 agent 哑火失败（通道不可用/版本旧）：" + targets + "｜" + reason);
            }
        } catch (Throwable t) {
            SilentWatch.note("RepeatActionBrake.sampleAndSeal", t);
        }
    }

    private static String topCandidates(List<String> ordered, Map<String, Integer> counts, int max) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String k : ordered) {
            if (n >= max) {
                break;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(k).append("×").append(counts.get(k));
            n++;
        }
        return sb.toString();
    }

    /** 统计栈内**所有**第三方帧（不要求连续，能跨过 LambdaForm/反射/JDK 帧），并记录最外层深度。 */
    private static void countModFrames(StackTraceElement[] stack, Map<String, Integer> counts,
                                       Map<String, Integer> depth) {
        try {
            int lim = Math.min(stack.length, 64);
            for (int i = 0; i < lim; i++) {
                StackTraceElement e = stack[i];
                if (e == null) {
                    continue;
                }
                String cn = e.getClassName();
                String mn = e.getMethodName();
                if (cn == null || mn == null || mn.startsWith("<") || cn.indexOf("/0x") >= 0
                        || cn.contains("$$Lambda$") || mn.startsWith("lambda$")) {
                    continue;
                }
                if (!isThirdPartyModClass(cn)) {
                    continue;
                }
                String key = cn + "#" + mn;
                if (isGeneratedEventTickHandler(key)) {
                    continue;
                }
                Integer a = counts.get(key);
                counts.put(key, Integer.valueOf(a == null ? 1 : a.intValue() + 1));
                Integer d = depth.get(key);
                if (d == null || i > d.intValue()) {
                    depth.put(key, Integer.valueOf(i));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isThirdPartyModClass(String cn) {
        try {
            if (cn == null || cn.isEmpty()) {
                return false;
            }
            if (cn.startsWith("com.terminalbane.") || cn.startsWith("com.tungsten.")
                    || cn.startsWith("mio.") || cn.startsWith("cpw.") || cn.startsWith("com.mojang.")
                    || cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("jdk.")
                    || cn.startsWith("sun.") || cn.startsWith("com.sun.") || cn.startsWith("org.lwjgl.")
                    || cn.startsWith("org.spongepowered.") || cn.startsWith("it.unimi.")
                    || cn.startsWith("io.netty.") || cn.startsWith("com.google.")
                    || cn.startsWith("org.apache.") || cn.startsWith("org.slf4j.")
                    || cn.startsWith("org.objectweb.") || cn.startsWith("org.jetbrains.")
                    || cn.startsWith("kotlin.") || cn.startsWith("scala.")) {
                return false;
            }
            if (cn.indexOf("/0x") >= 0 || cn.contains("$$Lambda$")) {
                return false;
            }
            Boolean cached = MOD_CACHE.get(cn);
            if (cached != null) {
                return cached.booleanValue();
            }
            boolean mod = false;
            Class<?> c = loadClass(cn);
            if (c != null) {
                try {
                    mod = !ClassOrigin.sameCodeSourceAsSelf(c)
                            && (ClassOrigin.fromMods(c) || ClassOrigin.fromWritable(c));
                } catch (Throwable ignored) {
                }
            }
            if (MOD_CACHE.size() > 4096) {
                MOD_CACHE.clear();
            }
            MOD_CACHE.put(cn, Boolean.valueOf(mod));
            return mod;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Class<?> loadClass(String cn) {
        ClassLoader[] loaders = new ClassLoader[]{
                serverLoader, RepeatActionBrake.class.getClassLoader(),
                Thread.currentThread().getContextClassLoader(), ClassLoader.getSystemClassLoader()};
        for (ClassLoader cl : loaders) {
            if (cl == null) {
                continue;
            }
            try {
                // 注意：initialize=false，只取来源/方法表，不触发对方静态初始化
                return Class.forName(cn, false, cl);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * 把 class#method 变成可安全精准哑火的目标：
     * <ul>
     *   <li>所有同名声明方法都必须是 void / 原始类型 / 可安全返回空集合的接口；</li>
     *   <li>非 native、非构造器/lambda、非事件生成的 tick 包装；</li>
     *   <li>否则返回 null（避免封了引用返回/重载造成调用方 NPE）。</li>
     * </ul>
     */
    private static String resolveSealableTarget(String classHashMethod) {
        try {
            int h = classHashMethod.indexOf('#');
            if (h <= 0 || h >= classHashMethod.length() - 1) {
                return null;
            }
            String cn = classHashMethod.substring(0, h);
            String mn = classHashMethod.substring(h + 1);
            if (mn.startsWith("<") || mn.startsWith("lambda$") || isDataPlaneName(mn)) {
                return null;
            }
            if (isGeneratedEventTickHandler(classHashMethod)) {
                return null;
            }
            Class<?> c = loadClass(cn);
            if (c == null) {
                return null;
            }
            Method[] ms = c.getDeclaredMethods();
            boolean found = false;
            for (Method m : ms) {
                if (!m.getName().equals(mn)) {
                    continue;
                }
                found = true;
                if (Modifier.isNative(m.getModifiers()) || !safeReturn(m.getReturnType())) {
                    return null;
                }
            }
            if (!found) {
                return null;
            }
            return cn + "#" + mn;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 容器/数据面/遍历面方法名：agent 侧 dataPlane626 必拒；这里先跳过，避免浪费窗口与标记。 */
    private static boolean isDataPlaneName(String mn) {
        if (mn == null) {
            return true;
        }
        return mn.equals("add") || mn.equals("addAll") || mn.equals("remove") || mn.equals("removeAll")
                || mn.equals("retainAll") || mn.equals("clear") || mn.equals("put") || mn.equals("putAll")
                || mn.equals("putIfAbsent") || mn.equals("offer") || mn.equals("poll") || mn.equals("push")
                || mn.equals("pop") || mn.equals("set") || mn.equals("get") || mn.equals("getOrDefault")
                || mn.equals("contains") || mn.equals("containsKey") || mn.equals("containsValue")
                || mn.equals("containsAll") || mn.equals("isEmpty") || mn.equals("size")
                || mn.equals("iterator") || mn.equals("listIterator") || mn.equals("toArray")
                || mn.equals("keySet") || mn.equals("values") || mn.equals("entrySet")
                || mn.equals("compute") || mn.equals("computeIfAbsent") || mn.equals("computeIfPresent")
                || mn.equals("merge") || mn.equals("replace") || mn.equals("replaceAll")
                || mn.equals("sort") || mn.equals("removeIf") || mn.equals("addFirst") || mn.equals("addLast")
                || mn.equals("removeFirst") || mn.equals("removeLast") || mn.equals("offerFirst")
                || mn.equals("offerLast") || mn.equals("peek") || mn.equals("peekFirst") || mn.equals("peekLast")
                || mn.equals("first") || mn.equals("last") || mn.equals("floor") || mn.equals("ceiling")
                || mn.equals("higher") || mn.equals("lower") || mn.equals("headMap") || mn.equals("tailMap")
                || mn.equals("subMap") || mn.equals("subList") || mn.equals("addElement")
                || mn.equals("removeElement") || mn.equals("forEach") || mn.equals("equals")
                || mn.equals("hashCode") || mn.equals("spliterator") || mn.equals("stream")
                || mn.equals("parallelStream") || mn.equals("clone") || mn.equals("writeObject")
                || mn.equals("readObject") || mn.equals("addSuppressed");
    }

    /** 可安全写默认返回的类型：void/原始类型 + 可返回空集合的常见接口（agent 侧对应 emptyList/emptySet/emptyMap/empty）。 */
    private static boolean safeReturn(Class<?> rt) {
        try {
            if (rt == null) {
                return false;
            }
            // 【安全】自动封只接受 void 与 boolean 原始类型；int/long/float/double 等数值返回不自动封
            //   （强制为 0 可能让对手缓存/索引逻辑异常甚至抛错；只保留语义上“是/否”的判断入口与空集合）。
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

    /**
     * 【20261225 结构化安全规则】是否“Forge 事件生成的 tick handler 包装方法”。
     * <p>判据完全基于类名/方法名形态，不点名任何模组或业务类：
     * <ul>
     *   <li>Forge EventBus 为 {@code @SubscribeEvent} 生成的包装类命名形如
     *       {@code __<Owner>_<method>_<EventSimpleName>}（位于目标类同包）；凡其事件名为
     *       ServerTickEvent / ClientTickEvent 的包装类及其 {@code invoke}，一律不自动哑火；</li>
     *   <li>类名含 ASMEventHandler（事件处理器包装）或生成式事件总线 handler 的 invoke，同样保护。</li>
     * </ul>
     */
    private static boolean isGeneratedEventTickHandler(String classHashMethod) {
        if (classHashMethod == null) {
            return false;
        }
        try {
            int h = classHashMethod.indexOf('#');
            String cn = h > 0 ? classHashMethod.substring(0, h) : classHashMethod;
            String mn = (h > 0 && h < classHashMethod.length() - 1) ? classHashMethod.substring(h + 1) : "";
            String simple = cn.substring(cn.lastIndexOf('.') + 1);
            String sl = simple.toLowerCase(java.util.Locale.ROOT);
            String cl = cn.toLowerCase(java.util.Locale.ROOT);
            boolean tickEvent = sl.contains("servertickevent") || sl.contains("clienttickevent");
            if (simple.startsWith("__") && tickEvent) {
                return true;
            }
            if (cl.contains("asmeventhandler") || sl.contains("asmeventhandler")) {
                return true;
            }
            if ("invoke".equals(mn) && tickEvent) {
                return true;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 自检行（后续可挂到 GuardPulse）。 */
    public static String line() {
        return "重复动作闸=" + (BaneConfig.repeatActionBrake ? "开" : "关") + "｜采样" + SAMPLES.get()
                + "/检测" + DETECTIONS.get() + "/已封" + SEALS.get() + "｜最近：" + lastNote;
    }
}
