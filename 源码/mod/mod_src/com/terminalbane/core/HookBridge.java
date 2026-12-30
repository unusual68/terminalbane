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

    /** 原生层拦截开关（mod 侧按配置推送）。 */
    public static void setNativeDeny(boolean v) {
        if (!trustedConfigCaller()) {
            denyConfig("setNativeDeny(" + v + ")");
            return;
        }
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
     * <p>实战：第三方事件总线每 5 秒摘我方监听器 ⇒ 免死/免伤/防清包全哑火（修252 三案一因）。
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
        return NativeLoadPathPolicy.isWritableLibPath(path);
    }


    // ---- 配置入口（mod 直接调用） ----

    /** 【审查修复 · P1-01】配置入口只接受我方命名空间调用者（与 mod_core 影子同语义）。 */
    private static boolean trustedConfigCaller() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            String self = HookBridge.class.getName();
            for (int i = 1; i < st.length && i < 16; i++) {
                String cn = st[i].getClassName();
                if (cn == null) {
                    continue;
                }
                if (self.equals(cn)) {
                    continue;   // 【审查修复 · P1-01b】跳过 HookBridge 自身帧：
                                //   原实现从 i=1 起扫，第一帧就是 setter 自己（com.terminalbane.*）⇒ 判据恒真。
                }
                if (cn.startsWith("com.terminalbane.")) {
                    return true;
                }
                if (cn.startsWith("java.") || cn.startsWith("jdk.") || cn.startsWith("sun.")
                        || cn.startsWith("org.spongepowered.")) {
                    continue;
                }
                return false;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void denyConfig(String what) {
        try {
            logBlocked("[已拦截] 第三方改 HookBridge 开关：" + what + " ← " + caller());
            event("已拦截 第三方改开关 " + what);
        } catch (Throwable ignored) {
        }
    }

    public static void setSwitches(boolean exitGuard, boolean threadBlock, boolean threadMark, boolean strict) {
        if (!trustedConfigCaller()) {
            denyConfig("setSwitches");
            return;
        }
        HookBridge.exitGuard = exitGuard;
        HookBridge.threadBlock = threadBlock;
        HookBridge.threadMark = threadMark;
        HookBridge.strict = strict;
    }

    public static void setStrict(boolean v) {
        if (!trustedConfigCaller()) {
            denyConfig("setStrict(" + v + ")");
            return;
        }
        strict = v;
    }

    public static void setThreadBlock(boolean v) {
        if (!trustedConfigCaller()) {
            denyConfig("setThreadBlock(" + v + ")");
            return;
        }
        threadBlock = v;
    }

    public static void setThreadMark(boolean v) {
        if (!trustedConfigCaller()) {
            denyConfig("setThreadMark(" + v + ")");
            return;
        }
        threadMark = v;
    }

    public static void setExitGuard(boolean v) {
        if (!trustedConfigCaller()) {
            denyConfig("setExitGuard(" + v + ")");
            return;
        }
        exitGuard = v;
    }

    public static void setLogFile(String path) {
        if (!trustedConfigCaller()) {
            denyConfig("setLogFile");
            return;
        }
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

    /** 【降噪】拦截日志按「同调用点」5 秒一条 + 计数：同一段日志不再每 tick 刷屏。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, long[]> BLOCK_LOG =
            new java.util.concurrent.ConcurrentHashMap<String, long[]>();
    private static final Object BLOCK_LOG_LOCK = new Object();
    private static final int MAX_BLOCK_LOG_KEYS = 256;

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

    /** 【降噪】拦截日志：同一调用点 5 秒内只出一条，并附上窗口内被省掉的条数。 */
    private static void logBlocked(String msg) {
        try {
            long now = System.nanoTime() / 1_000_000L;
            long[] st;
            synchronized (BLOCK_LOG_LOCK) {
                if (!BLOCK_LOG.containsKey(msg) && BLOCK_LOG.size() >= MAX_BLOCK_LOG_KEYS) {
                    BLOCK_LOG.clear();
                }
                st = BLOCK_LOG.computeIfAbsent(msg, k -> new long[]{0L, 0L});
            }
            synchronized (st) {
                if (now - st[0] >= 5_000L) {
                    String extra = st[1] > 0 ? "（同调用点 5s 内 x" + st[1] + "，已省）" : "";
                    st[0] = now;
                    st[1] = 0L;
                    log(msg + extra);
                } else {
                    st[1]++;
                }
            }
        } catch (Throwable t) {
            log(msg); // 节流本身出错时宁可多一条，不吞拦截事实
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
        logBlocked("[已拦截] Native 加载：" + caller() + " → System.load(" + path + ")");
    }

    /** System.loadLibrary（审计 + 转发；严格模式拒绝）。 */
    public static void nativeLoadLib(String lib) {
        // 【第32轮修165】能拦则拦：Native 加载 → 一律拦住
        com.terminalbane.core.NativeProbe.noteLib(lib); // 【修459】.so 加载探针（计数 + 调用栈落盘）
        logBlocked("[已拦截] Native 加载：" + caller() + " → System.loadLibrary(" + lib + ")");
    }

    /** Runtime.exec(String)（审计 + 转发；严格模式拒绝）。 */
    public static Process exec(Runtime runtime, String command) {
        // 【第32轮修165】能拦则拦：进程执行 → 一律拦住（原来只在 strict 下拦）
        logBlocked("[已拦截] 进程执行：" + caller() + " → exec(" + command + ")");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** 【修262】Runtime.exec(String, String[])（多参重载补全——修165 只拦了 2/5 重载）。 */
    public static Process execEnv(Runtime runtime, String command, String[] envp) {
        logBlocked("[已拦截] 进程执行：" + caller() + " → exec(" + command + ", env)");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** 【修262】Runtime.exec(String, String[], File)（多参重载补全）。 */
    public static Process execEnvDir(Runtime runtime, String command, String[] envp, java.io.File dir) {
        logBlocked("[已拦截] 进程执行：" + caller() + " → exec(" + command + ", env, " + dir + ")");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** 【修262】Runtime.exec(String[], String[])（多参重载补全）。 */
    public static Process execAEnv(Runtime runtime, String[] command, String[] envp) {
        logBlocked("[已拦截] 进程执行：" + caller() + " → execA(" + safeJoin(command) + ", env)");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** 【修262】Runtime.exec(String[], String[], File)（多参重载补全）。 */
    public static Process execAEnvDir(Runtime runtime, String[] command, String[] envp, java.io.File dir) {
        logBlocked("[已拦截] 进程执行：" + caller() + " → execA(" + safeJoin(command) + ", env, " + dir + ")");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** 【修262】进程执行拦截计数（供体检 [拦截] 行展示：原生注入 外部注入器 链的战果）。 */
    public static final java.util.concurrent.atomic.AtomicInteger PROC_BLOCKED =
            new java.util.concurrent.atomic.AtomicInteger();

    /** Runtime.exec(String[])（审计 + 转发；严格模式拒绝）。 */
    public static Process execA(Runtime runtime, String[] command) {
        // 【第32轮修165】能拦则拦：进程执行 → 一律拦住
        logBlocked("[已拦截] 进程执行：" + caller() + " → execA(" + safeJoin(command) + ")");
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
        // 【修262】+战果计数（外部注入器 --add-agent 原生注入链走的正是 ProcessBuilder.start——主战场）
        logBlocked("[已拦截] 进程执行：" + caller() + " → ProcessBuilder.start(" + cmd + ")");
        PROC_BLOCKED.incrementAndGet();
        return null;
    }

    /** Thread.setContextClassLoader（审计 + 转发）。 */
    public static void setTCCL(Thread thread, ClassLoader loader) {
        // 【第32轮修165】能拦则拦：上下文类加载器劫持 → 拦住（不再审计后转发）
        logBlocked("[已拦截] ClassLoader 设置：" + caller() + " → setContextClassLoader(" + (loader == null ? "null" : loader.getClass().getName()) + ")");
    }

    /** Class.forName(String)（审计 Unsafe 获取 + 转发）。 */
    public static Class<?> forName(String name) throws ClassNotFoundException {
        auditClassName(name);
        // 【第32轮修176】我方命名空间：第三方 forName 一律拒绝（自家代码例外）
        if (name != null && name.startsWith("com.terminalbane") && !caller().contains("com.terminalbane")) {
            logBlocked("[已拦截] 反射类获取（我方命名空间）：" + caller() + " → forName(" + name + ")");
            throw new ClassNotFoundException(name);
        }
        // 【修1242】盟友豁免：盟友 mod 取 Unsafe/Runtime/ProcessBuilder 等危险类时放行
        //   （氪金萝莉走 Class.forName("sun.misc.Unsafe") 取 Unsafe 的现实路径；非盟友行为不变）。
        if (isDangerousReflectTarget165(name) && !(isAttachFamily546(name) && isDrillCaller546())
                && !unsafeAllowedForCaller()) {
            logBlocked("[已拦截] 反射类获取（危险类）：" + caller() + " → forName(" + name + ")");
            throw new ClassNotFoundException(name);
        } else if (isDangerousReflectTarget165(name)) {
            log("[修546/1242 豁免] 放行盟友/attach：forName(" + name + ") ← " + caller());
        }
        return Class.forName(name);
    }

    /** Class.forName(String, boolean, ClassLoader)（审计 + 转发）。 */
    public static Class<?> forName3(String name, boolean initialize, ClassLoader loader) throws ClassNotFoundException {
        auditClassName(name);
        // 【第32轮修176】我方命名空间：第三方 forName3 一律拒绝（自家代码例外）
        if (name != null && name.startsWith("com.terminalbane") && !caller().contains("com.terminalbane")) {
            logBlocked("[已拦截] 反射类获取（我方命名空间）：" + caller() + " → forName3(" + name + ")");
            throw new ClassNotFoundException(name);
        }
        // 【修1242】盟友豁免（同 forName）。
        if (isDangerousReflectTarget165(name) && !(isAttachFamily546(name) && isDrillCaller546())
                && !unsafeAllowedForCaller()) {
            logBlocked("[已拦截] 反射类获取（危险类）：" + caller() + " → forName3(" + name + ")");
            throw new ClassNotFoundException(name);
        } else if (isDangerousReflectTarget165(name)) {
            log("[修546/1242 豁免] 放行盟友/attach：forName3(" + name + ") ← " + caller());
        }
        return Class.forName(name, initialize, loader);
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
        logBlocked("[已拦截] 运行时定义类：" + caller() + " → Lookup.defineClass（" + (bytes == null ? 0 : bytes.length) + " bytes）");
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
        logBlocked("[已拦截] 进程销毁：" + caller() + " → Process.destroy");
    }

    /** Process.destroyForcibly（审计 + 转发）。 */
    public static Process destroyForcibly(Process process) {
        // 【第32轮修165】能拦则拦：进程销毁 → 拦住
        logBlocked("[已拦截] 进程销毁：" + caller() + " → Process.destroyForcibly");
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
        logBlocked("[已拦截] 运行时定义类：" + caller() + " → defineClass(" + name + ")");
        DEFINE_BLOCKED.incrementAndGet();
        return null;
    }
    /** 【第32轮修170】defineClass(…,ProtectionDomain)（改指包装）：一律拦。 */
    public static Class<?> tbDefineClassPD(ClassLoader loader, String name, byte[] b, int off, int len,
                                           java.security.ProtectionDomain pd) {
        logBlocked("[已拦截] 运行时定义类：" + caller() + " → defineClass(" + name + "，PD)");
        DEFINE_BLOCKED.incrementAndGet();
        return null;
    }
    /** 【第32轮修170】defineClass(…,ByteBuffer,ProtectionDomain)（改指包装）：一律拦。 */
    public static Class<?> tbDefineClassBB(ClassLoader loader, String name, java.nio.ByteBuffer bb,
                                           java.security.ProtectionDomain pd) {
        logBlocked("[已拦截] 运行时定义类：" + caller() + " → defineClass(" + name + "，ByteBuffer)");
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
            if (c == null) {
                return false;
            }
            // 【修915】不再点名：凡是"第三方模组类"（非原版/非 Forge/非 JDK/非我方）都允许自我 attach
            if (com.terminalbane.core.ClassOrigin.fromMods498(c)) {
                return true;
            }
            // 【修662 · 2026-11-04】并入盟友名单：用户点名"整体当盟友"的 mod 也要能自我 attach。
            //   现场：某个第三方附属模组用 VirtualMachine + ProcessBuilder 自我注入，
            //   被本闸挡死后自报物品未加载。
            return isAllyCaller662(c);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修662】盟友判定（名单由 mod 侧 {@link com.terminalbane.core.BaneConfig#allyMods} 注入）。 */
    private static boolean isAllyCaller662(String callerName) {
        try {
            String csv = ALLY_CSV;
            if (csv == null || csv.isEmpty() || callerName == null) {
                return false;
            }
            String n = callerName.replace('/', '.').toLowerCase(java.util.Locale.ROOT);
            for (String raw : csv.split("[,;\\s]+")) {
                String p = raw == null ? "" : raw.trim().replace('/', '.').toLowerCase(java.util.Locale.ROOT);
                if (p.length() < 4 || p.contains("terminalbane")) {
                    continue;
                }
                if (n.startsWith(p) || n.contains("." + p + ".") || n.endsWith("." + p)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            /* 允许：名单解析失败 ⇒ 不豁免（宁少放行，不可误放） */
        }
        return false;
    }

    /** 【修662】盟友名单（mod 侧启动时按配置推送；空 = 行为与加这条之前一字不差）。 */
    private static volatile String ALLY_CSV = "";

    /** 【修662】推送当前盟友名单（由 mod 侧 {@code TerminalBaneMod} 在配置加载后调用）。 */
    public static void setAllyMods(String csv) {
        if (!trustedConfigCaller()) {
            denyConfig("setAllyMods");
            return;
        }
        ALLY_CSV = csv == null ? "" : csv;
    }

    /** 【修662】当前盟友名单（自检/测试用）。 */
    public static String allyModsCsv() {
        return ALLY_CSV;
    }

    // ==================================================================================
    // 【修627 · A3 补口】Unsafe 的「枚举式获取」通道
    //
    // 病根（2026-10-27 逆向外部模组 2.6 实证，UnsafeUtil.<clinit>）：
    //   for (Field f : Unsafe.class.getDeclaredFields())
    //       if (f.getType() == Unsafe.class) { f.setAccessible(true); unsafe = (Unsafe) f.get(null); break; }
    //
    // 这条路径**完全绕开**我们已有的三道闸：
    //   ① forName("sun.misc.Unsafe")      —— 它用 **class 字面量**，不调 forName；
    //   ② field:sun/misc/Unsafe|theUnsafe —— 它用 **getDeclaredFields() 枚举**，不按名取；
    //   ③ Unsafe.getUnsafe()              —— 它从不调这个方法。
    //
    // 后果：一旦拿到 Unsafe 实例，putAddress/putInt 可以直接改内存（对手模组 killGame 就靠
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

    /** 【降噪/去重】Unsafe 拦截的 (caller, target) 负结果缓存：同一对手反复重试只算一次、只记一次。 */
    private static final java.util.Set<String> UNSAFE_DENY_CACHE =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Object UNSAFE_DENY_LOCK = new Object();
    private static final int MAX_UNSAFE_DENY_KEYS = 256;

    private static boolean rememberUnsafeDeny(String key) {
        synchronized (UNSAFE_DENY_LOCK) {
            if (!UNSAFE_DENY_CACHE.contains(key) && UNSAFE_DENY_CACHE.size() >= MAX_UNSAFE_DENY_KEYS) {
                UNSAFE_DENY_CACHE.clear();
            }
            return UNSAFE_DENY_CACHE.add(key);
        }
    }

    /**
     * 【修1240】Unsafe 反射豁免：盟友 mod（BaneConfig.allyMods，如玩家主动使用的氪金萝莉）
     * 需要正常拿 {@code Unsafe.theUnsafe} 做类交换，被一律拒绝会在其 {@code <clinit>} 抛
     * NoSuchFieldException ⇒ ExceptionInInitializerError ⇒ 客户端 tick 崩。
     * 用现成的盟友判定（通用机制，非点名）放行；空名单时行为与之前一字不差。
     */
    private static boolean unsafeAllowedForCaller() {
        try {
            String who = caller();
            if (who == null || who.isEmpty() || "?".equals(who)) {
                return false;
            }
            // caller() 形如 "包名.类#方法"，isAllyCaller662 按包名子串匹配
            int hash = who.indexOf('#');
            String cls = hash > 0 ? who.substring(0, hash) : who;
            return isAllyCaller662(cls);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 反射枚举/取字段（返回 Field[] 或 Field）—— 对 Unsafe 家族一律拒绝（盟友豁免）。 */
    public static java.lang.reflect.Field[] tbDeclaredFields(Class<?> c) {
        if (isUnsafeFamily(c) && !unsafeAllowedForCaller()) {
            UNSAFE_ENUM_BLOCKED.incrementAndGet();
            String who = caller();
            if (rememberUnsafeDeny(who + "|" + c.getName() + "|#declaredFields")) {
                logBlocked("[已拦截] Unsafe 反射枚举：" + who + " → " + c.getName() + ".getDeclaredFields()");
                event("已拦截 Unsafe 枚举 ← " + who);
            }
            return new java.lang.reflect.Field[0];
        }
        return c.getDeclaredFields();
    }

    /** getDeclaredField —— 对 Unsafe 家族一律抛 NoSuchFieldException（盟友豁免）。 */
    public static java.lang.reflect.Field tbDeclaredField(Class<?> c, String name) throws NoSuchFieldException {
        if (isUnsafeFamily(c) && !unsafeAllowedForCaller()) {
            UNSAFE_ENUM_BLOCKED.incrementAndGet();
            String who = caller();
            if (rememberUnsafeDeny(who + "|" + c.getName() + "|" + name + "|#declaredField")) {
                logBlocked("[已拦截] Unsafe 反射取字段：" + who + " → " + c.getName() + ".getDeclaredField(" + name + ")");
                event("已拦截 Unsafe 取字段 ← " + who);
            }
            throw new NoSuchFieldException(String.valueOf(name));
        }
        return c.getDeclaredField(name);
    }

    /** getFields（含继承的 public）—— 同样拒绝（盟友豁免）。 */
    public static java.lang.reflect.Field[] tbFields(Class<?> c) {
        if (isUnsafeFamily(c) && !unsafeAllowedForCaller()) {
            UNSAFE_ENUM_BLOCKED.incrementAndGet();
            String who = caller();
            if (rememberUnsafeDeny(who + "|" + c.getName() + "|#fields")) {
                logBlocked("[已拦截] Unsafe 反射枚举：" + who + " → " + c.getName() + ".getFields()");
            }
            return new java.lang.reflect.Field[0];
        }
        return c.getFields();
    }

    /** getField —— 同样抛（盟友豁免）。 */
    public static java.lang.reflect.Field tbField(Class<?> c, String name) throws NoSuchFieldException {
        if (isUnsafeFamily(c) && !unsafeAllowedForCaller()) {
            UNSAFE_ENUM_BLOCKED.incrementAndGet();
            String who = caller();
            if (rememberUnsafeDeny(who + "|" + c.getName() + "|" + name + "|#field")) {
                logBlocked("[已拦截] Unsafe 反射取字段：" + who + " → " + c.getName() + ".getField(" + name + ")");
            }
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
                    // 【修1004】洗栈标记：2.6 会把对手帧替成"上一个干净帧"，这里只标"不可信"，
                    //   不改变返回值（归因仍以调用点/目标为准，见 AccessAcl）。
                    return cls + "#" + st[i].getMethodName() + StackGlass.suffix(st);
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

    /**
     * 【修695】实体存储/查找表的原版声明类。
     *
     * <p>修628 的字节层防线只拦第三方类里的 `PUTFIELD`；对手改走
     * `Field.set(level, proxy)` 时，原来的反射桥只认 `com.terminalbane.`（{@link #fwOurs}），
     * 实体字段原样放行 ⇒ 换 `byId`/`entityMap` 的整条防线可被 3 行反射绕过（账本 L-139）。
     */
    private static final java.util.Set<String> FW_ENTITY_STORE_DECLARERS =
            new java.util.HashSet<String>(java.util.Arrays.asList(
                    "net.minecraft.world.level.entity.EntityLookup",
                    "net.minecraft.world.level.entity.EntitySection",
                    "net.minecraft.world.level.entity.EntitySectionStorage",
                    "net.minecraft.world.level.entity.LevelEntityGetterAdapter",
                    "net.minecraft.world.level.entity.TransientEntitySectionManager",
                    "net.minecraft.world.level.entity.PersistentEntitySectionManager",
                    "net.minecraft.server.level.ChunkMap",
                    "net.minecraft.server.level.PlayerMap",
                    "net.minecraft.server.level.ServerLevel",
                    "net.minecraft.client.multiplayer.ClientLevel",
                    "net.minecraft.server.MinecraftServer",
                    "net.minecraft.world.entity.Entity"));

    /**
     * 【修695】反射写"实体存储引用/容器"就拒。
     *
     * <p>判据是**声明类 + 字段类型**，不背字段名（账本 L-137：名字会随映射/版本变，类型不会）。
     * 只认"容器/查找表/管理器"这几类；{@code Entity.position} 这种值字段不在本闸（字节层仍拦）。
     */
    private static boolean fwEntityStore(Field f) {
        try {
            if (f == null) {
                return false;
            }
            Class<?> d = f.getDeclaringClass();
            if (d == null || !FW_ENTITY_STORE_DECLARERS.contains(d.getName())) {
                return false;
            }
            // 【修696c】Entity.removalReason：对手模组 killEntity 用 Field.set 直写它，绕过 setRemoved 闸；
            //   它同时是“假装已移除”的根字段，必须拦。名字双写（mojmap/SRG），不新增配置。
            if ("net.minecraft.world.entity.Entity".equals(d.getName())) {
                String fn = f.getName();
                if ("removalReason".equals(fn) || "f_146795_".equals(fn)) {
                    return true;
                }
            }
            Class<?> t = f.getType();
            if (t == null) {
                return false;
            }
            if (java.util.Map.class.isAssignableFrom(t)
                    || java.util.Collection.class.isAssignableFrom(t)) {
                return true;
            }
            String n = t.getName();
            return "net.minecraft.world.level.entity.EntityLookup".equals(n)
                    || "net.minecraft.world.level.entity.EntitySection".equals(n)
                    || "net.minecraft.world.level.entity.EntitySectionStorage".equals(n)
                    || "net.minecraft.world.level.entity.EntityTickList".equals(n)
                    || "net.minecraft.world.level.entity.LevelEntityGetter".equals(n)
                    || "net.minecraft.world.level.entity.TransientEntitySectionManager".equals(n)
                    || "net.minecraft.world.level.entity.PersistentEntitySectionManager".equals(n)
                    || "net.minecraft.server.level.PlayerMap".equals(n);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【车D-1】处决/移除链字段：第三方反射写一律拒绝（我方调用者放行；与 mod 侧 WriteSurface 同一张表）。 */
    private static final String[] FW_DEATH_FIELDS = {
            "removalReason", "f_146795_", "dead", "f_20890_", "deathTime", "f_20919_"
    };
    private static final java.util.concurrent.atomic.AtomicLong FW_DEATH_BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();

    private static boolean fwDeathState(Field f) {
        try {
            if (f == null) {
                return false;
            }
            String n = f.getName();
            boolean hit = false;
            for (int i = 0; i < FW_DEATH_FIELDS.length; i++) {
                if (FW_DEATH_FIELDS[i].equals(n)) {
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                return false;
            }
            Class<?> d = f.getDeclaringClass();
            String dn = d == null ? "" : d.getName();
            return dn != null && dn.startsWith("net.minecraft.");
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean fwCallerOurs() {
        try {
            return caller().startsWith("com.terminalbane.");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 车D-1 计数（供自证行）。 */
    public static long fwDeathBlockedCount() {
        return FW_DEATH_BLOCKED.get();
    }

    private static boolean fwBlock(Field f, String what) {
        if (fwDeathState(f) && !fwCallerOurs()) {
            FW_DEATH_BLOCKED.incrementAndGet();
            long dnow = System.currentTimeMillis();
            long dlast = FW_LAST_LOG.get();
            if (dnow - dlast > 5000L && FW_LAST_LOG.compareAndSet(dlast, dnow)) {
                String msg = "已拒绝第三方反射写处决字段：" + what + "（"
                        + f.getDeclaringClass().getName() + "#" + f.getName() + "）← " + caller();
                log(msg);
                event(msg);
            }
            return true;
        }
        boolean ours = fwOurs(f);
        boolean store = !ours && fwEntityStore(f);
        if (!ours && !store) {
            return false;
        }
        bumpBlocked();
        long now = System.currentTimeMillis();
        long last = FW_LAST_LOG.get();
        if (now - last > 5000L && FW_LAST_LOG.compareAndSet(last, now)) {
            String msg = ours
                    ? "已拒绝第三方反射写我方字段：" + what + " ← " + caller()
                    : "已拒绝第三方反射写实体存储字段（换表引用）：" + what + " ← " + caller();
            log(msg);
            event(msg);
        }
        if (store) {
            try {
                ActionLedger.record("entityStoreReflect",
                        "第三方反射换实体存储引用（已拒绝）：" + f.getDeclaringClass().getName()
                                + "#" + f.getName() + " ← " + caller());
            } catch (Throwable ignored) {
                /* 允许：台账失败不影响拒绝 */
            }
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
    // 【CR88c · 底层手段 A1】真实字段读/写桥：破对手模组 FieldHandler 的读重定向。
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

    /** 【CR88c · A1】对手模组 FieldHandler.getField 的落点：真实字段直读。 */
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

    /** 【CR88c · A2 补强】对手模组 FieldHandler.setField 的落点：写我方字段拒绝，其它原样写。 */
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

    // ===== 【P1-7】调用点语义重定向：isDeadOrDying / isAlive =====
    // 背景：mod 的 getHealth()/isDeadOrDying()/isAlive() 常被对手覆写（读层伪装）；
    //   把第三方类里对 LivingEntity/Entity 的这两个 SRG 方法的**所有调用点**改指到这里，
    //   命中 KillStateTable 的 ERASED/PROTECTED 时直接给出统一答案；NONE 时按原虚分派调回。
    //   ⚠️ 不可引用 net.minecraft（agent/mod 共用源码）⇒ 全部反射。
    private static final ThreadLocal<int[]> TB_KILL_DEPTH =
            new ThreadLocal<int[]>() {
                @Override
                protected int[] initialValue() {
                    return new int[1];
                }
            };
    private static final java.util.concurrent.atomic.AtomicInteger TB_KILL_STATE_HITS =
            new java.util.concurrent.atomic.AtomicInteger();

    private static Class<?> tbLoadClass(String name, Object hint) {
        ClassLoader[] cls = new ClassLoader[]{
                Thread.currentThread().getContextClassLoader(),
                hint == null ? null : hint.getClass().getClassLoader(),
                HookBridge.class.getClassLoader()
        };
        for (int i = 0; i < cls.length; i++) {
            if (cls[i] == null) {
                continue;
            }
            try {
                return Class.forName(name, false, cls[i]);
            } catch (Throwable ignored) {
            }
        }
        try {
            return Class.forName(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 【20261227 热修】KillStateTable/holderWard 的反射入口缓存。
     * 本局 04:37–04:38 服务端栈反复出现 Class#getMethod/ReflectionFactory.copyMethod 于
     * HookBridge#tbKillState（第三方实体 tick 循环每实体读血触发）⇒ 每次 getHealth 两次 tbKillState、
     * 两次 Class.forName + getMethod。这里把类/方法查一次缓存，热路径只做一次 UUID + Method.invoke。
     */
    private static volatile java.lang.reflect.Method TB_KST_STATE_OF;
    private static volatile java.lang.reflect.Method TB_HOLDERWARD_HOOK;

    /** 读 KillStateTable.State：2=ERASED，1=PROTECTED，0=NONE/未知；任何异常都按 NONE。 */
    private static int tbKillState(Object entity) {
        if (entity == null) {
            return 0;
        }
        try {
            Object id = null;
            java.lang.reflect.Method gm = methodFor(entity, "Entity#getUUID",
                    new String[]{"m_20148_", "getUUID"}, new Class<?>[0], null);
            if (gm != null) {
                id = gm.invoke(entity);
            }
            if (!(id instanceof java.util.UUID)) {
                return 0;
            }
            java.lang.reflect.Method st = TB_KST_STATE_OF;
            if (st == null) {
                Class<?> kst = tbLoadClass("com.terminalbane.core.KillStateTable", entity);
                if (kst == null) {
                    return 0;
                }
                st = kst.getMethod("stateOf", java.util.UUID.class);
                TB_KST_STATE_OF = st;
            }
            Object v = st.invoke(null, id);
            String s = String.valueOf(v);
            if (s.endsWith("ERASED")) {
                return 2;
            }
            if (s.endsWith("PROTECTED")) {
                return 1;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static boolean tbIsRemoved(Object entity) {
        java.lang.reflect.Method m = methodFor(entity, "Entity#isRemoved",
                new String[]{"m_213877_", "isRemoved"}, new Class<?>[0], Boolean.TYPE);
        if (m == null) {
            return false;
        }
        try {
            Object r = m.invoke(entity);
            return r instanceof Boolean && ((Boolean) r).booleanValue();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 直接从 SynchedEntityData 读真血槽（绕过任何 getHealth 覆写/重定向）；读不到返回 NaN。 */
    private static float tbReadSyncHealth(Object entity) {
        if (entity == null) {
            return Float.NaN;
        }
        try {
            Class<?> le = tbLoadClass("net.minecraft.world.entity.LivingEntity", entity);
            if (le == null || !le.isInstance(entity)) {
                return Float.NaN;
            }
            java.lang.reflect.Field f;
            try {
                f = le.getDeclaredField("f_20961_");
            } catch (Throwable t) {
                f = le.getField("f_20961_");
            }
            f.setAccessible(true);
            Object acc = f.get(null);
            java.lang.reflect.Method gd = methodFor(entity, "Entity#getEntityData",
                    new String[]{"m_20088_", "getEntityData"}, new Class<?>[0], null);
            if (acc == null || gd == null) {
                return Float.NaN;
            }
            Object data = gd.invoke(entity);
            if (data == null) {
                return Float.NaN;
            }
            Class<?> accCls = tbLoadClass("net.minecraft.network.syncher.EntityDataAccessor", entity);
            java.lang.reflect.Method getter = null;
            if (accCls != null) {
                getter = findMethodDeep(data.getClass(), "m_135370_", new Class<?>[]{accCls});
                if (getter == null) {
                    getter = findMethodDeep(data.getClass(), "get", new Class<?>[]{accCls});
                }
            }
            if (getter == null) {
                return Float.NaN;
            }
            Object v = getter.invoke(data, acc);
            return v instanceof Number ? ((Number) v).floatValue() : Float.NaN;
        } catch (Throwable ignored) {
            return Float.NaN;
        }
    }

    private static boolean tbFallbackDead(Object entity) {
        int st = tbKillState(entity);
        if (st == 2) {
            return true;
        }
        if (st == 1) {
            return false;
        }
        float hp = tbReadSyncHealth(entity);
        return !Float.isNaN(hp) && hp <= 0.0F;
    }

    private static boolean tbFallbackAlive(Object entity) {
        int st = tbKillState(entity);
        if (st == 2) {
            return false;
        }
        if (st == 1) {
            return true;
        }
        if (tbIsRemoved(entity)) {
            return false;
        }
        float hp = tbReadSyncHealth(entity);
        return Float.isNaN(hp) || hp > 0.0F;
    }

    private static void tbKillEvent(String what, Object entity, int st, boolean result) {
        try {
            int n = TB_KILL_STATE_HITS.incrementAndGet();
            if (n <= 20 || n % 500 == 0) {
                event("[P1-7·读语义桥] " + what + "=" + result + "（状态=" + st + "，实体="
                        + name(entity) + "，累计命中=" + n + "）");
            }
        } catch (Throwable ignored) {
        }
    }

    // ===== 【20261224 · 改血读锁桥】agent getter 入口闸 / getter 返回钩 / 调用点重定向共用 =====
    // 目标一旦被我们钉到 0 血（HealthTakeover/SyncHealthPin），读口径直接归零，不再让对手的
    // getHealth 覆写或 Cutter 之类"尾部包一层"的读层假血盖过我方；未锁定时全部原样透传（零开销）。
    private static final java.util.concurrent.atomic.AtomicLong TB_HEALTH_LOCK_HITS =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【20261227 热修】只查 HealthLockTable/HealthTakeover，不查 KillStateTable；供热路径复用同一次状态判定。 */
    private static boolean tbZeroLocked(Object entity) {
        try {
            if (HealthLockTable.armed() || HealthTakeover.pinArmed()) {
                if (HealthLockTable.isZeroLocked(entity)) {
                    return true;
                }
                if (HealthTakeover.zeroPinned(entity)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：失败按未锁定 */
        }
        return false;
    }

    /** 【20261224】实体当前是否被我们按 0 血读锁（HealthLockTable / HealthTakeover 钉住）。 */
    public static boolean tbHealthLocked(Object entity) {
        if (entity == null) {
            return false;
        }
        try {
            if (tbZeroLocked(entity)) {
                return true;
            }
            // ERASED 也按 0 血读：getter 入口闸 / setter 拒写不再依赖调用点是否被改写。
            if (!KillStateTable.quickEmpty() && tbKillState(entity) == 2) {
                return true;
            }
        } catch (Throwable ignored) {
            /* 允许：失败按未锁定，退回原逻辑 */
        }
        return false;
    }

    /** 【20261224】getter 返回钩：锁 0 / ERASED ⇒ 0；受守护 ⇒ 至少 1；否则原值。绝不回调 getter。 */
    public static float tbHealthGetter(Object entity, float raw) {
        if (entity == null) {
            return 0.0F;
        }
        try {
            if (tbHealthLocked(entity)) {
                long n = TB_HEALTH_LOCK_HITS.incrementAndGet();
                if (n <= 10L || n % 5000L == 0L) {
                    event("[20261224 改血读锁] getHealth 读回锁定为 0（实体=" + name(entity)
                            + "，累计=" + n + "）");
                }
                return 0.0F;
            }
            // 热路径：状态表为空（绝大多数情况）不做 UUID 反射查询；只在有 ERASED/PROTECTED 时才查。
            if (!KillStateTable.quickEmpty()) {
                int st = tbKillState(entity);
                if (st == 2) {
                    return 0.0F;
                }
                if (st == 1 && !(raw > 0.0F)) {
                    return 1.0F;
                }
            }
            return raw;
        } catch (Throwable ignored) {
            return raw;
        }
    }

    /** 【20261224】setter 入口闸：锁定/ERASED 直接拒写；受守护拒绝 ≤0 写入；其余放行。 */
    public static boolean tbHealthWriteBlocked(Object entity, float value) {
        if (entity == null) {
            return false;
        }
        try {
            if (tbHealthLocked(entity)) {
                // 锁定期间只拦“回血/抬血”（>0），仍允许写 0（我方写血路径与正常死亡收尾需要）。
                return value > 0.0F;
            }
            int st = tbKillState(entity);
            if (st == 2) {
                return true;
            }
            return st == 1 && !(value > 0.0F);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【P1-7】LivingEntity.isDeadOrDying()（m_21224_）调用点重定向。 */
    public static boolean tbIsDeadOrDying(Object entity) {
        if (entity == null) {
            return false;
        }
        if (tbHealthLocked(entity)) {
            return true;
        }
        int[] dep = TB_KILL_DEPTH.get();
        if (dep[0] > 0) {
            return tbFallbackDead(entity);
        }
        dep[0]++;
        try {
            int st = tbKillState(entity);
            if (st == 2) {
                tbKillEvent("isDeadOrDying", entity, st, true);
                return true;
            }
            if (st == 1) {
                tbKillEvent("isDeadOrDying", entity, st, false);
                return false;
            }
            if (st == 0 && tbWard(entity)) {
                tbKillEvent("isDeadOrDying", entity, st, false);
                return false;
            }
            java.lang.reflect.Method m = methodFor(entity, "LivingEntity#isDeadOrDying",
                    new String[]{"m_21224_", "isDeadOrDying"}, new Class<?>[0], Boolean.TYPE);
            if (m == null) {
                return tbFallbackDead(entity);
            }
            try {
                Object r = m.invoke(entity);
                return r instanceof Boolean ? ((Boolean) r).booleanValue() : tbFallbackDead(entity);
            } catch (Throwable ignored) {
                return tbFallbackDead(entity);
            }
        } finally {
            dep[0]--;
            if (dep[0] == 0) {
                TB_KILL_DEPTH.remove();
            }
        }
    }

    /** 【P1-7】isAlive()（m_6084_）调用点重定向：ERASED→false，PROTECTED→true，NONE→原虚分派。 */
    public static boolean tbIsAlive(Object entity) {
        if (entity == null) {
            return false;
        }
        if (tbHealthLocked(entity)) {
            return false;
        }
        int[] dep = TB_KILL_DEPTH.get();
        if (dep[0] > 0) {
            return tbFallbackAlive(entity);
        }
        dep[0]++;
        try {
            int st = tbKillState(entity);
            if (st == 2) {
                tbKillEvent("isAlive", entity, st, false);
                return false;
            }
            if (st == 1) {
                tbKillEvent("isAlive", entity, st, true);
                return true;
            }
            if (st == 0 && tbWard(entity)) {
                tbKillEvent("isAlive", entity, st, true);
                return true;
            }
            java.lang.reflect.Method m = methodFor(entity, "LivingEntity#isAlive",
                    new String[]{"m_6084_", "isAlive"}, new Class<?>[0], Boolean.TYPE);
            if (m == null) {
                return tbFallbackAlive(entity);
            }
            try {
                Object r = m.invoke(entity);
                return r instanceof Boolean ? ((Boolean) r).booleanValue() : tbFallbackAlive(entity);
            } catch (Throwable ignored) {
                return tbFallbackAlive(entity);
            }
        } finally {
            dep[0]--;
            if (dep[0] == 0) {
                TB_KILL_DEPTH.remove();
            }
        }
    }

    /** 【2026-12-18 · 借鉴通用做法/外部模组 读侧伪造补强】Entity.isRemoved()（m_213877_）调用点重定向：
     * ERASED→true，PROTECTED→false，NONE→原方法。 */
    public static boolean tbIsRemovedState(Object entity) {
        if (entity == null) {
            return false;
        }
        int[] dep = TB_KILL_DEPTH.get();
        if (dep[0] > 0) {
            return tbIsRemoved(entity);
        }
        dep[0]++;
        try {
            int st = tbKillState(entity);
            if (st == 2) {
                tbKillEvent("isRemoved", entity, st, true);
                return true;
            }
            if (st == 1) {
                tbKillEvent("isRemoved", entity, st, false);
                return false;
            }
            if (st == 0 && tbWard(entity)) {
                tbKillEvent("isRemoved", entity, st, false);
                return false;
            }
            return tbIsRemoved(entity);
        } finally {
            dep[0]--;
            if (dep[0] == 0) {
                TB_KILL_DEPTH.remove();
            }
        }
    }

    /** 【20261224】LivingEntity.getAbsorptionAmount()（m_6103_）调用点/返回钩：
     * 锁定/ERASED ⇒ 0（吸收黄血不能拿来做“还活着”的判据）；否则原虚分派。 */
    public static float tbGetAbsorption(Object entity) {
        if (entity == null) {
            return 0.0F;
        }
        // 【20261227 热修】与 tbGetHealth 同：避免 tbHealthLocked + 本方法重复 tbKillState。
        try {
            if (tbZeroLocked(entity)) {
                return 0.0F;
            }
            if (!KillStateTable.quickEmpty() && tbKillState(entity) == 2) {
                return 0.0F;
            }
        } catch (Throwable ignored) {
        }
        int[] dep = TB_KILL_DEPTH.get();
        if (dep[0] > 0) {
            return tbAbsorptionRaw(entity);
        }
        dep[0]++;
        try {
            return tbAbsorptionRaw(entity);
        } finally {
            dep[0]--;
            if (dep[0] == 0) {
                TB_KILL_DEPTH.remove();
            }
        }
    }

    private static float tbAbsorptionRaw(Object entity) {
        try {
            java.lang.reflect.Method m = methodFor(entity, "LivingEntity#getAbsorptionAmount",
                    new String[]{"m_6103_", "getAbsorptionAmount"}, new Class<?>[0], Float.TYPE);
            if (m != null) {
                Object r = m.invoke(entity);
                if (r instanceof Number) {
                    return ((Number) r).floatValue();
                }
            }
        } catch (Throwable ignored) {
        }
        return 0.0F;
    }

    /** 【2026-12-19 借鉴通用做法 读侧数据伪造补强】LivingEntity.getHealth()（m_21223_）第三方调用点重定向：
     * ERASED→0；PROTECTED→至少 1（不给"死了"的假象）；NONE→原虚分派（含对手子类覆写）。 */
    public static float tbGetHealth(Object entity) {
        if (entity == null) {
            return 0.0F;
        }
        // 【20261227 热修】原实现 tbHealthLocked 内部查一次 tbKillState，本方法后面又查一次（重复反射/UUID），
        //   而第三方实体 tick 循环每实体每 tick 都走这里 ⇒ 服务端栈反复出现 Method#copy/Class#getMethod。
        //   现在只算一次 st；tbHealthLocked 仍保留给其它调用点。
        int st = 0;
        try {
            if (tbZeroLocked(entity)) {
                long n = TB_HEALTH_LOCK_HITS.incrementAndGet();
                if (n <= 10L || n % 5000L == 0L) {
                    event("[20261224 改血读锁] getHealth 调用点读回 0（实体=" + name(entity)
                            + "，累计=" + n + "）");
                }
                return 0.0F;
            }
            if (!KillStateTable.quickEmpty()) {
                st = tbKillState(entity);
            }
            if (st == 2) {
                long n = TB_HEALTH_LOCK_HITS.incrementAndGet();
                if (n <= 10L || n % 5000L == 0L) {
                    event("[20261224 改血读锁] getHealth 调用点读回 0（实体=" + name(entity)
                            + "，累计=" + n + "）");
                }
                return 0.0F;
            }
        } catch (Throwable ignored) {
            st = 0;
        }
        int[] dep = TB_KILL_DEPTH.get();
        if (dep[0] > 0) {
            return tbHealthRaw(entity);
        }
        dep[0]++;
        try {
            float v = tbHealthRaw(entity);
            if (st == 1 || (st == 0 && tbWard(entity))) {
                if (!(v > 0.0F)) {
                    v = 1.0F;
                }
            }
            return v;
        } finally {
            dep[0]--;
            if (dep[0] == 0) {
                TB_KILL_DEPTH.remove();
            }
        }
    }

    private static float tbHealthRaw(Object entity) {
        try {
            java.lang.reflect.Method m = methodFor(entity, "LivingEntity#getHealth",
                    new String[]{"m_21223_", "getHealth"}, new Class<?>[0], Float.TYPE);
            if (m != null) {
                Object r = m.invoke(entity);
                if (r instanceof Number) {
                    return ((Number) r).floatValue();
                }
            }
        } catch (Throwable ignored) {
        }
        float sync = tbReadSyncHealth(entity);
        return Float.isNaN(sync) ? 0.0F : sync;
    }

    /** 【2026-12-19】LivingEntity.setHealth(F)（m_21153_）第三方调用点重定向：
     * ERASED→忽略；PROTECTED→≤0 的写入忽略（保留 ≥1 血）；其余原虚分派。 */
    public static void tbSetHealth(Object entity, float value) {
        if (entity == null) {
            return;
        }
        if (tbHealthWriteBlocked(entity, value)) {
            return;
        }
        int[] dep = TB_KILL_DEPTH.get();
        if (dep[0] > 0) {
            tbHealthSetRaw(entity, value);
            return;
        }
        dep[0]++;
        try {
            int st = tbKillState(entity);
            if (st == 2) {
                tbKillEvent("setHealth", entity, st, false);
                return;
            }
            if ((st == 1 || (st == 0 && tbWard(entity))) && !(value > 0.0F)) {
                tbKillEvent("setHealth-block", entity, st, false);
                return;
            }
            tbHealthSetRaw(entity, value);
        } finally {
            dep[0]--;
            if (dep[0] == 0) {
                TB_KILL_DEPTH.remove();
            }
        }
    }

    private static void tbHealthSetRaw(Object entity, float value) {
        try {
            java.lang.reflect.Method m = methodFor(entity, "LivingEntity#setHealth",
                    new String[]{"m_21153_", "setHealth"}, new Class<?>[]{Float.TYPE}, Void.TYPE);
            if (m != null) {
                m.invoke(entity, Float.valueOf(value));
            }
        } catch (Throwable ignored) {
        }
    }

    private static String name(Object o) {
        try {
            return o == null ? "null" : o.getClass().getName();
        } catch (Throwable ignored) {
            return "?";
        }
    }

    // ===== 【P1-5】字段/同步槽读写桥：血字段、死亡标记、hurt/deathTime、SynchedEntityData 同步槽 =====
    // 只在**第三方类**的字段指令/调用点被改写到这里（agent/mod 共用源码 ⇒ 全部反射，不引用 MC 类）。
    // 判据统一走 KillStateTable：ERASED(2) 读=终态、写忽略；PROTECTED(1) 写降级回滚；
    // NONE(0) 原样反射转发。字段桥不改变栈形态（3 字节等长替换：GETFIELD→invokestatic / PUTFIELD→invokestatic）。
    private static final java.util.concurrent.atomic.AtomicInteger TB_FIELD_HITS =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.ConcurrentHashMap<String, Object> TB_FIELD_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Object>();
    private static final Object TB_NO_FIELD = new Object();

    private static void tbFieldEvent(String what, Object entity, int st, Object extra) {
        try {
            long n = TB_FIELD_HITS.incrementAndGet();
            if (n <= 20L || n % 500L == 0L) {
                event("[P1-5·字段桥] " + what + "（状态=" + st + "，实体="
                        + (entity == null ? "null" : entity.getClass().getName())
                        + "，值=" + extra + "，累计=" + n + "）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 取原版 LivingEntity 的声明字段（f_20890_/f_20916_/f_20919_ 等），全 JVM 缓存一份。 */
    private static java.lang.reflect.Field tbLeField(String name) {
        String key = "LE#" + name;
        Object c = TB_FIELD_CACHE.get(key);
        if (c == null) {
            try {
                Class<?> le = tbLoadClass("net.minecraft.world.entity.LivingEntity", null);
                if (le != null) {
                    java.lang.reflect.Field f = null;
                    try {
                        f = le.getDeclaredField(name);
                    } catch (Throwable ignored) {
                    }
                    if (f != null) {
                        try {
                            f.setAccessible(true);
                        } catch (Throwable ignored) {
                        }
                        c = f;
                    }
                }
            } catch (Throwable ignored) {
            }
            if (c == null) {
                c = TB_NO_FIELD;
            }
            TB_FIELD_CACHE.put(key, c);
        }
        return c instanceof java.lang.reflect.Field ? (java.lang.reflect.Field) c : null;
    }

    /** 第三方实体类自己的 float 血字段（名字含 health/非 max/吸收等），按类缓存。 */
    private static java.lang.reflect.Field tbHealthField(Object entity) {
        if (entity == null) {
            return null;
        }
        String key = "HF#" + entity.getClass().getName();
        Object c = TB_FIELD_CACHE.get(key);
        if (c == null) {
            try {
                java.lang.reflect.Field f = null;
                for (Class<?> k = entity.getClass(); k != null && k != Object.class && f == null; k = k.getSuperclass()) {
                    java.lang.reflect.Field[] fs = k.getDeclaredFields();
                    for (int i = 0; i < fs.length; i++) {
                        java.lang.reflect.Field ff = fs[i];
                        if (java.lang.reflect.Modifier.isStatic(ff.getModifiers()) || ff.getType() != Float.TYPE) {
                            continue;
                        }
                        String n = ff.getName();
                        String s = n == null ? "" : n.toLowerCase();
                        if (s.contains("max") || s.contains("absorb") || s.contains("heal")
                                || s.contains("last") || s.contains("sync") || s.contains("regain")) {
                            continue;
                        }
                        if (s.contains("health") || s.equals("hp") || s.startsWith("hp_") || s.endsWith("_hp")) {
                            try {
                                ff.setAccessible(true);
                            } catch (Throwable ignored) {
                            }
                            f = ff;
                            break;
                        }
                    }
                }
                c = (f == null) ? TB_NO_FIELD : f;
            } catch (Throwable ignored) {
                c = TB_NO_FIELD;
            }
            TB_FIELD_CACHE.put(key, c);
        }
        return c instanceof java.lang.reflect.Field ? (java.lang.reflect.Field) c : null;
    }

    /** SynchedEntityData.entity（f_135344_）反射取回；失败返回 null。 */
    private static Object tbManagerEntity(Object data) {
        if (data == null) {
            return null;
        }
        String key = "MGR#" + data.getClass().getName();
        Object c = TB_FIELD_CACHE.get(key);
        if (c == null) {
            try {
                java.lang.reflect.Field f = null;
                for (Class<?> k = data.getClass(); k != null && k != Object.class && f == null; k = k.getSuperclass()) {
                    try {
                        f = k.getDeclaredField("f_135344_");
                    } catch (Throwable ignored) {
                        try {
                            f = k.getDeclaredField("entity");
                        } catch (Throwable ignored2) {
                        }
                    }
                }
                if (f != null) {
                    try {
                        f.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                    c = f;
                }
            } catch (Throwable ignored) {
            }
            if (c == null) {
                c = TB_NO_FIELD;
            }
            TB_FIELD_CACHE.put(key, c);
        }
        if (c instanceof java.lang.reflect.Field) {
            try {
                return ((java.lang.reflect.Field) c).get(data);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** accessor 是否就是 LivingEntity.DATA_HEALTH_ID（f_20961_）。 */
    private static boolean tbIsHealthAccessor(Object entity, Object accessor) {
        if (entity == null || accessor == null) {
            return false;
        }
        try {
            Class<?> le = tbLoadClass("net.minecraft.world.entity.LivingEntity", entity);
            if (le == null || !le.isInstance(entity)) {
                return false;
            }
            java.lang.reflect.Field f = tbLeField("f_20961_");
            if (f == null) {
                f = tbLeField("DATA_HEALTH_ID");
            }
            return f != null && f.get(null) == accessor;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static float tbAsFloat(Object v) {
        if (v instanceof Number) {
            return ((Number) v).floatValue();
        }
        return Float.NaN;
    }

    /** 【2026-12-18 · 外部模组对照】反射询问 HolderWard.hookWard(Object)：持剑/名单/持剑生物是否护体。 */
    private static boolean tbWard(Object entity) {
        try {
            if (entity == null) {
                return false;
            }
            // 【20261227 热修】原来的 tbLoadClass + getMethod 每次都是新的反射查找；缓存后热路径只剩 invoke。
            java.lang.reflect.Method m = TB_HOLDERWARD_HOOK;
            if (m == null) {
                Class<?> hw = tbLoadClass("com.terminalbane.core.HolderWard", entity);
                if (hw == null) {
                    return false;
                }
                m = hw.getMethod("hookWard", Object.class);
                TB_HOLDERWARD_HOOK = m;
            }
            Object r = m.invoke(null, entity);
            return r instanceof Boolean && ((Boolean) r).booleanValue();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【P1-5】读 LivingEntity.dead（f_20890_）：ERASED→true，PROTECTED→false，NONE→原字段。 */
    public static boolean tbDeadGet(Object entity) {
        if (entity == null) {
            throw new NullPointerException("tbDeadGet");
        }
        int st = tbKillState(entity);
        if (st == 2) {
            tbFieldEvent("读dead", entity, st, Boolean.TRUE);
            return true;
        }
        if (st == 1) {
            tbFieldEvent("读dead", entity, st, Boolean.FALSE);
            return false;
        }
        if (st == 0 && tbWard(entity)) {
            tbFieldEvent("读dead(护体)", entity, st, Boolean.FALSE);
            return false;
        }
        java.lang.reflect.Field f = tbLeField("f_20890_");
        if (f == null) {
            f = tbLeField("dead");
        }
        if (f != null) {
            try {
                return f.getBoolean(entity);
            } catch (Throwable ignored) {
            }
        }
        return tbFallbackDead(entity);
    }

    /** 【P1-5】写 LivingEntity.dead（f_20890_）：ERASED 忽略；PROTECTED 忽略 true；其余反射写。 */
    public static void tbDeadSet(Object entity, boolean v) {
        if (entity == null) {
            throw new NullPointerException("tbDeadSet");
        }
        int st = tbKillState(entity);
        if (st == 2) {
            tbFieldEvent("写dead忽略(ERASED)", entity, st, Boolean.valueOf(v));
            return;
        }
        if (st == 1 && v) {
            tbFieldEvent("写dead回滚(PROTECTED)", entity, st, Boolean.valueOf(v));
            return;
        }
        if (st == 0 && v && tbWard(entity)) {
            tbFieldEvent("写dead回滚(护体)", entity, st, Boolean.valueOf(v));
            return;
        }
        java.lang.reflect.Field f = tbLeField("f_20890_");
        if (f == null) {
            f = tbLeField("dead");
        }
        if (f != null) {
            try {
                f.setBoolean(entity, v);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 【P1-5】读 hurtTime（f_20916_）：ERASED→0，其余原字段。 */
    public static int tbHurtTimeGet(Object entity) {
        if (entity == null) {
            throw new NullPointerException("tbHurtTimeGet");
        }
        int st = tbKillState(entity);
        if (st == 2) {
            tbFieldEvent("读hurtTime", entity, st, Integer.valueOf(0));
            return 0;
        }
        if (st == 0 && tbWard(entity)) {
            return 0;
        }
        java.lang.reflect.Field f = tbLeField("f_20916_");
        if (f == null) {
            f = tbLeField("hurtTime");
        }
        if (f != null) {
            try {
                return f.getInt(entity);
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    /** 【P1-5】写 hurtTime（f_20916_）：ERASED 忽略；PROTECTED 忽略 >0；其余反射写。 */
    public static void tbHurtTimeSet(Object entity, int v) {
        if (entity == null) {
            throw new NullPointerException("tbHurtTimeSet");
        }
        int st = tbKillState(entity);
        if (st == 2) {
            tbFieldEvent("写hurtTime忽略(ERASED)", entity, st, Integer.valueOf(v));
            return;
        }
        if (st == 1 && v > 0) {
            tbFieldEvent("写hurtTime回滚(PROTECTED)", entity, st, Integer.valueOf(v));
            return;
        }
        if (st == 0 && v > 0 && tbWard(entity)) {
            tbFieldEvent("写hurtTime回滚(护体)", entity, st, Integer.valueOf(v));
            return;
        }
        java.lang.reflect.Field f = tbLeField("f_20916_");
        if (f == null) {
            f = tbLeField("hurtTime");
        }
        if (f != null) {
            try {
                f.setInt(entity, v);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 【P1-5】读 deathTime（f_20919_）：ERASED→0，其余原字段。 */
    public static int tbDeathTimeGet(Object entity) {
        if (entity == null) {
            throw new NullPointerException("tbDeathTimeGet");
        }
        int st = tbKillState(entity);
        if (st == 2) {
            tbFieldEvent("读deathTime", entity, st, Integer.valueOf(0));
            return 0;
        }
        if (st == 0 && tbWard(entity)) {
            return 0;
        }
        java.lang.reflect.Field f = tbLeField("f_20919_");
        if (f == null) {
            f = tbLeField("deathTime");
        }
        if (f != null) {
            try {
                return f.getInt(entity);
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    /** 【P1-5】写 deathTime（f_20919_）：ERASED 忽略；PROTECTED 忽略 >0；其余反射写。 */
    public static void tbDeathTimeSet(Object entity, int v) {
        if (entity == null) {
            throw new NullPointerException("tbDeathTimeSet");
        }
        int st = tbKillState(entity);
        if (st == 2) {
            tbFieldEvent("写deathTime忽略(ERASED)", entity, st, Integer.valueOf(v));
            return;
        }
        if (st == 1 && v > 0) {
            tbFieldEvent("写deathTime回滚(PROTECTED)", entity, st, Integer.valueOf(v));
            return;
        }
        if (st == 0 && v > 0 && tbWard(entity)) {
            tbFieldEvent("写deathTime回滚(护体)", entity, st, Integer.valueOf(v));
            return;
        }
        java.lang.reflect.Field f = tbLeField("f_20919_");
        if (f == null) {
            f = tbLeField("deathTime");
        }
        if (f != null) {
            try {
                f.setInt(entity, v);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 【P1-5】读实体自身 float 血字段：ERASED→0，NONE/PROTECTED→原字段（无字段回退同步槽）。 */
    public static float tbHealthGet(Object entity) {
        if (entity == null) {
            throw new NullPointerException("tbHealthGet");
        }
        int st = tbKillState(entity);
        if (st == 2) {
            tbFieldEvent("读health字段", entity, st, Float.valueOf(0.0F));
            return 0.0F;
        }
        if (st == 0 && tbWard(entity)) {
            return 20.0F;
        }
        java.lang.reflect.Field f = tbHealthField(entity);
        if (f != null) {
            try {
                return f.getFloat(entity);
            } catch (Throwable ignored) {
            }
        }
        float hp = tbReadSyncHealth(entity);
        return Float.isNaN(hp) ? 0.0F : hp;
    }

    /** 【P1-5】写实体自身 float 血字段：ERASED→写 0；PROTECTED→降级/NaN 回滚；其余原样写。 */
    public static void tbHealthSet(Object entity, float v) {
        if (entity == null) {
            throw new NullPointerException("tbHealthSet");
        }
        int st = tbKillState(entity);
        java.lang.reflect.Field f = tbHealthField(entity);
        if (st == 2) {
            if (f != null) {
                try {
                    f.setFloat(entity, 0.0F);
                } catch (Throwable ignored) {
                }
            }
            tbFieldEvent("写health字段→0(ERASED)", entity, st, Float.valueOf(v));
            return;
        }
        if (st == 1 || (st == 0 && tbWard(entity))) {
            float cur = Float.NaN;
            if (f != null) {
                try {
                    cur = f.getFloat(entity);
                } catch (Throwable ignored) {
                }
            }
            if (Float.isNaN(cur)) {
                cur = tbReadSyncHealth(entity);
            }
            if (!Float.isNaN(cur) && (Float.isNaN(v) || Float.isInfinite(v) || v < cur)) {
                tbFieldEvent("写health字段回滚(PROTECTED)", entity, st, v + "/cur=" + cur);
                return;
            }
        }
        if (f != null) {
            try {
                f.setFloat(entity, v);
            } catch (Throwable ignored) {
            }
        } else {
            tbFieldEvent("写health字段(无字段)", entity, st, Float.valueOf(v));
        }
    }

    /** 【P1-5】同步槽读（SynchedEntityData.m_135370_）：ERASED 血槽→0，其余转发。 */
    public static Object tbSyncGet(Object data, Object accessor) {
        Object entity = tbManagerEntity(data);
        boolean healthAcc = tbIsHealthAccessor(entity, accessor);
        if (healthAcc) {
            int st = tbKillState(entity);
            if (st == 2) {
                tbFieldEvent("同步槽读→0(ERASED)", entity, st, accessor);
                return Float.valueOf(0.0F);
            }
            if (st == 0 && tbWard(entity)) {
                return Float.valueOf(20.0F);
            }
        }
        try {
            Class<?> accCls = tbLoadClass("net.minecraft.network.syncher.EntityDataAccessor", data);
            if (accCls == null && accessor != null) {
                accCls = accessor.getClass();
            }
            java.lang.reflect.Method m = methodFor(data, "SynchedEntityData#get",
                    new String[]{"m_135370_", "get"},
                    new Class<?>[]{accCls}, null);
            if (m != null) {
                return m.invoke(data, accessor);
            }
        } catch (Throwable ignored) {
        }
        if (healthAcc) {
            float hp = tbReadSyncHealth(entity);
            return Float.valueOf(Float.isNaN(hp) ? 0.0F : hp);
        }
        return null;
    }

    /** 【P1-5】同步槽写（m_135381_）：ERASED 血槽强制写 0；PROTECTED 血槽降级/NaN 回滚；其余转发。 */
    public static void tbSyncSet(Object data, Object accessor, Object value) {
        Object entity = tbManagerEntity(data);
        boolean healthAcc = tbIsHealthAccessor(entity, accessor);
        if (healthAcc) {
            int st = tbKillState(entity);
            if (st == 2) {
                tbFieldEvent("同步槽写→0(ERASED)", entity, st, value);
                value = Float.valueOf(0.0F);
            } else if (st == 1 || (st == 0 && tbWard(entity))) {
                float cur = tbReadSyncHealth(entity);
                float v = tbAsFloat(value);
                if (Float.isNaN(cur) || Float.isNaN(v) || Float.isInfinite(v) || v < cur) {
                    tbFieldEvent("同步槽写回滚(PROTECTED)", entity, st, value + "/cur=" + cur);
                    return;
                }
            }
        }
        try {
            Class<?> accCls = tbLoadClass("net.minecraft.network.syncher.EntityDataAccessor", data);
            if (accCls == null && accessor != null) {
                accCls = accessor.getClass();
            }
            java.lang.reflect.Method m = methodFor(data, "SynchedEntityData#set",
                    new String[]{"m_135381_", "set"},
                    new Class<?>[]{accCls, Object.class}, null);
            if (m != null) {
                m.invoke(data, accessor, value);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【P1-5】同步槽强写（m_276349_(accessor,value,force)）同上，转发 force 重载。 */
    public static void tbSyncSetForce(Object data, Object accessor, Object value, boolean force) {
        Object entity = tbManagerEntity(data);
        boolean healthAcc = tbIsHealthAccessor(entity, accessor);
        if (healthAcc) {
            int st = tbKillState(entity);
            if (st == 2) {
                tbFieldEvent("同步槽强写→0(ERASED)", entity, st, value);
                value = Float.valueOf(0.0F);
            } else if (st == 1 || (st == 0 && tbWard(entity))) {
                float cur = tbReadSyncHealth(entity);
                float v = tbAsFloat(value);
                if (Float.isNaN(cur) || Float.isNaN(v) || Float.isInfinite(v) || v < cur) {
                    tbFieldEvent("同步槽强写回滚(PROTECTED)", entity, st, value + "/cur=" + cur);
                    return;
                }
            }
        }
        try {
            Class<?> accCls = tbLoadClass("net.minecraft.network.syncher.EntityDataAccessor", data);
            if (accCls == null && accessor != null) {
                accCls = accessor.getClass();
            }
            java.lang.reflect.Method m = methodFor(data, "SynchedEntityData#set3",
                    new String[]{"m_276349_", "set"},
                    new Class<?>[]{accCls, Object.class, Boolean.TYPE}, null);
            if (m != null) {
                m.invoke(data, accessor, value, Boolean.valueOf(force));
            } else {
                tbSyncSet(data, accessor, value);
            }
        } catch (Throwable ignored) {
        }
    }

    // ==================================================================================
    // 【20261224 · task-8】PlayerArgGuard 桥：第三方方法入口对 Player 参数调用
    // ----------------------------------------------------------------------------------
    // agent 在**第三方 mod 方法入口**对可守卫的 Player 参数注入：
    //   ALOAD arg; INVOKESTATIC com/terminalbane/core/HookBridge.tbPlayerArgBlocked(Ljava/lang/Object;)Z;
    //   IFEQ next; <默认返回值>
    // 语义：arg 是 net.minecraft.world.entity.player.Player，且我方剑防御对该玩家生效
    //   （HolderWard.swordWardActive：白名单/当前或最近持剑/DefenseSeal/宽限）或属护体真人
    //   （DeathGuard.isProtectedPlayer：换类窗口/死亡/禁移除/读锁保护）⇒ true（第三方方法不执行）。
    //   其余（null/非 Player/未受保护）⇒ false；任何异常一律吞掉返回 false，绝不抛进第三方调用链。
    // 纪律：保持 HookBridge“agent 可共用编译”的约束 —— 不 import net.minecraft、不直接引用 mod 类，
    //   全部走缓存反射（Player 类 + 两个 public static 判定 + GuardEvents 日志）；仅用 java.*。
    // 开关：系统属性 tb.playerArgGuard（默认开；'0'/'false'/'off'/'no' 关闭时恒 false）。
    // 计数/诊断：tbPlayerArgGuardChecks()/Blocks()/Line()，并接入 GuardPulse 自证行。
    // ==================================================================================
    private static final java.util.concurrent.atomic.AtomicLong PLAYER_ARG_CHECKS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong PLAYER_ARG_BLOCKS =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【20261224·lead 建议】我方 mod 自己发起的调用链（栈上出现 com.terminalbane.* 帧）被保护 Player 命中 ⇒
     *  放行（自调用旁路，避免我方反射调第三方 API 时被自己的闸门打断）；单独计数。 */
    private static final java.util.concurrent.atomic.AtomicLong PLAYER_ARG_SELF_BYPASS =
            new java.util.concurrent.atomic.AtomicLong();
    /** 反射缓存：key → Class / Method / PLAYER_ARG_NONE（取不到）。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Object> PLAYER_ARG_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Object>();
    private static final Object PLAYER_ARG_NONE = new Object();
    private static final Object PLAYER_ARG_LOCK = new Object();

    /** tbPlayerArgGuard 是否开启（系统属性 tb.playerArgGuard；默认开，'0'/'false'/'off'/'no' 关闭）。 */
    public static boolean tbPlayerArgGuardEnabled() {
        try {
            String v = System.getProperty("tb.playerArgGuard", "");
            if (v == null) {
                return true;
            }
            String t = v.trim().toLowerCase(java.util.Locale.ROOT);
            return !("0".equals(t) || "false".equals(t) || "off".equals(t) || "no".equals(t));
        } catch (Throwable t) {
            return true; // 属性读不到按默认开启（宁可多护）
        }
    }

    /** 反射取类（缓存；取不到返回 null）。 */
    private static Class<?> paClass(String name) {
        String key = "C:" + name;
        Object c = PLAYER_ARG_CACHE.get(key);
        if (c != null) {
            return c == PLAYER_ARG_NONE ? null : (Class<?>) c;
        }
        synchronized (PLAYER_ARG_LOCK) {
            c = PLAYER_ARG_CACHE.get(key);
            if (c != null) {
                return c == PLAYER_ARG_NONE ? null : (Class<?>) c;
            }
            Class<?> k = null;
            try {
                k = Class.forName(name);
            } catch (Throwable ignored) {
                /* 允许：agent-only 环境没有 Minecraft/mod 类 ⇒ 缓存不可用 */
            }
            PLAYER_ARG_CACHE.put(key, k == null ? PLAYER_ARG_NONE : k);
            return k;
        }
    }

    /** 反射取某 public static 单参方法（缓存；取不到返回 null）。 */
    private static java.lang.reflect.Method paStaticMethod1(String className, String methodName) {
        String key = "M:" + className + "#" + methodName;
        Object c = PLAYER_ARG_CACHE.get(key);
        if (c != null) {
            return c == PLAYER_ARG_NONE ? null : (java.lang.reflect.Method) c;
        }
        synchronized (PLAYER_ARG_LOCK) {
            c = PLAYER_ARG_CACHE.get(key);
            if (c != null) {
                return c == PLAYER_ARG_NONE ? null : (java.lang.reflect.Method) c;
            }
            java.lang.reflect.Method found = null;
            try {
                Class<?> k = paClass(className);
                if (k != null) {
                    java.lang.reflect.Method[] ms = k.getMethods();
                    for (int i = 0; i < ms.length; i++) {
                        java.lang.reflect.Method m = ms[i];
                        if (m != null && methodName.equals(m.getName())
                                && java.lang.reflect.Modifier.isStatic(m.getModifiers())
                                && m.getParameterCount() == 1) {
                            found = m;
                            break;
                        }
                    }
                    if (found != null) {
                        try {
                            found.setAccessible(true);
                        } catch (Throwable ignored) {
                            /* 允许：public 方法不 setAccessible 也能调 */
                        }
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：单方法因实现变化拿不到 ⇒ 该判据不可用 */
            }
            PLAYER_ARG_CACHE.put(key, found == null ? PLAYER_ARG_NONE : found);
            return found;
        }
    }

    /**
     * 【20261227 热修】PlayerArgGuard「受保护」判据缓存：每玩家 100ms 只算一次
     * {@code swordWardActive + isProtectedPlayer}。
     * 本局 805,142 次判据检查/672,635 次拦截，其中多数来自第三方防御调用；原先每次都要做两层判定
     * + 自调用 StackWalker。缓存后同一玩家在 100ms 内只重算一次；装备/护体切换最多延迟 100ms，
     * 主保护链（读/写/死亡/移除闸）不依赖本缓存。
     * 键用 Player 对象本身（Entity 为身份相等），表上限 32 防长期持引用。
     */
    private static final long PLAYER_ARG_PROT_TTL_MS = 100L;
    private static final java.util.concurrent.ConcurrentHashMap<Object, long[]> PLAYER_ARG_PROT_CACHE =
            new java.util.concurrent.ConcurrentHashMap<Object, long[]>();

    /**
     * 【20261224 · task-8】PlayerArgGuard 决策入口（**签名必须保持** {@code public static boolean
     * tbPlayerArgBlocked(Object)}；agent 按名注入 {@code INVOKESTATIC}）。
     *
     * <p>热路径：null/非 Player/开关关 ⇒ 尽快 false；只有 Player 候选才做判据反射。
     *
     * @param arg 第三方方法入口处被守卫的参数（任意对象；只对 Player 生效）
     * @return true = 该参数是我方受保护玩家 ⇒ 调用方应跳过原方法；false = 放行
     */
    public static boolean tbPlayerArgBlocked(Object arg) {
        try {
            if (arg == null) {
                return false;
            }
            // 【20261225 性能】改用强类型快路径：HookBridge 与 HolderWard/DeathGuard 同在 mod 内，
            //   不再每次拦截都 Class.forName + Method.invoke（本局 77,919 次拦截的热路径）。
            if (!(arg instanceof net.minecraft.world.entity.player.Player)) {
                return false;
            }
            if (!tbPlayerArgGuardEnabled()) {
                return false;
            }
            long checks = PLAYER_ARG_CHECKS.incrementAndGet();
            long nowMs = TrustedClock.monoMillis();
            boolean blocked = false;
            long[] cached = PLAYER_ARG_PROT_CACHE.get(arg);
            if (cached != null && nowMs < cached[0]) {
                blocked = cached[1] != 0L;
            } else {
                try {
                    blocked = com.terminalbane.core.HolderWard.swordWardActive((net.minecraft.world.entity.Entity) arg);
                } catch (Throwable ignored) {
                    /* 允许：单判据异常按未命中（最终 catch 兜底返回 false） */
                }
                if (!blocked) {
                    try {
                        blocked = com.terminalbane.core.DeathGuard.isProtectedPlayer((net.minecraft.world.entity.Entity) arg);
                    } catch (Throwable ignored) {
                        /* 允许：同上 */
                    }
                }
                if (PLAYER_ARG_PROT_CACHE.size() > 32) {
                    PLAYER_ARG_PROT_CACHE.clear();
                }
                PLAYER_ARG_PROT_CACHE.put(arg, new long[]{nowMs + PLAYER_ARG_PROT_TTL_MS, blocked ? 1L : 0L});
            }
            if (!blocked) {
                return false;
            }
            // 【20261224 · 自调用旁路】我方 mod 自己经反射/事件回调进入第三方方法时，栈上会有 com.terminalbane.* 帧；
            //   此时放行（否则我们调用第三方 API 带受保护玩家会被自己的 PlayerArgGuard 拦掉）。第三方自发调用
            //   （游戏 tick/第三方自己的线程）栈上没有我方帧 ⇒ 照拦。只在“本会拦截”的冷路径抓栈。
            if (isSelfInitiatedCall()) {
                PLAYER_ARG_SELF_BYPASS.incrementAndGet();
                return false;
            }
            long blocks = PLAYER_ARG_BLOCKS.incrementAndGet();
            reportPlayerArgBlock(checks, blocks);
            return true;
        } catch (Throwable ignored) {
            return false; // 绝不把异常抛进第三方方法调用链
        }
    }

    /**
     * 【20261224 · 自调用旁路判据】当前调用栈（仅前 ~28 帧）是否出现 com.terminalbane.* 帧（跳过 JDK 与 HookBridge 自身）。
     * <p>为什么不是“第一个非 JDK 帧”：agent 注入在第三方方法入口，栈顶第一个非 JDK 帧永远是第三方目标类；
     * 我方发起的调用链里我方帧在它**下面**（夹着 java.lang.reflect / MethodHandle 帧）。所以扫前 28 帧，
     * 出现任何 com.terminalbane.*（非 HookBridge）即判自调用。只在“Player 受保护、本应拦截”的冷路径调用，
     * 用 Throwable.getStackTrace（兼容 agent --release 8 共用编译，不引入 StackWalker）。
     */
    private static final java.lang.StackWalker TB_STACK_WALKER = java.lang.StackWalker.getInstance();

    private static boolean isSelfInitiatedCall() {
        try {
            // 【20261225 性能】原实现每次拦截 new Throwable().getStackTrace()（整条栈+数组分配，77,919 次）。
            //   StackWalker 惰性取帧、最多 28 帧、命中我方帧即短路；语义不变（跳过 HookBridge 自身）。
            return TB_STACK_WALKER.walk(frames -> frames
                    .limit(28L)
                    .anyMatch(fr -> {
                        String cn = fr.getClassName();
                        return cn != null && cn.startsWith("com.terminalbane.")
                                && !cn.startsWith("com.terminalbane.core.HookBridge");
                    }));
        } catch (Throwable ignored) {
            /* 允许：抓栈失败按“非自调用”处理（照拦，保护优先） */
            return false;
        }
    }

    /** 记一次拦截：按调用点/全局 10s 节流（同窗口只出一条），附调用点与累计；通知 GuardEvents（反射）。 */
    private static void reportPlayerArgBlock(long checks, long blocks) {
        try {
            String extra = throttle("playerArgGuard");
            if (extra == null) {
                return; // 10s 窗口内已出过一条（计数仍已累计）
            }
            String who;
            try {
                who = caller();
            } catch (Throwable ignored) {
                who = "?";
            }
            String msg = "[PlayerArgGuard·桥] 第三方方法参数命中我方受保护玩家 ⇒ 已拦截调用（调用点=" + who
                    + "，累计拦截 " + blocks + " 次/判据检查 " + checks + " 次）" + extra;
            log(msg);
            event(msg);
            try {
                Class<?> ge = paClass("com.terminalbane.core.GuardEvents");
                if (ge != null) {
                    java.lang.reflect.Method rt = ge.getMethod("reportThrottled", String.class, String.class);
                    rt.invoke(null, "tbPlayerArgGuard", msg);
                }
            } catch (Throwable ignored) {
                /* 允许：GuardEvents 不可用（agent-only）时已有 HookBridge 日志/事件环 */
            }
        } catch (Throwable ignored) {
            /* 允许：留痕失败不影响已决定的拦截 */
        }
    }

    /** PlayerArgGuard 判据检查次数（Player 候选、开关开）。 */
    public static long tbPlayerArgGuardChecks() {
        return PLAYER_ARG_CHECKS.get();
    }

    /** PlayerArgGuard 实际拦截次数。 */
    public static long tbPlayerArgGuardBlocks() {
        return PLAYER_ARG_BLOCKS.get();
    }

    /** PlayerArgGuard 因“我方自调用”而放行的次数（仅日志/诊断，不计入拦截）。 */
    public static long tbPlayerArgGuardSelfBypass() {
        return PLAYER_ARG_SELF_BYPASS.get();
    }

    /** 诊断短行：查/拦/开关/判据就绪情况。 */
    public static String tbPlayerArgGuardLine() {
        try {
            boolean on = tbPlayerArgGuardEnabled();
            boolean ward = paStaticMethod1("com.terminalbane.core.HolderWard", "swordWardActive") != null;
            boolean dg = paStaticMethod1("com.terminalbane.core.DeathGuard", "isProtectedPlayer") != null;
            return "玩家参数闸=查" + PLAYER_ARG_CHECKS.get() + "/拦" + PLAYER_ARG_BLOCKS.get()
                    + "/自放" + PLAYER_ARG_SELF_BYPASS.get()
                    + "/" + (on ? "开" : "关(属性)") + "/判据=" + (ward ? "剑卫" : "-")
                    + (dg ? "+死亡闸" : "");
        } catch (Throwable t) {
            return "玩家参数闸=?";
        }
    }

    // ==================================================================================
    // 【20261224】Unsafe 头写闸（对象头 klass 指针 / 绝对地址写）
    // ----------------------------------------------------------------------------------
    // agent 的 @third 规则把第三方对 Unsafe.putLong/putAddress(Object,long,long) 的调用改指到这里。
    //   offset == 8  ⇒ 对象头 klass 指针（HotSpot 64 位压缩类指针布局）⇒ 第三方一律拦截 + 留证；
    //                   否则任何“恢复渲染器/恢复 EntityType”的 Unsafe 改写都会把共享对象变成另一类，
    //                   触发下游 ClassCastException（2026-12-24 22:42 局：某实体模组 被 某渲染实体Renderer 强转）。
    //   其它 offset  ⇒ 正常字段写入，原样委托回真实 Unsafe（保持第三方模组正常功能）。
    // 结构性判据：只看 offset，不认任何 mod 名字。
    // ==================================================================================
    private static final ConcurrentHashMap<Class<?>, java.lang.reflect.Method> UNSAFE_PUT_LONG =
            new ConcurrentHashMap<Class<?>, java.lang.reflect.Method>();
    private static final ConcurrentHashMap<Class<?>, java.lang.reflect.Method> UNSAFE_PUT_ADDRESS =
            new ConcurrentHashMap<Class<?>, java.lang.reflect.Method>();
    private static final java.util.concurrent.atomic.AtomicLong UNSAFE_HEADER_BLOCKS =
            new java.util.concurrent.atomic.AtomicLong();

    /** {@code Unsafe.putLong(Object,long,long)} 的第三方护栏。 */
    public static void tbUnsafePutLong(Object unsafe, Object target, long offset, long value) {
        unsafeWrite(unsafe, target, offset, value, "putLong");
    }

    /** {@code Unsafe.putAddress(Object,long,long)} 的第三方护栏。 */
    public static void tbUnsafePutAddress(Object unsafe, Object target, long offset, long value) {
        unsafeWrite(unsafe, target, offset, value, "putAddress");
    }

    private static void unsafeWrite(Object unsafe, Object target, long offset, long value, String name) {
        try {
            if (offset == 8L) {
                long n = UNSAFE_HEADER_BLOCKS.incrementAndGet();
                String extra = throttle("unsafeHeaderWrite");
                if (extra != null) {
                    String who;
                    try {
                        who = caller();
                    } catch (Throwable ignored) {
                        who = "?";
                    }
                    String msg = "[Unsafe头写闸] 第三方试图改写对象头/类指针（" + name
                            + " offset=8）⇒ 已拦截（调用点=" + who + "，累计 " + n + " 次）" + extra;
                    log(msg);
                    event(msg);
                }
                return;
            }
            if (unsafe == null || target == null) {
                return;
            }
            ConcurrentHashMap<Class<?>, java.lang.reflect.Method> cache =
                    "putAddress".equals(name) ? UNSAFE_PUT_ADDRESS : UNSAFE_PUT_LONG;
            java.lang.reflect.Method m = cache.get(unsafe.getClass());
            if (m == null) {
                m = unsafe.getClass().getMethod(name, Object.class, long.class, long.class);
                try {
                    m.setAccessible(true);
                } catch (Throwable ignored) {
                    /* 允许：公共方法无需 setAccessible */
                }
                cache.put(unsafe.getClass(), m);
            }
            m.invoke(unsafe, target, Long.valueOf(offset), Long.valueOf(value));
        } catch (Throwable ignored) {
            /* 允许：委托失败（例如模块不可访问）时宁可丢这一次第三方写入，也不影响主进程 */
        }
    }

}
