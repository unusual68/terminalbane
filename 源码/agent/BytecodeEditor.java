package com.terminalbane.agent;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 极简类文件（.class）字节码修改器 —— 零依赖，避免和游戏里的 ASM 冲突。
 * <p>
 * 只做两件“硬”事（都工作在 **Mixin 之后、JVM 定义之前**，对手无任何手段拦截）：
 * <ol>
 *   <li><b>调用点替换</b>：把对手类里的 {@code System.exit(I)V} / {@code Runtime.halt(I)V} /
 *       {@code Runtime.exit(I)V} / {@code Thread.start()V} 的调用指令，直接改指到 mod 域 {@code com.terminalbane.core.HookBridge}
 *       （只追加常量池条目，指令长度不变 → StackMapTable 无需重算）。</li>
 *   <li><b>方法封印</b>：把对手的判定函数（isName / isDeath / isLifeLocked / isEntityFalling …）
 *       的 Code 整体重写为“返回默认值”（直线代码，无分支 → 可安全清空 StackMapTable）。</li>
 * </ol>
 * 其余一切原样保留（含原常量池索引，我们只追加、不改写）。
 */
public final class BytecodeEditor {

    /** 【修645】诊断用：已经打过调用栈的类（每个类只打一次，防刷屏）。 */
    private static final java.util.Set<String> STACK_DUMPED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 【修626-P】本轮（本线程）被"前缀规则"封印的方法名（供上层留痕）。 */
    private static final ThreadLocal<java.util.List<String>> SEALED626 =
            new ThreadLocal<java.util.List<String>>() {
                @Override
                protected java.util.List<String> initialValue() {
                    return new java.util.ArrayList<String>();
                }
            };

    /** 【修626-P】取出并清空本线程记录的前缀封印名单。 */
    public static java.util.List<String> takeSealed626() {
        java.util.List<String> out = SEALED626.get();
        java.util.List<String> copy = new java.util.ArrayList<String>(out);
        out.clear();
        return copy;
    }

    /** 【修626-K】方法封印判据：`名字`（精确）或 `前缀*`（前缀）两种写法。
     *  <p>为什么要有前缀：对手（幻想境界）用 Mixin 把取消逻辑注入**原版类**
     *  （`LivingEntity#m_6469_` 等），注入的 handler 方法名统一是 `yukari$…` ——
     *  精确名列不完，而 `yukari$*` 一行就能把它们在本类里全部封成"返回默认值"
     *  ⇒ 取消逻辑失效 ⇒ `hurt/die/remove/setHealth` 恢复原版语义。 */
    private static String sealByRule(AgentConfig cfg, String name) {
        try {
            if (cfg.sealMethods.contains(name)) {
                return "精确:" + name;
            }
            for (String s : cfg.sealMethods) {
                if (s != null && s.length() > 1 && s.endsWith("*")
                        && name.startsWith(s.substring(0, s.length() - 1))) {
                    // 【修626-P】命中前缀规则 ⇒ 返回规则原文，供调用方留痕
                    // 【修626-CS · 2026-10-12】★这里原来直接往 SEALED626 记账★ ⇒ 台账把"候选"当"已封"，
                    //   与 `YukariList.getTrackedBackup`（被 修626-CH 拦下、实际没封）并存时，
                    //   日志声称"封了 5 个"而真实只封了 4 个 —— 排查崩因时被误导。
                    //   现在只在**真的改写成功**处（sealMethod）记账。
                    return "前缀:" + s;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BytecodeEditor");
        }
        return null;
    }

    // access flags
    private static final int ACC_ABSTRACT = 0x0400;
    private static final int ACC_NATIVE = 0x0100;

    // 标签
    private static final int TAG_UTF8 = 1;
    private static final int TAG_CLASS = 7;
    private static final int TAG_METHODREF = 10;

    private static final String HOOKS = "com/terminalbane/core/HookBridge";
    /** 【第32轮修165】HookBridge 不可见时允许“就地哑火降级”的钩子名（绝不该在正常流程出现的危险调用；避免伤到正常类加载/初始化）。 */
    private static final java.util.Set<String> NEUTER_FALLBACK165 = new java.util.HashSet<String>(java.util.Arrays.asList(
            "exit", "halt", "runtimeExit", "exec", "execA", "pbStart", "nativeLoad", "nativeLoadLib",
            "processDestroy", "destroyForcibly"));

    private final byte[] data;
    private final AgentConfig cfg;
    private final String classSlash;

    /** 第28轮修18：作用于本类的「调用点修复」规则（可能为空）。 */
    private final List<CallFix> callFixes;

    // ============ 【第32轮修243 e1】多实参哑火失败 ⇒ 退回“整方法封印” ============
    /** 哑火塞不进的目标（"类斜杠名#方法名"）：由方法封印兜底（封方法体不受实参槽位限制）。 */
    static final java.util.Set<String> FALLBACK_SEAL =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    /** 已为它发过 retransform 的类（防重复补课）。 */
    private static final java.util.Set<String> FALLBACK_RETROFIT =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    /** 【修243 e1】补课：把新登记的"封印兜底目标"所在类 retransform 一遍（条目保留——未来 transform 还要按它封印）。 */
    static void drainFallbackSeals() {
        try {
            // 【车45V ·就绪门】装模期一律不做补课 retransform（含 BootQuiet 超时 fail-open 的窗口）。
            //   必须在登记 FALLBACK_RETROFIT **之前**返回：否则条目会被当成“已补课”而永久漏掉。
            //   未就绪就不登记 ⇒ 条目留在 FALLBACK_SEAL 里，就绪后由看门狗自然补课。
            if (!TBAgent.gameReadyConfirmed()) {
                return;
            }
            java.util.List<String> pending = new java.util.ArrayList<String>();
            for (String key : FALLBACK_SEAL) {
                int hash = key.indexOf('#');
                if (hash <= 0) {
                    continue;
                }
                String cls = key.substring(0, hash);
                if (FALLBACK_RETROFIT.add(cls)) {
                    pending.add(cls);
                }
            }
            if (!pending.isEmpty()) {
                TBAgent.retrofitClassesByNames(pending);
                AgentLog.detail("fixseal", "[修243 e1] 整方法封印兜底补课：类×" + pending.size());
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BytecodeEditor");
        }
    }

    /** 是否允许“调用点替换”（修5：false=只做方法封印；服务层/引导层类必须 false）。 */
    private final boolean allowHooks;
    /** 【修319】被 transform 的类的 ClassLoader（桥预检用；null = 不预检）。 */
    private final ClassLoader loader;
    /** 【修319】因预检未通过而不改写的调用点计数。 */
    private int precheckSkipped = 0;
    /** 【修319】当前调用点上下文（供 replace 里的桥预检用）。 */
    private String curOwner;
    private String curMethod;
    private String curDesc;

    /** allowHooks=false 时被跳过的调用点数量（用于汇总日志）。 */
    private int skippedHookCalls = 0;

    // ================= 【CR88b · 底层手段 A2】字段写重定向 =================
    //  A2 的语义：第三方类里对**我方配置字段**的写，不再直接落到字段上，而是走"白名单"——
    //  第三方没有白名单身份 ⇒ 直接丢弃；点名对手里的 Field.set* 反射写则改指 HookBridge 的写闸。
    //  只动第三方类；我方类（com/terminalbane/**）一个字节都不碰。

    /** 被我方配置字段写闸丢弃的直写次数（PUTSTATIC/PUTFIELD）。 */
    private static final java.util.concurrent.atomic.AtomicLong FIELD_WRITE_DROPPED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 改指 HookBridge 反射写闸的 Field.set* 调用点数。 */
    private static final java.util.concurrent.atomic.AtomicLong FIELD_REFLECT_GUARDED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【CR88c · A1】第三方读我方配置字段被改成默认值的次数。 */
    private static final java.util.concurrent.atomic.AtomicLong FIELD_READ_REDIRECTED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【CR88c · A1】永爱 FieldHandler.getField/setField 被改指真实读写的次数。 */
    private static final java.util.concurrent.atomic.AtomicLong FIELD_HANDLER_BRIDGED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【CR88e · A3/A4】读写探针：首次见到的“谁读/谁写我方开关”留一条台账（有界）。 */
    private static final java.util.Set<String> FIELD_READ_AUDIT =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<String> FIELD_WRITE_AUDIT =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final int FIELD_AUDIT_MAX = 64;

    /** 【CR88f · A-9】换局/重载时清空读写台账（否则长局里新对手的首次读写不再记）。 */
    public static void resetFieldAudit() {
        FIELD_READ_AUDIT.clear();
        FIELD_WRITE_AUDIT.clear();
    }

    /** 【CR88b/CR88c】自证行片段：读=默认值 / 真读=破永爱读重定向 / 写丢=直写丢弃 / 写桥=反射写改指。 */
    public static String fieldGuardSummary() {
        return "字段闸=读" + FIELD_READ_REDIRECTED.get()
                + "/真读" + FIELD_HANDLER_BRIDGED.get()
                + "/写丢" + FIELD_WRITE_DROPPED.get()
                + "/写桥" + FIELD_REFLECT_GUARDED.get();
    }

    // ==================================================================================
    // 【修628 · A1 补口】实体存储「引用被整体换掉」的拦截
    //
    // 病根（2026-10-27 逆向永爱之刃 2.6 的 EntityListProtectionTransformer 实证）：
    //   它在**字节码层**把 33 个原版字段的 GETFIELD → getField()、PUTFIELD → setField()，
    //   覆盖 ServerLevel.entityTickList / PersistentEntitySectionManager.visibleEntityStorage /
    //   EntityLookup.byId / byUuid / ChunkMap.entityMap / Entity.position / bb …
    //   ⇒ 对手**根本不调 EntityLookup.add()**（我们的 EntityLookupGuardMixin 拦的就是那个方法），
    //     而是直接 field = 代理对象 换引用 ⇒ 我们的 60 个方法级 mixin 当场形同虚设。
    //
    // 我们现在的短板：EntityListGuard 每 40 tick 比对 **一个** EntitySectionManager 字段引用 ——
    //   覆盖面差两个数量级，且是"事后回滚"（回滚窗口内对手已经得手）。
    //
    // 刀法（本类）：在**第三方类**的字节码里，对"写这些实体存储字段"的 PUTFIELD 就地丢弃
    //   （栈等价：POP2/POP + nop，3 字节等长，无需重算 StackMapTable）。
    //   判据 = **字段 owner + 字段名** 白名单（客观、不点名任何 mod）。
    //   ⚠ 不用"类名包含 Protected"这类名字判据 —— 那正是永爱自己的漏洞（它放行任何叫 *Protected* 的类）。
    //
    // 边界：只动第三方类；我方类与框架类一个字节都不碰（见 fieldStoreOn 的 classSlash 判定）。
    // ==================================================================================

    /** 实体存储关键字段：owner(斜杠) → 字段名集合。改这里等于改拦截面。 */
    private static final java.util.Map<String, java.util.Set<String>> ENTITY_STORE_FIELDS =
            new java.util.HashMap<String, java.util.Set<String>>();

    static {
        putStore("net/minecraft/server/level/ServerLevel", "f_143243_", "entityTickList", "f_143246_", "navigatingMobs");
        putStore("net/minecraft/client/multiplayer/ClientLevel", "f_171630_", "tickingEntities", "partEntities");
        putStore("net/minecraft/world/level/entity/TransientEntitySectionManager",
                "f_157637_", "entityStorage", "f_157638_", "sectionStorage",
                "f_157639_", "tickingChunks", "f_157636_", "callbacks");
        putStore("net/minecraft/world/level/entity/PersistentEntitySectionManager",
                "f_157494_", "visibleEntityStorage", "f_157495_", "sectionStorage",
                "f_157496_", "knownUuids", "f_157497_", "loadingInbox",
                "f_157498_", "callbacks", "f_157499_", "chunkVisibility");
        putStore("net/minecraft/world/level/entity/EntitySectionStorage", "f_156852_", "sections");
        putStore("net/minecraft/world/level/entity/EntityLookup", "f_156807_", "byId", "f_156808_", "byUuid");
        putStore("net/minecraft/world/level/entity/EntitySection", "f_156816_", "storage");
        putStore("net/minecraft/world/level/entity/LevelEntityGetterAdapter",
                "f_156883_", "visibleEntities", "f_156884_", "sectionStorage");
        putStore("net/minecraft/server/level/ChunkMap",
                "f_140164_", "entitiesInLevel", "f_140165_", "entityMap", "f_140166_", "playerMap");
        putStore("net/minecraft/world/level/chunk/ProtoChunk", "f_63238_", "entities");
        putStore("net/minecraft/server/level/PlayerMap", "f_143686_", "players");
        putStore("net/minecraft/server/MinecraftServer", "f_129744_", "levels");
        putStore("net/minecraft/world/entity/Entity",
                "f_19812_", "bb", "f_19809_", "position", "f_19804_", "deltaMovement",
                "f_19805_", "stuckSpeedMultiplier", "f_19846_", "chunkPosition", "f_19847_", "blockPosition");
    }

    private static void putStore(String owner, String... names) {
        java.util.Set<String> s = new java.util.HashSet<String>();
        for (String n : names) {
            s.add(n);
        }
        ENTITY_STORE_FIELDS.put(owner, s);
    }

    /**
     * 【修628】框架 / 原版 / JDK 类：它们写实体存储字段是**正常行为**（每 tick 都在写），绝不能拦。
     * <p>判据是**包名前缀**（客观、不点名任何 mod）；只拦"第三方 mod 类"。
     */
    private static boolean isFrameworkClass(String slash) {
        if (slash == null) {
            return true;
        }
        return slash.startsWith("net/minecraft/")
                || slash.startsWith("net/minecraftforge/")
                || slash.startsWith("cpw/mods/")
                || slash.startsWith("com/mojang/")
                || slash.startsWith("java/")
                || slash.startsWith("javax/")
                || slash.startsWith("jdk/")
                || slash.startsWith("sun/")
                || slash.startsWith("org/spongepowered/")
                || slash.startsWith("org/objectweb/")
                || slash.startsWith("io/netty/")
                || slash.startsWith("it/unimi/")
                || slash.startsWith("org/apache/")
                || slash.startsWith("org/lwjgl/")
                || slash.startsWith("com/google/")
                || slash.startsWith("org/slf4j/")
                || slash.startsWith("org/joml/");
    }

    /** 这个字段是不是"实体存储关键字段"（owner + 名字双判据）。 */
    private static boolean isEntityStoreField(String owner, String name) {
        if (owner == null || name == null) {
            return false;
        }
        java.util.Set<String> s = ENTITY_STORE_FIELDS.get(owner);
        return s != null && s.contains(name);
    }

    /** 【修628】被拦下的"换实体存储引用"次数。 */
    private static final java.util.concurrent.atomic.AtomicLong ENTITY_STORE_WRITE_DROPPED =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【修628】实体存储写丢弃台账（有界）。 */
    private static final java.util.Set<String> ENTITY_STORE_AUDIT =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final int ENTITY_STORE_AUDIT_MAX = 64;

    /** 【修628】清台账（换局时调用）。 */
    public static void resetEntityStoreAudit() {
        ENTITY_STORE_AUDIT.clear();
    }

    /** 【修628】自证行片段。 */
    public static String entityStoreSummary() {
        return "实体存储写丢=" + ENTITY_STORE_WRITE_DROPPED.get();
    }

    /** 兼容旧调用名（CR88b 的 TBAgent 行曾用 fieldWriteSummary）。 */
    public static String fieldWriteSummary() {
        return fieldGuardSummary();
    }

    /** 我方配置类（这些类的静态布尔/数值字段就是"开关本体"）。 */
    private static boolean isProtectedConfigOwner(String owner) {
        return "com/terminalbane/agent/AgentConfig".equals(owner)
                || "com/terminalbane/core/BaneConfig".equals(owner);
    }

    /** 【CR88c · A1】永爱那套 FieldHandler（`core/hook/FieldHandler`）的 owner 判据。 */
    private static boolean isYongaiFieldHandler(String owner) {
        return owner != null && owner.endsWith("/FieldHandler")
                && (owner.contains("wzz") || owner.contains("forever_love_sword"));
    }

    /** 【CR88c · A1】按字段描述符给"默认值"指令（1 字节）。 */
    private static byte defaultOpcode(String desc) {
        if (desc == null) {
            return (byte) 0x01; // aconst_null
        }
        if ("Z".equals(desc) || "B".equals(desc) || "C".equals(desc) || "S".equals(desc) || "I".equals(desc)) {
            return (byte) 0x03; // iconst_0
        }
        if ("J".equals(desc)) {
            return (byte) 0x09; // lconst_0
        }
        if ("F".equals(desc)) {
            return (byte) 0x0B; // fconst_0
        }
        if ("D".equals(desc)) {
            return (byte) 0x0E; // dconst_0
        }
        return (byte) 0x01; // aconst_null
    }

    /** 字段描述符是否占两个栈槽（long/double）。 */
    private static boolean cat2(String desc) {
        return "J".equals(desc) || "D".equals(desc);
    }

    /** 【CR88b · A2】反射写闸的桥方法表：Field.setX(...) → HookBridge.fwFieldSetX(Field, ...)。 */
    private static String[] fieldSetterBridge(String name, String desc) {
        if (name == null || desc == null) {
            return null;
        }
        if ("set".equals(name) && "(Ljava/lang/Object;Ljava/lang/Object;)V".equals(desc)) {
            return new String[]{"fwFieldSet", "(Ljava/lang/reflect/Field;Ljava/lang/Object;Ljava/lang/Object;)V"};
        }
        if ("setBoolean".equals(name) && "(Ljava/lang/Object;Z)V".equals(desc)) {
            return new String[]{"fwFieldSetBoolean", "(Ljava/lang/reflect/Field;Ljava/lang/Object;Z)V"};
        }
        if ("setInt".equals(name) && "(Ljava/lang/Object;I)V".equals(desc)) {
            return new String[]{"fwFieldSetInt", "(Ljava/lang/reflect/Field;Ljava/lang/Object;I)V"};
        }
        if ("setLong".equals(name) && "(Ljava/lang/Object;J)V".equals(desc)) {
            return new String[]{"fwFieldSetLong", "(Ljava/lang/reflect/Field;Ljava/lang/Object;J)V"};
        }
        if ("setFloat".equals(name) && "(Ljava/lang/Object;F)V".equals(desc)) {
            return new String[]{"fwFieldSetFloat", "(Ljava/lang/reflect/Field;Ljava/lang/Object;F)V"};
        }
        if ("setDouble".equals(name) && "(Ljava/lang/Object;D)V".equals(desc)) {
            return new String[]{"fwFieldSetDouble", "(Ljava/lang/reflect/Field;Ljava/lang/Object;D)V"};
        }
        if ("setShort".equals(name) && "(Ljava/lang/Object;S)V".equals(desc)) {
            return new String[]{"fwFieldSetShort", "(Ljava/lang/reflect/Field;Ljava/lang/Object;S)V"};
        }
        if ("setByte".equals(name) && "(Ljava/lang/Object;B)V".equals(desc)) {
            return new String[]{"fwFieldSetByte", "(Ljava/lang/reflect/Field;Ljava/lang/Object;B)V"};
        }
        if ("setChar".equals(name) && "(Ljava/lang/Object;C)V".equals(desc)) {
            return new String[]{"fwFieldSetChar", "(Ljava/lang/reflect/Field;Ljava/lang/Object;C)V"};
        }
        return null;
    }

    /** 【修348-W14】invokedynamic 出现次数（跨类累计；只用于可观测）。 */
    private static final java.util.concurrent.atomic.AtomicInteger INDY_SEEN =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 【修348-W14】动态调用点累计（可视面 / 台账用）。 */
    public static int indySeen() {
        return INDY_SEEN.get();
    }

    /** 【修349-W14】该字节码是否含 invokedynamic（常量池 tag18）——独立轻量扫描（**只读**，不改字节码）。
     *  <p>用途：让「够不着调用点的类」变成**可拦截** —— 形状判据命中时，若本类还含 invokedynamic，
     *  说明连调用点层都拦不住它 ⇒ 日志加权标注（可选整类封印，见 {@code AgentConfig.indyHardSeal}）。
     */
    public static boolean hasIndy(byte[] data) {
        try {
            if (data == null || data.length < 16) {
                return false;
            }
            int pos = 8;
            int cpCount = LoopBreaker.u2(data, pos);
            pos += 2;
            for (int i = 1; i < cpCount; i++) {
                int tag = data[pos] & 0xFF;
                pos++;
                switch (tag) {
                    case 1: { // Utf8
                        int len = LoopBreaker.u2(data, pos);
                        pos += 2 + len;
                        break;
                    }
                    case 7:  // Class
                    case 8:  // String
                    case 16: // MethodType
                    case 19: // Module
                    case 20: // Package
                        pos += 2;
                        break;
                    case 15: // MethodHandle
                        pos += 3;
                        break;
                    case 18: // ★ InvokeDynamic
                        return true;
                    case 17: // Dynamic
                        pos += 4;
                        break;
                    case 3:  // Integer
                    case 4:  // Float
                    case 9:  // Fieldref
                    case 10: // Methodref
                    case 11: // InterfaceMethodref
                    case 12: // NameAndType
                        pos += 4;
                        break;
                    case 5:  // Long
                    case 6:  // Double
                        pos += 8;
                        break;
                    default:
                        return false; // 未知 tag ⇒ 保守放弃（不改判据）
                }
            }
        } catch (Throwable t) {
            return false;
        }
        return false;
    }

    /** 修18：命中并改写的调用点计数（key=owner.method|动作）。 */
    private final Map<String, Integer> fixHits = new java.util.LinkedHashMap<String, Integer>();

    // 解析出的结构
    private int minor;
    private int major;
    private int origCpCount;                  // 原 constant_pool_count
    private final List<byte[]> origCpRaw = new ArrayList<byte[]>(); // 下标 = 原 cp 索引；null = long/double 的第二槽
    private final Map<Integer, int[]> cpMeta = new HashMap<Integer, int[]>(); // tag, a, b（解析用，简化）
    private final Map<Integer, String> cpUtf8 = new HashMap<Integer, String>();
    private int access;
    private int thisClass;
    private int superClass;
    private int[] interfaces;
    private List<Member> fields = new ArrayList<Member>();
    private List<Member> methods = new ArrayList<Member>();
    private List<Attr> classAttrs = new ArrayList<Attr>();
    private boolean modified = false;

    // 追加的常量池条目（索引从 origCpCount 起）
    private final List<byte[]> pendingCp = new ArrayList<byte[]>();
    private final Map<String, Integer> pendingIndex = new HashMap<String, Integer>();

    private BytecodeEditor(byte[] data, AgentConfig cfg, String classSlash, boolean allowHooks, List<CallFix> callFixes,
                           ClassLoader loader) {
        this.data = data;
        this.cfg = cfg;
        this.classSlash = classSlash;
        this.allowHooks = allowHooks;
        this.callFixes = (callFixes == null) ? java.util.Collections.<CallFix>emptyList() : callFixes;
        this.loader = loader;
    }

    /** 主入口：返回修改后的字节码；未做任何修改时返回 null（调用方保留原字节）。 */
    public static byte[] process(byte[] data, AgentConfig cfg, String classSlash) {
        return process(data, cfg, classSlash, true);
    }

    /**
     * 主入口（第28轮修5）：allowHooks=false 时**只做方法封印 + 栈等价的字段读写指令改写**，
     * 跳过需要 HookBridge 的“调用点替换”（字段读写闸不依赖桥，3 字节原地改，仍允许）。
     * （目标类所在加载器看不到 mod 域 HookBridge 时必须如此 —— 否则运行到被改写的调用点
     * 会 NoClassDefFoundError；第28轮修3 在 pig2mod 服务层类上实测踩中）。
     */
    public static byte[] process(byte[] data, AgentConfig cfg, String classSlash, boolean allowHooks) {
        return process(data, cfg, classSlash, allowHooks, null);
    }

    /**
     * 主入口（第28轮修18）：额外带上「调用点修复」规则（可作用于原版类等任何类 ——
     * NEUTER 动作是堆栈等价的原地改写，不需要 HookBridge，所以不受 allowHooks 闸门限制）。
     */
    public static byte[] process(byte[] data, AgentConfig cfg, String classSlash, boolean allowHooks,
                                 List<CallFix> callFixes) {
        return process(data, cfg, classSlash, allowHooks, callFixes, null);
    }

    /**
     * 【修319】带 ClassLoader 的主入口：桥替换前做**预检**——
     * 能证明“运行时可解析到原方法”才替换；证明不了就**不替换**（保留原调用 = 原版行为），
     * 从根上消灭“桥了但没兑 ⇒ 原逻辑被丢弃”。{@code loader == null} ⇒ 不预检（维持旧行为）。
     */
    public static byte[] process(byte[] data, AgentConfig cfg, String classSlash, boolean allowHooks,
                                 List<CallFix> callFixes, ClassLoader loader) {
        if (data == null || data.length < 16) {
            return null;
        }
        try {
            BytecodeEditor ed = new BytecodeEditor(data, cfg, classSlash, allowHooks, callFixes, loader);
            return ed.run();
        } catch (Throwable t) {
            AgentLog.error("字节码处理失败（跳过 " + classSlash + "）", t);
            return null;
        }
    }

    private byte[] run() throws Exception {
        Cursor c = new Cursor(data);
        if (c.u4() != 0xCAFEBABEL) {
            return null;
        }
        minor = c.u2();
        major = c.u2();
        origCpCount = c.u2();
        cpRawInit();
        for (int i = 1; i < origCpCount; i++) {
            int tag = c.u1();
            int start = c.pos - 1;
            switch (tag) {
                case 1: { // Utf8
                    int len = c.u2();
                    c.skip(len);
                    break;
                }
                case 3: // Integer
                case 4: // Float
                    c.skip(4);
                    break;
                case 5: // Long
                case 6: // Double
                    c.skip(8);
                    i++; // 占两槽
                    break;
                case 7: // Class
                case 8: // String
                    cpMeta.put(i, new int[]{tag, c.u2()});
                    break;
                case 9:  // Fieldref
                case 10: // Methodref
                case 11: // InterfaceMethodref
                case 12: // NameAndType
                case 17: // Dynamic
                case 18: // InvokeDynamic
                    cpMeta.put(i, new int[]{tag, c.u2(), c.u2()});
                    // 【修348-W14】动态调用点计数：invokedynamic 的调用目标是**运行期**由 bootstrap 方法决定的
                    //  ⇒ 桥的「调用点替换」只做 invokevirtual/interface/static/special，**够不着**它（JVM 规范限制）。
                    //  这里只做**可观测**（计数＋节流日志），不动任何字节码。
                    if (tag == 18) {
                        int n348 = INDY_SEEN.incrementAndGet();
                        // 【车45BJ ·修554】开关 indyCallsiteLog=false ⇒ 只累计计数，不再打日志（审计静默）
                        AgentConfig cfg348 = TBAgent.CFG;
                        if ((cfg348 == null || cfg348.indyCallsiteLog)
                                && (n348 <= 5 || n348 % 200 == 0)) { // 【修375】50→200：实机单局 49 条 → 约 13 条
                            AgentLog.info("[修348-W14 动态调用点] " + (classSlash == null ? "?" : classSlash)
                                    + " 含 invokedynamic（累计第 " + n348 + " 处）⇒ 该调用点静态替换够不着"
                                    + "（靠形状封印 / 行为面判据兜底）");
                        }
                    }
                    break;
                case 15: // MethodHandle
                    cpMeta.put(i, new int[]{tag, c.u1(), c.u2()});
                    break;
                case 16: // MethodType
                case 19: // Module
                case 20: // Package
                    cpMeta.put(i, new int[]{tag, c.u2()});
                    break;
                default:
                    throw new IllegalStateException("未知常量池 tag " + tag + " @ " + i);
            }
            byte[] raw = slice(data, start, c.pos);
            origCpRaw.set(i, raw);
            if (tag == TAG_UTF8) {
                String s;
                try {
                    s = new String(raw, 3, raw.length - 3, "UTF-8");
                } catch (Exception e) {
                    s = "";
                }
                cpUtf8.put(i, s);
            }
        }

        access = c.u2();
        thisClass = c.u2();
        superClass = c.u2();
        int ic = c.u2();
        interfaces = new int[ic];
        for (int i = 0; i < ic; i++) {
            interfaces[i] = c.u2();
        }
        int fc = c.u2();
        for (int i = 0; i < fc; i++) {
            fields.add(readMember(c));
        }
        int mc = c.u2();
        for (int i = 0; i < mc; i++) {
            methods.add(readMember(c));
        }
        int ac = c.u2();
        for (int i = 0; i < ac; i++) {
            classAttrs.add(readAttr(c));
        }

        // ==== 逐方法处理 ====
        for (Member m : methods) {
            processMethod(m);
        }

        if (skippedHookCalls > 0) {
            AgentLog.detail("skipReplace", "调用点替换已跳过：" + classSlash.replace("/", ".") + " x" + skippedHookCalls
                    + "（该类加载器看不到 HookBridge —— 服务层/引导层类，跳掉防崩）"); // 【第32轮修208】折叠
        }
        // 第28轮修18：调用点修复汇总（每类一行，避免刷屏）
        for (Map.Entry<String, Integer> e : fixHits.entrySet()) {
            AgentLog.detail("fix", "调用点修复：" + classSlash.replace("/", ".") + " : " + e.getKey()
                    + " x" + e.getValue().intValue()); // 【第32轮修208】折叠
        }

        if (!modified) {
            return null;
        }
        return serialize();
    }

    private void cpRawInit() {
        for (int i = 0; i < origCpCount; i++) {
            origCpRaw.add(null);
        }
    }

    private Member readMember(Cursor c) {
        Member m = new Member();
        m.access = c.u2();
        m.nameIdx = c.u2();
        m.descIdx = c.u2();
        int ac = c.u2();
        for (int i = 0; i < ac; i++) {
            m.attrs.add(readAttr(c));
        }
        return m;
    }

    private Attr readAttr(Cursor c) {
        Attr a = new Attr();
        a.nameIdx = c.u2();
        int len = (int) c.u4();
        a.content = slice(data, c.pos, c.pos + len);
        c.skip(len);
        return a;
    }

    // ================= 方法处理 =================

    private void processMethod(Member m) {
        String name = utf8(m.nameIdx);
        String desc = utf8(m.descIdx);
        if (name == null || desc == null) {
            return;
        }
        // 【修 · 2026-10-20】★容器协议方法绝不封印★
        //   实机事故：幻想境界把 EntitySection 的内部存储换成 ProxyClassInstanceMultiMap，
        //   我方把它当“注入 handler”结构全返回 ⇒ add/addAll/remove/... 恒返回默认值
        //   ⇒ 所有实体/玩家进不了分区 ⇒ ChunkMap 不追踪 ⇒ 服务端不发区块（看不见方块、走不动）。
        //   容器类的集合协议方法（add/remove/put/clear/...）是**数据面**，不是“拦截逻辑”，
        //   封了就等于把世界的容器变成砖。这里一刀切：容器协议方法只审计、不改写。
        // 容器类的 lambda$* 是数据面实现（例：ProxyMapForByClass.lambda$put$0 = !shouldBlockRemoval），
        // 封成 false 会让 put 的 filter 把**所有实体**过滤掉 ⇒ 同样断追踪。容器 lambda 一并否决。
        // 【2026-10-20 收口】最终判据改为**纯方法名**：不再依赖“直接父类是不是容器”。
        //   实机教训：ProxyConcurrentHashMap 的 forEach、ProxyList 的 equals、以及
        //   “自定义基类 → ArrayList”的子类，原判据都漏；只要走到封印写入点就会把数据面打成砖。
        //   现在 add/remove/put/clear/forEach/equals/hashCode/lambda$… 在**任何类**里都只审计、不改写。
        final boolean containerProto = dataPlane626(name);

        // 1) 调用点替换（构造器也处理：System.exit 可能写在那里）
        if (cfg.exitGuard || cfg.threadBlock || cfg.threadMark || cfg.techMaster
                || cfg.fieldWriteGuard || cfg.fieldReadGuard || !callFixes.isEmpty()) { // 修5：allowHooks=false 时也扫描（登记跳过数）
            for (Attr a : m.attrs) {
                if ("Code".equals(attrName(a))) {
                    patchCalls(m, a, name, desc);
                }
            }
        }

        // 2) 方法封印（不碰 <init>/<clinit>，不碰 abstract/native）
        if ((m.access & (ACC_ABSTRACT | ACC_NATIVE)) == 0 && !name.startsWith("<")) {
            // 【第32轮修243 e1】“哑火失败退回封印”目标在这里兑现（目标在本类且方法表顺序不巧时，
            // 由 drainFallbackSeals 的补课 retransform 兑现 —— 已知边界，见修243 记忆）。
            // 【修626-K · 2026-10-11】封印判据支持 `前缀*`：对手用 Mixin 把 handler 注入到**原版类**里
            //   （实证：幻想境界的 handler 全部叫 `yukari$xxx`，住在 LivingEntity/Entity/Mob 里），
            //   靠精确名列表不现实 ⇒ 支持 `yukari$*` 这种前缀写法（详见 sealByRule）。
            // 【修626-CS】via = "这个方法是被哪条规则选中的"（只用于**真实改写**后的留痕）
            String via = null;
            String ruleHit = sealByRule(cfg, name);
            // 【CR87g 第一层】**真值 getter 结构封印**：
            //   healthtestentity 这类靶子的真值是 `float protected$getProtectedHealth()`；
            //   把它的方法体封成 `fconst_0; freturn`，等于让它的 getHealth/isAlive/isDeadOrDying
            //   自己读到的就是 0 —— 不依赖对方 mixin priority，也不依赖我们改 LivingEntity。
            //   判据只认**精确方法名 + ()F**，不写 mod 名；只在第三方类上生效（hostAllowed626 会再核）。
            if (ruleHit == null && "protected$getProtectedHealth".equals(name) && "()F".equals(desc)) {
                ruleHit = "结构:真值getter";
            }
            // ★唯一"原版宿主"判据（【审查 P0-2】：ruleHit / 兜底 / 全返回 / mixin-handler **四条路都必须 AND 它**）★
            //   放行条件：不是原版宿主 / 显式开了 vanillaHostSeal / 被点名 / **是学到的对手**（伪装进原版命名空间的 mod）。
            boolean foeClass626 = OpponentJars.matches(classSlash);
            boolean hostAllowed626 = !isVanillaHostSlash(classSlash)
                    || cfg.vanillaHostSeal
                    || namedByConfig(cfg, classSlash)
                    || foeClass626;
            if (ruleHit != null && !hostAllowed626) {
                AgentLog.detail("hostGateSkip", "前缀规则命中但原版宿主默认不封（vanillaHostSeal=false）⇒ 跳过："
                        + classSlash.replace('/', '.') + "#" + name + desc + "（规则=" + ruleHit + "）");
                ruleHit = null;
            }
            // 【接手轮 · 2026-10-17 · 实机】★前缀规则也必须尊重"原版宿主"开关★
            //   事故：配置写了 `vanillaHostSeal=false`（语义＝不碰原版宿主），但 `[修626-P 前缀封印]`
            //   仍在 `Entity`/`LivingEntity` 上落封印 —— 因为 `sealByRule` 这条路**没检查**宿主开关。
            //   后果：改写"已被 Mixin 注入的宿主"产出非法字节（VerifyError 否决，白干）、
            //   并把内容 mod(omnimobs) 的静态初始化弄坏（登录 NPE）。
            boolean fbSeal = FALLBACK_SEAL.contains(classSlash + "#" + name);
            if (fbSeal && (!hostAllowed626
                    || (!foeClass626 && cfg.mixinSealNeedsAttribution && !referencesOpponent(name, desc)))) {
                // 【接手轮 · 2026-10-17 · 实机事故②】★"兜底封印"也必须验明归属★
                //   事故：调用点哑火失败 ⇒ 登记整方法封印 ⇒ 把某个内容 mod 在 `MinecraftServer` 里的
                //   `handler$zbe000$onInit` 整段封了 ⇒ 它的服务端初始化断掉 ⇒ 玩家登录被踢
                //   （`NullPointerException … EntityDataAccessor` at ServerLoginPacketListenerImpl）。
                //   上一轮的归属校验只加在"mixin 处理器封印"那条路上 ⇒ 这条漏了（实测混过一局，跳过数=0）。
                fbSeal = false;
                AgentLog.detail("fallbackSkip", "兜底封印跳过（归属不明）："
                        + classSlash.replace('/', '.') + "#" + name + desc);
            }
            boolean seal = ruleHit != null || fbSeal;
            if (ruleHit != null) {
                via = ruleHit;
            } else if (seal) {
                via = "兜底:哑火失败";
            }
            if (!seal && NameMatch.isNamedClass(cfg, classSlash)) {
                // 【审查 P1-5】统一判据（原来这里用原始 contains ⇒ 点号条目永不命中）
                seal = true;
                via = "整类:";
                // 【修644 诊断】到底是谁让 NameMatch 命中的？把实际条目打出来
                //   （本局定因：sealClasses 配置里只有 1 条，却有 17 个实体类走 via="整类:"，
                //    必须知道命中的是哪一条，否则永远只能猜）
                try {
                    String hitEntry = NameMatch.firstNamedEntry(cfg, classSlash);
                    // 【修645】**第一次**命中时把调用栈打出来 —— 这是定位"谁把 193 条塞进 sealClasses"的唯一可靠办法。
                    //   修644 只打了"命中哪一条"，但实机那 193 条是**运行时累积**的（本机加载配置只有 7 条），
                    //   光知道条目名还是不知道是谁加的。每个类只打一次，量很小。
                    AgentLog.warn("[修644 整类封印来源] " + classSlash.replace('/', '.')
                            + " ← sealClasses 条目 [" + hitEntry + "]（共 " + cfg.sealClasses.size() + " 条）");
                    if (STACK_DUMPED.add(classSlash) && STACK_DUMPED.size() <= 40) {
                        StringBuilder sb645 = new StringBuilder();
                        StackTraceElement[] st645 = new Throwable().getStackTrace();
                        for (int i645 = 0; i645 < st645.length && i645 < 14; i645++) {
                            sb645.append(" ← ").append(st645[i645].getClassName()).append('.').append(st645[i645].getMethodName());
                        }
                        AgentLog.warn("[修645 谁加的] " + classSlash.replace('/', '.') + sb645);
                    }
                } catch (Throwable ignored) {
                    /* 允许：诊断失败不影响封印本身 */
                }
            }
            if (!seal && NameMatch.isNamedMethod(cfg, classSlash, name)) {
                // 第28轮修13：精确封印 "类#方法"（统一判据；点号/斜杠都认）
                seal = true;
                via = "点名:";
            }
            // 【第32轮修91】结构全返回（学 ArcaneVortex 的 AllReturnPatch；收窄版：只打白名单类、只打 void/boolean、
            // 跳过初始化/注册/刷怪/掉落/配置类关键词方法）
            if (!seal && hostAllowed626 && cfg.allReturnStructural && !cfg.structuralTargets.isEmpty()) {
                for (String t : cfg.structuralTargets) {
                    if (t.length() == 0 || !classSlash.contains(t)) {
                        continue;
                    }
                    String ret0 = returnType(desc);
                    if ("V".equals(ret0) || "Z".equals(ret0)) {
                        String ln = name.toLowerCase(java.util.Locale.ROOT);
                        boolean critical = ln.contains("init") || ln.contains("register") || ln.contains("creative")
                                || ln.contains("spawn") || ln.contains("loot") || ln.contains("config");
                        if (containerProto) {
                            AgentLog.detail("containerSealSkip", "结构全返回跳过（容器协议方法，防容器变砖）："
                                    + classSlash.replace('/', '.') + "#" + name + desc);
                        } else if (!critical) {
                            seal = true;
                            via = "全返回:" + t;   // 【审查 P2-11】必须填 via，否则不进 SEALED626 台账
                            AgentLog.throttled("allReturn:" + classSlash + "#" + name,
                                    "结构全返回：" + classSlash.replace('/', '.') + "#" + name + desc + " → 恒返回默认值");
                        }
                    }
                    break;
                }
            }
            // 第31轮修55：**封印第三方 mixin 处理器方法体**（不受实参槽位限制）
            // 【车45CL ·修566】点名范围：与调用点哑火同口径 —— 只有落在点名范围内的 handler 才封印方法体
            //（背景：同名病根，封印方法体等于把内容 mod 的注入逻辑整段拔掉）
            boolean ownerOk626 = !cfg.mixinSealNeedsAttribution || referencesOpponent(name, desc);
            if (!seal && !hostAllowed626 && cfg.mixinGuard && cfg.mixinSeal && isThirdPartyMixinHandler(name)) {
                AgentLog.detail("hostGateSkip", "原版宿主 handler 跳过封印（默认保守）："
                        + classSlash.replace('/', '.') + "#" + name + desc);
            }
            if (!seal && !ownerOk626 && cfg.mixinGuard && cfg.mixinSeal && isThirdPartyMixinHandler(name)) {
                // 【接手轮 · 2026-10-17 · 实机事故】归属不明 ⇒ **不动手**（宁少封一个）
                AgentLog.detail("mixinSealSkip", "handler 归属不明，跳过封印："
                        + classSlash.replace('/', '.') + "#" + name + desc);
            }
            if (!seal && cfg.mixinGuard && cfg.mixinSeal && isThirdPartyMixinHandler(name)
                    && ownerOk626
                    && hostAllowed626
                    && cfg.mixinGuardHit(name)) {
                seal = true;
                via = "mixin:";   // 【审查 P2-11】同上：填 via 才进台账
                AgentLog.detail("sealMixin",
                        "mixin封印（方法体）：" + classSlash.replace('/', '.') + "#" + name + desc
                                + " → 恒返回默认值（它的注入逻辑等于没执行）"); // 【第32轮修208】折叠
            }
            // 【第32轮修159】永爱“类还原器”封印：restore 链入口 → 恒返回默认值
            //（它在加载完成/命令里用 ClassBytecodeRestorer + WzzNative redefineClass 还原被改的类；封掉 = 空转）
            if (!seal && cfg.restorerSeal && isRestorerSeal(name)) {
                seal = true;
                via = "还原器:";   // 【审查 P1-11】填 via 才进 SEALED626 台账/审计/指纹
                AgentLog.detail("restorerSeal",
                        "还原器封印（方法体）：" + classSlash.replace('/', '.') + "#" + name + desc + " → 恒返回默认值（永爱的类还原链空转）"); // 【第32轮修208】折叠
            }
            // 【修273 顺带】外来方法封杀（只限我方类）：运行期注入方法点名封死
            //（实锤三次现身：callGetFov×2 类、m_172993_×InventoryGuard；我方源码从不用 SRG/桥接命名，
            // Mixin 合法生成方法 handler$/accessor$/lambda$ 不在判据里不会误伤）。
            if (!seal && cfg.sealForeignNames && classSlash.startsWith("com/terminalbane/") && isForeignName(name)) {
                seal = true;
                via = "外来方法:";
                AgentLog.warn("[修273 外来方法封杀] " + classSlash.replace('/', '.') + "#" + name + desc
                        + " → 恒返回默认值（疑似运行期注入方法，jar 里根本没有）");
            }
            // 第31轮修58/59：**封印第三方 mod 的“每 tick 回调 / 服务端每 tick 工作方法”**
            // 【车45CO ·修568】点名范围：只封印**点名目标**的每 tick 回调
            //（旧行为会把内容 mod / 友军的 TickEvent 回调也一起封 ⇒ 它们的每 tick 逻辑静默失效）
            if (!seal && cfg.modTickSeal && cfg.drillCovers(classSlash) && !classAllowlisted(cfg.modTickSealAllow)
                    && (desc.contains("net/minecraftforge/event/TickEvent") || isServerTickLike(m, desc))) {
                seal = true;
                via = "每tick:";
                AgentLog.detail("tickSeal",
                        "tick封印（每 tick 回调）：" + classSlash.replace('/', '.') + "#" + name + desc
                                + " → 恒返回默认值（不再每 tick 执行）"); // 【第32轮修208】折叠
            }
            // 【第32轮修234】**伪仪器封印**：第三方类自己实现 Instrumentation 时，把它的“仪器方法”封成恒返回默认值。
            // 它正是想用自造的 Instrumentation 去 addTransformer/defineClass 来绕开“仪器面封锁”，这里把路封死。
            if (!seal && cfg.pseudoInstrSeal && isInstrumentMethod(name)
                    && BaneTransformer.isPseudoInstrument(classSlash)) {
                seal = true;
                via = "伪仪器:";
                AgentLog.detail("pseudoInstr",
                        "伪仪器封印（方法体）：" + classSlash.replace('/', '.') + "#" + name + desc
                                + " → 恒返回默认值（自造仪器绕不过我们的仪器面封锁）");
            }
            // 【修642 · 2026-10-28】★实体类护栏 —— 所有封印路径的**唯一汇合点**★
            //   事故（本轮实机 10-28 18:27 局）：141 个实体类被整类封印 ⇒ ①生物放出来看不见
            //   ②/say @e 搜不到（/forge entity list 能搜到）③剑左右键打不死。
            //   修639 已定过一次因，但只给「修330 清实体链」**一条路**加了判据；
            //   本轮统计真正的主凶是**修626-AM 指纹追封（114 条 / 52 个实体类）**，修639 完全没覆盖
            //   ⇒ 账本 L-11 的复发：同一道防护只写在一条路上。
            //   所以这次不补路：上面 9 处 `seal = true` 全部汇合到下面这一个判断，
            //   在这里拦一次 = 覆盖全部自动判据 + 点名 + 前缀 + 兜底。
            //   ★显式点名（用户/配置）放行★：这条护栏治的是"自动判据把实体类误判成对手"，
            //     不是"不许手动封一个实体类"。判据过宽会连用户意图一起挡掉（实测把 TestSelfHarm 判红）。
            boolean namedByUser642 = NameMatch.isNamedClass(cfg, classSlash);
            // 【修644 诊断】护栏每次判定都留痕（含"放行"的理由），否则"没打日志"分不清是
            //   「seal=false 根本没走到」还是「走了但判为非实体」。本局就卡在这个二义性上。
            if (seal && EntityGuard.traceEnabled()) {
                AgentLog.info("[修644 护栏判定] " + classSlash.replace('/', '.') + "#" + name
                        + " seal=true namedByUser=" + namedByUser642
                        + " isEntity=" + EntityGuard.isEntityBytes(data, loader)
                        + " injected=" + EntityGuard.isInjectedMethodName(name)
                        + " ⇒ " + (EntityGuard.allowClassSeal(classSlash, data, loader, namedByUser642, name) ? "放行" : "拦下"));
            }
            if (seal && !EntityGuard.allowClassSeal(classSlash, data, loader, namedByUser642, name)) {
                seal = false;
                via = null;
                SealShield.noteKept(classSlash, name, desc, "实体类本身 ⇒ 拒绝整类封印（修642 护栏）");
            }
            // 【修626-BF】★禁封名单★：初始化/注册类方法（defineSynchedData / createAttributes /
            //   setHealth / 构造器 …）**绝不封印** —— 封了就是"实体半成品进世界"，一召唤就崩。
            // 【修626-BK · 4】方法级裁决统一走决策中心（禁封名单 + 引用封印例外都在里面）
            boolean sealed626bf = false;
            if (seal) {
                InterventionPolicy.Decision md = InterventionPolicy.decideMethod(cfg, classSlash, name, desc);
                if (md.act == InterventionPolicy.Act.SEAL) {
                    sealed626bf = true;
                } else {
                    SealShield.noteKept(classSlash, name, desc, md.why);
                }
            }
            // 【修 · 2026-10-20】同一票否决贯穿“前缀/兜底/mixin handler”全部路径：
            //   容器协议方法写入 = 容器变砖 ⇒ 只审计、不封。
            if (sealed626bf && containerProto) {
                sealed626bf = false;
                via = null;
                AgentLog.detail("containerSealSkip", "容器协议方法不封印（否则容器变砖）："
                        + classSlash.replace('/', '.') + "#" + name + desc);
            }
            if (sealed626bf) {
                // 【修372】★封印层硬性质：绝不向第三方 / 框架代码送出 null★
                //   封印语义 = 方法体改成「恒返回默认值」；对**返回引用类型**（L… / […）的方法，
                //   "默认值" 就是 null ⇒ 调用者（对手自己的代码 / Forge 注册流程 / 渲染回调）拿到 null 后 NPE
                //   ⇒ 事件分发不吞异常 ⇒ 整局崩。2026-09-25 四连崩全部是这一种：
                //     ① ItemInit 注册 null ⇒ Can't add null-object；
                //     ② MetapotentFlashfurEntity.applyAttributes() null ⇒ 属性注册 NPE；
                //     ③ FlashfurModel.createBodyLayer() null ⇒ 层定义 NPE（Rendering overlay）；
                //     ④ EntityUtil 被封 ⇒ MetaBeamRender.entityList=null ⇒ 渲染帧 NPE（已进世界仍崩）。
                //   ⇒ 只哑火 **void / 基本类型返回** 的方法（动作、判断照样掐得住），引用返回的方法**原样保留**。
                //   逃生舱：JVM 参数 -Dtb.sealRefReturns=1（默认 0）恢复旧的"引用也返 null"行为。
                String ret372 = returnType(desc);
                // 【修626-BU】与 InterventionPolicy 同源 bug：这里原来也是 equals("L") ⇒ 恒 false ✗
            boolean refReturn372 = ret372 != null && (ret372.startsWith("L") || ret372.startsWith("["));
                // 【修626-BH · 3】点名对手例外：允许封"引用返回"方法（历史崩溃都出在原版/框架类上）
                if (refReturn372 && SEAL_NO_REF_RETURN && !RefSeal.allowRefReturns(cfg, classSlash)) {   // 【修626-BU】恢复有效判断（此前写成 if(false&&) 是死代码 ✗）
                    AgentLog.detail("sealNoRef",
                            "跳过封印（引用类型返回，避免送出 null）：" + classSlash.replace('/', '.') + "#" + name + desc);
                } else {
                    for (Attr a : m.attrs) {
                        if ("Code".equals(attrName(a))) {
                            sealMethod(m, a, name, desc, via);
                        }
                    }
                }
            }
        }
    }

    /**
     * 【第32轮修234】是不是 `java.lang.instrument.Instrumentation` 的“仪器方法名”。
     * <p>纯方法名判据（不含类名/包名）：只在“伪仪器”类里才生效，所以不会误伤普通类的同名方法。
     */
/** 【修273】外来方法名判据（只用于我方类）：SRG 中间名 m_数字_ / func_数字_ 或实锤注入名 callGetFov。
     *  Mixin 合法生成 handler$/accessor$/lambda$ 不在判据里，不会误伤。 */
    static boolean isForeignName(String name) {
        if (name == null || name.length() < 4) {
            return false;
        }
        if ("callGetFov".equals(name)) {
            return true;
        }
        if (name.startsWith("m_") || name.startsWith("func_")) {
            int i = name.startsWith("m_") ? 2 : 5;
            if (i >= name.length() || !Character.isDigit(name.charAt(i))) {
                return false;
            }
            while (i < name.length() && Character.isDigit(name.charAt(i))) {
                i++;
            }
            return i < name.length() && name.charAt(i) == '_';
        }
        return false;
    }

    private static boolean isInstrumentMethod(String name) {
        if (name == null) {
            return false;
        }
        return "addTransformer".equals(name) || "removeTransformer".equals(name)
                || "retransformClasses".equals(name) || "redefineClasses".equals(name)
                || "defineClass".equals(name) || "appendToBootstrapClassLoaderSearch".equals(name)
                || "appendToSystemClassLoaderSearch".equals(name) || "setNativeMethodPrefix".equals(name);
    }

    /** 扫描指令流，替换危险调用。 */
    private void patchCalls(Member m, Attr codeAttr, String name, String desc) {
        Code code = Code.parse(codeAttr.content);
        if (code == null) {
            return;
        }
        byte[] b = code.code;
        // 【CR88h】解析异常时"整方法回滚"用的原件：本方法直接改 code.code，
        // 半途 break 会留下"前半段调用点已改、后半段原样"的方法（语义不一致，日志只打 fixHits 也看不出）。
        final byte[] bOriginal = b.clone();
        // 【车45CO ·修568】攻击面机制的“点名范围”门（每方法算一次：类名命中点名目标，或本方法字节里有点名 token）
        final boolean drillScoped = cfg != null
                && (cfg.drillCovers(classSlash) || cfg.drillCoversBytes(b));
        final boolean bridgeOk = cfg != null && cfg.bridgeGuards && drillScoped;
        final boolean techOk = cfg != null && cfg.techMaster && drillScoped;
        // 【CR88b · A2】字段写闸：只对第三方类生效（我方类一个字节都不碰）。
        final boolean fieldWriteOn = cfg != null && cfg.fieldWriteGuard
                && classSlash != null && !classSlash.startsWith("com/terminalbane/");
        // 【CR88c · A1】字段读闸：同样只对第三方类生效。
        final boolean fieldReadOn = cfg != null && cfg.fieldReadGuard
                && classSlash != null && !classSlash.startsWith("com/terminalbane/");
        // 【修635 · 2026-10-28】★A1 自伤：跳过**我方自己的 mixin handler**★
        //   我方 mixin 注入进原版类后，handler 名形如 handler$<hash>$terminalbane$xxx；
        //   它读 BaneConfig.xxx 是在判「这个功能开没开」，被 A1 改成 iconst_0 等于**把守卫自己关掉**。
        //   实证（10-27 18:47 局 actions.log 39 条 fieldRead，全部命中 ← net.minecraft.* 宿主类）：
        //     PacketGuardMixin(packetGuard) / ClientDirectGateMixin(hudRescue) /
        //     LivingEntityHealthGateMixin(dataWriteGuard,hmbAttackCompat) /
        //     LivingWardMixin(voidDescent,wardDeathGuard) / TeleportGuardMixin / KickGuardMixin /
        //     InventoryGuardMixin / ParticleGuardMixin / SynchedEntityDataGuardMixin …
        //   判据只认 Mixin 生成名的 modid 段（$terminalbane$），不认任何类名白名单。
        final boolean ourHandler635 = name != null && name.contains("$terminalbane$");
        // 【修628 · A1 补口】实体存储写闸：第三方类里"换实体存储引用"的 PUTFIELD 就地丢弃。
        //   与上面两个闸的差别：判据是 **字段 owner+名字**（原版字段），不是"写我方配置"。
        //   仍然只对第三方类生效 —— 原版/Forge/JDK 自己要写这些字段是正常的。
        final boolean fieldStoreOn = cfg != null && cfg.entityStoreWriteGuard
                && classSlash != null && !classSlash.startsWith("com/terminalbane/")
                && !isFrameworkClass(classSlash);
        // 反射写闸只对**点名对手**生效（避免把全世界的 Field.set 都包一层桥）；
        // 直写丢弃则按"是否写我方配置字段"结构判定，不受点名限制。
        // 【CR88f · A-7】用 drillScoped（含字节 token）而不是只看类名：对手把 helper 移出点名范围时仍能命中。
        final boolean fieldReflectScope = drillScoped;
        // 【第32轮修105】预筛字段规则（没有字段规则就不扫字段指令，零开销）
        java.util.List<CallFix> fieldList = null;
        try {
            if (cfg != null && cfg.callFixes != null) {
                for (CallFix f : cfg.callFixes) {
                    if (f != null && f.isField && f.usable()) {
                        if (fieldList == null) {
                            fieldList = new java.util.ArrayList<CallFix>();
                        }
                        fieldList.add(f);
                    }
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BytecodeEditor");
        }
        boolean changed = false;
        int i = 0;
        while (i < b.length) {
            if (i + 2 > b.length) {
                break; // 收尾不足：停止扫描，但保留已完成的替换（曾误用 return 导致全部白干）
            }
            int op = b[i] & 0xFF;
            int opLen = instrLen(b, i);
            if (opLen <= 0 || i + opLen > b.length) {
                // 【CR88h】解析异常 ⇒ **整方法回滚**，不留"改一半"的方法。
                // 原实现直接 break，前半段已替换的调用点留在字节码里、后半段是原样 ⇒
                // 同一个方法里两套语义，且 fixHits 汇总看不出异常。
                System.arraycopy(bOriginal, 0, b, 0, b.length);
                AgentLog.count("patchCalls:rollback");
                return;
            }
            if (op == 0xB8 || op == 0xB6 || op == 0xB7 || op == 0xB9) { // invokestatic / invokevirtual / invokespecial / invokeinterface
                int idx = u2(b, i + 1);
                int[] ref = cpMeta.get(idx);
                if (ref != null && (ref[0] == 10 || ref[0] == 11)) {
                    String owner = className(ref[1]);
                    String mname = utf8(nameAndTypeName(ref[2]));
                    String mdesc = utf8(nameAndTypeDesc(ref[2]));
                    // 【修319】记录当前调用点上下文（replace 里的桥预检要用）
                    curOwner = owner;
                    curMethod = mname;
                    curDesc = mdesc;
                    if (owner != null && mname != null) {
                        // ===== 第31轮修57：handler 的“方法体封印”已覆盖，就不再尝试“调用点哑火” =====
                        // 背景：修51 的调用点哑火是**原地等长替换（只能塞 3 字节）**，遇到实参多的 handler
                        //（如 `preventSetPosRaw(DDDCallbackInfo)V` = 5 槽）必然失败，于是日志刷一堆
                        //“调用点哑火失败（实参槽位过多，塞不进 3 字节）”——而修55 已经把**方法体**改成
                        //“恒返回默认值”，效果已经达到 ⇒ 这里直接跳过，日志干净、也不浪费扫描。
                        // 【第32轮修212】修209“3段式也跳过”有隐患：若封印未落地（部分类 retransform 漏网），
                        // 等于“调用点哑火 + 方法体封印”两道防线全空（实测混沌凋零保活复活、Duplicate 洪水、杀不死）。
                        // ⇒ 恢复“仅 4 段式跳过”；3 段式继续走调用点哑火兜底（封印依然生效，双保险）。
                        if (cfg.mixinGuard && cfg.mixinSeal && isThirdPartyMixinHandler(mname)
                                && cfg.mixinGuardHit(mname) // 【车45CL ·修566】点名范围（与封印口径一致）
                                && mname.split("\\$").length >= 4
                                && owner.equals(classSlash)) {
                            AgentLog.detail("skip",
                                    "调用点哑火：跳过 " + mname + "（此类的 handler 方法体已由“mixin封印”处理）"); // 【第32轮修208】折叠
                            i += opLen;
                            continue;
                        }
                        // 第28轮修18：调用点修复（可作用于原版类）——优先于下面那些“对手前缀内的守卫替换”。
                        CallFix hitFix = matchFix(owner, mname, mdesc);
                        if (hitFix != null) {
                            changed = applyFix(b, i, op, hitFix, owner, mname, mdesc) || changed;
                        } else if (fieldReadOn && allowHooks && drillScoped && op == 0xB8
                                && isYongaiFieldHandler(owner)
                                && "getField".equals(mname)
                                && "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;".equals(mdesc)) {
                            // 【CR88c · A1】破永爱的字段读重定向：FieldHandler.getField → 真实字段直读。
                            // 它的 handler 会返回 ProtectedNonNullList/空值等伪装；我们直接读真字段。
                            changed = replace(b, i, "fwRealGet",
                                    "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                                    "永爱 FieldHandler.getField → HookBridge.fwRealGet", op) || changed;
                            if (changed) {
                                FIELD_HANDLER_BRIDGED.incrementAndGet();
                            }
                        } else if (fieldReadOn && allowHooks && drillScoped && op == 0xB8
                                && isYongaiFieldHandler(owner)
                                && "setField".equals(mname)
                                && "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/Object;)V".equals(mdesc)) {
                            // 【CR88c · A2 补强】它的 setField 也走同一套字段缓存；改指写闸：
                            // 写我方字段拒绝、其它字段原样转调。
                            boolean realSet = replace(b, i, "fwRealSet",
                                    "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/Object;)V",
                                    "永爱 FieldHandler.setField → HookBridge.fwRealSet", op);
                            if (realSet) {
                                FIELD_HANDLER_BRIDGED.incrementAndGet();
                            }
                            changed = realSet || changed;
                        } else if (fieldWriteOn && allowHooks && op == 0xB6
                                && "java/lang/reflect/Field".equals(owner)
                                && fieldReflectScope && fieldSetterBridge(mname, mdesc) != null) {
                            // 【CR88b · A2】点名对手里的反射写：Field.setX → HookBridge.fwFieldSetX
                            //（receiver 顺位变首参，栈等价；桥内只拦"写我方 com.terminalbane.* 字段"，
                            //  其它字段原样转调 Field.setX，不影响对手自己的反射逻辑）
                            String[] br = fieldSetterBridge(mname, mdesc);
                            boolean bridged = replace(b, i, br[0], br[1],
                                    "Field." + mname + " → HookBridge." + br[0], op);
                            if (bridged) {
                                FIELD_REFLECT_GUARDED.incrementAndGet();
                            }
                            changed = bridged || changed;
                        } else if (cfg.vanillaThirdPartyNeuter && classSlash.startsWith("net/minecraft/")
                                && TBAgent.gameReadyConfirmed()
                                && owner.indexOf('[') < 0 && owner.indexOf(';') < 0 && owner.indexOf('.') < 0
                                && OwnerWhitelist.isForeignOwner(owner)) {
                            // 【修308】原版类里出现「非白名单 owner」的调用点 ⇒ **coremod 注入痕**（原版字节本不会引用第三方）
                            // ⇒ 复用 NEUTER 管线原地哑火（堆栈等价；不需要 HookBridge）。
                            // 诚实边界：只改“调用点”，不改原版方法结构 ⇒ 安全可逆；单类超 8 处只记账（防判据写宽）。
                            changed = neuterForeignCall(b, i, op, owner, mname, mdesc) || changed;
                        } else if (bridgeOk && op == 0xB6
                                && "net/minecraft/world/level/entity/EntityLookup".equals(owner)
                                && ("m_156814_".equals(mname) || "add".equals(mname))
                                && "(Lnet/minecraft/world/level/entity/EntityAccess;)V".equals(mdesc)) {
                            // 【修314-B 试点①】实体表插入闸门：调用点 → mod 桥 HookBridge.tbEntityAdd
                            //（receiver 顺位变首参，栈等价；桥内做条件判断并反射调原方法）
                            changed = replace(b, i, "tbEntityAdd", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                                    "EntityLookup.add → HookBridge.tbEntityAdd", op) || changed;
                        } else if (bridgeOk && op == 0xB6
                                && "net/minecraft/util/ClassInstanceMultiMap".equals(owner)
                                && "add".equals(mname)
                                && "(Ljava/lang/Object;)Z".equals(mdesc)) {
                            // 【修314-B 试点②】多值索引插入闸门：调用点 → mod 桥 HookBridge.tbMultiMapAdd
                            changed = replace(b, i, "tbMultiMapAdd", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                                    "ClassInstanceMultiMap.add → HookBridge.tbMultiMapAdd", op) || changed;
                        } else if (bridgeOk && op == 0xB6
                                && ("net/minecraft/server/level/ServerLevel".equals(owner)
                                    || "net/minecraft/world/level/Level".equals(owner))
                                && ("m_7967_".equals(mname) || "addFreshEntity".equals(mname))
                                && "(Lnet/minecraft/world/entity/Entity;)Z".equals(mdesc)) {
                            // 【修315①】实体入世界正门（addFreshEntity）：调用点 → HookBridge.tbFreshAdd
                            //（拒收 = 返回 false，等价于“没加进世界”；桥内判据 = Suppressor.shouldReject）
                            changed = replace(b, i, "tbFreshAdd", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                                    "ServerLevel.addFreshEntity → HookBridge.tbFreshAdd", op) || changed;
                        } else if (bridgeOk && op == 0xB6
                                && ("net/minecraft/server/level/ServerLevel".equals(owner)
                                    || "net/minecraft/world/level/Level".equals(owner))
                                && ("m_143334_".equals(mname) || "addEntity".equals(mname))
                                && "(Lnet/minecraft/world/entity/Entity;)V".equals(mdesc)) {
                            // 【修315②】实体底层加入入口（m_143334_）：调用点 → HookBridge.tbLevelAdd
                            changed = replace(b, i, "tbLevelAdd", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                                    "ServerLevel.m_143334_ → HookBridge.tbLevelAdd", op) || changed;
                        } else if (bridgeOk && op == 0xB6
                                && "net/minecraft/world/level/entity/EntitySection".equals(owner)
                                && ("m_188346_".equals(mname) || "add".equals(mname))
                                && "(Lnet/minecraft/world/level/entity/EntityAccess;)V".equals(mdesc)) {
                            // 【修315③】空间分区插入（EntitySection.add）：调用点 → HookBridge.tbSectionAdd
                            changed = replace(b, i, "tbSectionAdd", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                                    "EntitySection.add → HookBridge.tbSectionAdd", op) || changed;
                        } else if (bridgeOk && op == 0xB6
                                && "net/minecraft/world/level/entity/EntityTickList".equals(owner)
                                && ("m_156908_".equals(mname) || "add".equals(mname))
                                && "(Lnet/minecraft/world/entity/Entity;)V".equals(mdesc)) {
                            // 【修315④】tick 表插入（EntityTickList.add）：调用点 → HookBridge.tbTickAdd
                            changed = replace(b, i, "tbTickAdd", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                                    "EntityTickList.add → HookBridge.tbTickAdd", op) || changed;
                        } else if (bridgeOk && op == 0xB6
                                && "net/minecraft/world/level/entity/PersistentEntitySectionManager".equals(owner)
                                && "addNewEntityWithoutEvent".equals(mname)
                                && "(Lnet/minecraft/world/level/entity/EntityAccess;)Z".equals(mdesc)) {
                            // 【修315⑤】实体管理器 Forge 旁路（addNewEntityWithoutEvent）：调用点 → 桥
                            changed = replace(b, i, "tbManagerAddBypass", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                                    "EntityManager.addNewEntityWithoutEvent → HookBridge.tbManagerAddBypass", op) || changed;
                        } else if (bridgeOk && op == 0xB6
                                && "net/minecraft/world/level/entity/PersistentEntitySectionManager".equals(owner)
                                && ("m_157538_".equals(mname) || "addNewEntity".equals(mname))
                                && "(Lnet/minecraft/world/level/entity/EntityAccess;Z)Z".equals(mdesc)) {
                            // 【修315⑥】实体管理器正门（m_157538_）：调用点 → 桥
                            changed = replace(b, i, "tbManagerAdd", "(Ljava/lang/Object;Ljava/lang/Object;Z)Z",
                                    "EntityManager.m_157538_ → HookBridge.tbManagerAdd", op) || changed;
                        } else if (bridgeOk && op == 0xB6
                                && "net/minecraft/world/entity/Entity".equals(owner)
                                && ("m_142467_".equals(mname) || "setRemoved".equals(mname))
                                && "(Lnet/minecraft/world/entity/Entity$RemovalReason;)V".equals(mdesc)) {
                            // 【修316①】存在抹除汇合点（setRemoved）：调用点 → HookBridge.tbSetRemoved
                            //（判据含调用栈：RemoveGuard.shouldGuardWithStack；拒收 = 不调原方法 ⇒ 实体不进移除态）
                            changed = replace(b, i, "tbSetRemoved", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                                    "Entity.setRemoved → HookBridge.tbSetRemoved", op) || changed;
                        } else if (bridgeOk && op == 0xB6
                                && "net/minecraft/world/level/entity/PersistentEntitySectionManager".equals(owner)
                                && ("m_157533_".equals(mname) || "removeEntity".equals(mname))
                                && "(Lnet/minecraft/world/level/entity/EntityAccess;)Z".equals(mdesc)) {
                            // 【修316②】移除正门（removeEntity）：调用点 → HookBridge.tbRemoveEntity（拒收 ⇒ 返回 false）
                            changed = replace(b, i, "tbRemoveEntity", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                                    "EntityManager.removeEntity → HookBridge.tbRemoveEntity", op) || changed;
                        } else if (bridgeOk && op == 0xB6
                                && "net/minecraft/world/level/entity/EntityLookup".equals(owner)
                                && ("m_156822_".equals(mname) || "remove".equals(mname))
                                && "(Lnet/minecraft/world/level/entity/EntityAccess;)V".equals(mdesc)) {
                            // 【修316③】实体表移除（EntityLookup.remove）：调用点 → HookBridge.tbLookupRemove（拒收 ⇒ 不调原方法）
                            changed = replace(b, i, "tbLookupRemove", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                                    "EntityLookup.remove → HookBridge.tbLookupRemove", op) || changed;
                        } else if (bridgeOk && op == 0xB9
                                && "net/minecraft/world/level/entity/LevelCallback".equals(owner)
                                && ("m_141983_".equals(mname) || "onTrackingEnd".equals(mname))
                                && "(Ljava/lang/Object;)V".equals(mdesc)) {
                            // 【修317】实体回调（LevelCallback.m_141983_）：调用点是 **invokeinterface**（5 字节）
                            // ⇒ 走 replace() 的 0xB9 等长分支；拒收 = 不调原回调（我方目标不被摘）
                            changed = replace(b, i, "tbCallbackEnd", "(Ljava/lang/Object;Ljava/lang/Object;)V",
                                    "LevelCallback.m_141983_ → HookBridge.tbCallbackEnd", op) || changed;
                        } else if (cfg.exitGuard && op == 0xB8 && "java/lang/System".equals(owner)
                                && "exit".equals(mname) && "(I)V".equals(mdesc)) {
                            changed = replace(b, i, "exit", "(I)V", "System.exit → Hooks.exit", op) || changed;
                        } else if (cfg.exitGuard && op == 0xB6 && "java/lang/Runtime".equals(owner)
                                && "halt".equals(mname) && "(I)V".equals(mdesc)) {
                            changed = replace(b, i, "halt", "(Ljava/lang/Runtime;I)V", "Runtime.halt → Hooks.halt", op) || changed;
                        } else if (cfg.exitGuard && op == 0xB6 && "java/lang/Runtime".equals(owner)
                                && "exit".equals(mname) && "(I)V".equals(mdesc)) {
                            changed = replace(b, i, "runtimeExit", "(Ljava/lang/Runtime;I)V", "Runtime.exit → Hooks.runtimeExit", op) || changed;
                        } else if ((cfg.threadBlock || cfg.threadMark) && op == 0xB6
                                && isThreadStartCall(owner)
                                && !isThreadSafeHost(classSlash)
                                && "start".equals(mname) && "()V".equals(mdesc)) {
                            changed = replace(b, i, "start", "(Ljava/lang/Thread;)V", "Thread.start → Hooks.start", op) || changed;
                        } else if (techOk && cfg.guardNative && op == 0xB8
                                && "java/lang/System".equals(owner) && "load".equals(mname) && "(Ljava/lang/String;)V".equals(mdesc)) {
                            changed = replace(b, i, "nativeLoad", "(Ljava/lang/String;)V", "System.load → Hooks.nativeLoad", op) || changed;
                        } else if (techOk && cfg.guardNative && op == 0xB8
                                && "java/lang/System".equals(owner) && "loadLibrary".equals(mname) && "(Ljava/lang/String;)V".equals(mdesc)) {
                            changed = replace(b, i, "nativeLoadLib", "(Ljava/lang/String;)V", "System.loadLibrary → Hooks.nativeLoadLib", op) || changed;
                        } else if (techOk && cfg.guardNative && op == 0xB6
                                && "java/lang/Runtime".equals(owner) && "exec".equals(mname) && "(Ljava/lang/String;)Ljava/lang/Process;".equals(mdesc)) {
                            changed = replace(b, i, "exec", "(Ljava/lang/Runtime;Ljava/lang/String;)Ljava/lang/Process;", "Runtime.exec → Hooks.exec", op) || changed;
                        } else if (techOk && cfg.guardNative && op == 0xB6
                                && "java/lang/Runtime".equals(owner) && "exec".equals(mname) && "([Ljava/lang/String;)Ljava/lang/Process;".equals(mdesc)) {
                            changed = replace(b, i, "execA", "(Ljava/lang/Runtime;[Ljava/lang/String;)Ljava/lang/Process;", "Runtime.exec[] → Hooks.execA", op) || changed;
                        } else if (techOk && cfg.guardNative && op == 0xB6
                                && "java/lang/ProcessBuilder".equals(owner) && "start".equals(mname) && "()Ljava/lang/Process;".equals(mdesc)) {
                            changed = replace(b, i, "pbStart", "(Ljava/lang/ProcessBuilder;)Ljava/lang/Process;", "ProcessBuilder.start → Hooks.pbStart", op) || changed;
                        } else if (techOk && cfg.guardClassLoader && op == 0xB6
                                && "java/lang/Thread".equals(owner) && "setContextClassLoader".equals(mname) && "(Ljava/lang/ClassLoader;)V".equals(mdesc)) {
                            changed = replace(b, i, "setTCCL", "(Ljava/lang/Thread;Ljava/lang/ClassLoader;)V", "Thread.setContextClassLoader → Hooks.setTCCL", op) || changed;
                        } else if (techOk && cfg.guardUnsafe && op == 0xB8
                                && "java/lang/Class".equals(owner) && "forName".equals(mname) && "(Ljava/lang/String;)Ljava/lang/Class;".equals(mdesc)) {
                            changed = replace(b, i, "forName", "(Ljava/lang/String;)Ljava/lang/Class;", "Class.forName → Hooks.forName", op) || changed;
                        } else if (techOk && cfg.guardUnsafe && op == 0xB8
                                && "java/lang/Class".equals(owner) && "forName".equals(mname) && "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;".equals(mdesc)) {
                            changed = replace(b, i, "forName3", "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;", "Class.forName3 → Hooks.forName3", op) || changed;
                        } else if (techOk && cfg.guardAsm && op == 0xB6
                                && "java/lang/invoke/MethodHandles$Lookup".equals(owner) && "defineClass".equals(mname) && "([B)Ljava/lang/Class;".equals(mdesc)) {
                            changed = replace(b, i, "lookupDefine", "(Ljava/lang/Object;[B)Ljava/lang/Class;", "Lookup.defineClass → Hooks.lookupDefine", op) || changed;
                        } else if (techOk && cfg.guardNative && op == 0xB6
                                && "java/io/File".equals(owner) && "delete".equals(mname) && "()Z".equals(mdesc)) {
                            changed = replace(b, i, "fileDelete", "(Ljava/io/File;)Z", "File.delete → Hooks.fileDelete", op) || changed;
                        } else if (techOk && cfg.guardNative && op == 0xB6
                                && "java/io/File".equals(owner) && "deleteOnExit".equals(mname) && "()V".equals(mdesc)) {
                            changed = replace(b, i, "deleteOnExit", "(Ljava/io/File;)V", "File.deleteOnExit → Hooks.deleteOnExit", op) || changed;
                        } else if (techOk && cfg.guardNative && op == 0xB8
                                && "java/lang/System".equals(owner) && "setProperty".equals(mname) && "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;".equals(mdesc)) {
                            changed = replace(b, i, "setProperty", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", "System.setProperty → Hooks.setProperty", op) || changed;
                        } else if (techOk && cfg.guardNative && op == 0xB8
                                && "java/lang/System".equals(owner) && "clearProperty".equals(mname) && "(Ljava/lang/String;)Ljava/lang/String;".equals(mdesc)) {
                            changed = replace(b, i, "clearProperty", "(Ljava/lang/String;)Ljava/lang/String;", "System.clearProperty → Hooks.clearProperty", op) || changed;
                        } else if (techOk && cfg.guardNative && op == 0xB6
                                && "java/lang/Process".equals(owner) && "destroy".equals(mname) && "()V".equals(mdesc)) {
                            changed = replace(b, i, "processDestroy", "(Ljava/lang/Process;)V", "Process.destroy → Hooks.processDestroy", op) || changed;
                        } else if (techOk && cfg.guardNative && op == 0xB6
                                && "java/lang/Process".equals(owner) && "destroyForcibly".equals(mname) && "()Ljava/lang/Process;".equals(mdesc)) {
                            changed = replace(b, i, "destroyForcibly", "(Ljava/lang/Process;)Ljava/lang/Process;", "Process.destroyForcibly → Hooks.destroyForcibly", op) || changed;
                        }
                    }
                }
            }
            // 【第32轮修105】字段哑火：第三方类的 GETSTATIC（如 Unsafe.theUnsafe）→ aconst_null;nop;nop
            // （3 字节等长、栈效果相同：都往栈顶压一个引用 ⇒ 无需重算 StackMapTable）
            if (op == 0xB2 && fieldList != null) {
                try {
                    int fidx = u2(b, i + 1);
                    int[] fref = cpMeta.get(fidx);
                    if (fref != null && fref[0] == 9) { // 9 = Fieldref
                        String fowner = className(fref[1]);
                        String fname = utf8(nameAndTypeName(fref[2]));
                        String fdesc = utf8(nameAndTypeDesc(fref[2]));
                        if (fowner != null && fname != null) {
                            CallFix fhit = matchFieldFix(fieldList, fowner, fname, fdesc);
                            if (fhit != null) {
                                // 【CR88h】不能恒写 aconst_null：desc=I/J/D/F 时 GETSTATIC 原本压的是
                                // int/long/float/double，替换后压引用 ⇒ 帧类型不符 → VerifyError。
                                // 同文件的字段**读**重定向（A1）早就用了 defaultOpcode，这里属遗漏。
                                b[i] = defaultOpcode(fdesc);
                                b[i + 1] = (byte) 0x00; // nop
                                b[i + 2] = (byte) 0x00; // nop
                                changed = true;
                                logPatch("字段哑火：" + fowner.replace('/', '.') + "#" + fname + " → 默认值");
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BytecodeEditor");
                }
            }
            // 【CR88b · 底层手段 A2】字段写重定向：第三方类直接写我方配置字段（PUTSTATIC/PUTFIELD）
            // ⇒ 原地丢弃（3 字节等长、栈等价：POP/POP2 + nop，无需重算 StackMapTable）。
            // 为什么是"丢弃"而不是转调：这些字段是**开关本体**，第三方本来就没有写它们的合法身份；
            // 转调还得把字段身份塞进栈（3 字节放不下），而"丢弃"正好是白名单语义的极端形态。
            // 【修628 · A1 补口】实体存储写闸：第三方类里把 byId/byUuid/entityMap/position… 换成别的引用
            //   ⇒ 就地丢弃（POP2/POP + nop，3 字节等长、栈等价，无需重算 StackMapTable）。
            //   判据 = 字段 owner + 名字 白名单；只对第三方类生效（isFrameworkClass 已排除原版/框架）。
            if (fieldStoreOn && op == 0xB5) {
                try {
                    int sfidx = u2(b, i + 1);
                    int[] sfref = cpMeta.get(sfidx);
                    if (sfref != null && sfref[0] == 9) { // 9 = Fieldref
                        String sowner = className(sfref[1]);
                        String sname = utf8(nameAndTypeName(sfref[2]));
                        String sdesc = utf8(nameAndTypeDesc(sfref[2]));
                        if (isEntityStoreField(sowner, sname)) {
                            boolean swide = cat2(sdesc);
                            b[i] = (byte) (swide ? 0x58 : 0x57); // POP2 / POP（值）
                            b[i + 1] = (byte) 0x57;               // POP（对象引用）
                            b[i + 2] = (byte) 0x00;               // nop
                            changed = true;
                            ENTITY_STORE_WRITE_DROPPED.incrementAndGet();
                            String skey = sowner.replace('/', '.') + "#" + sname
                                    + " ← " + classSlash.replace('/', '.');
                            if (ENTITY_STORE_AUDIT.size() < ENTITY_STORE_AUDIT_MAX && ENTITY_STORE_AUDIT.add(skey)) {
                                ActionLedger.record("entityStore", "第三方换实体存储引用（已丢弃）：" + skey);
                            }
                            logPatch("实体存储写拦截（丢弃）：" + skey);
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BytecodeEditor");
                }
            }
            // 【修635】与 A1 同一条纪律：我方自己的 mixin handler 写我方配置字段是**正常逻辑**
            //   （例如守卫自己记账/自愈后回写开关），不能被当成第三方写入丢弃。
            if (fieldWriteOn && !ourHandler635 && (op == 0xB3 || op == 0xB5)) {
                try {
                    int fidx = u2(b, i + 1);
                    int[] fref = cpMeta.get(fidx);
                    if (fref != null && fref[0] == 9) { // 9 = Fieldref
                        String fowner = className(fref[1]);
                        String fname = utf8(nameAndTypeName(fref[2]));
                        String fdesc = utf8(nameAndTypeDesc(fref[2]));
                        if (isProtectedConfigOwner(fowner) && fname != null) {
                            boolean wide = cat2(fdesc);
                            if (op == 0xB3) {            // PUTSTATIC: [value] → []
                                b[i] = (byte) (wide ? 0x58 : 0x57); // POP2 / POP
                                b[i + 1] = (byte) 0x00;  // nop
                                b[i + 2] = (byte) 0x00;  // nop
                            } else {                      // PUTFIELD: [obj, value] → []
                                b[i] = (byte) (wide ? 0x58 : 0x57); // POP2 / POP
                                b[i + 1] = (byte) 0x57;  // POP
                                b[i + 2] = (byte) 0x00;  // nop
                            }
                            changed = true;
                            FIELD_WRITE_DROPPED.incrementAndGet();
                            String auditKey = fowner.replace('/', '.') + "#" + fname
                                    + " ← " + classSlash.replace('/', '.');
                            if (FIELD_WRITE_AUDIT.size() < FIELD_AUDIT_MAX && FIELD_WRITE_AUDIT.add(auditKey)) {
                                ActionLedger.record("fieldWrite", "第三方直写我方开关（已丢弃）：" + auditKey);
                            }
                            logPatch("字段写重定向（丢弃）：" + auditKey);
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BytecodeEditor");
                }
            }
            // 【CR88c · 底层手段 A1】字段读重定向：第三方类直接读我方配置字段（GETSTATIC/GETFIELD）
            // ⇒ 返回类型默认值（false/0/null），不让对手拿我方开关做决策。
            // 栈等价：GETSTATIC 原本压 1/2 槽，默认值指令压同样槽；GETFIELD 原本弹 obj 再压值，POP 后同。
            if (fieldReadOn && !ourHandler635 && (op == 0xB2 || op == 0xB4)) {
                try {
                    int fidx = u2(b, i + 1);
                    int[] fref = cpMeta.get(fidx);
                    if (fref != null && fref[0] == 9) { // 9 = Fieldref
                        String fowner = className(fref[1]);
                        String fname = utf8(nameAndTypeName(fref[2]));
                        String fdesc = utf8(nameAndTypeDesc(fref[2]));
                        if (isProtectedConfigOwner(fowner) && fname != null) {
                            byte def = defaultOpcode(fdesc);
                            if (op == 0xB2) {            // GETSTATIC: [] → [value]
                                b[i] = def;
                                b[i + 1] = (byte) 0x00;  // nop
                                b[i + 2] = (byte) 0x00;  // nop
                            } else {                      // GETFIELD: [obj] → [value]
                                b[i] = (byte) 0x57;      // POP obj
                                b[i + 1] = def;
                                b[i + 2] = (byte) 0x00;  // nop
                            }
                            changed = true;
                            FIELD_READ_REDIRECTED.incrementAndGet();
                            String auditKey = fowner.replace('/', '.') + "#" + fname
                                    + " ← " + classSlash.replace('/', '.');
                            if (FIELD_READ_AUDIT.size() < FIELD_AUDIT_MAX && FIELD_READ_AUDIT.add(auditKey)) {
                                ActionLedger.record("fieldRead", "第三方读我方开关（已改默认值）：" + auditKey);
                            }
                            logPatch("字段读重定向（默认值）：" + auditKey);
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BytecodeEditor");
                }
            }
            i += opLen;
        }
        if (changed) {
            code.rewrite(codeAttr);
            modified = true;
        }
    }

    /** 【第32轮修105】字段规则匹配（fieldList = 预筛过的字段规则）。 */
    private CallFix matchFieldFix(java.util.List<CallFix> fieldList, String owner, String fname, String fdesc) {
        try {
            for (CallFix f : fieldList) {
                if (f == null) {
                    continue;
                }
                if (!f.matchesClass(classSlash)) {
                    continue;
                }
                if (!"*".equals(f.ownerPattern)
                        && (owner == null || !owner.toLowerCase(java.util.Locale.ROOT).contains(f.ownerPattern))) {
                    continue;
                }
                if (!"*".equals(f.methodPattern) && !f.methodPattern.equals(fname)) {
                    continue;
                }
                if (!"*".equals(f.descPattern) && !f.descPattern.equals(fdesc)) {
                    continue;
                }
                return f;
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BytecodeEditor");
        }
        return null;
    }

    /**
     * 第28轮修5：把匹配到的调用点改指 mod 域 HookBridge。
     * allowHooks=false（该类加载器看不到 HookBridge，如服务层/引导层类）时**不改字节码**，只登记跳过数。
     */
    private boolean replace(byte[] b, int i, String method, String desc, String what, int op) {
        if (!allowHooks) {
            // 【第32轮修165】看不到 HookBridge 时不再“纯跳过”：对“绝不该正常出现”的危险调用就地哑火
            //（堆栈等价、无需 HookBridge；forName/setTCCL/文件/属性等不做降级，避免伤到正常类加载/初始化）
            if (NEUTER_FALLBACK165.contains(method)) {
                byte[] nb165 = neuterBytes(desc, op != 0xB8, false);
                if (nb165 != null) {
                    System.arraycopy(nb165, 0, b, i, 3);
                    logPatch(what + "（HookBridge不可见 → 就地哑火）");
                    return true;
                }
            }
            skippedHookCalls++;
            return false;
        }
        // 【修319】桥替换**预检**：跳板方法以 tb 开头 = 我们的桥。能证明“运行时可解析到原方法”才替换；
        // 证明不了就不替换（保留原调用 = 原版行为）⇒ 彻底消灭“桥了但没兑 ⇒ 原逻辑被丢弃”。
        if (method != null && method.startsWith("tb") && cfg.bridgePrecheck
                && !BridgePrecheck.ok(curOwner, curMethod, curDesc)) {
            precheckSkipped++;
            logPatch(what + "（预检未通过 ⇒ 不改写）");
            return false;
        }
        int ni = hook(method, desc);
        if (op == 0xB9) {
            // 【修317】invokeinterface（5 字节：0xB9 + u2 index + count + 0）→ invokestatic
            //（3 字节 + 两字节 nop，共 5 字节）：**等长**改写、栈等价（receiver 顺位变首参）、
            // StackMapTable 无需重算。count 与末字节本来就该是 0（改成 nop 后依然为 0）。
            b[i] = (byte) 0xB8;
            putU2(b, i + 1, ni);
            b[i + 3] = (byte) 0x00;
            b[i + 4] = (byte) 0x00;
            logPatch(what);
            return true;
        }
        b[i] = (byte) 0xB8;
        putU2(b, i + 1, ni);
        logPatch(what);
        return true;
    }

    /**
     * 【第31轮修59】是不是“服务端每 tick 的工作方法”。
     * <p>实测：对手把真正的活放在 `ServerTickHandler` 这类类的**静态方法**里
     * （`checkYukariStatus(MinecraftServer)` / `killAllEnemy(ServerLevel)` …），
     * 由她的 mixin 在 `MinecraftServer.tickServer` 里逐 tick 调用 —— 这些方法**没有</b> TickEvent 参数，
     * 所以修58 的判据抓不到。这里用“**静态 + 单参数是 MinecraftServer / ServerLevel**”这个结构特征补上。
     */
    private boolean isServerTickLike(Member m, String desc) {
        if (m == null || (m.access & 0x0008) == 0) { // 0x0008 = ACC_STATIC
            return false;
        }
        return "(Lnet/minecraft/server/MinecraftServer;)V".equals(desc)
                || "(Lnet/minecraft/server/MinecraftServer;)Z".equals(desc)
                || "(Lnet/minecraft/server/level/ServerLevel;)V".equals(desc)
                || "(Lnet/minecraft/server/level/ServerLevel;)Z".equals(desc);
    }

    /**
     * 【第31轮修58】类名是否落在“放过名单”里（逗号分隔、子串匹配、大小写不敏感）。
     * <p>用于“封印每 tick 回调”时放过我们自己 / 启动器 / 框架。
     */
    private boolean classAllowlisted(String allow) {
        if (allow == null || allow.isEmpty() || classSlash == null) {
            return false;
        }
        String lower = classSlash.toLowerCase(java.util.Locale.ROOT);
        String[] toks = allow.split(",");
        for (String t : toks) {
            String s = t.trim().toLowerCase(java.util.Locale.ROOT);
            if (!s.isEmpty() && lower.contains(s)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 【第31轮修55】是不是“第三方注入的 mixin 处理器方法”。
     * <p>Mixin 生成的处理器统一命名 {@code handler$<hash>$<modid>$<name>}；
     * 方法名里含 {@code mixinGuardAllow} 里任一子串的 = 自己人 / 框架 ⇒ 放过。
     */
    /**
     * 【接手轮 · 2026-10-17 · 实机事故】handler **归属校验**：只有引用了对手命名空间（或 yukari）的 handler 才允许封印。
     *
     * <p>事故现场（2026-10-17 13:03，玩家进世界被踢「无效的玩家数据」）：
     * <pre>
     * java.lang.NullPointerException: Cannot invoke "...EntityDataAccessor.m_135015_()" because "p_135373_" is null
     *     at ServerLoginPacketListenerImpl.m_10055_(...:121)
     * [修626-P 前缀封印] net.minecraft.server.MinecraftServer 封 1 个注入 handler ⇒ [兜底:哑火失败 handler$zbe000$onInit]
     * </pre>
     * 即：`MinecraftServer` 里某个**内容 mod** 的 `onInit` handler 被我们封了 ⇒ 它的服务端初始化断掉 ⇒ 登录崩。
     * 旧判据只看**名字形态** `handler$<hash>$…` ⇒ 谁注入的都算"第三方"，**连我们自己注入进原版类的 handler 也一样**
     * （宿主是原版类时 selfProtect 保护不到它）。
     *
     * <p>实现用**核心 ASM**（agent 只打包 `org.objectweb.asm`，没有 `asm-tree`）：用 {@link org.objectweb.asm.ClassReader}
     * 再走一遍本类字节码，只看目标方法里的 owner / 类型 / 字符串常量是否引用对手命名空间。
     */
    /** 【接手轮 · 2026-10-17 · 审查 P1-3】每个类只解析一次的缓存（原来每个 handler 都 new ClassReader ⇒ N 次整类解析）。 */
    private java.util.Set<String> opponentRefCache;

    /** 一次性收集"引用了对手命名空间"的方法名（同类只解析一遍）。 */
    private java.util.Set<String> opponentRefMethods() {
        if (opponentRefCache != null) {
            return opponentRefCache;
        }
        final java.util.Set<String> out = new java.util.HashSet<String>();
        try {
            if (this.data == null) {
                opponentRefCache = out;
                return out;
            }
            new org.objectweb.asm.ClassReader(this.data).accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                @Override
                public org.objectweb.asm.MethodVisitor visitMethod(int acc, String mName, String mDesc,
                                                                   String sig, String[] ex) {
                    return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                            if (ownerLooksOpponent(owner)) {
                                out.add(mName + "\u0000" + mDesc);   // 【审查】按 name+desc 精确键（防重载互借）
                            }
                        }

                        @Override
                        public void visitFieldInsn(int op, String owner, String n, String d) {
                            if (ownerLooksOpponent(owner)) {
                                out.add(mName + "\u0000" + mDesc);
                            }
                        }

                        @Override
                        public void visitTypeInsn(int op, String type) {
                            if (ownerLooksOpponent(type)) {
                                out.add(mName + "\u0000" + mDesc);
                            }
                        }

                        @Override
                        public void visitLdcInsn(Object cst) {
                            if (cst instanceof String) {
                                String str = (String) cst;
                                if (OpponentJars.matches(str)
                                        || str.toLowerCase(java.util.Locale.ROOT).contains("yukari")) {
                                    out.add(mName + "\u0000" + mDesc);
                                }
                            }
                        }

                        @Override
                        public void visitInvokeDynamicInsn(String n, String d, org.objectweb.asm.Handle bsm,
                                                           Object... args) {
                            // 【审查】旧实现有这条；恢复：lambda/方法引用里引用对手也算归属
                            if (bsm != null && ownerLooksOpponent(bsm.getOwner())) {
                                out.add(mName + "\u0000" + mDesc);
                            }
                        }
                    };
                }
            }, org.objectweb.asm.ClassReader.SKIP_DEBUG | org.objectweb.asm.ClassReader.SKIP_FRAMES);
        } catch (Throwable t) {
            AgentLog.count("silent:BytecodeEditor");
        }
        opponentRefCache = out;
        return out;
    }

    private boolean referencesOpponent(String method, String desc) {
        try {
            if (method == null || this.data == null) {
                return false;
            }
            // 【P1-3】走缓存：同类只解析一次
            return opponentRefMethods().contains(method + "\u0000" + desc);
        } catch (Throwable t) {
            AgentLog.count("silent:BytecodeEditor");
            return false;
        }
    }

    /** 是否被配置**显式点名**（sealClasses / sealTargets；与工程里其它判据同口径：contains 匹配）。 */
    private static boolean namedByConfig(AgentConfig cfg, String classSlash) {
        return NameMatch.isNamedClass(cfg, classSlash);   // 【审查 P1-5】唯一判据
    }

    /** 是不是"原版宿主"（我们默认不改写它们的 handler）。 */
    private static boolean isVanillaHostSlash(String classSlash) {
        if (classSlash == null) {
            return false;
        }
        return classSlash.startsWith("net/minecraft/") || classSlash.startsWith("com/mojang/")
                || classSlash.startsWith("net/minecraftforge/") || classSlash.startsWith("org/spongepowered/")
                || classSlash.startsWith("cpw/mods/");
    }

    /** 这个 owner/描述符看起来是不是对手的。 */
    private static boolean ownerLooksOpponent(String s) {
        if (s == null) {
            return false;
        }
        return OpponentJars.matches(s) || s.toLowerCase(java.util.Locale.ROOT).contains("yukari");
    }

    private boolean isThirdPartyMixinHandler(String name) {
        if (name == null || !name.startsWith("handler$")) {
            return false;
        }
        String[] sp = name.split("\\$");
        // 【第32轮修209】兼容两种命名：`handler$<hash>$<name>`（3段）与 `handler$<hash>$<modid>$<name>`（4段）。
        // 原先只认 4 段 ⇒ 3 段式（如 handler$zzc000$cancelSetPos）既不封方法体也不跳过调用点哑火，
        // 宽栈调用必然哑火失败且 handler 还在跑；这里放宽到 3 段（自己人/框架仍由 mixinGuardAllow 名单保护）。
        if (sp.length < 3) {
            return false;
        }
        String hash = sp[1];
        if (hash.length() < 5 || hash.length() > 6) {
            return false; // `handler$<hash>$…` 的 hash 段固定 5~6 位
        }
        // 【第31轮修63】自己人 / 框架的判据：按 $ 分段精确比 modid（不再 contains 短词元）
        return !CallFix.isAllowedHandler(name, cfg.mixinGuardAllow);
    }
    /** 【第32轮修159】永爱还原器入口判据（类 contains + 方法名相等）。 */
    private boolean isRestorerSeal(String name) {
        for (String t : AgentConfig.RESTORER_SEALS) {
            int h = t.indexOf('#');
            if (h <= 0 || h >= t.length() - 1) {
                continue;
            }
            if (classSlash.contains(t.substring(0, h)) && name.equals(t.substring(h + 1))) {
                return true;
            }
        }
        return false;
    }

    /** 封印方法：Code 重写为“返回默认值”。 */
    private void sealMethod(Member m, Attr codeAttr, String name, String desc, String via) {
        // 【修 · 2026-10-20】★铁律兜底①：禁封方法（初始化/注册/同步数据）任何路径都不改写★
        //   实机日志仍出现 Yukari#m_8099_ 被“结构全返回”封（defineSynchedData ⇒ 实体半成品进世界）。
        //   这里把 SealShield 的禁封名单也放到**写入点**，不再只依赖方法级裁决那一条路。
        if (SealShield.forbidden(name)) {
            String key0 = classSlash + "#" + name + desc;
            if (CONTAINER_VETO_LOGGED.add(key0)) {
                AgentLog.warn("[铁律告警] 拒绝封印禁封方法（初始化/注册/同步数据）："
                        + classSlash.replace('/', '.') + "#" + name + desc);
            }
            return;
        }
        // 【修634 · 2026-10-28】★铁律兜底①b：按**返回类型**挡注册入口（名字无关）★
        //   为什么必须有这一道：createAttributes 在 1.20.1 里有 **62 个不同 SRG 名**
        //   （SRG id 按「名字+描述符」分配，返回类型一变就是另一个 id）⇒ 名单里写死几个必然漏，
        //   漏掉的直接后果就是「实体属性/同步数据没注册 ⇒ 一召唤就崩」。
        //   实证：10-28 10:46 局 StarlightDeathEntity 的 defineSynchedData(m_8097_) 被整类封印
        //   ⇒ 构造器 setHealth 读不到 dataitem ⇒ NPE ⇒ 服务端 tick 崩（crash-10.50.01-server.txt）。
        //   判据是结构性的（返回 AttributeSupplier / Builder / EntityDataAccessor），不认任何 mod 名。
        if (SealShield.forbiddenByShape(desc)) {
            String key1 = classSlash + "#" + name + desc;
            if (CONTAINER_VETO_LOGGED.add(key1)) {
                AgentLog.warn("[铁律告警] 拒绝封印注册入口（按返回类型判定，名字无关）："
                        + classSlash.replace('/', '.') + "#" + name + desc);
            }
            SealShield.KEPT_BY_SHAPE.incrementAndGet();
            return;
        }
        // 【修 · 2026-10-20】★铁律兜底②：任何路径走到写入点，容器协议方法一律拒绝改写★
        //   容器（Map/List/Set/ClassInstanceMultiMap）的 add/remove/put/clear 是**数据面**；
        //   封了它，EntitySection/ChunkMap 就收不进实体，区块整片发不下来（实机两次踩中）。
        //   这一道**不看类名、不看父类，也不看 containerLike626()**：纯按数据面方法名/lambda 拦，
        //   防任何未来路径（整类 / 前缀 / 结构 / mixin handler / 兜底）绕过前面的判断。
        if (dataPlane626(name)) {
            String key = classSlash + "#" + name + desc;
            if (CONTAINER_VETO_LOGGED.add(key)) {
                AgentLog.warn("[铁律告警] 拒绝封印数据面/容器协议方法（防容器变砖、区块断流）："
                        + classSlash.replace('/', '.') + "#" + name + desc);
            }
            return;
        }
        Code code = Code.parse(codeAttr.content);
        if (code == null) {
            return;
        }
        String ret = returnType(desc);
        byte[] body;
        int maxStack;
        if ("V".equals(ret)) {
            body = new byte[]{(byte) 0xB1};
            maxStack = 0;
        } else if ("J".equals(ret)) {
            body = new byte[]{(byte) 0x09, (byte) 0xAD}; // lconst_0; lreturn
            maxStack = 2;
        } else if ("D".equals(ret)) {
            body = new byte[]{(byte) 0x0E, (byte) 0xAF}; // dconst_0; dreturn
            maxStack = 2;
        } else if ("F".equals(ret)) {
            body = new byte[]{(byte) 0x0B, (byte) 0xAE}; // fconst_0; freturn
            maxStack = 1;
        } else if (ret != null && (ret.startsWith("L") || ret.startsWith("["))) {   // 【修626-BU】等同源 bug：恒 false ⇒ 引用返回被写成 iconst_0/ireturn（非法字节码，全靠封印前校验兜住）
            body = new byte[]{(byte) 0x01, (byte) 0xB0}; // aconst_null; areturn
            maxStack = 1;
        } else {
            body = new byte[]{(byte) 0x03, (byte) 0xAC}; // iconst_0; ireturn
            maxStack = 1;
        }
        code.code = body;
        code.maxStack = maxStack;
        code.excCount = 0;
        code.exc = new byte[0];
        code.attrs.clear(); // StackMapTable / LineNumberTable 等全部清空（直线代码无需帧）
        code.rewrite(codeAttr);
        modified = true;
        // 【修626-CS】★只在**真的改写了方法体**之后**记账 —— 台账必须等于事实★
        if (via != null) {
            try {
                SEALED626.get().add(via + " " + name);
            } catch (Throwable ignored) {
                AgentLog.count("silent:BytecodeEditor");
            }
        }
        AgentLog.detail("seal",
                "方法封印：" + classSlash.replace('/', '.') + "#" + name + desc + " → 恒返回默认值"); // 【第32轮修208】折叠
        if (via != null && via.contains("真值getter")) {
            // 【CR87g】这条要单独可见：它直接决定“对方自己的 getHealth 读到什么”，不能被折叠掉
            AgentLog.info("[CR87g getter] 真值 getter 已封 0：" + classSlash.replace('/', '.')
                    + "#" + name + desc + "（规则=" + via + "）");
        }
    }

    private void logPatch(String what) {
        AgentLog.debug("调用点替换：" + classSlash.replace('/', '.') + " : " + what);
    }

    // ================= 第28轮修18：调用点修复 =================

    /** 【修308】非白名单调用点 → 自动 NEUTER 规则缓存（key=owner|method）。 */
    private static final java.util.Map<String, CallFix> AUTO_FOREIGN =
            new java.util.concurrent.ConcurrentHashMap<String, CallFix>();
    /** 【修308】本类里被哑火的非白名单调用点数。 */
    private int foreignNeutered;

    // ================= 【修626-CS6 · 2026-10-12】调用点拦截**命中计数** =================
    /** 逐家族命中数（家族名 → 次数）。为什么要有：这 7 个"拦/哑火"块过去只在
     *  `AgentLog.detail("fix", …)`（折叠日志）里出现 ⇒ "到底拦到没有"没人答得出来
     *  （用户实测问过两次）。现在进自检行：`调用点拦截=总N（文件x/线程池y/…）`。 */
    private static final java.util.Map<String, java.util.concurrent.atomic.AtomicLong> CALLFIX_HIT =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>();
    /** 总命中数（= 真的改写了调用点的次数）。 */
    public static final java.util.concurrent.atomic.AtomicLong CALLFIX_TOTAL =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【关键】因"该类加载器看不到 HookBridge"而**跳过**的替换数（= 静默失效的规模）。 */
    public static final java.util.concurrent.atomic.AtomicLong CALLFIX_SKIPPED =
            new java.util.concurrent.atomic.AtomicLong();

    /** 命中家族分类（判据与 docs/20 的七块一一对应；纯字符串，无副作用）。 */
    static String callFixFamily(CallFix fx) {
        try {
            String all = (fx.ownerPattern + "#" + fx.methodPattern).toLowerCase(java.util.Locale.ROOT);
            if (all.contains("java/nio/file/files") || all.contains("nio/file/files")) return "文件护卫";
            if (all.contains("executors") || all.contains("forkjoinpool")
                    || all.contains("threadpoolexecutor") || all.contains("scheduledexecutorservice")) return "线程池守卫";
            if (all.contains("instrumentation")) return "仪器面封锁";
            if (all.contains("urlclassloader") || all.contains("newinstance") && all.contains("classloader")) return "远程装载";
            if (all.contains("defineclass") || all.contains("redefineclass")) return "类定义封锁";
            if (all.contains("methodhandles")) return "能拦则拦";
            if (all.contains("wzznative")) return "军火库哑火";
            if (all.contains("commandevent")) return "命令解锁";
            if (all.contains("screenflash")) return "白闪抑制";
            return "其他";
        } catch (Throwable t) {
            /* 允许：分类只是统计口径，出错归入"其他"即可，不影响拦截 */
            return "其他";
        }
    }

    /** 记一次命中。 */
    private static void noteCallFixHit(CallFix fx) {
        try {
            CALLFIX_TOTAL.incrementAndGet();
            String fam = callFixFamily(fx);
            java.util.concurrent.atomic.AtomicLong n = CALLFIX_HIT.get(fam);
            if (n == null) {
                n = new java.util.concurrent.atomic.AtomicLong();
                CALLFIX_HIT.put(fam, n);
            }
            n.incrementAndGet();
        } catch (Throwable ignored) {
            /* 允许：计数失败绝不能影响改写本身（统计是附加物） */
        }
    }

    /** 自检行片段：调用点拦截到底做了多少（>=1 才算"真的生效过"）。 */
    public static String callFixSummary() {
        try {
            StringBuilder sb = new StringBuilder("调用点拦截=").append(CALLFIX_TOTAL.get());
            if (CALLFIX_SKIPPED.get() > 0) {
                sb.append("/跳过").append(CALLFIX_SKIPPED.get()).append("(看不到HookBridge)");
            }
            if (!CALLFIX_HIT.isEmpty()) {
                sb.append('（');
                int n = 0;
                for (java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong> e : CALLFIX_HIT.entrySet()) {
                    if (n++ > 0) {
                        sb.append('/');
                    }
                    sb.append(e.getKey()).append(e.getValue().get());
                }
                sb.append('）');
            }
            return sb.toString();
        } catch (Throwable t) {
            /* 允许：自检行拼装失败只影响一行文字 */
            return "调用点拦截=?";
        }
    }

    /** 【修308】把「原版类里的非白名单调用点」原地哑火（复用现成 NEUTER 管线：堆栈等价、无需 HookBridge）。 */
    private boolean neuterForeignCall(byte[] b, int i, int op, String owner, String mname, String mdesc) {
        try {
            String key = owner + "|" + mname;
            CallFix auto = AUTO_FOREIGN.get(key);
            if (auto == null) {
                auto = CallFix.parse(owner + "|" + mname + "|*=NEUTER");
                if (auto == null || !auto.usable()) {
                    return false;
                }
                AUTO_FOREIGN.put(key, auto);
            }
            boolean ok = applyFix(b, i, op, auto, owner, mname, mdesc);
            if (ok) {
                foreignNeutered++;
                // 【修309 降噪】逐条哑火明细折进 detail（本局曾一口气 29 条 INFO 刷屏）
                AgentLog.detail("v308",
                        "[修308] 原版类内的非白名单调用点已哑火：" + classSlash.replace('/', '.')
                                + " ← " + owner.replace('/', '.') + "." + mname);
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 命中本类的哪条调用点修复规则（无则 null）。 */
    private CallFix matchFix(String owner, String method, String desc) {
        for (int i = 0; i < callFixes.size(); i++) {
            CallFix fx = callFixes.get(i);
            if (fx.matchesCall(owner, method, desc)) {
                return fx;
            }
        }
        return null;
    }

    /**
     * 执行一条调用点修复：
     * NEUTER = 原地换成等长“堆栈等价”字节码（这次调用**不会发生**，但操作数栈效果不变，
     * 所以 StackMapTable 无需重算，且**不需要 HookBridge**，作用于原版类也安全）；
     * 否则 = 等长换成新方法的 Methodref（invokestatic）。
     */
    private boolean applyFix(byte[] b, int i, int op, CallFix fx, String owner, String method, String desc) {
        if (fx.neuter) {
            int cap = (op == 0xB9) ? 5 : 3; // invokeinterface 是 5 字节指令
            byte[] nb = neuterBytesN(desc, op != 0xB8, fx.neuterTrue, cap);
            if (nb == null) {
                // 【第32轮修243 e1】塞不进 3/5 字节 ⇒ 退回“整方法封印”（方法体恒返回默认值，不受实参槽位限制）。
                // 攻防 #5：对手故意用多实参调用形态让 NEUTER 全落空 —— 现在哑火失败即登记为封印目标。
                if (!method.startsWith("<")) {
                    FALLBACK_SEAL.add(owner + "#" + method);
                }
                AgentLog.detail("fixfail", "调用点哑火失败（实参槽位过多，塞不进 " + cap + " 字节）→ 已登记整方法封印兜底：" + classSlash.replace('/', '.')
                        + " : " + owner + "." + method + desc); // 【第32轮修212】折叠（防刷屏；quietRewriteLogs=false 可展开）
                return false;
            }
            System.arraycopy(nb, 0, b, i, cap);
            fixCount(owner, method, "哑火");
            noteCallFixHit(fx);   // 【修626-CS6】命中计数（进自检行）
            return true;
        }
        if (!allowHooks && fx.newOwner.startsWith("com/terminalbane")) {
            skippedHookCalls++;
            CALLFIX_SKIPPED.incrementAndGet();   // 【修626-CS6】"看不到 HookBridge" ⇒ 静默失效的规模
            return false;
        }
        int ni = hookFor(fx.newOwner, fx.newMethod, fx.newDesc);
        b[i] = (byte) 0xB8; // invokestatic
        putU2(b, i + 1, ni);
        if (op == 0xB9) {
            b[i + 3] = 0; // invokeinterface 余下 2 字节 → nop
            b[i + 4] = 0;
        }
        fixCount(owner, method, "→ " + fx.newOwner + "." + fx.newMethod);
        noteCallFixHit(fx);   // 【修626-CS6】命中计数（进自检行）
        return true;
    }

    /** 修18：累计命中次数（run() 末尾统一打印，避免刷日志）。 */
    private void fixCount(String owner, String method, String action) {
        String key = owner + "." + method + "|" + action;
        Integer c = fixHits.get(key);
        fixHits.put(key, Integer.valueOf(c == null ? 1 : c.intValue() + 1));
    }

    /**
     * 修18：构造“等长（3 字节）堆栈等价”替换序列 —— 弹出全部实参（withReceiver 时含 receiver），
     * 有返回值则压入同类型零值，其余用 nop 补齐。无法在 3 字节内表达时返回 null。
     */
    public static byte[] neuterBytes(String desc, boolean withReceiver) {
        return neuterBytes(desc, withReceiver, false);
    }

    /** 【第32轮修151】{@code one=true} 时“哑火且恒真”（boolean/int 族压 1）。 */
    public static byte[] neuterBytes(String desc, boolean withReceiver, boolean one) {
        return neuterBytesN(desc, withReceiver, one, 3);
    }
    /** 【第32轮修167/168】invokeinterface 专用：≤5 字节的“堆栈等价哑火”序列（塞不下返回 null）。 */
    public static byte[] neuterBytes5(String desc, boolean withReceiver, boolean one) {
        return neuterBytesN(desc, withReceiver, one, 5);
    }
    /** 核心：生成 ≤{@code cap} 字节的“堆栈等价哑火”序列（弹实参 → 压零值 → nop 补齐）；塞不下返回 null。 */
    static byte[] neuterBytesN(String desc, boolean withReceiver, boolean one, int cap) {
        try {
            int lp = desc.indexOf('(');
            int rp = desc.indexOf(')');
            if (lp < 0 || rp < 0) {
                return null;
            }
            String args = desc.substring(lp + 1, rp);
            char ret = (rp + 1 < desc.length()) ? desc.charAt(rp + 1) : 'V';
            List<Integer> slots = new ArrayList<Integer>();
            if (withReceiver) {
                slots.add(Integer.valueOf(1));
            }
            int k = 0;
            while (k < args.length()) {
                char ch = args.charAt(k);
                if (ch == 'L') {
                    int e = args.indexOf(';', k);
                    if (e < 0) {
                        return null;
                    }
                    slots.add(Integer.valueOf(1));
                    k = e + 1;
                } else if (ch == '[') {
                    while (k < args.length() && args.charAt(k) == '[') {
                        k++;
                    }
                    if (k < args.length() && args.charAt(k) == 'L') {
                        int e = args.indexOf(';', k);
                        if (e < 0) {
                            return null;
                        }
                        k = e + 1;
                    } else {
                        k++;
                    }
                    slots.add(Integer.valueOf(1));
                } else if (ch == 'J' || ch == 'D') {
                    slots.add(Integer.valueOf(2));
                    k++;
                } else {
                    slots.add(Integer.valueOf(1));
                    k++;
                }
            }
            List<Byte> body = new ArrayList<Byte>();
            int idx = slots.size() - 1;
            while (idx >= 0) {
                int s = slots.get(idx).intValue();
                if (s == 2) {
                    body.add(Byte.valueOf((byte) 0x58)); // pop2
                    idx--;
                } else if (idx - 1 >= 0 && slots.get(idx - 1).intValue() == 1) {
                    body.add(Byte.valueOf((byte) 0x58)); // pop2（两个 1 槽值）
                    idx -= 2;
                } else {
                    body.add(Byte.valueOf((byte) 0x57)); // pop
                    idx--;
                }
            }
            if (ret != 'V') {
                byte c = constByteFor(ret, one);
                if (c == 0) {
                    return null;
                }
                body.add(Byte.valueOf(c));
            }
            if (body.size() > cap) {
                return null;
            }
            byte[] out = new byte[cap]; // 其余字节 0x00 = nop
            for (int x = 0; x < body.size(); x++) {
                out[x] = body.get(x).byteValue();
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 返回类型的“零值压栈”指令；{@code one=true} 时整数族压 1（【修151】NEUTER_TRUE）。不支持返回0。 */
    private static byte constByteFor(char ret, boolean one) {
        switch (ret) {
            case 'Z':
            case 'B':
            case 'C':
            case 'S':
            case 'I':
                return (byte) (one ? 0x04 : 0x03); // iconst_1 / iconst_0
            case 'J':
                return (byte) 0x09; // lconst_0
            case 'F':
                return (byte) 0x0B; // fconst_0
            case 'D':
                return (byte) 0x0E; // dconst_0
            case 'L':
            case '[':
                return (byte) 0x01; // aconst_null
            default:
                return 0;
        }
    }

    // ================= 常量池追加 =================

    private int hook(String method, String desc) {
        return hookFor(HOOKS, method, desc);
    }

    /** 追加（或复用）一个 Methodref 常量：owner.method desc。 */
    private int hookFor(String owner, String method, String desc) {
        int classIdx = addClass(owner);
        int ntIdx = addNameAndType(method, desc);
        String key = "M:" + classIdx + ":" + ntIdx;
        Integer cached = pendingIndex.get(key);
        if (cached != null) {
            return cached.intValue();
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        try {
            out.writeByte(TAG_METHODREF);
            out.writeShort(classIdx);
            out.writeShort(ntIdx);
        } catch (Exception ignored) {
            AgentLog.count("silent:BytecodeEditor");
        }
        int index = origCpCount + pendingCp.size();
        pendingCp.add(bos.toByteArray());
        pendingIndex.put(key, index);
        return index;
    }

    private int addClass(String name) {
        String key = "C:" + name;
        Integer cached = pendingIndex.get(key);
        if (cached != null) {
            return cached.intValue();
        }
        int utf = addUtf8(name);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        try {
            out.writeByte(TAG_CLASS);
            out.writeShort(utf);
        } catch (Exception ignored) {
            AgentLog.count("silent:BytecodeEditor");
        }
        int index = origCpCount + pendingCp.size();
        pendingCp.add(bos.toByteArray());
        pendingIndex.put(key, index);
        return index;
    }

    private int addNameAndType(String name, String desc) {
        String key = "NT:" + name + ":" + desc;
        Integer cached = pendingIndex.get(key);
        if (cached != null) {
            return cached.intValue();
        }
        int n = addUtf8(name);
        int d = addUtf8(desc);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        try {
            out.writeByte(12);
            out.writeShort(n);
            out.writeShort(d);
        } catch (Exception ignored) {
            AgentLog.count("silent:BytecodeEditor");
        }
        int index = origCpCount + pendingCp.size();
        pendingCp.add(bos.toByteArray());
        pendingIndex.put(key, index);
        return index;
    }

    private int addUtf8(String s) {
        String key = "U:" + s;
        Integer cached = pendingIndex.get(key);
        if (cached != null) {
            return cached.intValue();
        }
        byte[] bytes;
        try {
            bytes = s.getBytes("UTF-8");
        } catch (Exception e) {
            bytes = s.getBytes();
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        try {
            out.writeByte(TAG_UTF8);
            out.writeShort(bytes.length);
            out.write(bytes);
        } catch (Exception ignored) {
            AgentLog.count("silent:BytecodeEditor");
        }
        int index = origCpCount + pendingCp.size();
        pendingCp.add(bos.toByteArray());
        pendingIndex.put(key, index);
        return index;
    }

    // ================= 序列化 =================

    private byte[] serialize() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(data.length + 256);
        DataOutputStream out = new DataOutputStream(bos);
        out.writeInt(0xCAFEBABE);
        out.writeShort(minor);
        out.writeShort(major);
        out.writeShort(origCpCount + pendingCp.size());
        for (int i = 1; i < origCpCount; i++) {
            byte[] raw = origCpRaw.get(i);
            if (raw != null) {
                out.write(raw);
            }
        }
        for (byte[] raw : pendingCp) {
            out.write(raw);
        }
        out.writeShort(access);
        out.writeShort(thisClass);
        out.writeShort(superClass);
        out.writeShort(interfaces.length);
        for (int x : interfaces) {
            out.writeShort(x);
        }
        out.writeShort(fields.size());
        for (Member m : fields) {
            writeMember(out, m);
        }
        out.writeShort(methods.size());
        for (Member m : methods) {
            writeMember(out, m);
        }
        out.writeShort(classAttrs.size());
        for (Attr a : classAttrs) {
            writeAttr(out, a);
        }
        return bos.toByteArray();
    }

    private void writeMember(DataOutputStream out, Member m) throws Exception {
        out.writeShort(m.access);
        out.writeShort(m.nameIdx);
        out.writeShort(m.descIdx);
        out.writeShort(m.attrs.size());
        for (Attr a : m.attrs) {
            writeAttr(out, a);
        }
    }

    private void writeAttr(DataOutputStream out, Attr a) throws Exception {
        out.writeShort(a.nameIdx);
        out.writeInt(a.content.length);
        out.write(a.content);
    }

    /** 【修 · 2026-10-20】容器协议方法名（数据面；封印=灾难：EntitySection/ChunkMap 的容器会变砖）。 */
    /** 【修 · 2026-10-20】已经报过“拒绝封印容器协议方法”的 类#方法#描述符（防刷屏）。 */
    private static final java.util.Set<String> CONTAINER_VETO_LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final java.util.Set<String> CONTAINER_PROTOCOL = new java.util.HashSet<String>(
            java.util.Arrays.asList(
                    "add", "addAll", "remove", "removeAll", "retainAll", "clear", "put", "putAll", "putIfAbsent",
                    "offer", "poll", "pollFirst", "pollLast", "push", "pop", "set", "get", "getOrDefault",
                    "contains", "containsKey", "containsValue", "containsAll", "isEmpty", "size",
                    "iterator", "listIterator", "toArray", "keySet", "values", "entrySet",
                    "compute", "computeIfAbsent", "computeIfPresent", "merge", "replace", "replaceAll",
                    "sort", "removeIf", "addFirst", "addLast", "removeFirst", "removeLast",
                    "offerFirst", "offerLast", "peek", "peekFirst", "peekLast",
                    "first", "last", "floor", "ceiling", "higher", "lower",
                    "headMap", "tailMap", "subMap", "subList", "addElement", "removeElement",
                    // 【2026-10-20 收口】以下都是“数据面/遍历面”，上一版漏掉 ⇒ forEach/equals 仍被封：
                    "forEach", "equals", "hashCode", "spliterator", "stream", "parallelStream",
                    "clone", "writeObject", "readObject", "readObjectNoData", "addSuppressed"));

    /**
     * 【2026-10-20 收口】数据面方法判据：**与类名/父类无关**。
     * <p>容器协议名（add/remove/put/clear/forEach/equals/hashCode/…）与所有 lambda$* 都是
     * 数据操作/遍历的实现；封成默认值 = 容器变砖 / 迭代为空 / 映射失效。
     * <p>这一条是封印写入点的最终否决，不再依赖 {@link #containerLike626()} 的“直接父类”判断。
     */
    private static boolean dataPlane626(String name) {
        return name != null && (CONTAINER_PROTOCOL.contains(name) || name.startsWith("lambda$"));
    }

    /** 是否是“容器子类”（按类名/父类判断；只看结构，不点名任何 mod）。
     *  <p>【2026-10-20】现在只用于诊断/日志与历史兼容；封印写入点的最终否决已改为
     *  {@link #dataPlane626(String)}，不再受“直接父类”判据影响。 */
    private boolean containerLike626() {
        try {
            if (classSlash.endsWith("ClassInstanceMultiMap") || classSlash.contains("MultiMap")) {
                return true;
            }
            String sup = className(superClass);
            if (sup != null) {
                if (sup.endsWith("ClassInstanceMultiMap") || sup.contains("MultiMap")) {
                    return true;
                }
                // 【修 · 2026-10-20】★必须覆盖整个 java/util：ProxyListForAllInstances extends ArrayList★
                //   上一版只认 Abstract/Hash ⇒ 漏了 ArrayList 系 ⇒ 它的 add/remove 仍被封印，
                //   实体列表（ClassInstanceMultiMap.allInstances）收不进人，区块还是发不下来。
                if (sup.startsWith("java/util/") || sup.startsWith("it/unimi/dsi/fastutil")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：读不到父类时按“不是容器”处理（改名前行为不变） */
        }
        return false;
    }

    // ================= 小工具 =================

    private String attrName(Attr a) {
        return utf8(a.nameIdx);
    }

    private String utf8(int idx) {
        return cpUtf8.get(idx);
    }

    private String className(int classIdx) {
        int[] e = cpMeta.get(classIdx);
        if (e != null && e[0] == TAG_CLASS) {
            return utf8(e[1]);
        }
        return null;
    }
/**
     * 【车45AN · 修525】这些“宿主类”里发起的 `Thread.start()` 一律**放行**（不拦截、不改名）。
     * <p>实证（45AM 卡死现场）：`threadBlock=true` 会把第三方 `Thread.start()` 换成 `Hooks.start`
     * ⇒ 被掐掉的正是 **authlib-injector 的本地 HTTP 服务线程** ⇒ `NanoHTTPD.start()` 里那条
     * “等服务线程活着”的 sleep 循环永不满足 ⇒ **每次类加载（LDC 改写 → getLocalApiPort）都阻塞在此**
     * （停滞快照 #6~#8：Render thread 卡在 `NanoHTTPD.start`，且全线程表里**没有** authlib 服务线程）。
     * ⇒ 登录链/库类/框架类一律放行它们的 Thread.start（掐了没有攻防收益，只有自伤）。
     */
    private static boolean isThreadSafeHost(String slash) {
        if (slash == null) {
            return false;
        }
        return slash.startsWith("moe/")
                || slash.startsWith("oshi/")
                || slash.startsWith("com/google/")
                || slash.startsWith("io/netty/")
                || slash.startsWith("org/lwjgl/")
                || slash.startsWith("org/apache/")
                || slash.startsWith("com/sun/")
                || slash.startsWith("it/unimi/")
                || slash.startsWith("mio/")
                || slash.startsWith("com/electronwill")
                || slash.startsWith("org/openjdk/nashorn/")
                || slash.startsWith("com/tungsten/")
                || slash.startsWith("cpw/mods/");
    }

    /** start()V 的 receiver 是否能确认是 Thread（含“当前类直接继承 Thread”的 this.start() 场景）。 */
    private boolean isThreadStartCall(String owner) {
        if ("java/lang/Thread".equals(owner)) {
            return true;
        }
        if (owner != null && owner.equals(classSlash) && "java/lang/Thread".equals(className(superClass))) {
            return true;
        }
        return false;
    }

    private int nameAndTypeName(int ntIdx) {
        int[] e = cpMeta.get(ntIdx);
        return e == null ? 0 : e[1];
    }

    private int nameAndTypeDesc(int ntIdx) {
        int[] e = cpMeta.get(ntIdx);
        return e == null ? 0 : e[2];
    }

    /** 【修372】绝不向第三方 / 框架送出 null：封印时跳过「引用类型返回」的方法。
     *  <p>可用 JVM 参数 {@code -Dtb.sealRefReturns=1} 关掉本保护（恢复旧的"引用也返 null"行为）。 */
    static final boolean SEAL_NO_REF_RETURN = !"1".equals(System.getProperty("tb.sealRefReturns", "0"));

    /** 取方法返回值类型字符（V/I/J/F/D/L/[…）。 */
    static String returnType(String desc) {
        int i = desc.indexOf(')');
        if (i < 0 || i + 1 >= desc.length()) {
            return "V";
        }
        char c = desc.charAt(i + 1);
        if (c == '[') {
            return "[";
        }
        if (c == 'L') {
            return "L";
        }
        return String.valueOf(c);
    }

    /** 指令长度（含操作数），解析失败返回 -1。 */
    static int instrLen(byte[] b, int i) {
        int op = b[i] & 0xFF;
        switch (op) {
            case 0xAA: { // tableswitch
                int pad = (4 - ((i + 1) % 4)) % 4;
                int base = i + 1 + pad;
                if (base + 12 > b.length) {
                    return -1;
                }
                int lo = readInt(b, base + 4);
                int hi = readInt(b, base + 8);
                long count = (long) hi - (long) lo + 1;
                if (count < 0 || count > 100000) {
                    return -1;
                }
                return (int) (base + 12 - i + count * 4);
            }
            case 0xAB: { // lookupswitch
                int pad = (4 - ((i + 1) % 4)) % 4;
                int base = i + 1 + pad;
                if (base + 8 > b.length) {
                    return -1;
                }
                int npairs = readInt(b, base + 4);
                if (npairs < 0 || npairs > 100000) {
                    return -1;
                }
                return (base + 8 - i) + npairs * 8;
            }
            case 0xC4: { // wide
                if (i + 1 >= b.length) {
                    return -1;
                }
                int w = b[i + 1] & 0xFF;
                return w == 0x84 ? 6 : 4;
            }
            case 0xB9: // invokeinterface
            case 0xBA: // invokedynamic
            case 0xC8: // goto_w
            case 0xC9: // jsr_w
                return 5;
            case 0xC5: // multianewarray
                return 4;
            default:
                return 1 + operandBytes(op);
        }
    }

    private static int operandBytes(int op) {
        if (op == 0x10 || op == 0x12 || op == 0xA9 || op == 0xBC) {
            return 1;
        }
        if (op >= 0x15 && op <= 0x19) {
            return 1;
        }
        if (op >= 0x36 && op <= 0x3A) {
            return 1;
        }
        if (op == 0x11 || op == 0x13 || op == 0x14 || op == 0x84) {
            return 2;
        }
        if (op >= 0x99 && op <= 0xA8) {
            return 2;
        }
        if (op >= 0xB2 && op <= 0xB8) {
            return 2;
        }
        if (op == 0xBB || op == 0xBD || op == 0xC0 || op == 0xC1 || op == 0xC6 || op == 0xC7) {
            return 2;
        }
        return 0;
    }

    static int u2(byte[] b, int i) {
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    static int readInt(byte[] b, int i) {
        return ((b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16) | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
    }

    static void putU2(byte[] b, int i, int v) {
        b[i] = (byte) (v >>> 8);
        b[i + 1] = (byte) v;
    }

    static byte[] slice(byte[] src, int from, int to) {
        byte[] r = new byte[to - from];
        System.arraycopy(src, from, r, 0, r.length);
        return r;
    }

    // ================= 结构 =================

    /** 字节读游标。 */
    private static final class Cursor {
        final byte[] b;
        int pos;

        Cursor(byte[] b) {
            this.b = b;
        }

        int u1() {
            return b[pos++] & 0xFF;
        }

        int u2() {
            return ((b[pos++] & 0xFF) << 8) | (b[pos++] & 0xFF);
        }

        long u4() {
            return ((long) (b[pos++] & 0xFF) << 24) | ((b[pos++] & 0xFF) << 16)
                    | ((b[pos++] & 0xFF) << 8) | (b[pos++] & 0xFF);
        }

        void skip(int n) {
            pos += n;
        }
    }

    static final class Attr {
        int nameIdx;
        byte[] content;
    }

    static final class Member {
        int access;
        int nameIdx;
        int descIdx;
        final List<Attr> attrs = new ArrayList<Attr>();
    }

    /** Code 属性的内部结构。 */
    static final class Code {
        int maxStack;
        int maxLocals;
        byte[] code;
        int excCount;
        byte[] exc;
        final List<Attr> attrs = new ArrayList<Attr>();

        static Code parse(byte[] content) {
            try {
                Cursor c = new Cursor(content);
                Code k = new Code();
                k.maxStack = c.u2();
                k.maxLocals = c.u2();
                int codeLen = (int) c.u4();
                k.code = slice(content, c.pos, c.pos + codeLen);
                c.skip(codeLen);
                k.excCount = c.u2();
                int excLen = k.excCount * 8;
                k.exc = slice(content, c.pos, c.pos + excLen);
                c.skip(excLen);
                int ac = c.u2();
                for (int i = 0; i < ac; i++) {
                    Attr a = new Attr();
                    a.nameIdx = c.u2();
                    int len = (int) c.u4();
                    a.content = slice(content, c.pos, c.pos + len);
                    c.skip(len);
                    k.attrs.add(a);
                }
                return k;
            } catch (Throwable t) {
                return null;
            }
        }

        /** 把当前结构写回 Attr.content（nameIdx 不变）。 */
        void rewrite(Attr attr) {
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(code.length + 64);
                DataOutputStream out = new DataOutputStream(bos);
                out.writeShort(maxStack);
                out.writeShort(maxLocals);
                out.writeInt(code.length);
                out.write(code);
                out.writeShort(excCount);
                out.write(exc);
                out.writeShort(attrs.size());
                for (Attr a : attrs) {
                    out.writeShort(a.nameIdx);
                    out.writeInt(a.content.length);
                    out.write(a.content);
                }
                attr.content = bos.toByteArray();
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
    }
}