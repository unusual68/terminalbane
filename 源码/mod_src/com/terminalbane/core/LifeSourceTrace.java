package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修216】**承载物保活源定位**（攻防推演 v2 第 ② 条口子的补法）。
 * <p>
 * 攻方手法：保活源**不在实体上** —— 把"永远活着"挂在别的承载物上：
 * 物品 tick（{@code Item#m_6883_}，永爱之刃的 {@code defence()} 就是这招）/ capability /
 * 方块实体 tick / 调度器（tell、TickTask、CompletableFuture 回环）。于是我们杀实体 → 它立刻被重造，
 * 看起来像"复活环"，但**我们抓到的永远是实体，抓不到源头**。
 * <p>
 * 本类的做法（结构性判据、零名单）：我们所有的"重新加入"闸门（
 * EntityAddGuard / EntityLookupGuard / EntityTickListGuard / EntitySectionGuard /
 * EntityManagerAddGuard / ClassInstanceMultiMapGuard）最终都会走到
 * {@link Suppressor#shouldReject} —— 也就是说，**每一次"它又回来了"我们都在现场**。
 * 在那里拍一次栈，取**第一个既不是实体、也不是原版/框架/我方的帧** = 承载物（保活源）。
 * 同一承载物在窗口内反复出现 ⇒ 判定为"保活源"：
 * <ol>
 *   <li>落日志（带类型与次数）；</li>
 *   <li>写盘 {@value #FILE} → 供 **agent 侧定向加固**（{@code LifeSourceTargets} 读它，
 *       把该承载物整体按第三方处理）；</li>
 *   <li>体检 / 统计给一行。</li>
 * </ol>
 */
public final class LifeSourceTrace {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger("TerminalBane-LifeSource");

    /** 落盘位置（供 agent 侧读取）。 */
    /** 【第32轮修223】文件名（目录由 {@link StateDir} 决定：私有目录优先）。 */
    public static final String FILE_NAME = "terminalbane-lifesources.txt";

    /** 【第32轮修223】实际落盘路径（agent 侧镜像类 StateDir 会算出同一个目录）。 */
    public static String path() {
        return StateDir.file(FILE_NAME).getAbsolutePath();
    }

    /** 统计窗口。 */
    private static final long WINDOW_MS = 60_000L;
    /** 窗口内出现这么多次 ⇒ 判定为保活源。 */
    private static final int HIT_TO_REPORT = 8;
    /** 【第32轮修223】无窗口累计阈值（治“每窗口只重建 7 次”的频率规避；承载物本身就是强信号）。 */
    private static final int CUM_TO_REPORT = 5;
    /** 同一承载物的重复播报间隔。 */
    private static final long RE_REPORT_MS = 120_000L;
    /** 名单上限。 */
    private static final int MAX_CARRIERS = 64;

    /** 承载物 → [窗口内次数, 窗口起点 ms]。 */
    private static final Map<String, long[]> HITS = new ConcurrentHashMap<String, long[]>();
    /** 承载物 → 最近一次"被它重建"的类型（供日志 / 落盘注释）。 */
    private static final Map<String, String> LAST_TYPE = new ConcurrentHashMap<String, String>();
    /** 承载物 → 上次播报时刻。 */
    private static final Map<String, Long> REPORTED = new ConcurrentHashMap<String, Long>();

    private static volatile long lastSave = 0L;
    private static volatile int totalHits = 0;

    private LifeSourceTrace() {
    }

    /** 在所有闸门（{@link Suppressor#shouldReject}）里调用：记一次"谁把它又弄回来了"。 */
    public static void note(Entity e, String gate) {
        try {
            if (!BaneConfig.lifeSourceTrace || e == null) {
                return;
            }
            // 廉价预筛：只有在案目标（隔离名单 / 类型清场 / 墓碑）才值得拍栈
            if (!Suppressor.trackedByGate(e)) {
                return;
            }
            // 【第32轮修229】世界未就绪（mod 自己写的 tb_game_ready 里没有 world=1）⇒ 不记。
            // 为什么：启动期闸门命中（某些 mod 在 main 线程造实体）会把启动器帧当承载物写进名单，
            // agent 下一局在启动期装载 → retransform → 打崩 ModLauncher 初始化（实测）。
            if (!gameWorldReady()) {
                return;
            }
            // 【第32轮修227】拍栈很贵（要构造完整调用栈）⇒ 按类型 400ms 采样一次。
            // 定位“谁在重建”只需要样本，不需要每次都拍；拉锯时这是把服务端拖停的主因之一。
            if (!Suppressor.rateLimit("lst:" + e.getClass().getName(), 400L)) {
                return;
            }
            String carrier = carrierFrame(e);
            if (carrier == null) {
                return;
            }
            String type = e.getClass().getName();
            long now = TrustedClock.monoMillis();
            long[] st = HITS.get(carrier);
            if (st == null) {
                if (HITS.size() >= MAX_CARRIERS) {
                    return;
                }
                st = new long[]{0L, now, 0L}; // 【第32轮修223】[0]窗口次数 [1]窗口起点 [2]累计
                HITS.put(carrier, st);
            }
            synchronized (st) {
                if (now - st[1] > WINDOW_MS) {
                    st[0] = 0L;
                    st[1] = now;
                }
                st[0]++;
                if (st.length > 2) {
                    st[2]++; // 【第32轮修223】无窗口累计（频率无关）
                }
                totalHits++;
                LAST_TYPE.put(carrier, type);
                // 判定：窗口内 ≥HIT_TO_REPORT **或** 累计 ≥CUM_TO_REPORT
                if (st[0] < HIT_TO_REPORT && (st.length <= 2 || st[2] < CUM_TO_REPORT)) {
                    return;
                }
            }
            Long last = REPORTED.get(carrier);
            if (last != null && now - last.longValue() < RE_REPORT_MS) {
                return;
            }
            REPORTED.put(carrier, Long.valueOf(now));
            LOG.info("[TerminalBane] 【保活源定位】{} 重建目标（窗口 {} 次 / 累计 {} 次；类型 {}，闸门={}）"
                            + "→ 保活源不在实体上，已写入 {} 供 agent 定向加固",
                    carrier, st[0], (st.length > 2 ? st[2] : 0L), type, gate, path());
            save(false);
        } catch (Throwable t) {
            Diag.report("LifeSourceTrace.note", t); // 【第32轮修223】失败可见
        }
    }

    /**
     * 从当前调用栈取"承载物"：第一个**非实体、非原版/框架、非我方、非 sponge**的帧。
     * <p>用 {@link BaneModRegistry#snapshotStack()}（修157：反射读未净化的原生栈，
     * 防对手的堆栈净化把我们骗过去）。
     */
    private static String carrierFrame(Entity target) {
        try {
            StackTraceElement[] st = BaneModRegistry.snapshotStack();
            if (st == null || st.length == 0) {
                return null;
            }
            for (int i = 0; i < st.length; i++) {
                StackTraceElement el = st[i];
                if (el == null) {
                    continue;
                }
                String cn = el.getClassName();
                if (cn == null || cn.isEmpty()) {
                    continue;
                }
                // 【第32轮修229】引导/加载器/库包永不采信（结构性包名前缀）
                if (!isCarrierNameAllowed(cn)) {
                    continue;
                }
                if (cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("jdk.")
                        || cn.startsWith("sun.") || cn.startsWith("com.sun.")) {
                    continue;
                }
                if (cn.startsWith("net.minecraft.") || cn.startsWith("net.minecraftforge.")
                        || cn.startsWith("com.mojang.") || cn.startsWith("cpw.mods.")) {
                    continue;
                }
                if (cn.startsWith("org.spongepowered.") || cn.startsWith("com.terminalbane.")) {
                    continue;
                }
                // 【第32轮修225】启动器/加载器/库也不能当“承载物”（实测曾把 mio.Wrapper#main 误报成保活源）
                if (cn.startsWith("mio.") || cn.startsWith("com.tungsten") || cn.startsWith("org.jackhuang")
                        || cn.startsWith("cpw.mods.") || cn.startsWith("it.unimi.") || cn.startsWith("io.netty.")
                        || cn.startsWith("org.apache.") || cn.startsWith("com.google.") || cn.startsWith("kotlin.")) {
                    continue;
                }
                // 实体自己的方法（它自己 tick 里把自己塞回来）不算"承载物"
                try {
                    if (target != null) {
                        String own = target.getClass().getName();
                        if (cn.equals(own) || cn.startsWith(own + "$")) {
                            continue;
                        }
                    }
                } catch (Throwable ignored) {
                }
                return cn + "#" + el.getMethodName();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 已定位的承载物（类名，去重；供落盘 / 界面 / agent）。 */
    public static List<String> carriers() {
        List<String> out = new ArrayList<String>();
        try {
            for (Map.Entry<String, long[]> en : HITS.entrySet()) {
                if (en.getValue() != null && (en.getValue()[0] >= HIT_TO_REPORT
                        || (en.getValue().length > 2 && en.getValue()[2] >= CUM_TO_REPORT))) {
                    String c = en.getKey();
                    int h = c.indexOf('#');
                    out.add(h > 0 ? c.substring(0, h) : c);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 【第32轮修222】进程内共享的 nonce（同时写系统属性，供 agent 侧校验）。 */
    static synchronized String fileNonce() {
        try {
            String v = System.getProperty("tb.fileNonce");
            if (v != null && v.length() >= 8) {
                return v;
            }
            v = "tb" + Long.toHexString(System.nanoTime()) + Integer.toHexString((int) (Math.random() * 0xFFFF));
            System.setProperty("tb.fileNonce", v);
            return v;
        } catch (Throwable ignored) {
            return "tb0";
        }
    }

    /**
     * 【第32轮修229】**引导/加载器/库包 → 永不当“承载物”**（点号前缀）。
     * <p>为什么：实测曾把 `mio.Wrapper#main`（启动器主方法）写进名单，agent 在启动期装载后又去
     * retransform，导致 ModLauncher 初始化崩（`launchPlugins == null`）。
     * <p>判据是**结构性的**（包名前缀），不含任何对手 mod 名。
     */
    static final String[] CARRIER_BAN = {
            "cpw.mods.", "net.minecraftforge.", "org.spongepowered.", "net.minecraft.", "com.mojang.",
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "org.lwjgl.", "org.apache.", "com.google.",
            "io.netty.", "kotlin.", "it.unimi.", "com.tungsten", "org.jackhuang", "mio."
    };
    /** 【第32轮修229】该点号类名是否允许当承载物（引导/加载器/库包一律否）。 */
    public static boolean isCarrierNameAllowed(String dotted) {
        try {
            if (dotted == null || dotted.isEmpty()) {
                return false;
            }
            for (int i = 0; i < CARRIER_BAN.length; i++) {
                if (dotted.startsWith(CARRIER_BAN[i])) {
                    return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【第32轮修229】“世界已就绪”判据（读 mod 自己写的就绪标记，缓存 2 秒）。 */
    private static volatile long readyCheckedAt = 0L;
    private static volatile boolean readyCache = false;
    public static boolean gameWorldReady() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - readyCheckedAt < 2000L) {
                return readyCache;
            }
            readyCheckedAt = now;
            boolean r = false;
            java.io.File f = new java.io.File("/storage/emulated/0/FCL/tb_game_ready");
            if (f.isFile()) {
                java.util.List<String> ls = java.nio.file.Files.readAllLines(
                        f.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                for (int i = 0; i < ls.size(); i++) {
                    String line = ls.get(i);
                    if (line != null && line.contains("world=1")) {
                        r = true;
                        break;
                    }
                }
            }
            readyCache = r;
            return r;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 落盘（节流；供 agent 读取）。 */
    public static synchronized void save(boolean force) {
        try {
            long now = TrustedClock.monoMillis();
            if (!force && now - lastSave < 2000L) {
                return;
            }
            lastSave = now;
            File f = StateDir.file(FILE_NAME); // 【第32轮修223】写私有目录
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) {
                dir.mkdirs();
            }
            List<String> out = new ArrayList<String>();
            // 【第32轮修222】首行写 nonce（同时写系统属性，agent 侧校验）：防第三方直接覆写这份名单投毒。
            out.add("# TerminalBane 保活源名单（修216）· nonce=" + fileNonce());
            out.add("# 每行 <类名>#<方法>；agent 侧按此定向加固");
            for (Map.Entry<String, long[]> en : HITS.entrySet()) {
                long[] v = en.getValue();
                if (v == null || (v[0] < HIT_TO_REPORT && (v.length <= 2 || v[2] < CUM_TO_REPORT))) {
                    continue;
                }
                // 【第32轮修229】落盘前过滤：引导/加载器/库包永不写进名单
                //（历史脏条目如 mio.Wrapper#main 也会在下一次重写里被清掉）
                int hp = en.getKey().indexOf('#');
                String cname = hp > 0 ? en.getKey().substring(0, hp) : en.getKey();
                if (!isCarrierNameAllowed(cname)) {
                    continue;
                }
                String type = LAST_TYPE.get(en.getKey());
                out.add(en.getKey() + (type == null ? "" : "   # 重建类型=" + type));
            }
            // 【第32轮修240 g1】首行 = 会话签名（HMAC，密钥在 agent 进程内）⇒ 伪造/投毒的名单签不出 mac，
            // agent 侧 fail-secure 只审计不装断链规则（"借我方之手哑火无辜方法"的反噬通道就此关上）。
            try {
                StringBuilder body240 = new StringBuilder();
                for (int i = 0; i < out.size(); i++) {
                    body240.append(out.get(i)).append('\n');
                    TbMac.submit(out.get(i)); // 可信通道双写：内存当场登记（不经文件，免 mac）
                }
                out.add(0, "# mac=" + TbMac.mac(body240.toString()));
            } catch (Throwable ignored) {
            }
            Files.write(f.toPath(), out, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
        }
    }

    /** 体检 / 统计一行。 */
    public static String summaryLine() {
        try {
            int n = 0;
            for (Map.Entry<String, long[]> en : HITS.entrySet()) {
                if (en.getValue() != null && (en.getValue()[0] >= HIT_TO_REPORT
                        || (en.getValue().length > 2 && en.getValue()[2] >= CUM_TO_REPORT))) {
                    n++;
                }
            }
            return "已定位承载物×" + n + "｜累计重建观测×" + totalHits;
        } catch (Throwable ignored) {
            return "不可用";
        }
    }
}