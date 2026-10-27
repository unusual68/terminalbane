package com.terminalbane.core;

import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 被注入到对手类字节码里的运行时钩子（第28轮修3：**mod 域版**）。
 * <p>
 * 【为什么放 mod jar 里】对手类由 ModLauncher 的 TransformingClassLoader 加载，
 * 它只能从"union filesystem（各 mod jar + 游戏 jar）"里找类 —— 而本类就在 terminalbane 的
 * mod jar 里，**与对手类同域**，天然可解析。不再需要（也不要用）任何 bootstrap 注入。
 * <p>
 * 【保持自包含】本类会在"对手类初始化/执行期"被加载引用 —— 只允许依赖 {@code java.*}：
 * 日志直接写文件、事件环自带、开关用静态字段（由 mod 侧显式设置）。
 */
public final class HookBridge {

    // [626-CQ] Shared thread-safe formatters. These paths used to build a fresh
    // SimpleDateFormat on every call (hot for hook logging), which allocates and is
    // not thread safe. DateTimeFormatter is immutable and reusable.
    private static final java.time.format.DateTimeFormatter TS_FMT =
            java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final java.time.format.DateTimeFormatter HOOK_TS_FMT =
            java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss");

    // ---- 由 mod 设置的开关（默认保守，与配置文件默认一致） ----

    private static volatile boolean exitGuard = true;
    private static volatile boolean threadBlock = true;
    private static volatile boolean threadMark = true;
    private static volatile boolean strict = false;

    // ==================================================================================
    // 【CR88h · H4】测试态判定 + 日志路径解析
    // ----------------------------------------------------------------------------------
    // 事故：容器把 /storage/emulated/0 以 rw 挂进来，而本类默认日志就是设备取证文件。
    // 单测（TestFieldReadGuard / TestFieldWriteGuard）跑在容器 JVM 里，走的正是本类
    // fwRealGet/fwRealSet ⇒ 测试行**直接写进手机上的实机取证**，且类名与真对手一模一样，
    // 事后无法区分。agent 侧早有 TestMode.redirect，本类（mod 侧）一直没有 —— 这次补上。
    // 判据与 agent 侧 TestMode 一致：-Dtb.test=1/true/yes 或环境变量 TB_TEST 非空非 0。
    // ==================================================================================
    private static final boolean TEST_MODE = detectTestMode();
    /** 日志路径：-Dtb.logFile 优先；测试态下降落到 /tmp/tb-test（保留原目录结构）。 */
    private static volatile String logFile = resolveLogFile(
            System.getProperty("tb.logFile", "/storage/emulated/0/FCL/terminalbane-agent.log"));

    private static boolean detectTestMode() {
        try {
            String p = System.getProperty("tb.test", "");
            if ("1".equals(p) || "true".equalsIgnoreCase(p) || "yes".equalsIgnoreCase(p)) {
                return true;
            }
        } catch (Throwable ignored) {
            /* 允许：属性读不到 ⇒ 按非测试态（宁可不改道，也不改变实机行为） */
        }
        try {
            String e = System.getenv("TB_TEST");
            return e != null && e.length() > 0 && !"0".equals(e) && !"false".equalsIgnoreCase(e);
        } catch (Throwable ignored) {
            /* 允许：受限环境 getenv 可能抛 ⇒ 同上 */
        }
        return false;
    }

    private static String resolveLogFile(String path) {
        if (path == null || path.length() == 0) {
            path = "/storage/emulated/0/FCL/terminalbane-agent.log";
        }
        if (TEST_MODE && path.startsWith("/storage/emulated/0/")) {
            return "/tmp/tb-test/" + path.substring("/storage/emulated/0/".length());
        }
        return path;
    }

    private static final int EVENT_MAX = 64;
    private static final ConcurrentLinkedDeque<String> EVENTS = new ConcurrentLinkedDeque<>();

    /** 高频事件节流：同一调用者 10 秒窗口内只放行一条（第28轮修6；对手定时重试不刷屏）。 */
    private static final ConcurrentHashMap<String, long[]> THROTTLE =
            new ConcurrentHashMap<String, long[]>();

    private HookBridge() {
    }

    // ==================================================================================
    // 【第32轮修219】原生层拦截：**可写位置的 .so 不许进进程**
    // ----------------------------------------------------------------------------------
    // agent 侧把「第三方类里的 System.load(绝对路径)」重定向到这里（调用点替换）。
    // 判据是**结构性**的：路径落在可写目录（/sdcard、/storage、/mnt、/data/local/tmp、
    // /tmp、/var/tmp）且不是宿主应用私有目录（FCL / Operit / app_runtime）⇒ 拒绝加载。
    // 本类必须自包含（只依赖 java.*），所以判据直接写在这里。
    // ==================================================================================
    private static volatile boolean nativeDeny = true;
    private static volatile int nativeBlocked = 0;
    private static final String[] TB_WRITABLE = {
            "/sdcard/", "/storage/", "/mnt/", "/data/local/tmp", "/tmp/", "/var/tmp/"
    };
    /** 【第32轮修222】宿主白名单改成**真前缀**（原来用 contains ⇒ "/sdcard/<白名单子串>/x.so" 能绕过拦截）。 */
    private static final String[] TB_HOST_OK = {
            "/data/user/0/com.tungsten.fcl", "/data/data/com.tungsten.fcl",
            "/data/user_de/0/com.tungsten.fcl",
            "/data/user/0/com.ai.assistance.operit", "/data/data/com.ai.assistance.operit",
            "/data/user_de/0/com.ai.assistance.operit"
    };

    /** 原生层拦截开关（mod 侧按配置推送）。 */
    public static void setNativeDeny(boolean v) {
        nativeDeny = v;
    }

    /** 已拦截次数。 */
    public static int nativeBlockedCount() {
        return nativeBlocked;
    }

    /**
     * 【第32轮修219】第三方 {@code System.load(String)} 的落点：按路径判据决定放行或拒绝。
     * 拒绝时只记事件（不抛异常）—— 对手拿不到我们的异常，也拿不到它的 .so。
     */
    public static void tbLoad(String path) {
        try {
            if (path == null || path.isEmpty()) {
                return;
            }
            if (nativeDeny && isWritableLibPath(path)) {
                nativeBlocked++;
                event("[原生层拦截] 已拒绝 System.load(" + path + ")（可写目录，第 " + nativeBlocked + " 次）");
                return;
            }
            System.load(path);
        } catch (Throwable ignored) {
        }
    }

    /** 【第32轮修253】拔线拦截计数（第三方摘我方监听器被拦次数）。 */
    private static volatile int unregBlocked = 0;

    public static int unregisterBlockedCount() {
        return unregBlocked;
    }

    /**
     * 【第32轮修253】被改指的 {@code IEventBus.unregister(Object)} / {@code EventBus.unregister(Object)}
     * 调用点统一入口（改指约定与 tbDefineClass 同款：原 receiver 按类型接首参）。
     * <p>实战：混沌凋灵的 ChaosEventBus 每 5 秒摘我方监听器 ⇒ 免死/免伤/防清包全哑火（修252 三案一因）。
     * 这里**只拦「摘我方」**（打人不打链）：第三方摘别人的监听器 = 正常玩法，原样放行；
     * 摘 {@code com.terminalbane.*} ⇒ 拦截 + 记事件（我方自己的 resurrect 净名单走自家字节码，不受影响）。
     * <p>放行路径用反射调真方法（钩子在我方类=不受改写=零递归）。
     */
    // ===== 【修314-B】调用点替换试点：把「被拔掉的 mixin 闸门」上移到调用点（桥内做条件判断）=====
    /** 【修317】桥拦截计数：**插入链**（修314-B/315）与**移除链**（修316/317）分开记账（可视面用）。 */
    private static long bridgeInsert = 0L;
    private static long bridgeRemove = 0L;

    /** 【修317】插入链拦截次数（实体入世界链）。 */
    public static long bridgeInsertCount() {
        return bridgeInsert;
    }

    /** 【修317】移除链拦截次数（存在抹除 / 移除正门 / 实体表 / 实体回调）。 */
    public static long bridgeRemoveCount() {
        return bridgeRemove;
    }

    /** 【修317】桥拦截总数（插入链 + 移除链）。 */
    public static long bridgeBlockedCount() {
        return bridgeInsert + bridgeRemove;
    }

    /** 【修314-B】问 mod 专属判定类「这个对象要不要拒收」。
     *  <p>⚠️本文件是 **agent/mod 共用源码**（agent 用 --release 8 单独编译）⇒ **不得引用 net.minecraft**，
     *  所以判定逻辑放在 mod 专属类 {@code com.terminalbane.core.AddGuard}，这里只反射问结果。
     *  <p>问不到（agent 侧没有该类）= 不拦（保守）。 */
    private static boolean askAddGuard(Object o) {
        try {
            Class<?> c = Class.forName("com.terminalbane.core.AddGuard");
            Object r = c.getMethod("reject", Object.class).invoke(null, o);
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修314-B 试点①】实体表插入闸门 —— 等价复刻 {@code EntityLookupGuardMixin}。
     * <p>原 mixin 挂在 {@code EntityLookup.m_156814_}(add) 的 HEAD；被对手 coremod 拔掉后，
     * agent 侧把**调用点**换成这里（receiver 顺位变首参，栈等价）⇒ 条件判断回到我们手里。
     * <p>判据不变：名单内实体 ⇒ **不调用原方法**（进不了实体表）；否则**反射**调原方法
     * （反射不产生新的调用点 ⇒ 不会再次命中替换规则、不会递归）。
     */
    public static void tbEntityAdd(Object lookup, Object access) {
        try {
            if (askAddGuard(access)) {
                bridgeInsert++;
                event("[插入闸门·桥] 已拒收实体进入实体表：" + access.getClass().getName()
                        + "（插入链第 " + bridgeInsert + " 次）");
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (lookup != null && access != null) {
                java.lang.reflect.Method m = findMethod(lookup.getClass(),
                        new String[]{"m_156814_", "add"},
                        Class.forName("net.minecraft.world.level.entity.EntityAccess"));
                if (m != null) {
                    m.invoke(lookup, access);
                } else {
                    bridgeMiss("EntityLookup#add");
                }
            }
        } catch (Throwable t) {
            // 【修331-H】桥方法抛异常 = 本次调用原逻辑被丢弃（对普通实体也生效）⇒ 必须留痕。
            //  ★注意：agent 侧 build.sh 也会编译本文件（共用源码），而 core/SilentWatch 只在 mod 侧 ⇒
            //   这里改用 HookBridge 自有计数，避免跨模块依赖（修333 编译事故的修正）。
            bridgeError("tbLookupAdd", t);
        }
    }

    /**
     * 【修314-B 试点②】多值索引插入闸门 —— 等价复刻 {@code ClassInstanceMultiMapAddGuardMixin}。
     * <p>原 mixin 让 {@code add(Object)Z} 在名单内时 {@code setReturnValue(false)}；桥把同一判断搬到调用点：
     * 拒收 ⇒ 返回 false（语义 = 没加进去），否则反射调用原 add 并回传其结果。
     */
    public static boolean tbMultiMapAdd(Object map, Object value) {
        try {
            if (askAddGuard(value)) {
                bridgeInsert++;
                event("[多值索引闸门·桥] 已拒收：" + value.getClass().getName()
                        + "（插入链第 " + bridgeInsert + " 次）");
                return false;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (map != null && value != null) {
                java.lang.reflect.Method m = findMethod(map.getClass(), new String[]{"add"}, Object.class);
                if (m != null) {
                    Object r = m.invoke(map, value);
                    return r instanceof Boolean ? ((Boolean) r).booleanValue() : true;
                }
                bridgeMiss("ClassInstanceMultiMap#add");
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    /** 按候选名（含 SRG）找可访问方法；找不到返回 null。 */
    private static java.lang.reflect.Method findMethod(Class<?> c, String[] names, Class<?> param) {
        for (int i = 0; i < names.length; i++) {
            try {
                java.lang.reflect.Method m = c.getMethod(names[i], param);
                return m;
            } catch (Throwable ignored) {
            }
            try {
                java.lang.reflect.Method m = c.getDeclaredMethod(names[i], param);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 桥找不到原方法 ⇒ 只在首次记一条（避免刷屏；也提醒“这条路没兑上”）。 */
    /** 【修318】桥“找不到原方法”的累计次数（可视面用；>0 ⇒ 有桥点没对上，那些调用点会丢弃原逻辑）。 */
    private static volatile int bridgeMissTotal = 0;

    public static int bridgeMissCount() {
        return bridgeMissTotal;
    }

    private static void bridgeMiss(String what) {
        try {
            bridgeMissTotal++;
            if (!BRIDGE_MISSED.contains(what)) {
                BRIDGE_MISSED.add(what);
                event("[修314-B] 桥找不到原方法（该调用点已被替换 ⇒ 本次不执行原逻辑）：" + what);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修331-H · 修333 修正】**桥方法抛异常**的累计计数（agent / mod 两侧都能编译：不依赖 mod 专有类）。
     *  <p>为什么要它：桥方法抛异常 ⇒ 本次调用**原逻辑被丢弃**（对普通实体也生效）⇒ 必须可观测；
     *  而 agent 侧 build.sh 只编译 HookBridge / BaneModRegistry 两个 core 文件 ⇒ 不能用 core/SilentWatch。
     */
    private static final java.util.concurrent.atomic.AtomicInteger BRIDGE_ERRORS =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 桥方法异常累计次数（可视面 / 体检用）。 */
    public static int bridgeErrorCount() {
        return BRIDGE_ERRORS.get();
    }

    private static void bridgeError(String what, Throwable t) {
        try {
            int n = BRIDGE_ERRORS.incrementAndGet();
            if (n <= 3 || n % 50 == 0) {
                event("[修331-H] 桥方法异常（本次调用原逻辑被丢弃）：" + what + " → " + t);
            }
        } catch (Throwable ignored) {
        }
    }

    private static final java.util.Set<String> BRIDGE_MISSED =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    // ===== 【修315】闸门点扩张：调用点替换覆盖「实体入世界」全链 =====
    // 与修314-B 同一套路（桥内做条件判断，再反射调原方法），但延伸到实体管道的**其余 5 个收口**：
    //   ① ServerLevel.addFreshEntity（m_7967_）
    //   ② ServerLevel.m_143334_（加入实体的底层入口）
    //   ③ EntitySection.m_188346_（空间分区）
    //   ④ EntityTickList.m_156908_（tick 表）
    //   ⑤ PersistentEntitySectionManager.addNewEntityWithoutEvent（Forge 旁路）
    //   ⑥ PersistentEntitySectionManager.m_157538_（实体管理器正门）
    // 判据与 mixin 版一致：AddGuard.reject（= Suppressor.shouldReject；真玩家与自家实体永不拦）。
    // ⚠️ 本文件是 agent/mod 共用源码（agent 用 --release 8 单独编译）⇒ 不得引用 net.minecraft：
    //     形参类型一律用 Class.forName 拿，方法一律反射调。

    private static final java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Method> M_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Method>();
    /** 【车45DF · 修578】tbRender 每帧每实体调用：把两枚方法句柄提到 volatile（免每帧两次 CHM get）。 */
    private static volatile java.lang.reflect.Method AG_REJECT_FAST;
    private static volatile java.lang.reflect.Method RENDER_FAST;

    /** 懒加载一个类（问不到返回 null ⇒ 该桥保守走默认值，不会抛到调用方）。 */
    private static Class<?> mcClass(String name) {
        try {
            return Class.forName(name);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 【修315】按「候选名（SRG / 可读名）+ 形参类型 + 返回类型」找方法并缓存：先问 public（含继承），
     * 再沿类链找 declared 并 setAccessible；都找不到时用**形状兜底**（形参类型完全一致、返回类型兼容、
     * 且类链里唯一）⇒ 即使某版本 SRG 名变了也不会哑火。找不到 ⇒ 只记一条事件。
     */
    private static java.lang.reflect.Method methodFor(Object target, String key, String[] names,
                                                      Class<?>[] params, Class<?> ret) {
        if (target == null) {
            return null;
        }
        // 【审查 P1-9】缓存键必须带**目标类**：原来只用常量 key ⇒ 第一个到达的子类 Method 会被
        //   缓存给所有同类调用 ⇒ `Method.invoke` 抛 IllegalArgumentException（被外层 catch 吞掉，
        //   渲染/移除原逻辑静默丢失）。
        String ck = key + "@" + target.getClass().getName();
        java.lang.reflect.Method m = M_CACHE.get(ck);
        if (m != null && m.getDeclaringClass().isInstance(target)) {
            return m;
        }
        M_CACHE.remove(ck);
        try {
            Class<?> c = target.getClass();
            // 【修318】形参类型里只要有一个“解析不到”（mcClass 返回 null）⇒ 立刻退化为宽松查找：
            // 不能拿含 null 的数组去 getMethod（必抛）⇒ 否则会误判成“找不到原方法”，
            // 而桥 miss 的代价是**这次调用被丢弃**（对普通实体也一样）——这是必须堵住的缺口。
            if (params != null) {
                for (int i = 0; i < params.length; i++) {
                    if (params[i] == null) {
                        params = null;
                        break;
                    }
                }
            }
            if (names != null && params != null) {
                for (int i = 0; i < names.length; i++) {
                    m = findMethodDeep(c, names[i], params);
                    if (m != null) {
                        break;
                    }
                }
            }
            if (m == null && params != null) {
                m = findByShape(c, params, ret);
            }
            if (m == null) {
                // 【修318】最后兜底：按候选名（SRG / 可读名）沿类链找**唯一**方法（返回类型兼容优先）
                // ⇒ “SRG 名漂移 / 形参类型拿不到”也不会落到 miss。
                m = findByNameUnique(c, names, ret);
            }
            if (m != null) {
                M_CACHE.put(ck, m);
            } else {
                bridgeMiss(key);
            }
        } catch (Throwable ignored) {
        }
        return m;
    }

    /** 【修318】按候选名沿类链找**唯一**方法（多个同名 ⇒ 用返回类型兼容过滤；仍不唯一 ⇒ 不猜）。 */
    private static java.lang.reflect.Method findByNameUnique(Class<?> c, String[] names, Class<?> ret) {
        if (c == null || names == null) {
            return null;
        }
        for (int i = 0; i < names.length; i++) {
            if (names[i] == null || names[i].length() == 0) {
                continue;
            }
            java.lang.reflect.Method hit = null;
            int hits = 0;
            Class<?> k = c;
            while (k != null) {
                java.lang.reflect.Method[] ms = k.getDeclaredMethods();
                for (int j = 0; j < ms.length; j++) {
                    java.lang.reflect.Method mm = ms[j];
                    if (java.lang.reflect.Modifier.isStatic(mm.getModifiers())) {
                        continue;
                    }
                    if (!names[i].equals(mm.getName())) {
                        continue;
                    }
                    hits++;
                    hit = mm;
                }
                k = k.getSuperclass();
            }
            if (hits == 1 && hit != null && (ret == null || ret.isAssignableFrom(hit.getReturnType()))) {
                try {
                    hit.setAccessible(true);
                } catch (Throwable ignored) {
                }
                return hit;
            }
        }
        return null;
    }

    /** 先问 public（含继承），再沿类链找 declared（并 setAccessible）。 */
    private static java.lang.reflect.Method findMethodDeep(Class<?> c, String name, Class<?>[] params) {
        try {
            return c.getMethod(name, params);
        } catch (Throwable ignored) {
        }
        Class<?> k = c;
        while (k != null) {
            try {
                java.lang.reflect.Method m = k.getDeclaredMethod(name, params);
                try {
                    m.setAccessible(true);
                } catch (Throwable ignored) {
                }
                return m;
            } catch (Throwable ignored) {
            }
            k = k.getSuperclass();
        }
        return null;
    }

    /** 形状兜底：形参类型完全一致、返回类型兼容，且在类链里**唯一** ⇒ 认定它是目标方法（不唯一就不猜）。 */
    private static java.lang.reflect.Method findByShape(Class<?> c, Class<?>[] params, Class<?> ret) {
        java.lang.reflect.Method hit = null;
        Class<?> k = c;
        while (k != null) {
            java.lang.reflect.Method[] ms = k.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                java.lang.reflect.Method m = ms[i];
                if (java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (!java.util.Arrays.equals(m.getParameterTypes(), params)) {
                    continue;
                }
                if (ret != null && !ret.isAssignableFrom(m.getReturnType())) {
                    continue;
                }
                if (hit != null) {
                    return null;
                }
                hit = m;
            }
            k = k.getSuperclass();
        }
        if (hit != null) {
            try {
                hit.setAccessible(true);
            } catch (Throwable ignored) {
            }
        }
        return hit;
    }

    /** 【修315】统一拒收判定 + 记账（true = 拒收）。 */
    private static boolean gate315(Object entity, String what) {
        try {
            if (askAddGuard(entity)) {
                bridgeInsert++;
                event("[" + what + "·桥] 已拒收实体：" + (entity == null ? "null" : entity.getClass().getName())
                        + "（插入链第 " + bridgeInsert + " 次）");
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 反射调用的异常处理：原方法抛 RuntimeException / Error 时**原样上抛**（保持语义），其余吞掉。 */
    private static void rethrowCause(java.lang.reflect.InvocationTargetException ite) {
        Throwable cause = ite == null ? null : ite.getCause();
        if (cause instanceof RuntimeException) {
            throw (RuntimeException) cause;
        }
        if (cause instanceof Error) {
            throw (Error) cause;
        }
    }

    /** 【修315①】ServerLevel.addFreshEntity（m_7967_）：拒收 ⇒ 返回 false（= 没加进世界）。 */
    public static boolean tbFreshAdd(Object level, Object entity) {
        if (gate315(entity, "实体入世界闸门")) {
            return false;
        }
        java.lang.reflect.Method m = methodFor(level, "ServerLevel#addFreshEntity",
                new String[]{"m_7967_", "addFreshEntity"},
                new Class<?>[]{mcClass("net.minecraft.world.entity.Entity")}, Boolean.TYPE);
        if (m == null) {
            return false;
        }
        try {
            Object r = m.invoke(level, entity);
            return r instanceof Boolean ? ((Boolean) r).booleanValue()
                    : !Void.TYPE.equals(m.getReturnType());
        } catch (java.lang.reflect.InvocationTargetException ite) {
            rethrowCause(ite);
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【修315②】ServerLevel.m_143334_（底层「加入实体」入口）：拒收 ⇒ 不调用原方法。 */
    public static void tbLevelAdd(Object level, Object entity) {
        if (gate315(entity, "实体底层加入闸门")) {
            return;
        }
        java.lang.reflect.Method m = methodFor(level, "ServerLevel#addEntity",
                new String[]{"m_143334_", "addEntity"},
                new Class<?>[]{mcClass("net/minecraft/world/entity/Entity")}, Void.TYPE);
        if (m == null) {
            return;
        }
        try {
            m.invoke(level, entity);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            rethrowCause(ite);
        } catch (Throwable ignored) {
        }
    }

    /** 【修315③】EntitySection.m_188346_（空间分区）：拒收 ⇒ 不进分区。 */
    public static void tbSectionAdd(Object section, Object access) {
        if (gate315(access, "空间分区闸门")) {
            return;
        }
        java.lang.reflect.Method m = methodFor(section, "EntitySection#add",
                new String[]{"m_188346_", "add"},
                new Class<?>[]{mcClass("net.minecraft.world.level.entity.EntityAccess")}, Void.TYPE);
        if (m == null) {
            return;
        }
        try {
            m.invoke(section, access);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            rethrowCause(ite);
        } catch (Throwable ignored) {
        }
    }

    /** 【修315④】EntityTickList.m_156908_（tick 表）：拒收 ⇒ 不进 tick 表（它就跑不了自己的 tick）。 */
    public static void tbTickAdd(Object list, Object entity) {
        if (gate315(entity, "tick 表闸门")) {
            return;
        }
        java.lang.reflect.Method m = methodFor(list, "EntityTickList#add",
                new String[]{"m_156908_", "add"},
                new Class<?>[]{mcClass("net.minecraft.world.entity.Entity")}, Void.TYPE);
        if (m == null) {
            return;
        }
        try {
            m.invoke(list, entity);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            rethrowCause(ite);
        } catch (Throwable ignored) {
        }
    }

    /** 【修315⑤】PersistentEntitySectionManager.addNewEntityWithoutEvent（Forge 旁路）：拒收 ⇒ false。 */
    public static boolean tbManagerAddBypass(Object manager, Object access) {
        if (gate315(access, "实体管理旁路闸门")) {
            return false;
        }
        java.lang.reflect.Method m = methodFor(manager, "PersistentEntitySectionManager#addNewEntityWithoutEvent",
                new String[]{"addNewEntityWithoutEvent"},
                new Class<?>[]{mcClass("net.minecraft.world.level.entity.EntityAccess")}, Boolean.TYPE);
        if (m == null) {
            return false;
        }
        try {
            Object r = m.invoke(manager, access);
            return r instanceof Boolean ? ((Boolean) r).booleanValue() : true;
        } catch (java.lang.reflect.InvocationTargetException ite) {
            rethrowCause(ite);
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【修315⑥】PersistentEntitySectionManager.m_157538_（实体管理器正门）：拒收 ⇒ false。 */
    public static boolean tbManagerAdd(Object manager, Object access, boolean fromLoad) {
        if (gate315(access, "实体管理器闸门")) {
            return false;
        }
        java.lang.reflect.Method m = methodFor(manager, "PersistentEntitySectionManager#addNewEntity",
                new String[]{"m_157538_", "addNewEntity"},
                new Class<?>[]{mcClass("net.minecraft.world.level.entity.EntityAccess"), Boolean.TYPE}, Boolean.TYPE);
        if (m == null) {
            return false;
        }
        try {
            Object r = m.invoke(manager, access, Boolean.valueOf(fromLoad));
            return r instanceof Boolean ? ((Boolean) r).booleanValue() : true;
        } catch (java.lang.reflect.InvocationTargetException ite) {
            rethrowCause(ite);
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ===== 【修316】移除链上桥：存在抹除汇合点(setRemoved) + 移除正门(removeEntity) + 实体表移除(remove) =====
    // 覆盖被对手 coremod 拔掉的 4 个「深层免删」mixin（EntityRemovedGuard / SectionRemoveGuard* / ServerCallbacks*）：
    //   「存在抹除」的所有路径（包括直抠 fastutil map）最终都会走到 Entity.setRemoved ⇒ 桥住这里就把汇合点拿回来了。
    // ⚠️ 判据必须**含调用栈**（RemoveGuard 的“第三方发起”）：桥内比调用点晚一层，所以判定在**桥入口**抓栈，
    //     由 RemoveGuard.shouldGuardWithStack 跳过 com.terminalbane.* 帧后仍能看到真实调用者 ⇒ 与原 mixin 等价。

    /** 【修316】判定入口（AddGuard 的静态方法）带缓存查找：key = 方法名 + 形参类型。 */
    private static java.lang.reflect.Method agMethod(String name, Class<?>... ps) {
        String key = "AG:" + name + ":" + (ps == null ? 0 : ps.length);
        java.lang.reflect.Method m = M_CACHE.get(key);
        if (m != null) {
            return m;
        }
        try {
            Class<?> c = Class.forName("com.terminalbane.core.AddGuard");
            m = c.getMethod(name, ps == null ? new Class<?>[0] : ps);
            if (m != null) {
                M_CACHE.put(key, m);
            }
        } catch (Throwable t) {
            return null;
        }
        return m;
    }

    /** 【修316】问 AddGuard「这次移除要不要拦」（问不到 = 不拦）。 */
    private static boolean askRemoveGuard(String name, Object a, Object b) {
        try {
            if (b == null) {
                java.lang.reflect.Method m = agMethod(name, Object.class);
                return m != null && Boolean.TRUE.equals(m.invoke(null, a));
            }
            java.lang.reflect.Method m = agMethod(name, Object.class, String.class);
            return m != null && Boolean.TRUE.equals(m.invoke(null, a, String.valueOf(b)));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 桥事件（移除链统一格式）。 */
    private static void eventRemove(String what, Object target, Object extra) {
        try {
            bridgeRemove++;
            event("[" + what + "·桥] 已拒收：" + (target == null ? "null" : target.getClass().getName())
                    + (extra == null ? "" : "（" + extra + "）") + "（移除链第 " + bridgeRemove + " 次）");
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修316①】存在抹除汇合点：{@code Entity.setRemoved(RemovalReason)}（m_142467_）。
     * <p>我方目标被第三方以 {@code DISCARDED} 摘除 ⇒ **不调原方法**（实体不进移除态）＝ 原 mixin 的 cancel。
     * 正常死亡 / 区块卸载 / 池化 一律放行（判定内部同口径）。
     */
    public static void tbSetRemoved(Object entity, Object reason) {
        try {
            String rn = reason == null ? "" : reason.toString();
            if (askRemoveGuard("blockSetRemoved", entity, rn)) {
                eventRemove("存在抹除闸门", entity, "setRemoved(" + rn + ")");
                return;
            }
        } catch (Throwable ignored) {
        }
        java.lang.reflect.Method m = methodFor(entity, "Entity#setRemoved",
                new String[]{"m_142467_", "setRemoved"},
                new Class<?>[]{mcClass("net.minecraft.world.entity.Entity$RemovalReason")}, Void.TYPE);
        if (m == null) {
            return;
        }
        try {
            m.invoke(entity, reason);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            rethrowCause(ite);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修316②】移除正门：{@code PersistentEntitySectionManager.removeEntity}（m_157533_）。
     * <p>拒收 ⇒ 返回 false（= 没移除）；否则反射调原方法并回传其结果。
     */
    public static boolean tbRemoveEntity(Object manager, Object access) {
        try {
            if (askRemoveGuard("blockRemove", access, null)) {
                eventRemove("移除正门闸门", access, null);
                return false;
            }
        } catch (Throwable ignored) {
        }
        java.lang.reflect.Method m = methodFor(manager, "PersistentEntitySectionManager#removeEntity",
                new String[]{"m_157533_", "removeEntity"},
                new Class<?>[]{mcClass("net.minecraft.world.level.entity.EntityAccess")}, Boolean.TYPE);
        if (m == null) {
            return false;
        }
        try {
            Object r = m.invoke(manager, access);
            return r instanceof Boolean ? ((Boolean) r).booleanValue() : true;
        } catch (java.lang.reflect.InvocationTargetException ite) {
            rethrowCause(ite);
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【修316③】实体表移除：{@code EntityLookup.remove}（m_156822_）。
     * <p>拒收 ⇒ 不调原方法（实体留在实体表里，配合「插入闸门」形成闭环）。
     */
    public static void tbLookupRemove(Object lookup, Object access) {
        try {
            if (askRemoveGuard("blockRemove", access, null)) {
                eventRemove("实体表移除闸门", access, null);
                return;
            }
        } catch (Throwable ignored) {
        }
        java.lang.reflect.Method m = methodFor(lookup, "EntityLookup#remove",
                new String[]{"m_156822_", "remove"},
                new Class<?>[]{mcClass("net.minecraft.world.level.entity.EntityAccess")}, Void.TYPE);
        if (m == null) {
            return;
        }
        try {
            m.invoke(lookup, access);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            rethrowCause(ite);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修317】实体回调（{@code LevelCallback.m_141983_}，调用点是 **invokeinterface**）：
     * 我方目标被第三方摘除 ⇒ 不调原回调（等价原 {@code ServerCallbacksRemoveGuardMixin} 的 cancel）。
     * <p>注：{@code m_141986_} 在原版里**没有调用者**（全 jar 扫描：只有接口与两个实现类声明），
     * 所以只桥这个真正被管理器调用的 {@code m_141983_}。
     */
    public static void tbCallbackEnd(Object callback, Object entity) {
        try {
            if (askRemoveGuard("blockRemove", entity, null)) {
                eventRemove("实体回调闸门", entity, null);
                return;
            }
        } catch (Throwable ignored) {
        }
        java.lang.reflect.Method m = methodFor(callback, "LevelCallback#onTrackingEnd",
                new String[]{"m_141983_", "onTrackingEnd"},
                new Class<?>[]{Object.class}, Void.TYPE);
        if (m == null) {
            return;
        }
        try {
            m.invoke(callback, entity);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            rethrowCause(ite);
        } catch (Throwable ignored) {
        }
    }

    /** 【修326】渲染闸门拦截计数。 */
    private static long rendersBlocked = 0L;

    /** 【修326】已拦下的渲染次数（可视面/日志用）。 */
    public static long renderBlockedCount() {
        return rendersBlocked;
    }

    /**
     * 【修326】**渲染闸门（调用点桥）**：`EntityRenderer.m_7392_`（画实体的总入口）的调用点被换成这里。
     * <p>与「换空渲染器」等价，但**完全不依赖 `EntityRenderDispatcher.renderers` 分发表**
     * ⇒ 对手改分发表 / 换渲染器实例 / 绕开分发，都仍然画不出来。
     * <p>判据：`AddGuard.rejectRender(entity)`＝该实体**类型在案**（TypePurge 清场名单未过期）。
     */
    public static void tbRender(Object renderer, Object entity, float x, float y,
                                Object poseStack, Object bufferSource, int light) {
        try {
            java.lang.reflect.Method ask = AG_REJECT_FAST;
            if (ask == null) {
                ask = agMethod("rejectRender", Object.class);
                AG_REJECT_FAST = ask;
            }
            if (ask != null && Boolean.TRUE.equals(ask.invoke(null, entity))) {
                rendersBlocked++;
                String n = entity == null ? "null" : entity.getClass().getName();
                if (throttle("render326:" + n) != null) {
                    event("[渲染闸门·桥] 在案类型不画：" + n + "（第 " + rendersBlocked + " 次）");
                }
                return;
            }
        } catch (Throwable ignored) {
        }
        java.lang.reflect.Method m = RENDER_FAST;
        if (m == null) {
            m = methodFor(renderer, "EntityRenderer#render",
                    new String[]{"m_7392_", "render"},
                    new Class<?>[]{mcClass("net.minecraft.world.entity.Entity"), Float.TYPE, Float.TYPE,
                            mcClass("com.mojang.blaze3d.vertex.PoseStack"),
                            mcClass("net.minecraft.client.renderer.MultiBufferSource"), Integer.TYPE},
                    Void.TYPE);
            if (m != null) {
                RENDER_FAST = m;
            }
        }
        if (m == null) {
            return;
        }
        try {
            m.invoke(renderer, entity, Float.valueOf(x), Float.valueOf(y), poseStack, bufferSource,
                    Integer.valueOf(light));
        } catch (java.lang.reflect.InvocationTargetException ite) {
            rethrowCause(ite);
        } catch (Throwable ignored) {
        }
    }

    public static void tbUnregister(Object bus, Object target) {
        try {
            if (target != null && isOurs(target)) {
                unregBlocked++;
                event("[拔线拦截] 已阻止摘除我方监听器：" + target.getClass().getName()
                        + "（总线=" + (bus == null ? "?" : bus.getClass().getName()) + "，第 " + unregBlocked + " 次）");
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (bus != null) {
                bus.getClass().getMethod("unregister", Object.class).invoke(bus, target);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 目标是不是我方监听器（类注册形态=Class 对象；对象注册形态=实例；只认 com.terminalbane 命名空间）。 */
    private static boolean isOurs(Object target) {
        try {
            String n = (target instanceof Class)
                    ? ((Class<?>) target).getName()
                    : target.getClass().getName();
            return n.startsWith("com.terminalbane.");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isWritableLibPath(String path) {
        try {
            String lc = path.toLowerCase(java.util.Locale.ROOT);
            // 【第32轮修222】① **公共可写位置优先**：/sdcard、/storage、/mnt、/tmp… 一律不信任 ——
            //    这一步必须在白名单之前，否则 "/sdcard/<白名单子串>/x.so" 就能绕过（原版是 contains）。
            for (int i = 0; i < TB_WRITABLE.length; i++) {
                if (lc.startsWith(TB_WRITABLE[i])) {
                    return true;
                }
            }
            // ② 宿主私有目录白名单：**真前缀**（且此时已经不可能是公共可写位置）
            for (int i = 0; i < TB_HOST_OK.length; i++) {
                if (lc.startsWith(TB_HOST_OK[i])) {
                    return false;
                }
            }
            // ③ 其它 /data 私有目录：正常 app 解压路径 → 放行
        } catch (Throwable ignored) {
        }
        return false;
    }


    // ---- 配置入口（mod 直接调用） ----

    public static void setSwitches(boolean exitGuard, boolean threadBlock, boolean threadMark, boolean strict) {
        HookBridge.exitGuard = exitGuard;
        HookBridge.threadBlock = threadBlock;
        HookBridge.threadMark = threadMark;
        HookBridge.strict = strict;
    }

    public static void setStrict(boolean v) {
        strict = v;
    }

    public static void setThreadBlock(boolean v) {
        threadBlock = v;
    }

    public static void setThreadMark(boolean v) {
        threadMark = v;
    }

    public static void setExitGuard(boolean v) {
        exitGuard = v;
    }

    public static void setLogFile(String path) {
        if (path != null && path.length() > 0) {
            // 【CR88h · H4】外部改路径同样要过测试态改道，否则测试仍能写进设备取证文件。
            logFile = resolveLogFile(path);
        }
    }

    public static boolean strict() {
        return strict;
    }

    // ---- 事件环（供 GUI 读取） ----

    public static List<String> recentEvents(int n) {
        List<String> list = new ArrayList<>();
        int i = 0;
        for (String s : EVENTS) {
            if (i++ >= n) {
                break;
            }
            list.add(s);
        }
        return list;
    }

    public static void clearEvents() {
        EVENTS.clear();
    }

    private static void event(String msg) {
        try {
            String time = TS_FMT.format(java.time.LocalDateTime.now());
            EVENTS.addFirst("[" + time + "] " + msg);
            while (EVENTS.size() > EVENT_MAX) {
                EVENTS.pollLast();
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- 日志（自包含：stdout + 文件 append） ----

    /** 【修626-CJ】批量写盘：原实现每次 log 都 open→write→close（40 个钩子调用点 ⇒ 热路径频繁开文件 ✗）。 */
    private static FileWriter HOOK_WRITER = null;
    private static final StringBuilder HOOK_BUF = new StringBuilder();
    private static long HOOK_LAST_FLUSH = 0L;
    private static final Object HOOK_LOCK = new Object();

    private static void log(String msg) {
        try {
            System.out.println("[TerminalBane-Hook] " + (TEST_MODE ? "[TEST] " : "") + msg);
        } catch (Throwable ignored) {
        }
        try {
            synchronized (HOOK_LOCK) {
                // 【CR88h · H4】测试态行首加 [TEST]：与 AgentLog/ActionLedger 同口径，
                // 让 pollution-audit 能"一眼可辨"，不再靠类名猜。
                HOOK_BUF.append(TEST_MODE ? "[TEST] " : "")
                        .append('[').append(HOOK_TS_FMT.format(java.time.LocalDateTime.now()))
                        .append("] [HOOK] ").append(msg).append('\n');
                long now = System.currentTimeMillis();
                if (HOOK_BUF.length() < 8192 && now - HOOK_LAST_FLUSH < 1000L) {
                    return;
                }
                if (HOOK_WRITER == null) {
                    // 【CR88h · H4】测试态改道后目录可能不存在（/tmp/tb-test/FCL）⇒ 先建，否则整段日志被吞。
                    try {
                        File parent = new File(logFile).getParentFile();
                        if (parent != null && !parent.exists()) {
                            parent.mkdirs();
                        }
                    } catch (Throwable ignored) {
                        /* 允许：建目录失败就按原路径尝试，反正下面会各自兜异常 */
                    }
                    HOOK_WRITER = new FileWriter(logFile, true);
                }
                HOOK_WRITER.write(HOOK_BUF.toString());
                HOOK_WRITER.flush();
                HOOK_BUF.setLength(0);
                HOOK_LAST_FLUSH = now;
            }
        } catch (Throwable ignored) {
        }
    }

    // ==================================================================
    // 以下为"被替换的调用点"目标（签名与 BytecodeEditor 约定一致）
    // ==================================================================

    /** 对手调用 System.exit —— 吞掉（exitGuard 关时转发）。 */
    public static void exit(int code) {
        if (!exitGuard) {
            System.exit(code);
            return;
        }
        log("已吞掉 System.exit(" + code + ") ← " + caller());
        event("已吞掉 System.exit(" + code + ") ← " + caller());
    }

    /** 对手调用 Runtime.halt —— 吞掉。 */
    public static void halt(Runtime runtime, int code) {
        if (!exitGuard) {
            runtime.halt(code);
            return;
        }
        log("已吞掉 Runtime.halt(" + code + ") ← " + caller());
        event("已吞掉 Runtime.halt(" + code + ") ← " + caller());
    }

    /** 对手调用 Runtime.exit —— 吞掉。 */
    public static void runtimeExit(Runtime runtime, int code) {
        if (!exitGuard) {
            runtime.exit(code);
            return;
        }
        log("已吞掉 Runtime.exit(" + code + ") ← " + caller());
        event("已吞掉 Runtime.exit(" + code + ") ← " + caller());
    }

    /** 对手想启动一个线程。 */
    public static void start(Thread thread) {
        if (thread == null) {
            return;
        }
        if (threadBlock) {
            String who = caller();
            String extra = throttle("block:" + who);
            if (extra != null) {
                log("线程拦截：已阻止对手线程「" + thread.getName() + "」← " + who + extra);
                event("线程拦截：" + thread.getName() + " ← " + who + extra);
            }
            return; // 不启动
        }
        if (threadMark) {
            String who = caller();
            String extra = throttle("mark:" + who);
            if (extra != null) {
                event("线程标记：" + thread.getName() + " ← " + who + extra);
            }
        }
        try {
            thread.start();
        } catch (Throwable ignored) {
        }
    }

    /** System.load（审计 + 转发；严格模式拒绝）。 */
    public static void nativeLoad(String path) {
        // 【第32轮修165】能拦则拦：Native 加载 → 一律拦住
        com.terminalbane.core.NativeProbe.noteLoad(path); // 【修459】.so 加载探针（计数 + 调用栈落盘）
        log("[已拦截] Native 加载：" + caller() + " → System.load(" + path + ")");
    }

    /** System.loadLibrary（审计 + 转发；严格模式拒绝）。 */
    public static void nativeLoadLib(String lib) {
        // 【第32轮修165】能拦则拦：Native 加载 → 一律拦住
        com.terminalbane.core.NativeProbe.noteLib(lib); // 【修459】.so 加载探针（计数 + 调用栈落盘）
        log("[已拦截] Native 加载：" + caller() + " → System.loadLibrary(" + lib + ")");
    }

    /** Runtime.exec(String)（审计 + 转发；严格模式拒绝）。 */
    public static Process exec(Runtime runtime, String command) {
        // 【第32轮修165】能拦则拦：进程执行 → 一律拦住（原来只在 strict 下拦）
        log("[已拦截] 进程执行：" + caller() + " → exec(" + command + ")");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** 【修262】Runtime.exec(String, String[])（多参重载补全——修165 只拦了 2/5 重载）。 */
    public static Process execEnv(Runtime runtime, String command, String[] envp) {
        log("[已拦截] 进程执行：" + caller() + " → exec(" + command + ", env)");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** 【修262】Runtime.exec(String, String[], File)（多参重载补全）。 */
    public static Process execEnvDir(Runtime runtime, String command, String[] envp, java.io.File dir) {
        log("[已拦截] 进程执行：" + caller() + " → exec(" + command + ", env, " + dir + ")");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** 【修262】Runtime.exec(String[], String[])（多参重载补全）。 */
    public static Process execAEnv(Runtime runtime, String[] command, String[] envp) {
        log("[已拦截] 进程执行：" + caller() + " → execA(" + safeJoin(command) + ", env)");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** 【修262】Runtime.exec(String[], String[], File)（多参重载补全）。 */
    public static Process execAEnvDir(Runtime runtime, String[] command, String[] envp, java.io.File dir) {
        log("[已拦截] 进程执行：" + caller() + " → execA(" + safeJoin(command) + ", env, " + dir + ")");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** 【修262】进程执行拦截计数（供体检 [拦截] 行展示：原生注入 wzz.exe 链的战果）。 */
    public static final java.util.concurrent.atomic.AtomicInteger PROC_BLOCKED =
            new java.util.concurrent.atomic.AtomicInteger();

    /** Runtime.exec(String[])（审计 + 转发；严格模式拒绝）。 */
    public static Process execA(Runtime runtime, String[] command) {
        // 【第32轮修165】能拦则拦：进程执行 → 一律拦住
        log("[已拦截] 进程执行：" + caller() + " → execA(" + safeJoin(command) + ")");
        return null;
    }

    /** ProcessBuilder.start（审计 + 转发；严格模式拒绝）。 */
    public static Process pbStart(ProcessBuilder pb) {
        String cmd = "?";
        try {
            cmd = String.valueOf(pb.command());
        } catch (Throwable ignored) {
        }
        // 【第32轮修165】能拦则拦：进程执行 → 一律拦住
        // 【修262】+战果计数（wzz.exe --add-agent 原生注入链走的正是 ProcessBuilder.start——主战场）
        log("[已拦截] 进程执行：" + caller() + " → ProcessBuilder.start(" + cmd + ")");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** Thread.setContextClassLoader（审计 + 转发）。 */
    public static void setTCCL(Thread thread, ClassLoader loader) {
        // 【第32轮修165】能拦则拦：上下文类加载器劫持 → 拦住（不再审计后转发）
        log("[已拦截] ClassLoader 设置：" + caller() + " → setContextClassLoader(" + (loader == null ? "null" : loader.getClass().getName()) + ")");
    }

    /** Class.forName(String)（审计 Unsafe 获取 + 转发）。 */
    public static Class<?> forName(String name) throws ClassNotFoundException {
        auditClassName(name);
        // 【第32轮修176】我方命名空间：第三方 forName 一律拒绝（自家代码例外）
        if (name != null && name.startsWith("com.terminalbane") && !caller().contains("com.terminalbane")) {
            log("[已拦截] 反射类获取（我方命名空间）：" + caller() + " → forName(" + name + ")");
            throw new ClassNotFoundException(name);
        }
        if (isDangerousReflectTarget165(name) && !(isAttachFamily546(name) && isDrillCaller546())) {
            log("[已拦截] 反射类获取（危险类）：" + caller() + " → forName(" + name + ")");
            throw new ClassNotFoundException(name);
        } else if (isDangerousReflectTarget165(name)) {
            log("[修546 靶豁免] 放行 attach 自救：forName(" + name + ") ← " + caller());
        }
        return Class.forName(name);
    }

    /** Class.forName(String, boolean, ClassLoader)（审计 + 转发）。 */
    public static Class<?> forName3(String name, boolean initialize, ClassLoader loader) throws ClassNotFoundException {
        auditClassName(name);
        // 【第32轮修176】我方命名空间：第三方 forName3 一律拒绝（自家代码例外）
        if (name != null && name.startsWith("com.terminalbane") && !caller().contains("com.terminalbane")) {
            log("[已拦截] 反射类获取（我方命名空间）：" + caller() + " → forName3(" + name + ")");
            throw new ClassNotFoundException(name);
        }
        if (isDangerousReflectTarget165(name) && !(isAttachFamily546(name) && isDrillCaller546())) {
            log("[已拦截] 反射类获取（危险类）：" + caller() + " → forName3(" + name + ")");
            throw new ClassNotFoundException(name);
        } else if (isDangerousReflectTarget165(name)) {
            log("[修546 靶豁免] 放行 attach 自救：forName3(" + name + ") ← " + caller());
        }
        return Class.forName(name, initialize, loader);
    }

    // ------------------------------------------------------------------ 【第32轮修162】WzzNative 军火库·改指包装
    //（大实参方法没法 3 字节等长哑火 → 调用点改指到这里：恒返回“操作未发生”的默认值 + 审计）
    /** 拦：WzzNative.compareAndSwapInt（改指包装，恒返回默认值）。 */
    public static boolean wzzcompareAndSwapInt(Object o, long off, int expected, int x) {
        event("[军火库] WzzNative.compareAndSwapInt 调用被拦（改指→默认值）");
        return false;
    }
    /** 拦：WzzNative.compareAndSwapLong（改指包装，恒返回默认值）。 */
    public static boolean wzzcompareAndSwapLong(Object o, long off, long expected, long x) {
        event("[军火库] WzzNative.compareAndSwapLong 调用被拦（改指→默认值）");
        return false;
    }
    /** 拦：WzzNative.compareAndSwapObject（改指包装，恒返回默认值）。 */
    public static boolean wzzcompareAndSwapObject(Object o, long off, Object expected, Object x) {
        event("[军火库] WzzNative.compareAndSwapObject 调用被拦（改指→默认值）");
        return false;
    }
    /** 拦：WzzNative.getAndAddInt（改指包装，恒返回默认值）。 */
    public static int wzzgetAndAddInt(Object o, long off, int delta) {
        event("[军火库] WzzNative.getAndAddInt 调用被拦（改指→默认值）");
        return 0;
    }
    /** 拦：WzzNative.getAndAddLong（改指包装，恒返回默认值）。 */
    public static long wzzgetAndAddLong(Object o, long off, long delta) {
        event("[军火库] WzzNative.getAndAddLong 调用被拦（改指→默认值）");
        return 0L;
    }
    /** 拦：WzzNative.getAndSetInt（改指包装，恒返回默认值）。 */
    public static int wzzgetAndSetInt(Object o, long off, int v) {
        event("[军火库] WzzNative.getAndSetInt 调用被拦（改指→默认值）");
        return 0;
    }
    /** 拦：WzzNative.getAndSetLong（改指包装，恒返回默认值）。 */
    public static long wzzgetAndSetLong(Object o, long off, long v) {
        event("[军火库] WzzNative.getAndSetLong 调用被拦（改指→默认值）");
        return 0L;
    }
    /** 拦：WzzNative.getAndSetObject（改指包装，恒返回默认值）。 */
    public static Object wzzgetAndSetObject(Object o, long off, Object v) {
        event("[军火库] WzzNative.getAndSetObject 调用被拦（改指→默认值）");
        return null;
    }
    /** 拦：WzzNative.createHiddenInstanceWithArgs（改指包装，恒返回默认值）。 */
    public static Object wzzcreateHiddenInstanceWithArgs(Class<?> host, byte[] bytes, int flags, String sig, Object[] args) {
        event("[军火库] WzzNative.createHiddenInstanceWithArgs 调用被拦（改指→默认值）");
        return null;
    }
    /** 拦：WzzNative.invokeMethod（改指包装，恒返回默认值）。 */
    public static Object wzzinvokeMethod(Object target, Class<?> cls, String name, String desc, Object[] args) {
        event("[军火库] WzzNative.invokeMethod 调用被拦（改指→默认值）");
        return null;
    }
    /** 拦：WzzNative.invokeNonVirtual（改指包装，恒返回默认值）。 */
    public static Object wzzinvokeNonVirtual(Object target, Class<?> cls, String name, String desc, Object[] args) {
        event("[军火库] WzzNative.invokeNonVirtual 调用被拦（改指→默认值）");
        return null;
    }
    /** 拦：WzzNative.replaceNativeMethod（改指包装，恒返回默认值）。 */
    public static long wzzreplaceNativeMethod(Class<?> cls, String name, String desc, long addr) {
        event("[军火库] WzzNative.replaceNativeMethod 调用被拦（改指→默认值）");
        return 0L;
    }
    /** 拦：WzzNative.registerNativeMethod（改指包装，恒返回默认值）。 */
    public static boolean wzzregisterNativeMethod(Class<?> cls, String name, String desc, long addr) {
        event("[军火库] WzzNative.registerNativeMethod 调用被拦（改指→默认值）");
        return false;
    }
    /** 拦：WzzNative.patchCompiledCode（改指包装，恒返回默认值）。 */
    public static boolean wzzpatchCompiledCode(long addr, byte[] code, int offset, int len) {
        event("[军火库] WzzNative.patchCompiledCode 调用被拦（改指→默认值）");
        return false;
    }
    /** 拦：WzzNative.setMethodEntry（改指包装，恒返回默认值）。 */
    public static long wzzsetMethodEntry(Class<?> cls, String name, String desc, long entry) {
        event("[军火库] WzzNative.setMethodEntry 调用被拦（改指→默认值）");
        return 0L;
    }

    private static void auditClassName(String name) {
        if (name == null) {
            return;
        }
        if (name.startsWith("sun.misc.Unsafe") || name.startsWith("jdk.internal.misc.Unsafe")) {
            log("Unsafe 反射获取（审计）：" + caller() + " → Class.forName(" + name + ")");
        }
    }

    /** MethodHandles.Lookup.defineClass（审计 + 反射转发）。 */
    public static Class<?> lookupDefine(Object lookup, byte[] bytes) {
        // 【第32轮修165】能拦则拦：运行时定义类 → 拦住（返回 null；原来审计后真定义）
        log("[已拦截] 运行时定义类：" + caller() + " → Lookup.defineClass（" + (bytes == null ? 0 : bytes.length) + " bytes）");
        return null;
    }

    /** File.delete（审计 + 转发；严格模式拒绝）。 */
    public static boolean fileDelete(File file) {
        // 【第32轮修165】能拦则拦（选择性）：我方文件（terminalbane/tb_*）被第三方删除 → 拦；其余照旧审计
        String p165 = "";
        try {
            p165 = file == null ? "" : file.getPath().toLowerCase(java.util.Locale.ROOT);
        } catch (Throwable ignored) {
        }
        boolean sens165 = isSensitivePath165(p165);
        log((sens165 ? "[已拦截] " : "文件删除（审计）：") + caller() + " → delete(" + file + ")");
        if (strict || sens165) {
            FILE_BLOCKED.incrementAndGet();
            return false;
        }
        try {
            return file.delete();
        } catch (Throwable t) {
            return false;
        }
    }

    /** File.deleteOnExit（审计 + 转发）。 */
    public static void deleteOnExit(File file) {
        // 【第32轮修165】能拦则拦（选择性）：我方文件 → 拦；其余照旧审计
        String p165 = "";
        try {
            p165 = file == null ? "" : file.getPath().toLowerCase(java.util.Locale.ROOT);
        } catch (Throwable ignored) {
        }
        boolean sens165 = isSensitivePath165(p165);
        log((sens165 ? "[已拦截] " : "文件删除（审计）：") + caller() + " → deleteOnExit(" + file + ")");
        if (strict || sens165) {
            FILE_BLOCKED.incrementAndGet();
            return;
        }
        try {
            file.deleteOnExit();
        } catch (Throwable ignored) {
        }
    }

    /** System.setProperty（审计 + 转发；严格模式拒绝）。 */
    public static String setProperty(String key, String value) {
        // 【第32轮修165】能拦则拦（选择性）：敏感键（terminalbane/java.class.path/java.library.path/javaagent）→ 拦
        boolean sens165 = isSensitiveKey165(key);
        log((sens165 ? "[已拦截] " : "系统属性写（审计）：") + caller() + " → setProperty(" + key + ", " + value + ")");
        if (strict || sens165) {
            return null;
        }
        try {
            return System.setProperty(key, value);
        } catch (Throwable t) {
            return null;
        }
    }

    /** System.clearProperty（审计 + 转发）。 */
    public static String clearProperty(String key) {
        // 【第32轮修165】能拦则拦（选择性）：敏感键 → 拦
        boolean sens165 = isSensitiveKey165(key);
        log((sens165 ? "[已拦截] " : "系统属性写（审计）：") + caller() + " → clearProperty(" + key + ")");
        if (strict || sens165) {
            return null;
        }
        try {
            return System.clearProperty(key);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Process.destroy（审计 + 转发）。 */
    public static void processDestroy(Process process) {
        // 【第32轮修165】能拦则拦：进程销毁 → 拦住
        log("[已拦截] 进程销毁：" + caller() + " → Process.destroy");
    }

    /** Process.destroyForcibly（审计 + 转发）。 */
    public static Process destroyForcibly(Process process) {
        // 【第32轮修165】能拦则拦：进程销毁 → 拦住
        log("[已拦截] 进程销毁：" + caller() + " → Process.destroyForcibly");
        return null;
    }

    /** 【第32轮修166】NIO 删除（Files.delete 的改指包装）：选择性拦（我方文件）。 */
    public static void nioDelete(java.nio.file.Path path) {
        String p166 = path == null ? "" : path.toString().toLowerCase(java.util.Locale.ROOT);
        boolean sens166 = isSensitivePath165(p166);
        log((sens166 ? "[已拦截] " : "文件删除（审计）：") + caller() + " → Files.delete(" + path + ")");
        if (strict || sens166) {
            FILE_BLOCKED.incrementAndGet();
            return;
        }
        try {
            java.nio.file.Files.delete(path);
        } catch (Throwable ignored) {
        }
    }

    /** 【第32轮修166】NIO deleteIfExists（改指包装）：拦时返回 false。 */
    public static boolean nioDeleteIfExists(java.nio.file.Path path) {
        String p166 = path == null ? "" : path.toString().toLowerCase(java.util.Locale.ROOT);
        boolean sens166 = isSensitivePath165(p166);
        log((sens166 ? "[已拦截] " : "文件删除（审计）：") + caller() + " → Files.deleteIfExists(" + path + ")");
        if (strict || sens166) {
            FILE_BLOCKED.incrementAndGet();
            return false;
        }
        try {
            return java.nio.file.Files.deleteIfExists(path);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【第32轮修166】NIO move（改指包装）：源或目标是我方文件 → 拦（原地返回源路径）；否则照常。 */
    public static java.nio.file.Path nioMove(java.nio.file.Path source, java.nio.file.Path target,
                                             java.nio.file.CopyOption[] options) {
        String s166 = source == null ? "" : source.toString().toLowerCase(java.util.Locale.ROOT);
        String t166 = target == null ? "" : target.toString().toLowerCase(java.util.Locale.ROOT);
        boolean sens166 = isSensitivePath165(s166) || isSensitivePath165(t166);
        log((sens166 ? "[已拦截] " : "文件移动（审计）：") + caller() + " → Files.move(" + source + " → " + target + ")");
        if (strict || sens166) {
            FILE_BLOCKED.incrementAndGet();
            return source;
        }
        try {
            return java.nio.file.Files.move(source, target,
                    options == null ? new java.nio.file.CopyOption[0] : options);
        } catch (Throwable t) {
            return source;
        }
    }

    /** 【第32轮修172】Files.newOutputStream（改指包装）：目标是我方文件 → 拦（返回 null）；否则照常。 */
    public static java.io.OutputStream nioNewOutputStream(java.nio.file.Path path,
                                                          java.nio.file.OpenOption[] options) {
        String p172 = path == null ? "" : path.toString().toLowerCase(java.util.Locale.ROOT);
        boolean sens172 = isSensitivePath165(p172);
        log((sens172 ? "[已拦截] " : "文件写入（审计）：") + caller() + " → Files.newOutputStream(" + path + ")");
        if (strict || sens172) {
            FILE_BLOCKED.incrementAndGet();
            return null;
        }
        try {
            return java.nio.file.Files.newOutputStream(path,
                    options == null ? new java.nio.file.OpenOption[0] : options);
        } catch (Throwable t) {
            return null;
        }
    }
    /** 【第32轮修170】ClassLoader.defineClass（改指包装）：一律拦（返回 null）+ 日志。 */
    public static Class<?> tbDefineClass(ClassLoader loader, String name, byte[] b, int off, int len) {
        log("[已拦截] 运行时定义类：" + caller() + " → defineClass(" + name + ")");
        DEFINE_BLOCKED.incrementAndGet();
        return null;
    }
    /** 【第32轮修170】defineClass(…,ProtectionDomain)（改指包装）：一律拦。 */
    public static Class<?> tbDefineClassPD(ClassLoader loader, String name, byte[] b, int off, int len,
                                           java.security.ProtectionDomain pd) {
        log("[已拦截] 运行时定义类：" + caller() + " → defineClass(" + name + "，PD)");
        DEFINE_BLOCKED.incrementAndGet();
        return null;
    }
    /** 【第32轮修170】defineClass(…,ByteBuffer,ProtectionDomain)（改指包装）：一律拦。 */
    public static Class<?> tbDefineClassBB(ClassLoader loader, String name, java.nio.ByteBuffer bb,
                                           java.security.ProtectionDomain pd) {
        log("[已拦截] 运行时定义类：" + caller() + " → defineClass(" + name + "，ByteBuffer)");
        DEFINE_BLOCKED.incrementAndGet();
        return null;
    }
    /** 【第32轮修169】File.renameTo（改指包装）：源或目标是我方文件 → 拦（返回 false）；否则照常。 */
    public static boolean fileRename(File source, File target) {
        String s169 = source == null ? "" : source.getPath().toLowerCase(java.util.Locale.ROOT);
        String t169 = target == null ? "" : target.getPath().toLowerCase(java.util.Locale.ROOT);
        boolean sens169 = isSensitivePath165(s169) || isSensitivePath165(t169);
        log((sens169 ? "[已拦截] " : "文件改名（审计）：") + caller() + " → renameTo(" + source + " → " + target + ")");
        if (strict || sens169) {
            FILE_BLOCKED.incrementAndGet();
            return false;
        }
        try {
            return source.renameTo(target);
        } catch (Throwable t) {
            return false;
        }
    }
    /** 【第32轮修169】Files.write（改指包装）：目标是我方文件 → 拦（原地返回目标路径）；否则照常。 */
    public static java.nio.file.Path nioWrite(java.nio.file.Path path, byte[] bytes,
                                              java.nio.file.OpenOption[] options) {
        String p169 = path == null ? "" : path.toString().toLowerCase(java.util.Locale.ROOT);
        boolean sens169 = isSensitivePath165(p169);
        log((sens169 ? "[已拦截] " : "文件写入（审计）：") + caller() + " → Files.write(" + path + ")");
        if (strict || sens169) {
            FILE_BLOCKED.incrementAndGet();
            return path;
        }
        try {
            return java.nio.file.Files.write(path, bytes,
                    options == null ? new java.nio.file.OpenOption[0] : options);
        } catch (Throwable t) {
            return path;
        }
    }
    /** 【修345-W11】**Files.writeString** 的包装 —— JDK11+ 的写盘通道，1.20.1 跑在 JRE17 上 ⇒ 它**真实存在**，
     *  而原来的 fileGuard 规则只覆盖 Files.write / newOutputStream / delete / move / copy ⇒ 这是一条**漏掉的写通道**
     *  （红队第四轮 W11：对手用老/旁的 IO 通道绕过文件护卫去改我方 jar / 配置 / 状态文件）。
     *  语义与 {@link #nioWrite} 完全一致：敏感路径或 strict ⇒ 拦（返回原路径，不落盘）＋计数＋留证。 */
    public static java.nio.file.Path nioWriteString(java.nio.file.Path path, CharSequence cs,
                                                   java.nio.file.OpenOption[] options) {
        String p345 = path == null ? "" : path.toString().toLowerCase(java.util.Locale.ROOT);
        boolean sens345 = isSensitivePath165(p345);
        log((sens345 ? "[已拦截] " : "文件写入（审计）：") + caller() + " → Files.writeString(" + path + ")");
        if (strict || sens345) {
            FILE_BLOCKED.incrementAndGet();
            return path;
        }
        try {
            // ★注意：agent 侧 build.sh 用 `javac --release 8`（共用源码）⇒ 不能**直接**调 Files.writeString
            //  （JDK11+ API）⇒ 这里走反射：老 JRE 上反射失败就退化为 write(bytes)。
            java.lang.reflect.Method m = java.nio.file.Files.class.getMethod("writeString",
                    java.nio.file.Path.class, CharSequence.class, java.nio.file.OpenOption[].class);
            Object r = m.invoke(null, path, cs,
                    options == null ? new java.nio.file.OpenOption[0] : options);
            return r instanceof java.nio.file.Path ? (java.nio.file.Path) r : path;
        } catch (Throwable t) {
            try {
                if (cs != null) {
                    return java.nio.file.Files.write(path,
                            cs.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                            options == null ? new java.nio.file.OpenOption[0] : options);
                }
            } catch (Throwable t2) {
                // 落到 return path
            }
            return path;
        }
    }

    /** 【第32轮修169】Files.copy（改指包装）：源或目标是我方文件 → 拦（返回目标路径）；否则照常。 */
    public static java.nio.file.Path nioCopy(java.nio.file.Path source, java.nio.file.Path target,
                                             java.nio.file.CopyOption[] options) {
        String s169 = source == null ? "" : source.toString().toLowerCase(java.util.Locale.ROOT);
        String t169 = target == null ? "" : target.toString().toLowerCase(java.util.Locale.ROOT);
        boolean sens169 = isSensitivePath165(s169) || isSensitivePath165(t169);
        log((sens169 ? "[已拦截] " : "文件复制（审计）：") + caller() + " → Files.copy(" + source + " → " + target + ")");
        if (strict || sens169) {
            FILE_BLOCKED.incrementAndGet();
            return target;
        }
        try {
            return java.nio.file.Files.copy(source, target,
                    options == null ? new java.nio.file.CopyOption[0] : options);
        } catch (Throwable t) {
            return target;
        }
    }
    /** 【车45AX · 修546】对练靶豁免（只放 attach 家族）：靶 mod 自救用的
     *  {@code forName("sun.tools.attach.HotSpotVirtualMachine")} 放行；
     *  {@code Unsafe / Runtime / ProcessBuilder} 对靶**依然照拦**。 */
    private static boolean isAttachFamily546(String name) {
        return name != null && (name.startsWith("com.sun.tools.attach.") || name.startsWith("sun.tools.attach"));
    }

    /** 【车45AX · 修546】调用者是否“对练靶”（与 agent 的 {@code drillTargets} 同口径的最小集合）。 */
    private static boolean isDrillCaller546() {
        try {
            String c = caller();
            return c != null && (c.contains("com.wzz.forever_love_sword") || c.contains("net.mcreator.echoesoflegend"));
        } catch (Throwable t) {
            return false;
        }
    }

    // ==================================================================================
    // 【修627 · A3 补口】Unsafe 的「枚举式获取」通道
    //
    // 病根（2026-10-27 逆向永爱之刃 2.6 实证，UnsafeUtil.<clinit>）：
    //   for (Field f : Unsafe.class.getDeclaredFields())
    //       if (f.getType() == Unsafe.class) { f.setAccessible(true); unsafe = (Unsafe) f.get(null); break; }
    //
    // 这条路径**完全绕开**我们已有的三道闸：
    //   ① forName("sun.misc.Unsafe")      —— 它用 **class 字面量**，不调 forName；
    //   ② field:sun/misc/Unsafe|theUnsafe —— 它用 **getDeclaredFields() 枚举**，不按名取；
    //   ③ Unsafe.getUnsafe()              —— 它从不调这个方法。
    //
    // 后果：一旦拿到 Unsafe 实例，putAddress/putInt 可以直接改内存（永爱 killGame 就靠
    //   Unsafe.putAddress(固定地址, 值) 硬自毁，连 kill -9 都来不及走）。
    //
    // 刀法：拦「对 Unsafe 家族做**反射枚举/取字段**」这一类调用（不点名任何 mod）：
    //   Class.getDeclaredFields / getDeclaredField / getFields / getField
    //   —— 判据是 **接收者 Class 是 Unsafe 家族**（运行时用 Class 对象判，不靠字符串）。
    // 只拦第三方类（@third），我方 UnsafeKit / KlassPtr 自己的取用走的是**已加载类**路径，不受影响。
    // ==================================================================================

    /** Unsafe 家族（sun.misc / jdk.internal.misc）。判据用 Class 对象，不依赖调用方写什么字符串。 */
    private static boolean isUnsafeFamily(Class<?> c) {
        if (c == null) {
            return false;
        }
        String n = c.getName();
        return "sun.misc.Unsafe".equals(n) || "jdk.internal.misc.Unsafe".equals(n);
    }

    /** 反射枚举/取字段（返回 Field[] 或 Field）—— 对 Unsafe 家族一律拒绝。 */
    public static java.lang.reflect.Field[] tbDeclaredFields(Class<?> c) {
        if (isUnsafeFamily(c)) {
            UNSAFE_ENUM_BLOCKED.incrementAndGet();
            log("[已拦截] Unsafe 反射枚举：" + caller() + " → " + (c == null ? "?" : c.getName()) + ".getDeclaredFields()");
            event("已拦截 Unsafe 枚举 ← " + caller());
            return new java.lang.reflect.Field[0];
        }
        return c.getDeclaredFields();
    }

    /** getDeclaredField —— 对 Unsafe 家族一律抛 NoSuchFieldException（等价于"字段不存在"）。 */
    public static java.lang.reflect.Field tbDeclaredField(Class<?> c, String name) throws NoSuchFieldException {
        if (isUnsafeFamily(c)) {
            UNSAFE_ENUM_BLOCKED.incrementAndGet();
            log("[已拦截] Unsafe 反射取字段：" + caller() + " → " + (c == null ? "?" : c.getName()) + ".getDeclaredField(" + name + ")");
            event("已拦截 Unsafe 取字段 ← " + caller());
            throw new NoSuchFieldException(String.valueOf(name));
        }
        return c.getDeclaredField(name);
    }

    /** getFields（含继承的 public）—— 同样拒绝。 */
    public static java.lang.reflect.Field[] tbFields(Class<?> c) {
        if (isUnsafeFamily(c)) {
            UNSAFE_ENUM_BLOCKED.incrementAndGet();
            log("[已拦截] Unsafe 反射枚举：" + caller() + " → " + (c == null ? "?" : c.getName()) + ".getFields()");
            return new java.lang.reflect.Field[0];
        }
        return c.getFields();
    }

    /** getField —— 同样抛。 */
    public static java.lang.reflect.Field tbField(Class<?> c, String name) throws NoSuchFieldException {
        if (isUnsafeFamily(c)) {
            UNSAFE_ENUM_BLOCKED.incrementAndGet();
            log("[已拦截] Unsafe 反射取字段：" + caller() + " → " + (c == null ? "?" : c.getName()) + ".getField(" + name + ")");
            throw new NoSuchFieldException(String.valueOf(name));
        }
        return c.getField(name);
    }

    /** 【修627】Unsafe 枚举式获取被拦次数（体检行用）。 */
    public static final java.util.concurrent.atomic.AtomicInteger UNSAFE_ENUM_BLOCKED =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 【修627】危险反射目标（forName 直接拦；动态字符串也拦得住）。 */
    private static boolean isDangerousReflectTarget165(String name) {
        if (name == null) {
            return false;
        }
        return "java.lang.Runtime".equals(name) || "java.lang.ProcessBuilder".equals(name)
                || "sun.misc.Unsafe".equals(name) || "jdk.internal.misc.Unsafe".equals(name)
                || "com.sun.tools.attach.VirtualMachine".equals(name)
                || "sun.tools.attach.HotSpotVirtualMachine".equals(name)
                || name.startsWith("com.sun.tools.attach.");
    }

    /** 【第32轮修165】敏感路径（我方文件被第三方删除 → 拦）。 */
    private static boolean isSensitivePath165(String lowerPath) {
        return lowerPath.contains("terminalbane") || lowerPath.contains("tb_dump")
                || lowerPath.contains("tb_game_ready") || lowerPath.contains("tb_integrity");
    }

    /** 【第32轮修165】敏感系统属性键。 */
    private static boolean isSensitiveKey165(String key) {
        if (key == null) {
            return false;
        }
        String k = key.toLowerCase(java.util.Locale.ROOT);
        return k.contains("terminalbane") || k.equals("java.class.path") || k.equals("java.library.path")
                || k.startsWith("javaagent");
    }

    /** 【第32轮修173】拦截计数（供体检 [拦截] 行展示）：文件面拦下次数 / 类定义拦下次数。 */
    public static final java.util.concurrent.atomic.AtomicInteger FILE_BLOCKED =
            new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicInteger DEFINE_BLOCKED =
            new java.util.concurrent.atomic.AtomicInteger();
    private static String safeJoin(String[] arr) {
        try {
            return arr == null ? "null" : String.join(" ", arr);
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 同一调用者的高频事件节流：10 秒窗口内只放行一条。
     *  @return null=本窗口内已放过（吞掉本条）；非 null=放行（返回补报后缀，可为空串） */
    private static String throttle(String key) {
        try {
            long now = (System.nanoTime() / 1_000_000L); // 【车45EY ·修615】单调源：墙钟跳变不再让节流窗口瞬间失效
            long[] st = THROTTLE.get(key);
            if (st == null) {
                long[] fresh = new long[]{0L, 0L};
                long[] prev = THROTTLE.putIfAbsent(key, fresh);
                st = (prev != null) ? prev : fresh;
            }
            synchronized (st) {
                if (now - st[0] >= 10_000L) {
                    String extra = st[1] > 0 ? "（近10秒同类 x" + st[1] + "，已省）" : "";
                    st[0] = now;
                    st[1] = 0;
                    return extra;
                }
                st[1]++;
                return null;
            }
        } catch (Throwable t) {
            return ""; // 节流出问题时放行，宁可多一条日志
        }
    }

    /** 当前调用者（对手类），形如 a.b.C#method（跳过本类自己的帧）。 */
    private static String caller() {
        try {
            StackTraceElement[] st = com.terminalbane.core.BaneModRegistry.snapshotStack();
            for (int i = 1; i < st.length && i < 8; i++) {
                String cls = st[i].getClassName();
                if (!cls.startsWith("com.terminalbane.")) {
                    return cls + "#" + st[i].getMethodName();
                }
            }
        } catch (Throwable ignored) {
        }
        return "?";
    }

    // ================= 【修626-H · 2026-10-11】线程池面：哑火池 + 提交丢弃 =================
    //
    // 为什么要有这一段（用户要求：「监控到线程就掐」，池化那条路是缺口）：
    //   · 【修626-E】已能把第三方类里**直接写的** Thread.start() 改成 Hooks.start；但
    //     `Executors.newX()` / `pool.execute(...)` 起的线程，Thread.start() 是在 **JDK 内部**
    //     （ThreadPoolExecutor.addWorker）调的，我们改不到 ⇒ 对手只要走池子，线程照起。
    //   · 现成的「线程池守卫」是 NEUTER（让 Executors.newX 返回 null）⇒ 会把对方 API 打成 NPE，
    //     这也是它当初被 interfereRules 总闸关掉的原因之一。
    //
    // 本段的做法：**哑火池**（永不建线程的标准接口实现）+ **提交丢弃**（返回已完成 Future，不返回 null）
    //   ⇒ 对手拿到的池"存在但永不工作"，既不建线程，也不违反 API 契约。
    // 开关纪律：① 只由 agent 在 **/mods/ 来源**的第三方类上改写调用点（见 AgentConfig.THREAD_FACE_POOL_BLOCKS）；
    //           ② 拆弹文件里出现 `nointerrupt` ⇒ 全部放行（原样执行），一键停手。

    /** 【修626-H】已完成 Future（哑火池的返回值，避免 null 引发对方 NPE）。 */
    private static final class DoneFuture<V> implements java.util.concurrent.ScheduledFuture<V> {
        private final V value;
        DoneFuture(V value) {
            this.value = value;
        }
        @Override public long getDelay(java.util.concurrent.TimeUnit unit) { return 0L; }
        @Override public int compareTo(java.util.concurrent.Delayed o) { return 0; }
        @Override public boolean cancel(boolean mayInterruptIfRunning) { return false; }
        @Override public boolean isCancelled() { return false; }
        @Override public boolean isDone() { return true; }
        @Override public V get() { return value; }
        @Override public V get(long timeout, java.util.concurrent.TimeUnit unit) { return value; }
    }

    /** 【修626-H】**哑火线程池**：标准 ScheduledExecutorService，**永不创建线程**、任务直接丢弃、返回值全部"已完成"。 */
    private static final class DeadPool implements java.util.concurrent.ScheduledExecutorService {
        static final DeadPool INSTANCE = new DeadPool();
        private final java.util.concurrent.atomic.AtomicLong dropped = new java.util.concurrent.atomic.AtomicLong();

        private <T> java.util.concurrent.Future<T> done(T v) {
            dropped.incrementAndGet();
            return new DoneFuture<T>(v);
        }

        /** schedule* 系列要返回 ScheduledFuture（Future 不是它的子类型，必须单独给一个助手）。 */
        private <V> java.util.concurrent.ScheduledFuture<V> doneSched(V v) {
            dropped.incrementAndGet();
            return new DoneFuture<V>(v);
        }

        @Override public void execute(Runnable command) { done(null); }
        @Override public void shutdown() { }
        @Override public java.util.List<Runnable> shutdownNow() { return new java.util.ArrayList<Runnable>(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long timeout, java.util.concurrent.TimeUnit unit) { return true; }
        @Override public <T> java.util.concurrent.Future<T> submit(java.util.concurrent.Callable<T> task) { return done(null); }
        @Override public <T> java.util.concurrent.Future<T> submit(Runnable task, T result) { return done(result); }
        @Override public java.util.concurrent.Future<?> submit(Runnable task) { return done(null); }
        @Override public <T> java.util.List<java.util.concurrent.Future<T>> invokeAll(
                java.util.Collection<? extends java.util.concurrent.Callable<T>> tasks) {
            java.util.List<java.util.concurrent.Future<T>> out = new java.util.ArrayList<java.util.concurrent.Future<T>>();
            for (int i = 0; tasks != null && i < tasks.size(); i++) {
                out.add(done(null));
            }
            return out;
        }
        @Override public <T> java.util.List<java.util.concurrent.Future<T>> invokeAll(
                java.util.Collection<? extends java.util.concurrent.Callable<T>> tasks, long timeout,
                java.util.concurrent.TimeUnit unit) {
            return invokeAll(tasks);
        }
        @Override public <T> T invokeAny(java.util.Collection<? extends java.util.concurrent.Callable<T>> tasks) {
            dropped.incrementAndGet();
            return null;
        }
        @Override public <T> T invokeAny(java.util.Collection<? extends java.util.concurrent.Callable<T>> tasks,
                long timeout, java.util.concurrent.TimeUnit unit) {
            return invokeAny(tasks);
        }
        @Override public java.util.concurrent.ScheduledFuture<?> schedule(Runnable command, long delay,
                java.util.concurrent.TimeUnit unit) {
            return doneSched(null);
        }
        @Override public <V> java.util.concurrent.ScheduledFuture<V> schedule(java.util.concurrent.Callable<V> callable,
                long delay, java.util.concurrent.TimeUnit unit) {
            return doneSched(null);
        }
        @Override public java.util.concurrent.ScheduledFuture<?> scheduleAtFixedRate(Runnable command,
                long initialDelay, long period, java.util.concurrent.TimeUnit unit) {
            return doneSched(null);
        }
        @Override public java.util.concurrent.ScheduledFuture<?> scheduleWithFixedDelay(Runnable command,
                long initialDelay, long delay, java.util.concurrent.TimeUnit unit) {
            return doneSched(null);
        }
    }

    /** 是否已"全部打断停手"（拆弹文件里有 nointerrupt）⇒ 池化也一并放行。 */
    private static boolean poolDisarmed() {
        try {
            return ActionLedger.disarmAll();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【修626-H】Executors.new*（无参）→ 哑火池。 */
    public static java.util.concurrent.ScheduledExecutorService tbDeadPool() {
        ActionLedger.record("poolMute", "Executors.new*（无参）⇒ 哑火池（永不建线程）");
        return DeadPool.INSTANCE;
    }

    /** 【修626-H】Executors.new*（带容量/并行度参数）→ 哑火池。 */
    public static java.util.concurrent.ScheduledExecutorService tbDeadPool(int arg) {
        ActionLedger.record("poolMute", "Executors.new*(" + arg + ") ⇒ 哑火池（永不建线程）");
        return DeadPool.INSTANCE;
    }

    /** 【修626-H】Executor.execute(Runnable)：丢弃任务（不建线程）；拆弹时原样执行。 */
    public static void tbPoolExecute(java.util.concurrent.Executor pool, Runnable task) {
        if (poolDisarmed()) {
            if (pool != null && task != null) {
                try {
                    pool.execute(task);
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        ActionLedger.record("poolMute", "execute 丢弃（池=" + name(pool) + "）");
    }

    /** 【修626-H】ExecutorService.submit(Runnable)：丢弃 + 返回已完成 Future（不返回 null）。 */
    public static java.util.concurrent.Future<?> tbPoolSubmitR(java.util.concurrent.ExecutorService pool, Runnable task) {
        if (poolDisarmed()) {
            if (pool != null && task != null) {
                try {
                    return pool.submit(task);
                } catch (Throwable ignored) {
                }
            }
            return new DoneFuture<Object>(null);
        }
        ActionLedger.record("poolMute", "submit(Runnable) 丢弃（池=" + name(pool) + "）");
        return new DoneFuture<Object>(null);
    }

    /** 【修626-H】ExecutorService.submit(Callable)：丢弃 + 返回已完成 Future（值为 null）。 */
    public static java.util.concurrent.Future<?> tbPoolSubmitC(java.util.concurrent.ExecutorService pool,
            java.util.concurrent.Callable<?> task) {
        if (poolDisarmed()) {
            if (pool != null && task != null) {
                try {
                    return pool.submit(task);
                } catch (Throwable ignored) {
                }
            }
            return new DoneFuture<Object>(null);
        }
        ActionLedger.record("poolMute", "submit(Callable) 丢弃（池=" + name(pool) + "）");
        return new DoneFuture<Object>(null);
    }

    /** 【修626-H】ScheduledExecutorService.schedule(Runnable,…)：丢弃 + 返回已完成 ScheduledFuture。 */
    public static java.util.concurrent.ScheduledFuture<?> tbPoolScheduleR(
            java.util.concurrent.ScheduledExecutorService pool, Runnable task, long delay,
            java.util.concurrent.TimeUnit unit) {
        if (poolDisarmed()) {
            if (pool != null && task != null) {
                try {
                    return pool.schedule(task, delay, unit);
                } catch (Throwable ignored) {
                }
            }
        } else {
            ActionLedger.record("poolMute", "schedule(Runnable) 丢弃（池=" + name(pool) + "）");
        }
        return new DoneFuture<Object>(null);
    }

    /** 【修626-H】ScheduledExecutorService.schedule(Callable,…)：丢弃 + 返回已完成 ScheduledFuture。 */
    public static java.util.concurrent.ScheduledFuture<?> tbPoolScheduleC(
            java.util.concurrent.ScheduledExecutorService pool, java.util.concurrent.Callable<?> task,
            long delay, java.util.concurrent.TimeUnit unit) {
        if (poolDisarmed()) {
            if (pool != null && task != null) {
                try {
                    return pool.schedule(task, delay, unit);
                } catch (Throwable ignored) {
                }
            }
        } else {
            ActionLedger.record("poolMute", "schedule(Callable) 丢弃（池=" + name(pool) + "）");
        }
        return new DoneFuture<Object>(null);
    }

    /** 【修626-H】scheduleAtFixedRate：丢弃 + 返回已完成 ScheduledFuture（**绝不建周期线程**）。 */
    public static java.util.concurrent.ScheduledFuture<?> tbPoolScheduleRate(
            java.util.concurrent.ScheduledExecutorService pool, Runnable task, long initialDelay, long period,
            java.util.concurrent.TimeUnit unit) {
        if (poolDisarmed()) {
            if (pool != null && task != null) {
                try {
                    return pool.scheduleAtFixedRate(task, initialDelay, period, unit);
                } catch (Throwable ignored) {
                }
            }
        } else {
            ActionLedger.record("poolMute", "scheduleAtFixedRate 丢弃（池=" + name(pool) + "）");
        }
        return new DoneFuture<Object>(null);
    }

    /** 【修626-H】scheduleWithFixedDelay：丢弃 + 返回已完成 ScheduledFuture。 */
    public static java.util.concurrent.ScheduledFuture<?> tbPoolScheduleDelay(
            java.util.concurrent.ScheduledExecutorService pool, Runnable task, long initialDelay, long delay,
            java.util.concurrent.TimeUnit unit) {
        if (poolDisarmed()) {
            if (pool != null && task != null) {
                try {
                    return pool.scheduleWithFixedDelay(task, initialDelay, delay, unit);
                } catch (Throwable ignored) {
                }
            }
        } else {
            ActionLedger.record("poolMute", "scheduleWithFixedDelay 丢弃（池=" + name(pool) + "）");
        }
        return new DoneFuture<Object>(null);
    }

    /** 【修626-H】ForkJoinPool.execute(ForkJoinTask)：丢弃（不建工作线程）。
     *  <p>诚实边界：{@code ForkJoinPool.invoke/submit} 需要返回任务结果，丢弃只能返 null ⇒ 可能把对方打成 NPE，
     *  故**本版不纳入**（沿用既有 NEUTER 规则留给点名范围）。 */
    public static void tbForkExecute(java.util.concurrent.ForkJoinPool pool, java.util.concurrent.ForkJoinTask<?> task) {
        if (poolDisarmed()) {
            if (pool != null && task != null) {
                try {
                    pool.execute(task);
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        ActionLedger.record("poolMute", "ForkJoinPool.execute 丢弃（池=" + name(pool) + "）");
    }

    // ==================================================================
    // 【CR88b · 底层手段 A2】字段写闸：点名对手的 Field.set* 调用点被 agent 改指到这里。
    // 白名单 = 只有非 com.terminalbane.* 的字段放行；写我方配置字段一律拒绝并留痕。
    // 本类必须自包含（只依赖 java.*）——所以判据直接写在这里。
    // ==================================================================
    private static final java.util.concurrent.atomic.AtomicLong FW_BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【CR88f · A-5】两份 HookBridge 共享的全局计数（系统属性跨类加载器可见）。 */
    private static final String FW_BLOCKED_PROP = "terminalbane.fw.blocked";
    private static final Object FW_LOCK = new Object();
    /** 【CR88c】字段写闸日志节流（对手循环写时不能每写一次都刷日志/事件环）。 */
    private static final java.util.concurrent.atomic.AtomicLong FW_LAST_LOG =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【CR88b】被字段写闸拒绝的反射写次数（供自证行）。 */
    public static long fwBlockedCount() {
        long local = FW_BLOCKED.get();
        try {
            long shared = Long.parseLong(System.getProperty(FW_BLOCKED_PROP, "0"));
            return Math.max(local, shared);
        } catch (Throwable ignored) {
            return local;
        }
    }

    /** 【CR88f · A-5】跨副本计数：系统属性是同一 JVM 内两个 HookBridge 副本共享的。 */
    private static void bumpBlocked() {
        FW_BLOCKED.incrementAndGet();
        try {
            synchronized (FW_LOCK) {
                long v = Long.parseLong(System.getProperty(FW_BLOCKED_PROP, "0"));
                System.setProperty(FW_BLOCKED_PROP, Long.toString(v + 1L));
            }
        } catch (Throwable ignored) {
            /* 允许：属性写入失败时至少本地计数还在 */
        }
    }

    /** 是否是我方字段（写它 = 越权；第三方没有写我方开关的合法身份）。 */
    private static boolean fwOurs(Field f) {
        try {
            if (f == null) {
                return false;
            }
            Class<?> d = f.getDeclaringClass();
            String n = d == null ? "" : d.getName();
            return n != null && n.startsWith("com.terminalbane.");
        } catch (Throwable ignored) {
            return true; // 【CR88c】判不出归属时 fail-closed：宁可不写，也不放行写我方字段
        }
    }

    private static boolean fwBlock(Field f, String what) {
        if (!fwOurs(f)) {
            return false;
        }
        bumpBlocked();
        long now = System.currentTimeMillis();
        long last = FW_LAST_LOG.get();
        if (now - last > 5000L && FW_LAST_LOG.compareAndSet(last, now)) {
            String msg = "已拒绝第三方反射写我方字段：" + what + " ← " + caller();
            log(msg);
            event(msg);
        }
        return true;
    }

    public static void fwFieldSet(Field f, Object obj, Object value) throws IllegalAccessException {
        if (fwBlock(f, "Field.set")) {
            return;
        }
        f.set(obj, value);
    }

    public static void fwFieldSetBoolean(Field f, Object obj, boolean v) throws IllegalAccessException {
        if (fwBlock(f, "Field.setBoolean")) {
            return;
        }
        f.setBoolean(obj, v);
    }

    public static void fwFieldSetInt(Field f, Object obj, int v) throws IllegalAccessException {
        if (fwBlock(f, "Field.setInt")) {
            return;
        }
        f.setInt(obj, v);
    }

    public static void fwFieldSetLong(Field f, Object obj, long v) throws IllegalAccessException {
        if (fwBlock(f, "Field.setLong")) {
            return;
        }
        f.setLong(obj, v);
    }

    public static void fwFieldSetFloat(Field f, Object obj, float v) throws IllegalAccessException {
        if (fwBlock(f, "Field.setFloat")) {
            return;
        }
        f.setFloat(obj, v);
    }

    public static void fwFieldSetDouble(Field f, Object obj, double v) throws IllegalAccessException {
        if (fwBlock(f, "Field.setDouble")) {
            return;
        }
        f.setDouble(obj, v);
    }

    public static void fwFieldSetShort(Field f, Object obj, short v) throws IllegalAccessException {
        if (fwBlock(f, "Field.setShort")) {
            return;
        }
        f.setShort(obj, v);
    }

    public static void fwFieldSetByte(Field f, Object obj, byte v) throws IllegalAccessException {
        if (fwBlock(f, "Field.setByte")) {
            return;
        }
        f.setByte(obj, v);
    }

    public static void fwFieldSetChar(Field f, Object obj, char v) throws IllegalAccessException {
        if (fwBlock(f, "Field.setChar")) {
            return;
        }
        f.setChar(obj, v);
    }

    // ==================================================================
    // 【CR88c · 底层手段 A1】真实字段读/写桥：破永爱 FieldHandler 的读重定向。
    // 它把 GETFIELD 改成 FieldHandler.getField(obj,name)，返回 ProtectedNonNullList/空值等伪装；
    // 我们直接反射读真字段。setField 同路：写我方字段拒绝，其它原样转调。
    // ==================================================================
    private static final java.util.concurrent.atomic.AtomicLong FW_REAL_GET =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong FW_REAL_SET =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【CR88c】真实读/写桥的调用计数（供自证行）。 */
    public static long fwRealGetCount() {
        return FW_REAL_GET.get();
    }

    public static long fwRealSetCount() {
        return FW_REAL_SET.get();
    }

    /** 沿继承链找字段（找不到返回 null，不抛）。 */
    private static Field fwFindField(Class<?> c, String name) {
        try {
            for (Class<?> q = c; q != null && q != Object.class; q = q.getSuperclass()) {
                try {
                    return q.getDeclaredField(name);
                } catch (NoSuchFieldException ignored) {
                    // 继续沿父类找
                }
            }
        } catch (Throwable ignored) {
            // 反射面异常按"找不到"处理（调用方返回 null）
        }
        return null;
    }

    /** 【CR88c · A1】永爱 FieldHandler.getField 的落点：真实字段直读。 */
    public static Object fwRealGet(Object obj, String name) {
        if (obj == null || name == null) {
            return null;
        }
        try {
            Field f = fwFindField(obj.getClass(), name);
            if (f == null) {
                return null;
            }
            f.setAccessible(true);
            long n = FW_REAL_GET.incrementAndGet();
            if (n <= 20L) {
                log("真实读字段：" + obj.getClass().getName() + "#" + name + " ← " + caller());
            }
            return f.get(obj);
        } catch (Throwable t) {
            log("真实读字段失败：" + name + " ← " + caller() + "：" + t.getClass().getSimpleName());
            return null;
        }
    }

    /** 【CR88c · A2 补强】永爱 FieldHandler.setField 的落点：写我方字段拒绝，其它原样写。 */
    public static void fwRealSet(Object obj, String name, Object value) {
        if (obj == null || name == null) {
            return;
        }
        try {
            Field f = fwFindField(obj.getClass(), name);
            if (f == null) {
                return;
            }
            if (fwBlock(f, "FieldHandler.setField(" + name + ")")) {
                return;
            }
            f.setAccessible(true);
            f.set(obj, value);
            long n = FW_REAL_SET.incrementAndGet();
            if (n <= 20L) {
                log("真实写字段：" + obj.getClass().getName() + "#" + name + " ← " + caller());
            }
        } catch (Throwable t) {
            log("真实写字段失败：" + name + " ← " + caller() + "：" + t.getClass().getSimpleName());
        }
    }

    private static String name(Object o) {
        try {
            return o == null ? "null" : o.getClass().getName();
        } catch (Throwable ignored) {
            return "?";
        }
    }
}
