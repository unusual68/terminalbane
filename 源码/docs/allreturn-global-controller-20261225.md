# 全返回控制器：一键全局开/关 + 隐藏类登记（2026-12-25 · task-2）

## 一、语义变化

用户要求：「全返回控制器还是改成一键开启和关闭不要只对单个目标生效。」
上一轮（round0400）为防止全局压平误伤把开关收窄成“只允许左键单目标”，本轮改回**真正的一键全局开关**，同时保留/加严安全护栏。

| 入口 | 语义 |
|---|---|
| 控制器**右键** / **G 键** / K【常用】或【审计】全返回开关 | **一键全局全返回开/关**（不再是“仅目标级”） |
| 控制器**潜行右键** / H 键 | 循环档位（保留） |
| 控制器/剑**左键**目标（全局开关开时） | 单目标施放：按 `allReturnStructuralTargeting` 把**用户显式点名**的目标类登记进 agent `structuralTargets`（隐藏类归一化基类名）；否则走实例/回落。全局关时左键仍提示“未开启” |
| 回响页**全局软空壳** `echoSoftShell` | 仍独立（K 界面单独开）；控制器开关**不通过**软空壳做全局，且开/关都会把 `echoSoftShell` 置 false。K 界面关闭软空壳时若控制器全局开着，只退出 ALL、**保留**控制器全局（V,Z+auto/structural=true）；否则全关恢复 |
| **启动安全复位** | 保留：`ClientEvents.syncAllReturnOnStartup` 发现上一局残留时调 `setEnabled(false,"启动安全复位")`；重启默认关，需显式按控制器/G 开启 |

默认关、不持久跨局开启（allReturnEnabled 文件值仅在当局生效，下一局启动复位为 false）。

## 二、开关数据流（谁调哪个 AgentBridge 方法）

`AllReturnActions.setEnabled(enabled, source)`（G 键/控制器右键/K 界面统一入口）：

1. 本地：`BaneConfig.allReturnEnabled = enabled`；`BaneConfig.echoSoftShell = false`；`BaneConfig.save()`。
2. `EchoSwitches.applyNow("全返回开关:"+why)`：若软空壳此前开着，走 `applySoftShell(false)`（按 `allReturnEnabled` 分支，见上表；关闭分支会落盘 false/V,Z，防止热重载把“关”顶回“开”）。
3. `pushGlobalToAgent(enabled, why)`：
   - **开**（agent 未加载时**不**写 true 到 agent 配置，返回 false）：
     `setStructuralMode("V,Z")` → `setString("structuralMode","V,Z")` → `setAllReturnAuto(true)` → `setAllReturnStructural(true)` → `touchReload()` → `applyAllReturnNow(true, why+"·全局全返回开")`。
     **不**调用 `setStructuralTargets`（保留已有显式目标，不批量写类）。
   - **关**（agent 未加载时仍把 agent 配置写回全关，安全方向，但返回 false）：`setStructuralMode("V,Z")` → `setAllReturnAuto(false)` → `setAllReturnStructural(false)` → `applyAllReturnNow(false, why+"·全局全返回关并恢复")`（先恢复自动改写类）→ `setStructuralTargets("")`（清空显式目标）→ `touchReload()` → `applyStructuralNowAsync(why+"·全返回关闭·清空结构目标")`（空 targets ⇒ agent `NativeBridge.unpinAll()` + 旧 targets 恢复）→ `touchReload()`（确保配置/运行期为 false，不额外触发额外重载）。
   - 返回值 = `applyAllReturnNow(...) > 0`（已调度）。
4. 记录 `pendingGlobal`（成功=null；失败=enabled 期望值）。日志 `[全返回] 全局开关[...]` 打印 agent同步状态、运行期 `allReturnAuto/allReturnStructural/structuralMode`、软空壳状态。
5. **延迟对账**：`EchoSwitches.applyNow` 末尾（tick 每 500ms 调用）→ `AllReturnActions.reconcilePending()`。仅当本地开关仍等于 pending 期望、`echoSoftShell=false`、agent 已加载时补发；成功后清 pending 并记日志。agent 未加载时直接跳过（不刷屏、不阻塞）。软空壳开着时让路给软空壳（避免把 mode=ALL 降回 V,Z）。重试带退避：首次 2s，失败后 4s→8s→16s→30s 封顶，避免 agent 永久未就绪时每 500ms 写盘/触发无意义热重载。
6. 对外提示：`stateLabel()` 返回“§a开 / §e开（待 agent 就绪）/ §c关 / §e关（待 agent 确认恢复）”；控制器聊天栏在 `synced=false` 时明确写“agent 未连接/未就绪，暂未生效/恢复尚未确认（稍后自动重试；仍无效请重启）”。**不会出现聊天栏说开实际关/假关/假恢复**。关闭路径不靠重启恢复，提示“按同一键关闭即恢复”。

## 三、隐藏类支持（mod 侧）

- `structuralPossible(Class)`：不再拒绝隐藏类（去掉 `Class.isHidden()` 与 `"/0x"` 拒绝逻辑）；只要 `baseSlashName(c)` 非空即放行（纯字符串，低版本 JDK 不反射、不炸）。
- `normalizeSlashName(String)` / `baseSlashName(Class)`：点号→斜杠，剥掉 `/0x...` 与 `+0x...` 后缀；例：`plz.lizi.supersteve.entity.SuperSteveEntity/0x0000000800de0000` → `plz/lizi/supersteve/entity/SuperSteveEntity`。点+斜杠混合、`.0x` 形态都处理。
- `looksHiddenClass/looksHiddenName`：按名字后缀判断隐藏类（仅用于提示/日志）。
- `registerStructuralTarget(String)`：先归一化；已存在（按归一化名比较）则幂等并确保 `allReturnStructural=true`；agent **未加载**或 `applyStructuralNowAsync<=0` 时返回 **false**（不谎报成功，交调用方走实例/回落处决）。
- `unregisterStructuralTarget(String)`：按归一化基类名移除（隐藏类/点号旧条目一并对齐），撤销 `unpinClass`（原条目+归一化名）；列表空且全局未开时才关 `allReturnStructural`。
- `apply()`：删除“目标类是隐藏类⇒跳过”分支；隐藏类正常登记，聊天栏/日志写明：
  - 聊天：`结构全返回已登记并立即应用（隐藏类→基类）：§e<基类名>｜原始名 <原名>｜由 agent 清隐藏位后重转换；可用控制器潜行左键撤销`
  - 日志：`[全返回] 隐藏类目标登记基类名 <基类>，由 agent unhide+retransform（原始名 <原名>）`
  - 隐藏类额外做能力探测：`hiddenRetransformSupported()` 反射调 agent `TBAgent.hiddenRetransformSupported()`；旧 agent/探测 false 时**不登记**，聊天栏/日志写“当前 agent 不支持隐藏类重转换…改走实例/回落处决”。
  - 仅当类名无法归一化、隐藏类探测不支持、或登记失败（agent 未挂/未就绪）才回落实例/处决。
- 控制器潜行左键撤销登记逻辑保留（对隐藏类同样按归一化名撤销）。
- `isProtected()` 对隐藏类实例按归一化基类名匹配 `structuralTargets`。

## 四、安全护栏（mod 侧能做的）

1. **structuralTargets 只放用户显式点名目标**：全局开关开启时 `pushGlobalToAgent(true)` 不写 `structuralTargets`；`sweep()` 在 `isAutoActive()` 时不再批量登记；`AllReturnAutoTargets.consider()` 在 `BaneConfig.allReturnEnabled || echoSoftShell || agent 运行期 allReturnAuto=true` 时直接 return（**全局自动下不需要自动填表，且避免把纯自动目标变成显式 structuralTargets 绕过只读血覆写护栏**）。
2. **与 agent OverrideStripper 的约定（hidden-native 已确认）**：纯自动目标（仅 `allReturnAuto`/来源 mods+healthCheat 命中，非 `structuralTargets`/sealClasses/sealTargets/stripOverrides/drill 显式前缀/剑命中）**不剥** `getHealth/setHealth/isDeadOrDying/isAlive` 等读血/判死覆写，只剥其余死亡链；显式目标（含隐藏类基类名命中）照旧全剥。**mod 侧不得把全部第三方类写进 structuralTargets**（否则会升级为显式目标、绕过护栏）。修复 2026-12-25 04:00 局 BossEntity 0 血重演的基础。
3. **不碰软空壳**：控制器开关不打开 `echoSoftShell`；开启时确保它 false，关闭时无条件清并走软空壳关闭分支；`applySoftShell(false)` 按 `allReturnEnabled` 分支，避免“关控制器却保留软空壳”或“关软空壳却关掉控制器全局”。
4. **启动安全复位**保留（重启默认关）；`setEnabled(false)` 幂等，agent 未加载时不阻塞（本地关闭 + agent 配置写回全关 + 明确提示）。
5. 聊天栏/tooltip 警告：全局全返回会压制所有第三方模组（含隐藏类）的非关键逻辑；若发现某模组异常（如生物 0 血），按同一键关闭即恢复（无需重启）。
6. `isAutoActive()` 增加 `AgentBridge.isLoaded()`，agent 未加载时不会把外部实体误当“已全返回保护”跳过压力层。

## 五、旧文案清理清单

| 文件 | 改动 |
|---|---|
| `item/AllReturnControllerItem.java` | use 右键聊天栏（全局一键开/关 + pending 真实状态 + 异常关闭提示第二行）、潜行右键档位提示、tooltip 全改；左键未开启提示；类注释 |
| `client/BanePages.java` | 常用页“全返回开关（全局一键）”描述；结构全返回名单项说明；控制器·结构全返回登记说明（显式名单/隐藏类基类名/全局不批量写） |
| `client/BanePagesExtra.java` | 审计页状态行与“全返回（All-Return）开关”描述；回响页软空壳关闭说明同步 |
| `client/KeyNames.java` | allReturnEnabled / allReturnControllerEnabled / allReturnStructuralTargeting / allReturnAutoTargets / echoSoftShell 标签 |
| `core/AllReturnActions.java` | 类注释、setEnabled 注释/日志、apply 消息全部改全局语义 |
| `core/EchoSwitches.java` | 类注释、applySoftShell(false) 注释/日志/行为、applyNow 末尾 pending 对账 |
| `core/AllReturnAutoTargets.java` | 全局/软空壳/运行期 auto 时跳过自动填表（lead 批准加入 task-2 范围） |
| `core/BaneConfig.java` | allReturnEnabled / allReturnAutoTargets 字段注释（仅注释，无新字段） |
| `docs/allreturn-global-controller-20261225.md` | 本说明（新建） |
| **`item/BaneSwordItem.java`（未改，由 lead/deathfx-render 同步）** | 第105-110行旧文案“仅控制器目标级生效（全局自动全返回保持关闭）/已关闭全局自动并恢复”；已把替换文案+行号发 lead。第117-119行日志可选改。第126-148行档位提示仍准确 |

构建门禁 C1/C2/C5/C10/C11 均通过（C11：选项=324，UI接线=223，有行为=223，无行为=0；未新增 BaneConfig 字段）。

## 六、验证点

- **构建前本地检查**：`check-quotes.py` 通过；`check-consistency.py` FAIL 0/WARN 0；用既有 build-mod 产物 + Gradle 缓存 jar 对 8 个改动文件做 `javac` 语法/引用检查通过（不是完整 Gradle 构建，Lead 统一构建/装机）。
- **打开**（控制器右键/G/K）：聊天栏“全局全返回：§a开…一键对所有外部模组类（含隐藏类）生效；再按一次关闭并恢复”，日志 `[全返回] 全局开关[控制器右键] ⇒ 开（全局自动，含隐藏类…）… agent同步=已调度… allReturnAuto=true allReturnStructural=true mode=V,Z… 软空壳=关`；agent 日志出现 `[全返回·打开即生效] 已调度…enable=true`，自动目标**不**产生 `[修626-W D1 剥覆写] …读血/判死覆写`（只有显式目标/剑命中才可剥）。
- **关闭**：聊天栏“全局全返回：§c关…已关闭并恢复被改写的类（清空显式结构目标）”；日志 `agent同步=已调度｜运行期 allReturnAuto=false … 软空壳=关`；agent 日志出现恢复类；`structuralTargets` 清空、native pin 撤销。
- **软空壳不串**：K 回响页开软空壳（BaneConfig.echoSoftShell=true）后按控制器右键开 → echoSoftShell 被置 false 并保留全局 auto=true/mode=V,Z；控制器全局开着时 K 回响页关软空壳 → 仍保持 allReturnAuto=true/mode=V,Z（不会“关软空壳顺带关掉控制器全局”），且聊天/日志仍显示控制器开。
- **假关回归**：软空壳开着时按控制器关闭 → 本地 allReturnEnabled=false、echoSoftShell=false、agent 运行期 allReturnAuto=false、mode=V,Z、targets 空；重开热重载不把 allReturnAuto 顶回 true。
- **agent 未连接/未就绪**：聊天栏/日志显示“agent 未连接/未就绪，暂未生效/恢复尚未确认（稍后自动重试；仍无效请重启）”，且 pending 在 agent 就绪后自动补发成功（日志 `[全返回] 延迟同步成功`）；不会显示假“已生效/已恢复”。
- **左键单目标**：全局开时控制器左键普通类 → “结构全返回已登记并立即应用”；隐藏类（agent `hiddenRetransformSupported()=true`）→ “（隐藏类→基类）基类名 … 由 agent 清隐藏位后重转换”，日志 `[全返回] 隐藏类目标登记基类名 …，由 agent unhide+retransform`；隐藏类但 agent 不支持（探测 false/旧 agent）→ “当前 agent 不支持隐藏类重转换…改走实例/回落处决”；潜行左键撤销按基类名移除；agent 未加载 → “结构全返回登记失败（agent 未挂/未就绪/配置不可写）…改走实例/回落处决”。
- **启动复位**：完全重启后 allReturnEnabled=false、echoSoftShell=false、agent allReturnAuto/Structural=false、mode=V,Z、targets 空（即使上一局开着），需显式按控制器/G 才开启。
- **护栏**：全局开时不会批量写 `structuralTargets`；`AllReturnAutoTargets.consider` 不填表；`sweep` 不批量登记。

## 七、待 agent 配合项（hidden-native）

1. `TBAgent.applyAllReturnAuto(true/false)` 扫描/恢复隐藏类：native 清 `_access_flags` 隐藏位 → `isModifiable` → retransform；`APPLIED` 台账用归一化基类斜杠名（兼容 `/0x`、`+0x`、`.0x`）；关闭时按归一化基类名找回全部已改写类（含隐藏类）。
2. `OverrideStripper` 显式目标制：纯自动目标不剥读血/判死覆写；显式目标（`structuralTargets` 命中/隐藏类基类名/剑命中登记等）照旧全剥。
3. `NameMatch.structuralHit`、台账匹配、`structuralTargets` 扫描先归一化 `/0x`、`+0x`、`.0x`；隐藏类实例按基类名匹配。
4. 隐藏类不做 native pin（避免误钉同名基类）；清空 `structuralTargets` 触发 `unpinAll` 不误伤；显式隐藏类恢复走重配置触发的 `sealEmergencyRewrite`。
5. 隐藏类能力探测点（已落地）：hidden-native 已提供 `public static boolean com.terminalbane.agent.TBAgent.hiddenRetransformSupported()`（JDK 有 isHidden + NativeBridge 已加载 + native 能读合法 _access_flags；旧 agent 无此方法 ⇒ 反射失败=false）。mod 侧 `AllReturnActions.hiddenRetransformSupported()` 反射探测：隐藏类目标探测为 false 时**不登记**，聊天栏/日志明确“当前 agent 不支持隐藏类重转换…改走实例/回落处决”，不谎报成功；探测为 true 才登记并返回成功。
6. 关闭路径：agent 侧 `applyAllReturnAuto(false)` 不调 unpinAll（避免误清仍存续的显式目标钉住；隐藏类不做 native pin）；mod 侧按顺序调 `applyStructuralNowAsync` 触发 unpinAll。targets 已清空后 `sealEmergencyRewrite(null,newCfg)` 只收 sealTargets/sealClasses、不会把旧 structuralTargets 封回；隐藏类恢复由 `applyAllReturnAuto(false)` 与热重载 old targets 恢复两条覆盖。

## 八、风险与注意

- **全局全返回本质仍会压制所有第三方模组（含隐藏类）的非关键逻辑**（这是用户要求的一键全局）。护栏只能确保“纯自动目标不剥读血/判死覆写”，不保证每个模组都完全正常；发现异常按同一键关闭即恢复（不靠重启）。
- **显式目标升级**：用户左键点名的类/隐藏类基类名进入 `structuralTargets` 后会被 agent 视为显式目标，允许剥死亡链覆写；这是“用户显式点名”的既定契约，不影响未点名类。
- **agent 未加载的开启**：本地 `allReturnEnabled=true` 会保存（聊天明确“暂未生效”），但**不写** agent 配置 true，避免下次带 agent 启动时在启动安全复位前短暂全局压平；重启/启动复位会把本地置 false。
- **pending 仅本进程有效**：agent 未加载时不会自动出现（javaagent 未挂需带参重启）；日志/聊天已给“仍无效请重启”提示。
- **K 界面直接改 agent 的“结构全返回/软空壳”开关**仍存在（`BanePages` 的 agent 结构开关、回响页软空壳），属高级手动入口；控制器全局开关不依赖它们，关闭控制器会清 targets 并清软空壳。
- **全返回自动填表**在控制器全局关闭时仍按原逻辑工作（ledger 成功后填名单）；全局开启时已跳过。
- `AllReturnActions.sweep()` 当前无调用点（死代码）；仍同步了隐藏类归一化与全局不批量登记，避免以后接线时破坏护栏。
