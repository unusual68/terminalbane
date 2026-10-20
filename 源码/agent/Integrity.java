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
                    if (n.startsWith("terminalbane") && n.endsWith(".jar")) {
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