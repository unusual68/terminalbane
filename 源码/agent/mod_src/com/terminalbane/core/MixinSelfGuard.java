package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261226 · 学 某外部实现 的 Mixin 配置面自保；mod 侧无 agent 兜底 + 可观测】。
 *
 * <p><b>为什么要有它</b>：{@link MixinPresence} 只能事后看 [APPLIED] 计数，发现
 * terminalbane.mixins.json 被从 Mixin 注册表里摘掉时已经晚了。本类在服务端 tick 里每 20 tick
 * 检查一次：用公开 API {@code org.spongepowered.asm.mixin.Mixins.getConfigs()} 与（可读时）
 * MixinProcessor 的 configs/pendingConfigs 找到己方配置，缓存对象，只做<b>只读核验/告警</b>。
 *
 * <p><b>20261226 修正（启动崩溃后）</b>：服务端 tick 时 Mixin 早已完成 selectConfigs——选中己方配置时
 * Mixin 本来就会把它从全局 Set 移入 pendingConfigs→configs，所以“全局 Set 里没有”≠被摘；
 * 此时把 Config 再 set.add() 回全局 Set 既不能恢复已选中的 Mixin，又可能与 selectConfigs 的迭代撞出
 * ConcurrentModificationException，或被别的环境重复 select。因此本类<b>不再写任何 Mixin 表</b>；
 * 真正的恢复只由 agent 侧 MixinConfigGuard 持有 processor 监视器时做。agent 不可用（属性缺失或
 * active!=1）时，本类只报告 mod / lost / encap，不兜底重插。
 *
 * <p><b>与 agent 的 MixinConfigGuard 协同</b>：agent 会把状态写到 System property
 * {@code terminalbane.mixinGuard.agent}（形如 active=1,restored=0,available=1,opened=1,...）。
 * 若读到 active=1，本类只做核验（以及可读时的 processor 表语义核验）；
 * 若 Mixin 模块已 opens（agent 的功劳），本类也会尝试只读地核验 MixinProcessor 的
 * configs/pendingConfigs 是否包含己方 MixinConfig，作为语义旁证；读不到就静默跳过，不告警。
 *
 * <p><b>边界</b>：
 * <ul>
 *   <li>不改 config 文件、不加配置项、不新增 UI/开关；只读 System property + Mixin 运行时对象；</li>
 *   <li>不触发类加载：本类自己只通过已加载的 Mixin 类（Class.forName initialize=false，且本类在
 *       服务端 tick 里首次使用时 Mixin 早已加载）；用 TCCL/自身 loader/系统 loader 依次尝试，失败按
 *       off 状态处理；</li>
 *   <li>所有 catch(Throwable) 都用 SilentWatch.count 留痕（C8），不静默；</li>
 *   <li>Mixin 模块未 opens 时（没有 agent）可能读不到 Config.getName：此时只能观测/报告 encap，
 *       无法按名字认领 Config；这是 Java 模块封装的硬边界，不是本类能绕过的。</li>
 * </ul>
 *
 * <p><b>line() 三态/五态（只读）</b>：mixinCfg=off（Mixin API 不可达）/ encap（可达但读不到
 * Config 名，无 agent 兜底不可用）/ mod（mod 兜底在册）/ mod-restored（mod 兜底重插过）/ lost
 * （可达、可读名、但己方配置不在且无法重插）/ agent（agent 属性 active=1；本类只核验）。
 */
public final class MixinSelfGuard {

    private static final String CONFIG_NAME = "terminalbane.mixins.json";
    private static final String AGENT_PROP = "terminalbane.mixinGuard.agent";
    /** 服务端 tick 节流：每 20 tick（约 1 秒）真正检查一次。 */
    private static final int CHECK_EVERY_TICKS = 20;
    /** 不可达/不可读时的重试间隔（避免每个节流点都抛异常刷 SilentWatch）。 */
    private static final long RETRY_GAP_MS = 5000L;

    private static final AtomicLong RESTORED = new AtomicLong();
    private static final AtomicLong ROUNDS = new AtomicLong();

    private static int tickCounter;
    private static volatile boolean reachable;
    private static volatile boolean agentActive;
    private static volatile boolean ownPresent;
    private static volatile long agentRestored;
    private static volatile String stateToken = "off";
    private static volatile String lastLoggedToken = "";
    /** 【本轮修复】运行期 MixinService 不可用（No mixin host service）：退避 10 分钟，避免每 ~1s 空抛异常刷守卫热点。 */
    private static volatile boolean serviceDead;
    private static long serviceDeadUntilMs;
    private static final long SERVICE_DEAD_BACKOFF_MS = 10L * 60L * 1000L;

    private static long nextReachTryMs;
    private static long nextNameRetryMs;
    private static Class<?> cMixins;
    private static Class<?> cEnv;
    private static Method mGetConfigs;
    private static Method mConfigName;
    private static Method mMixinName;
    private static Method mEnvDefault;
    private static Method mEnvActive;
    private static Field fProcessor;
    private static Field fConfigs;
    private static Field fPending;
    private static Object cachedConfig;

    private MixinSelfGuard() {
    }

    /**
     * 由 {@link GuardTicker#tick(net.minecraft.server.MinecraftServer)} 每 tick 调用；
     * 内部按 20 tick 节流。任何异常都被吞掉并记 SilentWatch，不影响 tick。
     */
    public static void tick() {
        try {
            tickCounter++;
            if (tickCounter < CHECK_EVERY_TICKS) {
                return;
            }
            tickCounter = 0;
            check();
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#tick", t);
        }
    }

    /** 自证行片段（只读 volatile 字段，不反射、不触发类加载；供 MixinPresence.line 追加）。 */
    public static String line() {
        String s = stateToken;
        long r = RESTORED.get();
        if (r > 0L && !"agent".equals(s)) {
            s = s + "(modRestored=" + r + ")";
        }
        if (agentActive && agentRestored > 0L) {
            s = s + "(agentRestored=" + agentRestored + ")";
        }
        return "mixinCfg=" + s;
    }

    private static void check() {
        ROUNDS.incrementAndGet();
        String prop = readAgentProp();
        boolean agentNow = propIsOne(prop, "active");
        long ar = propLong(prop, "restored");
        if (ar > 0L) {
            agentRestored = ar;
        }
        agentActive = agentNow;

        long now = TrustedClock.monoMillis();
        // 【本轮修复】MixinService 在 tick 阶段已不可用（运行期不会恢复）：退避期内不再调用 Mixins.getConfigs，
        //   有 agent 守卫时直接按 agent 状态报告，避免每秒抛 ServiceNotAvailableError（守卫异常热点/日志噪声）。
        if (serviceDead) {
            if (now < serviceDeadUntilMs) {
                reachable = false;
                ownPresent = agentNow;
                publish(agentNow, agentNow, agentNow ? "agent" : "off");
                return;
            }
            serviceDead = false;
        }
        if (cMixins == null) {
            if (now < nextReachTryMs) {
                // 还没到重试时间：沿用上次状态，只更新 agent 状态
                publish(false, false, "off");
                return;
            }
            nextReachTryMs = now + RETRY_GAP_MS;
            resolveMixinsClass();
        }
        if (cMixins == null) {
            reachable = false;
            ownPresent = false;
            publish(false, false, "off");
            return;
        }
        reachable = true;

        boolean nameAllowed = now >= nextNameRetryMs;
        boolean nameDenied = false;
        boolean found = false;
        boolean encap = false;

        // 1) 公开 API：Mixins.getConfigs()（Set<Config>）
        try {
            if (mGetConfigs == null) {
                mGetConfigs = cMixins.getMethod("getConfigs", new Class<?>[0]);
            }
            Object raw = mGetConfigs.invoke(null, new Object[0]);
            if (raw instanceof Set) {
                Set<?> set = (Set<?>) raw;
                Object[] snap = snapshotSet(set);
                Object foundObj = null;
                if (nameAllowed) {
                    nameDenied = false;
                    for (int i = 0; i < snap.length; i++) {
                        Object c = snap[i];
                        if (c == null) {
                            continue;
                        }
                        String nm = configName(c);
                        if (nm == null) {
                            nameDenied = true;
                            break; // 名字读不到（模块未 opens）：不再挨个对象抛异常
                        }
                        if (isOurs(nm)) {
                            foundObj = c;
                            break;
                        }
                    }
                } else {
                    nameDenied = true;
                }
                if (nameDenied && nameAllowed) {
                    nextNameRetryMs = now + RETRY_GAP_MS;
                }
                if (foundObj != null) {
                    cachedConfig = foundObj;
                    found = true;
                } else if (!nameDenied) {
                    if (cachedConfig != null && setContainsIdentity(set, cachedConfig)) {
                        found = true;
                    }
                    // 【20261226 修正】这里不再把 cachedConfig set.add() 回全局 Set：
                    // 服务端 tick 时 Mixin 早已完成选配置，选中后本来就不在全局 Set（在 processor.configs 里）；
                    // 事后重插全局既无效，又会与 selectConfigs 迭代/多环境 select 冲突。只读，缺失由下面
                    // probeProcessor 的语义核验补足；真正恢复由 agent 的 MixinConfigGuard 在 processor 锁内做。
                } else {
                    // 读不到名字：如果有旧缓存对象，用身份判断还在不在（不进行重插，避免与 agent 抢）
                    encap = true;
                    if (cachedConfig != null && setContainsIdentity(set, cachedConfig)) {
                        found = true;
                    }
                }
            }
        } catch (Throwable t) {
            if (noteServiceDead(t)) {
                reachable = false;
                ownPresent = agentNow;
                publish(agentNow, agentNow, agentNow ? "agent" : "off");
                return;
            }
            SilentWatch.count("MixinSelfGuard#getConfigs", t);
        }

        // 2) 语义核验：模块已打开（通常 agent 已 active 过）时只读 processor 的
        //    configs/pendingConfigs（List<MixinConfig>）；读不到不告警。
        boolean procSeen = false;
        if (nameAllowed && cEnv != null) {
            try {
                procSeen = probeProcessor(nameDenied);
            } catch (Throwable t) {
                SilentWatch.count("MixinSelfGuard#probeProcessor", t);
                nextNameRetryMs = now + RETRY_GAP_MS;
            }
        }

        if (serviceDead) {
            reachable = false;
            ownPresent = agentNow;
            publish(agentNow, agentNow, agentNow ? "agent" : "off");
            return;
        }
        ownPresent = found || procSeen;
        boolean missing = reachable && !ownPresent && !encap && !nameDenied;
        publish(agentNow, ownPresent, state(agentNow, ownPresent, encap, nameDenied, missing));
    }

    private static String state(boolean agentNow, boolean own, boolean encap, boolean nameDenied, boolean missing) {
        if (!reachable) {
            return "off";
        }
        if (agentNow) {
            if (own) {
                return "agent";
            }
            if (encap || nameDenied) {
                return "agent-verify";
            }
            return "agent-wait";
        }
        if (own) {
            return RESTORED.get() > 0L ? "mod-restored" : "mod";
        }
        if (encap || nameDenied) {
            return "encap";
        }
        return missing ? "lost" : "mod";
    }

    private static void publish(boolean agentNow, boolean own, String token) {
        agentActive = agentNow;
        ownPresent = own;
        if (!token.equals(stateToken)) {
            stateToken = token;
            if (!token.equals(lastLoggedToken)) {
                lastLoggedToken = token;
                try {
                    if ("lost".equals(token)) {
                        org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                                "[TerminalBane] [MixinSelfGuard] 己方 Mixin 配置不在册且当前无法重插（{}）", token);
                    } else if ("encap".equals(token) || "agent-verify".equals(token)) {
                        org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                                "[TerminalBane] [MixinSelfGuard] Mixin 模块未向本模组开放 Config 名读取，仅能观测（{}）", token);
                    } else if (!"off".equals(token)) {
                        org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                                "[TerminalBane] [MixinSelfGuard] 状态 -> {}{}", token,
                                RESTORED.get() > 0L ? "（mod 重插 " + RESTORED.get() + " 次）" : "");
                    }
                } catch (Throwable t) {
                    SilentWatch.count("MixinSelfGuard#logState", t);
                }
            }
        }
    }

    private static void logRestore(String where) {
        try {
            org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                    "[TerminalBane] [MixinSelfGuard] 已重插己方 Mixin 配置（{}，累计 {} 次；agentActive={}）",
                    where, RESTORED.get(), agentActive);
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#logRestore", t);
        }
    }

    private static void resolveMixinsClass() {
        if (cMixins != null) {
            return;
        }
        String[] names = {"org.spongepowered.asm.mixin.Mixins", "org.spongepowered.asm.mixin.MixinEnvironment",
                "org.spongepowered.asm.mixin.transformer.Config", "org.spongepowered.asm.mixin.transformer.MixinConfig"};
        ClassLoader[] loaders = {MixinSelfGuard.class.getClassLoader(), safeTccl(), ClassLoader.getSystemClassLoader()};
        for (int n = 0; n < names.length; n++) {
            for (int l = 0; l < loaders.length; l++) {
                ClassLoader ld = loaders[l];
                if (ld == null) {
                    continue;
                }
                try {
                    Class<?> c = Class.forName(names[n], false, ld);
                    if (c != null) {
                        if (n == 0) {
                            cMixins = c;
                        } else if (n == 1) {
                            cEnv = c;
                        }
                    }
                } catch (Throwable t) {
                    // 类还没加载/当前 loader 看不到：留痕但不刷屏（有 5 秒重试闸）
                    SilentWatch.count("MixinSelfGuard#resolve:" + names[n], t);
                }
            }
        }
    }

    private static ClassLoader safeTccl() {
        try {
            return Thread.currentThread().getContextClassLoader();
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#tccl", t);
            return null;
        }
    }

    private static Object[] snapshotSet(Set<?> set) {
        try {
            return set.toArray();
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#snapSet", t);
            return new Object[0];
        }
    }

    private static boolean setContainsIdentity(Set<?> set, Object obj) {
        if (obj == null) {
            return false;
        }
        try {
            Object[] arr = set.toArray();
            for (int i = 0; i < arr.length; i++) {
                if (arr[i] == obj) {
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#setContains", t);
        }
        return false;
    }

    private static String configName(Object config) {
        try {
            if (mConfigName == null || mConfigName.getDeclaringClass() != config.getClass()) {
                Method m = config.getClass().getMethod("getName", new Class<?>[0]);
                try {
                    m.setAccessible(true);
                } catch (Throwable t) {
                    SilentWatch.count("MixinSelfGuard#configNameAccess", t);
                }
                mConfigName = m;
            }
            Object v = mConfigName.invoke(config, new Object[0]);
            return v == null ? "" : v.toString();
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#configName", t);
            return null;
        }
    }

    private static String mixinName(Object mixinConfig) {
        try {
            if (mMixinName == null || mMixinName.getDeclaringClass() != mixinConfig.getClass()) {
                Method m = mixinConfig.getClass().getMethod("getName", new Class<?>[0]);
                try {
                    m.setAccessible(true);
                } catch (Throwable t) {
                    SilentWatch.count("MixinSelfGuard#mixinNameAccess", t);
                }
                mMixinName = m;
            }
            Object v = mMixinName.invoke(mixinConfig, new Object[0]);
            return v == null ? "" : v.toString();
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#mixinName", t);
            return null;
        }
    }

    private static boolean isOurs(String name) {
        return name != null && (CONFIG_NAME.equals(name) || name.endsWith("/" + CONFIG_NAME));
    }

    /**
     * 只读核验 MixinProcessor 的 configs / pendingConfigs 是否包含己方 MixinConfig。
     * 需要 Mixin 的 org.spongepowered.asm.mixin.transformer 包对调用方开放（agent 的 opens 会做到）；
     * 打不开时返回 false 且不产生告警噪声（由 SilentWatch 计数兜底，5 秒重试）。
     */
    private static boolean probeProcessor(boolean nameDenied) {
        if (cEnv == null || nameDenied) {
            return false;
        }
        try {
            if (mEnvDefault == null) {
                mEnvDefault = cEnv.getMethod("getDefaultEnvironment", new Class<?>[0]);
            }
            Object env = mEnvDefault.invoke(null, new Object[0]);
            if (env == null) {
                return false;
            }
            if (mEnvActive == null) {
                mEnvActive = env.getClass().getMethod("getActiveTransformer", new Class<?>[0]);
            }
            Object transformer = mEnvActive.invoke(env, new Object[0]);
            if (transformer == null) {
                return false;
            }
            if (fProcessor == null) {
                fProcessor = findField(transformer.getClass(), "processor");
            }
            if (fProcessor == null) {
                return false;
            }
            Object processor = fProcessor.get(transformer);
            if (processor == null) {
                return false;
            }
            if (fConfigs == null) {
                fConfigs = findField(processor.getClass(), "configs");
            }
            if (fPending == null) {
                fPending = findField(processor.getClass(), "pendingConfigs");
            }
            return listHasOurs(fConfigs == null ? null : fConfigs.get(processor))
                    || listHasOurs(fPending == null ? null : fPending.get(processor));
        } catch (Throwable t) {
            if (noteServiceDead(t)) {
                return false;
            }
            SilentWatch.count("MixinSelfGuard#probeProcessorBody", t);
            nextNameRetryMs = TrustedClock.monoMillis() + RETRY_GAP_MS;
            return false;
        }
    }

    /** 【本轮修复】识别 MixinService 不可用并拉长退避（运行期不会自行恢复）。 */
    private static boolean noteServiceDead(Throwable t) {
        try {
            for (Throwable c = t; c != null; c = c.getCause()) {
                String n = c.getClass().getName();
                String m = c.getMessage();
                if ((n != null && n.contains("ServiceNotAvailable"))
                        || (m != null && m.contains("No mixin host service"))) {
                    serviceDead = true;
                    serviceDeadUntilMs = TrustedClock.monoMillis() + SERVICE_DEAD_BACKOFF_MS;
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：分类失败按普通异常计数 */
        }
        return false;
    }

    private static boolean listHasOurs(Object raw) {
        if (!(raw instanceof java.util.List)) {
            return false;
        }
        try {
            java.util.List<?> list = (java.util.List<?>) raw;
            Object[] snap = list.toArray();
            for (int i = 0; i < snap.length; i++) {
                Object o = snap[i];
                if (o == null) {
                    continue;
                }
                String nm = mixinName(o);
                if (nm != null && isOurs(nm)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#listHasOurs", t);
        }
        return false;
    }

    private static Field findField(Class<?> cls, String name) {
        try {
            for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    try {
                        f.setAccessible(true);
                    } catch (Throwable t) {
                        SilentWatch.count("MixinSelfGuard#fieldAccess:" + name, t);
                    }
                    return f;
                } catch (NoSuchFieldException ignored) {
                    // 继续向父类找；不是异常场景，不记 SilentWatch
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#findField:" + name, t);
        }
        return null;
    }

    private static String readAgentProp() {
        try {
            String p = System.getProperty(AGENT_PROP);
            return p == null ? "" : p;
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#agentProp", t);
            return "";
        }
    }

    private static boolean propIsOne(String prop, String key) {
        return "1".equals(propGet(prop, key));
    }

    private static long propLong(String prop, String key) {
        String v = propGet(prop, key);
        if (v == null || v.isEmpty()) {
            return 0L;
        }
        try {
            return Long.parseLong(v);
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#propLong", t);
            return 0L;
        }
    }

    private static String propGet(String prop, String key) {
        if (prop == null || prop.isEmpty()) {
            return null;
        }
        try {
            String[] parts = prop.split(",");
            for (int i = 0; i < parts.length; i++) {
                String p = parts[i].trim();
                int eq = p.indexOf('=');
                if (eq > 0 && key.equals(p.substring(0, eq).trim())) {
                    return p.substring(eq + 1).trim();
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("MixinSelfGuard#propGet", t);
        }
        return null;
    }
}
