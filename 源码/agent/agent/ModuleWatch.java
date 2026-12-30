package com.terminalbane.agent;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修465】模块手术症状哨兵：**module graph 基线对账**。
 *
 * <p>盯两件事：① 引导层模块数变化（有人把模块偷加/偷删）；② java.base 对几个关键包的
 * {@code isOpen} 状态变化（有人把内部包 opens 掉，等于开了一扇后门）。
 *
 * <p>为什么全程反射：agent 用 {@code --release 8} 编译，{@code java.lang.Module} / {@code ModuleLayer}
 * 是 Java 9+ 的 API，直接引用编译不过。
 *
 * <p>纪律：只记账 + WARN，不动手（对照 某内容模组 的 MyWatcher：它检测到就 System.exit，我们不学这条）。
 */
public final class ModuleWatch {

    public static final AtomicLong CHANGES = new AtomicLong();
    public static final AtomicLong COUNT_CHANGES = new AtomicLong();
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long TICK_MS = 15000L;
    /** 关注的包：反射/内部/并发/IO 这些"开了就能做事"的面。 */
    private static final String[] PKGS = {
            "java.lang", "java.lang.reflect", "java.lang.invoke",
            "java.util", "java.util.concurrent", "java.nio", "java.io",
            "sun.misc", "jdk.internal.misc", "jdk.internal.access", "jdk.internal.reflect"
    };
    private static volatile boolean started;
    private static volatile Map<String, Boolean> baseOpen;
    private static volatile int baseModules;

    private ModuleWatch() {
    }

    /** 【修465】启动哨兵（幂等）。 */
    public static void start() {
        if (started) {
            return;
        }
        started = true;
        try {
            snapshot(false);
            Thread t = new Thread(() -> {
                while (true) {
                    try {
                        Thread.sleep(TICK_MS);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    snapshot(true);
                }
            }, "tb-modulewatch");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        } catch (Throwable th) {
            AgentLog.count("silent:ModuleWatch.start");
        }
    }

    /** 拍一次快照；report=true 时把差异记进账本。 */
    private static void snapshot(boolean report) {
        try {
            ROUNDS.incrementAndGet();
            int count = bootModuleCount();
            Map<String, Boolean> now = new HashMap<String, Boolean>();
            Object base = baseModule();
            for (String pkg : PKGS) {
                now.put(pkg, isOpen(base, pkg));
            }
            if (!report) {
                baseOpen = now;
                baseModules = count;
                return;
            }
            if (baseModules > 0 && count != baseModules) {
                COUNT_CHANGES.incrementAndGet();
                AgentLog.warn("[修465 模块图] 引导层模块数变化：" + baseModules + " → " + count);
                baseModules = count;
            }
            Map<String, Boolean> old = baseOpen;
            if (old != null) {
                for (String pkg : PKGS) {
                    Boolean was = old.get(pkg);
                    Boolean is = now.get(pkg);
                    if (was != null && is != null && !was.equals(is)) {
                        CHANGES.incrementAndGet();
                        AgentLog.warn("[修465 模块图] java.base opens 状态变化：" + pkg
                                + " " + was + " → " + is);
                    }
                }
            }
            baseOpen = now;
        } catch (Throwable t) {
            AgentLog.count("silent:ModuleWatch.snapshot");
        }
    }

    /** 引导层 ModuleLayer 对象（反射；拿不到返回 null）。 */
    private static Object baseModule() {
        try {
            Class<?> layer = Class.forName("java.lang.ModuleLayer");
            Object boot = layer.getMethod("boot").invoke(null);
            return boot;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 取 java.base 模块对象（从 ModuleLayer 反射拿）。 */
    private static Object javaBase(Object layer) {
        try {
            if (layer == null) {
                return null;
            }
            Object mods = layer.getClass().getMethod("modules").invoke(layer);
            if (!(mods instanceof Set)) {
                return null;
            }
            for (Object m : (Set<?>) mods) {
                if (m == null) {
                    continue;
                }
                Object n = m.getClass().getMethod("getName").invoke(m);
                if ("java.base".equals(n)) {
                    return m;
                }
            }
        } catch (Throwable t) {
            AgentLog.count("silent:ModuleWatch.javaBase");
        }
        return null;
    }

    /** 反射问 {@code Module.isOpen(pkg)}；拿不到模块/异常 ⇒ false。 */
    private static Boolean isOpen(Object layer, String pkg) {
        try {
            Object base = javaBase(layer);
            if (base == null) {
                return Boolean.FALSE;
            }
            Object v = base.getClass().getMethod("isOpen", String.class).invoke(base, pkg);
            return v instanceof Boolean ? (Boolean) v : Boolean.FALSE;
        } catch (Throwable t) {
            return Boolean.FALSE;
        }
    }

    private static int bootModuleCount() {
        try {
            Object layer = baseModule();
            if (layer == null) {
                return -1;
            }
            Object mods = layer.getClass().getMethod("modules").invoke(layer);
            return mods instanceof Set ? ((Set<?>) mods).size() : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    public static String line() {
        return "模块图=轮" + ROUNDS.get() + "/变" + CHANGES.get() + "/数变" + COUNT_CHANGES.get();
    }
}
