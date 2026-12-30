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

    /** 【修990】全局配置：**收私有**。外部只能走 {@link #cfg()}（同包也走它，防"顺手写字段"）。
     *  mod 侧桥若需读运行期值，按 cfg() 方法名反射（AgentBridge 已兼容旧字段名一个版本）。 */
    private static volatile AgentConfig CFG;

    /**
     * 【修952b】启动/热重载后的配置快照。
     *
     * <p>为什么需要：任意同 JVM 的 mod 一行 <code>TBAgent.cfg() = null</code> 就能让所有直读 CFG 的路径
     * 静默早退（管道本身走 BaneTransformer.cfg，不受影响，但读 CFG 的防守/取证面会哑火）。
     * CFG 字段暂时保留 public（mod 侧 AgentBridge 用反射双写，改签名会断桥），
     * 但每次类变换前都过一遍 {@link #cfg()}：空 ⇒ 用快照恢复 + WARN。
     */
    private static volatile AgentConfig BOOT_CFG;

    /**
     * 【修1024 P0-3】**外部读配置入口**：不再把活对象交出去。
     *
     * <p>为什么：审查 P0-3 实证 {@code TBAgent.cfg().safeMode=true} / {@code .interceptionTier=0}
     * 一行就能把后续所有新类降为只审计（这些键不在 GUARD_BOOL_KEYS，GuardDog 只比 bool）。
     * 现在规则：
     * <ul>
     *   <li>调用者是我方（agent 自身 / {@code com.terminalbane.*} 真 jar，见 {@link OursOnly#callerIsOurs}）
     *       ⇒ 返回**活对象**（mod 侧 AgentBridge 的运行期双写/读口保持旧语义）；</li>
     *   <li>其余（第三方类、伪装包名）⇒ 返回**只读快照**（{@link SecurityFloor#copyView}），
     *       写它不影响真配置；再配合 {@link SecurityFloor} 的漂移还原，直写活对象也会被顶回。</li>
     * </ul>
     * 内部高频路径请改用 {@link #liveCfg()}（不建栈、不复制）。
     */
    public static AgentConfig cfg() {
        AgentConfig c = liveCfg();
        try {
            if (c != null && OursOnly.callerIsOurs()) {
                return c;
            }
        } catch (Throwable t) {
            AgentLog.count("silent:cfgView");
        }
        if (c == null) {
            return null;
        }
        return viewOf(c);
    }

    /** 【修1024】agent 内部用的活配置：被外部清空时自动恢复快照（修952b）+ 安全键漂移还原。 */
    static AgentConfig liveCfg() {
        AgentConfig c = CFG;
        if (c == null) {
            AgentConfig b = BOOT_CFG;
            if (b != null) {
                CFG = b;
                try {
                    AgentLog.warn("[修952 配置自愈] CFG 被外部清空 ⇒ 已恢复启动快照（疑似借刀关闭管道）");
                } catch (Throwable t) {
                    AgentLog.count("silent:TBAgent");
                }
                c = b;
            }
        }
        try {
            if (c != null && c.securityFloor) {
                SecurityFloor.check(c);
            }
        } catch (Throwable t) {
            AgentLog.count("silent:securityFloor");
        }
        return c;
    }

    /** 【修1024】外部只读视图缓存（2s 或配置实例变化即重拍；字段很多，不能每类都复制）。 */
    private static volatile AgentConfig VIEW_CACHE;
    private static volatile AgentConfig VIEW_SRC;
    private static volatile long VIEW_AT_MS;

    private static AgentConfig viewOf(AgentConfig live) {
        try {
            long now = System.currentTimeMillis();
            if (VIEW_SRC == live && VIEW_CACHE != null && now - VIEW_AT_MS < 2000L) {
                return VIEW_CACHE;
            }
            AgentConfig v = SecurityFloor.copyView(live);
            VIEW_CACHE = v;
            VIEW_SRC = live;
            VIEW_AT_MS = now;
            return v;
        } catch (Throwable t) {
            AgentLog.count("silent:cfgView");
            return SecurityFloor.copyView(live);
        }
    }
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
    /** 【修1284】重转换桥（隐藏类外壳收不到 retransformClasses 回调；只在主外壳是隐藏类时注册）。 */
    static volatile java.lang.instrument.ClassFileTransformer RETRANSFORM_BRIDGE;
    /** 【20261224 改血读锁】健康 getter 入口闸 CFT（独立、可重转换；LivingEntity + 第三方 getter 覆写）。
     *  经 TransformerProxy 包装注册；是否生效由 liveCfg().healthGetterShield 实时控制。 */
    static volatile java.lang.instrument.ClassFileTransformer HEALTH_GETTER_TRANSFORMER;

    /** 启动参数审计摘要（第27轮，供 GUI 显示）。【修1024 P2-4】收私有：可写字段=审计行可被伪造。 */
    private static volatile String AUDIT = "";

    /** 【修1024 P2-4】只读审计行（mod 侧 RuntimeCapabilityMatrix/AgentBridge 改用本方法；字段不再 public）。 */
    public static String auditLine() {
        OursOnly.requireTrusted("TBAgent.auditLine");
        return AUDIT;
    }

    /** 【修617】本次使用的配置路径（供「立即应用」重读）。 */
    static volatile String CFG_PATH_USED = null;

    /** 【20261224 · 回响物语加强】Instrumentation 句柄不放在声明类型为 Instrumentation 的静态字段里：
     *  回响物语 2.0.0 的 cutEnemyTransformersAndAgents 会扫描第三方类的静态字段，把 Instrumentation 字段
     *  替换成吞没代理（getAllLoadedClasses 返回空、retransform/addTransformer 无效）。用 AtomicReference
     *  承载：字段类型不是 Instrumentation（也不在 Collection/Map 扫描面内），字段名仍保留在源码里便于审计；
     *  即使有更宽的反射扫描，外层也看不出真实句柄。 */
    private static final java.util.concurrent.atomic.AtomicReference<Instrumentation> INST_REF =
            new java.util.concurrent.atomic.AtomicReference<Instrumentation>();

    /** 【20261223】剥覆写自证 → 父类残留补剥的递归深度（防循环；只在补剥线程有效）。 */
    private static final ThreadLocal<Integer> STRIP_PROOF_DEPTH = new ThreadLocal<Integer>();

    /** 【修695】给字节层自检用：只读已加载类，不主动加载（避免打断 Mixin 时序）。 */
    // 【修952】不再 public：任意同 JVM mod 拿到 Instrumentation 就能 redefine 我方类。
    //   包内 BytecodeEditor 仍可直调；外部要能力必须走受 OursOnly 校验的入口。
    static Instrumentation instrumentation() {
        // 【修1024 P0-3】句柄面加调用者校验：同 JVM 第三方（含反射 getDeclaredMethod）取句柄要过 OursOnly。
        //   注：审查建议"private"；但 BytecodeEditor/自检同包直调，包内可见 + 调用者校验是等价强度（反射仍可 setAccessible，
        //   真正拦住第三方的是 requireTrusted + 失败关闭的来源判定）。
        OursOnly.requireTrusted("TBAgent.instrumentation");
        return instRaw();
    }

    // ================= 第31轮修64：能看到「游戏类」的通道 =================
    // 根因：Forge/ModLauncher 把游戏类丢在**子 classloader**（TransformingClassLoader）里，
    // agent 自己的 Class.forName（system/app loader）看不见它们 ⇒
    // 「游戏就绪」判据 / 主动反注入 / 补课 全都静默失效（实测：世界里了还报「三个判据都没命中」）。
    // 修法：从 getAllLoadedClasses() 建「名字 → Class」索引，所有“按名字摸游戏类”的地方都走它。

    // 【CR86a · 2026-10-24】LoadedIndex.GAME_LOADER / 索引快照 / 扫描缓存 / TCCL 全部搬到 LoadedIndex（3399 → 见 CHANGELOG）。
    //   本类只保留转发，**语义与调用点完全不变**（外部 8 处 TBAgent.applyGameContextLoader() 不用改）。
    /** 【车45S】修457 抗摘的“摘→重挂”限频时间戳：上一次真重挂的时刻（同类动作 ≥30s 只做一次，其余只计数）。
     *  依据：第45R 盘点里 `[修457 抗摘]` 一局 33 条、`selfMiss` 涨到 100+ ⇒ 反复 remove+add 白烧 CPU 与日志。 */
    private static volatile long LAST_REATTACH_457 = 0L;
    /** 【20261224】主线程自愈脉冲：上一次执行时刻 / 上次摘要。 */
    private static volatile long LAST_AGENT_PULSE_MS = 0L;
    private static volatile String LAST_AGENT_PULSE = "-";

    // ================== 【CR86a · 2026-10-24】「按名字摸已加载类」已整体搬到 LoadedIndex ==================
    //  拆走的东西（原样搬、语义不变）：LoadedIndex.GAME_LOADER / 索引快照 / 扫描缓存 / 关心名单 / TCCL 设置。
    //  为什么拆：TBAgent 曾 3399 行（全工程最大），tools/complexity-report.py 的单文件阈值是 2000。
    //  外部调用点（BridgePrecheck 的 3 处、8 处 applyGameContextLoader）一个都没改。

    /** 【修320】按斜杠类名从「已加载类」里取 Class —— 绝不触发类加载（实现见 LoadedIndex）。 */
    static Class<?> loadedBySlashName(String slash) {
        return LoadedIndex.bySlashName(instRaw(), slash);
    }

    /** 刷新「名字 → Class」索引（TTL 内复用；顺手认出游戏类加载器）。 */
    private static java.util.Map<String, Class<?>> loadedIndex() {
        long ttl = (CFG == null ? 5000L : CFG.indexTtlMs);   // 【修67】默认 5s
        return LoadedIndex.snapshot(instRaw(), ttl);
    }

    /** 【修73 / 修399】把当前线程的 context classloader 换成游戏类加载器（实现见 LoadedIndex）。 */
    static void applyGameContextLoader() {
        LoadedIndex.applyGameContextLoader();
    }

    /** 【修66】只在「已加载类索引」里找（最便宜的一档；mod 加载期够用）。 */
    private static Class<?> indexOnly(String name) {
        return LoadedIndex.only(loadedIndex(), name);
    }

    /** 【接手轮 · 复核 P2-6】按名字取已加载的类：绝不触发类加载（实现见 LoadedIndex）。 */
    private static Class<?> findInIndex(java.util.Map<String, Class<?>> index, String name) {
        return LoadedIndex.find(instRaw(), index, name);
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
    /** 【修714】就绪后对已有 structuralTargets 只做一次"已加载类"重写（避免每次就绪都全量 retransform）。 */
    private static volatile boolean STRUCT_BOOT_DONE = false;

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

    /**
     * 【修1289】运行期**真实字节**（给 mod 侧「全返回」造同名副本用）。
     *
     * <p>为什么需要：mod 侧 {@code AllReturn.bytesOf()} 取的是 **jar 资源**（所有 transformer 之前那份）。
     * 运行期类可能被 Mixin / 他人 transformer 改过字段表 ⇒ 副本与真类布局不一致 ⇒ 换 klass 指针就是
     * 按错布局读写（我们新加的布局闸只能**拒绝**）。拿这份"过完所有 transformer"的字节造副本，
     * 副本与运行期类逐字节同源，布局天然一致。
     *
     * <p>代价与安全：这是**一次 retransform**（会 deopt 目标类），所以由调用方按类缓存、只在真要造副本时调；
     * {@link ByteSelfProof#runtimeBytesOf} 内部已走 {@code LoadedIndex.retransformAllowed} 闸门，
     * 父类解析不到的类不会被重传。
     */
    public static byte[] runtimeBytesOf(Class<?> c) {
        try {
            OursOnly.requireTrusted("TBAgent.runtimeBytesOf");
            if (c == null || c.isArray() || c.isPrimitive()) {
                return null;
            }
            return ByteSelfProof.runtimeBytesOf(c);
        } catch (Throwable t) {
            AgentLog.count("silent:TBAgent.runtimeBytesOf");
            return null;
        }
    }

    /**
     * 【修1289】点名即生效：不等 10 秒文件轮询，**当场**把已加载的命中类重写一遍。
     *
     * <p>与"配置变更自动触发"走同一个 {@link #sealEmergencyRewrite}（同款分批/上限/日志），
     * 区别只是调用者：那边等 mtime 轮询，这边由 mod 按钮/控制器直接调。
     *
     * @return 1 = 已触发；-1 = agent 未就绪/校验失败
     */
    public static int applyStructuralNow(String why) {
        try {
            OursOnly.requireTrusted("TBAgent.applyStructuralNow");
            AgentConfig nc = CFG;
            if (nc == null) {
                return -1;
            }
            AgentLog.info("[修1289 即时重写] " + (why == null || why.isEmpty() ? "手动触发" : why)
                    + "｜structuralTargets=" + nc.structuralTargets.size()
                    + "｜sealClasses=" + nc.sealClasses.size() + "｜sealTargets=" + nc.sealTargets.size());
            // 【修1295】名单清空 ⇒ 撤销 native 钉住（否则旧封印会被 native 一直顶回去，撤不掉）
            if (nc.structuralTargets.isEmpty()) {
                try {
                    NativeBridge.unpinAll();
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            }
            sealEmergencyRewrite(null, nc);
            return 1;
        } catch (Throwable t) {
            AgentLog.warn("[修1289 即时重写] 失败：" + t);
            return -1;
        }
    }

    /**
     * 【修 · 结构全返回即时生效】点名登记后立刻在后台重写已加载类，不阻塞服务端/渲染线程；
     * 重写本身仍走与即时重写相同的 sealEmergencyRewrite（保留分批、上限与日志）。
     */
    public static int applyStructuralNowAsync(final String why) {
        try {
            OursOnly.requireTrusted("TBAgent.applyStructuralNowAsync");
            final AgentConfig nc = CFG;
            if (nc == null) {
                return -1;
            }
            ALLRETURN_AUTO_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (nc.structuralTargets.isEmpty()) {
                            try {
                                NativeBridge.unpinAll();
                            } catch (Throwable ignored) {
                            }
                        }
                        sealEmergencyRewrite(null, nc);
                    } catch (Throwable t) {
                        AgentLog.warn("[修1289 即时重写·异步] 失败：" + t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            AgentLog.warn("[修1289 即时重写·异步] 调度失败：" + t);
            return -1;
        }
    }

    /**
     * 【20261225】隐藏类重转失败冷却（实证：开着全返回时，某实体模组实体 的隐藏副本每次重转都
     * 被 JVM 以 VerifyError 拒收；RetrofitQueue/retrofitClassesByNames0 每 ~30s 再试一次，每次
     * 1.4–2.2s 并连带重转 LivingEntity/Entity/Player ⇒ 服务端 6s 停摆、AgentPulse 爆到 30s/分钟）。
     * 失败后按归一化基类拉黑 10 分钟，期间任何路径都跳过它，不再做无意义的整类重写。
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> HIDDEN_FAIL_UNTIL =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final long HIDDEN_FAIL_TTL_MS = 10L * 60L * 1000L;

    static boolean hiddenRetransformBlocked(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            String raw = c.getName();
            if (!HiddenAccess.isHiddenName(raw)) {
                return false;
            }
            String base = HiddenAccess.toSlashBase(raw);
            if (base == null) {
                return false;
            }
            Long until = HIDDEN_FAIL_UNTIL.get(base);
            if (until == null) {
                return false;
            }
            if (System.currentTimeMillis() > until.longValue()) {
                HIDDEN_FAIL_UNTIL.remove(base);
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 记录隐藏类重转失败（由 RetrofitExec.noteFailure 调用；仅隐藏类）。 */
    static void noteHiddenRetransformFailure(Class<?> c) {
        try {
            if (c == null) {
                return;
            }
            String raw = c.getName();
            if (!HiddenAccess.isHiddenName(raw)) {
                return;
            }
            String base = HiddenAccess.toSlashBase(raw);
            if (base == null || base.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            Long prev = HIDDEN_FAIL_UNTIL.get(base);
            if (prev == null || prev.longValue() < now) {
                AgentLog.warn("[修1120 隐藏类失败冷却] " + base + " 重转被 JVM 拒绝（VerifyError 等）⇒ 10 分钟内不再重试（防每 3s 重转风暴）");
            }
            if (HIDDEN_FAIL_UNTIL.size() > 256) {
                HIDDEN_FAIL_UNTIL.clear();
            }
            HIDDEN_FAIL_UNTIL.put(base, Long.valueOf(now + HIDDEN_FAIL_TTL_MS));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【20261225】全返回“激活闸”：磁盘上的 allReturnAuto=true 在 premain 只代表上次会话的持久化值，
     * 不得在 mod 客户端初始化之前就压平第三方类（否则 BootQuiet 结束后、mod 装载期的 626 门会被
     * 全返回豁免绕过 ⇒ 启动窗口误伤）。只有 mod 调 {@link #applyAllReturnAuto(boolean, String)}
     * 明确打开时才置 true；关闭立即清 false。所有自动目标判据（AllReturnAuto.eligible）都要求 armed。
     */
    private static volatile boolean ALLRETURN_ARMED = false;

    static boolean allReturnArmed() {
        return ALLRETURN_ARMED;
    }

    private static final java.util.concurrent.atomic.AtomicInteger ALLRETURN_AUTO_GEN =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 单线程后台执行器：全返回开关来自渲染/UI 线程，绝不能在那里做 retransform。 */
    private static final java.util.concurrent.ExecutorService ALLRETURN_AUTO_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "terminalbane-allreturn-auto");
                t.setDaemon(true);
                return t;
            });

    /**
     * 【全返回 · 打开即生效】调度一次后台全返回应用/恢复（不阻塞调用线程）。
     *
     * @param enable true=对所有已加载的外部模组类应用；false=只对之前由自动全返回改过的类恢复
     * @return 1 = 已调度；-1 = agent 未就绪/不可重转换
     */
    public static int applyAllReturnAuto(final boolean enable, final String why) {
        try {
            OursOnly.requireTrusted("TBAgent.applyAllReturnAuto");
            final AgentConfig nc = CFG;
            if (!enable) {
                ALLRETURN_ARMED = false;   // 关闭立即撤防（即使 CFG/inst 暂不可用，也不能继续压平新类）
            }
            if (nc == null) {
                return -1;
            }
            final Instrumentation inst = instRaw();
            if (inst == null || !inst.isRetransformClassesSupported()) {
                return -1;
            }
            if (enable) {
                ALLRETURN_ARMED = true;    // 只有 mod 明确打开时才激活自动全返回
            }
            nc.allReturnAuto = enable;
            final int gen = ALLRETURN_AUTO_GEN.incrementAndGet();
            AgentLog.info("[全返回·打开即生效] 已调度：" + (why == null || why.isEmpty() ? "手动触发" : why)
                    + "｜enable=" + enable + "｜" + AllReturnAuto.summary());
            ALLRETURN_AUTO_EXEC.execute(() -> {
                if (gen != ALLRETURN_AUTO_GEN.get()) {
                    return; // 被更新的开关状态取代：直接跳过旧任务
                }
                try {
                    runAllReturnAuto(enable, why);
                } catch (Throwable t) {
                    AgentLog.warn("[全返回·打开即生效] 失败：" + t);
                }
            });
            return 1;
        } catch (Throwable t) {
            AgentLog.warn("[全返回·打开即生效] 调度失败：" + t);
            return -1;
        }
    }

    /** 【20261223 · 回响物语对等】全局 Mixin 处理器抹除的后台执行器。 */
    private static final java.util.concurrent.ExecutorService MIXIN_STRIP_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "terminalbane-global-mixin-strip");
                t.setDaemon(true);
                return t;
            });
    private static final java.util.concurrent.atomic.AtomicInteger MIXIN_STRIP_GEN = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * 【20261227】全局 Mixin 抹除作业的中止判据：返回 null=仍可继续；非 null=原因（必须立刻停）。
     * <p>为何不只看 gen：调度时若 GuardDog/用户**直接写字段**把 globalMixinStrip 切回（不经过
     * applyGlobalMixinStrip ⇒ gen 不变），旧实现只比 gen 就会继续把 123 个宿主重转换完
     * （20:42:36 调度 enable=true、20:42:46 字段被还原 false、20:42:51 仍开始分批重转换）。
     */
    private static String globalMixinStripAbortReason(int gen, AgentConfig nc, boolean enable) {
        if (gen != MIXIN_STRIP_GEN.get()) {
            return "已有更新的调度接管（本作业 gen=" + gen + "，当前=" + MIXIN_STRIP_GEN.get() + "）";
        }
        if (nc == null) {
            return "配置引用不可用";
        }
        if (CFG != nc) {
            return "配置对象已被热重载替换（调度时配置已不是当前 CFG）";
        }
        if (nc.globalMixinStrip != enable) {
            return "配置已被 GuardDog/用户切回（调度 enable=" + enable
                    + "，当前 globalMixinStrip=" + nc.globalMixinStrip + "）";
        }
        return null;
    }

    /**
     * 【20261223 · 回响物语对等】开启/关闭「全局 Mixin 处理器抹除」并后台重转换已加载的宿主。
     * <p>目标类 = {@link BaneTransformer#VANILLA_WATCH} 原版宿主 + 任何声明了 handler$/mixin$/foreign$ 方法的已加载类；
     * 开启后这些 handler 方法体被 BytecodeEditor 封成默认返回（等同回响物的 handler 抹除）；关闭后重转换恢复。
     *
     * @return 1 = 已调度；-1 = agent 未就绪/不支持
     */
    public static int applyGlobalMixinStrip(final boolean enable, final String why) {
        try {
            OursOnly.requireTrusted("TBAgent.applyGlobalMixinStrip");
            final AgentConfig nc = CFG;
            final Instrumentation inst = instRaw();
            if (nc == null || inst == null || !inst.isRetransformClassesSupported()) {
                return -1;
            }
            nc.globalMixinStrip = enable;
            final int gen = MIXIN_STRIP_GEN.incrementAndGet();
            AgentLog.info("[回响·全局Mixin抹除] 已调度：" + (why == null || why.isEmpty() ? "手动" : why)
                    + "｜enable=" + enable);
            MIXIN_STRIP_EXEC.execute(() -> {
                // 【20261227】开始执行前复核：调度时的 enable 必须仍是当前配置
                //（GuardDog 直接写字段还原时 gen 不变，只看 gen 拦不住）。
                String startAbort = globalMixinStripAbortReason(gen, nc, enable);
                if (startAbort != null) {
                    AgentLog.warn("[回响·全局Mixin抹除] 已中止（开始执行前）：" + startAbort
                            + " ⇒ 不重转换任何宿主");
                    return;
                }
                try {
                    java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<String>();
                    names.addAll(BaneTransformer.VANILLA_WATCH);
                    int scanned = 0;
                    for (Class<?> c : inst.getAllLoadedClasses()) {
                        try {
                            if (c == null || c.isArray() || c.isPrimitive() || c.isInterface()
                                    || IsolationCopies.isCopy(c) || LoadedIndex.isHiddenClass(c)) {
                                continue;
                            }
                            String nm = c.getName();
                            if (nm.startsWith("com.terminalbane.") || nm.startsWith("com.terminalbane/")) {
                                continue;
                            }
                            scanned++;
                            // 【20261227】扫描期间也复核（只读字段/原子数，成本可忽略）：
                            //   配置已被切回就地停，别把整轮扫描 + 123 类重转换跑完。
                            String scanAbort = globalMixinStripAbortReason(gen, nc, enable);
                            if (scanAbort != null) {
                                AgentLog.warn("[回响·全局Mixin抹除] 已中止（扫描中）：" + scanAbort
                                        + " ⇒ 不重转换任何宿主（已扫=" + scanned + "）");
                                return;
                            }
                            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                                String mn = m.getName();
                                if (mn.startsWith("handler$") || mn.startsWith("mixin$") || mn.startsWith("foreign$")) {
                                    names.add(nm.replace('.', '/'));
                                    break;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    AgentLog.info("[回响·全局Mixin抹除] 扫描=" + scanned + " 类；命中宿主/处理器=" + names.size()
                            + "｜enable=" + enable + "｜开始分批重转换（每批32）");
                    // 【20261223】原一次调用被 retrofitClassesByNames0 的 hitCap=64 截断（实测 成功=64/102）⇒ 分批调用覆盖全部宿主
                    java.util.List<String> allNames = new java.util.ArrayList<String>(names);
                    int ok = 0;
                    boolean aborted = false;
                    for (int i = 0; i < allNames.size(); i += 32) {
                        // 【20261227】每批重转换前复核：调度 enable 必须仍是当前配置（同上面的 GuardDog 情形）。
                        String batchAbort = globalMixinStripAbortReason(gen, nc, enable);
                        if (batchAbort != null) {
                            aborted = true;
                            AgentLog.warn("[回响·全局Mixin抹除] 已中止（批次前）：" + batchAbort
                                    + " ⇒ 不再重转换剩余宿主（已成功=" + ok + "/" + names.size() + "）");
                            break;
                        }
                        java.util.List<String> chunk = new java.util.ArrayList<String>(
                                allNames.subList(i, Math.min(i + 32, allNames.size())));
                        ok += retrofitClassesByNames(chunk);
                        if (i + 32 < allNames.size()) {
                            try {
                                Thread.sleep(80L);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    if (!aborted) {
                        AgentLog.info("[回响·全局Mixin抹除] 重转换完成：成功=" + ok + "/" + names.size()
                                + "｜enable=" + enable);
                    }
                } catch (Throwable t) {
                    AgentLog.warn("[回响·全局Mixin抹除] 失败：" + t);
                }
            });
            return 1;
        } catch (Throwable t) {
            AgentLog.warn("[回响·全局Mixin抹除] 调度失败：" + t);
            return -1;
        }
    }

    /**
     * 【20261225】隐藏类可改写能力探测（mod 侧 best-effort 反射探测用）。
     *
     * <p>返回 true 需同时满足：① JDK 有 {@code Class.isHidden()}（15+）；② native 桥已加载且
     * {@code nativeClassFlagsRead} 能在已知类上读到合法 flags（证明 JDK17 布局/Klass 偏移可用，
     * 也证明 nativeUnhideClass 符号存在——两者同一版本 .so 一起发布）。
     * 这是"能力存在"的探测，不代表某个具体隐藏类一定解锁成功（解锁失败会记日志并返回 0）。
     */
    public static boolean hiddenRetransformSupported() {
        try {
            Class.forName("java.lang.Class").getMethod("isHidden");
        } catch (Throwable t) {
            return false;   // JDK 14-：没有 isHidden / 不支持隐藏类
        }
        try {
            if (!NativeBridge.ensureLoaded()) {
                return false;
            }
            // 只读探针：在普通类上读 _access_flags；<0 = 布局不可用/native 符号缺失
            long flags = NativeBridge.classFlagsRead(TBAgent.class);
            return flags >= 0L;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 真正执行重转换的后台主体。 */
    /** 【20261225】正在执行全返回批量重转换（HiddenClassWatch 看到此标记直接让路，避免并发隐藏类重转换）。 */
    private static volatile boolean ALLRETURN_RUNNING = false;

    static boolean allReturnAutoRunning() {
        return ALLRETURN_RUNNING;
    }

    /** 【20261225】全局串行入口：与 sealEmergencyRewrite/retrofitClassesByNames0/HiddenClassWatch 共用 TBAgent.class 锁。 */
    private static synchronized void runAllReturnAuto(final boolean enable, String why) {
        ALLRETURN_RUNNING = true;
        try {
            runAllReturnAutoBody(enable, why);
        } finally {
            ALLRETURN_RUNNING = false;
        }
    }

    private static void runAllReturnAutoBody(final boolean enable, String why) {
        try {
            final AgentConfig nc = CFG;
            final Instrumentation inst = instRaw();
            if (nc == null || inst == null || !inst.isRetransformClassesSupported()) {
                return;
            }
            if (nc.allReturnAuto != enable) {
                return; // 运行前开关已被改回：不执行旧任务
            }
            AgentLog.info("[全返回·打开即生效] 开始执行：" + (why == null || why.isEmpty() ? "手动触发" : why)
                    + "｜enable=" + enable + "｜" + AllReturnAuto.summary());

            // 1) 找已加载目标类（启用=所有通过安全边界的外部模组类；关闭=自动改写台账里的类）
            java.util.Map<ClassLoader, java.util.List<Class<?>>> byLoader =
                    new java.util.LinkedHashMap<ClassLoader, java.util.List<Class<?>>>();
            int total = 0;
            int skip = 0;
            int hiddenIncluded = 0;
            int hiddenUnhideFail = 0;
            int hiddenLambdaSkip = 0;
            for (Class<?> c : inst.getAllLoadedClasses()) {
                try {
                    if (c == null || c.isArray() || c.isPrimitive() || c.isInterface()
                            || IsolationCopies.isCopy(c)) {
                        continue;
                    }
                    String rawName = c.getName();
                    if (rawName == null) {
                        continue;
                    }
                    // 【20261225】不再无条件跳过隐藏类：按归一化基类名纳入（/0x、+0x、.0x 兼容）。
                    //   隐藏类首载不走 CFLH，但打开时已在内存里的 某实体模组 隐藏副本必须能被打到。
                    boolean hiddenName = LoadedIndex.isHiddenClass(c) || HiddenAccess.isHiddenName(rawName);
                    String slash = hiddenName ? HiddenAccess.toSlashBase(rawName) : rawName.replace('.', '/');
                    if (enable) {
                        if (hiddenName && HiddenAccess.isGeneratedHidden(slash)) {
                            hiddenLambdaSkip++;   // 隐藏 lambda/__X_ 生成类：不自动全返回（会压平 Runnable.accept 等回调）
                            continue;
                        }
                        if (hiddenName && hiddenRetransformBlocked(c)) {
                            skip++;   // 曾 VerifyError 的隐藏类：10 分钟内不再重转（防重复失败风暴）
                            continue;
                        }
                        // 隐藏类 PD 的 CodeSource 可能为空：回退父类/接口链（隐藏副本继承宿主模组来源）
                        java.security.ProtectionDomain pd = HiddenAccess.effectivePd(c.getProtectionDomain(), c);
                        // 这里不能调 runtimeBytesOf：它会触发一次 retransform（且当前 allReturnAuto 已为真），
                        // 既代价高又会与下面的统一重转换打架。名字级渲染护栏已足够做候选过滤。
                        if (!AllReturnAuto.eligible(nc, slash, pd, OursNamespace.isOursSource(slash, pd), null)) {
                            skip++;
                            continue;
                        }
                    } else if (!AllReturnAuto.isApplied(slash)) {
                        continue;
                    }
                    if (hiddenName) {
                        // 目标隐藏类：先 native 解锁（清隐藏位），否则 JVMTI 必拒；失败跳过并记节流日志。
                        if (!HiddenAccess.unhide(c)) {
                            hiddenUnhideFail++;
                            AgentLog.throttled("hiddenAutoFail:" + rawName,
                                    "[全返回·打开即生效] 隐藏类解锁失败，跳过：" + rawName);
                            continue;
                        }
                        hiddenIncluded++;
                        try {
                            HiddenClassWatch.noteProcessed(c);   // 本类已由立即扫描处理 ⇒ 周期扫描不重复重转换
                        } catch (Throwable ignored) {
                        }
                    }
                    java.util.List<Class<?>> list = byLoader.get(c.getClassLoader());
                    if (list == null) {
                        list = new java.util.ArrayList<Class<?>>();
                        byLoader.put(c.getClassLoader(), list);
                    }
                    list.add(c);
                    total++;
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            }
            final int max = 20000;
            if (total > max) {
                AgentLog.warn("[全返回·打开即生效] 已加载命中类过多（" + total + "）→ 只处理前 " + max
                        + " 个（其余由后续新加载守卫接管）");
            }

            // 2) 按 ClassLoader 分组、每批 16 个重转换（避免一次长 STW；混合 loader 可能被 JVMTI 拒绝）
            int ok = 0;
            int attempted = 0;
            for (java.util.Map.Entry<ClassLoader, java.util.List<Class<?>>> e : byLoader.entrySet()) {
                java.util.List<Class<?>> list = e.getValue();
                for (int i = 0; i < list.size() && attempted < max; i += 16) {
                    if (CFG != null && CFG.allReturnAuto != enable) {
                        AgentLog.info("[全返回·打开即生效] 开关已变化，提前结束旧批次（enable=" + enable + "）");
                        return;
                    }
                    int end = Math.min(list.size(), i + 16);
                    end = Math.min(end, i + (max - attempted));
                    if (end <= i) {
                        break;
                    }
                    java.util.List<Class<?>> chunk = new java.util.ArrayList<Class<?>>(list.subList(i, end));
                    attempted += chunk.size();
                    try {
                        java.util.List<Class<?>> eligible = RetrofitQueue.retransformable(chunk);
                        if (eligible.isEmpty()) {
                            continue;
                        }
                        BaneTransformer.enterSelfTransform();
                        try {
                            inst.retransformClasses(eligible.toArray(new Class<?>[0]));
                            ok += eligible.size();
                        } catch (Throwable batchErr) {
                            // 批次里有不可重转换/不可修改的类 ⇒ 退回逐个重转换（不放弃整批）
                            for (Class<?> one : eligible) {
                                try {
                                    BaneTransformer.enterSelfTransform();
                                    try {
                                        inst.retransformClasses(one);
                                        ok++;
                                    } finally {
                                        BaneTransformer.exitSelfTransform();
                                    }
                                } catch (Throwable ignored) {
                                    // 【20261223】单类失败不再只 count：写明类名+异常（旧实现吞掉 6/300 的失败无迹可查）
                                    RetrofitExec.noteFailure(one, ignored);
                                }
                            }
                        } finally {
                            BaneTransformer.exitSelfTransform();
                        }
                    } catch (Throwable t) {
                        AgentLog.count("silent:TBAgent");
                    }
                    if (attempted < max) {
                        try {
                            Thread.sleep(50L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            }

            if (!enable) {
                AllReturnAuto.clearApplied();
            }
            AgentLog.info("[全返回·打开即生效] 完成：enable=" + enable + "｜命中=" + total
                    + "（跳过=" + skip + "）｜成功=" + ok
                    + "｜隐藏类=" + hiddenIncluded
                    + (hiddenUnhideFail > 0 ? "（解锁失败=" + hiddenUnhideFail + "）" : "")
                    + (hiddenLambdaSkip > 0 ? "｜隐藏lambda跳过=" + hiddenLambdaSkip : "")
                    + "｜" + AllReturnAuto.summary());
        } catch (Throwable t) {
            AgentLog.warn("[全返回·打开即生效] 执行失败：" + t);
        }
    }

    /**
     * 【修1292】★整族封印★：把 {@code baseName}（点号）以及它**所有已加载子类**一起写进
     * {@code structuralTargets}，然后立刻重写（借鉴通用做法 的
     * {@code JLTN.retransformSubclassesOf}）。
     *
     * <p>为什么要它：结构全返回是按**类**匹配的，点名一个基类（例如某个模组的
     * {@code entities.base.BossEntity}）只会封基类本身，子类照旧裸奔；旧做法要人手把
     * 每个子类写进名单。这里一把抓：基类 + 已加载子类（上限 {@value #FAMILY_MAX}，跳过
     * 框架/我方/匿名内部类）。
     *
     * @return &gt;0 = 写进名单的家族类数；0 = 基类已加载但没有可封子类；-1 = agent 未就绪；
     *         -2 = 基类还没加载（调用方先让游戏加载它，再点一次）
     */
    public static int sealFamilyOf(String baseName) {
        try {
            OursOnly.requireTrusted("TBAgent.sealFamilyOf");
            AgentConfig nc = CFG;
            Instrumentation in = instRef();
            if (nc == null || in == null) {
                return -1;
            }
            String base = baseName == null ? "" : baseName.trim();
            if (base.isEmpty() || base.length() < 5) {
                return -2;
            }
            Class<?>[] all = in.getAllLoadedClasses();
            Class<?> baseCls = null;
            for (Class<?> c : all) {
                if (c != null && base.equals(c.getName())) {
                    baseCls = c;
                    break;
                }
            }
            if (baseCls == null) {
                AgentLog.info("[修1292 整族封印] 基类尚未加载 ⇒ " + base + "（先让目标出现，再点一次）");
                return -2;
            }
            java.util.LinkedHashSet<String> family = new java.util.LinkedHashSet<String>();
            family.add(base);
            for (Class<?> c : all) {
                if (c == null || c.isArray() || c.isPrimitive() || c == baseCls) {
                    continue;
                }
                try {
                    if (!baseCls.isAssignableFrom(c)) {
                        continue;
                    }
                    if (IsolationCopies.isCopy(c)) {
                        continue;
                    }
                    String cn = c.getName();
                    if (cn == null || cn.indexOf('$') >= 0) {
                        continue;   // 匿名/内部类先跳过（多半不是目标本体，封了容易误伤）
                    }
                    if (cn.startsWith("net.minecraft.") || cn.startsWith("net.minecraftforge.")
                            || cn.startsWith("cpw.mods.") || cn.startsWith("com.terminalbane.")
                            || cn.startsWith("java.") || cn.startsWith("javax.")) {
                        continue;
                    }
                    if (family.size() >= FAMILY_MAX) {
                        break;
                    }
                    family.add(cn);
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            }
            int added = 0;
            for (String f : family) {
                if (!nc.structuralTargets.contains(f)) {
                    nc.structuralTargets.add(f);
                    added++;
                }
            }
            AgentLog.info("[修1292 整族封印] base=" + base + "｜家族=" + family.size()
                    + "（新入名单 " + added + "）⇒ 立即重写");
            sealEmergencyRewrite(null, nc);
            return family.size();
        } catch (Throwable t) {
            AgentLog.warn("[修1292 整族封印] 失败：" + t);
            return -1;
        }
    }

    /**
     * 【修1295】撤销单个类的 native 钉住（mod 侧把类从 structuralTargets 撤掉时调）。
     *
     * @return true = 确实撤销了一个钉住
     */
    public static boolean unpinClass(String className) {
        try {
            OursOnly.requireTrusted("TBAgent.unpinClass");
            if (className == null || className.isEmpty()) {
                return false;
            }
            return NativeBridge.unpin(className.replace('.', '/'));
        } catch (Throwable t) {
            AgentLog.count("silent:TBAgent");
            return false;
        }
    }

    /** 【修1292】整族封印单次上限（防"基类是 Object/Entity 时把半个 JVM 写进名单"）。 */
    private static final int FAMILY_MAX = 64;

    /** 【修626-AP】mod 侧投递**行为证据**（A：行为级追封）。
     *  <p>例：第三方类 `X` 第 3 次把被清掉的实体加回来 ⇒ 我们把它当"行为犯"封掉，不需要任何名单。 */
    public static void noteBehavior(String className, String why) {
        try {
            // 【修947】只看直呼者：合法链路必须经 mod 侧 AgentBridge；第三方直调 TBAgent 一律拒。
            OursOnly.requireDirectCaller("TBAgent.noteBehavior",
                    "com.terminalbane.client.AgentBridge");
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
        } catch (SecurityException se) {
            throw se;   // 【修1050】越权上抛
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
                // 【修714】就绪后对已有的 structuralTargets 做一次"已加载类"结构全返回重写：
                //   11-15 10:02 局实证——重启后 targets 已写在文件里，不产生"名单变化" ⇒
                //   sealEmergencyRewrite 不触发 ⇒ 已加载的目标类永远等不到重写（结构全返回看起来没效果）。
                try {
                    if (!STRUCT_BOOT_DONE) {
                        STRUCT_BOOT_DONE = true;
                        sealEmergencyRewrite(null, CFG);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
                // 【车45AD】同步点亮 LastGasp 的“就绪”标记：否则 hb.txt 会一直写 ready=false
                //   （本机实测：已进世界、外部模组 攻击照跑，但 hb 仍 false ⇒ 判读被误导）。
                try {
                    LastGasp.noteReady("内存通道 world=1", 0L);
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            }
                AgentLog.info("[修378 内存就绪通道] mod 直投就绪位：" + v
                        + "（不经文件/HMAC；TBAgent.loader=" + TBAgent.class.getClassLoader() + "）");
            }
        } catch (SecurityException se) {
            throw se;   // 【修1050】越权必须上抛（否则"就绪门被拒"看起来像"普通异常"）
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

    /* 【修1105】原 private：LifeSourceTargets.gameReady 也要复用同一套就绪判据
     *  （内存通道 → 会话 mtime 校验 → HMAC 签名），避免修449/修68 的升级漏掉旁路读取者。
     *  包内可见，语义不变。 */
    static String readReadyFlag() {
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
     * （借鉴通用 {@code AgentReturnUtil.isAllReturn()}「运行时可切」思路，但我们**不改盘 jar、不插桩字节码**，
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
                        // 【修1071】VANILLA_WATCH 名单加载对账（内部 5 分钟节流；版本升级失配可见化）
                        try {
                            BaneTransformer.vanillaWatchAudit();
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
                            BOOT_CFG = nc;   // 【修952b】合法重载 ⇒ 更新快照
                            // 【20261223】热重载后恢复本会话已装的方法级断链规则（否则 sealTargets/callFixes 被文件值冲掉）
                            try {
                                LifeSourceTargets.reapplyTo(nc);
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:LifeSource");
                            }
                            try {
                                SecurityFloor.arm(nc);   // 【修1024】合法重载 ⇒ 采用新值（安全键下限重拍）
                                TierAlign.reconcile(nc);
                            } catch (Throwable tfl) {
                                AgentLog.count("silent:securityFloor");
                            }
                            try {
                                OpponentJars.mergeInto(nc);   // 热重载后同样保证策略生效
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            // 【修662】盟友名单也要跟着热重载：只重载 cfg 而名单还是旧的 ⇒
                            //   用户"加完盟友、存盘"却发现照旧被拦（这条是名单类键最常见的假生效）。
                            try {
                                AllyMods.load(nc);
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
                            // 【全返回 · 打开即生效】配置文件改了 allReturnAuto（或桥写入后热重载看到变化）：
                            //   与 外部实现 激活/外部实现开关一样，立即对已加载外部模组类生效/恢复。
                            boolean allAutoChanged = (old != null && nc.allReturnAuto != old.allReturnAuto);
                            if (allAutoChanged) {
                                try {
                                    applyAllReturnAuto(nc.allReturnAuto, "配置热重载");
                                } catch (Throwable ignored) {
                                    AgentLog.count("silent:TBAgent");
                                }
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
     * 【第32轮修103】「封印急救」—— 借鉴通用做法的「运行时可断」
     * （它的 InfiniteLoopInterceptor + LoopController 能一秒让某个死循环方法吐出）：
     * <p>我们不搞“给循环插桩”（那要做变长字节码重写 + StackMap 重算，风险高）——改成我们更稳的等价刀法：
     * <b>名单点名 + 立即重写</b>。用户把“卡死源头”写进 {@code sealTargets}（精确“类#方法”）或
     * {@code sealClasses}（整类子串），配置一存盘（10 秒内热重载）—— 本方法就把<b>已加载的命中类</b>
     * 逐个 retransform，让封印<b>当场生效</b>（不用重启游戏）；<b>删除条目 = 当场恢复</b>（重写后不再封印）。
     * <p>只对“名单里点名/被删的类”动手（打击面 = 用户明示），任何异常都吞掉。
     */
    private static synchronized void sealEmergencyRewrite(AgentConfig oldCfg, AgentConfig nc) {
        try {
            if (nc == null) {
                return;
            }
            // 【车45BJ ·修554】开关：关掉后「改配置」不再触发“封印急救重写”（代价：新规则要等类被重新加载才生效）
            if (!nc.sealEmergencyRewrite) {
                return;
            }
            Instrumentation inst = instRaw();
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
            // 【修713】结构全返回：structuralTargets / allReturnStructural 变化时，已加载的命中类也要立即重写。
            //   背景（11-14 23:22 局）：结构全返回原来只对“之后新加载的类”生效；
            //   控制器左键登记目标类后，目标实例已经加载，不重写就等于“登记了但没效果”。
            boolean structuralChanged;
            if (oldCfg == null) {
                // 【修714】启动/就绪时不再看 allReturnStructural：targets 非空即视为要结构全返回。
                //   11-15 10:02 局：文件里 allReturnStructural 被写回 false，targets 明明有 2 条，
                //   结果一条都没重写。
                structuralChanged = !nc.structuralTargets.isEmpty();
            } else {
                structuralChanged = (nc.allReturnStructural != oldCfg.allReturnStructural)
                        || !new java.util.HashSet<String>(nc.structuralTargets)
                        .equals(new java.util.HashSet<String>(oldCfg.structuralTargets));
            }
            if (structuralChanged) {
                // 【修720】补修714 的遗漏：这里原来还要求 allReturnStructural=true，于是
                //   11-15 14:17:13 局文件被写回 false 时，targets 明明有 1 条却一条都没重写
                //   （日志还打印了“名单变化 ⇒ 立即重写”，实际 changed 为空）。
                //   现在与 BytecodeEditor 一致：targets 非空即视为要重写；要停就清空 targets。
                if (!nc.structuralTargets.isEmpty()) {
                    changed.addAll(nc.structuralTargets); // 新增/打开：命中类立即重写
                }
                if (oldCfg != null) {
                    changed.addAll(oldCfg.structuralTargets); // 撤销/删除：旧目标也要重写恢复
                }
                AgentLog.info("[修713 结构全返回] 名单变化 ⇒ 立即重写已加载的命中类（allReturnStructural="
                        + nc.allReturnStructural + " targets=" + nc.structuralTargets.size() + "）");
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
                        // 【20261225】隐藏类（Class.getName 形如 pkg.Cls/0x… 或重转换后 pkg.Cls+0x…）
                        //   按归一化基类名匹配 structuralTargets/sealClasses；保留原始名入日志。
                        String rawSlash = c.getName().replace('.', '/');
                        String slash = HiddenAccess.isHiddenName(c.getName())
                                ? HiddenAccess.toSlashBase(c.getName()) : rawSlash;
                        for (String sub : subs) {
                            String s2 = sub.indexOf('/') >= 0 ? sub : sub.replace('.', '/');
                            String s3 = HiddenAccess.stripHiddenSuffix(s2);
                            // 【第32轮修108】护栏：核心运行时包绝不作为封印目标（防误配成灾；对手不可能用这些包名被加载）
                            if (s3.startsWith("java/") || s3.startsWith("jdk/") || s3.startsWith("sun/")
                                    || s3.startsWith("com/sun/")) {
                                continue;
                            }
                            if (NameMatch.structuralHit(slash, s3) || NameMatch.structuralHit(rawSlash, s3)) {   // 【修1289】整类名不再前缀误伤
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
            // 【20261225】隐藏类目标：先 native 解锁（清 _access_flags 隐藏位），否则 JVMTI 拒绝 retransform。
            //   只解锁本次命中名单里的隐藏类（不相关隐藏类保持原样）。失败跳过、不循环重试。
            int hiddenTargets = 0;
            int hiddenFailed = 0;
            try {
                java.util.List<Class<?>> readyHits = new java.util.ArrayList<Class<?>>(hits.size());
                for (Class<?> hc : hits) {
                    boolean hiddenName = hc != null && (LoadedIndex.isHiddenClass(hc)
                            || HiddenAccess.isHiddenName(hc.getName()));
                    if (hiddenName) {
                        // 【20261227 P0】生成隐藏类（lambda/__ 包装器）硬守卫：不解除隐藏、不重转换。
                        if (HiddenAccess.isGeneratedHidden(HiddenAccess.toSlashBase(hc.getName()))) {
                            continue;
                        }
                        if (!HiddenAccess.unhide(hc)) {
                            hiddenFailed++;
                            continue;
                        }
                        hiddenTargets++;
                        try {
                            HiddenClassWatch.noteProcessed(hc);
                        } catch (Throwable ignored) {
                        }
                    }
                    readyHits.add(hc);
                }
                hits = readyHits;
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            if (hits.isEmpty()) {
                AgentLog.info("封印急救：名单更新 " + changed.size() + " 条，但暂无已加载的命中类（对之后加载的类自动生效）"
                        + (hiddenTargets > 0 || hiddenFailed > 0 ? "｜隐藏类解锁成功=" + hiddenTargets
                        + "/失败=" + hiddenFailed : ""));
                return;
            }
            // 4) 立即重写（走 retransformBatch：整批不行就逐个）
            // 【修715】分批：11-15 09:5x 局热重载一次命中 34 个类（重写 25 个），retransform 是 STW 级操作，
            //   单波 25 个类会把服务端 tick 拖到秒级（该局 Can't keep up 从 2s 涨到 26s）。
            //   这里每批最多 12 个、批间 800ms，避免一次把主线程按住。
            final int perBatch = 12;
            int ok = 0;
            int total = hits.size();
            int batches = 0;
            for (int i = 0; i < total; i += perBatch) {
                int end = Math.min(total, i + perBatch);
                batches++;
                try {
                    ok += RetrofitExec.batch(inst, new java.util.ArrayList<Class<?>>(hits.subList(i, end)));
                } catch (Throwable t) {
                    AgentLog.warn("[修715 分批重写] 第 " + batches + " 批异常：" + t);
                }
                if (end < total) {
                    try {
                        Thread.sleep(800L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            AgentLog.info("封印急救：名单更新 " + changed.size() + " 条 → 已立即重写 " + ok + "/" + hits.size()
                    + " 个已加载类（分批 " + batches + " 批；删除的条目 = 当场恢复）"
                    + (hiddenTargets > 0 || hiddenFailed > 0 ? "｜隐藏类解锁成功=" + hiddenTargets
                    + "/失败=" + hiddenFailed : ""));
        } catch (Throwable t) {
            AgentLog.warn("封印急救异常：" + t);
        }
    }

    public static void premain(String args, Instrumentation inst) { AgentBoot.start(args, inst); }
    static void startInternal(String args, Instrumentation inst) { AgentBoot.stage(1);
        // 不按具体第三方模组/类名做首载定向改写；统一走通用拦截与结构判据。
        // 【修693 启动卫生】默认禁止“自 attach”：
        //   外部模组 6.0.0 的 ImmediateWindowProvider 在 IWP 阶段 attach 自己的 agent；
        //   HotSpotVirtualMachine 在首次 attach 时读 jdk.attach.allowAttachSelf，premain 里
        //   抢在它之前置 false 就能把这条“运行时注入 agent”的路关掉（用户显式设 true 时不覆盖）。
        //   更强的一档是启动参数 -XX:+DisableAttachMechanism（连外部 attach 一起关，需按 FCL 兼容性决定）。
        try {
            if (System.getProperty("jdk.attach.allowAttachSelf") == null) {
                System.setProperty("jdk.attach.allowAttachSelf", "false");
                AgentLog.info("[修693 启动卫生] jdk.attach.allowAttachSelf=false（禁止自 attach；"
                        + "如需盟友自 attach，请在启动参数显式设 true）");
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            BytecodeEditor.resetFieldAudit(); // 【CR88f · A-9】新局清空读写台账
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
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
            BOOT_CFG = cfg;  // 【修952b】启动 ⇒ 记快照
            // 【修1024 P0-3】安全键下限：启动即拍快照（运行期直写安全键 ⇒ 下一次 cfg()/liveCfg() 还原）
            try {
                SecurityFloor.arm(cfg);
            } catch (Throwable t) {
                AgentLog.count("silent:securityFloor");
            }
            // 【修1024 A7】mod/agent 档位对账（两侧不同步时取更保守的一档，并把分叉写进日志）
            try {
                TierAlign.reconcile(cfg);
            } catch (Throwable t) {
                AgentLog.count("silent:tierAlign");
            }
            AgentBoot.stage(2);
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
            // 【修994】启动留证：环境指纹（一次）＋ 模块基线巡检（30s diff，只记账）
            try {
                BootFingerprint.writeOnce();
            } catch (Throwable ignored) {
                AgentLog.count("silent:BootFingerprint");
            }
            try {
                ModuleMapWatch.start(cfg);
            } catch (Throwable ignored) {
                AgentLog.count("silent:ModuleWatch");
            }
            AgentLog.setQuietRewrite(cfg.quietRewriteLogs); // 【第32轮修208】简洁日志
            AgentLog.info("===== TerminalBane agent 启动（第31轮修15 · 调用点修复 + 反注入） =====");
            // 【修699】agent 身份：FCL 可能加载私有目录里的旧副本；没有这一行就无法证明“装的是哪份 jar”。
            try {
                java.security.CodeSource cs = TBAgent.class.getProtectionDomain().getCodeSource();
                String loc = (cs == null || cs.getLocation() == null) ? "?" : cs.getLocation().toString();
                AgentLog.info("[修699] agent jar=" + loc);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            try { AgentWarmup.warmAllAndTrace(); } catch (Throwable t) { AgentLog.count("silent:TBAgent"); } // 【修742】注册 transformer 前预加载（transform 内首次加载类=死锁，docs/123）
            // 【修513 · 车45I】对手日志降噪层：**极早**接线（log4j 初始化之前）——把外部模组的循环刷屏
            //（`gate transform 异常(放行原字节)` / `…gate/SelfProof` CNFE / `[外部防护日志]`）
            //  匹配即丢打印、只计数，周期出汇总行。见 {@link LogNoiseFilter} 头注。
            try {
                LogNoiseFilter.start();
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            // 【第32轮修256】临终遗言+心跳落盘：先分清「被杀/自退/native崩」（修255 闪退复盘缺证据的教训）
            try {
                LastGasp.init();
                // 【修1108 内存哨兵】无栈突死的定量取证：10s 采样堆/Metaspace，心跳行带 mem=，
                //   ≥80% 报警；给 BootStallDump 的全栈快照提供内存防线（12-04 21:58 局死因复盘）
                MemorySentry.start();
                // 【修626-G】动作台账 + 会话生死标记 + 自适应熔断（可归因化第一档）：
                //   启动即判"上次是干净退出还是硬终止"，硬终止则用 hb.txt 的 mtime 逼近死亡时刻，
                //   把死亡前 30s 内的我方动作点名，并在同一标签累计 2 次后熔断它。
                ActionLedger.beginSession("agent");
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
                    + " | " + BytecodeEditor.fieldGuardSummary()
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
                AllyMods.load(cfg);     // 【修662】盟友 mod 名单（用户点名"别拦它" ⇒ 一个字节都不改）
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
            if (!AgentStartupAudit.swordModPresent(cfg)) {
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
            // 必须等 `INST_REF.set(inst)`（以及 transformer 注册）之后才能调用。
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
            //   ClassFileTransformer ⇒ 外部模组 ForeverTransformer 的"实现接口即拒载"打不到我们）
            // 【修736 · P0-2】外壳优先用**隐藏类**（{}HiddenTransformer）：外部模组 的
            //   InterceptorNeutralizer 按"实现了 ClassFileTransformer"找目标、对已加载实现类
            //   retransform；隐藏类不进 getAllLoadedClasses、isModifiableClass 恒 false、
            //   不过 ClassFileLoadHook ⇒ 那条链根本看不到外壳。JDK 不支持时自动退回动态代理。
            java.lang.instrument.ClassFileTransformer reg = TransformerHeal.build(transformer);
            TRANSFORMER_PROXY = reg;
            if (reg == null) {
                AgentLog.error("[修417 代理] 包装 transformer 失败，agent 无法生效", null);
                return;
            }
            // 【修626-BJ · 1】★真·零干预★：安全模式下**根本不装 transformer** ——
            //   比"装了但每次都返回 null"更彻底（连"变换器自身的 bug"这条风险都为零）。
            if (cfg.safeMode) {
                AgentLog.warn("==================================================================");
                AgentLog.warn("[修626-BJ 安全模式] safeMode=true ⇒ **不安装干预 transformer**：");
                AgentLog.warn("  字节层零干预（不封印/不剥覆写/不改调用点/不吞 exit/不拦线程）；");
                AgentLog.warn("  保留：台账、开箱自检、A1/A2 自证、日志预算 —— 只观测，不动手。");
                AgentLog.warn("  要恢复干预：把 safeMode 改成 false（或在界面档位页选②标准）后重启。");
                AgentLog.warn("==================================================================");
                // 【修671】安全模式下**仍然装一个「只做重入修复」的变压器**。
                //   为什么破例：修670 的重入修复不是"打对手"，是把对手的类修正到能正常工作
                //   （把「先写后读同一静态字段」改成本地槽读取，等长、栈效果相同）。
                //   实证（17:43 局）：safeMode=true 时自证行是「重入修复=0类/0点」，
                //   紧接着照旧 wrong name 崩 ⇒ 写了却永远没机会跑。
                //   本变压器不做任何封印/哑火/调用点改写，安全模式的承诺完整保留。
                if (cfg.safeModeRepair) {
                    try {
                        java.lang.instrument.ClassFileTransformer repairOnly =
                                TransformerProxy.wrap(new RepairOnlyTransformer());
                        if (repairOnly != null) {
                            boolean rt671 = false;
                            if (inst.isRetransformClassesSupported()) {
                                try {
                                    inst.addTransformer(repairOnly, false);   // 不需要 retransform：只处理首载
                                    rt671 = true;
                                } catch (Throwable t) {
                                    AgentLog.count("silent:TBAgent");
                                }
                            }
                            if (!rt671) {
                                inst.addTransformer(repairOnly, false);
                                rt671 = true;
                            }
                            TRANSFORMER_PROXY = repairOnly;
                            AgentLog.warn("[修671 安全模式修复变压器] 已安装 ⇒ **只做重入修复**"
                                    + "（不封印/不剥覆写/不改调用点/不吞 exit/不拦线程）；关法：safeModeRepair=false");
                        }
                    } catch (Throwable t) {
                        AgentLog.warn("[修671 安全模式修复变压器] 安装失败（退回纯观测）：" + t);
                    }
                } else {
                    AgentLog.warn("[修671 安全模式修复变压器] safeModeRepair=false ⇒ 连重入修复也不做（纯观测）");
                }
                return;
            }
            AgentBoot.stage(3);
            boolean retransformable = false;
            // 【20261225 · 隐藏类自救核心】捕获 CFT 必须**先于主外壳**注册：
            //   JVMTI 的 CFT 按注册顺序回调；捕获器排在主外壳之前才能看到 redefine 进去的原始字节，
            //   不被主外壳的自我基线还原/自保护返回的基线盖掉。安全模式/未检测到 mod/未生效分支
            //   已在上方 return，不会走到这里。
            java.lang.instrument.ClassFileTransformer hiddenSelfCapture = null;
            if (inst.isRetransformClassesSupported()) {
                try {
                    hiddenSelfCapture = new HiddenSelfCapture();
                    inst.addTransformer(hiddenSelfCapture, true);
                } catch (Throwable t) {
                    hiddenSelfCapture = null;
                    AgentLog.warn("[隐藏类·自救核心] 捕获 CFT 注册失败（将不启动隐藏自救核心）：" + t);
                }
                try {
                    inst.addTransformer(reg, true);
                    retransformable = true;
                } catch (Throwable t) {
                    AgentLog.warn("以 canRetransform=true 注册失败：" + t + " → 退化为普通 transformer");
                }
            }
            if (!retransformable && hiddenSelfCapture != null) {
                try {
                    inst.removeTransformer(hiddenSelfCapture);
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
                hiddenSelfCapture = null;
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
            INST_REF.set(inst);
            // 【20261226 · 学 某外部实现 的 Mixin 配置面自保】MixinConfigGuard：
            //   打开 Mixin 模块（只 opens 到本 agent/系统/游戏加载器 unnamed module 及 TB mod 模块），
            //   周期核验 terminalbane.mixins.json 是否还在 Mixins.getConfigs() 与 MixinProcessor 的
            //   configs/pendingConfigs 中；被摘只重插自己，不删/不改别人的配置；daemon 线程，状态写
            //   System property terminalbane.mixinGuard.agent 供 mod 的 MixinSelfGuard 显示/协同。
            //   放在 INST_REF 就绪后尽早启动（不等其它守护线程）；失败被吞，不影响启动。
            try {
                MixinConfigGuard.start(inst);
            } catch (Throwable t) {
                AgentLog.count("silent:MixinConfigGuard.start");
            }
            // 【修1284】隐藏类外壳收不到 retransformClasses 回调（本机 JDK 17 实测）：
            //   主外壳是隐藏类时，另挂一个普通类重转换桥（只转发重转换回调；首载仍走外壳）。
            try {
                if (retransformable && TransformerHeal.isHardened(reg)) {
                    RETRANSFORM_BRIDGE = new RetransformBridge();
                    inst.addTransformer(RETRANSFORM_BRIDGE, true);
                    AgentLog.info("[修1284 重转换桥] 已注册普通重转换桥（隐藏类外壳收不到 retransform 回调；"
                            + "重转换/补课/拆守护/心跳探针改由它转发）");
                } else if (!TransformerHeal.isHardened(reg)) {
                    AgentLog.info("[修1284 重转换桥] 主外壳=" + TransformerHeal.describe(reg)
                            + "（普通 transformer，可收重转换回调，无需桥）");
                }
            } catch (Throwable t) {
                RETRANSFORM_BRIDGE = null;
                AgentLog.warn("[修1284 重转换桥] 注册失败（重转换通道可能仍空转）：" + t);
            }
            // 【20261224 改血读锁】健康 getter 入口闸：**独立、可重转换** CFT，注册在主 transformer / 重转换桥之后。
            //   【20261224 内联】主变换在 BanePipeline 最终字节产出点（登记基线/封印/native 钉住之前）也内联调用
            //   同一套纯处理 ⇒ 主变换自己的输出永远带闸+调用点改写（即使主回调排在独立 CFT 之后、或被顺序战漏判）。
            //   独立 CFT 保留为兜底：只处理主变换没改的类（policy 放行/早退 return null 的类），只看方法签名，
            //   首载/重转换都拿到回调；入口闸插在第一条指令（Cutter 尾钩盖不住）。
            try {
                java.lang.instrument.ClassFileTransformer healthReg =
                        TransformerProxy.wrap(new HealthGetterShield());
                if (healthReg != null) {
                    boolean healthRt = false;
                    if (retransformable && inst.isRetransformClassesSupported()) {
                        try {
                            inst.addTransformer(healthReg, true);
                            healthRt = true;
                        } catch (Throwable t) {
                            AgentLog.count("silent:TBAgent");
                        }
                    }
                    if (!healthRt) {
                        try {
                            inst.addTransformer(healthReg, false);
                        } catch (Throwable t) {
                            AgentLog.warn("[20261224 血读闸门] 健康 getter 闸 transformer 注册失败：" + t);
                            healthReg = null;
                        }
                    }
                    if (healthReg != null) {
                        HEALTH_GETTER_TRANSFORMER = healthReg;
                        AgentLog.info("[20261224 血读闸门] 健康 getter 入口闸 transformer 已注册（retransform="
                                + healthRt + "，开关 healthGetterShield=" + cfg.healthGetterShield
                                + "；主变换出口内联 + 独立 CFT 兜底；命中 LivingEntity / 第三方健康 getter 覆写）");
                    }
                } else {
                    AgentLog.warn("[20261224 血读闸门] 健康 getter 闸 transformer 包装失败（未注册）");
                }
            } catch (Throwable t) {
                AgentLog.warn("[20261224 血读闸门] 健康 getter 闸 transformer 注册异常：" + t);
            }
            // 【20261225 · 隐藏类自救核心】在主外壳、重转换桥、血闸都已注册且 INST_REF 已赋值后启动：
            //   核心 HiddenSelfCore 只以密文存在（com/terminalbane/enc/e4.enc），由 HiddenSelfGuard
            //   解密并用 Lookup.defineHiddenClass 定义成隐藏类；后台线程每约 20s 用捕获 CFT 核对
            //   已监控类 + 重挂被摘的关键 CFT（详见 docs/hidden-selfguard-agent-20261225.md）。
            try {
                if (retransformable && hiddenSelfCapture != null) {
                    boolean hiddenSelfOk = HiddenSelfGuard.start(inst,
                            new java.lang.instrument.ClassFileTransformer[]{
                                    reg, RETRANSFORM_BRIDGE, HEALTH_GETTER_TRANSFORMER},
                            hiddenSelfCapture);
                    if (!hiddenSelfOk) {
                        AgentLog.warn("[隐藏类·自救核心] 未启动（原因见上一行；不影响 agent 主流程）");
                    }
                } else if (!retransformable) {
                    AgentLog.info("[隐藏类·自救核心] JVM 不支持可重转换 transformer ⇒ 不启动");
                }
            } catch (Throwable t) {
                AgentLog.warn("[隐藏类·自救核心] 启动异常（不影响 agent）：" + t);
            }
            // 【修896】★ByteSelfProof 也要拿到 Instrumentation★
            //   17:24/19:20 两局各 4 条「[修633 保活] 运行期字节读不到」，
            //   修895 把原因打出来后真相是：`Instrumentation=null（未以 -javaagent 装入？）`。
            //   实际 agent 明明装上了（transformer 全在跑），只是 ByteSelfProof 的句柄从来没人赋值
            //   ⇒ 保活自证永远是"未定"。这里补上（只赋一次，幂等）。
            try {
                ByteSelfProof.setInstrumentation(inst);
                try {
                    ByteSelfProof.startupSweep(inst);
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            } catch (Throwable t) {
                AgentLog.count("silent:byteSelfProofInit");
            }
            AgentBoot.stage(4);
            AUDIT = buildAudit();
            AgentLog.info("启动参数审计：" + AUDIT);
            AgentStartupAudit.auditJavaAgents(AUDIT, KNOWN_AGENTS);
            // 【修355-W22】JVM / 启动器层参数审计：发现「关键资源参数被削弱」（MaxMetaspaceSize/Xmx/压缩类指针/Attach）
            try {
                JvmArgAudit.run();
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            AgentStartupAudit.auditTransformServices(cfg); // 【车D-3】自跳服务审计（mods jar 里的 ModLauncher 服务）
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
                                java.lang.instrument.Instrumentation in = instRaw();
                                java.lang.instrument.ClassFileTransformer p = proxyRef();
                                if (in == null || p == null) {
                                    continue;
                                }
                                in.removeTransformer(p);
                                in.addTransformer(p, true);
                                // 【20261224 · 顺序战补洞】启动 60s 重排窗口每 600ms 把主 proxy 移到末位；
                                //   血读闸门必须继续排在主回调之后（否则重转换时又是 health→main 的旧洞）。
                                try {
                                    ensureHealthAfterMain(in, "reorder-window");
                                } catch (Throwable ignored) {
                                    AgentLog.count("silent:healthGetOrder");
                                }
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
            // ① 表哑火【修300/301】（内部要 retransform 命中类；原接线点必须在句柄赋值 + transformer 注册之后）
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
                        TransformerEvictor.evictAll(instRaw(), false);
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
            // 【修1293】native JVMTI 桥：能挂就挂（只观测：回调计数 + 关注前缀的类字节落盘），
            //   挂不上（Android 拒绝加载/能力加不上）只写一行 detail，纯 Java 路径完全不变。
            try {
                NativeBridge.ensureLoaded();
            } catch (Throwable t) {
                AgentLog.count("silent:NativeBridge.init");
            }
            // 【20261225】隐藏类低频周期兜底：隐藏类首载不走 CFLH ⇒ allReturnAuto 打开后才 define 的
            //   隐藏类不会被管线自动处理；由后台看门狗（3s/轮，仅开关/目标开启时工作）补上。
            try {
                HiddenClassWatch.startOnce();
            } catch (Throwable t) {
                AgentLog.count("silent:HiddenClassWatch.init");
            }
            // 【20261224】Mixin 引擎盾：在 Mixin 引擎类加载前，把上游原版字节预钉进 native CFLH 的
            //   pin 表；之后任何 Java CFT（对手的 Mixin 白名单 / 引擎中和等）改这些类，原生回调都顶回原版。
            //   必须在 premain 早期做（此时对手 agent 还没 attach、Mixin 引擎还没加载）。
            try {
                MixinEngineShield.prePin(cfg);
            } catch (Throwable t) {
                AgentLog.count("silent:MixinEngineShield.prePin");
            }
            startNativeAudit(cfg); // 【第32轮修213】已加载原生库（.so）审计
            startCoremodWatch(); // 【修386-W43/W38】coremod/服务注册表实名 + 封印生效复核
            // 【修274】运行期注入巡检+retransform 自愈（GameAfterRendererTransformer addMethod 型注入专杀）
            // 【修469 · 车6 · 启动期静默】它会 retransform ⇒ 延后到就绪后回放。
            BootQuiet.defer(new Runnable() {
                public void run() {
                    try {
                        InjectSweep.start(instRaw(), CFG);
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
                        HeldExempt.startRestore(instRaw(), CFG);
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

    /**
     * 【修1024 A1/A2】轻量哨兵检查（每 heartbeatQuickMs 一次）：retransform {@link Heartbeat}，
     * 回调增量 != 1 时**立即**重挂并再用一次哨兵自证"回调恢复"，绝不把"addTransformer 没抛异常"当成功。
     *
     * @return true = 本轮发现过异常（已尝试自愈；是否真恢复看日志/台账）
     */
    private static boolean quickHeal(Instrumentation in) {
        try {
            if (in == null || !gameReadyConfirmed()) {
                return false;
            }
            if (BootQuiet.enabled && !BootQuiet.done()) {
                return false;
            }
            long nowMs = TrustedClock.monoMillis();
            // 【修1031】退避门：对手（2.6 实测）一旦把 CFLH 打哑，2s 一次的 retransform+重挂会变成
            //   "重试风暴"（本局 194 次/12 分钟，伴服务端 tick 停摆 16s）。失败后指数退避，别拿主线程陪跑。
            if (HB_NEXT_TRY_MS > nowMs) {
                return false;
            }
            // 【修1031】连续 ≥8 次重挂都自证无效 ⇒ 判定本轮 CFLH 不可恢复：停止 retransform，
            //   只保留窗口计量 + 60s 一次留证（A2 自检/状态页会显示 CFLH 死，不再假称自愈）。
            // 【修1050】审查 P1-16：**健康态降频**。
            //   旧实现每 2s 无条件 retransformClasses(Heartbeat.class) ⇒ 手机上持续的 STW/去优化抖动，
            //   还会连带跑对手 agent 的 transform。现在：健康态 30s 一次真检；一旦自证失败（streak>0）
            //   立刻回到 2s 高频，保证"真出问题时发现得够快"。
            if (HB_FAIL_STREAK.get() == 0L && nowMs - HB_LAST_QUICK_MS < 30000L) {
                return false;
            }
            // 【修1097】通道判死后，本快检从 2s/30s 一律降到 5 分钟一次：
            //   12-03 局 194 次重试/12 分钟全是空转，每一次都是一次 STW。
            //   判死期间只做"恢复探测"，不再拿主线程陪跑。
            if (RtHealth.dead() && HB_MISS_SINCE > 0L
                    && nowMs - HB_LAST_QUICK_MS < RtHealth.DEAD_PROBE_MS) {
                return false;
            }
            HB_LAST_QUICK_MS = nowMs;
            // 【20261224 · 外来自 attach 代理防御】心跳线程里做运行时中性化 + 门禁自证（内部 12s 节流、不触发类加载）
            try {
                ForeignCftDefense.sweep(in, liveCfg());
            } catch (Throwable ignored) {
                AgentLog.count("silent:foreignCftDefense");
            }
            // 【20261224 · 回响对等】快检里也检测 echo 开关变化（FML/模型热重转换、clinit/字段候选重转换、循环守卫）
            try {
                EchoIntercept.maintain(in, liveCfg());
            } catch (Throwable ignored) {
                AgentLog.count("silent:EchoIntercept");
            }
            if (HB_FAIL_STREAK.get() >= 8L) {
                long wGiveUp = HB_MISS_SINCE > 0L ? Math.max(0L, nowMs - HB_MISS_SINCE) : 0L;
                if (nowMs - HB_LAST_LOG_MS > 60000L) {
                    HB_LAST_LOG_MS = nowMs;
                    AgentLog.warn("[修1031 快检] 连续 " + HB_FAIL_STREAK.get()
                            + " 次重挂后回调仍未恢复 ⇒ 判定 CFLH 本轮不可恢复，转 60s 低频探测（空窗已 "
                            + wGiveUp + "ms；mod 侧防线仍在，agent 侧封印/调用点规则本轮不可用）");
                    ActionLedger.record("heartbeatGiveUp", "空窗=" + wGiveUp + "ms（CFLH 不可恢复）");
                }
                // 【修1083】放弃态 ≠ 死门：12-02 局实锤——streak≥8 后本分支恒 return false，
                //   HB_FAIL_STREAK 再无人清零 ⇒ **哨兵探测永久停摆**；而同一局末尾
                //   [断链·补课] 回调=880 证明回调面实际已恢复（对手只消化哨兵类）。
                //   改为每 60s 仍探测一次（下一个 HB_NEXT_TRY_MS 兜住频次）；回调一旦恢复，
                //   下面的正常流程会清 streak，防线自动复活。
                HB_NEXT_TRY_MS = nowMs + 60000L;
            }
            long before = Heartbeat.beats;
            try {
                in.retransformClasses(Heartbeat.class);
            } catch (Throwable rt) {
                HB_FAIL_STREAK.incrementAndGet();
                HB_NEXT_TRY_MS = TrustedClock.monoMillis() + 60000L;
                AgentLog.throttled("hb-quick-rt", "[修1031 快检] retransform 不可用（60s 退避）：" + rt);
                return false;
            }
            Thread.sleep(50L);
            long delta = Heartbeat.beats - before;
            if (delta == 1L) {
                Heartbeat.lastSelfTest = 0;
                HB_FAIL_STREAK.set(0L);   // 【修1031】回调恢复 ⇒ 清退避
                HB_NEXT_TRY_MS = 0L;
                RtHealth.noteOk();        // 【修1097】通道自证活着
                return false;
            }
            Heartbeat.lastSelfTest = 1;
            Heartbeat.selfMiss.incrementAndGet();
            RtHealth.noteNoop("Heartbeat 哨兵未回调");
            long t0 = TrustedClock.monoMillis();
            if (HB_MISS_SINCE == 0L) {
                HB_MISS_SINCE = t0;
            }
            if (delta > 1L) {
                // 【20261224】不再无条件 removeTransformer(proxyRef())：隐藏外壳 + RetransformBridge 双通道转发
                //   也会让 beats +2（本机实测），旧逻辑把唯一的主外壳删掉，ensureLast 再重挂 ⇒ 30s 自伤循环。
                //   只有名录里真有多份同一外壳才去重；单份时保留主外壳，落入下方重挂/自证路径。
                int copies = TransformerEvictor.countOf(in, proxyRef());
                AgentLog.warn("[修1024 快检] 哨兵重复回调 " + delta + " 次（名录中主外壳 " + copies + " 份）⇒ "
                        + (copies > 1 ? "确认重复注册，去重一份" : "非重复注册（疑主外壳+重转换桥双通道转发）；保留主外壳并继续自愈"));
                if (copies > 1) {
                    try {
                        in.removeTransformer(proxyRef());
                    } catch (Throwable t) {
                        AgentLog.count("silent:TBAgent");
                    }
                    return true;
                }
                // copies <= 1：不删主外壳，继续走下面的 ensureLast/自证
            }
            boolean recovered = false;
            try {
                // 【修1084】重挂失败 ≠ 只能干等：12-02 局实锤——对手周期性哑化 CFLH（修461 累计 3 次），
                //   而车45DT 自 attach 后 L2 补课 43/43 成功 ⇒ **attach 就是解毒剂**。
                //   快检重挂无效（streak≥1）时也走自 attach（5s 节流），不再只依赖 30s 自保巡检。
                if (HB_FAIL_STREAK.get() >= 1L && nowMs - HB_LAST_ATTACH_MS >= 5000L) {
                    HB_LAST_ATTACH_MS = nowMs;
                    try {
                        SelfAttach.install(liveCfg());
                    } catch (Throwable ignored) {
                        /* 允许：attach 不可用只计日志，走原重挂路径 */
                    }
                }
                TransformerEvictor.ensureLast(in, proxyRef());
                ensureHealthAfterMain(in, "quickHeal");
                // 【修1096】addTransformer 不去重：同一实例加 N 次会被回调 N 次。
                //   12-03 局快检每轮都重挂，同一 proxy 在管道里累积到 19 份；
                //   一旦回调恢复就会一次跑 19 遍（且 removeTransformer 一次只删一份）。
                //   名录里已 ≥2 份时不再加，只做哨兵自证。
                if (!duplicateRegistered(in)) {
                    in.addTransformer(proxyRef(), true);
                    ensureHealthAfterMain(in, "quickHeal-add");
                }
                recovered = verifySentinel(in);
            } catch (Throwable t) {
                AgentLog.count("silent:TBAgent");
            }
            long w = HB_MISS_SINCE > 0L ? Math.max(0L, TrustedClock.monoMillis() - HB_MISS_SINCE) : 0L;
            if (recovered) {
                HB_MISS_SINCE = 0L;
                HB_FAIL_STREAK.set(0L);   // 【修1031】
                HB_NEXT_TRY_MS = 0L;
                RtHealth.noteOk();        // 【修1097】
                HB_WINDOWS.incrementAndGet();
                HB_WINDOW_TOTAL_MS.addAndGet(w);
                long mx = HB_WINDOW_MAX_MS.get();
                if (w > mx) {
                    HB_WINDOW_MAX_MS.compareAndSet(mx, w);
                }
                HEAL_OK.incrementAndGet();
                AgentLog.warn("[修1024 快检] 哨兵未命中 ⇒ 已重挂并**自证回调恢复**（空窗 ≤" + quickWindowMs(w)
                        + "；累计 selfMiss=" + Heartbeat.selfMiss.get() + "）");
                ActionLedger.record("heartbeatQuickHeal", "空窗=" + w + "ms");
            } else {
                HEAL_NO_EFFECT.incrementAndGet();
                long streak = HB_FAIL_STREAK.incrementAndGet();
                long backoff = Math.min(60000L, 2000L << Math.min(4L, streak - 1L)); // 2/4/8/16/32/60s
                HB_NEXT_TRY_MS = TrustedClock.monoMillis() + backoff;
                long nowLog = TrustedClock.monoMillis();
                if (HB_LAST_LOG_MS == 0L || nowLog - HB_LAST_LOG_MS > 30000L) {
                    HB_LAST_LOG_MS = nowLog;
                    AgentLog.warn("[修1031 快检] 哨兵未命中且重挂后**回调仍未恢复**（空窗已 " + w + "ms，第 "
                            + streak + " 次）⇒ 不算自愈成功；退避 " + backoff + "ms 后再试"
                            + (streak >= 8L ? "（已达放弃线：下一轮起转 60s 低频探测，不再每轮重挂）" : ""));
                    ActionLedger.record("heartbeatQuickHealFail", "空窗=" + w + "ms 第" + streak + "次");
                }
            }
            return true;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Throwable t) {
            AgentLog.count("silent:TBAgent");
            return false;
        }
    }

    /** 【修1024 A1】再打一次哨兵，确认"回调真的恢复"（true = beats 恰好 +1）。 */
    private static boolean verifySentinel(Instrumentation in) {
        try {
            long b = Heartbeat.beats;
            in.retransformClasses(Heartbeat.class);
            Thread.sleep(50L);
            return Heartbeat.beats - b == 1L;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String quickWindowMs(long w) {
        return w + "ms";
    }

    private static String quickPeriodHint() {
        try {
            AgentConfig c = CFG;
            return (c == null ? 2000L : c.heartbeatQuickMs) + "ms";
        } catch (Throwable t) {
            return "2000ms";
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
                    // 【修1024 A2】快检周期：两次"重维护心跳"之间插入轻量哨兵检查（默认 2s，≥1s/≤10s）。
                    final long quick = Math.max(1000L, Math.min(10000L, (long) c.heartbeatQuickMs));
                    while (true) {
                        try {
                            // 【修1024 A2】分片睡眠：把 30s 的"发现空窗"压到 ≤quick（默认 2s）。
                            long slept = 0L;
                            while (slept < interval) {
                                long chunk = Math.min(quick, interval - slept);
                                Thread.sleep(chunk);
                                slept += chunk;
                                long tq = TrustedClock.monoMillis();
                                if (tq - LAST_QUICK_HEAL < quick - 100L) {
                                    continue;
                                }
                                LAST_QUICK_HEAL = tq;
                                quickHeal(instRaw());   // 【修1024 A1/A2】轻量哨兵 + 立即重挂 + 回调自证
                            }
                            Instrumentation in = instRaw();
                            if (in == null) {
                                continue;
                            }
                            // 【修1024 P0-3】重维护轮也跑一次安全键完整比对（名单内容级）
                            try {
                                AgentConfig live = CFG;
                                if (live != null && live.securityFloor) {
                                    SecurityFloor.checkFull(live);
                                }
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:securityFloor");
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
                            try {
                                ensureHealthAfterMain(in, "heartbeat");
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            // 【修427】保活：每轮（内部 30s 节流）「自身字节自愈 + 线程存活核对」
                            // 【修1100】★判死期让路★
                            //   12-03 局实证：18:54 判死后，本循环仍每 30s 做一次
                            //   KeepAlive.selfHeal → addTransformer → retransform(Heartbeat) ×2，
                            //   每次都是全局 STW。服务端 tick 在 19:01:24 掉到 1084ms、19:01:25
                            //   Can't keep up 4439ms，而 Prof 只看到 210ms（停顿在安全点里）。
                            //   判死期只保留 RtHealth 的 5 分钟单类探测；探测轮照常走完整链路。
                            if (RtHealth.dead() && !RtHealth.probeAllowed()) {
                                AgentLog.detail("hbDeadSkip",
                                        "[修1100 判死让路] 运行期通道已判死 ⇒ 本轮跳过 KeepAlive/哨兵 retransform"
                                                + "（只保留 5 分钟恢复探测）");
                                continue;
                            }
                            try {
                                KeepAlive.tick(in);
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            // 【20261224 · 外来自 attach 代理防御】每轮心跳（30s）扫一次：摘除/封住后 attach 的
                            //   独立 Instrumentation 的 CFT、重贴我方带闸字节、写门禁自证行（内部节流）。
                            try {
                                ForeignCftDefense.sweep(in, liveCfg());
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:foreignCftDefense");
                            }
                            // 【20261224 · 回响对等】检测 5 个 echo 开关变化：FML/模型目标热重转换；clinit/字段候选分批重转换；循环守卫采样
                            try {
                                EchoIntercept.maintain(in, liveCfg());
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:EchoIntercept");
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
                            //   卡在 `ModuleClassLoader.loadClass ← com.example.othermod.power.ClassFixer.transform`，
                            //   同刻 `modloading-worker-0 BLOCKED ← MixinLaunchPluginLegacy.handlesClass`
                            //   ⇒ mod loading 永不完成 ⇒ **进不去游戏**（且不产生崩溃报告）。
                            if (!gameReadyConfirmed()) {
                                // 【修1044】★就绪门死锁★：内存通道（markReadyInMemory）被 CallerGuard 拒时
                                //   READY_CONFIRMED 永远 false，而这里直接 continue ⇒ 文件通道（readyReason）
                                //   根本没机会被问 ⇒ 心跳永不 retransform ⇒ beats 永远 0 ⇒ mod 侧把 agent
                                //   判成"挂起"（12-01 局实证：beats=0 + 修434 判挂起 + 修928 全部返回 0）。
                                //   现在每轮心跳先补问一次就绪判据（文件/Forge/世界字段），问到了就开门。
                                try {
                                    String whyNow = readyReason();
                                    if (whyNow != null) {
                                        READY_CONFIRMED = true;
                                        BaneTransformer.retrofitReady = "已就绪（心跳补问｜" + whyNow + "）";
                                        AgentLog.info("[修1044 心跳补问] 就绪门由心跳打开：" + whyNow);
                                    }
                                } catch (Throwable ignored) {
                                    AgentLog.count("silent:TBAgent");
                                }
                            }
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
                                //   （对手：外部清理器.purgeTransformerManager / 外部启动拦截器 /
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
                                        ensureHealthAfterMain(in, "fastcheck");
                                        AgentLog.warn("[修457 抗摘] 哨兵未命中 ⇒ 已请求重挂我方 transformer"
                                                + "（累计 selfMiss=" + Heartbeat.selfMiss.get()
                                                + "；本次结果=" + TransformerEvictor.lastOrderNote
                                                + "；本类动作已限频 ≥30s）");
                                    } catch (Throwable ignored) {
                                        AgentLog.count("silent:TBAgent");
                                    }
                                } else {
                                    AgentLog.throttled("tba-457", "[修457 抗摘] 哨兵未命中（限频中：30s 内只计数、不重挂）"
                                            + "（累计 selfMiss=" + Heartbeat.selfMiss.get() + "）");
                                }
                            }
                            if (delta == 1L) {
                                // 【修1100】哨兵回调恢复 = 通道活着的硬证据。
                                //   旧实现这里只 continue，不调用 RtHealth.noteOk() ⇒ 一旦判死，
                                //   即使后面探测成功，dead 也永远不会解除（探测等于白做）。
                                RtHealth.noteOk();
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
                                // 【修736 · P0-1】自愈只顶回**委托**的字节，救不了"外壳被打空"：
                                //   外部模组 的 InterceptorNeutralizer 按"实现 ClassFileTransformer"这个
                                //   接口去挖空（并对已加载实现类补一次 retransform）—— 命中的正是外壳类。
                                //   所以这里先看外壳是不是隐藏类；不是就直接换一个新的隐藏类外壳，
                                //   而不是重挂同一个已经空转的实例（重挂它也不会开始改写字节）。
                                boolean rebuilt736 = false;
                                try {
                                    if (!TransformerHeal.isHardened(proxyRef())) {
                                        rebuilt736 = rebuildWrapper(in, "心跳哨兵未命中且外壳非隐藏类");
                                    }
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
                                    // 【修1096】同快检：名录里已 ≥2 份就不再 add，避免一局累积成 19 份。
                                    if (!rebuilt736 && !duplicateRegistered(in)) {
                                        in.addTransformer(proxyRef(), true);
                                        ensureHealthAfterMain(in, "heartbeat-add");
                                    }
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
                                    // 【修1024 A1】不再"注册成功=补回成功"：必须再打一次哨兵确认回调真的恢复。
                                    if (verifySentinel(in)) {
                                        HEAL_OK.incrementAndGet();
                                        AgentLog.throttled("hb-rereg",
                                                "[修333-W1] 我方 transformer 已重新注册，并**由哨兵自证回调恢复**"
                                                        + "（本次 " + w + "ms；累计 " + HB_WINDOWS.get()
                                                        + " 次/共 " + HB_WINDOW_TOTAL_MS.get() + "ms/最长 "
                                                        + HB_WINDOW_MAX_MS.get() + "ms）");
                                        ActionLedger.record("heartbeatHeal", "空窗=" + w + "ms");
                                    } else {
                                        HEAL_NO_EFFECT.incrementAndGet();
                                        AgentLog.warn("[修1024 自愈空转] 重新注册返回成功，但哨兵**仍未被回调**"
                                                + "（空窗已持续 " + w + "ms）⇒ 本次不算自愈成功（继续 fail-closed 重试）");
                                        ActionLedger.record("heartbeatHealNoEffect", "空窗=" + w + "ms");
                                    }
                                } catch (Throwable rt333) {
                                    // 原来这里是静默吞异常 ⇒ 「补不回来」这件事没人知道
                                    long stuck = HB_MISS_SINCE == 0L ? 0L
                                            : Math.max(0L, TrustedClock.monoMillis() - HB_MISS_SINCE);
                                    AgentLog.warn("[修333-W1] 重新注册失败：" + rt333
                                            + " ⇒ 下一轮心跳继续重试（已连续空窗 " + stuck + "ms，累计 "
                                            + HB_WINDOWS.get() + " 次）");
                                }
                            } else {
                                // 【20261224】与 quickHeal 同修：只有名录里真有多份主外壳才去重；
                                //   单份 delta>1（主外壳+重转换桥双通道转发）不得删唯一的主外壳。
                                int copies = TransformerEvictor.countOf(in, proxyRef());
                                AgentLog.warn("[心跳] 检测到 transformer 重复回调（delta=" + delta
                                        + "，名录中主外壳 " + copies + " 份）→ "
                                        + (copies > 1 ? "确认重复注册，去重一份" : "非重复注册；保留主外壳"));
                                if (copies > 1) {
                                    try {
                                        in.removeTransformer(proxyRef());
                                    } catch (Throwable ignored) {
                                        AgentLog.count("silent:TBAgent");
                                    }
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
            AgentLog.info("[心跳] 已启动：重维护每 " + interval + "ms、轻量快检每 "
                    + Math.max(1000L, Math.min(10000L, (long) c.heartbeatQuickMs))
                    + "ms（哨兵 Heartbeat；快检发现未命中会立即重挂并自证回调）");
        } catch (Throwable t) {
            AgentLog.warn("[心跳] 启动失败：" + t);
        }
    }
    // （第28轮修3后废弃：被注入钩子已改为 mod 域 HookBridge，agent 无需再同步 bootstrap Hooks。）

    /**
     * 【修1096】名录里我方已 ≥2 份 ⇒ 不再 add。
     *
     * <p>JDK 的 {@code TransformerManager.addTransformer} **不去重**（数组追加），
     * 同一实例加 N 次就会被回调 N 次。12-03 局心跳每 30s 重挂一次，
     * 同一 proxy 在管道里累积 19 份；对手一旦让 CFLH 恢复，就会一次跑 19 遍，
     * 而 {@code removeTransformer} 一次只删一份。这里把上限压到 2 份。
     */
    /**
     * 【20261224 · 血读闸门顺序战】确保 {@link HealthGetterShield} 的 CFT 排在我方主 transformer **之后**。
     *
     * <p><b>为什么必须</b>：主 transformer 里的剥覆写（OverrideStripper）在 retransform 时会把对手实体类
     * 的 getHealth/isDeadOrDying 方法体整段重写成“直调 super”（从 visitCode 重发、丢弃原方法体）。若血读闸门
     * 先跑，它在入口插的 tbHealthLocked 闸门会被随后的剥覆写覆盖 ⇒ 锁定目标又能从覆写 getHealth 读回假血
     * （日志实锤：BossEntity 改写 8 个方法为直调 super 后仍读回 190/285）。
     *
     * <p>【20261224 · 顺序战补洞】"主回调"不只是一个实例：首载/部分 retransform 走隐藏外壳 proxy
     * （{@code proxyRef()}），而 retransform 实际生效的是 {@code RETRANSFORM_BRIDGE}（隐藏外壳收不到
     * retransform 回调）。因此 health 必须排在**两者之后**：只要 health 名录序号 < max(main, bridge) 就
     * remove + add 到末尾；两者都不在名录才静默返回。
     *
     * <p>Trigger：每次 ensureLast 之后、心跳/快检直接重挂主 proxy 之后、启动 60s 重排窗口每次重排主 proxy 之后、
     * 重转换桥重新注册之后、以及 retrofit（retransform）之前。
     * 本方法用与 {@link TransformerEvictor} 相同的反射名录读法定位 health 与主回调的先后；若 health 在前
     * ⇒ remove + add 到末尾。读不到名录/主回调不在时静默返回，绝不抛异常影响主流程。
     */
    private static final Object HEALTH_ORDER_LOCK = new Object();
    private static java.lang.reflect.Method HEALTH_ORDER_READ_FIELD;
    private static java.lang.reflect.Method HEALTH_ORDER_COLLECT_INFOS;
    private static volatile long LAST_HEALTH_ORDER_NOTE_MS;

    private static Object healthOrderReadField(Object obj, String field) throws Exception {
        java.lang.reflect.Method m = HEALTH_ORDER_READ_FIELD;
        if (m == null) {
            synchronized (TBAgent.class) {
                m = HEALTH_ORDER_READ_FIELD;
                if (m == null) {
                    m = TransformerEvictor.class.getDeclaredMethod("readField",
                            Class.class, Object.class, String.class);
                    m.setAccessible(true);
                    HEALTH_ORDER_READ_FIELD = m;
                }
            }
        }
        return m.invoke(null, obj.getClass(), obj, field);
    }

    private static void healthOrderCollect(Object mgr, java.util.List<Object> entries) throws Exception {
        java.lang.reflect.Method m = HEALTH_ORDER_COLLECT_INFOS;
        if (m == null) {
            synchronized (TBAgent.class) {
                m = HEALTH_ORDER_COLLECT_INFOS;
                if (m == null) {
                    m = TransformerEvictor.class.getDeclaredMethod("collectInfos",
                            Object.class, java.util.List.class);
                    m.setAccessible(true);
                    HEALTH_ORDER_COLLECT_INFOS = m;
                }
            }
        }
        m.invoke(null, mgr, entries);
    }

    private static void healthOrderNote(String msg) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - LAST_HEALTH_ORDER_NOTE_MS >= 1500L) {
                LAST_HEALTH_ORDER_NOTE_MS = now;
                AgentLog.warn(msg);
            } else {
                AgentLog.count("healthGate:orderFix");
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:healthGetOrder");
        }
    }

    /** 返回 true = 本次做了重挂/顺序修正。 */
    static boolean ensureHealthAfterMain(Instrumentation inst, String why) {
        java.lang.instrument.ClassFileTransformer health = HEALTH_GETTER_TRANSFORMER;
        if (inst == null || health == null) {
            return false;
        }
        try {
            synchronized (HEALTH_ORDER_LOCK) {
                if (!TransformerEvictor.contains(inst, health)) {
                    inst.addTransformer(health, true);
                    long n = HealthGetterShield.ORDER_FIXES.incrementAndGet();
                    healthOrderNote("[20261224 血读闸门] 后置 CFT 不在管道名录 ⇒ 已重挂到末尾（"
                            + why + "；顺序修正累计=" + n + "）");
                    return true;
                }
                java.lang.instrument.ClassFileTransformer main = proxyRef();
                // 【20261224 · 顺序战补洞】重转换时真正执行主变换的是 RetransformBridge（隐藏外壳收不到
                //   retransform 回调；实机栈：BaneTransformer.transform ← RetransformBridge.transform）。
                //   所以"主回调"有两个提供者：proxyRef()（首载/某些 retransform）与 RETRANSFORM_BRIDGE。
                //   血读闸门必须排在**两者之后**；只盯 proxyRef 会在 bridge 落在闸门之后时漏判。
                java.lang.instrument.ClassFileTransformer bridge = RETRANSFORM_BRIDGE;
                if (main == null && bridge == null) {
                    return false;
                }
                java.util.List<Object> entries = new java.util.ArrayList<Object>();
                String[] mgrNames = {"mTransformerManager", "mRetransfomableTransformerManager",
                        "mRetransformableTransformerManager", "mRetransformerManager"};
                int mgrSeen = 0;
                for (int i = 0; i < mgrNames.length; i++) {
                    Object mgr = healthOrderReadField(inst, mgrNames[i]);
                    if (mgr == null) {
                        continue;
                    }
                    mgrSeen++;
                    healthOrderCollect(mgr, entries);
                }
                if (mgrSeen == 0 || entries.isEmpty()) {
                    return false;
                }
                int hidx = -1;
                int midx = -1;
                int bidx = -1;
                for (int i = 0; i < entries.size(); i++) {
                    Object info = entries.get(i);
                    Object t = healthOrderReadField(info, "mTransformer");
                    if (t == null) {
                        t = healthOrderReadField(info, "mRawTransformer");
                    }
                    if (t == health) {
                        hidx = i;
                    }
                    if (main != null && t == main) {
                        midx = i;
                    }
                    if (bridge != null && t == bridge) {
                        bidx = i;
                    }
                }
                if (hidx < 0) {
                    inst.addTransformer(health, true);
                    long n = HealthGetterShield.ORDER_FIXES.incrementAndGet();
                    healthOrderNote("[20261224 血读闸门] 后置 CFT 已不可见 ⇒ 已重挂到末尾（"
                            + why + "；顺序修正累计=" + n + "）");
                    return true;
                }
                int lastMain = Math.max(midx, bidx);
                if (lastMain < 0) {
                    return false; // 主回调（隐藏外壳/重转换桥）都不在名录：等 ensureLast 重挂后再校正
                }
                if (hidx < lastMain) {
                    inst.removeTransformer(health);
                    inst.addTransformer(health, true);
                    long n = HealthGetterShield.ORDER_FIXES.incrementAndGet();
                    healthOrderNote("[20261224 血读闸门] 管道顺序修正：血读闸门不在主回调之后"
                            + "（名录序号 health=" + hidx + "，main=" + midx + "，bridge=" + bidx
                            + "；会被剥覆写/还原覆盖入口闸）⇒ 已重挂到末尾（" + why
                            + "；顺序修正累计=" + n + "）");
                    return true;
                }
                return false;
            }
        } catch (Throwable t) {
            AgentLog.count("silent:healthGetOrder");
            return false;
        }
    }

    private static boolean duplicateRegistered(java.lang.instrument.Instrumentation in) {
        try {
            // 【20261224】旧实现 count(in)[1] >= 2 把“我方全部 transformer”（主外壳+桥+血读闸门+基线）都算进来 ⇒
            //   恒 >=2 ⇒ quickHeal-add / heartbeat-add 永不重挂主外壳。这里改为“主外壳同一实例是否已在名录”：
            //   已存在（≥1 份）就不再 add（addTransformer 不去重；真重复由 delta>1 且 countOf>1 的去重分支处理）；
            //   只有 0 份时才补挂一次。
            java.lang.instrument.ClassFileTransformer p = proxyRef();
            return p != null && TransformerEvictor.countOf(in, p) >= 1;
        } catch (Throwable t) {
            return false;   // 读不到名录 ⇒ 当作没注册，保持旧行为（宁可多挂一次，不可不挂）
        }
    }

    /** 【修417】取（必要时创建）注册用的外壳实例；【修736】懒创建时同样优先隐藏类。 */
    private static java.lang.instrument.ClassFileTransformer proxyRef() {
        java.lang.instrument.ClassFileTransformer p = TRANSFORMER_PROXY;
        if (p == null && TRANSFORMER != null) {
            p = TransformerHeal.build(TRANSFORMER);
            TRANSFORMER_PROXY = p;
        }
        return p;
    }

    /**
     * 【修736 · P0-1】重建 transformer 外壳并替换当前实例。
     *
     * <p>与 {@code KeepAlive.selfHeal} 的分工：那条修的是**委托**（从 agent jar 读原始字节 +
     * {@code redefineClasses} 顶回去），本方法修的是**外壳**。被"按实现接口挖空"打掉的是外壳 ——
     * 委托的字节完全正常，所以只做自愈永远救不回来。
     *
     * @param in   Instrumentation（心跳线程传入）
     * @param why  重建原因（写进日志，便于事后归因）
     * @return true = 已换上新外壳
     */
    static boolean rebuildWrapper(Instrumentation in, String why) {
        if (in == null || TRANSFORMER == null) {
            return false;
        }
        java.lang.instrument.ClassFileTransformer old = TRANSFORMER_PROXY;
        java.lang.instrument.ClassFileTransformer neu;
        try {
            neu = TransformerHeal.build(TRANSFORMER);
        } catch (Throwable t) {
            AgentLog.warn("[修736 外壳] 重建构建失败：" + t);
            return false;
        }
        if (neu == null || neu == old) {
            return false;
        }
        if (!TransformerHeal.swap(in, old, neu)) {
            return false;
        }
        TRANSFORMER_PROXY = neu;
        AgentLog.warn("[修736 外壳] 重建原因：" + why
                + " ⇒ 当前外壳=" + TransformerHeal.describe(neu)
                + "（累计 " + TransformerHeal.swaps() + " 次）");
        return true;
    }

    /** attach 方式（备用）。 */
    /**
     * 【修462】**进场期各守卫启动**（幂等）：premain 尾段调用一次；若被 {@code PremainEater} 类手法打断，
     * {@link PremainGuard} 会再调本方法把整段补做一遍。最后打尾标 {@link PremainGuard#markTail()}。
     */
    static void startSideGuards(final Instrumentation inst, final AgentConfig cfg) {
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
            DeepStackProbe.start(); // 【20261225】深度栈采样：复活/死亡/渲染/血量关键方法的只读观测
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            GcWatch.start(); // 【20261224 JVM 崩溃取证】GC 次数/耗时 + 各线程分配速率（只读观测）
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
            OrphanLoaderAudit.start(inst, cfg); // 【修690 D3】私生加载器审计（只读）
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            LaunchPipeGuard.start(inst, cfg); // 【修690 D2】TCL 方法体自证（只告警）
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        try {
            CriticalMethodBaseline.start(inst, cfg); // 【修690 D4】重点方法基线（只审计）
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

    /** 【20261224】主线程自愈脉冲：由 mod 的服务端 tick 每 500ms 调用（内部 1s 节流）。
     *  <p>回响 2.0.0 的 agent 每 200ms 扫杀非白名单线程、每 2s/5s 摘第三方 transformer；
     *  我方的 {@code tb-neutralizer} 等后台线程会被其线程清杀盯上。本方法跑在 Minecraft 主线程里
     *  （有 MC/Forge 栈帧，不会被其线程判据命中），只做两件轻事：
     *  <ol>
     *    <li>把被摘的我方 transformer 重挂并排回管道末位；</li>
     *    <li>若 {@code Neutralizer} 已启用，触发一轮针对点名目标 transformer 的中性化（内部再节流）。</li>
     *  </ol>
     *  返回摘要（供诊断/测试；mod 侧不依赖返回值）。 */
    public static String pulseAgentPresence() {
        try {
            Instrumentation in = instRaw();
            if (in == null) {
                return "no-inst";
            }
            AgentConfig cfg = CFG;
            if (cfg == null || !cfg.enabled) {
                return "disabled";
            }
            long now = System.currentTimeMillis();
            long last = LAST_AGENT_PULSE_MS;
            if (now - last < 900L) {
                return LAST_AGENT_PULSE;
            }
            LAST_AGENT_PULSE_MS = now;
            String note = "";
            try {
                TransformerEvictor.ensureLast(in, proxyRef());
                ensureHealthAfterMain(in, "pulse");
                String order = TransformerEvictor.lastOrderNote;
                if (order != null) {
                    note = order;
                }
                if (order != null && (order.contains("已重挂") || order.contains("不在名录") || order.contains("重挂抛异常"))) {
                    AgentLog.throttled("pulse-readd", "[20261224 主线程脉冲] 我方 transformer 被摘/被挤后已重挂：" + order);
                }
            } catch (Throwable t) {
                AgentLog.count("silent:pulse.ensureLast");
            }
            try {
                MixinEngineShield.ensurePinned();
            } catch (Throwable t) {
                AgentLog.count("silent:pulse.shieldPin");
            }
            try {
                int neu = Neutralizer.pulse(in, cfg);
                if (neu > 0) {
                    note = (note == null || note.length() == 0 ? "" : note + "｜") + "中性化=" + neu;
                }
            } catch (Throwable t) {
                AgentLog.count("silent:pulse.neutralizer");
            }
            // 【20261225 · 16:28 局性能止血】不再在主线程脉冲里调 HiddenClassWatch.tick()：
            //   全返回打开后它会每 3s 全量扫 17k+ 已加载类（含 10k+ 隐藏 lambda），实测把 AgentPulse
            //   从 0.3–0.8s/分推到 8.4→29.7s/分（单 tick 峰 6.5s）。专用守护线程
            //   terminalbane-hidden-watch 已独立按节拍扫描（MIN_PRIORITY），这里只留其它轻量自愈。
            LAST_AGENT_PULSE = note == null ? "" : note;
            return LAST_AGENT_PULSE;
        } catch (Throwable t) {
            return "err:" + t;
        }
    }

    /** 【修462】我方 transformer 代理引用（供阶梯自愈 L1 重挂用）。 */
    static java.lang.instrument.ClassFileTransformer proxyTransformer() {
        return proxyRef();
    }

    /** 【修1284】重转换桥保活：不在管道名录就重新注册（桥只在主外壳为隐藏类时存在）。 */
    static void ensureRetransformBridge(Instrumentation in) {
        try {
            java.lang.instrument.ClassFileTransformer b = RETRANSFORM_BRIDGE;
            if (in == null || b == null) {
                return;
            }
            if (TransformerEvictor.contains(in, b)) {
                return;
            }
            in.addTransformer(b, true);
            AgentLog.warn("[修1284 重转换桥] 不在管道名录（疑被摘除）⇒ 已重新注册");
            // 【20261224 · 顺序战补洞】桥刚被加到末尾 ⇒ 把血读闸门重新排到桥之后（retransform 的主回调是桥）。
            ensureHealthAfterMain(in, "retransform-bridge-readd");
        } catch (Throwable t) {
            AgentLog.count("silent:retransformBridge");
        }
    }

    public static void agentmain(String args, Instrumentation inst) {
        // 【第32轮修243 e5】我方 agent 被二次 attach ⇒ 记账告警（不熔断：证据弱，可能是用户重挂；
        // 攻防 #8 的真攻击是挂**别人的** agent —— 那个由运行期 attach-tell 扫描（Tripwire）兜）。
        AgentLog.warn("[修243 e5] 我方 agent 被二次 attach（agentmain 进入）⇒ 记账观察");
        // 【修299】幂等守卫（与 selfAttach 默认开配套）：已初始化 ⇒ **直接返回**，
        // 避免「二次 premain」重复注册 transformer / 重复起心跳与看门狗线程（副作用）。
        premain(args, inst);   // 幂等交给 premain 的 AGENT_STARTED CAS 门（原“三字段非空”判据非原子）
    }

    /**
     * 第31轮修12：主动反注入 —— 每 30 秒把「原版关键类」retransform 回基线。
     * <p>★第31轮修63 修掉的真 bug：{@link BaneTransformer#VANILLA_WATCH} 里是**斜杠内部名**
     * （{@code net/minecraft/...}），而这里直接把它喂给 {@code Class.forName} ——
     * forName **只认点号名**（实测 {@code Class.forName("java/lang/String")} ⇒ ClassNotFoundException）
     * ⇒ 12 个关键类**一个都 load 不到** ⇒ {@code classes} 永远为空 ⇒
     * 这条「每 30 秒校准」从上线起**什么都没做**（旁证：所有 agent 日志里
     * {@code net.minecraft.server.MinecraftServer} 从未出现过「已改写 / 封印」行，
     * 而她 jar 里的 {@code MinecraftServerMixin} 确实会生成 {@code handler$…$foreign$…}）。
     * <p>顺带两件事：① 整批 retransform 改成**逐个重试**（修60 的教训：一个类不许重定义会拖死整批）；
     * ② 每轮都留计数/日志（哪怕 0），否则下次还是「看不见它到底跑没跑」。
     */
    private static void startActiveRestore() {
        try {
            final Instrumentation inst = instRaw();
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
                            // Only retransforms classes that actually contain an attributed 外部模组 handler.
                            java.util.List<Class<?>> pending = new java.util.ArrayList<Class<?>>();
                            for (Class<?> c : classes) {
                                if (carriesThirdPartyHandler(c, cfg) && !RetrofitTracker.completed(c)
                                        && cfg.auditScope(c.getName().replace('.', '/'), true)) {
                                    pending.add(c);
                                    break;
                                }
                            }
                            if (pending.isEmpty()) {
                                ok = 0;
                                fail = 0;
                            } else {
                            loaded = pending.size();
                            classes = pending;
                            ok += RetrofitExec.batchOnce(inst, classes);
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
                        if (round == 1L && missing > 0) {
                            AgentLog.info("主动反注入：首轮还没加载的类 = " + missingNames);
                        }
                        // Active restore emits only first-run diagnostics or actual change/failure results.
                        if (round == 1L || delta > 0 || fail > 0) {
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
                        long effSleep166b = Math.max(300000L, cfg.watchIntervalMs);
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
            AgentLog.info("主动反注入已启动（首次等待世界就绪；之后至少 5 分钟一次，每轮至多 1 个成功候选）");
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
            final Instrumentation inst = instRaw();
            final AgentConfig cfg = CFG;
            if (inst == null || cfg == null || !cfg.retrofitVanilla
                    || (cfg.onlyDrillScope && cfg.drillScopeCsv().trim().isEmpty())) {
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
                            java.util.List<Class<?>> batch = new java.util.ArrayList<Class<?>>(1);
                            // Only consult the finite vanilla watchlist; never enumerate all loaded classes.
                            java.util.Map<String, Class<?>> index = loadedIndex();
                            for (String name : BaneTransformer.VANILLA_WATCH) {
                                Class<?> c = findInIndex(index, name);
                                if (c == null) continue;
                                if (done.add(c.getName())) newSeen++;
                                if (RetrofitTracker.completed(c) || !carriesThirdPartyHandler(c, cfg)
                                        || !cfg.auditScope(c.getName().replace('.', '/'), true)) continue;
                                candidates = 1;
                                try {
                                    InjectAttribution.note(roundNo, c.getName(),
                                            ClassOrigin.codeSource(c.getProtectionDomain()));
                                } catch (Throwable ignored) {
                                    AgentLog.count("silent:TBAgent");
                                }
                                batch.add(c);
                                break;
                            }
                            if (!batch.isEmpty()) round += RetrofitExec.batchOnce(inst, batch);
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
                        long effSleep166 = Math.max(300000L, cfg.retrofitIntervalMs);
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
            AgentLog.info("点名原版宿主补课已启动（延迟 " + cfg.retrofitDelayMs
                    + "ms；每轮最多一个新的已归属注入类；复查间隔至少 " + cfg.retrofitIntervalMs + "ms）");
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
                // 【退修231 · 2026-09-22】原此处“回补启动期豁免类”的逻辑已按用户要求移除（某内容模组 已禁用）。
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
        // Legacy coremod heuristic had no reliable owner attribution and repeatedly selected
        // unrelated vanilla hosts. Keep it only when the actual transformed bytes contain a
        // configured drill-target package token.
        try {
            java.util.concurrent.ConcurrentHashMap<String, byte[]> map =
                    BaneTransformer.baselineMap(c.getClassLoader(), false);
            byte[] live = map == null ? null : map.get(c.getName().replace('.', '/'));
            return live != null && cfg.drillCoversBytes(live) && hasCoremodTrace(c);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【修309】游戏是否已就绪（暴露给 BytecodeEditor 等做“加载期不动手”判据）。 */
    static boolean gameReadyConfirmed() {
        return READY_CONFIRMED;
    }

    /**
     * 【20261225 · 通用能力】已加载类名快照（只读，供 mod 侧做“按结构发现”用，不点名任何 mod）。
     * <p>为什么：外壳/控制器型 Boss 的“真身”不是 Entity，mod 侧没有 Instrumentation 枚举已加载类，
     * 只能按类名硬猜；有了这份快照，就能在同一 mod/包范围内按结构（静态集合里装着“带 BossBar 的
     * 非 Entity 控制器”）发现它。只返回名字；加载/过滤由调用方按类加载器与包范围做。
     * 暴露给 mod 通过反射调用；无副作用、失败返回空表。
     */
    public static java.util.List<String> loadedClassNamesSnapshot() {
        try {
            Instrumentation inst = instRaw();
            if (inst == null) {
                return java.util.Collections.emptyList();
            }
            Class<?>[] all = inst.getAllLoadedClasses();
            if (all == null || all.length == 0) {
                return java.util.Collections.emptyList();
            }
            java.util.ArrayList<String> out = new java.util.ArrayList<String>(Math.min(all.length, 8192));
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || c.isArray() || c.isPrimitive()) {
                    continue;
                }
                String n = c.getName();
                if (n != null && !n.isEmpty()) {
                    out.add(n);
                }
            }
            return out;
        } catch (Throwable t) {
            return java.util.Collections.emptyList();
        }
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
     * @param slashNames 斜杠形式类名（如 net/example/othermod/utils/ChaosUtil）
     * @return 成功的类数
     */
    // 【CR86a · 2026-10-24】两个补课队列 + 上限 + 限频常数已整体搬到 RetrofitQueue（只搬"队列"，
    //   **不做任何 retransform** —— 真正动手仍在下面的 retrofitClassesByNames0）。
    //   为什么拆：这一块的策略（上限/批次/优先序）改起来频率最高，却埋在 3200 行的文件里。

    /** 对手类入**优先**队列（转发）。 */
    private static void deferRetrofitPriority(java.util.List<String> names) {
        RetrofitQueue.deferPriority(names);
    }

    /** 把请求登记进暂缓队列（转发；去重、有上限、超限计数）。 */
    private static void deferRetrofit(java.util.List<String> names) {
        RetrofitQueue.defer(names);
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
     * 后果：它们里面的 {@code foreign$hurt / forceIsAlive / forceGetMaxHealth …} handler 我们**从未见过**，
     * 也就从未封过 ⇒ 八云紫 17/17 站着、还能反击（玩家实测"这次它攻击我了"）。
     * 而我们只封到了 {@code Entity} 里的 1 个 {@code foreign$cancelDamageEvent}（那个类被重封过 3 次）。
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
                Instrumentation inst2 = instRaw();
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
                        + RetrofitQueue.deferredSize() + "，超限丢弃累计 " + RetrofitQueue.dropped() + "）");
            }
            deferRetrofit(hosts);
            AgentLog.info("[接手轮 前缀宿主补课] 已把 " + hosts.size() + " 个原版宿主入队 retransform"
                    + "（配了 handler 前缀规则 ⇒ 必须重看它们里面的注入 handler）");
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
     * <p>做法：未就绪 ⇒ 记进 {@link RetrofitQueue} 并返回 0（**不丢请求**），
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
    /**
     * 【修1024 A7】档位写入口（mod 契约）：mod 界面切档后经 AgentBridge 调本方法，让两侧落成同一份值。
     * <p>带调用者校验（真 mod jar 可调，第三方直调被拒）；写活配置 + 持久化到 properties +
     * 重拍安全键下限快照（这是合法通道，不能又被下限还原）。
     *
     * @return 生效档位（0/1/2）；-1 = 失败
     */
    public static int setInterceptionTier(int tier) {
        try {
            OursOnly.requireTrusted("TBAgent.setInterceptionTier");
            AgentConfig live = liveCfg();
            if (live == null) {
                return -1;
            }
            int v = Math.max(0, Math.min(2, tier));
            int old = live.interceptionTier;
            // 【修1050】审查 P0-3：★降档守卫★
            //   旧实现：任何能过 requireTrusted 的调用者都能把档位改成 0 并**持久化**，日志还写成
            //   "mod 侧请求切档"（事后取证会以为是用户自己切的），级别是 info 没有告警。
            //   现在：
            //   ① 降档一律 warn + 台账（不再伪装成正常同步）；
            //   ② 降到 **0（观测档＝一个字节都不改）** 必须满足其一：guardToken 有效，
            //      或配置文件里本来就显式写着 interceptionTier=0（用户自己的选择）。
            //      否则拒绝并保持原档 —— "一键永久关停"这个最省力的赢法被堵掉。
            if (v < old) {
                if (v == 0 && !downgradeToZeroAllowed()) {
                    AgentLog.warn("[修1050 档位守卫] 拒绝把档位降到 0（观测档＝agent 一个字节都不改）："
                            + "缺少 guardToken，且配置文件未显式写 interceptionTier=0。当前档位保持 " + old);
                    ActionLedger.record("tierDenied", "old=" + old + " req=0（无令牌/非用户显式）");
                    return old;
                }
                AgentLog.warn("[修1050 档位降档] " + old + " → " + v
                        + "（降档削弱对抗能力，已留痕；如需恢复请改配置或 GUI）");
                ActionLedger.record("tierDown", old + "→" + v);
            } else {
                AgentLog.info("[修1024 档位同步] mod 侧请求切档 ⇒ agent.interceptionTier=" + v
                        + "（已持久化；生效档还受 mod 配置对账 min() 约束）");
                ActionLedger.record("tierSync", "tier=" + v);
            }
            live.interceptionTier = v;
            try {
                AgentSidecar.writeProp("interceptionTier", String.valueOf(v));
            } catch (Throwable t) {
                AgentLog.count("silent:TBAgent");
            }
            SecurityFloor.arm(live);   // 合法写通道 ⇒ 采用新值
            TierAlign.reconcile(live);
            return v;
        } catch (SecurityException se) {
            throw se;   // 【修1050】越权必须上抛，不能被吞成"普通失败"
        } catch (Throwable t) {
            AgentLog.warn("[修1024 档位同步] 失败：" + t);
            return -1;
        }
    }

    /** 【修1050】审查 P0-3：降到 0 档的授权判据（令牌 或 用户配置显式写 0）。 */
    private static boolean downgradeToZeroAllowed() {
        try {
            AgentConfig c = liveCfg();
            if (c != null && c.guardToken != null && c.guardToken.length() > 0
                    && AgentConfig.checkGuardToken(c.guardToken, System.currentTimeMillis())) {
                return true;
            }
            return AgentConfigLoader.CONFIGURED_TIER == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1024 A1】供 AgentSidecar/自检读的自愈自证计数（只读；外部拿不到写入口）。 */
    static long getHealOk() {
        return HEAL_OK.get();
    }

    static long getHealNoEffect() {
        return HEAL_NO_EFFECT.get();
    }

    static long getMissWindows() {
        return HB_WINDOWS.get();
    }

    /** 【修1024 A1/A2】transformer 健康行（给 A2 自检/诊断读；也供 mod 状态页未来透出）。 */
    static String transformerHealth() {
        return "transformer健康=自愈成功" + HEAL_OK.get() + "/空转" + HEAL_NO_EFFECT.get()
                + "｜空窗累计" + HB_WINDOWS.get() + "次/" + HB_WINDOW_TOTAL_MS.get() + "ms/最长"
                + HB_WINDOW_MAX_MS.get() + "ms"
                + "｜selfMiss=" + Heartbeat.selfMiss.get()
                + "｜CFLH死=" + JvmtiProbe.CFLH_DEAD.get()
                + "｜外壳转发=" + HiddenTransformer.calls();
    }

    public static int applyConfigNow() {
        try {
            OursOnly.requireTrusted("TBAgent.applyConfigNow");
            String path = CFG_PATH_USED;
            if (path == null || path.length() == 0) {
                path = AgentConfig.DEFAULT_CONFIG;
            }
            AgentConfig nc = AgentConfig.load(path);
            CFG = nc;
            BOOT_CFG = nc;   // 【修952b】热重载 ⇒ 更新快照
            try {
                SecurityFloor.arm(nc);   // 【修1024】立即应用 ⇒ 采用新值（安全键下限重拍）
                TierAlign.reconcile(nc);
            } catch (Throwable t) {
                AgentLog.count("silent:securityFloor");
            }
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

    /**
     * 【修928】**按需 redefineClasses**（比 retransform 更硬：物理替换字节码，绕过 transformer 链）。
     *
     * <p>做法：把类名加进封印名单 → 从资源读**原始字节** → 用我方 transformer 跑一遍得到"封印后字节"
     * → `Instrumentation.redefineClasses(...)` 直接替换。redefine 不允许增删方法/字段，
     * 但"把方法体换成默认返回"是合法修改 ⇒ 对手的判定方法当场变哑。
     *
     * <p>失败面：类未加载 / 读不到原始字节 / JVM 不支持 redefine / JVM 拒绝（签名变化）——全部 try/catch。
     */
    /**
     * 【修937】**清除第三方缓存住的 Unsafe 引用**（补外部审计指出的"只封取得、不封使用"）。
     *
     * <p>场景：对手在封印生效前已经把 `theUnsafe` 存进自己的静态字段，之后照用不误。
     * 本方法扫 `getAllLoadedClasses()`，把**第三方类**里类型为 `sun.misc.Unsafe`
     * （或 `jdk.internal.misc.Unsafe`）的**静态字段**置空 —— 用手里的 Instrumentation + 反射，
     * static 非 final 直接 `Field.set(null)`；final 则借一次 Unsafe 偏移写。
     *
     * @return 清掉的字段数
     */
    /**
     * 旧版会扫描并反射写入第三方类的 Unsafe 静态字段。
     * 该行为属于针对另一 Mod 的私有实现，现改为不做外部状态写入；
     * 标准 Forge/JVM API 与显式用户配置仍由各自的通用门禁处理。
     */
    public static int clearUnsafeCaches() {
        AgentLog.info("[合规] 已禁用第三方 Unsafe 缓存写入（不修改外部类状态）");
        return 0;
    }

    /**
     * 【修1000】运行期"补封印 + 补课"一条龙：给 mod 侧一个稳定的"掐重建源"入口。
     *
     * <p>入参方法名走 {@code sealMethods}（精确名/前缀*），类名用斜杠形式，补课走 retransform
     * （未就绪会自动进 RetrofitQueue，不会丢请求）。
     *
     * @return 本次新增的方法封印条数（类补课结果见日志）
     */
    public static int sealNow(java.util.List<String> methodNames, java.util.List<String> slashClassNames) {
        try {
            OursOnly.requireTrusted("TBAgent.sealNow");
            AgentConfig c = liveCfg();
            if (c == null) {
                return 0;
            }
            int added = 0;
            if (methodNames != null) {
                for (String m : methodNames) {
                    if (m != null && !m.isEmpty() && !c.sealMethods.contains(m)) {
                        c.sealMethods.add(m);
                        added++;
                    }
                }
            }
            int re = 0;
            if (slashClassNames != null && !slashClassNames.isEmpty()) {
                re = retrofitClassesByNames(slashClassNames);
                // 【修1083】retransform 空转（返回 0 = 回调 0，CFLH 被接管窗口常见）≠ 丢弃：
                //   12-02 局实锤——OtherMod.ServerTickHandler/守护线程管理器 两个
                //   对手重建支柱在空转窗口请求，返回=0 后请求蒸发 ⇒ 自愈成功后也没补上。
                //   挂进 PRIORITY 队列，阶梯自愈/LateSweep drain 时会再试（retrofitClassesByNames0
                //   的空转分支现在同样会入队，这里对"入口即空转"的路径再保一次底）。
                if (re == 0) {
                    try {
                        RetrofitQueue.deferPriority(new java.util.ArrayList<String>(slashClassNames));
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                }
            }
            AgentLog.warn("[修1000 掐重建源] 新增封印方法 " + added + " 条｜补课类=" + slashClassNames
                    + "｜retransform 返回=" + re + (re == 0 ? "（已入队，等 CFLH 自愈后补课）" : ""));
            return added;
        } catch (Throwable t) {
            AgentLog.count("silent:TBAgent");
            return 0;
        }
    }

    /**
     * 【修1277】精确封印 {@code 类#方法}（给 mod 侧 GuardianCutter 用）：加入 sealTargets 并立即 retransform。
     *
     * <p>为什么不用 {@link #sealNow}：那是"按方法名全局封"，会把同名的正常方法一起封；
     * {@code sealTargets} 是"类#方法"精确命中（BytecodeEditor 支持），只打死目标的那几个入口。
     * 例如对手的 {@code SSUtil#killEntity} 是我们用来收尾的，绝不能被误封。
     *
     * @return 新增条目数（≥0）；-1 = 通道不可用
     */
    public static int sealTargetsNow(java.util.List<String> targets) {
        try {
            OursOnly.requireTrusted("TBAgent.sealTargetsNow");
            AgentConfig c = liveCfg();
            if (c == null || targets == null) {
                return -1;
            }
            int added = 0;
            int hiddenSkipped = 0;
            java.util.LinkedHashSet<String> classes = new java.util.LinkedHashSet<String>();
            for (String t : targets) {
                if (t == null || t.isEmpty()) {
                    continue;
                }
                int h = t.indexOf('#');
                if (h <= 0 || h >= t.length() - 1) {
                    continue;
                }
                String cn = t.substring(0, h);
                // 【修1283】隐藏类/lambda 不能 retransform（JVMTI 禁止），也不该进永久封印表：
                //   以前每次送进来都会让 Class.forName/retransform 抛 ClassNotFoundException，
                //   还把隐藏类名写进 sealTargets（hs_err 里成串 CNFE 的来源之一）。
                if (cn.indexOf("/0x") >= 0 || cn.indexOf("+0x") >= 0 || cn.indexOf(".0x") >= 0
                        || cn.contains("$$Lambda$")) {
                    hiddenSkipped++;
                    continue;
                }
                if (!c.sealTargets.contains(t)) {
                    c.sealTargets.add(t);
                    added++;
                }
                classes.add(cn.replace('.', '/'));
            }
            int re = 0;
            if (!classes.isEmpty()) {
                re = retrofitClassesByNames(new java.util.ArrayList<String>(classes));
                if (re == 0) {
                    RetrofitQueue.deferPriority(new java.util.ArrayList<String>(classes));
                }
            }
            AgentLog.warn("[修1277 拆守护] 精确封印 " + added + " 条（跳过隐藏类/lambda " + hiddenSkipped
                    + "）｜类=" + classes + "｜retransform=" + re
                    + (re == 0 ? "（已入队，等 CFLH 自愈后补课）" : ""));
            return added;
        } catch (Throwable t) {
            AgentLog.count("silent:TBAgent");
            return -1;
        }
    }

    public static int redefineSealClasses(java.util.List<String> slashNames) {
        try {
            OursOnly.requireTrusted("TBAgent.redefineSealClasses");
            Instrumentation inst = instRaw();
            if (inst == null || slashNames == null || slashNames.isEmpty()) {
                return 0;
            }
            if (!inst.isRedefineClassesSupported()) {
                AgentLog.warn("[修928 按需重定义] 本 JVM 不支持 redefineClasses ⇒ 退回 retransform");
                return retrofitClassesByNames(slashNames);
            }
            AgentConfig cfg = CFG;
            java.util.HashSet<String> want = new java.util.HashSet<String>();
            for (String n : slashNames) {
                if (n == null || n.isEmpty()) {
                    continue;
                }
                // 【修1283】隐藏类/lambda 不能 redefine，也别塞进 sealClasses 表
                if (n.indexOf("/0x") >= 0 || n.indexOf("+0x") >= 0 || n.indexOf(".0x") >= 0
                        || n.contains("$$Lambda$")) {
                    continue;
                }
                String slash = n.replace('.', '/');
                want.add(slash.replace('/', '.'));
                if (cfg != null) {
                    cfg.sealClasses.add(slash);   // 让 transformer 真的改写它
                }
            }
            Class<?>[] all = inst.getAllLoadedClasses();
            int ok = 0;
            java.util.List<Class<?>> hits = new java.util.ArrayList<Class<?>>();
            for (Class<?> c : all) {
                if (c == null || c.isArray() || c.isPrimitive()) {
                    continue;
                }
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                if (LoadedIndex.isHiddenClass(c)) {
                    continue;
                }
                if (want.contains(c.getName()) && !AllyMods.isAllySource(c.getProtectionDomain())) {
                    hits.add(c);
                }
            }
            for (Class<?> c : hits) {
                try {
                    String res = "/" + c.getName().replace('.', '/') + ".class";
                    java.io.InputStream in = null;
                    try {
                        in = c.getResourceAsStream(res);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:TBAgent");
                    }
                    byte[] orig = null;
                    if (in != null) {
                        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int r;
                        while ((r = in.read(buf)) > 0) {
                            bo.write(buf, 0, r);
                        }
                        orig = bo.toByteArray();
                    }
                    if (in != null) {
                        try {
                            in.close();
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                    }
                    if (orig == null) {
                        continue;
                    }
                    ClassLoader cl = c.getClassLoader();
                    byte[] sealed = TRANSFORMER == null ? null : TRANSFORMER.transform(
                            cl, c.getName().replace('.', '/'), c, c.getProtectionDomain(), orig);
                    if (sealed == null || sealed == orig) {
                        continue;
                    }
                    inst.redefineClasses(new java.lang.instrument.ClassDefinition(c, sealed));
                    ok++;
                    AgentLog.info("[修928 按需重定义] 已 redefine " + c.getName()
                            + "（" + orig.length + "→" + sealed.length + " B）");
                } catch (Throwable t) {
                    AgentLog.warn("[修928 按需重定义] " + c.getName() + " 失败：" + t);
                }
            }
            return ok;
        } catch (Throwable t) {
            AgentLog.warn("[修928 按需重定义] 失败：" + t);
            return 0;
        }
    }

    public static int retrofitClassesByNames(java.util.List<String> slashNames) {
        // 【修1024 P2-4】公开入口收口：mod 桥（com.terminalbane.* 真 jar）可调，第三方直调被拒。
        OursOnly.requireTrusted("TBAgent.retrofitClassesByNames");
        try {
            if (!READY_CONFIRMED && slashNames != null && !slashNames.isEmpty()) {
                deferRetrofit(slashNames);
                AgentLog.throttled("retrofitGate", "[车45V就绪门] 游戏未就绪 ⇒ 暂缓 retransform（类×"
                        + slashNames.size() + "；累计暂缓 " + RetrofitQueue.deferredSize()
                        + "）——避免与装模期类加载互等");
                return 0;
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:TBAgent");
        }
        return retrofitClassesByNames0(slashNames);
    }

    /**
     * 【20261222 · 断链增强｜20261225 限域止血】安装「方法级哑火（调用点+方法体）规则」后，
     * **只**把 owner 所在**精确包**内已加载的第三方兄弟类做一次小批量 retransform，
     * 让同一 package 里的调用点也吃到规则；方法体哑火已由 owner 自身的 retransform 完成。
     *
     * <p><b>2026-12-25 14:59 局实证</b>：旧实现取包名的“前 3 段”当根（
     * {@code 某实体模组.omnimobs.entities.某技能实体.powers.misc} → {@code 某实体模组.omnimobs.entities}），
     * 还把所有 {@code VANILLA_WATCH} 原版宿主一并重转；单次「保活源=某技能实体LightningAuraAbility#tick」
     * 触发 137 个类、耗时 51.3 秒，直接把服务端打到 49 秒 behind、FPS 1–3。
     * 因此本方法限死：精确包、不含宿主、最多 4 个兄弟类；性能优先于“全包补课”。
     */
    public static int retrofitMethodCutCallers(java.util.List<String> ownerSlashNames) {
        long t0 = System.nanoTime();   // 【P0-3】耗时对账：同包补课的 retransform 代价要可观测
        try {
            OursOnly.requireTrusted("TBAgent.retrofitMethodCutCallers");
        } catch (Throwable ignored) {
        }
        try {
            Instrumentation inst = instRaw();
            if (inst == null || !READY_CONFIRMED || ownerSlashNames == null || ownerSlashNames.isEmpty()) {
                return 0;
            }
            // 精确包（owner 的完整 package） + 排除 owner 自身（install 前刚重转过它）
            java.util.LinkedHashSet<String> pkgs = new java.util.LinkedHashSet<String>();
            java.util.HashSet<String> owners = new java.util.HashSet<String>();
            for (String o : ownerSlashNames) {
                if (o == null || o.isEmpty()) {
                    continue;
                }
                String dotted = o.replace('/', '.');
                int p = dotted.lastIndexOf('.');
                String pkg = p > 0 ? dotted.substring(0, p) : "";
                if (!pkg.isEmpty()) {
                    pkgs.add(pkg);
                }
                String base = HiddenAccess.toSlashBase(o.replace('.', '/'));
                if (base != null && !base.isEmpty()) {
                    owners.add(base);
                }
            }
            if (pkgs.isEmpty()) {
                return 0;
            }
            final int maxCallerClasses = 4;   // 【20261225】硬上限：宁少补 1 个调用点，不再制造 51s 停顿
            java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<String>();
            int skipped = 0;
            Class<?>[] all = inst.getAllLoadedClasses();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || c.isArray() || c.isPrimitive()) {
                    continue;
                }
                String n = c.getName();
                int dot = n.lastIndexOf('.');
                String pkg = dot > 0 ? n.substring(0, dot) : "";
                if (!pkgs.contains(pkg)) {
                    continue;   // 只精确同包；不取前 3 段、不扫子包、不扫原版宿主
                }
                String slash = n.replace('.', '/');
                String base = HiddenAccess.toSlashBase(slash);
                if (owners.contains(slash) || (base != null && owners.contains(base))) {
                    continue;   // owner 自身已重转过
                }
                if (LoadedIndex.isHiddenClass(c) || IsolationCopies.isCopy(c)) {
                    continue;
                }
                try {
                    if (!inst.isModifiableClass(c)) {
                        continue;
                    }
                } catch (Throwable ignored) {
                    continue;
                }
                try {
                    if (AllyMods.isAllySource(c.getProtectionDomain())) {
                        continue;
                    }
                } catch (Throwable ignored) {
                }
                if (names.size() >= maxCallerClasses) {
                    skipped++;
                    continue;
                }
                names.add(slash);
            }
            if (names.isEmpty()) {
                return 0;
            }
            java.util.List<String> list = new java.util.ArrayList<String>(names);
            int ok = retrofitClassesByNames0(list);
            long costMs = (System.nanoTime() - t0) / 1000000L;
            AgentLog.info("[修1140 断链·同包] 方法级哑火调用点补课(精确包): 包=" + pkgs + " 重转=" + list.size()
                    + " 类（上限=" + maxCallerClasses + "，多余跳过=" + skipped + "；成功 " + ok + "；耗时 "
                    + costMs + "ms）—— 不再按前 3 段/原版宿主全扫");
            return ok;
        } catch (Throwable t) {
            AgentLog.count("silent:TBAgent");
            return 0;
        }
    }

    /**
     * 【20261222 · P0-1c】**核心字段写入者静态扫描 + 自动登记断源**（由 {@code LifeSourceTargets.scanFieldWriters}
     * 的异步线程调用；不阻塞 mod 调用线程）。
     *
     * <p>流程：{@link FieldWriterScan#findWriters} 枚举 rootDotted 下已加载第三方类的原始字节，找出对
     * fieldSpecsCsv（如 {@code net/minecraftforge/common/MinecraftForge#EVENT_BUS}）做 putstatic/putfield
     * 的方法；命中项按既有的 {@code 类#方法} 可信通道送进 {@link LifeSourceTargets#submitTrusted}，
     * 由断源链统一处理（调用点哑火 + 方法体哑火 + 同包调用点补课）。
     *
     * @return 命中并送交断源链的写入者数量
     */
    public static int scanAndInstallFieldWriters(String rootDotted, String fieldSpecsCsv) {
        try {
            OursOnly.requireTrusted("TBAgent.scanAndInstallFieldWriters");
        } catch (Throwable ignored) {
        }
        try {
            Instrumentation inst = instRaw();
            if (inst == null || !READY_CONFIRMED) {
                return 0;
            }
            java.util.List<String> writers = FieldWriterScan.findWriters(inst, rootDotted, fieldSpecsCsv, 6);
            int n = 0;
            if (writers != null) {
                for (int i = 0; i < writers.size(); i++) {
                    String w = writers.get(i);
                    if (w == null || w.isEmpty()) {
                        continue;
                    }
                    LifeSourceTargets.submitTrusted(w);
                    n++;
                }
            }
            AgentLog.info("[P0-1 字段写入者] 根=" + rootDotted + " 字段=" + fieldSpecsCsv
                    + " ⇒ 命中 " + n + " 个写入者：" + (writers == null ? "[]" : writers.toString()));
            return n;
        } catch (Throwable t) {
            AgentLog.count("silent:TBAgent");
            return 0;
        }
    }

    /** 【车45V ·就绪门】就绪后把暂缓项补课（运行期看门狗每轮调用；未就绪直接返回 0）。
     *  【修607 · 帧率止血】限频：两次补课 ≥8s；单次最多 16 个；批间让路 200ms。 */
    static int drainDeferredRetrofits() {
        if (!READY_CONFIRMED) {
            return 0;
        }
        // 【修607】最小间隔：治「一次 drain 内十几批 retransform 连打」的安全点风暴（限频状态在 RetrofitQueue 里）
        if (RetrofitQueue.throttle()) {
            return 0;
        }
        // 【审查 P1-2】两个队列都看：原来普通队列空时直接 return ⇒ 优先队列（对手类）永不消费。
        if (RetrofitQueue.isEmpty()) {
            return 0;
        }
        java.util.List<String> batch = RetrofitQueue.takeBatch();
        if (batch.isEmpty()) {
            return 0;
        }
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
                    + "（成功 " + ok + "；余 " + RetrofitQueue.deferredSize()
                    + "）——装模期不再并发 retransform【修607 限频】");
        } catch (Throwable t) {
            ErrWatch.report("drainDeferredRetrofits", t);
        }
        return ok;
    }

    /** 【车45V】retransform 真正实现（无就绪门；只应由 {@link #retrofitClassesByNames} 或补课调用）。 */
    private static synchronized int retrofitClassesByNames0(java.util.List<String> slashNames) {
        try {
            Instrumentation inst = instRaw();
            // 【第32轮修298】retransform 会触发 Forge 重建事件 handler（对含 @SubscribeEvent 的第三方类），
            // 而 handler 重建按 **TCCL** 解析 net/minecraftforge/** 事件类的父类 ⇒ 必须先把本线程 TCCL
            // 设成游戏加载器，否则走 AppClassLoader 必然 ClassNotFoundException，日志留下
            // 「Could not find parent … / An error occurred building event handler」（实测：与
            // 「[断链·补课] 已 retransform 4 个承载物类」同一秒出现 —— 修292 只治了 runtime-watch 线程，
            // 没治这条统一入口）。
            try {
                ClassLoader gl = LoadedIndex.GAME_LOADER;
                if (gl != null) {
                    Thread.currentThread().setContextClassLoader(gl);
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            if (inst == null || slashNames == null || slashNames.isEmpty()) {
                return 0;
            }
            // 【20261225】隐藏类兼容：目标名与已加载类名都归一化成"基类名"两套形态（点/斜杠）比较；
            //   Class.getName() 形如 pkg.Cls/0x… 或重转换后 pkg.Cls+0x…，mod 登记的是基类斜杠名。
            java.util.HashSet<String> wantDot = new java.util.HashSet<String>();
            java.util.HashSet<String> wantSlash = new java.util.HashSet<String>();
            for (int i = 0; i < slashNames.size(); i++) {
                String n = slashNames.get(i);
                if (n == null || n.isEmpty()) {
                    continue;
                }
                String rawSlash = n.replace('.', '/');
                String rawDot = n.replace('/', '.');
                String baseSlash = HiddenAccess.toSlashBase(n);
                if (baseSlash != null && !baseSlash.isEmpty()) {
                    wantSlash.add(baseSlash);
                    wantDot.add(baseSlash.replace('/', '.'));
                }
                wantSlash.add(rawSlash);
                wantDot.add(rawDot);
                // 【修1120】显式带 /0x/+0x 的原始串仍收（兼容旧调用）
                if (HiddenAccess.isHiddenName(n)) {
                    wantSlash.add(n);
                    wantDot.add(rawDot);
                }
            }
            if (wantDot.isEmpty()) {
                return 0;
            }
            // 【修1024 P2-1】去掉"命中 8 个就停"的硬截断：改为**全量收集 + 上限保护**（超限时明确告警只处理前 N）。
            //   旧实现 hits.size()<8 ⇒ 调用方按 names.size() 当分母看不出"只处理了 8 个"，属假成功口径。
            final int hitCap = 64;
            java.util.List<Class<?>> hits = new java.util.ArrayList<Class<?>>();
            Class<?>[] all = inst.getAllLoadedClasses();
            int copiesSkipped = 0;
            int matched = 0;
            int hiddenSkipped = 0;   // 【20261225】目标隐藏类解锁失败（native 不可用/非隐藏位）才计
            int hiddenTargets = 0;   // 【20261225】命中且已 native 解锁的隐藏类（随后走 retransform）
            int hiddenFailCooldown = 0;   // 【20261225】曾 VerifyError 的隐藏类：冷却期内直接跳过
            int generatedHiddenSkipped = 0;   // 【20261227 P0】生成隐藏类（lambda/__ 包装器）硬守卫跳过
            for (int i = 0; i < all.length; i++) {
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
                String rawName = c.getName();
                String rawSlash = rawName == null ? null : rawName.replace('.', '/');
                boolean hiddenName = rawName != null && (LoadedIndex.isHiddenClass(c)
                        || HiddenAccess.isHiddenName(rawName));
                String baseSlash = rawName == null ? null
                        : (hiddenName ? HiddenAccess.toSlashBase(rawName) : rawSlash);
                // 【20261227 P0】生成隐藏类（JDK lambda / __ 包装器）硬守卫：
                //   必须在 targeted 之前判 —— 即使显式点名/在名单里也**永不解除隐藏、永不重转换**。
                //   20:33 服务端崩溃：$$Lambda$… 被解除隐藏并重转换后符号解析失效 ⇒
                //   NoClassDefFoundError: …GuardianThreadManager$$Lambda$8816+0x…。
                if (hiddenName && HiddenAccess.isGeneratedHidden(baseSlash)) {
                    generatedHiddenSkipped++;
                    continue;
                }
                String baseDot = baseSlash == null ? null : baseSlash.replace('/', '.');
                boolean targeted = rawName != null && (wantDot.contains(rawName)
                        || wantSlash.contains(rawSlash)
                        || wantDot.contains(baseDot)
                        || wantSlash.contains(baseSlash));
                if (targeted && hiddenName && hiddenRetransformBlocked(c)) {
                    hiddenFailCooldown++;
                    continue;   // 曾 VerifyError 的隐藏类：10 分钟内不再重转
                }
                if (targeted) {
                    java.security.ProtectionDomain pdA = null;
                    try {
                        pdA = c.getProtectionDomain();
                    } catch (Throwable ignored) {
                    }
                    if (hiddenName) {
                        pdA = HiddenAccess.effectivePd(pdA, c);
                    }
                    if (AllyMods.isAllySource(pdA)) {
                        continue;
                    }
                    // 【20261225】目标隐藏类：先 native 解锁（清隐藏位），否则 JVMTI 必拒 retransform。
                    //   只解锁本次目标名命中的隐藏类；解锁失败计 hiddenSkipped 并跳出（不整批失败）。
                    if (hiddenName) {
                        if (!HiddenAccess.unhide(c)) {
                            hiddenSkipped++;
                            continue;
                        }
                        hiddenTargets++;
                        try {
                            HiddenClassWatch.noteProcessed(c);
                        } catch (Throwable ignored) {
                        }
                    }
                    matched++;
                    if (hits.size() < hitCap) {
                        hits.add(c);
                    }
                }
            }
            if (matched > hits.size()) {
                AgentLog.warn("[修1024 补课上限] 命中 " + matched + " 个类，本次只处理前 " + hits.size()
                        + " 个（上限 " + hitCap + "；余下请分批/下轮补课，不再静默截断）");
            }
            if (copiesSkipped > 0) {
                AgentLog.info("[CR85z 隔离副本] 本次挑类跳过 " + copiesSkipped + " 个副本类");
            }
            if (hiddenFailCooldown > 0) {
                AgentLog.throttled("hiddenFailCooldown",
                        "[修1120 隐藏类失败冷却] 本次跳过 " + hiddenFailCooldown + " 个曾 VerifyError 的隐藏类（冷却期内不再重转）");
            }
            if (generatedHiddenSkipped > 0) {
                AgentLog.throttled("hiddenGeneratedSkip",
                        "[20261227 隐藏类硬守卫] 本次跳过 " + generatedHiddenSkipped
                                + " 个生成隐藏类（lambda/__ 包装器）⇒ 不解除隐藏、不重转换");
            }
            if (hiddenTargets > 0) {
                AgentLog.info("[20261225 隐藏类目标] 命中并已 native 解锁 " + hiddenTargets
                        + " 个隐藏类（名字含 /0x/+0x）⇒ 随本批一起 retransform（基线/封印台账不污染同名真类）");
            }
            if (hiddenSkipped > 0) {
                AgentLog.warn("[20261225 隐藏类] 本次有 " + hiddenSkipped
                        + " 个目标隐藏类解锁失败（nativeUnhideClass 返回 0 / native 不可用 / 非隐藏位）"
                        + " ⇒ 未能 retransform；其余类照常处理");
            }
            if (hits.isEmpty()) {
                return 0;
            }
            // 【CR85r · 2026-10-23】★TCCL 必须是**目标类自己的加载器**★。
            //   实机证据（10:32 局）：late-sweep 线程 retransform 对手 mod 的阴影库类（外部阴影库 javassist）时，
            //   Forge 的 EventSubclassTransformer 按 TCCL 解析父类 ⇒ 用了 AppClassLoader ⇒ 同 jar 的兄弟类
            //   （AttributeInfo / CtBehavior…）解析不到 ⇒ 一次刷出 28 条「Could not find parent …」ERROR（占全树 85%）。
            //   原来这里统一设 LoadedIndex.GAME_LOADER（Forge 转换器），对“自己的统一类加载器下的第三方类”并不成立。
            //   现在优先用 hits[0] 的类加载器（就是定义这些兄弟类的那个），取不到才退回 LoadedIndex.GAME_LOADER。
            // 【CR85z 2026-10-24】★实测证伪了下面这段的前提★：日志自证 `TCCL=com.terminalbane.agent.PreSealVerify$1`
            //   ⇒ hits[0] 拿到的是**隔离校验副本**，parent 是 AppClassLoader ⇒ 设成 TCCL 等于把事件父类
            //   解析指向 AppClassLoader ⇒ 仍然是每局 14 条「Could not find parent …」。
            //   CR85r 声称"消 28 条"，实际一条没消（10-23 10:32 起每一局都是 14 条）。
            //   三道守卫：① 副本不参与挑类（上面已挡）；② 加载器是副本 ⇒ 退回 LoadedIndex.GAME_LOADER；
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
                targetCl = LoadedIndex.GAME_LOADER;
            }
            if (targetCl == null) {
                targetCl = oldTccl;
            }
            int ok;
            long callsBefore = HiddenTransformer.calls();   // 【修1024 A1】自证：外壳转发计数（回调是否真发生）
            // 【20261224】重转换前先确保血读闸门在主 transformer 之后：否则剥覆写（直调 super）会把入口闸覆盖掉。
            ensureHealthAfterMain(inst, "retrofit-pre");
            long healthRtBefore = HealthGetterShield.RETRANSFORM_CLASSES.get();
            try {
                if (targetCl != null) {
                    Thread.currentThread().setContextClassLoader(targetCl);
                }
                ok = RetrofitExec.batch(inst, hits);
            } finally {
                try {
                    Thread.currentThread().setContextClassLoader(oldTccl);
                } catch (Throwable ignored) {
                    AgentLog.count("silent:TBAgent");
                }
            }
            long callsAfter = HiddenTransformer.calls();
            long echoed = callsAfter - callsBefore;
            long healthRtDelta = Math.max(0L, HealthGetterShield.RETRANSFORM_CLASSES.get() - healthRtBefore);
            int attempted = hits.size();
            try {
                attempted = RetrofitQueue.retransformable(hits).size();   // 与 RetrofitExec.batch 同口径（跳过 AppLoader 等）
            } catch (Throwable ignored) {
            }
            int failed = Math.max(0, attempted - ok);
            // 【20261223】重转换后的即时反射自证：无论成败都给 LivingEntity 家族打一行——看 getHealth 等
            //   到底声明在谁身上、父类链还有没有残留覆写；父类仍有 mods 来源覆写 ⇒ 追加一次父类 retrofit。
            stripSelfProof(hits);
            boolean effective = echoed > 0L;
            if (effective && ok > 0) {
                AgentLog.info("[断链·补课] 已 retransform " + hits.size() + " 个承载物类（成功 " + ok
                        + (failed > 0 ? "，失败 " + failed : "")
                        + "，transformer 回调=" + echoed
                        + "，健康重转换闸=+" + healthRtDelta
                        + "，TCCL=" + (targetCl == null ? "null" : targetCl.getClass().getName())
                        + "）—— 字节已交回 JVM 且被 JVM 接受（仅回调≠生效；成功=retransformClasses 未抛异常）");
                if (failed > 0) {
                    ActionLedger.record("retrofitPartial", "hits=" + hits.size() + " attempted=" + attempted
                            + " ok=" + ok + " fail=" + failed);
                }
                return ok;
            }
            if (effective) {
                // 【20261223】回调发生了但 retransformClasses 全失败（例：删方法触发
                //   UnsupportedOperationException: class redefinition failed: attempted to delete a method）
                //   —— 旧实现只要 echoed>0 就写"规则现在生效"，是假绿。这里明确判失败。
                AgentLog.warn("[修1024 补课失败] transformer 回调=" + echoed + " 但 retransform 成功 0/失败 "
                        + failed + "（hits=" + hits.size() + "/attempted=" + attempted
                        + "，TCCL=" + (targetCl == null ? "null" : targetCl.getClass().getName())
                        + "）⇒ 字节未落库，本次**不算生效**（异常明细见 [修1120 重转换失败]）");
                ActionLedger.record("retrofitFailed", "hits=" + hits.size() + " attempted=" + attempted
                        + " ok=0 echoed=" + echoed);
                return 0;
            }
            // 【修1024 A1】只以 retransform 无异常当成功 = 假绿：同局 jvmti 探针已多次证明
            //   "retransform 返回但 transformer 一次没被回调"。这里必须让"没生效"可见且不进成功口径。
            AgentLog.warn("[修1024 补课空转] retransform 调用成功但 transformer 回调计数 0 增长"
                    + "（hits=" + hits.size() + "/成功=" + ok + "，TCCL="
                    + (targetCl == null ? "null" : targetCl.getClass().getName())
                    + "）⇒ 本次**不算生效**（名单已入队；下一轮补课再试）");
            ActionLedger.record("retrofitNoCallback", "hits=" + hits.size() + " ok=" + ok);
            // 【修1083】空转 ≠ 放弃：12-02 局实锤——对手类（ExternalModEntity/SSUtil）的按需重定义
            //   在 CFLH 被接管窗口全部空转（返回=0），阶梯自愈成功后（回调=880）却只补了 43 个
            //   原版承载物类，对手类永远没被改写 ⇒ 血量/判死覆写整局不被打断。空转时把名单
            //   挂进 PRIORITY 补课队列，自愈/LateSweep 后会自动 drain 补上。
            try {
                java.util.List<String> retry = new java.util.ArrayList<String>(wantSlash.size());
                for (String n : wantSlash) {
                    if (n != null && !n.isEmpty()) {
                        retry.add(n);
                    }
                }
                RetrofitQueue.deferPriority(retry);
            } catch (Throwable ignored) {
                AgentLog.count("silent:TBAgent");
            }
            return 0;
        } catch (Throwable t) {
            ErrWatch.report("retrofitClassesByNames", t);
            return 0;
        }
    }

    /**
     * 【20261223 · 剥覆写自证】retransform 之后**立刻反射核对** LivingEntity 家族目标：
     * <ul>
     *   <li>getHealth / isDeadOrDying / isAlive / setHealth / hurt / actuallyHurt / die / remove / kill
     *       的 {@code getMethod(...).getDeclaringClass()}（虚分派实际落到谁）；</li>
     *   <li>本类当前仍自己声明哪些死亡链方法（getDeclaredMethod）；</li>
     *   <li>父类链（LivingEntity 以下）是否还有残留覆写；</li>
     *   <li>父类若为 mods 来源（非盟友、非隐藏类）且仍覆写 ⇒ 追加一次父类 retrofit（最多 2 层递归）。</li>
     * </ul>
     * 不改任何字节；异常全部吞掉计数，绝不影响主流程。返回追加处理的父类数。
     */
    private static int stripSelfProof(java.util.List<Class<?>> hits) {
        int extra = 0;
        try {
            if (hits == null || hits.isEmpty()) {
                return 0;
            }
            java.util.LinkedHashSet<Class<?>> ancestors = new java.util.LinkedHashSet<Class<?>>();
            for (int i = 0; i < hits.size(); i++) {
                Class<?> c = hits.get(i);
                if (c == null) {
                    continue;
                }
                String proof = null;
                try {
                    proof = OverrideStripper.selfProof(c);   // 非 LivingEntity 家族返回 null
                } catch (Throwable ignored) {
                }
                if (proof == null) {
                    continue;
                }
                AgentLog.throttled("stripProof:" + c.getName() + ":" + proof.hashCode(),
                        "[剥覆写·自证] " + proof + "｜retransform 后立即可见（本次是否落库见 [断链·补课]/[修1120 重转换失败]）");
                try {
                    ActionLedger.record("stripSelfProof", proof);
                } catch (Throwable ignored) {
                }
                try {
                    java.util.List<Class<?>> res = OverrideStripper.residualAncestors(c);
                    if (res != null && !res.isEmpty()) {
                        ancestors.addAll(res);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (ancestors.isEmpty()) {
                return 0;
            }
            Integer depthObj = STRIP_PROOF_DEPTH.get();
            int depth = depthObj == null ? 0 : depthObj.intValue();
            java.util.ArrayList<String> names = new java.util.ArrayList<String>();
            java.util.ArrayList<String> dots = new java.util.ArrayList<String>();
            for (Class<?> a : ancestors) {
                if (a != null) {
                    names.add(a.getName().replace('.', '/'));
                    dots.add(a.getName());
                }
            }
            if (names.isEmpty()) {
                return 0;
            }
            if (depth >= 2) {
                AgentLog.warn("[剥覆写·父类残留] 父类链仍有 " + names.size() + " 个 mods 来源类声明死亡链方法（"
                        + dots + "），但补剥递归已达上限 ⇒ 本轮不再追加（看 [剥覆写·自证] 的声明类=谁）");
                return 0;
            }
            AgentLog.warn("[剥覆写·父类残留] 目标父类仍自己声明死亡链方法（mods 来源、非盟友）⇒ 追加重转换 "
                    + names.size() + " 个父类：" + dots + "（判据=来源+声明，不写任何具体类名）");
            STRIP_PROOF_DEPTH.set(Integer.valueOf(depth + 1));
            try {
                extra = retrofitClassesByNames0(names);
            } finally {
                STRIP_PROOF_DEPTH.set(depthObj);
            }
        } catch (Throwable t) {
            AgentLog.count("silent:TBAgent");
        }
        return extra;
    }

    static int retrofitInjectTraces(String root, int budget) {
        return RetrofitExec.injectTraces(root, budget);
    }

    static java.util.List<Class<?>> pickInjectTraceClasses(Class<?>[] all, String root, int budget,
                                                           String[] prefixes) {
        return RetrofitExec.pick(all, root, budget, prefixes);
    }

    /** 【第32轮修221b】补课默认只挑原版/Forge 类。【修1024 P2-4】数组收私有：public 数组内容可被第三方改写。 */
    private static final String[] FRAMEWORK_PREFIXES = {"net.minecraft.", "net.minecraftforge."};

    /** 【修1024 P2-4】只读拷贝（RetrofitExec 等包内调用；外部拿不到可改的数组）。 */
    static String[] frameworkPrefixes() {
        return FRAMEWORK_PREFIXES.clone();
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
     * {@code example/othermod/screen/EntityRemoverCheckbox} 的**首次**加载，Forge 的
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
            Instrumentation in = instRaw();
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
    /** 【修1050】审查 P1-16：上次"真检"时刻（健康态 30s 一次，异常态 2s 一次）。 */
    private static volatile long HB_LAST_QUICK_MS = 0L;
    /** 【修1084】快检失败路径的自 attach 节流锚（5s 一次，防 attach 风暴）。 */
    private static volatile long HB_LAST_ATTACH_MS = 0L;

    /** 【修1024 A2】轻量哨兵检查上次执行时刻（心跳循环内按 heartbeatQuickMs 分片执行）。 */
    private static volatile long LAST_QUICK_HEAL = 0L;
    /** 【修1024 A1】重挂后哨兵自证仍失败的次数（进 A2 自检红项）。 */
    private static final java.util.concurrent.atomic.AtomicLong HEAL_NO_EFFECT =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1024 A1】重挂并自证回调恢复的次数。 */
    private static final java.util.concurrent.atomic.AtomicLong HEAL_OK =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1031】快检连续失败次数（2.6 类反制下 CFLH 可能整局不可恢复，不能 2s 一次 retransform 风暴）。 */
    private static final java.util.concurrent.atomic.AtomicLong HB_FAIL_STREAK =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1031】下一次允许重挂/retransform 的时刻（指数退避：2/4/8/16/32/60s）。 */
    private static volatile long HB_NEXT_TRY_MS = 0L;
    /** 【修1031】最近一次"重挂无效"告警/台账时刻（30s 节流，失败风暴下日志不能被刷爆）。 */
    private static volatile long HB_LAST_LOG_MS = 0L;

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
            ClassLoader gl = LoadedIndex.GAME_LOADER; // 【第31轮修64】游戏类在这个 loader 里（ModLauncher 的子加载器）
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
                                    // 【修854】就绪后扫一次：哪些 LivingEntity 子类自己覆写了血量/判死方法
                                    try {
                                        HealthOverrideProbe.scanOnce();
                                    } catch (Throwable ignored) {
                                        /* 允许：探测失败不影响主流程 */
                                    }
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

    /** 【20261224】内部取句柄（不加信任闸门；仅限 agent 内部调用）。 */
    private static Instrumentation instRaw() {
        return INST_REF.get();
    }

    /** 【第32轮修243】Instrumentation 访问口（包内 Tripwire / 看门狗用）。 */
    static Instrumentation instRef() {
        // 【修1024 P0-3】句柄面调用者校验：审查实证 mod 侧会用 getDeclaredMethod("instRef")+setAccessible 取句柄；
        //   包内可见挡不住反射，所以真正的一道闸是 requireTrusted（第三方帧 ⇒ SecurityException+WARN）。
        OursOnly.requireTrusted("TBAgent.instRef");
        return instRaw();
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
                        ClassLoader gl = LoadedIndex.GAME_LOADER;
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
                            java.util.Map<Thread, StackTraceElement[]> all = StackSample.top(200, 40);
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
                                    // 【修998】假阳性治理：GL 绘制/字体渲染天然长时间 RUNNABLE（14:32 实机栈顶是
                                    //   GL11.glDrawElements → Font$StringRenderOutput）⇒ 只有"栈顶真实帧是第三方"
                                    //   才算可疑卡死。第三方判定复用框架前缀表。
                                    if (!thirdPartyTop(all.get(th))) {
                                        stuck[i] = 0;
                                        continue;
                                    }
                                    stuck[i] = 0;
                                    AgentLog.warn("[修243 c3] " + tnames[i]
                                            + " 疑似卡死（RUNNABLE 同帧 3 采样，栈顶=第三方）⇒ 已写线程栈");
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
                                // 【CR86a】运行时痕迹扫描已搬到 RuntimeTells（这里只转发）
                                RuntimeTells.scanOnce();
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

    /**
     * 【修998】栈顶"真实帧"是不是第三方：跳过 JDK/原版/Forge/LWJGL/我方/mixin 注入帧与 GL 原生帧。
     * 用于把"GPU 慢导致的 RUNNABLE"从"死循环"里剔掉。
     */
    private static boolean thirdPartyTop(StackTraceElement[] st) {
        try {
            if (st == null) {
                return false;
            }
            int n = 0;
            for (StackTraceElement f : st) {
                if (f == null) {
                    continue;
                }
                String cn = f.getClassName();
                String m = f.getMethodName();
                if (cn.startsWith("java.") || cn.startsWith("jdk.") || cn.startsWith("sun.")
                        || cn.startsWith("net.minecraft") || cn.startsWith("com.mojang")
                        || cn.startsWith("org.lwjgl") || cn.startsWith("cpw.")
                        || cn.startsWith("com.terminalbane") || cn.startsWith("org.spongepowered")
                        || cn.startsWith("it.unimi") || cn.startsWith("io.netty")
                        || cn.startsWith("com.google")) {
                    continue;
                }
                if (m != null && (m.startsWith("handler$") || m.contains("terminalbane$"))) {
                    continue;
                }
                return ++n >= 1;   // 第一个真实第三方帧
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return false;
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
            java.util.Map<Thread, StackTraceElement[]> all = StackSample.top(200, 40);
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
                            CoremodRegistry.scan(instRaw());
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        try {
                            // 【修406】★封印复核再加“游戏已就绪”门控★：SealVerify 要 retransform，
                            //   如果此时还没进世界，Forge 的 eventbus 会在我们线程里解析事件类/父类
                            //   ⇒ 可能被缓存成“building event handler”失败（与修399/400 同一事故链）。
                            if (TrustedClock.monoMillis() - start >= 130000L && worldReadyNow(instRaw())) {
                                SealVerify.verify(instRaw(), 3);
                            }
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        // 【修395 · 红队第十三轮】W45 字节自证 + W47 FFM 形态审计（纯读；每轮限量；90 秒后起跑）
                        try {
                            // 【车45AK · 修520】★加载期降载★：W45/W47/W55/W52 四套 sweep ＋ jar 指纹复核
                            //   默认【关】（45AJ 本局堆 97%＋设备仅剩 308MB ⇒ 这些纯观察型重活让路）。
                            //   需要时用 -Dtb.auditSweep=1 打开。
                            if (instRaw() != null
                                    // 【修633】从系统属性改成**配置键**：原来 tb.auditSweep 是 -D 启动参数，
                                    //   FCL 里改不了、界面也看不到 ⇒ 这四套自证扫描从上线起一次没跑过，
                                    //   stats 常年「未扫」。现在走 cfg.auditSweep（可见可配），
                                    //   系统属性仍兼容（老启动脚本不受影响）。
                                    && ((CFG != null && CFG.auditSweep)
                                        || "1".equals(System.getProperty("tb.auditSweep", "0")))
                                    && TrustedClock.monoMillis() - start >= 90000L) {
                                ByteSelfProof.sweep(instRaw(), 12);
                                NativeFormAudit.sweep(instRaw(), 20);
                                ByteSelfProof.sweepSelf(instRaw(), 12);
                                // 【修397】W55 运行期定义/隐藏类形态 + W52 jar 指纹复核
                                HiddenClassAudit.sweep(instRaw(), 20);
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
                            NativeFormAudit.tick(instRaw());
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:TBAgent");
                        }
                        // 【车45DO · 修585】BootHeal：重启后自愈（就绪门后 run-once；FAST/STORM 检出才动手）
                        try {
                            BootHeal.tick(instRaw(), CFG);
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
                            // 【修1292】慢类 TOP8（≥20ms 的类变换）：定位"一批类各几十毫秒"的均匀卡顿
                            sb.append("slowClasses=").append(BaneTransformer.slowClassesLine()).append('\n');
                            // 【P1-6】有序变换管线的分项计时（拦截前/裁决/改写/校验）+ 乱序计数
                            sb.append("transformOrder=").append(TransformOrder.line()).append('\n');
                            sb.append("transformFault=").append(TransformFaults.line()).append('\n');
                            // 【P2-11】加密类载荷加载状态（已解密定义 / 明文调试 / 失败原因）
                            sb.append("encPayload=").append(EncPayload.line()).append('\n');
                            // 【修1293】native JVMTI 桥：回调次数/命中前缀/落盘数（✗ = 没挂上，纯 Java 照常）
                            // 【修1297】每分钟先做一次"原生钩子存活探测"（哨兵 retransform 看回调计数），
                            //   被对手 DISABLE 掉就当场重新武装 —— 再写状态行，保证这一行是探测后的真值。
                            try {
                                NativeBridge.probe();
                                NativeBridge.heartbeat();
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:TBAgent");
                            }
                            sb.append("nativeBridge=").append(NativeBridge.status()).append('\n');
                            // 【20261225】隐藏类解锁/重转换 + 周期扫描台账
                            sb.append("hiddenAccess=").append(HiddenAccess.summaryLine()).append('\n');
                            sb.append("hiddenWatch=").append(HiddenClassWatch.summaryLine()).append('\n');
                            // 【20261225】隐藏类自救核心（加密隐藏的 HiddenSelfCore：监控/自愈/重挂）
                            sb.append("hiddenSelf=").append(HiddenSelfGuard.summary()).append('\n');
                            // 【第32轮修174】遥测：反侦察计数 / 自我基线还原次数
                            // 【修427】保活台账：顶回/失败/未定/线程丢失/锚心跳
                            sb.append("keepAlive=").append(KeepAlive.summaryLine()).append('\n');
                            // 【修428】管道夺权 + transformer 名单计数
                            sb.append("launchPipe=").append(LaunchPipeGuard.summary()).append('\n');
                            // 【20261224】改血读锁 getter 闸 / 反射缓存盾计数（类/方法/样例）
                            sb.append(HealthGetterShield.summaryLine()).append('\n');
                            sb.append("foreignCft=").append(ForeignCftDefense.summary()).append('\n');
                            sb.append(PlayerArgGuard.summaryLine()).append('\n');
                            sb.append(EchoIntercept.summaryLine()).append('\n');
                            sb.append("reflectCacheShield=").append(ReflectCacheShield.summaryLine()).append('\n');
                            sb.append("orphanLoader=").append(OrphanLoaderAudit.summary()).append('\n');
                            sb.append("methodBaseline=").append(CriticalMethodBaseline.summary()).append('\n');
                            sb.append("transformers=").append(InjectAttribution.transformerLine()).append('\n');
                            sb.append("probeCount=").append(BaneTransformer.probeCount).append('\n');
                            sb.append("selfBaselineFixes=").append(BaneTransformer.selfBaselineFixes)
                                    .append(" selfBodyFixes=").append(BaneTransformer.selfBodyFixes).append('\n');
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
