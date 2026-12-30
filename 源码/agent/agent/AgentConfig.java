package com.terminalbane.agent;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * agent 配置：优先读 properties 文件；不存在时写出一份默认配置，便于用户以后改。
 * <p>
 * 路径由启动参数决定：{@code -javaagent:terminalbane-agent.jar=<配置文件路径>}；
 * 不传时用默认路径 {@link #DEFAULT_CONFIG}。
 */
public final class AgentConfig {

    public static final String DEFAULT_CONFIG = "/storage/emulated/0/FCL/terminalbane-agent.properties";

    /** 总开关。 */
    public boolean enabled = true;

    /** 对手类前缀（contains 匹配）。 */
    public final List<String> prefixes = new ArrayList<String>();

    /** 在对手类里被强制“返回默认值”的方法名。 */
    /**
     * 【接手轮 · 复核 P1-3】改成**写时复制**列表。
     *
     * <p>为什么：这张名单在**运行期被别的线程改**（学前缀 / 豁免摘除 / 渲染静默），而读方是
     * {@code for-each}（{@code AgentConfig:271}、{@code BytecodeEditor:49/52/465}）⇒ 普通
     * {@code ArrayList} 会抛 {@code ConcurrentModificationException} / 越界，且异常被上层吞掉
     * ⇒ 表现是「封印静默失效 / 闸门判据翻转」，属最难查的那一类。
     * 写成 {@code CopyOnWriteArrayList} 后：读迭代拿快照、写是复制，代价只在**写入时**
     * （这几张表写入次数极少、读极多）⇒ 正合适。
     */
    public final List<String> sealMethods = new java.util.concurrent.CopyOnWriteArrayList<String>();

    /** 整类封印（类名 contains 匹配 → 该类除构造器外全部方法封印）。 */
    /**
     * 【接手轮 · 复核 P1-3】改成**写时复制**列表。
     *
     * <p>为什么：这张名单在**运行期被别的线程改**（学前缀 / 豁免摘除 / 渲染静默），而读方是
     * {@code for-each}（{@code AgentConfig:271}、{@code BytecodeEditor:49/52/465}）⇒ 普通
     * {@code ArrayList} 会抛 {@code ConcurrentModificationException} / 越界，且异常被上层吞掉
     * ⇒ 表现是「封印静默失效 / 闸门判据翻转」，属最难查的那一类。
     * 写成 {@code CopyOnWriteArrayList} 后：读迭代拿快照、写是复制，代价只在**写入时**
     * （这几张表写入次数极少、读极多）⇒ 正合适。
     */
    public final List<String> sealClasses = new java.util.concurrent.CopyOnWriteArrayList<String>();

    /** 精确封印（第28轮修13）：形如 "core/transformer/FieldAccessTransformer#universalTransform"
     * （类名 contains 匹配 + 方法名相等）——比整类封印安全：不会误伤构造函数依赖的流式方法。 */
    /**
     * 【接手轮 · 复核 P1-3】改成**写时复制**列表。
     *
     * <p>为什么：这张名单在**运行期被别的线程改**（学前缀 / 豁免摘除 / 渲染静默），而读方是
     * {@code for-each}（{@code AgentConfig:271}、{@code BytecodeEditor:49/52/465}）⇒ 普通
     * {@code ArrayList} 会抛 {@code ConcurrentModificationException} / 越界，且异常被上层吞掉
     * ⇒ 表现是「封印静默失效 / 闸门判据翻转」，属最难查的那一类。
     * 写成 {@code CopyOnWriteArrayList} 后：读迭代拿快照、写是复制，代价只在**写入时**
     * （这几张表写入次数极少、读极多）⇒ 正合适。
     */
    public final List<String> sealTargets = new java.util.concurrent.CopyOnWriteArrayList<String>();

    /** 【修744】就绪门豁免：这些类（子串，小写斜杠）在**世界就绪前**也允许应用通用调用点修复。
     *  <p>为什么需要：修626 就绪门会跳过"就绪前的第三方类"；某些第三方类在 {@code <clinit>} 中调用
     *  {@code Instrumentation.appendToBootstrapClassLoaderSearch/appendToSystemClassLoaderSearch}，
     *  可能在就绪门之前触发 libinstrument 崩溃，通用调用点规则够不到它。
     *  <p>只填"必须提前处理的类"（默认空 = 旧行为）；运行时名单外仍走就绪门；不预置任何第三方名单。 */
    public final List<String> preReadyCallFixAllow = new java.util.concurrent.CopyOnWriteArrayList<String>();

    /** 【修744】就绪门豁免判据（子串匹配，大小写不敏感）。 */
    public boolean preReadyCallFixAllowed(String classSlash) {
        if (classSlash == null || preReadyCallFixAllow.isEmpty()) {
            return false;
        }
        String c = classSlash.replace('.', '/').toLowerCase(java.util.Locale.ROOT);
        for (String s : preReadyCallFixAllow) {
            if (s != null && s.length() > 2 && c.contains(s)) {
                return true;
            }
        }
        return false;
    }

    /** 【修273】外来方法名封杀（只限 com/terminalbane/* 类）：m_172993_/callGetFov 等注入方法 → 恒返回默认值。 */
    public boolean sealForeignNames = false;
    /** 【第32轮修291 · 取长补短⑪】偏移量探测（开：启动时记录 klassOffset/数组基址/字段偏移等，只探测不执行 shellcode）。 */
    public boolean offsetProbe = true;
    /** 【第32轮修291 · 取长补短⑤】自用动态加载 agent（attach 自身 jar；默认关，避免在不支持 attach 的运行时产生噪音）。 */
    public boolean selfAttach = true;
    /** 【修299】默认改为 **true**：与 `TBAgent.agentmain` 的**幂等守卫**配套——重复挂载会被检测并直接返回，
     *  因此「自己再挂一次」的通道可以安全常开（用途：运行期自愈/热更新；JVM 无 attach 提供者时只留一条日志）。 */
    /** 【修300 · All-return 接线（B 路线）】对手「守卫 / 表对象」自动哑火开关。
     *  【2026-10-21 · 设计哲通用做法2】默认 **false**：按形状扫全类属于“全面”而非“精准”，
     *  容易把正常容器/守卫类一起封。要用请显式 `tableSilence=true`，并先看台账命中面。 */
    public boolean tableSilence = false;
    /** 【修300】命中数超此阈值 ⇒ 只记账不改写（防判据写宽误伤一片；默认 32）。 */
    public int tableSilenceMax = 32;
    /** 【修300】守卫词（逗号分隔；留空用内置默认：safe/protect/guard/shield/seal/clone/copy/twin/mirror/backup/fallback）。 */
    public String tableSilenceGuardWords = "";
    /** 【修300】容器词（逗号分隔；留空用内置默认：map/table/cache/set/list/data/...）。 */
    public String tableSilenceBoxWords = "";
    /** 【修302 · 深挖「渲染回调画假模型」】对手渲染事件回调的**方法级哑火**开关。
     *  true（默认）⇒ 判据 = 第三方来源 × 方法形参含 Render*Event × 渲染形状词（render/beam/shockwave/vfx/...）
     *  ⇒ 这些回调恒返回默认值 ⇒ 即使它走「事件兜底渲染」也画不出东西。
     *  关闭方式：properties 里写 `renderSilence=false`。 */
    public boolean renderSilence = true;
    /** 【修302】true ⇒ 放开「渲染形状词」这一层（所有第三方 Render*Event 回调一律哑火；默认 false）。 */
    public boolean renderSilenceAll = false;
    /** 【修302】命中方法数超此阈值 ⇒ 只记账不改写（默认 48）。 */
    public int renderSilenceMax = 48;
    /**
     * 【修654d · 2026-10-30】**共享渲染/模型类逃生开关**（默认 false = 护栏生效）。
     *
     * <p>false ⇒ {@link RenderClassGuard} 生效：{@code software/bernie/共享渲染库/**} 整库、
     * Renderer/Render/Model/Layer 形状类、以及常量池引用 EntityRenderer/共享渲染器/EntityModel/共享模型
     * 等渲染类型的类，**一律拒绝整类封印**（只允许方法级封 {@code handler$}/{@code foreign$} 注入方法）。
     *
     * <p>true ⇒ **关掉护栏**，恢复旧行为：这些类可以再次被整类封印。
     * <b>⚠ 开了会让所有 共享渲染库 生物隐形</b> —— 共享渲染库 是多个内容 mod 共享的渲染/模型库，
     * 把 {@code 共享渲染器#actuallyRender} / {@code 共享渲染层#preRender} 变成 no-op，
     * 所有依赖它的生物都画不出来。只在明确要牺牲可见性换取封印时才打开。
     */
    public boolean sharedRenderClassSeal = false;
    /** 【修304/305 · 对手 coremod 补丁器旁路】把第三方「纯 ASM 补丁器」类（父链含 ClassVisitor/MethodVisitor）整类哑火
     *  ⇒ visit* 返回 null ⇒ ASM 跳过 ⇒ 补丁不插入（拔 mixin / 假活 / 渲染钩 / 服务端钩一并失效）。
     *  默认只掐**高危**（jar 字节里扫到 health/isAlive/isDeadOrDying/renderLevel/mixin-remover 等词）。关闭：patcherSilence=false。 */
    public boolean patcherSilence = true;
    /** 【修304】true ⇒ 所有第三方 ASM 补丁器一律旁路（不看关键词；默认 false）。 */
    public boolean patcherSilenceAll = false;
    /** 【修304】命中类数超此阈值 ⇒ 只记账不改写（默认 24）。 */
    public int patcherSilenceMax = 24;
    /** 【车45CZ · 修574】渲染链注入点名：对原版渲染/HUD 宿主（LevelRenderer / GuiGraphics / BossHealthOverlay /
     *  EntityRenderDispatcher）取**运行期真实字节**（retransform 捕获、就绪后、≥120s 一次、每轮只抓 1 个），
     *  扫外部引用候选 token ⇒ 点名留证（渲染第③条的「看得见」）；默认 true，关法：renderChainAudit=false。 */
    public boolean renderChainAudit = true;
    /** 【车45DH · 修579】渲染链注入封堵：RenderChainAudit 命中 token 时，按根包安装「目标侧哑火」规则
     *  （原版/Forge 类里调用它 ⇒ 等长哑火）＋主动补课 retransform；默认 true，关法：renderChainSeal=false。 */
    public boolean renderChainSeal = true;
    /** 【车45DJ · 修581】JVMTI 自保：探针检出 JVMTI/仪器面异常时自动重挂我方 transformer 并排末位；默认 true。 */
    public boolean jvmtiSelfGuard = true;
    /** 【车45DJ · 修581】FFM 形态审计独立探针：≥300s 一轮、每轮 20 个新类，检测“自带 FFM 移植”；默认 true。 */
    public boolean ffmFormProbe = true;
    /** 【车45DO · 修585】BootHeal：重启后自愈（检出快速重启/风暴 ⇒ 就绪后重挂 transformer＋写点名范围快照）；默认 true。 */
    public boolean bootHeal = true;
    /** 【修670】类变换管道重入修复：把「先 putstatic 再 getstatic 同一静态字段」的类变换器
     *  （签名 {@code static (String,byte[])byte[]}）改成本地槽读取 —— 治「变换期间嵌套类加载把
     *  静态字段覆盖成别人的类名 ⇒ defineClass 报 wrong name ⇒ 启动崩」。等长改写、栈效果不变。
     *  默认 true；关法：{@code reentryRepair=false}。 */
    public boolean reentryRepair = true;
    /** 【修741】类名护栏：交回 JVM 的字节 {@code this_class} 必须等于请求的类名，不符就用重读字节替换
     *  （治「变换器把 A 的字节交给 B」⇒ defineClass 报 wrong name ⇒ 崩）。默认 true；
     *  关法：{@code classNameGuard=false}。 */
    public boolean classNameGuard = true;
    /** 【修671】**安全模式下也做重入修复**（其余一律不做）。
     *  安全模式原本连 transformer 都不装 ⇒ {@link #reentryRepair} 永远没机会跑（17:43 局实证：
     *  自证行 `重入修复=0类/0点`，紧接着照旧 wrong name 崩）。重入修复不是"打对手"，
     *  是把对手的类修正到能正常工作（等长改写、栈效果相同）；封印/哑火/调用点改写仍然全部不做。
     *  默认 true；关法：{@code safeModeRepair=false}（那就退回纯观测）。 */
    public boolean safeModeRepair = true;
    /** 【车45DS · 修588】FFM 反制降级：在案/点名类内 invokeExact/downcall 调用点改名降级（默认关：先审计）。 */
    public boolean ffmDowngrade = false;
    /** 【车45EA · 修592】FFM 反抗升级：降级类被回改/重载 ⇒ 升级整类封印（过 SealGate 闸门）；默认 true。 */
    public boolean ffmDowngradeEscalate = true;
    /** 【修308】原版类里的「非白名单调用点」＝coremod 注入痕 ⇒ 是否**哑火**它（堆栈等价原地改写）。
     *  【修309 止血】默认改为 **false（关）**：修308 的判据把数组 owner（`[B` 等）误判为第三方 ⇒
     *  对原版类里的 `[B.clone()` 做 NEUTER ⇒ registry/登录阶段崩（crash-22.08.42 实锤）。
     *  要开需同时满足：本开关 true ＋ 游戏已就绪（`TBAgent.gameReadyConfirmed()`）＋ owner 是正常内部名。 */
    public boolean vanillaThirdPartyNeuter = false;
    /** 【修314-B】调用点替换试点（HookBridge 桥）：把**被拔 mixin 的关键闸门上移到调用点**，
     *  桥内做条件判断（receiver 顺位变首参，栈等价）⇒ 条件闸门不再依赖注入。
     *  修314-B 试点两处：`EntityLookup.add` → `HookBridge.tbEntityAdd`；`ClassInstanceMultiMap.add` → `HookBridge.tbMultiMapAdd`。
     *  【修315】扩到实体入世界全链：`ServerLevel.addFreshEntity`(m_7967_) → `tbFreshAdd`、
     *  `ServerLevel.m_143334_` → `tbLevelAdd`、`EntitySection.m_188346_` → `tbSectionAdd`、
     *  `EntityTickList.m_156908_` → `tbTickAdd`、`PersistentEntitySectionManager.addNewEntityWithoutEvent` → `tbManagerAddBypass`、
     *  `PersistentEntitySectionManager.m_157538_` → `tbManagerAdd`（判据同 mixin：Suppressor.shouldReject）。
     *  【修316】移除链：`Entity.m_142467_`(setRemoved，存在抹除汇合点) → `tbSetRemoved`、
     *  `PersistentEntitySectionManager.m_157533_`(removeEntity，移除正门) → `tbRemoveEntity`、
     *  `EntityLookup.m_156822_`(remove，实体表) → `tbLookupRemove`（判据含调用栈：RemoveGuard.shouldGuardWithStack）。
     *  【修317】实体回调（**接口调用点**）：`LevelCallback.m_141983_` → `tbCallbackEnd`（op=0xB9，
     *  `replace()` 走「等长 nop nop」分支：5 字节 invokeinterface → invokestatic + 2×nop）。
     *  `m_141986_` 全 jar 扫描无调用者、`EntityInLevelCallback.m_142472_` 的调用点只在 Entity 内部（已被 tbSetRemoved 覆盖）⇒ 均不桥。
     *  默认开；关法：properties `bridgeGuards=false`。 */
    public boolean bridgeGuards = true;
    /** 【修319】桥替换**预检**（默认开）：改写调用点前先证明“运行时可解析到原方法”（同 ClassLoader、同一套三层查找：
     *  精确名+形参 → 形状 → 名字唯一）；证明不了就**不替换**（保留原调用 = 原版行为）
     *  ⇒ 彻底消灭“桥了但没兑 ⇒ 原逻辑被丢弃”。
     *  代价：极早期加载的类若预检时目标类还没加载 ⇒ 该点桥不落地（**宁可不桥，也不错杀**）。
     *  关法：properties `bridgePrecheck=false`（回到修318 的“先替换、miss 靠三层查找＋计数兜”）。 */
    public boolean bridgePrecheck = true;
    /**
     * 【CR88b · 底层手段 A2】**字段写重定向**（默认开）。
     * <p>第三方类直接写我方配置字段（{@code AgentConfig}/{@code BaneConfig} 的 PUTSTATIC/PUTFIELD）
     * ⇒ 在字节码里原地丢弃（POP/POP2 + nop，等长、栈等价）；点名对手类里的
     * {@code Field.set* } 反射写 ⇒ 改指 {@code HookBridge.fwFieldSet*} 写闸（只拦我方字段，其余原样转调）。
     * <p>为什么是它：{@code GuardDog} 只能事后比对还原，<b>写入瞬间没有钩子</b>；A2 把"写"这一步
     * 变成可判定的调用点，是"写我方开关"的根治。关法：properties {@code fieldWriteGuard=false}。
     */
    public boolean fieldWriteGuard = true;
    /**
     * 【CR88c · 底层手段 A1】**字段读重定向**（默认开）。
     * <p>两件事：① 把外部模组 {@code FieldHandler.getField(Object,String)Object} 的调用点改指
     * {@code HookBridge.fwRealGet}（真实字段直读，破它的“字段读重定向”伪装）；
     * ② 第三方类直接读我方配置字段（{@code GETSTATIC/GETFIELD AgentConfig/BaneConfig}）⇒
     * 返回类型默认值（false/0/null），不让对手拿我方开关做决策。
     * <p>关法：properties {@code fieldReadGuard=false}。
     */
    public boolean fieldReadGuard = true;
    /** 【修308】白名单追加（逗号分隔，斜杠或点号形式）——万一某个良性库被误判可自行加白。 */
    public String ownerWhitelistExtra = "";

    /**
     * 【第32轮修91】**结构全返回**（默认关；借鉴通用结构全返回思路，收窄成白名单触发）：
     * 命中 {@link #structuralTargets} 的类里，**void / boolean** 方法 → 恒返回默认值
     * （跳过 init/register/creative/spawn/loot/config 等关键词方法）。
     */
    public boolean allReturnStructural = false;

    /**
     * 【全返回 · 打开即生效】用户打开全返回后，自动把 {@code /mods/} 下的外部模组类纳入结构全返回，
     * 不再需要先攻击一次才登记目标。
     *
     * <p>借鉴通用做法 的激活即全局 retransform + 未来加载守卫，也借鉴通用做法 某外部实现 的
     * “开关变化立即 refresh 已加载类”。默认关；由 mod 开关通过桥写入。真正的安全边界（禁封方法、
     * 引用返回、容器协议、兼容库/渲染护栏）仍由 {@link AllReturnAuto}/{@link BytecodeEditor} 负责。
     */
    public boolean allReturnAuto = false;

    // ================= 【20261224】通用 Java 层拦截开关（默认全 true；mod 侧 runtimeOnly 可热写） =================
    /** 第三方 mod 类 {@code <clinit>} 整体包 catch(Throwable)（吞掉异常、正常返回；通用兜底）。 */
    public boolean echoClinitCatch = true;
    /** FML/Forge 关键 void 入口（ModContainer/ModLoader/FMLModContainer/GameData$BlockCallbacks）包 catch(Throwable)。 */
    public boolean echoFmlSink = true;
    /** MC 模型缺层/缺件兜底（EntityModelSet.bakeLayer / ModelPart.getChild）⇒ 调用 mod 侧 ModelFallbackSupport。 */
    public boolean echoModelFallback = true;
    /** 第三方类对 MinecraftForge.EVENT_BUS / Entity.removalReason 的 PUTFIELD/PUTSTATIC 剥除。 */
    public boolean echoFieldProtect = true;
    /** 循环守卫：60s 采样线程栈，同栈 3 次 RUNNABLE 只 WARN 不终止。 */
    public boolean echoLoopGuard = true;
    /**
     * 【修985】结构全返回的**返回类型档位**（默认 {@code "V,Z"}，与旧行为一致）。
     *
     * <p>实机结论（用户 11-27 指出）：**换实例的类指针才会 CCE，改方法体不会** ——
     * 别的模组就是靠"类加载期把方法体压空"做到全返回且不崩的（同一 Class 对象，强转照旧成立）。
     * 所以我方在 agent 侧已经有这条路，只是被限制成 void/boolean。
     *
     * <p>档位：
     * <ul>
     *   <li>{@code V,Z} —— 旧默认：只压 void / boolean（最安全）</li>
     *   <li>{@code V,Z,F,D,J,I} —— 再压 float/double/long/int（血量、计时、计数器全部归零；<b>推荐给 Boss</b>）</li>
     *   <li>{@code ALL} —— 连引用返回也压成 null（高危：getType() 返 null 会让渲染直接炸，别在实体上用）</li>
     * </ul>
     * 无论哪档，{@link #structuralExcludeNames} 里的方法名一律跳过。
     */
    public String structuralMode = "V,Z";

    // 【修1030·修死键】原 `structuralInjectSwitch` 字段从未接线（修988 设计了"方法头插开关"但
    //   落地仍是压空方法体），只加载不读取 ⇒ 用户改了没有任何效果。已删除该假开关；要恢复
    //   "运行期可开关的结构封印"，需同时实现 ASM 头插 + AllReturnSwitch 消费端，再按加键三处齐回来。

    /**
     * 【修986】结构全返回里**定向压成 true** 的方法名（小写子串）。
     *
     * <p>为什么需要：默认压成"零值"——boolean 变 false。可对"判死被覆写"的目标，
     * 我们要的是 `isDeadOrDying() == true`（让它自己承认死了），压成 false 反而帮了它。
     * 默认只放 {@code isdeadordying}：这一条最安全且方向正确。
     * 想更狠可以加 {@code isremoved}（客户端会直接把它当已移除，渲染/碰撞箱立刻消失），
     * 但那会让存档/存档同步也认为它没了，按目标类型自己掂量。
     */
    // 【修986 · 修正】默认**空**：`isDeadOrDying` / `isRemoved` 恒 true 等于"出生即死"——
    //   字节码在类加载期一次性改，分不出"生前/死后"，压了它们这个实体就永远不存在。
    //   真要定向压 true，应该压**对抗性**方法（canBeTargeted / shouldResist 这类），不是死亡判定。
    public final List<String> structuralForceTrue = new java.util.concurrent.CopyOnWriteArrayList<String>();

    /** 【修990】文件命令通道（/sdcard/terminalbane-agent-cmd.txt）：默认 **false**。
     *  命令改走 mod 桥 /tb/agent-cmd（同 JVM 直调 + token + HMAC）；只有桥不可用时才需要临时打开。 */
    public boolean cmdFileEnabled = false;

    /** 【修994】模块基线巡检（/proc/self/maps 每 30s diff，只记账）。默认 true，开销一次集合比较。 */
    public boolean moduleWatch = true;

    /**
     * 【修985】结构全返回的**方法名排除表**（小写子串匹配）。
     * <p>这些方法压成默认值会直接炸渲染/存档/网络，一律不碰。
     */
    public final List<String> structuralExcludeNames = new java.util.concurrent.CopyOnWriteArrayList<String>(
            java.util.Arrays.asList(
                    "gettype", "getuuid", "getid", "getx", "gety", "getz",
                    "getdimension", "getname", "getdisplayname", "getcustomname",
                    "getentitydata", "getpersistentdata", "servertick", "getaddentitypacket",
                    "getremovalreason", "getposition", "getboundingbox", "geteyeheight"));

    /** 结构全返回的目标类（类名 contains，逗号分隔；默认空）。 */
    /**
     * 【接手轮 · 复核 P1-3】改成**写时复制**列表。
     *
     * <p>为什么：这张名单在**运行期被别的线程改**（学前缀 / 豁免摘除 / 渲染静默），而读方是
     * {@code for-each}（{@code AgentConfig:271}、{@code BytecodeEditor:49/52/465}）⇒ 普通
     * {@code ArrayList} 会抛 {@code ConcurrentModificationException} / 越界，且异常被上层吞掉
     * ⇒ 表现是「封印静默失效 / 闸门判据翻转」，属最难查的那一类。
     * 写成 {@code CopyOnWriteArrayList} 后：读迭代拿快照、写是复制，代价只在**写入时**
     * （这几张表写入次数极少、读极多）⇒ 正合适。
     */
    public final List<String> structuralTargets = new java.util.concurrent.CopyOnWriteArrayList<String>();

    /** 【接手轮 · 2026-10-17 · 红队加固①】是否"按来源/伪装特征学对手"（默认开）。
     *  {@link ClassOrigin#looksDisguised} 命中时，把框架前缀后的第一个包段记下来。 */
    public boolean learnOpponentJars = true;

    /** 【接手轮 · 2026-10-17 · 实机事故后的加固】封印 mixin handler 前是否**必须验明归属**（默认 true）。
     *  关掉＝回到"只看名字形态"的旧行为（会把内容 mod 的必要 handler 一起封，实测把玩家挡在登录外）。 */
    public boolean mixinSealNeedsAttribution = true;

    /** 【接手轮 · 2026-10-17】学到对手特征段后，是否自动套用"结构全返回"（并自动打开 allReturnStructural）。
     *  【2026-10-21 · 设计哲通用做法2】默认 **false**：只学不用（只留台账），避免“对手整包全返回”；
     *  要启用请显式 `opponentJarAllReturn=true`，并确认 `structuralTargets` 是点名目标。 */
    public boolean opponentJarAllReturn = false;

    /** 【审查 P0-3】`allReturnStructural` 是否是**用户显式写死**的（显式 false 时 mergeInto 不得覆盖）。 */
    public boolean allReturnStructuralExplicit = false;

    /** 替换对手对 System.exit / Runtime.halt / Runtime.exit 的调用。 */
    public boolean exitGuard = true;

    /** 拦截对手类发起的 Thread.start（不启动 + 记日志）。 */
    public boolean threadBlock = true;

    /** 只标记不拦截（threadBlock=false 且 threadMark=true 时生效）。 */
    public boolean threadMark = true;

    /**
     * 【第31轮修53】**自动扩大守卫范围**（默认开）。
     * <p>审计发现：`exitGuard` / `threadBlock` / `threadMark` / 技术守卫 只在“命中名单”的类里生效，
     * 而修8 之后不再内置任何 mod 名单 ⇒ 它们实际上**一个都没生效**。
     * <p>现在改为**结构性判据**：只要这个类**来自 mods 目录**（code source 含 /mods/）且不属于框架/库命名空间，
     * 就纳入重型守卫（退出 / 线程 / 技术审计）——无需任何名单。
     */
    public boolean autoScope = true;

    /** 日志文件路径。 */
    public String logFile = "/storage/emulated/0/FCL/terminalbane-agent.log";

    /** 详细日志。 */
    public boolean verbose = false;
    /** 【第32轮修208】简洁日志：逐类明细折叠为汇总（默认开；排查设 false 展开）。 */
    public boolean quietRewriteLogs = true;

    // ---- 技术拦截（第27轮：界面【硬拦截C/D】页） ----

    /** 综合字节码拦截（总开关）。 */
    public boolean techMaster = true;

    /**
     * 【车45BY ·修562】「拦/哑火」调用点规则块**总闸**（配置键 {@code interfereRules}）。
     * <p>{@code false} ⇒ 开机先入 / 就绪兜底的两批规则块**一个都不追加**（文件护卫、线程池守卫、
     * 仪器面封锁、远程装载、类定义封锁、伪死防护、命令解锁、白闪抑制、军火库哑火、能拦则拦、
     * 线程冻结面、attach面、实体表）—— 只保留 DEFAULT 与用户自写的 {@code callFixes}。
     * <p>动机：这些块会把第三方代码里的调用原地改成「拦/哑火」⇒ 内容 mod 的物品注册/渲染/反射会
     * **静默失效**（实机症状：物品全空白 / 没效果）。默认 true＝保持旧行为。
     */
    public boolean interfereRules = true;

    /**
     * 【第31轮修46】**自动检测模组 · 自动拦字节码**（默认开）。
     * <p>结构性判据：凡“**直接继承** JDK / fastutil 容器的类”（Map / Set / List / ConcurrentMap /
     * {@code ClassInstanceMultiMap} …），自动把它内部**返回 boolean 的自调用**（= 它写的“该不该拦”判断）
     * 全部哑火 ⇒ 它就再也拦不住原版 / 我们自己的移除与写入。
     * <p>**不含任何 mod 名、不含任何方法名** —— 纯结构判据（这是本项目的“通用、不针对”原则）。
     */
    public boolean autoWrapGuard = true;

    /** 自动检测命中时是否在 agent 日志里打一行（便于审计“到底改了哪些类”）。 */
    public boolean autoWrapLog = true;

    /**
     * 【第31轮修51】**拦截 Mixin 注入**（默认开）。
     * <p>Mixin 把逻辑注入到原版方法里时，会生成一个处理器方法 `handler$&lt;hash&gt;$&lt;modid&gt;$&lt;name&gt;`，
     * 并在注入点调用它。做法：**把这些调用哑火**（堆栈等价的 no-op）⇒
     * 那个 mixin 的逻辑等于没执行（`@Inject` 的 cancel 也会失效）。
     * <p>不含任何 mod 名单：除“方法名里含 {@link #mixinGuardAllow}”的以外，一律哑火。
     */
    public boolean mixinGuard = true;

    /**
     * 【20261223 · 回响物语对等】全局抹除第三方 Mixin 处理器：
     * 第三方 Mixin 注入产生的 {@code handler$}/{@code mixin$}/{@code foreign$} 方法体一律封成默认返回
     * （包括原版宿主 LivingEntity/Entity 等里的 handler）。默认关；K 回响页开启后对已加载宿主重转换。
     */
    // 【20261227】volatile：GuardDog/用户可能在另一线程直接写字段切回；后台抹除作业要能立刻看见
    //   （否则只读缓存值可能继续把 123 个宿主重转换完）。
    public volatile boolean globalMixinStrip = false;

    /**
     * 【车45CL ·修566】**mixinGuard 的「点名范围」总闸**（默认 <b>true</b> = 安全侧）。
     * <p>true ⇒ `mixinGuard` 只对**点名目标**（{@link #mixinGuardDrillMods}，为空时自动取
     * {@link DrillTargets#modidCsv()} 从 `drillTargets` 推导）的 `handler$` 调用动手；
     * 名单外的一切第三方（内容 mod / 友军）**一律不碰**。
     * <p>false ⇒ 旧行为（对**所有**第三方 `handler$` 一律哑火）。
     * <p><b>为什么默认 true（45CK 定因）</b>：旧行为把内容 mod 注入原版的渲染链
     * （`ItemRenderer` / `ItemInHandRenderer` / `TextureAtlas` / `ParticleEngine` …）整条拔掉 ⇒
     * **内容 mod 物品图标全空白**。对练/共存场景下“只打点名目标”才是正确策略。
     */
    public boolean mixinGuardOnlyDrill = true;

    /**
     * 【车45CO ·修568】**攻击面类机制的通用「点名范围」**（默认 <b>true</b> = 安全侧）。
     * <p>管的是这几只“会对第三方类动手”的机制：{@code autoScope}（把 mods 目录类纳入重型守卫）、
     * {@code bridgeGuards}（改写原版调用点）、{@code modTickSeal}（封印第三方每 tick 回调）、
     * {@code techMaster}（技术拦截：System.load / Runtime.exec / Class.forName / File.delete … 改写）、
     * {@code neutralizerWatch}（巡检并封印第三方 transformer）。
     * <p>true ⇒ 只对 {@link DrillTargets} 点名的目标动手（同 {@link #mixinGuardDrillMods} 口径）；
     * false ⇒ 旧行为（对所有第三方动手）。
     * <p><b>为什么默认 true</b>：这五只的共同病根与 {@code mixinGuard}（45CK/45CL）完全一样 ——
     * “结构性判据 + 无名单”在共存/对练环境里必然误伤内容 mod（把它们的渲染链/回调/工具调用拔掉）。
     */
    public boolean onlyDrillScope = true;

    /** 【修626-CS46 · 2026-10-13】**允许封印"原版宿主类"**（默认 false = 禁止）。
     *  <p>事故（两次启动崩）：`InjectReverse` 学到 `foreign$*` 后会把它加进 `sealMethods`，
     *  而 `sealHost626p` 只要求"存在以 * 结尾的规则 + 类在 VANILLA_WATCH 里" ⇒ 于是去改写
     *  `net.minecraft.world.entity.LivingEntity` 的字节 ⇒ 与 Mixin/Forge 的类定义撞车 ⇒
     *  `LinkageError: attempted duplicate abstract class definition`，启动即崩。
     *  <p>现在：**必须显式把这个键打开**才会对原版宿主落封印（默认安全）。 */
    public boolean vanillaHostSeal = false;

    /**
     * 【车45CO ·修568】点名范围的**唯一真源**：显式名单优先，否则从 {@code drillTargets} 推导。
     * @return {@code ""} = 没有点名目标 ⇒ 相关机制**不动手**（安全侧）。
     */
    

    /** 【车45CO ·修568】类名（点号/斜杠皆可）是否落在点名范围内。 */
    

    /** 【修626-CS46】这个类是否被**显式点名**（sealClasses / sealTargets）。
     *  <p>用途：原版宿主类默认禁止封印，只有"显式点名"（或开 {@link #vanillaHostSeal}）才放行。 */
    

    /** 【修626-CS45】是否原版宿主类（放宽 scope 时仍不许碰）。 */
    

    /** 【修626-CS45】字节是否看起来是原版类（无第三方包名痕迹）。 */
    

    /**
     * 【车45CO ·修568】类字节里是否出现点名目标的痕迹（用于**原版类**：目标把注入塞进原版类时，
     * 字节里会带它的包名 / handler 的 modid 段）。
     * <p>内容 mod / 友军的注入不含点名 token ⇒ 原版类不会被这些攻击面机制碰。
     */
    

    /**
     * 【车45CL ·修566】`mixinGuard` 点名范围内的 **modid 段**（逗号分隔；空 = 自动从 `drillTargets` 推导）。
     * <p>例：`drillTargets=com.example.mod` ⇒ 自动得到 `example`，
     * 于是只有 `handler$zzc000$example$…` 这类调用会被哑火。
     */
    public String mixinGuardDrillMods = "";

    /**
     * 【车45CL ·修566】`mixinGuard` 的「点名范围」求解（唯一入口，所有动手点都走它）。
     * @return {@code null} = 不限范围（旧行为，对全部第三方动手）；
     *         {@code ""} = 名单为空 ⇒ **本机制不动手**（安全侧，绝不误伤内容 mod / 友军）；
     *         否则 = 逗号分隔的 modid 段（命中才动手）。
     */
    

    /**
     * 【车45CL ·修566】这个 handler 是否落在 `mixinGuard` 的点名范围内（封装判据，供 BytecodeEditor /
     * TBAgent 的同类路径复用）。
     */
    

    /**
     * 【第31轮修55】**封印第三方 mixin 处理器方法体**（默认开）。
     * <p>修51 的“调用点哑火”是**原地等长替换（只能塞 3 字节）**，处理器实参槽位多时
     * （例如 `handler$…$foreign$preventSetPosRaw(DDDCallbackInfo)V` = 5 槽）会**失败** ⇒
     * 那个 mixin 依旧是活的。本项改为把**处理器方法体本身**重写成“恒返回默认值”：
     * 不受实参数量限制，也不需要重算 StackMapTable / 新增常量池。
     */
    public boolean mixinSeal = true;

    /**
     * 【第31轮修58】**封印第三方 mod 的“每 tick 事件回调”**（默认开，界面可调）。
     * <p>判据（**纯结构性，无任何 mod 名单**）：
     * ① 方法带 {@code @SubscribeEvent}（Forge 事件注解）；
     * ② 方法参数里出现 {@code net.minecraftforge.event.TickEvent}（= 每 tick 的那一类事件）；
     * ③ 类名不含 {@link #mixinGuardAllow} 里的任何子串（放过框架 / 我们自己）。
     * <p>封印 = 把该方法体重写成“恒返回默认值” ⇒ 它**不再每 tick 执行**
     * （专门对付“每 tick 扫世界 / 清除实体 / 各处自我修复”这类反扑）。
     * <p>作用面：只对**来自 mods 目录**的类生效（原版 / 库走的是轻量视图，不带本开关）。
     */
    public boolean modTickSeal = true;
    /**
     * 【第32轮修234】**伪仪器封印**：第三方类自己实现 {@code java.lang.instrument.Instrumentation} 时，
     * 把它的仪器方法（addTransformer/removeTransformer/retransformClasses/redefineClasses/defineClass/…）
     * 封成“恒返回默认值”——堵住“自造仪器”绕过我们仪器面封锁的路。
     */
    public boolean pseudoInstrSeal = true;

    /**
     * {@link #modTickSeal} 的“放过名单”（逗号分隔，按子串匹配类名，默认放过我们自己 / FCL）。
     * <p>注意：这里**不能**放 `minecraft`/`forge` —— 对手的类恰好住在 `net.minecraft.<她的包>` 下，
     * 那样会把她一起放过（修43 踩过同一个坑）。
     */
    public String modTickSealAllow = "terminalbane,tb,fcl";
    /** 【第32轮修105】封锁第三方 Unsafe（通用做法的 AntiUNSAFE；默认关）：把「第三方类」里拿到 Unsafe 的两个门（getUnsafe() 调用 / theUnsafe 字段读取）哑火。 */
    public boolean blockThirdPartyUnsafe = true;   // 【修907】默认开启（已带基础设施豁免）

    /**
     * 【性能降载】**原版补课**（默认关；只有显式启用才扫描已加载原版宿主；界面可调）。
     * <p>根因：javaagent（Instrumentation）**不保证在类加载时看到所有原版类** —— 实测
     * {@code net.minecraft.server.MinecraftServer} 就漏了（她的 mixin 注入进 {@code tickServer} 的
     * handler 一直在跑，我们却 0 条记录）。
     * <p>做法：启动延迟 {@link #retrofitDelayMs} 后，只从固定 {@code VANILLA_WATCH} 名单里挑出
     * 带有已归属第三方注入的宿主，且该第三方必须命中点名 scope；每次最多 retransform 一个类。
     * 成功处理的加载期 {@code Class} identity 在本进程内去重；后续复查间隔至少
     * {@link #retrofitIntervalMs}。
     */
    public boolean retrofitVanilla = false;
    /** 首次补课前的等待（毫秒；等 mods 与世界把类加载起来）。 */
    public long retrofitDelayMs = 120000L;
    /**
     * 【第31轮修61】**只在"游戏就绪"后才补课**（默认开）。
     * <p>就绪判据：客户端 {@code Minecraft.getInstance() != null} 且它的 {@code level != null}
     * （服务端则 {@code MinecraftServer.getServer() != null}）。
     * <p>原因：修60 在 **mod 加载进行中** 就 retransform 原版类 ⇒ Forge 算事件监听表时
     * {@code ExceptionInInitializerError}，mod 加载直接崩。等游戏起来再动手，风险降到最低。
     */
    public boolean retrofitRequireWorld = true;
    /** 等"游戏就绪"的最长等待（毫秒；超时后仍会尝试一次）。 */
    public long retrofitReadyTimeoutMs = 600000L;
    /** 复查间隔（毫秒）。 */
    public long retrofitIntervalMs = 300000L;
    /** 【第31轮修65】主动反注入：就绪后再等多一会儿（毫秒）才动手。 */
    public long watchSettleMs = 15000L;
    /** 主动反注入轮询间隔（毫秒）。 */
    public long watchIntervalMs = 300000L;
    /** 【第31轮修67】“已加载类索引”缓存时长（毫秒）。 */
    public long indexTtlMs = 5000L;

    /**
     * 拦截 Mixin 时**保留**的 handler 子串（逗号分隔；默认把框架/启动器/我们自己放过，
     * 只拦真正的第三方 mod）。必须包含 `tb`：我们自己的处理器形如
     * `handler$zzh000$tb$setPosRaw`，漏掉会把自己的守卫一起废掉。
     */
    public String mixinGuardAllow = "terminalbane,tb,fcl,forge,minecraft,mio,cpw,fml,spongepowered";
    /** 第31轮修11：反注入（缓存基准字节码；被重定义 / 注入 → 还原）。 */
    public boolean restoreClasses = true;
    /** 【第32轮修88】自保护：拒绝对 com.terminalbane.*（mod + agent）的重定义/重转换。 */
    public boolean protectSelf = true;
    /** 【第32轮修89】命令解锁：把「任何人取消 CommandEvent」的调用点哑火（/say 等命令不再被第三方吞掉）。 */
    public boolean blockCommandCancel = true;
    /** 【第32轮修95】屏幕白闪抑制：把「任何第三方 ScreenFlash 类对 setScreenFlash 的调用」哑火 —— 对手的全屏白色覆盖不再出现。 */
    public boolean screenFlashGuard = true;
    /** 【第32轮修148】死循环拦截（借鉴通用做法的 InfiniteLoopInterceptor；等长“直行化”，只对 mods 目录的第三方类）。 */
    public boolean interceptWhile = true;
    /** 【第32轮修148】反射链拦截（借鉴通用做法的 ClassProtected 规则库；等长哑火“危险类 forName”反射入口）。 */
    public boolean reflectGuard = true;
    /** 【第32轮修149】attach/loadAgent 链拦截（借鉴通用做法的 JavaAgent Attach 防护；第三方直接调用 → 哑火）。 */
    public boolean attachGuard = true;
    /** 【第32轮修150】原版类审计：net.minecraft.* 类加载时，若常量表引用“非框架类” → 记日志（疑被第三方改写/替换）。 */
    public boolean vanillaRefAudit = true;
    /** 【第32轮修150】反射链·追加危险名（逗号分隔；用户可扩展；默认空）。 */
    public String reflectNames = "";
    /** 【第32轮修151】实体表保护·放行判定：第三方类里 canRemoveEntity(Object) 的调用 → 哑火且恒真（破解“不能移除”保护）。 */
    public boolean entityGuardBypass = true;
    /** 【第32轮修152】隐藏类/引导域审计：①第三方类创建隐藏类（defineHiddenClass）②无名字节嗅探③bootstrap域第三方类 → 记日志。 */
    public boolean hiddenAudit = true;
    /**
     * 【第32轮修159】**外部模组“类还原器”封印**（默认开）。
     * <p>部分模组会在加载完成/命令里调用自己的类还原器把“被修改”的类还原回去。
     * 开着：把它的还原入口方法体封成“恒返回默认值” → 它的类还原链 = 空转。</p>
     */
    public boolean restorerSeal = true;
    /** 【第32轮修161】守卫变更令牌（mod UI 写配置时带上；无令牌的“降级/名单变更”会被拒绝）。 */
    public String guardToken = "";
    /**
     * 【车45BG ·修551】【P0-2 2026-11-24 改默认】**手改信任**（默认 false；改前是 true）。
     * <p>语义不变：true ⇒ 无令牌的关键项变更**只告警不回滚**（日志 `[配置审计] 检测到无令牌的关键项变更`）；
     * false ⇒ 无令牌的关键项降级**当场回滚为旧值**（硬拒手改降级）。守卫读的是**旧配置**的信任位
     * （{@code AgentConfigGuard:124}：`if (o.manualEditTrust)`），所以“在同一份被篡改的文件里写
     * manualEditTrust=true”不能自己给自己解锁。
     * <p>为什么默认收紧：cmd.txt 与 properties 都在公共存储且**零鉴权**（AGT-01 / X2），
     * 默认 true 会让「无令牌降级会被回滚」这道闸在**默认配置下整段失效** ——
     * 一个 {@code set enabled=false} 就能持久停摆，而面板仍显示健康。
     * <p>已知代价：关机手改关键项后，运行期热重载会把它们改回旧值；需要修551 的老行为时显式写 true。
     */
    public boolean manualEditTrust = false;
    // ================================================================== 【车45BJ ·修554】把“常开无开关”的六类手段补上开关
    //  全部默认 true = 保持现状；关掉即当场停手（面板「全守」页会自动列出这 8 个键）。
    /** 【修554】① 断链·补课／世界就绪后承载物补封（LateSweep 重扫 + retransform）。 */
    public boolean lateSweep = true;
    /** 【修554】①b 配置变更触发的“封印急救重写”（改一次配置 ⇒ 命中类被 retransform 一遍）。 */
    public boolean sealEmergencyRewrite = true;
    /** 【修554】② 动态调用点（invokedynamic）审计日志。 */
    public boolean indyCallsiteLog = true;
    /** 【修554】③ Lambda／合成类哨兵（可疑合成类点名）。 */
    public boolean lambdaSentinel = true;
    /** 【修554】④ 对手 transformer 中性化巡检（修459；与 neutralizeEnemyTransformers、总档位共同生效）。 */
    public boolean neutralizerWatch = true;

    /** 【修626-CS47 · 2026-10-13】**启动期把自己抢到 transformer 管道末位**（修477/480/508）。
     *  <p>危险点：启动后 60 秒内每 600ms 重排一次，而与 `retransform=true` 叠加时，
     *  正是"同一个类被定义两次"（`LinkageError: attempted duplicate abstract class definition`）的高危场景。
     *  排障/自测时请设 false（关掉重排，避免与 ModLauncher/Mixin 抢类定义）。 */
    public boolean pipelineReorder = true;
    /** 【修554】⑤a 隐藏类审计日志（修386-W36 defineHiddenClass）。 */
    public boolean hiddenClassLog = true;
    /** 【修554】⑤b coremod 注册表实名日志（修386-W43）。 */
    public boolean coremodRegistryLog = true;
    // ================================================================== 【车45BO ·修557】修328 误封误伤面修补
    /** 【修557】① 修328「重建链即时封印」总开关（默认开）。关掉 = 不再按“引用实体管理器组件”做整类封印。 */
    /** 【修626-BK · 2】修328「重建链即时封印」**默认关**：与"行为追封（真实证据）"功能重叠，
     *  且靠"引用了实体管理器组件"这种形状判据 ⇒ 假阳性高。真实证据走行为追封，显式名单不受影响。 */
    public boolean rebuildSilence = false;
    /** 【修557】①b true = 修328 只对 `drillTargets` 点名的目标生效（默认 false = 保持现状）。 */
    public boolean rebuildSilenceOnlyDrill = false;
    /** 【修557】③ 手工封印豁免：逗号分隔的命名空间 / 包前缀（例：`source_of_annihilation,com.SourceofAnnihilation`）。
     *  <p>用途：玩家没拿在手上的内容 mod 不在修451 自动豁免名单里，可用本键手工加白（免整类封印 + 兜底解封）。 */
    public String heldNsExtra = "";

    /** 【修626-R · 2026-10-11】**451 豁免总闸（默认关 = 取消豁免）**。
     *  <p>用户指令：取消 451 豁免名单。原逻辑是"玩家在用某 mod 的物品 ⇒ 该 mod 的类免整类封印"，
     *  实机后果：玩家身上带着外部模组物品 ⇒ 写进封印名单的 mixin 包/工具类**全被封不住**。
     *  关掉后：修451 的自动豁免与"兜底解封"都不再生效（显式封印自然会落地）。
     *  <p>仍想保留"玩家在用"保护时可把它设 true。</p> */
    public boolean heldExempt = false;

    /** 【修626-U】就绪前防线（默认开）：点名对手 / 命中我方规则的类，在"世界就绪前"也允许改写。 */
    public boolean preReadyDefense = true;

    /** 【修626-AA】反向点名（默认开）：在宿主类字节里发现的注入前缀，只要反查到属于**点名对手的 jar**，
     *  就当场加入封印规则（不需要配置里预先写前缀；内容 mod 的注入不会被误封）。 */
    public boolean autoSealInjected = true;

    /** 【修626-AB】D1 自动点名（默认开）：点名对手 jar 里**继承原版实体**的类，自动剥其死亡链覆写。 */
    public boolean stripOverridesAuto = true;

    /** 【修626-AC】启动期"扫全部点名 jar 提取注入前缀"（**默认关**）：反向点名已能在宿主类上现学现用，
     *  这一步纯属重复劳动且会跟类加载抢 CPU（实机表现：进游戏很慢）。需要时再打开。 */
    public boolean startupPrefixScan = false;

    /** 【修626-AM】按方法形状指纹追封"改名的新类"（默认开）。 */
    public boolean fingerprintSeal = false;
    /** 【修626-AM】指纹追封的人工种子（逗号分隔的方法名；留空则只靠自动学习）。 */
    public String fingerprintTokens = "";
    /** 【修626-AM】分级退让：**恢复机/容器/实体类绝不退让**（默认开，用户指令）。 */
    public boolean noRetreatCritical = true;

    /** 【修626-AP】A：行为级追封（默认开）—— 同一第三方类 5 秒内 3 次「把被清实体加回来/动我方容器」
     *  就当场封它（不靠类名与方法形状）。 */
    public boolean behaviorSeal = true;

    /** 【修626-AQ】D：**封印前静态校验**（默认开）—— 改完字节先在隔离加载器里定义一次，
     *  过不了 JVM 校验就放弃封印（保游戏），避免"一碰就崩"的同归于尽打法。 */
    public boolean preSealVerify = true;

    /** 【修626-AS】A：崩溃感知自愈（默认开）—— 上次硬终止 ⇒ 把最近动过手的类纳入"不再封印"名单。 */
    public boolean crashAutoExclude = true;
    /** 【修626-AS】A：纳入"不再封印"的最近目标个数（默认 8）。 */
    public int crashRecentMax = 8;

    /** 【修626-AT · 1】"不再封印"豁免的时效（小时，默认 24）；连续崩到 noSealStrikes 次才永久。 */
    public int noSealTtlHours = 24;
    /** 【修626-AT · 1】连续崩几次才永久豁免（默认 2）。 */
    public int noSealStrikes = 2;

    /** 【修626-AY F2】是否信任**公开目录**里的"削弱我们"的文件（disarm/noseal…）。默认 false：
     *  那些文件外部应用可写 ⇒ 不能被当权威；改 true 才认（并会告警）。 */
    public boolean trustPublicFlags = false;

    /** 【修626-BB】开箱自检（默认开）：premain 阶段逐个检查 jar 的 mods.toml，把坏 jar 点名。 */
    public boolean jarPreflight = true;

    /** 【修626-BC】永不触碰名单：命中的前缀**一个字节都不改**（装载器/配置/库/JDK 的必经路径）。
     *  内置名单见 NeverTouch；这里可以追加（逗号分隔，点或斜杠都行）。 */
    public String neverTouch = "";
    /** 【修626-BC】是否保留内置名单（默认 true；关掉=只用手写的 neverTouch，危险）。 */
    public boolean neverTouchDefault = true;

    /** 【修662 · 2026-11-04】**盟友 mod 名单**（逗号分隔；点号或斜杠都行，写 modid 也认）。
     *  <p>命中者**一个字节都不改**：不封印、不剥覆写、不改调用点、不被追封、不被还原。
     *  <p>与另外两张名单的区别（别混用）：
     *  <ul>
     *    <li>{@code drillTargets}（对练靶）：靶要留着看得见 ⇒ 只放过渲染/物品/界面，
     *        复活/守护/每tick 链**照打**（靶得能被打掉）；</li>
     *    <li>{@code neverTouch}（永不触碰）：装载器/配置/库/JDK ⇒ 碰了**游戏开不起来**；</li>
     *    <li><b>本键（盟友）</b>：用户显式声明"这是我的友军" ⇒ 整包放过，连"扛不扛打"也不管。</li>
     *  </ul>
     *  <p>默认不预置任何第三方模组；由使用者按需填写。判据在唯一裁决点 {@code InterventionPolicy.decide}
     *  ⇒ 9 条封印入口全部覆盖（账本 L-11：只补一条路会复发）。
     *  <p>自己人（terminalbane）会被拒绝收录并告警 —— 写进去等于把 agent 关掉。 */
    public String allyMods = "";

    /** 【修690 D1】盟友的"执行代"只审计不改字节（默认 true）。
     *  <p>命中 agent/hook/transform/instrumentation/jvmtI/类加载/织入等结构性词 ⇒ 即使命名空间在
     *  {@link #allyMods} 里，也返回 {@code AUDIT_ONLY}。content 类仍整包放过。
     *  <p>为什么：盟友 jar 升级后可能自带 agent/hook/transformer；"按包名整包放过"会把
     *  最该审计的一层也放过。关法：allyExecAudit=false（回到旧行为，默认不建议）。 */
    public boolean allyExecAudit = true;

    /** 【修690 D1】盟友"执行代"要求来源双证（默认 true）：包名命中后，若类落在 agent/hook/transform/JVMTI
     *  等执行代命名空间，必须同时命中 {@code jar:} 白名单；否则不算盟友（落 SEAL）。content 仍按名字放行。
     *  <p>关法：allyStrictSource=false（回到旧行为；伪装 jar 可再次借名豁免）。 */
    public boolean allyStrictSource = true;

    /** 【修690 D3】私生加载器审计：非白名单 ClassLoader 定义的类只记账（默认 true）。
     *  <p>治 {@code Unsafe.defineClass0 + 自定义 ClassLoader}（ByteSelfProof 的 jar 双源会放过）。
     *  60 秒一轮，只读；自证行 {@code 私生加载器=…}。关法：orphanLoaderAudit=false。 */
    public boolean orphanLoaderAudit = true;

    /** 【修690 D2】TCL 方法体自证：60 秒一次读运行期字节，比 maybeTransformClassBytes 体签名（默认 true）。
     *  <p>治 外部模组 {@code 外部模组DefineHook} 那种"补丁加载管道、不换字段"的手法；只告警，不改装载器。
     *  关法：launchPipeBodyAudit=false。 */
    public boolean launchPipeBodyAudit = true;

    /** 【修690 D4】重点方法基线：LivingEntity.getHealth/setHealth、Entity.setRemoved/remove、
     *  EventBus.post、ServerPlayer.die 首次见到时记体签名，重转换时比对（默认 true，只审计）。
     *  <p>关法：criticalMethodBaseline=false。 */
    public boolean criticalMethodBaseline = true;
    /** 【修690 D4】方法体漂移时是否自动还原（默认 false；先审计一轮再开）。 */
    public boolean criticalMethodRestore = false;

    /** 【修626-BE】一局最多写多少行 agent 日志（默认 3000；超出只计数，防刷屏）。 */
    public int logMaxLines = 3000;

    /** 【修626-BI · 3】**安全模式**：打开后**所有字节干预关闭**，只保留台账/自证 ——
     *  "无论如何先能进游戏"的兜底开关（agent 与 mod 两侧同名同义）。 */
    public boolean safeMode = false;

    /** 【修626-BJ · 4】**默认提议制**（默认 true）：自动判据（指纹/行为/重建链）不再直接封印，
     *  只写一条**提议**，由界面批准后才封 ⇒ 误伤从"开不了游戏"变成"多问一句"。 */
    public boolean proposeOnly = true;

    /**
     * 【CR86a · 2026-10-24】**拦截档位（agent 侧）**，与 mod 侧 {@code BaneConfig.interceptionTier} **同名同义同刻度**：
     * <ul>
     *   <li>{@code 0} 观测：一个字节都不改（只台账/自证）；</li>
     *   <li>{@code 1} 防御：只放行"保护我方"的干预，进攻性封印（对点名的对手做全返回/剥覆写）不落地；</li>
     *   <li>{@code 2} 标准：现状（攻防都做）。</li>
     * </ul>
     *
     * <p><b>为什么必须加</b>：docs/52 §4 自己写着"拦截档位只覆盖 mod 侧 mixin；agent 侧仍有
     * {@code safeMode} / 提议制两档，未合并成同一个总档"。后果是**同一个概念有两个刻度**：
     * 用户在界面上把 mod 侧拨到"0 观测"，agent 侧照旧封印 —— 而 agent 改的是**字节**，
     * 它才是"进不了游戏"那一侧（修319 事故）。两侧不同步 = 你以为停了其实没停。
     *
     * <p><b>与 safeMode 的关系</b>：{@code safeMode=true} 一票否决（等价于 0，且优先）；
     * 本键是**更细**的刻度，{@code safeMode=false} 时才按它判。
     *
     * <p><b>默认 2</b>：保持现状不变（改默认值等于给所有人换行为，那是另一件事）。
     */
    public int interceptionTier = 2;

    /** 【修626-CI】是否允许"对点名对手解禁引用封印"（默认 **false**）。
     *  实机证据：封返回引用的方法 ⇒ 对方代码拿 null ⇒ NPE 崩游戏（三次事故）。收益推测、代价确定 ⇒ 默认不做。 */
    public boolean refSealOpponents = false;

    /** 【修626-CS · 2026-10-12】自动封印是否必须**先经批准**（默认 **true**）。
     *  <p>缺口（实测）：`proposeOnly=true` 只覆盖"自动判据"（行为/指纹追封），而
     *  **反向点名（{@code InjectReverse}）当场就把前缀加进 sealMethods** ⇒
     *  "audit-first / 你点头才动手"这个承诺在自动链路上不成立。
     *  <p>语义：`true` ⇒ 反向点名学到的规则先进提议（`terminalbane-proposals.txt`），
     *  批准（`terminalbane-approved.txt` 写规则原文，如 `foreign$*`）后才生效；
     *  `false` ⇒ 恢复旧行为（学到即封）。用户**显式**写在配置里的
     *  `sealMethods` / `sealClasses` / `sealTargets` / `drillTargets` 不受本键影响。 */
    public boolean autoSealNeedsApproval = true;

    /** 【修626-CS43 · 2026-10-13】**配置防改守卫开关**（默认 true）。
     *  <p>为 false 时：{@link AntiPurge}（修457 配置/存在守卫）**不启动**——
     *  即允许在游戏运行中直接编辑 terminalbane-agent.properties 并让它生效。
     *  <p>为什么需要：它会把我方自己的改动**静默写回**（实测：界面上改的键被回写，
     *  导致 A/B 结论无效）。做实验时请关。 */
    public boolean antiPurge = true;

    /** 【修626-W D1】点名"要剥掉死亡链覆写"的类（逗号分隔子串；默认点名本项目已知的对手实体类）。
     *  <p>剥掉 hurt/actuallyHurt/setHealth/getHealth/die/remove/kill/isAlive/isDeadOrDying 的覆写
     *  ⇒ 调用落到原版实现（对手不能再自己宣布"不死"）。详见 {@link OverrideStripper}。 */
    public final java.util.List<String> stripOverrides = new java.util.ArrayList<String>();
    /** 【第32轮修161】transformer 心跳（检测被移除/重复注册；默认开）。 */
    public boolean transformerHeartbeat = true;
    /** 【第32轮修161】心跳间隔（毫秒，默认 60 秒）。 */
    /** 【修333-W1】transformer 心跳间隔（毫秒）—— 默认 3 秒（原 60000：红队推演说 W1「JVM 移除我方 transformer 后
     *  最长 60 秒没人补」⇒ 空窗太大；现在下限 2000、默认 3000，空窗 ≤3 秒）。 */
    public int heartbeatIntervalMs = 3000;
    /** 【第32轮修161】完整性巡检（agent 类字节 vs jar；运行期 jar 变更监测；默认开）。 */
    public boolean integrityAudit = true;
    /** 【第32轮修166】文件护卫：第三方 NIO 删除/移动我方文件 → 拦（Files.delete/deleteIfExists/move 改指 HookBridge 包装；默认开）。 */
    public boolean fileGuard = true;

    /** 【修349-W14】动态调用点整类封印（**默认关**）：第三方类**含 invokedynamic** 且名字命中危险形状词 ⇒ 整类封印。
     *  <p>红队第五轮 W14：invokedynamic 的调用目标**运行期**才由 bootstrap 决定 ⇒ 调用点替换**够不着**它；
     *  本项把「够不着」提升为「整类拿下」（连 lambda 体一起封）。
     *  <p>默认关的原因：大量**良性** mod 也使用 lambda / 字符串拼接（都会产生 invokedynamic）⇒ 开着有误伤风险；
     *  只有在确认「对手在用动态调用点规避拦截」时才开。 */
    public boolean indyHardSeal = false;
    /** 【第32轮修167】线程池守卫：第三方 Executors.new* / ForkJoinPool.execute|submit|invoke → 哑火（防绕过 threadBlock 的池化线程；默认开）。 */
    public boolean poolGuard = true;
    /** 【第32轮修168】仪器面封锁：第三方对 Instrumentation 的 addTransformer/removeTransformer/retransformClasses/redefineClasses/redefineModule 等调用 → 哑火（默认开）。 */
    public boolean instrGuard = true;
    /** 【第32轮修169】自我基线：我方（com/terminalbane/*）类在加载期与 mod jar 字节不一致（疑被他人改写）→ 直接还原为 jar 原版字节（默认开）。 */
    public boolean selfBaseline = true;
    /** 【修1276】自证到方法体：我方类"结构没变但方法体被换掉"也算被改写（防把 guard 的方法体换成 return）。
     *  指纹忽略常量池顺序/调试信息/行号 ⇒ 不会重蹈修629 之前的误判；默认开。 */
    public boolean selfBodyGuard = false;
    /** 【第32轮修170】类定义封锁：第三方 ClassLoader.defineClass 全形态 → 改指 HookBridge 包装（一律拦；默认开）。 */
    public boolean defineGuard = true;
    /** 【第32轮修173】反侦察审计：第三方类引用我方命名空间（com/terminalbane）→ 记日志 + 计数（默认开）。 */
    public boolean counterIntel = true;
    /** 拦截 Native：审计 System.load / loadLibrary。 */
    public boolean guardNative = true;
    /** 拦截 JNA：监控 com.sun.jna 类加载。 */
    public boolean guardJna = true;
    /** Unsafe 类拦截：审计反射获取 Unsafe。 */
    public boolean guardUnsafe = true;
    /** ASM 字节码修改拦截：审计动态定义类 + ASM 类加载。 */
    public boolean guardAsm = true;
    /** Javassist 字节码修改拦截。 */
    public boolean guardJavassist = true;
    /** ClassLoader 设置拦截。 */
    public boolean guardClassLoader = true;
    /** ModLauncher Core 拦截（审计）。 */
    public boolean guardModLauncher = true;
    /** Mixin 拦截（审计）。 */
    public boolean guardMixin = true;
    /** 【修626-CS42 诚实标注】**未接线**：文档原写"危险项（native/进程）直接拒绝而不是转发"，
     *  但实机审计（tools/effective-switch-audit.py）确认**全代码库没有任何运行时读取**——
     *  改它不会改变任何行为（只在配置读写/预设里出现）。若要真正启用，需在 HookBridge 的
     *  native/exec 分支里按它切换"拒绝 vs 转发"。 */
    public boolean strictBlock = false;

    /** 第28轮修5：调用点替换前的“HookBridge 可解析”闸门（防服务层类 NoClassDefFoundError；默认开）。 */
    public boolean resolveGate = true;

    /** 剑 mod（terminalbane）的 mods 目录 —— agent 启动时检查这里有没有未禁用的 terminalbane*.jar；
     * 没有则整体静默（不改任何字节码），防止"mod 被移走而 agent 还挂着"把游戏搞崩。 */
    public String modsDir = "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods";
    /** 【第32轮修213】已加载原生库（.so）审计：枚举 /proc/self/maps + 扫 mods 内嵌原生库（默认开）。 */
    /** 【修274】运行期注入巡检（InjectSweep）：运行期字节 vs 干净基线方法名 diff，命中即 retransform 自愈。 */
    public boolean injectSweep = true;
    /** 【修274】巡检间隔（毫秒，首轮固定 45s 后）。 */
    public long injectSweepIntervalMs = 30000L;
    public boolean nativeAudit = true;
    /** 【修459 中性化】是否允许把“第三方 transformer”的字节直接封印（其 transform(...) ⇒ 返回 null）。
     *  比 removeTransformer 更抗“摘了又重挂”：封印名单会一直留着，重挂回来的实例仍是空壳。
     *  结构判据：非我方 / 非框架 / 来源为 /mods/ 或第三方 javaagent jar（含 Premain-Class）。 */
    public boolean neutralizeEnemyTransformers = true;
    /** 【第32轮修213】审计周期（毫秒，默认 30 秒）。 */
    public long nativeAuditIntervalMs = 30000L;
    /** 【第32轮修213】是否扫描 mods 目录里内嵌原生库（lib/**\u002a.so）的 jar（默认开）。 */
    public boolean nativeAuditModsScan = true;
    /** 【第32轮修213】额外“可信路径前缀”（逗号分隔；默认空）。 */
    public String nativeAuditAllow = "";
    /** 【第32轮修215】来源三证（L1 缝1）：包名像框架但 jar 来自 mods/可写目录 → 判为伪装，按第三方处理。 */
    public boolean originTriple = true; // 【第32轮修295】重开（原修224 紧急关闭）：误判已治 —— agent 侧 ClassOrigin 修250 起有 isLegitHome（libraries/versions/assets/jrt 豁免）＋ mod 侧修295 补同款豁免。回退法：改回 false（或 properties 写 originTriple=false）。
    // "可写目录"判据会把框架/原版一起误判（实测 862 行误判 + 闪退）⇒ 该防线改为 opt-in（只认 /mods/）
    /** 【第32轮修215】引导域降信任（L1 缝4）：bootstrap 域出现非框架类 → 列为不信任源，整体按第三方处理。 */
    public boolean bootstrapDistrust = true;
    /** 【第32轮修215】动态定义审计（L1 缝2）：LambdaMetafactory / Lookup#defineClass / Unsafe#defineClass → 记来源。 */
    public boolean dynamicAudit = true;
    /** 【第32轮修215】Mixin 形态审计（L1 缝3）：是 Mixin 却不带 handler$（@Overwrite/自研注入）→ 记一条。 */
    public boolean mixinShape = true;
    /** 【第32轮修216】保活源定向加固：读 mod 侧 terminalbane-lifesources.txt，把承载物整体按第三方处理。 */
    public boolean lifeSourceTargets = true;
    /** 【第32轮修225】方法级断链：把 mod 定位到的“重建动作”（类#方法）按调用点哑火。 */
    public boolean lifeSourceMethodCut = true;
    /** 【第32轮修226】总线审计：记录“会调用 EventBus.unregister 的第三方类”（拔线嫌疑人名单）。 */
    public boolean busAudit = true;
    /** 【第32轮修217】反探测记账：第三方类含我方标识串（命名空间/jar 名/标记文件）→ 记来源。 */
    public boolean antiProbe = true;
    /** 【第32轮修219】原生层守卫：审计“可写目录/(deleted) 的已加载 .so”并写不信任名单（配合 tbLoad 拦截）。 */
    public boolean nativeGuard = true;
    /** 【第32轮修220】@Overwrite 封堵：Mixin 不带 handler$（@Overwrite/自研注入）→ 按“注入源根包”安装目标侧调用点规则。 */
    public boolean overwriteSeal = true;
    /** 【第32轮修221】安装后主动补课：@Overwrite 规则一装好就把“已加载且引用该注入源”的框架类 retransform 一遍。 */
    public boolean injectRetrofit = true;

    // ---- 第28轮修18：调用点修复（原版类里被注入的坏调用） ----

    /** 调用点修复规则（见 {@link CallFix}）。 */
    /** 【审查 P1-6】**线程安全**：运行期（OverwriteSeal/RenderChainSeal/LifeSourceTargets）会从 transform 线程
     *  追加规则，而热路径（selectFixes/patchCalls）同时在读 ⇒ 原来普通 ArrayList 会 CME（被外层 catch 吞成
     *  "放过该类"）。改 COW：读多写少，语义正好。 */
    public final List<CallFix> callFixes = new java.util.concurrent.CopyOnWriteArrayList<CallFix>();

    /** 【修626-CS36 · 2026-10-13】**调用点修复总开关（A/B 用）**。
     *  <p>为 true 时：{@link #load(String)} 在**所有规则装配完成后**清空 {@code callFixes}
     *  ⇒ agent 一条调用点规则都不应用（A2 自检行显示"调用点修复=0"）。
     *  <p>为什么需要：{@code DEFAULT_CALL_FIXES} 是**编译进代码的内置规则**，只清空配置档的
     *  {@code callFixes=} 清不掉它（实测：关掉封印/drill 后仍是 231 条）⇒ 之前的"agent 层关闭"
     *  实验其实没关干净。 */
    public boolean callFixOff = false;

    // ---- 【20261224】改血读锁 / 反射缓存盾（两把 Agent 侧独立小盾；默认开，可配置关） ----

    /**
     * 【20261224 改血读锁】**健康 getter 入口闸 + 返回钩 + setter 入口闸**（独立可重转换 CFT
     * {@link HealthGetterShield}）：对 {@code net/minecraft/world/entity/LivingEntity} 与任何第三方类
     * 自己声明的 {@code getHealth/m_21223_()F}、{@code isAlive/m_6084_()Z}、
     * {@code isDeadOrDying/m_21224_()Z}、{@code setHealth/m_21153_(F)V} 以及静态包装方法
     * （{@code getHealth(LivingEntity,F)F} 等）在**最开头**插入桥闸；被按 0 血锁定时 getter 直接回 0 /
     * 判活回 false / 判死回 true / setter 直接拒写。第三方 Cutter 式尾钩/头部钩都盖不住入口闸。
     * <p>关法：{@code healthGetterShield=false}（关机前改 properties 或热重载；仅影响之后加载/重转换的类）。
     */
    public boolean healthGetterShield = true;

    /**
     * 【20261224 反射缓存盾】行为判据（{@link ReflectCacheShield}）：第三方类里命中
     * “清理 JDK 反射缓存”形状（直接读写 {@code java/lang/Class} 的 {@code reflectionData/declaredFields/
     * declaredMethods/publicFields...} 字段；或按名反射取这些字段；或强特征名 + 反射/Unsafe/句柄写入）的方法，
     * **只精确封这些方法体**（加入 {@code sealTargets}），不封整类、不碰普通反射。
     * <p>关法：{@code reflectCacheShield=false}。
     */
    public boolean reflectCacheShield = true;

    /** 调试用：把这些类的字节码 dump 到 {@link #dumpDir}（子串匹配，逗号分隔；空=不 dump）。 */
    public final List<String> dumpClasses = new ArrayList<String>();

    /** dump 目录。 */
    public String dumpDir = "/storage/emulated/0/FCL/tb_dump";
    /** 【第31轮修66】mod 写的“就绪标记文件”（agent 用它判断“游戏跑起来了”，避免反射问游戏类）。 */
    public String readyFlagFile = "/storage/emulated/0/FCL/tb_game_ready";

    /** 规则分隔符（properties 里一行写多条）。 */
    public static final String CALL_FIX_SEPARATOR = "~";

    /** 内置调用点修复规则（修18）。 */
    public static final String[] DEFAULT_CALL_FIXES = {
            // ===== 【20261224】改血读锁：第三方对健康 getter/判死/setter 的调用点 → HookBridge =====
            //   只改 invokevirtual（@op=virtual）：super.getHealth()/super.isAlive() 等 invokespecial 不改
            //   （否则被桥转成虚调用会递归回第三方覆写），静态同名（invokestatic）不改（避免栈形态不符）。
            //   owner=* 是必须的：第三方实体覆写后调用点 owner 可能是子类而非 LivingEntity；
            //   HookBridge 侧以 Object 收 receiver（虚分派/桥内做真值逻辑）。仅 @third 类生效，原版/框架不碰。
            "@third,@op=virtual#*|getHealth|()F=com/terminalbane/core/HookBridge|tbGetHealth|(Ljava/lang/Object;)F",
            "@third,@op=virtual#*|m_21223_|()F=com/terminalbane/core/HookBridge|tbGetHealth|(Ljava/lang/Object;)F",
            "@third,@op=virtual#*|isAlive|()Z=com/terminalbane/core/HookBridge|tbIsAlive|(Ljava/lang/Object;)Z",
            "@third,@op=virtual#*|m_6084_|()Z=com/terminalbane/core/HookBridge|tbIsAlive|(Ljava/lang/Object;)Z",
            "@third,@op=virtual#*|isDeadOrDying|()Z=com/terminalbane/core/HookBridge|tbIsDeadOrDying|(Ljava/lang/Object;)Z",
            "@third,@op=virtual#*|m_21224_|()Z=com/terminalbane/core/HookBridge|tbIsDeadOrDying|(Ljava/lang/Object;)Z",
            "@third,@op=virtual#*|setHealth|(F)V=com/terminalbane/core/HookBridge|tbSetHealth|(Ljava/lang/Object;F)V",
            "@third,@op=virtual#*|m_21153_|(F)V=com/terminalbane/core/HookBridge|tbSetHealth|(Ljava/lang/Object;F)V",
            // 静态健康包装（例：getHealth(LivingEntity,F)F 先读原值再包一层假血/尾钩）：直接走返回钩，
            // 锁定/ERASED ⇒ 0；受守护 ⇒ 至少 1；否则透传原值。仅 invokestatic，且描述符限定双参形态。
            "@third,@op=static#*|getHealth|(Lnet/minecraft/world/entity/LivingEntity;F)F=com/terminalbane/core/HookBridge|tbHealthGetter|(Ljava/lang/Object;F)F",
            // ===== 第31轮修8：通用危险调用防线（@third = 只作用于「第三方类」，不针对任何具体 mod） =====
            // （第31轮修9：原来那两条针对特定对手的规则已删除 —— 本 agent 不再认识任何 mod 名字）
            // 判定：规则对**任意第三方类**生效；原版 / Forge / Mixin / JDK / Netty / LWJGL / Gson / 我们自己
            // 一律不碰（所以既「通用」又不会误伤框架）。NEUTER = 堆栈等价的原地哑火。
            "@third#java/lang/System|exit|(I)V=NEUTER",
            "@third#java/lang/Runtime|halt|(I)V=NEUTER",
            "@third#java/lang/Runtime|exit|(I)V=NEUTER",
            // 【修262】Runtime.exec 全 6 重载统一改指 HookBridge 包装（原来是 4 条 NEUTER + 缺 2 个 envp 重载）
            // ——改指后拿得到 PROC_BLOCKED 战果计数 + 调用者留证（外部原生注入链的主战场）
            "@third#java/lang/Runtime|exec|(Ljava/lang/String;)Ljava/lang/Process;=com/terminalbane/core/HookBridge|exec|(Ljava/lang/Runtime;Ljava/lang/String;)Ljava/lang/Process;",
            "@third#java/lang/Runtime|exec|([Ljava/lang/String;)Ljava/lang/Process;=com/terminalbane/core/HookBridge|execA|(Ljava/lang/Runtime;[Ljava/lang/String;)Ljava/lang/Process;",
            "@third#java/lang/Runtime|exec|(Ljava/lang/String;[Ljava/lang/String;)Ljava/lang/Process;=com/terminalbane/core/HookBridge|execEnv|(Ljava/lang/Runtime;Ljava/lang/String;[Ljava/lang/String;)Ljava/lang/Process;",
            "@third#java/lang/Runtime|exec|([Ljava/lang/String;[Ljava/lang/String;)Ljava/lang/Process;=com/terminalbane/core/HookBridge|execAEnv|(Ljava/lang/Runtime;[Ljava/lang/String;[Ljava/lang/String;)Ljava/lang/Process;",
            "@third#java/lang/Runtime|exec|(Ljava/lang/String;[Ljava/lang/String;Ljava/io/File;)Ljava/lang/Process;=com/terminalbane/core/HookBridge|execEnvDir|(Ljava/lang/Runtime;Ljava/lang/String;[Ljava/lang/String;Ljava/io/File;)Ljava/lang/Process;",
            "@third#java/lang/Runtime|exec|([Ljava/lang/String;[Ljava/lang/String;Ljava/io/File;)Ljava/lang/Process;=com/terminalbane/core/HookBridge|execAEnvDir|(Ljava/lang/Runtime;[Ljava/lang/String;[Ljava/lang/String;Ljava/io/File;)Ljava/lang/Process;",
            "@third#java/lang/ProcessBuilder|start|()Ljava/lang/Process;=com/terminalbane/core/HookBridge|pbStart|(Ljava/lang/ProcessBuilder;)Ljava/lang/Process;",
            // 【第32轮修253】拔线拦截：第三方对 EventBus/IEventBus.unregister 的调用点 → 改指 HookBridge.tbUnregister
            //（等长 0xB8 改写，receiver=bus 接首参——与 tbDefineClass 改指先例同款约定；只拦「摘我方」，其余放行。
            //  实战：混沌凋灵 ChaosEventBus 每 5 秒摘我方监听器 ⇒ 免死/免伤/防清包全哑火，修252 只能被动复活 ⇒ 本刀打根源）
            "@third#net/minecraftforge/eventbus/api/" + AgentStrings.join("IEvent", "Bus") + "|unregister|(Ljava/lang/Object;)V=com/terminalbane/core/HookBridge|tbUnregister|(Ljava/lang/Object;Ljava/lang/Object;)V",
            "@third#net/minecraftforge/eventbus/" + AgentStrings.join("Event", "Bus") + "|unregister|(Ljava/lang/Object;)V=com/terminalbane/core/HookBridge|tbUnregister|(Ljava/lang/Object;Ljava/lang/Object;)V",
            // 【第32轮修219】原生层“可拦”：System.load(绝对路径) → 重定向到 mod 侧 HookBridge.tbLoad(path)
            //（判据=路径在可写目录 / 宿主私有目录白名单 ⇒ 可写位置的 .so 进不了进程）
            "@third#java/lang/System|load|(Ljava/lang/String;)V=com/terminalbane/core/HookBridge|tbLoad|(Ljava/lang/String;)V",
            // 【第32轮修219】原生层其它入口：Runtime.load0（内部真正干活的）/ ClassLoader.findNative
            "@third#java/lang/Runtime|load0|(Ljava/lang/Class;Ljava/lang/String;Z)V=NEUTER",
            "@third#java/lang/ClassLoader|findNative|(Ljava/lang/ClassLoader;Ljava/lang/String;)J=NEUTER",
            "@third#java/lang/ClassLoader|findNative|*=NEUTER",
            // 【第32轮修219】JNA 路径（它绕过 System.load 自己 dlopen）
            "@third#com/sun/jna/Native|load|*=NEUTER",
            "@third#com/sun/jna/Native|loadLibrary|*=NEUTER",
            "@third#com/sun/jna/NativeLibrary|getInstance|*=NEUTER",
            "@third#java/lang/System|loadLibrary|(Ljava/lang/String;)V=NEUTER",
            // ===== 第31轮修10：+9 条（native 加载补全 / 关服钩子 / 强杀线程 / 安全管理器 / TCCL 劫持 / 进程句柄）=====
            "@third#java/lang/ClassLoader|loadLibrary|(Ljava/lang/String;)V=NEUTER",
            "@third#java/lang/Runtime|load|(Ljava/lang/String;)V=NEUTER",
            "@third#java/lang/Runtime|addShutdownHook|(Ljava/lang/Thread;)V=NEUTER",
            "@third#java/lang/Thread|stop|()V=NEUTER",
            "@third#java/lang/Thread|stop|(Ljava/lang/Throwable;)V=NEUTER",
            "@third#java/lang/System|setSecurityManager|(Ljava/lang/SecurityManager;)V=NEUTER",
            "@third#java/lang/Thread|setContextClassLoader|(Ljava/lang/ClassLoader;)V=NEUTER",
            "@third#java/lang/ProcessHandle|destroy|()Z=NEUTER",
            "@third#java/lang/ProcessHandle|destroyForcibly|()Z=NEUTER",
            // ===== 【第32轮修149】借鉴通用做法：JavaAgent attach / loadAgent 攻击链（第三方类里的直接调用 → 哑火）=====
            "@third#com/sun/tools/attach/VirtualMachine|attach|(Ljava/lang/String;)Lcom/sun/tools/attach/VirtualMachine;=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|attach|(Lcom/sun/tools/attach/VirtualMachineDescriptor;)Lcom/sun/tools/attach/VirtualMachine;=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|loadAgent|(Ljava/lang/String;)V=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|loadAgentLibrary|(Ljava/lang/String;)V=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|loadAgentPath|(Ljava/lang/String;)V=NEUTER",
            // ===== 【修743】JVM 级注入面：第三方 appendToBootstrap/SystemClassLoaderSearch → 哑火 =====
            //   某些第三方类会在 {@code <clinit>} 中调用上述方法；在部分 JVM 上会触发 libinstrument 崩溃。
            //   这是对任意第三方类生效的通用危险调用规则，不点名任何具体 Mod。
            //   NEUTER = 堆栈等价原地哑火（弹 receiver+arg，void 返回），调用不会发生、JVM 不会崩。
            "@third#java/lang/instrument/Instrumentation|appendToBootstrapClassLoaderSearch|(Ljava/util/jar/JarFile;)V=NEUTER",
            "@third#java/lang/instrument/Instrumentation|appendToSystemClassLoaderSearch|(Ljava/util/jar/JarFile;)V=NEUTER",
            // ===== 【第32轮修174】假日志面：第三方替换 System.out/err/in → 哑火（不能劫持标准流）=====
            "@third#java/lang/System|setOut|(Ljava/io/PrintStream;)V=NEUTER",
            "@third#java/lang/System|setErr|(Ljava/io/PrintStream;)V=NEUTER",
            "@third#java/lang/System|setIn|(Ljava/io/InputStream;)V=NEUTER",
            // ===== 【20261224】对象头/类指针改写闸：第三方 Unsafe.putLong/putAddress(Object,long,long) → HookBridge =====
            // 病根：某些第三方代码用 Unsafe 把对象头 klass 指针写成另一个类，若对象被多个类型共享，
            //       其它实体渲染时会被强转成另一类 → ClassCastException 崩客户端。
            // 做法：第三方所有这样的调用改走 HookBridge；offset=8（对象头 klass 指针）一律拦截并留证，
            //       其它 offset（正常字段写）原样委托回真实 Unsafe。属于结构性防线，不点名任何 mod。
            "@third#sun/misc/Unsafe|putLong|(Ljava/lang/Object;JJ)V=com/terminalbane/core/HookBridge|tbUnsafePutLong|(Ljava/lang/Object;Ljava/lang/Object;JJ)V",
            "@third#jdk/internal/misc/Unsafe|putLong|(Ljava/lang/Object;JJ)V=com/terminalbane/core/HookBridge|tbUnsafePutLong|(Ljava/lang/Object;Ljava/lang/Object;JJ)V",
            "@third#sun/misc/Unsafe|putAddress|(Ljava/lang/Object;JJ)V=com/terminalbane/core/HookBridge|tbUnsafePutAddress|(Ljava/lang/Object;Ljava/lang/Object;JJ)V",
            "@third#jdk/internal/misc/Unsafe|putAddress|(Ljava/lang/Object;JJ)V=com/terminalbane/core/HookBridge|tbUnsafePutAddress|(Ljava/lang/Object;Ljava/lang/Object;JJ)V",
    };

    /** 对手前缀（第31轮修9：**默认清空** —— 去针对化；需要时由用户自行追加）。 */
    /** 【第32轮修105】Unsafe 封锁规则包（第三方类里：拿到 Unsafe 的两个"门"都堵 —— getUnsafe() 调用 + theUnsafe 字段读取）。 */
    /**
     * 【修907】**基础设施豁免**：这些是"库"，不是对手。它们合法使用 Unsafe 做零拷贝/线程/渲染，
     * 一并封掉会直接把网络、渲染、ASM、启动器打崩（Netty 的 PlatformDependent0 就是典型）。
     * 写法与 CallFix 的类过滤一致：`!前缀` = 排除。
     */
    public static final String UNSAFE_SEAL_EXCEPT =
            "!io/netty,!com/google,!org/lwjgl,!org/apache,!org/jetbrains,!kotlin,"
                    + "!it/unimi,!oshi,!com/github,!org/objectweb,!net/fabricmc,"
                    + "!mio/,!com/tungsten,!org/slf4j,!com/mojang,!net/minecraftforge,!cpw/mods,"
                    + "!org/spongepowered,!java/,!jdk/,!sun/,!android/,!dalvik/,!com/terminalbane";

    /** 【修907】把豁免拼进 4 条 Unsafe 规则（`@third` + 一串 `!前缀`）。 */
    public static final String[] DEFAULT_UNSAFE_BLOCKS = {
            "@third," + UNSAFE_SEAL_EXCEPT + "#sun/misc/Unsafe|getUnsafe|()Lsun/misc/Unsafe;=NEUTER",
            "@third," + UNSAFE_SEAL_EXCEPT + "#jdk/internal/misc/Unsafe|getUnsafe|()Ljdk/internal/misc/Unsafe;=NEUTER",
            "@third," + UNSAFE_SEAL_EXCEPT + "#field:sun/misc/Unsafe|theUnsafe|Lsun/misc/Unsafe;=NEUTER",
            "@third," + UNSAFE_SEAL_EXCEPT + "#field:jdk/internal/misc/Unsafe|theUnsafe|Ljdk/internal/misc/Unsafe;=NEUTER"
    };
    /**
     * 【修627 · A3 补口】Unsafe「枚举式获取」封锁。
     *
     * <p><b>病根</b>（2026-10-27 外部模组通用机制中的 {@code UnsafeUtil.<clinit>} 实证）：
     * <pre>
     * for (Field f : Unsafe.class.getDeclaredFields())
     *     if (f.getType() == Unsafe.class) { f.setAccessible(true); unsafe = (Unsafe) f.get(null); break; }
     * </pre>
     * 这条路径<b>同时绕开</b>我们已有的三道闸：用 class 字面量（不调 forName）、
     * 按类型枚举（不按名取 theUnsafe）、从不调 getUnsafe()。
     * 一旦拿到 Unsafe，{@code putAddress}/{@code putInt} 可直接改内存 ——
     * 外部模组的 {@code killGame()} 就靠 {@code Unsafe.putAddress(固定地址, 值)} 硬自毁，连 kill -9 都来不及走。
     *
     * <p><b>刀法</b>：拦「对 Unsafe 家族做反射枚举 / 取字段」的调用点，改指 HookBridge 包装，
     * 由它用 <b>Class 对象</b>判定接收者是不是 Unsafe 家族（不依赖调用方写什么字符串）。
     * 只作用于第三方类（{@code @third}），我方 {@code UnsafeKit}/{@code KlassPtr} 走已加载类路径不受影响。
     */
    public static final String[] DEFAULT_UNSAFE_ENUM_BLOCKS = {
            "@third#java/lang/Class|getDeclaredFields|()[Ljava/lang/reflect/Field;=com/terminalbane/core/HookBridge|tbDeclaredFields|(Ljava/lang/Class;)[Ljava/lang/reflect/Field;",
            "@third#java/lang/Class|getDeclaredField|(Ljava/lang/String;)Ljava/lang/reflect/Field;=com/terminalbane/core/HookBridge|tbDeclaredField|(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/reflect/Field;",
            "@third#java/lang/Class|getFields|()[Ljava/lang/reflect/Field;=com/terminalbane/core/HookBridge|tbFields|(Ljava/lang/Class;)[Ljava/lang/reflect/Field;",
            "@third#java/lang/Class|getField|(Ljava/lang/String;)Ljava/lang/reflect/Field;=com/terminalbane/core/HookBridge|tbField|(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/reflect/Field;"
    };

    /**
     * 【修1003】写准入规则包 —— 借鉴通用做法 的 {@code UnsafeTransformer + SafeReflection/SafeMethodHandle + AccessRules}，
     * 把第三方类里**真正落笔**的那几种调用改指 mod 侧 {@code AccessAcl}。
     *
     * <p><b>和已有四道 Unsafe 闸的分工</b>（那四道是"进门"，这里是"落笔"）：
     * <ul>
     *   <li>{@link #DEFAULT_UNSAFE_BLOCKS}：堵 {@code getUnsafe()/theUnsafe}（拿不到）；</li>
     *   <li>{@link #DEFAULT_UNSAFE_ENUM_BLOCKS}：堵"枚举 Unsafe 字段拿实例"（绕不过去）；</li>
     *   <li>本包：万一它已经有 Unsafe，也只让它写**自己的**对象 —— 写 {@code com.terminalbane.*} 一律跳过，
     *       写 {@code net.minecraft*} 默认只留证（{@code enforceMc} 打开才拦）。</li>
     * </ul>
     *
     * <p><b>为什么判据是"目标对象"而不是"调用者"</b>：2.6 的 {@code 栈回溯拦截器} 会把
     * {@code com.example.*} 的栈帧替换成上一个干净帧（还兜底伪造 {@code MinecraftServer.run}），
     * 任何靠栈归因的判定都可能被骗；而"我正在往哪个对象上写"是它改不了的。
     *
     * <p>描述符里 receiver 一律用 {@code Ljava/lang/Object;}：调用点压上来的是 {@code sun.misc.Unsafe} 实例，
     * 赋给 Object 形参是合法的（避免把 {@code sun/misc/Unsafe} 写进我们自己的方法描述符，减少链接面）。
     */
    public static final String[] DEFAULT_ACCESS_ACL = {
            "@third," + UNSAFE_SEAL_EXCEPT + "#java/lang/reflect/Field|set|(Ljava/lang/Object;Ljava/lang/Object;)V=com/terminalbane/core/AccessAcl|fieldSet|(Ljava/lang/reflect/Field;Ljava/lang/Object;Ljava/lang/Object;)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#java/lang/reflect/Field|setAccessible|(Z)V=com/terminalbane/core/AccessAcl|setAccessible|(Ljava/lang/reflect/AccessibleObject;Z)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#java/lang/reflect/Field|setInt|(Ljava/lang/Object;I)V=com/terminalbane/core/AccessAcl|fieldSetInt|(Ljava/lang/reflect/Field;Ljava/lang/Object;I)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#java/lang/reflect/Field|setLong|(Ljava/lang/Object;J)V=com/terminalbane/core/AccessAcl|fieldSetLong|(Ljava/lang/reflect/Field;Ljava/lang/Object;J)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#java/lang/reflect/Field|setFloat|(Ljava/lang/Object;F)V=com/terminalbane/core/AccessAcl|fieldSetFloat|(Ljava/lang/reflect/Field;Ljava/lang/Object;F)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#java/lang/reflect/Field|setDouble|(Ljava/lang/Object;D)V=com/terminalbane/core/AccessAcl|fieldSetDouble|(Ljava/lang/reflect/Field;Ljava/lang/Object;D)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#java/lang/reflect/Field|setBoolean|(Ljava/lang/Object;Z)V=com/terminalbane/core/AccessAcl|fieldSetBoolean|(Ljava/lang/reflect/Field;Ljava/lang/Object;Z)V",
            // 【修1008】隐藏类政策：第三方开机后 defineHiddenClass 一律哑火（栈里会变成 /0x 那种隐形帧，
            //   2.6 的 HiddenClassLoader 正是靠它躲按名封杀）；我方/框架已由 UNSAFE_SEAL_EXCEPT 豁免。
            "@third," + UNSAFE_SEAL_EXCEPT + "#java/lang/invoke/MethodHandles$Lookup|defineHiddenClass|*=NEUTER",
            "@third," + UNSAFE_SEAL_EXCEPT + "#java/lang/invoke/MethodHandles$Lookup|defineHiddenClassWithClassData|*=NEUTER",
            "@third," + UNSAFE_SEAL_EXCEPT + "#sun/misc/Unsafe|putObject|(Ljava/lang/Object;JLjava/lang/Object;)V=com/terminalbane/core/AccessAcl|putObject|(Ljava/lang/Object;Ljava/lang/Object;JLjava/lang/Object;)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#sun/misc/Unsafe|putObjectVolatile|(Ljava/lang/Object;JLjava/lang/Object;)V=com/terminalbane/core/AccessAcl|putObjectVolatile|(Ljava/lang/Object;Ljava/lang/Object;JLjava/lang/Object;)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#sun/misc/Unsafe|putInt|(Ljava/lang/Object;JI)V=com/terminalbane/core/AccessAcl|putInt|(Ljava/lang/Object;Ljava/lang/Object;JI)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#sun/misc/Unsafe|putIntVolatile|(Ljava/lang/Object;JI)V=com/terminalbane/core/AccessAcl|putIntVolatile|(Ljava/lang/Object;Ljava/lang/Object;JI)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#sun/misc/Unsafe|putLong|(Ljava/lang/Object;JJ)V=com/terminalbane/core/AccessAcl|putLong|(Ljava/lang/Object;Ljava/lang/Object;JJ)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#sun/misc/Unsafe|putLongVolatile|(Ljava/lang/Object;JJ)V=com/terminalbane/core/AccessAcl|putLongVolatile|(Ljava/lang/Object;Ljava/lang/Object;JJ)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#sun/misc/Unsafe|putFloat|(Ljava/lang/Object;JF)V=com/terminalbane/core/AccessAcl|putFloat|(Ljava/lang/Object;Ljava/lang/Object;JF)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#sun/misc/Unsafe|putDouble|(Ljava/lang/Object;JD)V=com/terminalbane/core/AccessAcl|putDouble|(Ljava/lang/Object;Ljava/lang/Object;JD)V",
            "@third," + UNSAFE_SEAL_EXCEPT + "#sun/misc/Unsafe|putBoolean|(Ljava/lang/Object;JZ)V=com/terminalbane/core/AccessAcl|putBoolean|(Ljava/lang/Object;Ljava/lang/Object;JZ)V"
    };

    /**
     * 【修633】自证扫描总闸（W45 字节自证 / W47 FFM 形态 / W55 隐藏类 / W52 jar 指纹）。
     *
     * <p><b>为什么加这个键</b>：这四套扫描原来由系统属性 {@code -Dtb.auditSweep=1} 控制，
     * 而修520 为降载把默认值设为 {@code "0"} ⇒ **它们从上线起就一次没跑过**，
     * stats 里常年显示「字节自证=未扫 / 自身自证=未扫 / 渲染链点名=未扫」。
     * 系统属性对用户不可见、不可配（FCL 里改不了），等于**代码写了但永远不接线**。
     *
     * <p><b>默认值</b>：仍为 {@code false}（尊重修520 的降载结论：这四套是纯观察型重活，
     * 45AJ 实测本局堆 97%、设备仅剩 308MB）。但现在它是**可见、可配**的开关，
     * 需要取证时打开即可，不必再改启动参数。
     */
    public boolean auditSweep = false;

    /** 【修627】Unsafe 枚举封锁开关（默认开：这是自毁链的最后一环，关掉等于放开内存自毁）。 */
    public boolean unsafeEnumGuard = true;

    /** 【修1003】写准入（反射 / Unsafe 落笔）总开关：默认开。关掉等于回到"拿到 Unsafe 就能随便写"。 */
    public boolean accessAcl = true;

    /** 【修1005】组合规则审计（通用做法2.6 的 DetectionRule/RuleType）：只留证、不处决。 */
    public boolean comboAudit = true;

    /** 【修1005】额外的组合规则（追加在 {@link ComboRule#DEFAULTS} 之后）。 */
    public final List<String> comboRules = new ArrayList<String>();

    // 注：是否对 MC/Forge 目标真拦由 **mod 侧** BaneConfig.accessAclEnforceMc 决定（判据在 mod 里执行）；
    //     agent 这边只负责"要不要把规则包编进调用点修复表"。

    /**
     * 【修628 · A1 补口】实体存储写闸：第三方类里"把实体存储引用整体换掉"的 PUTFIELD 就地丢弃。
     *
     * <p><b>病根</b>（2026-10-27 逆向外部模组 实证）：它不走 {@code EntityLookup.add()}，
     * 而是在字节码层把 {@code byId}/{@code byUuid}/{@code entityMap}/{@code visibleEntityStorage}
     * 等 33 个字段的读写改道，直接 {@code field = 代理对象} 换引用 ⇒
     * 我们的 60 个方法级 mixin（含 {@code EntityLookupGuardMixin}）全部落空。
     *
     * <p><b>刀法</b>：在第三方类的字节码里，对写这些字段的 PUTFIELD 就地丢弃（栈等价、3 字节等长）。
     * 判据 = <b>字段 owner + 名字</b>白名单（客观、不点名任何 mod）；原版/Forge/JDK 类不碰。
     * 关法：properties {@code entityStoreWriteGuard=false}。
     */
    public boolean entityStoreWriteGuard = true;

    /** 【第32轮修149】JavaAgent attach / loadAgent 攻击链（第三方类里直接调用 → 哑火；纯 JDK 类名，无 mod 名单，默认开）。 */
    public static final String[] DEFAULT_ATTACH_BLOCKS = {
            "@third#com/sun/tools/attach/VirtualMachine|attach|(Ljava/lang/String;)Lcom/sun/tools/attach/VirtualMachine;=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|attach|(Lcom/sun/tools/attach/VirtualMachineDescriptor;)Lcom/sun/tools/attach/VirtualMachine;=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|loadAgent|(Ljava/lang/String;)V=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|loadAgentLibrary|(Ljava/lang/String;)V=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|loadAgentPath|(Ljava/lang/String;)V=NEUTER"
    };
    /** 【第32轮修151】实体表保护判定（第三方类里 canRemoveEntity(Object) → 恒真哑火；纯签名判据，无 mod 名单，默认开）。 */
    public static final String[] DEFAULT_ENTITYGUARD_BLOCKS = {
            "@third#*|canRemoveEntity|(Ljava/lang/Object;)Z=NEUTER_TRUE"
    };

    /** 【第32轮修191】通用防踢/防伪造死亡规则（结构性，不点名第三方类）。 */
    public static final String[] DEFAULT_FAKEDEATH_BLOCKS = {
            // 防踢：第三方类里对玩家列表/连接处理类的 void 方法调用 ⇒ 哑火（结构性，不点名模组）。
            "@third#net/minecraft/server/players/PlayerList|*|(*)V=NEUTER",
            "@third#net/minecraft/server/network/ServerGamePacketListenerImpl|*|(*)V=NEUTER",
            // 渲染闸门（调用点桥）：只保留真正的分发点，桥内解析到实例自己的 render。
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher#net/minecraft/client/renderer/entity/EntityRenderer|m_7392_|(Lnet/minecraft/world/entity/Entity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V=com/terminalbane/core/HookBridge|tbRender|(Ljava/lang/Object;Ljava/lang/Object;FFLjava/lang/Object;Ljava/lang/Object;I)V"
    };
    /** 【第32轮修160/162】外部模组 JVMTI“军火库”全量封锁：147 个 native + 10 个 Java 包装中，除两个鼠标输入探测外全封
     * —— 139 条 NEUTER（3 字节等长哑火）+ 15 条改指 HookBridge 包装（大实参没法等长，见外部桥接包装）。restorerSeal 开时入列。 */
    /**
     * 【修919】**通用直杀调用面**：任何第三方类里调用"一眼就是直杀"的静态方法（不管属于哪个模组），
     * 一律哑火。取代原来按类名装钩子的定向守卫。
     *
     * <p>作用域仍是 `@third`（原版/Forge/JDK/我方/库 豁免），方法名用**语义族**而不是某个类：
     * killPlayer / killEntity / removePlayer / eraseEntity / hardRemove / forceKill。
     */
    public static final String[] DEFAULT_STATIC_KILL_BLOCKS = {
            "@third#*|killPlayer|*=NEUTER",
            "@third#*|killEntity|*=NEUTER",
            "@third#*|removePlayer|*=NEUTER",
            "@third#*|removePlayerForcibly|*=NEUTER",
            "@third#*|eraseEntity|*=NEUTER",
            "@third#*|forceKill|*=NEUTER",
            "@third#*|hardRemove|*=NEUTER",
            "@third#*|setRemovedHard|*=NEUTER"
    };

    /** 【修915】把点名规则自动派生 owner=`*` 的通配版（默认开；仅作用于第三方类）。 */
    public boolean nativeAtomicSeal = true;
    /** 【修919】通用直杀调用面是否启用（默认开）。 */
    public boolean staticKillSeal = true;

    public static final String[] DEFAULT_NATIVE_BLOCKS = {};
    /** 【第32轮修165】“能拦则拦”补充（MH循环 / 类定义 / 隐藏类直呼；reflectGuard 开时入列，两个阶段都会兜底补入）。
     * · whileLoop/doWhileLoop/countedLoop → NEUTER（死循环拦截覆盖不到的 MH 构造循环，直接哑火构造）；
     * · Lookup.defineClass → NEUTER；defineHiddenClass（3 槽）/ defineHiddenClassWithClassData（5 槽）→ 改指
     *   HookBridge165.tbHiddenSeal / tbHiddenBlock（【修1133】先落隐藏类字节再拦，行为同 NEUTER=返回 null）。 */
    public static final String[] DEFAULT_HARD_INVOKE_BLOCKS = {
            "@third#java/lang/invoke/MethodHandles|whileLoop|*=NEUTER",
            "@third#java/lang/invoke/MethodHandles|doWhileLoop|*=NEUTER",
            "@third#java/lang/invoke/MethodHandles|countedLoop|*=NEUTER",
            "@third#java/lang/invoke/MethodHandles$Lookup|defineClass|*=NEUTER",
            "@third#java/lang/invoke/MethodHandles$Lookup|defineHiddenClass|([BZ[Ljava/lang/invoke/MethodHandles$Lookup$ClassOption;)Ljava/lang/invoke/MethodHandles$Lookup;=com/terminalbane/core/HookBridge165|tbHiddenSeal|([BZ[Ljava/lang/invoke/MethodHandles$Lookup$ClassOption;)Ljava/lang/invoke/MethodHandles$Lookup;",
            "@third#java/lang/invoke/MethodHandles$Lookup|defineHiddenClassWithClassData|([BLjava/lang/Object;Z[Ljava/lang/invoke/MethodHandles$Lookup$ClassOption;)Ljava/lang/invoke/MethodHandles$Lookup;=com/terminalbane/core/HookBridge165|tbHiddenBlock|([BLjava/lang/Object;Z[Ljava/lang/invoke/MethodHandles$Lookup$ClassOption;)Ljava/lang/invoke/MethodHandles$Lookup;",
            "@third#java/lang/invoke/MethodHandles|privateLookupIn|(Ljava/lang/Class;Ljava/lang/invoke/MethodHandles$Lookup;)Ljava/lang/invoke/MethodHandles$Lookup;=com/terminalbane/core/HookBridge165|tbPrivateLookupIn|(Ljava/lang/Class;Ljava/lang/invoke/MethodHandles$Lookup;)Ljava/lang/invoke/MethodHandles$Lookup;",
            "@third#java/lang/invoke/MethodHandles$Lookup|unreflect|(Ljava/lang/reflect/Method;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbUnreflect|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/reflect/Method;)Ljava/lang/invoke/MethodHandle;",
            // ===== 【第32轮修175】句柄面哨兵：findX → 改指 HookBridge165（运行时判定：我方/危险类或危险名 → 拦）=====
            "@third#java/lang/invoke/MethodHandles$Lookup|findStatic|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbFindStatic|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|findVirtual|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbFindVirtual|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|findSpecial|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbFindSpecial|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|findGetter|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbFindGetter|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|findSetter|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbFindSetter|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|findStaticGetter|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbFindStaticGetter|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|findStaticSetter|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbFindStaticSetter|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|findVarHandle|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;=com/terminalbane/core/HookBridge165|tbFindVarHandle|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|findStaticVarHandle|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;=com/terminalbane/core/HookBridge165|tbFindStaticVarHandle|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;",
            // 【第32轮修176】补全：findConstructor / findClass
            "@third#java/lang/invoke/MethodHandles$Lookup|findConstructor|(Ljava/lang/Class;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbFindConstructor|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|findClass|(Ljava/lang/String;)Ljava/lang/Class;=com/terminalbane/core/HookBridge165|tbFindClass|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;)Ljava/lang/Class;",
            // 【第32轮修178】unreflect家族补漏：Special/Getter/Setter/Constructor/VarHandle
            "@third#java/lang/invoke/MethodHandles$Lookup|unreflectSpecial|(Ljava/lang/reflect/Method;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbUnreflectSpecial|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/reflect/Method;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|unreflectGetter|(Ljava/lang/reflect/Field;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbUnreflectGetter|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/reflect/Field;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|unreflectSetter|(Ljava/lang/reflect/Field;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbUnreflectSetter|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/reflect/Field;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|unreflectConstructor|(Ljava/lang/reflect/Constructor;)Ljava/lang/invoke/MethodHandle;=com/terminalbane/core/HookBridge165|tbUnreflectConstructor|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/reflect/Constructor;)Ljava/lang/invoke/MethodHandle;",
            "@third#java/lang/invoke/MethodHandles$Lookup|unreflectVarHandle|(Ljava/lang/reflect/Field;)Ljava/lang/invoke/VarHandle;=com/terminalbane/core/HookBridge165|tbUnreflectVarHandle|(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/reflect/Field;)Ljava/lang/invoke/VarHandle;"
    };
    /** 【第32轮修166】文件护卫（fileGuard 开时入列）：第三方对 Files.delete/deleteIfExists/move 的调用 → 改指 HookBridge 包装（按路径选择性拦）。 */
    public static final String[] DEFAULT_FILE_GUARD_BLOCKS = {
            "@third#java/nio/file/Files|delete|(Ljava/nio/file/Path;)V=com/terminalbane/core/HookBridge|nioDelete|(Ljava/nio/file/Path;)V",
            "@third#java/nio/file/Files|deleteIfExists|(Ljava/nio/file/Path;)Z=com/terminalbane/core/HookBridge|nioDeleteIfExists|(Ljava/nio/file/Path;)Z",
            "@third#java/nio/file/Files|move|(Ljava/nio/file/Path;Ljava/nio/file/Path;[Ljava/nio/file/CopyOption;)Ljava/nio/file/Path;=com/terminalbane/core/HookBridge|nioMove|(Ljava/nio/file/Path;Ljava/nio/file/Path;[Ljava/nio/file/CopyOption;)Ljava/nio/file/Path;",
            "@third#java/io/File|renameTo|(Ljava/io/File;)Z=com/terminalbane/core/HookBridge|fileRename|(Ljava/io/File;Ljava/io/File;)Z",
            "@third#java/nio/file/Files|write|(Ljava/nio/file/Path;[B[Ljava/nio/file/OpenOption;)Ljava/nio/file/Path;=com/terminalbane/core/HookBridge|nioWrite|(Ljava/nio/file/Path;[B[Ljava/nio/file/OpenOption;)Ljava/nio/file/Path;",
            "@third#java/nio/file/Files|copy|(Ljava/nio/file/Path;Ljava/nio/file/Path;[Ljava/nio/file/CopyOption;)Ljava/nio/file/Path;=com/terminalbane/core/HookBridge|nioCopy|(Ljava/nio/file/Path;Ljava/nio/file/Path;[Ljava/nio/file/CopyOption;)Ljava/nio/file/Path;",
            "@third#java/nio/file/Files|newOutputStream|(Ljava/nio/file/Path;[Ljava/nio/file/OpenOption;)Ljava/io/OutputStream;=com/terminalbane/core/HookBridge|nioNewOutputStream|(Ljava/nio/file/Path;[Ljava/nio/file/OpenOption;)Ljava/io/OutputStream;",
            // 【修345-W11】补一条漏掉的写通道：Files.writeString（JDK11+；1.20.1 跑在 JRE17 上 ⇒ 它真实存在，
            //  而原来只覆盖了 write / newOutputStream / delete / move / copy）⇒ 对手可用它绕过文件护卫改我方文件。
            "@third#java/nio/file/Files|writeString|(Ljava/nio/file/Path;Ljava/lang/CharSequence;[Ljava/nio/file/OpenOption;)Ljava/nio/file/Path;=com/terminalbane/core/HookBridge|nioWriteString|(Ljava/nio/file/Path;Ljava/lang/CharSequence;[Ljava/nio/file/OpenOption;)Ljava/nio/file/Path;"
    };
    /** 【第32轮修167】线程池守卫（poolGuard 开时入列）：Executors.new* 工厂 / ForkJoinPool 提交入口 → NEUTER。 */
    /** 【修626-H · 2026-10-11】**线程面池化规则**——把第三方类里的池化线程来源改指 mod 侧 HookBridge 的**哑火池**。
     *
     * <p>为什么要有它（用户要求「监控到线程就掐」，这是池化那条缺口）：
     * 【修626-E】已能改写第三方类里**直接写的** {@code Thread.start()}，但 {@code Executors.newX()} /
     * {@code pool.execute()} 起的线程，{@code Thread.start()} 是在 JDK 内部（ThreadPoolExecutor.addWorker）
     * 调的 ⇒ 我们改不到 ⇒ 对手走池子照样起线程。
     *
     * <p>与既有 {@link #DEFAULT_POOL_GUARD_BLOCKS} 的区别（关键）：
     * 那条的动作是 {@code NEUTER}（{@code Executors.newX} 直接返回 null）⇒ **会把对方 API 打成 NPE**，
     * 这正是它当初被 {@code interfereRules} 总闸关掉的原因之一。
     * 本表走**桥接**：返回**哑火池**（标准 ScheduledExecutorService，永不建线程）与**已完成 Future**，
     * 既不建线程，也不违反 API 契约。
     *
     * <p>作用域纪律：**只在 {@code /mods/} 来源的第三方类上生效**（BaneTransformer 的 {@code threadWide}
     * 分支把本表并进 fixes）；JDK/框架/库包一律不动。拆弹文件里出现 {@code nointerrupt} ⇒ 桥接内部原样放行。 */
    public static final String[] THREAD_FACE_POOL_BLOCKS = {
            "@third#java/util/concurrent/Executors|newFixedThreadPool|(I)Ljava/util/concurrent/ExecutorService;"
                    + "=com/terminalbane/core/HookBridge|tbDeadPool|(I)Ljava/util/concurrent/ScheduledExecutorService;",
            "@third#java/util/concurrent/Executors|newSingleThreadExecutor|()Ljava/util/concurrent/ExecutorService;"
                    + "=com/terminalbane/core/HookBridge|tbDeadPool|()Ljava/util/concurrent/ScheduledExecutorService;",
            "@third#java/util/concurrent/Executors|newCachedThreadPool|()Ljava/util/concurrent/ExecutorService;"
                    + "=com/terminalbane/core/HookBridge|tbDeadPool|()Ljava/util/concurrent/ScheduledExecutorService;",
            "@third#java/util/concurrent/Executors|newScheduledThreadPool|(I)Ljava/util/concurrent/ScheduledExecutorService;"
                    + "=com/terminalbane/core/HookBridge|tbDeadPool|(I)Ljava/util/concurrent/ScheduledExecutorService;",
            "@third#java/util/concurrent/Executors|newSingleThreadScheduledExecutor|()Ljava/util/concurrent/ScheduledExecutorService;"
                    + "=com/terminalbane/core/HookBridge|tbDeadPool|()Ljava/util/concurrent/ScheduledExecutorService;",
            "@third#java/util/concurrent/Executors|newWorkStealingPool|()Ljava/util/concurrent/ExecutorService;"
                    + "=com/terminalbane/core/HookBridge|tbDeadPool|()Ljava/util/concurrent/ScheduledExecutorService;",
            "@third#java/util/concurrent/Executors|newWorkStealingPool|(I)Ljava/util/concurrent/ExecutorService;"
                    + "=com/terminalbane/core/HookBridge|tbDeadPool|(I)Ljava/util/concurrent/ScheduledExecutorService;",
            "@third#java/util/concurrent/Executor|execute|(Ljava/lang/Runnable;)V"
                    + "=com/terminalbane/core/HookBridge|tbPoolExecute|(Ljava/util/concurrent/Executor;Ljava/lang/Runnable;)V",
            "@third#java/util/concurrent/ExecutorService|submit|(Ljava/lang/Runnable;)Ljava/util/concurrent/Future;"
                    + "=com/terminalbane/core/HookBridge|tbPoolSubmitR|(Ljava/util/concurrent/ExecutorService;Ljava/lang/Runnable;)Ljava/util/concurrent/Future;",
            "@third#java/util/concurrent/ExecutorService|submit|(Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Future;"
                    + "=com/terminalbane/core/HookBridge|tbPoolSubmitC|(Ljava/util/concurrent/ExecutorService;Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Future;",
            "@third#java/util/concurrent/AbstractExecutorService|submit|(Ljava/lang/Runnable;)Ljava/util/concurrent/Future;"
                    + "=com/terminalbane/core/HookBridge|tbPoolSubmitR|(Ljava/util/concurrent/ExecutorService;Ljava/lang/Runnable;)Ljava/util/concurrent/Future;",
            "@third#java/util/concurrent/AbstractExecutorService|submit|(Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Future;"
                    + "=com/terminalbane/core/HookBridge|tbPoolSubmitC|(Ljava/util/concurrent/ExecutorService;Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Future;",
            // 【修626-H 补】调用点用**具体类**声明的也要覆盖（实测定因：CallFix 按调用点 owner 匹配，
            //   `ThreadPoolExecutor.execute(...)` 不会被 `Executor.execute` 那条命中 ⇒ 必须单列）
            "@third#java/util/concurrent/ThreadPoolExecutor|execute|(Ljava/lang/Runnable;)V"
                    + "=com/terminalbane/core/HookBridge|tbPoolExecute|(Ljava/util/concurrent/Executor;Ljava/lang/Runnable;)V",
            "@third#java/util/concurrent/ThreadPoolExecutor|submit|(Ljava/lang/Runnable;)Ljava/util/concurrent/Future;"
                    + "=com/terminalbane/core/HookBridge|tbPoolSubmitR|(Ljava/util/concurrent/ExecutorService;Ljava/lang/Runnable;)Ljava/util/concurrent/Future;",
            "@third#java/util/concurrent/ThreadPoolExecutor|submit|(Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Future;"
                    + "=com/terminalbane/core/HookBridge|tbPoolSubmitC|(Ljava/util/concurrent/ExecutorService;Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Future;",
            "@third#java/util/concurrent/ScheduledExecutorService|submit|(Ljava/lang/Runnable;)Ljava/util/concurrent/Future;"
                    + "=com/terminalbane/core/HookBridge|tbPoolSubmitR|(Ljava/util/concurrent/ExecutorService;Ljava/lang/Runnable;)Ljava/util/concurrent/Future;",
            "@third#java/util/concurrent/ScheduledExecutorService|submit|(Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Future;"
                    + "=com/terminalbane/core/HookBridge|tbPoolSubmitC|(Ljava/util/concurrent/ExecutorService;Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Future;",
            // schedule* 家族：周期任务 = 长期守护线程，属"监控到就掐"的核心目标
            "@third#java/util/concurrent/ScheduledExecutorService|schedule|(Ljava/lang/Runnable;JLjava/util/concurrent/TimeUnit;)Ljava/util/concurrent/ScheduledFuture;"
                    + "=com/terminalbane/core/HookBridge|tbPoolScheduleR|(Ljava/util/concurrent/ScheduledExecutorService;Ljava/lang/Runnable;JLjava/util/concurrent/TimeUnit;)Ljava/util/concurrent/ScheduledFuture;",
            "@third#java/util/concurrent/ScheduledExecutorService|schedule|(Ljava/util/concurrent/Callable;JLjava/util/concurrent/TimeUnit;)Ljava/util/concurrent/ScheduledFuture;"
                    + "=com/terminalbane/core/HookBridge|tbPoolScheduleC|(Ljava/util/concurrent/ScheduledExecutorService;Ljava/util/concurrent/Callable;JLjava/util/concurrent/TimeUnit;)Ljava/util/concurrent/ScheduledFuture;",
            "@third#java/util/concurrent/ScheduledExecutorService|scheduleAtFixedRate|(Ljava/lang/Runnable;JJLjava/util/concurrent/TimeUnit;)Ljava/util/concurrent/ScheduledFuture;"
                    + "=com/terminalbane/core/HookBridge|tbPoolScheduleRate|(Ljava/util/concurrent/ScheduledExecutorService;Ljava/lang/Runnable;JJLjava/util/concurrent/TimeUnit;)Ljava/util/concurrent/ScheduledFuture;",
            "@third#java/util/concurrent/ScheduledExecutorService|scheduleWithFixedDelay|(Ljava/lang/Runnable;JJLjava/util/concurrent/TimeUnit;)Ljava/util/concurrent/ScheduledFuture;"
                    + "=com/terminalbane/core/HookBridge|tbPoolScheduleDelay|(Ljava/util/concurrent/ScheduledExecutorService;Ljava/lang/Runnable;JJLjava/util/concurrent/TimeUnit;)Ljava/util/concurrent/ScheduledFuture;",
            // ForkJoinPool.execute（void ⇒ 丢弃安全）；invoke/submit 要返回结果，丢弃只能返 null ⇒ 不纳入
            "@third#java/util/concurrent/ForkJoinPool|execute|(Ljava/util/concurrent/ForkJoinTask;)V"
                    + "=com/terminalbane/core/HookBridge|tbForkExecute|(Ljava/util/concurrent/ForkJoinPool;Ljava/util/concurrent/ForkJoinTask;)V"
    };

    public static final String[] DEFAULT_POOL_GUARD_BLOCKS = {
            "@third#java/util/concurrent/Executors|newFixedThreadPool|*=NEUTER",
            "@third#java/util/concurrent/Executors|newCachedThreadPool|*=NEUTER",
            "@third#java/util/concurrent/Executors|newSingleThreadExecutor|*=NEUTER",
            "@third#java/util/concurrent/Executors|newScheduledThreadPool|*=NEUTER",
            "@third#java/util/concurrent/Executors|newSingleThreadScheduledExecutor|*=NEUTER",
            "@third#java/util/concurrent/Executors|newWorkStealingPool|*=NEUTER",
            "@third#java/util/concurrent/ForkJoinPool|execute|*=NEUTER",
            "@third#java/util/concurrent/ForkJoinPool|submit|*=NEUTER",
            "@third#java/util/concurrent/ForkJoinPool|invoke|*=NEUTER",
            // 【第32轮修173】直用线程池绕过封堵：ThreadPoolExecutor.execute/submit、AbstractExecutorService.submit
            "@third#java/util/concurrent/ThreadPoolExecutor|execute|*=NEUTER",
            "@third#java/util/concurrent/ThreadPoolExecutor|submit|*=NEUTER",
            "@third#java/util/concurrent/AbstractExecutorService|submit|*=NEUTER"
    };
/** 【第32轮修168】仪器面封锁（instrGuard 开时入列）：第三方对 Instrumentation 的“变压器管理 / 类重定义 / 模块开放”调用 → 哑火。 */
    public static final String[] DEFAULT_INSTR_BLOCKS = {
            "@third#java/lang/instrument/Instrumentation|removeTransformer|(Ljava/lang/instrument/ClassFileTransformer;)Z=NEUTER",
            "@third#java/lang/instrument/Instrumentation|addTransformer|(Ljava/lang/instrument/ClassFileTransformer;)V=NEUTER",
            "@third#java/lang/instrument/Instrumentation|addTransformer|(Ljava/lang/instrument/ClassFileTransformer;Z)V=NEUTER",
            "@third#java/lang/instrument/Instrumentation|retransformClasses|([Ljava/lang/Class;)V=NEUTER",
            "@third#java/lang/instrument/Instrumentation|redefineClasses|([Ljava/lang/instrument/ClassDefinition;)V=NEUTER",
            "@third#java/lang/instrument/Instrumentation|redefineModule|(Ljava/lang/Module;Ljava/util/Set;Ljava/util/Map;Ljava/util/Map;Ljava/util/Set;Ljava/util/Map;)V=NEUTER",
            "@third#java/lang/instrument/Instrumentation|setNativeMethodPrefix|(Ljava/lang/instrument/ClassFileTransformer;Ljava/lang/String;)V=NEUTER",
            // 【修463】补漏：单个 ClassDefinition 的 redefine（数组版上面已有；对手 ALLCLASS 风暴常用单发形态）
            "@third#java/lang/instrument/Instrumentation|redefineClasses|(Ljava/lang/instrument/ClassDefinition;)V=NEUTER"
    };
    /** 【第32轮修168】线程“冻结/解冻”面（threadBlock 开时入列）：第三方对其它线程 suspend / resume → 哑火。 */
    public static final String[] DEFAULT_THREAD_FREEZE_BLOCKS = {
            "@third#java/lang/Thread|suspend|()V=NEUTER",
            "@third#java/lang/Thread|resume|()V=NEUTER"
    };
    /** 【第32轮修170】类定义封锁（defineGuard 开时入列）：第三方 ClassLoader.defineClass 全形态 → 改指 HookBridge 包装（一律拦）。 */
    public static final String[] DEFAULT_DEFINE_BLOCKS = {
            "@third#*|defineClass|(Ljava/lang/String;[BII)Ljava/lang/Class;=com/terminalbane/core/HookBridge|tbDefineClass|(Ljava/lang/ClassLoader;Ljava/lang/String;[BII)Ljava/lang/Class;",
            "@third#*|defineClass|(Ljava/lang/String;[BIILjava/security/ProtectionDomain;)Ljava/lang/Class;=com/terminalbane/core/HookBridge|tbDefineClassPD|(Ljava/lang/ClassLoader;Ljava/lang/String;[BIILjava/security/ProtectionDomain;)Ljava/lang/Class;",
            "@third#*|defineClass|(Ljava/lang/String;Ljava/nio/ByteBuffer;Ljava/security/ProtectionDomain;)Ljava/lang/Class;=com/terminalbane/core/HookBridge|tbDefineClassBB|(Ljava/lang/ClassLoader;Ljava/lang/String;Ljava/nio/ByteBuffer;Ljava/security/ProtectionDomain;)Ljava/lang/Class;"
    };
    /** 【第32轮修169】远程装载面（guardClassLoader 开时入列）：第三方 URLClassLoader newInstance / addURL → 哑火。 */
    public static final String[] DEFAULT_REMOTE_BLOCKS = {
            "@third#*|newInstance|([Ljava/net/URL;Ljava/lang/ClassLoader;)Ljava/net/URLClassLoader;=NEUTER",
            "@third#*|newInstance|([Ljava/net/URL;)Ljava/net/URLClassLoader;=NEUTER",
            "@third#*|addURL|(Ljava/net/URL;)V=NEUTER"  // 子类内调用时 owner 是子类名，故用通配
    };
    public static final String[] DEFAULT_PREFIXES = {};

    /** 封印方法名（第31轮修9：**默认清空** —— 去针对化；需要时由用户自行追加）。 */
    public static final String[] DEFAULT_SEAL_METHODS = {};
    /** 【修1042】默认整类封印：外部 Boss 模组的 HasBarProcedure 在 ItemStack.inventoryTick（服务端线程也会跑）
     *  里读客户端 LocalPlayer/level 并遍历客户端实体表 ⇒ 与客户端线程并发改表时 CME（20:14/20:46/20:55 三连崩）。
     *  该类的两个方法只服务它自己的 HUD 血条（我方 BossBarPurge 已接管清条）⇒ 整类封为默认返回最安全。
     *  ★sealMethods 的精确名/前缀规则不会主动扫描第三方类（只扫"可能的宿主"）⇒ 必须用 sealClasses 点名。 */
    public static final String[] DEFAULT_SEAL_CLASSES = {};

    /** 【第32轮修159】外部模组“类还原器”入口名单（类 contains + 方法名相等；restorerSeal 开 → 方法体封为恒返回）。 */
    public static final String[] RESTORER_SEALS = {};

    // ── 【修1024】控制面 / 档位对齐 / 自证健康 新键（三处齐：字段 + AgentConfigLoader 读 + Template 写）──
    /** 【修1024】agent 命令面是否强制 nonce+HMAC（默认 false 灰度；mod 侧接线后设 true）。 */
    public boolean agentCmdSigRequired = false;

    /** 【修1024】安全键下限总闸：启动/合法重载拍快照，运行期安全键漂移 ⇒ 还原 + 告警 + 台账。 */
    public boolean securityFloor = true;

    /** 【修1024】档位对齐 mod 配置（取两侧更保守的一档）：默认开；读不到 mod 配置时退回本侧值。 */
    public boolean tierAlignWithMod = true;

    /** 【修1024】transformer 快检周期（毫秒）：原 30s 心跳之间插入的轻量哨兵检查（默认 2000）。 */
    public int heartbeatQuickMs = 2000;

    /** 【第32轮修161】关键布尔守卫（true→false = 降级；无令牌 → 回滚为 true）。 */
    public static final String[] GUARD_BOOL_KEYS = {
            "enabled", "exitGuard", "threadBlock", "threadMark", "strictBlock", "mixinGuard", "globalMixinStrip", "mixinSeal",
            "modTickSeal", "pseudoInstrSeal", "interceptWhile", "reflectGuard", "attachGuard", "vanillaRefAudit", "entityGuardBypass",
            "hiddenAudit", "restorerSeal", "protectSelf", "autoScope", "blockCommandCancel", "screenFlashGuard",
            "guardNative", "guardJna", "guardUnsafe", "guardAsm", "guardJavassist", "guardClassLoader",
            "guardModLauncher", "guardMixin", "resolveGate", "blockThirdPartyUnsafe", "transformerHeartbeat",
            "integrityAudit", "fileGuard", "poolGuard", "instrGuard", "selfBaseline", "defineGuard", "counterIntel",
            "originTriple", "bootstrapDistrust", "dynamicAudit", "mixinShape", "lifeSourceTargets", "antiProbe",
            "nativeGuard", "overwriteSeal", "injectRetrofit", "lifeSourceMethodCut", "busAudit",
            // 【审查 P1-6】默认 true 且会削弱防线的安全键，原来都不在名单里（GuardDog/回滚看不到它们）
            "interfereRules", "manualEditTrust", "bridgeGuards", "bridgePrecheck", "proposeOnly",
            "fieldWriteGuard", "fieldReadGuard",
            "autoSealNeedsApproval", "preSealVerify", "behaviorSeal", "fingerprintSeal", "crashAutoExclude",
            "antiPurge", "lateSweep", "heldExempt", "tableSilence", "renderSilence", "patcherSilence",
            "noRetreatCritical", "allReturnStructural", "vanillaHostSeal", "mixinSealNeedsAttribution",
            "learnOpponentJars", "opponentJarAllReturn",
            // 【20261224】改血读锁 / 反射缓存盾（默认 true；关闭=削弱读层与反射缓存防线）
            "healthGetterShield", "reflectCacheShield",
            // 【20261224】回响对等拦截（默认 true；关闭=削弱崩溃兜底/事件总线/模型兜底/防移除字段/循环告警）
            "echoClinitCatch", "echoFmlSink", "echoModelFallback", "echoFieldProtect", "echoLoopGuard",
            // 【修1024】控制面/档位/安全键下限：这些是"关掉保护"类键，必须受防降级保护
            "agentCmdSigRequired", "securityFloor", "tierAlignWithMod"
    };
    /** 【第32轮修161】关键名单/规则（内容任何变化；无令牌 → 整项回滚旧值）。 */
    public static final String[] GUARD_LIST_KEYS = {
            "sealMethods", "sealClasses", "sealTargets", "sealForeignNames", "structuralTargets", "callFixes", "reflectNames",
            // 【CR88h】原来是 "extraPrefixes" —— 那只是 setListByKey 的别名，**不是字段**，
            // getField 抛异常被 catch 吞掉 ⇒ prefixes（对手前缀名单）实际从未受回滚保护。
            "prefixes", "mixinGuardAllow",
            // 【审查 P1-6】安全相关名单也纳入防改（原来漏了）
            "stripOverrides", "ownerWhitelistExtra", "neverTouch", "mixinGuardDrillMods",
            "modTickSealAllow", "fingerprintTokens", "nativeAuditAllow", "heldNsExtra", "readyFlagFile"
    };
    /**
     * 【修1069】档位类 int 键（新值 < 旧值 ⇒ 无令牌回滚旧值）：旧版 GUARD 名单全是 bool/list，
     * interceptionTier 直改文件降档不触发任何回滚——修1050 的降档守卫只在契约入口，
     * 文件直写路径绕得过。合法降档仍走 setInterceptionTier/K 菜单（带令牌或同进程放行）。
     */
    public static final String[] GUARD_INT_KEYS = {
            "interceptionTier"
    };
    /** 令牌盐（轻混淆；非密码学强度，只抬高“随手改配置文件”的门槛）。 */
    /** 【第32轮修240 e6】最近一次配置装载活动（GuardDog：2 秒内不算漂移 —— GUI/热重载合法通道）。 */
    
    /** 【修301】合法写通道（GUI / 热重载）打戳：GuardDog 15 秒窗内不把这次改动当「越权漂移」。
     *  改为 public 以便 mod 侧 {@code AgentBridge} 在反射双写时反射调用（修301 治误报链）。 */
    

    /** 【车45BG ·修551】同进程直通：mod 侧写完配置后直接放行**下一次**重载（不依赖令牌时效/盐一致性）。
     *  【车45BK ·修555 安全加固】只接受**本 mod 域**的调用者 + **不再**刷新 lastLoadActivity ——
     *  否则第三方 mod 只要反射调一次本方法，就能同时拿到「免令牌放行」与「GuardDog 15 秒漂移豁免」，
     *  等于一个调用就能把我方守卫降级/停摆（自查发现的自我停摆洞）。 */

    

    /** 【修555】调用者是否来自本 mod 域（com.terminalbane.core/client/…）；跳过我方 agent/反射/平台帧。 */
    

    

    /** 生成一个“守卫变更令牌”（时间戳 + 弱签名）。 */
    

    /** 校验令牌：新鲜（±窗口）+ 签名正确 + 非重放（严格晚于上次成功）。 */
    

    /** 无合法令牌时：把 newCfg 里“关键守卫降级/关键名单变更”回滚为 oldCfg 的值。返回被拒项数。 */
    

    /** 关键项差异描述（审计用；空串 = 无变化）。 */
    

    

    /** 【CR85g · roadmap 4.1】实现搬到 {@link AgentConfigLoader}（本类只留字段与对外 API）。 */
    public static AgentConfig load(String path) {
        AgentConfig cfg = AgentConfigLoader.load(path);
        // 【修654d · 2026-10-30】共享渲染/模型类逃生开关在 load 收口处补读：
        //   不依赖 AgentConfigLoader 内部的键处理顺序；热重载（每次 new 一个 AgentConfig）同样生效。
        //   默认 false = 护栏生效；true = 明确允许整类封印 共享渲染库 等共享渲染/模型类。
        try {
            if (path != null && path.length() > 0) {
                File f = new File(path);
                if (f.isFile()) {
                    Properties p = new Properties();
                    java.io.Reader r = new java.io.InputStreamReader(
                            new FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8);
                    try {
                        p.load(r);
                    } finally {
                        r.close();
                    }
                    cfg.sharedRenderClassSeal = readBool(p, "sharedRenderClassSeal", cfg.sharedRenderClassSeal);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：配置键读失败 ⇒ 保持字段默认 false（护栏生效，宁可保守） */
        }
        return cfg;
    }

    /** 【修654d】只给 {@link #load(String)} 用的布尔读（支持行内 # 注释与引号）。 */
    private static boolean readBool(Properties p, String key, boolean def) {
        try {
            String v = p.getProperty(key);
            if (v == null) {
                return def;
            }
            v = v.trim();
            int h = v.indexOf('#');
            if (h >= 0) {
                v = v.substring(0, h).trim();
            }
            if (v.length() >= 2 && v.charAt(0) == '"' && v.charAt(v.length() - 1) == '"') {
                v = v.substring(1, v.length() - 1).trim();
            }
            if ("true".equalsIgnoreCase(v)) {
                return true;
            }
            if ("false".equalsIgnoreCase(v)) {
                return false;
            }
        } catch (Throwable ignored) {
            /* 允许：非法值 ⇒ 默认 */
        }
        return def;
    }

    // ── 【CR85g · roadmap 4.1】以下为**薄委托**：实现已搬到 AgentConfigGuard / AgentConfigViews。
    //    保留同名 public 方法 ⇒ 所有调用点零改动（行为零 diff，只是换了个文件住）。

    public static long lastLoadActivityMs() {
        return AgentConfigGuard.lastLoadActivityMs();
    }

    public static void markLoadActivity() {
        AgentConfigGuard.markLoadActivity();
    }

    public static void acceptNextReload() {
        AgentConfigGuard.acceptNextReload();
    }

    public static String makeGuardToken(long ts) {
        return AgentConfigGuard.makeGuardToken(ts);
    }

    public static boolean checkGuardToken(String token, long now) {
        return AgentConfigGuard.checkGuardToken(token, now);
    }

    public static int rejectUnsafeDowngrades(AgentConfig o, AgentConfig n, String token, long now) {
        return AgentConfigGuard.rejectUnsafeDowngrades(o, n, token, now);
    }

    public static String diffCritical(AgentConfig o, AgentConfig n) {
        return AgentConfigGuard.diffCritical(o, n);
    }

    public static AgentConfig foreignGuardView(AgentConfig self) {
        return AgentConfigViews.foreignGuardView(self);
    }

    public AgentConfig threadOnlyView() {
        return AgentConfigViews.threadOnlyView(this);
    }

    public AgentConfig callFixOnlyView() {
        return AgentConfigViews.callFixOnlyView(this);
    }

    public String drillScopeCsv() {
        return AgentConfigViews.drillScopeCsv(this);
    }

    public boolean drillCovers(String dotOrSlash) {
        return AgentConfigViews.drillCovers(this, dotOrSlash);
    }

    boolean auditScope(String slashOrDot, boolean vanillaWatch) {
        return AgentConfigViews.auditScope(this, slashOrDot, vanillaWatch);
    }

    public boolean isExplicitlyNamed(String slashOrDot) {
        return AgentConfigViews.isExplicitlyNamed(this, slashOrDot);
    }

    static boolean isVanillaHost(String dotOrSlash) {
        return AgentConfigViews.isVanillaHost(dotOrSlash);
    }

    public boolean drillCoversBytes(byte[] b) {
        return AgentConfigViews.drillCoversBytes(this, b);
    }

    public String mixinGuardScopeCsv() {
        return AgentConfigViews.mixinGuardScopeCsv(this);
    }

    public boolean mixinGuardHit(String handlerName) {
        return AgentConfigViews.mixinGuardHit(this, handlerName);
    }

    /** 【CR85g】配置自救（拆文件后由 Loader 实现；保留包内同名入口 —— 回归测试按反射找的就是它）。 */
    static void sanitizeConfigFile(String path) {
        AgentConfigLoader.sanitizeConfigFile(path);
    }

    

    static final String DEFAULT_LOG = "/storage/emulated/0/FCL/terminalbane-agent.log";

    /**
     * 第28轮修18：挑出可能作用于这个类的调用点修复规则。
     * <ul>
     *   <li>类过滤不匹配的 → 跳过；</li>
     *   <li>规则有 owner 字面量时，先做一次类字节的廉价字符串预筛（绝大多数类在这里就被排除，开销≈0）。</li>
     * </ul>
     */
    /**
     * 【第31轮修63】按**配置键**运行期热写“列表型”配置。
     * <p>为什么需要它：Mod 界面热更新是「拿键名当字段名反射」的，可**键名不一定等于字段名** ——
     * 例如 properties 里的 {@code extraPrefixes} 在 AgentConfig 里落到 {@code prefixes}，
     * 于是那一项的热更新会静默失败（重启后才生效）。这里显式给出映射，返回 true = 真的写进去了。
     */
    public boolean setListByKey(String key, String csv) {
        List<String> target = null;
        if ("extraPrefixes".equals(key) || "prefixes".equals(key)) {
            target = prefixes;
        } else if ("sealMethods".equals(key)) {
            target = sealMethods;
        } else if ("sealClasses".equals(key)) {
            target = sealClasses;
        } else if ("sealTargets".equals(key)) {
            target = sealTargets;
        } else if ("structuralTargets".equals(key)) {
            target = structuralTargets; // 【第32轮修91】
        } else if ("dumpClasses".equals(key)) {
            target = dumpClasses;
        }
        if (target == null) {
            return false;
        }
        try {
            List<String> items = new ArrayList<String>();
            if (csv != null) {
                for (String s : csv.split(",")) {
                    String t = s.trim();
                    if (t.length() > 0) {
                        items.add(t);
                    }
                }
            }
            target.clear();
            target.addAll(items);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public List<CallFix> selectFixes(String classSlashLower, byte[] buf) {
        return selectFixes(classSlashLower, buf, false);
    }

    /**
     * 【20261224 来源三证·规则补口】forceThirdParty=true 时，包名伪装类也参与 @third 规则。
     */
    public List<CallFix> selectFixes(String classSlashLower, byte[] buf, boolean forceThirdParty) {
        List<CallFix> out = new ArrayList<CallFix>();
        int count = callFixes.size();
        if (count < 8 && fixIndex != null) fixIndex = null;
        if (count == 0) return out;
        String name = CallFix.normalize(classSlashLower);
        // 我方包的来源标记可能在扫描中改变，不缓存这一类的框架判据。
        Boolean framework = null;
        boolean cacheFramework = !forceThirdParty && !name.startsWith("com/terminalbane/");
        FixIndex index = fixIndex;
        if (count >= 8 && (index == null || !index.current(callFixes))) {
            index = new FixIndex(callFixes.toArray(new CallFix[0]));
            fixIndex = index;
        }
        boolean[] hits = null;
        for (int i = 0; i < callFixes.size(); i++) {
            CallFix fx = callFixes.get(i);
            if (cacheFramework && fx.thirdPartyOnly && framework == null) {
                framework = Boolean.valueOf(CallFix.isFrameworkClass(name));
            }
            if (!fx.matchesNormalized(name, forceThirdParty, framework)) {
                continue;
            }
            // 保留原来的实时顺序、重复规则和对象身份。并发增删或同长度替换时，
            // 不在该位置的规则走原判据，绝不套用旧规则的命中结果。
            if (index != null && i < index.rules.length && index.rules[i] == fx) {
                if (index.tokens[i] != null) {
                    if (buf == null) continue;
                    if (hits == null) hits = index.scan(buf);
                    if (!hits[i]) continue;
                }
            } else {
                String pf = fx.prefilterPattern();
                if (pf != null && !containsAscii(buf, pf)) continue;
            }
            out.add(fx);
        }
        return out;
    }

    private volatile FixIndex fixIndex;

    /** 只索引规则的不可变字面量。按末两字节分桶，一遍读类文件；碰撞须逐字节复核。 */
    private static final class FixIndex {
        final CallFix[] rules;
        final byte[][] tokens;
        final int[] heads = new int[1024]; // 0 为空，链内存下标 + 1
        final int[] next;

        FixIndex(CallFix[] rules) {
            this.rules = rules;
            tokens = new byte[rules.length][];
            next = new int[rules.length];
            for (int i = 0; i < rules.length; i++) {
                if (rules[i] == null) continue;
                String pf = rules[i].prefilterPattern();
                if (pf == null) continue;
                byte[] token = pf.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                for (int j = 0; j < token.length; j++) token[j] = (byte) lower(token[j]);
                tokens[i] = token;
                int end = token.length - 1;
                if (end < 1) continue;
                int key = bucket(token[end - 1] & 255, token[end] & 255);
                next[i] = heads[key];
                heads[key] = i + 1;
            }
        }

        boolean current(List<CallFix> live) {
            int i = 0;
            for (CallFix fx : live) { // CopyOnWriteArrayList 的单次快照，不复制数组
                if (i >= rules.length || rules[i++] != fx) return false;
            }
            return i == rules.length;
        }

        private static int bucket(int a, int b) {
            return (a * 31 + b) & 1023;
        }

        boolean[] scan(byte[] buf) {
            boolean[] hits = new boolean[rules.length];
            for (int i = 0; i < tokens.length; i++) {
                byte[] t = tokens[i];
                if (t != null && t.length < 2) hits[i] = containsAscii(buf, rules[i].prefilterPattern());
            }
            if (buf.length < 2) return hits;
            int prev = lower(buf[0]);
            for (int end = 1; end < buf.length; end++) {
                int last = lower(buf[end]);
                for (int p = heads[bucket(prev, last)]; p != 0; p = next[p - 1]) {
                    int i = p - 1;
                    if (hits[i]) continue;
                    byte[] t = tokens[i];
                    int j = t.length - 1;
                    if (end < j || (t[j] & 255) != last || (t[j - 1] & 255) != prev) continue;
                    int start = end - j;
                    j -= 2;
                    while (j >= 0 && lower(buf[start + j]) == (t[j] & 255)) j--;
                    if (j < 0) hits[i] = true;
                }
                prev = last;
            }
            return hits;
        }
    }

    /** 第28轮修18：给“**非对手类**（只命中调用点规则，例如原版 ItemStack）”用的轻量视图 ——
     * 只保留 callFixes，**关掉全部对手守卫（exit/线程/技术审计）与全部方法封印**，
     * 免得“顺手”把原版类里同名的方法也封了。 */
    /** 【修273】外来方法封杀视图（静态工厂）：只带 sealForeignNames 的最小视图 ——
     *  我方类铁壁 fetch 失败时兜底封杀注入方法（m_172993_/callGetFov 家族）。 */
    

    /** 【接手轮 · 复核 P2-5】常量视图的单例（见 foreignGuardView）。 */

    /** 【修626-E · 2026-10-11】**线程面视图**：只开线程面（threadBlock/threadMark），其余重型守卫一律关。
     *
     * <p>用途（用户要求：「监控到线程就掐，守护线程是谁的都不放过」）：来自 {@code /mods/} 的第三方类，
     * **即使不在 `drillTargets` 点名名单里**，也要让它的 {@code Thread.start()} 被改写成 {@code Hooks.start}
     * （由 {@code threadBlock} 决定起不起 + 记日志）。
     *
     * <p>为什么用独立视图而不是直接把 {@code hit} 放宽：{@code hit} 会一次性打开 exitGuard / 技术守卫 /
     * Mixin 拦截等**全套**重型守卫 —— 那正是 修562/566/568 的老坑（内容 mod 被一起掐 ⇒ 物品空白、
     * 功能静默失效）。这里只放线程面，其余仍严格按点名范围。
     */
    /**
     * 【接手轮 · 复核 P2-5】**视图缓存**（按"配置实例身份"失效）。
     *
     * <p>为什么：本方法在 {@code BaneTransformer} 的主路径上**每个类**都会被调一次，每次 `new AgentConfig()`
     * + 约 30 个字段拷贝 + 两次 `addAll` + 前缀名单遍历 —— 启动期几万个类 ⇒ 纯垃圾。
     * 而 {@code AgentConfig.load()} 每次热重载都返回**新实例** ⇒ 用"缓存所依据的实例 == 当前实例"即可
     * 自动失效，不需要额外的世代号。
     *
     * <p>⚠️ 约定：返回的视图是**只读**的，调用方不得修改（否则会污染缓存）。
     */
    // 【审查 P1-7】两个视图各用**独立的源槽**：原来共用一个 VIEW_SRC ⇒ 热重载后
    //   "先用 threadOnlyView 再用 callFixOnlyView"会拿到**旧代**视图（新旧策略混用）。

    

    

    /** 是否要 dump 这个类（子串匹配，大小写不敏感）。 */
    public boolean shouldDump(String classSlashUpper) {
        if (dumpClasses.isEmpty()) {
            return false;
        }
        for (int i = 0; i < dumpClasses.size(); i++) {
            String d = dumpClasses.get(i).replace('.', '/').toUpperCase(java.util.Locale.ROOT);
            if (classSlashUpper.contains(d)) {
                return true;
            }
        }
        return false;
    }

    /** 极简 ASCII 子串查找（预筛用；只比较 ASCII 字母时忽略大小写 —— 常量池里的大小写不总与我们写的一致）。 */
    public static boolean containsAscii(byte[] buf, String needle) {
        try {
            if (buf == null || needle == null || needle.length() == 0) {
                return false;
            }
            byte[] n = needle.getBytes("UTF-8");
            int limit = buf.length - n.length;
            int first = lower(n[0]);
            for (int i = 0; i <= limit; i++) {
                if (lower(buf[i]) != first) {
                    continue;
                }
                int j = 1;
                while (j < n.length && lower(buf[i + j]) == lower(n[j])) {
                    j++;
                }
                if (j == n.length) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** ASCII 小写化（非 ASCII 原样返回）。 */
    private static int lower(byte b) {
        int c = b & 0xFF;
        if (c >= 'A' && c <= 'Z') {
            return c + 32;
        }
        return c;
    }

    static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /** 第31轮修60：读 int（缺省/非法时用 def）。【车45BW ·修561】同样先剥行尾注释。 */

    /** 第31轮修60：读 long（缺省/非法时用 def）。【车45BW ·修561】同样先剥行尾注释。 */

    /**
     * 【车45BW ·修561】剥掉行尾内联注释：{@code key=false  # 说明} ⇒ {@code "false"}。
     * <p>为什么必须做：`.properties` 规范里**行中 `#` 不是注释**（只有行首才是），所以修556 的严格解析
     * 会把 {@code "false # 【车45BR…】"} 判为非法并**回退默认 true** ⇒ 45BE/45BH/45BR 三轮“关掉”的
     * 开关在实机里全部失效（实机铁证：台账 {@code tableSilence=true renderSilence=true patcherSilence=true}
     * 与文件里的 false 自相矛盾）。剥注释后严格性保留（仍只认 true/false）。
     */

    /**
     * 【车45BW ·修561】配置文件自救：把「值后面跟 #注释」的行规范成
     * <pre>
     * # 说明
     * key=value
     * </pre>
     * 并拆开历史上被写入器**粘成一行**的两个键（注释里又冒出 {@code 另一个键=} 的情形）。
     * <p>只在「值确实是 true/false/数字/空」时才动那一行（{@code callFixes} 这类值里含 `#` 的行**一律不碰**，
     * 否则会把 239 条调用点规则切坏）。只有内容真变化才落盘（.tmp + ATOMIC_MOVE，铁律㉣）。
     */

    /** 【修626-BJ · 5】把"本 agent 认识的所有键"写成清单，供 mod 侧校验（防止把键名写错 ⇒ 静默无效）。 */

}
