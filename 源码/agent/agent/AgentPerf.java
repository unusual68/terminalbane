package com.terminalbane.agent;

import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 【修626-CS30 · 2026-10-13】**agent 侧帧率记录器**（三种配置都能记）。
 *
 * <p><b>为什么要搬到 agent</b>：用户做三方对照（我方+对手 / 只有对手 / 都没有）时发现
 * FPS 记录器写在 **mod** 里 ⇒ "没有我方 mod"的两局完全没有帧率数据，对照做不成。
 * 而 **javaagent 在三种配置下都在场**（它是 JVM 参数 `-javaagent:terminalbane-agent.jar`），
 * 所以把采样放这里，三种配置都有可比数字。
 *
 * <p><b>怎么拿到 game 的 Class</b>：{@link BaneTransformer} 每次被要求转换类时都会带上
 * {@code ClassLoader}；遇到 {@code net/minecraft/client/Minecraft} 就把它记下来（一次字符串比较的成本）。
 * 之后后台线程用这个 loader 反射取 {@code Minecraft.getInstance()} 与 {@code fps} 字段。
 *
 * <p><b>产出</b>：{@code /storage/emulated/0/FCL/terminalbane-fps-agent.txt}，每 5 秒一行：
 * {@code [mono] fps=N 堆=x% ｜ 会话行…}（文件超 200KB 自动压缩回 200 行）。
 */
public final class AgentPerf {

    private static final String PATH = "/storage/emulated/0/FCL/terminalbane-fps-agent.txt";
    private static final long PERIOD_MS = 5_000L;

    private static volatile ClassLoader mcLoader;
    private static volatile boolean started;
    private static volatile Object mcInstance;
    private static volatile Field fpsField;
    private static volatile boolean resolved;
    // 【2026-10-21 · 评审 P1-4】连续失败上限：拿不到 Minecraft 时不再每 60 秒重试一辈子。
    private static volatile int fpsFailures;
    private static volatile boolean fpsGaveUp;
    /** 【修654】放弃后的下一次重试时刻（System.nanoTime）。 */
    private static volatile long fpsRetryAt;
    /** 【修654b】mcLoader 是否来自 transformer 的真实观测（禁止用猜的 TCCL 反射游戏类）。 */
    private static volatile boolean loaderFromGame;
    /** 【修654b】允许开始反射的最早时刻（Minecraft 定义完成后 15s）。 */
    private static volatile long fpsAllowedAt;
    /** 【修655 · 生产事故】**游戏是否已完全加载**：mod 装载期绝不反射 Minecraft 成员。 */
    private static volatile boolean gameReady;
    /** 【修655】探针类：它出现 = mod 装载与资源加载都已完成（Forge 事件类已定稿）。 */
    private static final String[] READY_PROBES = {
            "net.minecraft.client.gui.screens.TitleScreen",
            "net.minecraft.client.gui.screens.ConnectScreen",
    };
    /** 【P0-2026-10-30】首次取到 fps 是否已记日志（防刷屏）。 */
    private static volatile boolean fpsFirstLogged;
    /** 【修655】熔断：一旦检测到"反射期撞上 mod 装载"，本进程永久停止 fps 反射。 */
    private static volatile boolean hardOff;
    /** 【20261224】故意声明为 Object 而不是 Instrumentation：回响物语会按静态字段类型扫描并替换成吞没代理；
     *  写成 Object 后扫描不到，同时测试仍可赋 Instrumentation。 */
    static volatile Object testInst;

    static java.lang.instrument.Instrumentation inst() {   // 【修854】包级可见：供 HealthOverrideProbe 复用
        Object t = testInst;
        if (t instanceof java.lang.instrument.Instrumentation) {
            return (java.lang.instrument.Instrumentation) t;
        }
        Object real = TBAgent.instRef();
        return real instanceof java.lang.instrument.Instrumentation
                ? (java.lang.instrument.Instrumentation) real : null;
    }

    private AgentPerf() {
    }

    /** 由 {@link BaneTransformer#transform} 在每次转换时调用（一行字符串比较）。 */
    public static void noteClass(String className, ClassLoader loader) {
        try {
            if (className == null || loader == null) {
                return;
            }
            if (!"net/minecraft/client/Minecraft".equals(className)) {
                return;
            }
            // 【修654】不能用 `if (mcLoader == null)`：本局时序是 premain+5s 先用**猜的 TCCL**
            //   （AppClassLoader）把 mcLoader 占住，48s 后真正的 Minecraft 类送上门却被这道门挡掉
            //   ⇒ fpsGaveUp 永不复位，整局 fps=?。现在：只要送来的是**不同的** loader 就采纳它并复位。
            if (mcLoader == null || mcLoader != loader) {
                mcLoader = loader;
                loaderFromGame = true;   // 【修654b】只有 transformer 亲自送来的 loader 才允许反射
                // 再等 15 秒：此刻 Minecraft 正在被定义，过早反射它的方法签名仍可能触发类解析。
                fpsAllowedAt = System.nanoTime() + 15_000_000_000L;
                fpsFailures = 0;
                fpsGaveUp = false;
                resolved = false;
                mcInstance = null;
                fpsField = null;
                start();
            }
        } catch (Throwable ignored) {
            /* 允许：只是记个 loader，失败不影响转换 */
        }
    }

    /** 【CS31】无条件启动（agent 初始化时调用，与 transformer 是否注册无关）。 */
    public static synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        AgentLog.warn("[fpsrec] agent 侧帧率记录器已启动（与 transformer 是否注册无关）");
        Thread t = new Thread(AgentPerf::loop, "tb-agent-fps-Worker");
        t.setDaemon(true);
        try {
            t.setPriority(Thread.MIN_PRIORITY);
        } catch (Throwable ignored) {
            /* 允许：设不了优先级也照常采样 */
        }
        t.start();
    }

    private static void loop() {
        while (true) {
            try {
                Thread.sleep(PERIOD_MS);
                long fps = readFps();
                if (fps >= 0L) {
                    write("[" + System.currentTimeMillis() + "] fps=" + fps + " 堆=" + heapPct() + "%");
                } else if (shouldReport()) {
                    write("[" + System.currentTimeMillis() + "] fps=? 堆=" + heapPct()
                            + "% ｜ 取不到 fps（诊断见 terminalbane-agent.log 的 fpsrec 行）");
                }
            } catch (InterruptedException ie) {
                return;
            } catch (Throwable ignored) {
                /* 允许：采样失败绝不能影响游戏 */
            }
        }
    }

    /**
     * 【修654】从 Instrumentation 的已加载类表里找 {@code net.minecraft.client.Minecraft}。
     * <p>为什么不用 Class.forName：类加载器猜错就 ClassNotFoundException；已加载类表是**唯一权威**。
     * <p>抽成 {@code findLoadedByName(inst, name)} 便于离线用假 Instrumentation 测。
     */
    static Class<?> findLoadedMinecraft() {
        try {
            Object inst = TBAgent.instRef();
            return inst instanceof java.lang.instrument.Instrumentation
                    ? findLoadedByName((java.lang.instrument.Instrumentation) inst,
                            "net.minecraft.client.Minecraft")
                    : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 纯查表：给定 Instrumentation 与类名，返回已加载的 Class（找不到返回 null）。 */
    static Class<?> findLoadedByName(java.lang.instrument.Instrumentation inst, String name) {
        return findLoadedByName(inst, name, null);
    }

    /** 【修654b】纯查表 + 限定 loader：只返回"已加载且属于该 loader"的那一个，绝不触发加载。 */
    static Class<?> findLoadedByName(java.lang.instrument.Instrumentation inst, String name, ClassLoader loader) {
        try {
            if (inst == null || name == null) {
                return null;
            }
            Class<?>[] all = inst.getAllLoadedClasses();
            if (all == null) {
                return null;
            }
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                // 隔离校验副本不能当成真类：它的静态状态是空的，拿它去调 getInstance 只会拿到假实例。
                if (c != null && !IsolationCopies.isCopy(c) && name.equals(c.getName())
                        && (loader == null || c.getClassLoader() == loader)) {
                    return c;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：查不到就等下一轮 */
        }
        return null;
    }

    /** 反射读 {@code Minecraft.fps}（SRG/mojmap 两种名字都试）。拿不到返回 -1。 */
    private static long readFps() {
        try {
            // 【修655 · 2026-10-30 18:20 进不去游戏】**mod 装载期一个反射都不做**。
            //   三次同签名崩溃（09:59 / 11:08 / 18:20）实证：在 Forge 构造 mod 期间对
            //   net.minecraft.client.Minecraft 做成员解析，会把 forge 的事件内部类
            //   （LevelEvent$Unload / ScreenEvent$Closing）经 AppClassLoader 定义出来 ⇒
            //   EventSubclassTransformer 找不到父类 ⇒ 事件类损坏 ⇒ `Mod Loading has failed`。
            //   现在：必须等游戏完全加载（TitleScreen 出现）+ 15 秒延迟，才允许第一次成员解析。
            if (hardOff || !fpsSwitchOn()) {
                return -1L;
            }
            if (!gameReady && !gameReadyNow()) {
                return -1L;   // 装载期：静默等待，不计失败、不放弃
            }
            if (fpsGaveUp) {
                // 【修654】放弃不是死刑：每 60 秒再试一次（真 loader 可能后到）。
                if (System.nanoTime() < fpsRetryAt) {
                    return -1L;
                }
                fpsGaveUp = false;
                resolved = false;
            }
            if (!resolved) {
                // 【接手轮 · 复核 P2-10】★不再一进来就置位★：原来 `resolved = true;` 紧跟 if 之后，
                //   而下面任何一步失败（拿不到类加载器 / 类名解析失败）就 return -1
                //   ⇒ **永久不再尝试** FPS 采样（整个 fpsrec 静默变哑）。
                //   现在只在"类 + 实例 + fps 字段"都拿到之后才置位（见本块末尾）。
                // 【修654b · 生产事故修复】★绝不猜 loader、绝不 Class.forName 探测★
                //   2026-10-30 09:59 崩溃实证：用猜到的 AppClassLoader 拿 Minecraft 后调 `mc.getMethod(...)`，
                //   JVM 解析方法签名时把 `net.minecraftforge.event.level.LevelEvent$Unload` 拉进 AppClassLoader，
                //   Forge 的 EventSubclassTransformer 在该 loader 下找不到父类 ⇒ 事件类被定义坏
                //   ⇒ 后续 `EventListenerHelper.computeListenerList` 抛 `NoSuchMethodException: …Unload.<init>()`
                //   ⇒ **整个游戏进不去**（连 ForgeMod 自己注册都失败）。
                //   所以只接受 BaneTransformer 真正见过的那一个 loader（noteClass 记录），拿不到就等。
                ClassLoader cl = mcLoader;
                if (cl == null || !loaderFromGame || System.nanoTime() < fpsAllowedAt) {
                    return -1L;   // 静默等待，不计失败、不放弃：FPS 不值得冒"坏事件类"的险
                }
                // 只在**已加载类表**里找，且必须属于同一个 loader ⇒ 绝不触发加载/解析签名。
                //   （Class.forName 在类定义中途调用可能阻塞或引发循环加载，同样要避免。）
                Class<?> mc = findLoadedByName(inst(), "net.minecraft.client.Minecraft", cl);
                if (mc == null) {
                    return -1L;   // 还没加载好：等下一轮
                }
                AgentLog.warn("[fpsrec] " + "已解析到 Minecraft 类（来源="
                        + (mc.getClassLoader() == null ? "bootstrap" : mc.getClassLoader().getClass().getName()) + "）");
                Object inst = null;
                for (String mn : new String[]{"getInstance", "m_91087_"}) {
                    try {
                        // 【修655】用 getDeclaredMethod：不做继承链扫描，解析面更小。
                        Method m = mc.getDeclaredMethod(mn);
                        inst = m.invoke(null);
                        if (inst != null) {
                            break;
                        }
                    } catch (Throwable ignored) {
                        /* 允许：换下一个名字试 */
                    }
                }
                mcInstance = inst;
                for (String fn : new String[]{"fps", "f_91021_"}) {
                    try {
                        Field f = mc.getDeclaredField(fn);
                        f.setAccessible(true);
                        fpsField = f;
                        break;
                    } catch (Throwable ignored) {
                        /* 允许：换下一个名字试 */
                    }
                }
                // 【接手轮 · 复核 P2-10】只在**真解析成功**时置位（失败留待下次重试）
                if (mcInstance != null && fpsField != null) {
                    resolved = true;
                }
            }
            Object inst = mcInstance;
            Field f = fpsField;
            if (inst == null || f == null) {
                return noteFpsFailure("Minecraft 实例/fps 字段为空");
            }
            Object v = f.get(inst);
            long out = (v instanceof Integer) ? ((Integer) v).longValue() : -1L;
            if (out >= 0L && !fpsFirstLogged) {
                fpsFirstLogged = true;   // 【P0-2026-10-30】只在第一次打，别再刷 79 条"首次取到"
                AgentLog.warn("[fpsrec] 首次取到 fps=" + out + "（字段="
                        + (fpsField == null ? "?" : fpsField.getName()) + "）");
            }
            return out;
        } catch (Throwable t) {
            // 【修655】识别"事件类被定义坏"的痕迹：NoClassDefFoundError/LinkageError + forge.event 字样，
            //   或 NoSuchMethodException 出现在 forge 事件内部类上 ⇒ 立刻永久熔断 fps 反射。
            try {
                String m = String.valueOf(t.getMessage());
                String cn = t.getClass().getSimpleName();
                boolean forgeEvent = m != null && (m.contains("net.minecraftforge.event")
                        || m.contains("net.minecraftforge.client.event"));
                if ((cn.contains("Linkage") || cn.contains("NoClassDefFound")) && forgeEvent) {
                    noteEventClassCorruption(cn + " " + m);
                }
            } catch (Throwable ignored) {
                /* 允许：识别失败按普通失败处理 */
            }
            return noteFpsFailure(t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    /** 【修655】fps 反射开关：-Dtb.fpsAgent=0 可整局关掉（排查启动问题时用）。 */
    private static boolean fpsSwitchOn() {
        try {
            return !"0".equals(System.getProperty("tb.fpsAgent", "1"));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修655】**游戏是否已完全加载**：只看已加载类表里有没有 UI 探针类，不反射、不加载。
     * <p>为什么用 TitleScreen：它只在 mod 构造 + 资源加载 + 注册全部结束后才会被加载；
     * 那一刻 Forge 的事件内部类都已定稿，再做成员解析不可能把事件类定义坏。
     */
    private static boolean gameReadyNow() {
        try {
            // 【P0-2026-10-30 实机】**mod 自己报的就绪位最可信**：TBAgent.MEM_READY 只有 mod
            //   在"构造完成、客户端在跑"之后才会写（world=0/1）。TitleScreen 在本局装载期就已存在，
            //   单靠它会把 7 个 外部模组 事件处理器定义坏（g1933.log:135–312）。
            if (!TBAgent.gameReadyConfirmed()) {
                return false;
            }
            java.lang.instrument.Instrumentation in = inst();
            if (in == null) {
                return false;
            }
            Class<?>[] all = in.getAllLoadedClasses();
            if (all == null) {
                return false;
            }
            boolean found = false;
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || IsolationCopies.isCopy(c)) {
                    continue;
                }
                String n = c.getName();
                for (int k = 0; k < READY_PROBES.length; k++) {
                    if (READY_PROBES[k].equals(n)) {
                        found = true;
                        break;
                    }
                }
                if (found) {
                    break;
                }
            }
            if (found) {
                gameReady = true;
                AgentLog.warn("[fpsrec] 游戏已完全加载 ⇒ 允许开始读 fps（此前一次反射都没做）");
            }
            return found;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修655】检测到"反射把 Forge 事件类定义坏了"的痕迹 ⇒ 本进程永久停止 fps 反射。 */
    static void noteEventClassCorruption(String detail) {
        try {
            if (hardOff) {
                return;
            }
            hardOff = true;
            AgentLog.warn("[fpsrec] 检测到事件类解析异常（" + detail
                    + "）⇒ 本进程**永久停止** fps 反射（避免把游戏弄进不去）");
            // 不依赖 ActionLedger（本类会被 perf653 隔离副本单独编译，那里没有该类）。
        } catch (Throwable ignored) {
            /* 允许：熔断失败不影响主流程 */
        }
    }

    /** 【测试/诊断】当前是否已进入可反射状态。 */
    static boolean readyForReflection() {
        return gameReady && !hardOff && fpsSwitchOn();
    }

    /** 记录一次 fps 解析失败；连续 3 次就放弃（不再每小时刷日志/重复 Class.forName）。 */
    private static long noteFpsFailure(String why) {
        int n = ++fpsFailures;
        if (n >= 3) {
            if (!fpsGaveUp) {
                fpsGaveUp = true;
                fpsRetryAt = System.nanoTime() + 60_000_000_000L;   // 【修654】60s 后重试
                AgentLog.warn("[fpsrec] 连续 " + n + " 次取不到 fps（最近：" + why
                        + "）⇒ 暂停 60 秒后再试（不影响游戏；真 loader 可能后到）");
            }
            return -1L;
        }
        if (shouldReport()) {
            AgentLog.warn("[fpsrec] 解析失败（" + n + "/3）：" + why);
        }
        return -1L;
    }

    /** 诊断信息最多每 60 秒写一条，避免刷日志。 */
    private static volatile long lastReportMs;
    private static boolean shouldReport() {
        long now = System.currentTimeMillis();
        if (now - lastReportMs < 60_000L) {
            return false;
        }
        lastReportMs = now;
        return true;
    }

    /** 【CS31】从"Render thread / Client thread"的 **context 类加载器**拿到游戏类加载器。
     *  <p>为什么可用：ModLauncher 把游戏类放在模块层里，system loader 看不到；
     *  但渲染/客户端线程的 TCCL 就是游戏那一层 ⇒ 用它能 {@code Class.forName} 到 Minecraft。
     *  <p>用 {@code Thread.enumerate}（廉价，不抓栈）而不是 {@code getAllStackTraces}。 */
    /** 【已停用 · 修654b】猜 TCCL 会拿到 AppClassLoader，反射游戏类会毁掉 Forge 事件类（10-30 09:59 崩溃）。
     *  保留方法体只为历史对照；任何新代码都不要再调用它。 */
    @Deprecated
    private static ClassLoader loaderFromGameThreads() {
        try {
            Thread[] arr = new Thread[256];
            int n = Thread.enumerate(arr);
            for (int i = 0; i < n; i++) {
                Thread t = arr[i];
                if (t == null) {
                    continue;
                }
                String nm = t.getName();
                if ("Render thread".equals(nm) || "Client thread".equals(nm) || "main".equals(nm)) {
                    ClassLoader cl = t.getContextClassLoader();
                    if (cl != null) {
                        return cl;
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：找不到就等下一轮再试 */
        }
        return null;
    }

    private static long heapPct() {
        Runtime r = Runtime.getRuntime();
        long max = r.maxMemory();
        return max <= 0L ? -1L : (r.totalMemory() - r.freeMemory()) * 100L / max;
    }

    private static void write(String line) {
        try {
            File f = new File(PATH);
            try (FileWriter w = new FileWriter(f, true)) {
                w.write(line);
                w.write('\n');
                w.flush();
            }
            if (f.length() > 200_000L) {
                java.util.List<String> all = java.nio.file.Files.readAllLines(f.toPath(),
                        java.nio.charset.StandardCharsets.UTF_8);
                if (all.size() > 200) {
                    java.nio.file.Files.write(f.toPath(), all.subList(all.size() - 200, all.size()),
                            java.nio.charset.StandardCharsets.UTF_8);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：写不了只是少一份取证 */
        }
    }
}
