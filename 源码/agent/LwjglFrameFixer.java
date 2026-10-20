package com.terminalbane.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** 【修508 · 车45D】LWJGL 帧救援（重启版）：把「只检视」改回「真补帧」，并修掉当年救不动的真原因。
 *
 *  <p><b>为什么重启这把刀</b>：车44 之后几局的崩点已钉死 ＝
 *  {@code org/lwjgl/system/Library.loadNative(...)} 抛
 *  {@code VerifyError: Expecting a stackmap frame at branch target NN}（异常里 Stackmap Table 为空）。
 *  同一局的相邻两行给出**现场交接铁证**：
 *  我方 {@code [修476 帧检视] org/lwjgl/system/Library len=21870 frames=1}（流到我方手里时栈图完好）
 *  → 紧接着 {@code [MioLibPatcher/INFO]: Patch target class: org/lwjgl/system/Library}
 *  ⇒ 平台侧 javaagent（FCL 自带 {@code MioLibPatcher.jar}，javassist 系）把 loadNative 改坏且没重算帧。
 *  ⇒ 正解不是「绕开校验」（车45C 平台参数未生效），而是**我方在链尾把它改坏的帧重算回来**。
 *
 *  <p><b>当年（车14/车20）为什么救不动</b>：本类 {@code fix()} 只要层次解析不全就
 *  {@code lastUnresolved=true ⇒ return null}（宁可 pass-through 也不产坏帧）——而 LWJGL 类在早期窗口
 *  还没进 {@code getAllLoadedClasses()}，所以 {@code resolve()} 必然失败 ⇒ **整车无声放弃**。
 *  车45D 补上「**离线类资源层次表**」：直接 {@code loader.getResourceAsStream(name+".class")} 读字节、ASM
 *  解析 superName/interfaces（**只读字节、绝不 Class.forName ⇒ 不违反铁律#1**），于是 LWJGL 的栈图能真算出来。
 *
 *  <p><b>闸门</b>：{@link #REWRITE} 默认 **true**（真补帧）。要回到「只检视不改写」：
 *  启动加 {@code -Dtb.lwjglFixer.rewrite=false}（车45A 用的就是这个开关）。
 */
public final class LwjglFrameFixer {

    /** 【修508】改写闸门：默认 **true**（真补帧）。{@code -Dtb.lwjglFixer.rewrite=false} ⇒ 只检视不改写。 */
    public static final boolean REWRITE = Boolean.parseBoolean(System.getProperty("tb.lwjglFixer.rewrite", "true"));

    /** 统计与留证（判读用；日志只打前 {@link #LOG_CAP} 条，防刷屏）。 */
    public static final AtomicInteger fixedCount = new AtomicInteger();
    public static final AtomicInteger bailCount = new AtomicInteger();
    private static final AtomicInteger LOGGED = new AtomicInteger();
    private static final int LOG_CAP = 60;

    /** 本次 fix() 是否因「层次解析不全」而放弃（放弃 ⇒ 返回 null ⇒ 调用方 pass-through）。 */
    private static volatile boolean lastUnresolved = false;
    /** 最近一次结果描述（供探针/台账读）。 */
    public static volatile String lastReason = "";
    /** 最近一次拿到的加载器（离线读类资源用）。 */
    private static volatile ClassLoader lastLoader = null;

    private static volatile long indexAt = 0L;
    private static volatile Map<String, String> SUPERS = null;
    private static volatile Map<String, List<String>> IFACES = null;

    /** 【修508】离线类资源层次表（读 .class 字节解析，绝不触发类加载）。 */
    private static final Map<String, String> B_SUP = Collections.synchronizedMap(new HashMap<String, String>());
    private static final Map<String, List<String>> B_IF = Collections.synchronizedMap(new HashMap<String, List<String>>());
    private static final Set<String> B_MISS = Collections.synchronizedSet(new HashSet<String>());
    private static final AtomicInteger B_LOOKUPS = new AtomicInteger();

    private LwjglFrameFixer() {
    }

    /** 返回修好栈图的字节；失败（或层次解析不全）返回 null。 */
    public static byte[] fix(byte[] in, ClassLoader loader) {
        // 【修508】闸门关闭 ⇒ 只检视不改写（车45A 的对照档）。
        if (!REWRITE) {
            lastUnresolved = false;
            lastReason = "rewrite=off";
            return null;
        }
        if (in == null || in.length < 64) {
            return null;
        }
        if (loader != null) {
            lastLoader = loader;
        }
        try {
            lastUnresolved = false;
            lastReason = "";
            ClassReader cr = new ClassReader(in);
            final String name = cr.getClassName();
            final List<String> unresolved = new ArrayList<String>();
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
                @Override
                protected String getCommonSuperClass(String t1, String t2) {
                    String r = resolve(t1, t2, unresolved);
                    if (r == null) {
                        // 只在「已加载类 + 离线字节」都推不出来 ⇒ 记未定，收工后整单放弃（不产可疑帧）
                        lastUnresolved = true;
                        return "java/lang/Object";
                    }
                    return r;
                }
            };
            cr.accept(cw, 0);
            if (lastUnresolved) {
                bailCount.incrementAndGet();
                lastReason = "unresolved:" + unresolved;
                logQuiet("[修508 帧救援-放弃] " + name + " 层次解析不全（" + unresolved.size()
                        + "）首缺=" + head(unresolved, 3));
                return null;
            }
            byte[] out = cw.toByteArray();
            if (out != null && out.length > 0) {
                fixedCount.incrementAndGet();
                lastReason = "ok:" + in.length + "->" + out.length;
                logQuiet("[修508 帧救援] " + name + " 已回写栈图 " + in.length + "->" + out.length);
                return out;
            }
        } catch (Throwable t) {
            lastReason = "err:" + t;
        }
        return null;
    }

    /** 结果摘要（探针/台账用）。 */
    public static String stat() {
        return "fixed=" + fixedCount.get() + " bail=" + bailCount.get()
                + " byteLookups=" + B_LOOKUPS.get() + " last=" + lastReason;
    }

    private static void logQuiet(String msg) {
        if (LOGGED.incrementAndGet() <= LOG_CAP) {
            try {
                AgentLog.info(msg);
            } catch (Throwable ignored) {
            }
        }
    }

    private static String head(List<String> l, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size() && i < n; i++) {
            sb.append(i == 0 ? "" : ",").append(l.get(i));
        }
        return sb.toString();
    }

    /** 零类加载地求公共父类；解析不出来返回 null（＝不救）。 */
    private static String resolve(String t1, String t2, List<String> unresolved) {
        if (t1 == null || t2 == null) {
            return null;
        }
        if (t1.equals(t2)) {
            return t1;
        }
        if ("java/lang/Object".equals(t1) || "java/lang/Object".equals(t2)) {
            return "java/lang/Object";
        }
        List<String> a1 = ancestors(t1, unresolved);
        List<String> a2 = ancestors(t2, unresolved);
        if (a1 == null || a2 == null) {
            return null;
        }
        Set<String> s2 = new HashSet<String>(a2);
        for (int i = 0; i < a1.size(); i++) {
            if (s2.contains(a1.get(i))) {
                return a1.get(i);
            }
        }
        return null;
    }

    /** 从「已加载类」现建层次索引（≤2s 缓存；**只读**，不加载任何类、不碰 ProtectionDomain）。 */
    private static Map<String, String> supers() {
        long now = TrustedClock.monoMillis();
        if (SUPERS != null && now - indexAt < 2000L) {
            return SUPERS;
        }
        java.lang.instrument.Instrumentation ins;
        try {
            ins = TBAgent.instRef();
        } catch (Throwable t) {
            return SUPERS;
        }
        if (ins == null) {
            return SUPERS;
        }
        Map<String, String> sup = new HashMap<String, String>();
        Map<String, List<String>> itf = new HashMap<String, List<String>>();
        try {
            Class<?>[] all = ins.getAllLoadedClasses();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || c.isPrimitive() || c.isArray()) {
                    continue;
                }
                String n = c.getName().replace('.', '/');
                Class<?> s = c.getSuperclass();
                sup.put(n, s == null ? null : s.getName().replace('.', '/'));
                Class<?>[] is = c.getInterfaces();
                if (is != null && is.length > 0) {
                    List<String> l = new ArrayList<String>(is.length);
                    for (int k = 0; k < is.length; k++) {
                        if (is[k] != null) {
                            l.add(is[k].getName().replace('.', '/'));
                        }
                    }
                    itf.put(n, l);
                }
            }
        } catch (Throwable t) {
            return SUPERS;
        }
        IFACES = itf;
        SUPERS = sup;
        indexAt = now;
        return sup;
    }

    /** 某类是否可解析（已加载索引 → 离线字节表）。 */
    private static boolean known(String n) {
        Map<String, String> sup = supers();
        if (sup != null && sup.containsKey(n)) {
            return true;
        }
        if (B_SUP.containsKey(n)) {
            return true;
        }
        if (B_MISS.contains(n)) {
            return false;
        }
        return loadBytes(n);
    }

    private static String superOf(String n) {
        Map<String, String> sup = supers();
        if (sup != null && sup.containsKey(n)) {
            return sup.get(n);
        }
        if (B_SUP.containsKey(n)) {
            return B_SUP.get(n);
        }
        if (!loadBytes(n)) {
            return null;
        }
        return B_SUP.get(n);
    }

    private static List<String> ifacesOf(String n) {
        Map<String, List<String>> itf = IFACES;
        if (itf != null && itf.containsKey(n)) {
            return itf.get(n);
        }
        if (B_IF.containsKey(n)) {
            return B_IF.get(n);
        }
        if (!B_SUP.containsKey(n) && !loadBytes(n)) {
            return null;
        }
        return B_IF.get(n);
    }

    /** 【修508】离线读类资源建层次（**零类加载**）：只允许我们关心的命名空间，且总量设上限。 */
    private static boolean loadBytes(String n) {
        if (n == null || !allowBytes(n)) {
            B_MISS.add(n == null ? "?" : n);
            return false;
        }
        if (B_LOOKUPS.get() > 6000) {
            B_MISS.add(n);
            return false;
        }
        try {
            B_LOOKUPS.incrementAndGet();
            java.io.InputStream is = null;
            ClassLoader l = lastLoader;
            if (l != null) {
                try {
                    is = l.getResourceAsStream(n + ".class");
                } catch (Throwable ignored) {
                }
            }
            if (is == null) {
                is = ClassLoader.getSystemResourceAsStream(n + ".class");
            }
            if (is == null) {
                B_MISS.add(n);
                return false;
            }
            byte[] b = readAll(is);
            ClassReader cr = new ClassReader(b);
            B_SUP.put(n, cr.getSuperName());
            String[] itf = cr.getInterfaces();
            List<String> l2 = new ArrayList<String>();
            if (itf != null) {
                for (int i = 0; i < itf.length; i++) {
                    l2.add(itf[i]);
                }
            }
            B_IF.put(n, l2);
            return true;
        } catch (Throwable t) {
            B_MISS.add(n);
            return false;
        }
    }

    private static boolean allowBytes(String n) {
        return n.startsWith("org/lwjgl/") || n.startsWith("java/") || n.startsWith("javax/")
                || n.startsWith("sun/") || n.startsWith("jdk/") || n.startsWith("it/unimi/")
                || n.startsWith("com/mojang/") || n.startsWith("net/lwjgl/");
    }

    private static byte[] readAll(java.io.InputStream is) throws java.io.IOException {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(1024);
        byte[] buf = new byte[8192];
        int r;
        while ((r = is.read(buf)) > 0) {
            bo.write(buf, 0, r);
        }
        try {
            is.close();
        } catch (Throwable ignored) {
        }
        return bo.toByteArray();
    }

    /** 某个类的祖先闭包（含自身）；出现「查不到」的名字 ⇒ 返回 null（＝解析不全，不救）。 */
    private static List<String> ancestors(String name, List<String> unresolved) {
        List<String> out = new ArrayList<String>();
        Set<String> seen = new HashSet<String>();
        List<String> work = new ArrayList<String>();
        work.add(name);
        while (!work.isEmpty()) {
            String n = work.remove(work.size() - 1);
            if (n == null || !seen.add(n)) {
                continue;
            }
            if (!"java/lang/Object".equals(n) && !known(n)) {
                if (unresolved.size() < 8 && !unresolved.contains(n)) {
                    unresolved.add(n);
                }
                return null;
            }
            out.add(n);
            String s = superOf(n);
            if (s != null) {
                work.add(s);
            }
            List<String> is = ifacesOf(n);
            if (is != null) {
                work.addAll(is);
            }
        }
        if (!out.contains("java/lang/Object")) {
            out.add("java/lang/Object");
        }
        return out;
    }
}
