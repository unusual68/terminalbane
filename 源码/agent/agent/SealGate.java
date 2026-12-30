package com.terminalbane.agent;

/**
 * 【修370 · 通用封印闸门】—— 给所有「**整类封印**」判据（修326 渲染类 / 修328 重建链 /
 * 修329 表哑火 / 修330 攻击·清实体链 / 修349 动态调用点）加一道**统一闸门**。
 *
 * <p><b>为什么必须有</b>：整类封印的语义是「该类**非构造方法**恒返回默认值」。如果被封印的类
 * **在游戏启动期会被框架调用**（注册、初始化、属性装配），那么「返回默认值」= 注册进去的是
 * **null** ⇒ 启动直接崩。2026-09-25 连续两局实机崩就是这么来的：
 * <ul>
 *   <li>第一局：`example/othermod/init/ItemInit` 等被修326 封 ⇒ `Can't add null-object to the registry`；</li>
 *   <li>第二局：`example/othermod/entities/example_boss/某实体模组实体` 被修330 封
 *       ⇒ `applyAttributes()` 返 null ⇒ `AttributeSupplier$Builder` NPE。</li>
 * </ul>
 *
 * <p><b>闸门判据（全部客观、不点名任何 mod）</b>：
 * <ol>
 *   <li>简单类名是「注册 / 初始化 / 配置 / 胶水」形状（init / config / regist / setup / loader / factory / provider / renderers）；</li>
 *   <li>简单类名是「实体类」形状（以 {@code Entity} 结尾）—— 实体的属性装配与生命周期由框架在注册期调用；</li>
 *   <li>常量池含「注册参与者」标记（applyAttributes / createAttributes / AttributeSupplier /
 *       EntityAttributeCreationEvent / RegisterEvent / DeferredRegister / FMLCommonSetupEvent /
 *       FMLClientSetupEvent / RegisterRenderers / RegisterParticleProvidersEvent / …）。</li>
 * </ol>
 *
 * <p>命中 ⇒ 调用方**不做整类封印**（可以继续做其它类型的防御：类型清场、调用点闸门、对象守护等），
 * 只记一条台账（{@code 闸门跳过：…}），便于验收时对账「哪些类被放过、为什么」。
 *
 * <p>诚实边界：这是**放弃一部分进攻能力**换「不把自己玩崩」。想硬封这类类，只能另做
 * 「只封某个具体方法」而不是整类（当前 agent 管线里没有从 transform 路径做方法级封印的接口）。
 */
public final class SealGate {

    // ==================================================================================
    // [626-CM] Reseal throttle. Fixes the 2026-10-12 FPS collapse.
    //
    // Evidence from the device logs:
    //   - lag ledger: tick avg 45-55 ms, peak 298-584 ms, FPS 2-25, heap only 30-55%
    //   - vanilla server thread: "Can't keep up! Running 3686ms or 73 ticks behind"
    //   - action ledger histogram: 108x method deletion, 90x reseal-on-retransform,
    //     47x ExternalList, 24x ClientPacketListener, 22x 某实体模组实体
    // Cause: a class we already sealed is always let through the transformer, so every
    // peer redefinition cost a full ASM pass + rewrite + PreSealVerify (real defineClass)
    // and forced the JVM to deoptimize the whole class.
    //
    // Bounds: (1) 5 s minimum interval per class, (2) at most 2 reseals per second
    // globally, (3) stubborn classes (more than 8 reseals in 60 s) back off for 30 s,
    // (4) zero-cost skip when the incoming bytes equal the version we already sealed.
    // ==================================================================================
    private static final java.util.concurrent.ConcurrentHashMap<String, long[]> RESEAL =
            new java.util.concurrent.ConcurrentHashMap<String, long[]>();
    private static final java.util.concurrent.atomic.AtomicLong LAST_GLOBAL =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicInteger PER_SECOND =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private static final java.util.concurrent.ConcurrentHashMap<String, byte[]> SEALED_DIGEST =
            new java.util.concurrent.ConcurrentHashMap<String, byte[]>();
    /** 【修1050】审查 P2-8：两张表的淘汰顺序（先进先出）。 */
    private static final java.util.concurrent.ConcurrentLinkedQueue<String> DIGEST_ORDER =
            new java.util.concurrent.ConcurrentLinkedQueue<String>();
    private static final java.util.concurrent.ConcurrentLinkedQueue<String> RESEAL_ORDER =
            new java.util.concurrent.ConcurrentLinkedQueue<String>();
    private static final long MIN_INTERVAL_MS = 5000L;   // [626-CM] overridable via -Dtb.resealThrottleMs
    private static final long STUBBORN_BACKOFF_MS = 30000L;
    private static final int STUBBORN_COUNT = 8;
    private static final int GLOBAL_PER_SECOND = 2;
    // [626-CM] Bounded tables: a hostile or buggy peer can feed unlimited distinct
    // class names, so both maps must have a hard cap to avoid unbounded growth (OOM).
    private static final int RESEAL_MAX = 4096;
    private static final int DIGEST_MAX = 2048;

    /** True when the incoming bytes are exactly the version we already sealed. */
    static boolean sameAsSealed(String classSlash, byte[] in) {
        try {
            // 【20261225】隐藏类重转换上下文：不与同名真类共用封印摘要（避免错判"已封过"而跳过）
            if (HiddenAccess.inHiddenTransform()) {
                return false;
            }
            byte[] h = SEALED_DIGEST.get(classSlash);
            return h != null && in != null && java.util.Arrays.equals(h, digest(in));
        } catch (Throwable t) {
            return false;
        }
    }

    static void rememberSealed(String classSlash, byte[] out) {
        try {
            if (classSlash == null || out == null) {
                return;
            }
            // 【20261225】隐藏类字节不记到同名基类的封印摘要里（防污染真类；隐藏类每次重转换照常重跑管线）
            if (HiddenAccess.inHiddenTransform()) {
                return;
            }
            // 【修1050】审查 P2-8：达上限**不再 clear() 全清**（那是静默失忆：所有已封类
            //   立刻可以被对手"原样重定义"顶掉，而且日志里一个字都没有）。改成逐个淘汰最老的条目。
            // 【修1081-低危7】putIfAbsent 判新增：原 containsKey→add→put 三步非原子，两 transform
            //   线程同时登记同名类会在 ORDER 队列塞重复条目 ⇒ 提前 poll 掉仍活跃 key（摘要表失忆）。
            boolean fresh = SEALED_DIGEST.putIfAbsent(classSlash, digest(out)) == null;
            if (fresh) {
                DIGEST_ORDER.add(classSlash);
            }
            while (SEALED_DIGEST.size() >= DIGEST_MAX) {
                String old = DIGEST_ORDER.poll();
                if (old == null) {
                    AgentLog.warn("[修1050 封印摘要] 缓存达上限 " + DIGEST_MAX + " 且无可淘汰条目 ⇒ 本次不入表");
                    return;
                }
                if (!old.equals(classSlash)) {
                    SEALED_DIGEST.remove(old);
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
    }

    /** 【本轮修复】SealVerify 主动回封（对比漂移）专用：不受重封节流/预算限制（否则回封被节流跳过，却误报成“回封空转”）。 */
    private static final ThreadLocal<Boolean> FORCE_RESEAL = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static void beginForcedReseal() {
        FORCE_RESEAL.set(Boolean.TRUE);
    }

    public static void endForcedReseal() {
        FORCE_RESEAL.set(Boolean.FALSE);
    }

    /** 【本轮修复】类指针/隐藏类/直杀等“能力型”方法被封印过的类：重定义后优先回封，不排全局预算/顽固退避。 */
    private static final java.util.Set<String> CRITICAL_RESEAL =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    static void markCriticalIfCapability(String classSlash, java.util.List<String> sealed) {
        try {
            if (classSlash == null || sealed == null || sealed.isEmpty()) {
                return;
            }
            for (String m : sealed) {
                if (m == null) {
                    continue;
                }
                String l = m.toLowerCase(java.util.Locale.ROOT);
                if (l.contains("klassptr") || l.contains("definehidden") || l.contains("defineclass")
                        || l.contains("swapclass") || l.contains("replaceclass") || l.contains("setklass")
                        || l.contains("safeentity") || l.contains("forcehurt") || l.contains("killplayer")) {
                    CRITICAL_RESEAL.add(classSlash);
                    return;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：分类失败按普通类处理 */
        }
    }

    static boolean isCriticalReseal(String classSlash) {
        return classSlash != null && CRITICAL_RESEAL.contains(classSlash);
    }

    /** May this retransformation reseal the class? */
    static boolean allowReseal(String classSlash) {
        try {
            if (classSlash == null) {
                return true;
            }
            if (Boolean.TRUE.equals(FORCE_RESEAL.get())) {
                return true;
            }
            long now = TrustedClock.monoMillis();
            long minMs = minIntervalMs();
            long[] st = RESEAL.get(classSlash);
            if (st == null) {
                // 【修1050】审查 P2-8：达上限逐个淘汰，不再 clear() 全清
                if (RESEAL.size() >= RESEAL_MAX) {
                    String old = RESEAL_ORDER.poll();
                    while (old != null && RESEAL.size() >= RESEAL_MAX) {
                        if (!old.equals(classSlash)) {
                            RESEAL.remove(old);
                        }
                        old = RESEAL_ORDER.poll();
                    }
                    if (RESEAL.size() >= RESEAL_MAX) {
                        AgentLog.warn("[修1050 重封限速表] 达上限 " + RESEAL_MAX + " 且无可淘汰条目 ⇒ 本次只放行不记账");
                        return true;
                    }
                }
                RESEAL_ORDER.add(classSlash);
                st = new long[]{0L, 0L, 0L, 0L};   // lastMs, windowStart, count, backoffUntil
                long[] prev = RESEAL.putIfAbsent(classSlash, st);
                if (prev != null) {
                    st = prev;
                }
            }
            synchronized (st) {
                // 【本轮修复】能力型类（如提供 klassPtr/defineHiddenClass 的 PLZBase/SSUtil 等）重定义后优先回封：
                //   17:15 局 PLZBase 被对手重定义，重封被全局预算/退避跳过，4 分半后对手用它的 klassPtr
                //   把玩家换成隐藏类 SafeLocalPlayer/SafeServerPlayer（修1283 拒绝换回 ⇒ 玩家卡死到终局）。
                //   这里只对“封过能力型方法”的类放行，最少间隔 800ms，不受全局 2 次/秒与顽固退避限制。
                if (CRITICAL_RESEAL.contains(classSlash)) {
                    if (now - st[0] < 800L) {
                        return false;
                    }
                    st[0] = now;
                    st[2]++;
                    return true;
                }
                if (now < st[3]) {
                    return false;                                   // backoff active
                }
                if (now - st[0] < minMs) {
                    return false;                                   // same class too soon
                }
                if (now - st[1] > 60000L) {
                    st[1] = now;
                    st[2] = 0;
                }
                if (st[2] >= STUBBORN_COUNT) {
                    st[3] = now + STUBBORN_BACKOFF_MS;              // stubborn: back off
                    return false;
                }
                long lg = LAST_GLOBAL.get();
                if (now - lg >= 1000L && LAST_GLOBAL.compareAndSet(lg, now)) {
                    PER_SECOND.set(0);
                }
                // [626-CM] Count ALLOWED reseals only. Counting attempts also charged
                // rejected calls, which made the effective allowance depend on how many
                // calls were refused first (surfaced by TestResealThrottle as a flaky
                // "true,false,false" result). The per-class rules below run before this
                // point, so refused-per-class calls never touch the budget.
                if (PER_SECOND.get() >= GLOBAL_PER_SECOND) {
                    return false;
                }
                PER_SECOND.incrementAndGet();
                st[0] = now;
                st[2]++;
                return true;
            }
        } catch (Throwable t) {
            return true;                                            // fail open on error
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger SKIPPED =
            new java.util.concurrent.atomic.AtomicInteger(0);

    /** Record one throttled skip. The log call is rate limited on purpose. */
    static void noteThrottledSkip(String classSlash, String why) {
        try {
            SKIPPED.incrementAndGet();
            AgentLog.throttled("resealSkip:" + classSlash + ":" + why,
                    "[修626-CM 重封节流] " + (classSlash == null ? "?" : classSlash.replace('/', '.'))
                            + " skip reseal this round (" + why + ") - stops the redefine/reseal tug of war");
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
    }

    static int throttledSkipCount() {
        return SKIPPED.get();
    }

    /** [626-CM] Throttle window in ms. Override with -Dtb.resealThrottleMs=15000. */
    static long minIntervalMs() {
        try {
            String v = System.getProperty("tb.resealThrottleMs");
            if (v != null && v.length() > 0) {
                long n = Long.parseLong(v.trim());
                if (n >= 0L && n <= 600000L) {
                    return n;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        return MIN_INTERVAL_MS;
    }

    static int digestStateSize() {
        return SEALED_DIGEST.size();
    }

    static int resealStateSize() {
        return RESEAL.size();
    }

    private static byte[] digest(byte[] b) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            return md.digest(b);
        } catch (Throwable t) {
            byte[] c = new byte[Math.min(32, b == null ? 0 : b.length)];
            for (int i = 0; i < c.length; i++) {
                c[i] = b[i];
            }
            return c;
        }
    }

    /** 【修448-A】因“游戏尚未就绪”被闸门拒绝的类（就绪后统一补封；键=斜杠格式类名）。 */
    private static final java.util.Map<String, Long> PENDING_READY =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    /** 队列上限（防病态场景堆爆）。 */
    private static final int PENDING_MAX = 4000;

    /** 注册 / 初始化 / 配置 / 胶水形状词（与 RenderSilence.GLUE_WORDS 同口径）。 */
    static final String[] GLUE_WORDS = {
            "init", "config", "regist", "setup", "loader", "factory", "provider", "renderers",
            // 创造模式物品栏事件包装不能压平：压了 invoke 会让整个 mod 的物品都不进创造栏。
            "creativetab", "creativemodetab", "tabcontents",
            // 实体在关卡里的登记/追踪回调与 BossBar 事件类不能压平：压了 updateStatus/onCreated 会空转，
            // 导致靠近/受击抖动、追踪断开、血条消失。属于通用引擎回调形状保护。
            "entitycallback", "levelcallback", "bossevent",
            // 实体查询/tick 表桥接类：forEachFilteredTickList 等被注入进 EntityTickList.forEach；
            // 被全返回压成空方法后，整张实体 tick 表不再 tick 任何实体。
            "querybridge", "tickbridge"
    };

    /** 通用碰撞/几何状态标记：自动全返回或整类封印若压平这些类，会破坏实体碰撞箱/移动/同步状态。 */
    static final String[] GEOMETRY_MARKS = {
            "makeBoundingBox", "moveWithCollision", "setBoundingBox", "getBoundingBox",
            "EntityDimensions", "AABB"
    };

    private static boolean looksLikeGeometryState(byte[] bytes) {
        try {
            if (bytes == null || bytes.length < 16) {
                return false;
            }
            for (int i = 0; i < GEOMETRY_MARKS.length; i++) {
                String m = GEOMETRY_MARKS[i];
                if (m != null && m.length() > 0 && FastScan.containsAscii(bytes, m)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 「注册参与者」常量池标记：出现任一 ⇒ 这个类参与框架的注册 / 装配流程。 */
    static final String[] REG_MARKS = {
            "applyAttributes", "createAttributes", "AttributeSupplier", "EntityAttributeCreationEvent",
            "RegisterEvent", "DeferredRegister", "FMLCommonSetupEvent", "FMLClientSetupEvent",
            "RegisterRenderers", "RegisterParticleProvidersEvent", "RegisterColorHandlersEvent",
            "RegisterGeometryLoaders", "EntityRenderersEvent", "SpawnPlacements",
            // 【修371】模型 / 层定义面（第三连崩的根因）：模型类的 createBodyLayer 在**注册期与资源重载期**被调用，
            //   整类封印 ⇒ 返 null ⇒ `ImmutableMap` 拒收 null ⇒ 崩在 Rendering overlay / 层定义加载。
            "createBodyLayer", "LayerDefinition", "ModelLayerLocation", "registerLayerDefinitions",
            "RegisterLayerDefinitions", "createLayer",
            // 【20261225】物品栏/注册/配置/按键/菜单/覆盖层/能力等注册期事件包装：自动全返回不得压平。
            "BuildCreativeModeTabContentsEvent", "CreativeModeTab",
            "RegisterMenuScreensEvent", "RegisterGuiOverlaysEvent",
            "RegisterClientTooltipComponentFactoriesEvent", "RegisterKeyMappingsEvent",
            "RegisterCapabilitiesEvent", "RegisterCommandsEvent",
            "InterModEnqueueEvent", "InterModProcessEvent", "FMLConstructModEvent",
            "EntityInLevelCallback", "ServerBossEvent", "BossEvent", "CustomizeGuiOverlayEvent",
            "forEachFilteredTickList", "onEntityTickListForEach"
    };

    private SealGate() {
    }

    /**
     * 是否禁止「整类封印」。返回 null = 允许封印；非 null = 命中理由（调用方应跳过封印并记台账）。
     */
    /** 【车45BO ·修557】★良性形状豁免：第三方 Mixin 注入器★
     *  <p>定因（45BN）：修328「重建链」判据只看“引用了几个实体管理器组件”，而**内容 mod 的实体/区块 Mixin
     *  天生就引用这些组件**（它本来就是给实体管理器挂钩的）⇒ 必然误命中 ⇒ 整类封印 ⇒
     *  该 mod 的物品模型/贴图链断（实机实证：`Missing textures in model source_of_annihilation:sile#inventory`）
     *  且功能全废。这类误封“代价极大、收益≈0”，因此在闸门层**一律放行**。 */
    private static final String[] INJECTOR_MARKS = {
            "org/spongepowered/asm", "CallbackInfo", "mixin/injection/", "handler$", "LocalCapture"
    };

    /**
     * 【接手轮 · 复核 P2-8】**强标记**：只有真注入器才会带。而 {@code CallbackInfo} / {@code handler$} /
     * {@code LocalCapture} 是**弱标记** —— **被注入过的原版宿主**字节里同样会出现。
     */
    private static final String[] INJECTOR_STRONG_ARR = {"org/spongepowered/asm", "mixin/injection/"};

    private static boolean isStrongMark(String m) {
        for (int i = 0; i < INJECTOR_STRONG_ARR.length; i++) {
            if (INJECTOR_STRONG_ARR[i].equals(m)) {
                return true;
            }
        }
        return false;
    }

    private static boolean looksLikeInjector(String className, byte[] bytes) {
        try {
            boolean nameLike = false;
            if (className != null && className.length() > 0) {
                String low = className.toLowerCase(java.util.Locale.ROOT);
                nameLike = low.contains("/mixin/") || low.startsWith("mixin/") || low.contains("mixins");
            }
            // 【修1050】审查 P1-7：名字像 Mixin **不再是豁免理由**。
            //   旧实现只看类名含 /mixin/ 或 mixins 就免整类封印 —— 对手把作弊类放进 com/evil/mixin/
            //   即永久免疫，成本最低的绕过。现在要求**常量池里有 Mixin 运行时引用**（真注入器必有），
            //   名字只作为"弱标记"参与后面的联合判断。
            if (nameLike) {
                if (bytes == null || bytes.length == 0) {
                    return false;
                }
                // 【修1081-M16】FastScan.containsAscii 替代整类转 String：数万候选类 × 几十 KB 的
                //   ISO-8859-1 临时串是 GB 级临时对象（transform 热路径），会复发"进游戏慢"。
                if (FastScan.containsAscii(bytes, "org/spongepowered/asm")) {
                    return true;
                }
            }
            if (bytes != null && bytes.length > 0) {
                for (int i = 0; i < INJECTOR_MARKS.length; i++) {
                    String m = INJECTOR_MARKS[i];
                    if (m != null && m.length() > 0 && FastScan.containsAscii(bytes, m)) {
                        // 【接手轮 · 复核 P2-8】★内层判断必须真正参与返回★：原写法判完名字仍无条件
                        //   `return true` ⇒ 等于"常量池里出现任何 Mixin 标记就免整类封印"——连
                        //   **被注入过的原版宿主**（字节里有 handler$/CallbackInfo）也被豁免 ⇒
                        //   前缀封印整条空转。现在：强标记直接豁免；弱标记**必须名字也像注入器**。
                        if (isStrongMark(m)) {
                            return true;
                        }
                        if (className != null) {
                            String low2 = className.toLowerCase(java.util.Locale.ROOT);
                            if (low2.endsWith("proxy") || low2.contains("mixin")) {
                                return true;
                            }
                        }
                        // 名字不像注入器 ⇒ 不急下结论，继续看其余标记
                    }
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        return false;
    }

    /** 【车45BR ·修559】按**来源 jar** 的内容 mod 豁免：类来自 mods 且不是点名对手 ⇒ 不做整类封印。
     *  <p>为什么需要：修451 的豁免是“**字节里是否出现白名单命名空间**”，而 .jar 里被打包混淆过的内容 mod
     *  （例：全知之刃的 `a/b/c/e/q/ja`）字节里**根本没有** `source_of_annihilation` 字样 ⇒ 匹配不到 ⇒
     *  它的渲染回调类被整类封印 ⇒ 物品渲染链断（实机：加 agent 物品空白、不加 agent 正常）。 */
    private static final java.util.Map<String, Boolean> SRC_CONTENT =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();

    /** 每次 transform 时由 BaneTransformer 登记“这个类是不是内容 mod 的”。 */
    public static void noteSource(String className, boolean contentMod) {
        try {
            if (className != null) {
                SRC_CONTENT.put(className, Boolean.valueOf(contentMod));
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
    }

    /** 【修626-Q · 2026-10-11】**显式封印名单**（配置 {@code sealClasses}）：**优先于一切自动豁免**。
     *
     * <p>为什么必须优先：现有的自动豁免都是"**按形状/来源猜**"的保护——
     * ① {@code HeldExempt}（修451）：字节里出现"玩家在用物品的命名空间"就免封；
     * ② {@code SRC_CONTENT}（修559）：内容 mod 来源免封；
     * ③ {@code looksLikeInjector}（修557）：Mixin 注入器形状免封。
     * 而 {@code sealClasses} 是**显式点名**要封的类 —— 实机正是这里出的事：
     * 玩家身上带着外部模组的物品 ⇒ 修451 豁免整类封印 ⇒ 写进封印名单的 mixin 包/工具类**全被挡掉**
     * （日志实证：`[修451 豁免名单] 玩家在用的第三方物品命名空间=[fantasy_boundary] ⇒ 不做整类封印`）。
     * 更狠的是 `looksLikeInjector` 也会挡它的 mixin 类（那正是我们要封的东西）。
     */
    private static volatile java.util.List<String> EXPLICIT = new java.util.ArrayList<String>();

    /** 【修626-Q】登记显式封印名单（类名 contains 匹配；由 TBAgent 在配置装载后调用）。 */
    public static void setExplicit(java.util.Collection<String> seals) {
        try {
            java.util.ArrayList<String> copy = new java.util.ArrayList<String>();
            if (seals != null) {
                for (String s : seals) {
                    if (s != null && s.trim().length() > 0) {
                        copy.add(s.trim());
                    }
                }
            }
            EXPLICIT = copy;
            AgentLog.info("[修626-Q 显式封印优先] 已登记 " + copy.size() + " 条显式封印规则（优先于自动豁免）");
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
    }

    /** 【修626-AM】这个类是不是"**我方防线必须动、绝不退让**"的那一类
     *  （恢复机 / 备份 / 持久化 / 容器 / 管理器 / 实体）。
     *
     *  <p>为什么：对手最省力的赢法是「**你一动手我就把游戏搞崩**」——我们历史上为保游戏而退封
     *  （修370 就绪闸、修560 补封豁免、451 在用豁免、启动静默…）。所以做**分级退让**：
     *  **渲染/UI/装饰类**可以退让；**恢复机/容器/实体**这类"防线要害"**永不退让**。
     */
    public static boolean criticalForDefense(String className) {
        try {
            if (className == null) {
                return false;
            }
            String s = className.toLowerCase(java.util.Locale.ROOT);
            // ① 强标记：这些词本身就是"恢复/复活/注册表索引"的形状，contains 即可
            String[] strong = {"registryguard", "entitytype", "entitylookup", "entitysection",
                    "savetask", "resurrect", "revive", "respawn",
                    // 【修1045】实体面整体算防线要害
                    "/entity/", "/entities/", "/mob/", "/mobs/"};
            for (int i = 0; i < strong.length; i++) {
                if (s.contains(strong[i])) {
                    return true;
                }
            }
            // 【修1045】类名以 Entity 结尾（任意包路径）也算实体面
            if (s.length() > 8 && s.endsWith("entity")) {
                return true;
            }
            // ② 【修1050】审查 P0-7：宽词（manager/container/storage/persist/backup/restore/…）
            //   旧实现用 contains ⇒ "com/evil/StorageHelperUtil"、"ManagerialThing" 都算要害，
            //   再叠加 noRetreatCritical 默认 true，等于把半个 mods 目录都划进"绝不退让"。
            //   现在只认**简单类名以该词结尾**（XxxManager / XxxContainer / XxxStorage / XxxBackup…）。
            int slash = s.lastIndexOf('/');
            String simple = slash >= 0 ? s.substring(slash + 1) : s;
            String[] weakSuffix = {"manager", "container", "storage", "persist",
                    "backup", "restore", "recover", "guardian", "tickhandler"};
            for (int i = 0; i < weakSuffix.length; i++) {
                if (simple.length() > weakSuffix[i].length() && simple.endsWith(weakSuffix[i])) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修626-AL · 2026-10-11】**已封过一次的类**（永久生效，豁免不再让路）。
     *  <p>为什么需要：实机 `[修396 封印复核(体级)] …ServerTickHandler 运行期字节与封印时**不一致** ⇒ 体级漂移`
     *  ⇒ 对手把自己的类**还原/重定义**回原样，我们的封印被顶掉；而下次 transform 时又会被
     *  修451/557/559/436 那堆"豁免"挡住 ⇒ **封印永远落不下去**（八云紫就靠这条复活）。
     *  这里记一笔"封过就是封过" ⇒ 之后每次重转换都重新封印，漂移不再有窗口。 */
    private static final java.util.Set<String> SEALED_ONCE =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 【修626-AL】标记"这个类已经被我们封印过"（此后豁免不再拦它）。 */
    public static void markSealedOnce(String className) {
        try {
            if (HiddenAccess.inHiddenTransform()) {
                return;   // 【20261225】隐藏类不占用同名基类的"已封过"记忆
            }
            if (className != null && className.length() > 3) {
                SEALED_ONCE.add(className);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
    }

    /** 【修626-AL】这个类是否封过（漂移即重封用）。 */
    public static boolean sealedOnce(String className) {
        try {
            return className != null && SEALED_ONCE.contains(className);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修626-AL】已封过的类数量（自证）。 */
    public static int sealedOnceCount() {
        try {
            return SEALED_ONCE.size();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 【修626-Q】这个类是否被显式点名封印。
     *
     * <p>【修1050】审查 P0-6：**读实时配置**，不再读启动快照。
     * 旧实现只比对 {@code EXPLICIT}（启动时 {@code setExplicit(cfg.sealClasses)} 拷一次），
     * 而 {@code AutoSeal.add} 与 {@code Proposals} 批准只改 {@code cfg.sealClasses} ⇒
     * 运行期新增的条目在这里查不到 ⇒ 继续走 block0 ⇒ 被"内容 mod 来源豁免"拦下
     * ⇒ 用户点"批准封印"永远不生效（"名单 199 条｜封 0 个"的结构性原因之二）。
     *
     * <p>【修1050】审查 P1-10：{@code SEALED_ONCE} 不再从这里放行 —— 它只影响"漂移重封"
     * （见 {@link #block(String, byte[], boolean)}），不能因为"封过 1 个方法"就让整类越过就绪门/形状判据。
     */
    public static boolean explicitWanted(String className) {
        try {
            if (className == null) {
                return false;
            }
            // ① 实时配置（运行期批准 / 自动学习都在这里）
            AgentConfig live = null;
            try {
                live = TBAgent.liveCfg();
            } catch (Throwable ignored) {
                AgentLog.count("silent:SealGate");
            }
            if (live != null && NameMatch.isNamedClass(live.sealClasses, className)) {
                return true;
            }
            // ② 启动快照（cfg 不可用时的兜底；cfg 可用时它是子集）
            if (NameMatch.isNamedClass(EXPLICIT, className)) {
                return true;
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        return false;
    }

    /** 【修448-A】闸门入口：拒绝原因含“就绪”时记档，供世界就绪后补封。 */
    public static String block(String className, byte[] bytes) {
        return block(className, bytes, false);
    }

    /**
     * 【修1050】闸门入口（带"是否重转换"）。
     *
     * <p>审查 P1-10：{@code SEALED_ONCE} 从 {@code explicitWanted} 移出后，"漂移重封"改由这里承担 ——
     * 只有**运行期重转换**（对手把自己的类还原/重定义）时，才允许"封过的类"越过自动豁免；
     * 首载/补课一律走完整判据（就绪门、形状判据照旧）。
     */
    public static String block(String className, byte[] bytes, boolean redefining) {
        // 【修626-AS · A】**崩溃自愈**：上次硬终止后学到的"不再封印"名单 —— 最优先，连显式点名也要让路
        //   （意思是"换一种杀法"：容器摘除 / 语义击杀照旧，只是不再动它的字节）。
        try {
            if (NoSealMemory.isNoSeal(className)) {
                return "上次硬终止关联（不再封印；改用容器摘除/语义击杀）";
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        // 【20261225 · 硬保护】实体追踪回调/BossBar/实体查询-tick 桥接类：连“显式 sealClasses”也不能整类封印。
        //   理由：它们的方法被注入到原版实体追踪 / EntityTickList.forEach / 查询调用点；压平=原版调用点调到
        //   空方法，直接断掉 tick 表/实体表（实机 18:57 SEntityCallback、20:22 某状态模组QueryBridge 均因此被压平 →
        //   玩家 tickCount 恒 0、掉落物不 tick、实体追踪断开）。必须在 explicitWanted 之前拦（运行期自动加入
        //   sealClasses 的条目也算 explicitWanted，block0 里的豁免会被越过）。
        //   注意：Secret 的 *LevelHook/*GetterHook 不在本名单（维持 20:20 的整类封印状态，见 GLUE_WORDS 注释）。
        try {
            if (className != null) {
                String sb0 = className.toLowerCase(java.util.Locale.ROOT);
                if (sb0.contains("entitycallback") || sb0.contains("levelcallback") || sb0.contains("bossevent")
                        || sb0.contains("querybridge") || sb0.contains("tickbridge")) {
                    return "实体追踪/查询-tick 桥接类（硬保护：压平会断 tick 表/实体表/玩家 tick）";
                }
                if (looksLikeGeometryState(bytes)) {
                    return "实体碰撞/几何状态类（硬保护：压平会破坏碰撞箱、移动与同步状态）";
                }
            }
        } catch (Throwable ignored) {
        }
        // 【修626-Q】显式点名优先：这些类**越过一切自动豁免**（修451/修557/修559）直接放行封印。
        if (explicitWanted(className)) {
            return null;
        }
        // 【修1050】审查 P1-10：漂移重封（仅重转换场景）
        if (redefining && sealedOnce(className)) {
            AgentLog.throttled("reseal626al:" + className,
                    "[修626-AL 漂移即重封] " + (className == null ? "?" : className.replace('/', '.'))
                            + " 运行期被重定义 ⇒ 重新封印（不受自动豁免阻挠）");
            return null;
        }
        String r = block0(className, bytes);
        try {
            if (r != null && r.contains("就绪") && className != null
                    && PENDING_READY.size() < PENDING_MAX) {
                PENDING_READY.put(className, TrustedClock.monoMillis());
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        return r;
    }

    /** 【修448-A】就绪前被拒的类（快照）。 */
    public static java.util.List<String> pendingReady() {
        try {
            return new java.util.ArrayList<String>(PENDING_READY.keySet());
        } catch (Throwable t) {
            return new java.util.ArrayList<String>();
        }
    }

    /** 【修448-A】清空 pending 队列（补封完成后调用）。 */
    public static void clearPendingReady() {
        try {
            PENDING_READY.clear();
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
    }

    /** 【修1050】审查 P2-1：`__类_方法_事件` 三段式合成名（方法级哑火用），不是真类名。 */
    private static boolean isSyntheticMethodName(String className) {
        try {
            if (className == null) {
                return false;
            }
            int slash = className.lastIndexOf('/');
            String simple = slash >= 0 ? className.substring(slash + 1) : className;
            int i = simple.indexOf("__");
            if (i < 0) {
                return false;
            }
            String rest = simple.substring(i + 2);
            int us = 0;
            for (int k = 0; k < rest.length(); k++) {
                if (rest.charAt(k) == '_') {
                    us++;
                }
            }
            return us >= 2;   // __类_方法_事件（至少还有两个下划线分段）
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修370】闸门本体（原 block 实现）。 */
    private static String block0(String className, byte[] bytes) {
        // 【20261225 · 某实体模组 追踪/渲染】实体在关卡里的登记/追踪回调与 BossBar 事件类永不整类封印：
        //   它们名字里带 Entity，会被 noRetreat 跳过 451 豁免；实机 18:57:57 SEntityCallback/
        //   CEntityCallback 被整类封成空后，某实体模组 靠近抖动、受击后追踪断开/消失，SSBossEvent 血条消失。
        try {
            if (className != null) {
                String s0 = className.toLowerCase(java.util.Locale.ROOT);
                if (s0.contains("entitycallback") || s0.contains("levelcallback") || s0.contains("bossevent")) {
                    return "实体追踪回调/BossBar 事件类（压平会让靠近抖动、受击消失、血条消失）";
                }
                if (s0.contains("querybridge") || s0.contains("tickbridge")) {
                    return "实体查询/tick 表桥接类（压平会让整张 tick 表不 tick、玩家 tickCount 恒 0、掉落物不动）";
                }
                if (looksLikeGeometryState(bytes)) {
                    return "实体碰撞/几何状态类（压平会破坏碰撞箱、移动与同步状态）";
                }
            }
        } catch (Throwable ignored) {
        }
        // 【修626-AM】**分级退让**：恢复机/容器/实体这类"防线要害"类，自动豁免不生效
        //（对手"把游戏搞崩逼我们退让"的路子在这里被堵掉）；渲染/UI 类仍可退让。
        //
        // 【修1050】★审查 P0-7★：旧实现在这里直接 `return null`（=允许封印），
        //   把**就绪门、GLUE 判据、实体/模型判据、合成名判据**一起跳过了。
        //   noRetreatCritical 默认 true ⇒ 启动期只要有一条判据盯上"类名带 Manager/Container/Storage/Entity"
        //   的第三方类，就会在注册流程未结束时整类封印 ⇒ 注册进 BuiltInRegistries 的是 null ⇒ 启动崩
        //   （历史上三连崩 ItemInit / 某实体模组实体 / 某实体模组Model 的形态）。
        //   现在：只"跳过 451/557/559 三条自动豁免"，就绪门与形状判据照常执行。
        boolean noRetreat = false;
        try {
            AgentConfig c626am = TBAgent.liveCfg();
            if (c626am != null && c626am.noRetreatCritical && criticalForDefense(className)) {
                noRetreat = true;
                AgentLog.throttled("noRetreat626am:" + className,
                        "[修626-AM 绝不退让] " + (className == null ? "?" : className.replace('/', '.'))
                                + " 属于防线要害类（恢复机/容器/实体）⇒ 自动豁免不生效（仍过就绪门/形状判据）");
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        // 【修451】豁免：待封印类的字节里出现“玩家在用物品的命名空间” ⇒ 这是用户真在用的 mod
        //   ⇒ 不做整类封印（否则会把用户手里的武器砍成空转 —— 本机 13:52 的外部模组 ForeverUtil 就是这样没的）。
        try {
            if (!noRetreat) {
                // 【修455】宽限期：豁免名单还没到（mod 进世界才上报）⇒ 先只记账不封，避免“先封后豁免”
                if (bytes != null && HeldExempt.graceActive()) {
                    HeldExempt.SKIP_GRACE.incrementAndGet();
                    return "启动宽限期：等“玩家在用物品”名单（修455）";
                }
                if (HeldExempt.matchesAny(className, bytes)) {
                    HeldExempt.SKIP_EXEMPT.incrementAndGet();
                    return HeldExempt.reason();
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        // 【车45BO ·修557】③ 良性形状豁免：Mixin 注入器一律不整类封印（详见 looksLikeInjector 注释）
        // 【车45BR ·修559】来源豁免：来自 mods 且非点名对手的“内容 mod 类”一律不整类封印
        try {
            if (!noRetreat && Boolean.TRUE.equals(SRC_CONTENT.get(className))) {
                HeldExempt.SKIP_EXEMPT.incrementAndGet();
                return "内容 mod（按来源 jar 豁免整类封印；修559）";
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        try {
            if (!noRetreat && looksLikeInjector(className, bytes)) {
                HeldExempt.SKIP_EXEMPT.incrementAndGet();
                return "第三方 Mixin 注入器（良性形状；修557 豁免整类封印）";
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        try {
            if (className == null || className.length() == 0) {
                return null;
            }
            // 【车45BS ·修560】合成方法级哑火名（`__类_方法_事件`）**不进任意“整类封印”通道**
            //  （它们不是真类名；一旦被 pending→就绪补封 捞出去，就会绕过 修451/修559 的全部豁免）
            //  【修1050】审查 P2-1：旧判据 `contains("__")` 宽到误伤正常类名
            //  （如 `com/foo/My__Thing`）—— 现在只认 `__Xxx_yyy_zzz` 三段式形态。
            if (isSyntheticMethodName(className)) {
                return "合成方法级哑火名（修560：不整类封印）";
            }
            // 【修371】★结构性收口★：**游戏就绪前，一律禁止整类封印**。
            //   三连崩（① `ItemInit` 被封 ⇒ 注册 null；② `某实体模组实体` 被封 ⇒ `applyAttributes()` null ⇒ 属性 NPE；
            //   ③ `某实体模组Model` 被封 ⇒ `createBodyLayer()` null ⇒ 层定义 NPE）**全部发生在启动期**，
            //   共同点：整类封印把「框架在启动 / 资源重载期会调用的方法」一起封成了默认值。
            //   就绪后由修329 的「世界就绪重扫」按同一判据补封（那一刻注册流程已结束）；
            //   这样既保住进攻面，又不可能再因封印而炸启动。
            if (!TBAgent.gameReadyConfirmed()) {
                return "游戏尚未就绪（整类封印推迟到世界就绪后）";
            }
            String simple = RenderSilence.simpleName(className).toLowerCase(java.util.Locale.ROOT);
            if (simple.length() == 0) {
                return null;
            }
            // ① 注册 / 初始化 / 配置 / 胶水形状
            for (int i = 0; i < GLUE_WORDS.length; i++) {
                String w = GLUE_WORDS[i];
                if (w != null && w.length() > 0 && simple.contains(w)) {
                    return "类名是「注册/初始化/配置/胶水」形状（" + w + "）";
                }
            }
            // ② 实体类（属性装配 / 生命周期由框架在注册期与运行期调用）
            if (simple.endsWith("entity")) {
                return "实体类（属性装配/生命周期由框架调用）";
            }
            // ②b 【修371】模型类（`createBodyLayer()` 在注册期与**资源重载期**被调用 ⇒ 返 null = 层定义崩）
            if (simple.endsWith("model")) {
                return "模型类（层定义 createBodyLayer 在注册/资源重载期被调用）";
            }
            // ③ 常量池「注册参与者」标记
            if (bytes != null && bytes.length > 0) {
                // 【修1081-M16】同 looksLikeInjector：字节级扫描，不再整类转 String。
                for (int i = 0; i < REG_MARKS.length; i++) {
                    String m = REG_MARKS[i];
                    if (m != null && m.length() > 0 && FastScan.containsAscii(bytes, m)) {
                        return "常量池含注册参与者标记（" + m + "）";
                    }
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        return null;
    }

    /**
     * 【20261224 修 · 真终端放出崩溃】自动全返回（allReturnAuto / echoSoftShell）的独立安全闸。
     *
     * <p>病根：22:18 局软空壳在 mod 注册期把
     * `mods.mmr.terminal.init.__某实体Entities_registerAttributes_EntityAttributeCreationEvent`、
     * `某实体模组.omnimobs.events.ModCommonEvents`、`ClientConfig/CommonConfig` 等注册/初始化事件类
     * 结构全返回（压平 invoke/registerAttributes/commonSetup）⇒ Forge 打印
     * `Entity terminal:real_terminal has no attributes`（所有对手实体都中招）⇒ 玩家用生成物品放真终端时
     * `LivingEntity.<init> → AttributeMap.getValue` 因 supplier=null 抛 NPE，客户端崩溃。
     *
     * <p>原 SealGate 的注册参与者/胶水形状保护只拦截“整类封印”，自动全返回路径没有走它。
     * 这里复用同一组判据；只挡注册/初始化/配置/合成事件注册包装，战斗事件包装
     * （如 `__某内容模组_onServerTick_ServerTickEvent`）仍可被软空壳压平。
     *
     * @return null = 可自动全返回；非 null = 跳过理由
     */
    static String autoReturnGuard(String className, byte[] bytes) {
        try {
            if (className == null || className.isEmpty()) {
                return "空类名";
            }
            String simple = RenderSilence.simpleName(className).toLowerCase(java.util.Locale.ROOT);
            for (int i = 0; i < GLUE_WORDS.length; i++) {
                String w = GLUE_WORDS[i];
                if (w != null && w.length() > 0 && simple.contains(w)) {
                    return "注册/初始化/配置/胶水形状（" + w + "）";
                }
            }
            for (int i = 0; i < REG_MARKS.length; i++) {
                String m = REG_MARKS[i];
                if (m == null || m.length() == 0) {
                    continue;
                }
                if (className.contains(m)
                        || (bytes != null && bytes.length > 0 && FastScan.containsAscii(bytes, m))) {
                    return "注册参与者标记（" + m + "）";
                }
            }
            if (looksLikeGeometryState(bytes)) {
                return "实体碰撞/几何状态（自动全返回会破坏碰撞箱/移动状态）";
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
