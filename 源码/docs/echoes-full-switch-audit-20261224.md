# 回响物语完整拦截开关矩阵审计（Echoes full switch audit）

日期：2026-12-24（第四轮 · task-12） · 审计：coverage-analyst · 只读审计（未改生产源码）
覆盖：EchoesOFLegendRebuild 源码（1.0.0，commit 939c9e5）+ 本机 2.0.0 反编译（逆向-回响物语2.0.0-20261224）+ 我方 round3 现状 + 进行中的 task-10/11（截至 10:50 UTC）。

参考：对比-回响物语-拦截手段-20261224.md（§1-§9）、审计-回响源码补充-20261224.md、docs/playerargguard-vs-echoes-review-20261224.md、交接-新对话-20261224-第三轮-玩家参数闸.md。
源码：EchoesOFLegendRebuild-源码-20261224/echoes-of-legend/src/main/java/com/echoxy/agent/*.java；2.0 在 逆向-回响物语2.0.0-20261224/src-module/net/mcreator/echoesoflegend/agent/**。

---

## 0. 结论摘要

1. 回响 1.0 的 Java 层开关在 EchoAgent 与 EchoGuardTransformer 中默认几乎全 true；2.0 client_config 除 serviceclean/classloader/filelocker/jvmti_lockdown_full/jvmti_restart 外全 true；gate_flags 缺失时 ALL_ON_WHEN_MISSING 大多 true。
2. 我方 round2/3 已对等：软空壳/全返回（echoSoftShell → structuralMode=ALL + AllReturnAuto/BytecodeEditor）、调用点剥除（reflect/unsafe/thread/thread-call/bytecode API/file IO/exit 基础守卫 + echoGlobalCallStrip）、Mixin 事后抹除（echoGlobalMixinStrip + mixinGuard）、事件监听清除（echoGlobalEventGate + BusGuard）、datapack 空 key（echoDatapackNullGuard）、CFT 自保（CftShield/ForeignCftDefense/Neutralizer/TransformerHeal）、PlayerArgGuard（回响没有的新增层）。
3. task-10/11 已补齐 Java 层 5 项：echoClinitCatch、echoFmlSink、echoModelFallback、echoFieldProtect、echoLoopGuard（agent 默认 true；mod 默认 true + 配置/UI/热写）。
4. （10:46 已修，已复核）echoFieldProtect 原用 Mojmap 名 "removalReason" 匹配，生产运行时该字段为 SRG 名 f_146795_，仅写 Entity.removalReason 的第三方类不会被剥除（预筛也找不到）；agent-health 已改为 owner+desc + 双名（removalReason/f_146795_）匹配并补 SRG 运行时测试。EVENT_BUS 项正常。回响按描述符匹配（EchoFieldProtect byDesc）。
5. （10:46 已修，已复核）EchoIntercept.process 现按 ClassOrigin.fromMods/fromWritable 判第三方；包名伪装成框架但 jar 在 mods/ 的第三方类（如 net.minecraft.FantasyBoundary.*）也吃 clinitCatch/fieldProtect，并已加伪装类测试。Echoes 1.0 的 clinitCatch 属于 softShell 内部；我方 echoClinitCatch 独立于 echoSoftShell（关软壳仍吞所有第三方 clinit，范围更宽；默认 true 需文档/风险）。
6. task-10 跟踪表 TRACK_MAX=400、maintain 每次热重转 8 个候选；大包翻开关时其余类等下次加载；Echoes 是 getAllLoadedClasses 全量重转。可接受但需记录/调大。
7. 运行期同步风险（mod 侧）：AgentBridge.runtimeOnly 对不存在的 agent 字段也返回 true（pushRuntime 静默忽略未知键）。若 task-11 mod 与未带 5 键的旧 agent 同装，EchoSwitches.pushPorted 会记“已热写”但 agent 未生效，本局不再重试；line() 的 runtimeValue 显示 "?"。必须成对部署，或 pushPorted 回读校验后才置 last。
8. task-10 测试：build17 后 Task10Test **93 PASS / 0 FAIL**（已含 SRG f_146795_、伪装第三方、clinit 抛 Error、首次 maintain lastHot、ModelFallback helper 抛 LinkageError、loopGuard 不中断运行中线程、ForeignCftDefense 重贴 echo 证明）；build13 曾因 AtomicLong+1L 编译失败，build14/15/16/17 已过；最新 agent 产物 md5 e64f53298cc7c24599d62213f4795bb7（1,195,413 B，未装机；round3 装机版 2aaabf82 无 echo 键）。仍缺：开关关后字节真正复原、>400 候选、FML 目标名已用 Forge 47.4.20 fmlcore/javafmllanguage/universal 实 jar 核对通过（见 §4.1）。
9. task-11（mod）已完成：BaneConfig 5 字段默认 true + BaneConfigIO + KeyNames + BanePagesExtra 5 复选框/全开全关 + EchoSwitches runtimeOnly 热写 + ModelFallbackSupport（常见部件名/空模型/计数）。UI “未移植”说明偏旧；“全部关闭”只关 echo*，allReturnEnabled 仍 true，allReturnAuto 仍生效，需文案/行为对齐。
10. 未移植/不适用：Mixin 引擎层先手（MixinConfigShell/applyMixin 白名单）、ModLauncher/CoreMod/ITransformer 先手、主动线程清理（stop/suspend）、服务清理/服务表守卫、吞没事件总线（我方守真总线）、Windows 原生层（JVMTI/GDI/看门狗/重启）、ClassLoader/PremainEater/FileLocker/ProcessProtector、Marker 占位、argAudit、2.0 megaint/wrapall/totalint 全量模式。最大 Java 缺口仍是 Mixin 引擎先手与事件分发层闸门（我方是摘监听，不是 dispatch 跳过）。

---

## 1. 矩阵 A：Echoes 1.0 开关（任务点名 24 项）

Echoes 默认：EchoAgent.readBool（echoxy.agent.*，缺省 true）；EchoGuardTransformer.configure/readSystemBool（缺省 true）。
我方默认/现状：agent=/sdcard/FCL/terminalbane-agent.properties（10:37 读）；mod=versions/1.20.1-Forge580/config/terminalbane.properties（pre-task-11）。

| # | Echoes 开关 | 默认 | 回响行为 | 我方对应 | 状态 | 说明 |
|---|---|---|---|---|---|---|
| 1 | selfheal | true | 200ms 重挂自身 CFT | KeepAlive/Heartbeat/TransformerHeal/ensureLast/PremainGuard（常开） | 已对等（更强） | 无开关 |
| 2 | purge（EchoAgent） | true | 200ms 物理摘外来 CFT | ForeignCftDefense/TransformerEvictor/Neutralizer | 已对等 | round2 |
| 3 | purgeEnabled（Transformer） | true | 清空第三方 void/基本类型方法体 | AllReturnAuto/BytecodeEditor 全返回；echoSoftShell | 已对等 | 设备 echoSoftShell=true/allReturnEnabled=true；agent allReturnAuto 由 mod 启动 runtimeOnly 置 true |
| 4 | danger | true | 剥 System.exit/Runtime.halt/Thread.stop | exitGuard/threadBlock + @third 规则 + HostileMethodShield | 已对等 | 设备 true |
| 5 | shell | true | 第三方整类 softShell | echoSoftShell → structuralMode=ALL + allReturnAuto/Structural + AllReturnAuto/BytecodeEditor | 已实现，默认不同 | 我方 echoSoftShell 源码默认 false；当前设备 true |
| 6 | allReturn | true | 第三方方法全返回/调 super | allReturnAuto/allReturnStructural + AllReturnAuto + BytecodeEditor | 已对等 | 当前设备 allReturnEnabled=true |
| 7 | clinitCatch | true | 第三方 <clinit> 包 catch(Throwable) | task-10 echoClinitCatch（AgentConfig/Mod 默认 true；EchoIntercept.VoidCatchVisitor） | 已实现（待实机） | 独立于 echoSoftShell；伪装类已处理；已补 Error 测试 |
| 8 | eventGate | true | ASMEventHandler.invoke 层跳过第三方 handler（注册事件放行） | echoGlobalEventGate（mod 默认 false，当前设备 true）→ 每 500ms BusGuard.purgeThirdPartyListeners；BusGuard 会话摘监听常开 | 部分对等（策略不同） | 摘监听≠dispatch 跳过；自建总线/动态再注册可能漏；无注册白名单语义 |
| 9 | fieldProtect | true | 剥第三方 PUTFIELD/PUTSTATIC 到 MinecraftForge.EVENT_BUS 与 Entity.removalReason（按 desc） | task-10 echoFieldProtect（FieldStripVisitor）+ BytecodeEditor EVENT_BUS 静态写保护、BusGuard 写回、DeathGuard removal | 已实现（SRG 已修；待实机） | owner+desc+双名匹配（removalReason/f_146795_）；10:46 已复核；见 §4.1 |
| 10 | mixinStrip | true | 宿主内第三方 handler$/mixin$ 抹除；2.0 另有 Mixin 引擎先手/配置空壳 | echoGlobalMixinStrip（mod 默认 false，当前设备 true）→ agent applyGlobalMixinStrip（agent config false 由 mod runtimeOnly 置 true）+ mixinGuard（默认 true） | 部分对等 | 事后抹除，无引擎层先手 |
| 11 | modelFallback | true | EntityModelSet.bakeLayer 缺层 / ModelPart.getChild 缺件 → 空模型 | task-10 echoModelFallback（ModelCatchVisitor，默认 true）+ task-11 ModelFallbackSupport | 已实现（待实机） | 仅客户端；resource probe；handler 未包 LinkageError |
| 12 | reflectStrip | true | 剥第三方反射调用点 | reflectGuard（默认 true）+ interceptWhile + 规则 | 已对等 | 设备 true |
| 13 | unsafeStrip | true | 剥第三方 Unsafe 调用点 | blockThirdPartyUnsafe + unsafeEnumGuard（默认 true） | 已对等 | 设备 true |
| 14 | threadStrip | true | 剥第三方线程创建/启动 | threadBlock/threadMark/poolGuard（默认 true） | 已对等 | 设备 true |
| 15 | threadCallStrip | true | 剥 Thread.suspend/resume 等 | @third Thread|suspend/resume=NEUTER + HostileMethodShield | 已对等 | threadBlock=true 时 |
| 16 | bytecodeApiStrip | true | 剥 Javassist/ClassLoader/字节码 API | defineGuard（默认 true）+ Lookup.defineClass/defineHiddenClass/find* 等规则 + HostileMethodShield | 机制对等，当前设备未生效 | 设备 agent defineGuard=false；echoGlobalCallStrip 的 CALL_STRIP_KEYS 不含 defineGuard → 开了也不恢复；建议纳入 |
| 17 | fileIoGuard | true | 剥破坏性文件 IO | fileGuard（默认 true）+ 规则 | 已对等 | 设备 true |
| 18 | fmlSink | true | FML 4 个入口关键 void 包 catch(Throwable)，不注入我方类 | task-10 echoFmlSink（VoidCatchVisitor；默认 true；FML_TARGETS） | 已实现（待实机） | catch Throwable 吞 Error；方法名/描述符已用 Forge 47.4.20 实 jar 核对通过（见 §4.1/证据）；见 §4.2 |
| 19 | datapackGuard | true | DataPackRegistryEvent$NewRegistry 空 key/codec 跳过 | echoDatapackNullGuard（mod 默认 false，当前设备 true）+ EchoDatapackNullGuardMixin | 已实现，默认不同 | 我方源码默认关；当前设备开 |
| 20 | serviceGuard | true | 守自己的 ModLauncher 服务表条目 | 无同名；ServiceWatch + PremainGuard/TransformerHeal 自愈 | 架构不适用/部分补偿 | 我方外部 -javaagent，不注册 ModLauncher 服务；2.0 服务表夺回无对应对象 |
| 21 | loopGuard | true | 60s 栈采样，同指纹 3 次 RUNNABLE → WARN 不杀 | task-10 EchoLoopGuard（60s/3 次/RUNNABLE/只 WARN，默认 true） | 已实现（待实机） | 与既有 LoopWeaver/LoopSentinel（回边探针）不同；两者并存 |
| 22 | sweep | true | 每 10 tick 反射调自己 sweepBanned | 无同名；我方 SwordSweep/EntityPurge/GuardTicker/PinTick/Heartbeat/retrofit | 架构不同 | Echoes 的 sweep 是它的攻击名单清理；我方是多套独立巡检 |
| 23 | argAudit | true | 审计 -javaagent 参数（只记录） | 无；PlayerArgGuard 是不同能力 | 未移植（低价值） | 只 log；FCL 上价值低；可选只读审计 |
| 24 | threadClean | true | 线程名/栈判敌方 → interrupt+stop(+suspend) | 不杀第三方线程（设计）；ThreadGuard 护我方/拦新线程 + HostileMethodShield 封 thread-kill 方法 + CftShield | 有意不移植 | Android/FCL 易误杀/挂死；Echoes 2.0 suspend 尤其危险 |
| 25 | verbose | false | 详细日志 | 分级/折叠 | N/A | — |

1.0 其他未列开关：shellStatics、modCtorSink、pureHelper、itsShell 属 2.0 ShellLoadGate（矩阵 B）。

---

## 2. 矩阵 B：Echoes 2.0 额外开关（client_config / gate_flags）

2.0 client_config 默认：allreturn、megaint、wrapall、cutagent、totalint、threadint、reflectstrip、mixinstrip、particleclean、forgebus、premaineater、processprot、jvmti_lockdown、jvmti_autolock、watchdog = true；serviceclean、classloader、filelocker、jvmti_lockdown_full、jvmti_restart = false。gate_flags 缺失时按 GateShellFlags.ALL_ON_WHEN_MISSING；HARD_OPT_IN_ONLY 默认 false。

| 2.0 开关 | 默认 | 行为 | 我方对应/状态 |
|---|---|---|---|
| allreturn | true | 第三方方法全返回 | allReturnAuto/echoSoftShell → 已对等（设备开） |
| megaint | true | 同时开 cut+wrap+total | 无同名组合；CftShield/ForeignCftDefense/echoSoftShell/PlayerArgGuard 分散实现 → 部分 |
| wrapall | true | wrapAllClass（super/void 包裹） | echoSoftShell/AllReturnAuto/BytecodeEditor 近似 → 部分 |
| totalint | true | 全量拦截/重转 | echoSoftShell + AllReturnAuto 近似 → 部分 |
| cutagent | true | 清外来 CFT/agent | CftShield + ForeignCftDefense + Neutralizer + TransformerEvictor → 已对等 |
| threadint | true | 线程拦截/清理 | threadBlock/threadMark/HostileMethodShield/ThreadGuard（不杀） → 部分 |
| reflectstrip | true | 剥反射 | reflectGuard → 已对等 |
| mixinstrip | true | 含引擎层 | echoGlobalMixinStrip（事后）+ mixinGuard；无引擎层 → 部分 |
| particleclean | true | 清第三方粒子 | ParticleGuardMixin/ParticleFreezeMixin（mod mixin 列表）→ 已实现（待实机确认） |
| forgebus | true | 吞没/接管真总线 | BusGuard/BusFreeWard 保真总线 + 摘监听；路线不同 |
| serviceclean | false | 清第三方 ModLauncher 服务 | 不移植（不删别家服务）；ServiceWatch 只巡检 → 未移植 |
| classloader | false | ClassLoader 接管 | 未移植（OrphanLoaderAudit/IsolationCopies 只审计/隔离） |
| premaineater | true | 吃别家 premain/agent CFT | 不移植（只自保）；CftShield/ForeignCftDefense 对等反制 → 部分 |
| filelocker | false | 文件锁 | 未移植（ConfigGuard/Integrity 只守自己） |
| processprot | true | 进程保护/自愈 | Android 无外部 watchdog/重启；KeepAlive/HbReviver/ThreadGuard → 部分/平台不同 |
| jvmti_lockdown*/autolock/restart | true/false/true/false | Windows 原生锁/重断言/重启 | 平台不适用；我方 aarch64 JVMTI 探针/pin（设备惰性）→ 不适用/路线不同 |
| watchdog | true | 外置 watchdog.exe | 平台不适用；进程内自愈近似 |

gate_flags 要点：
- 缺省 true 的相关项：gate.p1.defaultShell（↔echoSoftShell）、gate.m.clinitCatch（↔echoClinitCatch）、gate.p1.shellStatics、gate.p1.pureHelper、gate.reg.modSurgery、gate.m.itsShell、gate.p2.finalSay、gate.selfVerify、gate.v.verdict、gate.m.mlTransform/mlThirdParty/excludeThird、gate.m.cleanServices、gate.m.lockdown 等。
- 我方已对等/近似：defaultShell→echoSoftShell；clinitCatch→echoClinitCatch；finalSay/selfVerify/verdict/verifyBytecode→ByteSelfProof/SealVerify/SealReassert/PreSealVerify/StableClassWriter（自证+自愈路线；不是 FinalSayGate 还原自身 CFT）；mlTransform/mlThirdParty→我方是外部 javaagent 最终字节，非 ModLauncher 阶段；mixinConfigShell→无引擎层；其余服务清理/排除第三方/排除自己 mod 不被 FML 扫描/原生锁/重启/看门狗：不移植/不适用。
- round2 验证：真实 Echoes CFT（ArtemisGuardTransformer/ShellLoadGate/FinalSayGate）被 CftShield 加载期方法级封；Neutralizer 对已封+pin 类跳过重转；见 round2 交接 §2/§3。

---

## 3. 矩阵 C：Echoes mod Mixin / 原生层

Echoes 1.0 Mixin（14）：DeathScreen.render、LivingEntity.hurt/actuallyHurt/die/isAlive/isDeadOrDying/getHealth/setHealth、ServerLevel.addFreshEntity、GameRenderer.render（清死亡界面）、Gui.render（盾）、ItemInHandRenderer（手/手持）、ServerGamePacketListenerImpl.handleInteract、ItemRenderer.render、EntityLookup.add、Player.attack、Entity.remove、MinecraftServer.tickServer TAIL、GuiGraphics.drawString、renderTooltip。统一调 EchoDefenseHandler.isProtected / EchoClientDefense。

| Echoes 咽喉点 | 我方对应 | 状态 |
|---|---|---|
| DeathScreen.render | DeathScreenGateMixin | 已对等 |
| LivingEntity hurt/actuallyHurt/die/isAlive/isDeadOrDying/getHealth/setHealth | LivingWardMixin、LivingWardPlayerDieMixin、ServerPlayerDieMixin、LivingEntityHealthPinMixin/HealthGateMixin/HealthReadCutMixin、DeathGuard、BaneGuard | 已对等（更细：状态机+读锁+写锁） |
| ServerLevel.addFreshEntity | EntityAddGuardMixin/TransientEntityAddGuardMixin/EntityLookupGuardMixin（注释称第38轮加闸门） | 已对等 |
| EntityLookup.add | EntityLookupGuardMixin、FakeHolderLookupRemoveMixin、SwordWardLookupRemoveMixin | 已对等 |
| Player.attack | PlayerAttackGuardMixin（空世界闸）；免伤=LivingWard/事件 | 部分（我方用事件/状态机） |
| Entity.remove | PlayerRemoveGuardMixin、EntityRemovedGuardMixin、HolderWardEntityMixin、SuperCalls/KillService 直调父类 | 已对等/更强 |
| handleInteract | InteractInvisibleGuardMixin/PacketGuardMixin/ServerPacketGateMixin | 已对等 |
| MinecraftServer.tickServer TAIL | GuardTicker/GuardPulse（mod tick 驱动） | 机制不同 |
| GameRenderer/Gui/Hand/ItemRenderer | HiddenVisualGuardMixin、EntityRenderFreezeMixin、ImmortalRenderGuardMixin、BossHealthOverlayGateMixin 等 | 部分/不同目的 |
| drawString/renderTooltip 隐藏 | PlayerInfoDiagMixin、HiddenVisualGuardMixin；无同名“隐藏名字”守卫 | 部分/未逐项 |
| 2.0 Mixin 引擎白名单/MixinConfigShell | 无引擎层；MixinEngineShield 可选（多 agent 时跳过）；echoGlobalMixinStrip 事后抹 | 未对等（最大 Java 缺口） |

原生层：Echoes 1.0/2.0 的 EchoNativeGuard/EchoJvmtiLockdown/EchoWindowProvider/GDI/LdrLoadDll/watchdog/restart 均为 Windows，Android/FCL 不适用。我方 native：aarch64 libtbjvmti（CFLH 计数/隐藏类抓取/钉住字节/看门狗线程）；实测 pin 对已加载类惰性（无 retransform 事件、命中=0），只能兜底；真正 CFT 防护在 Java 层 CftShield/ForeignCftDefense。不移植。

---

## 4. task-10/11 新代码与测试评审（截至 10:50 UTC）

### 4.1 EchoIntercept（agent，task-10）
源码：agent/agent/EchoIntercept.java（10:43，约 750 行）+ EchoLoopGuard.java（10:31）。集成：BaneTransformer.finishAndPin 与 null/DO_NOT_TOUCH 分支、BanePipeline 两个登记分支（health→PlayerArgGuard→echo→登记→pin）；AgentConfig 5 键默认 true + loader/template/views/GUARD_BOOL_KEYS；TBAgent 快检/心跳调 maintain；summaryLine 入 stats。
正确/优点：通用判据不点名；纯 ASM core；StableClassWriter(COMPUTE_FRAMES|COMPUTE_MAXS, loader) 离线层次；fail-open；<V1_6 跳过；幂等（marker/字段剥除天然幂等）；FML 目标不注入我方类引用；模型目标有 loader 资源可见性；VoidCatchVisitor 用 start label + visitMaxs 包整方法，构造器不动；字段 POP/POP2 栈平衡；热切换 FML/模型 getAllLoadedClasses 重转、clinit/字段候选排队分批；loopGuard 只告警。
问题/缺口：
1. （已修，10:46 复核）SRG 字段名：protectedField 现按 owner+desc + 双名（removalReason/f_146795_），预筛含 f_146795_，测试含 SRG 运行时；Task10Test 89/0。
2. （已修，10:46 复核）包名伪装第三方：process 现以 ClassOrigin.fromMods/fromWritable 判第三方，伪装类测试通过。
3. P1 · 关闭后去注入依赖重转初始字节：maintain 只重转 FML/模型目标 + 已跟踪候选；TRACK_MAX=400、PENDING_DRAIN=8；大包不能全量恢复；重转失败不重入队。Echoes 全量 getAllLoadedClasses。可接受但需文档化，或 toggle 时按 LoadedIndex/ClassOrigin 收集全部已加载第三方类分批。
4. （已修）首次 maintain 已设 lastHot 并写日志；测试通过。
5. 风险 · clinitCatch 范围：所有第三方类 <clinit> 包 catch(Throwable)（含 Error），独立于 echoSoftShell（Echoes 1.0 在 softShell 内；2.0 gate.m.clinitCatch 也被 ShellLoadGate 使用）。默认 true 时：半初始化 → 后续 NPE/静态注册缺失；提升对“初始化崩”对手的存活，但掩盖我方/友商错误。保留开关但文档提示；测试补 Error。
6. 风险 · FML sink：吞 FML mod 构造/事件派发/BlockCallbacks.onBake 的 Throwable（含 Error）；可能掩盖真实启动错误但防拉崩整局。目标方法名已用 Forge 47.4.20 实 jar（fmlcore/javafmllanguage/universal）核对：ModContainer lambda$buildTransitionHandler$4/5/6 均 void；ModLoader lambda$postEvent$29、postEventWithReturn$30、postEventWrapContainerInModOrder$31/32、postEventWithWrapInModOrder$33 均 void；FMLModContainer.acceptEvent(Event)V protected；GameData$BlockCallbacks.onBake(IForgeRegistryInternal,RegistryManager)V。名称前缀匹配会覆盖 postEvent 系列 5 个 lambda（更宽，符合事件兜底意图），无需改。
7. （build17 已修）ModelFallback：handler 现对 noteEmpty+emptyModelWithParts 再包一层 try/catch(Throwable)，helper 初始化抛 LinkageError 时返回 null 不炸；测试用 task10throwing 夹具（static init 抛 LinkageError）验证 bakeLayer 返回 null 不外抛。专用服不加载 client 类仍可接受。
8. 注意 · recordHealthFinal：FML/模型类走 null 分支被 echo 改动后，会进 cacheBaseline/SealGate/SealVerify；非点名目标通常无副作用；若 NameMatch 命中（用户点名 net/minecraftforge/...），SealVerify 记录带 catch 字节，幂等一致可接受。
9. 注意 · 热重转 8 个/次 + 400 cap：快检/心跳调用；大包/低频探测时恢复慢；STW 可控；建议 toggle 时优先用户刚开的目标/后台低优先级队列。
10. 测试：build17 后 Task10Test **93 PASS/0 FAIL**（另 Task7 88/0、Task4 74/0、HealthInline 177/0、旧 49/0）。强：ASM 结构（try-catch 类型/字段写计数/marker）、运行时加载执行（clinit 不抛 RuntimeException/Error、EVENT_BUS 与 SRG f_146795_ 写被剥、FML 异常被吞、ModelPart fallback 返回、helper 抛 LinkageError 时 fallback 返回 null 不外抛、loopGuard 5 次采样只告警且线程存活未被 interrupt）、伪装第三方、开关关→null、幂等、loader 不可见→null、BaneTransformer 集成（FML/模型/clinit/字段）、hot 计数/note（含首次对账）、ForeignCftDefense ledger/proof 含 FML/model/clinit/field、summary/counters。仍缺：关闭后字节真正回滚（FakeInst 只计数）、>400 候选、loopGuard 线程名白名单细节、recordHealthFinal/pin 与 echo 并存回归。FML 目标名已用 Forge 47.4.20 实 jar 核对通过。最新 build17，agent 产物 md5 e64f53298cc7c24599d62213f4795bb7（1,195,413 B，未装机；round3 装机版 2aaabf82 无 echo 键）。

### 4.2 EchoSwitches/config/UI（mod，task-11，已完成）
代码：BaneConfig 5 字段默认 true（999-1007）；BaneConfigIO 读写；KeyNames 5 条；BanePagesExtra 5 复选框 + 分类 + 全部开启/全部关闭 + line() + 未移植说明；EchoSwitches.pushPorted（runtimeOnly 热写 5 键；agent 未就绪保持 null 下轮重试；仅变化才写）；ModelFallbackSupport（40+ 常见部件名 + fallback + visible + EMPTY 计数 + line()）；BaneBridgeCore 5 键。
评审：
- 键名/默认与 agent 一致；agent 未就绪返回 null 下轮重试；line() 用 runtimeValue 显示 "?"。但 runtimeOnly 未知键也返回 true（pushRuntime 找不到字段静默 break）→ 旧 agent 运行期会误置 last、本局不重试、UI 显示 "?"；必须成对部署或回读校验。
- setAll(false)：echo* 全关，但 allReturnEnabled 未改；applySoftShell(false) 按 allReturnEnabled 恢复 allReturnAuto/allReturnStructural → 若 allReturnEnabled=true，关软壳后 allReturn 仍开（structuralMode V,Z）；与“全部关闭=安全档”文案不一致。建议文案/行为对齐或一并关 allReturnEnabled。
- setAll 含旧 4 + scrubEntityBooleans + datapack + 新 5（共 11）；注释“4+2+5”正确。
- 未移植说明（BanePagesExtra 1102-1103）：列 Windows JVMTI/GDI/native daemon、ModLauncher service guard/cleaner、Marker 占 id 顶替、arg 审计（如未移植）；建议补“软空壳/全返回/purge 已由 echoSoftShell 覆盖；reflect/unsafe/thread/threadCall/bytecode/file/exit 已由 echoGlobalCallStrip+基础守卫覆盖”，并核对 Marker 是否仍不适用。
- 设备现状（10:37-10:50）：mod 配置 echoSoftShell=true、echoGlobalMixinStrip=true、echoGlobalEventGate=true、echoGlobalCallStrip=false、echoDatapackNullGuard=true、scrubEntityBooleans=true、allReturnEnabled=true；新 5 键尚未写入（新 mod 部署后默认 true 会补写）。agent 配置 allReturnAuto=false、allReturnStructural=false、structuralMode=V,Z、globalMixinStrip=false、defineGuard=false；reflectGuard/fileGuard/threadBlock/threadMark/exitGuard/blockThirdPartyUnsafe/autoScope/interceptWhile/attachGuard/poolGuard=true；新 5 键需 task-10 agent。
- 测试：EchoCfgTest（5 默认 true、line 5 项）+ ModelFallbackTest（counter/常见部件/fallback 区分/visible）。偏少：BaneConfigIO 保存-重读、BanePagesExtra 复选框接线、setAll、pushPorted 旧 agent 假同步、KeyNames。

### 4.3 与既有闸/封印交互
- 顺序：BanePipeline 登记分支 health→PlayerArgGuard→EchoIntercept→SealVerify/cacheBaseline/SealGate；finishAndPin health→PlayerArgGuard→EchoIntercept→recordHealthFinal→pin；null/DO_NOT_TOUCH 分支 PlayerArgGuard→EchoIntercept→record→finishAndPin。正确（echo 不会被后续 strip 抹；FML/模型类也走 null 分支并返回带 echo 字节）。
- PlayerArgGuard 与 clinit/field 无冲突（PlayerArgGuard 跳过 ctor/clinit/getter/注册/序列化）；字段剥除删 prep 指令，入口闸仍在方法开头。
- 外来 CFT：Pig2 MyXformer2 重置 mod 类字节会同时抹掉 clinitCatch/fieldProtect/PlayerArgGuard/health gates；CftShield/ForeignCftDefense 必要。build17 已修：ForeignCftDefense 重贴清单并入 EchoIntercept.recentGuarded（FML 4/模型 2/clinit/field），单类轮转 health/playerArg/echo、多 cap 合并，输出 [回响拦截·自证] 通过/未定；Task10Test 已断言。剩余：真实外来 CFT 同局（Pig2/SuperSteve）下的重贴行为仍需实机验证。
- pin：echo 改后的第三方类若命中 isPinTarget 会被 finishAndPin 钉住（含 echo 字节）；FML/模型非 pin 目标；native pin 设备惰性（无 retransform 事件），不能指望它保 FML/模型。

---

## 5. 仍未移植 / 平台不适用

| 项 | 状态 | 原因/适用性 | 建议 |
|---|---|---|---|
| Mixin 引擎先手（applyMixin 白名单、MixinConfigShell 空配置） | 未移植（最大 Java 缺口） | Java 适用；我方是 ModLauncher 之后 -javaagent，无法阻止 Mixin 应用；MixinEngineShield 可选且多 agent 跳过 | 需 FMLCorePlugin/ModLauncher 服务或改 Mixin 引擎类；否则继续事后 echoGlobalMixinStrip + CftShield，并告知差距 |
| 事件分发层闸门（ASMEventHandler.invoke 跳过第三方 handler，注册白名单） | 部分（摘监听/echoGlobalEventGate） | Java 适用；我方保真总线、摘监听；动态再注册/自建总线会漏 | 可选 agent 侧 ASMEventHandler handler dispatch 跳过（参照 FIRST_PARTY/REGISTRATION_EVENT_MARKS）；风险是兼容 |
| 主动线程清理（stop/suspend/interrupt） | 有意不移植 | Java 可做但 Android/FCL 易误杀/挂死；suspend 尤其毒 | 不移植；继续封对手 kill 方法 + ThreadGuard |
| 服务清理/服务表守卫 | 不适用/未移植 | 我方非 ModLauncher 服务注册者；清理别家服务违反路线 | ServiceWatch + PremainGuard；未来接入服务再补 |
| 吞没事件总线 | 路线不同 | 我方保真总线；吞总线破坏所有 mod 事件 | 不移植 |
| Windows 原生层（JVMTI 锁/GDI/LdrLoadDll/隐藏线程/watchdog/重启/原生 CFLH） | 平台不适用 | Android aarch64 | 不移植；继续 Java 层 CFT 盾/自证；native pin 只兜底 |
| ClassLoader 接管 / PremainEater / FileLocker / ProcessProtector / Marker 占位 / megaint/wrapall/totalint | 未移植/部分 | 部分 Java 适用但属主动攻击别家或平台/路线 | 不做攻击性清除；CftShield/ForeignCftDefense 对等反制 |
| argAudit | 未移植（低价值） | 只记录 -javaagent 参数；Android 可读 | 可选只读一行日志 |
| datapackGuard 默认关 | 与 Echoes 默认相反（已实现） | 我方 Mixin 默认关；当前设备 true | 保持；文档说明 |
| bytecodeApiStrip 设备未生效 | 配置问题 | defineGuard=false，且 echoGlobalCallStrip 不含 defineGuard | 把 defineGuard 加入 CALL_STRIP_KEYS 或 UI 提示 |
| echoFieldProtect SRG | 已修（10:46，89/0） | Java 适用 | 已 owner+desc+双名；保留 SRG 回归测试 |
| 伪装第三方 clinit/field | 已修（10:46，89/0） | Java 适用 | 已按 ClassOrigin 判第三方 |
| echo 目标的第三方 CFT 重贴 | **已修（build17）**：ForeignCftDefense 重贴 EchoIntercept.recentGuarded（FML/模型/clinit/field）+ 单类轮转 + 合并 cap + [回响拦截·自证] | Java 适用 | Task10Test 断言 ledger/proof；实机看 [回响拦截·自证] 通过/未定 |
| PlayerArgGuard | 已实现（非本 task） | — | 实机验证见 task-9 文档 |

---

## 6. 建议优先级

P0（实机前）：
1. （已完成 10:46，复核通过）echoFieldProtect owner+desc+SRG 双名 + 预筛 + 测试。
2. task-11 mod 与 task-10 agent 成对部署；或 pushPorted 回读 runtimeValue 成功后才置 last；交接/UI 说明一起换。**当前未装机**（agent 86ececb3 / 新 mod 均未落设备）。
3. 确认新 5 键默认 true 落盘；当前 device echoSoftShell/GlobalMixinStrip/EventGate 已 true；defineGuard 需打开或把 defineGuard 加入 echoGlobalCallStrip，才能与 Echoes bytecodeApiStrip 对齐。
P1：
4. （已完成 10:46）EchoIntercept 伪装第三方放行修正。
5. （build17 已修，agent-health 确认）ForeignCftDefense 重贴清单纳入 EchoIntercept.recentGuarded（FML 4/模型 2/clinit/field）+ 单类轮转 health/playerArg/echo + 多 cap 合并 + [回响拦截·自证] 行；Task10Test 断言 ledger/proof 含 FML/model/clinit/field。
6. 热切换：首次 maintain lastHot 已修；toggle off 仍不只覆盖 400 跟踪表（建议提高 cap/drain 或 toggle 时全量收集）；失败重入队；文档说明 8/次 STW。
7. Model handler 包 try/catch(Throwable) 防 LinkageError；clinitCatch 测试补 Error。
8. UI 未移植说明更新；setAll(false) 文案/语义与 allReturnEnabled 对齐。
P2：
9. （已完成）FML 目标名已用 Forge 47.4.20 fmlcore/javafmllanguage/universal 实 jar 核对通过（ModContainer lambda$buildTransitionHandler$4/5/6、ModLoader lambda$postEvent* 5 个、FMLModContainer.acceptEvent(Event)V、GameData$BlockCallbacks.onBake(...)V）；agent-health 确认 matcher 覆盖无需改。可选：在 stats/自检里给 FML 类 echo 修改计数（summary 已有 fml类/方法）。
10. EventGate 可考虑 dispatch 级；Mixin 引擎先手需先手阶段/ModLauncher 服务，不建议本轮硬上。
11. 性能/日志：clinitCatch 类数、FML/model 重转 STW、maintain 批次、循环守卫日志；按现有 log budget 折叠。

---

## 7. 测试清单（补充现有）

Agent 宿主：
- config：5 键默认 true、读写、template、views、GUARD_BOOL_KEYS、runtimeOnly 生效；旧 agent 缺键时 mod 假同步/回读。
- clinitCatch：RuntimeException、Error（ExceptionInInitializerError/NoClassDefFoundError）、部分初始化后可用性；无 clinit 不变；构造器不变；幂等；开关关；已有 try-catch/大方法 frames；<V50 跳过；伪装第三方；框架类不处理。
- FML sink：4 目标真实 Forge 47.4.20 方法名/描述符（javap）；非目标方法不动；运行时异常/Error 被吞且后续继续；不注入我方类引用（字节检查无 com/terminalbane）；开关关；模块加载器加载验证；幂等。
- modelFallback：bakeLayer 抛 IAE → 返回 ModelPart（常见 child）；helper 不可见→null；helper 初始化/LinkageError→不炸；getChild 抛 NoSuchElementException → fallback；非目标不动；开关关；客户端/专用服（仅类加载不初始化）；热切换；ModelFallbackSupport 计数/常见 child/visible/独立实例。
- fieldProtect：EVENT_BUS PUTFIELD/PUTSTATIC；Entity.removalReason Mojmap 与 SRG f_146795_；PUTFIELD 宽类型栈平衡；非目标 field/GETFIELD 保留；幂等；开关关；伪装第三方；运行期反射确认 EVENT_BUS 原值保留、removalReason 不被写。
- loopGuard：3 次 RUNNABLE 才报；BLOCKED/WAITING 不报；不同指纹重置；线程名白名单；只 WARN 不 interrupt；60s 节流（可注入时间）；summary。
- 集成：BaneTransformer null/DO_NOT_TOUCH、pipeline out、strip-only 三路径带 echo；health/PlayerArgGuard/echo 顺序；pin 字节含 echo；SealVerify/cacheBaseline/SealGate 一致；二次处理幂等；OverrideStripper 后仍带 echo；FML/model 框架类不被阻断；retransform；ForeignCftDefense 重贴 echo（如实现）；隔离 loader define/verify。
- 热切换：enable→disable 后字节恢复（不只计数）；disable→enable；FML/model 目标；clinit/field 队列>8、>400；失败重排；首次 maintain lastHot；并发/重入。
- 性能：第三方类加载变换耗时增量、FML/model 重转 STW、循环守卫采样、日志行数。
- 运行期加载：clinit 抛异常类可加载；FML lambda 抛异常被吞；ModelPart.getChild 缺件 fallback；与 PlayerArgGuard/health 同类的合成类叠加不冲突。

Mod 宿主：
- BaneConfig 5 默认 true；BaneConfigIO 保存→重读；KeyNames；BanePagesExtra 5 复选框与 setAll 全开/全关、line；EchoSwitches.pushPorted 三路径（agent 未就绪/旧 agent/成功）；ModelFallbackSupport noteEmpty/emptyModelWithParts/emptyCount/commonParts/异常分支；门禁 check-quotes/check-consistency。

实机/下一局：
- 启动：agent 日志 [回响拦截·开关] 首次对账… / FML 4、模型 2 重转；stats 出现 echoIntercept=…；mod 日志 [回响] echoClinitCatch=开（runtimeOnly…）、EchoSwitches line 5 项；无“配置热重载冲掉 allReturn”事故。
- 行为：第三方 static 初始化失败不再导致 FML ERROR 崩溃（clinitCatch）；FML 异常被吞（正常 mod 仍加载）；缺模型/缺 layer 不客户端崩（modelFallback）；第三方写 EVENT_BUS 被剥（看 [回响拦截] 字段保护；SRG 修复前 removalReason 不生效）；坏线程 3 分钟告警只 WARN（loopGuard）。
- 回归：echoSoftShell 开时 Pig2 生成/集合/迭代器、ChaosWither、PlayerArgGuard、health gates、事件拦截、相机守卫；FML 正常启动；无 VerifyError/NoClassDefFoundError/ExceptionInInitializerError（被吞的 clinit 不应掩盖到误判正常）。
- 关键词：[回响拦截] <clinit> 包 catch(Throwable)、[回响拦截] FML 兜底 catch(Throwable)、[回响拦截] 模型缺层/缺件兜底、[回响拦截] 字段保护、[回响拦截·开关] 首次对账、[回响拦截·开关] echoFmlSink=false … FML热转=4/4、[回响拦截·开关] clinit/字段候选热重转换本批=、[回响拦截·循环守卫] 线程疑似死循环、echoIntercept=clinit类…/fml类…/model类…/field类…/热切换…/热转换…/失败…/错误…/循环守卫=…、[回响] echoClinitCatch=开、[回响] 全部回响式开关=、[回响拦截·开关] 热重转换失败、[回响拦截] 处理 … 失败。

---

## 8. 证据索引

- Echoes 1.0：EchoAgent.java:46-60,127-128,505-520,135-300,310-360；EchoGuardTransformer.java:59-126,258-276,472-590,1591；EchoLoopGuard.java；EchoFieldProtect.java（byDesc）；EchoGuard*Mixin.java（14 个）；EchoAgent.startDefense（selfheal/purge/serviceGuard/threadClean/loopGuard/independentSweep）。
- Echoes 2.0：ArtemisConfigManager.java:37-38（client_config DEFAULTS）；GateShellFlags.java:55-58,68-250,329-344；ShellLoadGate.java:790/1074/1123/818/139-155；ArtemisServiceGuard/ArtemisPremainEater/ArtemisThreadInterceptorConfig 等；ArtemisGuardTransformer 开关/常量。
- 我方 round3：交接-新对话-20261224-第三轮-玩家参数闸.md；agent/agent/EchoIntercept.java、EchoLoopGuard.java、AgentConfig.java:232-242/1386、BaneTransformer.java:1082-1101/1270-1345、BanePipeline.java:1580-1720、TBAgent.java:1811/2067/5039；mod EchoSwitches.java、BaneConfig.java:994-1007、ModelFallbackSupport.java、BanePagesExtra.java:982-1103、BaneBridgeCore.java:637-642、AgentBridge.java:258-270/1298-1350。
- task-10 测试：/tmp/tb-health-inline/harness/driver/com/terminalbane/agent/Task10Test.java；task10-run.log（10:48 89 PASS/0 FAIL）；build14/15/16.log；/tmp/tbmodtest/src/com/terminalbane/core/EchoCfgTest.java、run11*.sh。
- 设备配置（10:37）：/sdcard/FCL/terminalbane-agent.properties；/sdcard/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties。
- SRG 证据：/tmp/ms/endo/META-INF/1.20.1.tsrg:119113 "removalReason f_146795_"；agent/agent/BytecodeEditor.java:575。

（只读审计；未改生产源码。）
