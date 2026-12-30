# 回响物语（EchoesOFLegendRebuild）对照 + PlayerArgGuard 设计评审

日期：2026-12-24 · 评审：coverage-analyst（task-9）· 只读分析，未改生产源码
参考：
- 回响源码：`EchoesOFLegendRebuild-源码-20261224/echoes-of-legend`（GitHub gihuben/EchoesOFLegendRebuild，commit 939c9e5，1.0.0）；2.0.0 反编译与上一轮审计见 `审计-回响源码补充-20261224.md`、`对比-回响物语-拦截手段-20261224.md`。
- 我方现状：`交接-新对话-20261224-第二轮-拦截全返回混沌.md`（round2 已装机：agent 5d05aed0…、mod 3b91ad40…）。

---

## 0. 一句话结论

- **回响没有“按参数保护玩家”这一层**：它对第三方的默认手段是**整类软空壳/全返回**（不分参数、默认全局）＋ **事件 handler 跳过**（EventGate）＋ **对原版关键点的 Mixin 守卫**（Player.attack / Entity.remove / EntityLookup.add / ServerLevel.addFreshEntity / handleInteract，内部调 `EchoDefenseHandler.isProtected(player)`）。它的 `argAudit` 审的是 **javaagent 启动参数**，不是方法参数；`EchoGuardTransformer` 里没有任何 Player 参数判定。
- **PlayerArgGuard 是回响没有的“按调用参数、按受保护玩家、按方法”的细粒度刀**，补的是“第三方 mod 方法直接拿保护玩家当参数（攻击/伤害/移除/选目标）”的面；但**它天生覆盖不到**：事件对象里带玩家（无 Player 形参）、`this` 是玩家、把玩家存进字段/全局/ThreadLocal、集合/数组/Object 形参、Vanilla/框架类里的方法、动态代理/隐藏类，以及非直接调用的后续异步动作。
- 建议：**先只读审计（audit-only）一局**，再按“void/boolean/数值返回 + 玩家类形参 + 服务端 + 非 getter/非注册/非序列化/非渲染”白名单放量；引用类型默认返回 null 的风险高（NPE/破坏 mod 状态），v1 不放或只放安全空值。**必须保留击杀开关**，并把“受保护玩家”判据、类加载器可见性、HookBridge 初始化、帧计算、与剥离/外来 CFT 的顺序处理干净。
- 回响真正值得“对等/借鉴”的是**原版关键点 Mixin 守卫**与 **Mixin 引擎层先手**；PlayerArgGuard 应与这两者互补，而不是替代它们。

---

## 1. 回响 vs TerminalBane（round2）总表

| 层面 | Echoes（源码/反编译） | TerminalBane（round2 实机） | 差异/可借鉴 |
|---|---|---|---|
| 进入时点 | FMLCorePlugin/ModLauncher 服务 + premain/JNA 早挂 + ITRANSFORMER + 原生 CFLH（Windows） | 外部 `-javaagent` premain + JVMTI CFLH（Mixin 之后拿最终字节）+ agent 内联/重转换补正 | 回响先手能限制 Mixin；我方优势是最后字节+内联；风险是后挂 CFT（Pig2/SuperSteve）排后 |
| 原版方法语义 | 方法头守卫 + `injectGuard`，按“返回默认”直接改变原版方法；Mixin 重复兜底 | 字段读写桥、`KillStateTable`、读锁/写锁、死亡/移除状态机、`SuperCalls` 直调父类 | 回响“改方法头”，我方“改状态+读写面”；两边都补原版关键点 |
| 第三方类 | 默认非白名单整类 `softBlank`/`allreturn`（类级、全局；含 clinit 包 catch、注册 Supplier/纯计算 helper 保留） | 默认点名/结构判据；round2 有自动全返回 + `CollectionGuard` 排除集合/迭代器 + `RenderAudit` 混合类不摘 + `CftShield` 对第三方 CFT 加载期方法级封 | 回响更粗暴（Pig2 就是被类级压平打坏的）；我方需继续收窄自动面，避免“全返回副作用” |
| CFT/Instrumentation 对抗 | 静态扫描非白名单类的 `Instrumentation` 字段/CFT 容器并替换（`cutEnemyTransformersAndAgents`）；周期清 CFT；FinalSayGate 还原自身 | round2：`CftShield`（任何第三方 CFT/Instrumentation 载体/agent 入口方法级封，不整类）＋`ForeignCftDefense`（遍历外来 Instrumentation 的 TransformerManager 摘 CFT）＋句柄隐藏 | 我方已对等；**但外来 Instrumentation 必须能枚举到**；LIVE_FOREIGN>0 时仍会被压 |
| Mixin 引擎 | `MixinApplicatorStandard.applyMixin` 白名单跳过第三方 Mixin + 配置空壳（`MixinConfigShell`）——**引擎层先手** | `MixinEngineShield`（可选/多 javaagent 下跳过）；`mixinGuard` 事后抹 `handler$` 调用 | **我方仍缺引擎层先手**；设备多 agent 时不要把强制盾当默认 |
| 事件总线 | 剥第三方对 `EVENT_BUS` 的 PUTSTATIC + 可吞总线 | 保真总线写回、`BusGuard` 250ms 自愈、按住自愈；round2 前实测被 chaoswither 换 496 次/摘监听 1085 次 | 回响让对手事件整体失效（更狠）；我方要减少事件被换/被摘窗口，并**不把事件当唯一防线** |
| 玩家保护 | `EchoDefenseHandler.isProtected(player)`；Mixin 守 Player.attack、Entity.remove、EntityLookup.add、ServerLevel.addFreshEntity、ServerGamePacketListenerImpl.handleInteract、DeathScreen 等；读层 `readChannelShield` 让 getHealth/isAlive 伪值 | `BaneGuard.protectedNow`/`DeathGuard.isProtectedPlayer`/`HolderWard`；读锁 + 写锁 + 状态表；事件/攻击准入；**无“参数=保护玩家”的第三方方法守卫** | **PlayerArgGuard 是新增面**；回响的“原版 choke-point Mixin 优先保护”值得对等（覆盖面更全、不会误伤第三方 API） |
| 对手基础设施 | 杀线程（stop+suspend）、清服务、改配置、排除第三方 mod 发现 | 不杀线程/不删服务；`CftShield` 方法级封、`HostileMethodShield`；`ThreadGuard` 白名单 | 回响更主动；我方守稳即可；注意其线程杀/服务排除若同局会攻击我方 |
| 原生层 | Windows：JVMTI 锁表/GDI/LdrLoadDll/看门狗 | Android aarch64：CFLH 计数、native pin（本轮实测 pin 对已加载类惰性、无 retransform 事件） | 平台不同；Android 侧 native pin 只作兜底，不能当主动防线 |
| 自保/证据 | FinalSayGate 基线、BytecodeVerifier、自愈、重启 | `ByteSelfProof`/`SealVerify`/`SealReassert`/`SealGate`/`ConfigGuard`、`CftShield` 自证、`ForeignCftDefense` 计数 | 我方偏“自愈/举证”；回响偏“还原/重启”；回响的“自还原 CFT 优先封”值得记住 |

### 1.1 回响“有没有参数级玩家守卫”？

**没有。** 证据：
- `EchoGuardTransformer.java` 中没有 Player/Entity 参数判定；它只在方法体层面 `softBlank`/`allreturn`（类级替换/转发父类）。
- `EchoAgent.argAudit` 在 `EchoAgent.auditAgentArgs()` 中读取的是 **JVM/agent 启动参数**（`sun.java.command` 等），不是 Java 方法参数；开关名 `echoxy.agent.argaudit`。
- `EchoDefenseHandler.isProtected(Player)`/`EchoClientDefense.clientProtected` 只被 `com.echoxy.mixin.EchoGuard*`（Player.attack、Entity.remove、EntityLookup.add、ServerLevel.addFreshEntity、handleInteract、DeathScreen、GUI/手部渲染等）与 `EchoesClientRenderEvents` 调用；没有“第三方方法开头检查参数”的代码。
- `EchoGuardTransformer` 的 `EchoFieldProtect` 只剥对手对 `Entity.removalReason`、`MinecraftForge.EVENT_BUS` 的写入；`purgeForeignTransformers` 物理摘第三方 CFT。

**含义**：PlayerArgGuard 若落地，是相对回响的**新增优势**（更细、可保留第三方正常功能），但不能替代回响已有的“原版 choke-point 守卫”。

---

## 2. PlayerArgGuard 设计评审

### 2.1 计划语义（按任务描述）

对**所有第三方 mod 类**的方法，若形参含 `Entity/LivingEntity/Player` 类型，入口调用 `HookBridge.tbPlayerArgBlocked(arg)`；若该参数是“受保护玩家”，则**直接返回默认值**。排除：render/GUI、registration/registry、NBT/FriendlyByteBuf/syncher/network 序列化、getters、构造器、abstract/native/bridge 等。

### 2.2 能覆盖什么（正向）

- 形参直接是 `Entity`/`LivingEntity`/`Player`/`ServerPlayer`/`LocalPlayer`（含其子类，按继承链判断）——无论参数在位置 0/1/…、静态/实例、重载、是否可变参数（可变参数是数组，见缺口）。
- 反射调用（`Method.invoke`）、`MethodHandle`、lambda 捕获后**以参数形式**传入的方法——只要进入被插桩的声明方法，入口检查就生效。
- 第三方接口默认方法（若其方法体在第三方接口上）与其实现类（各自插入）。
- 捕获玩家的 lambda 合成方法：`lambda$...` 的参数含捕获的 Player 时，插桩可拦住；方法引用（`X::method`）直接调用目标方法，目标方法入口仍会拦。
- 静态方法/工具方法（非注册/非 getter/非序列化）只要参数是玩家类型。

### 2.3 覆盖不到（必须写进设计边界）

1. **事件处理器**：绝大多数第三方攻击/伤害/取消逻辑在 `@SubscribeEvent` 方法中，形参是 Event 对象，玩家在 event 字段里 → PlayerArgGuard 完全不触发。需要 `tbPlayerEventBlocked(event)`（反射提取 getPlayer/getEntity）或回响式原版 choke-point Mixin 兜底。
2. **接收者 this**：若第三方方法把玩家当 `this`（自定义 Player 子类、Mixin 注入到 Player 的方法），不触发。v1 不建议对 `this` 做守卫：SuperSteve 的 Safe*/Death* 假玩家会误伤；且混入 Player 的方法在框架类中本来不在“第三方类”扫描范围。
3. **玩家来源不是形参**：`Minecraft.getInstance().player`、`level.players()`、`server.getPlayerList()`、UUID/名字查表、字段 `target`、ThreadLocal、静态缓存、网络包里的 int id 等 → 不触发。boss 已把目标存入字段后，后续 AI 方法无 Player 形参，守卫无效。
4. **集合/数组/Object/泛型擦除**：`List<Player>`、`Player[]`、`Player...`（`[LPlayer;`）、`Object`、无界泛型 `T`、`Optional<Player>` → 不匹配（v1 记账为 gap；不建议在桥里反射遍历集合，代价与误伤大）。
5. **外层包装**：`Consumer<Player>`、`Function<Player,?>` 之类函数式对象作为参数（不是 Player 本身）→ 不匹配；但被传入的 lambda/方法引用最终会进入某个被守卫的声明方法才可能拦到。
6. **非本次类加载路径**：隐藏类（`defineHiddenClass`）、`Unsafe.defineAnonymousClass`、自定义 ClassLoader 动态生成类（Pig2 的 MyInterfaceOwner 等）我们的 CFT 看不到；JDK 动态代理生成类不在“第三方类”里（但代理转调的实现方法仍会被拦）。
7. **Vanilla/Forge/框架类**：第三方 Mixin 注入到 LivingEntity/Player/Entity 的方法属于框架类，不在“第三方 mod 类”范围；但这些注入方法大多没有 Player 形参（有 this）。需要已有的 Mixin/事件/字段桥防线或回响式“原版 choke-point”方案。
8. **异步/延迟**：方法把玩家 id 存下来，下一 tick 才出手 → 触发点已经过去；除非后续方法也带 Player 形参。
9. **反制**：mod 捕获“方法返回默认”后走 fallback/重试/反射另一条路径；或改走 `hurt/remove` 等原版入口（这些要靠别的线守）。

### 2.4 建议的硬排除清单（不要插桩）

按“结构性/无语义风险”优先，**全部用类型/签名/命名/注解判据，不写死类名**：

**A. JVM/语言结构**
- `<init>`、`<clinit>`；`ACC_ABSTRACT`、`ACC_NATIVE`；`ACC_BRIDGE`；`ACC_SYNTHETIC` 中 `access$`、`$values`、`$deserializeLambda$`、switch 表合成类方法；enum 的 `values/valueOf/$values`；@interface 成员；record 生成的 `equals/hashCode/toString`、`component*`（可按 `ACC_SYNTHETIC`/类标志跳过）。
- **Object 契约**：`equals`（任意描述符重载都跳）、`hashCode`、`toString`、`compareTo`、`clone`、`finalize`、`readResolve`、`writeReplace`。返回 false/0/null 会破坏 Map/Set、排序、序列化和**我方 WeakHashMap 锁表**（若第三方实体覆写 equals/hashCode）。
- **lambda**：不要整体跳过 `lambda$`（捕获的 Player 就是真实形参，需守）；只跳过 `$deserializeLambda$`、`access$`。方法引用本身没有方法体可插，目标方法入口会守。

**B. 第三方基础设施/自身对抗**
- 实现 `java.lang.instrument.ClassFileTransformer` 或 `Instrumentation` 的类（由 CftShield/ForeignCftDefense 处理，不走 PlayerArgGuard；避免给对手 CFT 增加奇怪的早期调用）。
- `@Mixin` 注解的模板类（方法体是模板，真正执行的是注入到目标类的 handler；插桩模板无意义，且可能影响 Mixin 合并/校验）。第三方目标类内的 `handler$` 方法若形参带 Entity/Player 可插（但多为 CallbackInfo，自然不命中）；`accessor$`/`invoker$` 跳。
- 我方 `com.terminalbane.`、agent 包、盟友/白名单来源（至少有 `AllyMods`/`onlyDrillScope` 类似概念）、JDK/ASM/库/框架包。

**C. 启动/注册/生命周期（名字或签名）**
- `register*`、`init*`、`setup*`、`onRegister*`、`onSetup*`、`onConstruct`、`onLoad`、`onAddedToWorld`、`onRemovedFromWorld`、`startTracking`/`stopTracking`、`playerLoggedIn/Out`、`onPlayerLoggedIn/Out`、`clone`、`restoreFrom`、`respawn`、`readAdditionalSaveData`、`addAdditionalSaveData`、`save*`、`load*`；`<init>/<clinit>` 已在 A。
- 带 `@SubscribeEvent` 的方法（多数形参是 Event；如果某 mod 的 handler 直接有 Player 形参，拦截它可能阻断注册/事件链，且事件语义应由事件线处理）— v1 建议整类事件处理器跳过，后续做事件形参专用守卫（tbPlayerEventBlocked）。

**D. 序列化/网络/数据面（按签名比按名字更稳）**
- 任意形参/返回含：`CompoundTag`、`Tag`、`FriendlyByteBuf`、`ByteBuf`、`JsonElement/Gson`、`Registry*`/`Holder*`/`ResourceLocation`、`EntityDataAccessor`/`SynchedEntityData`、`Packet*`/`Serverbound*`/`Clientbound*`、`EntityType`、`Attribute*`、`DataComponent*`、`ItemStack` 的序列化/构造方法；以及 `read*/write*/serialize*/deserialize*/encode*/decode*/toNBT/fromNBT/toJson/fromJson/parse*/format*/sync*/send*/receive*/handle*`（packet handler）。

**E. Getters / 纯读**
- `get*`、`is*`、`has*`、`can*`、`should*`、`find*`、`contains*`、`count*`、`size*`、`to*`、`as*`、`of*`、`from*`、`valueOf`、`name`。注意：mod 可能把逻辑藏在 `getX(Player)` 里，但 getter 默认返回（null）最容易 NPE；读操作不拦风险低。**如果确实要拦 `getX(Player)` 的写副作用，应另设名单/审计，不要放进 v1**。

**F. 渲染/GUI/客户端图形**
- 形参/类含：`PoseStack`、`MultiBufferSource`、`VertexConsumer`、`GuiGraphics`、`RenderType`、`Shader*`、`Matrix*`、`Model*`、`Layer`；方法名 `render*/draw*/gui*/hud*/overlay*/screen*/tooltip*/camera*/bob*`；包路径含 `.client.render`/`.gui` 等。纯客户端输入/UI/语言/资源加载也建议排除（返回 null 容易崩客户端/输入）。
- 客户端侧 gameplay 方法（带 LocalPlayer 形参）是否要拦，取决于 bridge 是否能在客户端判断“受保护”。**建议 v1 只做服务端**（见 2.5）。

**G. 返回值安全策略（决定“插不插”的关键）**
- 默认可拦：`void`（RETURN）、`boolean`（0=false）、`byte/short/char/int/long/float/double`（0/0.0）。
- 引用返回：`null` 对任意对象（ItemStack、Component、Entity、BlockPos、自定义类型）可能导致调用方 NPE/状态损坏。**v1 建议直接跳过所有非 void/primitive 返回的方法**并计数（`referenceSkipped`），让它们走已有的事件/读锁/状态机防线。
- 若要放宽，只对**安全空值**：`String→""`、`Collection/List/Set/Map→空不可变容器`、`Optional→empty`、数组→零长；且仅当方法名/返回类型组合明显是“查询/列表”而非“工厂”（工厂返回 null 常被直接使用）。
- 注意：回响的 soft shell 返回 null 是因为它**整类**替换、期望第三方功能整体失效；参数级“只对保护玩家返回 null”会制造“同一 mod 对别人正常、对保护玩家半残”的奇特状态，更容易触发 mod 内部 NPE/assert/fallback。

**H. 描述符/类型判定**
- 匹配类型：`Entity`、`LivingEntity`、`Player`、`ServerPlayer`、`LocalPlayer`、`AbstractClientPlayer`、`RemotePlayer` 及未来子类（按离线继承链）；不要只判 `Player` 或 `LivingEntity` 精确名。
- 不匹配：`Object`、无界泛型擦除、`List<Player>`、`Player[]`、`Player...`、`Optional<Player>`、`Consumer<Player>`；v1 记 gap/计数。
- 宽槽位：若 Entity 参数前有 long/double，本地槽位移要按 2 槽计算；入口读取用 `ALOAD <slot>`。
- 多参数：任一参数是保护玩家即拦（按顺序短路）；null 参数由 bridge 返回 false。

### 2.5 “受保护玩家”判据与 bridge（tbPlayerArgBlocked）

- 语义应明确：`BaneGuard.protectedNow(player)`（持剑/剑契/宽限/名单/护盾档）与 `DeathGuard.isProtectedPlayer(player)`（含 HolderWard、换类窗口、OWN 假人排除、fail-closed）之间取哪个/如何组合；**不要**把“所有 ServerPlayer”或“带任意物品的玩家”算保护。推荐：服务端 `Player` 走 `DeathGuard.isProtectedPlayer`（或二者 OR），非 ServerPlayer 的 Player 返回 false；假人/裸靶（`OwnedFakePlayer`/`FakeHolderSpawner`/EntityRole.isBare）必须返回 false，否则会挡住我方对裸靶的降级/测试。
- 客户端：客户端 `BaneGuard.protectedNow` 可能因物品/配置与服务器不同步；若 bridge 在客户端返回 true 并让 mod 方法返回默认，可能造成 HUD/输入/同步异常。**v1 建议：客户端恒 false（只服务端拦）**，或者只对明确的服务端伤害/移除方法拦。若要在客户端拦，先单列“客户端可拦方法”白名单并审计。
- **类加载器可见性**：第三方类要能解析 `com/terminalbane/core/HookBridge`（或其轻量桥）。复用 agent 的 `bridgeVisible(loader)` / `hookVisible`；不可见则**跳过插桩并计数**，绝不能等到方法首次调用才抛 `NoClassDefFoundError`。系统类加载器/引导层/未知影子 loader 的 mod 类（如 Pig2 自挂 agent 的类）应跳过。
- **HookBridge 初始化**：不要让第三方早期类在 `<clinit>` 或注册期首次触发 `HookBridge` 的重初始化。`tbPlayerArgBlocked` 应放在**惰性 holder/轻量桥**：静态字段只存基本类型/ThreadLocal，第一次真正调用时才委托 `BaneGuard/DeathGuard`；任何 Throwable → false（fail-open，避免把保护变成崩溃源）。注意 `DeathGuard.isProtectedPlayer` 自身有 fail-closed（异常返回 true）；在 bridge 层要区分“判据异常”与“玩家未保护”，避免异常把整个游戏方法都拦掉。
- **重入**：tbPlayerArgBlocked 里面可能触发事件/反射/回调第三方（BaneGuard、HolderWard），若回调又进入被插桩方法 → 递归。加 `ThreadLocal` 深度守卫（已在内则返回 false）并尽快返回。
- **快速路径**：先读 volatile（防御总闸/保护集合非空）→ 身份 `==` 比较候选玩家（通常 1 个）→ 再走 UUID/完整判据；不要每次调用都反射、StackWalker、遍历世界玩家。
- **可信调用旁路**：我方 mod 自身若通过第三方 API/反射把保护玩家当参数传入（例：未来调用第三方 helper），会被自己的守卫拦。建议 bridge 支持 `ThreadLocal` trusted 标志，由 mod 调用前 set/后 clear；或审计我方所有“第三方 API + 玩家参数”调用（当前 mod 基本用反射且目标多为 boss，不是保护玩家，风险较低但需列入回归）。
- **开关/熔断**：agent 属性（如 `playerArgGuard`）与 mod 配置双开关；支持 audit-only（只记不拦）、per-mod 禁用、全局紧急关闭；启动和热更都要有日志。
- **与原版/回响式守卫的关系**：PlayerArgGuard 不能代替 `LivingEntity.hurt`/`Entity.remove`/事件/字段写等 choke-point 守卫；回响的 `Player.attack`/`Entity.remove`/`EntityLookup.add`/`ServerLevel.addFreshEntity`/`handleInteract` Mixin 检查 `isProtected` 很值得作为第二层（覆盖事件/全局取玩家的路径）。我方已有 `BaneGuard`/`DeathGuard` 的伤害/移除拦截，建议对照这 5 个 choke point 查缺。

### 2.6 插桩实现/顺序风险（agent 侧）

- **帧计算**：入口插入 `if (blocked) return default` 会产生分支与新的返回；需要 `StackMapTable`/maxs 重算。复用现有 `StableClassWriter` + 离线 `ClassHierarchy`（HealthGetterShield 路线），**不要用裸 `ClassWriter(COMPUTE_FRAMES)`**（会 `Class.forName` 游戏类 → 类加载死锁/NoClassDefFoundError）；ASM/校验失败一律 fail-open 放行原字节并计数。
- **顺序**：`OverrideStripper` 会重写方法体（删/直调 super）→ 若 PlayerArgGuard 先插、strip 后跑，守卫会被抹。应与 health 内联同一层：**在主流水线所有剥离/改写之后、最终字节交回/登记/pin 之前**插入；或至少在 strip 之后补插。已带守卫的方法要幂等（检测入口已是 `invokestatic tbPlayerArgBlocked` 则跳过）。
- **重转换/外来 CFT**：Pig2 MyXformer2 会把 mod 类重置回原始 jar 字节，SuperSteve Cutter 会在 freturn 前插尾钩——PlayerArgGuard 的入口守卫同样会被抹/绕过；依赖 CftShield/ForeignCftDefense（round2）并加 marker 自证（丢失即记日志/警告）。pin 字节要含守卫，baseline/seal 记录要一致（同 HealthGetterShield 的做法）。
- **性能**：不要对每个带 Entity 参数的第三方方法都插而不加筛选（Entity 参数极常见：collision、AI、capability、tracking、渲染……）；先按 2.4 排除 + 只对 Player 系形参/返回 void/boolean/数值放量，测一次 tick 开销；提供计数与熔断。每次调用多一次 `invokestatic` + volatile 读，在“无保护玩家”时应是常数级快路径。
- **范围与误伤**：事件处理器（无 Player 形参）不在范围 → 守卫效果可能低于预期；而误拦普通 Entity-param 方法（例如 mod 的碰撞/追踪/AI helper 收到玩家 Entity）可能导致 mod 功能错乱/实体卡住，反过来影响游戏稳定性。**建议按“方法名行为词 + 返回类型 + 玩家类形参”分层**，先窄后宽；audit-only 一局收集命中前 N 类/方法再决定扩面。
- **第三方 CFT 清单**：`getAllLoadedClasses` 的第三方类若包含 `ClassFileTransformer`/agent 类，不要给它们加 PlayerArgGuard（CftShield 管；也避免给对手的 transform 方法前面加我方 bridge 调用，反而暴露/改变其行为）。
- **日志预算**：首次 N 条明细 + 折叠计数；启动统计行；命中事件（如果有 mod 侧提示）250ms/1s 节流，别刷屏。

---

## 3. 建议的放量路线（v1 → v2）

1. **v1-a audit-only（建议先一局）**：不改字节；在候选方法入口插 `tbPlayerArgAudit(arg...)`（或只在 agent 里按字节/方法扫描估算），日志 `[玩参盾·审计] 会拦：<类>.<方法><desc> arg#i`，统计会拦类/方法/按返回类型/按跳过原因。目的：看会命中哪些 mod/方法、其中多少是 getter/注册/序列化/渲染（应为 0，因为已排除）、多少是参考返回。
2. **v1-b 窄执行**：只拦 `void/boolean/数值` 返回；只服务端；玩家系形参（Player/ServerPlayer/LocalPlayer/LivingEntity/Entity 继承链）；按 2.4 全排除；每类命中明细前 20 条；支持 per-mod 排除与全局开关。
3. **v2 扩面**：加安全空值引用的白名单；事件对象参数 `tbPlayerEventBlocked`；集合/数组（需 bridge 反射）；客户端侧审计；与回响式 choke-point Mixin 结合。

---

## 4. 宿主测试用例（建议加入 agent 测试套件）

### 4.1 合成类测试（不要依赖真实 mod）
1. `void onAttack(Player p)`：保护玩家 → 方法体不执行（副作用计数=0）；普通玩家 → 正常执行；null → 不 NPE、正常进入。
2. `boolean tryHurt(LivingEntity e, float f)`：保护玩家 → false；其他实体 → 正常。
3. `int count(Entity e)`：保护玩家 → 0；否则原值。
4. 形参位置/种类：`(int, Player)`、`static void s(Entity)`、`double d(Entity, Player)`（宽槽位）→ 正确读槽。
5. `void two(Entity a, Entity b)`：任一为保护玩家 → 拦截；均非 → 放行。
6. 重载：`void hit(Player)` / `void hit(LivingEntity)` / `void hit(Entity,float)` 均正确。
7. 返回引用：`String name(Player)`、`ItemStack stack(Player)`、`List<Player> list(Player)` → v1 应跳过（`referenceSkip` 计数）；若实现安全空值，断言 `""`/空集合/零长数组、ItemStack 仍跳过。
8. 排除：构造器 `C(Player)`、`<clinit>`、getter `getX(Player)`、`read/write(CompoundTag, Player)`、`register(Player)`、`render(Player, PoseStack)`、`equals/hashCode`、`@Mixin` 模板类、`Player.attack` 的 Mixin handler 场景 —— 字节不变/无守卫调用。
9. 接口默认方法 + 实现覆盖 + 抽象实现：都被正确插/不插。
10. 捕获 lambda：`Runnable r = () -> p.hurt(...)` 的 `lambda$...` 形参含 Player → 守卫；`Supplier<Float> s = p::getHealth` 方法引用 → 目标 `getHealth` 不因本测试（不在委托入口）而改变；`Function<Player,Float> f = x -> x.getHealth()` 的 lambda 形参 Player → 守卫。
11. 类加载器看不到 HookBridge：跳过插桩；调用方法不抛 `NoClassDefFoundError`（可用隔离 URLClassLoader + 无 mod jar 资源模拟）。
12. 我方类/框架/JDK/盟友来源：不插。
13. 类型不匹配缺口：`void f(Object o)`（传 Player）、`void f(List<Player> l)`、`void f(Player[] a)`、`void f(Optional<Player> o)` → 无守卫且 gap 计数。
14. 重转换：先经 OverrideStripper.strip（直调 super）再插 → 守卫在；先插再 strip → 断言被抹（测试要求顺序必须后置）；二次 process 幂等。
15. 帧校验：用 ASM `CheckClassAdapter` 或隔离 loader `defineClass` 验签；复杂分支方法/异常表/H 类方法仍通过。
16. 外来 CFT 模拟：用“返回原 jar 字节的 CFT”在 PlayerArgGuard 后跑 → 守卫消失；marker 自证日志触发。
17. 判据：null/unprotected/protected/假人/裸靶/client 侧；`tbPlayerArgBlocked` 异常 fail-open；重入返回 false；无保护时快速路径耗时。
18. 性能 smoke：对带 Entity 形参的“非玩家”方法（或未保护时）连续调用 10 万次，额外开销在可接受范围；带保护时命中一次即返回。
19. 自保护：给实现 `ClassFileTransformer`/agent 的类不插 PlayerArgGuard。
20. 不应新增/删除方法/字段（retransform 安全）：仅改方法体；测试 `retransform` 不因重定义约束失败（无新字段/方法；入口分支不改变方法表）。

### 4.2 集成/真机用例
- 装入真实 supersteve/chaoswither/omnimobs 后：保护玩家被 boss 方法接收（如 `attack(Player)`、`hurt(Player,...)`、`target(Player)` 等）时返回默认、玩家不掉血；普通玩家/裸靶正常。
- 事件路径（无 Player 形参的事件 handler）仍靠事件/状态机：确认不会因 PlayerArgGuard 误以为安全。
- 网络：客户端不出现 `ClassCastException`/断线/同步异常；保护玩家 UI 正常；服务端方法返回默认后 mod 不抛 NPE（各种 boss 类型各一轮）。
- Pig2/SuperSteve 生成/召唤/正常运行（确认守卫没误伤它们的注册/渲染/网络方法）。
- 性能：tick 均值/最坏、class transform 耗时（`修654`）、堆；无新增 `VerifyError/ClassFormatError/NoClassDefFoundError`。
- 与外部 CFT 同局（Pig2 MyXformer2/SuperSteve Agt）确认 PlayerArgGuard 是否被还原；看 CftShield/ForeignCftDefense 是否守住。

---

## 5. 下一局验证日志关键字（建议）

**启动/配置**
- `playerArgGuard=true` / `玩家参数盾=启用`（agent 属性、mod 配置各一行）
- `[玩家参数盾] 已装配：类=X 方法=Y 跳过=…（抽象=…/构造=…/getter=…/注册=…/序列化=…/渲染=…/引用返回=…/桥不可见=…）`
- audit-only：`玩参盾=审计模式`

**运行时命中**
- `[玩家参数盾] 命中 <类>#<方法><desc> 参数#<i>=受保护玩家 → 默认返回（累计 N）`（前 20 条明细，之后折叠）
- `[玩家参数盾] 跳过 <类>#<方法>：<原因>`（原因枚举固定，便于 grep）
- `[玩参盾·审计] 会拦 <类>#<方法><desc> arg#i`（dry-run）
- 若 mod 侧记录：`[玩参盾] 受保护玩家=<name> 被 <类>.<方法> 接收 → 已阻断`（节流）

**自证/异常**
- 自检行：`playerArgGuard=类X/方法Y/命中Z/跳过W｜证明=…`（或并入 agent `stats` 行）
- `[玩家参数盾·自证] 守卫标记丢失：<类>（疑被后置 CFT 覆盖）`
- `[玩家参数盾] HookBridge 不可见，跳过 <loader>/<类>`（不得换别的通道硬插）
- `[玩家参数盾] 处理异常，放行 <类>：<异常类型>`（fail-open）
- 回归/崩溃：`VerifyError`、`ClassFormatError`、`NoClassDefFoundError`、`NoSuchMethodError`、`ExceptionInInitializerError`（出现即回滚开关）
- 开关熔断日志：`玩家参数盾已关闭（配置/异常）`

**行为侧**
- 受保护玩家被打时：`[改血/护体] 受保护玩家未受伤`；原版 `LivingAttackEvent` 取消日志；BaneGuard/DeathGuard 仍生效。
- 普通玩家/裸靶：正常受伤/死亡（避免“全拦”误判）。
- 事件路径：事件总线/监听器日志（修1037/修322/总线探针）仍应正常；PlayerArgGuard 命中不替代事件线。

---

## 6. 结论与建议

1. **回响没有参数级玩家守卫**；其第三方控制是“整类削平 + 事件 handler 跳过 + 原版 choke-point Mixin + 字段保护 + 清 CFT”。PlayerArgGuard 是我方相对回响的新增细粒度层，值得做，但应定位为**补充层**而非主防线。
2. 建议 **audit-only 一局 → 窄执行 → 扩面**；v1 只做服务端、void/boolean/数值返回、玩家类形参、严格排除清单；引用返回默认 null 的收益/风险比不划算，先跳过并计数。
3. 必须补齐：类加载器可见性/初始化安全、快速路径与重入、判据失败语义、帧计算复用稳定 ClassWriter、与 strip/health inline/pin/外来 CFT 的顺序与幂等、trusted-call 旁路、开关/熔断/按 mod 排除、marker 自证。
4. 与回响对等的最有价值项仍是：**Mixin 引擎层先手（按白名单）** 和 **原版 choke-point 守卫（Player.attack/Entity.remove/EntityLookup.add/ServerLevel.addFreshEntity/handleInteract）**；PlayerArgGuard 不能覆盖事件对象/全局取玩家的路径，需与此二者配合。
5. 在下一局验证前，先只审计不执行；若必须直接执行，用“void/boolean + 玩家形参 + 服务端 + 非 getter/注册/序列化/渲染/引用返回”的最小集，并准备随时关开关。
