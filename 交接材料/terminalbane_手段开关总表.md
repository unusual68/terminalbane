# TerminalBane 手段开关总表

> ⚠️ **本文是历史快照**（写作时的字段数：agent 120 / mod 197；现为 agent 152 / mod 258）。
> **当前键总表以 `docs/30-配置键总表.md`（由 `tools/gen-config-doc.py` 生成）为准**；本文用于查"当时这个键的语义与理由"。

> 来源：AgentConfig.java / BaneConfig.java 的公开字段 + 注释；现值取运行中的 properties 文件。

## terminalbane-agent.properties（共 120 个公开字段）

### A ★总闸/点名范围/守卫闸（13）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `autoScope` | boolean | true | true | ✔范围化 | <p>现在改为**结构性判据**：只要这个类**来自 mods 目录**（code source 含 /mods/）且不属于框架/库命名空间， / 就纳入重型守卫（退出 / 线程 / 技术审计）——无需任何名单。 |
| `enabled` | boolean | true | true | — | 总开关。 |
| `guardToken` | String | *未写入* |  | — | 【第32轮修161】守卫变更令牌（mod UI 写配置时带上；无令牌的“降级/名单变更”会被拒绝）。 |
| `manualEditTrust` | boolean | true | true | — | <p>现在：无令牌时**只告警不回滚**（日志 `[配置审计] 检测到无令牌的关键项变更`）， / 想让 agent 恢复“硬拒手改降级”的老行为，把本键设 false 即可。 |
| `mixinGuardAllow` | String | terminalbane,tb,fcl,forge,minecraft,mio,cpw,fml,spongepowered | terminalbane,tb,fcl,forge,minecraft,mio,cpw,fml,spongepowered | — | 只拦真正的第三方 mod）。必须包含 `tb`：我们自己的处理器形如 / `handler$zzh000$tb$setPosRaw`，漏掉会把自己的守卫一起废掉。 |
| `mixinGuardOnlyDrill` | boolean | true | true | ★mixin范围闸 | （`ItemRenderer` / `ItemInHandRenderer` / `TextureAtlas` / `ParticleEngine` …）整条拔掉 ⇒ / 内容 mod 物品图标全空白**。对练/共存场景下“只打点名目标”才是正确策略。 |
| `nativeGuard` | boolean | *未写入* | true | — | 【第32轮修219】原生层守卫：审计“可写目录/(deleted) 的已加载 .so”并写不信任名单（配合 tbLoad 拦截）。 |
| `onlyDrillScope` | boolean | true | true | ★总范围闸 | <p><b>为什么默认 true</b>：这五只的共同病根与 {@code mixinGuard}（45CK/45CL）完全一样 —— / “结构性判据 + 无名单”在共存/对练环境里必然误伤内容 mod（把它们的渲染链/回调/工具调用拔掉）。 |
| `poolGuard` | boolean | false | true | — | 【第32轮修167】线程池守卫：第三方 Executors.new* / ForkJoinPool.execute/submit/invoke → 哑火（防绕过 threadBlock 的池化线程；默认开）。 |
| `rebuildSilence` | boolean | false | true | — | ================================================================== 【车45BO ·修557】修328 误封误伤面修补 / 【修557】① 修328「重建链即时封印」总开关（默认开）。关掉 = 不再按“引用实体管理器组件”做整类封印。 |
| `rebuildSilenceOnlyDrill` | boolean | false | false | — | 【修557】①b true = 修328 只对 `drillTargets` 点名的目标生效（默认 false = 保持现状）。 |
| `tableSilenceGuardWords` | String |  |  | — | 【修300】守卫词（逗号分隔；留空用内置默认：safe/protect/guard/shield/seal/clone/copy/twin/mirror/backup/fallback）。 |
| `techMaster` | boolean | true | true | ✔范围化 | ---- 技术拦截（第27轮：界面【硬拦截C/D】页） ---- / 综合字节码拦截（总开关）。 |

### B 反注入/字节码/mixin/封印（40）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `bridgeGuards` | boolean | true | true | ✔范围化 | `m_141986_` 全 jar 扫描无调用者、`EntityInLevelCallback.m_142472_` 的调用点只在 Entity 内部（已被 tbSetRemoved 覆盖）⇒ 均不桥。 / 默认开；关法：properties `bridgeGuards=false`。 |
| `bridgePrecheck` | boolean | true | true | — | 代价：极早期加载的类若预检时目标类还没加载 ⇒ 该点桥不落地（**宁可不桥，也不错杀**）。 / 关法：properties `bridgePrecheck=false`（回到修318 的“先替换、miss 靠三层查找＋计数兜”）。 |
| `defineGuard` | boolean | false | true | — | 【第32轮修170】类定义封锁：第三方 ClassLoader.defineClass 全形态 → 改指 HookBridge 包装（一律拦；默认开）。 |
| `fileGuard` | boolean | false | true | — | 【第32轮修166】文件护卫：第三方 NIO 删除/移动我方文件 → 拦（Files.delete/deleteIfExists/move 改指 HookBridge 包装；默认开）。 |
| `guardAsm` | boolean | false | true | — | ASM 字节码修改拦截：审计动态定义类 + ASM 类加载。 |
| `guardJavassist` | boolean | false | true | — | Javassist 字节码修改拦截。 |
| `guardMixin` | boolean | false | true | — | Mixin 拦截（审计）。 |
| `heldNsExtra` | String | endlesschaos,arcanevortex,com/erchien,source_of_annihilation,sourceofannihilation,com/sourceofannihilation  # 【车45BP·修558】内容模组加白（大小写不敏感匹配）# 【车45BY ·修562】拦/哑火规则块总闸：false=一个都不追加（最小影响其它模组） |  | — | 【修557】③ 手工封印豁免：逗号分隔的命名空间 / 包前缀（例：`source_of_annihilation,com.SourceofAnnihilation`）。 / <p>用途：玩家没拿在手上的内容 mod 不在修451 自动豁免名单里，可用本键手工加白（免整类封印 + 兜底解封）。 |
| `indyHardSeal` | boolean | *未写入* | false | — | <p>默认关的原因：大量**良性** mod 也使用 lambda / 字符串拼接（都会产生 invokedynamic）⇒ 开着有误伤风险； / 只有在确认「对手在用动态调用点规避拦截」时才开。 |
| `instrGuard` | boolean | false | true | — | 【第32轮修168】仪器面封锁：第三方对 Instrumentation 的 addTransformer/removeTransformer/retransformClasses/redefineClasses/redefineModule 等调用 → 哑火（默认开）。 |
| `interceptWhile` | boolean | false | true | — | 【第32轮修148】死循环拦截（学「永爱之刃2.6」的 InfiniteLoopInterceptor；等长“直行化”，只对 mods 目录的第三方类）。 |
| `mixinGuard` | boolean | true | true | ✔范围化 | 那个 mixin 的逻辑等于没执行（`@Inject` 的 cancel 也会失效）。 / <p>不含任何 mod 名单：除“方法名里含 {@link #mixinGuardAllow}”的以外，一律哑火。 |
| `mixinGuardDrillMods` | String |  |  | — | <p>例：`drillTargets=com.wzz.forever_love_sword` ⇒ 自动得到 `forever_love_sword`， / 于是只有 `handler$zzc000$forever_love_sword$…` 这类调用会被哑火。 |
| `mixinSeal` | boolean | true | true | ✔范围化 | 那个 mixin 依旧是活的。本项改为把**处理器方法体本身**重写成“恒返回默认值”： / 不受实参数量限制，也不需要重算 StackMapTable / 新增常量池。 |
| `mixinShape` | boolean | false | true | — | 【第32轮修215】Mixin 形态审计（L1 缝3）：是 Mixin 却不带 handler$（@Overwrite/自研注入）→ 记一条。 |
| `modTickSeal` | boolean | true | true | ✔范围化 | （专门对付“每 tick 扫世界 / 清除实体 / 各处自我修复”这类反扑）。 / <p>作用面：只对**来自 mods 目录**的类生效（原版 / 库走的是轻量视图，不带本开关）。 |
| `modTickSealAllow` | String | *未写入* | terminalbane,tb,fcl | — | <p>注意：这里**不能**放 `minecraft`/`forge` —— 对手的类恰好住在 `net.minecraft.<她的包>` 下， / 那样会把她一起放过（修43 踩过同一个坑）。 |
| `modsDir` | String | /storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods | /storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods | — | 剑 mod（terminalbane）的 mods 目录 —— agent 启动时检查这里有没有未禁用的 terminalbane*.jar； / 没有则整体静默（不改任何字节码），防止"mod 被移走而 agent 还挂着"把游戏搞崩。 |
| `neutralizeEnemyTransformers` | boolean | *未写入* | true | — | 比 removeTransformer 更抗“摘了又重挂”：封印名单会一直留着，重挂回来的实例仍是空壳。 / 结构判据：非我方 / 非框架 / 来源为 /mods/ 或第三方 javaagent jar（含 Premain-Class）。 |
| `overwriteSeal` | boolean | *未写入* | true | — | 【第32轮修220】@Overwrite 封堵：Mixin 不带 handler$（@Overwrite/自研注入）→ 按“注入源根包”安装目标侧调用点规则。 |
| `patcherSilence` | boolean | false | true | — | ⇒ visit* 返回 null ⇒ ASM 跳过 ⇒ 补丁不插入（拔 mixin / 假活 / 渲染钩 / 服务端钩一并失效）。 / 默认只掐**高危**（jar 字节里扫到 health/isAlive/isDeadOrDying/renderLevel/mixin-remover 等词）。关闭 |
| `patcherSilenceAll` | boolean | false | false | — | 【修304】true ⇒ 所有第三方 ASM 补丁器一律旁路（不看关键词；默认 false）。 |
| `patcherSilenceMax` | int | 24 | 24 | — | 【修304】命中类数超此阈值 ⇒ 只记账不改写（默认 24）。 |
| `protectSelf` | boolean | true | true | — | 【第32轮修88】自保护：拒绝对 com.terminalbane.*（mod + agent）的重定义/重转换。 |
| `pseudoInstrSeal` | boolean | *未写入* | true | — | 把它的仪器方法（addTransformer/removeTransformer/retransformClasses/redefineClasses/defineClass/…） / 封成“恒返回默认值”——堵住“自造仪器”绕过我们仪器面封锁的路。 |
| `renderSilence` | boolean | false | true | — | ⇒ 这些回调恒返回默认值 ⇒ 即使它走「事件兜底渲染」也画不出东西。 / 关闭方式：properties 里写 `renderSilence=false`。 |
| `renderSilenceAll` | boolean | false | false | — | 【修302】true ⇒ 放开「渲染形状词」这一层（所有第三方 Render*Event 回调一律哑火；默认 false）。 |
| `renderSilenceMax` | int | 48 | 48 | — | 【修302】命中方法数超此阈值 ⇒ 只记账不改写（默认 48）。 |
| `resolveGate` | boolean | false | true | — | 第28轮修5：调用点替换前的“HookBridge 可解析”闸门（防服务层类 NoClassDefFoundError；默认开）。 |
| `restoreClasses` | boolean | false | true | — | 第31轮修11：反注入（缓存基准字节码；被重定义 / 注入 → 还原）。 |
| `restorerSeal` | boolean | false | true | — | {@code WzzNative}（Instrumentation.redefineClass）把被它认定为“被修改”的类还原回去。 / 开着：把它的还原入口方法体封成“恒返回默认值” → 它的类还原链 = 空转。</p> |
| `retrofitVanilla` | boolean | false | true | — | retransform **一定会**走我们的 transformer ⇒ 我们就能看到"注入之后"的字节码， / 从而封印对方的 handler / 每 tick 工作方法。之后每 {@link #retrofitIntervalMs} 复查一次（捡新加载的类）。 |
| `sealEmergencyRewrite` | boolean | true | true | — | 【修554】①b 配置变更触发的“封印急救重写”（改一次配置 ⇒ 命中类被 retransform 一遍）。 |
| `sealForeignNames` | boolean | *未写入* | false | — | 【修273】外来方法名封杀（只限 com/terminalbane/* 类）：m_172993_/callGetFov 等注入方法 → 恒返回默认值。 |
| `tableSilence` | boolean | false | true | — | 交给现成的「类级封印」管线（非构造方法恒返回默认值）⇒ 对手的表天生就是**空表**（低风险路线）。 / 关闭方式：properties 里写 `tableSilence=false`。 |
| `tableSilenceBoxWords` | String |  |  | — | 【修300】容器词（逗号分隔；留空用内置默认：map/table/cache/set/list/data/...）。 |
| `tableSilenceMax` | int | 32 | 32 | — | 【修300】命中数超此阈值 ⇒ 只记账不改写（防判据写宽误伤一片；默认 32）。 |
| `watchBatch` | int | *未写入* | 4 | — | 【第31轮修65】主动反注入：之后每轮一批处理几个类（批间停 3 秒）。 |
| `watchIntervalMs` | long | *未写入* | 120000L | — | 【第31轮修67】主动反注入轮询间隔（毫秒，默认 120 秒；以前 30 秒太频繁）。 |
| `watchSettleMs` | long | *未写入* | 15000L | — | 【第31轮修65】主动反注入：就绪后再等多一会儿（毫秒）才动手。 |

### C 物品/背包/槽位/掉落（2）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `allReturnStructural` | boolean | false | false | — | 命中 {@link #structuralTargets} 的类里，**void / boolean** 方法 → 恒返回默认值 / （跳过 init/register/creative/spawn/loot/config 等关键词方法）。 |
| `interfereRules` | boolean | false | true | — | <p>动机：这些块会把第三方代码里的调用原地改成「拦/哑火」⇒ 内容 mod 的物品注册/渲染/反射会 / 静默失效**（实机症状：物品全空白 / 没效果）。默认 true＝保持旧行为。 |

### D 渲染/客户端/粒子/HUD（2）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `bootstrapDistrust` | boolean | false | true | — | "可写目录"判据会把框架/原版一起误判（实测 862 行误判 + 闪退）⇒ 该防线改为 opt-in（只认 /mods/） / 【第32轮修215】引导域降信任（L1 缝4）：bootstrap 域出现非框架类 → 列为不信任源，整体按第三方处理。 |
| `screenFlashGuard` | boolean | false | true | — | 【第32轮修95】屏幕白闪抑制：把「任何第三方 ScreenFlash 类对 setScreenFlash 的调用」哑火 —— 对手的全屏白色覆盖不再出现。 |

### E 实体/清场/清扫/存储（1）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `entityGuardBypass` | boolean | false | true | — | 【第32轮修151】实体表保护·放行判定：第三方类里 canRemoveEntity(Object) 的调用 → 哑火且恒真（破解“不能移除”保护）。 |

### F 线程/进程/原生/加载器/仪器（15）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `attachGuard` | boolean | false | true | — | 【第32轮修149】attach/loadAgent 链拦截（学「永爱之刃2.6」的 JavaAgent Attach 防护；第三方直接调用 → 哑火）。 |
| `blockThirdPartyUnsafe` | boolean | false | false | — | 【第32轮修105】封锁第三方 Unsafe（学「超现实幻想」的 AntiUNSAFE；默认关）：把「第三方类」里拿到 Unsafe 的两个门（getUnsafe() 调用 / theUnsafe 字段读取）哑火。 |
| `dynamicAudit` | boolean | false | true | — | 【第32轮修215】动态定义审计（L1 缝2）：LambdaMetafactory / Lookup#defineClass / Unsafe#defineClass → 记来源。 |
| `guardClassLoader` | boolean | false | true | — | ClassLoader 设置拦截。 |
| `guardNative` | boolean | false | true | — | 拦截 Native：审计 System.load / loadLibrary。 |
| `guardUnsafe` | boolean | false | true | — | Unsafe 类拦截：审计反射获取 Unsafe。 |
| `injectSweep` | boolean | false | true | — | 【第32轮修213】已加载原生库（.so）审计：枚举 /proc/self/maps + 扫 mods 内嵌原生库（默认开）。 / 【修274】运行期注入巡检（InjectSweep）：运行期字节 vs 干净基线方法名 diff，命中即 retransform 自愈。 |
| `nativeAudit` | boolean | false | true | — |  |
| `nativeAuditAllow` | String |  |  | — | 【第32轮修213】额外“可信路径前缀”（逗号分隔；默认空）。 |
| `nativeAuditIntervalMs` | long | 60000 | 30000L | — | 【第32轮修213】审计周期（毫秒，默认 30 秒）。 |
| `nativeAuditModsScan` | boolean | false | true | — | 【第32轮修213】是否扫描 mods 目录里内嵌原生库（lib/**\u002a.so）的 jar（默认开）。 |
| `selfAttach` | boolean | *未写入* | true | — | 【第32轮修291 · 取长补短⑤】自用动态加载 agent（attach 自身 jar；默认关，避免在不支持 attach 的运行时产生噪音）。 |
| `strictBlock` | boolean | false | false | — | 严格阻断模式：危险项（native/进程）直接拒绝而不是转发。 |
| `threadBlock` | boolean | false | true | — | 拦截对手类发起的 Thread.start（不启动 + 记日志）。 |
| `threadMark` | boolean | false | true | — | 只标记不拦截（threadBlock=false 且 threadMark=true 时生效）。 |

### G 审计/日志/台账/探针（17）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `antiProbe` | boolean | *未写入* | true | — | 【第32轮修217】反探测记账：第三方类含我方标识串（命名空间/jar 名/标记文件）→ 记来源。 |
| `autoWrapLog` | boolean | *未写入* | true | — | 自动检测命中时是否在 agent 日志里打一行（便于审计“到底改了哪些类”）。 |
| `busAudit` | boolean | *未写入* | true | — | 【第32轮修226】总线审计：记录“会调用 EventBus.unregister 的第三方类”（拔线嫌疑人名单）。 |
| `coremodRegistryLog` | boolean | true | true | — | 【修554】⑤b coremod 注册表实名日志（修386-W43）。 |
| `counterIntel` | boolean | *未写入* | true | — | 【第32轮修173】反侦察审计：第三方类引用我方命名空间（com/terminalbane）→ 记日志 + 计数（默认开）。 |
| `guardModLauncher` | boolean | false | true | — | ModLauncher Core 拦截（审计）。 |
| `hiddenAudit` | boolean | false | true | — | 【第32轮修152】隐藏类/引导域审计：①第三方类创建隐藏类（defineHiddenClass）②无名字节嗅探③bootstrap域第三方类 → 记日志。 |
| `hiddenClassLog` | boolean | true | true | — | 【修554】⑤a 隐藏类审计日志（修386-W36 defineHiddenClass）。 |
| `indyCallsiteLog` | boolean | true | true | — | 【修554】② 动态调用点（invokedynamic）审计日志。 |
| `integrityAudit` | boolean | *未写入* | true | — | 【第32轮修161】完整性巡检（agent 类字节 vs jar；运行期 jar 变更监测；默认开）。 |
| `logFile` | String | /storage/emulated/0/FCL/terminalbane-agent.log | /storage/emulated/0/FCL/terminalbane-agent.log | — | 日志文件路径。 |
| `neutralizerWatch` | boolean | true | true | ✔范围化 | 【修554】④ 对手 transformer 中性化巡检（修459；与 neutralizeEnemyTransformers、总档位共同生效）。 |
| `offsetProbe` | boolean | *未写入* | true | — | 【第32轮修291 · 取长补短⑪】偏移量探测（开：启动时记录 klassOffset/数组基址/字段偏移等，只探测不执行 shellcode）。 |
| `quietRewriteLogs` | boolean | true | true | — | 【第32轮修208】简洁日志：逐类明细折叠为汇总（默认开；排查设 false 展开）。 |
| `vanillaRefAudit` | boolean | false | true | — | 【第32轮修150】原版类审计：net.minecraft.* 类加载时，若常量表引用“非框架类” → 记日志（疑被第三方改写/替换）。 |
| `verbose` | boolean | false | false | — | 详细日志。 |
| `watchForceEvery` | int | *未写入* | 10 | — | 【第31轮修67】每多少轮做一次“无条件”兜底校准。 |

### H 剑技/能力/特效/属性（2）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `lifeSourceMethodCut` | boolean | *未写入* | true | — | 【第32轮修225】方法级断链：把 mod 定位到的“重建动作”（类#方法）按调用点哑火。 |
| `lifeSourceTargets` | boolean | *未写入* | true | — | 【第32轮修216】保活源定向加固：读 mod 侧 terminalbane-lifesources.txt，把承载物整体按第三方处理。 |

### I 事件总线/命令/聊天/UI（1）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `blockCommandCancel` | boolean | false | true | — | 【第32轮修89】命令解锁：把「任何人取消 CommandEvent」的调用点哑火（/say 等命令不再被第三方吞掉）。 |

### J 其它（27）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `CALL_FIX_SEPARATOR` | String | *未写入* | ~ | — | 规则分隔符（properties 里一行写多条）。 |
| `DEFAULT_CONFIG` | String | *未写入* | /storage/emulated/0/FCL/terminalbane-agent.properties | — |  |
| `autoWrapGuard` | boolean | *未写入* | true | — | 全部哑火 ⇒ 它就再也拦不住原版 / 我们自己的移除与写入。 / <p>**不含任何 mod 名、不含任何方法名** —— 纯结构判据（这是本项目的“通用、不针对”原则）。 |
| `dumpDir` | String | /storage/emulated/0/FCL/tb_dump | /storage/emulated/0/FCL/tb_dump | — | dump 目录。 |
| `exitGuard` | boolean | true | true | — | 替换对手对 System.exit / Runtime.halt / Runtime.exit 的调用。 |
| `guardJna` | boolean | false | true | — | 拦截 JNA：监控 com.sun.jna 类加载。 |
| `heartbeatIntervalMs` | int | 3000 | 3000 | — | 【修333-W1】transformer 心跳间隔（毫秒）—— 默认 3 秒（原 60000：红队推演说 W1「JVM 移除我方 transformer 后 / 最长 60 秒没人补」⇒ 空窗太大；现在下限 2000、默认 3000，空窗 ≤3 秒）。 |
| `indexTtlMs` | long | *未写入* | 5000L | — | 【第31轮修67】“已加载类索引”缓存时长（毫秒）。 |
| `injectRetrofit` | boolean | *未写入* | true | — | 【第32轮修221】安装后主动补课：@Overwrite 规则一装好就把“已加载且引用该注入源”的框架类 retransform 一遍。 |
| `injectSweepIntervalMs` | long | 300000 | 30000L | — | 【修274】巡检间隔（毫秒，首轮固定 45s 后）。 |
| `lambdaSentinel` | boolean | true | true | — | 【修554】③ Lambda／合成类哨兵（可疑合成类点名）。 |
| `lateSweep` | boolean | true | true | — | 全部默认 true = 保持现状；关掉即当场停手（面板「全守」页会自动列出这 8 个键）。 / 【修554】① 断链·补课／世界就绪后承载物补封（LateSweep 重扫 + retransform）。 |
| `originTriple` | boolean | true | true | — | 【第32轮修215】来源三证（L1 缝1）：包名像框架但 jar 来自 mods/可写目录 → 判为伪装，按第三方处理。 |
| `ownerWhitelistExtra` | String | net.mcreator.echoesoflegend |  | — | 【修308】白名单追加（逗号分隔，斜杠或点号形式）——万一某个良性库被误判可自行加白。 |
| `readyFlagFile` | String | *未写入* | /storage/emulated/0/FCL/tb_game_ready | — | 【第31轮修66】mod 写的“就绪标记文件”（agent 用它判断“游戏跑起来了”，避免反射问游戏类）。 |
| `reflectGuard` | boolean | false | true | — | 【第32轮修148】反射链拦截（学「永爱之刃2.6」的 ClassProtected 规则库；等长哑火“危险类 forName”反射入口）。 |
| `reflectNames` | String |  |  | — | 【第32轮修150】反射链·追加危险名（逗号分隔；用户可扩展；默认空）。 |
| `retrofitBatch` | int | 40 | 40 | — | 每批 retransform 多少个类（防卡顿）。 |
| `retrofitDelayMs` | long | 20000 | 30000L | — | 首次补课前的等待（毫秒；等 mods 与世界把类加载起来）。 |
| `retrofitFullScan` | boolean | *未写入* | false | — | 【第31轮修67】补课是否全量扫所有 net.minecraft.*（默认 false，省 CPU）。 |
| `retrofitIntervalMs` | long | 60000 | 60000L | — | 复查间隔（毫秒）。 |
| `retrofitPauseMs` | long | 60 | 60L | — | 批与批之间的停顿（毫秒）。 |
| `retrofitReadyTimeoutMs` | long | 600000 | 600000L | — | 等"游戏就绪"的最长等待（毫秒；超时后仍会尝试一次）。 |
| `retrofitRequireWorld` | boolean | true | true | — | <p>原因：修60 在 **mod 加载进行中** 就 retransform 原版类 ⇒ Forge 算事件监听表时 / {@code ExceptionInInitializerError}，mod 加载直接崩。等游戏起来再动手，风险降到最低。 |
| `selfBaseline` | boolean | *未写入* | true | — | 【第32轮修169】自我基线：我方（com/terminalbane/*）类在加载期与 mod jar 字节不一致（疑被他人改写）→ 直接还原为 jar 原版字节（默认开）。 |
| `transformerHeartbeat` | boolean | *未写入* | true | — | 【第32轮修161】transformer 心跳（检测被移除/重复注册；默认开）。 |
| `vanillaThirdPartyNeuter` | boolean | false | false | — | 对原版类里的 `[B.clone()` 做 NEUTER ⇒ registry/登录阶段崩（crash-22.08.42 实锤）。 / 要开需同时满足：本开关 true ＋ 游戏已就绪（`TBAgent.gameReadyConfirmed()`）＋ owner 是正常内部名。 |

## terminalbane.properties（共 197 个公开字段）

### A ★总闸/点名范围/守卫闸（19）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `attackOtherEntities` | boolean | true | true | — | 靶向·其他实体：范围斩同时清除铠甲架 / 画 / 矿车 / 船等非生物实体。 |
| `attackRange` | double | 64.0 | 32.0D | — | 右键范围斩杀半径（普通目标）。 |
| `bytecodeGuardEnabled` | boolean | true | true | — | 字节码防御总开关（线程拦截 / 类加载器守护 / 看门狗 / 危险技术审计）。 |
| `clientHooks` | boolean | true | true | — | 【车45CF ·修565】★客户端钩子总闸（诊断/最小影响用）★：false ⇒ 客户端**对抗类**钩子一律早退（对第三方的渲染写回/HUD/输入/提示）。**不含我方内容注册**（接手轮 2026-10-15：剑的模型 loader 与自家着色器已解耦，不再被本闸连坐 —— 连坐的实测后果是剑变空模型）。 |
| `codeDefense` | boolean | true | true | — | ------------------------------------------------------------------ 代码对抗（通用） / 「代码对抗」总开关（默认开）：通用底层攻防，**不针对任何 mod**（只看来源 / 行为）。 |
| `commandGuard` | boolean | *未写入* | true | — | 【修340-W10 命令守卫】非玩家发起的危险命令（/clear、/kill、/tp、/attribute、/gamemode…）且目标含选择器 / ⇒ 告警（命令层是绕开所有 Java 防线的官方后门）。默认开：只告警，不拦。 |
| `counterLevel` | int | 2 | 2 | — | 【修459 总档位】力度总闸门：0=观测 1=常规 2=强硬(默认，关键防线地板拉高) 3=锁死（再拉满一批）。 / 学「回响物语2.0.0」的八开关体系：**只提高、不降低**，不碰你手动关掉的普通功能开关。 |
| `dataWriteGuard` | boolean | true | true | — | 【第32轮修154】玩家数据写守卫（学 diexv 血量劫持的反面）：第三方写“我方玩家的同步数据” → 取消 + 记账。 |
| `defenseEnabled` | boolean | true | true | — | 防御总开关（带剑时：免伤 / 免死 / 回血 / 清负面…）。 |
| `fancyUi` | boolean | false | true | — | ------------------------------------------------------------------ 视觉 / 华丽 UI 总开关（终端 · 全息风）。 |
| `inputFaceGuard` | boolean | *未写入* | true | — | 【修362-W28】输入 / 画面守卫（`keyAttack` 等被换 ⇒ 剑不能用；`fov`／`renderDistance`／ / `mouseSensitivity`／`gamma` 越界 ⇒ 夹回合法值）。 |
| `modeGuardFix` | boolean | *未写入* | true | — | 【修353-W20 游戏模式守卫】你的游戏模式被**改成别的**（尤其 SPECTATOR／ADVENTURE ⇒ 剑直接失效） / ⇒ 自动**还原为首次见到的基线模式**（默认开）。关掉＝只告警。 |
| `playerIdentityGuard` | boolean | *未写入* | true | — | <p>注：W31（守卫异常率）与 W32（自愈抖动）是**纯观测**（用现成计数，零侵入）， / 没有独立开关——它们只在 {@code GuardPulse.audit} 里采样，不改任何行为。 |
| `safeSlay` | boolean | true | true | — | 友军保护：自动斩杀（范围斩 / 连锁 / 清扫）跳过动物、村民、傀儡、水生 / 环境生物、已驯服宠物与命名生物。 |
| `sneakReleaseSweep` | boolean | true | true | — | 潜行 + 松开右键：大范围连坐处决。 |
| `specialRange` | double | 128.0 | 128.0D | — | 右键范围斩杀半径（强敌：Enemy / 高血生物）。 |
| `sweepLimit` | int | 256 | 256 | — | 范围斩 / 清扫单次上限。 |
| `swordGuardOrb` | boolean | false | true | — | 【第32轮修106】剑·守卫光球：持剑时长出 3 颗光球环绕你，每 2 秒自动处决 10 格内最近的敌人（学「DiexvDream」暮光剑的 5 魔法球）。 |
| `swordStallRadius` | double | 16.0 | 16.0D | — | 【第32轮修114】时序删去半径（格）：按住右键时被「停住」的范围。 |

### B 反注入/字节码/mixin/封印（5）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `nativeDeny` | boolean | true | true | — | 【第32轮修219】原生层拦截：第三方 System.load(可写目录的 .so) → 拒绝（配 HookBridge.tbLoad）。 |
| `renderObjectGuard` | boolean | *未写入* | true | — | 【修361-W27】渲染管线对象守护（`gameRenderer`／`levelRenderer`／`entityRenderDispatcher`／`window` / 被掉包 ⇒ 反换回；**对象层**，不含 shader/pipeline 战）。 |
| `restoreClasses` | boolean | true | true | — | 反注入（字节码还原）：agent 侧缓存「基准字节码」，被注入/重定义时还原。 |
| `techScan` | boolean | false | true | — | 危险技术审计：扫 JNA / ASM / Javassist / Unsafe / Mixin 痕迹并记录**来源**。 |
| `threadIntercept` | boolean | true | false | — | 第31轮修16：**默认改为 false** —— 它会把启动器/框架的基础设施线程（cacio 的显示·输入事件泵、 / authlib-injector 的本地认证代理、FML 的配置监听）当成"第三方"打断，表现为**动不了 / 认证超时**。 |

### C 物品/背包/槽位/掉落（19）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `containerObjectGuard` | boolean | *未写入* | true | — | 【修363-W29】容器 / 物品栏对象守护（`Inventory`／`InventoryMenu` 被掉包 ⇒ 补剑/回滚/强同步 / 会「调用成功但无效」）。 |
| `haloPickup` | boolean | false | false | — | 拾取光环：持剑时自动吸收周围 8 格掉落物。 |
| `invGuard` | boolean | true | true | — | 防清包：**第三方**发起的清空背包 → 取消（背包被掉包时自动还原）。 |
| `leftClickHitAny` | boolean | true | true | — | 【第32轮修139】左键击中**任何实体**（含掉落物 / 经验球 / 船等原版"打不到"的目标）→ 清除 + 雷电（学「永爱之刃」左键）。 |
| `lifeSourceTrace` | boolean | true | true | — | 【第32轮修216】承载物保活源定位：反复把目标重建回来的"非实体承载物"（物品 tick / capability / 调度器）→ 定位并落盘。 |
| `lootImmortal` | boolean | false | true | — | 掉落物永生：掉落物不再随时间消失（age 归零）。 |
| `noDeathPenalty` | boolean | true | true | — | ------------------------------------------------------------------ 接管：世界 / 死亡保护：死后物品 / 经验不掉（keepInventory 强制；关掉恢复原值）。 |
| `rightClickClearItems` | boolean | true | true | — | 右键顺手清除半径内的掉落物。 |
| `slotRollback` | boolean | true | true | — | 【第31轮修12】槽位级背包回溯：某槽被第三方物品顶替（三条铁证齐）→ 写回原物品（默认开）。 |
| `swordDigPickup` | boolean | false | true | — | 【第32轮修104】剑·信息归寂：用剑挖掉的方块 → 掉落直接飞进背包（学「超现实幻想」的 STARLIGHT_RE）。 |
| `swordDropGuard` | boolean | true | true | — | 【第32轮修101】剑·自我本源：掉出去的剑不销毁（防爆/防火/防仙人掌；加入世界即免疫 + 每 2 秒维护）。学「永爱之刃2.2」的物品永存。 |
| `swordDropMultiplier` | int | 1 | 1 | — | 【第32轮修104】剑·掉落/经验倍率（1~5）：处决必掉补跑时按倍率抽 N 次 + 经验×N（只作用于「补跑」部分；1=关）。学「超现实幻想」的 ×5。 |
| `swordForceDrop` | boolean | true | true | — | 【第32轮修102】剑·处决必掉：处决「写 0 血仍读回 > 0」的架空目标时，手动补跑一遍掉落表 + 经验（专治「死了不掉东西」）。学「永爱之刃2.2」的 forceDropLoot。 |
| `swordGuard` | boolean | true | true | — | 佩剑守护：背包里的剑被第三方清除 → 重建。 |
| `swordHoverArc` | boolean | true | true | — | 【第31轮修70】鼠标悬停渲染：物品格上的旋转电弧光环 + 提示卡外圈光环。 |
| `swordKeepEnchants` | boolean | true | true | — | <p>修77 为了不被 glint 挡住星空，把剑上的附魔一并清掉了 —— 那会导致「附魔台上附了魔，一进背包就没了」。 / 现在：附魔一律保留（照常生效），只是**默认不显示 glint**（见 {@link #swordGlint}）。 |
| `swordRefill` | boolean | true | true | — | 【第32轮修188】剑自恢复（默认开）：剑被清/丢失（附近无掉落）→ 1 秒内补发一把。 |
| `sysKeepInventory` | boolean | false | false | — | ===== 第31轮修32：可配置的「MC 系统」（gamerule 级）===== / 死亡不掉落（keepInventory=true）。 |
| `sysNoMobLoot` | boolean | false | false | — | 生物不掉落（doMobLoot=false）。 |

### D 渲染/客户端/粒子/HUD（42）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `bladeObjModel` | boolean | false | false | — | 【第32轮修144】把剑渲染成「永爱之刃」的3D刀模型（blade.obj）；false=回退原版贴图剑。 |
| `blockParticles` | boolean | true | false | — | 靶向·粒子：屏蔽全部粒子（客户端；默认关）。 |
| `buffAura` | boolean | true | true | — | 持剑光环：力量 / 速度 / 抗性 / 夜视 / 幸运（无粒子）。 |
| `clientObjectGuard` | boolean | true | true | — | 客户端核心对象守护：本地玩家 / 世界 / 字体对象被第三方掉包 → 写回。 |
| `critEffect` | boolean | true | true | — | 命中暴击表现（击退 + 粒子 + 音效）。 |
| `critParticles` | boolean | true | true | — | 【第31轮修34】暴击粒子（**保留**：用户要求「只保留暴击粒子」）。 |
| `fancySword` | boolean | false | true | — | 剑的华丽渲染（cosmic 三层：贴图 + 辉光 + 星空）。 |
| `fixPlayerBox` | boolean | true | true | — | 【第31轮修25】客户端玩家包围盒自愈：发现"零尺寸包围盒"就重建（零尺寸会让 collide() 吃掉位移）。 |
| `fixPlayerPos` | boolean | true | true | — | 【第31轮修26】客户端位置补写：游戏自身没推进位置（位移≈0 但速度明显）时，用 final 的 setPosRaw 自己推进。 |
| `ghostRenderHide` | boolean | true | true | — | 【第32轮修105】幽灵渲染隐藏：被处决过的目标名字若还在客户端渲染（残留/被重加），取消它的实体渲染 + 名牌（学「超现实幻想」的 RenderHideHandler）。 |
| `hitLightningFlashes` | int | 30 | 30 | — | 【第32轮修137】命中雷电的连闪次数（完全照抄「永爱之刃」= 30，0=原版 1~3 次）： / 30 次连闪约 1.8 秒爆完（每 tick 换一次形状的"狂闪"）。 |
| `hitLightningUseType` | int | 3 | 3 | — | 【第31轮修74】命中闪电的配色（useType）：0=主题色 1=青白 2=紫罗兰；【第32轮修138】3=动态彩虹（shader）4=金色（shader，照抄永爱 cosmic_gold）。 |
| `hitLightningVisualOnly` | boolean | true | true | — | 【第31轮修71】闪电是否只做视觉（true=不造成伤害、不点火/下雨天也不引雷）。 |
| `hitParticles` | boolean | false | false | — | ------------------------------------------------------------------ 第31轮修32：表现 / 命中粒子效果（默认关：用户要求「剑击中不再有粒子效果」）。 |
| `hudRescue` | boolean | true | true | — | 【修264 主攻】断罪补显条：HUD 快捷栏被吞槽时帧末层自绘补显（GUI 有剑/HUD 空的保底）。 |
| `klassGuardRestore` | boolean | true | true | — | <p>四道安全闸（详见 KlassGuard#checkStrict）：①仅第三方类 ②仅“原版类的子类” ③仅 6 处客户端指针 / ④同一位置最多 3 次（防拉锯）。关掉它则只告警不还原。 |
| `moveDiag` | boolean | false | true | — | 【第31轮修19】「移动体检」诊断：每秒打一行 客户端/服务端 状态（定位"动不了"用；默认开，查完可关）。 |
| `muteWitherSounds` | boolean | true | true | — | 【第32轮修202】凋零音效静音：把混沌凋灵借用的原版“凋零”声音周期性静音（客户端）。 |
| `packetGuard` | boolean | true | true | — | 数据包守护：拦「强制传送」包（客户端；防被服务端 / 对手拉走）。 |
| `posTrace` | boolean | false | true | — | 【第31轮修23】位置追踪器：谁在改客户端玩家的坐标（打调用栈；自带上限，不刷屏）。 |
| `renderAudit` | boolean | false | true | — | 【第32轮修242 a6】第三方渲染回调审计（枚举总线监听表，点名"假模型可藏在这里"的第三方渲染监听）。 |
| `renderAuditKill` | boolean | false | false | — | 【第32轮修242 a6】一键禁用：审计到第三方渲染回调直接 unregister（默认关——先审计看名单再开）。 |
| `rendererMute` | boolean | false | true | — | 【第32轮修291 · 取长补短】⑥世界覆盖渲染：帧末自绘覆盖层（状态条自证）。 / 【修303】在案类型的**实体渲染器哑火**（EntityRenderer 层：把在案类型的渲染器换成空渲染器 ⇒ 模型不画；出案自动还原）。 |
| `semanticKill` | boolean | true | true | — | 原版 AI、渲染、以及对手自己的"保护 / 复活"逻辑都会认为它死了。 / <p>只对"我们亲手处置过"的生效（客观判据），玩家绝不受影响；我们自己读写目标时自动放行。 |
| `shaderLazyLoad` | boolean | true | true | — | 【修247】着色器懒加载：只注册当前配置真用得上的（剑层按 fancySword、剑闪电按 swordLightning、雷 shader 按 hitLightningUseType）；false=全量注册。 |
| `slayLightning` | boolean | true | true | — | 斩杀闪电：手动处决时目标位置出现（纯视觉、不引燃）闪电。 |
| `slayLightningLikeForever` | boolean | *未写入* | true | — | 【修447】击杀闪电照「永爱之刃」形态：每次击杀都劈 + 多道彩虹环绕（忽略概率/节流/去重）。 |
| `slayLightningMinMs` | int | 1200 | 1200 | — | 【修310】击杀闪电降量②：全局时间节流（毫秒，默认 1200 ⇒ 连杀时最多 1.2 秒一道）。 |
| `slayLightningPercent` | int | 35 | 35 | — | 【修310】击杀闪电降量①：概率（0-100，默认 35 ⇒ 约三分之一的击杀才劈；100=每次都劈）。 |
| `slayLightningSamePoint` | boolean | *未写入* | true | — | 【修449】击杀闪电是否“都劈在同一个点”（默认 true＝照永爱实测形态；false＝环绕散开）。 |
| `superForceRender` | boolean | *未写入* | true | — | 【第32轮修291 · 取长补短】⑨超强制渲染：渲染层强制覆盖「假死死亡界面」。 |
| `swordBeamFx` | boolean | false | true | — | 【第32轮修104】剑·光束轨迹：处决命中时从玩家到目标画一道粒子光束 + 命中环（学「超现实幻想」的群星·终途；纯表现，自动节流）。 |
| `swordBlockAnim` | boolean | true | true | — | 【第32轮修171/183】蓄力举剑（默认开）：按住右键时把剑举到身前的“格挡姿态”客户端动画；关 = 不出姿态（格挡机制本身保留）。 |
| `swordLaserBeam` | boolean | false | true | — | 【第32轮修153】剑·绝对观测（学「DiexvDream」激光技能）：持剑且 32 格内有敌 → 每 3 秒自瞄一发（粒子柱 + 处决）。 |
| `swordLightning` | boolean | false | true | — | 【第31轮修70】剑身闪电层（仿 ArcaneVortex 的剑闪电；贴图当 mask，电弧由 core shader 算）。 |
| `swordParry` | boolean | true | true | — | 时序删去举剑中被**正面**攻击 → 取消伤害 + 弹刀演出（音效 / 横扫粒子 / 挥手） / + 把攻击者「停住」（普通 1.5 秒；衔尾裁决 3 秒）。 |
| `swordShardFx` | boolean | false | true | — | 【第32轮修106】剑·命中碎片：处决/命中时从目标身上炸出一圈碎片粒子（学「DiexvDream」体素剑的 Shard 碎片爆散；自动节流）。 |
| `swordSpace` | boolean | true | true | — | 【第31轮修75】剑身“深空底”：把剑体本身画成星空（照它家 cosmic_neo 的 mask 画法）。 |
| `swordStallClearFx` | boolean | true | true | — | 【第32轮修139】时序删去斩·净场动画：松开右键时清空全屏粒子（照抄「永爱之刃」右键松开的 attackParticle 效果）。 |
| `swordStormShield` | boolean | false | true | — | 【第32轮修153】剑·公理改写（学「DiexvDream」风暴虹吸护盾）：处决充能 → 满 200 激活 10 秒（吸收 + 风暴回击 + 粒子环）。 |
| `swordYaHoldClearFx` | boolean | true | true | — | 【第32轮修146】右键按住·粒子净空（照抄「永爱之刃」按住期间每 tick clearParticles）。 |
| `tooltipCosmic` | boolean | true | true | — | 【第31轮修71】命中即劈闪电（仿 ArcaneVortex 的 FoxBlade#summonLightningBolts）。 / 【第31轮修72】提示卡背景的“星空/宇宙底纹”（仿 ArcaneVortex 的 cosmic 层；GUI 里程序化画）。 |

### E 实体/清场/清扫/存储（27）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `allReturnSwap` | boolean | *未写入* | false | — | {@code EntityType} 反查撕碎 ⇒ 当时选了 B 路线（{@code allReturnStructural}，改 void/boolean 方法体）。 / 本开关只是把**备刀接上线**：只在「常规清场清不掉」时手动开；开了若崩，关掉即恢复（不动 jar、不动存档）。 |
| `attackBlockEntities` | boolean | true | true | — | 靶向·方块实体：右键清除周围「第三方方块实体」所在的方块。 |
| `attackerLedger` | boolean | true | true | — | 【第32轮修154】攻击者账本（学 diexv AttackerKill 的记账面）：记录“谁攻击了我方玩家”（情报，供体检显示）。 |
| `blockGuard` | boolean | true | true | — | 方块保护：第三方（无玩家实体参与）的方块破坏 → 取消（防拆家；装了机械 mod 请自行关闭）。 |
| `chainKill` | boolean | false | true | — | ------------------------------------------------------------------ 硬实力（剑） / 无穷湮灭：处决一个目标后，自动波及半径内的其他敌人。 |
| `entityListGuard` | boolean | true | true | — | 实体列表守护：世界的实体管理器 / tick 表字段被换 → 写回。 |
| `fieldPurge` | boolean | false | false | — | 持剑领域：持剑时每 2 秒自动净化周围 16 格的 mod 实体 / 方块实体（默认关）。 |
| `fixWorldTables` | boolean | true | true | — | 表写回：tick 表 / 实体索引表被换掉 → 自动写回。 |
| `immortalSlay` | boolean | true | true | — | 不死必杀：被处决但没死透的目标 → 每 0.4 秒补刀一次、最多 8 次，直到真正从实体表消失。 |
| `killFinishHoldMs` | long | *未写入* | 1800000L | — | 【修447】击杀后「类型按住」时长（毫秒，默认 30 分钟 ⇒ 复活型目标本局内回不来）。 |
| `killNotify` | boolean | true | true | — | 【修275】击杀播报：被剑消灭的生物在聊天栏公告（随机概念级裁决词）。 |
| `leftClickKill` | boolean | false | true | — | ------------------------------------------------------------------ 攻击 / 防御（剑本体） / 左键直接处决（onLeftClickEntity → 一刀必杀）。 |
| `purgeForeignBlocks` | boolean | false | true | — | 靶向·代码根除：摧毁「非原版」方块（类名非 net.minecraft 的方块，半径 ≤8）。 |
| `purgeForeignEntities` | boolean | false | true | — | 靶向·代码根除：清除「非原版」实体（类名非 net.minecraft 的实体）。 |
| `refSweep` | boolean | true | true | — | 【第32轮修218】引用面清尾：清场时顺带清掉藏在 ThreadLocal 里的目标引用。 |
| `resourceSentry` | boolean | true | true | — | 【第32轮修218】资源哨兵：tick 连续超时（≥2 秒 ×3）→ 自动降级重手段（保命优先于清场）。 |
| `respawnLock` | boolean | true | true | — | 【第32轮修204】通用复活锁：同 UUID 被清掉后又在 5 分钟内回来 → 自动升级为“复活型”（隔离+类型清场）。 |
| `storePersist` | boolean | true | true | — | 【第32轮修214】隔离档案落盘：重启 / 崩后不清空隔离期与类型清场。 |
| `suppressKill` | boolean | false | true | — | ------------------------------------------------------------------ 第31轮修33：通用压制/反击 / 通用压制击杀**：被处决却没死透的实体 → 压制期内持续按"阶梯"处理（不认名字，只认 UUID）。 |
| `suppressSeconds` | int | 12 | 12 | — | 压制期秒数（超时自动放行）。 |
| `suppressUntilGone` | boolean | true | true | — | 开了本项：压制期"过期"后不放手，而是**每轮续 3 秒**，直到连续 3 秒完全看不到它 / （= 真消失）才报"压制成功"并放行；上限 10 分钟（防止永久锁死名单）。 |
| `swordStall` | boolean | true | true | — | 非玩家实体「停住」（tick 短路 → AI / 物理 / 全部代码停摆）；**松开** = 发动形而上否决。 / 潜行时按住 = 同样时序删去，松开 = 含玩家的连坐处决（PVP）。关掉则恢复旧「按下即斩」。 |
| `swordYaHoldPurge` | boolean | true | true | — | 【第32轮修146】右键按住（蓄力中）·永爱式全清：500 格内目标逐 tick 处决（学「永爱之刃」onUseTick）。 |
| `swordYaHoldPurgeInterval` | int | 1 | 1 | — | 【第32轮修146】右键按住·永爱式全清的执行间隔（tick；1=每 tick，照永爱）。 |
| `swordYaHoldPurgeLimit` | int | 200 | 200 | — | 【第32轮修146】右键按住·永爱式全清的单次上限（保险阀）。 |
| `typeConsecrate` | boolean | true | true | — | <p>命中后：该类型进入"类型清场"——全维度全灭 + 「加入世界」直接拒绝 + 每 tick 清理， / 5 分钟内持续有效（每次命中自动续期）；60 秒内被清 8 次仍在刷 ⇒ 立刻连坐（不必等阶梯爬到 L5）。 |
| `typeHunt` | boolean | true | true | — | 类型追猎（复活压制）：被处决过的实体类型，60 秒内在处置点附近出现的新个体 → 直接拦截。 |

### F 线程/进程/原生/加载器/仪器（3）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `tcclGuard` | boolean | true | true | — | 类加载器守护：Server / Render / main 线程的 contextClassLoader 被换成第三方 → 写回。 |
| `threadChop` | boolean | false | false | — | 【车45AV · 修543】**拆线程开关**（默认关）：开＝旧行为（每 10 秒扫线程名含 ssthread/supersteve 的线程并 interrupt）；关＝**只记账不打断**（去掉对手线程反复重建的 churn）。 |
| `watchdog` | boolean | true | true | — | 看门狗：主逻辑长时间无心跳（疑似死循环）→ 报警 + 写线程快照。 |

### G 审计/日志/台账/探针（1）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `guardPulseReport` | boolean | true | true | — | 【车45BJ ·修554】防线自证日志（修262）——30 秒对账的【变】行与 10 分钟摘要是否落盘。 / 关掉只停“正常播报”，**探针冻结告警仍会打**（那是关键事件）。 |

### H 剑技/能力/特效/属性（32）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `abilityBaselineFix` | boolean | *未写入* | true | — | 【修358-W24】玩家 abilities 基线（`invulnerable`／`mayfly`／`instabuild`／行走·飞行速度被改 ⇒ 还原）。 / ★这条的实战价值：`invulnerable=true` 让处决免伤、`flying=true` 把虚空救援骗开。默认开。 |
| `attrGuard` | boolean | true | true | — | 属性守护：玩家基础属性（移速 / 攻击 / 血上限 / 攻速 / 护甲 / 攻距…）被改 → 写回。 |
| `breakCustomDefense` | boolean | true | true | — | 【第32轮修195】“自定义体系”破防：处决 / 压制时清目标的自定义无敌墙（int/long 名含 invulnerab/invincib）与自定义血量（ssSetHealth→0）。 |
| `hitLightning` | boolean | true | true | — |  |
| `hitLightningCount` | int | 3 | 1 | — | 【第31轮修71】每次命中召唤几道（1~8）；【第32轮修137】完全照永爱 = 每次 1 道。 |
| `hungerFree` | boolean | true | true | — | 免饥饿：持剑时饥饿值恒满。 |
| `immuneDamage` | boolean | true | true | — | 带着剑免疫一切伤害（虚空除外）。 |
| `immuneDeath` | boolean | true | true | — | 带着剑免疫死亡。 |
| `lifesteal` | boolean | false | true | — | 击杀回满血：每处决一个目标，攻击者立刻回满生命。 |
| `lockWeather` | boolean | false | false | — | 天气锁晴：停止天气循环 + 清当前雨 / 雷暴。 |
| `reflectSlay` | boolean | false | true | — | 碰剑者死：金身挡下伤害时，反杀攻击者（非玩家生物）。 |
| `regenPerTick` | float | 2.0 | 0.5F | — | 每 tick 回血速度（0 = 不回）。 |
| `scrubCustomData` | boolean | true | true | — | 【第32轮修105】清自定义同步数据：处决时把目标「非原版」的 int/float 同步数据值写 0 并广播（学「超现实幻想」的 clearExternalEntityData）。 |
| `slayLightningBurstCount` | int | *未写入* | 1 | — | 【修447】「永爱形态」的道数（环绕目标，默认 3，间隔 120°）。 |
| `speedBonus` | double | 0.0 | 0.25D | — | 移动速度加成（+x%；0=关）。 |
| `swordArrowReflect` | boolean | true | true | — | 【第32轮修101】剑·因果断绝：持剑时把附近射来的箭/投掷物原路弹回（算你的）。学「永爱之刃2.2」的 ArrowReflector。 |
| `swordBloodSentinel` | boolean | true | true | — | 【第32轮修107】血量哨兵：带剑时，血量被外部异常改写（≤0 但没死 / NaN / 越界）→ 立即回满 + 记账（学「DiexvDream」的防打击体系思路）。 |
| `swordEnchants` | boolean | true | false | — | ------------------------------------------------------------------ 接管：神剑 / 满配附魔：剑自动补满附魔（9 种 10 级）。 |
| `swordGlint` | boolean | true | false | — | 【第32轮修83】附魔光效（glint）：默认 **false** —— 光效会盖在剑身星空上（用户此前反馈「星空被挡住」）。 |
| `swordIdentityFix` | boolean | *未写入* | true | — | ⇒ **自动换回真剑**（原来只告警 ⇒ 玩家会一直带着"看起来是剑但金身不生效"的假剑）。 / <p>判据收窄到「注册名含 bane_sword / 显示名与我方剑一致」⇒ 普通铁剑或其它 mod 的剑**不在判据内**（零误伤）。 |
| `swordJumpGuard` | boolean | false | true | — | 【第32轮修102】剑·跳跃无敌帧：跳跃后 10 tick 内免伤（受击事件层取消）。学「永爱之刃2.2」的 Untouchable。 |
| `swordLockOn` | boolean | false | true | — | 【第32轮修102】剑·锁定目标：持剑 + 潜行时自动锁定 12 格内最近敌人并把视角平滑拧过去。学「永爱之刃2.2」的 LockOnManager。 |
| `swordOmniTool` | boolean | true | true | — | 【第32轮修101】剑·底层重定义：剑 = 全能工具（∞挖掘速度 + 一切方块都是"正确工具"⇒都可挖掉）。学「永爱之刃2.2」。 |
| `swordParryFreezeSeconds` | double | 1.5 | 1.5D | — | 【第32轮修135】格挡冻结（秒）：普通格挡把攻击者停住多久（完美 = 双倍）。 |
| `swordParryJustSeconds` | double | 0.6 | 0.6D | — | 【第32轮修135】衔尾裁决窗口（秒）：进入时序删去后这么久内被攻击 = 衔尾裁决（双倍冻结 + 1 秒无敌）。 |
| `swordParryPulse` | boolean | false | false | — | 【第32轮修183】被击弹刀脉冲（默认关）：举剑时被正面攻击 → 剑向上猛挑一下的演出；关 = 无被击动画。 |
| `swordStallSeconds` | double | 60.0 | 60.0D | — | 【第32轮修114】最长蓄力（秒）：按住右键最多停多久，到点自动发动。 |
| `swordSweep` | boolean | true | true | — | 我们自己在服务端按**视线 ±60° 圆锥 + 半径**找最近的可处决生物并直接处决。 / <p>用来治"对手让自己选不中"（不可拾取 / 空判定箱 / 取消 hurt）⇒「剑打不中她」。 |
| `swordSwingBroadcast` | boolean | true | true | — | 【第32轮修146】左键挥剑·100 格广播攻击包（照抄「永爱之刃」onEntitySwing）。 |
| `unbreakableSword` | boolean | true | true | — | 永不磨损：剑的耐久始终满。 |
| `voidDescent` | boolean | true | true | — | 【第31轮修14】虚空出生平台守护：接管原版 void_start_platform（修坐标溢出） + 平台缺失时兜底补齐（默认开）。 / 【修275】虚空放行：持剑玩家跳虚空 = 主动下坠——四层救援/免死全部让路（可跳下虚空）。 |
| `zeroCooldown` | boolean | true | true | — | 攻击零冷却：持剑时攻击蓄力始终满格（刀刀满伤害）。 |

### I 事件总线/命令/聊天/UI（4）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `blockBusSwap` | boolean | true | true | — | 总线写回：事件总线被换成假总线 → 写回真总线。 |
| `commandGuardBlock` | boolean | *未写入* | false | — | 【修340-W10】上面命中时是否**直接拦截**该命令（默认 false：防误伤命令方块机关 / 正常玩法）。 |
| `fieldIsolationRewrite` | boolean | *未写入* | true | — | 【第32轮修291】字段隔离：是否把被外部改动的关键开关**回写**成基线（默认关，避免误伤 K 菜单操作）。 |
| `unblockCommands` | boolean | true | true | — | （实测：pig2mod 在"服务器负载重 / 命令来自其它模组"时会 {@code setCanceled(true)}， / {@code /say} 等会直接"没反应"）。开着：我们在**最低优先级**再查一次，把被取消的命令恢复。 |

### J 其它（45）

| 键 | 类型 | 现值 | 默认 | 范围 | 说明 |
|---|---|---|---|---|---|
| `allReturnEnabled` | boolean | false | false | — | 开启后：普通左键命中目标 ⇒ 把该**实例**换成“所有方法空返回”的副本（{@link com.terminalbane.core.AllReturn}）， / 不杀死、不改对手的类、绕开对手 transformer。默认关（避免误伤与意外）。 |
| `allReturnLevel` | int | 2 | 1 | — | 【修402】全返回档位：1=只压 void（隐蔽） 3=所有方法（彻底）。 |
| `attackFakePlayers` | boolean | true | true | — | 【第31轮修34】**假玩家也打**：目标若是 Player 但**不是真玩家**（没有连接 / 不在玩家列表）→ 当普通怪物处理。 |
| `attrBaselineFix` | boolean | *未写入* | true | — | <p>红队第四轮 W13：我方「补血到满」用的是 {@code getMaxHealth()} ⇒ 若基线被改小（如 1），金身形同虚设。 / 若你的整合包里确有「合法改血量」的 mod，请把本项关掉（改成只告警）。 |
| `chainRange` | double | 4.0 | 4.0D | — | 无穷湮灭半径（格）。 |
| `chunkHeartbeat` | boolean | true | true | — | 区块护航：玩家周围 3×3 区块定期保活（世界更新不掉线）。 |
| `clearEffects` | boolean | true | true | — | 持续清掉负面效果。 |
| `clearOrbs` | boolean | true | true | — | 靶向·经验球：右键顺手清除经验球。 |
| `fallFireImmune` | boolean | true | true | — | 免摔 / 免燃 / 免溺水。 |
| `fieldIsolation` | boolean | *未写入* | true | — | 【第32轮修291 · 取长补短】②字段隔离：关键开关守护（默认只告警，见 FieldIsolation）。 |
| `fieldRollback` | boolean | true | true | — | 字段回溯：玩家经验 / 等级被清零 → 回滚到快照。 |
| `forceSpawnRescue` | boolean | false | false | — | 【车45AV · 修544】**强制生成通道**（默认关）：开＝右键手持「蛋」绕过 use 链直连服务端 `addFreshEntity`（修487 车24 的调试通道，现按用户要求停用）。 |
| `gameruleGuard` | boolean | true | true | — | 游戏规则守护：关键 gamerule 被改 → 写回。 |
| `idlePatrol` | boolean | true | true | — | 【第32轮修217】空转期巡查：隔离名单还在时，不等它冒头也每 5 秒低强度扫一遍（治"隐忍型"）。 |
| `kickGuard` | boolean | true | true | — | 防踢 / 防断：**第三方**发起的踢出 / 断开 → 取消。 |
| `klassGuard` | boolean | true | true | — | 类指针守护：关键对象（玩家/世界）的类被换（类指针劫持）→ 告警 + 记录。 |
| `lightSentry` | boolean | *未写入* | true | — | 【修360-W26】光照哨兵（**露天**却天空光 &lt; 4 ⇒ 物理不可能 ⇒ 疑光照被抹，触发重算）。 |
| `lockTime` | boolean | false | false | — | ------------------------------------------------------------------ 接管：法则 / 时间停滞：daylightCycle=false（关掉恢复）。 |
| `noMobSpawn` | boolean | false | false | — | 禁止刷怪：doMobSpawning=false。 |
| `positionGuard` | boolean | true | true | — | 坐标守护：同维度异常大位移（第三方拉人）→ 拉回原位。 |
| `reachBonus` | double | 0.0 | 2.0D | — | 攻击距离加成（格；0=关）。 |
| `retaliateLadder` | boolean | false | true | — | 反击阶梯**：谁对我造成过伤害 → 也进压制名单（谁打我我打谁）。 |
| `serverObjectGuard` | boolean | *未写入* | true | — | 【修357-W23】服务端侧核心对象守护（`ServerPlayer.connection` / `gameMode` 被掉包 ⇒ 反换回）。 |
| `storeObserve` | boolean | true | true | — | 【第32轮修214】放行前复核（观察窗）：隔离期满但最近 60 秒还见过它 → 续隔离（不算真放行）。 |
| `storeSentinel` | boolean | true | true | — | 【第32轮修214】存档哨兵：拦"从存档 / NBT 重生"的目标（EntityType.loadEntityRecursive 出口）。 |
| `stubbornScrub` | boolean | true | true | — | ③把它从自己类的静态存活名单里摘掉。学 ArcaneVortex 的 Traversal/SetAllBooleanField/Pig2Remover 组合拳； / 只扫 mod 自己的类层级（不动原版字段），玩家永远跳过。 |
| `swapOverlay` | boolean | *未写入* | true | — |  |
| `sweepRange` | double | 6.0 | 6.0D | — | 自带判定的半径（格）。 |
| `sysAllowSpawn` | boolean | true | true | — | 取消禁生成 / 允许刷怪**：强制 doMobSpawning=true（noMobSpawn 优先）。 |
| `sysImmediateRespawn` | boolean | false | false | — | 立即重生（doImmediateRespawn=true）。 |
| `sysNoFallDamage` | boolean | false | false | — | 关闭摔落伤害（fallDamage=false）。 |
| `sysNoFireTick` | boolean | false | false | — | 关闭火蔓延（doFireTick=false）。 |
| `sysNoInsomnia` | boolean | false | false | — | 关闭幻翼（doInsomnia=false）。 |
| `sysNoMobGriefing` | boolean | false | false | — | 生物不破坏地形（mobGriefing=false）。 |
| `sysNoRegen` | boolean | false | false | — | 关闭自然回血（naturalRegeneration=false）。 |
| `sysNoVinesSpread` | boolean | false | false | — | 藤蔓不蔓延（doVinesSpread=false）。 |
| `teleportGuard` | boolean | true | true | — | 传送守护：第三方发起的「玩家传送」→ 取消（防被拉走 / 拉进虚空）。 |
| `typeHuntRadius` | double | 64.0 | 64.0D | — | 类型追猎半径（格）。 |
| `uiSmooth` | boolean | true | true | — | </ul> / 想要满特效：把它关掉即可（回到修85 之前的画法）。 |
| `vanillaUi` | boolean | true | true | — | 按钮/开关/滑条/页签全部回退到原版绘制（扁平灰按钮），行背景不再画圆角/霓虹/渐变，顶栏不再用玻璃面板。 / <p>关掉它 = 回到「终端·全息」皮肤（圆角 + 青蓝描边）。 |
| `voidPlatformFix` | boolean | true | true | — |  |
| `voidPlatformRadius` | int | 16 | 16 | — | 【第31轮修14】虚空出生平台半径（格；原版 16 → 33×33。世界生成期最多按 24 用，更大靠加载后兜底）。 |
| `voidRescue` | boolean | true | true | — | 【第31轮修22】虚空救援：超平坦/虚空世界里「半空卡死 4 秒」或「掉出平台」→ 自动拉回平台面。 |
| `worldGenGuard` | boolean | *未写入* | true | — | 【修364-W30】世界生成守护（种子被改／生成器被掉包 ⇒ 只告警，不强行还原）。 |
| `worldReadGuard` | boolean | *未写入* | true | — | 【修359-W25】区块 / 读世界守护（区块源被掉包、玩家所在区块读不到 ⇒ 告警 ＋ 强制加载兜底）。 |
