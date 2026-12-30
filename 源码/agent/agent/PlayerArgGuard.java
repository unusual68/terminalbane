package com.terminalbane.agent;

import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * 【20261224 · 玩家参数闸】对第三方 mod 类里“带玩家/实体参数的 void/原始类型返回方法”做入口短路。
 *
 * <p><b>要治的病</b>：其它 mod 对玩家执行的伤害/控制/清理/传送等动作方法（参数含 Player/LivingEntity 等）
 * 在我们保护持剑玩家时仍会被调用。这里在方法入口检查每个“可守卫”参数：
 * <pre>
 *   ALOAD slot
 *   INVOKESTATIC com/terminalbane/core/HookBridge.tbPlayerArgBlocked(Ljava/lang/Object;)Z
 *   IFEQ next
 *   &lt;默认返回&gt;     // void RETURN / 数值 0 / 引用 null（引用返回默认不插，见下）
 * next:
 * </pre>
 * 桥（mod 侧）只有在该参数**确实是受剑保护的 Player**（HolderWard.swordWardActive / DeathGuard.isProtectedPlayer）
 * 时才返回 true；普通实体、其它玩家、关闭开关时恒 false ⇒ 不改原行为。
 *
 * <p><b>安全边界（默认只插 void/原始类型返回；引用返回默认跳过）</b>：Item.use / Block.use 之类返回
 * InteractionResultHolder/InteractionResult 的方法若默认返回 null 会 NPE。因此默认只处理返回
 * V/Z/B/C/S/I/J/F/D 的方法；引用/数组返回需显式 -Dtb.playerArgGuard.refs=1 才插（ACONST_NULL; ARETURN）。
 *
 * <p><b>跳过</b>：构造器/&lt;clinit&gt;、abstract/native/bridge；渲染/GUI/Model 类与方法；注册/Registry 类与方法；
 * NBT/FriendlyByteBuf/SynchedEntityData/网络序列化（类名或描述符）；get&#42;/is&#42;/has&#42;/can&#42;/should&#42;/find&#42;/
 * lookup&#42;/read&#42;/load&#42;/to&#42;/from&#42;/parse&#42;/format&#42; 等读取/纯函数名与 equals/hashCode/toString。
 *
 * <p><b>作用面</b>：第三方 mod 来源类（ClassOrigin.fromMods || fromWritable；排除我方、原版/Forge/JDK/库、
 * 平台 javaagent、盟友、NeverTouch、平台前缀）。不要求 drill/all-return 点名。系统属性
 * {@code tb.playerArgGuard=0} 关闭；{@code tb.playerArgGuard.refs=1} 打开引用返回注入。
 *
 * <p><b>字节码</b>：ClassReader + ClassVisitor（agent 内置 ASM 是 core-only，没有 asm-tree；等价于 ClassNode
 * 的全量方法遍历）+ {@link StableClassWriter}(COMPUTE_FRAMES|COMPUTE_MAXS, loader)；保留原有注解/属性与其它转换。
 * <b>幂等</b>：类字节里已有 {@code tbPlayerArgBlocked} 引用 ⇒ 直接返回 null；fail-open：任何异常返回 null/原字节。
 */

final class PlayerArgGuard {

    private PlayerArgGuard() {
    }

    static final String BRIDGE = "com/terminalbane/core/HookBridge";
    static final String HOOK = "tbPlayerArgBlocked";
    static final String HOOK_DESC = "(Ljava/lang/Object;)Z";
    private static final String MARKER = "tbPlayerArgBlocked";

    /** 可守卫的声明参数类型（internal name 精确匹配，不做子类扩展）。 */
    private static final String[] GUARD_DESCS = {
            "Lnet/minecraft/world/entity/Entity;",
            "Lnet/minecraft/world/entity/LivingEntity;",
            "Lnet/minecraft/world/entity/player/Player;",
            "Lnet/minecraft/server/level/ServerPlayer;",
            "Lnet/minecraft/client/player/AbstractClientPlayer;",
            "Lnet/minecraft/client/player/LocalPlayer;",
            "Lnet/minecraft/client/player/RemotePlayer;",
            // 玩家实现的通用超类型：命令执行器/实体访问/可命名对象参数（运行时 HookBridge 仍只对真实 Player 返回 true）
            "Lnet/minecraft/commands/CommandSource;",
            "Lnet/minecraft/world/level/entity/EntityAccess;",
            "Lnet/minecraft/world/Nameable;"
    };
    private static final Set<String> GUARD_SET =
            Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(GUARD_DESCS)));

    private static final String[] PLATFORM_PREFIXES = {
            "mio/", "moe/yushi/", "com/mio/", "com/tungsten/", "com/github/caciocavallosilano/",
            "org/openjdk/", "net/minecraftforge/", "cpw/mods/", "oshi/", "com/electronwill/",
            "org/spongepowered/", "com/mojang/", "com/google/", "org/apache/", "org/lwjgl/",
            "io/netty/", "it/unimi/", "org/slf4j/", "kotlin/", "javassist/"
    };

    /** 方法描述符里出现这些类型 ⇒ 数据序列化/网络/同步方法，跳过（不默认返回 0/null 破坏协议）。 */
    private static final String[] SERIAL_DESC_TOKENS = {
            "Lnet/minecraft/nbt/", "Lnet/minecraft/network/", "FriendlyByteBuf",
            "SynchedEntityData", "Ljava/io/DataOutput;", "Ljava/io/DataInput;"
    };

    static final AtomicLong CLASSES = new AtomicLong();
    static final AtomicLong METHODS = new AtomicLong();
    static final AtomicLong SKIPPED_CLASSES = new AtomicLong();
    /** 【20261227 热修】被识别为“防御/恢复语义”而避开玩家参数闸的类次数（只统计，不阻断其他守卫）。 */
    static final AtomicLong DEFENSIVE_SKIPS = new AtomicLong();
    static final AtomicLong ERRORS = new AtomicLong();
    private static final AtomicLong LOG_COUNT = new AtomicLong();
    private static final int LOG_LIMIT = 10;
    private static final int SAMPLE_MAX = 8;
    private static final int GATED_MAX = 512;
    private static final int PROOF_MAX = 128;
    private static final Set<String> SAMPLES = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final ConcurrentLinkedQueue<String> GATED_ORDER = new ConcurrentLinkedQueue<String>();
    private static final Set<String> GATED_SEEN = ConcurrentHashMap.newKeySet();
    private static final java.util.Map<String, String> LAST_PROOF =
            new ConcurrentHashMap<String, String>();
    private static volatile String lastNote = "-";

    // ================= 开关/资格 =================

    static boolean enabled() {
        try {
            String v = System.getProperty("tb.playerArgGuard", "1");
            return !("0".equals(v) || "false".equalsIgnoreCase(v) || "off".equalsIgnoreCase(v));
        } catch (Throwable t) {
            return true;
        }
    }

    /** 引用/数组返回默认跳过（防 Item.use 等返回 null 造成 NPE）；仅显式 -Dtb.playerArgGuard.refs=1 才注入 ACONST_NULL。 */
    static boolean refsAllowed() {
        try {
            String v = System.getProperty("tb.playerArgGuard.refs", "0");
            return "1".equals(v) || "true".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 可守卫的声明参数类型（供测试/其它模块复用同一过滤口径）。 */
    static boolean isGuardableParamType(String descriptor) {
        return descriptor != null && GUARD_SET.contains(descriptor);
    }

    /**
     * 纯处理入口：返回注入后的新字节；null = 不改（已带闸/无被守卫方法/不符合资格/失败放行）。
     * 可重复调用（幂等）。
     */
    static byte[] process(AgentConfig cfg, ClassLoader loader, String className, ProtectionDomain pd,
                          byte[] bytes, boolean redefining) {
        try {
            if (!enabled()) {
                return null;
            }
            if (cfg == null || !cfg.enabled || cfg.safeMode) {
                return null;
            }
            if (!CounterLevel.atLeast(CounterLevel.NORMAL) || TierAlign.isObserve(cfg)) {
                return null;
            }
            if (className == null || bytes == null || bytes.length < 32) {
                return null;
            }
            if (className.startsWith("com/terminalbane/") || CallFix.isFrameworkClass(className)) {
                return null;
            }
            // 【20261227 热修】防御/恢复/守护类不注入“玩家参数闸”：这类方法被拦截会引发
            //   “别人保护我方玩家 → 我们把它拦掉 → 对方每 tick 重试”的巨额空转（本局 67 万次拦截）。
            //   判据只用通用语义词（类名含 guard/protect/restorer/defense/shield），不点名任何 mod；
            //   攻击类与物品/网络入口不在豁免范围，仍按原规则拦截。
            String simpleLower = className.substring(className.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            if (isDefensiveClass(simpleLower)) {
                DEFENSIVE_SKIPS.incrementAndGet();
                return null;
            }
            String lowerSlash = className.toLowerCase(Locale.ROOT);
            for (int i = 0; i < PLATFORM_PREFIXES.length; i++) {
                if (lowerSlash.startsWith(PLATFORM_PREFIXES[i])) {
                    return null;
                }
            }
            if (NeverTouch.isProtected(className, pd) || AllyMods.isAlly(className, pd)) {
                return null;
            }
            if (!(ClassOrigin.fromMods(pd) || ClassOrigin.fromWritable(pd))) {
                return null; // 只改第三方 mod 来源类（mods/ 或可写目录）
            }
            // 类加载器必须能解析 HookBridge（防 NoClassDefFoundError；隔离加载器/服务层跳过）
            if (!bridgeVisible(loader)) {
                return null;
            }
            // 幂等：已有本闸调用引用 ⇒ 不再重复注入
            if (FastScan.containsAscii(bytes, MARKER)) {
                return null;
            }
            // 廉价预筛：常量池里没有任何可守卫类型描述符 ⇒ 不可能有可守卫参数
            if (!maybeGuardable(bytes)) {
                return null;
            }
            // Mixin 模板类：处理器会被复制进目标类；模板本身不注入
            if (FastScan.containsAscii(bytes, "Lorg/spongepowered/asm/mixin/Mixin;")) {
                SKIPPED_CLASSES.incrementAndGet();
                return null;
            }
            ClassReader cr = new ClassReader(bytes);
            if ((cr.getAccess() & Opcodes.ACC_INTERFACE) != 0) {
                return null;
            }
            // 低于 Java 6（可能存在 JSR/RET；COMPUTE_FRAMES 会失败/改写语义）⇒ 跳过
            try {
                if (cr.readUnsignedShort(6) < Opcodes.V1_6) {
                    SKIPPED_CLASSES.incrementAndGet();
                    return null;
                }
            } catch (Throwable ignored) {
            }
            if (skipClass(cr, className, bytes)) {
                SKIPPED_CLASSES.incrementAndGet();
                return null;
            }
            final String slashName = className;
            final boolean refsOk = refsAllowed();
            final int[] methodsGuarded = new int[1];
            final List<String> methodNames = new ArrayList<String>();
            ClassWriter cw = new StableClassWriter(cr, ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS, loader);
            cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                 String signature, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                    if (mv == null) {
                        return null;
                    }
                    if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE | Opcodes.ACC_BRIDGE)) != 0) {
                        return mv;
                    }
                    if (name == null || desc == null || name.startsWith("<")) {
                        return mv;
                    }
                    if (skipMethodName(name) || skipDesc(desc)) {
                        return mv;
                    }
                    int rk = returnKind(desc);
                    if (rk == 5 && !refsOk) {
                        return mv; // 引用/数组返回默认跳过（防 NPE）
                    }
                    int[] slots = guardSlots(access, desc);
                    if (slots == null || slots.length == 0) {
                        return mv;
                    }
                    methodsGuarded[0]++;
                    if (methodNames.size() < 6) {
                        methodNames.add(name);
                    }
                    return new GuardMethodVisitor(mv, slots, rk);
                }
            }, 0);
            if (methodsGuarded[0] == 0) {
                SKIPPED_CLASSES.incrementAndGet();
                return null;
            }
            byte[] out = cw.toByteArray();
            if (out == null || Arrays.equals(out, bytes)) {
                return null;
            }
            int n = methodsGuarded[0];
            CLASSES.incrementAndGet();
            METHODS.addAndGet(n);
            String dot = slashName.replace('/', '.');
            String sample = dot + "#" + joinNames(methodNames);
            rememberSample(sample);
            lastNote = sample;
            recordGated(slashName, n);
            long ord = LOG_COUNT.incrementAndGet();
            if (ord <= LOG_LIMIT) {
                AgentLog.info("[玩家参数闸] " + sample + " ⇒ 入口短路 " + n + " 个方法（仅 void/原始类型返回；"
                        + "累计类=" + CLASSES.get() + " 方法=" + METHODS.get() + "）");
            } else if (ord == LOG_LIMIT + 1L) {
                AgentLog.info("[玩家参数闸] 后续明细折叠（计数见自检行 playerArgGuard=…）");
            }
            return out;
        } catch (Throwable t) {
            long n = ERRORS.incrementAndGet();
            if (n <= 5L) {
                AgentLog.warn("[玩家参数闸] 处理 " + (className == null ? "?" : className)
                        + " 失败（放行原字节，累计 " + n + "）：" + t);
            }
            AgentLog.count("silent:PlayerArgGuard");
            return null;
        }
    }

    private static boolean maybeGuardable(byte[] b) {
        for (int i = 0; i < GUARD_DESCS.length; i++) {
            if (FastScan.containsAscii(b, GUARD_DESCS[i])) {
                return true;
            }
        }
        return false;
    }

    // ================= 类/方法跳过判据 =================

    private static boolean skipClass(ClassReader cr, String className, byte[] bytes) {
        String slash = className;
        String simple = slash.substring(slash.lastIndexOf('/') + 1);
        if (skipTypeWords(simple.toLowerCase(Locale.ROOT))) {
            return true;
        }
        String sup = cr.getSuperName();
        if (sup != null) {
            String sl = sup.toLowerCase(Locale.ROOT);
            if (sl.startsWith("net/minecraft/client/renderer/") || sl.startsWith("net/minecraft/client/gui/")
                    || sl.startsWith("net/minecraft/client/model/")) {
                return true;
            }
            String ss = sl.substring(sl.lastIndexOf('/') + 1);
            if (skipTypeWords(ss)) {
                return true;
            }
        }
        String[] itfs = cr.getInterfaces();
        if (itfs != null) {
            for (int i = 0; i < itfs.length; i++) {
                String s = itfs[i];
                if (s == null) {
                    continue;
                }
                String sl = s.toLowerCase(Locale.ROOT);
                if (sl.startsWith("net/minecraft/client/renderer/") || sl.startsWith("net/minecraft/client/gui/")
                        || sl.startsWith("net/minecraft/client/model/")) {
                    return true;
                }
                if (skipTypeWords(sl.substring(sl.lastIndexOf('/') + 1))) {
                    return true;
                }
            }
        }
        // 注册类（DeferredRegister / RegisterEvent 引用）整类跳过
        if (FastScan.containsAscii(bytes, "DeferredRegister") || FastScan.containsAscii(bytes, "RegisterEvent")) {
            return true;
        }
        return false;
    }

    /** 类名/父类名/接口名的渲染、GUI、模型、注册、序列化/网络类跳过词。 */
    private static boolean skipTypeWords(String lowerSimple) {
        if (lowerSimple == null || lowerSimple.isEmpty()) {
            return false;
        }
        return lowerSimple.contains("render") || lowerSimple.contains("draw")
                || lowerSimple.contains("overlay") || lowerSimple.contains("gui")
                || lowerSimple.contains("hud") || lowerSimple.contains("screen")
                || lowerSimple.contains("tooltip") || lowerSimple.contains("font")
                || lowerSimple.contains("model")
                || lowerSimple.contains("registr") || lowerSimple.contains("register")
                || lowerSimple.contains("packet") || lowerSimple.contains("network")
                || lowerSimple.contains("nbt") || lowerSimple.contains("serializ")
                || lowerSimple.contains("serialis") || lowerSimple.contains("codec")
                || lowerSimple.contains("syncher") || lowerSimple.contains("synched");
    }

    /** 类名是否带“防御/恢复/守护”语义（通用词；不点名任何模组）。 */
    static boolean isDefensiveClass(String simpleLower) {
        if (simpleLower == null || simpleLower.isEmpty()) {
            return false;
        }
        return simpleLower.contains("guard") || simpleLower.contains("protect")
                || simpleLower.contains("restorer") || simpleLower.contains("defense")
                || simpleLower.contains("defence") || simpleLower.contains("shield");
    }

    private static boolean skipMethodName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        // Object 契约 / 枚举合成 / 合成访问器：无论参数是什么都不插（Map/Set 契约、反射桥）
        if (lower.equals("equals") || lower.equals("hashcode") || lower.equals("tostring")
                || lower.equals("clone") || lower.equals("compareto") || lower.equals("finalize")
                || lower.equals("values") || lower.equals("valueof") || lower.equals("$values")
                || lower.startsWith("access$") || lower.startsWith("getter$")
                || lower.startsWith("invoker$") || lower.startsWith("$deserializelambda")) {
            return true;
        }
        // 【20261225 性能/语义修复】索敌/列表查询不插闸：
        //   这些是只读查询：拦了既吃 CPU（每次反射+抓栈），又会把普通索敌打成 false/0。
        //   只保留对伤害/清除/传送/移除/换类等主动作的拦截（其方法名不含下列词）。
        //   判据仅用通用的行为/形状词，不按具体模组或私有方法名作豁免。
        if (lower.contains("targetconditions") || lower.contains("distanceto") || lower.contains("distancesqrto")
                || lower.contains("getenem") || lower.contains("getentitiesofthisclass")
                || lower.contains("entitylist")
                || lower.contains("canplaymusic") || lower.contains("canattack")
                || lower.contains("shouldattack") || lower.contains("gettarget")
                || (lower.contains("lambda$") && (lower.contains("enem") || lower.contains("entit")
                        || lower.contains("target") || lower.contains("player")))) {
            return true;
        }
        // 【20261227 热修】防御/恢复语义方法不插闸：它们本来就是保护/还原玩家状态，
        //   拦住只会让对方每 tick 重试，且与“玩家已受保护”这件事重复。仍保留对攻击/清除/传送/
        //   移除/换类等主动作方法的拦截。判据为通用语义词，不按具体模组/私有方法名。
        if (lower.startsWith("restore") || lower.startsWith("protect") || lower.startsWith("guard")
                || lower.startsWith("refresh") || lower.startsWith("normalize") || lower.startsWith("cleanse")
                || lower.startsWith("heal") || lower.contains("clearharmful")) {
            return true;
        }
        // 读取/查询/注册/生命周期/网络包/读写序列化/渲染 GUI 名：默认不插（降低 NPE/语义风险）
        String[] prefixes = {
                "get", "is", "has", "can", "should", "find", "lookup", "read", "load", "to", "from",
                "parse", "format", "encode", "decode", "serial", "write", "save", "register", "unregister",
                "render", "draw", "overlay", "gui", "hud", "screen", "send", "receive", "handle",
                "init", "setup", "onregister", "onsetup", "fmlcommonsetup", "fmlclientsetup", "onconstruct",
                "onload", "onadded", "onremoved", "starttracking", "stoptracking", "playerloggedin",
                "playerloggedout", "onplayerloggedin", "onplayerloggedout", "onloggingin", "onloggingout",
                "respawn", "restorefrom", "readadditionalsavedata", "addadditionalsavedata", "contains",
                "count", "size", "as", "of", "value"
        };
        for (int i = 0; i < prefixes.length; i++) {
            if (lower.startsWith(prefixes[i])) {
                return true;
            }
        }
        return lower.contains("serial") || lower.contains("nbt") || lower.contains("encode")
                || lower.contains("decode") || lower.contains("register") || lower.contains("packet")
                || lower.contains("network") || lower.contains("sync") || lower.contains("render")
                || lower.contains("tooltip") || lower.contains("font") || lower.contains("overlay")
                || lower.contains("gui") || lower.contains("hud") || lower.contains("screen")
                || lower.contains("save") || lower.contains("load") || lower.contains("read")
                || lower.contains("write");
    }

    /** 目标类加载器能否解析到 HookBridge（只做资源探测，不触发类加载）。 */
    private static boolean bridgeVisible(ClassLoader loader) {
        if (loader == null) {
            return false;
        }
        try {
            if (loader.getResource(BRIDGE + ".class") != null) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            BaneTransformer bt = TBAgent.TRANSFORMER;
            if (bt != null) {
                return bt.hookVisible(loader);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean skipDesc(String desc) {
        for (int i = 0; i < SERIAL_DESC_TOKENS.length; i++) {
            if (desc.contains(SERIAL_DESC_TOKENS[i])) {
                return true;
            }
        }
        return false;
    }

    /** 计算 guardable 参数所在本地槽；无则返回 null。 */
    private static int[] guardSlots(int access, String desc) {
        try {
            Type[] args = Type.getArgumentTypes(desc);
            if (args == null || args.length == 0) {
                return null;
            }
            boolean isStatic = (access & Opcodes.ACC_STATIC) != 0;
            int slot = isStatic ? 0 : 1;
            int[] tmp = new int[args.length];
            int n = 0;
            for (int i = 0; i < args.length; i++) {
                Type t = args[i];
                if (t != null && isGuardableParamType(t.getDescriptor())) {
                    tmp[n++] = slot;
                }
                if (t != null) {
                    slot += t.getSize();
                }
            }
            if (n == 0) {
                return null;
            }
            return Arrays.copyOf(tmp, n);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 返回类型种类：0=void 1=int系/boolean 2=long 3=float 4=double 5=引用/数组。 */
    private static int returnKind(String desc) {
        try {
            int p = desc.lastIndexOf(')');
            if (p < 0 || p + 1 >= desc.length()) {
                return 5;
            }
            char c = desc.charAt(p + 1);
            switch (c) {
                case 'V': return 0;
                case 'Z': case 'B': case 'C': case 'S': case 'I': return 1;
                case 'J': return 2;
                case 'F': return 3;
                case 'D': return 4;
                default: return 5;
            }
        } catch (Throwable t) {
            return 5;
        }
    }

    private static String joinNames(List<String> names) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (int i = 0; i < names.size(); i++) {
            if (n >= 6) {
                sb.append(",…");
                break;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            String s = names.get(i);
            sb.append(s == null ? "?" : s);
            n++;
        }
        return sb.toString();
    }

    private static void rememberSample(String s) {
        try {
            if (SAMPLES.size() < SAMPLE_MAX) {
                SAMPLES.add(s);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void recordGated(String slash, int n) {
        try {
            if (GATED_SEEN.add(slash) && GATED_ORDER.size() < GATED_MAX) {
                GATED_ORDER.add(slash);
            }
            if (LAST_PROOF.size() >= PROOF_MAX && !LAST_PROOF.containsKey(slash)) {
                LAST_PROOF.clear();
            }
            LAST_PROOF.put(slash, "玩家参数闸×" + n + "方法");
        } catch (Throwable ignored) {
        }
    }

    /** 最近被玩家参数闸处理过的类（斜杠名，去重；最新在后；最多 max 个）；供 ForeignCftDefense 重贴。 */
    static List<String> recentGuarded(int max) {
        List<String> all = new ArrayList<String>();
        try {
            for (String s : GATED_ORDER) {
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

    /** 最近一次我方输出的证明（玩家参数闸×N方法）；没处理过返回 null。 */
    static String lastProofFor(String slash) {
        try {
            return slash == null ? null : LAST_PROOF.get(slash);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 自检行片段。 */
    static String summaryLine() {
        StringBuilder sb = new StringBuilder();
        try {
            for (String s : SAMPLES) {
                if (sb.length() > 0) {
                    sb.append('、');
                }
                sb.append(s);
                if (sb.length() > 190) {
                    sb.append("…");
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        return "playerArgGuard=类" + CLASSES.get() + "/方法" + METHODS.get()
                + "/跳过类" + SKIPPED_CLASSES.get() + "/错误" + ERRORS.get()
                + "（样例：" + (sb.length() == 0 ? lastNote : sb.toString()) + "）";
    }

    // ================= ASM 注入 =================

    private static final class GuardMethodVisitor extends MethodVisitor {
        private final int[] slots;
        private final int retKind;

        GuardMethodVisitor(MethodVisitor mv, int[] slots, int retKind) {
            super(Opcodes.ASM9, mv);
            this.slots = slots;
            this.retKind = retKind;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            for (int i = 0; i < slots.length; i++) {
                Label next = new Label();
                super.visitVarInsn(Opcodes.ALOAD, slots[i]);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, HOOK, HOOK_DESC, false);
                super.visitJumpInsn(Opcodes.IFEQ, next);
                emitDefaultReturn();
                super.visitLabel(next);
            }
        }

        private void emitDefaultReturn() {
            switch (retKind) {
                case 0:
                    super.visitInsn(Opcodes.RETURN);
                    break;
                case 1:
                    super.visitInsn(Opcodes.ICONST_0);
                    super.visitInsn(Opcodes.IRETURN);
                    break;
                case 2:
                    super.visitInsn(Opcodes.LCONST_0);
                    super.visitInsn(Opcodes.LRETURN);
                    break;
                case 3:
                    super.visitInsn(Opcodes.FCONST_0);
                    super.visitInsn(Opcodes.FRETURN);
                    break;
                case 4:
                    super.visitInsn(Opcodes.DCONST_0);
                    super.visitInsn(Opcodes.DRETURN);
                    break;
                default:
                    super.visitInsn(Opcodes.ACONST_NULL);
                    super.visitInsn(Opcodes.ARETURN);
                    break;
            }
        }
    }
}
