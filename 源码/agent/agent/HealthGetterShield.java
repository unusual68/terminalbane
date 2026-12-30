package com.terminalbane.agent;

import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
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
 * 【20261224 · 改血读锁】健康 getter 入口闸 / 返回钩 / setter 入口闸 + 全类健康调用点改写（独立 CFT）。
 *
 * <p><b>要治的病</b>：第三方实体类把 {@code getHealth()F} 覆写成自己的假血（例如来自加密槽的
 * 18.2），或在自己的 {@code getHealth} 尾部包一层（Cutter 式尾钩）把 0 血读回假值；而
 * {@code LivingEntity.getHealth} 上的 Mixin 注入又可能被第三方整体替换/冲掉（运行期实锤：注入 0 命中）。
 * 于是“把血钉到 0”永远被读层盖住 ⇒ 目标不死。
 *
 * <p><b>做法（通用、行为/签名判据，不写任何 mod/类名）</b>：注册为独立、可重转换的
 * {@code ClassFileTransformer}（经 {@link TransformerProxy#wrap(Object)} 包装，隐藏外壳收不到
 * retransform 回调，所以这里用普通代理），在类首载与每次 retransform 时做两件事：
 * <ol>
 *   <li><b>声明处插桩</b>（LivingEntity、非框架第三方类、来源在 mods/ 或可写目录的“框架名伪装”
 *       第三方类；以及自己声明了精确核心健康方法的普通框架类——最后一类只插非泛化闸门）：
 *       在目标方法<b>第一条指令</b>插入闸门：</li>
 *   <ul>
 *     <li>{@code getHealth/m_21223_()F}：{@code if (HookBridge.tbHealthLocked(this)) return 0f;}，
 *         并在每个原 {@code freturn} 前插入返回钩 {@code HookBridge.tbHealthGetter(this, raw)}；</li>
 *     <li>{@code getAbsorptionAmount/m_6103_()F} 与静态包装 {@code getAbsorptionAmount/m_6103_(LivingEntity)F}：
 *         {@code if (HookBridge.tbHealthLocked(this/arg0)) return 0f;}（吸收黄血不参与 ERASED/PROTECTED
 *         的“至少 1 血”语义，因此不加返回钩）；</li>
 *     <li>零参 {@code ()F} 的泛化健康 getter（全部大小写不敏感）：名字（小写）以 {@code get} 开头且含
 *         {@code health}（排除 max/absorb/heal/regen/delta/last/sync/modify/display/bar 等，保留 healthPercent）
 *         或含 {@code hp}/{@code hitPoints}/{@code vitality}（如 getHP/getHp/getCurrentHp/getHpPercent，排除
 *         max/regen/bar 等）或等于 {@code getLife}；以及属性式名 {@code health/hp/hitPoints/vitality/life}；
 *         同一套入口闸 + {@code tbHealthGetter(this, raw)} 返回钩；</li>
 *     <li>{@code isAlive/m_6084_/isEntityAlive()Z}：锁定 ⇒ {@code return false}；
 *         {@code isDeadOrDying/m_21224_/isDead/isDying/isEntityDead()Z}：锁定 ⇒ {@code return true}；</li>
 *     <li>{@code setHealth/m_21153_(F)V}：{@code if (HookBridge.tbHealthWriteBlocked(this, arg)) return;}；</li>
 *     <li>静态包装方法：对象参数只能是通用基准类型 {@code LivingEntity} / {@code Entity} /
 *         {@code Object}（不认具体 mod 实体子类，避免把按具体实体类型写表的静态方法误当包装）：
 *         {@code getHealth(LivingEntity)F} 这类无 float 单参包装、原 {@code (LivingEntity,F)F} 形式、
 *         泛化健康 getter 的 {@code (LivingEntity|Entity|Object)F} 与 {@code (...F)F}、
 *         {@code isAlive/isDead...(LivingEntity|Entity|Object)Z}、
 *         {@code getAbsorptionAmount/m_6103_(LivingEntity|Entity|Object)F}、
 *         {@code setHealth(LivingEntity|Entity|Object,F)V}：同一套闸门，对象取第 0 个参数（本地槽 0）。</li>
 *     <li>普通框架类（PD 不来自 mods/可写目录）仅当<b>自己声明</b>了精确核心健康方法
 *         （getHealth/m_21223_()F、isAlive/m_6084_()Z、isDeadOrDying/m_21224_()Z、setHealth/m_21153_(F)V、
 *         getAbsorptionAmount/m_6103_()F）时才插闸；此类只插非泛化闸门，泛化 get*Health* 不插（避免噪音）。
 *         入口闸只在对象命中 HealthLockTable/ERASED 时生效，未锁定的框架对象行为不变。</li>
 *   </ul>
 *   <li><b>调用点改写（原版/Forge/所有 mod 类，排除 JDK/ASM/库与我方）</b>：
 *     <ul>
 *       <li>{@code invokevirtual} 与 {@code invokeinterface}（接口调用同样落到同一实现；桥按对象实际
 *           类反射取方法，故安全。**绝不改 {@code invokespecial}**：super/私有调用的分派目标是固定基类，
 *           改走桥会丢 super 语义甚至递归）：
 *           {@code getHealth/m_21223_()F -> tbGetHealth(Object)F}、
 *           {@code getAbsorptionAmount/m_6103_()F -> tbGetAbsorption(Object)F}、
 *           {@code isAlive/m_6084_/isEntityAlive()Z -> tbIsAlive(Object)Z}、
 *           {@code isDeadOrDying/m_21224_/isDead/isDying/isEntityDead()Z -> tbIsDeadOrDying(Object)Z}、
 *           {@code setHealth/m_21153_(F)V -> tbSetHealth(Object,F)V}；</li>
 *       <li>{@code invokestatic} 包装（对象参数为 LivingEntity/Entity/Object 基准类型）：
 *           {@code getHealth(LivingEntity)F} 无 float 单参包装 → {@code tbGetHealth(Object)F}；
 *           {@code (LivingEntity|Entity|Object,F)F} 的 getHealth/泛化健康 getter →
 *           {@code tbHealthGetter(Object,F)F}；{@code (LivingEntity|Entity|Object)Z} 的
 *           isAlive/isDead...（含 isEntityAlive/isEntityDead）→
 *           {@code tbIsAlive/tbIsDeadOrDying(Object)Z}；{@code getAbsorptionAmount/m_6103_(...)F ->
 *           tbGetAbsorption(Object)F}；{@code setHealth(LivingEntity|Entity|Object,F)V ->
 *           tbSetHealth(Object,F)V}。泛化 getter 的无 float 静态包装没有对应的 1 参桥（不新增 mod 侧
 *           方法），调用点不改写、由声明处闸门（被锁 ⇒ 0/不存活 + 返回钩）覆盖；</li>
 *       <li>方法名本身是健康方法（getHealth/m_21223_/isAlive/m_6084_/isDeadOrDying/m_21224_/
 *           setHealth/m_21153_/getAbsorptionAmount/m_6103_/isDead/isDying/isEntityDead/isEntityAlive，
 *           以及泛化健康 getter 名、getMaxHealth/m_21233_）的方法体<b>内部不改写</b>，避免递归并保留 getter 体语义；</li>
 *       <li>真原版/Forge 框架类（PD 不来自 mods/可写目录）默认只做调用点改写；若自己声明精确核心健康方法，
 *           则额外插非泛化声明处闸门（见上）。框架名但来源在 mods/可写目录的伪装第三方类插全部声明处闸门。</li>
 *     </ul>
 *   </li>
 * </ol>
 *
 * <p><b>重转换与管道顺序（关键）</b>：本 CFT 必须排在主 transformer **之后**（TBAgent 维护
 * {@code ensureHealthAfterMain}）。主 transformer 里的剥覆写（OverrideStripper）会把覆写方法体重写成直调
 * super（从 {@code mv.visitCode()} 重发、丢弃原方法体）；若本盾先跑，它在入口插的闸门会被随后重写掉，
 * 第三方覆写的 getHealth 又能读回假血。retransform 回调（{@code classBeingRedefined != null}）从初始字节
 * 重新走链，本盾会重新插闸并计入 {@code 重转换闸} 计数。
 *
 * <p><b>【20261224 · 内联先于 native 钉住】</b>：主 transformer 在出口调用
 * {@link #processInline(AgentConfig, ClassLoader, String, ProtectionDomain, byte[], boolean)}，把同一套处理
 * 并入**最终字节**后再交给 {@code NativeBridge.pin}（修1295）。原因：native CFLH 会把已钉类的字节直接换回
 * 钉住版本，排在主 transformer 之后的独立 CFT 看不到这份输出；只靠独立 CFT 时，BossEntity 等被主变换剥覆写
 * 后直接钉住的类永远不带闸。内联与独立 CFT 共用同一个纯处理函数，**幂等**：主变换没改的类返回 null（仍由独立
 * CFT 处理）；重复处理已带闸字节时返回 null。内联计数单独记在 {@code INLINE_*}，与前 8 类证据行一起证明
 * "钉住字节含闸"。
 *
 * <p><b>诊断（不刷屏）</b>：{@link #summaryLine()} 追加 覆写闸类/方法、重转换闸类/方法、管道顺序修正次数、
 * 覆写类样、内联闸类/方法/钉住成功失败；重转换回调前 6 个带闸类逐条记日志（后续折叠），普通首载仍按前 12 类
 * 明细折叠。
 *
 * <p><b>为什么声明处闸门必须是“第一条指令”</b>：第三方（如 Cutter）会在 retransform 时往
 * {@code getHealth} 的 {@code freturn} 前插尾钩、往 {@code isDeadOrDying} 头部插钩子。入口闸插在
 * 原方法体最前面 ⇒ 锁定目标在尾钩/原体执行前就返回 0 血/假死，第三方读层永远盖不回来。
 *
 * <p><b>字节码安全</b>：
 * <ul>
 *   <li>只插声明处闸门的类用 {@link StableClassWriter}（离线 {@link ClassHierarchy}）做
 *       {@code COMPUTE_FRAMES | COMPUTE_MAXS}，不用默认 ClassWriter（会 Class.forName 游戏类）；</li>
 *   <li>只改写调用点的类用 {@code new ClassWriter(cr, 0)}：调用目标的栈形状完全不变
 *       （接收者变第 0 参 / 参数类型由 LivingEntity 放宽为 Object），原栈图帧原样保留，
 *       既不改帧也不为每个框架类计算帧；</li>
 *   <li>无匹配的类返回 {@code null}，不重写字节；</li>
 *   <li>非目标方法原样透传；任何异常都放行原字节（fail-open），绝不让盾把类加载弄崩。</li>
 * </ul>
 *
 * <p><b>幂等</b>：先扫一遍目标方法开头是否已有本盾闸门；已有 ⇒ 该法不再重复插。调用点改写后
 * 目标已指向 {@code HookBridge.tb*}（名字不在匹配集合里），再次处理不会再匹配。
 *
 * <p><b>边界</b>：{@code safeMode}、拦截档 0（观测）、{@code healthGetterShield=false} 时不动字节；
 * 仅当目标类所在加载器能看到 {@code com/terminalbane/core/HookBridge} 时才改写（防止 NoClassDefFoundError）。
 * 开关在 {@link AgentConfig#healthGetterShield}（默认 true）。
 */
public final class HealthGetterShield {

    private static final String BRIDGE = "com/terminalbane/core/HookBridge";
    private static final String LIVING = "net/minecraft/world/entity/LivingEntity";
    private static final String LIVING_DESC = "L" + LIVING + ";";
    private static final String ENTITY_DESC = "Lnet/minecraft/world/entity/Entity;";
    private static final String OBJECT_DESC = "Ljava/lang/Object;";

    private static final String TB_LOCKED = "tbHealthLocked";
    private static final String LOCKED_DESC = "(Ljava/lang/Object;)Z";
    private static final String TB_GETTER = "tbHealthGetter";
    private static final String GETTER_DESC = "(Ljava/lang/Object;F)F";
    private static final String TB_WRITE = "tbHealthWriteBlocked";
    private static final String WRITE_DESC = "(Ljava/lang/Object;F)Z";
    private static final String TB_GET_HEALTH = "tbGetHealth";
    private static final String TB_GET_ABSORPTION = "tbGetAbsorption";
    private static final String TB_IS_ALIVE = "tbIsAlive";
    private static final String TB_IS_DEAD = "tbIsDeadOrDying";
    private static final String TB_SET_HEALTH = "tbSetHealth";
    private static final String GET_HEALTH_DESC = "(" + OBJECT_DESC + ")F";
    private static final String BOOL_DESC = "(" + OBJECT_DESC + ")Z";
    private static final String SET_HEALTH_DESC = "(" + OBJECT_DESC + "F)V";

    private static final int KIND_GET = 1;
    private static final int KIND_ALIVE = 2;
    private static final int KIND_DEAD = 3;
    private static final int KIND_SET = 4;
    private static final int KIND_ABSORPTION = 5;

    private static final int CALL_NONE = 0;
    private static final int CALL_GET_HEALTH = 1;
    private static final int CALL_GETTER = 2;
    private static final int CALL_GET_ABSORPTION = 3;
    private static final int CALL_ALIVE = 4;
    private static final int CALL_DEAD = 5;
    private static final int CALL_SET = 6;

    private static final int GATE_NONE = 0;
    private static final int GATE_ALL = 1;
    private static final int GATE_CORE_EXACT = 2;

    /**
     * 泛化健康 getter 名的排除词（小写匹配；先去掉名字里的 {@code health} 再比，避免 {@code heal}
     * 把 {@code health} 自己排除掉）。命中的返回“非健康值读取”：上限/下限、吸收、治疗/再生、
     * 差值/快照、同步、计时/冷却/速率、显示/渲染/条形、缓存/字段/数据、设置/增删改等。
     * 注意：{@code percent} 不排除（保留 healthPercent）；{@code getHitPoints} 是显式别名，不受此表影响。
     */
    private static final String[] HEALTH_NAME_EXCLUDES = {
            "max", "min", "absorb", "heal", "regen", "recover", "gain", "delta",
            "last", "prev", "previous", "old", "sync", "modify", "modifier",
            "cooldown", "timer", "time", "rate", "multiplier", "factor", "bonus",
            "cap", "limit", "display", "bar", "render", "hud", "gui", "client", "server",
            "packet", "data", "field", "table", "map", "cache", "set", "add", "remove",
            "update", "apply", "reset", "clear", "scale", "base", "default", "missing", "lost",
            "tick", "damage", "hurt", "attack", "hit", "weapon", "item", "slot", "cost", "price",
            "name", "text", "label", "key", "event", "sound", "effect", "attribute",
            "potion", "buff", "food", "hunger", "stamina", "mana", "energy", "shield", "armor", "armour"
    };

    /** 已插桩类数 / 方法数（声明处闸门；供自检行 / 测试读取）。 */
    public static final AtomicLong CLASSES = new AtomicLong();
    public static final AtomicLong METHODS = new AtomicLong();
    public static final AtomicLong ALREADY_GATED = new AtomicLong();
    public static final AtomicLong SKIPPED_BRIDGE = new AtomicLong();
    public static final AtomicLong SKIPPED_SOURCE = new AtomicLong();
    public static final AtomicLong ERRORS = new AtomicLong();
    /** 调用点改写：被改写的类数 / 调用点数（供自检行 / 测试读取）。 */
    public static final AtomicLong CALL_CLASSES = new AtomicLong();
    public static final AtomicLong CALLS = new AtomicLong();
    /** 覆写闸：给“自己声明健康/判死覆写”的类插闸的类数/方法数（getHealth/isDeadOrDying 等核心名）。 */
    public static final AtomicLong OVERRIDE_CLASSES = new AtomicLong();
    public static final AtomicLong OVERRIDE_METHODS = new AtomicLong();
    /** 重转换闸：retransform 回调里重新插闸的类数/方法数（验证剥覆写/重转换后闸仍在）。 */
    public static final AtomicLong RETRANSFORM_CLASSES = new AtomicLong();
    public static final AtomicLong RETRANSFORM_METHODS = new AtomicLong();
    /** 管道顺序修正：TBAgent 发现血读闸门 CFT 排在主 transformer 之前并把它重挂到末尾的次数。 */
    public static final AtomicLong ORDER_FIXES = new AtomicLong();
    /** 【20261224 改血读锁·内联】主变换在 native 钉住前并入本盾的统计（证明钉住字节自带闸门）。 */
    public static final AtomicLong INLINE_CALLS = new AtomicLong();
    public static final AtomicLong INLINE_APPLIED = new AtomicLong();
    public static final AtomicLong INLINE_GATED_CLASSES = new AtomicLong();
    public static final AtomicLong INLINE_GATED_METHODS = new AtomicLong();
    public static final AtomicLong INLINE_CALL_CLASSES = new AtomicLong();
    public static final AtomicLong INLINE_CALLS_REWRITTEN = new AtomicLong();
    public static final AtomicLong INLINE_PIN_OK = new AtomicLong();
    public static final AtomicLong INLINE_PIN_FAIL = new AtomicLong();
    private static final AtomicLong INLINE_LOG_COUNT = new AtomicLong();
    private static final AtomicLong INLINE_CALL_LOG_COUNT = new AtomicLong();
    private static final AtomicLong INLINE_PIN_LOG_COUNT = new AtomicLong();
    private static final int INLINE_DETAIL_LOGS = 8;
    private static final int INLINE_PIN_DETAIL_LOGS = 12;
    /** 【20261224】被本盾加闸的类台账（去重、有界）；供外来 CFT 中和后重贴我方字节 + 门禁自证取样。 */
    private static final java.util.concurrent.ConcurrentLinkedQueue<String> GATED_ORDER =
            new java.util.concurrent.ConcurrentLinkedQueue<String>();
    private static final Set<String> GATED_SEEN = ConcurrentHashMap.newKeySet();
    private static final int GATED_MAX = 512;
    private static final int PROOF_MAX = 128;
    /** 最近一次我方输出（带闸字节）的字节级证明：类 → tbHealthLocked×N/tbHealthGetter×M（N 方法@内联/独立）。 */
    private static final java.util.Map<String, String> LAST_PROOF =
            new java.util.concurrent.ConcurrentHashMap<String, String>();
    private static final AtomicLong LOG_COUNT = new AtomicLong();
    private static final AtomicLong CALL_LOG_COUNT = new AtomicLong();
    private static final AtomicLong RETRANSFORM_LOG_COUNT = new AtomicLong();
    private static final int RETRANSFORM_DETAIL_LOGS = 6;
    private static final int DETAIL_LOGS = 12;
    private static final int CALL_DETAIL_LOGS = 6;
    private static final Set<String> SAMPLES = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final Set<String> CALL_SAMPLES = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final Set<String> OVERRIDE_SAMPLES = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final int SAMPLE_MAX = 8;
    private static volatile String lastNote = "-";
    private static volatile String lastCallNote = "";
    private static volatile String lastOverrideNote = "";

    public HealthGetterShield() {
    }

    /**
     * 独立 CFT 委托入口（经 {@link TransformerProxy#wrap(Object)} 调用；本类**不实现**
     * {@code ClassFileTransformer}，避免“实现该接口即被第三方按字节码拒载/挖空”的判定）。
     */
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        try {
            return process(TBAgent.liveCfg(), loader, className, protectionDomain, classfileBuffer,
                    classBeingRedefined != null);
        } catch (Throwable t) {
            long n = ERRORS.incrementAndGet();
            if (n <= 5L) {
                AgentLog.warn("[20261224 血读闸门] 委托入口异常（放行原字节，累计 " + n + "）：" + t);
            }
            AgentLog.count("silent:HealthGetterShield");
            return null;
        }
    }

    /** 纯处理入口（可单测）：返回新字节或 null（无需改动/不满足条件/失败）。 */
    public static byte[] process(AgentConfig cfg, ClassLoader loader, String className,
                                 ProtectionDomain pd, byte[] bytes) {
        return process(cfg, loader, className, pd, bytes, false);
    }

    /**
     * 同 {@link #process(AgentConfig, ClassLoader, String, ProtectionDomain, byte[])}，
     * redefining=true 表示本次是 retransform 回调（classBeingRedefined != null），用于重转换闸门计数/诊断。
     */
    public static byte[] process(AgentConfig cfg, ClassLoader loader, String className,
                                 ProtectionDomain pd, byte[] bytes, boolean redefining) {
        return process(cfg, loader, className, pd, bytes, redefining, false);
    }

    /**
     * 【20261224 改血读锁·内联钉住】主 transformer 在出口（native 钉住前）调用的入口：
     * 与独立 CFT 共用同一套纯处理逻辑，只把计数单列（{@code INLINE_*}）并打「内联」证据行。
     * 返回 null = 无需改动（字节原样；重复处理已带闸字节也返回 null）；幂等。
     */
    public static byte[] processInline(AgentConfig cfg, ClassLoader loader, String className,
                                       ProtectionDomain pd, byte[] bytes, boolean redefining) {
        INLINE_CALLS.incrementAndGet();
        byte[] out = process(cfg, loader, className, pd, bytes, redefining, true);
        if (out != null) {
            INLINE_APPLIED.incrementAndGet();
        }
        return out;
    }

    /**
     * 【20261224 改血读锁·内联钉住】主变换把**内联加闸后的最终字节**交给 NativeBridge.pin 之后回填。
     * 只在前 12 次打证据行（含钉住字节里 tbHealthLocked/tbHealthGetter 的字节级计数），之后折叠。
     */
    static void noteInlinePin(String cn, byte[] pinnedBytes, boolean ok) {
        try {
            if (ok) {
                INLINE_PIN_OK.incrementAndGet();
            } else {
                INLINE_PIN_FAIL.incrementAndGet();
            }
            long n = INLINE_PIN_LOG_COUNT.incrementAndGet();
            if (n <= INLINE_PIN_DETAIL_LOGS) {
                AgentLog.info("[20261224 血读闸门·内联钉住] " + (cn == null ? "?" : cn.replace('/', '.'))
                        + " ⇒ 主变换先并入闸门再钉住（native 钉住=" + (ok ? "成功" : "未成")
                        + "；钉住字节=" + (pinnedBytes == null ? 0 : pinnedBytes.length)
                        + "；字节中含 tbHealthLocked×" + FastScan.countAscii(pinnedBytes, "tbHealthLocked", 512)
                        + "/tbHealthGetter×" + FastScan.countAscii(pinnedBytes, "tbHealthGetter", 512)
                        + "；累计内联钉住成功=" + INLINE_PIN_OK.get() + "/未成=" + INLINE_PIN_FAIL.get()
                        + "）");
            } else if (n == INLINE_PIN_DETAIL_LOGS + 1L) {
                AgentLog.info("[20261224 血读闸门·内联钉住] 后续内联钉住明细折叠（计数见自检行 healthGate=…/内联钉住成功…）");
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:HealthGetterShield");
        }
    }

    private static byte[] process(AgentConfig cfg, ClassLoader loader, String className,
                                  ProtectionDomain pd, byte[] bytes, boolean redefining, boolean inline) {
        if (cfg == null || !cfg.enabled || cfg.safeMode || !cfg.healthGetterShield) {
            return null;
        }
        if (bytes == null || bytes.length < 32) {
            return null;
        }
        try {
            // 先做最便宜的类名/字节预筛，再做档位/配置读取（文件 IO）——避免每类都碰配置文件。
            String cn = className;
            int gateMode;
            final boolean callOk;
            if (cn != null) {
                gateMode = gateEligibility(cn, pd);
                callOk = callEligible(cn);
                if (gateMode == GATE_NONE && !callOk) {
                    return null;
                }
                if (!LIVING.equals(cn) && !maybeHealth(bytes)) {
                    return null;
                }
                if (gateMode == GATE_NONE && callOk && declaresCoreHealth(bytes)) {
                    gateMode = GATE_CORE_EXACT;
                }
            } else {
                // 隐藏类/无名字节：先按字节预筛再看真实类名（便宜，避免对全宇宙做 ASM 解析）。
                if (!maybeHealth(bytes)) {
                    return null;
                }
                cn = new ClassReader(bytes).getClassName();
                if (cn == null) {
                    return null;
                }
                gateMode = gateEligibility(cn, pd);
                callOk = callEligible(cn);
                if (gateMode == GATE_NONE && !callOk) {
                    return null;
                }
                if (gateMode == GATE_NONE && callOk && declaresCoreHealth(bytes)) {
                    gateMode = GATE_CORE_EXACT;
                }
            }
            if (!CounterLevel.atLeast(CounterLevel.NORMAL) || TierAlign.isObserve(cfg)) {
                return null;
            }
            if (!bridgeVisible(loader)) {
                SKIPPED_BRIDGE.incrementAndGet();
                if (LIVING.equals(cn)) {
                    AgentLog.infoOnce("healthGate:bridge:" + cn,
                            "[20261224 血读闸门] " + cn.replace('/', '.')
                                    + " 的加载器看不到 " + BRIDGE + " ⇒ 跳过 getter 闸/调用点改写（防 NoClassDefFoundError）");
                } else {
                    AgentLog.infoOnce("healthGate:bridge:any",
                            "[20261224 血读闸门] 有类加载器看不到 " + BRIDGE + " ⇒ 跳过健康 getter 闸/调用点改写（防 NoClassDefFoundError）");
                }
                return null;
            }
            return rewrite(loader, cn, bytes, gateMode, callOk, redefining, inline);
        } catch (Throwable t) {
            long n = ERRORS.incrementAndGet();
            if (n <= 5L) {
                AgentLog.warn("[20261224 血读闸门] 处理 " + (className == null ? "?" : className)
                        + " 失败（放行原字节，累计 " + n + "）：" + t);
            }
            AgentLog.count("silent:HealthGetterShield");
            return null;
        }
    }

    /** 廉价预筛：常量池里必须出现任一目标方法名（否则无需解析）。大小写不敏感（getHP/getHp/getHEALTH 均过筛）。 */
    private static boolean maybeHealth(byte[] b) {
        // 覆盖 health/Health/HEALTH 全变体、getAbsorptionAmount、isDead/isDying、isAlive/isEntityAlive、
        // getHp/getLife/getHitPoints/getVitality（含大小写变体与 getHpPercent 等）、属性式 hp()/health() 名，
        // 以及精确 SRG 名（m_21223_/m_21224_/m_21153_/m_6084_/m_6103_）。
        // 不用裸 "hp"（会匹配 php/哈希/任意含 hp 的常量串 ⇒ 把大量无关类拖进 ASM）：
        // HP 相关只认 getHp/getHP 大小写形式（"Hp"/"HP"/"gethp"/"_hp"）与精确常量池短名 hp/HP/Hp。
        return ciContains(b, "health")
                || ciContains(b, "alive")
                || ciContains(b, "dead")
                || ciContains(b, "dying")
                || ciContains(b, "absorption")
                || ciContains(b, "gethp")
                || ciContains(b, "getlife")
                || ciContains(b, "hitpoints")
                || ciContains(b, "vitality")
                || ciContains(b, "_hp")
                || FastScan.containsAscii(b, "Hp")
                || FastScan.containsAscii(b, "HP")
                || containsUtf8Constant(b, "hp")
                || containsUtf8Constant(b, "HP")
                || containsUtf8Constant(b, "Hp")
                || ciContains(b, "m_21223_")
                || ciContains(b, "m_21224_")
                || ciContains(b, "m_21153_")
                || ciContains(b, "m_6084_")
                || ciContains(b, "m_6103_");
    }

    /** 常量池精确 UTF8 短名（0x01 + u2 长度 + 字节；用于属性式方法名恰好为 hp/HP/Hp 的类）。 */
    private static boolean containsUtf8Constant(byte[] b, String s) {
        if (b == null || s == null || s.length() == 0 || s.length() > 255) {
            return false;
        }
        int n = s.length();
        byte t0 = 0x01;
        byte t1 = (byte) ((n >>> 8) & 0xFF);
        byte t2 = (byte) (n & 0xFF);
        int limit = b.length - n - 2;
        for (int i = 0; i <= limit; i++) {
            if (b[i] != t0 || b[i + 1] != t1 || b[i + 2] != t2) {
                continue;
            }
            int j = 0;
            while (j < n && b[i + 3 + j] == (byte) s.charAt(j)) {
                j++;
            }
            if (j == n) {
                return true;
            }
        }
        return false;
    }

    /** 字节级大小写不敏感 ASCII 子串扫描（needle 传小写；只对 A-Z 做折叠）。 */
    private static boolean ciContains(byte[] hay, String needleLower) {
        if (hay == null || needleLower == null || needleLower.length() == 0
                || hay.length < needleLower.length()) {
            return false;
        }
        int n = needleLower.length();
        byte first = (byte) needleLower.charAt(0);
        byte firstUp = (byte) (first >= 'a' && first <= 'z' ? first - 32 : first);
        int limit = hay.length - n;
        for (int i = 0; i <= limit; i++) {
            byte h = hay[i];
            if (h != first && h != firstUp) {
                continue;
            }
            int j = 1;
            while (j < n) {
                byte c = hay[i + j];
                if (c >= 'A' && c <= 'Z') {
                    c = (byte) (c + 32);
                }
                if (c != (byte) needleLower.charAt(j)) {
                    break;
                }
                j++;
            }
            if (j == n) {
                return true;
            }
        }
        return false;
    }

    /**
     * 声明处闸门基础资格（不含“框架类自己声明了精确核心健康方法”的字节判据）：
     * - GATE_ALL：LivingEntity、非框架第三方类、来源在 mods/可写目录的框架名伪装类（泛化 get*Health* 也插）；
     * - GATE_NONE：我方、JDK/库与普通框架类；普通框架类若声明精确核心健康方法，process 会升级为
     *   GATE_CORE_EXACT（只插精确核心/非泛化闸门，泛化 get*Health* 仍不插，避免噪音）。
     */
    private static int gateEligibility(String cn, ProtectionDomain pd) {
        if (cn == null) {
            return GATE_NONE;
        }
        // 启动/脚本/启动器基础设施：不插声明闸（Nashorn/ForgeCoreMod/ModLauncher/authlib/Mio/FCL）。
        if (cn.startsWith("org/openjdk/") || cn.startsWith("net/minecraftforge/coremod/")
                || cn.startsWith("cpw/mods/") || cn.startsWith("moe/yushi/")
                || cn.startsWith("com/mio/") || cn.startsWith("com/tungsten/")) {
            return GATE_NONE;
        }
        if (LIVING.equals(cn)) {
            return GATE_ALL;
        }
        if (cn.startsWith("com/terminalbane/")) {
            // 真正我方（agent/mod jar）跳过；来源不是我们的“冒名类”按第三方处理。
            return OursNamespace.isOursSource(cn, pd) ? GATE_NONE : GATE_ALL;
        }
        if (CallFix.isFrameworkClass(cn)) {
            // 【包名伪装】框架名 + 来源在 mods/ 或可写目录（第三方 jar）⇒ 按第三方插全部声明处闸门；
            // 普通框架类（PD 不来自 mods/可写目录）仅当自己声明精确核心健康方法时按 GATE_CORE_EXACT 处理。
            return (ClassOrigin.fromMods(pd) || ClassOrigin.fromWritable(pd)) ? GATE_ALL : GATE_NONE;
        }
        return GATE_ALL;
    }

    /**
     * 普通框架类（GATE_CORE_EXACT）的触发判据：自己声明了任一“精确核心健康方法”（只认实例形态）：
     * getHealth/m_21223_()F、isAlive/m_6084_()Z、isDeadOrDying/m_21224_()Z、setHealth/m_21153_(F)V、
     * getAbsorptionAmount/m_6103_()F。泛化 get*Health*、isDead/isDying 别名与静态包装不作为触发条件。
     */
    private static boolean declaresCoreHealth(byte[] bytes) {
        final boolean[] hit = new boolean[1];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc,
                                             String signature, String[] exceptions) {
                if (hit[0]) {
                    return null;
                }
                if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                    return null;
                }
                if (isCoreHealthMethod(name, desc)) {
                    hit[0] = true;
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return hit[0];
    }

    /** 精确核心健康方法（只认实例描述符；不含静态包装与泛化 get*Health*）。 */
    private static boolean isCoreHealthMethod(String name, String desc) {
        if (name == null || desc == null) {
            return false;
        }
        if (("getHealth".equals(name) || "m_21223_".equals(name)) && "()F".equals(desc)) {
            return true;
        }
        if (("isAlive".equals(name) || "m_6084_".equals(name)) && "()Z".equals(desc)) {
            return true;
        }
        if (("isDeadOrDying".equals(name) || "m_21224_".equals(name)) && "()Z".equals(desc)) {
            return true;
        }
        if (("setHealth".equals(name) || "m_21153_".equals(name)) && "(F)V".equals(desc)) {
            return true;
        }
        return ("getAbsorptionAmount".equals(name) || "m_6103_".equals(name)) && "()F".equals(desc);
    }

    /**
     * 调用点改写资格：除我方、JDK、ASM、常用库与 com.mojang 之外的所有类。
     * net/minecraft、net/minecraftforge、cpw/mods 与所有 mod 类都包含在内（调用点改写只改调用
     * 指令，不动声明，因此对框架类安全）。
     */
    private static boolean callEligible(String cn) {
        if (cn == null || cn.length() == 0 || cn.charAt(0) == '[') {
            return false;
        }
        if (cn.startsWith("com/terminalbane/")
                || cn.startsWith("java/")
                || cn.startsWith("javax/")
                || cn.startsWith("jdk/")
                || cn.startsWith("sun/")
                || cn.startsWith("com/sun/")
                || cn.startsWith("org/objectweb/asm/")
                || cn.startsWith("org/spongepowered/")
                || cn.startsWith("org/openjdk/")          // Nashorn/Forge coremod 脚本运行时：启动极早期，禁改写
                || cn.startsWith("net/minecraftforge/coremod/")
                || cn.startsWith("cpw/mods/")             // ModLauncher 启动链：禁改写
                || cn.startsWith("moe/yushi/")            // authlib-injector 启动器基础设施
                || cn.startsWith("com/mio/")              // FCL/Mio 平台补丁
                || cn.startsWith("com/tungsten/")
                || cn.startsWith("org/lwjgl/")
                || cn.startsWith("io/netty/")
                || cn.startsWith("com/google/")
                || cn.startsWith("it/unimi/")
                || cn.startsWith("org/apache/")
                || cn.startsWith("org/slf4j/")
                || cn.startsWith("com/mojang/")
                || cn.startsWith("kotlin/")) {
            return false;
        }
        return true;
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
            // 退回 BaneTransformer 的缓存探测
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

    /** 精确的 getHealth/m_21223_（含静态包装方法名；大小写不敏感：gethealth/getHEALTH 均算）。 */
    private static boolean isExactHealthGetter(String name) {
        return name != null && ("gethealth".equalsIgnoreCase(name) || "m_21223_".equals(name));
    }

    /** getAbsorptionAmount/m_6103_（大小写不敏感）。 */
    private static boolean isAbsorptionGetter(String name) {
        return name != null && ("getabsorptionamount".equalsIgnoreCase(name) || "m_6103_".equals(name));
    }

    /** 调用点改写与声明处闸门共用的 alive 名（实例/静态一致，大小写不敏感）：isAlive/m_6084_/isEntityAlive。 */
    private static boolean isCallAliveName(String name) {
        return name != null && ("isalive".equalsIgnoreCase(name) || "m_6084_".equals(name)
                || "isentityalive".equalsIgnoreCase(name));
    }

    /** 调用点改写与声明处闸门共用的 dead 名（大小写不敏感）：isDeadOrDying/m_21224_/isDead/isDying/isEntityDead。 */
    private static boolean isCallDeadName(String name) {
        return name != null && ("isdeadordying".equalsIgnoreCase(name) || "m_21224_".equals(name)
                || "isdead".equalsIgnoreCase(name) || "isdying".equalsIgnoreCase(name)
                || "isentitydead".equalsIgnoreCase(name));
    }

    /** 声明处闸门用的 alive 名（与调用点同一集合）。 */
    private static boolean isGateAliveName(String name) {
        return isCallAliveName(name);
    }

    /** 声明处闸门用的 dead 名（与调用点同一集合）。 */
    private static boolean isGateDeadName(String name) {
        return isCallDeadName(name);
    }

    /** setHealth/m_21153_（大小写不敏感）。 */
    private static boolean isSetHealthName(String name) {
        return name != null && ("sethealth".equalsIgnoreCase(name) || "m_21153_".equals(name));
    }

    /** getMaxHealth/m_21233_（大小写不敏感）：自身方法体内不改写调用（避免锁定 0 血时把最大血量算成 0/NaN）。 */
    private static boolean isMaxHealthName(String name) {
        return name != null && ("getmaxhealth".equalsIgnoreCase(name) || "m_21233_".equals(name));
    }

    /** 静态包装对象参数允许的通用基准类型（不认具体 mod 实体子类）：LivingEntity / Entity / Object。 */
    private static boolean staticObjectDesc(String desc) {
        return LIVING_DESC.equals(desc) || ENTITY_DESC.equals(desc) || OBJECT_DESC.equals(desc);
    }

    /**
     * 静态健康包装方法描述符判据：{@code (L<LivingEntity|Entity|Object>;)R} 或
     * {@code (L<LivingEntity|Entity|Object>;F)R}（对象在第 0 个参数/本地槽 0）。
     * <p>为什么只认这三种基准类型：若放开到任意引用，会把按具体实体子类写自定义血表的静态方法
     * （例如 {@code setHealth(SomeModEntity,F)V}）误当通用包装去改写调用点/插写闸，语义就变了。
     */
    private static boolean staticWrapperDesc(String desc, boolean withFloat, String ret) {
        if (desc == null || ret == null || ret.length() != 1) {
            return false;
        }
        String tail = (withFloat ? "F)" : ")") + ret;
        if (desc.length() <= tail.length() + 1 || desc.charAt(0) != '(' || !desc.endsWith(tail)) {
            return false;
        }
        return staticObjectDesc(desc.substring(1, desc.length() - tail.length()));
    }

    /**
     * 泛化健康 getter 名判据（保守，全部大小写不敏感）：
     * <ul>
     *   <li>属性式（property-like）名：health/hp/hitPoints/vitality/life（无 get 前缀）；</li>
     *   <li>get 前缀 + 健康词元：health、hp、hitPoints、vitality（如 getHp/getHP/getCurrentHp/
     *       getHealthPercent/getTrueHealth/getHpPercent），去掉词元后不含任何排除词；getLife 作为别名。</li>
     * </ul>
     * 要求 get 前缀可避免把 readHealth/updateHealth/tickHealth 这类业务方法当成 getter（它们体内的
     * 调用点仍可被改写）；排除词表沿用上限/吸收/治疗/显示/同步/增删改等非“当前血量读取”。只用名字，
     * 不含任何 mod/类名。
     */
    private static boolean isGenericHealthGetter(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        // 属性式健康读取：health()/hp()/hitPoints()/vitality()/life()（只对 ()F / 静态基准包装生效）。
        if ("health".equals(lower) || "hp".equals(lower) || "hitpoints".equals(lower)
                || "vitality".equals(lower) || "life".equals(lower)) {
            return true;
        }
        if (!lower.startsWith("get")) {
            return false;
        }
        if ("gethp".equals(lower) || "getlife".equals(lower) || "getvitality".equals(lower)
                || "gethitpoints".equals(lower)) {
            return true;
        }
        String rest;
        if (lower.indexOf("health") >= 0) {
            rest = lower.replace("health", "");
        } else if (lower.indexOf("hitpoints") >= 0) {
            rest = lower.replace("hitpoints", "");
        } else if (lower.indexOf("vitality") >= 0) {
            rest = lower.replace("vitality", "");
        } else if (lower.indexOf("hp") >= 0) {
            rest = lower.replace("hp", "");
        } else {
            return false;
        }
        for (int i = 0; i < HEALTH_NAME_EXCLUDES.length; i++) {
            if (rest.indexOf(HEALTH_NAME_EXCLUDES[i]) >= 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * 方法本身是否属于健康方法：调用点改写会跳过这些方法体，避免递归并保留 getter 体语义。
     * 包含精确名、isDead/isDying/isEntityDead/isEntityAlive 与泛化健康 getter 名。
     */
    private static boolean isHealthOwnMethod(String name) {
        return isExactHealthGetter(name)
                || isAbsorptionGetter(name)
                || isGateAliveName(name)
                || isGateDeadName(name)
                || isSetHealthName(name)
                || isMaxHealthName(name)
                || isGenericHealthGetter(name);
    }

    /**
     * 声明处目标方法分类：0=非目标；其余见 KIND_*。
     * allowGeneric=false 时只认精确名，不启用泛化 get*Health*（普通框架类的 GATE_CORE_EXACT 口径）。
     */
    private static int kindOf(int access, String name, String desc, boolean allowGeneric) {
        if (name == null || desc == null || name.startsWith("<")) {
            return 0;
        }
        boolean isStatic = (access & Opcodes.ACC_STATIC) != 0;
        boolean get = isExactHealthGetter(name) || (allowGeneric && isGenericHealthGetter(name));
        boolean absorption = isAbsorptionGetter(name);
        boolean alive = isGateAliveName(name);
        boolean dead = isGateDeadName(name);
        boolean set = isSetHealthName(name);
        if (!isStatic) {
            if (get && "()F".equals(desc)) {
                return KIND_GET;
            }
            if (absorption && "()F".equals(desc)) {
                return KIND_ABSORPTION;
            }
            if (alive && "()Z".equals(desc)) {
                return KIND_ALIVE;
            }
            if (dead && "()Z".equals(desc)) {
                return KIND_DEAD;
            }
            if (set && "(F)V".equals(desc)) {
                return KIND_SET;
            }
        } else {
            // 静态健康包装方法（对象参数只认 LivingEntity/Entity/Object 基准类型）：对象在第 0 个参数（本地槽 0）。
            // 覆盖 getHealth(LivingEntity)F / (Entity)F / (Object)F 这类无 float 单参包装，以及
            // (LivingEntity,F)F 等原有形式、isAlive/isDead(LivingEntity|Entity|Object)Z、setHealth(...,F)V。
            if (get && (staticWrapperDesc(desc, false, "F") || staticWrapperDesc(desc, true, "F"))) {
                return KIND_GET;
            }
            if (absorption && staticWrapperDesc(desc, false, "F")) {
                return KIND_ABSORPTION;
            }
            if (alive && staticWrapperDesc(desc, false, "Z")) {
                return KIND_ALIVE;
            }
            if (dead && staticWrapperDesc(desc, false, "Z")) {
                return KIND_DEAD;
            }
            if (set && staticWrapperDesc(desc, true, "V")) {
                return KIND_SET;
            }
        }
        return 0;
    }

    /**
     * 调用点分类：0=不改写；其余见 CALL_*。
     * 处理 invokevirtual 与 invokeinterface（同一套健康名/描述符；桥按对象实际类反射取方法），
     * **不改 invokespecial**（super/私有调用目标固定，改走桥会丢 super 语义甚至递归），
     * 以及 invokestatic 静态包装（对象参数只认 LivingEntity/Entity/Object 基准类型）。
     */
    private static int callKindOf(int opcode, String name, String desc) {
        if (name == null || desc == null) {
            return CALL_NONE;
        }
        if (opcode == Opcodes.INVOKEVIRTUAL || opcode == Opcodes.INVOKEINTERFACE) {
            if ("()F".equals(desc)) {
                if (isExactHealthGetter(name)) {
                    return CALL_GET_HEALTH;
                }
                if (isAbsorptionGetter(name)) {
                    return CALL_GET_ABSORPTION;
                }
            } else if ("()Z".equals(desc)) {
                if (isCallAliveName(name)) {
                    return CALL_ALIVE;
                }
                if (isCallDeadName(name)) {
                    return CALL_DEAD;
                }
            } else if ("(F)V".equals(desc)) {
                if (isSetHealthName(name)) {
                    return CALL_SET;
                }
            }
            return CALL_NONE;
        }
        if (opcode == Opcodes.INVOKESTATIC) {
            if (staticWrapperDesc(desc, false, "F")) {
                // 无 float 单参静态包装：精确 getHealth → tbGetHealth(Object)F；吸收 → tbGetAbsorption(Object)F。
                if (isExactHealthGetter(name)) {
                    return CALL_GET_HEALTH;
                }
                if (isAbsorptionGetter(name)) {
                    return CALL_GET_ABSORPTION;
                }
                // 泛化 getter 的无 float 单参包装：mod 侧桥没有 (Object)F 形态的“raw 返回钩”，
                // 调用点不改写（声明处闸门已覆盖被锁⇒0/不存活 与返回钩）。
                return CALL_NONE;
            }
            if (staticWrapperDesc(desc, true, "F")
                    && (isExactHealthGetter(name) || isGenericHealthGetter(name))) {
                return CALL_GETTER;
            }
            if (staticWrapperDesc(desc, false, "Z")) {
                if (isCallAliveName(name)) {
                    return CALL_ALIVE;
                }
                if (isCallDeadName(name)) {
                    return CALL_DEAD;
                }
            }
            if (staticWrapperDesc(desc, true, "V") && isSetHealthName(name)) {
                return CALL_SET;
            }
        }
        return CALL_NONE;
    }

    /** 两遍：先找声明处目标方法/已有闸门，再扫调用点，最后按需写入。 */
    private static byte[] rewrite(final ClassLoader loader, final String cn, byte[] bytes,
                                  int gateMode, boolean callOk, boolean redefining, boolean inline) {
        // ---------- 第 1 遍：声明处目标方法 + 已有闸门（仅 gateMode != GATE_NONE 的类） ----------
        final boolean allowGeneric = gateMode == GATE_ALL;
        final Map<String, Integer> kinds = new LinkedHashMap<String, Integer>();
        final Set<String> gated = new LinkedHashSet<String>();
        if (gateMode != GATE_NONE) {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                 String signature, String[] exceptions) {
                    int kind = kindOf(access, name, desc, allowGeneric);
                    if (kind == 0 || (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                        return null;
                    }
                    final String key = name + desc;
                    final int k = kind;
                    kinds.put(key, Integer.valueOf(kind));
                    return new MethodVisitor(Opcodes.ASM9) {
                        private int stage = 0;
                        private boolean done;

                        private void other() {
                            if (!done && stage < 4) {
                                stage = -1;
                                done = true;
                            }
                        }

                        @Override
                        public void visitVarInsn(int opcode, int var) {
                            if (done) {
                                return;
                            }
                            if (k == KIND_SET) {
                                if (stage == 0 && opcode == Opcodes.ALOAD && var == 0) {
                                    stage = 1;
                                } else if (stage == 1 && opcode == Opcodes.FLOAD && var == 1) {
                                    stage = 2;
                                } else {
                                    other();
                                }
                            } else {
                                if (stage == 0 && opcode == Opcodes.ALOAD && var == 0) {
                                    stage = 1;
                                } else {
                                    other();
                                }
                            }
                        }

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String mname,
                                                    String mdesc, boolean isInterface) {
                            if (done) {
                                return;
                            }
                            if (k == KIND_SET) {
                                if (stage == 2 && opcode == Opcodes.INVOKESTATIC && BRIDGE.equals(owner)
                                        && TB_WRITE.equals(mname) && WRITE_DESC.equals(mdesc)) {
                                    stage = 3;
                                } else {
                                    other();
                                }
                            } else {
                                if (stage == 1 && opcode == Opcodes.INVOKESTATIC && BRIDGE.equals(owner)
                                        && TB_LOCKED.equals(mname) && LOCKED_DESC.equals(mdesc)) {
                                    stage = 2;
                                } else {
                                    other();
                                }
                            }
                        }

                        @Override
                        public void visitJumpInsn(int opcode, Label label) {
                            if (done) {
                                return;
                            }
                            int need = (k == KIND_SET) ? 3 : 2;
                            if (stage == need && opcode == Opcodes.IFEQ) {
                                stage = 4;
                                done = true;
                                gated.add(key);
                            } else {
                                other();
                            }
                        }

                        @Override
                        public void visitInsn(int opcode) {
                            other();
                        }

                        @Override
                        public void visitIntInsn(int opcode, int operand) {
                            other();
                        }

                        @Override
                        public void visitTypeInsn(int opcode, String type) {
                            other();
                        }

                        @Override
                        public void visitFieldInsn(int opcode, String owner, String name, String desc) {
                            other();
                        }

                        @Override
                        public void visitLdcInsn(Object value) {
                            other();
                        }

                        @Override
                        public void visitIincInsn(int var, int increment) {
                            other();
                        }

                        @Override
                        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
                            other();
                        }

                        @Override
                        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
                            other();
                        }

                        @Override
                        public void visitMultiANewArrayInsn(String desc, int numDimensions) {
                            other();
                        }

                        @Override
                        public void visitInvokeDynamicInsn(String name, String desc,
                                                           org.objectweb.asm.Handle bsm, Object... args) {
                            other();
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }

        final Set<String> toGate = new LinkedHashSet<String>();
        for (Map.Entry<String, Integer> e : kinds.entrySet()) {
            if (gated.contains(e.getKey())) {
                ALREADY_GATED.incrementAndGet();
            } else {
                toGate.add(e.getKey());
            }
        }

        // ---------- 第 2 遍：调用点扫描（仅 call-eligible 类；跳过健康方法体） ----------
        final Set<String> callMethods = new LinkedHashSet<String>();
        final int[] callSites = new int[1];
        if (callOk) {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                 String signature, String[] exceptions) {
                    if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                        return null;
                    }
                    if (isHealthOwnMethod(name)) {
                        return null;
                    }
                    final String key = name + desc;
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String mname,
                                                    String mdesc, boolean isInterface) {
                            if (callKindOf(opcode, mname, mdesc) != CALL_NONE) {
                                callMethods.add(key);
                                callSites[0]++;
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }

        if (toGate.isEmpty() && callSites[0] == 0) {
            return null;
        }

        // ---------- 写入：只有调用点改写 ⇒ 原帧保留；有声明处闸门 ⇒ 计算帧 ----------
        ClassReader cr = new ClassReader(bytes);
        ClassWriter cw;
        if (toGate.isEmpty()) {
            cw = new ClassWriter(cr, 0);
        } else {
            cw = new StableClassWriter(cr, ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS, loader);
        }
        final boolean rewriteCalls = callSites[0] > 0;
        cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc,
                                             String signature, String[] exceptions) {
                MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                if (mv == null) {
                    return null;
                }
                String key = name + desc;
                Integer kindObj = kinds.get(key);
                if (kindObj != null && toGate.contains(key)) {
                    mv = new GateMethodVisitor(mv, kindObj.intValue());
                }
                if (rewriteCalls && callMethods.contains(key)) {
                    mv = new CallMethodVisitor(mv);
                }
                return mv;
            }
        }, 0);
        byte[] out = cw.toByteArray();
        if (out == null || Arrays.equals(out, bytes)) {
            return null;
        }

        final int gateCount = toGate.size();
        final int callCount = callSites[0];
        final int overrideCount = countOverrideMethods(toGate);
        // 【20261224 改血读锁·内联钉住】内联（主变换出口）单独计数 + 证据行：证明 native 钉住前的字节已带闸。
        if (inline) {
            if (callCount > 0) {
                INLINE_CALL_CLASSES.incrementAndGet();
                INLINE_CALLS_REWRITTEN.addAndGet(callCount);
            }
            if (gateCount > 0) {
                INLINE_GATED_CLASSES.incrementAndGet();
                INLINE_GATED_METHODS.addAndGet(gateCount);
                long il = INLINE_LOG_COUNT.incrementAndGet();
                if (il <= INLINE_DETAIL_LOGS) {
                    AgentLog.info("[20261224 血读闸门·内联] " + cn.replace('/', '.') + "#"
                            + describeMethods(toGate) + " ⇒ 内联血闸已并入最终字节（主变换后、登记/native 钉住前）：入口闸 "
                            + gateCount + " 个方法" + (callCount > 0 ? "＋调用点改写 " + callCount + " 处" : "")
                            + (overrideCount > 0 ? "；覆写闸=" + overrideCount : "")
                            + "（累计内联闸类=" + INLINE_GATED_CLASSES.get() + "/方法=" + INLINE_GATED_METHODS.get() + "）");
                } else if (il == INLINE_DETAIL_LOGS + 1L) {
                    AgentLog.info("[20261224 血读闸门·内联] 后续内联血闸明细折叠（计数见自检行 healthGate=…/内联闸类…）");
                }
            } else if (callCount > 0) {
                long ic = INLINE_CALL_LOG_COUNT.incrementAndGet();
                if (ic <= 4L) {
                    AgentLog.info("[20261224 血读闸门·内联] " + cn.replace('/', '.') + "#"
                            + describeMethods(callMethods) + " ⇒ 内联血闸改写调用点 " + callCount
                            + " 处（累计内联调用类=" + INLINE_CALL_CLASSES.get() + "/调用="
                            + INLINE_CALLS_REWRITTEN.get() + "）");
                }
            }
        }

        String gateSample = null;
        if (gateCount > 0) {
            CLASSES.incrementAndGet();
            METHODS.addAndGet(gateCount);
            gateSample = cn.replace('/', '.') + "#" + describeMethods(toGate);
            rememberSample(gateSample);
            lastNote = gateSample;
            // 【20261224】门禁台账 + 我方输出字节级证明（重贴/自证用；有界，失败不影响插桩）
            try {
                if (GATED_SEEN.add(cn) && GATED_ORDER.size() < GATED_MAX) {
                    GATED_ORDER.add(cn);
                }
                if (LAST_PROOF.size() >= PROOF_MAX && !LAST_PROOF.containsKey(cn)) {
                    LAST_PROOF.clear();
                }
                LAST_PROOF.put(cn, "tbHealthLocked×" + FastScan.countAscii(out, "tbHealthLocked", 64)
                        + "/tbHealthGetter×" + FastScan.countAscii(out, "tbHealthGetter", 64)
                        + "（" + gateCount + " 方法@" + (inline ? "内联" : "独立") + "）");
            } catch (Throwable ignored) {
                AgentLog.count("silent:HealthGetterShield");
            }
            if (overrideCount > 0) {
                OVERRIDE_CLASSES.incrementAndGet();
                OVERRIDE_METHODS.addAndGet(overrideCount);
                String osample = cn.replace('/', '.') + "#" + describeOverrideMethods(toGate);
                rememberOverrideSample(osample);
                lastOverrideNote = osample;
            }
            if (redefining) {
                RETRANSFORM_CLASSES.incrementAndGet();
                RETRANSFORM_METHODS.addAndGet(gateCount);
                long ro = RETRANSFORM_LOG_COUNT.incrementAndGet();
                if (ro <= RETRANSFORM_DETAIL_LOGS && !inline) {
                    AgentLog.info("[20261224 血读闸门] 重转换闸 " + gateSample + "（本类闸门=" + gateCount
                            + (overrideCount > 0 ? "；覆写=" + describeOverrideMethods(toGate) : "")
                            + (callCount > 0 ? "；调用点改写 " + callCount + " 处" : "")
                            + "；累计重转换闸类=" + RETRANSFORM_CLASSES.get()
                            + "/方法=" + RETRANSFORM_METHODS.get() + "）");
                } else if (ro == RETRANSFORM_DETAIL_LOGS + 1L && !inline) {
                    AgentLog.info("[20261224 血读闸门] 后续重转换闸明细折叠（计数见自检行 healthGate=…）");
                }
            }
        }
        String callSample = null;
        if (callCount > 0) {
            CALL_CLASSES.incrementAndGet();
            CALLS.addAndGet(callCount);
            callSample = cn.replace('/', '.') + "#" + describeMethods(callMethods);
            rememberCallSample(callSample);
            lastCallNote = callSample;
        }

        if (gateCount > 0 && !inline) {
            long order = LOG_COUNT.incrementAndGet();
            if (order <= DETAIL_LOGS) {
                AgentLog.info("[20261224 血读闸门] " + gateSample + " ⇒ 健康读/判死入口闸已插入（本类 " + gateCount
                        + " 个方法" + (overrideCount > 0 ? "；覆写闸=" + overrideCount : "")
                        + (callCount > 0 ? "；调用点改写 " + callCount + " 处" : "")
                        + "；累计类=" + CLASSES.get() + " 方法=" + METHODS.get()
                        + (gated.isEmpty() ? "" : "；已存在跳过=" + gated.size()) + "）");
            } else if (order == DETAIL_LOGS + 1L) {
                AgentLog.info("[20261224 血读闸门] 后续类明细折叠（计数见自检行 healthGate=…）");
            }
        } else if (callCount > 0 && !inline) {
            long order = CALL_LOG_COUNT.incrementAndGet();
            if (order <= CALL_DETAIL_LOGS) {
                AgentLog.info("[20261224 血读闸门] 调用点改写 " + callSample + "（本类 " + callCount
                        + " 处；累计调用类=" + CALL_CLASSES.get() + " 调用=" + CALLS.get() + "）");
            } else if (order == CALL_DETAIL_LOGS + 1L) {
                AgentLog.info("[20261224 血读闸门] 后续调用点改写明细折叠（计数见自检行 healthGate=…）");
            }
        }
        return out;
    }

    /** 这些被插闸的方法里，有多少是“健康/判死覆写”核心名（getHealth/isDeadOrDying/setHealth 等）。 */
    private static int countOverrideMethods(Set<String> keys) {
        int n = 0;
        for (String k : keys) {
            if (isOverrideHealthKey(k)) {
                n++;
            }
        }
        return n;
    }

    /** 是不是核心健康/判死覆写方法名（去描述符后精确匹配；不含泛化 get*Health*）。 */
    private static boolean isOverrideHealthKey(String key) {
        if (key == null) {
            return false;
        }
        int p = key.indexOf('(');
        String n = p > 0 ? key.substring(0, p) : key;
        return "getHealth".equals(n) || "m_21223_".equals(n)
                || "isDeadOrDying".equals(n) || "m_21224_".equals(n)
                || "isAlive".equals(n) || "m_6084_".equals(n)
                || "setHealth".equals(n) || "m_21153_".equals(n)
                || "getAbsorptionAmount".equals(n) || "m_6103_".equals(n)
                || "isDead".equals(n) || "isDying".equals(n)
                || "isEntityDead".equals(n) || "isEntityAlive".equals(n);
    }

    /** 覆写核心方法名清单（供日志样例，最多 6 个）。 */
    private static String describeOverrideMethods(Set<String> keys) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String k : keys) {
            if (!isOverrideHealthKey(k)) {
                continue;
            }
            if (n >= 6) {
                sb.append(",…");
                break;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            int p = k.indexOf('(');
            sb.append(p > 0 ? k.substring(0, p) : k);
            n++;
        }
        return sb.toString();
    }

    /** 生成方法名清单（供日志样例，最多 6 个）。 */
    private static String describeMethods(Set<String> keys) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String k : keys) {
            if (n >= 6) {
                sb.append(",…");
                break;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            int p = k.indexOf('(');
            sb.append(p > 0 ? k.substring(0, p) : k);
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

    private static void rememberCallSample(String s) {
        try {
            if (CALL_SAMPLES.size() < SAMPLE_MAX) {
                CALL_SAMPLES.add(s);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void rememberOverrideSample(String s) {
        try {
            if (OVERRIDE_SAMPLES.size() < SAMPLE_MAX) {
                OVERRIDE_SAMPLES.add(s);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String joinSamples(Set<String> samples, String fallback, int cap) {
        try {
            if (samples.isEmpty()) {
                return fallback == null ? "" : fallback;
            }
            StringBuilder sb = new StringBuilder();
            for (String s : samples) {
                if (sb.length() > 0) {
                    sb.append('、');
                }
                sb.append(s);
                if (sb.length() > cap) {
                    sb.append("…");
                    break;
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return fallback == null ? "" : fallback;
        }
    }

    /** 【20261224】最近被本盾加闸的类（斜杠名，去重；最新在后；最多 max 个）。 */
    static java.util.List<String> recentGated(int max) {
        java.util.List<String> all = new java.util.ArrayList<String>();
        try {
            java.util.Iterator<String> it = GATED_ORDER.iterator();
            while (it.hasNext()) {
                all.add(it.next());
            }
        } catch (Throwable ignored) {
        }
        if (all.size() <= max) {
            return all;
        }
        return new java.util.ArrayList<String>(all.subList(all.size() - max, all.size()));
    }

    /** 【20261224】最近一次我方输出的字节级证明（tbHealthLocked×N/tbHealthGetter×M）；没加过闸返回 null。 */
    static String lastProofFor(String slash) {
        try {
            return slash == null ? null : LAST_PROOF.get(slash);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 自检行片段。 */
    static String summaryLine() {
        String sample = joinSamples(SAMPLES, lastNote, 160);
        String callSample = joinSamples(CALL_SAMPLES, lastCallNote, 160);
        String overrideSample = joinSamples(OVERRIDE_SAMPLES, lastOverrideNote, 110);
        return "healthGate=类" + CLASSES.get() + "/方法" + METHODS.get()
                + "/已存在" + ALREADY_GATED.get() + "/桥不可见" + SKIPPED_BRIDGE.get()
                + "/错误" + ERRORS.get()
                + "/调用类" + CALL_CLASSES.get() + "/调用" + CALLS.get()
                + "/覆写闸类" + OVERRIDE_CLASSES.get() + "/方法" + OVERRIDE_METHODS.get()
                + "/重转换闸类" + RETRANSFORM_CLASSES.get() + "/方法" + RETRANSFORM_METHODS.get()
                + "/顺序修正" + ORDER_FIXES.get()
                + "/内联处理" + INLINE_CALLS.get() + "/内联出闸" + INLINE_APPLIED.get()
                + "/内联闸类" + INLINE_GATED_CLASSES.get() + "/方法" + INLINE_GATED_METHODS.get()
                + "/内联调用类" + INLINE_CALL_CLASSES.get() + "/调用" + INLINE_CALLS_REWRITTEN.get()
                + "/内联钉住成功" + INLINE_PIN_OK.get() + "/未成" + INLINE_PIN_FAIL.get()
                + "（样例：" + sample
                + (callSample.length() == 0 ? "" : "；调用：" + callSample)
                + (overrideSample.length() == 0 ? "" : "；覆写：" + overrideSample) + "）";
    }

    /** 实际插桩的 MethodVisitor：入口闸在第一条指令，健康值 getter 的每个 freturn 前加返回钩。 */
    private static final class GateMethodVisitor extends MethodVisitor {
        private final int kind;

        GateMethodVisitor(MethodVisitor mv, int kind) {
            super(Opcodes.ASM9, mv);
            this.kind = kind;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            Label orig = new Label();
            if (kind == KIND_SET) {
                super.visitVarInsn(Opcodes.ALOAD, 0);
                super.visitVarInsn(Opcodes.FLOAD, 1);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, TB_WRITE, WRITE_DESC, false);
                super.visitJumpInsn(Opcodes.IFEQ, orig);
                super.visitInsn(Opcodes.RETURN);
                super.visitLabel(orig);
            } else {
                super.visitVarInsn(Opcodes.ALOAD, 0);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, TB_LOCKED, LOCKED_DESC, false);
                super.visitJumpInsn(Opcodes.IFEQ, orig);
                if (kind == KIND_GET) {
                    // 入口闸命中诊断：锁定分支借 tbHealthGetter(this, 0f) 打点（HookBridge 内会累计
                    // TB_HEALTH_LOCK_HITS 并在前 10/每 5000 次打「getHealth 读回锁定为 0」），
                    // 返回值丢弃、仍以 FCONST_0 返回，确保入口恒 0（即使锁态在两次调用间瞬时变化）。
                    super.visitVarInsn(Opcodes.ALOAD, 0);
                    super.visitInsn(Opcodes.FCONST_0);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, TB_GETTER, GETTER_DESC, false);
                    super.visitInsn(Opcodes.POP);
                    super.visitInsn(Opcodes.FCONST_0);
                    super.visitInsn(Opcodes.FRETURN);
                } else if (kind == KIND_ABSORPTION) {
                    super.visitInsn(Opcodes.FCONST_0);
                    super.visitInsn(Opcodes.FRETURN);
                } else if (kind == KIND_ALIVE) {
                    super.visitInsn(Opcodes.ICONST_0);
                    super.visitInsn(Opcodes.IRETURN);
                } else {
                    super.visitInsn(Opcodes.ICONST_1);
                    super.visitInsn(Opcodes.IRETURN);
                }
                super.visitLabel(orig);
            }
        }

        @Override
        public void visitInsn(int opcode) {
            if (kind == KIND_GET && opcode == Opcodes.FRETURN) {
                // 栈顶是原始 float（1 槽）；[raw] --aload_0--> [raw, this] --swap--> [this, raw]
                super.visitVarInsn(Opcodes.ALOAD, 0);
                super.visitInsn(Opcodes.SWAP);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, TB_GETTER, GETTER_DESC, false);
                super.visitInsn(Opcodes.FRETURN);
                return;
            }
            super.visitInsn(opcode);
        }
    }

    /**
     * 调用点改写 MethodVisitor：把匹配的 invokevirtual/invokestatic 换成 HookBridge 静态调用。
     * 栈形状与返回类型保持不变（接收者/首个参数改为 Object），因此不改帧也仍然合法。
     */
    private static final class CallMethodVisitor extends MethodVisitor {
        CallMethodVisitor(MethodVisitor mv) {
            super(Opcodes.ASM9, mv);
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean isInterface) {
            int kind = callKindOf(opcode, name, desc);
            if (kind == CALL_NONE) {
                super.visitMethodInsn(opcode, owner, name, desc, isInterface);
                return;
            }
            String target;
            String targetDesc;
            switch (kind) {
                case CALL_GET_HEALTH:
                    target = TB_GET_HEALTH;
                    targetDesc = GET_HEALTH_DESC;
                    break;
                case CALL_GETTER:
                    target = TB_GETTER;
                    targetDesc = GETTER_DESC;
                    break;
                case CALL_GET_ABSORPTION:
                    target = TB_GET_ABSORPTION;
                    targetDesc = GET_HEALTH_DESC;
                    break;
                case CALL_ALIVE:
                    target = TB_IS_ALIVE;
                    targetDesc = BOOL_DESC;
                    break;
                case CALL_DEAD:
                    target = TB_IS_DEAD;
                    targetDesc = BOOL_DESC;
                    break;
                case CALL_SET:
                    target = TB_SET_HEALTH;
                    targetDesc = SET_HEALTH_DESC;
                    break;
                default:
                    super.visitMethodInsn(opcode, owner, name, desc, isInterface);
                    return;
            }
            super.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, target, targetDesc, false);
        }
    }
}
