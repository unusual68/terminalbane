package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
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
 * <p>本局实机：八云紫的 `ServerTickHandler` 每 tick 重建代理容器/EntitySection，日志被刷到 154MB、
 * 服务端 tick 长时间停滞；只封 `killAllEnemy` 不够（重复动作发生在 `check某渲染实体Status/restoreProxy`）。
 * 这里做一个**通用的第三方重复动作识别器**：
 * <ol>
 *   <li>触发条件（任一持续成立）：服务端 tick 平均耗时 > 200ms 连续 1.5 秒、或服务端 1.5 秒没 tick、
 *       或 `logs/latest.log` 增长速度 > 64KB/s 连续 2 拍；</li>
 *   <li>触发后用后台线程对**服务端线程**做 150ms 间隔的栈采样（最多 ~3.5 秒）；</li>
 *   <li>每份栈只认「来源在 mods/可写目录、非原版/非 JDK/非我方」的类，取连续的第三方调用链；
 *       最外层（离调用入口最近）方法计数最高者即为重复动作入口；</li>
 *   <li>只挑**无同名的非 void 重载 / 非 native / 非构造器/lambda** 的方法，调用
 *       {@link AgentSealRequest#sealTargets(java.util.List)} 让 agent 做**方法级精准哑火**
 *       （`TBAgent.sealTargetsNow`：加入 sealTargets + 立即 retransform）；</li>
 *   <li>被哑火的方法/窗口有冷却（12 秒）与总量上限（16 个），不会无限改写；若外层已封仍重复，
 *       下一窗口会尝试内层方法。</li>
 * </ol>
 * 边界：本类只读栈、只请求 agent 做方法级默认返回，不改任何表/不写游戏状态；不改原版/Forge/我方类。
 */
public final class RepeatActionBrake {

    private static final long SAMPLE_GAP_MS = 150L;
    private static final int MAX_SAMPLES = 22;
    private static final long MIN_SAMPLE_MS = 1500L;
    private static final int MIN_HITS = 8;
    private static final double MIN_SHARE = 0.35D;
    private static final long COOLDOWN_MS = 12_000L;
    private static final int MAX_SEALS = 16;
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

    /** 已请求过的方法（小写 class#method）；避免同一方法反复请求。 */
    private static final Set<String> SEALED = ConcurrentHashMap.newKeySet();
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
                    "[20261225 重复动作闸] 已启动（通用：tick 过慢/停滞/日志洪泛 ⇒ 采样服务端线程 ⇒ 精准哑火第三方重复方法）");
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
            Map<String, Integer> outer = new LinkedHashMap<String, Integer>();
            Map<String, Integer> inner = new LinkedHashMap<String, Integer>();
            int samples = 0;
            while (samples < MAX_SAMPLES) {
                if (samples >= 6 && System.currentTimeMillis() - start >= MIN_SAMPLE_MS) {
                    // 至少 1.5 秒后，继续采到 ~3.3s 或拿够样本
                }
                try {
                    StackTraceElement[] stack = st.getStackTrace();
                    if (stack != null && stack.length > 0) {
                        samples++;
                        SAMPLES.incrementAndGet();
                        String[] chain = contiguousModChain(stack);
                        if (chain != null) {
                            String in = chain[0];
                            String out = chain[chain.length - 1];
                            Integer a = outer.get(out);
                            outer.put(out, a == null ? 1 : a + 1);
                            Integer b = inner.get(in);
                            inner.put(in, b == null ? 1 : b + 1);
                        }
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
            String picked = null;
            String pickedKind = null;
            // 先外层（入口动作），再尝试内层（外层已封或外层不接受时）
            picked = pickCandidate(outer, samples, need);
            pickedKind = "outer";
            if (picked == null) {
                picked = pickCandidate(inner, samples, need);
                pickedKind = "inner";
            }
            if (picked == null) {
                if (DETECTIONS.incrementAndGet() <= 3L) {
                    GuardEvents.reportThrottled("repeatBrakeMiss",
                            "[20261225 重复动作闸] 触发（" + reason + "）但未选出可封的第三方 void 方法（采样="
                                    + samples + "，候选=" + outer.keySet() + "）");
                }
                return;
            }
            DETECTIONS.incrementAndGet();
            if (isGeneratedEventTickHandler(picked)) {
                return;
            }
            String target = resolveVoidTarget(picked);
            if (target == null) {
                GuardEvents.reportThrottled("repeatBrakeNoVoid:" + picked,
                        "[20261225 重复动作闸] 选中 " + picked + " 但非 void/重载不安全 ⇒ 本次不封（" + reason + "）");
                return;
            }
            String key = target.toLowerCase(java.util.Locale.ROOT);
            if (SEALED.contains(key)) {
                return;
            }
            boolean ok = AgentSealRequest.sealTargets(Collections.singletonList(target));
            if (ok) {
                SEALED.add(key);
                lastSealMs = System.currentTimeMillis();
                long n = SEALS.incrementAndGet();
                lastNote = target + "（" + pickedKind + "，" + reason + "，采样 " + samples + "，命中 " + need + "+）";
                GuardEvents.reportThrottled("repeatBrakeSeal:" + target,
                        "[20261225 重复动作闸] 第三方方法反复执行 ⇒ 已请求 agent 精准哑火：" + target
                                + "（" + reason + "；服务端线程采样 " + samples + " 次；累计 " + n + " 个）");
                ActionLedger.record("repeatBrake", "方法=" + target + "｜" + pickedKind + "｜" + reason
                        + "｜采样=" + samples);
            } else {
                GuardEvents.reportThrottled("repeatBrakeFail:" + target,
                        "[20261225 重复动作闸] 请求 agent 哑火失败（通道不可用/版本旧）：" + target + "｜" + reason);
            }
        } catch (Throwable t) {
            SilentWatch.note("RepeatActionBrake.sampleAndSeal", t);
        }
    }

    private static String pickCandidate(Map<String, Integer> counts, int samples, int need) {
        String best = null;
        int bestCount = 0;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            String k = e.getKey();
            int c = e.getValue() == null ? 0 : e.getValue().intValue();
            if (c < need || c < bestCount) {
                continue;
            }
            String key = k.toLowerCase(java.util.Locale.ROOT);
            if (SEALED.contains(key) || SEALED.contains(key + "()")) {
                continue;
            }
            // 【20261225 结构化安全规则】Forge 事件系统生成的 tick handler 包装类（__..._ServerTickEvent /
            //   __..._ClientTickEvent 或 ASMEventHandler）是“事件回退 tick”路径的唯一入口；哑火包装类会让
            //   依赖事件 tick 的第三方控制逻辑整体停摆而渲染仍在（表现=实体不动/不重建却还看得见）。
            //   任何 tick 多慢都不自动哑火这类包装方法。
            if (isGeneratedEventTickHandler(k)) {
                continue;
            }
            best = k;
            bestCount = c;
        }
        return best;
    }

    /**
     * 从栈顶向下找**连续的一段第三方 mod 帧**（跳过其上方的原版/JDK 帧）；
     * 返回 [0]=最内层（栈顶方向第一帧）, [len-1]=最外层（入口方向最后一帧）。
     * 只认来源在 mods/可写目录的类；原版/Forge/JDK/我方/常见库一律跳过。
     */
    private static String[] contiguousModChain(StackTraceElement[] stack) {
        try {
            List<String> chain = new ArrayList<String>(4);
            boolean inChain = false;
            for (StackTraceElement e : stack) {
                String cn = e.getClassName();
                String mn = e.getMethodName();
                if (cn == null || mn == null) {
                    continue;
                }
                boolean mod = isThirdPartyModClass(cn);
                if (!inChain) {
                    if (mod) {
                        inChain = true;
                        chain.add(cn + "#" + mn);
                    }
                } else {
                    if (mod) {
                        chain.add(cn + "#" + mn);
                    } else {
                        break;
                    }
                }
            }
            if (chain.isEmpty()) {
                return null;
            }
            return chain.toArray(new String[0]);
        } catch (Throwable t) {
            return null;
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
     * 把 class#method 变成可安全精准哑火的目标：要求类里**所有同名声明方法都是 void、
     * 非 native、非构造器/lambda**；否则返回 null（避免封了引用返回/重载造成调用方 NPE）。
     */
    private static String resolveVoidTarget(String classHashMethod) {
        try {
            int h = classHashMethod.indexOf('#');
            if (h <= 0 || h >= classHashMethod.length() - 1) {
                return null;
            }
            String cn = classHashMethod.substring(0, h);
            String mn = classHashMethod.substring(h + 1);
            if (mn.startsWith("<") || mn.startsWith("lambda$")) {
                return null;
            }
            // 【20261225】安全带：候选/解析双处拦截“事件生成的 tick handler 包装”，任何路径都不哑火它。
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
                if (m.getReturnType() != void.class || Modifier.isNative(m.getModifiers())) {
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

    /**
     * 【20261225 结构化安全规则】是否“Forge 事件生成的 tick handler 包装方法”。
     * <p>判据完全基于类名/方法名形态，不点名任何模组或业务类：
     * <ul>
     *   <li>Forge EventBus 为 {@code @SubscribeEvent} 生成的包装类命名形如
     *       {@code __<Owner>_<method>_<EventSimpleName>}（位于目标类同包）；凡其事件名为
     *       ServerTickEvent / ClientTickEvent 的包装类及其 {@code invoke}，一律不自动哑火；</li>
     *   <li>类名含 ASMEventHandler（事件处理器包装）或生成式事件总线 handler 的 invoke，同样保护。</li>
     * </ul>
     * <p>原因：这类包装类是被事件总线实际调用的替身；哑火它会让依赖事件 tick 的第三方控制器完全停摆
     * （tick/重建/索敌停止），但其渲染事件/渲染线程仍可能继续，表现为“实体还在画但永远不动/不再重建”。
     * 真实的重复开销应在业务方法/数据结构层面治理，不能靠掐事件回退 tick。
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
            // 生成的 tick handler 包装：__<Owner>_<method>_<ServerTickEvent|ClientTickEvent>
            if (simple.startsWith("__") && tickEvent) {
                return true;
            }
            // 事件处理器包装类 / 其 invoke 入口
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
