package com.terminalbane.agent;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 【第32轮修161】完整性自检：
 * ① 自身（agent）jar 定位与 md5；
 * ② agent 类“加载字节 vs jar 字节”比对（不一致 = 疑被加载期改写；只记录不改字节）；
 * ③ 运行期间监测 agent / mod jar 文件是否被改动（大小/时间）。
 */
public final class Integrity {

    private static final Map<String, byte[]> ENTRIES = new HashMap<String, byte[]>();
    /** 【第32轮修169】mod jar 条目缓存。 */
    private static final Map<String, byte[]> MOD_ENTRIES = new HashMap<String, byte[]>();
    private static final Map<String, Object> WARNED = new ConcurrentHashMap<String, Object>();
    private static final ThreadLocal<Boolean> IN = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };
    private static volatile String JAR_PATH;
    private static volatile long JAR_MTIME = -1L;
    private static volatile long JAR_SIZE = -1L;
    private static volatile String MOD_JAR_PATH;
    private static volatile long MOD_MTIME = -1L;
    private static volatile long MOD_SIZE = -1L;

    private Integrity() {
    }

    /** 显式指定 agent jar 路径（测试用）。 */
    public static void setJarPath(String path) {
        JAR_PATH = path;
    }

    /** 定位 agent jar：优先 CodeSource；开发布局（build/classes）→ 探测 build/jar/terminalbane-agent.jar。 */
    public static String jarPath() {
        if (JAR_PATH != null) {
            return JAR_PATH;
        }
        try {
            java.security.CodeSource cs = TBAgent.class.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return null;
            }
            String p = cs.getLocation().toURI().getPath();
            File f = new File(p);
            if (f.isFile()) {
                JAR_PATH = f.getAbsolutePath();
                return JAR_PATH;
            }
            File parent = f.getParentFile();
            if ("classes".equals(f.getName()) && parent != null) {
                File cand = new File(parent, "jar/terminalbane-agent.jar");
                if (cand.isFile()) {
                    JAR_PATH = cand.getAbsolutePath();
                    return JAR_PATH;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }


    // ==================================================================================
    // 【修629】语义等价比对 —— 治「我方类每局被误判为被改写」
    //
    // 病根（2026-10-27 实机取证，4 局全一致）：
    //   每局稳定 3 次「[自我基线] … 与 jar 不一致 → 已还原原版字节」：
    //     BusGuard$TbProbeEvent / HookBridge / ForceSpawnClient，selfBaselineFixes=3。
    //   旧判据是「字节逐字相等」，而 ModLauncher/Mixin 在首载期会重排常量池/插调试信息
    //   ⇒ 字节不同但语义完全等价 ⇒ 每局误判 + 第 3 次触发 Tripwire（本意是抓 attach 二次 agent）。
    //
    // 刀法：不比字节，比类结构（访问标志/类名/父类/接口/字段表/方法签名）。
    //   方法体（Code 属性）不参与比较 —— 那正是 Mixin 合法改写的地方；
    //   而真正的攻击（掉包类/改签名/换父类）必然动结构。
    // ==================================================================================

    /** 语义等价：true = 结构一致（可放行）/ 无法解析（不误报）。 */
    public static boolean semanticallySame(byte[] a, byte[] b) {
        try {
            if (a == null || b == null) {
                return true;
            }
            if (a == b || java.util.Arrays.equals(a, b)) {
                return true;
            }
            String sa = structureOf(a);
            String sb = structureOf(b);
            if (sa == null || sb == null) {
                return true;   // 解析失败 ⇒ 不误报（宁可放过，不可错杀）
            }
            return sa.equals(sb);
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 抽出类结构指纹：访问标志 + 类名 + 父类 + 接口 + 字段(access:name:desc) + 方法(access:name:desc)。
     * <p>不含方法体、不含常量池顺序。解析不了返回 null（调用方据此放行）。
     */
    public static String structureOf(byte[] cf) {
        try {
            if (cf == null || cf.length < 10 || (cf[0] & 0xFF) != 0xCA || (cf[1] & 0xFF) != 0xFE) {
                return null;
            }
            int[] p = new int[]{8};                       // 跳过 magic(4) + minor(2) + major(2)
            int cpCount = u2(cf, p);
            String[] utf = new String[cpCount];
            int[] clsNameIdx = new int[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int t = cf[p[0]++] & 0xFF;
                switch (t) {
                    case 1: {
                        int len = u2(cf, p);
                        utf[i] = new String(cf, p[0], len, java.nio.charset.StandardCharsets.UTF_8);
                        p[0] += len;
                        break;
                    }
                    case 7: clsNameIdx[i] = u2(cf, p); break;
                    case 8: case 16: case 19: case 20: p[0] += 2; break;
                    case 15: p[0] += 3; break;
                    case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18: p[0] += 4; break;
                    case 5: case 6: p[0] += 8; i++; break;
                    default: return null;
                }
            }
            StringBuilder sb = new StringBuilder(256);
            sb.append("acc=").append(u2(cf, p)).append(';');
            int thisIdx = u2(cf, p);
            int superIdx = u2(cf, p);
            sb.append("this=").append(clsName(utf, clsNameIdx, thisIdx)).append(';');
            sb.append("super=").append(clsName(utf, clsNameIdx, superIdx)).append(';');
            int ifCount = u2(cf, p);
            String[] ifs = new String[ifCount];
            for (int i = 0; i < ifCount; i++) {
                ifs[i] = clsName(utf, clsNameIdx, u2(cf, p));
            }
            java.util.Arrays.sort(ifs);
            for (String s : ifs) {
                sb.append("impl=").append(s).append(';');
            }
            int fCount = u2(cf, p);
            String[] fields = new String[fCount];
            for (int i = 0; i < fCount; i++) {
                int facc = u2(cf, p);
                String fn = utf[u2(cf, p)];
                String fd = utf[u2(cf, p)];
                skipAttributes(cf, p);
                fields[i] = facc + ":" + fn + ":" + fd;
            }
            java.util.Arrays.sort(fields);
            for (String s : fields) {
                sb.append("F=").append(s).append(';');
            }
            int mCount = u2(cf, p);
            String[] methods = new String[mCount];
            for (int i = 0; i < mCount; i++) {
                int macc = u2(cf, p);
                String mn = utf[u2(cf, p)];
                String md = utf[u2(cf, p)];
                skipAttributes(cf, p);
                methods[i] = macc + ":" + mn + ":" + md;
            }
            java.util.Arrays.sort(methods);
            for (String s : methods) {
                sb.append("M=").append(s).append(';');
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static int u2(byte[] b, int[] p) {
        int v = ((b[p[0]] & 0xFF) << 8) | (b[p[0] + 1] & 0xFF);
        p[0] += 2;
        return v;
    }

    private static String clsName(String[] utf, int[] clsNameIdx, int idx) {
        try {
            if (idx <= 0 || idx >= clsNameIdx.length || clsNameIdx[idx] <= 0) {
                return "?";
            }
            return utf[clsNameIdx[idx]];
        } catch (Throwable t) {
            return "?";
        }
    }

    private static void skipAttributes(byte[] cf, int[] p) {
        int n = u2(cf, p);
        for (int i = 0; i < n; i++) {
            p[0] += 2;                       // attribute_name_index
            // 【修629】属性长度是 **u4**（不是 u2！）：用 u2 只读到高 16 位，
            //   Code 的 29 字节会读成 0 ⇒ 指针不前进 ⇒ 后续方法名全解析成 null。
            //   这个 bug 是 TestSemanticSame 抓出来的（结构指纹里出现 M=29:null:null）。
            long len = u4(cf, p);
            p[0] += (int) len;
        }
    }

    private static long u4(byte[] b, int[] p) {
        long v = ((long) (b[p[0]] & 0xFF) << 24)
                | ((b[p[0] + 1] & 0xFF) << 16)
                | ((b[p[0] + 2] & 0xFF) << 8)
                | (b[p[0] + 3] & 0xFF);
        p[0] += 4;
        return v;
    }


    /** 【修629】是不是「主件」mod jar（排除 .pre/.bak/.orig/.old/.disabled 等备份与停用件）。 */
    private static boolean isPrimaryModJar(String name) {
        if (name == null) {
            return false;
        }
        String n = name.toLowerCase(java.util.Locale.ROOT);
        if (!n.startsWith("terminalbane") || !n.endsWith(".jar")) {
            return false;
        }
        // 备份/停用后缀：命中任一 ⇒ 不是主件
        return !(n.contains(".pre") || n.contains(".bak") || n.contains(".orig")
                || n.contains(".old") || n.contains(".disabled") || n.contains(".backup")
                || n.contains(".tmp") || n.contains(".save"));
    }

    /** agent 类字节与自身 jar 中同名字节是否一致。true = 一致 / 未知（不误报）。 */
    public static boolean sameAsJar(String classNameDot, byte[] buffer) {
        try {
            if (buffer == null || classNameDot == null) {
                return true;
            }
            if (IN.get().booleanValue()) {
                return true;
            }
            IN.set(Boolean.TRUE);
            try {
                byte[] ref = entry(classNameDot);
                if (ref == null) {
                    return true;
                }
                return MessageDigest.isEqual(digest(ref), digest(buffer));
            } finally {
                IN.set(Boolean.FALSE);
            }
        } catch (Throwable t) {
            return true;
        }
    }

    /** 一个类是否已经警告过（供调用方节流）。 */
    public static boolean warnOnce(String key) {
        try {
            return WARNED.putIfAbsent(key, Boolean.TRUE) == null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 启动时输出自身 jar 与 mod jar 的 md5（并记录大小/时间，供运行期变更监测）。 */
    public static void logStartupHashes(String modsDir) {
        try {
            String jar = jarPath();
            if (jar != null) {
                File f = new File(jar);
                JAR_MTIME = f.lastModified();
                JAR_SIZE = f.length();
                AgentLog.info("[完整性] agent jar=" + jar + " md5=" + md5File(f) + "（" + f.length() + "B）");
            }
        } catch (Throwable ignored) {
        }
        try {
            File dir = new File(modsDir);
            File[] fs = dir.listFiles();
            File best = null;
            if (fs != null) {
                for (int i = 0; i < fs.length; i++) {
                    File f = fs[i];
                    String n = f.getName();
                    // 【修629】选主件，不靠 mtime 猜：
                    //   旧逻辑「startsWith(terminalbane) && endsWith(.jar) + 取 mtime 最大」有两个隐患：
                    //   ① 备份 terminalbane-1.0.0.jar.pre修628b-… 与主件 mtime 可能完全相同（实测 22:13 同秒），
                    //      listFiles() 顺序不确定 ⇒ 可能选中备份；
                    //   ② 将来若有人用 .jar.bak / .jar.orig 命名，同样会被 endsWith(.jar) 之外的形态绕过或误选。
                    //   现在：**只认主件**（名字形如 terminalbane-<版本>.jar，且不含 .pre/.bak/.orig/.old 等备份后缀），
                    //   主件多于一个时再按 mtime 取最新。
                    if (isPrimaryModJar(n)) {
                        if (best == null || f.lastModified() > best.lastModified()) {
                            best = f;
                        }
                    }
                }
            }
            if (best != null) {
                MOD_JAR_PATH = best.getAbsolutePath();
                MOD_MTIME = best.lastModified();
                MOD_SIZE = best.length();
                AgentLog.info("[完整性] mod jar=" + best.getAbsolutePath() + " md5=" + md5File(best)
                        + "（" + best.length() + "B）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 心跳配套：每轮检查 agent / mod jar 是否在运行期间被改动（大小/时间变化）。 */
    public static void checkJarChanged() {
        try {
            String jar = jarPath();
            if (jar != null && JAR_SIZE >= 0L) {
                File f = new File(jar);
                if (f.length() != JAR_SIZE || f.lastModified() != JAR_MTIME) {
                    JAR_SIZE = f.length();
                    JAR_MTIME = f.lastModified();
                    AgentLog.warn("[完整性] agent jar 在运行期间被改动（大小/时间变化）：" + jar);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (MOD_JAR_PATH != null && MOD_SIZE >= 0L) {
                File fm = new File(MOD_JAR_PATH);
                if (fm.length() != MOD_SIZE || fm.lastModified() != MOD_MTIME) {
                    MOD_SIZE = fm.length();
                    MOD_MTIME = fm.lastModified();
                    AgentLog.warn("[完整性] mod jar 在运行期间被改动（大小/时间变化）：" + MOD_JAR_PATH);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 整个文件的 md5（hex）。 */
    public static String md5File(File f) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            InputStream in = new FileInputStream(f);
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                }
            } finally {
                in.close();
            }
            return hex(md.digest());
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 【第32轮修169】显式指定 mod jar 路径（测试用）。 */
    public static void setModJarPath(String path) {
        MOD_JAR_PATH = path;
    }
    /** 【第32轮修169】mod jar 里某个类的原始字节（优先缓存；无则 null）。 */
    /** 【第32轮修177】agent jar 里某个类的原始字节（供 agent 自我基线还原；无则 null）。 */
    public static byte[] agentBaseline(String classNameDot) {
        return entry(classNameDot);
    }
    public static byte[] modBaseline(String classNameDot) {
        try {
            if (classNameDot == null || MOD_JAR_PATH == null) {
                return null;
            }
            byte[] c = MOD_ENTRIES.get(classNameDot);
            if (c != null) {
                return c;
            }
            ZipFile zf = new ZipFile(MOD_JAR_PATH);
            try {
                ZipEntry e = zf.getEntry(classNameDot.replace('.', '/') + ".class");
                if (e == null) {
                    return null;
                }
                InputStream in = zf.getInputStream(e);
                ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                in.close();
                byte[] out = bos.toByteArray();
                MOD_ENTRIES.put(classNameDot, out);
                return out;
            } finally {
                zf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }
    /** 【第32轮修169】朴素 ASCII 子串扫描（用于“跳过自我基线”的标记检测）。 */
    public static boolean containsAscii(byte[] hay, String needle) {
        try {
            if (hay == null || needle == null || needle.length() == 0) {
                return false;
            }
            byte[] nd = needle.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            outer:
            for (int i = 0; i + nd.length <= hay.length; i++) {
                for (int j = 0; j < nd.length; j++) {
                    if (hay[i + j] != nd[j]) {
                        continue outer;
                    }
                }
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
    private static byte[] entry(String dot) {
        try {
            byte[] c = ENTRIES.get(dot);
            if (c != null) {
                return c;
            }
            String jar = jarPath();
            if (jar == null) {
                return null;
            }
            ZipFile zf = new ZipFile(jar);
            try {
                ZipEntry e = zf.getEntry(dot.replace('.', '/') + ".class");
                if (e == null) {
                    return null;
                }
                InputStream in = zf.getInputStream(e);
                ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                in.close();
                byte[] out = bos.toByteArray();
                ENTRIES.put(dot, out);
                return out;
            } finally {
                zf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] digest(byte[] b) {
        try {
            return MessageDigest.getInstance("MD5").digest(b);
        } catch (Throwable t) {
            return new byte[0];
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (int i = 0; i < b.length; i++) {
            int v = b[i] & 0xFF;
            if (v < 16) {
                sb.append('0');
            }
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }
}