package com.terminalbane.agent;

import java.security.ProtectionDomain;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 【20261224 · 按回响物语加强】CFT 加载期即时盾。
 *
 * <p><b>要治的病</b>：回响物语 2.0.0 的 {@code 某外部守护GuardTransformer}（以及 {@code ShellLoadGate} /
 * {@code FinalSayGate}）在极早期 attach 后注册为 {@code ClassFileTransformer}，其
 * {@code transform}/{@code blankClass}/{@code wrapAllClass} 会在**类加载时**把第三方类（包括我方
 * mod 类）方法体掏空；其 {@code cutEnemyTransformersAndAgents} 还会每 2 秒扫静态字段接管
 * {@code Instrumentation} 句柄和 transformer 容器。旧的 {@link Neutralizer} 只能等类加载完之后
 * 定时重转换，存在“第一波已经被改写”的窗口，而且它只精确封 {@code transform} 一个方法，
 * 对该 agent 经 ModLauncher 转调其他入口（例如 {@code transformForCore}）也不够。
 *
 * <p><b>做法（通用、不点名任何模组/类）</b>：在 {@link BanePipeline} 的类加载/重转换回调里，
 * 对**点名范围内的第三方类**检查它是否实现 {@code java.lang.instrument.ClassFileTransformer}
 * （直接 implements，或字节里带该接口引用且声明标准 transform 签名）；命中就在本次 transform 里把它的类名加入
 * {@code sealClasses}，把所有返回 {@code byte[]} 的 transform* 方法加入
 * {@code sealTargets}，随后沿用现有封印管线（构造器/<clinit> 保留，方法体变默认返回）。
 * 这样它在**注册之前**就已经是空壳；同时现有 {@code BaneTransformer} 会把这份已封字节交给
 * native CFLH 钉住，对手后续 retransform/自还原也顶不回可工作的 transform。
 *
 * <p><b>安全边界</b>：仅在 {@code counterLevel>=2}、{@code neutralizeEnemyTransformers}、
 * {@code neutralizerWatch} 同时开启，且 {@link AgentConfig#drillCovers(String)} 命中点名范围时动作；
 * 框架/JDK/我方类永不触碰。不影响普通内容 mod。
 */
final class CftShield {

    private static final String CFT_IFACE = "java/lang/instrument/ClassFileTransformer";
    private static final String CFT_MARK = "java/lang/instrument/ClassFileTransformer";
    /** 标准 transform 的 5/6 参描述符片段（用于检测继承实现而非直接 implements 的 CFT）。 */
    private static final String CFT_TRANSFORM_5 =
            "(Ljava/lang/ClassLoader;Ljava/lang/String;Ljava/lang/Class;Ljava/security/ProtectionDomain;[B)[B";
    private static final String CFT_TRANSFORM_6 =
            "(Ljava/lang/Module;Ljava/lang/ClassLoader;Ljava/lang/String;Ljava/lang/Class;Ljava/security/ProtectionDomain;[B)[B";

    /** 已处理（含已记录日志）的类名，避免每次 retransform 重复加条目/刷日志。 */
    private static final Set<String> HANDLED = ConcurrentHashMap.newKeySet();
    /** 【20261224】自动盾（不再要求点名）命中的第三方 CFT/Instrumentation/Agent 类（小写斜杠）。 */
    private static final Set<String> AUTO_SHIELDED = ConcurrentHashMap.newKeySet();
    /** 自动盾已写入的 类#方法 条目计数（供自证/测试）。 */
    static final java.util.concurrent.atomic.AtomicLong AUTO_METHOD_SEALS =
            new java.util.concurrent.atomic.AtomicLong();
    /** 平台/启动器基础设施前缀：即使是 CFT/Instrumentation 也绝不自动盾。 */
    private static final String[] PLATFORM_PREFIXES = {
            "mio/", "moe/yushi/", "com/mio/", "com/tungsten/", "com/github/caciocavallosilano/",
            "org/openjdk/", "net/minecraftforge/coremod/", "cpw/mods/", "oshi/", "com/electronwill",
            "org/spongepowered/", "com/mojang/", "com/google/", "org/apache/", "org/lwjgl/",
            "io/netty/", "it/unimi/", "org/slf4j/", "kotlin/", "javassist/"
    };
    /** 已被本盾在加载期点名的 CFT 类（小写斜杠）。供渲染类护栏放行：
     *  回响的 agent CFT 常量池里写着大量 HUD/渲染目标类名（用于它自己的 guard 规则），
     *  会被 RenderClassGuard 误判成“共享渲染/模型类”而拒绝整类封印；它不是渲染器，必须放行。 */
    private static final Set<String> SHIELDED = ConcurrentHashMap.newKeySet();

    private CftShield() {
    }

    /**
     * 类加载/重转换入口：若是点名范围内第三方 CFT，立即登记整类 + transform 方法封印。
     * 【20261224】不再要求点名：任何**第三方 mod 来源**的 CFT 实现 / Instrumentation 载体 /
     * agentmain-premain 入口类一律**方法级**封住 transform/afterTransform/agentmain/addTransformer/
     * retransformClasses/redefineClasses（整类不动，避免误伤 mod 其它逻辑）；框架/平台/盟友/我方永不动。
     * 必须在 {@link BanePipeline} 的 {@code hit}/{@code sealWanted} 判定之前调用。
     */
    static void protect(final AgentConfig cfg, final String className, final byte[] bytes) {
        protect(cfg, className, bytes, null);
    }

    static void protect(final AgentConfig cfg, final String className, final byte[] bytes,
                        final ProtectionDomain pd) {
        if (cfg == null || className == null || bytes == null || bytes.length < 32) {
            return;
        }
        try {
            if (!cfg.neutralizeEnemyTransformers || !cfg.neutralizerWatch
                    || !CounterLevel.atLeast(CounterLevel.HARD)) {
                return;
            }
            if (className.startsWith("com/terminalbane/") || CallFix.isFrameworkClass(className)) {
                return;
            }
            String dot = className.replace('/', '.');
            // 显式点名/对练靶/用户意图 ⇒ 走旧“整类+byte[] 方法”点名模式；其余第三方 CFT/agent 类 ⇒ 自动方法级盾。
            // 注意：onlyDrillScope=false 时 drillCovers() 对所有第三方返回 true（历史行为），不能直接当“点名”，
            //   否则自动盾永不触发（某内容模组/某实体模组 的 CFT 加载期漏网就是这么来的）。
            boolean explicit = DrillTargets.matches(dot) || DrillTargets.isDrill(dot)
                    || SealProvenance.isUserIntent(className, cfg.sealClasses);
            boolean auto = !explicit;
            if (auto && !autoEligible(className, pd)) {
                return; // 非第三方 mod / 平台 / 盟友 / 基础库：不自动盾
            }
            // 廉价预筛：CFT 接口 / Instrumentation / agentmain / addTransformer 任一命中才解析。
            if (!maybeInstrumentation(bytes)) {
                return;
            }
            CftInfo info = inspect(bytes);
            if (auto) {
                if (!info.isCft && !info.isCarrier && info.agentEntries.isEmpty()) {
                    return;
                }
                // 统一用**斜杠小写**作为 sealTargets/AUTO_SHIELDED 键（NameMatch.norm 同样归一为斜杠小写；
                //   旧写法用点号小写导致 isAutoShielded（按斜杠查）永远 false，测试/台账对不上）。
                String lower = className.toLowerCase(Locale.ROOT);
                LinkedHashSet<String> targets = new LinkedHashSet<String>();
                targets.addAll(info.byteMethods);
                targets.addAll(info.agentEntries);
                if (info.isCarrier) {
                    targets.addAll(info.carrierMethods);
                }
                if (info.isCft || !info.agentEntries.isEmpty()) {
                    targets.add("transform");
                    targets.add("agentmain");
                    targets.add("premain");
                }
                targets.retainAll(info.declared); // 只封该类自己声明的方法（继承来的由父类那侧处理）
                targets.remove("<init>");
                targets.remove("<clinit>");
                boolean changed = addSealMethods(cfg, lower, targets, "CFT加载期自动盾");
                AUTO_SHIELDED.add(lower);
                String kind = info.isCft ? CFT_IFACE
                        : (info.isCarrier ? "java/lang/instrument/Instrumentation" : "Agent 入口");
                if (changed || HANDLED.add("auto:" + lower)) {
                    AgentLog.warn("[20261224 外来CFT自动盾] " + dot + " 实现 " + kind
                            + (info.agentEntries.isEmpty() ? "" : " + agentmain/premain")
                            + " ⇒ 加载期方法级封（不要求点名）：" + targets
                            + "（transform/agentmain 等恒返默认值；不整类封）");
                }
                return;
            }
            // ---- 点名模式（回响语等显式目标）：维持旧行为：整类 + byte[] 方法封印 ----
            if (!FastScan.containsAscii(bytes, CFT_MARK) || !info.isCft) {
                return;
            }
            String lower = dot.toLowerCase(Locale.ROOT);
            SHIELDED.add(className.toLowerCase(Locale.ROOT));
            boolean changed = false;
            if (!cfg.sealClasses.contains(lower)) {
                SealProvenance.noteAuto(lower, "CFT加载期哑火");
                cfg.sealClasses.add(lower);
                changed = true;
            }
            for (String m : info.byteMethods) {
                String mt = lower + "#" + m;
                if (!cfg.sealTargets.contains(mt)) {
                    SealProvenance.noteAuto(mt, "CFT加载期哑火:transform");
                    cfg.sealTargets.add(mt);
                    changed = true;
                }
            }
            if (HANDLED.add(lower) || changed) {
                AgentLog.warn("[20261224 CFT即时盾] " + dot + " 实现 " + CFT_IFACE
                        + " ⇒ 加载期即封（" + (info.byteMethods.isEmpty()
                        ? "整类" : "整类+byte[]方法：" + info.byteMethods) + "）"
                        + (changed ? "" : "（已登记，复核）"));
            }
        } catch (Throwable t) {
            // 变换回调内失败一律放行；不能因为盾失败让正常类加载失败。
            AgentLog.count("silent:CftShield");
        }
    }

    /** 自动盾资格：第三方 mod 来源（mods/ 或可写目录），或非框架/非安装位置的运行期定义（自 attach 临时 jar）。 */
    private static boolean autoEligible(String className, ProtectionDomain pd) {
        try {
            String lower = className.toLowerCase(Locale.ROOT);
            for (int i = 0; i < PLATFORM_PREFIXES.length; i++) {
                if (lower.startsWith(PLATFORM_PREFIXES[i])) {
                    return false;
                }
            }
            if (NeverTouch.isProtected(className, pd)) {
                return false;
            }
            if (AllyMods.isAlly(className, pd)) {
                return false;
            }
            if (ClassOrigin.fromMods(pd) || ClassOrigin.fromWritable(pd)) {
                return true;
            }
            String src = ClassOrigin.codeSource(pd);
            if (src != null && !src.isEmpty() && ClassOrigin.isLegitHome(src)) {
                return false; // 游戏/依赖安装位置里的平台 javaagent（cacio/Mio/authlib 等）不碰
            }
            // 非框架、非安装位置：自 attach 临时 jar / 运行期 defineClass（pd 可能为 null）按嫌疑处理
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 方法级封：把 类#方法 加入 sealTargets（自动台账，不计用户意图）。返回是否有新增。 */
    static boolean addSealMethods(AgentConfig cfg, String lowerSlash, java.util.Collection<String> methods, String why) {
        boolean changed = false;
        try {
            if (cfg == null || lowerSlash == null || methods == null) {
                return false;
            }
            for (String m : methods) {
                if (m == null || m.isEmpty() || m.startsWith("<")) {
                    continue;
                }
                String mt = lowerSlash + "#" + m;
                if (!cfg.sealTargets.contains(mt)) {
                    SealProvenance.noteAuto(mt, why);
                    cfg.sealTargets.add(mt);
                    AUTO_METHOD_SEALS.incrementAndGet();
                    changed = true;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:CftShield");
        }
        return changed;
    }

    private static boolean maybeInstrumentation(byte[] bytes) {
        return FastScan.containsAscii(bytes, CFT_MARK)
                || FastScan.containsAscii(bytes, "java/lang/instrument/Instrumentation")
                || FastScan.containsAscii(bytes, "agentmain")
                || FastScan.containsAscii(bytes, "premain")
                || FastScan.containsAscii(bytes, "addTransformer")
                || FastScan.containsAscii(bytes, "retransformClasses");
    }

    static boolean isAutoShielded(final String classSlash) {
        return classSlash != null
                && AUTO_SHIELDED.contains(classSlash.replace('.', '/').toLowerCase(Locale.ROOT));
    }

    /** 从类字节识别 CFT / Instrumentation 载体 / agent 入口（直接 implements 优先；继承实现用标准签名兜底）。 */
    private static CftInfo inspect(final byte[] bytes) {
        final CftInfo info = new CftInfo();
        try {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public void visit(int version, int access, String name, String signature,
                                  String superName, String[] interfaces) {
                    if (interfaces != null) {
                        for (String itf : interfaces) {
                            if (CFT_IFACE.equals(itf)) {
                                info.isCft = true;
                            }
                            if ("java/lang/instrument/Instrumentation".equals(itf)) {
                                info.isCarrier = true;
                            }
                        }
                    }
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                 String signature, String[] exceptions) {
                    if (name == null) {
                        return null;
                    }
                    info.declared.add(name);
                    if (desc != null && desc.endsWith("[B")) {
                        // 目标 CFT 的所有 byte[] 返回方法都是“能改写字节”的入口（transform、transformForCore、
                        // afterTransform、stripEnemyInjections …）；全部精确点名封印，避免从旁路直接调用。
                        info.byteMethods.add(name);
                        if (CFT_TRANSFORM_5.equals(desc) || CFT_TRANSFORM_6.equals(desc)) {
                            info.isCft = true;
                        }
                    }
                    if ("agentmain".equals(name) || "premain".equals(name)) {
                        info.agentEntries.add(name);
                    }
                    if ("addTransformer".equals(name)) {
                        info.isCarrier = true;
                    }
                    if ("addTransformer".equals(name) || "retransformClasses".equals(name)
                            || "redefineClasses".equals(name)) {
                        info.carrierMethods.add(name);
                    }
                    return null;
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (Throwable ignored) {
            // 解析失败按非 CFT 处理（fail-open）
        }
        if (info.isCft) {
            // 直接实现接口但 transform 可能由父类/桥提供；无论如何登记标准方法名，命中不到也无害。
            info.byteMethods.add("transform");
        }
        return info;
    }

    /** 该类是否被本盾在加载期认定为点名范围内的第三方 CFT（小写斜杠/点号均可）。 */
    static boolean isShielded(final String classSlash) {
        if (classSlash == null) {
            return false;
        }
        try {
            return SHIELDED.contains(classSlash.replace('.', '/').toLowerCase(Locale.ROOT));
        } catch (Throwable t) {
            return false;
        }
    }

    private static final class CftInfo {
        boolean isCft;
        boolean isCarrier;
        final Set<String> byteMethods = new LinkedHashSet<String>();
        final Set<String> agentEntries = new LinkedHashSet<String>();
        final Set<String> carrierMethods = new LinkedHashSet<String>();
        final Set<String> declared = new LinkedHashSet<String>();
    }
}
