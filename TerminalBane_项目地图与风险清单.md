# TerminalBane · 项目地图与风险清单

> 接手时间：2026-10-10（容器新建于今天 16:03）
> 依据：设备上的 3 个 jar 实测指纹、`terminalbane_交接卡.md`（1,901,361 B，逐字节搬入）、`terminalbane_交接摘要.md`（17,556 B）、`对手矩阵表.md`、`手段开关总表.md`、`红队推演 v4/v5/v6/P7`、`terminalbane_模组兼容审查.txt`、`terminalbane-agent.properties`、FCL 运行日志与 10-10 的 silence-dump。
> 口径：**只写我实际核过的东西**；凡来自文档而非实测的，都标「（文档）」。

---

## 0. 起点：三个 jar 到底是什么

| 文件（设备） | 大小 | md5 | 判定 |
|---|---|---|---|
| `/storage/emulated/0/terminalbane-1.0.0.jar` | 2,237,567 | `b875c991889e9d48a9462734f14e68e4` | **= 修625**，且与 `Download/tbmod.625.jar` **逐字节相同**（sha256 `8c867d63…`） |
| `/storage/emulated/0/terminalbane-agent.jar` | 611,704 | `94ac6e98ace674882b5444e5971d6a31` | = 交接卡顶部写的**本车 agent**（修621 那一版） |
| `/storage/emulated/0/terminalbane-hooks.jar` | 5,119 | `bf789046f14a2eec5e5b8d241b0c67cb` | 附加注入面小件 |

**装机现状（FCL，已实测）**

- mod：`/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar` → md5 也是 `b875c991`（修625 已装机）
- agent：`/storage/emulated/0/FCL/terminalbane-agent.jar` → md5 `94ac6e98`
- **最后一次实际运行 = 2026-10-10 02:36**：`FCL/log/latest_game.log` + `FCL/terminalbane-silence-dump-20261010_023650.txt`，现场是 `agent 心跳停摆｜停摆次数=1｜归因=挂起（挂起1/IO0/掉线0/扫栈0）｜抢救=1 次（重启 agent 线程成功）`
- 那一局的 Mods 段：永爱之刃 2.2-fix3、omnimobs 0.3.5、super-steve 1.7.1.4.2.1.0.0.1、**terminalbane 1.0.0**、混沌凋灵 1.0-Easy

---

## 1. 一句话定性

这不是普通玩法 mod，而是一套**客户端对抗/自保框架**：mixin 改原版类 ＋ 一个独立 Java agent 在运行期 retransform **已加载**的类，再配上六道闸门、若干哨兵、8 点写入者取证、44 页 K 菜单界面和一行到底的「自证行」。迭代已到 **修625**，文档体系（交接卡 1.9MB + 摘要 + 矩阵表 + 开关总表 + 红队推演）比代码本身还厚。

---

## 2. 架构地图

### 2.1 mod 侧（`terminalbane-1.0.0.jar`，Forge 1.20.1）

| 层 | 组成 | 备注 |
|---|---|---|
| 入口/界面 | `BaneConfig`（197 个公开字段）、`BaneConfigScreen`（44 页 / 7 大类）、K 菜单「矩阵/嫌疑/闸门」等页 | 纪律：**新手段必须进界面或配置** |
| mixin | `terminalbane.mixins.json`（8 个 guard mixin） | 新 mixin 必须进 SelfCheck |
| 实体/追踪自愈 | `WardenKeeper`（客户端副本守望、追踪启动、傀儡哨兵重建）、`TrackHeal`、`PickupHeal`、`EntityListGuard` | 修611/621c/621d/625 全在这条线 |
| 闸门/压制 | `Suppressor`（六道插入闸门 + 分因取证）、`TypePurge`（类型清场/禁生成）、封印 `SEALS` | 修622/623 在这里自伤过 |
| 对抗内核 | `DeathCard`（全 bypass 底牌）、`ArmorBreak`（拆甲窗口）、`HolderWard`/`SwordWarden`（持剑神躯）、`SwordIdentity`、`CameraGuard`、`Exterminate`（除根编排） | 走 tag/调用者验证收口 |
| 资源/性能 | `ServiceLedger`（服务表 + QoS 降载）、`HudRescue` | 修607/608 治过 735ms 尖峰 |
| 可观测 | `GuardEvents`、`SaveProbe`、`ReferenceSweeper`、`CrossSession`、`BootHeal`、`AntiRecur`、写入者取证（8 点）、自证行、多份 `FCL/terminalbane-*.log/.txt` 台账 | 「干涉必须点名」「取证带写入者类#方法:行」 |

### 2.2 agent 侧（`terminalbane-agent.jar`；配置 `terminalbane-agent.properties`，120 个公开字段）

- **启用条件**：扫 `modsDir`，没有未禁用的 `terminalbane*.jar` 就整体静默
- **硬拦截**：`sealMethods`（isName/isDeath/isDead/isLifeLocked/killEntity/killPlayer…）、`sealClasses`、`exitGuard`、`threadBlock`、`threadMark`
- **技术拦截族**：`guardNative/Jna/Unsafe/Asm/Javassist/ClassLoader/ModLauncher/Mixin`；另有 `strictBlock`（默认关）
- **守护线程**（10-10 转储实测）：`TBAgent`（配置热载）、`LastGasp`（心跳落盘）、`BootStallDump`（装模停摆转储）、`ThreadMask`、`HbReviver`（心跳复活）
- **反向守卫**：`AntiPurge`（配置守卫，会把「被外部改写」的配置**写回**）、`GuardDog`（名字含 unsafe/reflect/define/attach 的键**无条件立即还原**）—— 修620 定因就在这两道守卫缺「合法写窗」

### 2.3 hooks（`terminalbane-hooks.jar`）

5KB 的小件，作为 agent 的附加注入面；文档未展开，**待反编译确认**。

### 2.4 原构建/对账链（**本容器里已不存在**）

```
mod ：cd /root/projects/terminalbane && /root/gradle-8.7/bin/gradle build --offline
agent：cd /root/projects/tb_agent && bash build.sh     # 产物 build/jar/terminalbane-agent.jar
对账：bash /root/audit_all.sh                          # 7 步 ⇒ /storage/emulated/0/FCL/terminalbane-audit-report.txt
日志：FCL/log/latest_game.log、…/1.20.1-Forge580/logs/latest.log、FCL/terminalbane-agent.log
```

---

## 3. 未闭环清单（按证据强度排序）

| # | 事项 | 证据 | 状态 |
|---|---|---|---|
| O1 | **agent 心跳停摆**（10-10）→ **已定方向** | 见 [运行取证/O1_取证报告.md](<运行取证/O1_取证报告.md>)：停摆是**加载期误报**（0 BLOCKED、mod 侧照常打日志、`hb.txt静默=0s`、`transformer 名册读不到 ×30`、叠加 `墙钟前跳 60s`）；**同一晚真正严重的是 3 次「突死」**，其中 02:34:03 的 FML 崩溃报告点名 **SuperSteve**（`Agt$Tsf.TRANSFORMERS is null` @ `Agt.watch:104`），02:37:47 另一次紧跟在「修451 解封风暴 + 修624 打断第三方线程」之后 | **嫌疑排序 + 单变量实验已给出，待定罪** |
| O2 | **客户端副本「注册不全 + 位置滞后」** | 交接卡修625「未闭环」：`客端实体id表=0` 与 `渲染表=1~2` **自相矛盾**；`TrackHeal 追踪修复=0` 未触发 | 探针字段待核，需加「解析就绪」自证 |
| O3 | **「服务端追踪/分区账本」源头** | 修621→625 一条链（`wasn't found in section` 连刷、ChunkMap.entityMap 无该实体、类型清场自伤） | 修625 只做了兜底（亲取/直发），**源头未收口** |
| O4 | 修620 的「配置被写回」 | AntiPurge/GuardDog 缺合法写窗 | 修621 已加，**待重启验收** |
| O5 | v6 红队六条新面 | `红队推演_v6.md`（grep 实证：TagKey/ReloadListener=0、Capability=0） | **未开工**（原排期 45EN/45EO/45EP 被插单占用） |

### v6 六条（现成的待办清单）

- **A1 标签/数据面哨兵**：底牌依赖 4 张 `bypasses_*` tag，对手 datapack 可 `replace:true` 清掉 ⇒ 静默降级；补 `DataSentinel`（TagsUpdatedEvent + 5min 校验 + 台账）
- **A2 Capability/扩展面审计**：`AttachCapabilitiesEvent` 给「我玩家/剑/在案对象」挂 provider 可绕过三面清扫；补 `capAudit`（默认只建议不拒）
- **B1 事件竞位镜像**：生存事件多为默认优先级，对手在 HIGHEST 取消 ⇒ 直接响应类特性静默哑火；补镜像监听 + 心跳对账
- **B2 引用面尾款**：`ForkJoinPool.commonPool()` 队列扫描、`Cleaner` 注册表清尾未做；`supplyAsync` 调用点未核实
- **C1 保存/退出完整性哨兵**：`SaveProbe` 只测 `level.dat` 高频写，无「保存成功核验/退出对账」
- **C2 文案/日志防伪**：`GuardEvents` 无签名，同 JVM 对手可伪造我方口吻

---

## 4. 风险清单

### 4.1 结构性（不是 bug，是天花板）

| # | 风险 | 依据 |
|---|---|---|
| R1 | **四家抢底层入口**：pig2 与回响模块同时提供 `ITransformationService`；回响抢了 `ImmediateWindowProvider`（早期窗口层）；pig2 `MyLib2` 会「杀别人的 transformer」、回响会「截断变换器」⇒ 结构上注定互斗 | 兼容审查 §2 |
| R2 | **三家 AT 重叠在同一批实体内核**（Entity/ChunkMap/PersistentEntitySectionManager/EntitySection…）⇒ 实体移除/查找/区块存储三方互相拆台 | 兼容审查 §3 |
| R3 | **四家自带桥/agent**（pig2 自 attach、super-steve 内嵌 cfr、回响 mixinextras、靶两组 bridge）⇒ 都在抢「早期/反射/attach」 | 兼容审查 §4 |
| R4 | **回响模块 jar 没有 `mods.toml`** ⇒ 它的类对 FML 层不可见 = `gate/SelfProof` 常年 CNFE、本体引用 bootstrap 崩的**结构根因** | 兼容审查 §2 |
| R5 | **自伤面**：修610/616 盲改判据自伤；GuardDog/AntiPurge 会写回配置（修620） | 交接卡 |

### 4.2 运行面

| # | 风险 | 状态 |
|---|---|---|
| R6 | 帧率/卡顿：agent 补课风暴、ServiceLedger 735ms、tick 停摆 | 修607/608 缓解，未根治 |
| R7 | 装模期并发 retransform 自锁 | 45V 治过 |
| R8 | 客户端主线程被第三方线程冻死（`Thread-1` @ MyHelper、SSCutterThread） | 修624 freezeChop 已加，判据靠「mods 来源/第三方包名帧」 |
| R9 | 探针读数自相矛盾会误导定因（O2 就是） | 未解 |
| R10 | root 未放行（`--su` → POLICY_BLOCKED）；Shizuku 已安装但当前通道是 ADB，**两者同为 uid=2000**，对读文件/搬二进制零增益 | 实测 |

### 4.2b 10-10 取证新发现（详见 [运行取证/O1_取证报告.md](<运行取证/O1_取证报告.md>)）

| # | 风险 | 证据 / 现状 |
|---|---|---|
| R14 | **修624「冻结即打断」会打断第三方 mod 的初始化线程** | 10-10 02:37:47 打断 `SS-Thread`，证据栈=`SuperSteveMod#lambda$new$0`（mod 构造期）；同一秒日志停止、无 SHUTDOWN/无 crash report ⇒ 那一局"突死"高度可疑由此而来 |
| R15 | **修451 解封风暴**：4 秒内对 ~24 个类逐个 retransform，把客户端压在安全点上 | 02:37:44–47 解封 24 类；02:37:47 修624 报「客户端停摆 10s」——很可能**冻结的因就在我们自己**，却去打断第三方线程 |
| R16 | **加载期停摆误报 + 抢救过重** | 02:36:50：`归因=挂起`+`resume 29 线程`+重启 agent 线程；但转储 0 BLOCKED、mod 侧照常打日志、`hb.txt静默=0s`、心跳只因 `transformer 名册读不到（30/30）` 不涨 beats |
| R17 | **"某第三方 mod 静态初始化被打坏"是系统性形态** | crash-reports：10-04 永爱之刃 `UnsafeUtil.<clinit>` 炸、10-10 SuperSteve 静态容器 null；每次都换一个 mod。活跃开关 `tableSilence=true`／`patcherSilence=true+All=true`／`mixinShape=true` 均在嫌疑名单上 |
| R18 | **心跳"名册读不到"没有原因记录** | 统计只写 `transformer=未定（查30次｜未定30次）`，异常类型/来源全丢 ⇒ 永远只能"不装懂" |

### 4.3 工程面（当下最现实的阻塞）

| # | 风险 | 现状 |
|---|---|---|
| R11 | **源码与环境丢失**：只有 Sep-19 的 `terminalbane_src.zip`(367KB) / `tb_agent_src.zip`(69KB)，比 修625 **落后约 200+ 次改动**；`/root/projects/*`、`gradle-8.7`、`audit_all.sh` 都不在本容器 | 阻塞所有改码 |
| R12 | **容器读不到设备文件**：`/sdcard` 是 DSHA 过滤挂载，`open()` 一律 EACCES；设备 shell 单次输出 ~256KB 且按 UTF-8 解码（二进制必毁） | 二进制只能靠聊天上传 |
| R13 | **重建成本**：本容器 JDK 17 已装、apt 可用、maven 可达、剩 15GB；但离线 gradle 缓存没了，重新编译要联网拉 ForgeGradle/MC 1.20.1 依赖（GB 级） | 可行但要时间 |

---

## 5. 建议的下一步

1. ~~优先钉死 O1~~ **已完成方向性定因** → [运行取证/O1_取证报告.md](<运行取证/O1_取证报告.md>)：心跳停摆=加载期误报；真凶级线索=02:34 SuperSteve 加载崩溃 + 02:37:47「解封风暴＋打断第三方线程」后硬终止。
2. **做单变量实验定罪**（只改 `terminalbane-agent.properties`，一局一键）：① `tableSilence=false` → ② `patcherSilence=false`（含 `patcherSilenceAll`）→ ③ `mixinShape/rebuildSilence/modTickSeal=false`；看 SuperSteve 是否还 ERROR。
3. **再收口 O3**（服务端追踪/分区账本源头），最后才开 v6 的六条新面。
4. **复原代码视图**（不需要构建环境，随时可做）：上传 3 个 jar + 两个源码 zip → 反编译 修625 与 Sep-19 源码差分。**R14/R15/R16 的代码级修法必须先有源码**。
5. 若你还找得到原环境（Termux/proot 的 `/root/projects`）或整包备份，**优先整包上传**——比反编译重建省几个数量级。

> 交付纪律沿用你自己的规矩：干涉必须点名、只建议不自动下刀、新手段进界面、取证带写入者、对账 7 步。
