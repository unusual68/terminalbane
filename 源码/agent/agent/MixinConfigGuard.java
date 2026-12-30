package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261226 · 学 某外部实现 的 Mixin 配置面自保；纯自保，只重插自己，不删/不改别人的配置】。
 *
 * <p><b>要治的病</b>：对手可以从 Mixins.getConfigs()（公开 Set&lt;Config&gt;）或 MixinProcessor 的
 * configs/pendingConfigs（List&lt;MixinConfig&gt;）里把 terminalbane.mixins.json 摘掉；本模组
 * terminalbane.mixins.json 是 required=false，被摘了不会报错，只会静默失效（MixinPresence 只能事后看
 * [APPLIED] 计数，无法把配置放回去）。本类是 agent 侧兜底：周期核验己方配置是否还在，不在就重插。
 *
 * <p><b>不做的事</b>：不删除/不屏蔽任何别的 Mixin 配置；不调用 Mixin.reload；不重放已应用/已跳过的
 * Mixin；不碰其它 mod 的 Config/MixinConfig 对象；不改任何游戏逻辑。
 *
 * <p><b>为什么全程反射</b>：agent 用 --release 8 编译，且 Mixin 0.8.5 的
 * org.spongepowered.asm.mixin.transformer 包在命名模块 org.spongepowered.mixin 里未 export
 * （module-info 只 opens 给 gson）。这里用 Instrumentation.redefineModule 反射把
 * org.spongepowered.asm.mixin 与 org.spongepowered.asm.mixin.transformer opens 给：
 * 本 agent 所在 unnamed module、系统类加载器 unnamed module、游戏类加载器 unnamed module、
 * 以及已加载的 com.terminalbane.* 所在模块（TB mod 本身；Forge 下它可能是自动命名模块，
 * 仅开 game loader 的 unnamed module 不够 mod 侧 MixinSelfGuard 读取 Config.getName）。
 * 只 opens、不 exports、不改模块图其它部分；redefineModule 不存在（Java 8）时自动跳过。
 *
 * <p><b>线程</b>：单个 daemon 线程 tb-mixinguard，低优先级；启动前 120 秒每 500ms 轮询一次，
 * 稳定后每 3 秒一次；发生重插后 15 秒回到高频。所有异常吞掉并且每类只留一次日志；
 * 状态变化才写 System property（见下），不刷屏。
 *
 * <p><b>状态属性（供 mod 的 MixinSelfGuard 显示/协同）</b>：
 * terminalbane.mixinGuard.agent = active=1,restored=N,available=1,opened=1,global=1,processor=1,pending=0
 * <ul>
 *   <li>available=1：已找到并成功读取 Mixins.getConfigs()（Mixin 可用）；</li>
 *   <li>opened=1：Mixin 模块已 opens 成功或本来就是 unnamed（反射可读私有表）；</li>
 *   <li>active=1：当前己方 Config 在全局 Set 中，或己方 MixinConfig 在 processor 列表/待装列表中，
 *       即本守卫确实看到了己方配置（mod 看到 active=1 时只做核验，不再重插 processor 列表）；</li>
 *   <li>restored：累计重插次数（global/configs/pending 合计）；</li>
 *   <li>global/processor/pending：本轮己方配置分别是否在全局 Set、processor.configs、pendingConfigs 中。</li>
 * </ul>
 * 注意：属性缺失 = agent 里没有本守卫（或无 agent）；active=0 但属性存在 = agent 在，但尚未看到/恢复己方配置。
 */
public final class MixinConfigGuard {

    /** 己方 Mixin 配置名（与 mod 资源文件名一致）。 */
    private static final String CONFIG_NAME = "terminalbane.mixins.json";
    /** 状态属性名（与 mod MixinSelfGuard 约定）。 */
    private static final String AGENT_PROP = "terminalbane.mixinGuard.agent";
    /** 关闭开关：-Dtb.mixinConfigGuard=0。 */
    private static final boolean ENABLED = !"0".equals(System.getProperty("tb.mixinConfigGuard", "1"));

    private static final String[] OPEN_PKGS = {
            "org.spongepowered.asm.mixin",
            "org.spongepowered.asm.mixin.transformer"
    };

    private static final long STARTUP_HIGH_NANOS = 120000L * 1000000L;
    private static final long FAST_SLEEP_MS = 500L;
    private static final long SLOW_SLEEP_MS = 3000L;

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final AtomicLong RESTORED = new AtomicLong();
    private static final Set<String> NOTES = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    private MixinConfigGuard() {
    }

    /**
     * 启动守卫（幂等；在 TBAgent.premain 里 INST_REF.set(inst) 之后尽早调用）。
     * 无 agent / 被 -Dtb.mixinConfigGuard=0 关闭时不做任何事。
     */
    public static void start(final Instrumentation inst) {
        if (!ENABLED || inst == null) {
            return;
        }
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        try {
            Keeper keeper = new Keeper(inst);
            Thread t = new Thread(keeper, "tb-mixinguard");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY + 1);
            t.start();
            AgentLog.info("[Mixin配置自保] 已启动（daemon，仅守护 " + CONFIG_NAME
                    + "；只重插自己，不删/不改别人的配置）");
        } catch (Throwable t) {
            STARTED.set(false);
            AgentLog.info("[Mixin配置自保] 启动失败（不影响游戏）：" + t);
        }
    }

    private static void noteOnce(String key, String msg, Throwable t) {
        try {
            if (key != null && NOTES.add(key)) {
                AgentLog.info("[Mixin配置自保] " + msg
                        + (t == null ? "" : "（" + t.getClass().getSimpleName() + ": " + t.getMessage() + "）"));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 一个守卫线程的全部状态（不暴露静态 Instrumentation 字段，避免被对手扫描替换）。 */
    private static final class Keeper implements Runnable {

        private final Instrumentation inst;
        private final Set<Object> openedTargets = new HashSet<Object>();

        private Class<?> cMixins;
        private Class<?> cEnv;
        private Class<?> cConfig;
        private Class<?> cMixinConfig;

        private Method mGetConfigs;
        private Method mEnvDefault;
        private Method mEnvActive;
        private Method mConfigName;
        private Method mConfigVisited;
        private Method mMixinName;
        private Method mClassGetModule;
        private Method mLoaderUnnamed;
        private Method mModuleIsNamed;
        private Method mRedefine;

        private Field fConfigInner;
        private Field fProcessor;
        private Field fConfigs;
        private Field fPending;
        private Constructor<?> ctorConfig;

        private Object mixinModule;
        private long lastOpenNanos = 0L;
        private long highUntilNanos = 0L;

        /** 已缓存的己方全局 Config（Mixins.getConfigs 里的对象）。 */
        private Object cachedConfig;
        /**
         * Config.config 里的 MixinConfig（作为 global Set 重建的薄包装后备）。
         * 注意：processor 的 configs/pendingConfigs 只在【确实见过己方对象在同一个 List 实例里】之后才重插，
         * 避免在 Mixin 尚未选择配置 / 正常 pending→configs 迁移 / processor 重建时误插或重复应用。
         */
        private Object cachedMixinConfig;
        /** 当时缓存对象所属的 processor 列表身份（列表换了就不盲目重插旧对象）。 */
        private Object configsList;
        private Object pendingList;
        private Object cachedInConfigs;
        private Object cachedInPending;
        private int indexInConfigs = -1;
        private int indexInPending = -1;

        private boolean oursInConfigs;
        private boolean oursInPending;
        private boolean sawConfigsList;
        private boolean sawPendingList;
        private Object currentConfigsList;
        private Object currentPendingList;

        private boolean nameAccessFailed;
        /** 是否曾亲眼看到己方 MixinConfig 在 processor 的 configs/pendingConfigs 里（= 已被选中过）。 */
        private boolean everSelected;
        /** 本轮 activeProcessor() 是否看到了 Mixin transformer（或无法确认其不存在）。 */
        private boolean processorSeen;
        /** 锁内只记账，锁外统一打日志（避免持 processor 锁时进 AgentLog）。 */
        private int restoreCount;
        private String restoreWhere;
        private boolean active;
        private boolean opened;
        private boolean available;
        private String lastProp = "";

        Keeper(Instrumentation inst) {
            this.inst = inst;
        }

        public void run() {
            highUntilNanos = System.nanoTime() + STARTUP_HIGH_NANOS;
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    round();
                } catch (Throwable t) {
                    noteOnce("round:" + t.getClass().getName(), "轮询异常（继续下一轮）", t);
                }
                long sleep = System.nanoTime() < highUntilNanos ? FAST_SLEEP_MS : SLOW_SLEEP_MS;
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Throwable ignored) {
                    return;
                }
            }
        }

        private void round() {
            resolveLoadedClasses();
            if (cMixins == null) {
                publish(false, false, false, false, false, false);
                return;
            }

            boolean openedNow = ensureOpened();
            processorSeen = false;
            Object processor = activeProcessor();

            if (processor == null) {
                boolean availableNow = false;
                boolean present = false;
                // 【硬规则】没有拿到 processor 监视器 ⇒ 一律只读，绝不写任何 Mixin 表。
                // 不依赖“没看到 transformer 就说明选配置还没开始”这种 TOCTOU 推断：MixinEnvironment.transformer
                // 不是 volatile，transformer 构造器也是先挂 transformer 再赋 processor，读到 null 不能证明安全。
                try {
                    Object raw = getConfigs();
                    if (raw instanceof Set) {
                        availableNow = true;
                        present = checkGlobal((Set<?>) raw)[0];
                    } else {
                        noteOnce("getConfigs:" + (raw == null ? "null" : raw.getClass().getName()),
                                "Mixins.getConfigs() 返回非 Set（版本差异？）", null);
                    }
                } catch (Throwable t) {
                    noteOnce("global:" + t.getClass().getSimpleName(), "读取 Mixins.getConfigs() 失败", t);
                }
                if (processorSeen) {
                    noteOnce("nolock", "Mixin transformer 已存在但读不到 processor（模块未 opens？）：只读核验，不在无锁状态下重插", null);
                }
                publish(present, availableNow, openedNow, present, false, false);
                return;
            }

            boolean availableNow = false;
            boolean inGlobal = false;
            boolean inConfigs = false;
            boolean inPending = false;

            // 关键：MixinProcessor.applyMixins 是 synchronized 的（select/selectConfigs/prepareConfigs 都在其内），
            // 只有在持有 processor 监视器时才能读写这几张表。否则会与 selectConfigs 的 iter.remove() 撞车：
            // selectConfigs 正常选中己方配置时会把它从全局 Set 移入 pendingConfigs——那不是被摘，不能重插；
            // 旧实现在这里无锁 set.add()，直接把主线程的 LinkedHashSet 迭代打成 ConcurrentModificationException。
            synchronized (processor) {
                try {
                    Object raw = getConfigs();
                    if (raw instanceof Set) {
                        availableNow = true;
                        inGlobal = checkGlobal((Set<?>) raw)[0];
                    } else {
                        noteOnce("getConfigs:" + (raw == null ? "null" : raw.getClass().getName()),
                                "Mixins.getConfigs() 返回非 Set（版本差异？）", null);
                    }
                } catch (Throwable t) {
                    noteOnce("global:" + t.getClass().getSimpleName(), "读取 Mixins.getConfigs() 失败", t);
                }

                try {
                    boolean[] res = checkProcessor(processor, inGlobal);
                    inConfigs = res[0];
                    inPending = res[1];
                } catch (Throwable t) {
                    noteOnce("processor:" + t.getClass().getSimpleName(), "读取 MixinProcessor 表失败", t);
                }

                if (inConfigs || inPending) {
                    everSelected = true;
                }
                if (!inGlobal && !inConfigs && !inPending) {
                    // 三处都不在册。只有从未被选中过的配置才需要/才应该回到全局待选队列；
                    // 已选中过的配置若被摘，checkProcessor 已按原列表/原对象/原索引放回，绝不塞回全局 Set
                    // （否则可能被别的环境重复 select，且选中态应以 processor 两表为准）。
                    if (!everSelected) {
                        if (restoreGlobal()) {
                            inGlobal = true;
                            everSelected = false;
                        }
                    }
                }
            }

            // 日志放到锁外：不在持有 processor 监视器时调用 AgentLog（避免与主线程形成锁序反转）。
            flushRestoreLog();
            boolean activeNow = inGlobal || inConfigs || inPending;
            publish(activeNow, availableNow, openedNow, inGlobal, inConfigs, inPending);
        }

        private Object getConfigs() throws Exception {
            if (mGetConfigs == null) {
                mGetConfigs = cMixins.getMethod("getConfigs", new Class<?>[0]);
            }
            return mGetConfigs.invoke(null, new Object[0]);
        }

        /**
         * 当前（默认）环境的 MixinProcessor；Mixin 尚未创建 transformer 时返回 null。
         * 只读已加载类，不触发类加载。
         */
        private Object activeProcessor() {
            try {
                if (cEnv == null) {
                    return null;
                }
                // 保守：只要 MixinEnvironment 类已加载，就先认为“Mixin 可能已开始选配置”；
                // 只有下面明确读到 getActiveTransformer()==null 才清掉（此时才能安全无锁读写全局 Set）。
                processorSeen = true;
                if (mEnvDefault == null) {
                    mEnvDefault = cEnv.getMethod("getDefaultEnvironment", new Class<?>[0]);
                }
                Object env = mEnvDefault.invoke(null, new Object[0]);
                if (env == null) {
                    return null;
                }
                if (mEnvActive == null) {
                    mEnvActive = env.getClass().getMethod("getActiveTransformer", new Class<?>[0]);
                }
                Object transformer = mEnvActive.invoke(env, new Object[0]);
                if (transformer == null) {
                    processorSeen = false;
                    return null;
                }
                processorSeen = true;
                if (fProcessor == null) {
                    fProcessor = findField(transformer.getClass(), "processor");
                }
                if (fProcessor == null) {
                    noteOnce("noprocessor", "active transformer 上找不到 processor 字段（版本差异/代理包装）；仅全局 Set 自保", null);
                    return null;
                }
                return fProcessor.get(transformer);
            } catch (Throwable t) {
                noteOnce("activeproc:" + t.getClass().getSimpleName(), "读取当前 MixinProcessor 失败", t);
                return null;
            }
        }

        private void resolveLoadedClasses() {
            try {
                if (cMixins == null) {
                    cMixins = loaded("org/spongepowered/asm/mixin/Mixins");
                }
                if (cMixins == null) {
                    return;
                }
                if (cEnv == null) {
                    cEnv = loaded("org/spongepowered/asm/mixin/MixinEnvironment");
                }
                if (cConfig == null) {
                    cConfig = loaded("org/spongepowered/asm/mixin/transformer/Config");
                }
                if (cMixinConfig == null) {
                    cMixinConfig = loaded("org/spongepowered/asm/mixin/transformer/MixinConfig");
                }
            } catch (Throwable t) {
                noteOnce("resolve", "查找已加载的 Mixin 类失败", t);
            }
        }

        /** 用 LoadedIndex 按名字找已加载类：绝不触发类加载。 */
        private Class<?> loaded(String slash) {
            try {
                return LoadedIndex.bySlashName(inst, slash);
            } catch (Throwable t) {
                noteOnce("loaded:" + slash, "LoadedIndex 查找失败：" + slash, t);
                return null;
            }
        }

        // ------------------------------------------------------------------ 模块 opens

        private boolean ensureOpened() {
            try {
                if (mRedefine == null) {
                    mRedefine = instrumentationMethod("redefineModule");
                }
                if (mRedefine == null) {
                    return true; // Java 8：没有模块封装
                }
                if (mClassGetModule == null) {
                    mClassGetModule = Class.class.getMethod("getModule", new Class<?>[0]);
                }
                if (mixinModule == null) {
                    mixinModule = mClassGetModule.invoke(cMixins, new Object[0]);
                    if (mixinModule == null) {
                        return true;
                    }
                }
                if (mModuleIsNamed == null) {
                    try {
                        mModuleIsNamed = mixinModule.getClass().getMethod("isNamed", new Class<?>[0]);
                    } catch (Throwable ignored) {
                    }
                }
                if (mModuleIsNamed != null) {
                    Object named = mModuleIsNamed.invoke(mixinModule, new Object[0]);
                    if (Boolean.FALSE.equals(named)) {
                        return true; // unnamed：反射本来就通，无需 opens
                    }
                }

                Set<Object> targets = new LinkedHashSet<Object>();
                addTarget(targets, moduleOf(MixinConfigGuard.class));
                addTarget(targets, unnamedOf(ClassLoader.getSystemClassLoader()));
                addTarget(targets, unnamedOf(LoadedIndex.GAME_LOADER));
                try {
                    addTarget(targets, unnamedOf(Thread.currentThread().getContextClassLoader()));
                } catch (Throwable ignored) {
                }
                // 关键：TB mod 在 Forge 下可能是自动命名模块，不在 game loader 的 unnamed module 里；
                // 要把 Mixin的 transformer 包开给它，mod 侧 MixinSelfGuard 才能读 Config.getName / processor 私有列表。
                Class<?> marker = loaded("com/terminalbane/core/GuardTicker");
                if (marker == null) {
                    marker = loaded("com/terminalbane/core/MixinSelfGuard");
                }
                if (marker == null) {
                    marker = loaded("com/terminalbane/TerminalBaneMod");
                }
                if (marker != null) {
                    addTarget(targets, moduleOf(marker));
                }
                // Mixin 自己的模块不需要作为 opens 目标
                targets.remove(mixinModule);

                boolean hasNew = false;
                for (Object t : targets) {
                    if (t != null && !openedTargets.contains(t)) {
                        hasNew = true;
                        break;
                    }
                }
                if (!hasNew) {
                    return true;
                }
                long now = System.nanoTime();
                if (now - lastOpenNanos < 5000000000L) {
                    return false; // 失败/新目标时 5 秒内不反复调 redefineModule
                }
                lastOpenNanos = now;
                Map<String, Set<Object>> opens = new HashMap<String, Set<Object>>();
                for (int i = 0; i < OPEN_PKGS.length; i++) {
                    opens.put(OPEN_PKGS[i], targets);
                }
                mRedefine.invoke(inst, new Object[]{
                        mixinModule,
                        Collections.emptySet(),
                        Collections.emptyMap(),
                        opens,
                        Collections.emptySet(),
                        Collections.emptyMap()
                });
                openedTargets.addAll(targets);
                noteOnce("opened:" + targets.size(), "已 opens " + OPEN_PKGS[0] + " 与 " + OPEN_PKGS[1]
                        + " 给 " + targets.size() + " 个目标模块（仅用于读/修己方 Mixin 配置）", null);
                return true;
            } catch (Throwable t) {
                noteOnce("open:" + t.getClass().getSimpleName(), "打开 Mixin 模块失败（继续尝试；不影响游戏）", t);
                return false;
            }
        }

        private Method instrumentationMethod(String name) {
            try {
                Method[] ms = Instrumentation.class.getMethods();
                for (int i = 0; i < ms.length; i++) {
                    if (ms[i] != null && name.equals(ms[i].getName())) {
                        return ms[i];
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        private void addTarget(Set<Object> targets, Object module) {
            if (module != null) {
                targets.add(module);
            }
        }

        private Object moduleOf(Class<?> c) {
            try {
                if (c == null) {
                    return null;
                }
                if (mClassGetModule == null) {
                    mClassGetModule = Class.class.getMethod("getModule", new Class<?>[0]);
                }
                return mClassGetModule.invoke(c, new Object[0]);
            } catch (Throwable ignored) {
                return null;
            }
        }

        private Object unnamedOf(ClassLoader loader) {
            try {
                if (loader == null) {
                    return null;
                }
                if (mLoaderUnnamed == null) {
                    mLoaderUnnamed = ClassLoader.class.getMethod("getUnnamedModule", new Class<?>[0]);
                }
                return mLoaderUnnamed.invoke(loader, new Object[0]);
            } catch (Throwable ignored) {
                return null;
            }
        }

        // ------------------------------------------------------------------ 全局 Set<Config>

        /**
         * 返回 boolean[]{己方 Config 当前是否在全局 Set 中}。只读：绝不在这里 add。
         * 重插只走 restoreGlobal()，由 round() 在持有 processor 监视器且三处都不在册时调用。
         */
        @SuppressWarnings({"unchecked", "rawtypes"})
        private boolean[] checkGlobal(Set<?> rawSet) {
            Set<Object> set = (Set<Object>) rawSet;
            Object[] snap;
            try {
                snap = set.toArray();
            } catch (Throwable t) {
                noteOnce("snap:" + t.getClass().getSimpleName(), "读取 Mixins.getConfigs() 快照失败", t);
                return new boolean[]{false};
            }
            nameAccessFailed = false;
            Object found = null;
            for (int i = 0; i < snap.length; i++) {
                Object c = snap[i];
                if (c == null) {
                    continue;
                }
                String nm = configName(c);
                if (nm != null && isOurs(nm)) {
                    found = c;
                    break;
                }
                if (nameAccessFailed) {
                    break; // 名字读不到（模块未 opens）：不再挨个对象抛异常
                }
            }

            if (found != null) {
                cachedConfig = found;
                cacheInnerConfig(found);
                return new boolean[]{true};
            }

            // 名字读不到时，至少用已缓存的对象身份判断是否还在
            if (nameAccessFailed && cachedConfig == null) {
                return new boolean[]{false};
            }

            if (cachedConfig != null) {
                if (set.contains(cachedConfig)) {
                    return new boolean[]{true};
                }
            }

            return new boolean[]{false};
        }

        /**
         * 把己方配置放回“全局待选队列”（Mixins.getConfigs() 的 LinkedHashSet）。
         * 只能在持有 processor 监视器、三处都不在册、且从未被 select 过（everSelected=false 且 Config.isVisited()==false）时调用。
         * select(env) 每次都会把 visited 置 true；若把 visited 的配置再塞回全局 Set，可能被别的环境重复 select/重复 onSelect，
         * 所以 visited 读不到（unknown）时一律不写。只重插我们自己的原对象（Mixin 语义不变）。
         */
        @SuppressWarnings({"unchecked", "rawtypes"})
        private boolean restoreGlobal() {
            try {
                Object config = cachedConfig;
                if (config == null || everSelected) {
                    return false;
                }
                Boolean visited = visitedState(config);
                if (!Boolean.FALSE.equals(visited)) {
                    if (visited == null) {
                        noteOnce("visited-unknown", "读不到己方 Config.isVisited()：不向全局 Set 重插（防重复 select）", null);
                    }
                    return false;
                }
                Object raw = getConfigs();
                if (!(raw instanceof Set)) {
                    return false;
                }
                Set<Object> set = (Set<Object>) raw;
                boolean added = set.add(config);
                if (added || set.contains(config)) {
                    countRestored("global");
                    return true;
                }
            } catch (Throwable t) {
                noteOnce("addglobal:" + t.getClass().getSimpleName(), "向 Mixins.getConfigs() 重插己方 Config 失败", t);
            }
            return false;
        }

        /** 读取 Config.isVisited()（公共方法，但包未 export，需 setAccessible）；读不到返回 null（unknown，不写）。 */
        private Boolean visitedState(Object config) {
            try {
                if (mConfigVisited == null || mConfigVisited.getDeclaringClass() != config.getClass()) {
                    Method m = config.getClass().getMethod("isVisited", new Class<?>[0]);
                    try {
                        m.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                    mConfigVisited = m;
                }
                Object v = mConfigVisited.invoke(config, new Object[0]);
                return v instanceof Boolean ? (Boolean) v : null;
            } catch (Throwable t) {
                noteOnce("visited:" + t.getClass().getSimpleName(), "读取己方 Config.isVisited() 失败", t);
                return null;
            }
        }

        private String configName(Object config) {
            try {
                if (mConfigName == null || mConfigName.getDeclaringClass() != config.getClass()) {
                    Method m = config.getClass().getMethod("getName", new Class<?>[0]);
                    try {
                        m.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                    mConfigName = m;
                }
                Object v = mConfigName.invoke(config, new Object[0]);
                return v == null ? "" : v.toString();
            } catch (Throwable t) {
                nameAccessFailed = true;
                noteOnce("configname", "读取 Mixin Config.getName() 失败（模块可能未 opens）", t);
                return null;
            }
        }

        private void cacheInnerConfig(Object config) {
            if (cachedMixinConfig != null) {
                return;
            }
            try {
                if (fConfigInner == null) {
                    Class<?> cls = cConfig != null ? cConfig : config.getClass();
                    Field f = findField(cls, "config");
                    if (f == null) {
                        return;
                    }
                    fConfigInner = f;
                }
                Object inner = fConfigInner.get(config);
                if (inner != null) {
                    cachedMixinConfig = inner;
                }
            } catch (Throwable t) {
                noteOnce("inner:" + t.getClass().getSimpleName(), "读取 Config.config 失败（不影响全局 Set 恢复）", t);
            }
        }

        private Object buildConfig(Object mixinConfig) {
            try {
                if (cConfig == null) {
                    cConfig = loaded("org/spongepowered/asm/mixin/transformer/Config");
                }
                if (cConfig == null) {
                    return null;
                }
                if (ctorConfig == null) {
                    Constructor<?>[] cs = cConfig.getDeclaredConstructors();
                    for (int i = 0; i < cs.length; i++) {
                        Class<?>[] ps = cs[i].getParameterTypes();
                        if (ps != null && ps.length == 1 && ps[0].isInstance(mixinConfig)) {
                            try {
                                cs[i].setAccessible(true);
                            } catch (Throwable ignored) {
                            }
                            ctorConfig = cs[i];
                            break;
                        }
                    }
                }
                if (ctorConfig == null) {
                    return null;
                }
                return ctorConfig.newInstance(mixinConfig);
            } catch (Throwable t) {
                noteOnce("buildcfg:" + t.getClass().getSimpleName(), "重建 Config 包装失败（仅保留 processor 表恢复）", t);
                return null;
            }
        }

        // ------------------------------------------------------------------ processor 两表

        /** 返回 boolean[]{oursInConfigs, oursInPending}。调用方必须已持有 processor 监视器；inGlobal 用于门闩：只有三处都不在才补回 configs。 */
        private boolean[] checkProcessor(Object processor, boolean inGlobal) {
            oursInConfigs = false;
            oursInPending = false;
            sawConfigsList = false;
            sawPendingList = false;
            currentConfigsList = null;
            currentPendingList = null;
            try {
                if (processor == null) {
                    return new boolean[]{false, false};
                }
                if (fConfigs == null) {
                    fConfigs = findField(processor.getClass(), "configs");
                }
                if (fPending == null) {
                    fPending = findField(processor.getClass(), "pendingConfigs");
                }
                Object rawConfigs = fConfigs == null ? null : fConfigs.get(processor);
                Object rawPending = fPending == null ? null : fPending.get(processor);
                scanProcessorList(rawConfigs, true);
                scanProcessorList(rawPending, false);
                finishProcessorRestore(inGlobal);
                return new boolean[]{oursInConfigs, oursInPending};
            } catch (Throwable t) {
                noteOnce("proc:" + t.getClass().getSimpleName(), "读取 MixinProcessor configs/pendingConfigs 失败（仅语义核验；不影响全局 Set 恢复）", t);
                return new boolean[]{false, false};
            }
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private void scanProcessorList(Object raw, boolean isConfigs) {
            if (!(raw instanceof List)) {
                return;
            }
            List<Object> list = (List<Object>) raw;
            Object prevList = isConfigs ? configsList : pendingList;
            if (prevList != list) {
                // processor 被重建/列表换了：不把旧列表里的缓存对象盲目塞进新列表，重新从新列表认领
                if (isConfigs) {
                    configsList = list;
                    cachedInConfigs = null;
                    indexInConfigs = -1;
                } else {
                    pendingList = list;
                    cachedInPending = null;
                    indexInPending = -1;
                }
            }
            Object[] snap;
            try {
                snap = list.toArray();
            } catch (Throwable t) {
                return;
            }
            Object cache = isConfigs ? cachedInConfigs : cachedInPending;
            int idx = -1;
            Object found = null;
            if (cache != null) {
                for (int i = 0; i < snap.length; i++) {
                    if (snap[i] == cache) {
                        idx = i;
                        found = cache;
                        break;
                    }
                }
            }
            if (found == null) {
                for (int i = 0; i < snap.length; i++) {
                    Object o = snap[i];
                    if (o == null) {
                        continue;
                    }
                    String nm = mixinName(o);
                    if (nm != null && isOurs(nm)) {
                        idx = i;
                        found = o;
                        break;
                    }
                }
            }
            if (isConfigs) {
                sawConfigsList = true;
                currentConfigsList = list;
                if (found != null) {
                    cachedInConfigs = found;
                    indexInConfigs = idx;
                    cachedMixinConfig = found;
                    oursInConfigs = true;
                }
            } else {
                sawPendingList = true;
                currentPendingList = list;
                if (found != null) {
                    cachedInPending = found;
                    indexInPending = idx;
                    cachedMixinConfig = found;
                    oursInPending = true;
                }
            }
        }

        /**
         * 只在【同一 processor、同一 configs 列表身份、且以前亲眼见过己方 MixinConfig 在该列表里】时，
         * 才把原对象补回 processor.configs（= 已选中态被 某外部实现 之类摘掉后的恢复）。
         * 不再往 pendingConfigs 插：prepareConfigs 只在 select 期间消费 pending 并随后 clear，事后插回去不会被消费；
         * 而且持有 processor 锁的正常路径下 pending 在两轮之间本来就是空的。已选中态只以 configs 为准，绝不塞回全局 Set。
         * 调用方已持有 processor 监视器：applyMixins（configs 的唯一常规迭代点）与 prepareConfigs 都被串行化；
         * 边界：MixinProcessor.audit()/reload() 迭代 configs 不在 processor 锁内，属于极少数外部调用路径（见报告）。
         */
        private void finishProcessorRestore(boolean inGlobal) {
            if (oursInConfigs || oursInPending) {
                return;
            }
            // 字面执行“三处都不在册才重插”：全局待选 Set 里已有己方 wrapper 时不补 configs，
            // 否则下一次 applyMixins/select 会再次选中全局 wrapper，导致 configs 出现重复条目（模型探针 P5）。
            if (inGlobal) {
                return;
            }
            if (!(sawConfigsList && cachedInConfigs != null && configsList == currentConfigsList)) {
                return;
            }
            if (containsIdentity(currentConfigsList, cachedInConfigs)) {
                oursInConfigs = true;
                return;
            }
            insertAt(currentConfigsList, cachedInConfigs, indexInConfigs);
            if (containsIdentity(currentConfigsList, cachedInConfigs)) {
                oursInConfigs = true;
                countRestored("configs");
            }
        }

        private String mixinName(Object mixinConfig) {
            try {
                if (mMixinName == null || mMixinName.getDeclaringClass() != mixinConfig.getClass()) {
                    Method m = mixinConfig.getClass().getMethod("getName", new Class<?>[0]);
                    try {
                        m.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                    mMixinName = m;
                }
                Object v = mMixinName.invoke(mixinConfig, new Object[0]);
                return v == null ? "" : v.toString();
            } catch (Throwable t) {
                // 命名模块未 opens 时读不到；只影响语义核验/名字认领，不刷屏
                noteOnce("mixname", "读取 MixinConfig.getName() 失败（模块可能未 opens）", t);
                return null;
            }
        }

        private boolean isOurs(String name) {
            return name != null && (CONFIG_NAME.equals(name) || name.endsWith("/" + CONFIG_NAME));
        }

        private boolean containsIdentity(Object rawList, Object obj) {
            if (!(rawList instanceof List) || obj == null) {
                return false;
            }
            try {
                List<?> list = (List<?>) rawList;
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i) == obj) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
            return false;
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private void insertAt(Object rawList, Object obj, int index) {
            try {
                List list = (List) rawList;
                int at = index < 0 ? list.size() : Math.min(index, list.size());
                list.add(at, obj);
                // 旧下标可能因别的配置增删而过期；Mixin 自己 prepareConfigs 末尾也会 Collections.sort(configs)，
                // 这里补一次排序，恢复优先级顺序（MixinConfig 实现 Comparable）。
                try {
                    Collections.sort(list);
                } catch (Throwable ignored) {
                }
            } catch (Throwable t) {
                noteOnce("insert:" + t.getClass().getSimpleName(), "重插 MixinConfig 失败", t);
            }
        }

        /** 锁内只记账；日志由 flushRestoreLog() 在锁外打。 */
        private void countRestored(String where) {
            RESTORED.incrementAndGet();
            restoreCount++;
            restoreWhere = where;
            highUntilNanos = System.nanoTime() + 15000000000L;
        }

        private void flushRestoreLog() {
            if (restoreCount <= 0) {
                return;
            }
            int n = restoreCount;
            String where = restoreWhere;
            restoreCount = 0;
            restoreWhere = null;
            try {
                String msg = "[Mixin配置自保] 已重插己方 Mixin 配置（" + where
                        + (n > 1 ? " x" + n : "") + "，第 " + RESTORED.get() + " 次）";
                AgentLog.throttled("mixinconfig.restore", msg);
            } catch (Throwable ignored) {
            }
        }

        private Field findField(Class<?> cls, String name) {
            try {
                for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                    try {
                        Field f = c.getDeclaredField(name);
                        try {
                            f.setAccessible(true);
                        } catch (Throwable ignored) {
                        }
                        return f;
                    } catch (NoSuchFieldException ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        // ------------------------------------------------------------------ 状态发布

        private void publish(boolean activeNow, boolean availableNow, boolean openedNow,
                             boolean inGlobal, boolean inConfigs, boolean inPending) {
            String prop = "active=" + (activeNow ? 1 : 0)
                    + ",restored=" + RESTORED.get()
                    + ",available=" + (availableNow ? 1 : 0)
                    + ",opened=" + (openedNow ? 1 : 0)
                    + ",global=" + (inGlobal ? 1 : 0)
                    + ",processor=" + (inConfigs ? 1 : 0)
                    + ",pending=" + (inPending ? 1 : 0);
            try {
                if (!prop.equals(lastProp)) {
                    lastProp = prop;
                    System.setProperty(AGENT_PROP, prop);
                }
            } catch (Throwable ignored) {
            }
            if (openedNow != opened) {
                opened = openedNow;
                if (openedNow) {
                    AgentLog.info("[Mixin配置自保] Mixin 模块 opens 就绪（可读 Config/MixinConfig 私有表）");
                }
            }
            if (availableNow != available) {
                available = availableNow;
            }
            if (activeNow != active) {
                active = activeNow;
                if (activeNow) {
                    AgentLog.info("[Mixin配置自保] 己方 Mixin 配置在册（global=" + (inGlobal ? 1 : 0)
                            + " processor=" + (inConfigs ? 1 : 0) + " pending=" + (inPending ? 1 : 0)
                            + "；累计重插=" + RESTORED.get() + "）");
                } else {
                    AgentLog.warn("[Mixin配置自保] 己方 Mixin 配置当前不在册/不可读（将由 mod 兜底或下轮重试；只观察）");
                }
            }
        }
    }
}
