package com.terminalbane.agent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修465 · 对等反制之二（agent 侧）：模块手术症状哨兵（对 {@code ModuleSurgery}）】。
 *
 * <p>对手 coremod 层的 {@code ModuleSurgery} 打的是 **Java 模块层**：给 `java.base` 加 `opens/exports`
 * （好让它的反射能钻进 JDK 内部）、重定义模块图，等等。这类动作**不会报错、日志里也看不出来**。
 *
 * <p>做法：**给模块层拍基线 + 复查**（结构判据，不看是谁）：
 * <ol>
 *   <li>对 `java.base` 里一组**敏感包**逐条记录 {@code isOpen(pkg)}；</li>
 *   <li>每 60s 复查：状态变化（尤其 false→true = 被 opens）⇒ 台账
 *       「{@code java.base} 的包 X opens a→b ⇒ 疑被 redefineModule 手术」+ 计数；</li>
 *   <li>同时记录**引导层模块数**（`ModuleLayer.boot().modules().size()`）：变化 ⇒ 点名；</li>
 *   <li>顺手确认封堵在位：第三方对 {@code Instrumentation.redefineModule} 的调用已由
 *       {@code DEFAULT_INSTR_BLOCKS} 哑火。</li>
 * </ol>
 * 实现注意：agent 主体以 **Java 8** 为目标编译（`--release 8`），而模块 API 是 Java 9+ ⇒
 * 因此这里**全部用反射**访问（运行时是 JRE 17，能拿到）；拿不到就静默跳过（不假装成功）。
 */
public final class ModuleWatch {

    /** 模块层状态变化次数（opens 变化）。 */
    public static final AtomicLong CHANGES = new AtomicLong();
    /** 模块数量变化次数。 */
    public static final AtomicLong COUNT_CHANGES = new AtomicLong();
    /** 轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long TICK_MS = 60000L;

    /** 敏感包（"反射/内部访问"常被 opens 的目标）。 */
    private static final String[] PKGS = {
            "java.lang", "java.lang.reflect", "java.lang.invoke", "java.lang.module",
            "java.io", "java.nio.file", "java.util", "java.util.concurrent",
            "jdk.internal.misc", "jdk.internal.reflect", "jdk.internal.loader",
            "sun.misc", "sun.reflect", "sun.nio.ch"
    };

    private static volatile boolean started = false;
    private static Map<String, Boolean> baseOpen = null;
    private static volatile int baseModules = -1;

    private ModuleWatch() {
    }

    public static void start() {
        if (started) {
            return;
        }
        started = true;
        ThreadGuard.runLoop("modulewatch", new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(TICK_MS);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    try {
                        snapshot(false);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        try {
            snapshot(true);
        } catch (Throwable ignored) {
        }
        AgentLog.info("[修465 模块哨兵] 已接线（java.base 敏感包 opens 基线 + 引导层模块数基线，每 60s；"
                + "第三方 redefineModule 已在 DEFAULT_INSTR_BLOCKS 哑火）");
    }

    private static void snapshot(boolean first) {
        ROUNDS.incrementAndGet();
        // 【车45CW ·修572】★启动静默期不做反射探针★：
        //   本哨兵靠 `Method.invoke` + `Class.forName("java.lang.ModuleLayer")` 探模块；
        //   ——`Method.invoke` 在第 15 次左右会**膨胀成字节码 accessor**（= 定义新类），
        //   ——`Class.forName` 本身也会触发类加载。
        //   装模期别人正持有类加载锁（Mixer/supersteve 的 Agt$Tsf…）⇒ 我们去加载类就会**死锁**
        //   （10-02 15:10 快照实证：`tb-modulewatch-Worker BLOCKED` 卡在 supersteve 的 ClassFixer.transform 里）。
        if (!first && !com.terminalbane.agent.TBAgent.gameReadyConfirmed()) {
            return;
        }
        Object base = baseModule();
        if (base == null) {
            if (first) {
                AgentLog.info("[修465 模块哨兵] 本运行时拿不到模块 API（Java 8？）⇒ 本哨兵待机");
            }
            return;
        }
        Map<String, Boolean> open = new LinkedHashMap<String, Boolean>();
        for (int i = 0; i < PKGS.length; i++) {
            Boolean o = isOpen(base, PKGS[i]);
            if (o != null) {
                open.put(PKGS[i], o);
            }
        }
        int moduleCount = bootModuleCount();
        if (first) {
            baseOpen = open;
            baseModules = moduleCount;
            AgentLog.info("[修465 模块哨兵] 基线：java.base 敏感包 " + open.size() + " 条已记录｜引导层模块数 "
                    + moduleCount);
            return;
        }
        if (baseOpen != null) {
            for (Map.Entry<String, Boolean> e : open.entrySet()) {
                Boolean was = baseOpen.get(e.getKey());
                if (was != null && !was.equals(e.getValue())) {
                    CHANGES.incrementAndGet();
                    AgentLog.warn("[修465 模块哨兵] java.base 的包「" + e.getKey() + "」opens 状态 "
                            + was + " → " + e.getValue()
                            + " ⇒ 疑被 redefineModule 类手法“手术”（累计 " + CHANGES.get() + " 次）");
                }
            }
        }
        if (baseModules >= 0 && moduleCount > 0 && moduleCount != baseModules) {
            COUNT_CHANGES.incrementAndGet();
            AgentLog.warn("[修465 模块哨兵] 引导层模块数 " + baseModules + " → " + moduleCount
                    + " ⇒ 模块被增/删（累计 " + COUNT_CHANGES.get() + " 次）");
            baseModules = moduleCount;
        }
    }

    // ---------------------------------------------------------------- 反射访问（Java 8 可编译）
    private static Object baseModule() {
        try {
            java.lang.reflect.Method m = Class.class.getMethod("getModule");
            return m.invoke(Object.class);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Boolean isOpen(Object module, String pkg) {
        try {
            java.lang.reflect.Method m = module.getClass().getMethod("isOpen", String.class);
            Object r = m.invoke(module, pkg);
            return (r instanceof Boolean) ? (Boolean) r : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int bootModuleCount() {
        try {
            Class<?> ml = Class.forName("java.lang.ModuleLayer");
            Object boot = ml.getMethod("boot").invoke(null);
            Object mods = boot.getClass().getMethod("modules").invoke(boot);
            if (mods instanceof java.util.Set) {
                return ((java.util.Set<?>) mods).size();
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** 自证行片段。 */
    public static String line() {
        return "模块哨兵=变" + CHANGES.get() + "/数变" + COUNT_CHANGES.get() + "/巡" + ROUNDS.get();
    }
}