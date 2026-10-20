package com.terminalbane.agent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 【第32轮修213】已加载原生库（.so）审计。
 * <p>
 * 背景：Java 层的调用点封锁（load/loadLibrary/JNA/Unsafe…）只能拦住「通过 Java 调进去」的原生路径；
 * 若对手已把恶意 <b>.so</b> 弄进进程（自解压 / 由别的 mod 先手加载 / 从可写目录 dlopen），
 * 它后续的滥用是 Java 层看不见的。本类做两件**结构性、无名单**的事：
 * <ol>
 *   <li>读 {@code /proc/self/maps} 枚举「已映射进本进程的 .so」，按**路径来源**分级：
 *       系统与应用安装目录 = 正常；共享存储（/sdcard 等）/ 临时目录 / 别的应用私有目录 /
 *       已删除 / memfd = 可疑；其余 = 注意（非常规目录）。</li>
 *   <li>扫 mods 目录里每个 jar 是否**内嵌原生库**（{@code lib/**}{@code .so}）——只看结构，不看是谁。</li>
 * </ol>
 * 输出：AgentLog（节流）+ 统计文件一行，供 K 菜单【审计/体检】查看。
 */
public final class NativeAudit {

    private static final Set<String> OK_PREFIXES = new LinkedHashSet<String>();
    private static final Set<String> WORRY_PREFIXES = new LinkedHashSet<String>();
    private static final Map<String, String> SEEN = new LinkedHashMap<String, String>();
    private static volatile long lastScanMs;
    private static volatile String modsSummary = "未扫描";
    private static volatile int lastLibs;
    private static volatile int lastSuspicious;
    private static volatile int lastWatch;

    static {
        // 可信：系统 / 只读安装目录 / FCL 运行时
        OK_PREFIXES.add("/system/");
        OK_PREFIXES.add("/system_ext/");
        OK_PREFIXES.add("/vendor/");
        OK_PREFIXES.add("/product/");
        OK_PREFIXES.add("/odm/");
        OK_PREFIXES.add("/apex/");
        OK_PREFIXES.add("/dev/");
        OK_PREFIXES.add("/data/app/");
        OK_PREFIXES.add("/data/user/0/com.tungsten.fcl/app_runtime");
        // 可疑：可写共享存储 / 临时目录
        WORRY_PREFIXES.add("/sdcard/");
        WORRY_PREFIXES.add("/storage/emulated/");
        WORRY_PREFIXES.add("/storage/");
        WORRY_PREFIXES.add("/mnt/");
        WORRY_PREFIXES.add("/data/local/tmp/");
        WORRY_PREFIXES.add("/data/tmp/");
        WORRY_PREFIXES.add("/tmp/");
        WORRY_PREFIXES.add("/var/tmp/");
    }

    private NativeAudit() {
    }

    /** 扫描一轮并上报（内部节流；由 TBAgent 的周期线程驱动）。 */
    public static void scanAndReport(AgentConfig cfg) {
        try {
            long now = TrustedClock.monoMillis();
            long interval = cfg == null ? 30000L : Math.max(3000L, cfg.nativeAuditIntervalMs);
            boolean first = SEEN.isEmpty();
            if (!first && now - lastScanMs < interval) {
                return;
            }
            lastScanMs = now;

            List<String> loaded = readLoadedNativeLibs();
            List<String> suspicious = new ArrayList<String>();
            List<String> watch = new ArrayList<String>();
            List<String> fresh = new ArrayList<String>();
            for (String p : loaded) {
                String tag = cfg != null ? classify(p, cfg.nativeAuditAllow) : classify(p, "");
                if (!SEEN.containsKey(p)) {
                    SEEN.put(p, tag == null ? "ok" : tag);
                    if (!first) {
                        fresh.add(tag == null ? p : (p + "(" + tag + ")"));
                    }
                }
                if (tag != null) {
                    if (tag.startsWith("可疑")) {
                        suspicious.add(p + "(" + tag + ")");
                    } else {
                        watch.add(p + "(" + tag + ")");
                    }
                }
            }
            lastLibs = loaded.size();
            lastSuspicious = suspicious.size();
            lastWatch = watch.size();

            if (first) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < suspicious.size() && i < 8; i++) {
                    if (sb.length() > 0) {
                        sb.append("，");
                    }
                    sb.append(suspicious.get(i));
                }
                AgentLog.info("[原生库审计] 已映射 .so " + loaded.size() + " 个（可疑 " + suspicious.size()
                        + " / 注意 " + watch.size() + " / 其余正常）" + (sb.length() == 0 ? "" : "；可疑：" + sb));
            } else if (!fresh.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < fresh.size() && i < 10; i++) {
                    if (sb.length() > 0) {
                        sb.append("，");
                    }
                    sb.append(fresh.get(i));
                }
                AgentLog.info("[原生库审计] 新增 .so " + fresh.size() + " 个：" + sb);
            }
            // 内嵌原生库的模组（结构性扫描，一次即可）
            if (cfg != null && cfg.nativeAuditModsScan && "未扫描".equals(modsSummary)) {
                modsSummary = scanModsForNative(cfg.modsDir);
                AgentLog.info("[原生库审计] " + modsSummary);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 解析 /proc/self/maps 里的 .so（去重、保留首次出现顺序）。 */
    public static List<String> readLoadedNativeLibs() {
        List<String> out = new ArrayList<String>();
        Set<String> seen = new LinkedHashSet<String>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream("/proc/self/maps"), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                int i = line.indexOf('/');
                if (i < 0) {
                    continue;
                }
                String p = line.substring(i).trim();
                int sp = p.indexOf(" (deleted)");
                boolean deleted = sp >= 0;
                if (deleted) {
                    p = p.substring(0, sp);
                }
                if (!p.endsWith(".so") && p.indexOf(".so ") < 0) {
                    continue;
                }
                String key = deleted ? (p + " (deleted)") : p;
                if (seen.add(key)) {
                    out.add(key);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** 分级：返回 null=正常；「可疑…」/「注意…」=需要看一眼。 */
    public static String classify(String path, String extraAllow) {
        try {
            if (path == null || path.length() == 0) {
                return null;
            }
            String low = path.toLowerCase();
            if (low.contains("memfd:")) {
                return "可疑·内存文件";
            }
            if (low.contains("(deleted)")) {
                return "可疑·已删除";
            }
            if (extraAllow != null && extraAllow.length() > 0) {
                for (String t : extraAllow.split(",")) {
                    String s = t.trim().toLowerCase();
                    if (s.length() > 0 && low.startsWith(s)) {
                        return null;
                    }
                }
            }
            for (String w : WORRY_PREFIXES) {
                if (low.startsWith(w)) {
                    return "可疑·可写目录";
                }
            }
            for (String ok : OK_PREFIXES) {
                if (low.startsWith(ok)) {
                    return null;
                }
            }
            // 宿主应用（FCL 游戏运行时 / Operit 本体）：正常应从 /lib 或 app_runtime 加载；
            // 出现在它们的可写子目录里也只是“注意”（降噪），真正可疑的是共享存储/临时目录。
            if (low.startsWith("/data/user/0/com.tungsten.fcl/") || low.startsWith("/data/user/0/com.ai.assistance.operit/")
                    || low.startsWith("/data/data/com.tungsten.fcl/") || low.startsWith("/data/data/com.ai.assistance.operit/")) {
                return "注意·宿主目录";
            }
            if (low.startsWith("/data/user/0/") || low.startsWith("/data/data/")
                    || low.startsWith("/data/user_de/")) {
                return "可疑·他应用目录";
            }
            return "注意·非常规目录";
        } catch (Throwable t) {
            return null;
        }
    }

    /** 扫 mods 目录：哪些 jar 内嵌了原生库（只看结构）。 */
    public static String scanModsForNative(String modsDir) {
        try {
            File dir = new File(modsDir);
            File[] jars = dir.listFiles();
            if (jars == null) {
                return "内嵌原生库扫描：目录不可读（" + modsDir + "）";
            }
            int jarsWithSo = 0;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < jars.length; i++) {
                File jf = jars[i];
                if (jf == null || !jf.getName().endsWith(".jar") || jf.getName().endsWith(".disabled")) {
                    continue;
                }
                int n = countNativeEntries(jf);
                if (n > 0) {
                    jarsWithSo++;
                    if (sb.length() < 400) {
                        if (sb.length() > 0) {
                            sb.append("，");
                        }
                        sb.append(jf.getName()).append("(.so×").append(n).append(")");
                    }
                }
            }
            return "内嵌原生库的模组 " + jarsWithSo + " 个：" + (sb.length() == 0 ? "（无）" : sb.toString());
        } catch (Throwable t) {
            return "内嵌原生库扫描：异常 " + t;
        }
    }

    private static int countNativeEntries(File jarFile) {
        JarFile jar = null;
        int n = 0;
        try {
            jar = new JarFile(jarFile);
            Enumeration<JarEntry> en = jar.entries();
            while (en.hasMoreElements()) {
                JarEntry e = en.nextElement();
                String name = e.getName();
                if (name != null && (name.endsWith(".so") || name.endsWith(".so.gz") || name.indexOf(".so.") >= 0)) {
                    n++;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (jar != null) {
                    jar.close();
                }
            } catch (Throwable ignored) {
            }
        }
        return n;
    }

    /** 统计文件一行。 */
    public static String summaryLine() {
        return "nativeLibs=" + lastLibs + " 可疑=" + lastSuspicious + " 注意=" + lastWatch + " | " + modsSummary;
    }

    /** 自检入口：直接跑一轮（用于离线验证解析逻辑）。 */
    public static void main(String[] args) {
        List<String> libs = readLoadedNativeLibs();
        System.out.println("[selftest] 已映射 .so " + libs.size() + " 个");
        int s = 0;
        for (String p : libs) {
            String tag = classify(p, "");
            if (tag != null) {
                s++;
                if (s <= 12) {
                    System.out.println("   " + tag + " | " + p);
                }
            }
        }
        System.out.println("[selftest] 可疑/注意合计 " + s);
        if (args.length > 0) {
            System.out.println("[selftest] " + scanModsForNative(args[0]));
        }
    }
}
