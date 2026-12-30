package com.terminalbane.agent;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 【第32轮修216】**保活源定向加固**（agent 侧，读 mod 的定位结果）。
 * <p>
 * mod 侧 {@code LifeSourceTrace} 会把"反复把目标重建回来的承载物"（物品 tick / capability /
 * 方块实体 / 调度器 …）写进 {@value #FILE}；本类读它，并在 transform 时把**这些类整体按第三方处理**
 * （走重型守卫：类定义封锁 / 线程池守卫 / 文件护卫 / 调用点哑火…）—— 相当于"**从下游杀实体"
 * 升级为"**从上游掐保活源**"。
 * <p>
 * 读取策略：懒加载 + 15 秒缓存（mod 边跑边写，能持续吃进来）；解析失败只忽略。
 */
public final class LifeSourceTargets {

    private LifeSourceTargets() {
    }

    /** 【第32轮修223】文件名（目录由 {@link StateDir} 决定：与 mod 侧镜像类算出同一个私有目录）。 */
    public static final String FILE_NAME = "terminalbane-lifesources.txt";

    /** 【第32轮修223】实际路径。 */
    public static String path() {
        return StateDir.file(FILE_NAME).getAbsolutePath();
    }

    private static final long CACHE_MS = 15_000L;

    private static volatile Set<String> CARRIERS =
            Collections.unmodifiableSet(new HashSet<String>());
    /** 【第32轮修225】"类#方法" 级目标（mod 侧定位到的“重建动作”）；用于方法级断链。 */
    private static volatile Set<String> CARRIER_METHODS =
            Collections.unmodifiableSet(new HashSet<String>());
    /** 已安装过规则的方法（去重）。 */
    private static final Set<String> RULES_INSTALLED = new HashSet<String>();
    /**
     * 【修1101】本会话经**可信通道**（{@link #submitTrusted}，OursOnly 直呼者校验）登记的条目。
     *
     * <p>为什么单独存：12-03 22:19 局 `terminalbane-lifesources.txt` 签名校验不过（旧档/写盘时桥未就绪），
     * 文件侧条目全部"只审计不装载"；而 mod 明明已经通过可信通道把
     * {@code 外部模组的过程类} 登记进来了。
     * 但 {@link #reload()} 每 15 秒用**文件结果整体覆盖** CARRIERS ⇒ 内存登记被冲掉，
     * 断链规则本局从未生效 ⇒ EpicGodEntity 每 28 秒重新灌满黑名单，用户体感"清不掉"。
     * 现在内存登记独立保存，reload 时与文件结果取并集。
     */
    private static final Set<String> MEM_CARRIERS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Set<String> MEM_METHODS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile long loadedAt = 0L;

    /** 【第32轮修229】“游戏就绪”标记文件（mod 侧会写成 world=0/1；agent 可按配置覆盖）。 */
    public static volatile String READY_FLAG = "/storage/emulated/0/FCL/tb_game_ready";
    private static volatile long readyAt = 0L;
    private static volatile boolean readyOk = false;

    /** 【第32轮修229】由 TBAgent 传入配置里的就绪标记路径。 */
    public static void setReadyFlag(String p) {
        try {
            if (p != null && p.length() > 0) {
                READY_FLAG = p;
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【第32轮修229】**启动期绝不动类**：只有“世界已就绪（world=1）”才允许装载名单 / 装断链规则 /
     * retrofit 承载物类。
     * <p>根因：修228 让旧档也能读取后，一份含 `mio.Wrapper#main`（启动器主方法）的脏名单在**启动期**
     * 被装载并触发 retransform ⇒ ModLauncher 初始化 NPE（`launchPlugins == null`）⇒ 闪退。
     * 这也是修61 既定的时序原则（只在就绪后补课/校准）。
     */
    public static boolean gameReady() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - readyAt < 2000L) {
                return readyOk;
            }
            readyAt = now;
            // 【修1105】判据统一：原来这里自己读 READY_FLAG 文件且**只看 world=1 字符串** ——
            //   与 TBAgent.readReadyFlag 的口径不一致：
            //   ① 不走内存通道（修449：文件 HMAC 失配时全卡到 ~179s，gameReady 这条旁路还是慢门）；
            //   ② 没有"必须本次会话写的"mtime 校验（修68：上一局留下的 world=1 文件会把门骗开
            //      —— 重启后客户端首 tick 前（写 world=0 之前）有一个闪窗，启动期动类就可能重现
            //      修229 的 ModLauncher NPE 闪退）。
            //   现在直接复用 TBAgent.readReadyFlag()（内存 → mtime → HMAC 全口径）。
            boolean r = false;
            String flag = TBAgent.readReadyFlag();
            if (flag != null && flag.contains("world=1")) {
                r = true;
            }
            readyOk = r;
            return r;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【第32轮修229】引导/加载器/库包（点号前缀）——永不当第三方处理。 */
    private static final String[] OWNER_BAN = {
            "cpw.mods.", "net.minecraftforge.", "org.spongepowered.", "net.minecraft.", "com.mojang.",
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "org.lwjgl.", "org.apache.", "com.google.",
            "io.netty.", "kotlin.", "it.unimi.", "com.tungsten", "org.jackhuang", "mio."
    };

    /** 【第32轮修229】该点号类名是否允许当“承载物/断链目标”。 */
    private static boolean allowedOwner(String dotted) {
        try {
            if (dotted == null || dotted.isEmpty()) {
                return false;
            }
            for (int i = 0; i < OWNER_BAN.length; i++) {
                if (dotted.startsWith(OWNER_BAN[i])) {
                    return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 该类是否被 mod 标记为"保活源（承载物）"。 */
    public static boolean isCarrier(String slashName) {
        try {
            if (slashName == null || slashName.isEmpty()) {
                return false;
            }
            ensure();
            Set<String> s = CARRIERS;
            return !s.isEmpty() && s.contains(slashName);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【第32轮修225】**安装方法级断链规则**：把 mod 定位到的“重建动作”（{@code 类#方法}）
     * 按调用点哑火 —— 这是“断它复活链路”的正拳：它的私有表 add / tick / 召唤 / 防御 lambda
     * 一旦哑火，它就再也拼不回自己。
     * <p>安全阀：①只作用于**第三方类**（规则带 {@code @third}）②跳过构造器 {@code <init>/<clinit>}
     * ③总量上限 {@value #MAX_RULES} ④同一方法只装一次。
     *
     * @return 本次新装的规则数
     */
    public static int installRules(AgentConfig cfg, String ownerSlash) {
        try {
            if (cfg == null || !cfg.lifeSourceMethodCut || ownerSlash == null || ownerSlash.isEmpty()) {
                return 0;
            }
            // 【第32轮修229】同类包过滤（纵深防御：即使名单有脏条目也装不上）
            if (!allowedOwner(ownerSlash.replace('/', '.'))) {
                return 0;
            }
            Set<String> ms = CARRIER_METHODS;
            if (ms.isEmpty()) {
                return 0;
            }
            int added = 0;
            for (String entry : ms) {
                if (added >= MAX_RULES) {
                    break;
                }
                int h = entry.indexOf('#');
                if (h <= 0) {
                    continue;
                }
                String owner = entry.substring(0, h);
                String method = entry.substring(h + 1);
                if (!owner.equals(ownerSlash) || method.isEmpty()) {
                    continue;
                }
                if ("<init>".equals(method) || "<clinit>".equals(method)) {
                    continue;
                }
                String key = owner + "|" + method;
                synchronized (RULES_INSTALLED) {
                    if (RULES_INSTALLED.contains(key)) {
                        continue;
                    }
                    // 【20261222】用 `*` 类过滤而不是 `@third`：对手把“每 tick 调 cwDefence”的 handler 注入进了
                    //   原版类（LivingEntity 等），只改第三方类会让这条调用点漏网。规则仍只哑火**被现场取证的
                    //   第三方方法**（上面 allowedOwner 已保证 owner 非框架类），原版自己不会调用它。
                    String rule = "*#" + owner + "|" + method + "|*=NEUTER";
                    // 【20261227】自动安装的断链规则（parseAuto ⇒ 不进入 Mixin 注入方法体内部）
                    CallFix fx = CallFix.parseAuto(rule);
                    if (fx == null || !fx.usable()) {
                        continue;
                    }
                    RULES_INSTALLED.add(key);
                    cfg.callFixes.add(fx);
                    // 【20261222 · 方法体级哑火（callee 侧）】调用点哑火只拦“别人调它”，拦不住方法体
                    //   自己在 78ms 线程 / tick / 假总线里被直接调用。把 owner#method 加进 sealTargets，
                    //   owner 类 transform/retransform 时由 NameMatch.isNamedMethod → sealMethod 把方法体
                    //   封成默认返回（cwDefence 这类引用返回由 isNamedTargetMethod 精确放行）。
                    // 【审查修正】用**斜杠形式** owner#method（与 BanePipeline 的 className 同形）；
                    //   NameMatch 内部会 norm，点号/斜杠都能匹配。若写点号，旧版 sealWanted273 的
                    //   原始 contains 不命中 ⇒ callFixOnlyView 会丢掉 sealTargets ⇒ 方法体哑火静默失效。
                    String methodTarget = owner + "#" + method;
                    if (!cfg.sealTargets.contains(methodTarget)) {
                        cfg.sealTargets.add(methodTarget);
                    }
                }
                added++;
                AgentLog.info("[断链] 方法级哑火（调用点+方法体）：" + owner + "#" + method
                        + "（mod 侧现场取证：它在重建在案目标）");
            }
            return added;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * 【第32轮修225b】**一次性装完所有断链规则**（不必等类被 transform）：
     * 返回“本次新装了规则、因此需要 retransform 的 owner 类”（斜杠形式）——
     * 因为规则只对“之后被 transform 的类”生效，而这些承载物类早就加载完了。
     */
    public static java.util.List<String> installAllRules(AgentConfig cfg) {
        java.util.List<String> dirty = new java.util.ArrayList<String>();
        try {
            if (cfg == null || !cfg.lifeSourceTargets || !cfg.lifeSourceMethodCut) {
                return dirty;
            }
            // 【第32轮修229】未就绪不装（启动期不 retrofit）
            if (!gameReady()) {
                return dirty;
            }
            Set<String> ms = CARRIER_METHODS;
            if (ms.isEmpty()) {
                return dirty;
            }
            for (String entry : ms) {
                int h = entry.indexOf('#');
                if (h <= 0) {
                    continue;
                }
                String owner = entry.substring(0, h);
                int n = installRules(cfg, owner);
                if (n > 0 && !dirty.contains(owner)) {
                    dirty.add(owner);
                }
            }
        } catch (Throwable ignored) {
        }
        return dirty;
    }

    /** 【第32轮修225】方法级规则上限。 */
    private static final int MAX_RULES = 32;

    /** 当前已知承载物数量（统计用）。 */
    public static int size() {
        try {
            ensure();
            return CARRIERS.size();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 【第32轮修240 g1】内存可信通道：mod 侧当场登记保活源条目（不经文件；调用者经 OursOnly 全栈校验）。 */
    public static void submitTrusted(String line) {
        try {
            // 【修1083】同 TBKey.macHex：全栈扫描会被"对手帧在栈深处"误伤（mod 在对手触发的事件链
            //   里做 save/note 是常态）⇒ 改直呼者判据 —— 反射调用紧邻帧=TbMac（我方）放行，
            //   对手直调紧邻帧=对手类照拒。
            OursOnly.requireDirectCaller("LifeSourceTargets.submitTrusted",
                    "com.terminalbane.agent.", "com.terminalbane.core.",
                    "com.terminalbane.client.", "com.terminalbane.net.");
            if (line == null) {
                return;
            }
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) {
                return;
            }
            int c1 = s.indexOf('#');
            String ownerDot = (c1 > 0 ? s.substring(0, c1) : s).trim();
            String method = null;
            if (c1 > 0) {
                int c2 = s.indexOf('#', c1 + 1);
                method = (c2 > c1 ? s.substring(c1 + 1, c2) : s.substring(c1 + 1)).trim();
            }
            if (ownerDot.isEmpty() || !allowedOwner(ownerDot)) {
                return;
            }
            synchronized (LifeSourceTargets.class) {
                // 【修1101】可信通道登记先进内存账，reload 时不再被文件结果覆盖
                MEM_CARRIERS.add(ownerDot.replace('.', '/'));
                if (method != null && !method.isEmpty()
                        && !"<init>".equals(method) && !"<clinit>".equals(method)) {
                    MEM_METHODS.add(s.replace('.', '/'));
                }
                java.util.Set<String> cls = new java.util.HashSet<String>(CARRIERS);
                cls.add(ownerDot.replace('.', '/'));
                CARRIERS = Collections.unmodifiableSet(cls);
                if (method != null && !method.isEmpty()
                        && !"<init>".equals(method) && !"<clinit>".equals(method)) {
                    java.util.Set<String> ms = new java.util.HashSet<String>(CARRIER_METHODS);
                    ms.add(s.replace('.', '/'));
                    CARRIER_METHODS = Collections.unmodifiableSet(ms);
                }
            }
            AgentLog.info("[修240 g1] 可信通道登记保活源：" + s);
            // 【修1140】★登记即装、装完即 retransform★
            //   12-12 局实证：12:57:00 这条登记打出来了，但断链规则**整局没装**
            //   —— installAllRules 只在启动期（startNativeAudit）跑一次，那时 mod 还没定位到任何承载物；
            //   文件通道又卡在 HMAC（`签名缺失/校验失败 ⇒ 只审计不装载`）⇒ 源找到了、名字送到了、规则没生效。
            //   现在：可信通道进来的条目当场排进待装队列，由独立线程装规则 + retransform 该类。
            scheduleInstall(ownerDot.replace('.', '/'));
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 【20261222 · P0-1c】核心字段写入者静态扫描

    /** 正在扫描的请求去重键（rootDotted|fieldSpecsCsv）；线程处理完即移除（同一请求可再次扫描）。 */
    private static final Set<String> FIELD_SCAN_PENDING = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 【20261222 · P0-1c】**核心字段写入者静态扫描**（mod 侧经 {@code TbMac} 反射调用；异步、不阻塞调用线程）。
     *
     * <p>为什么：对手把“每 tick 换事件总线 / 重建实体存储 / 塞 tick 表 / 注入渲染器表”写成第三方方法
     * 对框架核心字段的写入（MinecraftForge.EVENT_BUS、ClientLevel#f_171631_ …），靠方法名启发式
     * 猜不到（cwDefence 就是例子）。这里让 agent 枚举 rootDotted 下已加载第三方类的**原始字节**，
     * 静态找出对其做 PUTFIELD/PUTSTATIC 的方法，交回既有断源链（调用点 + 方法体哑火）。
     *
     * <p>鉴权：与 {@link #submitTrusted} 同款直呼者判据（{@code OursOnly.bridgeEntry} 已登记本入口）。
     * 去重：同一 {@code root|fieldSpecs} 同时只允许一个扫描线程（处理完移除）。
     */
    public static void scanFieldWriters(String rootDotted, String fieldSpecsCsv) {
        try {
            OursOnly.requireDirectCaller("LifeSourceTargets.scanFieldWriters",
                    "com.terminalbane.agent.", "com.terminalbane.core.",
                    "com.terminalbane.client.", "com.terminalbane.net.");
            if (rootDotted == null || fieldSpecsCsv == null) {
                return;
            }
            final String root = rootDotted.trim();
            final String specs = fieldSpecsCsv.trim();
            if (root.isEmpty() || specs.isEmpty()) {
                return;
            }
            final String key = root + "|" + specs;
            if (!FIELD_SCAN_PENDING.add(key)) {
                return;   // 同一请求正在扫描中（处理完会移除）
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        TBAgent.scanAndInstallFieldWriters(root, specs);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:LifeSource");
                    } finally {
                        FIELD_SCAN_PENDING.remove(key);
                    }
                }
            }, "terminalbane-fieldscan");
            t.setDaemon(true);
            try {
                t.start();
            } catch (Throwable ts) {
                FIELD_SCAN_PENDING.remove(key);
                AgentLog.count("silent:LifeSource");
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:LifeSource");
        }
    }

    /**
     * 【20261223 · 修复热重载丢规则】把本会话已安装的方法级断链规则重新写回新的 AgentConfig 实例。
     * <p>背景：00:41:39 实测热重载后 `sealTargets 4→0 / callFixes 100→93`，RULES_INSTALLED 仍记着已装 ⇒
     * 不再重装，cwDefence/post 的调用点+方法体哑火全部失效，总线每秒被换回 2~7 次。热重载后必须调用本方法。
     */
    public static int reapplyTo(AgentConfig cfg) {
        try {
            if (cfg == null || !cfg.lifeSourceMethodCut) {
                return 0;
            }
            java.util.List<String> keys;
            synchronized (RULES_INSTALLED) {
                keys = new java.util.ArrayList<String>(RULES_INSTALLED);
            }
            int n = 0;
            for (String key : keys) {
                if (key == null) {
                    continue;
                }
                int p = key.indexOf('|');
                if (p <= 0 || p >= key.length() - 1) {
                    continue;
                }
                String owner = key.substring(0, p);
                String method = key.substring(p + 1);
                if (owner.isEmpty() || method.isEmpty()) {
                    continue;
                }
                try {
                    String rule = "*#" + owner + "|" + method + "|*=NEUTER";
                    // 【20261227】自动安装的断链规则（parseAuto ⇒ 不进入 Mixin 注入方法体内部）
                    CallFix fx = CallFix.parseAuto(rule);
                    if (fx != null && fx.usable()) {
                        cfg.callFixes.add(fx);
                        n++;
                    }
                    String mt = owner + "#" + method;
                    if (!cfg.sealTargets.contains(mt)) {
                        cfg.sealTargets.add(mt);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (n > 0) {
                AgentLog.info("[断链] 热重载后恢复方法级规则 " + n + " 条（调用点+sealTargets；防配置重载把断链规则清空）");
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ 【修1140】即时断链

    /** 待装规则的 owner 类（斜杠形式）。 */
    private static final Set<String> PENDING_INSTALL = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile Thread INSTALL_WORKER;
    /** 同一 owner 的安装尝试次数上限（防止"装了但类已不在"这种死循环）。 */
    private static final java.util.Map<String, Integer> INSTALL_TRIES =
            new java.util.concurrent.ConcurrentHashMap<String, Integer>();

    /** 把 owner 排进"立刻装规则"队列（不阻塞调用方：submitTrusted 常在渲染/服务端线程上）。 */
    static void scheduleInstall(String ownerSlash) {
        try {
            if (ownerSlash == null || ownerSlash.isEmpty()) {
                return;
            }
            PENDING_INSTALL.add(ownerSlash);
            ensureWorker();
        } catch (Throwable ignored) {
        }
    }

    private static void ensureWorker() {
        if (INSTALL_WORKER != null) {
            return;
        }
        synchronized (LifeSourceTargets.class) {
            if (INSTALL_WORKER != null) {
                return;
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        ClassLoader gl = LoadedIndex.GAME_LOADER;
                        if (gl != null) {
                            Thread.currentThread().setContextClassLoader(gl);
                        }
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:LifeSource");
                    }
                    long lastSweep = 0L;
                    while (true) {
                        try {
                            Thread.sleep(1000L);
                        } catch (Throwable ignored) {
                            break;
                        }
                        try {
                            drainInstall();
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:LifeSource");
                        }
                        // 兜底：文件通道装进来的条目（每 20 秒扫一次，覆盖"启动期没就绪、之后才有名单"）
                        try {
                            long now = TrustedClock.monoMillis();
                            if (now - lastSweep >= 20_000L) {
                                lastSweep = now;
                                AgentConfig cfg = TBAgent.cfg();
                                if (cfg != null && cfg.lifeSourceTargets && cfg.lifeSourceMethodCut) {
                                    java.util.List<String> dirty = installAllRules(cfg);
                                    if (dirty != null && !dirty.isEmpty()) {
                                        for (String d : dirty) {
                                            PENDING_INSTALL.add(d);
                                        }
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:LifeSource");
                        }
                    }
                }
            }, "terminalbane-lifesource-cut");
            t.setDaemon(true);
            INSTALL_WORKER = t;
            t.start();
            AgentLog.info("[修1140] 断链安装线程已启动（可信通道登记即装 + 每 20s 补扫）");
        }
    }

    /** 装队列里的 owner：装规则 → retransform → 打回执。 */
    private static void drainInstall() {
        if (PENDING_INSTALL.isEmpty()) {
            return;
        }
        AgentConfig cfg = TBAgent.cfg();
        if (cfg == null) {
            return;
        }
        java.util.List<String> owners = new java.util.ArrayList<String>(PENDING_INSTALL);
        for (String owner : owners) {
            long t0 = System.nanoTime();   // 【P0-3】单 owner 耗时（装规则 + 重转 owner + 同包调用点补课）
            try {
                Integer tries = INSTALL_TRIES.get(owner);
                int n = tries == null ? 0 : tries.intValue();
                if (n >= 3) {
                    PENDING_INSTALL.remove(owner);
                    continue;
                }
                INSTALL_TRIES.put(owner, Integer.valueOf(n + 1));
                int added = installRules(cfg, owner);
                if (added <= 0) {
                    // 规则已装过（去重）⇒ 仍要 retransform 一次，让已加载的类吃到规则
                    if (n >= 1) {
                        PENDING_INSTALL.remove(owner);
                    }
                    continue;
                }
                BaneTransformer.lifeSourceMethodCut += added;
                java.util.List<String> one = new java.util.ArrayList<String>();
                one.add(owner);
                int ok = 0;
                try {
                    ok = TBAgent.retrofitClassesByNames(one);
                } catch (Throwable t) {
                    AgentLog.warn("[修1140 断链回执] retransform 失败：" + owner.replace('/', '.')
                            + "（" + t.getClass().getSimpleName() + "）");
                }
                // 【20261222】只重转 owner 自身不够：78ms 线程/实体 tick/假总线等兄弟类早已加载，
                // 它们里面对被哑火方法的调用点也要一起补课，否则规则装了也不生效。
                int sib = 0;
                try {
                    sib = TBAgent.retrofitMethodCutCallers(one);
                } catch (Throwable ignored) {
                }
                long costMs = (System.nanoTime() - t0) / 1000000L;
                AgentLog.info("[修1140 断链回执] 已装 " + added + " 条方法级哑火规则并 retransform："
                        + owner.replace('/', '.') + "（成功 " + ok + " 个类；同包调用点补课 " + sib
                        + " 个类；耗时 " + costMs + "ms）");
                PENDING_INSTALL.remove(owner);
            } catch (Throwable t) {
                AgentLog.count("silent:LifeSource");
            }
        }
    }

    /** 【第32轮修240 g1】清掉上一局旧档（premain 调用）：消掉修228"旧档必然不匹配 ⇒ 低信任仍读"的病根。 */
    public static void clearStaleFile() {
        try {
            File f = StateDir.file(FILE_NAME);
            if (f != null && f.isFile() && f.delete()) {
                AgentLog.info("已清掉上一局的保活源名单（等 mod 本次会话重新写（带本会话 mac））");
            }
        } catch (Throwable ignored) {
        }
    }

    private static void ensure() {
        // 【第32轮修229】未就绪（还没进世界）一律不装载：避免启动期就用脏名单去动类
        if (!gameReady()) {
            return;
        }
        long now = TrustedClock.monoMillis();
        if (now - loadedAt < CACHE_MS) {
            return;
        }
        synchronized (LifeSourceTargets.class) {
            if (now - loadedAt < CACHE_MS) {
                return;
            }
            loadedAt = now;
            try {
                File f = StateDir.file(FILE_NAME);
                if (!f.isFile()) {
                    File lf = StateDir.legacy(FILE_NAME); // 【第32轮修223】旧位置（公开目录）仅迁移读取
                    if (lf != null) {
                        f = lf;
                    }
                }
                if (!f.isFile()) {
                    return;
                }
                List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
                // 【第32轮修240 g1】会话签名核验（fail-secure）：首行 # mac=<HMAC(正文)> ——
                // 伪造/投毒的名单签不出 mac ⇒ 只审计不装载（断链规则 = "借我方之手哑火无辜方法"的反噬通道，必须签得上才装）。
                boolean fileTrusted240 = false;
                try {
                    StringBuilder body240 = new StringBuilder();
                    String mac240 = null;
                    for (int i = 0; i < lines.size(); i++) {
                        String ln = lines.get(i);
                        if (ln == null) {
                            continue;
                        }
                        if (i == 0 && ln.startsWith("# mac=")) {
                            mac240 = ln.substring(7).trim();
                            continue;
                        }
                        body240.append(ln).append('\n');
                    }
                    if (mac240 != null && mac240.length() > 0) {
                        fileTrusted240 = mac240.equalsIgnoreCase(TBKey.macHex(body240.toString()));
                    }
                } catch (Throwable ignored) {
                }
                if (!fileTrusted240) {
                    AgentLog.warn("[修240 g1] 保活源名单签名缺失/校验失败 ⇒ 只审计不装载断链规则（fail-secure）：" + path());
                }
                // 【第32轮修222】防“直接覆写文件”投毒：mod 会把一个 nonce 写进系统属性 + 文件首行，
                // 两边不一致 ⇒ 整个名单作废（抬高投毒成本；属性为空则放行=向后兼容）。
                String nonce = null;
                try {
                    nonce = System.getProperty("tb.fileNonce");
                } catch (Throwable ignored) {
                }
                if (nonce != null && nonce.length() > 0) {
                    boolean ok = false;
                    for (int k = 0; k < lines.size() && k < 3; k++) {
                        if (lines.get(k) != null && lines.get(k).contains(nonce)) {
                            ok = true;
                            break;
                        }
                    }
                    if (!ok) {
                        // 【第32轮修228】不再整份作废：实测“上一局的旧档 + 本局新 nonce”必然不匹配，
                        // 整份作废会让**断链名单从未生效**（修225 就被这个坑吃掉）。
                        // 改为：记一条警告 + **仍然读取**；安全性由下游保证——
                        // ①文件已在 app 私有目录（外部 app 改不到）②方法级断链规则只作用于**第三方类**，
                        //   且 BaneTransformer 会用 ProtectionDomain 现场验来源（修222）⇒ 投毒原版类无效。
                        AgentLog.info("[定向加固] 保活源名单 nonce 不匹配（多为上一局旧档）⇒ 仍读取，但标记低信任："
                                + path());
                    }
                }
                Set<String> out = new HashSet<String>();
                // 【第32轮修243 d4】挤兑防护：按包前缀限量（≤8 条/前缀）⇒ 单一垃圾源刷不满 128 条把真目标挤掉
                java.util.Map<String, Integer> perPkg243 = new java.util.HashMap<String, Integer>();
                Set<String> methods = new HashSet<String>(); // 【第32轮修225】
                for (int i = 0; i < lines.size(); i++) {
                    String raw = lines.get(i);
                    if (raw == null) {
                        continue;
                    }
                    String line = raw.trim();
                    if (line.isEmpty() || line.startsWith("#")) {
                        continue;
                    }
                    // 【第32轮修225】行格式：<类名>#<方法>  [# 注释]
                    //   第一个 # 是“类#方法”分隔，第二个 # 起是注释 ⇒ 取前两段
                    String ownerDot;
                    String method = null;
                    int c1 = line.indexOf('#');
                    if (c1 > 0) {
                        ownerDot = line.substring(0, c1).trim();
                        int c2 = line.indexOf('#', c1 + 1);
                        method = (c2 > c1 ? line.substring(c1 + 1, c2) : line.substring(c1 + 1)).trim();
                    } else {
                        ownerDot = line;
                    }
                    if (ownerDot.isEmpty()) {
                        continue;
                    }
                    // 【第32轮修229】逐条过滤：引导/加载器/库包一律拒绝
                    //（历史脏条目如 mio.Wrapper#main 就在这里被挡掉；过滤后才计数，日志才诚实）
                    if (!allowedOwner(ownerDot)) {
                        AgentLog.info("[定向加固] 拒绝条目（引导/加载器/库包）：" + ownerDot);
                        continue;
                    }
                    if (method != null && !method.isEmpty()) {
                        // 【第32轮修240 g1】断链规则只从**签得上的名单**装载；未过签 ⇒ 纯审计留痕（防投毒反噬）
                        if (fileTrusted240) {
                            methods.add(line.replace('.', '/')); // 类#方法（斜杠形式）
                        } else {
                            AgentLog.info("[修240 g1] 断链条目未装载（名单未过签，审计留痕）：" + ownerDot + "#" + method);
                        }
                    }
                    // 【第32轮修243 d4】挤兑防护：同包前缀（前两段）限量 8 条；超出的丢弃并计账（防单源刷量挤掉真目标）
                    String root243;
                    int d1 = ownerDot.indexOf('.');
                    int d2 = d1 > 0 ? ownerDot.indexOf('.', d1 + 1) : -1;
                    root243 = d2 > 0 ? ownerDot.substring(0, d2) : ownerDot;
                    Integer cnt243 = perPkg243.get(root243);
                    if (cnt243 != null && cnt243.intValue() >= 8) {
                        AgentLog.detail("crowd243", "[修243 d4] 名单挤兑防护：丢弃超额条目 " + ownerDot + "（" + root243 + " 已满 8 条）");
                        continue;
                    }
                    perPkg243.put(root243, cnt243 == null ? 1 : cnt243 + 1);
                    out.add(ownerDot.replace('.', '/'));
                    if (out.size() >= 128) {
                        break;
                    }
                }
                // 【修1101】并上本会话可信通道登记的条目：
                //   文件签名不过（旧档 / 写盘时桥未就绪）不代表内存登记的条目不可信 ——
                //   submitTrusted 有 OursOnly 直呼者校验，伪造者进不来。
                if (!MEM_CARRIERS.isEmpty()) {
                    for (String c : MEM_CARRIERS) {
                        if (out.size() >= 128) {
                            break;
                        }
                        out.add(c);
                    }
                    methods.addAll(MEM_METHODS);
                }
                int before = CARRIERS.size();
                CARRIERS = Collections.unmodifiableSet(out);
                CARRIER_METHODS = Collections.unmodifiableSet(methods); // 【第32轮修225】
                if (out.size() > before) {
                    AgentLog.info("[定向加固] 保活源名单已更新：类×" + out.size()
                            + "（mod 侧 LifeSourceTrace 定位 → 这些类整体按第三方处理）");
                }
            } catch (Throwable ignored) {
            }
        }
    }
}