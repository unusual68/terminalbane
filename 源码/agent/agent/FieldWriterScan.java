package com.terminalbane.agent;

import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 【20261222 · P0-1c】**核心字段写入者静态扫描**。
 *
 * <p>背景：对手把“每 tick 换事件总线 / 重建实体存储 / 塞 tick 表 / 注入渲染器表”写成第三方方法
 * 对框架核心字段的写入（例如 {@code MinecraftForge.EVENT_BUS}、{@code ClientLevel#f_171631_}），
 * 名字启发式猜不到（cwDefence 就是例子）。本类不猜名字：直接枚举 rootDotted 包下已加载第三方类的
 * **原始字节**，用核心 ASM（agent 只打包 org.objectweb.asm，没有 asm-tree）找出对其做
 * {@code PUTSTATIC}/{@code PUTFIELD} 的方法，输出 {@code 点号类名#方法名}。
 *
 * <p>跳过：隐藏类 / 隔离副本 / 盟友来源 / 框架与原版类（{@link CallFix#isFrameworkClass}）/
 * 读不到字节的类 / 构造器与静态初始化。结果去重且最多 {@code max} 条。
 */
public final class FieldWriterScan {

    private FieldWriterScan() {
    }

    /**
     * 找出对 fieldSpecsCsv 中任一字段做写入的已加载第三方方法。
     *
     * @param inst           JVM 仪器（用于枚举已加载类）
     * @param rootDotted     扫描根包（点号，如 {@code net.某外部实现.某实体模组}）
     * @param fieldSpecsCsv  字段规格，分号分隔：{@code ownerInternal#field;ownerInternal#field;...}
     * @param max            结果上限（{@code <=0} ⇒ 返回空）
     * @return 去重的 {@code 点号类名#方法名} 列表（保持发现顺序）
     */
    public static List<String> findWriters(Instrumentation inst, String rootDotted,
                                           String fieldSpecsCsv, int max) {
        List<String> out = new ArrayList<String>();
        if (inst == null || rootDotted == null || fieldSpecsCsv == null || max <= 0) {
            return out;
        }
        try {
            String root = rootDotted.trim();
            if (root.endsWith(".")) {
                root = root.substring(0, root.length() - 1);
            }
            if (root.isEmpty()) {
                return out;
            }
            final Set<String> specs = parseSpecs(fieldSpecsCsv);
            if (specs.isEmpty()) {
                return out;
            }
            Class<?>[] all = inst.getAllLoadedClasses();
            if (all == null) {
                return out;
            }
            Set<String> seen = new LinkedHashSet<String>();
            for (int i = 0; i < all.length && out.size() < max; i++) {
                Class<?> c = all[i];
                if (c == null || c.isArray() || c.isPrimitive()) {
                    continue;
                }
                String n;
                try {
                    n = c.getName();
                } catch (Throwable t) {
                    continue;
                }
                if (n == null || n.isEmpty()) {
                    continue;
                }
                if (!(n.equals(root) || n.startsWith(root + "."))) {
                    continue;
                }
                // 隐藏类 / 隔离副本 / 盟友来源：与 retrofitMethodCutCallers 同口径，全部跳过
                try {
                    if (LoadedIndex.isHiddenClass(c) || IsolationCopies.isCopy(c)
                            || AllyMods.isAllySource(c)) {
                        continue;
                    }
                } catch (Throwable ignored) {
                    /* 允许：判据失败保持扫描保守 */
                }
                // 框架/原版类不当作写入者（它们自己写自己的字段不是“对手行为”）
                if (CallFix.isFrameworkClass(n)) {
                    continue;
                }
                String internal = n.replace('.', '/');
                byte[] bytes = readClassBytes(c, internal);
                if (bytes == null || bytes.length == 0) {
                    continue;
                }
                scanOne(n, bytes, specs, seen, out, max);
            }
            return out;
        } catch (Throwable t) {
            AgentLog.count("silent:fieldscan");
            return out;
        }
    }

    /** 解析 {@code owner#field;owner#field}；格式不符的条目忽略。 */
    private static Set<String> parseSpecs(String csv) {
        Set<String> out = new HashSet<String>();
        String[] parts = csv.split(";");
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i] == null ? "" : parts[i].trim();
            if (p.isEmpty()) {
                continue;
            }
            int h = p.indexOf('#');
            if (h <= 0 || h >= p.length() - 1) {
                continue;
            }
            String owner = p.substring(0, h).trim();
            String field = p.substring(h + 1).trim();
            if (owner.isEmpty() || field.isEmpty()) {
                continue;
            }
            out.add(owner + "#" + field);
        }
        return out;
    }

    /** 取原始类字节：优先 {@code c.getResourceAsStream("/pkg/Cls.class")}，失败再试 loader；都没有 ⇒ null。 */
    private static byte[] readClassBytes(Class<?> c, String internal) {
        InputStream in = null;
        try {
            in = c.getResourceAsStream("/" + internal + ".class");
            if (in != null) {
                return readAll(in);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:fieldscan");
        } finally {
            closeQuietly(in);
        }
        try {
            ClassLoader cl = c.getClassLoader();
            if (cl != null) {
                in = cl.getResourceAsStream(internal + ".class");
                if (in != null) {
                    return readAll(in);
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:fieldscan");
        } finally {
            closeQuietly(in);
        }
        return null;
    }

    private static byte[] readAll(InputStream in) {
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > (8 << 20)) {
                    return null;   // 防御：异常大的资源不当类字节解析
                }
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        try {
            in.close();
        } catch (Throwable ignored) {
            /* 允许：关流失败不影响扫描 */
        }
    }

    /** 用核心 ASM 扫一个类：命中 putstatic/putfield 的字段规格即记账 {@code 类#方法}。 */
    private static void scanOne(final String dotted, byte[] bytes, final Set<String> specs,
                                final Set<String> seen, final List<String> out, final int max) {
        try {
            new org.objectweb.asm.ClassReader(bytes).accept(
                    new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        @Override
                        public org.objectweb.asm.MethodVisitor visitMethod(int access, final String mName,
                                                                           String mDesc, String sig, String[] ex) {
                            if (mName == null || "<init>".equals(mName) || "<clinit>".equals(mName)) {
                                return null;   // 构造器/静态初始化不算“重建动作”
                            }
                            return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                @Override
                                public void visitFieldInsn(int op, String owner, String fName, String fDesc) {
                                    if (op != org.objectweb.asm.Opcodes.PUTSTATIC
                                            && op != org.objectweb.asm.Opcodes.PUTFIELD) {
                                        return;
                                    }
                                    if (owner == null || fName == null) {
                                        return;
                                    }
                                    if (!specs.contains(owner + "#" + fName)) {
                                        return;
                                    }
                                    if (out.size() >= max) {
                                        return;
                                    }
                                    String key = dotted + "#" + mName;
                                    if (seen.add(key)) {
                                        out.add(key);
                                    }
                                }
                            };
                        }
                    }, org.objectweb.asm.ClassReader.SKIP_DEBUG | org.objectweb.asm.ClassReader.SKIP_FRAMES);
        } catch (Throwable t) {
            AgentLog.count("silent:fieldscan");
        }
    }
}
