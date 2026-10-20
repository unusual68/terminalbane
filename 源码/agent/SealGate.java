package com.terminalbane.agent;

/**
 * 【修370 · 通用封印闸门】—— 给所有「**整类封印**」判据（修326 渲染类 / 修328 重建链 /
 * 修329 表哑火 / 修330 攻击·清实体链 / 修349 动态调用点）加一道**统一闸门**。
 *
 * <p><b>为什么必须有</b>：整类封印的语义是「该类**非构造方法**恒返回默认值」。如果被封印的类
 * **在游戏启动期会被框架调用**（注册、初始化、属性装配），那么「返回默认值」= 注册进去的是
 * **null** ⇒ 启动直接崩。2026-09-25 连续两局实机崩就是这么来的：
 * <ul>
 *   <li>第一局：`flashfur/omnimobs/init/ItemInit` 等被修326 封 ⇒ `Can't add null-object to the registry`；</li>
 *   <li>第二局：`flashfur/omnimobs/entities/metapotent_flashfur/MetapotentFlashfurEntity` 被修330 封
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
    //     47x YukariList, 24x ClientPacketListener, 22x MetapotentFlashfurEntity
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
            if (SEALED_DIGEST.size() >= DIGEST_MAX && !SEALED_DIGEST.containsKey(classSlash)) {
                SEALED_DIGEST.clear();   // [626-CM] hard cap: drop all, keep running
            }
            SEALED_DIGEST.put(classSlash, digest(out));
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
    }

    /** May this retransformation reseal the class? */
    static boolean allowReseal(String classSlash) {
        try {
            if (classSlash == null) {
                return true;
            }
            long now = TrustedClock.monoMillis();
            long minMs = minIntervalMs();
            long[] st = RESEAL.get(classSlash);
            if (st == null) {
                if (RESEAL.size() >= RESEAL_MAX) {
                    RESEAL.clear();              // [626-CM] hard cap: drop all, keep running
                }
                st = new long[]{0L, 0L, 0L, 0L};   // lastMs, windowStart, count, backoffUntil
                long[] prev = RESEAL.putIfAbsent(classSlash, st);
                if (prev != null) {
                    st = prev;
                }
            }
            synchronized (st) {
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
            "init", "config", "regist", "setup", "loader", "factory", "provider", "renderers"
    };

    /** 「注册参与者」常量池标记：出现任一 ⇒ 这个类参与框架的注册 / 装配流程。 */
    static final String[] REG_MARKS = {
            "applyAttributes", "createAttributes", "AttributeSupplier", "EntityAttributeCreationEvent",
            "RegisterEvent", "DeferredRegister", "FMLCommonSetupEvent", "FMLClientSetupEvent",
            "RegisterRenderers", "RegisterParticleProvidersEvent", "RegisterColorHandlersEvent",
            "RegisterGeometryLoaders", "EntityRenderersEvent", "SpawnPlacements",
            // 【修371】模型 / 层定义面（第三连崩的根因）：模型类的 createBodyLayer 在**注册期与资源重载期**被调用，
            //   整类封印 ⇒ 返 null ⇒ `ImmutableMap` 拒收 null ⇒ 崩在 Rendering overlay / 层定义加载。
            "createBodyLayer", "LayerDefinition", "ModelLayerLocation", "registerLayerDefinitions",
            "RegisterLayerDefinitions", "createLayer"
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
            if (className != null && className.length() > 0) {
                String low = className.toLowerCase(java.util.Locale.ROOT);
                if (low.contains("/mixin/") || low.startsWith("mixin/") || low.contains("mixins")) {
                    return true; // 名字就在 mixin 包里
                }
            }
            if (bytes != null && bytes.length > 0) {
                String text = new String(bytes, "ISO-8859-1");
                for (int i = 0; i < INJECTOR_MARKS.length; i++) {
                    String m = INJECTOR_MARKS[i];
                    if (m != null && m.length() > 0 && text.contains(m)) {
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
     * 玩家身上带着幻想境界的物品 ⇒ 修451 豁免整类封印 ⇒ 写进封印名单的 mixin 包/工具类**全被挡掉**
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
            String[] marks = {"backup", "restore", "recover", "tickhandler", "guardian", "manager",
                    "persist", "storage", "container", "registryguard", "entitytype", "entitylookup",
                    "entitysection", "savetask", "resurrect", "revive", "respawn", "net/minecraft/fantasyboundary",
                    "net/wzz", "net/mcreator"};
            for (int i = 0; i < marks.length; i++) {
                if (s.contains(marks[i])) {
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

    /** 【修626-Q】这个类是否被显式点名封印。 */
    public static boolean explicitWanted(String className) {
        try {
            if (className == null) {
                return false;
            }
            if (SEALED_ONCE.contains(className)) {
                return true;   // 【修626-AL】封过的类 ⇒ 永久放行（豁免不再拦）
            }
            // 【审查 P1-5】统一判据（原来 EXPLICIT 集合用原始 contains ⇒ 点号条目永不命中）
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
        // 【修626-AS · A】**崩溃自愈**：上次硬终止后学到的"不再封印"名单 —— 最优先，连显式点名也要让路
        //   （意思是"换一种杀法"：容器摘除 / 语义击杀照旧，只是不再动它的字节）。
        try {
            if (NoSealMemory.isNoSeal(className)) {
                return "上次硬终止关联（不再封印；改用容器摘除/语义击杀）";
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        // 【修626-Q】显式点名优先：这些类**越过一切自动豁免**（修451/修557/修559）直接放行封印。
        if (explicitWanted(className)) {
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

    /** 【修370】闸门本体（原 block 实现）。 */
    private static String block0(String className, byte[] bytes) {
        // 【修626-AM】**分级退让**：恢复机/容器/实体这类"防线要害"类，任何自动豁免都不生效
        //（对手"把游戏搞崩逼我们退让"的路子在这里被堵掉）；渲染/UI 类仍可退让。
        try {
            AgentConfig c626am = TBAgent.CFG;
            if (c626am != null && c626am.noRetreatCritical && criticalForDefense(className)) {
                AgentLog.throttled("noRetreat626am:" + className,
                        "[修626-AM 绝不退让] " + (className == null ? "?" : className.replace('/', '.'))
                                + " 属于防线要害类（恢复机/容器/实体）⇒ 自动豁免不生效，照封");
                return null;
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        // 【修451】豁免：待封印类的字节里出现“玩家在用物品的命名空间” ⇒ 这是用户真在用的 mod
        //   ⇒ 不做整类封印（否则会把用户手里的武器砍成空转 —— 本机 13:52 的永爱 ForeverUtil 就是这样没的）。
        try {
            // 【修455】宽限期：豁免名单还没到（mod 进世界才上报）⇒ 先只记账不封，避免“先封后豁免”
            if (bytes != null && HeldExempt.graceActive()) {
                HeldExempt.SKIP_GRACE.incrementAndGet();
                return "启动宽限期：等“玩家在用物品”名单（修455）";
            }
            if (HeldExempt.matchesAny(bytes)) {
                HeldExempt.SKIP_EXEMPT.incrementAndGet();
                return HeldExempt.reason();
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        // 【车45BO ·修557】③ 良性形状豁免：Mixin 注入器一律不整类封印（详见 looksLikeInjector 注释）
        // 【车45BR ·修559】来源豁免：来自 mods 且非点名对手的“内容 mod 类”一律不整类封印
        try {
            if (Boolean.TRUE.equals(SRC_CONTENT.get(className))) {
                HeldExempt.SKIP_EXEMPT.incrementAndGet();
                return "内容 mod（按来源 jar 豁免整类封印；修559）";
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        try {
            if (looksLikeInjector(className, bytes)) {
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
            if (className.contains("__")) {
                return "合成方法级哑火名（修560：不整类封印）";
            }
            // 【修371】★结构性收口★：**游戏就绪前，一律禁止整类封印**。
            //   三连崩（① `ItemInit` 被封 ⇒ 注册 null；② `MetapotentFlashfurEntity` 被封 ⇒ `applyAttributes()` null ⇒ 属性 NPE；
            //   ③ `FlashfurModel` 被封 ⇒ `createBodyLayer()` null ⇒ 层定义 NPE）**全部发生在启动期**，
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
                String text = new String(bytes, "ISO-8859-1");
                for (int i = 0; i < REG_MARKS.length; i++) {
                    String m = REG_MARKS[i];
                    if (m != null && m.length() > 0 && text.contains(m)) {
                        return "常量池含注册参与者标记（" + m + "）";
                    }
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:SealGate");
        }
        return null;
    }
}
