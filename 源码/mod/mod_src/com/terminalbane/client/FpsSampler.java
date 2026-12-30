package com.terminalbane.client;

import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * 【perf653 · 2026-10-30】<b>客户端帧率采集（mod 侧）</b>——治「每局 {@code fps=?}」。
 *
 * <h3>本局实证（rz-20261030-0218）</h3>
 * <ul>
 *   <li>{@code terminalbane-fps-agent.txt} 420/420 行 {@code fps=?}；</li>
 *   <li>{@code terminalbane-agent.log}：{@code [fpsrec] 解析失败（1/3）：ClassNotFoundException
 *       net.minecraft.client.Minecraft}，15 秒后 {@code 连续 3 次取不到 fps ⇒ 放弃采样}；</li>
 *   <li>同一份日志 02:09:45 才出现 {@code 静默期结束（类标记 net/minecraft/client/Minecraft）}
 *       —— 也就是说 agent 在 <b>Minecraft 被转换之前 43 秒</b>就去解析它了。</li>
 * </ul>
 *
 * <h3>根因（agent 侧，见 {@code agent/AgentPerf}）</h3>
 * <ol>
 *   <li>{@code AgentPerf.start()} 在 premain 就起线程，第一次采样固定 +5s；此时它没见过任何游戏类，
 *       {@code mcLoader == null} ⇒ 退回 {@code loaderFromGameThreads()} 猜 TCCL；</li>
 *   <li>该函数把 {@code main}/{@code Client thread}/{@code Render thread} 的 <b>context</b> loader 当游戏 loader。
 *       FCL 上这几个线程的 TCCL 是 AppClassLoader（看不到 ModLauncher 模块层里的
 *       {@code net.minecraft.client.Minecraft}）⇒ {@code Class.forName} 抛 CNFE；</li>
 *   <li>猜到的 loader 被 <b>永久缓存</b>（{@code if (cl != null) mcLoader = cl;}），
 *       于是 48 秒后 transformer 真正见到 Minecraft、调用 {@code noteClass(真实 loader)} 时，
 *       {@code if (mcLoader == null)} 这道门把它挡掉；</li>
 *   <li>连续 3 次失败置 {@code fpsGaveUp=true}，且只有 {@code noteClass} 里那段被挡掉的代码会清它
 *       ⇒ 整局（以及每局，因为时序固定）永远不再尝试。</li>
 * </ol>
 *
 * <p><b>1.20.1 的正确 API</b>（javap 核对，见 {@code tests/test_perf653.py} 里的取证输出）：
 * {@code Minecraft.getFps()} = SRG {@code m_260875_}（{@code getstatic f_91021_; ireturn}），
 * 字段 {@code fps} = {@code f_91021_} 是 <b>private static int</b>；{@code m_91094_} 是
 * {@code getUser()}（不是 getFps）。所以读帧率不需要反射私有字段，直接调公开方法即可。
 *
 * <h3>本类做什么</h3>
 * <ul>
 *   <li><b>接管</b>：把「真实 loader + 真实 Class」交回 agent（清掉被污染的 {@code mcLoader}、
 *       重置 {@code fpsGaveUp/fpsFailures/resolved}），让 agent 自己的记录器恢复出数；</li>
 *   <li><b>补位</b>：若 agent 不在 / 接管失败，则由本类每 5 秒往 <b>同一个文件</b>写一行
 *       {@code [ts] fps=N 堆=x% ｜ src=mod}（后台守护线程，渲染线程零成本）；</li>
 *   <li><b>不重复</b>：agent 健康（{@code resolved && !fpsGaveUp}）时不写，避免同一文件两份数字。</li>
 * </ul>
 *
 * <p>诚实边界：本类只在「我方 mod 在」时生效（三种对照里"只有对手"的那一局仍要靠 agent 侧修复）。
 * 写文件在独立守护线程，绝不在渲染/客户端 tick 线程做 IO。
 */
public final class FpsSampler {

    /** 与 agent 侧同一个文件（取证脚本只认它）。 */
    public static final String PATH = "/storage/emulated/0/FCL/terminalbane-fps-agent.txt";
    static final long PERIOD_MS = 5_000L;
    /** 接管重试间隔：≥3 个 agent 采样周期。太密会与 agent 自己的解析线程抢同一组静态字段。 */
    static final long ADOPT_RETRY_MS = 15_000L;
    private static final long MAX_BYTES = 200_000L;
    private static final int KEEP_LINES = 200;

    private static volatile boolean started;
    private static volatile boolean writingFallback;
    private static volatile boolean adoptedOnce;
    private static volatile String lastState = "";

    private FpsSampler() {
    }

    /** 由 {@code ClientInit.onClientSetup} 调用（客户端初始化；不受 clientHooks 总闸管辖——它是观测面）。 */
    public static synchronized void install() {
        if (started) {
            return;
        }
        started = true;
        Thread t = new Thread(FpsSampler::loop, "tb-fps-Worker");
        t.setDaemon(true);
        try {
            t.setPriority(Thread.MIN_PRIORITY);
        } catch (Throwable ignored) {
            /* 允许：设不了优先级也照常采样 */
        }
        t.start();
        note("采样线程已启动（每 " + (PERIOD_MS / 1000L) + "s 一行，目标=" + PATH + "）");
    }

    private static void loop() {
        long lastAdopt = 0L;
        while (true) {
            try {
                Thread.sleep(PERIOD_MS);
                // 1) 先尝试把 agent 的记录器接回正轨（成功后不再打扰它）。
                boolean agentOk = agentHealthy();
                if (!agentOk && System.currentTimeMillis() - lastAdopt >= ADOPT_RETRY_MS) {
                    lastAdopt = System.currentTimeMillis();
                    agentOk = adoptAgent(ClassLoader.getSystemClassLoader(),
                            net.minecraft.client.Minecraft.class.getClassLoader());
                }
                // 2) agent 不健康 ⇒ mod 补位写一行（同一个文件、同一种格式 + src=mod）。
                if (!agentOk) {
                    int fps = clientFps();
                    if (fps >= 0) {
                        write(formatLine(System.currentTimeMillis(), fps, heapPct()));
                        if (!writingFallback) {
                            writingFallback = true;
                            note("agent 记录器不可用 ⇒ mod 补位采样生效（已写入 fps=" + fps + "）");
                        }
                    }
                } else if (writingFallback) {
                    writingFallback = false;
                    note("agent 记录器已恢复 ⇒ 停止 mod 补位（避免同一文件两份数字）");
                }
            } catch (InterruptedException ie) {
                return;
            } catch (Throwable ignored) {
                /* 允许：采样失败绝不能影响游戏 */
            }
        }
    }

    // ------------------------------------------------------------------ 读帧率

    /** 读客户端帧率；拿不到返回 -1。直接调 1.20.1 公开 API {@code Minecraft.getFps()}（SRG {@code m_260875_}）。 */
    static int clientFps() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null) {
                return -1;
            }
            int fps = mc.getFps();
            return fps >= 0 ? fps : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 与 agent 完全一致的格式；多一个 {@code src=mod} 便于取证时区分是谁写的。 */
    static String formatLine(long nowMs, int fps, long heapPct) {
        return "[" + nowMs + "] fps=" + fps + " 堆=" + heapPct + "% ｜ src=mod";
    }

    private static long heapPct() {
        try {
            Runtime r = Runtime.getRuntime();
            long max = r.maxMemory();
            return max <= 0L ? -1L : (r.totalMemory() - r.freeMemory()) * 100L / max;
        } catch (Throwable t) {
            return -1L;
        }
    }

    // ------------------------------------------------------------------ agent 接管

    /**
     * agent 记录器是否已经健康（能自己出数）。
     * <p>判据用 agent 自己的三个状态位，不猜：{@code resolved && fpsField != null && !fpsGaveUp}。
     */
    static boolean agentHealthy() {
        try {
            Class<?> ap = agentClass(ClassLoader.getSystemClassLoader());
            if (ap == null) {
                return false;
            }
            Object resolved = readStatic(ap, "resolved");
            Object gaveUp = readStatic(ap, "fpsGaveUp");
            Object field = readStatic(ap, "fpsField");
            return Boolean.TRUE.equals(resolved) && Boolean.FALSE.equals(gaveUp) && field != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 把真实 loader / 真实 Class 交回 agent，并清掉「猜错缓存 + 永久放弃」。
     *
     * <p>为什么必须清 {@code mcLoader}：agent 的 {@code noteClass} 只在 {@code mcLoader == null} 时接受新值，
     * 而生产时序里它一定已经被 AppClassLoader 污染过。只调 {@code noteClass} 等于没调。
     *
     * @return true = agent 现在可以自己解析（或本来就健康）
     */
    static boolean adoptAgent(ClassLoader agentLoader, ClassLoader mcLoader) {
        try {
            if (mcLoader == null) {
                return false;
            }
            Class<?> ap = agentClass(agentLoader);
            if (ap == null) {
                return false;   // agent 不在：调用方走补位
            }
            if (agentHealthy()) {
                return true;
            }
            writeStatic(ap, "mcLoader", mcLoader);
            writeStatic(ap, "fpsFailures", Integer.valueOf(0));
            writeStatic(ap, "fpsGaveUp", Boolean.FALSE);
            writeStatic(ap, "resolved", Boolean.FALSE);
            writeStatic(ap, "mcInstance", null);
            writeStatic(ap, "fpsField", null);
            java.lang.reflect.Method note = ap.getMethod("noteClass", String.class, ClassLoader.class);
            note.invoke(null, "net/minecraft/client/Minecraft", mcLoader);
            if (!adoptedOnce) {
                adoptedOnce = true;
                note("已接管 agent 记录器（loader=" + mcLoader.getClass().getName()
                        + "）⇒ 下一次 agent 采样应出数字");
            }
            return true;
        } catch (Throwable t) {
            noteOnce("agent 接管失败：" + t.getClass().getSimpleName() + " " + t.getMessage());
            return false;
        }
    }

    private static Class<?> agentClass(ClassLoader loader) {
        try {
            return Class.forName("com.terminalbane.agent.AgentPerf", false,
                    loader == null ? ClassLoader.getSystemClassLoader() : loader);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object readStatic(Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    private static void writeStatic(Class<?> owner, String name, Object value) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, value);
    }

    // ------------------------------------------------------------------ 落盘

    /** 追加一行；超过 200KB 压回 200 行（与 agent 的压缩口径一致）。只在采样线程调用。 */
    static void write(String line) {
        try {
            File f = new File(PATH);
            try (FileWriter w = new FileWriter(f, true)) {
                w.write(line);
                w.write('\n');
                w.flush();
            }
            if (f.length() > MAX_BYTES) {
                List<String> all = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
                if (all.size() > KEEP_LINES) {
                    Files.write(f.toPath(), all.subList(all.size() - KEEP_LINES, all.size()),
                            StandardCharsets.UTF_8);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：写不了只是少一份取证 */
        }
    }

    private static void note(String message) {
        try {
            com.terminalbane.TerminalBaneMod.LOGGER.info("[fps] {}", message);
        } catch (Throwable ignored) {
            /* 允许：日志失败不影响采样 */
        }
    }

    /** 只在状态文本变化时写一行，避免重试期刷屏。 */
    private static void noteOnce(String message) {
        if (!message.equals(lastState)) {
            lastState = message;
            note(message);
        }
    }
}
