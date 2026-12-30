package com.terminalbane.agent;

import java.io.File;
import java.net.URL;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 【修742】agent 自预热：在**注册 transformer 之前**把本 agent 的所有类先加载一遍。
 *
 * <h2>为什么必须做（2026-11-18 22:02 实机）</h2>
 * 加载卡死 6 分钟+，线程转储（tb-stall-threads.txt）里的死锁链是：
 * <pre>
 *   ItemInit.&lt;clinit&gt; → defineClass → 我方 transformer → BytecodeEditor.SealTrace.appendMapInline
 *      → new Comparator（**匿名类首次加载**）→ defineClass → examplemod ClassFixer.transform
 *      → ClassLoader.loadClass → BLOCKED（等另一个线程正在定义的类）
 * </pre>
 * 也就是说：**transform 回调里首次加载一个类**（哪怕只是自己的匿名内部类），
 * 会把"类定义"变成可重入的跨线程等待，而对手的 transformer 也在 transform 里加载类 ⇒ 死锁。
 *
 * <p>治本：开局把本 agent jar 里**所有类**都 {@code Class.forName(name, false, loader)} 预加载
 * （不初始化，只 defineClass）。此后 transform 回调里不会再发生"我方类首次加载"。
 *
 * <p>边界：只加载本 agent 自己的类；单个类失败只计数、不影响其余；必须在 addTransformer 之前调用。
 */
public final class AgentWarmup {

    /** 预加载失败的类名（诊断用，最多记 20 个）。 */
    private static final List<String> FAILED = new ArrayList<String>();

    private AgentWarmup() {
    }

    /** 预加载本 agent 的全部类；返回成功加载数。 */
    public static int warmAllClasses() {
        int ok = 0;
        try {
            CodeSource cs = AgentWarmup.class.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return 0;
            }
            URL url = cs.getLocation();
            File f = new File(url.toURI());
            ClassLoader cl = AgentWarmup.class.getClassLoader();
            if (f.isDirectory()) {
                List<String> names = new ArrayList<String>();
                collectDir(f, f, names);
                for (String n : names) {
                    if (load(n, cl)) {
                        ok++;
                    }
                }
            } else if (f.isFile()) {
                JarFile jf = new JarFile(f);
                try {
                    java.util.Enumeration<JarEntry> en = jf.entries();
                    while (en.hasMoreElements()) {
                        JarEntry e = en.nextElement();
                        String n = e.getName();
                        if (n.endsWith(".class") && !n.endsWith("module-info.class")) {
                            String cn = n.substring(0, n.length() - 6).replace('/', '.');
                            if (load(cn, cl)) {
                                ok++;
                            }
                        }
                    }
                } finally {
                    jf.close();
                }
            }
        } catch (Throwable t) {
            AgentLog.count("silent:AgentWarmup");
        }
        return ok;
    }

    private static boolean load(String binaryName, ClassLoader cl) {
        try {
            Class.forName(binaryName, false, cl);
            return true;
        } catch (Throwable t) {
            if (FAILED.size() < 20) {
                FAILED.add(binaryName + "(" + t.getClass().getSimpleName() + ")");
            }
            return false;
        }
    }

    private static void collectDir(File root, File dir, List<String> out) {
        File[] fs = dir.listFiles();
        if (fs == null) {
            return;
        }
        for (File c : fs) {
            if (c.isDirectory()) {
                collectDir(root, c, out);
            } else if (c.getName().endsWith(".class") && !c.getName().endsWith("module-info.class")) {
                String rel = root.toURI().relativize(c.toURI()).getPath();
                out.add(rel.substring(0, rel.length() - 6).replace('/', '.'));
            }
        }
    }

    /** 【修742】预热总入口：全班预加载 + transform 路径惰性类预热，并写一行自证日志。
     *  <p>调用点必须在 {@code addTransformer} 之前（见 TBAgent.premain 与 tools/transform-lazy-class-audit.py）。 */
    public static void warmAllAndTrace() {
        int warmed = warmAllClasses();
        BytecodeEditor.warmupTrace();
        AgentLog.info("[修742 预热] 本 agent 类预加载 " + warmed + " 个"
                + (failedLine().isEmpty() ? "" : "（" + failedLine() + "）")
                + "；transform 路径惰性类已提前加载");
    }

    /** 预热失败名单（自证行用；空 = 全成功）。 */
    public static String failedLine() {
        return FAILED.isEmpty() ? "" : "失败" + FAILED.size() + "个:" + FAILED;
    }
}
