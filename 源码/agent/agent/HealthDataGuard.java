package com.terminalbane.agent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 【P1-9】生命数据提供器守卫：按行为/结构契约识别（不点名对方类）。
 *
 * <p>已验证的生命数据提供器不是可用“默认值”中和的动作钩子：新实体从它们读取血量/存活状态，
 * 把它们封成 0/false 会破坏所有新实体。这里只保护**契约命中**的类，不给整个 mod 或同名的普通类免干预。
 * 三条契约（均只依赖字节码结构）：
 * <ol>
 *   <li>生命数据管理器：持有非框架静态字段 + static 实体→float getter + static 实体→void setter + 调 Map.getOrDefault/put；</li>
 *   <li>访问检查器：static byte[] + static ThreadLocal 字段 + static ()Z + static (Runnable)V + 引用 SecureRandom/Arrays；</li>
 *   <li>受保护表：继承 java/util/*Map 且多个覆写方法调用同一非框架类的 static ()Z。</li>
 * </ol>
 * 处决仍在实体语义/存储层完成，不篡改全体实体共享的生命数据契约。
 */
final class HealthDataGuard {

    private static final Set<String> KNOWN = ConcurrentHashMap.newKeySet();

    private static final String[] SKIP_PREFIXES = {
            "com/terminalbane/",
            "java/", "javax/", "jdk/", "sun/", "com/sun/",
            "net/minecraft/", "net/minecraftforge/", "cpw/", "com/mojang/",
            "org/spongepowered/", "org/objectweb/", "org/apache/",
            "org/lwjgl/", "it/unimi/", "com/google/", "org/slf4j/"
    };

    private HealthDataGuard() { }

    /** 归一化：隐藏类副本 `Foo/0x…` 必须与 `Foo` 视为同一类（本环境真实存在该形态）。 */
    private static String canonical(String name) {
        if (name == null) {
            return "";
        }
        String n = name.trim().replace('.', '/');
        int hidden = n.indexOf("/0x");
        return hidden > 0 ? n.substring(0, hidden) : n;
    }

    private static boolean skipped(String slashName) {
        for (int i = 0; i < SKIP_PREFIXES.length; i++) {
            if (slashName.startsWith(SKIP_PREFIXES[i])) {
                return true;
            }
        }
        return false;
    }

    /** 仅按已登记契约结果查询（不含字节时）。 */
    static boolean isDataProvider(String name) {
        String n = canonical(name);
        return !n.isEmpty() && KNOWN.contains(n);
    }

    /** 【P1-9】按字节码契约识别并登记（调用点可同时给出类字节）。 */
    static boolean isDataProvider(String name, byte[] data) {
        String n = canonical(name);
        if (n.isEmpty()) {
            return false;
        }
        if (KNOWN.contains(n)) {
            return true;
        }
        if (data == null || data.length < 16 || skipped(n)) {
            return false;
        }
        boolean hit;
        try {
            hit = matchesContract(data);
        } catch (Throwable t) {
            AgentLog.count("silent:HealthDataGuard.scan");
            return false;
        }
        if (hit && KNOWN.add(n)) {
            AgentLog.detail("healthGuard", "按行为契约识别为生命数据提供器：" + n);
            AgentLog.infoOnce("healthGuard." + n,
                    "[守卫] 契约识别命中生命数据提供器：" + n + "（不改字节）");
        }
        return hit;
    }

    private static boolean matchesContract(byte[] data) {
        if (!containsAny(data,
                "getOrDefault", "ThreadLocal", "WeakHashMap", "SecureRandom",
                "EntityDataAccessor", "Runnable")) {
            return false;
        }
        Meta m = new Meta();
        ClassReader cr = new ClassReader(data);
        cr.accept(new Collector(m), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return isProvider(m) || isAccessChecker(m) || isProtectedMap(m);
    }

    private static boolean isProvider(Meta m) {
        boolean hasStaticField = false;
        for (String d : m.staticFields) {
            if (!d.startsWith("L") || !d.endsWith(";")) {
                continue;
            }
            String owner = d.substring(1, d.length() - 1);
            if ("java/util/Map".equals(owner) || "java/util/HashMap".equals(owner)
                    || "java/util/WeakHashMap".equals(owner)) {
                hasStaticField = true;
                break;
            }
            if (!skipped(owner)) {
                hasStaticField = true;
                break;
            }
        }
        if (!hasStaticField) {
            return false;
        }
        Set<String> getterOwners = new HashSet<String>();
        Set<String> setterOwners = new HashSet<String>();
        for (String d : m.staticMethodDescs) {
            int p = d.indexOf('(');
            int q = d.indexOf(")F");
            if (p >= 0 && q == d.length() - 2 && d.startsWith("(L", p)) {
                int semi = d.indexOf(';', p + 2);
                if (semi > p + 2) {
                    String owner = d.substring(p + 2, semi);
                    if (!skipped(owner)) {
                        getterOwners.add(owner);
                    }
                }
            }
            if (d.startsWith("(L") && d.endsWith(";F)V")) {
                int semi = d.indexOf(';');
                if (semi > 2) {
                    String owner = d.substring(2, semi);
                    if (!skipped(owner)) {
                        setterOwners.add(owner);
                    }
                }
            } else if (d.startsWith("(L") && d.endsWith(";Ljava/lang/Float;)V")) {
                int semi = d.indexOf(';');
                if (semi > 2) {
                    String owner = d.substring(2, semi);
                    if (!skipped(owner)) {
                        setterOwners.add(owner);
                    }
                }
            }
        }
        boolean sharedEntityOwner = false;
        for (String owner : getterOwners) {
            if (setterOwners.contains(owner) && looksLikeEntityOwner(owner)) {
                sharedEntityOwner = true;
                break;
            }
        }
        boolean mapCall = m.calledNames.contains("getOrDefault")
                || m.calledNames.contains("put")
                || m.calledNames.contains("putIfAbsent");
        return sharedEntityOwner && mapCall;
    }

    /** 修 12-18：getter/setter 必须是同一个“实体类”参数（拒绝渲染器这类带 float 辅助方法的类）。 */
    private static boolean looksLikeEntityOwner(String owner) {
        if (owner == null || owner.indexOf('$') >= 0) {
            return false;
        }
        int slash = owner.lastIndexOf('/');
        String simple = (slash >= 0 ? owner.substring(slash + 1) : owner).toLowerCase(Locale.ROOT);
        return simple.contains("entity") || simple.contains("mob") || simple.contains("boss")
                || simple.contains("player") || simple.contains("creature")
                || simple.contains("living") || simple.contains("monster")
                || simple.contains("animal") || simple.contains("npc");
    }

    private static boolean isAccessChecker(Meta m) {
        if (!m.staticFields.contains("[B") || !m.staticFields.contains("Ljava/lang/ThreadLocal;")) {
            return false;
        }
        if (!m.staticMethodDescs.contains("()Z")
                || !m.staticMethodDescs.contains("(Ljava/lang/Runnable;)V")) {
            return false;
        }
        return m.calledOwners.contains("java/security/SecureRandom")
                || m.calledOwners.contains("java/util/Arrays")
                || m.calledNames.contains("compare")
                || m.calledNames.contains("compareUnsigned");
    }

    private static boolean isProtectedMap(Meta m) {
        if (m.superName == null || !m.superName.startsWith("java/util/")
                || !m.superName.endsWith("Map")) {
            return false;
        }
        if (!m.methodNames.contains("put") && !m.methodNames.contains("remove")
                && !m.methodNames.contains("putAll") && !m.methodNames.contains("clear")) {
            return false;
        }
        for (Map.Entry<String, Integer> e : m.boolOwnerMethods.entrySet()) {
            if (!skipped(e.getKey()) && e.getValue() >= 2) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(byte[] data, String... needles) {
        for (int i = 0; i < needles.length; i++) {
            if (containsAscii(data, needles[i])) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAscii(byte[] data, String s) {
        int n = s.length();
        if (n == 0 || data == null || data.length < n) {
            return false;
        }
        byte[] p = new byte[n];
        for (int i = 0; i < n; i++) {
            p[i] = (byte) s.charAt(i);
        }
        int limit = data.length - n;
        outer:
        for (int i = 0; i <= limit; i++) {
            if (data[i] != p[0]) {
                continue;
            }
            for (int j = 1; j < n; j++) {
                if (data[i + j] != p[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static final class Meta {
        String name;
        String superName;
        final Set<String> staticFields = new HashSet<String>();
        final Set<String> staticMethodDescs = new HashSet<String>();
        final Set<String> calledNames = new HashSet<String>();
        final Set<String> calledOwners = new HashSet<String>();
        final Set<String> methodNames = new HashSet<String>();
        final Map<String, Integer> boolOwnerMethods = new HashMap<String, Integer>();
    }

    private static final class Collector extends ClassVisitor {
        private final Meta m;

        Collector(Meta m) {
            super(Opcodes.ASM9);
            this.m = m;
        }

        @Override
        public void visit(int version, int access, String name, String signature,
                          String superName, String[] interfaces) {
            m.name = name;
            m.superName = superName;
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor,
                                       String signature, Object value) {
            if ((access & Opcodes.ACC_STATIC) != 0) {
                m.staticFields.add(descriptor);
            }
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            m.methodNames.add(name);
            if ((access & Opcodes.ACC_STATIC) != 0) {
                m.staticMethodDescs.add(descriptor);
            }
            final Set<String> localBoolOwners = new HashSet<String>();
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public void visitMethodInsn(int opcode, String owner, String name2,
                                            String desc, boolean isInterface) {
                    m.calledNames.add(name2);
                    m.calledOwners.add(owner);
                    if (opcode == Opcodes.INVOKESTATIC && desc.endsWith(")Z")) {
                        localBoolOwners.add(owner);
                    }
                }

                @Override
                public void visitFieldInsn(int opcode, String owner, String name2, String desc) {
                    m.calledOwners.add(owner);
                }

                @Override
                public void visitTypeInsn(int opcode, String type) {
                    m.calledOwners.add(type);
                }

                @Override
                public void visitEnd() {
                    for (String owner : localBoolOwners) {
                        Integer old = m.boolOwnerMethods.get(owner);
                        m.boolOwnerMethods.put(owner, old == null ? 1 : old + 1);
                    }
                }
            };
        }
    }
}
