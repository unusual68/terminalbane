package com.terminalbane.agent;

import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 【20261224 · 反射缓存盾】第三方“清 JDK 反射缓存”方法的精确行为盾。
 *
 * <p><b>要治的病</b>：对手通过反射（或 Unsafe/MethodHandles）把 JDK {@code java.lang.Class} 的
 * 私有缓存字段（{@code reflectionData} / {@code declaredFields} / {@code declaredMethods} /
 * {@code publicFields} ...）置空，迫使 {@code getDeclaredFields()/getDeclaredMethods()} 重新从 VM
 * 取值 —— 用来破解“反射结果被我们藏起来/清掉”的防线（逆向实证：{@code ReflectUnarmor.unhideReflection}）。
 * 我们自己的反射读链会因此被冲掉。
 *
 * <p><b>做法（纯行为判据、不写任何 mod/类名）</b>：在类加载/重转换时只检查**第三方来源**的类
 * （{@code BaneTransformer.foreignSource} 为真、且不是框架/我方），对每个非构造器方法看它是否：
 * <ul>
 *   <li>直接读写 {@code java/lang/Class} 的缓存字段（owner=java/lang/Class 且字段名命中缓存名）；或</li>
 *   <li>常量池里出现缓存字段名字符串（LDC）并调用 {@code Class.getDeclaredField/getField} 按名取字段；或</li>
 *   <li>常量池里出现强特征名（如 {@code reflectionData}）并伴随反射/Unsafe/MethodHandles 写入动作
 *       （Field.set*、Unsafe.put*、Lookup.find*VarHandle、VarHandle.set/compareAndSet 等）。</li>
 * </ul>
 * 命中 ⇒ **只把这些方法**加入 {@code cfg.sealTargets}（“类#方法”，沿用现有方法级封印管线），
 * 不封整类、不碰构造器/{@code <clinit>}、不碰普通反射（只调 {@code getDeclaredFields()} 而无这些
 * JDK 私有缓存字段名的方法不会命中）。
 *
 * <p><b>边界</b>：只在 {@code counterLevel>=2}、{@code reflectCacheShield=true}、非 safeMode、
 * 非观测档时动作；不按对练靶名单裁剪（{@code drillTargets} 不含的第三方类同样要防反射缓存被清）。
 * 关法：{@code reflectCacheShield=false}。
 */
final class ReflectCacheShield {

    /** java.lang.Class 的反射缓存私有字段名（JDK 8~21 常见）。 */
    private static final Set<String> CACHE_FIELDS = new HashSet<String>(Arrays.asList(
            "reflectionData", "declaredFields", "declaredMethods", "declaredConstructors",
            "declaredPublicFields", "declaredPublicMethods",
            "publicFields", "publicMethods", "publicConstructors",
            "genericInfo", "enumConstants", "enumConstantDirectory", "annotationData", "classValueMap"));

    /** 强特征名：几乎只会出现在“清/读 JDK 反射缓存”的代码里。 */
    private static final Set<String> STRONG_FIELDS = new HashSet<String>(Arrays.asList(
            "reflectionData", "genericInfo", "enumConstantDirectory", "annotationData", "classValueMap"));

    private static final String CLASS = "java/lang/Class";
    private static final String FIELD = "java/lang/reflect/Field";
    private static final String UNSAFE = "sun/misc/Unsafe";
    private static final String UNSAFE_JDK = "jdk/internal/misc/Unsafe";
    private static final String LOOKUP = "java/lang/invoke/MethodHandles$Lookup";
    private static final String VARHANDLE = "java/lang/invoke/VarHandle";

    public static final AtomicLong CLASSES = new AtomicLong();
    public static final AtomicLong METHODS = new AtomicLong();
    public static final AtomicLong HITS = new AtomicLong();
    public static final AtomicLong ERRORS = new AtomicLong();
    private static final AtomicLong LOG_COUNT = new AtomicLong();
    private static final int DETAIL_LOGS = 12;
    private static volatile String lastNote = "-";

    private ReflectCacheShield() {
    }

    /**
     * 类加载/重转换入口：命中即把方法加入 {@code cfg.sealTargets}。
     * 必须在 {@link BanePipeline} 的 hit / sealWanted 判定之前调用（与 CftShield / HostileMethodShield 同位置）。
     */
    static void protect(final AgentConfig cfg, final ProtectionDomain pd,
                        final String className, final byte[] bytes) {
        if (cfg == null || !cfg.enabled || cfg.safeMode || !cfg.reflectCacheShield
                || bytes == null || bytes.length < 32) {
            return;
        }
        try {
            if (!CounterLevel.atLeast(CounterLevel.HARD) || TierAlign.isObserve(cfg)) {
                return;
            }
            String cn = className;
            if (cn == null) {
                try {
                    cn = new ClassReader(bytes).getClassName();
                } catch (Throwable ignored) {
                    return;
                }
            }
            if (cn == null || cn.length() < 3) {
                return;
            }
            if (OursNamespace.isOursSource(cn, pd)) {
                return;
            }
            // 我方命名空间（非冒名）跳过；框架/JDK 跳过；库/我方永远不碰。
            if (cn.startsWith("com/terminalbane/") && !OursNamespace.isForeignImpostor(cn)) {
                return;
            }
            if (CallFix.isFrameworkClass(cn)) {
                // 名字像框架：只有来源确在 mods/可写目录（包名伪装）才按第三方处理。
                if (!ClassOrigin.fromMods(pd) && !ClassOrigin.fromWritable(pd)) {
                    return;
                }
            } else if (!BaneTransformer.foreignSource(pd, cn)) {
                return;
            }
            // 廉价预筛：字节里必须出现任一缓存字段名（含字段名 UTF8/字符串常量）。
            boolean maybe = false;
            for (String f : CACHE_FIELDS) {
                if (FastScan.containsAscii(bytes, f)) {
                    maybe = true;
                    break;
                }
            }
            if (!maybe) {
                return;
            }
            final Map<String, String> hitMethods = new LinkedHashMap<String, String>();
            final Map<String, String> hitReasons = new LinkedHashMap<String, String>();
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                 String signature, String[] exceptions) {
                    if (name == null || desc == null || name.startsWith("<")
                            || (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                        return null;
                    }
                    return new MethodVisitor(Opcodes.ASM9) {
                        private final Set<String> strongTokens = new LinkedHashSet<String>();
                        private final Set<String> cacheTokens = new LinkedHashSet<String>();
                        private boolean token;
                        private boolean directCacheField;
                        private boolean fieldLookup;
                        private boolean fieldMutation;
                        private boolean unsafeFieldOp;
                        private boolean handleFieldOp;
                        private String why = "";

                        @Override
                        public void visitLdcInsn(Object value) {
                            if (value instanceof String && CACHE_FIELDS.contains(value)) {
                                token = true;
                                cacheTokens.add((String) value);
                                if (STRONG_FIELDS.contains(value)) {
                                    strongTokens.add((String) value);
                                }
                            }
                        }

                        @Override
                        public void visitFieldInsn(int opcode, String owner, String fname, String fdesc) {
                            if (CLASS.equals(owner) && CACHE_FIELDS.contains(fname)) {
                                directCacheField = true;
                                if (why.length() == 0) {
                                    why = "直接访问 Class." + fname;
                                }
                            }
                        }

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String mname,
                                                    String mdesc, boolean isInterface) {
                            if (CLASS.equals(owner)
                                    && ("getDeclaredField".equals(mname) || "getField".equals(mname))) {
                                fieldLookup = true;
                            } else if (FIELD.equals(owner)
                                    && (mname.startsWith("set") || "trySetAccessible".equals(mname))) {
                                fieldMutation = true;
                            } else if ((UNSAFE.equals(owner) || UNSAFE_JDK.equals(owner))
                                    && (mname.startsWith("put")
                                    || "objectFieldOffset".equals(mname)
                                    || "staticFieldOffset".equals(mname))) {
                                unsafeFieldOp = true;
                            } else if (LOOKUP.equals(owner)
                                    && (mname.startsWith("findVarHandle")
                                    || mname.startsWith("findStaticVarHandle")
                                    || mname.startsWith("findGetter")
                                    || mname.startsWith("findSetter")
                                    || mname.startsWith("findStaticGetter")
                                    || mname.startsWith("findStaticSetter")
                                    || mname.startsWith("unreflectVarHandle"))) {
                                handleFieldOp = true;
                            } else if (VARHANDLE.equals(owner)
                                    && (mname.startsWith("set") || "compareAndSet".equals(mname)
                                    || "getAndSet".equals(mname) || "compareAndExchange".equals(mname))) {
                                fieldMutation = true;
                            }
                        }

                        @Override
                        public void visitEnd() {
                            boolean hit = false;
                            if (directCacheField) {
                                hit = true;
                            } else if (token && fieldLookup) {
                                hit = true;
                                if (why.length() == 0) {
                                    why = "按名反射取 Class 缓存字段";
                                }
                            } else if (token && !strongTokens.isEmpty()
                                    && (fieldMutation || unsafeFieldOp || handleFieldOp)) {
                                hit = true;
                                if (why.length() == 0) {
                                    why = "强特征缓存字段名 + 反射/Unsafe/句柄写入";
                                }
                            }
                            // 【20261224 · Lead 复核补充】有的实现不直接引用 java/lang/Class 字段/Field/Unsafe，
                            //   而是 LDC 一串缓存字段名（"reflectionData" + declaredFields/declaredMethods…）
                            //   再交给自己的反射 helper 去清。方法级判据：出现 reflectionData 且同时出现 ≥2 个
                            //   缓存字段名（或 ≥3 个且含 declaredFields/declaredMethods）⇒ 命中。
                            if (!hit) {
                                boolean strongReflection = cacheTokens.contains("reflectionData");
                                boolean declaredArray = cacheTokens.contains("declaredFields")
                                        || cacheTokens.contains("declaredMethods")
                                        || cacheTokens.contains("publicFields");
                                if ((strongReflection && cacheTokens.size() >= 2)
                                        || (cacheTokens.size() >= 3 && declaredArray)) {
                                    hit = true;
                                    why = "LDC 多个 Class 反射缓存字段名（含 reflectionData/declared*）";
                                }
                            }
                            if (hit) {
                                hitMethods.put(name + "#" + desc, name);
                                if (why.length() == 0) {
                                    why = "命中反射缓存清理形状";
                                }
                                if (!hitReasons.containsKey(name)) {
                                    hitReasons.put(name, why);
                                }
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

            if (hitMethods.isEmpty()) {
                return;
            }
            String lower = cn.replace('/', '.').toLowerCase(Locale.ROOT);
            int added = 0;
            for (String methodName : new LinkedHashSet<String>(hitMethods.values())) {
                String entry = lower + "#" + methodName;
                if (cfg.sealTargets.contains(entry)) {
                    continue;
                }
                SealProvenance.noteAuto(entry, "反射缓存盾");
                cfg.sealTargets.add(entry);
                HITS.incrementAndGet();
                added++;
                long order = LOG_COUNT.incrementAndGet();
                if (order <= DETAIL_LOGS) {
                    AgentLog.warn("[20261224 反射缓存盾] " + cn.replace('/', '.') + "#" + methodName
                            + " ⇒ 命中 JDK 反射缓存清理行为（" + hitReasons.get(methodName)
                            + "），仅精确封该方法体");
                } else if (order == DETAIL_LOGS + 1L) {
                    AgentLog.info("[20261224 反射缓存盾] 后续明细折叠（计数见自检行 reflectCacheShield=…）");
                }
            }
            if (added > 0) {
                CLASSES.incrementAndGet();
                METHODS.addAndGet(added);
                lastNote = cn.replace('/', '.') + "（+" + added + " 方法）";
            }
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            AgentLog.count("silent:ReflectCacheShield");
        }
    }

    /** 自检行片段。 */
    static String summaryLine() {
        return "reflectCacheShield=类" + CLASSES.get() + "/方法" + METHODS.get()
                + "/新封" + HITS.get() + "/错误" + ERRORS.get() + "（最近：" + lastNote + "）";
    }
}
