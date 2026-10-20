package com.terminalbane.client;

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
            "isName,isDeath,isDead,isLifeLocked,isEntityFalling,haveDiexv,killEntity,killPlayer";

    private static final Map<String, String> cache = new HashMap<>();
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
    private static boolean dirty = false;
    private static long dirtyAt = 0L;
    private static Boolean loaded = null;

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
        setString("sealMethods", v);
    }

    public static String sealClasses() {
        return get("sealClasses", "");
    }

    public static void setSealClasses(String v) {
        setString("sealClasses", v);
    }

    public static String extraPrefixes() {
        return get("extraPrefixes", "");
    }

    public static void setExtraPrefixes(String v) {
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

    /** 结构全返回的目标（类名子串，逗号分隔；空 = 不打）。 */
    public static String structuralTargets() {
        return get("structuralTargets", "");
    }

    public static void setStructuralTargets(String v) {
        setString("structuralTargets", v);
    }

    /** 【第32轮修92】刷新 agent 配置的 mtime → agent 的 10 秒轮询热重载会立刻发现并重载。 */
    public static void touchReload() {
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
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object r = c.getMethod("retrofitClassesByNames", java.util.List.class).invoke(null, slashNames);
            return r instanceof Number ? ((Number) r).intValue() : 0;
        } catch (Throwable t) {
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

    public static void setString(String key, String v) {
        cache.put(key, v == null ? "" : v);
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
    public static void flush() {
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
            Object cfg = c.getField("CFG").get(null);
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

    private static void writeToFile(String key, String value) {
        try {
            File f = new File(CFG_PATH);
            List<String> lines = new ArrayList<>();
            if (f.isFile()) {
                lines.addAll(Files.readAllLines(f.toPath(), StandardCharsets.UTF_8));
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
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 运行期双写（agent 已加载时）

    private static void pushRuntime(String key, String value) {
        try {
            if (!isLoaded()) {
                return;
            }
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            Object cfg = c.getField("CFG").get(null);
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
