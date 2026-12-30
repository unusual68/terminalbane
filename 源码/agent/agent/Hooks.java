package com.terminalbane.agent;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 被注入到对手类字节码里的运行时钩子（第28轮：**bootstrap 自包含版**）。
 * <p>
 * 【为什么自包含】本类会被"委派链最终到 bootstrap"的类加载器（ModLauncher 的
 * TransformingClassLoader 等）解析 —— agent jar 通过
 * {@code Instrumentation#appendToBootstrapClassLoaderSearch} 注入 bootstrap 搜索，因此：
 * <ul>
 *   <li>只允许引用 {@code java.*}（bootstrap 可见）；</li>
 *   <li><b>不能</b>引用 agent 侧其它类（它们活在 system 域，bootstrap 看不到）；</li>
 *   <li>开关（exit/线程/strict/日志路径）由 agent（system 域）与 mod 通过反射显式设置。</li>
 * </ul>
 * 【为什么之前崩】旧版 Hooks 引用了 AgentLog/AgentConfig（system 域），对手类一旦执行到被替换的
 * 调用点 → 解析 Hooks → 委派到 bootstrap 找不到 → NoClassDefFoundError（第27轮修4 实测崩溃）。
 */
/**
 * 【第32轮修211】审计结论：本类为早期“引导域钩子”的遗留备用实现；
 * 当前所有调用点改写实际跳板 = mod 域 {@code com.terminalbane.core.HookBridge}（第28轮修3 起），
 * 本类暂无调用者（setSwitches / setStrict 等由历史设计保留）。保留备查、不影响功能。
 */
public final class Hooks {

    // ---- 由 agent/mod 设置的开关（默认保守） ----

    private static volatile boolean exitGuard = true;
    private static volatile boolean threadBlock = true;
    private static volatile boolean threadMark = true;

    // ===== 第31轮修53：线程拦截统计（供界面显示 / 审计）=====
    /** 已拦截的第三方线程数。 */
    private static final java.util.concurrent.atomic.AtomicInteger THREAD_BLOCKED =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 只标记的第三方线程数。 */
    private static final java.util.concurrent.atomic.AtomicInteger THREAD_MARKED =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 最近的线程事件（名称 + 发起者，最多 20 条）。 */
    public static final java.util.List<String> THREAD_EVENTS =
            java.util.Collections.synchronizedList(new java.util.ArrayList<String>());

    private static void recordThread(String text) {
        try {
            synchronized (THREAD_EVENTS) {
                if (THREAD_EVENTS.size() >= 20) {
                    THREAD_EVENTS.remove(0);
                }
                THREAD_EVENTS.add(text);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 界面用：线程拦截摘要。 */
    public static String threadSummary() {
        try {
            int b = THREAD_BLOCKED.get();
            int m = THREAD_MARKED.get();
            if (b == 0 && m == 0) {
                return "0 个（尚未拦到第三方线程）";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("拦截 ").append(b).append(" 个 / 标记 ").append(m).append(" 个");
            synchronized (THREAD_EVENTS) {
                if (!THREAD_EVENTS.isEmpty()) {
                    sb.append("；最近：").append(THREAD_EVENTS.get(THREAD_EVENTS.size() - 1));
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "（读取失败）";
        }
    }
    private static volatile boolean strict = false;
    private static volatile String logFile = "/storage/emulated/0/FCL/terminalbane-agent.log";

    private static final int EVENT_MAX = 64;
    private static final ConcurrentLinkedDeque<String> EVENTS = new ConcurrentLinkedDeque<>();

    private Hooks() {
    }

    // ---- 配置入口（反射调用；给 agent 与 mod 用） ----

    public static void setSwitches(boolean exitGuard, boolean threadBlock, boolean threadMark, boolean strict) {
        Hooks.exitGuard = exitGuard;
        Hooks.threadBlock = threadBlock;
        Hooks.threadMark = threadMark;
        Hooks.strict = strict;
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
            logFile = path;
        }
    }

    public static boolean strict() {
        return strict;
    }

    // ---- 事件环（供 GUI 反射读取） ----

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
            String time = new SimpleDateFormat("HH:mm:ss").format(new Date());
            EVENTS.addFirst("[" + time + "] " + msg);
            while (EVENTS.size() > EVENT_MAX) {
                EVENTS.pollLast();
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- 日志（自包含：stdout + 文件 append） ----

    private static void log(String msg) {
        try {
            System.out.println("[TerminalBane-Agent] [HOOK] " + msg);
        } catch (Throwable ignored) {
        }
        // 【修1081-M14】try/finally close：原来写中途抛异常（磁盘满/权限）会泄漏句柄；
        //   且这里是热路径（exec/load/thread 拦截每事件一写），保证必关。
        FileWriter fw = null;
        try {
            fw = new FileWriter(logFile, true);
            fw.write("[" + new SimpleDateFormat("MM-dd HH:mm:ss").format(new Date()) + "] [HOOK] " + msg + "\n");
        } catch (Throwable ignored) {
        } finally {
            if (fw != null) {
                try {
                    fw.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ==================================================================
    // 以下为"被替换的调用点"目标（签名与 BytecodeEditor 约定一致）
    // ==================================================================

    /**
     * 对手调用 System.exit。
     *
     * <p>【修420 · 缺口 C5】原来 {@code exitGuard} 关掉时会**透传真实退出** ⇒ 对手一触发游戏就关。
     * 现在改为**永远吞掉 + 记账**；只保留一个显式口子：启动参数带 {@code -Dtb.allowExit=true}
     * 时才真的退出（默认关，避免被对手用"改开关"的方式间接拿到退出权）。
     */
    public static void exit(int code) {
        if (Boolean.getBoolean("tb.allowExit")) {
            log("显式放行（-Dtb.allowExit=true）⇒ 真正退出 System.exit(" + code + ")");
            System.exit(code);
            return;
        }
        SWALLOWED.incrementAndGet();
        log("已吞掉 System.exit(" + code + ") ← " + caller());
        event("已吞掉 System.exit(" + code + ") ← " + caller());
    }

    /** 【修420】被吞掉的退出次数（体检/统计用）。 */
    public static final java.util.concurrent.atomic.AtomicLong SWALLOWED =
            new java.util.concurrent.atomic.AtomicLong();

    /** 对手调用 Runtime.halt —— **永远吞掉 + 记账**（【修420】与 exit 统一口径）。 */
    public static void halt(Runtime runtime, int code) {
        if (Boolean.getBoolean("tb.allowExit")) {
            log("显式放行（-Dtb.allowExit=true）⇒ 真正 halt(" + code + ")");
            runtime.halt(code);
            return;
        }
        SWALLOWED.incrementAndGet();
        log("已吞掉 Runtime.halt(" + code + ") ← " + caller());
        event("已吞掉 Runtime.halt(" + code + ") ← " + caller());
    }

    /** 对手调用 Runtime.exit —— **永远吞掉 + 记账**（【修420】三处退出入口统一口径）。 */
    public static void runtimeExit(Runtime runtime, int code) {
        if (Boolean.getBoolean("tb.allowExit")) {
            log("显式放行（-Dtb.allowExit=true）⇒ 真正 exit(" + code + ")");
            runtime.exit(code);
            return;
        }
        SWALLOWED.incrementAndGet();
        log("已吞掉 Runtime.exit(" + code + ") ← " + caller());
        event("已吞掉 Runtime.exit(" + code + ") ← " + caller());
    }

    /** 对手想启动一个线程。 */
    public static void start(Thread thread) {
        if (thread == null) {
            return;
        }
        if (threadBlock) {
            // 【修626-G】熔断感知：该机制被自适应熔断时只记账、放行（避免同一个坑反复踩出硬终止）
            if (ActionLedger.fused("threadBlock")) {
                ActionLedger.record("threadBlock", "已熔断⇒放行「" + thread.getName() + "」← " + caller());
            } else {
                THREAD_BLOCKED.incrementAndGet();
                recordThread("已阻止「" + thread.getName() + "」← " + caller());
                ActionLedger.record("threadBlock", "已阻止「" + thread.getName() + "」← " + caller());
                log("线程拦截：已阻止对手线程「" + thread.getName() + "」← " + caller());
                event("线程拦截：" + thread.getName() + " ← " + caller());
                return; // 不启动
            }
        }
        if (threadMark) {
            THREAD_MARKED.incrementAndGet();
            recordThread("标记「" + thread.getName() + "」← " + caller());
            event("线程标记：" + thread.getName() + " ← " + caller());
        }
        try {
            thread.start();
        } catch (Throwable ignored) {
        }
    }

    /** System.load（审计 + 转发；严格模式拒绝）。 */
    public static void nativeLoad(String path) {
        log("Native 加载（审计）：" + caller() + " → System.load(" + path + ")");
        if (strict) {
            log("严格模式已阻止：" + caller() + " → System.load(" + path + ")");
            return;
        }
        try {
            System.load(path);
        } catch (Throwable ignored) {
        }
    }

    /** System.loadLibrary（审计 + 转发；严格模式拒绝）。 */
    public static void nativeLoadLib(String lib) {
        log("Native 加载（审计）：" + caller() + " → System.loadLibrary(" + lib + ")");
        if (strict) {
            log("严格模式已阻止：" + caller() + " → loadLibrary(" + lib + ")");
            return;
        }
        try {
            System.loadLibrary(lib);
        } catch (Throwable ignored) {
        }
    }

    /** Runtime.exec(String)（审计 + 转发；严格模式拒绝）。 */
    public static Process exec(Runtime runtime, String command) {
        log("进程执行（审计）：" + caller() + " → exec(" + command + ")");
        if (strict) {
            log("严格模式已阻止：" + caller() + " → exec(" + command + ")");
            return null;
        }
        try {
            return runtime.exec(command);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Runtime.exec(String[])（审计 + 转发；严格模式拒绝）。 */
    public static Process execA(Runtime runtime, String[] command) {
        log("进程执行（审计）：" + caller() + " → exec(" + safeJoin(command) + ")");
        if (strict) {
            return null;
        }
        try {
            return runtime.exec(command);
        } catch (Throwable t) {
            return null;
        }
    }

    /** ProcessBuilder.start（审计 + 转发；严格模式拒绝）。 */
    public static Process pbStart(ProcessBuilder pb) {
        String cmd = "?";
        try {
            cmd = String.valueOf(pb.command());
        } catch (Throwable ignored) {
        }
        log("进程执行（审计）：" + caller() + " → ProcessBuilder.start(" + cmd + ")");
        if (strict) {
            log("严格模式已阻止：" + caller() + " → ProcessBuilder.start(" + cmd + ")");
            return null;
        }
        try {
            return pb.start();
        } catch (Throwable t) {
            return null;
        }
    }

    /** Thread.setContextClassLoader（审计 + 转发）。 */
    public static void setTCCL(Thread thread, ClassLoader loader) {
        log("ClassLoader 设置（审计）：" + caller() + " → setContextClassLoader(" + (loader == null ? "null" : loader.getClass().getName()) + ")");
        try {
            thread.setContextClassLoader(loader);
        } catch (Throwable ignored) {
        }
    }

    /** Class.forName(String)（审计 Unsafe 获取 + 转发）。 */
    public static Class<?> forName(String name) throws ClassNotFoundException {
        auditClassName(name);
        return Class.forName(name);
    }

    /** Class.forName(String, boolean, ClassLoader)（审计 + 转发）。 */
    public static Class<?> forName3(String name, boolean initialize, ClassLoader loader) throws ClassNotFoundException {
        auditClassName(name);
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
        log("运行时定义类（审计）：" + caller() + " → Lookup.defineClass（" + (bytes == null ? 0 : bytes.length) + " bytes）");
        try {
            java.lang.reflect.Method m = lookup.getClass().getMethod("defineClass", byte[].class);
            m.setAccessible(true);
            return (Class<?>) m.invoke(lookup, new Object[]{bytes});
        } catch (Throwable t) {
            return null;
        }
    }

    /** File.delete（审计 + 转发；严格模式拒绝）。 */
    public static boolean fileDelete(File file) {
        log("文件删除（审计）：" + caller() + " → delete(" + file + ")");
        if (strict) {
            log("严格模式已阻止：" + caller() + " → delete(" + file + ")");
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
        log("文件删除（审计）：" + caller() + " → deleteOnExit(" + file + ")");
        try {
            file.deleteOnExit();
        } catch (Throwable ignored) {
        }
    }

    /** System.setProperty（审计 + 转发；严格模式拒绝）。 */
    public static String setProperty(String key, String value) {
        log("系统属性写（审计）：" + caller() + " → setProperty(" + key + ", " + value + ")");
        if (strict) {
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
        log("系统属性写（审计）：" + caller() + " → clearProperty(" + key + ")");
        if (strict) {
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
        log("进程销毁（审计）：" + caller() + " → Process.destroy");
        if (strict) {
            return;
        }
        try {
            process.destroy();
        } catch (Throwable ignored) {
        }
    }

    /** Process.destroyForcibly（审计 + 转发）。 */
    public static Process destroyForcibly(Process process) {
        log("进程销毁（审计）：" + caller() + " → Process.destroyForcibly");
        if (strict) {
            return null;
        }
        try {
            return process.destroyForcibly();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String safeJoin(String[] arr) {
        try {
            return arr == null ? "null" : String.join(" ", arr);
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 当前调用者（对手类），形如 a.b.C#method（跳过本类自己的帧）。 */
    private static String caller() {
        try {
            StackTraceElement[] st = rawStack();
            for (int i = 1; i < st.length && i < 8; i++) {
                String cls = st[i].getClassName();
                if (!cls.startsWith("com.terminalbane.agent.")) {
                    return cls + "#" + st[i].getMethodName();
                }
            }
        } catch (Throwable ignored) {
        }
        return "?";
    }
    /** 【第32轮修160】先触发懒填充，再优先 Unsafe 直读“未净化”栈（防对手堆栈伪装）；失败回退 getStackTrace()。 */
    private static StackTraceElement[] rawStack() {
        Throwable t = new Throwable();
        try {
            t.getStackTrace();
        } catch (Throwable ignored) {
        }
        try {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object u = uf.get(null);
            java.lang.reflect.Method ofm = uc.getMethod("objectFieldOffset", java.lang.reflect.Field.class);
            long off = ((Number) ofm.invoke(u, Throwable.class.getDeclaredField("stackTrace"))).longValue();
            java.lang.reflect.Method g = uc.getMethod("getObject", Object.class, long.class);
            Object v = g.invoke(u, t, Long.valueOf(off));
            if (v instanceof StackTraceElement[]) {
                StackTraceElement[] arr = (StackTraceElement[]) v;
                if (arr.length > 0) {
                    return arr;
                }
            }
        } catch (Throwable ignored) {
        }
        return t.getStackTrace();
    }
}