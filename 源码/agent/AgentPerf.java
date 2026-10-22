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
            if (mcLoader == null) {
                mcLoader = loader;
                // 迟到的 Minecraft 类 ⇒ 解除“放弃”状态，重新尝试一次。
                fpsFailures = 0;
                fpsGaveUp = false;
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

    /** 反射读 {@code Minecraft.fps}（SRG/mojmap 两种名字都试）。拿不到返回 -1。 */
    private static long readFps() {
        try {
            if (fpsGaveUp) {
                return -1L;
            }
            if (!resolved) {
                // 【接手轮 · 复核 P2-10】★不再一进来就置位★：原来 `resolved = true;` 紧跟 if 之后，
                //   而下面任何一步失败（拿不到类加载器 / 类名解析失败）就 return -1
                //   ⇒ **永久不再尝试** FPS 采样（整个 fpsrec 静默变哑）。
                //   现在只在"类 + 实例 + fps 字段"都拿到之后才置位（见本块末尾）。
                ClassLoader cl = mcLoader;
                if (cl == null) {
                    cl = loaderFromGameThreads();   // 【CS31】静默档没有 transformer ⇒ 从游戏线程的 context loader 找
                    if (cl != null) {
                        mcLoader = cl;
                    }
                }
                if (cl == null) {
                    return noteFpsFailure("拿不到游戏类加载器（transformer 未见过 Minecraft / 游戏线程 TCCL 为空）");
                }
                Class<?> mc = Class.forName("net.minecraft.client.Minecraft", false, cl);
                AgentLog.warn("[fpsrec] " + "已解析到 Minecraft 类（loader=" + cl.getClass().getName() + "）");
                Object inst = null;
                for (String mn : new String[]{"getInstance", "m_91087_"}) {
                    try {
                        Method m = mc.getMethod(mn);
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
            if (out >= 0L) {
                AgentLog.warn("[fpsrec] " + "首次取到 fps=" + out + "（字段=" + (fpsField == null ? "?" : fpsField.getName()) + "）");
            }
            return out;
        } catch (Throwable t) {
            return noteFpsFailure(t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    /** 记录一次 fps 解析失败；连续 3 次就放弃（不再每小时刷日志/重复 Class.forName）。 */
    private static long noteFpsFailure(String why) {
        int n = ++fpsFailures;
        if (n >= 3) {
            if (!fpsGaveUp) {
                fpsGaveUp = true;
                AgentLog.warn("[fpsrec] 连续 " + n + " 次取不到 fps（最近：" + why
                        + "）⇒ 放弃采样，不再重试（不影响游戏；需要时重启 agent 再试）");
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
