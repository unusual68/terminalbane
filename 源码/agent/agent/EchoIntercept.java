package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 【20261224 · 回响重构对等】剩余 Java 层拦截：
 * <ul>
 *   <li><b>echoClinitCatch</b>：第三方 mod 类 {@code <clinit>} 整体包 {@code catch(Throwable)}（吞掉、正常返回；学习 某外部实现
 *       通用异常兜底）。静态初始化崩不再把类加载炸掉。</li>
 *   <li><b>echoFmlSink</b>：FML/Forge 关键 void 入口包 {@code catch(Throwable)}（不引用我方任何类）：
 *       {@code ModContainer.lambda$buildTransitionHandler$*}、{@code ModLoader.lambda$postEvent*}、
 *       {@code javafmlmod/FMLModContainer.acceptEvent}、{@code registries/GameData$BlockCallbacks.onBake}。
 *       这些是框架/DO_NOT_TOUCH 类，仍要在 BanePipeline 返回 null 时由出口应用；开关变化时心跳热重转换。</li>
 *   <li><b>echoModelFallback</b>：{@code EntityModelSet.bakeLayer/m_171103_} 包
 *       {@code catch(IllegalArgumentException)}、{@code ModelPart.getChild/m_171324_} 包
 *       {@code catch(NoSuchElementException)}，catch 体调用 mod 侧
 *       {@code com/terminalbane/core/ModelFallbackSupport.noteEmpty()V} +
 *       {@code emptyModelWithParts()Lnet/minecraft/client/model/geom/ModelPart;} 并 ARETURN。
 *       开关变化时心跳热重转换。</li>
 *   <li><b>echoFieldProtect</b>：第三方 mod 类里对
 *       {@code net/minecraftforge/common/MinecraftForge#EVENT_BUS}（desc {@code Lnet/minecraftforge/eventbus/api/IEventBus;}）
 *       与 {@code net/minecraft/world/entity/Entity#removalReason}（desc {@code Lnet/minecraft/world/entity/Entity$RemovalReason;}）
 *       的 PUTFIELD/PUTSTATIC 剥除（栈平衡 POP/POP2）。</li>
 *   <li><b>echoLoopGuard</b>：见 {@link EchoLoopGuard}（60s 栈采样，同栈 3 次 RUNNABLE 只 WARN）。</li>
 * </ul>
 *
 * <p><b>实现约束</b>：agent 内置 ASM 是 core-only（无 asm-tree）——用 ClassReader + ClassVisitor 逐方法 visitor
 * 实现与 ClassNode 等价的全方法遍历；写回用 {@link StableClassWriter}(COMPUTE_FRAMES|COMPUTE_MAXS, loader)。
 * 幂等：clinit/fml/model 注入的处理器带标记字符串（tbEchoClinitCatch / tbEchoFmlSink / ModelFallbackSupport），
 * 已有标记即跳过；字段剥除是“删指令”，二次处理自然无命中。fail-open：任何异常返回 null/原字节。
 * 开关：{@code AgentConfig.echoClinitCatch/echoFmlSink/echoModelFallback/echoFieldProtect/echoLoopGuard}
 * （默认全 true，某外部实现 对齐；mod 侧 runtimeOnly 可热写）。框架/MC 目标不受 BanePipeline 裁决限制。
 */
final class EchoIntercept {

    private EchoIntercept() {
    }

    static final String MODEL_HELPER = "com/terminalbane/core/ModelFallbackSupport";
    private static final String MODEL_PART_DESC = "Lnet/minecraft/client/model/geom/ModelPart;";
    private static final String MARK_CLINIT = "tbEchoClinitCatch";
    private static final String MARK_FML = "tbEchoFmlSink";

    static final String[] FML_TARGETS = {
            "net/minecraftforge/fml/ModContainer",
            "net/minecraftforge/fml/ModLoader",
            "net/minecraftforge/fml/javafmlmod/FMLModContainer",
            "net/minecraftforge/registries/GameData$BlockCallbacks"
    };
    static final String[] MODEL_TARGETS = {
            "net/minecraft/client/model/geom/EntityModelSet",
            "net/minecraft/client/model/geom/ModelPart"
    };

    private static final String[] PLATFORM_PREFIXES = {
            "mio/", "moe/yushi/", "com/mio/", "com/tungsten/", "com/github/caciocavallosilano/",
            "org/openjdk/", "net/minecraftforge/", "cpw/mods/", "oshi/", "com/electronwill/",
            "org/spongepowered/", "com/mojang/", "com/google/", "org/apache/", "org/lwjgl/",
            "io/netty/", "it/unimi/", "org/slf4j/", "kotlin/", "javassist/"
    };

    static final AtomicLong CLINIT_CLASSES = new AtomicLong();
    static final AtomicLong CLINIT_METHODS = new AtomicLong();
    static final AtomicLong FML_CLASSES = new AtomicLong();
    static final AtomicLong FML_METHODS = new AtomicLong();
    static final AtomicLong MODEL_CLASSES = new AtomicLong();
    static final AtomicLong MODEL_METHODS = new AtomicLong();
    static final AtomicLong FIELD_CLASSES = new AtomicLong();
    static final AtomicLong FIELD_WRITES = new AtomicLong();
    static final AtomicLong ERRORS = new AtomicLong();
    static final AtomicLong HOT_CHANGES = new AtomicLong();
    static final AtomicLong HOT_RETRANSFORMS = new AtomicLong();
    static final AtomicLong HOT_FAILS = new AtomicLong();
    private static final AtomicLong LOG_CLINIT = new AtomicLong();
    private static final AtomicLong LOG_FML = new AtomicLong();
    private static final AtomicLong LOG_MODEL = new AtomicLong();
    private static final AtomicLong LOG_FIELD = new AtomicLong();
    private static final int LOG_LIMIT = 10;

    private static final Set<String> SAMPLES = java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final int SAMPLE_MAX = 10;
    // 【回响拦截·重贴自证】最近被本模块改写过的类（供 ForeignCftDefense 在外来 CFT 重置后重贴）+ 每类证明
    private static final int ECHO_MAX = 512;
    private static final int ECHO_PROOF_MAX = 256;
    private static final java.util.concurrent.ConcurrentLinkedQueue<String> ECHO_ORDER =
            new java.util.concurrent.ConcurrentLinkedQueue<String>();
    private static final Set<String> ECHO_SEEN = ConcurrentHashMap.newKeySet();
    private static final java.util.Map<String, String> ECHO_PROOF =
            new ConcurrentHashMap<String, String>();

    // 运行期开关翻转：跟踪候选类（clinit/字段保护相关的第三方 mod 类）+ 待重转换队列
    private static final int TRACK_MAX = 400;
    private static final Object TRACK_LOCK = new Object();
    private static final LinkedHashSet<String> TRACKED = new LinkedHashSet<String>();
    private static final ArrayDeque<String> PENDING = new ArrayDeque<String>();
    private static final Set<String> PENDING_SET = new HashSet<String>();
    private static final int PENDING_DRAIN = 8;
    private static boolean stateInit;
    private static boolean lastClinit;
    private static boolean lastFml;
    private static boolean lastModel;
    private static boolean lastField;
    private static volatile String lastHot = "-";

    // ================= 纯处理入口 =================

    /**
     * 对字节应用已开启的回响拦截：第三方 mod 类做 clinitCatch + fieldProtect；FML 目标做 fmlSink；
     * MC 模型目标做 modelFallback。返回新字节或 null（无需改动/开关关/不命中/失败放行）。
     */
    static byte[] process(AgentConfig cfg, ClassLoader loader, String className, ProtectionDomain pd, byte[] bytes) {
        try {
            if (cfg == null || !cfg.enabled || cfg.safeMode) {
                return null;
            }
            if (!CounterLevel.atLeast(CounterLevel.NORMAL) || TierAlign.isObserve(cfg)) {
                return null;
            }
            if (className == null || bytes == null || bytes.length < 32) {
                return null;
            }
            // 【20261227 热修】Mixin/MixinExtras/配置插件等加载期基建不做 <clinit>/字段/模型自动改写：
            //   此前会把 MixinExtras 与 Mod 的 Mixin 插件类包 <clinit> 或自动全返回，导致 Mixin 框架失效。
            //   （显式点名/手工封印走别的路径，不受此自动护栏限制。）
            if (BaneTransformer.isMixinInfra(className)) {
                return null;
            }
            boolean fmlTarget = isFmlTarget(className);
            boolean modelTarget = isModelTarget(className);
            boolean third = false;
            if (!fmlTarget && !modelTarget) {
                // 我方命名空间（按来源判）：真我方跳过；冒充 com/terminalbane 但来源在 mods/ 的按第三方处理
                if (className.startsWith("com/terminalbane/") && OursNamespace.isOursSource(className, pd)) {
                    return null;
                }
                boolean fromMods = false;
                boolean fromWritable = false;
                try {
                    fromMods = ClassOrigin.fromMods(pd);
                    fromWritable = ClassOrigin.fromWritable(pd);
                } catch (Throwable ignored) {
                }
                // 【20261224 · 伪装框架名】net/minecraft/FantasyBoundary/* 这类“框架名 + 来源在 mods/”的第三方类
                //   必须按第三方处理（CallFix.isFrameworkClass 会因前缀 net/minecraft/ 返回 true）；真正框架/JDK/库
                //   （fromMods=false 且 fromWritable=false，或安装位置来源被 isLegitHome 排除）才跳过。
                if (CallFix.isFrameworkClass(className) && !fromMods && !fromWritable) {
                    return null;
                }
                if (!fromMods && !fromWritable) {
                    return null;
                }
                String lower = className.toLowerCase(Locale.ROOT);
                if (!fromMods) {
                    for (int i = 0; i < PLATFORM_PREFIXES.length; i++) {
                        if (lower.startsWith(PLATFORM_PREFIXES[i])) {
                            return null;
                        }
                    }
                }
                if (NeverTouch.isProtected(className, pd) || AllyMods.isAlly(className, pd)) {
                    return null;
                }
                third = true;
                maybeTrack(className, bytes);
            }
            boolean wantClinit = third && cfg.echoClinitCatch
                    && FastScan.containsAscii(bytes, "<clinit>")
                    && !FastScan.containsAscii(bytes, MARK_CLINIT);
            boolean wantField = third && cfg.echoFieldProtect
                    && (FastScan.containsAscii(bytes, "MinecraftForge")
                    || FastScan.containsAscii(bytes, "removalReason")
                    || FastScan.containsAscii(bytes, "f_146795_"));
            boolean wantFml = fmlTarget && cfg.echoFmlSink
                    && !FastScan.containsAscii(bytes, MARK_FML);
            boolean wantModel = modelTarget && cfg.echoModelFallback
                    && !FastScan.containsAscii(bytes, "ModelFallbackSupport");
            if (!wantClinit && !wantField && !wantFml && !wantModel) {
                return null;
            }
            if (wantModel && !modelHelperVisible(loader)) {
                return null;
            }
            ClassReader cr;
            try {
                cr = new ClassReader(bytes);
            } catch (Throwable t) {
                return null;
            }
            try {
                if (cr.readUnsignedShort(6) < Opcodes.V1_6) {
                    return null; // JSR/RET 时代类不碰（COMPUTE_FRAMES 会失败/改写语义）
                }
            } catch (Throwable ignored) {
            }
            final boolean fClinit = wantClinit;
            final boolean fField = wantField;
            final boolean fFml = wantFml;
            final boolean fModel = wantModel;
            final int[] counts = new int[4]; // clinit, fml, model, fieldWrites
            final String[] modelEx = new String[1];
            ClassWriter cw = new StableClassWriter(cr, ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS, loader);
            cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                 String signature, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                    if (mv == null || name == null || desc == null) {
                        return mv;
                    }
                    if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                        return mv;
                    }
                    boolean isClinit = fClinit && "<clinit>".equals(name);
                    boolean isFml = fFml && desc.endsWith(")V") && fmlMethodMatch(className, name);
                    boolean isModel = fModel && desc.endsWith(MODEL_PART_DESC) && modelMethodMatch(className, name);
                    if (isClinit) {
                        mv = new VoidCatchVisitor(mv, MARK_CLINIT);
                        counts[0]++;
                    } else if (isFml) {
                        mv = new VoidCatchVisitor(mv, MARK_FML);
                        counts[1]++;
                    } else if (isModel) {
                        String ex = modelExceptionFor(className, name);
                        modelEx[0] = ex;
                        mv = new ModelCatchVisitor(mv, ex);
                        counts[2]++;
                    }
                    if (fField) {
                        mv = new FieldStripVisitor(mv, counts);
                    }
                    return mv;
                }
            }, 0);
            if (counts[0] + counts[1] + counts[2] + counts[3] == 0) {
                return null;
            }
            byte[] out = cw.toByteArray();
            if (out == null || Arrays.equals(out, bytes)) {
                return null;
            }
            String dot = className.replace('/', '.');
            boolean any = false;
            if (counts[0] > 0) {
                any = true;
                CLINIT_CLASSES.incrementAndGet();
                CLINIT_METHODS.addAndGet(counts[0]);
                long n = LOG_CLINIT.incrementAndGet();
                if (n <= LOG_LIMIT) {
                    AgentLog.info("[回响拦截] <clinit> 包 catch(Throwable)：" + dot + "（累计类=" + CLINIT_CLASSES.get() + "）");
                } else if (n == LOG_LIMIT + 1L) {
                    AgentLog.info("[回响拦截] 后续 <clinit> 明细折叠（计数见自检行 echoIntercept=…）");
                }
            }
            if (counts[1] > 0) {
                any = true;
                FML_CLASSES.incrementAndGet();
                FML_METHODS.addAndGet(counts[1]);
                long n = LOG_FML.incrementAndGet();
                if (n <= LOG_LIMIT) {
                    AgentLog.info("[回响拦截] FML 兜底 catch(Throwable)：" + dot + "（" + counts[1]
                            + " 个 void 入口；累计类=" + FML_CLASSES.get() + "）");
                } else if (n == LOG_LIMIT + 1L) {
                    AgentLog.info("[回响拦截] 后续 FML 兜底明细折叠（计数见自检行 echoIntercept=…）");
                }
            }
            if (counts[2] > 0) {
                any = true;
                MODEL_CLASSES.incrementAndGet();
                MODEL_METHODS.addAndGet(counts[2]);
                long n = LOG_MODEL.incrementAndGet();
                if (n <= LOG_LIMIT) {
                    AgentLog.info("[回响拦截] 模型缺层/缺件兜底：" + dot + "（" + counts[2] + " 个方法 catch("
                            + (modelEx[0] == null ? "?" : modelEx[0]) + ") ⇒ ModelFallbackSupport；累计类="
                            + MODEL_CLASSES.get() + "）");
                } else if (n == LOG_LIMIT + 1L) {
                    AgentLog.info("[回响拦截] 后续模型兜底明细折叠（计数见自检行 echoIntercept=…）");
                }
            }
            if (counts[3] > 0) {
                any = true;
                FIELD_CLASSES.incrementAndGet();
                FIELD_WRITES.addAndGet(counts[3]);
                long n = LOG_FIELD.incrementAndGet();
                if (n <= LOG_LIMIT) {
                    AgentLog.info("[回响拦截] 字段保护：" + dot + " 剥除 EVENT_BUS/removalReason 写入 " + counts[3]
                            + " 处（累计类=" + FIELD_CLASSES.get() + " 写=" + FIELD_WRITES.get() + "）");
                } else if (n == LOG_LIMIT + 1L) {
                    AgentLog.info("[回响拦截] 后续字段保护明细折叠（计数见自检行 echoIntercept=…）");
                }
            }
            if (any) {
                rememberSample(dot);
                String[] parts = new String[4];
                int np = 0;
                if (counts[0] > 0) parts[np++] = "clinit";
                if (counts[1] > 0) parts[np++] = "fml";
                if (counts[2] > 0) parts[np++] = "model";
                if (counts[3] > 0) parts[np++] = "field";
                StringBuilder ps = new StringBuilder();
                for (int i = 0; i < np; i++) {
                    if (i > 0) ps.append('+');
                    ps.append(parts[i]);
                }
                recordEcho(className, ps.toString());
            }
            return out;
        } catch (Throwable t) {
            long n = ERRORS.incrementAndGet();
            if (n <= 5L) {
                AgentLog.warn("[回响拦截] 处理 " + (className == null ? "?" : className)
                        + " 失败（放行原字节，累计 " + n + "）：" + t);
            }
            AgentLog.count("silent:EchoIntercept");
            return null;
        }
    }

    // ================= 目标/判据 =================

    static boolean isFmlTarget(String className) {
        if (className == null) {
            return false;
        }
        for (int i = 0; i < FML_TARGETS.length; i++) {
            if (FML_TARGETS[i].equals(className)) {
                return true;
            }
        }
        return false;
    }

    static boolean isModelTarget(String className) {
        if (className == null) {
            return false;
        }
        for (int i = 0; i < MODEL_TARGETS.length; i++) {
            if (MODEL_TARGETS[i].equals(className)) {
                return true;
            }
        }
        return false;
    }

    private static boolean fmlMethodMatch(String cn, String name) {
        if ("net/minecraftforge/fml/ModContainer".equals(cn)) {
            return name.startsWith("lambda$buildTransitionHandler$");
        }
        if ("net/minecraftforge/fml/ModLoader".equals(cn)) {
            return name.startsWith("lambda$postEvent");
        }
        if ("net/minecraftforge/fml/javafmlmod/FMLModContainer".equals(cn)) {
            return "acceptEvent".equals(name);
        }
        if ("net/minecraftforge/registries/GameData$BlockCallbacks".equals(cn)) {
            return "onBake".equals(name);
        }
        return false;
    }

    private static boolean modelMethodMatch(String cn, String name) {
        if ("net/minecraft/client/model/geom/EntityModelSet".equals(cn)) {
            return "bakeLayer".equals(name) || "m_171103_".equals(name);
        }
        if ("net/minecraft/client/model/geom/ModelPart".equals(cn)) {
            return "getChild".equals(name) || "m_171324_".equals(name);
        }
        return false;
    }

    private static String modelExceptionFor(String cn, String name) {
        if ("net/minecraft/client/model/geom/EntityModelSet".equals(cn)) {
            return "java/lang/IllegalArgumentException";
        }
        if ("net/minecraft/client/model/geom/ModelPart".equals(cn)) {
            return "java/util/NoSuchElementException";
        }
        return "java/lang/Throwable";
    }

    private static boolean protectedField(String owner, String name, String desc) {
        if (owner == null || name == null || desc == null) {
            return false;
        }
        // 【20261224 · SRG】运行期 MC 类是 SRG 名：Entity.removalReason = f_146795_（tsrg）；按描述符+双名匹配，
        //   与 某外部实现 通用字段写入保护 的 byDesc 判据一致。MinecraftForge.EVENT_BUS 是 Forge 类字段（非 SRG）。
        boolean removalDesc = "Lnet/minecraft/world/entity/Entity$RemovalReason;".equals(desc);
        return ("net/minecraftforge/common/MinecraftForge".equals(owner) && "EVENT_BUS".equals(name)
                && "Lnet/minecraftforge/eventbus/api/IEventBus;".equals(desc))
                || ("net/minecraft/world/entity/Entity".equals(owner) && removalDesc
                && ("removalReason".equals(name) || "f_146795_".equals(name)));
    }

    private static boolean modelHelperVisible(ClassLoader loader) {
        if (loader == null) {
            return false;
        }
        try {
            return loader.getResource(MODEL_HELPER + ".class") != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void recordEcho(String slash, String parts) {
        try {
            if (slash == null) {
                return;
            }
            if (ECHO_SEEN.add(slash) && ECHO_ORDER.size() < ECHO_MAX) {
                ECHO_ORDER.add(slash);
            }
            if (ECHO_PROOF.size() >= ECHO_PROOF_MAX && !ECHO_PROOF.containsKey(slash)) {
                ECHO_PROOF.clear();
            }
            ECHO_PROOF.put(slash, "回响拦截×" + (parts == null || parts.isEmpty() ? "?" : parts));
        } catch (Throwable ignored) {
        }
    }

    /** 最近被回响拦截改写过的类（斜杠名；最新在后；最多 max 个）；供 ForeignCftDefense 重贴。 */
    static List<String> recentGuarded(int max) {
        List<String> all = new ArrayList<String>();
        try {
            for (String s : ECHO_ORDER) {
                all.add(s);
            }
        } catch (Throwable ignored) {
        }
        if (max <= 0 || all.isEmpty()) {
            return new ArrayList<String>();
        }
        if (all.size() <= max) {
            return all;
        }
        return new ArrayList<String>(all.subList(all.size() - max, all.size()));
    }

    /** 最近一次我方回响拦截输出证明（回响拦截×clinit+fml+...）；没处理过返回 null。 */
    static String lastProofFor(String slash) {
        try {
            return slash == null ? null : ECHO_PROOF.get(slash);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void rememberSample(String s) {
        try {
            if (SAMPLES.size() < SAMPLE_MAX) {
                SAMPLES.add(s);
            }
        } catch (Throwable ignored) {
        }
    }

    // ================= 运行期开关变化与热重转换 =================

    /**
     * 心跳/快检线程调用：检测 5 个 echo 开关布尔值变化；FML/模型开关翻转 ⇒ 立即热重转换对应已加载类；
     * clinitCatch/fieldProtect 翻转 ⇒ 把已跟踪的第三方候选类分批热重转换（每脉冲 PENDING_DRAIN 个）；
     * echoLoopGuard 开启时按 60s 采样线程栈。
     */
    static synchronized void maintain(Instrumentation inst, AgentConfig cfg) {
        try {
            if (cfg == null) {
                return;
            }
            boolean clinit = cfg.echoClinitCatch;
            boolean fml = cfg.echoFmlSink;
            boolean model = cfg.echoModelFallback;
            boolean field = cfg.echoFieldProtect;
            if (!stateInit) {
                stateInit = true;
                lastClinit = clinit;
                lastFml = fml;
                lastModel = model;
                lastField = field;
                // 首次对账：FML/模型目标已加载类一律重转换一次（把“启动后 UI runtimeOnly 早于首次心跳”的
                //   状态差补齐：开关 false 时把已注入的兜底去掉，true 时幂等保留/补上）；
                //   若 clinit/field 开关初始为 false，则把已跟踪候选类排队（去掉早先默认 true 时注入的兜底）。
                if (inst != null) {
                    int[] rf = retransformTargets(inst, FML_TARGETS);
                    int[] rm = retransformTargets(inst, MODEL_TARGETS);
                    int pend = 0;
                    if (!clinit || !field) {
                        pend = enqueueTracked();
                    }
                    lastHot = "[回响拦截·开关] 首次对账：echoClinitCatch=" + clinit + " echoFmlSink=" + fml
                            + " echoModelFallback=" + model + " echoFieldProtect=" + field
                            + " echoLoopGuard=" + cfg.echoLoopGuard
                            + "｜FML重转换=" + rf[0] + " 模型重转换=" + rm[0] + " clinit/字段待重转=" + pend;
                    AgentLog.info(lastHot);
                }
            } else {
                boolean cChg = clinit != lastClinit;
                boolean fChg = fml != lastFml;
                boolean mChg = model != lastModel;
                boolean fldChg = field != lastField;
                if (cChg || fChg || mChg || fldChg) {
                    HOT_CHANGES.incrementAndGet();
                    StringBuilder sb = new StringBuilder("[回响拦截·开关] ");
                    if (cChg) {
                        sb.append("echoClinitCatch=").append(clinit).append(' ');
                    }
                    if (fChg) {
                        sb.append("echoFmlSink=").append(fml).append(' ');
                    }
                    if (mChg) {
                        sb.append("echoModelFallback=").append(model).append(' ');
                    }
                    if (fldChg) {
                        sb.append("echoFieldProtect=").append(field).append(' ');
                    }
                    if (fChg && inst != null) {
                        int[] r = retransformTargets(inst, FML_TARGETS);
                        sb.append("｜FML热转=").append(r[0]).append('/').append(FML_TARGETS.length);
                    }
                    if (mChg && inst != null) {
                        int[] r = retransformTargets(inst, MODEL_TARGETS);
                        sb.append("｜模型热转=").append(r[0]).append('/').append(MODEL_TARGETS.length);
                    }
                    if ((cChg || fldChg) && inst != null) {
                        int n = enqueueTracked();
                        sb.append("｜clinit/字段待重转=").append(n);
                    }
                    lastHot = sb.toString();
                    AgentLog.info(sb.toString());
                }
                lastClinit = clinit;
                lastFml = fml;
                lastModel = model;
                lastField = field;
            }
            if (cfg.echoLoopGuard) {
                EchoLoopGuard.maybeSample(cfg);
            }
            if (inst != null) {
                drainPending(inst);
            }
        } catch (Throwable t) {
            AgentLog.count("silent:EchoIntercept");
        }
    }

    private static void maybeTrack(String slash, byte[] bytes) {
        try {
            if (bytes == null || slash == null) {
                return;
            }
            if (!FastScan.containsAscii(bytes, "<clinit>") && !FastScan.containsAscii(bytes, "MinecraftForge")
                    && !FastScan.containsAscii(bytes, "removalReason")) {
                return;
            }
            synchronized (TRACK_LOCK) {
                if (TRACKED.contains(slash)) {
                    return;
                }
                TRACKED.add(slash);
                while (TRACKED.size() > TRACK_MAX) {
                    Iterator<String> it = TRACKED.iterator();
                    if (it.hasNext()) {
                        it.next();
                        it.remove();
                    } else {
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static int enqueueTracked() {
        int added = 0;
        try {
            synchronized (TRACK_LOCK) {
                for (String s : TRACKED) {
                    if (PENDING_SET.add(s)) {
                        PENDING.add(s);
                        added++;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return added;
    }

    private static void drainPending(Instrumentation inst) {
        try {
            List<String> batch = new ArrayList<String>();
            synchronized (TRACK_LOCK) {
                while (batch.size() < PENDING_DRAIN && !PENDING.isEmpty()) {
                    String s = PENDING.poll();
                    if (s == null) {
                        break;
                    }
                    PENDING_SET.remove(s);
                    batch.add(s);
                }
            }
            if (batch.isEmpty()) {
                return;
            }
            int[] r = retransformTargets(inst, batch.toArray(new String[0]));
            int left;
            synchronized (TRACK_LOCK) {
                left = PENDING.size();
            }
            long n = HOT_RETRANSFORMS.get();
            if (left == 0 || n % 64 == 0) {
                AgentLog.info("[回响拦截·开关] clinit/字段候选热重转换本批=" + r[0] + "/" + batch.size()
                        + "，队列剩余=" + left + "（累计热转换=" + HOT_RETRANSFORMS.get() + "）");
            }
        } catch (Throwable t) {
            AgentLog.count("silent:EchoIntercept");
        }
    }

    /** 热重转换指定已加载类；返回 {尝试数, 成功数}。不触发首次类加载（只用 getAllLoadedClasses）。 */
    static int[] retransformTargets(Instrumentation inst, String[] targets) {
        int attempted = 0;
        int ok = 0;
        if (inst == null || targets == null || targets.length == 0) {
            return new int[]{0, 0};
        }
        Class<?>[] all;
        try {
            all = inst.getAllLoadedClasses();
        } catch (Throwable t) {
            return new int[]{0, 0};
        }
        ClassLoader oldTccl = null;
        try {
            oldTccl = Thread.currentThread().getContextClassLoader();
            if (LoadedIndex.GAME_LOADER != null) {
                Thread.currentThread().setContextClassLoader(LoadedIndex.GAME_LOADER);
            }
        } catch (Throwable ignored) {
        }
        try {
            for (int i = 0; i < targets.length; i++) {
                String name = targets[i];
                if (name == null || name.isEmpty()) {
                    continue;
                }
                String dot = name.replace('/', '.');
                Class<?> hit = null;
                for (int j = 0; j < all.length; j++) {
                    Class<?> c = all[j];
                    if (c == null || c.isArray() || c.isPrimitive()) {
                        continue;
                    }
                    try {
                        if (dot.equals(c.getName())) {
                            hit = c;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (hit == null || LoadedIndex.isHiddenClass(hit) || IsolationCopies.isCopy(hit)) {
                    continue;
                }
                attempted++;
                HOT_RETRANSFORMS.incrementAndGet();
                try {
                    BaneTransformer.enterSelfTransform();
                    try {
                        inst.retransformClasses(hit);
                        ok++;
                    } finally {
                        BaneTransformer.exitSelfTransform();
                    }
                } catch (Throwable t) {
                    HOT_FAILS.incrementAndGet();
                    AgentLog.throttled("echoHot:" + dot,
                            "[回响拦截·开关] 热重转换失败 " + dot + "：" + t.getClass().getSimpleName()
                                    + "（下一轮继续）");
                }
            }
        } finally {
            try {
                if (oldTccl != null) {
                    Thread.currentThread().setContextClassLoader(oldTccl);
                }
            } catch (Throwable ignored) {
            }
        }
        return new int[]{attempted, ok};
    }

    /** 最近跟踪的第三方候选类快照（调试/测试用）。 */
    static List<String> trackedSnapshot() {
        synchronized (TRACK_LOCK) {
            return new ArrayList<String>(TRACKED);
        }
    }

    static String lastHotNote() {
        return lastHot;
    }

    static String summaryLine() {
        StringBuilder sb = new StringBuilder();
        try {
            for (String s : SAMPLES) {
                if (sb.length() > 0) {
                    sb.append('、');
                }
                sb.append(s);
                if (sb.length() > 150) {
                    sb.append("…");
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        return "echoIntercept=clinit类" + CLINIT_CLASSES.get() + "/方法" + CLINIT_METHODS.get()
                + "｜fml类" + FML_CLASSES.get() + "/方法" + FML_METHODS.get()
                + "｜model类" + MODEL_CLASSES.get() + "/方法" + MODEL_METHODS.get()
                + "｜field类" + FIELD_CLASSES.get() + "/写" + FIELD_WRITES.get()
                + "｜热切换" + HOT_CHANGES.get() + "/热转换" + HOT_RETRANSFORMS.get() + "/失败" + HOT_FAILS.get()
                + "｜错误" + ERRORS.get()
                + "｜" + EchoLoopGuard.summaryLine()
                + "（样例：" + (sb.length() == 0 ? "-" : sb.toString()) + "）";
    }

    // ================= ASM visitors =================

    /** 给整个方法体包 try{原体}catch(Throwable){POP; [LDC marker; POP;] RETURN;}。 */
    private static final class VoidCatchVisitor extends MethodVisitor {
        private final String marker;
        private final Label start = new Label();

        VoidCatchVisitor(MethodVisitor mv, String marker) {
            super(Opcodes.ASM9, mv);
            this.marker = marker;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            super.visitLabel(start);
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            Label end = new Label();
            Label handler = new Label();
            super.visitLabel(end);
            super.visitTryCatchBlock(start, end, handler, "java/lang/Throwable");
            super.visitLabel(handler);
            super.visitInsn(Opcodes.POP); // 丢弃 Throwable
            if (marker != null && !marker.isEmpty()) {
                super.visitLdcInsn(marker);
                super.visitInsn(Opcodes.POP);
            }
            super.visitInsn(Opcodes.RETURN);
            super.visitMaxs(maxStack, maxLocals);
        }
    }

    /** 给返回 ModelPart 的模型方法包 try{原体}catch(指定异常){POP; noteEmpty(); emptyModelWithParts(); ARETURN;}。 */
    private static final class ModelCatchVisitor extends MethodVisitor {
        private final String exceptionType;
        private final Label start = new Label();

        ModelCatchVisitor(MethodVisitor mv, String exceptionType) {
            super(Opcodes.ASM9, mv);
            this.exceptionType = exceptionType;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            super.visitLabel(start);
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            Label end = new Label();
            Label handler = new Label();
            Label helperStart = new Label();
            Label helperEnd = new Label();
            Label helperCatch = new Label();
            super.visitLabel(end);
            super.visitTryCatchBlock(start, end, handler, exceptionType);
            super.visitLabel(handler);
            super.visitInsn(Opcodes.POP); // 丢弃异常
            // 兜底体自身也包 try/catch(Throwable)：helper 初始化/链接失败（LinkageError/ExceptionInInitializerError）
            // 或 helper 抛任何异常时，退化为 ACONST_NULL; ARETURN，绝不把新异常抛回调用方。
            super.visitLabel(helperStart);
            super.visitMethodInsn(Opcodes.INVOKESTATIC, MODEL_HELPER, "noteEmpty", "()V", false);
            super.visitMethodInsn(Opcodes.INVOKESTATIC, MODEL_HELPER, "emptyModelWithParts",
                    "()" + MODEL_PART_DESC, false);
            super.visitInsn(Opcodes.ARETURN);
            super.visitLabel(helperEnd);
            super.visitTryCatchBlock(helperStart, helperEnd, helperCatch, "java/lang/Throwable");
            super.visitLabel(helperCatch);
            super.visitInsn(Opcodes.POP); // 丢弃 helper 抛出的 Throwable
            super.visitInsn(Opcodes.ACONST_NULL);
            super.visitInsn(Opcodes.ARETURN);
            super.visitMaxs(maxStack, maxLocals);
        }
    }

    /** 剥除受保护字段的 PUTFIELD/PUTSTATIC，栈平衡 POP/POP2。 */
    private static final class FieldStripVisitor extends MethodVisitor {
        private final int[] counts;

        FieldStripVisitor(MethodVisitor mv, int[] counts) {
            super(Opcodes.ASM9, mv);
            this.counts = counts;
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String desc) {
            if ((opcode == Opcodes.PUTFIELD || opcode == Opcodes.PUTSTATIC)
                    && protectedField(owner, name, desc)) {
                boolean wide = "J".equals(desc) || "D".equals(desc);
                super.visitInsn(wide ? Opcodes.POP2 : Opcodes.POP);
                if (opcode == Opcodes.PUTFIELD) {
                    super.visitInsn(Opcodes.POP); // 丢弃 objectref
                }
                counts[3]++;
                return;
            }
            super.visitFieldInsn(opcode, owner, name, desc);
        }
    }
}
