package com.terminalbane.core;

import java.io.File;
import java.io.FileWriter;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 【修460 · 取长补短之刀A（mod 侧）：服务表 / 模块自证】。
 *
 * <p>对手实证（解析结论）：「回响物语2.0.0」的 {@code ArtemisExcluder}
 * （{@code excludeThirdPartyMods()} / {@code detachThirdPartyServiceJars()}）会把第三方
 * **从加载体系里摘掉**（mod 不被加载、服务 jar 被 detach）。被摘掉之后我们"什么都没有"——
 * 没有报错、没有日志，只是某些东西不再工作。
 *
 * <p>本类把它变成**可举证的结构判据**（不点名任何 mod）：
 * <ol>
 *   <li>扫 {@code mods/} 目录里每个 jar 的 {@code META-INF/mods.toml} ⇒ 得到「磁盘上的 modId 集合」；</li>
 *   <li>读 Forge 运行期的 {@code ModList} ⇒ 得到「实际被加载的 modId 集合」；</li>
 *   <li>**差集**（磁盘有、运行期无）＝ "jar 还在但没被加载" ⇒ 台账点名 + 计数；</li>
 *   <li>自证行出 {@code 服务表=加载X/磁盘Y/缺Z}。</li>
 * </ol>
 * 台账落盘：{@code FCL/terminalbane-service-ledger.log}（只写"变化"时，避免刷屏）。
 */
public final class ServiceLedger {

    /** 运行期加载的 mod 数。 */
    public static final AtomicLong LOADED = new AtomicLong();
    /** 磁盘上（有 mods.toml 的 jar）mod 数。 */
    public static final AtomicLong DISK = new AtomicLong();
    /** "磁盘有、运行期无" 的 jar 数（疑似被 exclude）。 */
    public static final AtomicLong MISSING = new AtomicLong();
    /** 检查轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final String LOG = "/storage/emulated/0/FCL/terminalbane-service-ledger.log";
    private static final long INTERVAL_MS = 60000L;

    private static volatile long lastMs = 0L;
    private static volatile String lastMissingSignature = "";
    /** 【修607 · 帧率止血】jar 读数缓存（path → {mtime,size,modId 或空串}）：mtime/size 未变即**不碰磁盘**
     *  ——治「服务表单轮峰值 735ms」（每轮重复开 jar 读 mods.toml）。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, String[]> JAR_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, String[]>();
    /** 【修607】单轮扫描预算（ms）：超预算 ⇒ 本轮中止，余下下轮再扫（缓存命中后下轮极快）。 */
    private static final long SCAN_BUDGET_MS = 150L;
    private static volatile long lastRoundMs = 0L;
    /** 【修608】后台扫描线程启动闸。 */
    private static volatile boolean started = false;

    private ServiceLedger() {
    }

    /** 【修608 · 帧率止血】把磁盘扫描**移出 tick 线程**：tick() 只在首次启动后台守护线程
     *  （tb-service-ledger），之后每 60s 后台跑一轮 scanOnce()（沿用 mtime 缓存 + 预算分片）——tick 侧零 IO。 */
    public static void tick() {
        try {
            if (started) {
                return;
            }
            synchronized (ServiceLedger.class) {
                if (started) {
                    return;
                }
                started = true;
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Thread.sleep(20000L); // 首扫延后（避开进世界/装模余波）
                        } catch (Throwable ignored) {
                        }
                        while (true) {
                            try {
                                scanOnce();
                            } catch (Throwable ignored) {
                            }
                            try {
                                Thread.sleep(INTERVAL_MS);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }, "tb-service-ledger");
                t.setDaemon(true);
                t.start();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修608】一轮磁盘扫描（原 tick 主体；只跑在 tb-service-ledger 线程上）。 */
    private static void scanOnce() {
        try {
            ROUNDS.incrementAndGet();
            long tbT0 = System.nanoTime(); // 【修607】本轮耗时预算计时
            // 1) 磁盘
            java.util.Map<String, String> disk = new java.util.LinkedHashMap<String, String>();
            File modsDir = modsDir();
            if (modsDir != null && modsDir.isDirectory()) {
                File[] jars = modsDir.listFiles();
                if (jars != null) {
                    for (int i = 0; i < jars.length; i++) {
                        File j = jars[i];
                        if (j == null || !j.isFile() || !j.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
                            continue;
                        }
                        // 【修607 · 帧率止血】缓存命中（mtime+size 未变）⇒ 直接用，不碰磁盘
                        String id;
                        String key = j.getAbsolutePath();
                        long mt = j.lastModified();
                        long sz = j.length();
                        String[] c = JAR_CACHE.get(key);
                        if (c != null && c[0].equals(String.valueOf(mt)) && c[1].equals(String.valueOf(sz))) {
                            id = c[2];
                        } else {
                            id = readModId(j);
                            JAR_CACHE.put(key, new String[]{String.valueOf(mt), String.valueOf(sz), id == null ? "" : id});
                        }
                        if (id != null && !id.isEmpty()) {
                            disk.put(id, j.getName());
                        }
                        // 【修607】单轮预算：超预算即中止本轮（分片；缓存使下轮极快）
                        if ((System.nanoTime() - tbT0) / 1_000_000L > SCAN_BUDGET_MS) {
                            break;
                        }
                    }
                }
            }
            DISK.set(disk.size());
            // 2) 运行期
            Set<String> runtime = runtimeModIds();
            LOADED.set(runtime.size());
            if (disk.isEmpty() && runtime.isEmpty()) {
                return;
            }
            List<String> missing = new ArrayList<String>();
            for (String id : disk.keySet()) {
                if (!runtime.contains(id)) {
                    missing.add(id + "(" + disk.get(id) + ")");
                }
            }
            MISSING.set(missing.size());
            if (!missing.isEmpty()) {
                String sig = missing.toString();
                boolean changed = !sig.equals(lastMissingSignature);
                lastMissingSignature = sig;
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] 【修460 服务表】磁盘上有 {} 个 mod、运行期只加载了 {} 个 ⇒ 差集 {}（jar 在但没被加载，疑似被 exclude）{}",
                        disk.size(), runtime.size(), missing.size(), missing);
                if (changed) {
                    appendLog("round=" + ROUNDS.get() + " disk=" + disk.size() + " loaded=" + runtime.size()
                            + " missing=" + missing);
                }
            }
            lastRoundMs = (System.nanoTime() - tbT0) / 1_000_000L; // 【修607】轮末耗时
        } catch (Throwable ignored) {
        }
    }

    /** mods 目录（先绝对路径，再退回工作目录）。 */
    private static File modsDir() {
        try {
            File f = new File("/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods");
            if (f.isDirectory()) {
                return f;
            }
        } catch (Throwable ignored) {
        }
        try {
            return new File("mods");
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读 jar 里 META-INF/mods.toml 的 modId（取第一个）。 */
    private static String readModId(File jar) {
        try {
            JarFile jf = new JarFile(jar);
            try {
                Enumeration<JarEntry> es = jf.entries();
                while (es.hasMoreElements()) {
                    JarEntry e = es.nextElement();
                    if (e == null || e.isDirectory()) {
                        continue;
                    }
                    String n = e.getName();
                    if (!"META-INF/mods.toml".equals(n) && !"META-INF/neoforge.mods.toml".equals(n)) {
                        continue;
                    }
                    InputStream in = jf.getInputStream(e);
                    try {
                        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[4096];
                        int r;
                        while ((r = in.read(buf)) > 0) {
                            bos.write(buf, 0, r);
                        }
                        String txt = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                        java.util.regex.Matcher m = java.util.regex.Pattern
                                .compile("modId\\s*=\\s*\"([^\"]+)\"").matcher(txt);
                        if (m.find()) {
                            return m.group(1);
                        }
                    } finally {
                        in.close();
                    }
                }
            } finally {
                jf.close();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 运行期已加载的 modId 集合（Forge API，失败则空集）。 */
    private static Set<String> runtimeModIds() {
        Set<String> out = new HashSet<String>();
        try {
            Object modList = Class.forName("net.minecraftforge.fml.ModList").getMethod("get").invoke(null);
            Object mods = modList.getClass().getMethod("getMods").invoke(modList);
            if (mods instanceof Iterable) {
                for (Object mi : (Iterable<?>) mods) {
                    if (mi == null) {
                        continue;
                    }
                    try {
                        Object id = mi.getClass().getMethod("getModId").invoke(mi);
                        if (id != null) {
                            out.add(String.valueOf(id));
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void appendLog(String line) {
        try {
            FileWriter w = new FileWriter(LOG, true);
            try {
                w.write('[' + String.valueOf(System.currentTimeMillis()) + "] " + line + '\n');
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "服务表=" + LOADED.get() + "/" + DISK.get() + "/缺" + MISSING.get() + "/耗" + lastRoundMs + "ms";
    }
}