package com.terminalbane.agent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【CR86a · 2026-10-24】**「按名字摸已加载类」的唯一入口**（从 TBAgent 3400 行里拆出来的第一块）。
 *
 * <p><b>为什么拆</b>：TBAgent.java 曾 3400 行，是全工程最大的文件，且同时装着
 * 「类加载通道 / transformer / 补课队列 / 看门狗 / 诊断面」五件互不相干的事。
 * 实测 tools/complexity-report.py：单文件 3400 行（阈值 2000）。这一块是最独立、最常被别处调用的一层，先拆它。
 *
 * <p><b>要守住的四条纪律</b>（每条都对应一次真实事故）：
 * <ol>
 *   <li><b>绝不触发类加载</b>：只扫 Instrumentation.getAllLoadedClasses()。在 transform 回调里
 *       Class.forName = 启动崩（LinkageError: attempted duplicate abstract class definition，修319 事故）；</li>
 *   <li><b>跳过隔离校验副本</b>：PreSealVerify 造的同名副本会冒充真类（CR85z 定因：它把 TCCL 带偏成
 *       AppClassLoader ⇒ 每局 14 条 Could not find parent）；</li>
 *   <li><b>索引只收「关心名单」</b>：全量塞 HashMap = 5 万条 × 每秒重建 = GC 抖动（修67）；</li>
 *   <li><b>顺手认出游戏类加载器</b>并给当前线程设 TCCL（修64 / 修399，崩溃级修复）。</li>
 * </ol>
 */
final class LoadedIndex {

    /**
     * 【CR87c】AppClassLoader 下的第三方 mod 类（不是原版/Forge/我方/JDK/库）。
     * <p>这些类**不能 retransform**：Forge 重建事件 handler 时按该类的加载器解析同 jar 的父类，
     * AppClassLoader 看不到 mod jar 的兄弟类 ⇒ 每局 14 条 Could not find parent（19:03 局实证）。
     * <p>只做判据，不改字节、不触发加载。
     */
    /** 【修654】是否 AppClassLoader —— 按**类名**认，别按实例身份（Forge 下实例不同）。 */
    static boolean isAppClassLoader(ClassLoader l) {
        if (l == null) {
            return false;
        }
        if (l == ClassLoader.getSystemClassLoader()) {
            return true;
        }
        String cn = l.getClass().getName();
        return cn.endsWith("$AppClassLoader") || cn.endsWith(".AppClassLoader");
    }

    static boolean isAppLoaderThirdParty(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            ClassLoader l = c.getClassLoader();
            // 【修654】不能用 `l == getSystemClassLoader()` 判 AppClassLoader：
            //   本局（02:14:20）7 条 Could not find parent 的报错类，其 loader 打印为
            //   jdk.internal.loader.ClassLoaders$AppClassLoader@39ba5a14，而系统加载器是**另一个实例**
            //   ⇒ 旧判据认不出它，第三方类被放行去 retransform，Forge 解析父类失败。
            if (!isAppClassLoader(l)) {
                return false;
            }
            String n = c.getName().replace('.', '/');
            return !(n.startsWith("net/minecraft/") || n.startsWith("net/minecraftforge/")
                    || OursNamespace.isOursName(n) || n.startsWith("java/")
                    || n.startsWith("javax/") || n.startsWith("jdk/") || n.startsWith("sun/")
                    || n.startsWith("com/sun/") || n.startsWith("com/mojang/")
                    || n.startsWith("cpw/mods/") || n.startsWith("org/spongepowered/")
                    || n.startsWith("org/lwjgl/") || n.startsWith("io/netty/")
                    || n.startsWith("it/unimi/") || n.startsWith("org/apache/")
                    || n.startsWith("com/google/") || n.startsWith("kotlin/"));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修638 · 2026-10-28】**retransform 的唯一闸门**：这个类能不能被我们 retransform？
     *
     * <p>为什么必须收成一个入口：CR87c 的「AppClassLoader 第三方类不 retransform」原本只写在
     * {@code RetrofitExec.batch} 这一条路径上，而工程里**还有三处**直接调
     * {@code inst.retransformClasses(c)}（{@code ByteSelfProof} 抓字节、{@code HeldExempt} 解封、
     * {@code InjectSweep} 自愈）—— 它们完全绕过过滤。
     *
     * <p>实机证据（10-27 22:05 局，29 条）：报错线程是 {@code terminalbane-late-sweep-Worker}，
     * 而 {@code RetrofitExec} 那条路明明已经过滤了 ⇒ 说明触发点在别的路径上。
     *
     * <p>判据（在 {@link #isAppLoaderThirdParty} 之上再加一条）：
     * <b>父类/接口里只要有一个是该加载器解析不到的，就绝不能 retransform</b> ——
     * 因为 Forge 的 {@code EventSubclassTransformer.buildEvents} 会在 retransform 时
     * 按同一个加载器去解析父类，解析不到就抛
     * {@code Could not find parent … / ClassNotFoundException}，那一次转换就废了。
     *
     * @return true = 可以 retransform；false = 必须跳过（调用方应计数，不要静默）
     */
    static boolean retransformAllowed(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            if (IsolationCopies.isCopy(c)) {
                return false;   // 【CR85z】隔离校验副本不是"真类"，retransform 它语义上无效
            }
            // 【修1120】隐藏类（Lookup.defineHiddenClass 定义，名字带 `/0x…`）**不可 retransform**：
            //   JVMTI 规范明确排除隐藏类，retransformClasses 对它必抛 UnsupportedOperationException。
            //   旧版这里没挡 ⇒ 请求一路走到 RetrofitExec 被 catch 吞成 0 ⇒ 调用方把 0 记成"通道死了"。
            //   12-12 局实证：`ExternalModEntity/0x0000000800d9c000` 连续 6 次 0 ⇒ 整场按需改写哑火。
            // 【20261225】隐藏类经 native 解锁（清 _access_flags 隐藏位）后可 retransform：
            //   这里只拒绝"现在仍是隐藏类"的；名字带 /0x、+0x 但已解锁的放行（不再误判成 JVMTI 禁止）。
            if (isHiddenClass(c) && HiddenAccess.isHiddenNow(c)) {
                return false;
            }
            if (isAppLoaderThirdParty(c)) {
                return false;   // 【CR87c】AppClassLoader 下的第三方 mod 类
            }
            // 【修638】再核一层：父类/接口能否被该类自己的加载器解析到。
            //   为什么要这层：isAppLoaderThirdParty 只按**包名前缀**排除，
            //   而 net/minecraftforge/common/ForgeConfigSpec$LongValue 正好在白名单里
            //   ⇒ 它被放过去了，然后 Forge 解析它的父类 ConfigValue 失败（10-27 22:05 局实证）。
            return parentsResolvable(c);
        } catch (Throwable t) {
            return false;   // 判据失败 ⇒ 保守不碰（"少改一个类"比"把类改坏"便宜）
        }
    }

    /**
     * 【20261224 · 反回响】中性化“已确认为 javaagent 的第三方 transformer 类”专用通道。
     * <p>普通第三方类在 AppClassLoader 下被 {@link #isAppLoaderThirdParty} 挡掉，是为了避免
     * Forge EventSubclassTransformer 解析不到父类而报 Could not find parent。但 javaagent 的
     * transformer 类（如回响的 {@code 某外部守护GuardTransformer}/{@code ShellLoadGate}）是
     * **明确点名要封的**}，它们通常由 AppClassLoader 加载、父类只有 Object/JDK，不能因为
     * AppClassLoader 就被一刀切挡住 —— 否则 Neutralizer 永远“看得见、封不了”。
     * 这里只保留隐藏类/隔离副本/父类可解析三道安全闸，不再按 AppClassLoader 拒绝。
     */
    static boolean retransformAllowedForAgentTarget(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            if (IsolationCopies.isCopy(c)) {
                return false;
            }
            if (isHiddenClass(c)) {
                return false;
            }
            return parentsResolvable(c);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修1120】是否是 JVMTI **隐藏类**。
     *
     * <p>判据用类名而不是 {@code Class#isHidden()}：① 后者是 Java 15+ 才有的 API，而 agent 会被
     * 不同启动器在不同 JVM 上加载；② 名字判据在 {@code getAllLoadedClasses()} 里同样有效，
     * 且和我们自己的 {@code ClassMatch.isHidden} 口径一致（mod 侧也用它）。
     *
     * <p>注意：隐藏类的 {@code getName()} 形如 {@code pkg.Cls/0x0000000800d9c000}，
     * 分隔符是 **斜杠**，包分隔仍是点——所以两种都要认。
     */
    static boolean isHiddenClass(Class<?> c) {
        if (c == null) {
            return false;
        }
        try {
            String n = c.getName();
            // 【20261225】隐藏类重转换后 Class.getName() 可能由 pkg.Cls/0x… 变成 pkg.Cls+0x…；
            //   +0x 也按隐藏类名认（是否仍隐藏由 HiddenAccess.isHiddenNow 用 Class.isHidden() 判）。
            return n != null && (n.indexOf("/0x") >= 0 || n.indexOf("+0x") >= 0 || n.indexOf(".0x") >= 0);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 父类链 + 直接接口，能否被**该类自己的加载器**解析到。只读、不触发加载。 */
    private static boolean parentsResolvable(Class<?> c) {
        try {
            ClassLoader l = c.getClassLoader();
            if (l == null) {
                return true;    // bootstrap 类（JDK）不参与这个判断
            }
            for (Class<?> k = c.getSuperclass(); k != null && k != Object.class; k = k.getSuperclass()) {
                if (!resolvableBy(k.getName(), l)) {
                    return false;
                }
            }
            Class<?>[] itfs = c.getInterfaces();
            for (int i = 0; itfs != null && i < itfs.length; i++) {
                if (itfs[i] != null && !resolvableBy(itfs[i].getName(), l)) {
                    return false;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：连父类都问不出来 ⇒ 保守按"不可解析"处理由上层返回 false */
        }
        return true;
    }

    /** 这个名字能不能被该加载器找到（**只查不加载**：getResource 不初始化类）。 */
    private static boolean resolvableBy(String dotName, ClassLoader l) {
        try {
            if (dotName == null || l == null) {
                return true;
            }
            String res = dotName.replace('.', '/') + ".class";
            return l.getResource(res) != null;
        } catch (Throwable ignored) {
            return true;    // 查不了就不当成"解析不了"，避免误伤
        }
    }

    /** 游戏类加载器（从已加载的 net.minecraft.* 类身上问出来）。 */
    static volatile ClassLoader GAME_LOADER;

    /** 名字 → Class 的索引快照（只含关心名单）。 */
    private static volatile Map<String, Class<?>> SNAPSHOT;
    /** 索引快照的时间戳（TTL 内复用）。 */
    private static volatile long SNAPSHOT_AT = 0L;

    /** 【修67】索引关心名单（只这些名字会被收进小索引；别再加「全部类」）。 */
    private static volatile Set<String> WANT;

    /** 【接手轮 · 复核 P2-6】全量扫描的命中缓存（只缓存命中；未命中会随加载进度变化）。 */
    private static final Map<String, Class<?>> SCAN_CACHE = new ConcurrentHashMap<String, Class<?>>();

    private LoadedIndex() {
    }

    // ------------------------------------------------------------------ TCCL

    /**
     * 【修73 / 修399 收口】把当前线程的 context classloader 换成游戏类加载器。
     *
     * <p>为什么是崩溃级：Forge 的 eventbus（EventSubclassTransformer.buildEvents）解析事件父类时
     * 用的是线程 TCCL；我方后台线程默认是 App loader ⇒ ClassNotFoundException ⇒
     * "An error occurred building event handler" ⇒ 之后谁注册这个事件谁就崩
     * （实测：Error computing listener list for EntityJoinLevelEvent ⇒ MOD LOADING FAILED）。
     *
     * <p>纪律：我方创建的每一个后台线程，第一件事就是调用本方法。
     * TBAgent.applyGameContextLoader() 是它的转发口，外部调用点不需要改。
     */
    static void applyGameContextLoader() {
        try {
            ClassLoader gl = GAME_LOADER;
            if (gl != null && Thread.currentThread().getContextClassLoader() != gl) {
                Thread.currentThread().setContextClassLoader(gl);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:LoadedIndex");
        }
    }

    /** 认出游戏类加载器（第一次看到 net.minecraft.* 时调用一次）。 */
    private static void recognize(Class<?> c) {
        try {
            if (GAME_LOADER != null || c == null) {
                return;
            }
            String n = c.getName();
            if (n == null || !n.startsWith("net.minecraft.")) {
                return;
            }
            ClassLoader l = c.getClassLoader();
            if (l == null) {
                return;
            }
            GAME_LOADER = l;
            AgentLog.info("已认出游戏类加载器：" + l.getClass().getName()
                    + "（以后所有「按名字摸游戏类」都走它）");
            applyGameContextLoader(); // 【修73】顺手把本线程的 context CL 换成它
        } catch (Throwable ignored) {
            AgentLog.count("silent:LoadedIndex");
        }
    }

    // ------------------------------------------------------------------ 索引

    private static Set<String> want() {
        Set<String> w = WANT;
        if (w != null) {
            return w;
        }
        Set<String> set = new HashSet<String>();
        for (String n : BaneTransformer.VANILLA_WATCH) {
            set.add(n.replace('/', '.'));
        }
        set.add("net.minecraftforge.server.ServerLifecycleHooks");
        set.add("net.minecraft.client.Minecraft");
        set.add("net.minecraft.client.multiplayer.ClientLevel");
        WANT = set;
        return set;
    }

    /** 刷新「名字 → Class」索引（TTL 内复用；顺手认出游戏类加载器）。 */
    static Map<String, Class<?>> snapshot(java.lang.instrument.Instrumentation inst, long ttlMs) {
        Map<String, Class<?>> cur = SNAPSHOT;
        long now = TrustedClock.monoMillis();
        long ttl = Math.max(1000L, ttlMs);
        if (cur != null && now - SNAPSHOT_AT < ttl) {
            return cur;
        }
        Set<String> want = want();
        Map<String, Class<?>> map = new HashMap<String, Class<?>>();
        try {
            if (inst != null) {
                for (Class<?> c : inst.getAllLoadedClasses()) {
                    if (c == null) {
                        continue;
                    }
                    if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本别冒充游戏类 / 污染索引
                        continue;
                    }
                    String n = c.getName();
                    if (n == null) {
                        continue;
                    }
                    if (want.contains(n)) {
                        map.put(n, c);
                        continue;
                    }
                    recognize(c);
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:LoadedIndex");
        }
        SNAPSHOT = map;
        SNAPSHOT_AT = now;
        return map;
    }

    /** 按斜杠类名取已加载类（绝不触发加载）。 */
    static Class<?> bySlashName(java.lang.instrument.Instrumentation inst, String slash) {
        try {
            if (slash == null || slash.isEmpty() || inst == null) {
                return null;
            }
            String dot = slash.replace('/', '.');
            for (Class<?> c : inst.getAllLoadedClasses()) {
                try {
                    if (IsolationCopies.isCopy(c)) {   // 【CR85z】
                        continue;
                    }
                    if (c != null && dot.equals(c.getName())) {
                        recognize(c);
                        return c;
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:LoadedIndex");
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:LoadedIndex");
        }
        return null;
    }

    /**
     * 按名字取已加载的类：先查索引，未命中再全量扫一遍（不加载、只比较名字），命中结果进缓存。
     *
     * <p>为什么不退回 Class.forName：见类注释第 1 条（修319 启动崩）。
     * 返回 null 的语义 = 「还没加载」⇒ 调用方按「不阻断」处理。
     */
    static Class<?> find(java.lang.instrument.Instrumentation inst, Map<String, Class<?>> index, String name) {
        if (name == null) {
            return null;
        }
        String dot = name.indexOf('/') >= 0 ? name.replace('/', '.') : name;
        if (index != null) {
            Class<?> c = index.get(dot);
            if (c != null) {
                recognize(c);
                return c;
            }
        }
        Class<?> hit = SCAN_CACHE.get(dot);
        if (hit != null) {
            return hit;
        }
        try {
            if (inst != null) {
                for (Class<?> c : inst.getAllLoadedClasses()) {
                    if (IsolationCopies.isCopy(c)) {   // 【CR85z】
                        continue;
                    }
                    if (c != null && dot.equals(c.getName())) {
                        if (SCAN_CACHE.size() > 512) {
                            SCAN_CACHE.clear();
                        }
                        SCAN_CACHE.put(dot, c);
                        recognize(c);
                        return c;
                    }
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:LoadedIndex");
        }
        return null;
    }

    /** 【修66】只在索引里找（最便宜的一档；mod 加载期够用）。 */
    static Class<?> only(Map<String, Class<?>> index, String name) {
        if (name == null || index == null) {
            return null;
        }
        String dot = name.indexOf('/') >= 0 ? name.replace('/', '.') : name;
        return index.get(dot);
    }

    /** 自证行（自检/体检页读）。 */
    static String line() {
        Map<String, Class<?>> s = SNAPSHOT;
        return "类索引=快照" + (s == null ? "无" : s.size() + "条")
                + "/扫描缓存" + SCAN_CACHE.size()
                + "｜游戏类加载器=" + (GAME_LOADER == null ? "未认出" : GAME_LOADER.getClass().getSimpleName());
    }
}
