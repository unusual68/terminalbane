package com.terminalbane.agent;

import org.objectweb.asm.ClassReader;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 【2026-12-19 · 通用做法 ClassStruct】离线类层次解析器：
 * 只通过 {@code getResourceAsStream(name + ".class")} 读字节并用 ASM 解析
 * {@code superName} / {@code interfaces}，**绝不 Class.forName**（不触发类加载、不碰死锁铁律）。
 *
 * <p>与既有 {@code LwjglFrameFixer} 内嵌的离线层次表同思路，这里抽成 agent 级公共工具，
 * 供 {@link StableClassWriter} 在 {@code COMPUTE_FRAMES} 时计算公共父类。</p>
 */
public final class ClassHierarchy {

    private static final Map<String, String> SUPERS = Collections.synchronizedMap(new HashMap<String, String>());
    private static final Map<String, List<String>> IFACES = Collections.synchronizedMap(new HashMap<String, List<String>>());
    private static final Set<String> MISSING = Collections.synchronizedSet(new HashSet<String>());

    private ClassHierarchy() {
    }

    /** 读类字节；三种来源按序兜底，只读资源不加载类。 */
    private static byte[] bytes(String internalName, ClassLoader loader) {
        try {
            InputStream in = null;
            if (loader != null) {
                in = loader.getResourceAsStream(internalName + ".class");
            }
            if (in == null) {
                ClassLoader tcl = Thread.currentThread().getContextClassLoader();
                if (tcl != null && tcl != loader) {
                    in = tcl.getResourceAsStream(internalName + ".class");
                }
            }
            if (in == null) {
                in = ClassLoader.getSystemResourceAsStream(internalName + ".class");
            }
            if (in == null) {
                ClassLoader self = ClassHierarchy.class.getClassLoader();
                if (self != null && self != loader) {
                    in = self.getResourceAsStream(internalName + ".class");
                }
            }
            if (in == null) {
                return null;
            }
            try {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static void ensure(String internalName, ClassLoader loader) {
        if (internalName == null || internalName.isEmpty()) {
            return;
        }
        if (SUPERS.containsKey(internalName) || MISSING.contains(internalName)) {
            return;
        }
        byte[] b = bytes(internalName, loader);
        if (b == null || b.length < 16) {
            MISSING.add(internalName);
            return;
        }
        try {
            ClassReader cr = new ClassReader(b);
            SUPERS.put(internalName, cr.getSuperName());
            String[] itf = cr.getInterfaces();
            if (itf != null && itf.length > 0) {
                IFACES.put(internalName, java.util.Arrays.asList(itf));
            }
        } catch (Throwable t) {
            MISSING.add(internalName);
        }
    }

    /** 单一父类名（解析失败返回 null）。 */
    public static String superName(String internalName, ClassLoader loader) {
        ensure(internalName, loader);
        return SUPERS.get(internalName);
    }

    /** 类 + 全部父类/接口（含自身），解析不全返回 null。 */
    private static Set<String> ancestors(String internalName, ClassLoader loader) {
        Set<String> out = new HashSet<String>();
        List<String> stack = new ArrayList<String>();
        stack.add(internalName);
        while (!stack.isEmpty()) {
            String n = stack.remove(stack.size() - 1);
            if (n == null || !out.add(n) || "java/lang/Object".equals(n)) {
                continue;
            }
            ensure(n, loader);
            if (MISSING.contains(n)) {
                return null;
            }
            String s = SUPERS.get(n);
            if (s != null) {
                stack.add(s);
            }
            List<String> is = IFACES.get(n);
            if (is != null) {
                stack.addAll(is);
            }
        }
        return out;
    }

    /** 按 ASM getCommonSuperClass 语义求公共类型；任何一步取不到字节 ⇒ null（调用方退 Object）。 */
    public static String commonSuper(String t1, String t2, ClassLoader loader) {
        if (t1 == null || t2 == null) {
            return "java/lang/Object";
        }
        if (t1.equals(t2)) {
            return t1;
        }
        if ("java/lang/Object".equals(t1) || "java/lang/Object".equals(t2)) {
            return "java/lang/Object";
        }
        Set<String> a1 = ancestors(t1, loader);
        Set<String> a2 = ancestors(t2, loader);
        if (a1 == null || a2 == null) {
            return null;
        }
        if (a1.contains(t2)) {
            return t2;
        }
        if (a2.contains(t1)) {
            return t1;
        }
        // 两个普通类：沿 t1 的父类链找第一个也是 t2 祖先的类
        String cur = t1;
        Set<String> seen = new HashSet<String>();
        while (cur != null && !"java/lang/Object".equals(cur) && seen.add(cur)) {
            ensure(cur, loader);
            if (MISSING.contains(cur)) {
                return null;
            }
            cur = SUPERS.get(cur);
            if (cur != null && a2.contains(cur)) {
                return cur;
            }
        }
        return "java/lang/Object";
    }
}
