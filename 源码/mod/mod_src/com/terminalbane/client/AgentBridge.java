package com.terminalbane.client;

import com.terminalbane.core.ActionLedger;
import com.terminalbane.core.CallerGuard;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.TrustedClock;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * mod 与「硬拦截 javaagent」之间的桥（第26轮）。
 * <p>
 * 两条路：
 * <ol>
 *   <li><b>状态探测</b>：用系统类加载器反射找 {@code com.terminalbane.agent.TBAgent}
 *       —— agent 通过 {@code -javaagent:} 加载时它就在 system classpath 上；</li>
 *   <li><b>配置读写</b>：直接编辑 {@code /storage/emulated/0/FCL/terminalbane-agent.properties}
 *       （保留注释、只改目标行），并在 agent 已加载时**运行时双写**（反射改 {@code TBAgent.CFG} 的字段/列表）。</li>
 * </ol>
 * 字符串类字段（封印名单等）采取"先缓存、约 0.6 秒后落盘"的节流策略，避免每敲一个字写一次盘。
 */
public final class AgentBridge {

    public static final String JAR_PATH = "/storage/emulated/0/FCL/terminalbane-agent.jar";
    public static final String CFG_PATH = "/storage/emulated/0/FCL/terminalbane-agent.properties";
    public static final String LOG_PATH = "/storage/emulated/0/FCL/terminalbane-agent.log";

    private static final String DEFAULT_SEAL =
            "isName,isDeath,isDead,isLifeLocked,isEntityFalling,killEntity,killPlayer";

    /** 【修1081-M8】改 ConcurrentHashMap：cache 被 tick/UI/agent 通知多线程读写，HashMap 并发写可坏表。 */
    private static final Map<String, String> cache = new java.util.concurrent.ConcurrentHashMap<>();
    /** 【修617】运行期双写（热更新）成功次数。 */
    private static final java.util.concurrent.atomic.AtomicLong HOT_UPDATES =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修617】「立即应用」次数。 */
    private static final java.util.concurrent.atomic.AtomicLong APPLIES =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修617】桥自证只打一次。 */
    private static boolean DIAG_DONE = false;
    /** 【修620b】写入后 2 秒自证：key → {我们写入的值, 时间戳}。 */
    private static final Map<String, String[]> VERIFY = new java.util.concurrent.ConcurrentHashMap<String, String[]>();
    /** 【修620b】被改回的次数。 */
    private static final java.util.concurrent.atomic.AtomicLong REWRITTEN =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1081-M8】跨线程可见：flush 由独立节拍读，写面在 UI/tick 线程改。 */
    private static volatile boolean dirty = false;
    private static volatile long dirtyAt = 0L;
    private static volatile Boolean loaded = null;

    /**
     * 【修1029 A4】写面调用者校验（只校验直接调用者，见 {@link CallerGuard#directCallerIsOurs}）。
     *
     * <p>要治的病：AgentBridge 的 public 写方法（noteBehavior/retrofitClasses/setBool/名单写）
     * 是"借我方手改 agent 配置/投证据/触发 retransform"的入口，同 JVM 第三方直接调即可。
     * 合法链（我方 UI / 我方 mixin）直接调用者一定是我方 jar 的类；第三方直接调 ⇒ 拒绝 + 台账。
     */
    private static boolean requireOurs(String api) {
        if (CallerGuard.directCallerIsOurs(AgentBridge.class)) {
            return true;
        }
        GuardEvents.reportThrottled("agentBridgeCaller:" + api,
                "§c[修1029 AgentBridge] 拒绝非我方调用：" + api + "（直调者非我方 jar 类）");
        ActionLedger.record("AgentBridgeCallerRejected", api);
        return false;
    }

    private AgentBridge() {
    }

    // ------------------------------------------------------------------ 状态探测

    /** agent 是否已加载（结果缓存，进程内不变）。 */
    public static boolean isLoaded() {
        if (loaded == null) {
            boolean ok = false;
            try {
                Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
                ok = c != null;
            } catch (Throwable ignored) {
            }
            loaded = ok;
        }
        return Boolean.TRUE.equals(loaded);
    }

    /** 状态行文本（供 GUI 显示）。 */
    public static String statusText() {
        if (!isLoaded()) {
            return "§b硬拦截 agent：§c✗ 未加载 §7→ 在 FCL「JVM 参数」里加 -javaagent 后重启";
        }
        String stat = "";
        try {
            Class<?> bt = Class.forName("com.terminalbane.agent.BaneTransformer", false, ClassLoader.getSystemClassLoader());
            Field f1 = bt.getDeclaredField("seenTargets");
            f1.setAccessible(true);
            Field f2 = bt.getDeclaredField("patchedClasses");
            f2.setAccessible(true);
            stat = " §7(命中 " + f1.getInt(null) + " 类 / 已改写 " + f2.getInt(null) + " 类)";
        } catch (Throwable ignored) {
        }
        return "§b硬拦截 agent：§a✓ 运行中" + stat;
    }

    /** 【第32轮修167】拦截计数汇总（体检第 6 行用）：线程拦截/标记 + 字节码改写/Mixin封印/自保护。 */
    public static String interceptCounts() {
        if (!isLoaded()) {
            return "§7agent 未加载（无计数）";
        }
        try {
            int tb = 0;
            int tm = 0;
            try {
                Class<?> h = Class.forName("com.terminalbane.agent.Hooks", false, ClassLoader.getSystemClassLoader());
                tb = statAtomic(h, "THREAD_BLOCKED");
                tm = statAtomic(h, "THREAD_MARKED");
            } catch (Throwable ignored) {
            }
            int patched = 0;
            int mixin = 0;
            int self = 0;
            try {
                Class<?> bt = Class.forName("com.terminalbane.agent.BaneTransformer", false, ClassLoader.getSystemClassLoader());
                patched = statField(bt, "patchedClasses");
                mixin = statField(bt, "mixinGuardClasses");
                self = statField(bt, "selfProtected");
            } catch (Throwable ignored) {
            }
            int fb = 0;
            int db = 0;
            try {
                fb = com.terminalbane.core.HookBridge.FILE_BLOCKED.get();
                db = com.terminalbane.core.HookBridge.DEFINE_BLOCKED.get();
            } catch (Throwable ignored) {
            }
            return "线程拦 " + tb + " /标记 " + tm + " · 改写 " + patched + " 类 · Mixin " + mixin
                    + " · 自保护 " + self + " · 文件拦 " + fb + " · 类定义拦 " + db;
        } catch (Throwable t) {
            return "（读取失败）";
        }
    }

    /** 【第32轮修167】读一个 agent 静态 int 计数（失败=0）。 */
    private static int statField(Class<?> c, String name) {
        try {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f.getInt(null);
        } catch (Throwable t) {
            return 0;
        }
    }
    /** 【第32轮修167】读一个 agent 静态 AtomicInteger 计数（私有字段也支持；失败=0）。 */
    private static int statAtomic(Class<?> c, String name) {
        try {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            Object v = f.get(null);
            if (v instanceof java.util.concurrent.atomic.AtomicInteger) {
                return ((java.util.concurrent.atomic.AtomicInteger) v).get();
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    // ------------------------------------------------------------------ 字符串字段（节流落盘）

    public static String sealMethods() {
        return get("sealMethods", DEFAULT_SEAL);
    }

    public static void setSealMethods(String v) {
        if (!requireOurs("setSealMethods")) {
            return;
        }
        setString("sealMethods", v);
    }

    public static String sealClasses() {
        return get("sealClasses", "");
    }

    public static void setSealClasses(String v) {
        if (!requireOurs("setSealClasses")) {
            return;
        }
        setString("sealClasses", v);
    }

    public static String extraPrefixes() {
        return get("extraPrefixes", "");
    }

    public static void setExtraPrefixes(String v) {
        if (!requireOurs("setExtraPrefixes")) {
            return;
        }
        setString("extraPrefixes", v);
    }

    // ------------------------------------------------------------------ 第32轮修92：全返回（agent 侧）

    /** 结构全返回（默认关）：命中目标类里的 void/boolean 方法 → 恒返回默认值。 */
    public static boolean allReturnStructural() {
        return getBool("allReturnStructural", false);
    }

    public static void setAllReturnStructural(boolean v) {
        setBool("allReturnStructural", v);
    }

    /**
     * 【全返回 · 打开即生效】外部模组自动全返回开关：打开后无需先攻击，agent 直接把
     * {@code /mods/} 下的外部模组类纳入结构全返回，并对已加载类立即重转换。
     */
    public static boolean allReturnAuto() {
        return getBool("allReturnAuto", false);
    }

    public static void setAllReturnAuto(boolean v) {
        setBool("allReturnAuto", v);
    }

    /**
     * 让 agent 当场对已加载外部模组类应用/恢复自动全返回。
     *
     * @return 1 = 已执行；-1 = agent 未就绪/拒调用
     */
    public static int applyAllReturnNow(boolean enable, String why) {
        if (!requireOurs("applyAllReturnNow")) {
            return -1;
        }
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object r = c.getMethod("applyAllReturnAuto", boolean.class, String.class).invoke(null, enable, why);
            return r instanceof Number ? ((Number) r).intValue() : -1;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AgentBridge.applyAllReturnNow", t);
            return -1;
        }
    }

    /**
     * 【20261223】
     * - {@code runtimeOnly}：只热更新运行期 CFG（不写 agent 配置文件）→ **不触发 agent 热重载**。
     *   背景：00:41:39 实测点回响开关写 properties → agent 热重载把运行时累积的 sealClasses 198→9、sealTargets 4→0、
     *   callFixes 100→93 冲掉，正在生效的 cwDefence/post 断链规则全失效。回响页开关改走本通道（持久化在
     *   BaneConfig，下一局启动时由 EchoSwitches 重新应用）。
     * - {@code runtimeValue}：读运行期 CFG 的实际值（不读文件/缓存，避免界面显示旧值）。
     */
    public static boolean runtimeOnly(String key, String value) {
        if (!requireOurs("runtimeOnly")) {
            return false;
        }
        try {
            String s = oneLine(value);
            cache.put(safeKey(key), s);
            pushRuntime(key, s);
            return true;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AgentBridge.runtimeOnly", t);
            return false;
        }
    }

    public static String runtimeValue(String key, String def) {
        try {
            if (!isLoaded()) {
                return def;
            }
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object cfg;
            try {
                cfg = c.getMethod("cfg").invoke(null);
            } catch (Throwable noMethod) {
                cfg = c.getField("CFG").get(null);
            }
            if (cfg == null) {
                return def;
            }
            java.lang.reflect.Field f = cfg.getClass().getField(key);
            Object v = f.get(cfg);
            return v == null ? def : String.valueOf(v);
        } catch (Throwable t) {
            return def;
        }
    }

    /** 【20261223】设置 agent 的 structuralMode（仅运行期热写；不写文件、不触发重载；持久化由 BaneConfig 负责）。 */
    public static void setStructuralMode(String mode) {
        if (!requireOurs("setStructuralMode")) {
            return;
        }
        String s = mode == null ? "V,Z" : mode.trim().toUpperCase(java.util.Locale.ROOT);
        if (s.isEmpty()) {
            s = "V,Z";
        }
        runtimeOnly("structuralMode", s);
    }

    /** 【20261223 · 回响物语对等】全局 Mixin 处理器抹除（含原版宿主 handler$/mixin$/foreign$）。 */
    public static int applyGlobalMixinStrip(boolean enable, String why) {
        if (!requireOurs("applyGlobalMixinStrip")) {
            return -1;
        }
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object r = c.getMethod("applyGlobalMixinStrip", boolean.class, String.class).invoke(null, enable, why);
            return r instanceof Number ? ((Number) r).intValue() : -1;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AgentBridge.applyGlobalMixinStrip", t);
            return -1;
        }
    }

    /**
     * 【20261224 · 回响对等加固】服务端主线程自愈脉冲。
     * <p>由 {@code EchoSwitches.tick()} 每 500ms 调用；agent 内部 1s 节流。作用：
     * ① 回响 2.0.0 的 agent 会周期性摘第三方 transformer（KillerAgent/PremainEater）并扫杀非白名单线程；
     *    本调用在 MC 服务端主线程（有 MC/Forge 栈帧，不会被其线程判据命中）把我们的 transformer
     *    重挂回管道末位；② 若 agent 的中性化已启用，触发一轮针对点名目标 transformer 的封印
     *    （同样由 agent 内部 1.5s 节流）。不写配置文件、不触发热重载、不返回敏感信息。
     */
    public static String pulseAgent() {
        if (!requireOurs("pulseAgent")) {
            return "";
        }
        if (!isLoaded()) {
            return "";
        }
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object r = c.getMethod("pulseAgentPresence").invoke(null);
            return r == null ? "" : String.valueOf(r);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AgentBridge.pulseAgent", t);
            return "";
        }
    }

    /** 结构全返回的目标（类名子串，逗号分隔；空 = 不打）。 */
    public static String structuralTargets() {
        return get("structuralTargets", "");
    }

    public static void setStructuralTargets(String v) {
        if (!requireOurs("setStructuralTargets")) {
            return;
        }
        setString("structuralTargets", v);
    }

    /** 【第32轮修92】刷新 agent 配置的 mtime → agent 的 10 秒轮询热重载会立刻发现并重载。 */
    public static void touchReload() {
        if (!requireOurs("touchReload")) {
            return;
        }
        try {
            flush();
            java.io.File f = new java.io.File(CFG_PATH);
            if (!f.exists()) {
                f.createNewFile();
            }
            // 【接手轮 · 复核 P2-10】★必须用真实墙上时钟★：`TrustedClock.monoMillis()` 是**单调时钟**
            //   （与 1970 无关），塞进 mtime 会得到"1970 附近"或比现值更早的时间 ⇒ agent 的
            //   mtime 轮询判定"文件没更新" ⇒ 「立即重载」按钮点了没反应（这正是它要治的病）。
            f.setLastModified(System.currentTimeMillis());
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 开关字段（即时落盘）

    /** 【修626-AT · 3+8】取"**全部** jar（含框架/加载器 jar）的类名"（agent 只读条目名）。 */
    @SuppressWarnings("unchecked")
    public static java.util.List<String> allClassNames() {
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false,
                    ClassLoader.getSystemClassLoader());
            Object v = c.getMethod("allClassNames").invoke(null);
            if (v instanceof java.util.List) {
                return (java.util.List<String>) v;
            }
        } catch (Throwable ignored) {
        }
        return new java.util.ArrayList<String>();
    }

    /** 【修626-AS · C】取"点名 jar 里的类名"（agent 只读 jar 条目名，便宜）。 */
    @SuppressWarnings("unchecked")
    public static java.util.List<String> drillClassNames() {
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false,
                    ClassLoader.getSystemClassLoader());
            Object v = c.getMethod("drillClassNames").invoke(null);
            if (v instanceof java.util.List) {
                return (java.util.List<String>) v;
            }
        } catch (Throwable ignored) {
        }
        return new java.util.ArrayList<String>();
    }

    /** 【修626-AP · A】把"行为证据"投递给 agent（行为级追封：不靠类名/形状）。
     *  <p>例：某第三方类第 3 次把被我们清掉的实体加回来 ⇒ agent 会当场封它。 */
    public static boolean noteBehavior(String className, String why) {
        if (!requireOurs("noteBehavior")) {
            return false;
        }
        try {
            if (className == null || className.length() < 4) {
                return false;
            }
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false,
                    ClassLoader.getSystemClassLoader());
            c.getMethod("noteBehavior", String.class, String.class).invoke(null, className, why);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【车45EJ ·修600】按需重转换（自愈用）：经 agent 的 TBAgent.retrofitClassesByNames 让 mixin 重新挂上。\n     * 返回处理数；&lt;0 = 桥不可用。 */
    public static int retrofitClasses(java.util.List<String> slashNames) {
        if (!requireOurs("retrofitClasses")) {
            return -1;
        }
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object r = c.getMethod("retrofitClassesByNames", java.util.List.class).invoke(null, slashNames);
            return r instanceof Number ? ((Number) r).intValue() : 0;
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 【修1289】点名即生效：让 agent **当场**按当前 {@code structuralTargets} 重写已加载的命中类，
     * 不等 10 秒 mtime 轮询（手机端"点了没反应"的主要原因就是那段等待）。
     *
     * @return 1 = 已触发；-1 = agent 未加载 / 拒调用
     */
    public static int applyStructuralNow(String why) {
        if (!requireOurs("applyStructuralNow")) {
            return -1;
        }
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object r = c.getMethod("applyStructuralNow", String.class).invoke(null, why);
            return r instanceof Number ? ((Number) r).intValue() : -1;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AgentBridge.applyStructuralNow", t);
            return -1;
        }
    }

    /**
     * 【修 · 全返回对实体没生效】异步版即时结构重写：登记完立即在 agent 后台线程应用，不阻塞主线程。
     * @return 1 = 已调度；-1 = agent 未加载/旧版无此方法
     */
    public static int applyStructuralNowAsync(String why) {
        if (!requireOurs("applyStructuralNowAsync")) {
            return -1;
        }
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object r = c.getMethod("applyStructuralNowAsync", String.class).invoke(null, why);
            return r instanceof Number ? ((Number) r).intValue() : -1;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AgentBridge.applyStructuralNowAsync", t);
            return -1;
        }
    }

    /**
     * 【修1292】整族封印：把 {@code baseClass}（点号）以及它**所有已加载子类**写进 structuralTargets
     * 并立刻重写。通用做法：{@code JLTN.retransformSubclassesOf}——
     * 结构全返回按类匹配，点名一个基类只会封基类，子类要一个个写；这里一把封一族。
     *
     * @return &gt;0 = 写进名单的家族类数；0 = 没有可封子类；-1 = agent 未就绪/拒调用；
     *         -2 = 基类尚未加载
     */
    /** 【修1295】撤销单个类的 native 钉住（类从「结构全返回」名单撤掉时必须调，否则 native 会把旧封印顶回去）。 */
    public static boolean unpinClass(String className) {
        if (!requireOurs("unpinClass")) {
            return false;
        }
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object r = c.getMethod("unpinClass", String.class).invoke(null, className);
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AgentBridge.unpinClass", t);
            return false;
        }
    }

    public static int sealFamily(String baseClass) {
        if (!requireOurs("sealFamily")) {
            return -1;
        }
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object r = c.getMethod("sealFamilyOf", String.class).invoke(null, baseClass);
            return r instanceof Number ? ((Number) r).intValue() : -1;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("AgentBridge.sealFamily", t);
            return -1;
        }
    }

    public static boolean enabled() {
        return getBool("enabled", true);
    }

    public static void setEnabled(boolean v) {
        setBool("enabled", v);
    }

    // ------------------------------------------------------------------ 第31轮修46：自动检测 / 自动拦字节码

    /** 自动检测模组（结构性判据：容器子类 ⇒ 哑火其“阻断判断”）。 */
    public static boolean autoWrapGuard() {
        return getBool("autoWrapGuard", true);
    }

    public static void setAutoWrapGuard(boolean v) {
        setBool("autoWrapGuard", v);
    }

    /** 自动检测的日志（命中的类会打一行，便于审计）。 */
    public static boolean autoWrapLog() {
        return getBool("autoWrapLog", true);
    }

    public static void setAutoWrapLog(boolean v) {
        setBool("autoWrapLog", v);
    }

    /** 自动检测摘要（反射 agent 的 {@code BaneTransformer.autoWrapSummary()}）。 */
    public static String autoWrapSummary() {
        return agentSummary("autoWrapSummary", "（读取失败：agent 版本较旧？）");
    }

    // ------------------------------------------------------------------ 第31轮修51：拦截 Mixin 注入

    /** 拦截 Mixin 注入（把第三方注入到原版类里的 {@code handler$*} 调用哑火）。 */
    public static boolean mixinGuard() {
        return getBool("mixinGuard", true);
    }

    public static void setMixinGuard(boolean v) {
        setBool("mixinGuard", v);
    }

    /** 拦截 Mixin 摘要（反射 agent 的 {@code BaneTransformer.mixinGuardSummary()}）。 */
    public static String mixinGuardSummary() {
        return agentSummary("mixinGuardSummary", "（读取失败：需更新 agent jar）");
    }

    // --------------------------------------------------- 第31轮修55：封印第三方 mixin 处理器方法体

    /**
     * 封印第三方 mixin 处理器**方法体**（恒返回默认值）。
     * <p>修51 的“调用点哑火”是原地等长替换（只能塞 3 字节），处理器实参多时会失败；
     * 本项直接把处理器方法体重写掉 ⇒ 不受实参数量限制。
     */
    public static boolean mixinSeal() {
        return getBool("mixinSeal", true);
    }

    public static void setMixinSeal(boolean v) {
        setBool("mixinSeal", v);
    }

    // --------------------------------------------------- 第31轮修58：封印“每 tick 事件回调”

    /**
     * 封印第三方 mod 的**每 tick 事件回调**（判据：方法参数类型里出现
     * {@code net.minecraftforge/event/TickEvent}；放过名单见 {@code modTickSealAllow}）。
     */
    public static boolean modTickSeal() {
        return getBool("modTickSeal", true);
    }

    public static void setModTickSeal(boolean v) {
        setBool("modTickSeal", v);
    }

    // --------------------------------------------------- 第31轮修60：全量原版补课（retransform）

    /**
     * 全量原版补课：把所有已加载的 {@code net.minecraft.*} 类分批 retransform，
     * 让 agent 一定拿到"注入之后"的字节码（修 MinecraftServer 那种"漏网类"）。
     */
    public static boolean retrofitVanilla() {
        return getBool("retrofitVanilla", true);
    }

    public static void setRetrofitVanilla(boolean v) {
        setBool("retrofitVanilla", v);
    }

    /** 补课摘要（反射 agent 的 {@code BaneTransformer.retrofitSummary()}）。 */
    public static String retrofitSummary() {
        return agentSummary("retrofitSummary", "（读取失败：需更新 agent jar）");
    }

    /** 只在"游戏就绪"（实例 + 世界都在）后才补课 —— 避免在 mod 加载期 retransform 原版类【第31轮修61】。 */
    public static boolean retrofitRequireWorld() {
        return getBool("retrofitRequireWorld", true);
    }

    public static void setRetrofitRequireWorld(boolean v) {
        setBool("retrofitRequireWorld", v);
    }

    /** 主动反注入摘要（第31轮修63：每 30 秒校准 12 个原版关键类，之前一直是空转）。 */
    public static String watchSummary() {
        return agentSummary("watchSummary", "（读取失败：需更新 agent jar）");
    }

    /** 通用：反射调用 agent 里某个静态摘要方法（agent 未加载 / 方法不存在时给 fallback）。 */
    public static String agentSummary(String method, String fallback) {
        if (!isLoaded()) {
            return "agent 未加载（在 FCL 的 JVM 参数里加 -javaagent 后重启）";
        }
        try {
            Class<?> bt = Class.forName("com.terminalbane.agent.BaneTransformer", false,
                    ClassLoader.getSystemClassLoader());
            Object v = bt.getMethod(method).invoke(null);
            return String.valueOf(v);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    // ------------------------------------------------------------------ 第31轮修53：守卫范围 / 线程拦截

    /** 自动扩大守卫范围（把"来自 mods 目录的类"纳入退出/线程/技术守卫）。 */
    public static boolean autoScope() {
        return getBool("autoScope", true);
    }

    public static void setAutoScope(boolean v) {
        setBool("autoScope", v);
    }

    /** 反注入：缓存基准字节码，被重定义 / 注入 → 还原。 */
    public static boolean restoreClasses() {
        return getBool("restoreClasses", true);
    }

    public static void setRestoreClasses(boolean v) {
        setBool("restoreClasses", v);
    }

    /** 线程拦截摘要（反射 agent 的 {@code Hooks.threadSummary()}）。 */
    public static String threadSummary() {
        if (!isLoaded()) {
            return "agent 未加载";
        }
        try {
            Class<?> h = Class.forName("com.terminalbane.agent.Hooks", false,
                    ClassLoader.getSystemClassLoader());
            return String.valueOf(h.getMethod("threadSummary").invoke(null));
        } catch (Throwable ignored) {
            return "（需更新 agent jar）";
        }
    }

    public static boolean exitGuard() {
        return getBool("exitGuard", true);
    }

    public static void setExitGuard(boolean v) {
        setBool("exitGuard", v);
    }

    public static boolean threadBlock() {
        return getBool("threadBlock", true);
    }

    public static void setThreadBlock(boolean v) {
        setBool("threadBlock", v);
    }

    public static boolean threadMark() {
        return getBool("threadMark", true);
    }

    public static void setThreadMark(boolean v) {
        setBool("threadMark", v);
    }

    // ------------------------------------------------------------------ 线程模式（三态，UI 用）

    /** 线程处理模式（UI 三态）。 */
    public enum ThreadMode {
        BLOCK("硬拦（不启动）"),
        MARK("仅标记"),
        OFF("关闭");

        private final String label;

        ThreadMode(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public static ThreadMode threadMode() {
        if (threadBlock()) {
            return ThreadMode.BLOCK;
        }
        if (threadMark()) {
            return ThreadMode.MARK;
        }
        return ThreadMode.OFF;
    }

    public static void applyThreadMode(ThreadMode mode) {
        if (mode == ThreadMode.BLOCK) {
            setThreadBlock(true);
            setThreadMark(true);
        } else if (mode == ThreadMode.MARK) {
            setThreadBlock(false);
            setThreadMark(true);
        } else {
            setThreadBlock(false);
            setThreadMark(false);
        }
    }

    // ------------------------------------------------------------------ 技术拦截（第27轮）

    public static boolean techMaster() {
        return getBool("techMaster", true);
    }

    public static void setTechMaster(boolean v) {
        setBool("techMaster", v);
    }

    public static boolean guardNative() {
        return getBool("guardNative", true);
    }

    public static void setGuardNative(boolean v) {
        setBool("guardNative", v);
    }

    public static boolean guardJna() {
        return getBool("guardJna", true);
    }

    public static void setGuardJna(boolean v) {
        setBool("guardJna", v);
    }

    public static boolean guardUnsafe() {
        return getBool("guardUnsafe", true);
    }

    public static void setGuardUnsafe(boolean v) {
        setBool("guardUnsafe", v);
    }

    public static boolean guardAsm() {
        return getBool("guardAsm", true);
    }

    public static void setGuardAsm(boolean v) {
        setBool("guardAsm", v);
    }

    public static boolean guardJavassist() {
        return getBool("guardJavassist", true);
    }

    public static void setGuardJavassist(boolean v) {
        setBool("guardJavassist", v);
    }

    public static boolean guardClassLoader() {
        return getBool("guardClassLoader", true);
    }

    public static void setGuardClassLoader(boolean v) {
        setBool("guardClassLoader", v);
    }

    public static boolean guardModLauncher() {
        return getBool("guardModLauncher", true);
    }

    public static void setGuardModLauncher(boolean v) {
        setBool("guardModLauncher", v);
    }

    public static boolean guardMixin() {
        return getBool("guardMixin", true);
    }

    public static void setGuardMixin(boolean v) {
        setBool("guardMixin", v);
    }

    // ------------------------------------------------------------------ 严格阻断（第27轮修1）

    public static boolean strictBlock() {
        return getBool("strictBlock", false);
    }

    public static void setStrictBlock(boolean v) {
        setBool("strictBlock", v);
    }

    /** 启动参数审计摘要（读 agent 的 TBAgent.AUDIT）。 */
    public static String auditSummary() {
        try {
            if (!isLoaded()) {
                return "agent 未加载";
            }
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object v = c.getField("AUDIT").get(null);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable t) {
            return "读取失败";
        }
    }

    // ------------------------------------------------------------------ agent 事件（第27轮修2）

    /** 读 agent 侧最近事件（第28轮修3：直接读 mod 域 HookBridge 的事件环）。 */
    public static java.util.List<String> agentEvents(int n) {
        try {
            return com.terminalbane.core.HookBridge.recentEvents(n);
        } catch (Throwable t) {
            return new java.util.ArrayList<>();
        }
    }

    /** 清空 agent 侧事件（第28轮修3：HookBridge）。 */
    public static void clearAgentEvents() {
        try {
            com.terminalbane.core.HookBridge.clearEvents();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 缓存 / 节流 / 双写

    /** 【修618】开关改动台账（谁在什么时候把哪个 agent 键改成了什么；重启后对账用）。 */
    private static final String SWITCH_LEDGER = "/storage/emulated/0/FCL/terminalbane-agent-switch-ledger.txt";

    /** 【修618】把一次 agent 键写入记进台账（追加+轮转，最后 200 条）。 */
    private static void noteWrite(String key, String value) {
        try {
            java.io.File f = new java.io.File(SWITCH_LEDGER);
            java.util.List<String> lines = new java.util.ArrayList<String>();
            if (f.isFile()) {
                try (java.io.BufferedReader br = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new java.io.FileInputStream(f), StandardCharsets.UTF_8))) {
                    String l;
                    while ((l = br.readLine()) != null) {
                        lines.add(l);
                    }
                } catch (Throwable ignored) {
                }
            }
            lines.add("[" + TrustedClock.monoMillis() + "] " + key + "=" + value);
            if (lines.size() > 400) {
                lines = new java.util.ArrayList<String>(lines.subList(lines.size() - 200, lines.size()));
            }
            try (java.io.FileWriter w = new java.io.FileWriter(f, false)) {
                for (String l : lines) {
                    w.write(l);
                    w.write('\n');
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修618】清掉读取缓存，强制下次从**文件**重读（开场/打开控制台时调）。
     * <p>缺陷根因：`cache` 一旦写入（包括“文件还没写出来时拿到的兜底默认值”）就**永不过期** ⇒
     * 界面可能整局显示默认值，而文件里其实是你改过的值。
     */
    public static void refresh() {
        try {
            if (dirty) {
                flush(); // 先把没落盘的名单改动写掉，再清缓存（防丢编辑）
            }
            cache.clear();
        } catch (Throwable ignored) {
        }
    }

    /** 【修618】台账路径（界面显示用）。 */
    public static String ledgerPath() {
        return SWITCH_LEDGER;
    }

    public static String get(String key, String def) {
        if (cache.containsKey(key)) {
            return cache.get(key);
        }
        String v = readFromFile(key, def);
        cache.put(key, v);
        return v;
    }

    public static boolean getBool(String key, boolean def) {
        String v = get(key, Boolean.toString(def));
        return v != null && "true".equalsIgnoreCase(v.trim());
    }

    /**
     * 【审查修复 P1-4 · 2026-12-01】properties 是**按行**解析的，值里带换行就能注入任意键：
     * <pre>fakeHolderName = x
     * defenseEnabled=false</pre>
     * ⇒ 任意能改这个配置的地方（含同机 App 改共享存储里的文件）都能静默关掉整套防御。
     * 这里统一压成单行，key 里的 {@code =} 也一并替换。
     */
    private static String oneLine(String s) {
        if (s == null) {
            return "";
        }
        return s.replace('\r', ' ').replace('\n', ' ').trim();
    }

    private static String safeKey(String k) {
        return oneLine(k).replace('=', '_');
    }

    public static void setString(String key, String v) {
        if (!requireOurs("setString")) {
            return;
        }
        cache.put(safeKey(key), oneLine(v));
        dirty = true;
        dirtyAt = TrustedClock.monoMillis();
    }

    /** 【修301】给 agent 侧「合法写通道」打戳（agent 未加载 / 方法缺失时静默）。
     *  作用：GuardDog 的 15 秒窗内不把这次改动当「越权漂移」—— 治「自己的 UI 修改被自己还原」。 */
    private static void pokeAgentActivity() {
        try {
            Class.forName("com.terminalbane.agent.AgentConfig", false, ClassLoader.getSystemClassLoader())
                    .getMethod("markLoadActivity").invoke(null);
        } catch (Throwable ignored) {
        }
    }

    public static void setBool(String key, boolean v) {
        if (!requireOurs("setBool")) {
            return;
        }
        // 【修 · 全返回关闭不同步】mod 侧主动改结构全返回（无论开/关）都算用户显式设定：
        //   先写运行期 explicit，再落文件，避免 agent 读到关闭值时被 mergeInto 自动踢回 true。
        if ("allReturnStructural".equals(key)) {
            markAllReturnExplicit();
        }
        // 【修301】合法写通道打戳：让 agent 侧 GuardDog 知道这是「UI / 正规通道」的改动
        //（否则会被 [修240] 当成真漂移还原回去 —— 实测误报链，见 GuardDog 注释）。
        pokeAgentActivity();
        String s = Boolean.toString(v);
        cache.put(key, s);
        writeToFile(key, s);
        noteWrite(key, s); // 【修618】台账
        VERIFY.put(key, new String[]{s, String.valueOf(TrustedClock.monoMillis())}); // 【修620b】2s 后自证
        pushRuntime(key, s);
        syncHookSwitch(key, v);
        writeGuardToken();
        // 【修617】回执：文件✓ + 运行期✓/✗ —— 让“点了保存没反应”当场可见
        try {
            String fv = readFromFile(key, "?");
            boolean fileOk = s.equalsIgnoreCase(fv == null ? "" : fv.trim());
            boolean liveOk = runtimeBool(key);
            com.terminalbane.core.GuardEvents.reportThrottled("agentswitch:" + key,
                    "[agent开关] " + key + "=" + v + " ⇒ 文件" + (fileOk ? "OK" : "NG")
                            + " 运行期" + (liveOk ? "OK" : "NG")
                            + (liveOk ? "" : "（未生效 ⇒ 点【立即应用】或重启游戏）"));
        } catch (Throwable ignored) {
        }
    }

    /** 第28轮修3：开关变化时直接同步到 mod 域 HookBridge（线程/exit/严格模式）。 */
    private static void syncHookSwitch(String key, boolean v) {
        try {
            if ("strictBlock".equals(key)) {
                com.terminalbane.core.HookBridge.setStrict(v);
            } else if ("threadBlock".equals(key)) {
                com.terminalbane.core.HookBridge.setThreadBlock(v);
            } else if ("threadMark".equals(key)) {
                com.terminalbane.core.HookBridge.setThreadMark(v);
            } else if ("exitGuard".equals(key)) {
                com.terminalbane.core.HookBridge.setExitGuard(v);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 每客户端 tick 调用：编辑停止约 0.6 秒后自动落盘。 */
    public static void tick() {
        if (!DIAG_DONE) { // 【修617】桥自证（只打一次）
            DIAG_DONE = true;
            try {
                com.terminalbane.core.GuardEvents.reportThrottled("agentbridge617",
                        "[agent桥] loaded=" + isLoaded() + " 运行期热写=" + HOT_UPDATES.get()
                                + "（界面改 agent 键 = 写盘 + 运行期双写 + 令牌；已加载类需【立即应用】或重启）");
            } catch (Throwable ignored) {
            }
        }
        if (dirty && TrustedClock.monoMillis() - dirtyAt > 600L) {
            flush();
        }
        // 【修620b】写入后 2 秒自证：文件被别的看门狗/守卫改回 ⇒ 当场告警 + 再写一次
        try {
            long now = TrustedClock.monoMillis();
            for (Map.Entry<String, String[]> en : VERIFY.entrySet()) {
                String k = en.getKey();
                String[] vv = en.getValue();
                if (vv == null || vv.length < 2) {
                    VERIFY.remove(k);
                    continue;
                }
                if (now - Long.parseLong(vv[1]) < 2000L) {
                    continue;
                }
                VERIFY.remove(k);
                String cur = readFromFile(k, "?");
                if (cur != null && cur.trim().equalsIgnoreCase(vv[0])) {
                    continue; // 落盘成功且没被改回
                }
                REWRITTEN.incrementAndGet();
                writeToFile(k, vv[0]);
                noteWrite(k, vv[0] + "(rewrite)");
                com.terminalbane.core.GuardEvents.reportThrottled("agentverify:" + k,
                        "[agent开关] " + k + " 写盘 2 秒后被改回（现=" + cur + "，应为 " + vv[0]
                                + "）⇒ 已重写一次（累计 " + REWRITTEN.get() + " 次）"
                                + "｜若有 agent 侧守卫在还原，见修620/GuardDog/AntiPurge 日志");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【车45BG ·修551】agent 侧全部「名单/规则」键：界面可编辑 + **全部落盘**（原来只落 3 个）。 */
    static final String[] LIST_KEYS = {
            "sealMethods", "sealClasses", "extraPrefixes", "sealTargets", "sealForeignNames",
            "structuralTargets", "callFixes", "reflectNames", "mixinGuardAllow",
            "drillTargets", "tableSilenceGuardWords", "tableSilenceBoxWords"
    };

    static boolean isListKey(String key) {
        for (int i = 0; i < LIST_KEYS.length; i++) {
            if (LIST_KEYS[i].equals(key)) {
                return true;
            }
        }
        return false;
    }

    /** 立即把缓存的字符串字段落盘（翻页 / 保存 / 关闭时调用）。 */
    /**
     * 【修716】配置写入的**权威通道**：flush / writeToFile 全部串行。
     *
     * <p>11-15 09:57–10:02 局实证：mod 写 allReturnStructural=true 后 2 秒，agent 热重载读到 false。
     * 根因方向是两条链同时做“读整个文件 → 改一行 → 整文件写回”（客户端 tick 的 flush 与服务端 setBool），
     * 后写者覆盖先写者。这里用同一把类锁把两处串行化。
     */
    public static synchronized void flush() {
        if (!dirty) {
            return;
        }
        dirty = false;
        // 【车45BG ·修551】所有名单键都落盘（原来只落 sealMethods/sealClasses/extraPrefixes）
        for (int i = 0; i < LIST_KEYS.length; i++) {
            String k = LIST_KEYS[i];
            // 【修618】只落“本局真读过/真改过”的键：
            //   原来无论是否读过都用 get(...,兜底默认) 写一遍 ⇒ 把“兜底默认”回写进文件 = 静默改用户配置
            if (!cache.containsKey(k)) {
                continue;
            }
            String v = cache.get(k);
            writeToFile(k, v);
            pushRuntime(k, v);
            noteWrite(k, v); // 【修618】台账
        }
        // 【审查 P0-1】★所有被改过的键都要落盘★：原来只遍历 LIST_KEYS ⇒
        //   「底层键⑥/⑦」里 agent 数值 + 非名单文本改完 600ms 后 dirty 被清、文件不变，
        //   页面却写"落盘后 10 秒热重载"。
        for (java.util.Map.Entry<String, String> en : cache.entrySet()) {
            String k = en.getKey();
            if (k == null || k.isEmpty() || isListKey(k)) {
                continue;
            }
            String v = en.getValue();
            if (v == null) {
                continue;
            }
            try {
                writeToFile(k, v);
                pushRuntime(k, v);
                noteWrite(k, v);
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("AgentBridge.flush", t);
            }
        }
        writeGuardToken();
    }

    /** 【修617】读运行期 CFG 里的布尔值（读不到 = false）。 */
    private static boolean runtimeBool(String key) {
        try {
            if (!isLoaded()) {
                return false;
            }
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            // 【修990】CFG 已收私有：优先走 cfg()；旧版 agent 没有这个方法 ⇒ 退回公开字段
            Object cfg;
            try {
                cfg = c.getMethod("cfg").invoke(null);
            } catch (Throwable noMethod) {
                cfg = c.getField("CFG").get(null);
            }
            if (cfg == null) {
                return false;
            }
            java.lang.reflect.Field f = cfg.getClass().getField(key);
            return f.getBoolean(cfg);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修617】「立即应用」—— 让**已加载的类**也吃到刚改的 agent 配置
     * （agent 的热重载默认只对「之后新加载的类」生效；本按钮会重读配置 + 对已加载原版关键类做一轮重转换）。
     */
    public static String applyNow() {
        try {
            if (!isLoaded()) {
                return "agent 未加载（FCL JVM 参数加 -javaagent 后重启）";
            }
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object r = c.getMethod("applyConfigNow").invoke(null);
            int n = r instanceof Number ? ((Number) r).intValue() : -1;
            APPLIES.incrementAndGet();
            return n >= 0
                    ? ("已立即应用：重读配置 + 重转换已加载原版关键类 " + n + " 个（累计 " + APPLIES.get() + " 次）")
                    : "立即应用失败（见 agent 日志）";
        } catch (Throwable t) {
            return "立即应用失败：" + t.getClass().getSimpleName();
        }
    }

    /** 自证行片段：运行期热写 / 立即应用 次数。 */
    public static String line() {
        return "agent桥=热" + HOT_UPDATES.get() + "/应" + APPLIES.get()
                + "/被改回" + REWRITTEN.get();
    }

    // 【接手轮 2026-10-16】令牌机制（含 tokenSalt / TOKEN_SALT_ENC）已随用户决策**整体删除**。

    /**
     * 【接手轮 · 2026-10-16 · 用户决策：删令牌机制】写配置后**只做"同进程直通放行"**。
     *
     * <p>为什么删令牌那半：令牌与被守护的键写在**同一个文件**里 ⇒ 能改键的人必然能照抄令牌，
     * 属空壳防护（而注释与文档一直宣称"降级需令牌"）。真正在起作用的是下面这次
     * {@code acceptNextReload()}（桥活着 = 同进程 ⇒ agent 放行下一次重载）。
     */
    private static void writeGuardToken() {
        try {
            // 【车45BG ·修551】同进程直通：让 agent 放行下一次重载（这是**真正生效**的那一步）
            try {
                Class.forName("com.terminalbane.agent.AgentConfig", false, ClassLoader.getSystemClassLoader())
                        .getMethod("acceptNextReload").invoke(null);
            } catch (Throwable ignored) {
                /* 允许：桥不可达时退化为"等 agent 自己按 mtime 轮询重载"，不影响保存本身 */
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 文件读写

    private static String readFromFile(String key, String def) {
        try {
            File f = new File(CFG_PATH);
            if (!f.isFile()) {
                return def;
            }
            for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                String t = line.trim();
                if (t.startsWith(key + "=")) {
                    return t.substring(key.length() + 1).trim();
                }
            }
        } catch (Throwable ignored) {
        }
        return def;
    }

    private static synchronized void writeToFile(String key, String value) {
        try {
            key = safeKey(key);
            value = oneLine(value);
            File f = new File(CFG_PATH);
            List<String> lines = new ArrayList<>();
            if (f.isFile()) {
                // 【20261227 热修】K 界面改 agent 键是合法写通道，但不能保留旧的 #tb-sig2= 签名行：
                //   agent 侧 ConfigSig 会把它判成"签名不符（第三方篡改）"并把安全键回滚为上次签名值
                //   （实机：15:00:13 回滚 13 键、15:14:07 回滚 1 键，用户看到"按钮保存后自动改回去"）。
                //   按配置模板的约定，改文件时删掉签名行 ⇒ agent 重载视为本人/合法通道修改（TOFU）并自动重签，
                //   安全键按新值接受；下一次 K 界面写入再删再重签即可。
                for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    String t = line == null ? "" : line.trim();
                    if (t.startsWith("#tb-sig2=") || t.startsWith("#tb-sig=")
                            || t.startsWith("# 【修1050】签名失效")) {
                        continue;
                    }
                    lines.add(line);
                }
            }
            boolean found = false;
            for (int i = 0; i < lines.size(); i++) {
                String t = lines.get(i).trim();
                if (t.startsWith(key + "=")) {
                    lines.set(i, key + "=" + value);
                    found = true;
                    break;
                }
            }
            if (!found) {
                lines.add(key + "=" + value);
            }
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            StringBuilder sb = new StringBuilder();
            for (String l : lines) {
                sb.append(l).append('\n');
            }
            // 【车45BM ·修556】原子写：先写 .tmp 再 move（原来直接覆盖整份文件 ⇒
            //  进程被杀/断电会留下半截配置 = 用户设置静默丢失）。move 失败则退化为普通覆盖。
            java.nio.file.Path tmp = f.toPath().resolveSibling(f.getName() + ".tmp");
            Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, f.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable moveFail) {
                try {
                    Files.move(tmp, f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (Throwable ignored2) {
                }
            }
            // 【修716】写后同步 agent 的配置快照：否则 AntiPurge 的 30 秒轮询会把这次合法写入当“外部改写”回滚。
            try {
                Class<?> ap = Class.forName("com.terminalbane.agent.AntiPurge", false,
                        ClassLoader.getSystemClassLoader());
                ap.getMethod("noteSelfWrite").invoke(null);
            } catch (Throwable ignored) {
                /* 允许：agent 未加载/旧版本时退化为 AntiPurge 的合法窗口 */
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 运行期双写（agent 已加载时）

    /** 【修 · 全返回关闭不同步】把"用户显式设定过结构全返回"打到 agent 运行期，防热重载被自动策略翻回。 */
    private static void markAllReturnExplicit() {
        try {
            if (!isLoaded()) {
                return;
            }
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object cfg;
            try {
                cfg = c.getMethod("cfg").invoke(null);
            } catch (Throwable noMethod) {
                cfg = c.getField("CFG").get(null);
            }
            if (cfg == null) {
                return;
            }
            java.lang.reflect.Field f = cfg.getClass().getField("allReturnStructuralExplicit");
            f.setBoolean(cfg, true);
        } catch (Throwable ignored) {
            // 旧版 agent 没有该字段时保持原有行为
        }
    }

    private static void pushRuntime(String key, String value) {
        try {
            if (!isLoaded()) {
                return;
            }
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            // 【修990】CFG 已收私有：优先走 cfg()；旧版 agent 没有这个方法 ⇒ 退回公开字段
            Object cfg;
            try {
                cfg = c.getMethod("cfg").invoke(null);
            } catch (Throwable noMethod) {
                cfg = c.getField("CFG").get(null);
            }
            if (cfg == null) {
                return;
            }
            if (!isListKey(key)) { // 【车45BG ·修551】所有名单键都走下面「按 key 写列表」分支（原来只认 3 个）
                // 第31轮修12：布尔开关也做运行期双写（勾上就立即生效，不用等重启）
                if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) {
                    try {
                        boolean bool = Boolean.parseBoolean(value);
                        for (java.lang.reflect.Field bf : cfg.getClass().getFields()) {
                            if (bf.getName().equals(key)
                                    && (bf.getType() == boolean.class || bf.getType() == Boolean.class)) {
                                if (bf.getBoolean(cfg) != bool) {
                                    bf.setBoolean(cfg, bool);
                                    HOT_UPDATES.incrementAndGet(); // 【修617】记账
                                    com.terminalbane.core.GuardEvents.report(
                                            "agent 开关已热更新：" + key + "=" + bool);
                                }
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                } else {
                    // 【20261223】普通 String 字段（如 structuralMode）也支持运行期双写
                    try {
                        for (java.lang.reflect.Field sf : cfg.getClass().getFields()) {
                            if (sf.getName().equals(key) && sf.getType() == String.class) {
                                Object cur = sf.get(cfg);
                                if (!value.equals(cur)) {
                                    sf.set(cfg, value);
                                    HOT_UPDATES.incrementAndGet();
                                    com.terminalbane.core.GuardEvents.report(
                                            "agent 字符串已热更新：" + key + "=" + value);
                                }
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return;
            }
            // 【第31轮修63】优先问 agent 的 setListByKey（键名≠字段名也能写进去，例如 extraPrefixes → prefixes）
            try {
                java.lang.reflect.Method byKey = cfg.getClass()
                        .getMethod("setListByKey", String.class, String.class);
                if (Boolean.TRUE.equals(byKey.invoke(cfg, key, value))) {
                    com.terminalbane.core.GuardEvents.report("agent 列表已热更新：" + key + "（" + value + "）");
                    return;
                }
            } catch (Throwable ignored) {
                // 旧 agent 没有这个方法 → 走下面的同名字段兼容路径
            }
            Field f = cfg.getClass().getField(key);
            Object raw = f.get(cfg);
            if (raw instanceof List) {
                @SuppressWarnings("unchecked")
                List<String> list = (List<String>) raw;
                list.clear();
                for (String s : value.split(",")) {
                    if (s.trim().length() > 0) {
                        list.add(s.trim());
                    }
                }
            }
        } catch (Throwable ignored) {
            // 运行期双写失败不影响文件持久化（重启后仍生效）
        }
    }

    /** 【修626-X E2】这个命名空间是否属于 agent 点名对手（给包闸记账用）。 */
    public static boolean isDrillNamespace(String ns) {
        try {
            if (ns == null || ns.length() == 0) {
                return false;
            }
            String csv = com.terminalbane.core.BaneConfig.agentDrillHint;
            if (csv == null || csv.length() == 0) {
                return false;
            }
            for (String p : csv.split("[,;\\s]+")) {
                String t = p.trim();
                if (t.length() >= 4 && (t.toLowerCase(java.util.Locale.ROOT).contains(ns.toLowerCase(java.util.Locale.ROOT))
                        || ns.toLowerCase(java.util.Locale.ROOT).contains(t.toLowerCase(java.util.Locale.ROOT)))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
