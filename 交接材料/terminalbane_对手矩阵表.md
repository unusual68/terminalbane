# TerminalBane 对手矩阵表 v1

> 车45DG 产物。**用途**：一张表看清「对手会什么 × 我方防到哪 × 证据是什么 × 缺口去哪车」。
> **维护**：每车收尾时若有新对手手段/新防线，更新本表；状态列改动必须附证据（日志行/机制名/实测）。
> **图例**：✅=已防（有机制+证据）｜🟡=部分（缺口已注明）｜🔴=未覆盖｜⚪=平台不适用（如 Windows-only DLL）。
> 更新时间：2026-10-03（车45ES/修609 · 傀儡哨兵·自动重建：WardenKeeper 登记→失联→按原坐标重建）｜装机锚点：mod `a1329dc3`（修609）/ agent `7849ba26`（修608）

---

## 一、按对手（实战/对练对象）

### 1) 回响物语 2.0.0（Artemis 系）
| 对手手法 | 我方防线 | 状态 | 证据/机制 | 缺口 |
|---|---|---|---|---|
| 摘我方 transformer（KillerAgent.purgeTransformerManager / PhoenixWatchdog.purgeForeignTransformers） | `TransformerEvictor.ensureLast` 重挂+排末位；心跳自检 selfMiss；修457 抗摘 | ✅ | `[修457 抗摘] 哨兵未命中⇒已重挂` | — |
| 吃 premain（PremainEater.eatOnce） | `PremainGuard` 尾标+90s 补做；premain 自重排 | ✅ | `[修462 premain哨兵]` | — |
| 改我方配置（ConfigSaboteur.sabotage） | `ConfigGuard`/`AntiPurge`：快照+md5+被改即留证 `.tampered-*` 并写回 | ✅ | `[修457 配置守卫]` | — |
| 从加载体系抹掉（Excluder/ModuleSurgery） | `ServiceLedger` 磁盘↔加载差集点名；`AntiPurge.presenceTick` 存在感自证 | 🟡 | `服务表=加载X/磁盘Y/缺Z` | 只能发现，不能强制拉回（设计取舍） |
| 线程杀（killEnemyThreads：interrupt+stop+suspend） | 车23 哑火其两方法体＋`ThreadMask` 线程名免疫（修486/502） | ✅ | `[Artemis 已清理第三方线程]=0` | — |
| JVMTI 锁死/CFLH 通道（jvmti_lockdown、CflhBridge） | `JvmtiProbe` 三类探针＋**车45DJ 自保（异常⇒自动重挂+排末位）**；开关 `jvmtiSelfGuard` | ✅（待验） | `[修461 JVMTI探针]`＋`[车45DJ JVMTI自保]` | native 层反制仍不自动（须红队） |
| native（artemis_rust/boot_agent DLL 组） | `NativeGuard` 拦可写位置 .so＋审计；`NativeProbe` | ⚪/🟡 | `[修219 原生层]` | 安卓上其 DLL 本身不可用；我方反制面未建 |
| 字节防线八开关（allreturn/wrapall/mixinstrip/reflectstrip/threadint/totalint/megaint/cutagent） | 配置侧关（真关 7 键；threadint 教训=配置层不可关）＋`GuardTransformer` 目标侧哑火 | ✅ | `[Artemis …开关已切换为]` | — |
| 实体表清场/秒杀链（AttackHandler/TotalSelection/ClassRestorer/StaticFieldRollback） | `TypePurge`/隔离/复活锁/`DeepCleanup` 拆登记/`WipeSentinel` | 🟡 | `[通用复活锁]`/`[拆登记]` | 拉锯常态；反移除护甲类目标需点名哑火 |
| 假活/快照回滚（DefenseHandler） | `OmniHealthBreaker` 面板外血量破防＋修447 体态归零；复活锁 | ✅ | `【破防II】` | — |
| Boss 条重加 | 修574 服务端 `addPlayer` 闸＋重加取证；修576 客户端直发包闸 | ✅（待验） | `[车45CZ 血条点名]/[直发包拦截]` | — |
| HUD 自绘/渲染第③条（注入原版渲染链） | `RenderChainAudit` 运行期字节点名 ＋ **`RenderChainSeal` 目标侧哑火（579）＋主动补课** | ✅（待验） | `[车45CZ 渲染链点名]`＋`[车45DH渲染链封堵]` | 观察（命中后按根包封） |

### 2) supersteve 6.8.10sp
| 对手手法 | 我方防线 | 状态 | 证据/机制 | 缺口 |
|---|---|---|---|---|
| SSThread 重加实体/写同步槽 | 修573 同步槽类型守卫＋570-574 血条闸；`TracePoint` 取证（577） | ✅（待验） | `同步槽=写N/拒M/修K` | 若它直写别的包型再看 |
| HurtSynchedEntityData / SafeSynchedEntityData 换类＋hurtOffset | 类反换回（修193/290/293）＋`SyncHealthPin` 双保险 | ✅ | `[表反换回]` | — |
| 组合式接管渲染器（持 EntityRenderDispatcher/LevelRenderer 字段） | `ItemInHandRestore` 写回原版实例；修572 装模期收手防 `Agt$Tsf` 锁 | ✅/🟡 | `[修392 组合式接管·只记账]` | — |
| forceHurtEx / klassPtr 空实体顶替 | 修432/433/447 系列（指纹改血、手搓伤、体态归零） | ✅ | `【修447 永体收尾】` | — |
| 线程名判据（名字免疫反制） | `ThreadMask`（`-Worker` 后缀） | ✅ | `[修486 线程名免疫]` | — |

### 3) pig2 2.8.2
| 对手手法 | 我方防线 | 状态 | 证据/机制 | 缺口 |
|---|---|---|---|---|
| MyXformer2 类还原器（先还原再改） | `SelfBytesBaseline`/W45 双源自证；自跳豁免闸（修255） | 🟡 | `[自跳豁免]` | 还原器专项对拆未做 |
| MyMixin 剥非白名单 mod 的 Mixin 注入 | 观察项：实机 `自检通过 49/49、mixin全挂(44)` ⇒ 我方未被剥 | 🟡 | 日志实证 | 需周期性复核（防某版本规则变化） |
| Mx* 反移除护甲（MxEntityLookup.remove 等） | 修497 哑火 5 处＋修496 总变压器哑火 | ✅ | `0: return` 双证 | 若它复活再补 MxEntitySection 等 |
| 自检 System.exit / 屏幕自检 NPE | 修485 Patch22＋Pig2ExitKill（3 类 5 处 exit→POP） | ✅ | 9 秒自退已消失 | — |
| Windows-only 检测（f03/f06 brand） | ⚪ 安卓环境无此路径 | ⚪ | — | — |

### 4) 永爱之刃 1.0/1.1（现役对练=TB 靶）
| 对手手法 | 我方防线 | 状态 | 证据/机制 | 缺口 |
|---|---|---|---|---|
| 启动框架级清场 removeUnwantedServices | ServiceLedger/存在感自证；我方不注册服务 | 🟡 | `[服务表]` | 靶子已降配；真 1.1 上场需再评 |
| 剥 Mixin 注解（MixinClassTransformer） | 实机 mixin 全挂；我方类名不在其混淆密度判据 | 🟡 | `[APPLIED]` | 观察 |
| 硬杀线①：LDC 字符串含 `EventBus` | 修411 字面量清洗；**实测成品 jar 真 LDC 已无 EventBus 命中** | ✅ | `scan_ldc.py` 实测 | 复扫制度：每车/大改后跑一次 |
| 硬杀线②：单方法 ≥3 处实体容器操作 | `SensitiveText` 等规范；需复扫 | 🟡 | — | 加「实体容器操作计数」复扫项 |
| ASM 杀线（字符串含 Instrumentation/org.objectweb.asm/ClassFileTransformer） | **mod 侧已 0 命中**（KeyNames/BaneBytecodeGuard 已 `SensitiveText.join`）＋agent 侧判据针已拼接（AgentStrings） | ✅（mod）/🟡（agent 残留言案） | `scan_ldc.py`＋`audit_ldc.sh`（对账⑥） | agent 剩余=**日志文案/对手点名针**（非判据、低危）；如需零命中可再做一轮 |
| Unsafe 重定向 BadUnsafe | `UnsafeKit`/`KlassPtr` 受影响评估 | 🟡 | — | 专项评估 |
| 假对象家族 Death*/Forever*（换类指针） | 类反换回＋`KlassPtr`＋客户端换类守卫＋**586 扩面（Minecraft 本体/Boss 血条；GUI 期望=ForgeGui）** | 🟡 | `[实体数据类被换→换回]`＋`换类巡检=扫N/换M` | 拉锯常态（每位置限还原 3 次） |
| 全返回引擎（系统属性 `forever_love_sword_AllReturn`） | 修423 默认关全返回；反击点：改系统属性/ReturnCheckerManager | ✅ | `allReturnEnabled=false` | — |

### 5) 混沌凋零（chaoswither）
| 对手手法 | 我方防线 | 状态 | 证据 | 缺口 |
|---|---|---|---|---|
| 12 个 MAX 优先级 mixin | handler 中性化/形态封堵（修202 域） | ✅ | `[拦截Mixin]` | — |
| 自定义容器三路＋静态表 | 修202 拆登记；隔离 | ✅ | `[拆登记]` | — |
| 凋零音效循环 | 修202 `muteWitherSounds` | ✅ | 静音日志 | — |

### 6) entityeraser_re v1.1.0（红队靶）
| 对手手法 | 我方防线 | 状态 | 证据 | 缺口 |
|---|---|---|---|---|
| Lookup#defineClass 自举（正常类名） | W45 字节自证（双源/jar 查无） | 🟡 | `[修395-W45 字节自证]` | 自举类继续归因 |
| 自研 UnionFileSystem 推字节 | ClassOrigin UFS 标注＋ByteSelfProof | 🟡 | `来源=UFS/模块` | — |
| 自带 FFM/native 直呼（含 AArch64） | `NativeFormAudit` W47/W53 形态判据＋**车45DJ 独立探针（300s/20 类，开关 `ffmFormProbe`）** | ✅检测 /🟡反制 | `[修395-W47 FFM形态]` | 反制不自动（native 面须先红队推演） |
| AllReturn level2 调 super 伪装 | SelfBytesBaseline/方法体对账 | 🟡 | — | 方法体长度对账细化 |
| 死亡界面接管 | 修196/198 死亡界面拦截＋渲染统一 | ✅ | — | — |

### 7) 内容 mod 系（DiexvDream / Secret / ArcaneVortex / SourceOfAnhilation 等，对练）
| 场景 | 我方防线 | 状态 | 说明 |
|---|---|---|---|
| 全返回/血量劫持/粒子清理/传送/清包/换 class | 点名范围化六键＋通用守卫（45CL/45CO 后只打点名目标） | ✅ | 45CK-45CO 的教训已固化：干涉必须点名 |
| 误伤防护（物品空白类事件） | `HeldExempt`/豁免/`onlyDrillScope` 默认安全侧 | ✅ | — |
| 借刀/假剑占位 | `CallerGuard`/`SwordIdentity` | ✅ | 红队 W9-W13 系列 |

---

## 二、通用手法族（横切所有对手）
| 手法族 | 我方防线 | 状态 | 缺口 |
|---|---|---|---|
| 摘 transformer / 夺启动权 | TransformerEvictor/抗摘/PremainGuard/四级自愈 | ✅ | — |
| 改配置/伪造开关 | ConfigGuard/AntiPurge/`allowDowngrade` 真字段/严格解析 | ✅ | — |
| 剥 Mixin / Overwrite 形态 | mixinGuard 点名范围/overwriteSeal/形态审计 | ✅ | 观察 pig2 变化 |
| 运行期 defineClass/UFS 自举 | W45/W46 字节自证＋来源三证 | 🟡 | — |
| JVMTI / native / FFM | JvmtiProbe/NativeGuard/NativeProbe＋**581：自保（异常⇒重挂+排末位）＋FFM 独立探针（`ffmFormProbe`）** | 🟡/🔴 | native 反制仍不自动（须红队推演） |
| 线程杀/挂起 | ThreadMask/ThreadGuard/StallRescue/拆线程 | ✅ | — |
| 资源战（内存/线程） | LoadShed/ResourceSentry/ResourceSentinel＋**582：`loadShedEnabled` 总开关＋哨兵矩阵页（25 行自证）** | ✅（待验） | 阈值仍非自适应（如需再做） |
| 直发包 | Boss 条已拦（576）；在案类型的 同步数据/装备包已拦（579）；其余包型只取证（577） | ✅（待验） | 其它包型扩闸按需 |
| HUD 自绘/渲染链注入 | 点名（574-B）＋`RenderChainSeal` 封堵（579） | ✅（待验） | — |
| 假日志/伪装/冒充我方 | 命名空间判据/冒名者封印 | ✅ | — |
| 进程级重启/强杀 | BootLedger/LastGasp/心跳落盘 | 🟡 | 只记账不拦（设计取舍） |
| 字面量猎杀（对手按字符串杀类） | SensitiveText/AgentStrings＋**580：mod 真 LDC=0、agent 判据针已拼接**；扫描器挂对账⑥（`audit_ldc.sh`） | ✅（mod）/🟡（agent 日志文案） | agent 剩余=日志文案（低危，可选） |

---

## 三、缺口清单（→ 下一批车）
1. **45DH**（已修579，待验收）：HUD 自绘/渲染第③条「可拦」（RenderChainSeal：根包→目标侧哑火＋补课）＋直发包闸扩包型（`ClientDirectGate`：在案类型的 SetEntityData/SetEquipment 包取消）。
2. **45DI**（已修580）：字面量洗白——mod 侧 0 命中；agent 侧新建 `AgentStrings.join` 洗白判据针（PatcherSilence/BaneTransformer/ReflectGuard/AgentConfig 规则串）；`scan_ldc` 已挂进对账第⑥步（`audit_ldc.sh`）。剩余=agent 日志文案（低危，列入可选）。**新手段已进界面**：AutoPages 反射自动列出新键（agent 全键页/ mod 全键页）＋KeyNames 补了 6 条可读标签。
3. **45DJ**（已修581）：JVMTI 自保（异常⇒重挂 transformer+排末位）＋FFM 形态独立探针（检测已有 W47/W53；本车加独立 tick/开关）；反制仍不自动（红队推演后再说）。
4. **45DK**（已修582，待验收）：哨兵矩阵页（25 条自证一屏）＋**嫌疑板 P1**（FFM/渲染链/写入者/JVMTI 四源聚合→K 菜单「嫌疑」页→「加入点名」按钮写 `drillTargets`）＋`loadShedEnabled` 内存降载总开关。
5. **45DL**（已修583，待验收）：热路径反射第二批——AgentSilenceWatch/InputFaceGuard 句柄缓存、BaneCosmicShaders 升 MethodHandle、TickGuard 失败标记；对账⑤ HOT 名单补 3 文件。
6. **45DM**（已办：制度化＋对账⑦）：维护制度见「四、矩阵维护制度」——每车收尾由 `audit_all.sh` 第⑦步自动核对（锚点/缺口箭头/状态统计/双端镜像）；对手新手段先补行再定防法；复扫挂对账⑥（每车跑≥每周标准）。
7. **45DN**（已修584，待验收）：观测面扩到 8 点——实体加入链（`ServerLevel.addFreshEntity`）／伤害链（`LivingEntity.hurt／setHealth`）／命令面（`Commands.performCommand`）三链取证；自证行 `取证=…/加N/伤N/令N`。
8. **45DO**（已修585，待验收）：反制链——**AntiRecur**（嫌疑板同源复发 ≥3/30min ⇒ 写「建议点名」；只建议不自动下刀）＋**BootHeal**（agent：FAST/STORM 检出 ⇒ 就绪后重挂 transformer＋点名范围快照；台账 `[车45DO BootHeal]`）。
9. **45DP**（已修586，待验收）：**换类巡检扩面**——KlassGuard 监视面扩至「Minecraft 本体／Boss 血条（BossHealthOverlay）」，GUI 期望类升级为 ForgeGui（消误报）；自证行 `换类巡检=扫N/换M`；四道闸还原逻辑不变。
10. **45DQ**（已修587，待验收）：**自证行快照对账**——每 300s 把「mod 自证串＋agent 成绩单」落 `terminalbane-selfcheck-snapshot.txt`；与上一份 diff（面消失/同进程疑归零）⇒ `terminalbane-selfcheck-diff.txt`＋台账；自证行 `快照=采N/差M`。
11. **45DS-DU**（已修588，待验收）：三件套——**FFM 降级**（FfmDowngrade：invokeExact/downcall 改名；默认关＋在案/点名）、**JVMTI 自愈升级**（selfAttach 先试＋ensureLast 兜底）、**服务端收包闸**（6 handler；审计档 `serverPacketGate`／可拒 `serverPacketGateBlock`）。
12. **45DV**（已修589，待验收）：**收包闸内容级判据**——物品（创造槽/容器携带物根级在案）／通道（ns 命名空间）／命令（危险名+选择器）；命中仅审计（`内K`）；自证 `收包闸=审N/拒M/内K`。
13. **45DW**（已修590，待验收）：**跨局对账**（CrossSession：store-last 快照＋启动历史在案/ drill 比对；修214 回灌之上补可见面）＋**收包闸二批**（+6 handler：PlayerAction/UseItem/UseItemOn/SetCarriedItem/PickItem/EditBook）＋**出包对偶**（Connection.send 抓进程内伪造 Serverbound；只审计）。
14. **45DX-DZ**（已修591，待验收）：**热路径第三批**（GuardPulse/StateProbe 补漏；其余 HOT=已一次性/功能性遍历）＋**闸门总览页**（K 菜单新页）＋**AntiRecur 红档**（≥6 次）＋一键采纳全部建议＋**容器操作复扫器** `scan_ops.py`（95 条启发式命中清单落报告）。
15. **45EA**（已修592，待验收）：**FFM 反抗升级**——降级类「回改/重载」指纹比对命中 ⇒ 过 SealGate 后升级整类封印（本次变换即生效）；重试/回改计数进成绩单 `ffmDowngrade=…`；键 `ffmDowngradeEscalate`（默认开）。
16. **45EB**（推演车）：**红队推演 v4**——三赛道（存档层滚动快照／资源战 QoS／重试-对抗模型）＋排期 **45EC~45EE**（详见 `terminalbane_红队推演_v4.md` ＝镜像 `REDTEAM_V4.md`）。
17. **45EC**（用户插单 · 已修593 · 待重启验收）：**界面全补**——agent long 9 键补滑块＋mod「无手写入口」16 数值键补入口＋两端标签 201 条全补齐（`audit_ui.py` 已升级：入口判定纳入 `AutoPages`、新增 long 覆盖检查；对账 0 缺口）。
18. 后线：红队推演 v4 三车顺延（存档层写入者取证＋档案哨兵 → QoS 度量＋保命核心集 → 对抗阶梯）。
19. **45ED**（审查修复 · 已修594 · 待重启验收）：CrossSession「仍加载」多 loader（自证行扩为 `跨局档=存N/对M/载K`；台账带「仍加载 X/Y」）＋hudRescue 去重＋agent 模板补 30 键＋`audit_keys`/`audit_deadkeys` 修正（复跑 0 误报）。
20. **45EE**（噪声治理 · 已修595 · 待重启验收）：mixin 自证改「多口径＋[APPLIED] 交叉」（刷屏降为一次性提示）、反射哨兵 ①② 改走已加载名单、线程守卫全栈扫描＋按对象跟踪（自然结束静默）、367-W33 只盯关键防线键（watchdog 不再误报）。
21. **45EF**（界面布局逻辑 · 已修596 · 待重启验收）：对抗五页旧代号横幅（攻防 I~V → 循环/容器/IO面/存档/侦察）＋嫌疑页按钮行序（刷新说明→采纳全部）＋「全守」页布尔 ◆ 前缀分组（与「全开」页对齐）＋`gui_layout_check` 升级为 44/44 页覆盖（纳入 AutoPages 两页）。
22. **45EG**（目标 jar 补丁 · 全知之刃/Source of Annihilation · God 可杀化 · 待重启验收）：`GodEntity` 两处——`isInvulnerableTo`→恒 false＋每 tick 自我登记改自我摘除（`ProtectList.cj`→`cg`）；jar `2d2ee1e2`。
23. **45EH**（持剑神躯 · 已修598 · 待重启验收）：照「全知之刃」ProtectList——读取层锚定（血量读作≥1／isAlive／isDeadOrDying／死亡计时）＋移除层闸（setRemoved/setLevelCallback 取消）＋硬免疫（isInvulnerableTo=true）；4 键＋新页「神躯」；mod `2f402279`。
24. **45EI**（攻击端拆甲 · 已修599 · 待重启验收）：**拆甲窗口**（处决链开 6~8 秒窗：窗口内目标 `isInvulnerableTo→false`／`isDeadOrDying→false`，治“打不动/假死免疫”）＋**两段式**（先拆甲、后压制与语义击杀）＋**穿透走到底**（BaneCore/ForceHurt/Suppressor 每处都开窗＋清帧）；开关 `armorBreak`（默认开，「手段」页）；mod `52277cda`。
25. **45EJ**（防御端 · 已修600 · 待重启验收）：①**护体自证＋阶梯自愈**（金丝雀零命中≈15s ⇒ 兜底＋经 agent 按需 retransform 重挂 mixin）；②**神躯免死反制**（拦死亡＋清效果/吸收；客户端强关死亡/假死界面＋逃生重生请求）；③**档案哨兵（存档层）**（玩家档案基线＋每分钟比对＋跨局比对）；3 键默认开；mod `73a9d87b`。
26. **45EK**（推演车 · 红队推演 v5 出档）：两车——**45EL《除根与盲区》**（除根编排＋相机守卫＋存档写入者取证）→**45EM《资源战与底牌》**（QoS 二期＋底牌 backlog）；详见 `terminalbane_红队推演_v5.md`（＝镜像 `REDTEAM_V5.md`）。
27. **45EL**（除根与盲区 · 已修601 · 待重启验收）：①**除根编排**（嫌疑页「除根：root」＝一键 7 链：点名／类封印前缀／包闸＋渲染链＋命令面=覆盖／类型清场／跨局登记；逐项台账 `FCL/terminalbane-exterminate.log`；「撤单」移除点名/解封，跨局登记保留）；②**复活源自动点名**（拒绝重加入闸口拍栈 ⇒「建议点名·复活源」含 via＋loader 链；默认只建议）；③**相机守卫**（无输入被迫转向 ⇒ 告警；写回另键）；④**存档层写入者取证**（NbtIo/playerData 写侧，只取证不拦）；mod `c17b6e45`。
28. **45EM**（资源战与底牌 · 已修602 · 待重启验收）：①**QoS 二期**（`core/Qos`：巡检簇总耗时计量＋每 60s TOP5 台账；>80ms×3 ⇒ 降非核心、<30ms×60s 恢复＝`QoS=降N/回M`；保命核心集＝同步槽/血条/收包/直包/心跳/神躯；对手侧优先降＝渲染哑火 1s→250ms）；②**连击穿透档**（ForceHurt 同挥 3 拍/每拍清帧）；③**伤害底牌**（`terminalbane:tb_death_card` 全 bypass：无敌/护甲/抗性；冷却=手动清帧）；④**傀儡/宠物轻神躯**（默认关）；⑤**受击自动反制**（短窗拆甲＋「建议点名·受击反制」）；⑥**一键隐忍档**（闸门页按钮；探针 30s→120s/写盘 60s→180s＋证据断点）；mod `919f0b9b`。
29. **修603**（审查修复 · 已装机）：借刀面封口——`Exterminate.execute/revokeLast/noteReviver`、`DeathCard.strike`、`StealthMode.activate`、`Qos.end`、`ArchiveWriterTrace.note`、`HitCounter.onHurt` 全部接入 CallerGuard（只认本域）；`Exterminate.norm` 补框架前缀黑名单；伤害底牌补 `bypasses_cooldown` 标签（1.20.1 实有 BYPASSES_COOLDOWN=f_273918_）；相机守卫防伪造（mixin 栈验＋传送/维度豁免＋`/拒`计数）；撤单改栈式（≤8，可连按逐条）；mod `675bca5b`。
30. **红队推演 v6**（推演车 · 出档）：三赛道——**45EN《数据与扩展面》**（标签/数据面哨兵＋Capability 扩展面审计）→**45EO《事件与引用面》**（事件竞位镜像＋引用面尾款：commonPool/Cleaner/supplyAsync）→**45EP《信任链》**（保存/退出完整性哨兵＋文案/日志防伪短码）；详见 `terminalbane_红队推演_v6.md`（＝镜像 `REDTEAM_V6.md`）；实证：TagKey/Capability 引用全树=0。
31. **修604**（插单 · 已装机）：「蛋变剑」定因＝`SwordIdentity`（修346-W9）判据 `contains("bane")` 命中自家命名空间「terminalbane」⇒ 自家物品（如 `sword_warden_spawn_egg` 剑御傀儡刷怪蛋）被当冒牌剑自动换真剑；修法＝**自家命名空间豁免＋`*_spawn_egg` 结构性排除**；日志铁证 12:54:39 `[修346-W9 自动换回]…（terminalbane:sword_warden_spawn_egg / 元设定权柄 · 剑御傀儡）⇒ 已换回真剑`；mod `4e4caa0e`。
32. **修605**（插单 · 已装机）：「剑御傀儡的防御打开」——`HolderWard.companion` 纳入 `com.terminalbane.entity.SwordWarden`（读取层＋移除层**轻神躯**；与其自身七件套互补），`puppetWard` **默认 true**（同时覆盖被驯服宠物）；「神躯」页补一行；mod `3e165e8f`。
33. **修606**（插单 · 已装机）：「拿其他模组剑打也会弹聊天提示」定因＝KillFeed（修275）守门用 `BaneGuard.holding`＝带剑(含背包) ⇒ 用别的武器杀怪也播报裁决词并跑「词即效果」链；修法＝**只认「主手＝`BaneSwordItem`」**；日志铁证 13:09:34 `[CHAT]…公理改写·监守者…`；mod `18016fd7`。
34. **修607**（车45EQ · 帧率止血 · 已装机）：①**agent**：就绪后补课 retransform 风暴抑制（单次≤16／两次≥8s／批间让路 200ms）——治 13:09:34~37「11 批 back-to-back retransform ⇒ 服务端落后 2s」；②**mod**：`ServiceLedger` jar 读数缓存（mtime+size 未变不碰磁盘）＋单轮预算 150ms 分片——治服务表峰值 735ms；agent `dfaeca4b` / mod `0290d500`。
35. **修608**（车45ER · 已装机）：①**同伴防删**：剑御傀儡在 `puppetLock` 下**全理由不可移除**（含 KILLED 直删；逃生闸=puppetWard 关）＋`[同伴守卫]` 台账＋`同伴闸=拦N` 自证；顺手 `ArmorBreak.open` 加 CallerGuard（防借开窗破免疫）；②**服务表后台化**：`ServiceLedger` 扫描移出 tick 线程（`tb-service-ledger`，首扫延后 20s）；③agent 补课再降（单次 8／间隔 6s／每轮都跑）；mod `6fc35113` / agent `7849ba26`。
36. **修609**（车45ES · 已装机）：**傀儡哨兵·自动重建**——新 `core/WardenKeeper`：每 1s 登记 `SwordWarden`（UUID+维度+坐标 ≤64）；记录中的傀儡不见了 ⇒ 台账+聊天+**按原坐标自动重建**（坐标不可用退化到玩家旁；全局重建冷却 3s）；自证 `傀儡哨兵=记N/失M/重K`；开关 `wardenKeeper`（默认开）。定因：无尽混沌神剑**右键清场**（实体 73→1）绕过修608 的**方法级** `setRemoved` 闸；mod `a1329dc3`。

## 四、矩阵维护制度（车45DM 定稿）

**1. 每车收尾（自动）**：跑 `bash /root/audit_all.sh` —— **第⑦步（`audit_matrix.py`）自动核对本表**：
- 锚点一致性：头部「装机锚点」vs 设备实际 mod/agent md5（不一致 ⇒ 更新「更新时间」行）；
- 缺口箭头：列出所有 `→45DX` 待兑现指向，供逐条复核；
- 状态统计：🟡/🔴 行计数（趋势盯防）；
- 双端镜像：`/sdcard/Download/terminalbane_对手矩阵表.md` ↔ `/root/projects/terminalbane/OPPONENT_MATRIX.md` md5 一致。

**2. 每车收尾（人工）**：本车若新增/确认了对手手段 ⇒ **先补本表「对手手法」列，再决定防法（不先写代码）**；有防线落地 ⇒ 状态升级（✅（待验）→ ✅）并附证据行；改「更新时间」行（车号/版本/锚点）。

**3. 复扫（≥每周）**：`bash /root/audit_ldc.sh`（已挂对账⑥、每车自动）；深扫 `python3 /root/scan_ldc.py <解包目录>`（大改后手动）。

**4. 触发式（出现新症状时）**：按本表「通用手法族」逐条问「它是不是用这条干的？我方判据/日志是否命中？」——先定手法，再定凶手类，再定刀；不得从日志层猜。

**5. 举证纪律**：状态改动必须可举证（日志行/双证）；「已防」但缺证据的写 🟡。

**6. 引用同步**：本表与交接卡/摘要的「对手矩阵」引用同步；跨车更新时改「更新时间」行，并让卡顶快照/摘要跟随。