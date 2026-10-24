package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * TerminalBane「真·硬拦截」javaagent 入口。
 * <p>
 * 启动参数：{@code -javaagent:/storage/emulated/0/FCL/terminalbane-agent.jar}（可选 {@code =配置文件路径}）。
 * <p>
 * 能力：在类加载期直接改写对手 mod 的字节码（Mixin 之后、JVM 定义之前）：
 * ① 吞掉对手的 System.exit / Runtime.halt / Runtime.exit（对手关不掉游戏）；
 * ② 拦截对手类发起的线程启动；
 * ③ 封印对手的判定函数（isName / isDeath / isLifeLocked … 恒返回默认值）。
 * 全部行为由配置文件控制，见 {@link AgentConfig}。
 */
public final class TBAgent {

    /** 全局配置（Hooks 也要用）。 */
    public static volatile AgentConfig CFG;
    /** 【接手轮 · 2026-10-15】当前 mods 目录（供 {@link CrashCapture} 推版本目录；CFG 未就绪时给默认值）。 */
    static String currentModsDir() {
        try {
            AgentConfig c = CFG;
            if (c != null && c.modsDir != null && c.modsDir.length() > 0) {
                return c.modsDir;
            }
        } catch (Throwable ignored) {
            /* 允许：读不到就用默认（CrashCapture 对不存在的路径会各自跳过） */
        }
        return "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods";
    }
    /** 【第32轮修91】当前 transformer（供"配置热重载"换引用用）。 */
    static volatile BaneTransformer TRANSFORMER;
    /** 【修417】注册到 Instrumentation 的**动态代理**（持有它才能正确 remove/重注册）。 */
    static volatile java.lang.instrument.ClassFileTransformer TRANSFORMER_PROXY;

    /** 启动参数审计摘要（第27轮，供 GUI 显示）。 */
    public static volatile String AUDIT = "";

    /** 【修617】本次使用的配置路径（供「立即应用」重读）。 */
    static volatile String CFG_PATH_USED = null;

    /** 第31轮修12：Instrumentation（主动反注入用）。 */
    private static volatile Instrumentation INST;

    // ================= 第31轮修64：能看到「游戏类」的通道 =================
    // 根因：Forge/ModLauncher 把游戏类丢在**子 classloader**（TransformingClassLoader）里，
    // agent 自己的 Class.forName（system/app loader）看不见它们 ⇒
    // 「游戏就绪」判据 / 主动反注入 / 补课 全都静默失效（实测：世界里了还报「三个判据都没命中」）。
    // 修法：从 getAllLoadedClasses() 建「名字 → Class」索引，所有“按名字摸游戏类”的地方都走它。

    /** 游戏类加载器（从已加载的 net.minecraft.* 类身上问出来）。 */
    private static volatile ClassLoader GAME_LOADER;
    /** 名字 → Class 的索引快照。 */
    private static volatile java.util.Map<String, Class<?>> LOADED_INDEX;
    /** 索引快照的时间戳（1 秒内复用）。 */
    private static volatile long LOADED_INDEX_AT = 0L;
    /** 【车45S】修457 抗摘的“摘→重挂”限频时间戳：上一次真重挂的时刻（同类动作 ≥30s 只做一次，其余只计数）。
     *  依据：第45R 盘点里 `[修457 抗摘]` 一局 33 条、`selfMiss` 涨到 100+ ⇒ 反复 remove+add 白烧 CPU 与日志。 */
    private static volatile long LAST_REATTACH_457 = 0L;

    /**
     * 【修320】按**斜杠类名**从「已加载类」里取一个 Class —— **绝不触发类加载**。
     * <p>为什么不复用 {@link #loadedIndex()}：它只挑“关心名单”里的类；而桥的 owner（EntityLookup、
     * EntityTickList、EntitySection、ServerLevel…）不都在名单里。
     * <p>为什么不能用 {@code Class.forName}：在 **transform 内部**调它 = 在类加载过程中触发新的类加载
     * ⇒ 实测直接崩：{@code LinkageError: loader 'TRANSFORMER' attempted duplicate abstract class
     * definition for net.minecraft.world.entity.Entity}（修319 的预检就是这么崩的）。
     * <p>开销：遍历一次 {@code getAllLoadedClasses()}；调用方（BridgePrecheck）有缓存 ⇒ 每类只查一次。
     */
    static Class<?> loadedBySlashName(String slash) {
        try {
            if (slash == null || slash.length() == 0) {
                return null;
            }
            Instrumentation inst = INST;
            if (inst == null) {
                return null;
            }
            String dot = slash.replace('/', '.');
            for (Class<?> c : inst.getAllLoadedClasses()) {
                try {
                    if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本不是"已加载的真类"
                        continue;
                    }
                    if (c != null && dot.equals(c.getName())) {
                        if (GAME_LOADER == null && dot.startsWith("net.minecraft.") && c.getClassLoader() != null) {
                            GAME_LOADER = c.getClassLoader();
                        }
                        return c;
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        return null;
    }

    /** 刷新「名字 → Class」索引（1 秒内复用；顺手认出游戏类加载器）。 */
    private static java.util.Map<String, Class<?>> loadedIndex() {
        java.util.Map<String, Class<?>> cur = LOADED_INDEX;
        long now = TrustedClock.monoMillis();
        long ttl = (CFG == null ? 5000L : Math.max(1000L, CFG.indexTtlMs)); // 第31轮修67
        if (cur != null && now - LOADED_INDEX_AT < ttl) {
            return cur;
        }
        // 【第31轮修67】不再“把所有类都塞进 HashMap”（5 万条 × 每秒重建 = GC 抖动）——
        // 只挑我们要关心的那一小撮名字（关心名单），顺手认出游戏类加载器。
        java.util.Set<String> want = indexWant();
        java.util.Map<String, Class<?>> map = new java.util.HashMap<String, Class<?>>();
        try {
            Instrumentation inst = INST;
            if (inst != null) {
                for (Class<?> c : inst.getAllLoadedClasses()) {
                    if (c == null) {
                        continue;
                    }
                    if (IsolationCopies.isCopy(c)) {   // 【CR85z】别让副本冒充游戏类 / 污染索引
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
                    if (GAME_LOADER == null && n.startsWith("net.minecraft.") && c.getClassLoader() != null) {
                        GAME_LOADER = c.getClassLoader();
                        AgentLog.info("已认出游戏类加载器：" + GAME_LOADER.getClass().getName()
                                + "（以后所有“按名字摸游戏类”都走它）");
                        applyGameContextLoader(); // 【第31轮修73】顺手把本线程的 context CL 换成它
                    }
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        LOADED_INDEX = map;
        LOADED_INDEX_AT = now;
        return map;
    }

    /**
     * 【接手轮 · 复核 P2-6】按名字取**已加载**的类：**绝不触发类加载**。
     *
     * <p>为什么必须这样：本方法的主要调用者是 {@code BridgePrecheck}（在 **transform 回调里**跑）。
     * 而它以前在索引未命中时会退回 {@code tryLoad(...)}＝{@code Class.forName(dot, false, loader)} ——
     * 那正是本工程**踩过两次启动崩**的形态：
     * {@code LinkageError: attempted duplicate abstract class definition}（修319 的原始事故，
     * 以及 2026-10-16 13:34/13:35 那次进不去游戏）。
     *
     * <p>而现在「已加载类索引」只收 {@code VANILLA_WATCH}（原版宿主）那一小撮名字，**根本不含第三方类的桥**
     * ⇒ BridgePrecheck 问的 owner 必然未命中 ⇒ 必然走到 {@code Class.forName}。这就是隐患本身。
     *
     * <p>改法：未命中就退回**一次全量扫描**（只比较名字，不加载），并缓存命中结果（未命中不缓存，
     * 免得把"当时还没加载"钉死）。返回 null 的语义与调用方约定一致：**不阻断替换**（交给运行时三层查找）。
     */
    private static Class<?> findInIndex(java.util.Map<String, Class<?>> index, String name) {
        if (name == null) {
            return null;
        }
        String dot = name.indexOf('/') >= 0 ? name.replace('/', '.') : name;
        if (index != null) {
            Class<?> c = index.get(dot);
            if (c != null) {
                return c;
            }
        }
        // 【接手轮 · 复核 P2-6】★不再 tryLoad（Class.forName）★：transform 里加载类 = 启动崩的同类形态。
        Class<?> hit = SCAN_CACHE.get(dot);
        if (hit != null) {
            return hit;
        }
        try {
            Instrumentation inst = INST;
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
                        return c;
                    }
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        return null;   // 没加载过 ⇒ 返回空（调用方按"不阻断"处理）
    }

    /** 【接手轮 · 复核 P2-6】全量扫描的命中缓存（只缓存**命中**；未命中会随加载进度变化）。 */
    private static final java.util.Map<String, Class<?>> SCAN_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Class<?>>();

    /**
     * 【第31轮修73】把**当前线程的 context classloader** 换成游戏类加载器。
     * <p>为什么必须：Forge 的 eventbus 转换器（{@code EventSubclassTransformer.buildEvents}）解析事件的
     * 父类时用的是 **线程 context classloader**；我们的后台线程默认是 App loader ⇒
     * 它会把 `…PlayerContainerEvent` 这类事件类解析成 `ClassNotFoundException`
     * ⇒ “An error occurred building event handler” ⇒ 之后谁注册这个事件谁就崩（实测日志实证）。
     */
    /**
     * 【第31轮修73 / 修399 收口】把当前线程的 **context classloader** 换成游戏类加载器。
     *
     * <p><b>为什么这是崩溃级修复</b>：本局（13:17）启动崩在
     * `Error computing listener list for EntityJoinLevelEvent` ⇒ `MOD LOADING FAILED`，
     * 日志铁证在**我们自己的线程**上：
     * <pre>
     *   [tb-inject-sweep/ERROR]: Could not find parent net/minecraftforge/event/level/LevelEvent
     *       for class net/minecraftforge/event/level/LevelEvent$Save in classloader
     *       jdk.internal.loader.ClassLoaders$AppClassLoader
     *   [tb-inject-sweep/ERROR]: An error occurred building event handler
     *   java.lang.ClassNotFoundException: net.minecraftforge.event.level.LevelEvent
     * </pre>
     * ⇒ 我方后台线程没设 TCCL，Forge 事件系统在**它自己的线程上下文**里解析事件父类时用了 AppClassLoader
     * ⇒ 解析失败被 eventbus 缓存 ⇒ 后续 `EntityJoinLevelEvent` 监听器列表计算失败 ⇒ **整个 mod 加载失败**。
     *
     * <p>⇒ 纪律（修399 起）：**我方创建的每一个后台线程，第一件事就是调用本方法**。
     */
    static void applyGameContextLoader() {
        try {
            ClassLoader gl = GAME_LOADER;
            if (gl != null && Thread.currentThread().getContextClassLoader() != gl) {
                Thread.currentThread().setContextClassLoader(gl);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /** 【第31轮修67】索引关心名单（只这些名字会被收进小索引；别再加“全部类”）。 */
    private static volatile java.util.Set<String> INDEX_WANT;

    private static java.util.Set<String> indexWant() {
        java.util.Set<String> w = INDEX_WANT;
        if (w != null) {
            return w;
        }
        java.util.Set<String> set = new java.util.HashSet<String>();
        for (String n : BaneTransformer.VANILLA_WATCH) {
            set.add(n.replace('/', '.'));
        }
        set.add("net.minecraftforge.server.ServerLifecycleHooks");
        set.add("net.minecraft.client.Minecraft");
        set.add("net.minecraft.client.multiplayer.ClientLevel");
        INDEX_WANT = set;
        return set;
    }

    /** 【第31轮修66】**只在“已加载类索引”里找**（绝不触发类加载）—— mod 加载期只能这样摸游戏类。 */
    private static Class<?> indexOnly(String name) {
        if (name == null) {
            return null;
        }
        String dot = name.indexOf('/') >= 0 ? name.replace('/', '.') : name;
        java.util.Map<String, Class<?>> idx = loadedIndex();
        return idx == null ? null : idx.get(dot);
    }

    /** 【第31轮修66】是否已经看到过 mod 的标记文件（= 客户端已在跑，可以安全反射客户端世界）。 */
    private static volatile boolean FLAG_SEEN = false;
    /** 【第31轮修68】agent 启动时刻（用来判断标记文件是不是“上一局留下的”）。 */

    /** 【修424】隐藏类哨兵聚合（每分钟一行）。 */
    private static final java.util.Set<String> hidden386Last =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private static volatile long hidden386AggMs = 0L;
    private static final long START_MS = TrustedClock.monoMillis();
    /** 【第31轮修68】硬闸：只有确认“游戏真的就绪”之后，才允许对游戏类做 getDeclaredMethods 之类的反射。 */
    static volatile boolean READY_CONFIRMED = false;

    /**
     * 【第31轮修66】读 mod 写的“就绪标记文件”（零反射、零类加载）。
     * <p>mod 侧在客户端 tick 里写：还没进世界 → {@code world=0}；进了世界 → {@code world=1}。
     * <p>为什么不用反射问游戏：{@code Class.getMethod()} 会**加载签名里的所有类型**，
     * 在 mod 加载期会把 Forge 的事件类用错 classloader 提前定义 ⇒ 把 Forge 的 eventbus 转换搞坏 ⇒ 崩。
     */
    /** 【修378】内存可信通道里的就绪位（"world=0"/"world=1"）：由 mod 侧经桥直接投递，
     *  **不经过文件与 HMAC** ⇒ 彻底绕开“会话密钥/两份实例”造成的不确定性（文件通道保留作兜底）。
     *  安全性：只有同 JVM 内、且通过 {@link OursOnly} 调用者校验的我方代码能写（对手改文件没用）。 */
    private static volatile String MEM_READY = null;

    /** 【修626-AS · C】把"点名 jar 里的类名"（最多 N 个，斜杠式）交给 mod，用于**静态根枚举**。
     *  <p>只读 jar 目录条目名（**不解析字节**）⇒ 很便宜；结果缓存，避免重复扫盘。 */
    /** 【修626-AT · 3+8】全部 jar（含框架/加载器 jar）的类名，给 mod 做静态根枚举。 */
    public static java.util.List<String> allClassNames() {
        try {
            OursOnly.requireTrusted("TBAgent.allClassNames");     // 【修626-AY F10】
            return InjectPrefixScan.allClassNames(CFG, 1500);
        } catch (Throwable t) {
            return new java.util.ArrayList<String>();
        }
    }

    public static java.util.List<String> drillClassNames() {
        try {
            OursOnly.requireTrusted("TBAgent.drillClassNames");   // 【修626-AY F10】桥也要校验调用者
            return InjectPrefixScan.drillClassNames(CFG, 400);
        } catch (Throwable t) {
            return new java.util.ArrayList<String>();
        }
    }

    /** 【修626-AP】mod 侧投递**行为证据**（A：行为级追封）。
     *  <p>例：第三方类 `X` 第 3 次把被清掉的实体加回来 ⇒ 我们把它当"行为犯"封掉，不需要任何名单。 */
    public static void noteBehavior(String className, String why) {
        try {
            OursOnly.requireTrusted("TBAgent.noteBehavior");
            BehaviorSeal.note(CFG, className, why);
        } catch (Throwable t) {
            AgentLog.throttled("behaviorFail", "[修626-AP 行为追封] 投递被拒/异常：" + t);
        }
    }

    /** 【修451】mod 侧上报「玩家在用的第三方物品命名空间」（csv；只接受同 JVM 我方的调用）。 */
    public static void markHeldNamespaces(String csv) {
        try {
            OursOnly.requireTrusted("TBAgent.markHeldNamespaces");
            HeldExempt.set(csv);
        } catch (Throwable t) {
            AgentLog.throttled("heldNsFail", "[修451 豁免名单] 投递被拒/异常：" + t);
        }
    }

    /** 【修378】mod 侧（经 TbMac 桥）直投就绪位。取值只接受 world=0 / world=1。 */
    public static void markReadyInMemory(String line) {
        try {
            OursOnly.requireTrusted("TBAgent.markReadyInMemory");
            if (line == null) {
                return;
            }
            String v = line.trim();
            if (!"world=0".equals(v) && !"world=1".equals(v)) {
                return; // 只认这两个值，杜绝任意字符串注入
            }
            if (!v.equals(MEM_READY)) {
                MEM_READY = v;
            // 【修449 内存通道确认就绪】mod 直投 world=1 = “世界已加载”，是最可信的就绪信号：
            //   原来只有 readyReason() 里的标记文件/Forge 钩子能开门 ⇒ 文件通道一失配，
            //   “全量补课 / 世界就绪重扫 / 就绪补封”就整段卡在门外（本机 13:33 局实测如此）。
            if ("world=1".equals(v) && !READY_CONFIRMED) {
                READY_CONFIRMED = true;
                BaneTransformer.retrofitReady = "已就绪（内存通道 world=1）";
                try {
                    AgentLog.info("[修449 内存通道确认就绪] world=1 ⇒ READY_CONFIRMED=true（放开补课/重扫/补封）");
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
                // 【车45AD】同步点亮 LastGasp 的“就绪”标记：否则 hb.txt 会一直写 ready=false
                //   （本机实测：已进世界、Artemis 攻击照跑，但 hb 仍 false ⇒ 判读被误导）。
                try {
                    LastGasp.noteReady("内存通道 world=1", 0L);
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            }
                AgentLog.info("[修378 内存就绪通道] mod 直投就绪位：" + v
                        + "（不经文件/HMAC；TBAgent.loader=" + TBAgent.class.getClassLoader() + "）");
            }
        } catch (Throwable t) {
            AgentLog.throttled("memReadyFail", "[修378 内存就绪通道] 投递被拒/异常：" + t);
        }
    }

    /** 【修378】一次性打印「我方 agent 类的加载器身份」——用于判定是否存在两份 TBKey/TBAgent。 */
    private static volatile boolean LOADER_DIAG_DONE = false;

    private static void loaderDiagOnce() {
        if (LOADER_DIAG_DONE) {
            return;
        }
        LOADER_DIAG_DONE = true;
        try {
            AgentLog.info("[修378 诊断] TBAgent.loader=" + TBAgent.class.getClassLoader()
                    + " ｜ TBKey.loader=" + TBKey.class.getClassLoader()
                    + " ｜ 同源=" + (TBAgent.class.getClassLoader() == TBKey.class.getClassLoader()));
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /** 【修375】g2 失败只在本局打首条（原来 10 秒节流 ⇒ 单局实测 47 条噪音）。 */
    private static volatile boolean G2_FAIL_LOGGED = false;

    /** 【修375】取字符串前 8 个字符（诊断用：只留 mac 前缀，不外泄整串）。 */
    private static String head8(String s) {
        if (s == null) {
            return "<null>";
        }
        return s.length() <= 8 ? s : s.substring(0, 8);
    }

    private static String readReadyFlag() {
        try {
            loaderDiagOnce(); // 【修378】本局首次读就绪位时，落一条「我方类加载器身份」诊断
            // 【修378】★优先走内存可信通道★：同 JVM 内由 mod 经桥直投，不存在“两份密钥/HMAC 不匹配”的问题。
            String mem = MEM_READY;
            if (mem != null) {
                return mem;
            }
            String path = (CFG == null || CFG.readyFlagFile == null || CFG.readyFlagFile.length() == 0)
                    ? "/storage/emulated/0/FCL/tb_game_ready" : CFG.readyFlagFile;
            java.io.File f = new java.io.File(path);
            if (!f.exists()) {
                return null;
            }
            // 【第31轮修68】**必须是本次会话写的**：上一局留下的旧文件会把门禁骗开（
            // 结果就是在 mod 加载期做 getDeclaredMethods ⇒ 把 Forge 事件类弄坏 ⇒ 崩）。
            if (f.lastModified() <= START_MS) {
                AgentLog.warn("游戏就绪探测：忽略“上一局留下的”标记文件（" + f.lastModified()
                        + " <= 启动时刻）：已删除，等 mod 本次重新写");
                try {
                    f.delete();
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
                return null;
            }
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), "UTF-8"));
            try {
                String line = r.readLine();
                String macLine = r.readLine(); // 【第32轮修240 g2】第二行 = # mac=<HMAC(第一行)>
                // g2：会话签名核验 —— 伪造 world=1（mtime 合规就能骗过修68）从此无效；
                // 签不出 ⇒ 忽略文件，就绪判定退回三个真实判据（fail-secure，不崩只降级）。
                String want265 = null;
                if (line != null && macLine != null && macLine.startsWith("# mac=")) {
                    try {
                        want265 = TBKey.macHex(line + "\n");
                        if (macLine.substring(7).trim().equalsIgnoreCase(want265)) {
                            return line;
                        }
                    } catch (Throwable t) {
                        want265 = null;
                    }
                }
                // 【修265 顺带】g2fail 分诊（二分判据）：mac 缺失/空=TbMac 桥断（mod 侧 mac() 恒空串）；
                // mac 存在但不匹配=密钥/正文真不一致。修259 的「各自派生」注释实证是桥断误记——
                // 两侧都用 TBKey 同一把密钥（TbMac 经反射桥调 TBKey.macHex），派生天然一致，错的是绑定。
                String got265 = (macLine == null) ? "" : macLine.substring(7).trim();
                // 【修375】降噪 + 诊断：原来用 10 秒节流 ⇒ 单局实测 47 条同类行。改为**本局只打首条**，
                //   并且首条带上「两侧 mac 前缀 + TBKey 的加载器身份」——一次性判定是不是“两份 TBKey 实例”。
                //   就绪判定本来还有三个真实判据兜底（fail-secure：不崩，只降级），所以后面静默也不丢安全。
                if (!G2_FAIL_LOGGED) {
                    G2_FAIL_LOGGED = true;
                    AgentLog.warn("[修240 g2] 就绪标记签名校验失败 ⇒ 忽略该文件（防伪造 world=1 骗开就绪门）｜"
                            + (got265.isEmpty() || got265.equals("0")
                            ? "分诊=mac 缺失/空 ⇒ 密钥桥 TbMac 未绑定（修265 密钥桥已留证）"
                            : "分诊=mac 有值但不匹配 ⇒ 密钥/正文真不一致（修375 诊断：疑两侧 TBKey 不是同一份实例）")
                            + "｜正文=[" + line + "] 文件 mac 前8=" + head8(got265)
                            + " 期望 mac 前8=" + head8(want265) + " TBKey.loader=" + TBKey.class.getClassLoader()
                            + "；本局后续同类失败不再重复打印");
                }
                return null;
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 便捷版：按名字摸一个“游戏类”（自带索引刷新）。【修240】包私有：OursOnly 的 codeSource 判据要用。 */
    static Class<?> loadedClass(String name) {
        return findInIndex(loadedIndex(), name);
    }

    /** 第31轮修12：Java agent 白名单（不在里面 → 告警）。 */
    private static final String[] KNOWN_AGENTS = {
            "terminalbane-agent.jar", "authlib-injector.jar", "MioLibPatcher.jar", "cacio-agent.jar"
    };

    private TBAgent() {
    }

    /**
     * 【第32轮修91】配置**热重载**：每 10 秒看一次 properties 的 mtime，变了就重载并换给 transformer
     * （学 ArcaneVortex 的 {@code AgentReturnUtil.isAllReturn()}「运行时可切」思路，但我们**不改盘 jar、不插桩字节码**，
     * 只把新的封印/规则引用换进去 —— 对"之后新加载的类"立即生效；已加载的类要等它被重新 transform/重启）。
     */
    private static void startConfigWatcher(final String cfgPath) {
        try {
            Thread t = new Thread(() -> {
                    applyGameContextLoader(); // 【修419】TCCL 加固（修399 同族：本线程也会做反射/重转换）
                long last = new java.io.File(cfgPath).lastModified();
                while (true) {
                    try {
                        Thread.sleep(10000L);
                        // 【第32轮修240 e6】关键开关看门狗：漂移即还原+记账（随本线程，免新建线程）
                        try {
                            GuardDog.check(CFG);
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        long now = new java.io.File(cfgPath).lastModified();
                        if (now > 0L && now != last) {
                            last = now;
                            // 【第32轮修103】旧配置留存（“封印急救”名单对比用）
                            AgentConfig old = CFG;
                            AgentConfig nc = AgentConfig.load(cfgPath);
                            // 【第32轮修161】配置防篡改：无令牌时拒绝“守卫降级/名单变更”；并输出关键项差异审计
                            int rej161 = AgentConfig.rejectUnsafeDowngrades(old, nc, nc.guardToken, TrustedClock.monoMillis());
                            String cdiff161 = AgentConfig.diffCritical(old, nc);
                            CFG = nc;
                            try {
                                OpponentJars.mergeInto(nc);   // 热重载后同样保证策略生效
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            BaneTransformer bt = TRANSFORMER;
                            if (bt != null) {
                                bt.setCfg(nc);
                            }
                            AgentLog.info("配置已热重载：" + cfgPath
                                    + "（sealMethods=" + nc.sealMethods.size()
                                    + " sealClasses=" + nc.sealClasses.size()
                                    + " sealTargets=" + nc.sealTargets.size()
                                    + " structuralTargets=" + nc.structuralTargets.size()
                                    + " callFixes=" + nc.callFixes.size()
                                    + "）—— 对「之后新加载的类」生效");
                            if (cdiff161.length() > 0) {
                                AgentLog.info("[配置审计] 关键项变更：" + cdiff161
                                        + (rej161 > 0 ? "（已拒绝 " + rej161 + " 项未授权降级）" : "（令牌校验通过）"));
                            } else if (rej161 > 0) {
                                AgentLog.warn("[配置审计] 已拒绝 " + rej161 + " 项未授权降级（关键项无实际变更）");
                            }
                            // 【第32轮修103】封印急救：名单有增/删 → 对“已加载的命中类”立即重写（当场生效）
                            sealEmergencyRewrite(old, nc);
                        }
                    } catch (InterruptedException ie) {
                        return;
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            }, "terminalbane-config-watch");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /**
     * 【第32轮修103】「封印急救」—— 学「永爱之刃2.2」的「运行时可断」
     * （它的 InfiniteLoopInterceptor + LoopController 能一秒让某个死循环方法吐出）：
     * <p>我们不搞“给循环插桩”（那要做变长字节码重写 + StackMap 重算，风险高）——改成我们更稳的等价刀法：
     * <b>名单点名 + 立即重写</b>。用户把“卡死源头”写进 {@code sealTargets}（精确“类#方法”）或
     * {@code sealClasses}（整类子串），配置一存盘（10 秒内热重载）—— 本方法就把<b>已加载的命中类</b>
     * 逐个 retransform，让封印<b>当场生效</b>（不用重启游戏）；<b>删除条目 = 当场恢复</b>（重写后不再封印）。
     * <p>只对“名单里点名/被删的类”动手（打击面 = 用户明示），任何异常都吞掉。
     */
    private static void sealEmergencyRewrite(AgentConfig oldCfg, AgentConfig nc) {
        try {
            if (nc == null) {
                return;
            }
            // 【车45BJ ·修554】开关：关掉后「改配置」不再触发“封印急救重写”（代价：新规则要等类被重新加载才生效）
            if (!nc.sealEmergencyRewrite) {
                return;
            }
            Instrumentation inst = INST;
            if (inst == null || !inst.isRetransformClassesSupported()) {
                return;
            }
            // 1) 收集“增/删”的条目（增 = 封印；删 = 撤销封印 —— 都要重写才生效）
            java.util.Set<String> changed = new java.util.LinkedHashSet<String>();
            if (oldCfg != null) {
                for (String t : nc.sealTargets) {
                    if (!oldCfg.sealTargets.contains(t)) {
                        changed.add(t);
                    }
                }
                for (String t : oldCfg.sealTargets) {
                    if (!nc.sealTargets.contains(t)) {
                        changed.add(t); // 撤销（让类恢复）
                    }
                }
                for (String t : nc.sealClasses) {
                    if (!oldCfg.sealClasses.contains(t)) {
                        changed.add(t);
                    }
                }
                for (String t : oldCfg.sealClasses) {
                    if (!nc.sealClasses.contains(t)) {
                        changed.add(t);
                    }
                }
            } else {
                changed.addAll(nc.sealTargets);
                changed.addAll(nc.sealClasses);
            }
            if (changed.isEmpty()) {
                return;
            }
            // 2) 提取类子串（“类#方法”取 # 前；太短的忽略，防误伤）
            java.util.Set<String> subs = new java.util.LinkedHashSet<String>();
            for (String t : changed) {
                String cls = t;
                int h = t.indexOf('#');
                if (h > 0) {
                    cls = t.substring(0, h);
                }
                cls = cls.trim();
                if (cls.length() >= 5) {
                    subs.add(cls);
                }
            }
            if (subs.isEmpty()) {
                AgentLog.info("封印急救：名单已更新（" + changed.size() + " 条），但没有可定位的类名（太短）—— 跳过");
                return;
            }
            // 3) 找“已加载的命中类”
            java.util.List<Class<?>> hits = new java.util.ArrayList<Class<?>>();
            try {
                for (Class<?> c : inst.getAllLoadedClasses()) {
                    try {
                        if (c == null || c.isArray() || c.isPrimitive()) {
                            continue;
                        }
                        if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本不进封印候选
                            continue;
                        }
                        String slash = c.getName().replace('.', '/');
                        for (String sub : subs) {
                            String s2 = sub.indexOf('/') >= 0 ? sub : sub.replace('.', '/');
                            // 【第32轮修108】护栏：核心运行时包绝不作为封印目标（防误配成灾；对手不可能用这些包名被加载）
                            if (s2.startsWith("java/") || s2.startsWith("jdk/") || s2.startsWith("sun/")
                                    || s2.startsWith("com/sun/")) {
                                continue;
                            }
                            if (slash.contains(s2)) {
                                hits.add(c);
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            if (hits.size() > 300) {
                // 【第32轮修108】护栏：单次重写上限（防名单过宽把已加载类全刷一遍）
                AgentLog.warn("封印急救：命中类过多（" + hits.size() + "）→ 只重写前 300 个（请检查名单是否过宽）");
                hits = new java.util.ArrayList<Class<?>>(hits.subList(0, 300));
            }
            if (hits.isEmpty()) {
                AgentLog.info("封印急救：名单更新 " + changed.size() + " 条，但暂无已加载的命中类（对之后加载的类自动生效）");
                return;
            }
            // 4) 立即重写（走 retransformBatch：整批不行就逐个）
            int ok = retransformBatch(inst, hits);
            AgentLog.info("封印急救：名单更新 " + changed.size() + " 条 → 已立即重写 " + ok + "/" + hits.size()
                    + " 个已加载类（封印当场生效；删除的条目 = 当场恢复）");
        } catch (Throwable t) {
            AgentLog.warn("封印急救异常：" + t);
        }
    }

    public static void premain(String args, Instrumentation inst) {
        try {
            BootLedger.noteBoot(); // 【修462】重启哨兵：**进场极早**处打点（尾段哨兵的时间基准）
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            // 第28轮修3：不再做任何 bootstrap 注入（FCL 嵌入式 JVM 对 appendToBootstrapClassLoaderSearch 不稳，
            // 且被注入的钩子已改为 mod 域的 com.terminalbane.core.HookBridge —— 与对手类同域，天然可解析）。
            String cfgPath = (args != null && args.trim().length() > 0) ? args.trim() : AgentConfig.DEFAULT_CONFIG;
            CFG_PATH_USED = cfgPath; // 【修617】记下路径，供界面「立即应用」用
            AgentConfig cfg = AgentConfig.load(cfgPath);
            CFG = cfg;
            // 【接手轮 · 2026-10-17 · 红队加固①】开局就把"显式写死的对手特征段"并进 structuralTargets
            //   （learn 到的段在运行期会再并；这里保证 opponentTokens= 从第一秒起就生效）
            try {
                OpponentJars.mergeInto(cfg);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            startConfigWatcher(cfgPath); // 【第32轮修91】配置热重载（10 秒轮询 mtime）
            AgentLog.setFilePath(cfg.logFile);
            AgentLog.setVerbose(cfg.verbose);
            AgentLog.setQuietRewrite(cfg.quietRewriteLogs); // 【第32轮修208】简洁日志
            AgentLog.info("===== TerminalBane agent 启动（第31轮修15 · 调用点修复 + 反注入） =====");
            // 【修513 · 车45I】对手日志降噪层：**极早**接线（log4j 初始化之前）——把回响的循环刷屏
            //（`gate transform 异常(放行原字节)` / `…gate/SelfProof` CNFE / `[artemis-agent-defense]`）
            //  匹配即丢打印、只计数，周期出汇总行。见 {@link LogNoiseFilter} 头注。
            try {
                LogNoiseFilter.start();
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【第32轮修256】临终遗言+心跳落盘：先分清「被杀/自退/native崩」（修255 闪退复盘缺证据的教训）
            try {
                LastGasp.init();
                // 【修626-G】动作台账 + 会话生死标记 + 自适应熔断（可归因化第一档）：
                //   启动即判"上次是干净退出还是硬终止"，硬终止则用 hb.txt 的 mtime 逼近死亡时刻，
                //   把死亡前 30s 内的我方动作点名，并在同一标签累计 2 次后熔断它。
                ActionLedger.beginSession("agent");
                // 【修626-J】对手 jar 解剖器：容器读不到设备二进制（readfile 禁、cp 被方括号判通配符、
                //   整目录 1.9G 搬不动）⇒ 让 agent 自己开对手 jar、把字节码摘要写成文本日志，
                //   容器侧用设备 shell 的 grep 就能读。目标包前缀写在 FCL/terminalbane-anatomy.txt。
                try {
                    JarAnatomy.startWatcher();
                } catch (Throwable t626j) {
                    // 【修626-J】不再静默：启动失败也要留证（此前被外层 catch 吞掉，排查白跑一趟）
                    try {
                        AgentLog.warn("[修626-J 解剖] 排程失败：" + t626j);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【第31轮修68】把上一局留下的“就绪标记”删掉 —— 否则门禁会在 mod 加载期就被骗开。
            try {
                java.io.File stale = new java.io.File(cfg.readyFlagFile == null
                        ? "/storage/emulated/0/FCL/tb_game_ready" : cfg.readyFlagFile);
                if (stale.exists() && stale.delete()) {
                    AgentLog.info("已清掉上一局的就绪标记文件（等 mod 本次会话重新写）");
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【第32轮修240 g1】同理清掉上一局的保活源名单（消掉修228“旧档必然不匹配 ⇒ 低信任仍读”的病根）
            try {
                LifeSourceTargets.clearStaleFile();
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【第32轮修244 g4】跨会话 jar pin：换 jar 重启现形（agent 自身 + mods 里 terminalbane*.jar）
            try {
                JarPin.check(cfg.modsDir);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            AgentLog.info("配置=" + cfgPath + " | 前缀数=" + cfg.prefixes.size()
                    + " | 封印方法数=" + cfg.sealMethods.size()
                    + " | 调用点修复=" + cfg.callFixes.size()
                    + " | exitGuard=" + cfg.exitGuard
                    + " | threadBlock=" + cfg.threadBlock
                    + " | resolveGate=" + cfg.resolveGate
                    + " | " + ActionLedger.report()
                    + " | 上次生死=" + ActionLedger.deathVerdict());

            // 【修626-O】注入前缀自动提取：扫点名 jar 里 `前缀$xxx` 形态的方法名 ⇒ 生成 `前缀$*` 封印规则
            //   （把"封对手 Mixin 注入"从人工抄前缀升级为自动认前缀；详见 InjectPrefixScan 类头）
            try {
                InjectPrefixScan.startOnce(cfg);
                // 【修626-Q】把显式封印名单登记到闸门（优先于自动豁免；否则"玩家在用物品"会把点名封印全挡掉）
                SealGate.setExplicit(cfg.sealClasses);
                // 【修626-V】A1 封印对账单 + A2 防线自检（启动即刻 / 就绪后 / 每 5 分钟）
                SealAudit.startPeriodic(cfg);
                Fingerprints.seed(cfg);   // 【修626-AM】指纹追封：载入人工种子
                NoSealMemory.startupLoad(cfg);   // 【修626-AS A】崩溃感知自愈：上次硬终止 ⇒ 学"不再封印"名单
                AgentLog.setBudget(cfg.logMaxLines);   // 【修626-BE】日志预算（防刷屏）
                NeverTouch.load(cfg);   // 【修626-BC】永不触碰名单（装载器/配置/库/JDK）
                JarPreflight.startOnce(cfg);   // 【修626-BB】开箱自检：先一步点名"读不出 mods.toml"的 jar
            } catch (Throwable t626o) {
                AgentLog.warn("[修626-O 注入前缀] 排程失败：" + t626o);
            }
            for (int i = 0; i < cfg.callFixes.size(); i++) {
                // 【修309 降噪】逐条规则打印折进 detail（实测 254 条 INFO 刷屏，是启动噪点第一名）
                        AgentLog.detail("callfix", "调用点修复规则[" + i + "]：" + cfg.callFixes.get(i).describe());
            }
            if (!cfg.enabled) {
                AgentLog.warn("enabled=false —— agent 不生效（配置里改 true 后重启）");
                return;
            }
            // 【修626-CS31 · 2026-10-13】帧率记录器**必须在静默判定之前**启动：
            //   实测缺陷（CS30）：它挂在 transformer 里 ⇒ 静默档根本不注册 transformer ⇒
            //   "没有我方 mod"的对照局（正是最需要帧率的那些）一条数据都没有。现改为：
            //   agent 初始化即起（与是否注册 transformer 无关），并用「游戏线程的 context 类加载器」找 Minecraft。
            try {
                AgentPerf.start();
            } catch (Throwable ignored) {
                /* 允许：记录器起不来绝不能影响 agent 其余逻辑 */
            }
            // 第28轮修4：没装载剑 mod（terminalbane）时整体静默 —— 不改任何字节码，
            // 防止"mod 被移走/禁用而 agent 还挂着"导致对手类引用 HookBridge 找不到而崩。
            if (!swordModPresent(cfg)) {
                AgentLog.warn("未检测到「终端断罪」mod（mods 目录里没有未禁用的 terminalbane*.jar）—— agent 静默，不注册 transformer。");
                return;
            }
            // 【第32轮修254】自跳服务名单必须在注册 transformer **之前**建好——注册后第一批类加载就会进 transform()，
            // 名单没建好=启动链类漏豁免（闪退事故教训）。
            try {
                SelfJump.scan(new java.io.File(cfg.modsDir));
                // 【修397-W52】jar 文件级指纹驻留（世界就绪前建基线；运行期只比内存记录）
                try {
                    JarFingerprint.snapshot(new java.io.File(cfg.modsDir));
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【修308】owner 白名单初始化（用于「原版类内非白名单调用点 = coremod 注入痕」判据）
            try {
                OwnerWhitelist.init(cfg);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【修312】规则台账落盘（供 mod 侧自检/人对账：装了哪些规则、即时封印了哪些补丁器）
            try {
                RulesDigest.write(cfg);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【第32轮修291 · 取长补短⑤⑪】自用动态加载 agent（默认关）＋偏移量探测（只探测/审计，不执行 shellcode）
            try {
                OffsetProbe.run(cfg);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            try {
                SelfAttach.install(cfg);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【修301 · 接线点修正】TableSilence 需要 Instrumentation（它自己要 retransform 命中类）⇒
            // 必须等 `INST = inst;`（以及 transformer 注册）之后才能调用。
            // 修300 误插在这里 ⇒ `instRef()` 返回 null ⇒ 静默跳过，**修300 实际从未运行**（已由日志核实）。
            // 正确调用点已下移到「transformer 已注册」之后，见下方【修300/301 表哑火】块。
            // 第31轮修15：注册 transformer —— **先问能力，再决定要不要 canRetransform**。
            // 根因（修15 修掉的启动失败）：agent jar 的清单里如果没写 `Can-Retransform-Classes: true`，
            // Instrumentation 的 isRetransformClassesSupported() 就是 false，这时调用
            // addTransformer(t, true) 会抛 UnsupportedOperationException（"adding retransformable
            // transformers is not supported in this environment"）→ premain 直接中断 →
            // transformer 根本没注册、agent 所有功能静默失效。
            // 现在：能力够 → 可 retransform；不够 → **退化为普通 transformer**（除了「反注入·字节码还原」
            // 需要 retransform 之外，吞 exit / 线程拦截 / 封印 / 调用点修复 / 危险技术审计全部照常）。
            BaneTransformer transformer = new BaneTransformer(cfg);
            TRANSFORMER = transformer; // 【第32轮修91】供配置热重载换引用
            // 【修417 · 接口杀规避】注册的是**动态代理**（BaneTransformer 本身不再 implements
            //   ClassFileTransformer ⇒ 永爱 ForeverTransformer 的"实现接口即拒载"打不到我们）
            java.lang.instrument.ClassFileTransformer reg = TransformerProxy.wrap(transformer);
            TRANSFORMER_PROXY = reg;
            if (reg == null) {
                AgentLog.error("[修417 代理] 包装 transformer 失败，agent 无法生效", null);
                return;
            }
            // 【修626-BJ · 1】★真·零干预★：安全模式下**根本不装 transformer** ——
            //   比"装了但每次都返回 null"更彻底（连"变换器自身的 bug"这条风险都为零）。
            if (cfg.safeMode) {
                AgentLog.warn("==================================================================");
                AgentLog.warn("[修626-BJ 安全模式] safeMode=true ⇒ **不安装 transformer**：");
                AgentLog.warn("  字节层零干预（不封印/不剥覆写/不改调用点/不吞 exit/不拦线程）；");
                AgentLog.warn("  保留：台账、开箱自检、A1/A2 自证、日志预算 —— 只观测，不动手。");
                AgentLog.warn("  要恢复干预：把 safeMode 改成 false（或在界面档位页选②标准）后重启。");
                AgentLog.warn("==================================================================");
                return;
            }
            boolean retransformable = false;
            if (inst.isRetransformClassesSupported()) {
                try {
                    inst.addTransformer(reg, true);
                    retransformable = true;
                } catch (Throwable t) {
                    AgentLog.warn("以 canRetransform=true 注册失败：" + t + " → 退化为普通 transformer");
                }
            }
            if (!retransformable) {
                try {
                    inst.addTransformer(reg, false);
                    AgentLog.warn("已注册为**非** retransform 的 transformer（本 JVM/清单未声明 Can-Retransform-Classes）；"
                            + "调用点修复 / 吞 exit / 线程拦截 / 封印照常，「反注入·字节码还原」与主动校准不可用。");
                } catch (Throwable t) {
                    AgentLog.error("transformer 注册失败（agent 不生效）", t);
                    return;
                }
            }
            INST = inst;
            AUDIT = buildAudit();
            AgentLog.info("启动参数审计：" + AUDIT);
            auditJavaAgents();
            // 【修355-W22】JVM / 启动器层参数审计：发现「关键资源参数被削弱」（MaxMetaspaceSize/Xmx/压缩类指针/Attach）
            try {
                JvmArgAudit.run();
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            auditTransformServices(cfg); // 【第32轮修155】自跳服务审计（mods jar 里的 ModLauncher 服务）
            AgentLog.info("transformer 已注册（retransform=" + retransformable + "，"
                    + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()) + "）");
            // 【修469 · 车6 · 启动期静默】启动看门狗：就绪前我方不做任何字节码作业
            //（transform 直接放行 / 不重转换 / 不补挂 / 不拔除 / 不重排），就绪后在独立线程回放延迟作业。
            try {
                BootQuiet.startWatchdog(cfg);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【修482 · 车19】启动停滞取证：就绪前停住 >18s ⇒ 全线程栈落盘（tb-stall-threads.txt）
            try {
                BootStallDump.start();
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【修486 · 车23】线程名免疫：我方线程名补 Worker ⇒ 它的名字判据（含 Render/Server/main/Worker…）
            //  会直接跳过我们，不再 interrupt/stop/suspend。
            // 【第41轮 · 恢复】第37轮曾按指令“取消B”摘掉本接线；09:13 局实证后果：
            //  stdout `发现敌方线程=398` / `已清理第三方线程=397`（全是 tb-modulewatch、tb-threadguard…）
            //  + 我方线程守卫反复重启（`ThreadDeath` ⇒ DEATHS=8）⇒ 启动期就被它的 stop() 打，
            //  latest.log 只到 4 行、hb `uptime=5s ready=false` 后心跳断 ⇒ 未进世界即突死。
            //  故按指令把本免疫修回去（保留 -Worker 后缀策略，与我方按名识别工具兼容）。
            try {
                ThreadMask.start();
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【修514 · 第45P】心跳复活看门狗：hb 落盘静默 >20s 就调 LastGasp.rescueBeat() 续命。
            //  取证依据：上一局 hb 末写 10:59:58（uptime=97s），而 agent.log 写到 11:08:04
            //  ⇒ 只有 hb 写作线程被干掉/冻住；[修458 线程守卫] 已点名 tb-bootquiet-watch/tb-stalldump
            //    “60s 未出现 ⇒ 疑被对手 Thread.stop/suspend 干掉”。本看门狗不依赖 hb 线程自身。
            try {
                HbReviver.start();
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【修477 · 车14】一次性把本 transformer 排到管道末位：抢在其它变压器（如 MioLibPatcher）之后修帧。
            // 【修626-CS47】加开关：pipelineReorder=false ⇒ 不做重排（排障/自测用，防类定义冲突）
            try {
                if (cfg != null && !cfg.pipelineReorder) {
                    AgentLog.warn("[修477] pipelineReorder=false ⇒ 启动期不抢 transformer 管道末位（防类定义冲突）");
                    throw new IllegalStateException("skip-reorder");
                }
                Thread t477 = new Thread(new Runnable() {
                    public void run() {
                        try {
                            // 【修480】改成“持续抢占末位”：每 600ms 重排一次（共 ~24s 覆盖整个启动期），
                            //  并把当时的名录打出来（定位链尾写手）。原一次性版本可能晚于他人注册。
                            // 【修508 · 车45D】窗口从 40×600ms(24s) 拉到 100×600ms(60s)：
                            //  车45A/45C 两局实证 —— 平台侧 MioLibPatcher 改 `org/lwjgl/system/Library`
                            //  就发生在这条重排线程之后不久，说明「链尾」在启动期会被反复抢走。
                            for (int i = 0; i < 100; i++) {
                                Thread.sleep(600L);
                                java.lang.instrument.Instrumentation in = INST;
                                java.lang.instrument.ClassFileTransformer p = proxyRef();
                                if (in == null || p == null) {
                                    continue;
                                }
                                in.removeTransformer(p);
                                in.addTransformer(p, true);
                                if (i == 0) {
                                    AgentLog.info("[修477 就位] 我方 transformer 已移到管道末位（修帧窗口，持续重排 60s）");
                                }
                                if (i < 6 || i % 10 == 9) {
                                    AgentLog.info("[修480 名录] 第 " + (i + 1) + " 次重排后："
                                            + TransformerEvictor.roster(in));
                                }
                            }
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                    }
                }, "tb-movelast");
                t477.setDaemon(true);
                t477.start();
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【修469 · 车6 · 启动期静默】以下四件都是「重转换 / 拔除第三方 transformer」类作业，
            // 启动极早期做它们 = 与对手的 premain agent 在启动链上互斗 ⇒ 一律延后到「游戏就绪」后回放
            //（就绪判据见 BootQuiet：游戏类标记 / 就绪标记文件 / 超时兜底）。
            // 实证：对照局 A（我方 mod 禁、agent 静默）⇒ 游戏跑到 modloading-worker → 资源加载 → 进游戏。
            // ① 表哑火【修300/301】（内部要 retransform 命中类；原接线点必须在 INST 赋值 + transformer 注册之后）
            BootQuiet.defer(new Runnable() {
                public void run() {
                    try {
                        TableSilence.run(CFG);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            });
            // ② 渲染回调哑火【修302】（方法级封印：第三方来源 × Render*Event 形参 × 渲染形状词）
            BootQuiet.defer(new Runnable() {
                public void run() {
                    try {
                        RenderSilence.run(CFG);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            });
            // ③ 第三方 ASM 补丁器整体旁路【修304/305】
            BootQuiet.defer(new Runnable() {
                public void run() {
                    try {
                        PatcherSilence.run(CFG);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            });
            // ④ 变压器名录拔除【修273 主攻】（启动早期拔它的 transformer = 互斗最可疑点，静默期整体不做）
            BootQuiet.defer(new Runnable() {
                public void run() {
                    try {
                        TransformerEvictor.evictAll(INST, false);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            });
            // 第31轮修12：主动反注入（每 30 秒校准原版关键类）+ 统计文件（每 60 秒）
            // 【修469 · 车6 · 启动期静默】前两件都会 retransform ⇒ 延后到就绪后回放；统计文件照旧（只写盘）。
            BootQuiet.defer(new Runnable() {
                public void run() {
                    try {
                        startActiveRestore();
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                    try {
                        startRetrofit();
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            });
            startStatsWriter();
            startNativeAudit(cfg); // 【第32轮修213】已加载原生库（.so）审计
            startCoremodWatch(); // 【修386-W43/W38】coremod/服务注册表实名 + 封印生效复核
            // 【修274】运行期注入巡检+retransform 自愈（GameAfterRendererTransformer addMethod 型注入专杀）
            // 【修469 · 车6 · 启动期静默】它会 retransform ⇒ 延后到就绪后回放。
            BootQuiet.defer(new Runnable() {
                public void run() {
                    try {
                        InjectSweep.start(INST, CFG);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            });
            // 【第32轮修161】完整性自检（启动输出 jar md5）+ transformer 心跳
            Integrity.logStartupHashes(cfg.modsDir);
            // 【修329】世界就绪后重扫（兜底）：修300/302/304/307 四条「启动扫描类」防线在世界加载后再扫一遍
            //  —— 它们的启动扫描一律「0 命中」，因为对手类**世界期才加载**；即时判据是治本，这是兜底。
            try {
                LateSweep.start(cfg);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【修451】豁免兜底解封：已经被封印、但属于“玩家在用物品 mod”的类 ⇒ 用原 jar 字节顶回
            // 【修469 · 车6 · 启动期静默】它会 retransform ⇒ 延后到就绪后回放。
            BootQuiet.defer(new Runnable() {
                public void run() {
                    try {
                        HeldExempt.startRestore(INST, CFG);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            });
            // 【修462】各守卫启动收成一段（幂等，便于被打断后补做）——纯记账/线程拉起，照旧立即执行。
            try {
                startSideGuards(inst, cfg);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            startHeartbeat();
        } catch (Throwable t) {
            try {
                AgentLog.error("agent 启动失败（不影响游戏）", t);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
        }
    }

    /** 【第32轮修161】transformer 心跳：每 interval 重转换一次哨兵类，验证我方 transformer 仍在管道里。 */
    private static void startHeartbeat() {
        try {
            AgentConfig c = CFG;
            if (c == null || !c.transformerHeartbeat) {
                AgentLog.info("[心跳] 已关闭（配置 transformerHeartbeat=false）");
                return;
            }
            // 【修333-W1】心跳提速：原来下限 15000ms ⇒ 实机取配置值 60000ms ⇒ 「transformer 被移除」的空窗最长 60 秒！
            //  红队推演 W1：只要让某次 transform 抛异常，JVM 就会把我方 transformer 从管道移除，而 60 秒内没人补
            //  ⇒ 字节码防线整段失效。现在下限压到 2 秒（默认 3 秒），空窗 ≤3 秒。
            final long interval = Math.max(2000L, (long) c.heartbeatIntervalMs);
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    applyGameContextLoader(); // 【修419】TCCL 加固（修399 同族：本线程也会做反射/重转换）
                    long lastLog = 0L;
                    while (true) {
                        try {
                            Thread.sleep(interval);
                            Instrumentation in = INST;
                            if (in == null) {
                                continue;
                            }
                            // 【修469 · 车6 · 启动期静默】就绪前心跳不做任何重转换 / 补挂 / 管道重排
                            //（启动早期这些动作 = 与它的 premain agent 在启动链上互斗）。
                            if (BootQuiet.enabled && !BootQuiet.done()) {
                                continue;
                            }
                            Integrity.checkJarChanged();
                            // 【修273】心跳复查拔除：对方偷偷再注册 transformer（绕过修234 仪器面封锁
                            // 的存量/内存注入）⇒ 每轮心跳再清一次（quiet=只在真拔到时留证）。
                            try {
                                TransformerEvictor.evictAll(in, true);
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            // 【修337-W5】顺序自愈：确保我方 transformer 在管道**末位**
                            //   （对手若在我方之后注册/重注册，就能看到我方改写结果再改回去 ⇒ 后手覆盖）
                            try {
                                TransformerEvictor.ensureLast(in, proxyRef());
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            // 【修427】保活：每轮（内部 30s 节流）「自身字节自愈 + 线程存活核对」
                            try {
                                KeepAlive.tick(in);
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            // 【修428】① 管道夺权核对：launchPlugins 实现类名与基线比对（内部 15s 节流）
                            try {
                                LaunchPipeGuard.check();
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            // 【修428】② transformer 名单计数入 W41 台账（我方被摘 ⇒ 立刻可见）
                            try {
                                InjectAttribution.noteTransformerCount(in);
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            long before = Heartbeat.beats;
                            // 【车45CW ·修572】★启动静默期不做 retransform★
                            //   为什么：retransformClasses 会走**完整 transformer 链**（含第三方 javaagent）。装模期
                            //   别人正在加载类/持有类加载锁，我们一抢 ⇒ 死锁。
                            //   实证（10-02 15:10 快照 #7，就绪前 186s）：`tb-heartbeat-Worker BLOCKED`
                            //   卡在 `ModuleClassLoader.loadClass ← plz.lizi.supersteve.power.ClassFixer.transform`，
                            //   同刻 `modloading-worker-0 BLOCKED ← MixinLaunchPluginLegacy.handlesClass`
                            //   ⇒ mod loading 永不完成 ⇒ **进不去游戏**（且不产生崩溃报告）。
                            if (!gameReadyConfirmed()) {
                                Thread.sleep(200L);
                                continue;
                            }
                            try {
                                in.retransformClasses(Heartbeat.class);
                            } catch (Throwable rt) {
                                if (TrustedClock.monoMillis() - lastLog > 10 * 60 * 1000L) {
                                    lastLog = TrustedClock.monoMillis();
                                    AgentLog.warn("[心跳] retransform 不可用：" + rt);
                                }
                                continue;
                            }
                            Thread.sleep(80L);
                            long delta = Heartbeat.beats - before;
                            // 【修434 · 停摆分层归因】把"这一轮哨兵重转换有没有命中我们"记下来，
                            //   供 mod 侧的静默观察位区分「线程被挂起/IO 卡」与「transformer 掉线」。
                            Heartbeat.lastSelfTest = (delta == 1L) ? 0 : 1;
                            if (delta != 1L) {
                                try {
                                    Heartbeat.selfMiss.incrementAndGet();
                                } catch (Throwable ignored) {
                                    AgentLog.count("silent:TBAgent");
                                }
                                // 【修457 抗摘】哨兵未命中 = 我方 transformer 被摘/被清/被排到看不见的位置
                                //   （对手：KillerAgent.purgeTransformerManager / ArtemisPremainEater /
                                //    PhoenixWatchdog.purgeForeignTransformers 三路都打这里）
                                //   ⇒ 立刻 remove+add 重挂并排到末位（空窗 ≤ 一轮心跳）。
                                // 【车45S · 限频】真重挂（remove+add）每 30s 最多一次；其余轮次只计数 + 降噪打印。
                                //  依据：第45R 盘点 —— `[修457 抗摘]` 一局 33 条、selfMiss 涨到 100+，
                                //  说明对手是“持续摘”，我们“每轮都重挂”纯属白烧 CPU 与日志（重挂也挡不住被摘）。
                                long now457 = TrustedClock.monoMillis();
                                boolean doAttach = (now457 - LAST_REATTACH_457) >= 30000L;
                                if (doAttach) {
                                    LAST_REATTACH_457 = now457;
                                    try {
                                        TransformerEvictor.ensureLast(in, proxyRef());
                                        AgentLog.warn("[修457 抗摘] 哨兵未命中 ⇒ 已重挂我方 transformer 并排到末位"
                                                + "（累计 selfMiss=" + Heartbeat.selfMiss.get() + "；本类动作已限频 ≥30s）");
                                    } catch (Throwable ignored) {
                                        AgentLog.count("silent:TBAgent");
                                    }
                                } else {
                                    AgentLog.throttled("tba-457", "[修457 抗摘] 哨兵未命中（限频中：30s 内只计数、不重挂）"
                                            + "（累计 selfMiss=" + Heartbeat.selfMiss.get() + "）");
                                }
                            }
                            if (delta == 1L) {
                                continue;
                            }
                            if (delta == 0L) {
                                // 【修427·取长补短】对手能把我们的 transform 方法体**整段清空**
                                //   ⇒ 那种情况下「重新注册」是白费（transformer 在管道里，只是永远 return null）。
                                //   所以先拿 agent jar 原字节把自身顶回，再重注册。
                                boolean healed = false;
                                try {
                                    healed = KeepAlive.selfHeal(in);
                                } catch (Throwable ignored) {
                                    AgentLog.count("silent:TBAgent");
                                }
                                // 【修422】原来每 3 秒刷一条 WARN（实测一局 58 条）⇒ 改节流 60 秒一条
                                AgentLog.throttled("hb-noresp",
                                        "[心跳] 我方 transformer 未响应"
                                                + (healed ? "（已用 jar 原字节顶回自身字节）"
                                                : "（自身字节自证未发现差异）")
                                                + " → 尝试重新注册");
                                if (HB_MISS_SINCE == 0L) {
                                    HB_MISS_SINCE = TrustedClock.monoMillis();
                                }
                                try {
                                    in.addTransformer(proxyRef(), true);
                                    // 【#2 · 2026-10-22】空窗必须**可计量**：记起止、累计次数与最长一次。
                                    long w = 0L;
                                    if (HB_MISS_SINCE > 0L) {
                                        w = Math.max(0L, TrustedClock.monoMillis() - HB_MISS_SINCE);
                                        HB_MISS_SINCE = 0L;
                                        HB_WINDOWS.incrementAndGet();
                                        HB_WINDOW_TOTAL_MS.addAndGet(w);
                                        long mx = HB_WINDOW_MAX_MS.get();
                                        if (w > mx) {
                                            HB_WINDOW_MAX_MS.compareAndSet(mx, w);
                                        }
                                    }
                                    AgentLog.throttled("hb-rereg",
                                            "[修333-W1] 我方 transformer 已重新注册，空窗已补回"
                                                    + "（本次 " + w + "ms；累计 " + HB_WINDOWS.get()
                                                    + " 次/共 " + HB_WINDOW_TOTAL_MS.get() + "ms/最长 "
                                                    + HB_WINDOW_MAX_MS.get() + "ms）");
                                } catch (Throwable rt333) {
                                    // 原来这里是静默吞异常 ⇒ 「补不回来」这件事没人知道
                                    long stuck = HB_MISS_SINCE == 0L ? 0L
                                            : Math.max(0L, TrustedClock.monoMillis() - HB_MISS_SINCE);
                                    AgentLog.warn("[修333-W1] 重新注册失败：" + rt333
                                            + " ⇒ 下一轮心跳继续重试（已连续空窗 " + stuck + "ms，累计 "
                                            + HB_WINDOWS.get() + " 次）");
                                }
                            } else {
                                AgentLog.warn("[心跳] 检测到 transformer 重复注册（delta=" + delta + "）→ 去重");
                                try {
                                    in.removeTransformer(proxyRef());
                                } catch (Throwable ignored) {
                                    AgentLog.count("silent:TBAgent");
                                }
                            }
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                    }
                }
            }, "tb-heartbeat");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[心跳] 已启动：每 " + interval + "ms 校验一次 transformer（哨兵 Heartbeat）");
        } catch (Throwable t) {
            AgentLog.warn("[心跳] 启动失败：" + t);
        }
    }
    // （第28轮修3后废弃：被注入钩子已改为 mod 域 HookBridge，agent 无需再同步 bootstrap Hooks。）

    /** 【修417】取（必要时创建）注册用的代理实例。 */
    private static java.lang.instrument.ClassFileTransformer proxyRef() {
        java.lang.instrument.ClassFileTransformer p = TRANSFORMER_PROXY;
        if (p == null && TRANSFORMER != null) {
            p = TransformerProxy.wrap(TRANSFORMER);
            TRANSFORMER_PROXY = p;
        }
        return p;
    }

    /** attach 方式（备用）。 */
    /**
     * 【修462】**进场期各守卫启动**（幂等）：premain 尾段调用一次；若被 {@code PremainEater} 类手法打断，
     * {@link PremainGuard} 会再调本方法把整段补做一遍。最后打尾标 {@link PremainGuard#markTail()}。
     */
    public static void startSideGuards(final Instrumentation inst, final AgentConfig cfg) {
        try {
            BootLedger.noteBoot(); // 【修462】重启哨兵：记录本次启动（幂等）
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            AntiPurge.start(inst, cfg);
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            ThreadGuard.start();
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            TickWatchdog.start(inst);
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            Neutralizer.start(inst, cfg);
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            ServiceWatch.start(inst, cfg);
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            ReflectSentry.start(inst, cfg);
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            JvmtiProbe.start(inst);
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            ModuleWatch.start(); // 【修465】模块手术症状哨兵（ModuleSurgery 对等）
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            SealReassert.start(inst, cfg); // 【修466】封印复核循环（ClassRestorer 对等）
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            PremainGuard.start(inst, cfg);
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            PremainGuard.markTail(); // 【修462】尾标：premain 走到这里就算“完整进场”
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /** 【修462】我方 transformer 代理引用（供阶梯自愈 L1 重挂用）。 */
    public static java.lang.instrument.ClassFileTransformer proxyTransformer() {
        return proxyRef();
    }

    public static void agentmain(String args, Instrumentation inst) {
        // 【第32轮修243 e5】我方 agent 被二次 attach ⇒ 记账告警（不熔断：证据弱，可能是用户重挂；
        // 攻防 #8 的真攻击是挂**别人的** agent —— 那个由运行期 attach-tell 扫描（Tripwire）兜）。
        AgentLog.warn("[修243 e5] 我方 agent 被二次 attach（agentmain 进入）⇒ 记账观察");
        // 【修299】幂等守卫（与 selfAttach 默认开配套）：已初始化 ⇒ **直接返回**，
        // 避免「二次 premain」重复注册 transformer / 重复起心跳与看门狗线程（副作用）。
        if (CFG != null || TRANSFORMER != null || INST != null) {
            AgentLog.info("[修299 幂等] 已初始化（CFG/TRANSFORMER/INST 非空）⇒ agentmain 直接返回，不重复注册");
            return;
        }
        premain(args, inst);
    }

    /** 第28轮修4：剑 mod（terminalbane）在不在 mods 目录里（排除 .disabled）。 */
    private static boolean swordModPresent(AgentConfig cfg) {
        try {
            java.io.File dir = new java.io.File(cfg.modsDir);
            if (!dir.isDirectory()) {
                return false; // 目录都找不到：宁可静默，也不乱改字节码
            }
            java.io.File[] files = dir.listFiles();
            if (files == null) {
                return false;
            }
            for (java.io.File f : files) {
                String n = f.getName();
                if (n.startsWith("terminalbane") && n.endsWith(".jar")) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 第31轮修12：未知 javaagent 告警（白名单之外的一律点名）。 */
    private static void auditJavaAgents() {
        try {
            String audit = AUDIT;
            if (audit == null || !audit.contains("javaagent")) {
                return;
            }
            String tail = audit.substring(audit.indexOf("javaagent"));
            String[] pieces = tail.split("｜|,|\\|");
            for (String piece : pieces) {
                String p = piece.trim();
                if (!p.endsWith(".jar")) {
                    continue;
                }
                boolean known = false;
                for (String k : KNOWN_AGENTS) {
                    if (p.contains(k)) {
                        known = true;
                        break;
                    }
                }
                if (!known) {
                    AgentLog.warn("未知 javaagent（不在白名单）：" + p);
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /** 【第32轮修155】自跳服务审计（学 diexv DiexvTransformationService 的检测面）：扫描 mods 目录的 *.jar，
     * 检查是否带 {@code META-INF/services/cpw.mods.modlauncher.api.ITransformationService}
     * （= 该 mod 可经 ModLauncher 自跳注入 agent）。只记录、不处置。 */
    private static void auditTransformServices(AgentConfig cfg) {
        try {
            if (!cfg.hiddenAudit) {
                return;
            }
            java.io.File dir = new java.io.File(cfg.modsDir);
            // 【第32轮修254】顺带建立「自跳服务」名单（启动链豁免闸的判据源）
            try {
                SelfJump.scan(dir);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            java.io.File[] files = dir.listFiles();
            if (files == null) {
                return;
            }
            for (java.io.File f : files) {
                try {
                    String n = f.getName();
                    if (!n.endsWith(".jar") || n.endsWith(".disabled")) {
                        continue;
                    }
                    java.util.zip.ZipFile zf = new java.util.zip.ZipFile(f);
                    try {
                        boolean hit = zf.getEntry("META-INF/services/cpw.mods.modlauncher.api.ITransformationService") != null;
                        if (hit) {
                            AgentLog.info("[自跳审计] " + n + " 带 ModLauncher ITransformationService（可自跳注入）");
                        }
                    } finally {
                        try {
                            zf.close();
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }
    /**
     * 第31轮修12：主动反注入 —— 每 30 秒把「原版关键类」retransform 回基线。
     * <p>★第31轮修63 修掉的真 bug：{@link BaneTransformer#VANILLA_WATCH} 里是**斜杠内部名**
     * （{@code net/minecraft/...}），而这里直接把它喂给 {@code Class.forName} ——
     * forName **只认点号名**（实测 {@code Class.forName("java/lang/String")} ⇒ ClassNotFoundException）
     * ⇒ 12 个关键类**一个都 load 不到** ⇒ {@code classes} 永远为空 ⇒
     * 这条「每 30 秒校准」从上线起**什么都没做**（旁证：所有 agent 日志里
     * {@code net.minecraft.server.MinecraftServer} 从未出现过「已改写 / 封印」行，
     * 而她 jar 里的 {@code MinecraftServerMixin} 确实会生成 {@code handler$…$yukari$…}）。
     * <p>顺带两件事：① 整批 retransform 改成**逐个重试**（修60 的教训：一个类不许重定义会拖死整批）；
     * ② 每轮都留计数/日志（哪怕 0），否则下次还是「看不见它到底跑没跑」。
     */
    private static void startActiveRestore() {
        try {
            final Instrumentation inst = INST;
            final AgentConfig cfg = CFG; // 第31轮修65：门槛要用（匿名内部类里得是 final）
            if (cfg == null) {
                AgentLog.warn("主动反注入：配置还没就绪，跳过");
                return;
            }
            if (inst == null || !inst.isRetransformClassesSupported()) {
                AgentLog.warn("主动反注入：本 JVM 不支持 retransform，跳过");
                return;
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(10000L);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                    // ===== 第31轮修65：**必须先等“游戏就绪”** =====
                    // 修64 把这条校准修好之后，它在 mod 加载期 retransform 了 12 个原版类（改写 6 个）⇒
                    // Forge 算事件监听表时 ExceptionInInitializerError ⇒ mod 加载崩
                    // （crash-2026-09-19_16.06.00-fml.txt：Error computing listener list for ServerStoppingEvent）
                    // —— 和修60 一模一样的坑：**绝不能在 mod 加载期动原版类**。
                    waitUntilGameReady("主动反注入", cfg);
                    try {
                        Thread.sleep(Math.max(0L, cfg.watchSettleMs)); // 再稳妥一会儿
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                    long round = 0L;
                    long quiet166 = 0L;
                    boolean lowFreq166 = false;
                    while (true) {
                        round++;
                        int loaded = 0;
                        int ok = 0;
                        int fail = 0;
                        int missing = 0;
                        StringBuilder missingNames = new StringBuilder();
                        int patchedBefore = BaneTransformer.patchedClasses;
                        applyGameContextLoader(); // 【第31轮修73】
                        try {
                            // 【第31轮修64】不再靠 Class.forName（agent 的 loader 看不见游戏类）——
                            // 直接从 getAllLoadedClasses() 的索引里按名字找。
                            // 【第31轮修67】只兜底“关心名单”那十几个类（**不再全量扫**：
                            // 以前每轮遍历上万类 + 对每个新原版类做 getDeclaredMethods()，实测首轮 10366 个 ⇒ 明显一卡）。
                            java.util.Map<String, Class<?>> index = loadedIndex();
                            java.util.List<Class<?>> classes = new java.util.ArrayList<Class<?>>();
                            for (String name : BaneTransformer.VANILLA_WATCH) {
                                Class<?> c = findInIndex(index, name);
                                if (c != null) {
                                    classes.add(c);
                                } else {
                                    missing++;
                                    if (missingNames.length() < 200) {
                                        missingNames.append(missingNames.length() > 0 ? "," : "")
                                                .append(name.substring(name.lastIndexOf('/') + 1));
                                    }
                                }
                            }
                            // 【第31轮修67】**没事就别 retransform**：每 30 秒给 12 个核心类做重定义会周期性 deopt。
                            boolean force = (round % Math.max(1, cfg.watchForceEvery) == 0L);
                            int needWork = 0;
                            for (Class<?> c : classes) {
                                if (carriesThirdPartyHandler(c, cfg)) {
                                    needWork++;
                                }
                            }
                            if (needWork == 0 && !force) {
                                ok = 0;
                                fail = 0;
                            } else {
                            loaded = classes.size();
                            // 【第31轮修65】第一轮**只碰 MinecraftServer**（她的 handler 注在里面，
                            // 其它关键类留到后面几轮慢慢校准），之后按 watchBatch 个一批、批间 3 秒。
                            if (round == 1L) {
                                java.util.List<Class<?>> only = new java.util.ArrayList<Class<?>>();
                                for (Class<?> c : classes) {
                                    if ("net.minecraft.server.MinecraftServer".equals(c.getName())) {
                                        only.add(c);
                                        break;
                                    }
                                }
                                if (only.isEmpty()) {
                                    only.addAll(classes.subList(0, Math.min(1, classes.size())));
                                }
                                classes = only;
                            }
                            int batchSize = Math.max(1, cfg.watchBatch);
                            for (int from = 0; from < classes.size(); from += batchSize) {
                                int to = Math.min(classes.size(), from + batchSize);
                                // 【第31轮修63】逐个重试：整批里只要有一个类不许重定义 ⇒ 整批全废
                                ok += retransformBatch(inst, classes.subList(from, to));
                                if (to < classes.size()) {
                                    try {
                                        Thread.sleep(3000L);
                                    } catch (Throwable ignored) {
                                        AgentLog.count("silent:TBAgent");
                                    }
                                }
                            }
                            fail = classes.size() - ok;
                            }
                        } catch (Throwable t2) {
                            if (round <= 3L) {
                                AgentLog.warn("主动反注入：第 " + round + " 轮出错：" + t2);
                            }
                        }
                        BaneTransformer.watchRounds++;
                        BaneTransformer.watchOk += ok;
                        BaneTransformer.watchFail += fail;
                        int delta = BaneTransformer.patchedClasses - patchedBefore;
                        BaneTransformer.watchLast = "第 " + round + " 轮（本轮处理 " + loaded + " 个）：加载到 "
                                + BaneTransformer.VANILLA_WATCH.size() + "，重定义成功 " + ok
                                + (fail > 0 ? "，失败 " + fail : "")
                                + (delta > 0 ? "，本轮被改写 " + delta : "")
                                + (missing > 0 ? "（" + missing + " 个还没加载）" : "");
                        if (round <= 1L && missing > 0) {
                            AgentLog.info("主动反注入：还没加载的类 = " + missingNames);
                        }
                        // 【第31轮修63】前 3 轮必打；之后只在“有变化 / 有失败 / 有类还没加载”时打（防刷屏）
                        if (round <= 3L || delta > 0 || fail > 0 || (missing > 0 && round % 10 == 0L)) {
                            AgentLog.info("主动反注入：" + BaneTransformer.watchLast);
                        }
                        // 【第32轮修166】优化：连续 10 轮无变化 → 自动降频（≥3 分钟）
                        boolean busy166b = (delta > 0 || fail > 0);
                        if (busy166b) {
                            quiet166 = 0L;
                            lowFreq166 = false;
                        } else {
                            quiet166++;
                        }
                        long effSleep166b = Math.max(5000L, cfg.watchIntervalMs);
                        if (quiet166 >= 10L) {
                            effSleep166b = Math.max(effSleep166b, 180000L);
                        }
                        if (!lowFreq166 && quiet166 >= 10L) {
                            lowFreq166 = true;
                            AgentLog.info("主动反注入：连续 " + quiet166 + " 轮无变化 → 转入低频校准（" + effSleep166b + "ms）");
                            AgentLog.summaryNow("反注入收尾"); // 【第32轮修208】
                        }
                        try {
                            Thread.sleep(effSleep166b); // 第31轮修67：默认 120 秒
                        } catch (Throwable ignored) {
                            break;
                        }
                    }
                }
            }, "terminalbane-active-restore");
            t.setDaemon(true);
            t.start();
            AgentLog.info("主动反注入已启动（每 30 秒校准 " + BaneTransformer.VANILLA_WATCH.size() + " 个原版关键类）");
        } catch (Throwable t) {
            AgentLog.error("主动反注入启动失败", t);
        }
    }
/**
     * 【第31轮修60】**全量原版补课** —— 让 javaagent 一定"看到"所有原版类。
     * <p>根因：Instrumentation 在**类加载时**不保证看到每一个类（实测
     * {@code net.minecraft.server.MinecraftServer} 就漏了：她的 mixin 注入进 {@code tickServer} 的
     * handler 一直在跑，agent 日志却是 0 条）。
     * <p>解法：延迟一会儿（等 mods / 世界把类加载起来）后枚举 {@code getAllLoadedClasses()}，
     * 把所有已加载的 {@code net.minecraft.*} 类**分批 retransform** —— retransform **一定会**走我们的
     * transformer ⇒ 我们就能拿到"注入之后"的字节码，就地封印对方的 handler / 每 tick 工作方法。
     * 之后每隔一段时间复查一次（捡新加载的类）。
     */
    private static void startRetrofit() {
        try {
            final Instrumentation inst = INST;
            final AgentConfig cfg = CFG;
            if (inst == null || cfg == null || !cfg.retrofitVanilla) {
                return;
            }
            if (!inst.isRetransformClassesSupported()) {
                AgentLog.warn("全量补课：本 JVM 不支持 retransform，跳过（漏网的原版类只能靠 mod 侧 mixin 兜）");
                return;
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(Math.max(3000L, cfg.retrofitDelayMs));
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                    // ===== 第31轮修61：**先等"游戏真的起来"再动手** =====
                    // 教训（修60 的崩）：补课在 agent 启动后 20 秒就开跑，那时 Forge **还在加载 mod**，
                    // 结果 256 个原版类被 retransform ⇒ Forge 算事件监听表时 ExceptionInInitializerError，
                    // mod 加载直接失败（crash-2026-09-19_15.13.31-fml.txt）。
                    waitUntilGameReady(cfg);
                    java.util.Set<String> done = new java.util.HashSet<String>();
                    long roundNo = 0L;
                    long quiet166 = 0L;
                    boolean lowFreq166 = false;
                    while (true) {
                        int round = 0;
                        int candidates = 0;
                        int newSeen = 0;
                        roundNo++;
                        applyGameContextLoader(); // 【第31轮修73】别让 eventbus 用 App loader 解析事件类
                        try {
                            java.util.List<Class<?>> batch = new java.util.ArrayList<Class<?>>();
                            // 【第31轮修67】默认只兜底“关心名单”；要全量扫就把 retrofitFullScan 打开。
                            if (cfg.retrofitFullScan) {
                            for (Class<?> c : inst.getAllLoadedClasses()) {
                                if (c == null) {
                                    continue;
                                }
                                if (IsolationCopies.isCopy(c)) {   // 【CR85z】
                                    continue;
                                }
                                String n = c.getName();
                                if (!n.startsWith("net.minecraft.") || n.startsWith("net.minecraftforge.")) {
                                    continue;
                                }
                                if (c.isArray() || c.isPrimitive()) {
                                    continue;
                                }
                                if (!done.add(n)) {
                                    continue;
                                }
                                newSeen++;
                                // ===== 第31轮修61：**只补"真的带第三方注入"的类** =====
                                // 修60 的教训之二：256 个原版类一起 retransform 打击面太大；
                                // 这里先用反射看它**有没有第三方 handler$ 方法**，没有就完全不动它。
                                if (!carriesThirdPartyHandler(c, cfg)) {
                                    continue;
                                }
                                candidates++;
                                batch.add(c);
                                if (batch.size() >= Math.max(1, cfg.retrofitBatch)) {
                                    round += retransformBatch(inst, batch);
                                    batch.clear();
                                    try {
                                        Thread.sleep(Math.max(0L, cfg.retrofitPauseMs));
                                    } catch (Throwable ignored) {
                                        AgentLog.count("silent:TBAgent");
                                    }
                                }
                            }
                            } else {
                                // 【第31轮修67】默认只兜底“关心名单”（不再每 60 秒全量扫上万类 + 上万次反射）
                                java.util.Map<String, Class<?>> index = loadedIndex();
                                for (String name : BaneTransformer.VANILLA_WATCH) {
                                    Class<?> c = findInIndex(index, name);
                                    if (c == null) {
                                        continue;
                                    }
                                    if (!carriesThirdPartyHandler(c, cfg)) {
                                        continue;
                                    }
                                    candidates++;
                                    // 【修386-W41】注入归因台账：记**类名**（原来只有数字，红队无法定向）
                                    try {
                                        String hint = "";
                                        try {
                                            hint = ClassOrigin.codeSource(c.getProtectionDomain());
                                        } catch (Throwable ignored) {
                                            AgentLog.count("silent:TBAgent");
                                        }
                                        InjectAttribution.note(roundNo, c.getName(), hint);
                                    } catch (Throwable ignored) {
                                        AgentLog.count("silent:TBAgent");
                                    }
                                    if (done.add(c.getName())) {
                                        batch.add(c);
                                    }
                                }
                            }
                            if (!batch.isEmpty()) {
                                round += retransformBatch(inst, batch);
                            }
                        } catch (Throwable t) {
                            // 第31轮修62：别再默默吞掉 —— 一轮里出错也要留痕（只报前 3 轮，防刷屏）
                            if (roundNo <= 3L) {
                                AgentLog.warn("全量补课：第 " + roundNo + " 轮扫描出错（已跳过本轮）：" + t);
                            }
                        }
                        if (round > 0) {
                            BaneTransformer.retrofitted += round;
                        }
                        // 【第32轮修166】优化：静默轮不再每轮刷日志；连续 10 轮无新目标 → 自动降频（≥5 分钟）
                        boolean busy166 = (newSeen > 0 || candidates > 0 || round > 0);
                        if (busy166) {
                            quiet166 = 0L;
                            lowFreq166 = false;
                        } else {
                            quiet166++;
                        }
                        long effSleep166 = Math.max(5000L, cfg.retrofitIntervalMs);
                        if (quiet166 >= 10L) {
                            effSleep166 = Math.max(effSleep166, 300000L);
                        }
                        if (!lowFreq166 && quiet166 >= 10L) {
                            lowFreq166 = true;
                            AgentLog.info("全量补课：连续 " + quiet166 + " 轮无新目标 → 转入低频复查（" + effSleep166 + "ms）");
                            AgentLog.summaryNow("补课收尾"); // 【第32轮修208】
                        }
                        BaneTransformer.retrofitLast = "最近一轮 #" + roundNo + "：新扫到 " + newSeen
                                + " 个原版类 / 候选 " + candidates + " 个 / retransform " + round + " 个（"
                                + new SimpleDateFormat("HH:mm:ss").format(new Date()) + "）";
                        // 【修375】降噪：原来 roundNo<=3 就每轮打（steady state 每 60 秒一条 ⇒ 单局好几条
                        //   「新扫到 0 个…retransform 0 个」的无信息行）。改为：**有变化才打**（或每 20 轮打一次心跳行）。
                        boolean changed166 = newSeen > 0 || round > 0;
                        if (roundNo <= 1L || changed166 || (roundNo % 20 == 0L)) {
                            AgentLog.info("全量补课：第 " + roundNo + " 轮 —— 新扫到 " + newSeen
                                    + " 个原版类，其中「真带第三方注入」候选 " + candidates + " 个，本轮 retransform "
                                    + round + " 个（累计 " + BaneTransformer.retrofitted
                                    + "，其中被改写 " + BaneTransformer.retrofitPatched + "）");
                        }
                        try {
                            Thread.sleep(effSleep166);
                        } catch (Throwable ignored) {
                            break;
                        }
                    }
                }
            }, "terminalbane-retrofit");
            t.setDaemon(true);
            t.start();
            AgentLog.info("全量原版补课已启动（延迟 " + cfg.retrofitDelayMs + "ms，此后每 "
                    + cfg.retrofitIntervalMs + "ms 复查；批量 " + cfg.retrofitBatch + "）");
        } catch (Throwable t) {
            AgentLog.error("全量原版补课启动失败", t);
        }
    }

    /** 一批 retransform：先整批试；失败就逐个试（某类不容许重定义时别拖累其它类）。 */
    /**
     * 【第31轮修61 / 修62】一直等到“游戏真的起来了”（客户端实例 + 世界都在）才开始补课。
     * <p>教训（修60 的崩）：补课在启动 20 秒就开跑，那时 Forge **还在加载 mod** ⇒
     * 256 个原版类被 retransform ⇒ Forge 算事件监听表时 {@code ExceptionInInitializerError}
     * ⇒ mod 加载直接失败（crash-2026-09-19_15.13.31-fml.txt）。等游戏就绪再动手最安全。
     * <p>★第31轮修62 修掉的**真 bug**：修61 的判据写成 {@code Minecraft.getInstance()} /
     * {@code MinecraftServer.getServer()}，可 **Forge 生产环境跑的是 SRG 名**
     * （实测：游戏崩溃报告里是 {@code Block.m_49916_}，我们自己的 mod 字节码里是
     * {@code m_91087_} / {@code f_91073_}）⇒ 这两个方法**根本不存在** ⇒
     * {@code NoSuchMethodException} ⇒ 判据**永远 false** ⇒ 补课一直卡在“等待游戏就绪”，
     * 直到 10 分钟超时才勉强跑一轮（等于把补课废掉了）。
     * <p>修法：① 先问 Forge 的框架钩子；② 客户端用 SRG 名；③ 兜底判据**完全不看方法名**。
     */
    private static void waitUntilGameReady(AgentConfig cfg) {
        waitUntilGameReady("全量补课", cfg);
    }

    /**
     * 【第31轮修65】“等游戏就绪”的通用版：{@code who} 只用于日志前缀
     * （补课与主动反注入都要过这道门 —— 在 mod 加载期 retransform 原版类必崩）。
     */
    private static void waitUntilGameReady(String who, AgentConfig cfg) {
        if (cfg == null || !cfg.retrofitRequireWorld) {
            BaneTransformer.retrofitReady = "门槛关着（不等待）";
            return;
        }
        long start = TrustedClock.monoMillis();
        long deadline = start + Math.max(30000L, cfg.retrofitReadyTimeoutMs);
        boolean told = false;
        long lastTell = 0L;
        while (TrustedClock.monoMillis() < deadline) {
            String why = null;
            try {
                why = readyReason();
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            if (why != null) {
                long sec = (TrustedClock.monoMillis() - start) / 1000L;
                READY_CONFIRMED = true; // 【第31轮修68】从此允许对游戏类做反射（含 getDeclaredMethods）
                BaneTransformer.retrofitReady = "已就绪（" + sec + "s｜" + why + "）";
                AgentLog.info(who + "：游戏已就绪（" + sec + "s，判据：" + why + "）→ 开始干活");
                LastGasp.noteReady(why, sec); // 【修256】就绪事件落盘
                // 【退修231 · 2026-09-22】原此处“回补启动期豁免类”的逻辑已按用户要求移除（pig2 已禁用）。
                return;
            }
            if (!told) {
                told = true;
                lastTell = TrustedClock.monoMillis();
                AgentLog.info(who + "：等待游戏就绪（避免在 mod 加载期 retransform 原版类，修61 的教训）…");
            } else if (TrustedClock.monoMillis() - lastTell >= 120000L) {
                // 【修471 降噪】30s → 120s：一局里两三个线程各刷一条太吵（实测每 30s×3 线程）
                lastTell = TrustedClock.monoMillis();
                AgentLog.info(who + "：仍在等游戏就绪（已 " + ((TrustedClock.monoMillis() - start) / 1000L)
                        + "s / 上限 " + (cfg.retrofitReadyTimeoutMs / 1000L) + "s）—— 三个判据都没命中："
                        + "Forge ServerLifecycleHooks / Minecraft 的世界字段 / MinecraftServer 实例");
            }
            BaneTransformer.retrofitReady = "等待游戏就绪中（已 "
                    + ((TrustedClock.monoMillis() - start) / 1000L) + "s）";
            try {
                Thread.sleep(2000L); // 第31轮修67：2 秒一轮就够
            } catch (Throwable ignored) {
                return;
            }
        }
        BaneTransformer.retrofitReady = "等待超时（" + (cfg.retrofitReadyTimeoutMs / 1000L) + "s）—— 仍会尝试一轮";
        AgentLog.warn(who + "：等待游戏就绪超时（" + cfg.retrofitReadyTimeoutMs + "ms）—— 仍会尝试一轮");
    }

    /**
     * 【第31轮修62】就绪判据：命中就返回“人话理由”，都没命中返回 {@code null}。
     * <p>★关键：① 用 **Forge 框架类**（永不被混淆）；
     * ② 客户端用 **SRG 名**（{@code m_91087_} / {@code f_91073_}）+ 官方名兜底；
     * ③ 兜底判据**完全不看方法名** —— 扫实例字段，类型是
     * {@code net.minecraft.client.multiplayer.ClientLevel} 且非空 ⇒ 就绪。
     */
    private static String readyReason() {
        // ===== 第31轮修66：**绝不能在 mod 加载期用 getMethod** =====
        // Class.getMethod()/getMethods()/getDeclaredMethods() 会递归解析该类所有方法的签名类型并**加载它们**；
        // 在 Forge 还在加载 mod 时，agent 线程会用 AppClassLoader 把 Forge 的事件类提前定义掉
        // ⇒ eventbus 的 EventSubclassTransformer 没能给它们注入 getListenerList()/无参构造
        // ⇒ 之后注册监听器 computeListenerList 找不到无参构造 ⇒ mod 加载崩。
        // 所以这里只用「零反射」判据，或用**只读字段名**的反射（getDeclaredField 不会解析方法签名）。
        // 【修449】内存通道优先：mod 经 TbMac 桥直投的 world=1（不经文件/HMAC，最可信）
        try {
            if (MEM_READY != null && MEM_READY.contains("world=1")) {
                return "内存就绪通道：world=1（mod 直投）";
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        // ① mod 侧写的标记文件（最稳：客户端在跑 / 世界已加载，mod 自己最清楚）
        String flag = readReadyFlag();
        if (flag != null) {
            if (flag.contains("world=1")) {
                return "mod 标记文件：" + flag.trim() + "（世界已加载）";
            }
            // 文件存在但 world=0 ⇒ 客户端已在跑（= mod 加载/构造都完事）⇒ 这时才可以安全地用 getMethod
            if (!FLAG_SEEN) {
                FLAG_SEEN = true;
                AgentLog.info("游戏就绪探测：看到 mod 标记文件（" + flag.trim()
                        + "）—— 客户端已在跑，从现在起允许用反射探客户端世界");
            }
        }
        // ② Forge 的静态字段（用 getDeclaredField 按名字找，不解析方法签名 ⇒ 不会连带加载事件类）
        try {
            Class<?> hooks = indexOnly("net.minecraftforge.server.ServerLifecycleHooks");
            if (hooks != null) {
                java.lang.reflect.Field f = hooks.getDeclaredField("currentServer");
                f.setAccessible(true);
                if (f.get(null) != null) {
                    return "Forge ServerLifecycleHooks.currentServer != null（世界已在跑）";
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        // ③ 客户端：**只有标记文件已出现**（客户端确实在跑）才允许走 getMethod 这条路
        if (!FLAG_SEEN) {
            return null;
        }
        try {
            Class<?> c = indexOnly("net.minecraft.client.Minecraft");
            Object mc = c == null ? null : invokeAnyStatic(c, "m_91087_", "getInstance");
            if (mc != null) {
                Object lv = readField(mc, "f_91073_", "level");
                if (lv != null) {
                    return "Minecraft 的世界字段非空（" + lv.getClass().getSimpleName() + "）";
                }
                // ③ 名称无关兜底：扫字段，类型是 ClientLevel 且非空
                for (java.lang.reflect.Field f : mc.getClass().getDeclaredFields()) {
                    try {
                        if (f.getType() == null || !"net.minecraft.client.multiplayer.ClientLevel"
                                .equals(f.getType().getName())) {
                            continue;
                        }
                        f.setAccessible(true);
                        if (f.get(mc) != null) {
                            return "Minecraft." + f.getName() + "（ClientLevel）非空";
                        }
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        return null;
    }

    /** 依次按候选名字反射调用静态无参方法，返回第一个非 null 的结果（名字对不上就试下一个）。 */
    private static Object invokeAnyStatic(Class<?> c, String... names) {
        for (String n : names) {
            try {
                Object v = c.getMethod(n).invoke(null);
                if (v != null) {
                    return v;
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
        }
        return null;
    }

    /** 反射读字段（先公有后私有，名字可给多个候选）。 */
    private static Object readField(Object o, String... names) {
        for (String n : names) {
            try {
                java.lang.reflect.Field f = o.getClass().getField(n);
                f.setAccessible(true);
                return f.get(o);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            try {
                java.lang.reflect.Field f = o.getClass().getDeclaredField(n);
                f.setAccessible(true);
                return f.get(o);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
        }
        return null;
    }

    /**
     * 【第31轮修61】这个类**是不是带着"第三方注入的 handler"**。
     * <p>判据：类里有方法名形如 `handler$&lt;hash&gt;$&lt;modid&gt;$&lt;name&gt;`（hash 5~6 位），
     * 且名字不含 {@code mixinGuardAllow} 里的任何子串（= 不是我们自己 / 框架）。
     * <p>只对这样的类做 retransform ⇒ 打击面从"256 个原版类"缩到"她真正注入过的那十几个"。
     */
    private static boolean carriesThirdPartyHandler(Class<?> c, AgentConfig cfg) {
        // 【第31轮修68】没确认就绪之前一律“没有” —— 绝不在 mod 加载期对游戏类做 getDeclaredMethods
        // （那会递归加载方法签名里的类型，把 Forge 的事件类用错 classloader 提前定义 ⇒ eventbus 转换失败 ⇒ 崩）。
        if (!READY_CONFIRMED) {
            return false;
        }
        try {
            java.lang.reflect.Method[] ms = c.getDeclaredMethods();
            for (java.lang.reflect.Method m : ms) {
                String n = m.getName();
                if (n == null || !n.startsWith("handler$")) {
                    continue;
                }
                String[] sp = n.split("\\$");
                if (sp.length < 4) {
                    continue;
                }
                if (sp[1].length() < 5 || sp[1].length() > 6) {
                    continue;
                }
                // 【第31轮修63】不再用 contains 匹配短词元（tb/fcl/mio/fml 会误放过第三方）
                // 【车45CL ·修566】点名范围：只有名单内的 handler 才算“第三方注入源”
                //   （名单为空 ⇒ 不再把内容 mod / 友军的注入当污染 ⇒ 不 retransform / 不还原它们）
                if (!CallFix.isAllowedHandler(n, cfg.mixinGuardAllow) && cfg.mixinGuardHit(n)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        // 【修308 · coremod 痕】Mixin 之外的注入形态（coremod / ASM 直改方法体）**不产生 `handler$` 名字**
        // ⇒ 老判据完全看不见 ⇒ 主动反注入 `needWork=0`（实测每轮“处理 0 个”）。
        // 补：扫该类的**当前类字节**（取 transformer 缓存；原 jar 里没有 coremod 痕）里有没有「非白名单 owner」
        // ⇒ 原版类字节本不该引用第三方包 ⇒ 有 = 注入痕。
        return hasCoremodTrace(c);
    }

    /** 【修309】游戏是否已就绪（暴露给 BytecodeEditor 等做“加载期不动手”判据）。 */
    static boolean gameReadyConfirmed() {
        return READY_CONFIRMED;
    }

    /** 【修308】类字节里是否出现「非白名单 owner」（= coremod 注入痕）。 */
    private static boolean hasCoremodTrace(Class<?> c) {
        try {
            java.util.concurrent.ConcurrentHashMap<String, byte[]> m =
                    BaneTransformer.baselineMap(c.getClassLoader(), false);
            byte[] b = (m == null) ? null : m.get(c.getName().replace('.', '/'));
            if (b == null || b.length == 0) {
                return false;
            }
            String text = new String(b, "ISO-8859-1");
            int n = text.length();
            int i = 0;
            while (i < n) {
                char ch = text.charAt(i);
                if (isNameChar(ch)) {
                    int start = i;
                    while (i < n && isNameChar(text.charAt(i))) {
                        i++;
                    }
                    String tok = text.substring(start, i);
                    if (isInternalName(tok) && OwnerWhitelist.isForeignOwner(tok)) {
                        return true; // 找到第一个第三方内部名即可判定
                    }
                } else {
                    i++;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        return false;
    }

    /** 内部名允许的字符（斜杠 / 字母数字 / _ $）。 */
    private static boolean isNameChar(char ch) {
        return ch == '/' || ch == '_' || ch == '$'
                || (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9');
    }

    /** 形如 `a/b/C`（至少两个斜杠、无明显后缀噪声）的内部名。 */
    private static boolean isInternalName(String tok) {
        if (tok == null || tok.length() < 7 || tok.length() > 200) {
            return false;
        }
        int slashes = 0;
        for (int i = 0; i < tok.length(); i++) {
            char ch = tok.charAt(i);
            if (ch == '/') {
                slashes++;
            } else if (ch == '.') {
                return false; // 带点的是描述符/文件名，不是内部名
            }
        }
        return slashes >= 2;
    }

    /**
     * 【第32轮修221】@Overwrite 规则安装后的“主动补课”：
     * 只挑「已加载 + 真的引用了该注入源」的**框架类**（net.minecraft.* / net.minecraftforge.*）做 retransform，
     * 数量受 budget 限制；走 {@link #retransformBatch}（自带“自己发起”标记 ⇒ 跳过基线还原）。
     *
     * @return 实际成功的类数
     */
    /**
     * 【第32轮修225b】按**类名**把已加载的类 retransform 一遍（让新装的“断链”规则真正落地）。
     *
     * @param slashNames 斜杠形式类名（如 net/wzz/chaoswither/utils/ChaosUtil）
     * @return 成功的类数
     */
    /** 【车45V ·就绪门】装模期被暂缓的 retransform 请求（斜杠类名；去重、上限 4000）。 */
    private static final java.util.Set<String> RETROFIT_DEFERRED =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    /** 【修607 · 帧率止血】补课风暴抑制：单次上限 + 两次补课最小间隔 + 批间让路
     *  （实测 13:09:34~37 一次 drain flush 42 项 = 11 批 back-to-back retransform ⇒ 服务端 2s 落后）。 */
    private static final int DRAIN_MAX_PER_CALL = 8;   // 【修608】16 → 8（单轮波更小）
    private static final long DRAIN_MIN_GAP_MS = 6000L; // 【修608】8s → 6s（配合“每轮都跑”尽快清余量）
    private static volatile long lastDrainMs = 0L;

    /**
     * 【接手轮 · 2026-10-17 · 红队加固③】**对手类优先队列**。
     *
     * <p>为什么需要：普通补课队列**永远清不完**（实机 `余 27 → 19 → 35 → 35`），每轮只补 8 个、6 秒一轮，
     * 而对手的代理/守护/渲染类如果排在队尾，就可能整局都没被重看过一遍。
     * 所以：**学到的对手类走独立优先队列，先补它们**（有上限，别让对手刷爆内存）。
     */
    private static final java.util.Set<String> RETROFIT_PRIORITY =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private static final int PRIORITY_MAX = 128;
    /** 普通暂缓队列的积压上限（防无限增长把内存和启动时间拖坏）。 */
    private static final int DEFERRED_MAX = 400;
    private static final java.util.concurrent.atomic.AtomicLong DEFERRED_DROPPED =
            new java.util.concurrent.atomic.AtomicLong();

    /** 对手类入**优先**队列。 */
    private static void deferRetrofitPriority(java.util.List<String> names) {
        try {
            for (int i = 0; i < names.size(); i++) {
                String n = names.get(i);
                if (n != null && n.length() > 0 && RETROFIT_PRIORITY.size() < PRIORITY_MAX) {
                    RETROFIT_PRIORITY.add(n);
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /** 【车45V ·就绪门】把请求登记进暂缓队列（去重、上限 4000）。 */
    private static void deferRetrofit(java.util.List<String> names) {
        try {
            for (int i = 0; i < names.size(); i++) {
                String n = names.get(i);
                if (n != null && n.length() > 0 && RETROFIT_DEFERRED.size() < DEFERRED_MAX) {
                    RETROFIT_DEFERRED.add(n);
                } else if (n != null && n.length() > 0) {
                    DEFERRED_DROPPED.incrementAndGet();   // 积压超限：丢弃并计数（自证里可见）
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /** 【接手轮 · 2026-10-17】前缀宿主定向补课**只做一次**。 */
    private static volatile boolean PREFIX_HOST_DONE = false;

    /**
     * 【接手轮 · 2026-10-17】**前缀宿主定向补课**：把"承载注入的原版宿主类"在就绪后补一次 retransform。
     *
     * <p><b>为什么必须要</b>（实机证据 2026-10-17）：
     * <ul>
     *   <li>补课队列**永远清不完**：日志里 `余 27 → 19 → 35 → 35`（新暂缓项一直进来）；</li>
     *   <li>而 {@code LivingEntity} / {@code Mob} / {@code Player} **一次都没被 retransform**（计数 0）——</li>
     * </ul>
     * 后果：它们里面的 {@code yukari$hurt / forceIsAlive / forceGetMaxHealth …} handler 我们**从未见过**，
     * 也就从未封过 ⇒ 八云紫 17/17 站着、还能反击（玩家实测"这次它攻击我了"）。
     * 而我们只封到了 {@code Entity} 里的 1 个 {@code yukari$cancelDamageEvent}（那个类被重封过 3 次）。
     *
     * <p>所以：**配置了 handler 前缀规则**（{@code sealMethods} 里有以 {@code *} 结尾的项）时，
     * 这些宿主就必须"重看一遍"。只做一次（{@link #PREFIX_HOST_DONE}），入的还是原有补课队列 ⇒ 仍受
     * 限频/批次保护，不会造成 retransform 风暴（修607/608 的教训）。
     */
    static void enqueuePrefixHostRetrofit() {
        try {
            if (PREFIX_HOST_DONE || !READY_CONFIRMED || CFG == null || CFG.sealMethods == null) {
                return;
            }
            boolean prefix = false;
            for (String sm : CFG.sealMethods) {
                if (sm != null && sm.endsWith("*")) {
                    prefix = true;
                    break;
                }
            }
            // 有了"学到的对手特征段"之后，即使没配前缀规则也要补课（他们整包都要重看一遍）
            boolean haveTokens = !OpponentJars.tokens().isEmpty();
            if (!prefix && !haveTokens) {
                return;
            }
            PREFIX_HOST_DONE = true;
            java.util.List<String> hosts = new java.util.ArrayList<String>();
            if (prefix) {
                for (String w : BaneTransformer.VANILLA_WATCH) {
                    if (w != null && (w.contains("/entity/") || w.contains("/level/entity/"))) {
                        hosts.add(w);
                    }
                }
            }
            // 【接手轮 · 2026-10-17】把他们**已加载的类**也入队：
            //   他们的类多在启动期加载（被静默闸挡过）⇒ 就绪后必须重看一遍，否则结构全返回永远不落地。
            java.util.List<String> foes = new java.util.ArrayList<String>();
            try {
                Instrumentation inst2 = INST;
                if (haveTokens && inst2 != null) {
                    int cap = 0;
                    for (Class<?> c : inst2.getAllLoadedClasses()) {
                        if (c == null || cap >= 96) {
                            continue;
                        }
                        if (IsolationCopies.isCopy(c)) {   // 【CR85z】
                            continue;
                        }
                        String slash = c.getName().replace('.', '/');
                        if (OpponentJars.matches(slash)) {
                            foes.add(slash);
                            cap++;
                        }
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            if (!foes.isEmpty()) {
                deferRetrofitPriority(foes);   // ★对手类优先补课★
                AgentLog.info("[接手轮 对手补课] 已把 " + foes.size() + " 个对手类放进**优先**队列（普通队列余量 "
                        + RETROFIT_DEFERRED.size() + "，超限丢弃累计 " + DEFERRED_DROPPED.get() + "）");
            }
            deferRetrofit(hosts);
            AgentLog.info("[接手轮 前缀宿主补课] 已把 " + hosts.size() + " 个原版宿主入队 retransform"
                    + "（配了 handler 前缀规则 ⇒ 必须重看它们里面的 yukari$* 之类 handler）");
        } catch (Throwable t) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /**
     * 【车45V ·修486】就绪门：**游戏未就绪 ⇒ 一律不做 retransform**（含 BootQuiet 超时 fail-open 的窗口）。
     *
     * <p>为什么：retransform 会走 `InstrumentationImpl.retransformClasses0` → 目标类加载器的加载链，
     * 而装模期 main 线程正拿着同一批类加载锁做 defineClass（我们的 transformer 在回调里被调用）
     * ⇒ 两条线程互等，main BLOCKED、`ready` 永不为真。2026-09-28 06:09 的 threaddump 实证：
     * `main → BaneTransformer.transform → BuiltinClassLoader.loadClass` ×
     * 另一侧 `TBAgent$13 → BytecodeEditor.drainFallbackSeals → TBAgent.retrofitClassesByNames → retransformClasses0`。
     *
     * <p>做法：未就绪 ⇒ 记进 {@link #RETROFIT_DEFERRED} 并返回 0（**不丢请求**），
     * 由 {@link #drainDeferredRetrofits()} 在就绪后补课。
     */
    /**
     * 【修617】「立即应用」：界面改完 agent 开关后点一下，把新配置
     * <b>当场作用到已加载的类</b>（不再只等「之后新加载的类」）：
     * <ol>
     *   <li>重读配置文件（并换给 transformer）；</li>
     *   <li>对 {@link BaneTransformer#VANILLA_WATCH} 名单里的**已加载原版关键类**做一轮 retransform（让品状立刻吃到新开关）；</li>
     *   <li>顺手跑一轮「主动反注入」校准（若开着）。</li>
     * </ol>
     * 回调方：界面「立即应用」按钮 + 自证。全程 try/catch，失败返回 -1。
     */
    public static int applyConfigNow() {
        try {
            String path = CFG_PATH_USED;
            if (path == null || path.length() == 0) {
                path = AgentConfig.DEFAULT_CONFIG;
            }
            AgentConfig nc = AgentConfig.load(path);
            CFG = nc;
            BaneTransformer bt = TRANSFORMER;
            if (bt != null) {
                bt.setCfg(nc);
            }
            java.util.List<String> names = new java.util.ArrayList<String>();
            for (String n : BaneTransformer.VANILLA_WATCH) {
                names.add(n);
            }
            int ok = retrofitClassesByNames(names);
            AgentLog.info("[修617 立即应用] 配置已重读（" + path + "），已重转换原版关键类 "
                    + ok + "/" + names.size() + " 个（已加载类当场吃到新开关）");
            return ok;
        } catch (Throwable t) {
            AgentLog.warn("[修617 立即应用] 失败：" + t);
            return -1;
        }
    }

    public static int retrofitClassesByNames(java.util.List<String> slashNames) {
        try {
            if (!READY_CONFIRMED && slashNames != null && !slashNames.isEmpty()) {
                deferRetrofit(slashNames);
                AgentLog.throttled("retrofitGate", "[车45V就绪门] 游戏未就绪 ⇒ 暂缓 retransform（类×"
                        + slashNames.size() + "；累计暂缓 " + RETROFIT_DEFERRED.size()
                        + "）——避免与装模期类加载互等");
                return 0;
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        return retrofitClassesByNames0(slashNames);
    }

    /** 【车45V ·就绪门】就绪后把暂缓项补课（运行期看门狗每轮调用；未就绪直接返回 0）。
     *  【修607 · 帧率止血】限频：两次补课 ≥8s；单次最多 16 个；批间让路 200ms。 */
    static int drainDeferredRetrofits() {
        if (!READY_CONFIRMED) {
            return 0;
        }
        // 【修607】最小间隔：治「一次 drain 内十几批 retransform 连打」的安全点风暴
        long nowMs = TrustedClock.monoMillis();
        if (nowMs - lastDrainMs < DRAIN_MIN_GAP_MS) {
            return 0;
        }
        java.util.List<String> batch;
        try {
            // 【审查 P1-2】两个队列都空才返回：原来普通队列空时直接 return ⇒ 优先队列（对手类）永不消费。
            if (RETROFIT_DEFERRED.isEmpty() && RETROFIT_PRIORITY.isEmpty()) {
                return 0;
            }
            // 【修607】单次最多取 16 个（余下留队列，下一轮再补）
            batch = new java.util.ArrayList<String>(DRAIN_MAX_PER_CALL);
            // ① 对手类优先（红队加固③）
            java.util.Iterator<String> pit = RETROFIT_PRIORITY.iterator();
            while (pit.hasNext() && batch.size() < DRAIN_MAX_PER_CALL) {
                batch.add(pit.next());
                pit.remove();
            }
            // ② 再补普通暂缓项（可能为空）
            java.util.Iterator<String> it = RETROFIT_DEFERRED.iterator();
            while (it.hasNext() && batch.size() < DRAIN_MAX_PER_CALL) {
                batch.add(it.next());
                it.remove();
            }
        } catch (Throwable t) {
            return 0;
        }
        if (batch.isEmpty()) {
            return 0;
        }
        lastDrainMs = nowMs;
        int ok = 0;
        try {
            for (int i = 0; i < batch.size(); i += 4) { // 【车45BD · 修549】每批 16 → 4 个类
                java.util.List<String> one = batch.subList(i, Math.min(i + 4, batch.size())); // 【车45BD · 修549】16 → 4
                ok += retrofitClassesByNames0(one);
                // 【修607 · 帧率止血】批间让路 200ms：削平 back-to-back 安全点停顿
                if (i + 4 < batch.size()) {
                    try {
                        Thread.sleep(200L);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            }
            AgentLog.info("[车45V就绪门] 就绪后补课 retransform 暂缓项 ×" + batch.size()
                    + "（成功 " + ok + "；余 " + RETROFIT_DEFERRED.size()
                    + "）——装模期不再并发 retransform【修607 限频】");
        } catch (Throwable t) {
            ErrWatch.report("drainDeferredRetrofits", t);
        }
        return ok;
    }

    /** 【车45V】retransform 真正实现（无就绪门；只应由 {@link #retrofitClassesByNames} 或补课调用）。 */
    private static int retrofitClassesByNames0(java.util.List<String> slashNames) {
        try {
            Instrumentation inst = INST;
            // 【第32轮修298】retransform 会触发 Forge 重建事件 handler（对含 @SubscribeEvent 的第三方类），
            // 而 handler 重建按 **TCCL** 解析 net/minecraftforge/** 事件类的父类 ⇒ 必须先把本线程 TCCL
            // 设成游戏加载器，否则走 AppClassLoader 必然 ClassNotFoundException，日志留下
            // 「Could not find parent … / An error occurred building event handler」（实测：与
            // 「[断链·补课] 已 retransform 4 个承载物类」同一秒出现 —— 修292 只治了 runtime-watch 线程，
            // 没治这条统一入口）。
            try {
                ClassLoader gl = GAME_LOADER;
                if (gl != null) {
                    Thread.currentThread().setContextClassLoader(gl);
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            if (inst == null || slashNames == null || slashNames.isEmpty()) {
                return 0;
            }
            java.util.HashSet<String> want = new java.util.HashSet<String>();
            for (int i = 0; i < slashNames.size(); i++) {
                String n = slashNames.get(i);
                if (n != null && !n.isEmpty()) {
                    want.add(n.replace('/', '.'));
                }
            }
            if (want.isEmpty()) {
                return 0;
            }
            java.util.List<Class<?>> hits = new java.util.ArrayList<Class<?>>();
            Class<?>[] all = inst.getAllLoadedClasses();
            int copiesSkipped = 0;
            for (int i = 0; i < all.length && hits.size() < 8; i++) {
                Class<?> c = all[i];
                if (c == null || c.isArray() || c.isPrimitive()) {
                    continue;
                }
                // 【CR85z 2026-10-24】先排除「我方隔离校验副本」：PreSealVerify 每次校验都会 defineClass
                //   一份与真类同名的副本，副本永久留在 getAllLoadedClasses() 里 => 这里会先撞上它。
                //   拿副本去 retransform 语义无效（没人用那个副本），还会把 TCCL 带偏。见 IsolationCopies。
                if (IsolationCopies.isCopy(c)) {
                    copiesSkipped++;
                    continue;
                }
                if (want.contains(c.getName())) {
                    hits.add(c);
                }
            }
            if (copiesSkipped > 0) {
                AgentLog.info("[CR85z 隔离副本] 本次挑类跳过 " + copiesSkipped + " 个副本类");
            }
            if (hits.isEmpty()) {
                return 0;
            }
            // 【CR85r · 2026-10-23】★TCCL 必须是**目标类自己的加载器**★。
            //   实机证据（10:32 局）：late-sweep 线程 retransform 对手 mod 的阴影库类（plz.lizi…javassist）时，
            //   Forge 的 EventSubclassTransformer 按 TCCL 解析父类 ⇒ 用了 AppClassLoader ⇒ 同 jar 的兄弟类
            //   （AttributeInfo / CtBehavior…）解析不到 ⇒ 一次刷出 28 条「Could not find parent …」ERROR（占全树 85%）。
            //   原来这里统一设 GAME_LOADER（Forge 转换器），对“自己的统一类加载器下的第三方类”并不成立。
            //   现在优先用 hits[0] 的类加载器（就是定义这些兄弟类的那个），取不到才退回 GAME_LOADER。
            // 【CR85z 2026-10-24】★实测证伪了下面这段的前提★：日志自证 `TCCL=com.terminalbane.agent.PreSealVerify$1`
            //   ⇒ hits[0] 拿到的是**隔离校验副本**，parent 是 AppClassLoader ⇒ 设成 TCCL 等于把事件父类
            //   解析指向 AppClassLoader ⇒ 仍然是每局 14 条「Could not find parent …」。
            //   CR85r 声称"消 28 条"，实际一条没消（10-23 10:32 起每一局都是 14 条）。
            //   三道守卫：① 副本不参与挑类（上面已挡）；② 加载器是副本 ⇒ 退回 GAME_LOADER；
            //            ③ 仍取不到 ⇒ 保持原 TCCL（错的 TCCL 比"不动"更糟：会污染 Forge 的事件类解析缓存）。
            ClassLoader oldTccl = Thread.currentThread().getContextClassLoader();
            ClassLoader targetCl = null;
            try {
                targetCl = hits.get(0).getClassLoader();
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            if (IsolationCopies.isCopyLoader(targetCl)) {
                AgentLog.warn("[CR85z TCCL] 目标类加载器是隔离校验副本（"
                        + (targetCl == null ? "null" : targetCl.getClass().getName())
                        + "）⇒ 拒绝作为 TCCL，改用游戏类加载器");
                targetCl = null;
            }
            if (targetCl == null) {
                targetCl = GAME_LOADER;
            }
            if (targetCl == null) {
                targetCl = oldTccl;
            }
            int ok;
            try {
                if (targetCl != null) {
                    Thread.currentThread().setContextClassLoader(targetCl);
                }
                ok = retransformBatch(inst, hits);
            } finally {
                try {
                    Thread.currentThread().setContextClassLoader(oldTccl);
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            }
            AgentLog.info("[断链·补课] 已 retransform " + hits.size() + " 个承载物类（成功 " + ok
                    + "，TCCL=" + (targetCl == null ? "null" : targetCl.getClass().getName())
                    + "）—— 方法级哑火规则现在生效");
            return ok;
        } catch (Throwable t) {
            ErrWatch.report("retrofitClassesByNames", t);
            return 0;
        }
    }

    public static int retrofitInjectTraces(String root, int budget) {
        try {
            Instrumentation inst = INST;
            if (inst == null || root == null || root.isEmpty() || budget <= 0) {
                return 0;
            }
            // 【第32轮修221b】挑类逻辑抽成 pickInjectTraceClasses（可单测；见 /tmp/T221 独立验证）
            // ISOLATION-COPY-OK: 隔离副本过滤在 pickInjectTraceClasses 内部（见该方法的 isCopy 分支），
            //   这里只负责把"已加载类数组"递进去。
            java.util.List<Class<?>> hits = pickInjectTraceClasses(inst.getAllLoadedClasses(), root, budget,
                    FRAMEWORK_PREFIXES);
            if (hits.isEmpty()) {
                return 0;
            }
            return retransformBatch(inst, hits);
        } catch (Throwable t) {
            // 【第32轮修222】失败可见：一次性报出来（原来静默 return 0，分不清“没命中”和“出错被吞”）
            if (!retrofitFailLogged) {
                retrofitFailLogged = true;
                AgentLog.info("[@Overwrite封堵·主动补课] 失败（已折叠，只报一次）："
                        + t.getClass().getName() + "：" + t.getMessage());
            }
            return 0;
        }
    }

    private static volatile boolean retrofitFailLogged = false;

    /** 【第32轮修221b】补课默认只挑原版/Forge 类。 */
    public static final String[] FRAMEWORK_PREFIXES = {"net.minecraft.", "net.minecraftforge."};

    /**
     * 【第32轮修221b】**挑出需要补课的类**（纯函数，便于单测）：
     * 名字命中任一 prefix **且** 它的资源字节里出现了该注入源（斜杠或点号形式）⇒ 选中。
     *
     * @param all      候选类（生产中 = Instrumentation.getAllLoadedClasses()）
     * @param root     注入源根包（如 {@code net/wzz/chaoswither/}）
     * @param budget   上限
     * @param prefixes 名字前缀白名单（如 {@code {"net.minecraft."}}）
     */
    public static java.util.List<Class<?>> pickInjectTraceClasses(Class<?>[] all, String root, int budget,
                                                                  String[] prefixes) {
        java.util.List<Class<?>> hits = new java.util.ArrayList<Class<?>>();
        try {
            if (all == null || root == null || root.isEmpty() || budget <= 0) {
                return hits;
            }
            byte[] rootSlash = root.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] rootDot = root.replace('/', '.').getBytes(java.nio.charset.StandardCharsets.UTF_8);
            for (int i = 0; i < all.length && hits.size() < budget; i++) {
                Class<?> c = all[i];
                if (c == null || c.isArray() || c.isPrimitive()) {
                    continue;
                }
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本不参与补课（retransform 副本无意义）
                    continue;
                }
                String n = c.getName();
                if (n == null) {
                    continue;
                }
                boolean prefixOk = false;
                if (prefixes != null) {
                    for (int k = 0; k < prefixes.length; k++) {
                        if (prefixes[k] != null && n.startsWith(prefixes[k])) {
                            prefixOk = true;
                            break;
                        }
                    }
                }
                if (!prefixOk) {
                    continue;
                }
                if (!classReferencesAny(c, rootSlash, rootDot)) {
                    continue;
                }
                hits.add(c);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        return hits;
    }

    /** 该类的**资源字节**里是否出现任一子串（=它引用了这个注入源）。 */
    private static boolean classReferencesAny(Class<?> c, byte[] a, byte[] b) {
        java.io.InputStream in = null;
        try {
            String res = c.getName().replace('.', '/') + ".class";
            ClassLoader cl = c.getClassLoader();
            in = cl == null ? ClassLoader.getSystemResourceAsStream(res) : cl.getResourceAsStream(res);
            if (in == null) {
                return false;
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
            byte[] tmp = new byte[8192];
            int r;
            int total = 0;
            while ((r = in.read(tmp)) > 0) {
                bos.write(tmp, 0, r);
                total += r;
                if (total > 4 * 1024 * 1024) {
                    break;
                }
            }
            byte[] buf = bos.toByteArray();
            return containsAscii217(buf, a) || containsAscii217(buf, b);
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
        }
    }

    /** 朴素字节包含。 */
    private static boolean containsAscii217(byte[] hay, byte[] needle) {
        if (hay == null || needle == null || needle.length == 0 || hay.length < needle.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static int retransformBatch(Instrumentation inst, java.util.List<Class<?>> batch) {
        try {
            BaneTransformer.enterSelfTransform(); // 【第32轮修110】标记：自己发起的 retransform 跳过“还原基线”
            try {
                inst.retransformClasses(batch.toArray(new Class<?>[0]));
                return batch.size();
            } finally {
                BaneTransformer.exitSelfTransform();
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        int ok = 0;
        for (Class<?> c : batch) {
            try {
                BaneTransformer.enterSelfTransform();
                try {
                    inst.retransformClasses(c);
                } finally {
                    BaneTransformer.exitSelfTransform();
                }
                ok++;
            } catch (Throwable ignored2) {
                AgentLog.count("silent:TBAgent");
            }
        }
        return ok;
    }

    /**
     * 按名字加载一个类（多 classloader 轮流试）。
     * <p>★第31轮修63：{@code Class.forName} **只认点号名**，而调用方常常传「斜杠内部名」
     * （{@code net/minecraft/server/MinecraftServer}）⇒ 这里统一转成点号名。
     * 之前没转 ⇒ 主动反注入那 12 个类**一个都 load 不到**（功能静默空转）。
     */
    /**
     * 【C8 · 2026-10-22】**我方后台线程绝不触发首次类加载**。
     *
     * <p>实机证据（19:47:49）：{@code terminalbane-late-sweep-Worker} 触发了
     * {@code flashfur/omnimobs/screen/EntityRemoverCheckbox} 的**首次**加载，Forge 的
     * {@code EventSubclassTransformer} 用 AppClassLoader 解析父类 {@code Checkbox} 失败 ⇒
     * 「Could not find parent net/minecraft/client/gui/components/Checkbox …」+「An error occurred building event handler」，
     * 该类的加载/转换过程被污染（对手的界面类可能因此半残）。
     *
     * <p>对策：**后台线程只查"已加载的类"**（拿 Instrumentation 白名单，不触发加载）；
     * 需要首次加载的路径交回游戏线程（正文明令：只有非 terminalbane-* 线程才允许 forName）。
     */
    private static boolean isOurBackgroundThread() {
        try {
            String n = Thread.currentThread().getName();
            return n != null && n.startsWith("terminalbane-");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 只在**已加载**类里按名字找（绝不触发首次加载）。 */
    private static Class<?> findLoadedOnly(String dot) {
        try {
            Instrumentation in = INST;
            if (in == null || dot == null) {
                return null;
            }
            Class<?>[] all = in.getAllLoadedClasses();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本不是"已加载的真类"
                    continue;
                }
                if (c != null && dot.equals(c.getName())) {
                    return c;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        return null;
    }

    // ── 【#2 · 2026-10-22】transformer 空窗计量（每次心跳发现"我方 transformer 不在/不响应" ⇒ 记一次窗口）
    private static volatile long HB_MISS_SINCE = 0L;
    static final java.util.concurrent.atomic.AtomicLong HB_WINDOWS = new java.util.concurrent.atomic.AtomicLong();
    static final java.util.concurrent.atomic.AtomicLong HB_WINDOW_TOTAL_MS =
            new java.util.concurrent.atomic.AtomicLong();
    static final java.util.concurrent.atomic.AtomicLong HB_WINDOW_MAX_MS =
            new java.util.concurrent.atomic.AtomicLong();

    private static Class<?> tryLoad(String name) {
        if (name == null || name.length() == 0) {
            return null;
        }
        String dot = name.indexOf('/') >= 0 ? name.replace('/', '.') : name;
        // 【C8】后台线程：只认已加载类。查不到就返回 null（调用方按"还没出现"处理），别把类加载拉到自己线程上。
        if (isOurBackgroundThread()) {
            Class<?> loaded = findLoadedOnly(dot);
            if (loaded == null) {
                AgentLog.count("silent:tryLoadDeferred");
            }
            return loaded;
        }
        try {
            ClassLoader gl = GAME_LOADER; // 【第31轮修64】游戏类在这个 loader 里（ModLauncher 的子加载器）
            ClassLoader[] loaders = new ClassLoader[]{
                    gl,
                    Thread.currentThread().getContextClassLoader(),
                    ClassLoader.getSystemClassLoader(),
                    TBAgent.class.getClassLoader()
            };
            for (ClassLoader l : loaders) {
                try {
                    return Class.forName(dot, false, l);
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            }
            return Class.forName(dot);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 第31轮修12：统计文件（模组画像 / 危险技术排行）——每 60 秒写一次。 */
    /**
     * 【第32轮修233】**卡住自检**：启动后 90s / 180s 仍未“就绪（world=1）”，
     * 就把**全线程栈**写到 /storage/emulated/0/FCL/terminalbane-threaddump-startup.txt。
     * <p>为什么：修231/232 之后启动期不再崩，但出现过“日志停住、进程随后消失”的卡死，
     * 事后无法取现场。这个自检**只读不写**（不改字节），只为下一次卡住留证。
     */
    private static void startStartupStallWatchdog(final AgentConfig cfg) {
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    applyGameContextLoader(); // 【修419】TCCL 加固（修399 同族：本线程也会做反射/重转换）
                    long[] waits = new long[]{300000L, 900000L};
                    long t0 = TrustedClock.monoMillis();
                    for (int i = 0; i < waits.length; i++) {
                        try {
                            long target = t0 + waits[i];
                            while (TrustedClock.monoMillis() < target) {
                                if (LifeSourceTargets.gameReady()) {
                                    AgentLog.info("[卡住自检] 已就绪（" + ((TrustedClock.monoMillis() - t0) / 1000L)
                                            + "s），自检退出");
                                    return;
                                }
                                Thread.sleep(2000L);
                            }
                            dumpStartupStall(waits[i]);
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                    }
                }
            }, "terminalbane-startup-stall");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /** 【第32轮修243】Instrumentation 访问口（包内 Tripwire / 看门狗用）。 */
    static Instrumentation instRef() {
        return INST;
    }

    /** 【第32轮修243 c3/e1/e4/e5】运行期看门狗：30s 采样 tick 线程帧哈希（卡死留证）；60s 封印兜底补课 + 运行时痕迹扫描。 */
    private static void startRuntimeWatchdog(final AgentConfig cfg) {
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    // 【修292】本线程的类加载上下文必须设成游戏加载器：
                    // 否则本线程上的连带动作（retransform / 伪仪器封印补课）会触发 Forge 的
                    // 事件处理器构建，而它按 TCCL 解析 net/minecraftforge/** 事件类 ⇒ 走 AppClassLoader
                    // 必然 ClassNotFoundException，日志每局留一条
                    // 「Could not find parent … / An error occurred building event handler」。
                    try {
                        ClassLoader gl = GAME_LOADER;
                        if (gl != null) {
                            Thread.currentThread().setContextClassLoader(gl);
                        }
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                    String[] tnames = {"Server thread", "Render thread"};
                    long[] hashes = new long[2];
                    int[] stuck = new int[2];
                    int round = 0;
                    while (true) {
                        try {
                            // 【修439 · 收敛线程】30s → 60s → 【车45W2】90s：本循环每轮都要 Thread.getAllStackTraces()（native 重活），
                            //   且 round%2==0 的"封印补课+痕迹扫描"因此从每 60s 降到每 180s。
                            Thread.sleep(90000L);
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        round++;
                        try {
                            java.util.Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
                            // ---- c3：tick 线程卡死采样（RUNNABLE 同帧 ≥3 采样 ≈ 60~90s ⇒ 留证） ----
                            for (int i = 0; i < tnames.length; i++) {
                                Thread th = findThread(all, tnames[i]);
                                if (th == null || th.getState() != Thread.State.RUNNABLE) {
                                    stuck[i] = 0;
                                    continue;
                                }
                                long h = frameHash(all.get(th));
                                if (h != 0L && h == hashes[i]) {
                                    stuck[i]++;
                                } else {
                                    stuck[i] = 0;
                                    hashes[i] = h;
                                }
                                if (stuck[i] >= 2) {
                                    stuck[i] = 0;
                                    AgentLog.warn("[修243 c3] " + tnames[i]
                                            + " 疑似卡死（RUNNABLE 同帧 3 采样）⇒ 已写线程栈（运行期 tick 死循环/锁死现场）");
                                    dumpStallRuntime(all, tnames[i]);
                                }
                            }
                            // ---- e1 补课 + e4/e5 运行时痕迹扫描（60s 一轮） ----
                            // 【修608】补课（drainDeferredRetrofits）改**每轮都跑**（内部自带 6s 限频 + 单次 8 上限），
                            //   把“余量”尽快分批清完；重扫描（drainFallbackSeals/scanRuntimeTells）仍留在 %2 门上。
                            // 【接手轮 · 2026-10-17】先做一次性"前缀宿主定向补课"（见方法注释里的实机证据）
                            try {
                                enqueuePrefixHostRetrofit();
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            try {
                                drainDeferredRetrofits();
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            if (round % 2 == 0) {
                                try {
                                    BytecodeEditor.drainFallbackSeals();
                                } catch (Throwable ignored) {
                                    AgentLog.count("silent:TBAgent");
                                }
                                scanRuntimeTells();
                            }
                        } catch (Throwable t) {
                            // 【修294 · 分级留痕】运行期看门狗是关键路径：异常不再静默（首次必打、之后 30 秒一条）
                            PathTrace.fail("runtime-watch", t);
                        }
                    }
                }
            }, "terminalbane-runtime-watch");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[修243] 运行期看门狗已启动（30s 采样 tick 线程帧哈希；60s 封印补课 + 运行时痕迹扫描）");
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /** 【修243 e4/e5】运行时痕迹：动态 attach 入口类（攻防 #8）+ 运行时伪仪器（接口形状判定）。 */
    /** 【修250】Lambda 哨兵：已计数的可疑合成类（去重，防周期扫描反复计数）+ 明细条数（限 8）。 */
    private static final java.util.Set<String> LAMBDA_SEEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile int lambda244Details = 0;
    private static void scanRuntimeTells() {
        try {
            Instrumentation in = instRef();
            if (in == null) {
                return;
            }
            for (Class<?> c : in.getAllLoadedClasses()) {
                // 【CR85z】副本是"只定义未初始化"的空壳：把它当"已加载的 attach 入口"会**误报 Tripwire**
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                String n = c.getName();
                // 【修292】原版 / Forge / 启动器 / 我方类不进本扫描：本扫描只认「动态 attach 入口」
                // 与「运行时伪仪器」，对框架类做多余探测 / 连带 retransform 会触发 Forge 的
                // 事件处理器构建（EventBus 重建 handler），在非游戏类加载上下文里必然 CNFE
                // —— 这就是每局 1 条「Could not find parent … / An error occurred building event handler」的来源。
                if (n.startsWith("net.minecraft.") || n.startsWith("net.minecraftforge.")
                        || n.startsWith("cpw.mods.") || n.startsWith("com.terminalbane.")) {
                    continue;
                }
                if (n.startsWith("com.sun.tools.attach") || n.startsWith("sun.tools.attach")) {
                    Tripwire.trip("检出动态 attach 入口类已加载：" + n + "（攻防 #8：二次 agent 可重获 Instrumentation）");
                    return;
                }
                if (BaneTransformer.markPseudoInstrumentRuntime(c)) {
                    try {
                        java.util.List<String> one = new java.util.ArrayList<String>();
                        one.add(n.replace('.', '/'));
                        retrofitClassesByNames(one); // 让伪仪器封印立即落地
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
                // 【修386-W36】★隐藏类哨兵（hidden class）：JDK 用 `MethodHandles.Lookup.defineHiddenClass`
                // 定义的类，类名带 "/0x…" 后缀且**不在任何 jar 里**。红队第十二轮解剖发现永爱有
                // `LookupTransformer$DefineHiddenClassAdapter` + `DynamicTransformer`（运行期定义类）
                // ⇒ 这条通道原本只被修244 的 lambda 哨兵顺带看到，现在**单独记账 + 点名 owner**。
                if ((CFG == null || CFG.hiddenClassLog) && n.contains("/0x")) {
                    try {
                        String owner = n.substring(0, n.indexOf("/0x"));
                        boolean suspect386 = ClassOrigin.fromMods(c.getProtectionDomain())
                                || ClassOrigin.fromWritable(c.getProtectionDomain());
                        if (suspect386 && !CallFix.isFrameworkClass(n)
                                && !BaneTransformer.isLoaderInfra(n.replace('.', '/'))
                                && !n.startsWith("com.terminalbane.")) {
                            AgentLog.count("hidden386");
                            // 【修399 降噪】改“每 owner 限量”，躲同一 owner 反复创建隐藏类刷屏
                            //   （实测一局 196+ 行同一类日志）；超限只计数，汇总行里体现。
                            // 【修424】降噪：原来“每 owner 限量 2 行”，但实机同一分钟有几十个 owner
                            //   ⇒ 仍然刷屏（实测 9 分钟 120 行）。改为**每分钟最多一行聚合** + 总计数，
                            //   细节（谁/什么类名）进汇总行统计，不再逐条落盘。
                            hidden386Last.add(owner);
                            long hnow = TrustedClock.monoMillis();
                            if (hnow - hidden386AggMs > 60000L) {
                                hidden386AggMs = hnow;
                                AgentLog.info("[修386-W36 隐藏类] 近 1 分钟第三方 defineHiddenClass 创建"
                                        + " 示例：" + owner + "（hidden 类名 " + n + "）"
                                        + "｜本分钟涉及 owner 数=" + hidden386Last.size()
                                        + "（细节已折叠，只报示例）");
                                hidden386Last.clear();
                            }
                        }
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
                // 【第32轮修244 e3】Lambda 哨兵：合成 lambda/hidden 类（lambda 入口可藏逻辑、类名不可预期）
                // 【第32轮修250】判据精准化 + 降噪：老判据裸 loc.contains("/sdcard") 在 FCL 下恒真
                //（游戏装在 /storage/emulated/0/…）⇒ 原版/Forge/我方的合成类全被点名「第三方」刷屏 2434 行。
                // 现在：来源走 ClassOrigin（libraries/versions 正经居所不算可疑）+ 豁免我方/框架/加载器底座；
                // 明细限 8 条，之后只计数进修208 汇总行（每类只计一次）。
                if ((CFG == null || CFG.lambdaSentinel) && (n.contains("$$Lambda") || n.contains("/0x"))) {
                    try {
                        boolean suspect = ClassOrigin.fromMods(c.getProtectionDomain())
                                || ClassOrigin.fromWritable(c.getProtectionDomain());
                        if (suspect && !CallFix.isFrameworkClass(n)
                                && !BaneTransformer.isLoaderInfra(n.replace('.', '/'))
                                && !n.startsWith("com.terminalbane.")) {
                            if (LAMBDA_SEEN.add(n) && LAMBDA_SEEN.size() <= 4096) {
                                AgentLog.count("lambda244");
                                if (lambda244Details < 8) {
                                    lambda244Details++;
                                    java.security.CodeSource cs = c.getProtectionDomain().getCodeSource();
                                    String loc = (cs == null || cs.getLocation() == null) ? "" : cs.getLocation().toString();
                                    AgentLog.info("[修244 e3] Lambda 哨兵：可疑合成类 " + n
                                            + "（lambda/hidden 入口可藏逻辑）来源=" + loc);
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    private static Thread findThread(java.util.Map<Thread, StackTraceElement[]> all, String name) {
        for (Thread th : all.keySet()) {
            if (name.equals(th.getName())) {
                return th;
            }
        }
        return null;
    }

    /** 顶部 6 帧的指纹（0 = 没有可比帧）。 */
    private static long frameHash(StackTraceElement[] st) {
        if (st == null || st.length == 0) {
            return 0L;
        }
        long h = 17L;
        int n = Math.min(6, st.length);
        for (int i = 0; i < n; i++) {
            h = h * 31L + st[i].toString().hashCode();
        }
        return h;
    }

    /** 【修243 c3】运行期卡死留证（全线程栈 + 卡住者）。 */
    static void dumpStallRuntime(java.util.Map<Thread, StackTraceElement[]> all, String who) {
        java.io.Writer w = null;
        try {
            java.io.File f = new java.io.File("/storage/emulated/0/FCL/terminalbane-threaddump-runtime.txt");
            StringBuilder sb = new StringBuilder();
            sb.append("# TerminalBane 运行期卡死留证（").append(who).append("）\n");
            sb.append("# 时间=").append(new java.util.Date()).append(" 线程数=").append(all.size()).append("\n");
            for (java.util.Map.Entry<Thread, StackTraceElement[]> en : all.entrySet()) {
                Thread th = en.getKey();
                sb.append("\n\"").append(th.getName()).append("\" state=").append(th.getState()).append("\n");
                StackTraceElement[] st = en.getValue();
                int n = st == null ? 0 : Math.min(12, st.length);
                for (int i = 0; i < n; i++) {
                    sb.append("    at ").append(st[i]).append("\n");
                }
            }
            w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(f), "UTF-8");
            w.write(sb.toString());
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        } finally {
            try {
                if (w != null) {
                    w.close();
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
        }
    }

    /** 【第32轮修233】把全线程栈写到文件（只在卡住时用；只读不写字节码）。 */
    private static void dumpStartupStall(long waitedMs) {
        // 【修257 拆弹】nodump 模式：跳过 threaddump 写盘（二分实验 —— 排除「getAllStackTraces+写盘」嫌疑）
        if (LastGasp.disarm("nodump")) {
            AgentLog.warn("[卡住自检] 未就绪 " + (waitedMs / 1000L) + "s — [修257 拆弹] nodump 跳过 threaddump 写盘");
            return;
        }
        java.io.Writer w = null;
        try {
            java.io.File f = new java.io.File("/storage/emulated/0/FCL/terminalbane-threaddump-startup.txt");
            java.util.Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            StringBuilder sb = new StringBuilder();
            sb.append("# TerminalBane 卡住自检（未就绪 ").append(waitedMs / 1000L).append("s）\n");
            sb.append("# 时间=").append(new java.util.Date()).append(" 线程数=").append(all.size()).append("\n");
            for (java.util.Map.Entry<Thread, StackTraceElement[]> en : all.entrySet()) {
                Thread th = en.getKey();
                sb.append("\n\"").append(th.getName()).append("\" #").append(th.getId())
                        .append(" ").append(th.getState()).append(" daemon=").append(th.isDaemon()).append("\n");
                StackTraceElement[] st = en.getValue();
                if (st != null) {
                    for (int i = 0; i < st.length; i++) {
                        sb.append("    at ").append(st[i]).append("\n");
                    }
                }
            }
            w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(f), "UTF-8");
            w.write(sb.toString());
            AgentLog.warn("[卡住自检] 未就绪 " + (waitedMs / 1000L) + "s ⇒ 已把全线程栈写入 "
                    + f.getAbsolutePath() + "（线程 " + all.size() + " 个）");
        } catch (Throwable t) {
            ErrWatch.report("startupStallDump", t);
        } finally {
            try {
                if (w != null) {
                    w.close();
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
        }
    }

    /** 【第32轮修213】已加载原生库（.so）审计线程（默认 30 秒一轮）。 */
    private static void startNativeAudit(final AgentConfig cfg) {
        startStartupStallWatchdog(cfg); // 【第32轮修233】卡住自检先挂上（只读不写字节）
        startRuntimeWatchdog(cfg); // 【第32轮修243 c3/e1/e4/e5】运行期看门狗（tick 卡死采样 + 封印补课 + 运行时痕迹扫描）
        try {
            try {
                if (cfg != null && cfg.nativeGuard) {
                    NativeGuard.scan(); // 【第32轮修219】可疑已加载 .so 审计（30 秒节流）
                    // 【第32轮修225b】断链落地：装“重建动作”的方法级规则，并 retransform 那些承载物类
                    try {
                        LifeSourceTargets.setReadyFlag(cfg.readyFlagFile); // 【第32轮修229】
                        java.util.List<String> dirty = LifeSourceTargets.installAllRules(cfg);
                        if (dirty != null && !dirty.isEmpty()) {
                            BaneTransformer.lifeSourceMethodCut += dirty.size();
                            retrofitClassesByNames(dirty);
                        }
                    } catch (Throwable t) {
                        ErrWatch.report("lifeSourceInstall", t);
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            if (cfg == null || !cfg.nativeAudit) {
                AgentLog.info("[原生库审计] 已关闭（nativeAudit=false）");
                return;
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    applyGameContextLoader(); // 【修419】TCCL 加固（修399 同族：本线程也会做反射/重转换）
                    try {
                        Thread.sleep(8000L);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                    while (true) {
                        try {
                            NativeAudit.scanAndReport(cfg);
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        try {
                            Thread.sleep(Math.max(3000L, cfg.nativeAuditIntervalMs));
                        } catch (Throwable ignored) {
                            break;
                        }
                    }
                }
            }, "terminalbane-native-audit");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /**
     * 【修386-W43/W38】coremod 注册表实名 + 封印生效复核（各 60 秒一轮）。
     *
     * <p><b>W43</b>：扫「谁在注册 ILaunchPluginService/ITransformationService/IClassTransformer」
     * ⇒ 实名台账（修304 只认 ASM 类形状，看不见走 coremod 服务注册的对手）。
     * <p><b>W38</b>：封印过的类，读回**运行期真实字节**与封印时哈希比对 ⇒ 抓「封印被撤销/被保护壳包住」。
     * <p><b>安全</b>：扫描纯读；复核用「只抓字节、返回 null」的捕获 transformer，且**等到 150 秒后**才开跑
     *（修61 教训：mod 加载期 retransform 原版/第三方类会让 Forge 构建事件表失败 ⇒ 必须等游戏起来）。
     */
    /** 【修406】世界是否已就绪（只按名字扫已加载类；不触发类加载）。 */
    static boolean worldReadyNow(java.lang.instrument.Instrumentation in) {
        try {
            if (in == null) {
                return false;
            }
            for (Class<?> c : in.getAllLoadedClasses()) {
                if (c == null) {
                    continue;
                }
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】
                    continue;
                }
                String n = c.getName();
                if ("net.minecraft.server.level.ServerLevel".equals(n)
                        || "net.minecraft.client.multiplayer.ClientLevel".equals(n)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        return false;
    }

    private static void startCoremodWatch() {
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    applyGameContextLoader(); // 【修419】TCCL 加固（修399 同族：本线程也会做反射/重转换）
                    try {
                        Thread.sleep(20000L);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                    long start = TrustedClock.monoMillis();
                    while (true) {
                        try {
                            CoremodRegistry.scan(INST);
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        try {
                            // 【修406】★封印复核再加“游戏已就绪”门控★：SealVerify 要 retransform，
                            //   如果此时还没进世界，Forge 的 eventbus 会在我们线程里解析事件类/父类
                            //   ⇒ 可能被缓存成“building event handler”失败（与修399/400 同一事故链）。
                            if (TrustedClock.monoMillis() - start >= 130000L && worldReadyNow(INST)) {
                                SealVerify.verify(INST, 3);
                            }
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        // 【修395 · 红队第十三轮】W45 字节自证 + W47 FFM 形态审计（纯读；每轮限量；90 秒后起跑）
                        try {
                            // 【车45AK · 修520】★加载期降载★：W45/W47/W55/W52 四套 sweep ＋ jar 指纹复核
                            //   默认【关】（45AJ 本局堆 97%＋设备仅剩 308MB ⇒ 这些纯观察型重活让路）。
                            //   需要时用 -Dtb.auditSweep=1 打开。
                            if (INST != null
                                    && "1".equals(System.getProperty("tb.auditSweep", "0"))
                                    && TrustedClock.monoMillis() - start >= 90000L) {
                                ByteSelfProof.sweep(INST, 12);
                                NativeFormAudit.sweep(INST, 20);
                                ByteSelfProof.sweepSelf(INST, 12);
                                // 【修397】W55 运行期定义/隐藏类形态 + W52 jar 指纹复核
                                HiddenClassAudit.sweep(INST, 20);
                                JarFingerprint.verify(new java.io.File(
                                        "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods"));
                            }
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        // 【车45CZ · 修574】渲染链注入点名（就绪后、≥120s 一次、每轮只抓 1 个宿主）
                        try {
                            RenderChainAudit.tick();
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        // 【车45DJ · 修581】FFM 形态审计（独立于 auditSweep；≥300s 一轮、每轮 20 个新类）
                        try {
                            NativeFormAudit.tick(INST);
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        // 【车45DO · 修585】BootHeal：重启后自愈（就绪门后 run-once；FAST/STORM 检出才动手）
                        try {
                            BootHeal.tick(INST, CFG);
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        try {
                            // 【修439 · 收敛线程】60s → 180s：本循环每轮要跑一串全类扫描
                            //   （coremod 实名 + 封印复核 + W45/W47/W55/W52 四套 sweep + jar 指纹）
                            Thread.sleep(180000L);
                        } catch (Throwable ignored) {
                            break;
                        }
                    }
                }
            }, "terminalbane-coremod-watch");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[修386-W43/W38] coremod/服务注册表实名 + 封印生效复核已启动（每 60 秒；复核从 150 秒后开始）");
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    private static void startStatsWriter() {
        try {
            applyGameContextLoader(); // 【第31轮修73】
        final String path = "/storage/emulated/0/FCL/terminalbane-agent-stats.txt";
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            StringBuilder sb = new StringBuilder();
                            sb.append("# TerminalBane agent 统计 ")
                                    .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date())).append('\n');
                            sb.append("baselineClasses=").append(BaneTransformer.cachedBaselineCount()).append('\n');
                            sb.append("restoredClasses=").append(BaneTransformer.restoredClasses).append('\n');
                            // 【第32轮修112】漂移上报：最近被还原的类名（逗号分隔，最多 40；供 mod 界面 / 体检）
                            try {
                                synchronized (BaneTransformer.RESTORED_NAMES) {
                                    if (!BaneTransformer.RESTORED_NAMES.isEmpty()) {
                                        sb.append("restoredRecent=")
                                                .append(String.join("|", BaneTransformer.RESTORED_NAMES))
                                                .append('\n');
                                    }
                                }
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            sb.append("patchedClasses=").append(BaneTransformer.patchedClasses).append('\n');
                            // 【第32轮修174】遥测：反侦察计数 / 自我基线还原次数
                            // 【修427】保活台账：顶回/失败/未定/线程丢失/锚心跳
                            sb.append("keepAlive=").append(KeepAlive.summaryLine()).append('\n');
                            // 【修428】管道夺权 + transformer 名单计数
                            sb.append("launchPipe=").append(LaunchPipeGuard.summary()).append('\n');
                            sb.append("transformers=").append(InjectAttribution.transformerLine()).append('\n');
                            sb.append("probeCount=").append(BaneTransformer.probeCount).append('\n');
                            sb.append("selfBaselineFixes=").append(BaneTransformer.selfBaselineFixes).append('\n');
                            // 第31轮修62：补课状态（有没有在跑 / 卡在哪）——便于远程排查
                            sb.append("retrofit=").append(BaneTransformer.retrofitted)
                                    .append(" 类被改写=").append(BaneTransformer.retrofitPatched).append('\n');
                            sb.append("retrofitReady=").append(BaneTransformer.retrofitReady).append('\n');
                            sb.append("retrofitLast=").append(BaneTransformer.retrofitLast).append('\n');
                            sb.append("nativeAudit=").append(NativeAudit.summaryLine()).append('\n'); // 【第32轮修213】
                            // 【修387/W43/W38/W41】本轮窗口成绩单（时间源 / coremod 注册表 / 封印复核 / 注入归因）
                            try {
                                TrustedClock.tick();
                                sb.append("trustedClock=").append(TrustedClock.summaryLine()).append('\n');
                                sb.append("coremodRegistry=").append(CoremodRegistry.summaryLine()).append('\n');
                                sb.append("sealVerify=").append(SealVerify.summaryLine()).append('\n');
                                sb.append("injectAttribution=").append(InjectAttribution.summaryLine()).append('\n');
                                // 【修395】W45/W47 成绩单
                                sb.append("byteSelfProof=").append(ByteSelfProof.summaryLine()).append('\n');
                                sb.append("renderChain=").append(RenderChainAudit.summaryLine()).append('\n'); // 【车45CZ · 修574】
                                sb.append("suspects=").append(Suspects.line()).append('\n'); // 【车45DK · 修582】
                                sb.append("ffmDowngrade=").append(FfmDowngrade.line()).append('\n'); // 【车45EA · 修592】
                                sb.append("ffmForm=").append(NativeFormAudit.summaryLine()).append('\n');
                                // 【修396】W45 自身自证 + 我方改写台账
                                sb.append("selfProof=").append(ByteSelfProof.summarySelfLine()).append('\n');
                                sb.append("selfLedger=").append(SelfLedger.summaryLine()).append('\n');
                                // 【修397】W52/W55 成绩单
                                sb.append("jarFingerprint=").append(JarFingerprint.summaryLine()).append('\n');
                                sb.append("runtimeDefine=").append(HiddenClassAudit.summaryLine()).append('\n');
                                // 【修399】降噪成绩单
                                sb.append("noiseFolded=").append(AgentLog.foldedLines()).append(" ｜ ").append(RulesDigest.sealNoiseLine()).append('\n');
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            sb.append("injectSweep=").append(InjectSweep.summaryLine()).append('\n'); // 【修274】注入巡检/自愈
                            sb.append("auditL1=") // 【第32轮修215】L1 四缝
                                    .append("伪装=").append(BaneTransformer.disguisedCount)
                                    .append("｜引导域不信任=").append(BootstrapDistrust.size())
                                    .append("｜动态定义=").append(BaneTransformer.dynAuditCount)
                                    .append("｜Mixin形态=").append(BaneTransformer.mixinShapeCount)
                                    .append("｜保活源=").append(LifeSourceTargets.size()) // 【第32轮修216】
                                    .append("｜探测痕迹=").append(BaneTransformer.probeClasses217) // 【第32轮修217】
                                    .append("｜原生层=").append(NativeGuard.summaryLine()) // 【第32轮修219】
                                    .append("｜@Overwrite封堵=").append(OverwriteSeal.size()) // 【第32轮修220】
                                    .append("｜状态目录=").append(StateDir.summaryLine()) // 【第32轮修223】
                                    .append("｜诊断失败=").append(ErrWatch.summaryLine()) // 【第32轮修223】
                                    .append('\n');
                            // 第31轮修63：主动反注入（每 30 秒校准）到底跑没跑
                            sb.append("watch=").append(BaneTransformer.watchRounds).append(" 轮，")
                                    .append("成功=").append(BaneTransformer.watchOk).append("，失败=")
                                    .append(BaneTransformer.watchFail).append('\n');
                            sb.append("watchLast=").append(BaneTransformer.watchLast).append('\n');
                            sb.append("tech=").append(BaneTransformer.techSummary()).append('\n');
                            // 第31轮修12（D 组 14）：危险技术排行（来源类#技术#次数），最多 20 条
                            try {
                                for (String danger : BaneTransformer.dangerSummary(20)) {
                                    sb.append("danger=").append(danger).append('\n');
                                }
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            java.io.FileWriter w = new java.io.FileWriter(path, false);
                            w.write(sb.toString());
                            w.close();
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        try {
                            Thread.sleep(60000L);
                        } catch (Throwable ignored) {
                            break;
                        }
                    }
                }
            }, "terminalbane-stats");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
    }

    /** 审计启动参数：javaagent 清单等（第27轮）。 */
    private static String buildAudit() {
        try {
            java.util.List<String> args = java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments();
            int agents = 0;
            StringBuilder sb = new StringBuilder();
            for (String a : args) {
                if (a != null && a.startsWith("-javaagent:")) {
                    agents++;
                    String shortName = a.substring("-javaagent:".length());
                    int q = shortName.indexOf('=');
                    if (q > 0) {
                        shortName = shortName.substring(0, q);
                    }
                    int slash = shortName.lastIndexOf('/');
                    if (slash >= 0) {
                        shortName = shortName.substring(slash + 1);
                    }
                    if (sb.length() < 150) {
                        sb.append(sb.length() > 0 ? ", " : "").append(shortName);
                    }
                }
            }
            return "javaagent×" + agents + (sb.length() > 0 ? "｜" + sb : "");
        } catch (Throwable t) {
            return "审计失败: " + t;
        }
    }
}