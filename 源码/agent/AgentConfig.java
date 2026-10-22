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

    /** 【修273】外来方法名封杀（只限 com/terminalbane/* 类）：m_172993_/callGetFov 等注入方法 → 恒返回默认值。 */
    public boolean sealForeignNames = false;
    /** 【第32轮修291 · 取长补短⑪】偏移量探测（开：启动时记录 klassOffset/数组基址/字段偏移等，只探测不执行 shellcode）。 */
    public boolean offsetProbe = true;
    /** 【第32轮修291 · 取长补短⑤】自用动态加载 agent（attach 自身 jar；默认关，避免在不支持 attach 的运行时产生噪音）。 */
    public boolean selfAttach = true;
    /** 【修299】默认改为 **true**：与 `TBAgent.agentmain` 的**幂等守卫**配套——重复挂载会被检测并直接返回，
     *  因此「自己再挂一次」的通道可以安全常开（用途：运行期自愈/热更新；JVM 无 attach 提供者时只留一条日志）。 */
    /** 【修300 · All-return 接线（B 路线）】对手「守卫 / 表对象」自动哑火开关。
     *  【2026-10-21 · 设计哲学 2】默认 **false**：按形状扫全类属于“全面”而非“精准”，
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
    /** 【修308】白名单追加（逗号分隔，斜杠或点号形式）——万一某个良性库被误判可自行加白。 */
    public String ownerWhitelistExtra = "";

    /**
     * 【第32轮修91】**结构全返回**（默认关；学 ArcaneVortex 的 AllReturnPatch，收窄成白名单触发）：
     * 命中 {@link #structuralTargets} 的类里，**void / boolean** 方法 → 恒返回默认值
     * （跳过 init/register/creative/spawn/loot/config 等关键词方法）。
     */
    public boolean allReturnStructural = false;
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
     *  {@link ClassOrigin#looksDisguised} 命中时，把框架前缀后的第一个包段（如 FantasyBoundary）记下来。 */
    public boolean learnOpponentJars = true;

    /** 【接手轮 · 2026-10-17 · 实机事故后的加固】封印 mixin handler 前是否**必须验明归属**（默认 true）。
     *  关掉＝回到"只看名字形态"的旧行为（会把内容 mod 的必要 handler 一起封，实测把玩家挡在登录外）。 */
    public boolean mixinSealNeedsAttribution = true;



    /** 【接手轮 · 2026-10-17】学到对手特征段后，是否自动套用"结构全返回"（并自动打开 allReturnStructural）。
     *  【2026-10-21 · 设计哲学 2】默认 **false**：只学不用（只留台账），避免“对手整包全返回”；
     *  要启用请显式 `opponentJarAllReturn=true`，并确认 `structuralTargets` 是点名目标。 */
    public boolean opponentJarAllReturn = false;

    /** 【审查 P0-3】`allReturnStructural` 是否是**用户显式写死**的（显式 false 时 mergeInto 不得覆盖）。 */
    public boolean allReturnStructuralExplicit = false;

    /** 【兼容 · 2026-10-18】**封印 omnimobs 的 4 个 `LivingEntity` handler**（默认 true）。
     *  <p>事故链：它的同步数据 accessor 由 `@Inject(<clinit>, TAIL)` 分配；该注入偶发没跑到 ⇒ 字段 null；
     *  它又在 `defineSynchedData` 里 `define(null, 0f)` ⇒ 玩家登录必崩（`Couldn't place player`）。
     *  <p>为什么封印而不是"替它补 accessor"：实测补出来的 id 与游戏 id 空间冲突
     *  （`IllegalArgumentException: Duplicate id value for 15`）⇒ 只能让它的代码**不再碰**这个 accessor。
     *  代价：omnimobs 的"血量增量同步"失效；其余功能不受影响。修好上游后可关掉本开关。 */
    public boolean omnimobsHandlerSeal = true;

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
     *  <p>事故（两次启动崩）：`InjectReverse` 学到 `yukari$*` 后会把它加进 `sealMethods`，
     *  而 `sealHost626p` 只要求"存在以 * 结尾的规则 + 类在 VANILLA_WATCH 里" ⇒ 于是去改写
     *  `net.minecraft.world.entity.LivingEntity` 的字节 ⇒ 与 Mixin/Forge 的类定义撞车 ⇒
     *  `LinkageError: attempted duplicate abstract class definition`，启动即崩。
     *  <p>现在：**必须显式把这个键打开**才会对原版宿主落封印（默认安全）。 */
    public boolean vanillaHostSeal = false;

    /**
     * 【车45CO ·修568】点名范围的**唯一真源**：显式名单优先，否则从 {@code drillTargets} 推导。
     * @return {@code ""} = 没有点名目标 ⇒ 相关机制**不动手**（安全侧）。
     */
    public String drillScopeCsv() {
        String s = mixinGuardDrillMods == null ? "" : mixinGuardDrillMods.trim();
        if (s.length() > 0) {
            return s;
        }
        try {
            return DrillTargets.modidCsv();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 【车45CO ·修568】类名（点号/斜杠皆可）是否落在点名范围内。 */
    public boolean drillCovers(String dotOrSlash) {
        if (!onlyDrillScope) {
            // 【修626-CS45 · 2026-10-13 事故修正】★安全轨★：放宽 scope **只对第三方生效**，
            //   原版宿主（net.minecraft.*）仍必须显式点名。
            //   事故（本次）：把 onlyDrillScope 关成 false 后，前缀封印对所有类生效 ⇒ agent 去改写
            //   net.minecraft.world.entity.LivingEntity 的字节 ⇒ 与 Mixin/Forge 的类定义撞车 ⇒
            //   `LinkageError: loader 'TRANSFORMER' attempted duplicate abstract class definition`，启动即崩。
            if (isVanillaHost(dotOrSlash)) {
                return false;
            }
            return true; // 旧行为（对第三方）
        }
        if (dotOrSlash == null || dotOrSlash.length() == 0) {
            return false;
        }
        try {
            return DrillTargets.isDrill(dotOrSlash);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修626-CS46】这个类是否被**显式点名**（sealClasses / sealTargets）。
     *  <p>用途：原版宿主类默认禁止封印，只有"显式点名"（或开 {@link #vanillaHostSeal}）才放行。 */
    public boolean isExplicitlyNamed(String slashOrDot) {
        // 【审查 P1-5】唯一判据（点/斜互认、`*` 前缀、`#方法`、大小写、短词忽略、无反向 contains）
        return NameMatch.isNamedClass(this, slashOrDot);
    }

    /** 【修626-CS45】是否原版宿主类（放宽 scope 时仍不许碰）。 */
    static boolean isVanillaHost(String dotOrSlash) {
        if (dotOrSlash == null) {
            return false;
        }
        String n = dotOrSlash.replace('/', '.').toLowerCase(java.util.Locale.ROOT);
        return n.startsWith("net.minecraft.") || n.startsWith("com.mojang.") || n.startsWith("net.minecraftforge.");
    }

    /** 【修626-CS45】字节是否看起来是原版类（无第三方包名痕迹）。 */
    private static boolean bytesLookVanilla(byte[] b) {
        try {
            if (b == null || b.length == 0) {
                return true;
            }
            String s = new String(b, 0, Math.min(b.length, 4_000_000), java.nio.charset.StandardCharsets.ISO_8859_1);
            return !(s.contains("flashfur") || s.contains("net/wzz") || s.contains("plz/lizi")
                    || s.contains("yukari") || s.contains("mcreator") || s.contains("com/wzz"));
        } catch (Throwable ignored) {
            return true;   // 允许：判不出来时按"原版"处理（最保守）
        }
    }

    /**
     * 【车45CO ·修568】类字节里是否出现点名目标的痕迹（用于**原版类**：目标把注入塞进原版类时，
     * 字节里会带它的包名 / handler 的 modid 段）。
     * <p>内容 mod / 友军的注入不含点名 token ⇒ 原版类不会被这些攻击面机制碰。
     */
    public boolean drillCoversBytes(byte[] b) {
        if (!onlyDrillScope && !bytesLookVanilla(b)) {
            // 【修626-CS45】同上安全轨：字节判据**不因为放宽 scope 而对原版宿主放行**
            return true;
        }
        if (b == null) {
            return false;
        }
        String csv = drillScopeCsv();
        if (csv.length() == 0) {
            return false;
        }
        for (String t : csv.split(",")) {
            String tok = t.trim();
            if (tok.length() < 4) {
                continue;
            }
            byte[] p = tok.getBytes(java.nio.charset.Charset.forName("UTF-8"));
            int lim = b.length - p.length;
            outer:
            for (int i = 0; i <= lim; i++) {
                for (int j = 0; j < p.length; j++) {
                    byte c = b[i + j];
                    // 大小写不敏感（ASCII）
                    if (c >= 'A' && c <= 'Z') {
                        c = (byte) (c + 32);
                    }
                    if (c != p[j]) {
                        continue outer;
                    }
                }
                return true;
            }
        }
        return false;
    }

    /**
     * 【车45CL ·修566】`mixinGuard` 点名范围内的 **modid 段**（逗号分隔；空 = 自动从 `drillTargets` 推导）。
     * <p>例：`drillTargets=com.wzz.forever_love_sword` ⇒ 自动得到 `forever_love_sword`，
     * 于是只有 `handler$zzc000$forever_love_sword$…` 这类调用会被哑火。
     */
    public String mixinGuardDrillMods = "";

    /**
     * 【车45CL ·修566】`mixinGuard` 的「点名范围」求解（唯一入口，所有动手点都走它）。
     * @return {@code null} = 不限范围（旧行为，对全部第三方动手）；
     *         {@code ""} = 名单为空 ⇒ **本机制不动手**（安全侧，绝不误伤内容 mod / 友军）；
     *         否则 = 逗号分隔的 modid 段（命中才动手）。
     */
    public String mixinGuardScopeCsv() {
        if (!mixinGuardOnlyDrill) {
            return null; // 显式关掉点名范围 ⇒ 旧行为
        }
        String s = mixinGuardDrillMods == null ? "" : mixinGuardDrillMods.trim();
        if (s.length() > 0) {
            return s;
        }
        try {
            return DrillTargets.modidCsv();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 【车45CL ·修566】这个 handler 是否落在 `mixinGuard` 的点名范围内（封装判据，供 BytecodeEditor /
     * TBAgent 的同类路径复用）。
     */
    public boolean mixinGuardHit(String handlerName) {
        String s = mixinGuardScopeCsv();
        if (s == null) {
            return true; // 旧行为
        }
        if (s.length() == 0) {
            return false; // 名单为空 ⇒ 不动手
        }
        return CallFix.handlerMatchesCsv(handlerName, s);
    }

    /**
     * 【第31轮修55】**封印第三方 mixin 处理器方法体**（默认开）。
     * <p>修51 的“调用点哑火”是**原地等长替换（只能塞 3 字节）**，处理器实参槽位多时
     * （例如 `handler$…$yukari$preventSetPosRaw(DDDCallbackInfo)V` = 5 槽）会**失败** ⇒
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
    /** 【第32轮修105】封锁第三方 Unsafe（学「超现实幻想」的 AntiUNSAFE；默认关）：把「第三方类」里拿到 Unsafe 的两个门（getUnsafe() 调用 / theUnsafe 字段读取）哑火。 */
    public boolean blockThirdPartyUnsafe = false;

    /**
     * 【第31轮修60】**全量原版补课**（默认开，界面可调）。
     * <p>根因：javaagent（Instrumentation）**不保证在类加载时看到所有原版类** —— 实测
     * {@code net.minecraft.server.MinecraftServer} 就漏了（她的 mixin 注入进 {@code tickServer} 的
     * handler 一直在跑，我们却 0 条记录）。
     * <p>做法：启动延迟 {@link #retrofitDelayMs} 后，枚举 {@code Instrumentation.getAllLoadedClasses()}，
     * 把所有已加载的 {@code net.minecraft.*} 类**分批 retransform** ——
     * retransform **一定会**走我们的 transformer ⇒ 我们就能看到"注入之后"的字节码，
     * 从而封印对方的 handler / 每 tick 工作方法。之后每 {@link #retrofitIntervalMs} 复查一次（捡新加载的类）。
     */
    public boolean retrofitVanilla = true;
    /** 首次补课前的等待（毫秒；等 mods 与世界把类加载起来）。 */
    public long retrofitDelayMs = 20000L;   // 【修626-CC】与默认模板/用户实际值一致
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
    public long retrofitIntervalMs = 60000L;
    /** 每批 retransform 多少个类（防卡顿）。 */
    public int retrofitBatch = 40;
    /** 批与批之间的停顿（毫秒）。 */
    public long retrofitPauseMs = 60L;
    /** 【第31轮修65】主动反注入：就绪后再等多一会儿（毫秒）才动手。 */
    public long watchSettleMs = 15000L;
    /** 【第31轮修65】主动反注入：之后每轮一批处理几个类（批间停 3 秒）。 */
    public int watchBatch = 4;
    /** 【第31轮修67】主动反注入轮询间隔（毫秒，默认 120 秒；以前 30 秒太频繁）。 */
    public long watchIntervalMs = 120000L;
    /** 【第31轮修67】每多少轮做一次“无条件”兜底校准。 */
    public int watchForceEvery = 10;
    /** 【第31轮修67】“已加载类索引”缓存时长（毫秒）。 */
    public long indexTtlMs = 5000L;
    /** 【第31轮修67】补课是否全量扫所有 net.minecraft.*（默认 false，省 CPU）。 */
    public boolean retrofitFullScan = false;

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
    /** 【第32轮修148】死循环拦截（学「永爱之刃2.6」的 InfiniteLoopInterceptor；等长“直行化”，只对 mods 目录的第三方类）。 */
    public boolean interceptWhile = true;
    /** 【第32轮修148】反射链拦截（学「永爱之刃2.6」的 ClassProtected 规则库；等长哑火“危险类 forName”反射入口）。 */
    public boolean reflectGuard = true;
    /** 【第32轮修149】attach/loadAgent 链拦截（学「永爱之刃2.6」的 JavaAgent Attach 防护；第三方直接调用 → 哑火）。 */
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
     * 【第32轮修159】**永爱“类还原器”封印**（默认开）。
     * <p>永爱在加载完成（fixByte）/命令里会用 {@code com.wzz.api.ClassBytecodeRestorer} +
     * {@code WzzNative}（Instrumentation.redefineClass）把被它认定为“被修改”的类还原回去。
     * 开着：把它的还原入口方法体封成“恒返回默认值” → 它的类还原链 = 空转。</p>
     */
    public boolean restorerSeal = true;
    /** 【第32轮修161】守卫变更令牌（mod UI 写配置时带上；无令牌的“降级/名单变更”会被拒绝）。 */
    public String guardToken = "";
    /**
     * 【车45BG ·修551】**手改信任**（默认 true）。
     * <p>背景：原先「无令牌的守卫降级」会被 {@link #rejectUnsafeDowngrades} 静默回滚 ——
     * 导致“关机时手改配置文件”（用户最常用的方式）在**运行期热重载**时被改回 true，
     * 出现「文件写 false、运行时却是 true」的假象。
     * <p>现在：无令牌时**只告警不回滚**（日志 `[配置审计] 检测到无令牌的关键项变更`），
     * 想让 agent 恢复“硬拒手改降级”的老行为，把本键设 false 即可。
     */
    public boolean manualEditTrust = true;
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
     *  实机后果：玩家身上带着幻想境界物品 ⇒ 写进封印名单的 mixin 包/工具类**全被封不住**。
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

    /** 【修626-BE】一局最多写多少行 agent 日志（默认 3000；超出只计数，防刷屏）。 */
    public int logMaxLines = 3000;

    /** 【修626-BI · 3】**安全模式**：打开后**所有字节干预关闭**，只保留台账/自证 ——
     *  "无论如何先能进游戏"的兜底开关（agent 与 mod 两侧同名同义）。 */
    public boolean safeMode = false;

    /** 【修626-BJ · 4】**默认提议制**（默认 true）：自动判据（指纹/行为/重建链）不再直接封印，
     *  只写一条**提议**，由界面批准后才封 ⇒ 误伤从"开不了游戏"变成"多问一句"。 */
    public boolean proposeOnly = true;

    /** 【修626-CI】是否允许"对点名对手解禁引用封印"（默认 **false**）。
     *  实机证据：封返回引用的方法 ⇒ 对方代码拿 null ⇒ NPE 崩游戏（三次事故）。收益推测、代价确定 ⇒ 默认不做。 */
    public boolean refSealOpponents = false;

    /** 【修626-CS · 2026-10-12】自动封印是否必须**先经批准**（默认 **true**）。
     *  <p>缺口（实测）：`proposeOnly=true` 只覆盖"自动判据"（行为/指纹追封），而
     *  **反向点名（{@code InjectReverse}）当场就把前缀加进 sealMethods** ⇒
     *  "audit-first / 你点头才动手"这个承诺在自动链路上不成立。
     *  <p>语义：`true` ⇒ 反向点名学到的规则先进提议（`terminalbane-proposals.txt`），
     *  批准（`terminalbane-approved.txt` 写规则原文，如 `yukari$*`）后才生效；
     *  `false` ⇒ 恢复旧行为（学到即封）。用户**显式**写在配置里的
     *  `sealMethods` / `sealClasses` / `sealTargets` / `drillTargets` 不受本键影响。 */
    public boolean autoSealNeedsApproval = true;

    /** 【修626-CS43 · 2026-10-13】**配置防改守卫开关**（默认 true）。
     *  <p>为 false 时：{@link AntiPurge}（修457 抗Artemis）**不启动**——
     *  即允许在游戏运行中直接编辑 terminalbane-agent.properties 并让它生效。
     *  <p>为什么需要：它会把我方自己的改动**静默写回**（实测：界面上改的键被回写，
     *  导致 A/B 结论无效）。做实验时请关。 */
    public boolean antiPurge = true;

    /** 【修626-W D1】点名"要剥掉死亡链覆写"的类（逗号分隔子串；默认点名本项目已知的对手实体类）。
     *  <p>剥掉 hurt/actuallyHurt/setHealth/getHealth/die/remove/kill/isAlive/isDeadOrDying 的覆写
     *  ⇒ 调用落到原版实现（对手不能再自己宣布"不死"）。详见 {@link OverrideStripper}。 */
    public final java.util.List<String> stripOverrides = new java.util.ArrayList<String>(
            java.util.Arrays.asList("net/minecraft/FantasyBoundary/entity/yukari/Yukari"));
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
            // ===== 第31轮修8：通用危险调用防线（@third = 只作用于「第三方类」，不针对任何具体 mod） =====
            // （第31轮修9：原来那两条针对特定对手的规则已删除 —— 本 agent 不再认识任何 mod 名字）
            // 判定：规则对**任意第三方类**生效；原版 / Forge / Mixin / JDK / Netty / LWJGL / Gson / 我们自己
            // 一律不碰（所以既「通用」又不会误伤框架）。NEUTER = 堆栈等价的原地哑火。
            "@third#java/lang/System|exit|(I)V=NEUTER",
            "@third#java/lang/Runtime|halt|(I)V=NEUTER",
            "@third#java/lang/Runtime|exit|(I)V=NEUTER",
            // 【修262】Runtime.exec 全 6 重载统一改指 HookBridge 包装（原来是 4 条 NEUTER + 缺 2 个 envp 重载）
            // ——改指后拿得到 PROC_BLOCKED 战果计数 + 调用者留证（wzz.exe --add-agent 原生注入链的主战场）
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
            // ===== 【第32轮修149】学「永爱之刃2.6」：JavaAgent attach / loadAgent 攻击链（第三方类里的直接调用 → 哑火）=====
            "@third#com/sun/tools/attach/VirtualMachine|attach|(Ljava/lang/String;)Lcom/sun/tools/attach/VirtualMachine;=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|attach|(Lcom/sun/tools/attach/VirtualMachineDescriptor;)Lcom/sun/tools/attach/VirtualMachine;=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|loadAgent|(Ljava/lang/String;)V=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|loadAgentLibrary|(Ljava/lang/String;)V=NEUTER",
            "@third#com/sun/tools/attach/VirtualMachine|loadAgentPath|(Ljava/lang/String;)V=NEUTER",
            // ===== 【第32轮修174】假日志面：第三方替换 System.out/err/in → 哑火（不能劫持标准流）=====
            "@third#java/lang/System|setOut|(Ljava/io/PrintStream;)V=NEUTER",
            "@third#java/lang/System|setErr|(Ljava/io/PrintStream;)V=NEUTER",
            "@third#java/lang/System|setIn|(Ljava/io/InputStream;)V=NEUTER",
    };

    /** 对手前缀（第31轮修9：**默认清空** —— 去针对化；需要时由用户自行追加）。 */
    /** 【第32轮修105】Unsafe 封锁规则包（第三方类里：拿到 Unsafe 的两个"门"都堵 —— getUnsafe() 调用 + theUnsafe 字段读取）。 */
    public static final String[] DEFAULT_UNSAFE_BLOCKS = {
            "@third#sun/misc/Unsafe|getUnsafe|()Lsun/misc/Unsafe;=NEUTER",
            "@third#jdk/internal/misc/Unsafe|getUnsafe|()Ljdk/internal/misc/Unsafe;=NEUTER",
            "@third#field:sun/misc/Unsafe|theUnsafe|Lsun/misc/Unsafe;=NEUTER",
            "@third#field:jdk/internal/misc/Unsafe|theUnsafe|Ljdk/internal/misc/Unsafe;=NEUTER"
    };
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

    /** 【第32轮修191】对手“伪造死亡+清包”封锁（结构性）：
     * {@code SSUtil.killPlayer} 会用 Unsafe 掉包玩家类（DeathPlayer）+ 强开死亡界面；
     * 点“重生”= 背包被清（掉落被抹掉）。调用点一律哑火。 */
    public static final String[] DEFAULT_FAKEDEATH_BLOCKS = {
            "@third#plz/lizi/supersteve/api/SSUtil|killPlayer|(Lnet/minecraft/world/entity/player/Player;)V=NEUTER",
            // 【第32轮修192】绕过事件层的“直写伤害”：forceHurt 直接改血（死亡界面第二通道）
            "@third#plz/lizi/supersteve/api/SSUtil|forceHurt|(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;FZ)V=NEUTER",
            "@third#plz/lizi/supersteve/api/SSUtil|forceHurt|(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;F)V=NEUTER",
            // 【第32轮修193】“自保/复活装饰”（safeEntity 把对象换成 Safe 类 + 复活）→ 哑火
            // 【第32轮修293】原 `@third#…|safeEntity|…` 被下面 `*#…` **取代**（不能并存！）：
            //  修191 的追加去重按「owner|方法|描述」比对，两条同 owner/method/desc 的规则里后者会被**静默丢弃**
            //  （实测：并存时规则清单里只剩 @third 那条 ⇒ 哑火空转）；
            //  而 @third 类过滤打不着「被 mixin 注入进原版类」的调用点 ⇒ 只保留 `*`（任意类）版本。
            // 【第32轮修293】关键修正（互搏根治）：safeEntity 的调用点**常常不在第三方类里** ——
            // 对手用 mixin 把该调用注入原版类（修18/修220 同款手法），调用方变成 net/minecraft/**，
            // 而 @third 类过滤只认「第三方类里的调用点」⇒ 规则空转（实测：换表每 tick 照旧、互搏 10085 条/局）。
            // 改为「**任意类**里的该调用点」（类过滤=*）：原版/框架类里出现「调用 SSUtil.safeEntity」本身就是注入铁证，
            // 哑火它不会误伤任何正常逻辑（框架不可能依赖该 mod 的方法）。
            "*#plz/lizi/supersteve/api/SSUtil|safeEntity|(Lnet/minecraft/world/entity/LivingEntity;)V=NEUTER",
            // 【修323】★防踢（pig2 实测：把玩家“杀”后**踢出**，日志形如 `lost connection: You were killed by Pig2`）。
            //   判据是**结构性**的：第三方类里对「玩家列表 / 断连处理」的**void 方法**调用 ⇒ 哑火。
            //   为什么只哑火 `(*)V`（任意参数 + void 返回）：踢人/断开/移除都是 void；查询型（有返回值）**不碰**
            //   ⇒ 良性 mod 的读取逻辑不受影响，只有“能改变玩家连接状态”的调用被掐。
            "@third#net/minecraft/server/players/PlayerList|*|(*)V=NEUTER",
            "@third#net/minecraft/server/network/ServerGamePacketListenerImpl|*|(*)V=NEUTER",
            // 【修326】★渲染闸门（调用点桥）：`EntityRenderer.m_7392_` = **画实体的总入口**
            //   （javap 实证：EntityRenderDispatcher 里 `invokevirtual EntityRenderer.m_7392_:(Entity;FFPoseStack;MultiBufferSource;I)V`）。
            //   换成桥后：在案类型直接不画 ⇒ **不依赖 EntityRenderDispatcher.renderers 分发表**
            //   （对手改表 / 换渲染器实例 / 绕开分发都仍然画不出来）。
            //   ★【修373】类过滤必须是**分发点那一个类**，绝不能写 `*`★：
            //   实测（crash-2026-09-25_22.08.13）：`*` 会把各渲染器里的 `super.m_7392_`（invokespecial）也换成桥 ⇒
            //   桥反射「调原方法」时按**运行时类**解析到最派生的 `render`（如 MobRenderer）⇒ 自己调自己
            //   ⇒ `MobRenderer.render → tbRender → MobRenderer.render …` 无限递归 ⇒ StackOverflow（Rendering entity in world）。
            //   ⇒ 只保留 `EntityRenderDispatcher`（真正的分发点）⇒ 桥内解析到的就是该实例自己的 render，语义正确。
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher#net/minecraft/client/renderer/entity/EntityRenderer|m_7392_|(Lnet/minecraft/world/entity/Entity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V=com/terminalbane/core/HookBridge|tbRender|(Ljava/lang/Object;Ljava/lang/Object;FFLjava/lang/Object;Ljava/lang/Object;I)V",
            // 【第32轮修194/197】“换类”工具链：klassPtr（写对象头类指针，把玩家换成 Death/Safe 类的底层实现）→ 调用点哑火；
            // 但**排除 SSUtil 自己**：它的 forceHurt 等内部是“先 klassPtr 换类、紧接着 checkcast”，
            // 半截哑火会把游戏打崩（实机 crash-2026-09-21_15.29.17 · ClassCastException）。
            "@third,!plz/lizi/supersteve/api/SSUtil#plz/lizi/supersteve/api/PLZBase|klassPtr|(Ljava/lang/Object;Ljava/lang/Class;)V=NEUTER",
            // 【第32轮修196】对手“内嵌 Java-Agent”面（power.Agt）：自取 Instrumentation / 装 Transformer / 重转换类 → 调用点哑火
            "@third#plz/lizi/supersteve/power/Agt|start|()V=NEUTER",
            "@third#plz/lizi/supersteve/power/Agt|watch|(Ljava/lang/instrument/ClassFileTransformer;)I=NEUTER",
            "@third#plz/lizi/supersteve/power/Agt|redefine|(Ljava/lang/Object;Lplz/lizi/supersteve/power/Agt$EZTsf;Z)Z=NEUTER",
            // 【第32轮修196】自挂 agent 的 native 通道（JNA 调 “instrument.Agent_OnAttach” / “jvm.JNI_GetCreatedJavaVMs”）→ 哑火（只作用于它自己）
            "plz/lizi/supersteve#com/sun/jna/Function|getFunction|(Ljava/lang/String;Ljava/lang/String;)Lcom/sun/jna/Function;=NEUTER",
            // 【第32轮修201】混沌凋灵（chaoswither）“闭嘴 + 消音”（只作用于它自己）：
            //  - 它的假玩家 / 道具对玩家刷台词（displayClientMessage）→ 调用点哑火
            "net/wzz/chaoswither#net/minecraft/world/entity/player/Player|m_213846_|(Lnet/minecraft/network/chat/Component;)V=NEUTER",
            "net/wzz/chaoswither#net/minecraft/world/entity/player/Player|m_213846_|(Lnet/minecraft/network/chat/Component;Z)V=NEUTER",
            //  - 它的“6 秒循环”直接对 LocalPlayer 播音效（cwDefence 里 LocalPlayer.playSound）→ 调用点哑火
            "net/wzz/chaoswither#*|m_5496_|(Lnet/minecraft/sounds/SoundEvent;FF)V=NEUTER"
    };
    /** 【第32轮修160/162】永爱 JVMTI“军火库”全量封锁：147 个 native + 10 个 Java 包装中，除两个鼠标输入探测外全封
     * —— 139 条 NEUTER（3 字节等长哑火）+ 15 条改指 HookBridge 包装（大实参没法等长，见 wzzXxx）。restorerSeal 开时入列。 */
    public static final String[] DEFAULT_WZZNATIVE_BLOCKS = {
            "@third#com/wzz/api/WzzNative|compareAndSwapInt|(Ljava/lang/Object;JII)Z=com/terminalbane/core/HookBridge|wzzcompareAndSwapInt|(Ljava/lang/Object;JII)Z",
            "@third#com/wzz/api/WzzNative|compareAndSwapLong|(Ljava/lang/Object;JJJ)Z=com/terminalbane/core/HookBridge|wzzcompareAndSwapLong|(Ljava/lang/Object;JJJ)Z",
            "@third#com/wzz/api/WzzNative|compareAndSwapObject|(Ljava/lang/Object;JLjava/lang/Object;Ljava/lang/Object;)Z=com/terminalbane/core/HookBridge|wzzcompareAndSwapObject|(Ljava/lang/Object;JLjava/lang/Object;Ljava/lang/Object;)Z",
            "@third#com/wzz/api/WzzNative|getAndAddInt|(Ljava/lang/Object;JI)I=com/terminalbane/core/HookBridge|wzzgetAndAddInt|(Ljava/lang/Object;JI)I",
            "@third#com/wzz/api/WzzNative|getAndAddLong|(Ljava/lang/Object;JJ)J=com/terminalbane/core/HookBridge|wzzgetAndAddLong|(Ljava/lang/Object;JJ)J",
            "@third#com/wzz/api/WzzNative|getAndSetInt|(Ljava/lang/Object;JI)I=com/terminalbane/core/HookBridge|wzzgetAndSetInt|(Ljava/lang/Object;JI)I",
            "@third#com/wzz/api/WzzNative|getAndSetLong|(Ljava/lang/Object;JJ)J=com/terminalbane/core/HookBridge|wzzgetAndSetLong|(Ljava/lang/Object;JJ)J",
            "@third#com/wzz/api/WzzNative|getAndSetObject|(Ljava/lang/Object;JLjava/lang/Object;)Ljava/lang/Object;=com/terminalbane/core/HookBridge|wzzgetAndSetObject|(Ljava/lang/Object;JLjava/lang/Object;)Ljava/lang/Object;",
            "@third#com/wzz/api/WzzNative|createHiddenInstanceWithArgs|(Ljava/lang/Class;[BILjava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;=com/terminalbane/core/HookBridge|wzzcreateHiddenInstanceWithArgs|(Ljava/lang/Class;[BILjava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;",
            "@third#com/wzz/api/WzzNative|invokeMethod|(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;=com/terminalbane/core/HookBridge|wzzinvokeMethod|(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;",
            "@third#com/wzz/api/WzzNative|invokeNonVirtual|(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;=com/terminalbane/core/HookBridge|wzzinvokeNonVirtual|(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;",
            "@third#com/wzz/api/WzzNative|replaceNativeMethod|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;J)J=com/terminalbane/core/HookBridge|wzzreplaceNativeMethod|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;J)J",
            "@third#com/wzz/api/WzzNative|registerNativeMethod|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;J)Z=com/terminalbane/core/HookBridge|wzzregisterNativeMethod|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;J)Z",
            "@third#com/wzz/api/WzzNative|patchCompiledCode|(J[BII)Z=com/terminalbane/core/HookBridge|wzzpatchCompiledCode|(J[BII)Z",
            "@third#com/wzz/api/WzzNative|setMethodEntry|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;J)J=com/terminalbane/core/HookBridge|wzzsetMethodEntry|(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;J)J",
            "@third#com/wzz/api/WzzNative|addModuleExports|*=NEUTER",
            "@third#com/wzz/api/WzzNative|addNativeModifier|*=NEUTER",
            "@third#com/wzz/api/WzzNative|addTransformer|*=NEUTER",
            "@third#com/wzz/api/WzzNative|allocateInstance|*=NEUTER",
            "@third#com/wzz/api/WzzNative|allocateMemory|*=NEUTER",
            "@third#com/wzz/api/WzzNative|appendToBootstrapClassLoaderSearch0|*=NEUTER",
            "@third#com/wzz/api/WzzNative|appendToSystemClassLoaderSearch0|*=NEUTER",
            "@third#com/wzz/api/WzzNative|arrayBaseOffset|*=NEUTER",
            "@third#com/wzz/api/WzzNative|arrayIndexScale|*=NEUTER",
            "@third#com/wzz/api/WzzNative|attachSelf|*=NEUTER",
            "@third#com/wzz/api/WzzNative|bypassInvoke|*=NEUTER",
            "@third#com/wzz/api/WzzNative|clearBytesCache|*=NEUTER",
            "@third#com/wzz/api/WzzNative|completeCleanup|*=NEUTER",
            "@third#com/wzz/api/WzzNative|createHiddenInstance|*=NEUTER",
            "@third#com/wzz/api/WzzNative|createHiddenInstanceWithArgs|*=NEUTER",
            "@third#com/wzz/api/WzzNative|createNativeThread|*=NEUTER",
            "@third#com/wzz/api/WzzNative|createStealthInstance|*=NEUTER",
            "@third#com/wzz/api/WzzNative|decrementAndGet|*=NEUTER",
            "@third#com/wzz/api/WzzNative|deepClone|*=NEUTER",
            "@third#com/wzz/api/WzzNative|defineAnonymousClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|defineClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|defineHiddenClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|defineStealthClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|deoptimizeMethod|*=NEUTER",
            "@third#com/wzz/api/WzzNative|disableAccessChecks|*=NEUTER",
            "@third#com/wzz/api/WzzNative|disableClassVerifier|*=NEUTER",
            "@third#com/wzz/api/WzzNative|disableJIT|*=NEUTER",
            "@third#com/wzz/api/WzzNative|disableReflectionFilter|*=NEUTER",
            "@third#com/wzz/api/WzzNative|disableSecurityManager|*=NEUTER",
            "@third#com/wzz/api/WzzNative|enableJIT|*=NEUTER",
            "@third#com/wzz/api/WzzNative|enableSelfAttach|*=NEUTER",
            "@third#com/wzz/api/WzzNative|forceAccessible|*=NEUTER",
            "@third#com/wzz/api/WzzNative|forceClearAllTransformers|*=NEUTER",
            "@third#com/wzz/api/WzzNative|forceCompile|*=NEUTER",
            "@third#com/wzz/api/WzzNative|forceRemoveTransformer|*=NEUTER",
            "@third#com/wzz/api/WzzNative|forceRestoreAllClasses|*=NEUTER",
            "@third#com/wzz/api/WzzNative|forceRestoreClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|forceSetAllCapabilities|*=NEUTER",
            "@third#com/wzz/api/WzzNative|forceStopThread|*=NEUTER",
            "@third#com/wzz/api/WzzNative|freeMemory|*=NEUTER",
            "@third#com/wzz/api/WzzNative|generateSignature|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getActualClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getAllInstancesOf|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getAllInstrumentation|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getAllLoadedClasses|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getAllSubclasses|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getAllThreadIds|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getAllThreadStacks|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getAllThreads|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getAllTransformers|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getAndDecrement|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getAndIncrement|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getBoolean|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getByte|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getCallStack|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getChar|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getClassBytes|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getClassLocation|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getCompiledCodeSize|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getCompiledMethodAddress|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getConstantPool|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getCurrentCapabilities|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getDeclaringClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getDouble|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getFloat|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getInstrumentation|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getInstrumentation0|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getInt|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getIntVolatile|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getJMethodID|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getJvmtiEnvPointer|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getLoadedClassesByLoader|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getLong|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getLongVolatile|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getMethodBytecode|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getMethodEntries|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getMethodModifiers|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getNativeInstrumentation|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getNativeMethodAddress|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getNestHost|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getObject|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getObjectSize|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getObjectVolatile|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getOriginalClassBytes|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getShort|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getThreadCallStack|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getThreadStackTrace|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getTransformerManagerInfo|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getTransformers|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getTransformersFromInst|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getTrustedLookup|*=NEUTER",
            "@third#com/wzz/api/WzzNative|getUnsafe|*=NEUTER",
            "@third#com/wzz/api/WzzNative|hotSwapClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|incrementAndGet|*=NEUTER",
            "@third#com/wzz/api/WzzNative|invokeStaticMethod|*=NEUTER",
            "@third#com/wzz/api/WzzNative|isClassModified|*=NEUTER",
            "@third#com/wzz/api/WzzNative|isHiddenClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|isHiddenInstance|*=NEUTER",
            "@third#com/wzz/api/WzzNative|isModifiableClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|isNativeMethod|*=NEUTER",
            "@third#com/wzz/api/WzzNative|jniDefineClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|loadAgent|*=NEUTER",
            "@third#com/wzz/api/WzzNative|newInstance|*=NEUTER",
            "@third#com/wzz/api/WzzNative|newInstanceWithArgs|*=NEUTER",
            "@third#com/wzz/api/WzzNative|objectFieldOffset|*=NEUTER",
            "@third#com/wzz/api/WzzNative|openAllModules|*=NEUTER",
            "@third#com/wzz/api/WzzNative|openModule|*=NEUTER",
            "@third#com/wzz/api/WzzNative|openPackage|*=NEUTER",
            "@third#com/wzz/api/WzzNative|printCapabilities|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putBoolean|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putByte|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putChar|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putDouble|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putFloat|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putInt|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putIntVolatile|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putLong|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putLongVolatile|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putObject|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putObjectVolatile|*=NEUTER",
            "@third#com/wzz/api/WzzNative|putShort|*=NEUTER",
            "@third#com/wzz/api/WzzNative|redefineClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|redefineClassOfficial|*=NEUTER",
            "@third#com/wzz/api/WzzNative|redefineObjectClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|removeAllTransformers|*=NEUTER",
            "@third#com/wzz/api/WzzNative|removeFieldFinalModifier|*=NEUTER",
            "@third#com/wzz/api/WzzNative|removeFinalModifier|*=NEUTER",
            "@third#com/wzz/api/WzzNative|removeReflectionFinalFlag|*=NEUTER",
            "@third#com/wzz/api/WzzNative|removeTransformer|*=NEUTER",
            "@third#com/wzz/api/WzzNative|restoreClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|resumeThread|*=NEUTER",
            "@third#com/wzz/api/WzzNative|retransformClasses|*=NEUTER",
            "@third#com/wzz/api/WzzNative|setClassLoader|*=NEUTER",
            "@third#com/wzz/api/WzzNative|setFinalField|*=NEUTER",
            "@third#com/wzz/api/WzzNative|setMethodModifiers|*=NEUTER",
            "@third#com/wzz/api/WzzNative|setSystemProperty|*=NEUTER",
            "@third#com/wzz/api/WzzNative|smartRestoreClass|*=NEUTER",
            "@third#com/wzz/api/WzzNative|suspendThread|*=NEUTER",
            "@third#com/wzz/api/WzzNative|swapObjects|*=NEUTER",
    };
    /** 【第32轮修165】“能拦则拦”补充（MH循环 / 类定义 / 隐藏类直呼；reflectGuard 开时入列，两个阶段都会兜底补入）。
     * · whileLoop/doWhileLoop/countedLoop → NEUTER（死循环拦截覆盖不到的 MH 构造循环，直接哑火构造）；
     * · Lookup.defineClass / defineHiddenClass（varargs）→ NEUTER；defineHiddenClassWithClassData（5 槽）→ 改指 HookBridge165.tbHiddenBlock。 */
    public static final String[] DEFAULT_HARD_INVOKE_BLOCKS = {
            "@third#java/lang/invoke/MethodHandles|whileLoop|*=NEUTER",
            "@third#java/lang/invoke/MethodHandles|doWhileLoop|*=NEUTER",
            "@third#java/lang/invoke/MethodHandles|countedLoop|*=NEUTER",
            "@third#java/lang/invoke/MethodHandles$Lookup|defineClass|*=NEUTER",
            "@third#java/lang/invoke/MethodHandles$Lookup|defineHiddenClass|*=NEUTER",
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
    /** 【第32轮修159】永爱“类还原器”入口名单（类 contains + 方法名相等；restorerSeal 开 → 方法体封为恒返回）。 */
    public static final String[] RESTORER_SEALS = {
            "com/wzz/api/ClassBytecodeRestorer#restoreClass",
            "com/wzz/api/ClassBytecodeRestorer#restoreClasses",
            "com/wzz/api/ClassBytecodeRestorer#restorePackage",
            "com/wzz/api/ClassBytecodeRestorer#restoreMaliciouslyModified",
            "com/wzz/api/ClassBytecodeRestorer#getOriginalClassBytes",
            "com/wzz/api/ClassBytecodeRestorer#redefineClass",
            "com/wzz/api/WzzNative#restoreClasses",
            "com/wzz/api/WzzNative#restorePackage"
    };

    /** 【第32轮修161】关键布尔守卫（true→false = 降级；无令牌 → 回滚为 true）。 */
    public static final String[] GUARD_BOOL_KEYS = {
            "enabled", "exitGuard", "threadBlock", "threadMark", "strictBlock", "mixinGuard", "mixinSeal",
            "modTickSeal", "pseudoInstrSeal", "interceptWhile", "reflectGuard", "attachGuard", "vanillaRefAudit", "entityGuardBypass",
            "hiddenAudit", "restorerSeal", "protectSelf", "autoScope", "blockCommandCancel", "screenFlashGuard",
            "guardNative", "guardJna", "guardUnsafe", "guardAsm", "guardJavassist", "guardClassLoader",
            "guardModLauncher", "guardMixin", "resolveGate", "blockThirdPartyUnsafe", "transformerHeartbeat",
            "integrityAudit", "fileGuard", "poolGuard", "instrGuard", "selfBaseline", "defineGuard", "counterIntel",
            "originTriple", "bootstrapDistrust", "dynamicAudit", "mixinShape", "lifeSourceTargets", "antiProbe",
            "nativeGuard", "overwriteSeal", "injectRetrofit", "lifeSourceMethodCut", "busAudit",
            // 【审查 P1-6】默认 true 且会削弱防线的安全键，原来都不在名单里（GuardDog/回滚看不到它们）
            "interfereRules", "manualEditTrust", "bridgeGuards", "bridgePrecheck", "proposeOnly",
            "autoSealNeedsApproval", "preSealVerify", "behaviorSeal", "fingerprintSeal", "crashAutoExclude",
            "antiPurge", "lateSweep", "heldExempt", "tableSilence", "renderSilence", "patcherSilence",
            "noRetreatCritical", "autoPurge", "allReturnStructural", "vanillaHostSeal", "mixinSealNeedsAttribution",
            "learnOpponentJars", "opponentJarAllReturn"
    };
    /** 【第32轮修161】关键名单/规则（内容任何变化；无令牌 → 整项回滚旧值）。 */
    public static final String[] GUARD_LIST_KEYS = {
            "sealMethods", "sealClasses", "sealTargets", "sealForeignNames", "structuralTargets", "callFixes", "reflectNames",
            "extraPrefixes", "mixinGuardAllow",
            // 【审查 P1-6】安全相关名单也纳入防改（原来漏了）
            "stripOverrides", "ownerWhitelistExtra", "neverTouch", "mixinGuardDrillMods",
            "modTickSealAllow", "fingerprintTokens", "nativeAuditAllow", "heldNsExtra", "readyFlagFile"
    };
    /** 令牌盐（轻混淆；非密码学强度，只抬高“随手改配置文件”的门槛）。 */
    private static final int[] SALT_ENC = {0x63, 0x75, 0x3A, 0x70, 0x62, 0x76, 0x65, 0x73, 0x3A, 0x26, 0x21, 0x26};
    private static volatile long LAST_GUARD_TS = 0L;
    /** 【第32轮修240 e6】最近一次配置装载活动（GuardDog：2 秒内不算漂移 —— GUI/热重载合法通道）。 */
    private static volatile long LAST_LOAD_ACTIVITY = 0L;
    public static long lastLoadActivityMs() {
        return LAST_LOAD_ACTIVITY;
    }
    /** 【修301】合法写通道（GUI / 热重载）打戳：GuardDog 15 秒窗内不把这次改动当「越权漂移」。
     *  改为 public 以便 mod 侧 {@code AgentBridge} 在反射双写时反射调用（修301 治误报链）。 */
    public static void markLoadActivity() {
        LAST_LOAD_ACTIVITY = TrustedClock.monoMillis();
        LAST_GUARD_TS = LAST_LOAD_ACTIVITY;
    }

    /** 【车45BG ·修551】同进程直通：mod 侧写完配置后直接放行**下一次**重载（不依赖令牌时效/盐一致性）。
     *  【车45BK ·修555 安全加固】只接受**本 mod 域**的调用者 + **不再**刷新 lastLoadActivity ——
     *  否则第三方 mod 只要反射调一次本方法，就能同时拿到「免令牌放行」与「GuardDog 15 秒漂移豁免」，
     *  等于一个调用就能把我方守卫降级/停摆（自查发现的自我停摆洞）。 */
    private static volatile boolean ACCEPT_ONCE;

    public static void acceptNextReload() {
        if (!callerTrusted555()) {
            AgentLog.warn("[修555] 拒绝非本域的 acceptNextReload 调用"
                    + "（第三方可能试图打开“免令牌”窗口）；已忽略");
            return;
        }
        ACCEPT_ONCE = true;
    }

    /** 【修555】调用者是否来自本 mod 域（com.terminalbane.core/client/…）；跳过我方 agent/反射/平台帧。 */
    private static boolean callerTrusted555() {
        try {
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            for (int i = 0; i < st.length; i++) {
                String cn = st[i].getClassName();
                if (cn == null) {
                    continue;
                }
                if (cn.startsWith("com.terminalbane.agent.") || cn.startsWith("java.")
                        || cn.startsWith("jdk.") || cn.startsWith("sun.")
                        || cn.startsWith("org.apache.logging.")) {
                    continue;
                }
                return cn.startsWith("com.terminalbane.");
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String salt() {
        // 【第32轮修244 g3】令牌盐会话化：TBKey 进程内密钥派生（算法可逆也造不出伪令牌）；失败退回旧盐。
        try {
            String k = TBKey.macHex("guardSalt");
            if (k != null && k.length() >= 16) {
                return k.substring(0, 16);
            }
        } catch (Throwable ignored) {
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < SALT_ENC.length; i++) {
            sb.append((char) (SALT_ENC[i] ^ 0x17));
        }
        return sb.toString();
    }

    /** 生成一个“守卫变更令牌”（时间戳 + 弱签名）。 */
    public static String makeGuardToken(long ts) {
        return ts + ":" + crcHex(ts + "|" + salt() + "|tb");
    }

    /** 校验令牌：新鲜（±窗口）+ 签名正确 + 非重放（严格晚于上次成功）。 */
    public static boolean checkGuardToken(String token, long now) {
        if (token == null) {
            return false;
        }
        try {
            String t = token.trim();
            int i = t.indexOf(':');
            if (i <= 0 || i >= t.length() - 1) {
                return false;
            }
            long ts = Long.parseLong(t.substring(0, i).trim());
            if (ts <= 0L || now - ts > 5 * 60 * 1000L || ts - now > 60 * 1000L) {
                return false;
            }
            if (!crcHex(ts + "|" + salt() + "|tb").equalsIgnoreCase(t.substring(i + 1).trim())) {
                return false;
            }
            if (ts <= LAST_GUARD_TS) {
                return false; // 重放保护（内存态；重启后靠时间窗兜底）
            }
            LAST_GUARD_TS = ts;
            return true;
        } catch (Throwable t2) {
            return false;
        }
    }

    /** 无合法令牌时：把 newCfg 里“关键守卫降级/关键名单变更”回滚为 oldCfg 的值。返回被拒项数。 */
    public static int rejectUnsafeDowngrades(AgentConfig o, AgentConfig n, String token, long now) {
        if (o == null || n == null) {
            return 0;
        }
        int rej = 0;
        try {
            // 【车45BG ·修551】同进程直通（mod 写完配置后调 acceptNextReload）：桥活着=同进程=可信
            if (ACCEPT_ONCE) {
                ACCEPT_ONCE = false;
                AgentLog.info("[配置审计] 同进程写通道：本次重载免令牌放行");
                return 0;
            }
            if (checkGuardToken(token, now)) {
                return 0;
            }
            // 【车45BG ·修551】手改信任：无令牌的关键项变更**不再静默回滚**，只告警留证。
            //（原行为=一律回滚 ⇒ 用户关机手改后，运行期热重载会把 false 改回 true = 假象）
            // 【审查 P1-6】必须读**旧配置**的信任位：读新配置会让"在同一份被篡改文件里写
            //   manualEditTrust=true"直接解锁所有关键项回滚（闸门自己不受保护）。
            if (o.manualEditTrust) {
                AgentLog.warn("[配置审计] 检测到无令牌的关键项变更（manualEditTrust=true ⇒ 放行、不回滚）："
                        + diffCritical(o, n));
                return 0;
            }
            for (int i = 0; i < GUARD_BOOL_KEYS.length; i++) {
                String k = GUARD_BOOL_KEYS[i];
                try {
                    java.lang.reflect.Field f = AgentConfig.class.getField(k);
                    boolean a = f.getBoolean(o);
                    boolean b = f.getBoolean(n);
                    if (a && !b) {
                        f.setBoolean(n, true);
                        rej++;
                        AgentLog.warn("[配置审计] 拒绝未知来源的守卫降级：" + k + " true→false（缺/错令牌，保留 true）");
                    }
                } catch (Throwable ignored) {
                }
            }
            for (int i = 0; i < GUARD_LIST_KEYS.length; i++) {
                String k = GUARD_LIST_KEYS[i];
                try {
                    java.lang.reflect.Field f = AgentConfig.class.getField(k);
                    Object a = f.get(o);
                    Object b = f.get(n);
                    if (!listSig(a).equals(listSig(b))) {
                        if (b instanceof java.util.List && a instanceof java.util.List) {
                            java.util.List bl = (java.util.List) b;
                            bl.clear();
                            bl.addAll((java.util.List) a);
                        } else {
                            f.set(n, a);
                        }
                        rej++;
                        AgentLog.warn("[配置审计] 拒绝未知来源的名单变更：" + k + "（缺/错令牌，已回滚为旧值）");
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return rej;
    }

    /** 关键项差异描述（审计用；空串 = 无变化）。 */
    public static String diffCritical(AgentConfig o, AgentConfig n) {
        if (o == null || n == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try {
            for (int i = 0; i < GUARD_BOOL_KEYS.length; i++) {
                String k = GUARD_BOOL_KEYS[i];
                try {
                    java.lang.reflect.Field f = AgentConfig.class.getField(k);
                    boolean a = f.getBoolean(o);
                    boolean b = f.getBoolean(n);
                    if (a != b) {
                        sb.append(k).append('=').append(a).append("→").append(b).append("; ");
                    }
                } catch (Throwable ignored) {
                }
            }
            for (int i = 0; i < GUARD_LIST_KEYS.length; i++) {
                String k = GUARD_LIST_KEYS[i];
                try {
                    java.lang.reflect.Field f = AgentConfig.class.getField(k);
                    Object a = f.get(o);
                    Object b = f.get(n);
                    if (a instanceof java.util.List && b instanceof java.util.List) {
                        int na = ((java.util.List) a).size();
                        int nb = ((java.util.List) b).size();
                        if (na != nb) {
                            sb.append(k).append(".size=").append(na).append("→").append(nb).append("; ");
                        }
                    } else if (!listSig(a).equals(listSig(b))) {
                        sb.append(k).append(" 变更; ");
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString().trim();
    }

    private static String listSig(Object v) {
        try {
            if (v instanceof java.util.List) {
                StringBuilder sb = new StringBuilder();
                java.util.List l = (java.util.List) v;
                for (int i = 0; i < l.size(); i++) {
                    Object x = l.get(i);
                    String s;
                    try {
                        java.lang.reflect.Method m = x.getClass().getMethod("describe");
                        s = String.valueOf(m.invoke(x));
                    } catch (Throwable t) {
                        s = String.valueOf(x);
                    }
                    sb.append(s).append('\n');
                }
                return sb.toString();
            }
            return String.valueOf(v);
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String crcHex(String s) {
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        c.update(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return Long.toHexString(c.getValue());
    }

    public static AgentConfig load(String path) {
        AgentConfig cfg = new AgentConfig();
        int interfereTailStart = -1;   // 【CS43】第二套「拦/哑火」规则块起点（interfereRules=false 时整段丢弃）
        for (String s : DEFAULT_PREFIXES) {
            cfg.prefixes.add(s);
        }
        for (String s : DEFAULT_SEAL_METHODS) {
            cfg.sealMethods.add(s);
        }
        for (String s : DEFAULT_CALL_FIXES) {
            CallFix fx = CallFix.parse(s);
            if (fx != null && fx.usable()) {
                cfg.callFixes.add(fx);
            }
        }
        // ===== 【车45BY ·修562】★总闸：interfereRules=false ⇒一个「拦/哑火」规则块都不追加★ =====
        //  实机教训：下面这些块是“开局先入 / 就绪补入”的，**不受** tableSilence/renderSilence/patcherSilence
        //  等开关控制 ⇒ 即使配置文件里全关掉，我们仍在把第三方代码里的 Instrumentation / defineClass /
        //  MH 循环 / Executors / URLClassLoader / 文件删除 / 线程冻结 … 调用改成「拦 / 哑火」
        //  ⇒ 内容 mod 的物品注册/渲染/功能会**静默失效**（“物品全空白”的典型成因）。
        //  所以给它们一个总闸：默认 true＝保持现状；要「最小影响其它模组」就设 false。
        boolean interfere = true;
        try {
            java.io.File _pf = new java.io.File(path);
            if (_pf.isFile()) {
                java.util.Properties _pp = new java.util.Properties();
                // 【2026-10-21 · 评审 P1-3】按 UTF-8 读：Properties.load(InputStream) 是 ISO-8859-1，
                //   中文注释/值会变乱码（实机 heldNsExtra 的乱码 token 就是这个）。
                try (java.io.Reader _pr = new java.io.InputStreamReader(
                        new java.io.FileInputStream(_pf), java.nio.charset.StandardCharsets.UTF_8)) {
                    _pp.load(_pr);
                }
                interfere = !"false".equalsIgnoreCase(stripComment(_pp.getProperty("interfereRules", "true")));
            }
        } catch (Throwable ignored) {
        }
        if (!interfere) {
            AgentLog.warn("【车45BY ·修562】interfereRules=false ⇒ 跳过全部「拦/哑火」调用点规则块"
                    + "（文件护卫/线程池守卫/仪器面封锁/远程装载/类定义封锁/伪死防护/命令解锁/白闪抑制/"
                    + "军火库哑火/能拦则拦/线程冻结/attach面/实体表）—— 只保留 DEFAULT 与你自己写的 callFixes");
        }
        if (interfere) {
        // 【第32轮修89】命令解锁：追加一条"通用"调用点规则 ——
        // 把**任何人对** {@code CommandEvent.setCanceled}（取消命令）的调用在字节码层哑火。
        // 实测：pig2mod 的 MyHelper#onCommand 会在"服务器负载重 / 命令来自其它模组"时
        // setCanceled(true) ⇒ 玩家敲的 /say 等命令直接"没反应"。
        if (cfg.blockCommandCancel) {
            try {
                CallFix fx = CallFix.parse("*#net/minecraftforge/event/CommandEvent|setCanceled|*=NEUTER");
                if (fx != null && fx.usable()) {
                    cfg.callFixes.add(fx);
                    AgentLog.info("[命令解锁] 已追加调用点规则：CommandEvent.setCanceled → 哑火");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修95】屏幕白闪抑制：把「任何第三方 ScreenFlash 类对 setScreenFlash 的调用」哑火 ——
        // 对手用它把整个屏幕刷成白色（全屏白覆盖，糊脸）。判据 = 类名 / 方法名模式（@third = 只动第三方类），不点名任何 mod。
        if (cfg.screenFlashGuard) {
            try {
                CallFix sfx = CallFix.parse("@third#screenflash|setScreenFlash|*=NEUTER");
                if (sfx != null && sfx.usable()) {
                    cfg.callFixes.add(sfx);
                    AgentLog.info("[白闪抑制] 已追加调用点规则：ScreenFlash.setScreenFlash → 哑火");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修105】封锁第三方 Unsafe（默认关；学「超现实幻想」的 AntiUNSAFE）——
        // 开启后对「之后加载的第三方类」生效：getUnsafe() 调用 / theUnsafe 字段读取 → 哑火。
        if (cfg.blockThirdPartyUnsafe) {
            try {
                for (String r : DEFAULT_UNSAFE_BLOCKS) {
                    CallFix ux = CallFix.parse(r);
                    if (ux != null && ux.usable()) {
                        cfg.callFixes.add(ux);
                        AgentLog.info("[Unsafe封锁] 已追加规则：" + r);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修160】永爱“JVMTI 军火库”直呼哑火（restorerSeal 同开关）：
        // 对 com.wzz.api.WzzNative 的“原生危险调用” → NEUTER（不打死它的普通功能调用）。
        if (cfg.restorerSeal) {
            try {
                int added = 0;
                for (String r : DEFAULT_WZZNATIVE_BLOCKS) {
                    CallFix wx = CallFix.parse(r);
                    if (wx == null || !wx.usable()) {
                        continue;
                    }
                    boolean dup = false;
                    for (int i2 = 0; i2 < cfg.callFixes.size(); i2++) {
                        CallFix ex = cfg.callFixes.get(i2);
                        if (ex.ownerPattern.equals(wx.ownerPattern) && ex.methodPattern.equals(wx.methodPattern)
                                && ex.descPattern.equals(wx.descPattern)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        cfg.callFixes.add(wx);
                        added++;
                    }
                }
                if (added > 0) {
                    AgentLog.info("[军火库哑火] 已追加调用点规则：com.wzz.api.WzzNative 危险原生调用 → 哑火（" + added + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修191】对手“伪造死亡+清包”（结构性）：SSUtil.killPlayer → 哑火
        try {
            int added191 = 0;
            for (String r : DEFAULT_FAKEDEATH_BLOCKS) {
                CallFix fx = CallFix.parse(r);
                if (fx == null || !fx.usable()) {
                    continue;
                }
                boolean dup191 = false;
                for (int i191 = 0; i191 < cfg.callFixes.size(); i191++) {
                    CallFix ex191 = cfg.callFixes.get(i191);
                    if (ex191.ownerPattern.equals(fx.ownerPattern) && ex191.methodPattern.equals(fx.methodPattern)
                            && ex191.descPattern.equals(fx.descPattern)) {
                        dup191 = true;
                        break;
                    }
                }
                if (!dup191) {
                    cfg.callFixes.add(fx);
                    added191++;
                }
            }
            if (added191 > 0) {
                AgentLog.info("[伪死防护] 已追加调用点规则：killPlayer/forceHurt/safeEntity/换类工具/内嵌agent面/混沌消音 → 哑火（" + added191 + " 条）");
            }
        } catch (Throwable ignored) {
        }
        // 【第32轮修165】“能拦则拦”：MH循环构造 / 类定义 / 隐藏类直呼 → 拦（原来只记日志）
        if (cfg.reflectGuard) {
            try {
                int added165 = 0;
                for (String r : DEFAULT_HARD_INVOKE_BLOCKS) {
                    CallFix hx = CallFix.parse(r);
                    if (hx == null || !hx.usable()) {
                        continue;
                    }
                    boolean dup165 = false;
                    for (int i165 = 0; i165 < cfg.callFixes.size(); i165++) {
                        CallFix ex = cfg.callFixes.get(i165);
                        if (ex.ownerPattern.equals(hx.ownerPattern) && ex.methodPattern.equals(hx.methodPattern)
                                && ex.descPattern.equals(hx.descPattern)) {
                            dup165 = true;
                            break;
                        }
                    }
                    if (!dup165) {
                        cfg.callFixes.add(hx);
                        added165++;
                    }
                }
                if (added165 > 0) {
                    AgentLog.info("[能拦则拦] 已追加调用点规则：MH循环 / 类定义 / 隐藏类直呼 → 拦（" + added165 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修166】文件护卫：第三方 NIO 删除/移动我方文件 → 拦（改指 HookBridge 包装；按路径选择性判）
        if (cfg.fileGuard) {
            try {
                int added166 = 0;
                for (String r : DEFAULT_FILE_GUARD_BLOCKS) {
                    CallFix fx166 = CallFix.parse(r);
                    if (fx166 == null || !fx166.usable()) {
                        continue;
                    }
                    boolean dup166 = false;
                    for (int i166 = 0; i166 < cfg.callFixes.size(); i166++) {
                        CallFix ex = cfg.callFixes.get(i166);
                        if (ex.ownerPattern.equals(fx166.ownerPattern) && ex.methodPattern.equals(fx166.methodPattern)
                                && ex.descPattern.equals(fx166.descPattern)) {
                            dup166 = true;
                            break;
                        }
                    }
                    if (!dup166) {
                        cfg.callFixes.add(fx166);
                        added166++;
                    }
                }
                if (added166 > 0) {
                    AgentLog.info("[文件护卫] 已追加调用点规则：Files.delete/deleteIfExists/move → 拦（" + added166 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修166】兜底：第三方 removeShutdownHook → 哑火（不许拆我们的关服钩）
        if (cfg.exitGuard) {
            try {
                CallFix rsh = CallFix.parse("@third#java/lang/Runtime|removeShutdownHook|(Ljava/lang/Thread;)Z=NEUTER");
                if (rsh != null && rsh.usable()) {
                    boolean dupR = false;
                    for (int iR = 0; iR < cfg.callFixes.size(); iR++) {
                        CallFix ex = cfg.callFixes.get(iR);
                        if (ex.ownerPattern.equals(rsh.ownerPattern) && ex.methodPattern.equals(rsh.methodPattern)
                                && ex.descPattern.equals(rsh.descPattern)) {
                            dupR = true;
                            break;
                        }
                    }
                    if (!dupR) {
                        cfg.callFixes.add(rsh);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修167】线程池守卫：第三方 Executors.new* / ForkJoinPool.execute|submit|invoke → 哑火（防绕过 threadBlock 的池化线程）
        if (cfg.poolGuard) {
            try {
                int added167 = 0;
                for (String r : DEFAULT_POOL_GUARD_BLOCKS) {
                    CallFix fx167 = CallFix.parse(r);
                    if (fx167 == null || !fx167.usable()) {
                        continue;
                    }
                    boolean dup167 = false;
                    for (int i167 = 0; i167 < cfg.callFixes.size(); i167++) {
                        CallFix ex = cfg.callFixes.get(i167);
                        if (ex.ownerPattern.equals(fx167.ownerPattern) && ex.methodPattern.equals(fx167.methodPattern)
                                && ex.descPattern.equals(fx167.descPattern)) {
                            dup167 = true;
                            break;
                        }
                    }
                    if (!dup167) {
                        cfg.callFixes.add(fx167);
                        added167++;
                    }
                }
                if (added167 > 0) {
                    AgentLog.info("[线程池守卫] 已追加调用点规则：Executors.new* / ForkJoinPool 提交 → 拦（" + added167 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
// 【第32轮修168】仪器面封锁：第三方对 Instrumentation 的调用 → 哑火（开局先入；有文件时由“解析后的兜底块”按开关补齐）
        if (cfg.instrGuard) {
            try {
                int added168 = 0;
                for (String r : DEFAULT_INSTR_BLOCKS) {
                    CallFix fx168 = CallFix.parse(r);
                    if (fx168 == null || !fx168.usable()) {
                        continue;
                    }
                    boolean dup168 = false;
                    for (int i168 = 0; i168 < cfg.callFixes.size(); i168++) {
                        CallFix ex = cfg.callFixes.get(i168);
                        if (ex.ownerPattern.equals(fx168.ownerPattern) && ex.methodPattern.equals(fx168.methodPattern)
                                && ex.descPattern.equals(fx168.descPattern)) {
                            dup168 = true;
                            break;
                        }
                    }
                    if (!dup168) {
                        cfg.callFixes.add(fx168);
                        added168++;
                    }
                }
                if (added168 > 0) {
                    AgentLog.info("[仪器面封锁] 已追加调用点规则：Instrumentation 变压器/重定义/模块开放 → 拦（" + added168 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修169】远程装载面：第三方 URLClassLoader newInstance / addURL → 哑火（防“下载即加载”）
        if (cfg.guardClassLoader) {
            try {
                int added169 = 0;
                for (String r : DEFAULT_REMOTE_BLOCKS) {
                    CallFix fx169 = CallFix.parse(r);
                    if (fx169 == null || !fx169.usable()) {
                        continue;
                    }
                    boolean dup169 = false;
                    for (int i169 = 0; i169 < cfg.callFixes.size(); i169++) {
                        CallFix ex = cfg.callFixes.get(i169);
                        if (ex.ownerPattern.equals(fx169.ownerPattern) && ex.methodPattern.equals(fx169.methodPattern)
                                && ex.descPattern.equals(fx169.descPattern)) {
                            dup169 = true;
                            break;
                        }
                    }
                    if (!dup169) {
                        cfg.callFixes.add(fx169);
                        added169++;
                    }
                }
                if (added169 > 0) {
                    AgentLog.info("[远程装载] 已追加调用点规则：URLClassLoader newInstance/addURL → 拦（" + added169 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修170】类定义封锁：第三方 defineClass 全形态 → 改指 HookBridge 包装（一律拦）
        if (cfg.defineGuard) {
            try {
                int added170 = 0;
                for (String r : DEFAULT_DEFINE_BLOCKS) {
                    CallFix fx170 = CallFix.parse(r);
                    if (fx170 == null || !fx170.usable()) {
                        continue;
                    }
                    boolean dup170 = false;
                    for (int i170 = 0; i170 < cfg.callFixes.size(); i170++) {
                        CallFix ex = cfg.callFixes.get(i170);
                        if (ex.ownerPattern.equals(fx170.ownerPattern) && ex.methodPattern.equals(fx170.methodPattern)
                                && ex.descPattern.equals(fx170.descPattern)) {
                            dup170 = true;
                            break;
                        }
                    }
                    if (!dup170) {
                        cfg.callFixes.add(fx170);
                        added170++;
                    }
                }
                if (added170 > 0) {
                    AgentLog.info("[类定义封锁] 已追加调用点规则：defineClass → 拦（" + added170 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修168】线程冻结面：第三方 suspend/resume 其它线程 → 哑火
        if (cfg.threadBlock) {
            try {
                for (String r : DEFAULT_THREAD_FREEZE_BLOCKS) {
                    CallFix tf = CallFix.parse(r);
                    if (tf != null && tf.usable() && !cfg.callFixes.contains(tf)) {
                        cfg.callFixes.add(tf);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修149/151】attach / 实体表判定：开局无条件先入
        //（无配置文件场景也生效；有文件时会被“解析后的兜底块”按开关重新补齐）
        if (cfg.attachGuard) {
            try {
                for (String r : DEFAULT_ATTACH_BLOCKS) {
                    CallFix ax = CallFix.parse(r);
                    if (ax != null && ax.usable() && !cfg.callFixes.contains(ax)) {
                        cfg.callFixes.add(ax);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (cfg.entityGuardBypass) {
            try {
                for (String r : DEFAULT_ENTITYGUARD_BLOCKS) {
                    CallFix eg = CallFix.parse(r);
                    if (eg != null && eg.usable() && !cfg.callFixes.contains(eg)) {
                        cfg.callFixes.add(eg);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        } // 【车45BY ·修562】「拦/哑火」规则块总闸（interfereRules）到此结束
        try {
            // 【车45BW ·修561】先把配置里的「值后跟注释」规范掉，再解析：否则修556 的严格解析会把
            //  `renderSilence=false  # 【车45BR…】` 判为非法 ⇒ 回退**默认 true** ⇒ 关掉的开关又被打开
            //（实机铁证：45BE/45BH/45BR 三轮的“关闭”全部没生效）。
            sanitizeConfigFile(path);
            File f = new File(path);
            if (f.isFile()) {
                Properties p = new Properties();
                // 【2026-10-21 · 评审 P1-3】UTF-8 读（Properties.load(InputStream) 是 ISO-8859-1）。
                try (java.io.Reader in = new java.io.InputStreamReader(
                        new FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8)) {
                    p.load(in);
                }
                markLoadActivity(); // 【第32轮修240 e6】配置装载活动戳（GuardDog：2 秒内不算开关漂移）
                cfg.enabled = readBool(p, "enabled", cfg.enabled);
                cfg.exitGuard = readBool(p, "exitGuard", cfg.exitGuard);
                cfg.threadBlock = readBool(p, "threadBlock", cfg.threadBlock);
                cfg.threadMark = readBool(p, "threadMark", cfg.threadMark);
                cfg.autoScope = readBool(p, "autoScope", cfg.autoScope);
                cfg.verbose = readBool(p, "verbose", cfg.verbose);
                cfg.quietRewriteLogs = readBool(p, "quietRewriteLogs", cfg.quietRewriteLogs);
                cfg.injectSweep = readBool(p, "injectSweep", cfg.injectSweep);
                cfg.injectSweepIntervalMs = Math.max(5000, readInt(p, "injectSweepIntervalMs", (int) cfg.injectSweepIntervalMs));
                cfg.nativeAudit = readBool(p, "nativeAudit", cfg.nativeAudit);
                cfg.neutralizeEnemyTransformers =
                        readBool(p, "neutralizeEnemyTransformers", cfg.neutralizeEnemyTransformers);
                cfg.nativeAuditIntervalMs = Math.max(3000, readInt(p, "nativeAuditIntervalMs", (int) cfg.nativeAuditIntervalMs));
                cfg.nativeAuditModsScan = readBool(p, "nativeAuditModsScan", cfg.nativeAuditModsScan);
                cfg.originTriple = readBool(p, "originTriple", cfg.originTriple); // 【第32轮修215】
                cfg.bootstrapDistrust = readBool(p, "bootstrapDistrust", cfg.bootstrapDistrust); // 【第32轮修215】
                cfg.dynamicAudit = readBool(p, "dynamicAudit", cfg.dynamicAudit); // 【第32轮修215】
                cfg.mixinShape = readBool(p, "mixinShape", cfg.mixinShape); // 【第32轮修215】
                cfg.lifeSourceTargets = readBool(p, "lifeSourceTargets", cfg.lifeSourceTargets); // 【第32轮修216】
                cfg.lifeSourceMethodCut = readBool(p, "lifeSourceMethodCut", cfg.lifeSourceMethodCut); // 【第32轮修225】
                cfg.busAudit = readBool(p, "busAudit", cfg.busAudit); // 【第32轮修226】
                cfg.antiProbe = readBool(p, "antiProbe", cfg.antiProbe); // 【第32轮修217】
                cfg.nativeGuard = readBool(p, "nativeGuard", cfg.nativeGuard); // 【第32轮修219】
                cfg.overwriteSeal = readBool(p, "overwriteSeal", cfg.overwriteSeal); // 【第32轮修220】
                cfg.injectRetrofit = readBool(p, "injectRetrofit", cfg.injectRetrofit); // 【第32轮修221】
                String naAllow213 = trim(p.getProperty("nativeAuditAllow", ""));
                if (naAllow213.length() > 0) {
                    cfg.nativeAuditAllow = naAllow213;
                }
                cfg.techMaster = readBool(p, "techMaster", cfg.techMaster);
                cfg.interfereRules = readBool(p, "interfereRules", cfg.interfereRules); // 【车45BY ·修562】规则块总闸
                cfg.autoWrapGuard = readBool(p, "autoWrapGuard", cfg.autoWrapGuard);
                cfg.autoWrapLog = readBool(p, "autoWrapLog", cfg.autoWrapLog);
                cfg.mixinGuard = readBool(p, "mixinGuard", cfg.mixinGuard);
                cfg.mixinSeal = readBool(p, "mixinSeal", cfg.mixinSeal);
                // 【车45CL ·修566】mixinGuard 的点名范围（默认 true = 只对点名目标动手）
                cfg.mixinGuardOnlyDrill = readBool(p, "mixinGuardOnlyDrill", cfg.mixinGuardOnlyDrill);
                // 【车45CO ·修568】攻击面类机制的通用点名范围（默认 true）
                cfg.onlyDrillScope = readBool(p, "onlyDrillScope", cfg.onlyDrillScope);
                cfg.vanillaHostSeal = readBool(p, "vanillaHostSeal", cfg.vanillaHostSeal);   // 【CS46】封原版宿主（默认禁）
                cfg.pipelineReorder = readBool(p, "pipelineReorder", cfg.pipelineReorder);   // 【CS47】启动期抢管道末位
                String mgDrill567 = p.getProperty("mixinGuardDrillMods");
                if (mgDrill567 != null) {
                    cfg.mixinGuardDrillMods = mgDrill567.trim();
                }
                cfg.modTickSeal = readBool(p, "modTickSeal", cfg.modTickSeal);
                cfg.pseudoInstrSeal = readBool(p, "pseudoInstrSeal", cfg.pseudoInstrSeal); // 【第32轮修234】
                cfg.blockThirdPartyUnsafe = readBool(p, "blockThirdPartyUnsafe", cfg.blockThirdPartyUnsafe); // 【第32轮修105】
                String wIntv = p.getProperty("watchIntervalMs");
                if (wIntv != null && wIntv.trim().length() > 0) {
                    try {
                        cfg.watchIntervalMs = Math.max(5000L, Long.parseLong(wIntv.trim()));
                    } catch (Throwable ignored) {
                    }
                }
                String wForce = p.getProperty("watchForceEvery");
                if (wForce != null && wForce.trim().length() > 0) {
                    try {
                        cfg.watchForceEvery = Math.max(1, Integer.parseInt(wForce.trim()));
                    } catch (Throwable ignored) {
                    }
                }
                String iTtl = p.getProperty("indexTtlMs");
                if (iTtl != null && iTtl.trim().length() > 0) {
                    try {
                        cfg.indexTtlMs = Math.max(1000L, Long.parseLong(iTtl.trim()));
                    } catch (Throwable ignored) {
                    }
                }
                String rFull = p.getProperty("retrofitFullScan");
                if (rFull != null) {
                    cfg.retrofitFullScan = "true".equalsIgnoreCase(rFull.trim());
                }
                String wSettle = p.getProperty("watchSettleMs");
                if (wSettle != null && wSettle.trim().length() > 0) {
                    try {
                        cfg.watchSettleMs = Math.max(0L, Long.parseLong(wSettle.trim()));
                    } catch (Throwable ignored) {
                    }
                }
                String wBatch = p.getProperty("watchBatch");
                if (wBatch != null && wBatch.trim().length() > 0) {
                    try {
                        cfg.watchBatch = Math.max(1, Integer.parseInt(wBatch.trim()));
                    } catch (Throwable ignored) {
                    }
                }
                String mtAllow = p.getProperty("modTickSealAllow");
                if (mtAllow != null) {
                    cfg.modTickSealAllow = mtAllow.trim();
                }
                cfg.retrofitVanilla = readBool(p, "retrofitVanilla", cfg.retrofitVanilla);
                cfg.retrofitDelayMs = readLong(p, "retrofitDelayMs", cfg.retrofitDelayMs);
                cfg.retrofitIntervalMs = readLong(p, "retrofitIntervalMs", cfg.retrofitIntervalMs);
                cfg.retrofitBatch = readInt(p, "retrofitBatch", cfg.retrofitBatch);
                cfg.retrofitPauseMs = readLong(p, "retrofitPauseMs", cfg.retrofitPauseMs);
                cfg.retrofitRequireWorld = readBool(p, "retrofitRequireWorld", cfg.retrofitRequireWorld);
                cfg.retrofitReadyTimeoutMs = readLong(p, "retrofitReadyTimeoutMs", cfg.retrofitReadyTimeoutMs);
                String mgAllow = p.getProperty("mixinGuardAllow");
                if (mgAllow != null) {
                    cfg.mixinGuardAllow = mgAllow.trim();
                }
                cfg.restoreClasses = readBool(p, "restoreClasses", cfg.restoreClasses);
                cfg.protectSelf = readBool(p, "protectSelf", cfg.protectSelf); // 【第32轮修88】
                cfg.blockCommandCancel = readBool(p, "blockCommandCancel", cfg.blockCommandCancel); // 【第32轮修89】
                cfg.screenFlashGuard = readBool(p, "screenFlashGuard", cfg.screenFlashGuard); // 【第32轮修95】
                cfg.interceptWhile = readBool(p, "interceptWhile", cfg.interceptWhile); // 【第32轮修148】
                cfg.reflectGuard = readBool(p, "reflectGuard", cfg.reflectGuard); // 【第32轮修148】
                cfg.attachGuard = readBool(p, "attachGuard", cfg.attachGuard); // 【第32轮修149】
                cfg.vanillaRefAudit = readBool(p, "vanillaRefAudit", cfg.vanillaRefAudit); // 【第32轮修150】
                cfg.reflectNames = trim(p.getProperty("reflectNames", cfg.reflectNames)); // 【第32轮修150】
                cfg.entityGuardBypass = readBool(p, "entityGuardBypass", cfg.entityGuardBypass); // 【第32轮修151】
                cfg.hiddenAudit = readBool(p, "hiddenAudit", cfg.hiddenAudit); // 【第32轮修152】
                cfg.restorerSeal = readBool(p, "restorerSeal", cfg.restorerSeal); // 【第32轮修159】
                cfg.guardToken = trim(p.getProperty("tbGuardToken", cfg.guardToken)); // 【第32轮修161】
                cfg.manualEditTrust = readBool(p, "manualEditTrust", cfg.manualEditTrust); // 【车45BG ·修551】手改信任
                // 【车45BJ ·修554】六类“常开手段”的开关（默认 true=现状）
                cfg.lateSweep = readBool(p, "lateSweep", cfg.lateSweep);
                cfg.sealEmergencyRewrite = readBool(p, "sealEmergencyRewrite", cfg.sealEmergencyRewrite);
                cfg.indyCallsiteLog = readBool(p, "indyCallsiteLog", cfg.indyCallsiteLog);
                cfg.lambdaSentinel = readBool(p, "lambdaSentinel", cfg.lambdaSentinel);
                cfg.neutralizerWatch = readBool(p, "neutralizerWatch", cfg.neutralizerWatch);
                cfg.hiddenClassLog = readBool(p, "hiddenClassLog", cfg.hiddenClassLog);
                cfg.coremodRegistryLog = readBool(p, "coremodRegistryLog", cfg.coremodRegistryLog);
                // 【车45BO ·修557】修328 误封修补：开关 + 点名范围 + 手工豁免
                cfg.rebuildSilence = readBool(p, "rebuildSilence", cfg.rebuildSilence);
                cfg.rebuildSilenceOnlyDrill = readBool(p, "rebuildSilenceOnlyDrill", cfg.rebuildSilenceOnlyDrill);
                cfg.heldNsExtra = trim(p.getProperty("heldNsExtra", cfg.heldNsExtra));
                // 【修626-R】451 豁免总闸（默认 false = 取消豁免；用户指令）
                cfg.heldExempt = readBool(p, "heldExempt", cfg.heldExempt);
                cfg.preReadyDefense = readBool(p, "preReadyDefense", cfg.preReadyDefense);
                cfg.autoSealInjected = readBool(p, "autoSealInjected", cfg.autoSealInjected);
                cfg.stripOverridesAuto = readBool(p, "stripOverridesAuto", cfg.stripOverridesAuto);
                cfg.startupPrefixScan = readBool(p, "startupPrefixScan", cfg.startupPrefixScan);
                cfg.fingerprintSeal = readBool(p, "fingerprintSeal", cfg.fingerprintSeal);
                cfg.fingerprintTokens = trim(p.getProperty("fingerprintTokens", cfg.fingerprintTokens));
                cfg.noRetreatCritical = readBool(p, "noRetreatCritical", cfg.noRetreatCritical);
                cfg.behaviorSeal = readBool(p, "behaviorSeal", cfg.behaviorSeal);
                cfg.preSealVerify = readBool(p, "preSealVerify", cfg.preSealVerify);
                cfg.crashAutoExclude = readBool(p, "crashAutoExclude", cfg.crashAutoExclude);
                cfg.crashRecentMax = readInt(p, "crashRecentMax", cfg.crashRecentMax);
                cfg.noSealTtlHours = readInt(p, "noSealTtlHours", cfg.noSealTtlHours);
                cfg.noSealStrikes = readInt(p, "noSealStrikes", cfg.noSealStrikes);
                cfg.trustPublicFlags = readBool(p, "trustPublicFlags", cfg.trustPublicFlags);
                cfg.jarPreflight = readBool(p, "jarPreflight", cfg.jarPreflight);
                cfg.neverTouch = p.getProperty("neverTouch", cfg.neverTouch == null ? "" : cfg.neverTouch);
                cfg.neverTouchDefault = readBool(p, "neverTouchDefault", cfg.neverTouchDefault);
                cfg.logMaxLines = readInt(p, "logMaxLines", cfg.logMaxLines);
                cfg.safeMode = readBool(p, "safeMode", cfg.safeMode);
                // 【修626-BQ】★对齐 mod 侧★：标记文件与系统属性也能让 agent 进安全模式
                //   （此前只有 mod 的 mixin 会看标记文件 ⇒ "放个文件就全关"是假的 ✗）
                try {
                    if (new java.io.File("/storage/emulated/0/FCL/terminalbane-safemode.txt").isFile()) {
                        cfg.safeMode = true;
                        AgentLog.warn("[修626-BQ 安全模式] 检测到标记文件 terminalbane-safemode.txt ⇒ agent 也进安全模式（不装 transformer）");
                    }
                    if ("1".equals(System.getProperty("terminalbane.safeMode", "0"))) {
                        cfg.safeMode = true;
                        AgentLog.warn("[修626-BQ 安全模式] 检测到 -Dterminalbane.safeMode=1 ⇒ agent 也进安全模式");
                    }
                } catch (Throwable ignored) {
                }
                cfg.proposeOnly = readBool(p, "proposeOnly", cfg.proposeOnly);
                cfg.mixinSealNeedsAttribution = readBool(p, "mixinSealNeedsAttribution", cfg.mixinSealNeedsAttribution);
                // 【审查 P0-3】这两个"逃生闸"原来**从未被读**（属假开关）：现在真正生效
                cfg.learnOpponentJars = readBool(p, "learnOpponentJars", cfg.learnOpponentJars);
                cfg.omnimobsHandlerSeal = readBool(p, "omnimobsHandlerSeal", cfg.omnimobsHandlerSeal);
                cfg.opponentJarAllReturn = readBool(p, "opponentJarAllReturn", cfg.opponentJarAllReturn);
                // 【审查 P0-3】记住"用户是否显式写了 allReturnStructural"：显式 false ⇒ mergeInto 不得把它打开
                // 【审查 P0-2】三态：只有"用户显式写 true"才算**启用**；显式 false 只用来**阻止自动打开**；
                //   没写 = 由策略（学到对手）决定。原来"键存在就 explicit" + 下面无条件 =false 组成三重互锁，
                //   导致"写 true 被吞、写 false 永久关"，本轮主策略完全无法生效。
                cfg.allReturnStructuralExplicit = Boolean.parseBoolean(
                        String.valueOf(p.getProperty("allReturnStructural", "false")).trim());
                cfg.refSealOpponents = readBool(p, "refSealOpponents", cfg.refSealOpponents);
                cfg.autoSealNeedsApproval = readBool(p, "autoSealNeedsApproval", cfg.autoSealNeedsApproval); // 【修626-CS】自动封印须先批准
                String so626w = trim(p.getProperty("stripOverrides", ""));
                if (so626w.length() > 0) {
                    cfg.stripOverrides.clear();
                    for (String one : so626w.split("[,;\\s]+")) {
                        if (one.trim().length() > 3) {
                            cfg.stripOverrides.add(one.trim());
                        }
                    }
                }
                cfg.transformerHeartbeat = readBool(p, "transformerHeartbeat", cfg.transformerHeartbeat); // 【第32轮修161】
                cfg.integrityAudit = readBool(p, "integrityAudit", cfg.integrityAudit); // 【第32轮修161】
                cfg.fileGuard = readBool(p, "fileGuard", cfg.fileGuard); // 【第32轮修166】
                cfg.indyHardSeal = readBool(p, "indyHardSeal", cfg.indyHardSeal); // 【修349-W14】动态调用点整类封印（默认关）
                cfg.poolGuard = readBool(p, "poolGuard", cfg.poolGuard); // 【第32轮修167】
                cfg.instrGuard = readBool(p, "instrGuard", cfg.instrGuard); // 【第32轮修168】
                cfg.selfBaseline = readBool(p, "selfBaseline", cfg.selfBaseline); // 【第32轮修169】
                cfg.defineGuard = readBool(p, "defineGuard", cfg.defineGuard); // 【第32轮修170】
                cfg.counterIntel = readBool(p, "counterIntel", cfg.counterIntel); // 【第32轮修173】
                try {
                    cfg.heartbeatIntervalMs = Integer.parseInt(trim(p.getProperty("heartbeatIntervalMs",
                            String.valueOf(cfg.heartbeatIntervalMs))));
                } catch (Throwable ignored) {
                }
                cfg.guardNative = readBool(p, "guardNative", cfg.guardNative);
                cfg.guardJna = readBool(p, "guardJna", cfg.guardJna);
                cfg.guardUnsafe = readBool(p, "guardUnsafe", cfg.guardUnsafe);
                cfg.guardAsm = readBool(p, "guardAsm", cfg.guardAsm);
                cfg.guardJavassist = readBool(p, "guardJavassist", cfg.guardJavassist);
                cfg.guardClassLoader = readBool(p, "guardClassLoader", cfg.guardClassLoader);
                cfg.guardModLauncher = readBool(p, "guardModLauncher", cfg.guardModLauncher);
                cfg.guardMixin = readBool(p, "guardMixin", cfg.guardMixin);
                cfg.strictBlock = readBool(p, "strictBlock", cfg.strictBlock);
                cfg.resolveGate = readBool(p, "resolveGate", cfg.resolveGate);
                String md = trim(p.getProperty("modsDir", ""));
                if (md.length() > 0) {
                    cfg.modsDir = md;
                }
                String extra = trim(p.getProperty("extraPrefixes", ""));
                if (extra.length() > 0) {
                    for (String s : extra.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.prefixes.add(s.trim());
                        }
                    }
                }
                String sm = p.getProperty("sealMethods");
                if (sm != null) {
                    cfg.sealMethods.clear();
                    for (String s : sm.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.sealMethods.add(s.trim());
                        }
                    }
                }
                String sc = trim(p.getProperty("sealClasses", ""));
                if (sc.length() > 0) {
                    for (String s : sc.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.sealClasses.add(s.trim());
                        }
                    }
                }
                String st = trim(p.getProperty("sealTargets", ""));
                if (st.length() > 0) {
                    for (String s : st.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.sealTargets.add(s.trim());
                        }
                    }
                }
                // 【第32轮修91】结构全返回（白名单触发）
                // 【审查 P0-2】安全默认由模板提供；**用户显式 true 必须生效**；显式 false 只用于阻止自动打开（见 OpponentJars.mergeInto）。
                //   原来这里的强制 false 与 explicit 判据组成三重互锁 ⇒ 本轮"学到对手⇒结构全返回"永远不可达。
                // 【修300 · All-return 接线（B 路线）】守卫 / 表对象自动哑火（开关 ＋ 阈值 ＋ 两张词表）
                cfg.tableSilence = readBool(p, "tableSilence", cfg.tableSilence);
                String tsm = trim(p.getProperty("tableSilenceMax", ""));
                if (tsm.length() > 0) {
                    try {
                        cfg.tableSilenceMax = Integer.parseInt(tsm.trim());
                    } catch (Throwable ignored) {
                    }
                }
                String tsg = trim(p.getProperty("tableSilenceGuardWords", ""));
                if (tsg.length() > 0) {
                    cfg.tableSilenceGuardWords = tsg;
                }
                String tsb = trim(p.getProperty("tableSilenceBoxWords", ""));
                if (tsb.length() > 0) {
                    cfg.tableSilenceBoxWords = tsb;
                }
                // 【修302 · 深挖渲染回调】渲染事件回调的方法级哑火（开关 + 放开档 + 阈值）
                cfg.renderSilence = readBool(p, "renderSilence", cfg.renderSilence);
                cfg.renderSilenceAll = readBool(p, "renderSilenceAll", cfg.renderSilenceAll);
                String rsm = trim(p.getProperty("renderSilenceMax", ""));
                if (rsm.length() > 0) {
                    try {
                        cfg.renderSilenceMax = Integer.parseInt(rsm.trim());
                    } catch (Throwable ignored) {
                    }
                }
                // 【修304/305】对手 coremod 补丁器旁路（开关 ＋ 放开档 ＋ 阈值）
                cfg.patcherSilence = readBool(p, "patcherSilence", cfg.patcherSilence);
                cfg.patcherSilenceAll = readBool(p, "patcherSilenceAll", cfg.patcherSilenceAll);
                String psm = trim(p.getProperty("patcherSilenceMax", ""));
                if (psm.length() > 0) {
                    try {
                        cfg.patcherSilenceMax = Integer.parseInt(psm.trim());
                    } catch (Throwable ignored) {
                    }
                }
                // 【车45CZ · 修574】渲染链注入点名（默认开）
                cfg.renderChainAudit = readBool(p, "renderChainAudit", cfg.renderChainAudit);
                cfg.renderChainSeal = readBool(p, "renderChainSeal", cfg.renderChainSeal); // 【车45DH · 修579】
                cfg.jvmtiSelfGuard = readBool(p, "jvmtiSelfGuard", cfg.jvmtiSelfGuard); // 【车45DJ · 修581】
                cfg.ffmFormProbe = readBool(p, "ffmFormProbe", cfg.ffmFormProbe); // 【车45DJ · 修581】
                cfg.bootHeal = readBool(p, "bootHeal", cfg.bootHeal); // 【车45DO · 修585】
                cfg.ffmDowngrade = readBool(p, "ffmDowngrade", cfg.ffmDowngrade); // 【车45DS · 修588】
                cfg.ffmDowngradeEscalate = readBool(p, "ffmDowngradeEscalate", cfg.ffmDowngradeEscalate); // 【车45EA · 修592】
                // 【修308】原版类内的非白名单调用点（coremod 注入痕）⇒ 哑火 ＋ 白名单追加
                cfg.vanillaThirdPartyNeuter = readBool(p, "vanillaThirdPartyNeuter", cfg.vanillaThirdPartyNeuter);
                cfg.callFixOff = readBool(p, "callFixOff", cfg.callFixOff);   // 【CS36】调用点修复总开关
                cfg.antiPurge = readBool(p, "antiPurge", cfg.antiPurge);      // 【CS43】配置防改守卫开关
                // 【修314-B】调用点替换试点（HookBridge 桥）
                cfg.bridgeGuards = readBool(p, "bridgeGuards", cfg.bridgeGuards);
                cfg.bridgePrecheck = readBool(p, "bridgePrecheck", cfg.bridgePrecheck);
                String owe = trim(p.getProperty("ownerWhitelistExtra", ""));
                if (owe.length() > 0) {
                    cfg.ownerWhitelistExtra = owe;
                }
                // 【接手轮 · 2026-10-17】显式写死的对手特征段（下一局开局即生效，不必等它再露面）
                String otk = trim(p.getProperty("opponentTokens", ""));
                if (otk.length() > 0) {
                    for (String s : otk.split("[,;\\s]+")) {
                        if (s.trim().length() >= 4) {
                            OpponentJars.addExplicit(s.trim());
                        }
                    }
                }
                String srt = trim(p.getProperty("structuralTargets", ""));
                if (srt.length() > 0) {
                    for (String s : srt.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.structuralTargets.add(s.trim());
                        }
                    }
                }
                String lf = trim(p.getProperty("logFile", ""));
                if (lf.length() > 0) {
                    cfg.logFile = lf;
                }
                // 第28轮修18：调用点修复规则（逗号会撞描述符，所以用 ~ 分隔多条）
                String cf = p.getProperty("callFixes");
                if (cf != null) {
                    cfg.callFixes.clear();
                    for (String s : cf.split(CALL_FIX_SEPARATOR)) {
                        CallFix fx = CallFix.parse(s);
                        if (fx == null) {
                            if (trim(s).length() > 0) {
                                AgentLog.warn("callFixes 规则无法解析（忽略）：" + trim(s));
                            }
                            continue;
                        }
                        if (!fx.usable()) {
                            AgentLog.warn("callFixes 规则过于宽泛且无法预筛（忽略）：" + fx.describe());
                            continue;
                        }
                        cfg.callFixes.add(fx);
                    }
                }
                // 【修626-CS43】记下"第二套规则块"的起点：interfereRules=false 时要把这一段整体丢弃
                //   （历史缺口：总闸只覆盖第一套块，第二套块照旧追加 ⇒ 总闸等于半个开关）
                interfereTailStart = cfg.callFixes.size();
                // 【第32轮修89】设备配置里若自带 callFixes，会在上面被"重新加载"（clear 后重填）——
                // 这里再兜一次，保证「命令解锁」规则无论配置文件怎么写都会生效。
                if (cfg.blockCommandCancel) {
                    try {
                        CallFix cfx = CallFix.parse("*#net/minecraftforge/event/CommandEvent|setCanceled|*=NEUTER");
                        if (cfx != null && cfx.usable() && !cfg.callFixes.contains(cfx)) {
                            cfg.callFixes.add(cfx);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                // 【修267 主攻】整类封印 InfiniteLoopInterceptor（直行化改写元凶：「检测到死循环」文案精确归属类；
                // 实锤把我方 BaneBytecodeGuard 看门狗轮询循环直行化（位置 174→0）=自伤/防线停摆+低帧候选）。
                // 学修159 restorerSeal 先例：方法体封成恒返回默认值 ⇒ 其 transform/process 全部空转，
                // 再也改写不了任何类的循环（我方+无辜 mod 一同免疫）。无条件兑底（与命令解锁同款，无论配置怎么写都会生效）；
                // 封印返回 null/默认值=无改写语义，其调用方（MixinClassTransformer 同族）按「不变」处理，安全。
                try {
                    if (!cfg.sealClasses.contains("InfiniteLoopInterceptor")) {
                        cfg.sealClasses.add("InfiniteLoopInterceptor");
                    }
                    // 【修273 顺带】外来方法名封杀开启（我方类里的注入方法 m_172993_/callGetFov → 恒返回默认值）
                    cfg.sealForeignNames = true;
                } catch (Throwable ignored) {
                }
                // 【修268 主攻】封印 GL 状态污染链三件套（逆向实锤 CleanRenderer.run()=离屏 256×256 RenderTarget
                // + 中途劫持 projection/viewport（50 倍 PoseStack 缩放）+ 异常分支只恢复一半 ⇒ GL 状态污染 ⇒
                // 后续原版渲染矩阵错乱 = 3D 手持画不出/hotbar 图标错位（「空手+空格」现象的机制层解释）。
                // PerspectiveModelRenderer=污染链调用方（它家剑特效离屏渲染入口）；PaintFramebufferMethodVisitor=
                // 早启 DisplayWindow 插画注入（FCL earlydisplay，主游戏无罪但启动期搅状态，顺带封=启动干净）。
                // 诚实边界：若封后 3D 手持仍未恢复 ⇒ 真凶升位 vanilla/ForeverGameRenderer+ForeverEntityRenderDispatcher
                //（替换原版渲染调度器）⇒ 修269 对它动刀（本车先断污染源，二分定因）。
                String[] renderPolluters268 = {"CleanRenderer", "PerspectiveModelRenderer", "PaintFramebufferMethodVisitor"};
                try {
                    for (String rp268 : renderPolluters268) {
                        if (!cfg.sealClasses.contains(rp268)) {
                            cfg.sealClasses.add(rp268);
                        }
                    }
                } catch (Throwable ignored) {
                }
                // 【修269 主攻】封印渲染调度器掉包执行者 SwapRenderManager（逆向实锤：ModMain 调
                // SwapRenderManager.init()+registerRenderer(IPreSwapR…) ⇒ 反射把 Minecraft.gameRenderer
                // 换成 ForeverGameRenderer（其 render() 委托 EventUtil.gameRenderer$render 钩）⇒ 原版渲染流程
                // 不再驱动 3D 手持/hotbar。封印在类加载 transform 期生效 ⇒ init() 恒返回=掉包根本不发生
                // ⇒ 原版 GameRenderer/EntityRenderDispatcher 留任=3D 手持真恢复（咽喉刀，含内部类 IPreSwapR*）。
                // ⚠️ 不封 EventUtil.gameRenderer$render——封成恒返回=主渲染循环空转=黑屏（诚实边界）。
                String[] renderSwap269 = {"SwapRenderManager", "ReplaceClassTransformer"};
                try {
                    for (String rs269 : renderSwap269) {
                        if (!cfg.sealClasses.contains(rs269)) {
                            cfg.sealClasses.add(rs269);
                        }
                    }
                } catch (Throwable ignored) {
                }
                // 【第32轮修95】白闪抑制：同「命令解锁」一样兜底 —— 无论设备配置里 callFixes 怎么写，这条都在。
                if (cfg.screenFlashGuard) {
                    try {
                        CallFix sfx = CallFix.parse("@third#screenflash|setScreenFlash|*=NEUTER");
                        if (sfx != null && sfx.usable() && !cfg.callFixes.contains(sfx)) {
                            cfg.callFixes.add(sfx);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                // 【第32轮修149】attach / loadAgent 链：同「白闪抑制」一样兜底 —— 无论设备配置里 callFixes 怎么写，这几条都在。
                if (cfg.attachGuard) {
                    try {
                        for (String r : DEFAULT_ATTACH_BLOCKS) {
                            CallFix ax = CallFix.parse(r);
                            if (ax != null && ax.usable() && !cfg.callFixes.contains(ax)) {
                                cfg.callFixes.add(ax);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                // 【第32轮修151】实体表保护判定：同「白闪抑制」一样兜底。
                if (cfg.entityGuardBypass) {
                    try {
                        for (String r : DEFAULT_ENTITYGUARD_BLOCKS) {
                            CallFix eg = CallFix.parse(r);
                            if (eg != null && eg.usable() && !cfg.callFixes.contains(eg)) {
                                cfg.callFixes.add(eg);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
        // 【第32轮修160】永爱“JVMTI 军火库”直呼哑火（restorerSeal 同开关）：
        // 对 com.wzz.api.WzzNative 的“原生危险调用” → NEUTER（不打死它的普通功能调用）。
        if (cfg.restorerSeal) {
            try {
                int added = 0;
                for (String r : DEFAULT_WZZNATIVE_BLOCKS) {
                    CallFix wx = CallFix.parse(r);
                    if (wx == null || !wx.usable()) {
                        continue;
                    }
                    boolean dup = false;
                    for (int i2 = 0; i2 < cfg.callFixes.size(); i2++) {
                        CallFix ex = cfg.callFixes.get(i2);
                        if (ex.ownerPattern.equals(wx.ownerPattern) && ex.methodPattern.equals(wx.methodPattern)
                                && ex.descPattern.equals(wx.descPattern)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        cfg.callFixes.add(wx);
                        added++;
                    }
                }
                if (added > 0) {
                    AgentLog.info("[军火库哑火] 已追加调用点规则：com.wzz.api.WzzNative 危险原生调用 → 哑火（" + added + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修191】对手“伪造死亡+清包”（结构性）：SSUtil.killPlayer → 哑火
        try {
            int added191 = 0;
            // 【车45BZ ·修563】总闸：interfereRules=false ⇒这处（原来无条件追加）也不入列
            for (String r : (cfg.interfereRules ? java.util.Arrays.asList(DEFAULT_FAKEDEATH_BLOCKS) : java.util.Collections.<String>emptyList())) {
                CallFix fx = CallFix.parse(r);
                if (fx == null || !fx.usable()) {
                    continue;
                }
                boolean dup191 = false;
                for (int i191 = 0; i191 < cfg.callFixes.size(); i191++) {
                    CallFix ex191 = cfg.callFixes.get(i191);
                    if (ex191.ownerPattern.equals(fx.ownerPattern) && ex191.methodPattern.equals(fx.methodPattern)
                            && ex191.descPattern.equals(fx.descPattern)) {
                        dup191 = true;
                        break;
                    }
                }
                if (!dup191) {
                    cfg.callFixes.add(fx);
                    added191++;
                }
            }
            if (added191 > 0) {
                AgentLog.info("[伪死防护] 已追加调用点规则：killPlayer/forceHurt/safeEntity/换类工具/内嵌agent面/混沌消音 → 哑火（" + added191 + " 条）");
            }
        } catch (Throwable ignored) {
        }
        // 【第32轮修165】“能拦则拦”：MH循环构造 / 类定义 / 隐藏类直呼 → 拦（原来只记日志）
        if (cfg.reflectGuard) {
            try {
                int added165 = 0;
                for (String r : DEFAULT_HARD_INVOKE_BLOCKS) {
                    CallFix hx = CallFix.parse(r);
                    if (hx == null || !hx.usable()) {
                        continue;
                    }
                    boolean dup165 = false;
                    for (int i165 = 0; i165 < cfg.callFixes.size(); i165++) {
                        CallFix ex = cfg.callFixes.get(i165);
                        if (ex.ownerPattern.equals(hx.ownerPattern) && ex.methodPattern.equals(hx.methodPattern)
                                && ex.descPattern.equals(hx.descPattern)) {
                            dup165 = true;
                            break;
                        }
                    }
                    if (!dup165) {
                        cfg.callFixes.add(hx);
                        added165++;
                    }
                }
                if (added165 > 0) {
                    AgentLog.info("[能拦则拦] 已追加调用点规则：MH循环 / 类定义 / 隐藏类直呼 → 拦（" + added165 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修166】文件护卫：第三方 NIO 删除/移动我方文件 → 拦（改指 HookBridge 包装；按路径选择性判）
        if (cfg.fileGuard) {
            try {
                int added166 = 0;
                for (String r : DEFAULT_FILE_GUARD_BLOCKS) {
                    CallFix fx166 = CallFix.parse(r);
                    if (fx166 == null || !fx166.usable()) {
                        continue;
                    }
                    boolean dup166 = false;
                    for (int i166 = 0; i166 < cfg.callFixes.size(); i166++) {
                        CallFix ex = cfg.callFixes.get(i166);
                        if (ex.ownerPattern.equals(fx166.ownerPattern) && ex.methodPattern.equals(fx166.methodPattern)
                                && ex.descPattern.equals(fx166.descPattern)) {
                            dup166 = true;
                            break;
                        }
                    }
                    if (!dup166) {
                        cfg.callFixes.add(fx166);
                        added166++;
                    }
                }
                if (added166 > 0) {
                    AgentLog.info("[文件护卫] 已追加调用点规则：Files.delete/deleteIfExists/move → 拦（" + added166 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修166】兜底：第三方 removeShutdownHook → 哑火（不许拆我们的关服钩）
        if (cfg.exitGuard) {
            try {
                CallFix rsh = CallFix.parse("@third#java/lang/Runtime|removeShutdownHook|(Ljava/lang/Thread;)Z=NEUTER");
                if (rsh != null && rsh.usable()) {
                    boolean dupR = false;
                    for (int iR = 0; iR < cfg.callFixes.size(); iR++) {
                        CallFix ex = cfg.callFixes.get(iR);
                        if (ex.ownerPattern.equals(rsh.ownerPattern) && ex.methodPattern.equals(rsh.methodPattern)
                                && ex.descPattern.equals(rsh.descPattern)) {
                            dupR = true;
                            break;
                        }
                    }
                    if (!dupR) {
                        cfg.callFixes.add(rsh);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修167】线程池守卫：第三方 Executors.new* / ForkJoinPool.execute|submit|invoke → 哑火（防绕过 threadBlock 的池化线程）
        if (cfg.poolGuard) {
            try {
                int added167 = 0;
                for (String r : DEFAULT_POOL_GUARD_BLOCKS) {
                    CallFix fx167 = CallFix.parse(r);
                    if (fx167 == null || !fx167.usable()) {
                        continue;
                    }
                    boolean dup167 = false;
                    for (int i167 = 0; i167 < cfg.callFixes.size(); i167++) {
                        CallFix ex = cfg.callFixes.get(i167);
                        if (ex.ownerPattern.equals(fx167.ownerPattern) && ex.methodPattern.equals(fx167.methodPattern)
                                && ex.descPattern.equals(fx167.descPattern)) {
                            dup167 = true;
                            break;
                        }
                    }
                    if (!dup167) {
                        cfg.callFixes.add(fx167);
                        added167++;
                    }
                }
                if (added167 > 0) {
                    AgentLog.info("[线程池守卫] 已追加调用点规则：Executors.new* / ForkJoinPool 提交 → 拦（" + added167 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
// 【第32轮修168】仪器面封锁（解析后兜底）：按开关重灌
        if (cfg.instrGuard) {
            try {
                int added168 = 0;
                for (String r : DEFAULT_INSTR_BLOCKS) {
                    CallFix fx168 = CallFix.parse(r);
                    if (fx168 == null || !fx168.usable()) {
                        continue;
                    }
                    boolean dup168 = false;
                    for (int i168 = 0; i168 < cfg.callFixes.size(); i168++) {
                        CallFix ex = cfg.callFixes.get(i168);
                        if (ex.ownerPattern.equals(fx168.ownerPattern) && ex.methodPattern.equals(fx168.methodPattern)
                                && ex.descPattern.equals(fx168.descPattern)) {
                            dup168 = true;
                            break;
                        }
                    }
                    if (!dup168) {
                        cfg.callFixes.add(fx168);
                        added168++;
                    }
                }
                if (added168 > 0) {
                    AgentLog.info("[仪器面封锁] 已追加调用点规则：Instrumentation 变压器/重定义/模块开放 → 拦（" + added168 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修169】远程装载面：第三方 URLClassLoader newInstance / addURL → 哑火（防“下载即加载”）
        if (cfg.guardClassLoader) {
            try {
                int added169 = 0;
                for (String r : DEFAULT_REMOTE_BLOCKS) {
                    CallFix fx169 = CallFix.parse(r);
                    if (fx169 == null || !fx169.usable()) {
                        continue;
                    }
                    boolean dup169 = false;
                    for (int i169 = 0; i169 < cfg.callFixes.size(); i169++) {
                        CallFix ex = cfg.callFixes.get(i169);
                        if (ex.ownerPattern.equals(fx169.ownerPattern) && ex.methodPattern.equals(fx169.methodPattern)
                                && ex.descPattern.equals(fx169.descPattern)) {
                            dup169 = true;
                            break;
                        }
                    }
                    if (!dup169) {
                        cfg.callFixes.add(fx169);
                        added169++;
                    }
                }
                if (added169 > 0) {
                    AgentLog.info("[远程装载] 已追加调用点规则：URLClassLoader newInstance/addURL → 拦（" + added169 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修170】类定义封锁：第三方 defineClass 全形态 → 改指 HookBridge 包装（一律拦）
        if (cfg.defineGuard) {
            try {
                int added170 = 0;
                for (String r : DEFAULT_DEFINE_BLOCKS) {
                    CallFix fx170 = CallFix.parse(r);
                    if (fx170 == null || !fx170.usable()) {
                        continue;
                    }
                    boolean dup170 = false;
                    for (int i170 = 0; i170 < cfg.callFixes.size(); i170++) {
                        CallFix ex = cfg.callFixes.get(i170);
                        if (ex.ownerPattern.equals(fx170.ownerPattern) && ex.methodPattern.equals(fx170.methodPattern)
                                && ex.descPattern.equals(fx170.descPattern)) {
                            dup170 = true;
                            break;
                        }
                    }
                    if (!dup170) {
                        cfg.callFixes.add(fx170);
                        added170++;
                    }
                }
                if (added170 > 0) {
                    AgentLog.info("[类定义封锁] 已追加调用点规则：defineClass → 拦（" + added170 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修168】线程冻结面（解析后兜底）
        if (cfg.threadBlock) {
            try {
                for (String r : DEFAULT_THREAD_FREEZE_BLOCKS) {
                    CallFix tf = CallFix.parse(r);
                    if (tf != null && tf.usable() && !cfg.callFixes.contains(tf)) {
                        cfg.callFixes.add(tf);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
                String dc = trim(p.getProperty("dumpClasses", ""));
                if (dc.length() > 0) {
                    for (String s : dc.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.dumpClasses.add(s.trim());
                        }
                    }
                }
                String dd = trim(p.getProperty("dumpDir", ""));
                if (dd.length() > 0) {
                    cfg.dumpDir = dd;
                }
            } else {
                writeDefault(f);
            }
        } catch (Throwable t) {
            AgentLog.warn("配置读取失败（用默认值）: " + t);
        }
                writeKeyManifest(path);   // 【修626-BJ · 5】写出配置键清单（供 mod 侧校验写入的键名）
        // 【修626-CS43】interfereRules=false ⇒ **第二套「拦/哑火」规则块一并跳过**（补上历史缺口）
        if (!cfg.interfereRules && interfereTailStart >= 0 && cfg.callFixes.size() > interfereTailStart) {
            int dropped43 = cfg.callFixes.size() - interfereTailStart;
            cfg.callFixes.subList(interfereTailStart, cfg.callFixes.size()).clear();
            AgentLog.warn("【车45BY 修562】interfereRules=false ⇒ 第二套「拦/哑火」规则块一并跳过（丢弃 "
                    + dropped43 + " 条）");
        }
        // 【修626-CS36】A/B 总开关：装配完成后统一清空（含内置 DEFAULT_CALL_FIXES）⇒ 真·零调用点修复
        if (cfg.callFixOff) {
            int n36 = cfg.callFixes.size();
            cfg.callFixes.clear();
            AgentLog.warn("[A/B] callFixOff=true ⇒ 调用点修复整层关闭（丢弃 " + n36 + " 条规则，含内置默认）");
        }
        // 【审查 P1-1】告诉 AntiPurge "这是 agent 自己读的"：否则它会把用户刚保存的配置
        //   当成外部篡改、写回旧副本（10-04 事故原样复现）。
        try {
            AntiPurge.noteSelfWrite();
        } catch (Throwable ignored) {
            AgentLog.count("silent:AgentConfig");
        }
return cfg;
    }

    private static void writeDefault(File f) {
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            PrintWriter w = new PrintWriter(new FileWriter(f));
            w.println("# ===== TerminalBane 硬拦截 agent 配置（修改后重启游戏生效） =====");
            w.println("# 总开关");
            w.println("enabled=true");
            w.println("# 追加的对手类前缀（可选；逗号分隔，contains 匹配；默认空 —— 不内置任何对手名单）");
            w.println("extraPrefixes=");
            w.println("learnOpponentJars=true");      // 【审查 P0-3】补进默认模板（原来没有 ⇒ 从没被读）
            w.println("omnimobsHandlerSeal=true");   // 【兼容】封印 omnimobs 的 4 个 LivingEntity handler（防登录崩）
            w.println("opponentJarAllReturn=false");
            w.println("mixinSealNeedsAttribution=true");
            w.println("# 在第三方类里被强制“返回默认值”的方法名（逗号分隔）");
            w.println("sealMethods=" + join(DEFAULT_SEAL_METHODS));
            w.println("# 整类封印：类名 contains 命中时，该类除构造器/静态初始化外全部方法封印（逗号分隔，慎用）");
            w.println("sealClasses=");
            w.println("# 【第32轮修91】结构全返回（默认关）：structuralTargets 命中类里的 void/boolean 方法恒返回（学 AllReturnPatch，收窄版）");
            w.println("allReturnStructural=false");
            w.println("structuralTargets=");
            w.println("# 【修300 · All-return 接线 B 路线】对手「守卫/表对象」自动哑火：判据=第三方来源 × 形状[守卫词+容器词]");
            w.println("#   ⇒ 进「类级封印」管线（非构造方法恒返回默认值）⇒ 对手的 Safe*/Protected*/*Guard* 表天生是**空表**（低风险）");
            w.println("#   关法：tableSilence=false（改完重启）。命中数超 tableSilenceMax ⇒ 只记账不改写（防判据写宽）");
            w.println("tableSilence=false");
            w.println("tableSilenceMax=32");
            w.println("# 【修300】词表可覆盖（逗号分隔；留空=内置默认）。守卫词默认 safe/protect/guard/shield/seal/clone/copy/twin/mirror/backup/fallback");
            w.println("#   容器词默认 map/table/cache/set/list/data/struct/pool/holder/store/...");
            w.println("tableSilenceGuardWords=");
            w.println("tableSilenceBoxWords=");
            w.println("# 【修302】渲染事件回调方法级哑火：第三方类里形参含 Render*Event 的方法（@SubscribeEvent）⇒ 恒返回默认值");
            w.println("#   （对手把假模型画在渲染回调里、不走实体系统 ⇒ 登记闸门/幽灵清除/类型连坐都够不着；默认开）");
            w.println("#   关法：renderSilence=false；renderSilenceAll=true ⇒ 放开“渲染形状词”这层（一律哑火）");
            w.println("renderSilence=true");
            w.println("renderSilenceAll=false");
            w.println("renderSilenceMax=48");
            w.println("# 【修304/305】对手 coremod 补丁器旁路：第三方「纯 ASM 补丁器」类（父链含 ClassVisitor/MethodVisitor）整类旁路");
            w.println("#   ⇒ visit* 返回 null ⇒ ASM 跳过 ⇒ 补丁不插入（拔 mixin / 假活 isAlive+health / 渲染钩 / 服务端钩一并失效）");
            w.println("#   默认只掐高危（扫该类 jar 字节关键词）；关法：patcherSilence=false；patcherSilenceAll=true ⇒ 所有第三方 ASM 补丁器一律旁路");
            w.println("patcherSilence=true");
            w.println("patcherSilenceAll=false");
            w.println("patcherSilenceMax=24");
            w.println("# 【车45CZ · 修574】渲染链注入点名：对 LevelRenderer/GuiGraphics/BossHealthOverlay/EntityRenderDispatcher");
            w.println("#   取运行期真实字节（就绪后、≥120s 一次、每轮只抓 1 个）扫外部引用候选 ⇒ 点名留证；关法：renderChainAudit=false");
            w.println("renderChainAudit=true");
            w.println("# 【车45DH · 修579】渲染链注入封堵：点名命中 token 时按根包安装「目标侧哑火」规则＋主动补课；关法：renderChainSeal=false");
            w.println("renderChainSeal=true");
            w.println("# 【车45DJ · 修581】JVMTI 自保：探针检出异常自动重挂 transformer；FFM 形态审计独立探针；关法：jvmtiSelfGuard=false / ffmFormProbe=false");
            w.println("jvmtiSelfGuard=true");
            w.println("ffmFormProbe=true");
            w.println("# 【车45DO · 修585】BootHeal：检出快速重启/风暴 ⇒ 就绪后重挂 transformer＋写点名范围快照；关法：bootHeal=false");
            w.println("bootHeal=true");
            w.println("# 【车45DS · 修588】FFM 反制降级：在案/点名类 invokeExact/downcall 调用点改名降级；关法：ffmDowngrade=false");
            w.println("ffmDowngrade=false");
            w.println("# 【车45EA · 修592】FFM 反抗升级：降级类被回改/重载 ⇒ 升级整类封印（默认开；关法：ffmDowngradeEscalate=false）");
            w.println("ffmDowngradeEscalate=true");
            w.println("# 【修308】原版类里的「非白名单调用点」＝ coremod 注入痕 ⇒ 原地哑火（堆栈等价；只对 net/minecraft/** 生效）");
            w.println("#   用途：让「主动反注入」也能看见 coremod（老判据只认 Mixin 的 handler$）；关法：vanillaThirdPartyNeuter=false");
            w.println("#   ownerWhitelistExtra：追加白名单（逗号分隔，斜杠形式），万一良性库被误判可自行加白");
            w.println("vanillaThirdPartyNeuter=false");
            w.println("# 【修314-B】调用点替换试点（HookBridge 桥）：被拔 mixin 的关键闸门**上移到调用点**（桥内做条件判断）");
            w.println("#   桥覆盖（修314-B）：EntityLookup.add → HookBridge.tbEntityAdd；ClassInstanceMultiMap.add → HookBridge.tbMultiMapAdd");
            w.println("#   桥覆盖（修315）：addFreshEntity(m_7967_)/m_143334_/EntitySection.m_188346_/EntityTickList.m_156908_/addNewEntityWithoutEvent/m_157538_");
            w.println("#   桥覆盖（修316 · 移除链）：Entity.m_142467_(setRemoved)/PersistentEntitySectionManager.m_157533_(removeEntity)/EntityLookup.m_156822_(remove)");
            w.println("#   桥覆盖（修317 · 实体回调接口点）：LevelCallback.m_141983_（invokeinterface ⇒ 等长 nop nop 改写）");
            w.println("bridgeGuards=true");
            w.println("# 【修319】桥替换预检：证明得了“运行时可解析原方法”才改写调用点（关法=false，回到“先替换 + 三层查找兜”）");
            w.println("bridgePrecheck=true");
            w.println("ownerWhitelistExtra=");
            w.println("# 替换第三方对 System.exit / Runtime.halt / Runtime.exit 的调用（防对方关游戏）");
            w.println("exitGuard=true");
            w.println("# 拦截第三方类发起的 Thread.start");
            w.println("threadBlock=true");
            w.println("# 线程标记");
            w.println("threadMark=true");
            w.println("# 第31轮修53：自动扩大守卫范围（把“来自 mods 目录的类”纳入退出/线程/技术守卫，无需名单）");
            w.println("autoScope=true");
            w.println("# 日志文件");
            w.println("logFile=" + DEFAULT_LOG);
            w.println("# 详细日志（排查时开）");
            w.println("# 【CS43】verbose=true 时：写出 AgentLog.detail 的**明细日志**（默认折叠不写）");
            w.println("verbose=false");
            w.println("# 【第32轮修208】简洁日志：逐类明细折叠为“汇总行”（默认 true；排查设 false 展开明细）");
            w.println("quietRewriteLogs=true");
            w.println("# 【第32轮修213】已加载原生库（.so）审计：枚举 /proc/self/maps + 扫 mods 内嵌原生库（默认开）");
            w.println("injectSweep=true");
            w.println("injectSweepIntervalMs=30000");
            w.println("nativeAudit=true");
            w.println("neutralizeEnemyTransformers=true");
            w.println("nativeAuditIntervalMs=30000");
            w.println("nativeAuditModsScan=true");
            w.println("# 【第32轮修224·紧急】默认 false：FCL 把 libraries/游戏 jar 都放 /storage ⇒ “可写目录”判据会整体误判（曾致闪退）；只在确认有“包名伪装”时才开");
            w.println("originTriple=true");   // 【修626-CC】原来写 false ⇒ 新配置会把"来源三证"防御关掉 ✗
            w.println("# 【第32轮修215】引导域降信任：bootstrap 域出现非框架类 → 列为不信任源，整体按第三方处理");
            w.println("bootstrapDistrust=true");
            w.println("# 【第32轮修215】动态定义审计：LambdaMetafactory / Lookup#defineClass / Unsafe#defineClass → 记来源类");
            w.println("dynamicAudit=true");
            w.println("# 【第32轮修215】Mixin 形态审计：是 Mixin 却不带 handler$（@Overwrite/自研注入）→ 记一条");
            w.println("mixinShape=true");
            w.println("# 【第32轮修216】保活源定向加固：读 mod 写的 terminalbane-lifesources.txt，承载物整体按第三方处理");
            w.println("lifeSourceTargets=true");
            w.println("# 【第32轮修225】方法级断链：把 mod 定位到的“重建动作”按调用点哑火（断它复活链）");
            w.println("lifeSourceMethodCut=true");
            w.println("# 【第32轮修226】总线审计：记录“会调用 EventBus.unregister 的第三方类”（拔线嫌疑人）");
            w.println("busAudit=true");
            w.println("# 【第32轮修217】反探测记账：第三方类含我方标识串（com/terminalbane、tb_game_ready 等）→ 记来源");
            w.println("antiProbe=true");
            w.println("# 【第32轮修219】原生层守卫：审计可写目录/(deleted) 的已加载 .so → 不信任名单（配 tbLoad 拦截 System.load）");
            w.println("nativeGuard=true");
            w.println("# 【第32轮修220】@Overwrite 封堵：是 Mixin 却不带 handler$ → 按注入源根包安装“目标侧（原版/Forge）调用点哑火”");
            w.println("overwriteSeal=true");
            w.println("# 【第32轮修221】安装后主动补课：规则装好就把已加载且引用该注入源的框架类 retransform 一遍（默认 true）");
            w.println("injectRetrofit=true");
            w.println("# 额外可信路径前缀（逗号分隔；默认空）");
            w.println("nativeAuditAllow=");
            w.println("# ——技术拦截（第27轮，界面【硬拦截C/D】页）——");
            w.println("techMaster=true");
            w.println("# 第31轮修46：自动检测模组并自动拦字节码（结构性判据：容器子类 ⇒ 哑火其“阻断判断”）");
            w.println("autoWrapGuard=true");
            w.println("autoWrapLog=true");
            w.println("# 第31轮修51：拦截 Mixin注入（把第三方 handler$* 调用哑火；mixinGuardAllow 里的子串除外）");
            w.println("mixinGuard=true");
            w.println("# 【车45CL ·修566】点名范围（默认 true = 安全侧）：只对 mixinGuardDrillMods（空则自动从 drillTargets 推导）的目标动手");
            w.println("#   true  ⇒ 名单外第三方（内容 mod / 友军）的 handler$ 一律不碰（旧行为会把内容 mod 的渲染链拔掉 ⇒ 物品图标空白）");
            w.println("#   false ⇒ 旧行为：所有第三方 handler$ 一律哑火");
            w.println("mixinGuardOnlyDrill=true");
            w.println("# 【车45CO ·修568】攻击面类机制的通用「点名范围」（默认 true = 只对点名目标动手）");
            w.println("#   管：autoScope（重型守卫）/ bridgeGuards（改写原版调用点）/ modTickSeal（封第三方每 tick 回调）");
            w.println("#       / techMaster（技术拦截：System.load / Runtime.exec / Class.forName / File.delete …）/ neutralizerWatch（封第三方 transformer）");
            w.println("#   false ⇒ 旧行为：对所有第三方动手（共存环境下会误伤内容 mod）");
            w.println("# 【CS47】pipelineReorder=false 时：启动期不抢 transformer 管道末位（排障/自测建议关，防类定义冲突）");
            w.println("pipelineReorder=true");
            w.println("# 【CS46】vanillaHostSeal=true 才允许封印原版宿主类（LivingEntity 等）；默认 false=禁止（防启动崩）");
            w.println("vanillaHostSeal=false");
            w.println("onlyDrillScope=true");
            w.println("# 点名范围内的 modid 段（逗号分隔；空 = 自动从 drillTargets 推导，例：forever_love_sword,mcreator,echoesoflegend）");
            w.println("mixinGuardDrillMods=");
            w.println("# 第31轮修55：调用点哑火遇到“实参槽位过多”会失败 ⇒ 改为直接封印 handler 方法体（恒返回默认值）");
            w.println("mixinSeal=true");
            w.println("# 第31轮修58：封印第三方 mod 的“每 tick 事件回调”（判据=参数类型含 net/minecraftforge/event/TickEvent）");
            w.println("modTickSeal=true");
            w.println("# 注意：这里不要放 minecraft/forge —— 对手的类住在 net.minecraft.<她的包> 下，会被一起放过");
            w.println("modTickSealAllow=terminalbane,tb,fcl");
            w.println("# 第32轮修105：封锁第三方 Unsafe（getUnsafe()/theUnsafe → 哑火；默认关，开启后对之后加载的第三方类生效）");
            w.println("blockThirdPartyUnsafe=false");
            w.println("# 第31轮修60：全量原版补课（retransform 所有已加载的 net.minecraft.* 类，拿到“注入之后”的字节码）");
            w.println("retrofitVanilla=true");
            w.println("retrofitDelayMs=20000");
            w.println("retrofitIntervalMs=60000");
            w.println("retrofitBatch=40");
            w.println("retrofitPauseMs=60");
            w.println("# 注意：必须含 tb（我们自己的处理器形如 handler$zzh000$tb$setPosRaw）");
            w.println("mixinGuardAllow=terminalbane,tb,fcl,forge,minecraft,mio,cpw,fml,spongepowered");
            w.println("# 第31轮修11：反注入 / 字节码还原（缓存基准字节码；被重定义 → 还原）");
            w.println("restoreClasses=true");
            w.println("# 【第32轮修88】自保护：拒绝对 com.terminalbane.*（mod+agent）的重定义/重转换");
            w.println("protectSelf=true");
            w.println("# 【第32轮修89】命令解锁：把「任何人取消 CommandEvent」的调用点哑火（/say 等不再被第三方吞掉）");
            w.println("blockCommandCancel=true");
            w.println("# 【第32轮修95】屏幕白闪抑制：把「任何第三方 ScreenFlash 类对 setScreenFlash 的调用」哑火（全屏白覆盖不再出现）");
            w.println("screenFlashGuard=true");
            w.println("# 【第32轮修159/160】永爱“类还原器/军火库”封印：restore 链入口恒空 + WzzNative 危险直呼哑火");
            w.println("restorerSeal=true");
            w.println("# 【第32轮修161】防篡改/心跳/完整性：守卫降级需界面令牌（tbGuardToken 由 mod 自动带）；心跳 + jar 完整性巡检");
            w.println("transformerHeartbeat=true");
            w.println("heartbeatIntervalMs=3000");
            w.println("integrityAudit=true");
            w.println("# 【第32轮修166】文件护卫：第三方 NIO 删除/移动我方文件 → 拦（Files.delete/deleteIfExists/move）");
            w.println("fileGuard=true");
            w.println("# 【第32轮修167】线程池守卫：第三方 Executors.new* / ForkJoinPool.execute|submit|invoke → 拦（默认开；伤到正常 mod 可设 false）");
            w.println("poolGuard=true");
            w.println("instrGuard=true");
            w.println("# 【第32轮修169】自我基线：我方类被加载期改写 → 还原 jar 原版字节（默认开）");
            w.println("selfBaseline=true");
            w.println("# 【第32轮修170】类定义封锁：第三方 defineClass 全形态 → 拦（默认开）");
            w.println("defineGuard=true");
            w.println("# 【第32轮修173】反侦察审计：第三方引用我方命名空间 → 日志+计数（默认开）");
            w.println("counterIntel=true");
            w.println("guardNative=true");
            w.println("guardJna=true");
            w.println("guardUnsafe=true");
            w.println("guardAsm=true");
            w.println("guardJavassist=true");
            w.println("guardClassLoader=true");
            w.println("guardModLauncher=true");
            w.println("guardMixin=true");
            w.println("# 严格阻断模式（危险项直接拒绝，默认关）");
            w.println("# 【CS42】strictBlock **未接线**：改它不改变任何行为（详见字段注释）");
            w.println("strictBlock=false");
            w.println("# 调用点替换前的 HookBridge 可解析闸门（修5：服务层类必须跳过；默认开，不建议关）");
            w.println("resolveGate=true");
            w.println("# 剑 mod 的 mods 目录（agent 启动时检查这里有没有未禁用的 terminalbane*.jar；没有则整体静默）");
            w.println("modsDir=/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods");
            w.println("# ——第28轮修18：调用点修复（原版类里被对手注入的坏调用）——");
            w.println("# 语法：<类过滤>#<owner>|<方法>|<描述>=<动作>；多条用 ~ 分隔；NEUTER=原地哑火（堆栈等价）");
            w.println("#   类过滤：逗号分隔子串(contains) 或 * ；owner 子串匹配；方法/描述 精确或 *");
            w.println("callFixes=" + join(DEFAULT_CALL_FIXES, CALL_FIX_SEPARATOR));
            w.println("# 【CS36】callFixOff=true 时：调用点修复整层关闭（A/B 用；内置默认规则也一并丢弃）");
            w.println("callFixOff=false");
            w.println("# 调试：dump 这些类(子串,逗号分隔)的原始/改写后字节码到 dumpDir（空=不 dump）");
            w.println("dumpClasses=");
            w.println("dumpDir=/storage/emulated/0/FCL/tb_dump");
            // 【车45ED ·修594】模板补齐：31 个「读有模板无」键中除 tbGuardToken 外的 30 个（值=字段默认）
            w.println("# 【车45ED ·修594】模板补齐（以下键原本只在读取侧存在，现随新文件一并生成）");
            w.println("attachGuard=true");
            w.println("coremodRegistryLog=true");
            w.println("entityGuardBypass=true");
            w.println("heldNsExtra=");
            w.println("heldExempt=false"); // 【修626-R】451 豁免总闸（默认 false=取消）
            w.println("preReadyDefense=true"); // 【修626-U】就绪前防线（默认 true）
            w.println("autoSealInjected=true"); // 【修626-AA】反向点名（默认 true）
            w.println("stripOverridesAuto=true"); // 【修626-AB】D1 自动点名实体类（默认 true）
            w.println("startupPrefixScan=false"); // 【修626-AC】启动期扫 jar（默认关：反向点名已替代）
            w.println("# 【CS43】antiPurge=false 时：不做「配置防改写回」（允许运行中直接改配置并生效；做 A/B 时建议关）");
            w.println("antiPurge=true");
            w.println("fingerprintSeal=false"); // 【修626-AM】按形状指纹追封改名的类
            w.println("fingerprintTokens="); // 【修626-AM】指纹人工种子（方法名，逗号分隔）
            w.println("noRetreatCritical=true"); // 【修626-AM】分级退让：恢复机/容器/实体类绝不退让
            w.println("behaviorSeal=true"); // 【修626-AP】A：行为级追封（不靠名字）
            w.println("preSealVerify=true"); // 【修626-AQ】D：封印前静态校验（防一碰就崩）
            w.println("crashAutoExclude=true"); // 【修626-AS】A：崩溃感知自愈（上次硬终止 ⇒ 不再封印那几个类）
            w.println("crashRecentMax=8"); // 【修626-AS】A：纳入"不再封印"的最近目标个数
            w.println("noSealTtlHours=24"); // 【修626-AT】1：不再封印的时效（小时）
            w.println("noSealStrikes=2"); // 【修626-AT】1：连续崩几次才永久免封
            w.println("trustPublicFlags=false"); // 【修626-AY F2】是否信任公开目录的 disarm/noseal（默认否）
            w.println("jarPreflight=true"); // 【修626-BB】开箱自检：点名读不出 mods.toml 的 jar
            w.println("# 【修626-BC】永不触碰名单（追加；内置已含 com/electronwill/ net/minecraftforge/ cpw/mods/ org/spongepowered/ java/ 等）");
            w.println("neverTouch=");
            w.println("neverTouchDefault=true");
            w.println("logMaxLines=3000"); // 【修626-BE】一局日志行数上限（防刷屏）
            w.println("safeMode=false"); // 【修626-BI】安全模式：只记录不干预（进不了游戏时打开它）
            w.println("proposeOnly=true"); // 【修626-BJ】默认提议制：自动判据只提议、由界面批准
            w.println("refSealOpponents=false"); // 【修626-CI】默认不解禁引用封印（封了对方拿 null 会崩游戏）
            w.println("autoSealNeedsApproval=true"); // 【修626-CS】反向点名等自动封印路径也走提议制（写 false 恢复"学到即封"）
            w.println("stripOverrides=net/minecraft/FantasyBoundary/entity/yukari/Yukari"); // 【修626-W D1】要剥死亡链覆写的类
            w.println("hiddenAudit=true");
            w.println("hiddenClassLog=true");
            w.println("indexTtlMs=5000");
            w.println("indyCallsiteLog=true");
            w.println("indyHardSeal=false");
            w.println("interceptWhile=true");
            w.println("interfereRules=true");
            w.println("lambdaSentinel=true");
            w.println("lateSweep=true");
            w.println("manualEditTrust=true");
            w.println("neutralizerWatch=true");
            w.println("pseudoInstrSeal=true");
            w.println("rebuildSilence=false");
            w.println("rebuildSilenceOnlyDrill=false");
            w.println("reflectGuard=true");
            w.println("reflectNames=");
            w.println("retrofitFullScan=false");
            w.println("retrofitReadyTimeoutMs=600000");
            w.println("retrofitRequireWorld=true");
            w.println("sealEmergencyRewrite=true");
            w.println("sealTargets=");
            w.println("vanillaRefAudit=true");
            w.println("watchBatch=4");
            w.println("watchForceEvery=10");
            w.println("watchIntervalMs=120000");
            w.println("watchSettleMs=15000");
            w.close();
        } catch (Throwable ignored) {
            // 配置写不出来也不影响 agent 用内置默认值运行
        }
    }

    private static final String DEFAULT_LOG = "/storage/emulated/0/FCL/terminalbane-agent.log";

    private static String join(String[] arr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(arr[i]);
        }
        return sb.toString();
    }

    private static String join(String[] arr, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) {
                sb.append(sep);
            }
            sb.append(arr[i]);
        }
        return sb.toString();
    }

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
        List<CallFix> out = new ArrayList<CallFix>();
        if (callFixes.isEmpty()) {
            return out;
        }
        for (int i = 0; i < callFixes.size(); i++) {
            CallFix fx = callFixes.get(i);
            if (!fx.matchesClass(classSlashLower)) {
                continue;
            }
            String pf = fx.prefilterPattern();
            if (pf != null && !containsAscii(buf, pf)) {
                continue;
            }
            out.add(fx);
        }
        return out;
    }

    /** 第28轮修18：给“**非对手类**（只命中调用点规则，例如原版 ItemStack）”用的轻量视图 ——
     * 只保留 callFixes，**关掉全部对手守卫（exit/线程/技术审计）与全部方法封印**，
     * 免得“顺手”把原版类里同名的方法也封了。 */
    /** 【修273】外来方法封杀视图（静态工厂）：只带 sealForeignNames 的最小视图 ——
     *  我方类铁壁 fetch 失败时兜底封杀注入方法（m_172993_/callGetFov 家族）。 */
    public static AgentConfig foreignGuardView() {
        // 【接手轮 · 复核 P2-5】本视图是**常量**（只设两个开关，其余全字段默认）⇒ 直接单例缓存。
        //   ⚠️ 只读约定：调用方（BytecodeEditor.process）不得修改它。
        if (FOREIGN_GUARD_VIEW != null) {
            return FOREIGN_GUARD_VIEW;
        }
        AgentConfig v = new AgentConfig();
        v.enabled = true;
        v.sealForeignNames = true;
        FOREIGN_GUARD_VIEW = v;
        return v;
    }

    /** 【接手轮 · 复核 P2-5】常量视图的单例（见 foreignGuardView）。 */
    private static volatile AgentConfig FOREIGN_GUARD_VIEW;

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
    private static volatile AgentConfig VIEW_SRC_THREAD;
    private static volatile AgentConfig VIEW_SRC_CALLFIX;
    private static volatile AgentConfig VIEW_THREAD;
    private static volatile AgentConfig VIEW_CALLFIX;

    public AgentConfig threadOnlyView() {
        if (VIEW_SRC_THREAD == this && VIEW_THREAD != null) {
            return VIEW_THREAD;
        }
        AgentConfig v = new AgentConfig();
        v.enabled = true;
        v.exitGuard = false;
        v.threadBlock = this.threadBlock;
        v.threadMark = this.threadMark;
        v.strictBlock = false;
        v.resolveGate = this.resolveGate;
        v.verbose = this.verbose;
        v.quietRewriteLogs = this.quietRewriteLogs;
        v.injectSweep = this.injectSweep;
        v.injectSweepIntervalMs = this.injectSweepIntervalMs;
        v.nativeAudit = this.nativeAudit;
        v.nativeAuditIntervalMs = this.nativeAuditIntervalMs;
        v.nativeAuditModsScan = this.nativeAuditModsScan;
        v.nativeAuditAllow = this.nativeAuditAllow;
        v.logFile = this.logFile;
        v.dumpDir = this.dumpDir;
        v.callFixes.addAll(this.callFixes);
        v.dumpClasses.addAll(this.dumpClasses);
        // 【修626-P · 2026-10-11】★关键修复★把**前缀式**封印规则（例如 `yukari$*`）也带进轻量视图。
        //   为什么必须带：对手的取消逻辑是用 Mixin 注入**原版类**的（实证：`yukari$preventHurt` 住在
        //   net/minecraft/world/entity/LivingEntity），而原版类走的正是这条轻量路径 ——
        //   不带 ⇒ 轻量视图 sealMethods 恒为空 ⇒ 封印全部空转（这就是"没杀死八云云紫"的真因）。
        //   只带 `尾部*` 的条目、不带精确名，保持"不误封原版类里同名方法"的原意。
        try {
            for (String s626p : this.sealMethods) {
                if (s626p != null && s626p.endsWith("*")) {
                    v.sealMethods.add(s626p);
                }
            }
        } catch (Throwable ignored) {
        }
        v.mixinGuard = this.mixinGuard;
        v.mixinSeal = this.mixinSeal;
        v.mixinGuardAllow = this.mixinGuardAllow;
        v.mixinGuardOnlyDrill = this.mixinGuardOnlyDrill;
        v.mixinGuardDrillMods = this.mixinGuardDrillMods;
        v.onlyDrillScope = this.onlyDrillScope;
        v.readyFlagFile = this.readyFlagFile;
        v.watchSettleMs = this.watchSettleMs;
        v.watchIntervalMs = this.watchIntervalMs;
        v.watchForceEvery = this.watchForceEvery;
        v.indexTtlMs = this.indexTtlMs;
        v.retrofitFullScan = this.retrofitFullScan;
        v.watchBatch = this.watchBatch;
        v.autoWrapLog = this.autoWrapLog;
        VIEW_THREAD = v;               // 【接手轮 · 复核 P2-5】缓存（只读视图）
        VIEW_SRC_THREAD = this;        // 依据实例：load() 换新实例 ⇒ 自动失效
        // 【审查 P1-4】★策略/名单/闸门字段必须按原值复制★：这两个视图会被用来处理"原版类"，
        //   原来它们没复制这些字段 ⇒ `sealClasses` 点名不生效、`vanillaHostSeal`/归属校验失真、
        //   学到的 `structuralTargets` 在轻量路径上**完全不生效**（"全返回=0 条"的一个来源）。
        v.vanillaHostSeal = this.vanillaHostSeal;
        v.mixinSealNeedsAttribution = this.mixinSealNeedsAttribution;
        v.mixinSeal = this.mixinSeal;
        v.mixinGuard = this.mixinGuard;
        v.allReturnStructural = this.allReturnStructural;
        v.allReturnStructuralExplicit = this.allReturnStructuralExplicit;
        v.learnOpponentJars = this.learnOpponentJars;
        v.opponentJarAllReturn = this.opponentJarAllReturn;
        v.sealClasses.clear();
        v.sealClasses.addAll(this.sealClasses);
        v.sealTargets.clear();
        v.sealTargets.addAll(this.sealTargets);
        v.sealMethods.clear();
        v.sealMethods.addAll(this.sealMethods);
        v.structuralTargets.clear();
        v.structuralTargets.addAll(this.structuralTargets);
        v.refSealOpponents = this.refSealOpponents;
        return v;
    }

    public AgentConfig callFixOnlyView() {
        if (VIEW_SRC_CALLFIX == this && VIEW_CALLFIX != null) {
            return VIEW_CALLFIX;       // 【接手轮 · 复核 P2-5】同上（按实例缓存、只读）
        }
        AgentConfig v = new AgentConfig();
        v.enabled = true;
        v.exitGuard = false;
        v.threadBlock = false;
        v.threadMark = false;
        v.techMaster = false;
        v.strictBlock = false;
        v.resolveGate = this.resolveGate;
        v.verbose = this.verbose;
        v.quietRewriteLogs = this.quietRewriteLogs;
        v.injectSweep = this.injectSweep;
        v.injectSweepIntervalMs = this.injectSweepIntervalMs;
        v.nativeAudit = this.nativeAudit;
        v.nativeAuditIntervalMs = this.nativeAuditIntervalMs;
        v.nativeAuditModsScan = this.nativeAuditModsScan;
        v.nativeAuditAllow = this.nativeAuditAllow;
        v.logFile = this.logFile;
        v.dumpDir = this.dumpDir;
        v.callFixes.addAll(this.callFixes);
        v.dumpClasses.addAll(this.dumpClasses);
        // 【修626-P · 2026-10-11】★关键修复★把**前缀式**封印规则（例如 `yukari$*`）也带进轻量视图。
        //   为什么必须带：对手的取消逻辑是用 Mixin 注入**原版类**的（实证：`yukari$preventHurt` 住在
        //   net/minecraft/world/entity/LivingEntity），而原版类走的正是这条轻量路径 ——
        //   不带 ⇒ 轻量视图 sealMethods 恒为空 ⇒ 封印全部空转（这就是"没杀死八云云紫"的真因）。
        //   只带 `尾部*` 的条目、不带精确名，保持"不误封原版类里同名方法"的原意。
        try {
            for (String s626p : this.sealMethods) {
                if (s626p != null && s626p.endsWith("*")) {
                    v.sealMethods.add(s626p);
                }
            }
        } catch (Throwable ignored) {
        }
        // 第31轮修55：Mixin 拦截/封印属于“通用安全项”，**轻量视图也要保留**
        //（她的 handler 住在原版类里，而原版类走的正是这条轻量路径）
        v.mixinGuard = this.mixinGuard;
        v.mixinSeal = this.mixinSeal;
        v.mixinGuardAllow = this.mixinGuardAllow;
        // 【车45CL ·修566】点名范围也要进轻量视图（原版类走的正是这条路径）
        v.mixinGuardOnlyDrill = this.mixinGuardOnlyDrill;
        v.mixinGuardDrillMods = this.mixinGuardDrillMods;
        // 【车45CO ·修568】攻击面机制的通用点名范围也进轻量视图（原版类走这条路径）
        v.onlyDrillScope = this.onlyDrillScope;
        v.readyFlagFile = this.readyFlagFile;
        v.watchSettleMs = this.watchSettleMs;
        v.watchIntervalMs = this.watchIntervalMs;
        v.watchForceEvery = this.watchForceEvery;
        v.indexTtlMs = this.indexTtlMs;
        v.retrofitFullScan = this.retrofitFullScan;
        v.watchBatch = this.watchBatch;
        v.autoWrapLog = this.autoWrapLog;
        // 【审查 P1-4】★策略/名单/闸门字段必须按原值复制★：这两个视图会被用来处理"原版类"，
        //   原来它们没复制这些字段 ⇒ `sealClasses` 点名不生效、`vanillaHostSeal`/归属校验失真、
        //   学到的 `structuralTargets` 在轻量路径上**完全不生效**（"全返回=0 条"的一个来源）。
        v.vanillaHostSeal = this.vanillaHostSeal;
        v.mixinSealNeedsAttribution = this.mixinSealNeedsAttribution;
        v.mixinSeal = this.mixinSeal;
        v.mixinGuard = this.mixinGuard;
        v.allReturnStructural = this.allReturnStructural;
        v.allReturnStructuralExplicit = this.allReturnStructuralExplicit;
        v.learnOpponentJars = this.learnOpponentJars;
        v.opponentJarAllReturn = this.opponentJarAllReturn;
        v.sealClasses.clear();
        v.sealClasses.addAll(this.sealClasses);
        v.sealTargets.clear();
        v.sealTargets.addAll(this.sealTargets);
        v.sealMethods.clear();
        v.sealMethods.addAll(this.sealMethods);
        v.structuralTargets.clear();
        v.structuralTargets.addAll(this.structuralTargets);
        v.refSealOpponents = this.refSealOpponents;
        VIEW_CALLFIX = v;              // 【审查 P1-7】与 thread 视图分开缓存
        VIEW_SRC_CALLFIX = this;
        return v;
    }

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

    private static boolean readBool(Properties p, String key, boolean def) {
        try {
            String v = p.getProperty(key);
            if (v == null) {
                return def;
            }
            // 【车45BM ·修556】严格解析：只认 true/false。
            //  原来用 Boolean.parseBoolean ⇒ 任何垃圾值（1 / yes / on / 空）都被当 **false** ＝静默降级
            //（配合 manualEditTrust=true 就等于“写错一个字母就把守卫关了”）。现在：非法值保留默认并留证。
            // 【车45BW ·修561】★先剥行尾内联注释★：`.properties` 规范里**行中 `#` 不是注释**（只有行首才是），
            //  所以 `renderSilence=false  # 【车45BR…】` 会被修556 判为非法 ⇒ 回退**默认 true**
            //  ⇒ 45BE/45BH/45BR 三轮“关掉”的开关在实机里全部失效（实机铁证：台账写着
            //  `tableSilence=true renderSilence=true patcherSilence=true`，而文件里写的是 false）。
            String t = stripComment(v);
            if ("true".equalsIgnoreCase(t)) {
                return true;
            }
            if ("false".equalsIgnoreCase(t)) {
                return false;
            }
            if (!t.isEmpty()) {
                AgentLog.warn("[配置审计] 键 " + key + " 的值不是 true/false（=\"" + t
                        + "\"）⇒ 已忽略，沿用默认 " + def + "（防止错值被当成降级）");
            }
            return def;
        } catch (Throwable t) {
            return def;
        }
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /** 第31轮修60：读 int（缺省/非法时用 def）。【车45BW ·修561】同样先剥行尾注释。 */
    private static int readInt(Properties p, String key, int def) {
        try {
            String v = p.getProperty(key);
            return v == null ? def : Integer.parseInt(stripComment(v));
        } catch (Throwable t) {
            return def;
        }
    }

    /** 第31轮修60：读 long（缺省/非法时用 def）。【车45BW ·修561】同样先剥行尾注释。 */
    private static long readLong(Properties p, String key, long def) {
        try {
            String v = p.getProperty(key);
            return v == null ? def : Long.parseLong(stripComment(v));
        } catch (Throwable t) {
            return def;
        }
    }

    /**
     * 【车45BW ·修561】剥掉行尾内联注释：{@code key=false  # 说明} ⇒ {@code "false"}。
     * <p>为什么必须做：`.properties` 规范里**行中 `#` 不是注释**（只有行首才是），所以修556 的严格解析
     * 会把 {@code "false # 【车45BR…】"} 判为非法并**回退默认 true** ⇒ 45BE/45BH/45BR 三轮“关掉”的
     * 开关在实机里全部失效（实机铁证：台账 {@code tableSilence=true renderSilence=true patcherSilence=true}
     * 与文件里的 false 自相矛盾）。剥注释后严格性保留（仍只认 true/false）。
     */
    private static String stripComment(String v) {
        if (v == null) {
            return "";
        }
        int h = v.indexOf('#');
        if (h >= 0) {
            v = v.substring(0, h);
        }
        return v.trim();
    }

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
    private static void sanitizeConfigFile(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.isFile()) {
                return;
            }
            java.util.List<String> out = new java.util.ArrayList<String>();
            boolean changed = false;
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                String orig = line;
                int eq = line.indexOf('=');
                if (eq > 0) {
                    String k = line.substring(0, eq).trim();
                    String rest = line.substring(eq + 1);
                    // 【2026-10-21 · 评审 P1-3】只把“空白后的 #”当行内注释：
                    //   Java Properties 不认行内注释（整段都会进 value），列表键（heldNsExtra 等）
                    //   因此把中文注释粘成了最后一个 token。这里对**所有键**剥离，不再只限 scalar。
                    int h = -1;
                    for (int ci = 0; ci < rest.length(); ci++) {
                        if (rest.charAt(ci) == '#' && (ci == 0 || Character.isWhitespace(rest.charAt(ci - 1)))) {
                            h = ci;
                            break;
                        }
                    }
                    if (h >= 0 && k.matches("[A-Za-z][A-Za-z0-9_.-]*")) {
                        String val = rest.substring(0, h).trim();
                        String cm = rest.substring(h + 1).trim();
                        boolean scalar = val.isEmpty() || val.matches("(?i)true|false")
                                || val.matches("-?[0-9]+(\\.[0-9]+)?");
                        if (!scalar && !val.isEmpty()) {
                            // 列表/字符串值：把注释移到下一行，值本身原样保留（不拆粘连的 k=v）。
                            out.add(k + "=" + val);
                            if (cm.length() > 0) {
                                out.add("# " + cm);
                            }
                            changed = true;
                            continue;
                        }
                        if (scalar) {
                            // 粘连修复：注释里若又冒出 `另一个键=…`，切出来继续当值行
                            java.util.regex.Matcher m = java.util.regex.Pattern
                                    .compile("^(.*?)([A-Za-z][A-Za-z0-9_]{2,})=(.*)$").matcher(cm);
                            String head = "";
                            String k2 = null;
                            String tail = "";
                            if (m.matches()) {
                                head = m.group(1).trim();
                                k2 = m.group(2);
                                tail = m.group(3);
                            }
                            if (head.length() > 0) {
                                out.add("# " + head);
                            }
                            if (cm.length() > 0 && head.length() == 0) {
                                out.add("# " + cm);
                            }
                            out.add(k + "=" + val);
                            // 【审查 P2-14】只有"注释前面没有正文、且尾部没有第二个注释"才当作粘连修复；
                            //   否则 `enabled=true # 说明里提到 manualEditTrust=true` 会被提升成真键。
                            if (k2 != null && head.length() == 0) {
                                int h2 = tail.indexOf('#');
                                String v2 = h2 >= 0 ? tail.substring(0, h2).trim() : tail.trim();
                                String c2 = h2 >= 0 ? tail.substring(h2 + 1).trim() : "";
                                if (c2.length() > 0) {
                                    out.add("# " + c2);
                                }
                                out.add(k2 + "=" + v2);
                            }
                            changed = true;
                            continue;
                        }
                    }
                }
                out.add(orig);
            }
            r.close();
            if (changed) {
                java.io.File tmp = new java.io.File(path + ".tmp");
                java.io.PrintWriter w = new java.io.PrintWriter(
                        new java.io.OutputStreamWriter(new java.io.FileOutputStream(tmp), "UTF-8"));
                for (String s : out) {
                    w.println(s);
                }
                w.flush();
                w.close();
                java.nio.file.Files.move(tmp.toPath(), f.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                AgentLog.warn("[配置自救·修561] 已把「值后跟注释」的行规范成独立注释行（" + out.size()
                        + " 行）⇒ 之前被严格解析误判为非法、被回退成默认 true 的开关，现已按文件真值生效");
            }
        } catch (Throwable t) {
            AgentLog.warn("[配置自救·修561] 跳过（" + t + "）");
        }
    }

    /** 【修626-BJ · 5】把"本 agent 认识的所有键"写成清单，供 mod 侧校验（防止把键名写错 ⇒ 静默无效）。 */
    static void writeKeyManifest(String cfgPath) {
        try {
            java.io.File f = new java.io.File(cfgPath);
            if (!f.isFile()) {
                return;
            }
            java.util.TreeSet<String> keys = new java.util.TreeSet<String>();
            for (String ln : java.nio.file.Files.readAllLines(f.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                String t = ln == null ? "" : ln.trim();
                if (t.length() == 0 || t.startsWith("#") || t.startsWith("//")) {
                    continue;
                }
                int e = t.indexOf('=');
                if (e > 0) {
                    keys.add(t.substring(0, e).trim());
                }
            }
            java.io.File out = new java.io.File(StateDir.dir(), "terminalbane-agent-keys.txt");
            StringBuilder sb = new StringBuilder();
            sb.append("# 本 agent 认识的配置键（每行一个）—— 由 agent 自动生成于 ")
                    .append(new java.util.Date()).append('\n');
            for (String k : keys) {
                sb.append(k).append('\n');
            }
            java.nio.file.Files.write(out.toPath(),
                    sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }
}
