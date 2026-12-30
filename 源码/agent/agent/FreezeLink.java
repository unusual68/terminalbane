package com.terminalbane.agent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修414 · 闭环中段】读 mod 侧「冻结嫌疑类台账」⇒ 给它们装回边探针（下次冻结即可定罪）。
 *
 * <p><b>为什么要中段</b>：mod 的 {@code ClientSentry} 冻结时只能"抓到栈"（点名叫屈），
 * agent 的 {@code LoopWeaver} 只能"对被点名的类装探针"（武力），两边靠**文件桥**接力
 * （铁律 9：core 不符号引用 agent，反之亦然）。
 *
 * <p><b>安全</b>：
 * <ul>
 *   <li>只处理**第三方类**（跳过 net.minecraft/forge/cpw/com.mojang/com.terminalbane）；</li>
 *   <li>每类只装一次、上限 {@value #MAX}；单轮节流 {@value #POLL_MS}ms（由 InjectSweep 每轮调用）；</li>
 *   <li>{@link LoopWeaver#attachProbe} 内部自带"失败即原样放过"，本类不吞异常改字节。</li>
 * </ul>
 */
public final class FreezeLink {

    /** mod 侧 ClientSentry 写的嫌疑台账。 */
    private static final String SUSPECTS = "/storage/emulated/0/FCL/terminalbane-freeze-suspects.log";
    private static final int MAX = 64;
    private static final long POLL_MS = 20_000L;

    private static final Set<String> DONE = Collections.synchronizedSet(new HashSet<String>());
    public static final AtomicLong ATTACHED = new AtomicLong();
    public static volatile String last = "";

    private static volatile long lastPoll;
    /** 【修1101 · 审查 P1-3】未启用提示节流（30 分钟一次，避免刷屏也不沉默）。 */
    private static volatile long lastOffNotice;

    private FreezeLink() {
    }

    /** 【修1101】一行状态：探针关了就说清楚，不制造"闭环已打通"的假象。 */
    public static String statusLine() {
        return "冻结嫌疑→回边探针=" + (LoopWeaver.ENABLED ? "启用" : "未启用")
                + "｜已读嫌疑=" + DONE.size() + "｜已插桩=" + ATTACHED.get()
                + (last.length() > 0 ? "｜最近=" + last : "");
    }

    /** 供 InjectSweep.pass() 每轮调用（内部节流 20 秒）。 */
    public static void poll(Instrumentation inst) {
        if (inst == null) {
            return;
        }
        // 【车45AH · 修519】A 刀：回边探针子系统默认关（45AG JVMTI redefine 致命崩）
        //   ⇒ 关着时连台账文件都不读，彻底断掉这条 redefine 通道。
        if (!LoopWeaver.ENABLED) {
            // 【修1101 · 审查 P1-3】不再静默：明确"未启用"这个事实，30 分钟提示一次。
            long now0 = TrustedClock.monoMillis();
            if (now0 - lastOffNotice > 1800_000L) {
                lastOffNotice = now0;
                AgentLog.info("[修1101 回边探针] 未启用（" + LoopWeaver.status() + "）⇒ "
                        + "冻结嫌疑类只做行为层观察，不插桩、不装探针");
            }
            return;
        }
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastPoll < POLL_MS) {
                return;
            }
            lastPoll = now;
            File f = new File(SUSPECTS);
            if (!f.isFile() || f.length() <= 0L) {
                return;
            }
            List<String> names = new ArrayList<String>();
            BufferedReader r = new BufferedReader(new FileReader(f));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    String cn = line.trim();
                    if (cn.length() > 3 && cn.indexOf('.') > 0 && !DONE.contains(cn)
                            && !isTrusted(cn)) {
                        DONE.add(cn);
                        names.add(cn);
                        if (names.size() >= 16) {
                            break;
                        }
                    }
                }
            } finally {
                r.close();
            }
            if (names.isEmpty()) {
                return;
            }
            int ok = 0;
            for (int i = 0; i < names.size() && ATTACHED.get() < MAX; i++) {
                String cn = names.get(i);
                Class<?> c = resolve(cn);
                if (c == null) {
                    continue;
                }
                // id 用「类名」⇒ HOT 台账里的 id 就是类名 ⇒ mod 侧可直接封印
                if (LoopWeaver.attachProbe(inst, c, cn)) {
                    ok++;
                    ATTACHED.incrementAndGet();
                    last = cn;
                }
            }
            if (ok > 0) {
                AgentLog.warn("[修414 闭环] 已为 " + ok + " 个冻结嫌疑类装上回边探针（累计 "
                        + ATTACHED.get() + "，最近 " + last + "）");
            }
        } catch (Throwable t) {
            AgentLog.warn("[修414 闭环] FreezeLink 巡检异常：" + t);
        }
    }

    /** 一行摘要（供 stats 行拼接）。 */
    public static String summaryLine() {
        long n = ATTACHED.get();
        return n <= 0L ? "" : "｜修414 已装探针 " + n + " 类";
    }

    private static Class<?> resolve(String cn) {
        // 【C8b · 2026-10-22】我方后台线程不得触发**首次**类加载（实机 22:33:19 仍有一次
        //   "Could not find parent … Checkbox" 落在 late-sweep 线程：Forge 的 EventSubclassTransformer
        //   用 AppClassLoader 解析父类，首次加载由我们发起就打不过）。后台线程只查已加载类。
        if (isBackgroundThread()) {
            return findLoadedOnly(cn);
        }
        ClassLoader[] cl = new ClassLoader[]{
                Thread.currentThread().getContextClassLoader(),
                FreezeLink.class.getClassLoader(),
                ClassLoader.getSystemClassLoader(),
        };
        for (int i = 0; i < cl.length; i++) {
            if (cl[i] == null) {
                continue;
            }
            try {
                return Class.forName(cn, false, cl[i]);
            } catch (Throwable t) { AgentLog.count("FreezeLink 静默异常");
            }
        }
        return null;
    }

    private static boolean isBackgroundThread() {
        try {
            String n = Thread.currentThread().getName();
            // 【修1050】审查 P2-11：实际线程名是 tb-inject-sweep / tb-hb-rescue ⇐ 旧判据只认 terminalbane-
            return n != null && (n.startsWith("terminalbane-") || n.startsWith("tb-"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 只在已加载类里找（不触发首次加载；拿不到 Instrumentation 就返回 null）。 */
    private static Class<?> findLoadedOnly(String cn) {
        try {
            String dot = cn.indexOf('/') >= 0 ? cn.replace('/', '.') : cn;
            java.lang.instrument.Instrumentation in = TBAgent.instRef();
            if (in == null) {
                return null;
            }
            Class<?>[] all = in.getAllLoadedClasses();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                // 【CR85z】副本没有真实 CodeSource（拿不到它属于哪个 jar）⇒ 先跳过，别让它顶替真类
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                if (c != null && dot.equals(c.getName())) {
                    return c;
                }
            }
        } catch (Throwable ignored) {
            // 允许：查不到就当「还没加载」
        }
        return null;
    }

    private static boolean isTrusted(String cn) {
        return cn.startsWith("net.minecraft") || cn.startsWith("net.minecraftforge")
                || cn.startsWith("cpw.mods") || cn.startsWith("com.mojang")
                || cn.startsWith("com.terminalbane") || cn.startsWith("java.")
                || cn.startsWith("javax.") || cn.startsWith("jdk.") || cn.startsWith("sun.")
                || cn.startsWith("org.apache.") || cn.startsWith("org.lwjgl.")
                || cn.startsWith("org.objectweb.") || cn.startsWith("it.unimi.")
                // 【车45AH · 修519】护栏③：库/工具/hot-loop 无关包一律不插桩（45AG 崩前就
                //   在这里插了 gson 的 JsonReader/TypeAdapters$28 并当场 VerifyError）
                || cn.startsWith("com.google.") || cn.startsWith("io.netty.")
                || cn.startsWith("moe.yushi.") || cn.startsWith("org.slf4j.")
                || cn.startsWith("org.apache.logging.") || cn.startsWith("org.joml.")
                || cn.startsWith("oshi.") || cn.startsWith("com.sun.")
                || cn.startsWith("org.lwjgl.") || cn.startsWith("kotlin.")
                || cn.startsWith("org.spongepowered.") || cn.startsWith("it.unimi.dsi.")
                // 【修421】启动器/窗口/事件框架：绝不能插桩（我方的冻结嫌疑台账里会混进它们）
                || cn.startsWith("mio.") || cn.startsWith("com.electronwill")
                || cn.startsWith("com.github.caciocavallosilano") || cn.startsWith("org.lwjgl.")
                || cn.startsWith("net.minecraftforge.") || cn.startsWith("net.fabricmc");
    }
}