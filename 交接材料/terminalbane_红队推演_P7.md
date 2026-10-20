# TerminalBane 红队推演 P7（车45DR）—— FFM反制降级／JVMTI·native军火库／服务端收包闸

> 口径：**先推演后开**；只列「攻击侧手法框架＋挂接 API」，不给攻击侧成品代码；每条 = 「攻击侧（推演）→ 我方现状 → 缺口 → 补法（结构性判据/挂接点）→ 三问（默认安全？有台账？有逃生闸？）」。
> P6 已在 582/583/45DM 消化；本篇 = 手段加强 v2 清单最后一项 P7。镜像：`/root/projects/terminalbane/REDTEAM_P7.md`。

---

## 一、FFM 反制降级（对手自己类内 invokeExact／落地方法哑火）

### 1.1 攻击侧（推演）
- FFM 的调用落地＝`MethodHandle.invokeExact`（downcall 的"最后一跳"）；字节码里是一般 `invokevirtual`（目标 `java/lang/invoke/MethodHandle`，描述符**随调用点多态**），句柄来源由工厂/bootstrap 决定 ⇒ 普通"目标类白名单式审计"容易"只见形状不见目标"。
- 与修348-W14 的结论一致：invokedynamic/invokeExact 属"静态替换够不着"的路。

### 1.2 我方现状
- 检测：`NativeFormAudit`（形态词：`java/lang/foreign`/`Linker`/`FunctionDescriptor`/`SymbolLookup`/`invokeExact`/`Linker$AArch` …；≥3 形态词 ⇒ 判"自带/移植 FFM"）；45DJ 独立探针（300s/20 类）。
- 处理：`BytecodeEditor.hasIndy()`（tag18 扫描）＋ `indyCallsiteLog`（默认 true，仅日志）＋ **`indyHardSeal`**（整类封印，**默认关**，BaneTransformer）。
- 诚实边界：FFM"只检测不反制"（矩阵表 v2.0 记载）。

### 1.3 缺口
1) 检测与处理**未联动**（NativeFormAudit 命中不触发任何降级）；
2) 现有动手件只有"整类封印"（粒度粗、默认关）；
3) 无"**单调用点降级**"（invokeExact 调用点 → 等长桩）。

### 1.4 补法（建议车 45DS）
- A. **联动**：NativeFormAudit 命中（在案/点名）⇒ 调 BytecodeEditor 对**该类的 invokeExact 调用点**做"降级"：按**调用点的实际描述符**（读常量池 NameAndType）生成等长桩——pop 参数 → 抛 UnsupportedOperationException / 或按返回类型返回零值（栈等价，沿用 NEUTER 等长纪律）。
- B. 口径：仅第三方 ＋ 仅"在案名单或 drillTargets"（同 45DH 目标侧规则范式）；**默认只审计**，点名后降级生效。
- C. 逃生闸：沿用 `indyHardSeal` 总开关 ＋ 新键 `ffmDowngrade`（三处齐、进界面）。
- 三问：默认安全=仅审计/仅在案；台账=`[FFM降级] 类/点/写入者`；逃生闸=`ffmDowngrade=false`（且整类封印不叠加）。

### 1.5 风险/难点
- invokeExact 描述符多态：桩必须按**调用点描述符**生成（施工车先做"描述符解析器"功课）；误伤面控制=只在案/点名。

---

## 二、JVMTI / native 军火库反制（桥面封堵 ＋ 自愈通道升级）

### 2.1 攻击侧（推演）
- 对等物：`jvmti_lockdown`（能力锁）、CFLH 桥接管、native agent 夺取；**其 DLL 在安卓不可用（⚪）**，但原理可移植（.so + JNI）。手法 = ①关支持位 ②占 CFLH ③摘 transformer ④attach 面骚扰。

### 2.2 我方现状
- `JvmtiProbe`：三类探针 ＋ 45DJ 自保（异常 ⇒ `TransformerEvictor.ensureLast` 重挂 + 排末位）；
- `SelfAttach`（修291 **已建**）：把本 agent jar 再 loadAgent 到当前 JVM；**默认 `selfAttach=false`、未与 JVMTI 异常联动**；
- `NativeGuard`（拦加载：System.load/load0/findNative/JNA、可写目录拒）＋ `NativeAudit`/`NativeProbe`。

### 2.3 缺口
1) JVMTI 能力被禁时只有"重挂 transformer"一条路——**自愈通道（SelfAttach）闲置**；
2) 无"CFLH 双通道互证"；
3) 已加载 .so 的滥用无 Java 侧反制（**维持诚实留白**，不做 shellcode）。

### 2.4 补法（建议车 45DT）
- A. **升级 selfGuard**：JvmtiProbe 异常分支 → 先尝试 `SelfAttach`（attach 可用时完整重挂 agent）→ 失败回退现有重挂+排末位；台账升级 `[JVMTI自保·通道]`。
- B. **双通道互证（可选，默认关）**：注册第二个轻量 transformer（只做"我方类完整性回证"），两通道互检存在性，"一条被摘→立即从另一条补挂"。
- C. 保持：native 反制不自动（收益<风险）；只做"加载拦截 + 已加载审计"。
- 三问：默认安全=（A）仅异常触发+30s 冷却；（B）默认关；台账=自证行升级；逃生闸=`jvmtiSelfGuard`/`selfAttach` 分开关。

### 2.5 诚实边界
- attach 在部分安卓运行时不可用（FCL/ART）——打开也要 try/catch 静默；native 战斗不升级。

---

## 三、服务端收包闸（ServerGamePacketListenerImpl 关键 handler）

### 3.1 攻击侧（推演）
- 同 JVM 对手 mod 可直接构造/伪造 Serverbound 包对象走服务端 handler（不走网络）⇒ **绕开客户端侧所有闸**；目标：创造性背包写、容器洗牌、移动拉拽、交互/攻击、命令、自定义载荷、能力改写。

### 3.2 我方现状
- 客户端：`ClientDirectGate`（在案类型 SetEntityData/SetEquipment 取消）；
- 取证：`TracePoint.notePacket`（近 20 种包型形状，只记账）；
- 对象面：`ServerObjectGuard`/`WorldReadGuard`/`ContainerObjectGuard`；
- **服务端 handler 面：无统一闸**。

### 3.3 补法（建议车 45DU）
新 mixin `ServerPacketGateMixin` 挂 `ServerGamePacketListenerImpl` 关键 handler 的 HEAD（首发 6 个）：

| handler | SRG | 判据（结构性） | 首发动作 |
|---|---|---|---|
| handleSetCreativeModeSlot | `m_5964_` | 槽位/物品 ∈ 在案 | 审计（点名后拒） |
| handleContainerClick | `m_5914_` | 容器 ∈ 在案（ContainerObjectGuard 名单） | 审计 |
| handleMovePlayer | `m_7185_` | 位移超阈值且非我方豁免 | 审计（**不拒**：防回拉） |
| handleInteract | `m_6946_` | 目标 ∈ 在案｜交互类型异常 | 审计 |
| handleChatCommand | `m_214047_` | 危险命令 ＋ 非玩家来源（接修340-W10 口径） | 审计 |
| handleCustomPayload | `m_7423_` | 载荷通道命中在案命名空间 | 审计 |

- 纪律：**默认只审计**（台账+嫌疑板），点名后开拒；"在案名单"同一真源（`TypePurge.inCaseTypes`）；服务端线程安全照 `ClientDirectGate` 计数模式。
- 三问：默认安全=审计档；台账=`[车45DU 收包闸] 包=…/判据=…｜来源=…`；逃生闸=`serverPacketGate=false`。

### 3.4 风险
- 拒包要与协议语义一致（能 cancel 的用 cir；否则只审计）；移动包拒会造成回拉 ⇒ 宁审计。

---

## 四、排期建议（后续车，按此开）
- **45DS**：FFM 反制降级（§1.4）——先"联动+审计"，点名后降级。
- **45DT**：JVMTI 自愈通道升级（§2.4 A，＋B 默认关）。
- **45DU**：服务端收包闸（§3.3，六 handler 审计档首发）。
- 之后：按战果回归矩阵表（缺口清单第 11 条更新为完成态）。

> 归档：本推演 = 后续车（45DS~45DU）的定向依据；施工时沿用四步车规；三问逐条已在文中给出。