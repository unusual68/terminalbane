# TerminalBane 新对话交接摘要（截至修603 · 修573~603 待验收）

## 一句话
（修603 · 审查修复）**当前装机＝mod `675bca5bc95ece39efa36f0e23b86121`（修603）＋ agent `55fa7af255f4dcb43095f6982fb2d14c`（修595）**；本车＝①**QoS 二期**（巡检簇总耗时计量＋TOP5 台账＋超阈自动降非核心＝`QoS=降N/回M`；对手侧优先降＝渲染哑火 1s→250ms）②**连击穿透档**（同挥 3 拍/每拍清帧；`…/连J`）③**伤害底牌**（`tb_death_card` 全 bypass：无敌/护甲/抗性；`底牌=击N/倒M`）④**傀儡/宠物轻神躯**（默认关）⑤**受击自动反制**（短窗拆甲＋建议点名）⑥**一键隐忍档**（闸门页按钮；探针 30s→120s/写盘 60s→180s）；5 键（`puppetWard` 关，其余开）；**修603（审查修复）＝借刀面封口（Exterminate/DeathCard/StealthMode/Qos/相机/写档/受击 七处调用者验证）＋Exterminate 框架黑名单＋`bypasses_cooldown`＋相机防伪/传送豁免＋撤单栈式**；45EL（除根与盲区）与 45EK 推演前情——本轮 45CL→45EB 已修：点名范围化（566~568）、fix161 旧账（569）、`allowDowngrade` 真字段（570）、真解禁三件套（571）、装模期收手（572）、同步槽守卫（573）、Boss 条双闸＋渲染链点名（574）、审查全补（575）、对账车规化＋直发包闸（576）、写入者取证（577）、热路径反射清零第一批（578）、对手矩阵表（45DG）、HUD/渲染封堵＋直包闸扩包型（579）、字面量洗白＋进界面（580）、JVMTI 自保＋FFM 独立探针（581）、哨兵矩阵页＋嫌疑板 P1「一键点名」＋内存降载总开关（582）、热路径反射第二批（583）、矩阵维护制度化（45DM）、观测面扩到 8 点（584）、反制链 P3（585）、换类巡检扩面（586）、自证行快照对账（587）、红队推演 P7（45DR）、三件套（588）、收包闸内容级（589）＋v3 清单、跨局对账＋收包二批＋出包对偶（590）、热路径第三批＋闸门页＋scan_ops（591）、FFM 反抗升级（592）、**红队推演 v4（45EB：存档层滚动快照／资源战 QoS／重试-对抗）**。未决：**只待重启验收（二十二车合一＋45EC＋45ED＋45EE＋45EF＋45EG＋45EH＋45EI＋45EJ＋45EL＋45EM＋修603＋修604＋修605＋修606＋修607＋修608＋修609）**；两车办结＝**45EL《除根与盲区》✓（修601）＋ 45EM《资源战与底牌》✓（修602）**；修603＝审查修复（借刀面封口＋冷却标签＋相机防伪）；**修604（插单）＝W9 误伤修复（蛋变剑）**；**修605（插单）＝剑御傀儡轻神躯开启（默认开）**；**修606（插单）＝裁决播报收窄（仅我方剑）**；**修607（车45EQ）＝帧率止血（补课限频＋服务表缓存）**；**修608（车45ER）＝同伴防删＋服务表后台化**；**修609（车45ES）＝傀儡哨兵自动重建**；后续排期＝**红队推演 v6（45EN《数据与扩展面》→ 45EO《事件与引用面》→ 45EP《信任链》；可压两车）**。**记忆已清理 21 条陈旧节点**。配置＝agent 全 true＋`renderChainAudit/renderChainSeal/jvmtiSelfGuard/ffmFormProbe/bootHeal/ffmDowngradeEscalate=true`＋`ffmDowngrade=false`；mod 轻载档＋`allowDowngrade/syncTypeGuard/bossBarGate/writerTrace/clientDirectGate/loadShedEnabled/antiRecur/klassGuard/klassGuardRestore/selfCheckSnap=true`＋`serverPacketGate/crossSession/outboundGate=true / serverPacketGateBlock=false`＋`holderWard/holderWardRead/holderWardNoRemove/holderWardInvuln=true`＋`armorBreak=true`＋`wardSelfCheck/wardDeathGuard/profileSentinel=true`＋`exterminate/cameraGuard/archiveWriterTrace=true`（`cameraGuardRestore=false`）＋`qosAuto/comboPierce/deathCard/hitCounter=true`（`puppetWard=false`）；新键在 K 菜单页3（agent 全键）/页5（mod 全键）可见；新增「矩阵」「嫌疑」「闸门」「神躯」四页；「手段」页加「攻击侧·拆甲」一节；「嫌疑」页加「除根：root」与「撤单」按钮（45EL）；「闸门」页加 QoS 行/开关＋「一键隐忍（10 分钟）」（45EM）。

> 生成于 2026-10-03（修609 后）。**新对话先读这份，再看交接卡顶部「🚩 交接快照（修609）」与「五之一三四」起小节；对手手段/防线明细读 `terminalbane_对手矩阵表.md`（v2.25）、`terminalbane_红队推演_P7.md` 与 `terminalbane_红队推演_v4.md`。**

## 一、当前装机指纹

| 件 | md5 | 说明 |
|---|---|---|
| mod `…/1.20.1-Forge580/mods/terminalbane-1.0.0.jar` | **`a1329dc3d215a591b1273c08503915a4`** | 修609（车45ES·傀儡哨兵重建）＋573~608 全含；agent `7849ba26`（修608） |
| agent `/storage/emulated/0/FCL/terminalbane-agent.jar` | **`55fa7af255f4dcb43095f6982fb2d14c`** | 修595（噪声治理） |
| 回滚 | `tbmod.pre609.jar`＝`6fc35113…`（修608）、`terminalbane-agent.jar.pre608`＝`dfaeca4b…`（修607） | 回滚用 |

## 二、本轮已修（45CL → 45EB）

| 车 | 修 | 一句话 |
|---|---|---|
| 45CY/45CZ | 573/574 | 同步槽守卫 / Boss 条闸＋渲染链点名 |
| 45DB/45DC-DD | 575/576 | 审查全补 / 对账车规＋直发包闸 |
| 45DE/45DF | 577/578 | 写入者取证扩展 / 热路径反射清零（第一批） |
| 45DG | 文档 | 对手矩阵表（现 v2.7） |
| 45DH/45DI | 579/580 | 渲染链封堵＋直包闸扩包型 / 洗白＋进界面＋对账⑥ |
| 45DJ/45DK | 581/582 | JVMTI 自保＋FFM 探针 / 哨兵矩阵＋嫌疑板＋降载开关 |
| 45DL | 583 | 热路径反射第二批（4 类句柄缓存化） |
| 45DM | 制度 | 矩阵维护制度化（对账升 7 步） |
| 45DN | 584 | 观测面扩到 8 点（加入/伤害/命令三链取证） |
| 45DO | 585 | 反制链 P3：AntiRecur＋BootHeal |
| 45DP | 586 | 换类巡检扩面（Minecraft 本体/Boss 血条/GUI 期望 ForgeGui） |
| 45DQ | 587 | 自证行快照对账（P5） |
| 45DR | 推演 | 红队推演 P7（三赛道） |
| 45DS-DU | 588 | 三件套：FFM 降级／JVMTI 自愈升级／服务端收包闸 |
| 45DV | 589 | 收包闸内容级判据＋v3 清单 |
| 45DW | 590 | 跨局对账＋收包闸二批＋出包对偶 |
| 45DX-DZ | 591 | 热路径第三批＋闸门总览页＋AntiRecur 红档＋scan_ops 复扫器 |
| 45EA | 592 | FFM 反抗升级（回改⇒整类封印＋重试计数） |
| **45EB** | 推演 | 红队推演 v4（存档层滚动快照／资源战 QoS／重试-对抗；排期 45EC~45EE） |
| **45EC** | 593 | 界面全补：agent long 9＋mod 16 数值键补入口＋两端标签 201 条（用户插单） |
| **45ED** | 594 | 审查修复：CrossSession 多 loader＋hudRescue 去重＋agent 模板补 30 键＋工具修正 |
| **45EE** | 595 | 噪声治理：修460 自证/反射哨兵＋修458 线程守卫＋修367-W33（验收反馈） |
| **45EF** | 596 | 界面布局逻辑：旧代号横幅（5 页）＋全守页 ◆ 分组＋嫌疑页行序＋自查工具 44 页覆盖 |
| **45EG** | 补丁 | 目标 jar：全知之刃·God 可杀化（isInvulnerableTo→false＋自我登记→自我摘除） |
| **45EH** | 598 | 持剑神躯：读取层锚定＋移除层闸＋硬免疫（照「全知之刃」ProtectList；新页「神躯」） |
| **45EI** | 599 | 攻击端拆甲：拆甲窗口（读取层）＋两段式＋穿透走到底；`拆甲=开N/读M` |
| **45EJ** | 600 | 防御端：护体自证/阶梯自愈＋神躯免死反制（死界/重生链）＋存档层档案哨兵 |
| **45EK** | 推演 | 红队推演 v5（除根编排／未守卫面／QoS 二期；排期 45EL~45EN） |
| **45EL** | 601 | 除根编排（一键 7 链/撤单）＋复活源自动点名＋相机守卫＋存档层写入者取证 |
| **45EM** | 602 | QoS 二期＋连击穿透＋伤害底牌＋傀儡轻神躯＋受击反制＋一键隐忍 |
| **修603** | 603 | 审查修复：借刀面封口（调用者验证×7）＋框架黑名单＋bypasses_cooldown＋相机防伪＋撤单栈式 |
| **修604** | 604 | 插单：「蛋变剑」修复（W9 自家命名空间豁免＋刷怪蛋结构排除） |
| **修605** | 605 | 插单：剑御傀儡轻神躯开启（HolderWard 覆盖 SwordWarden＋puppetWard 默认开） |
| **修606** | 606 | 插单：裁决播报收窄（KillFeed 只认主手我方真剑） |
| **修607** | 607 | 车45EQ 帧率止血：agent 补课限频＋ServiceLedger 缓存/预算 |
| **修608** | 608 | 车45ER 同伴防删：傀儡全理由不可移除＋服务表后台化 |
| **修609** | 609 | 车45ES 傀儡哨兵：登记→失联→自动重建（WardenKeeper） |

## 三、构建 / 对账 / 扫描命令
- mod：`cd /root/projects/terminalbane && /root/gradle-8.7/bin/gradle build --offline`
- agent：`cd /root/projects/tb_agent && bash build.sh`（三证 0 + javap 120/0；产物 `build/jar/terminalbane-agent.jar`）
- **每车收尾对账（7 步）**：`bash /root/audit_all.sh` ⇒ `/storage/emulated/0/FCL/terminalbane-audit-report.txt`（⑦=矩阵维护检查）
- 单独复扫：`bash /root/audit_ldc.sh`｜`python3 /root/scan_ldc.py <解包目录>`｜`python3 /root/scan_ops.py`（容器操作复扫）

## 四、★重启验收（二十车合一一局看）
1. **573**：无 `ClassCastException: Float cannot be cast to Integer` @ `Entity.m_20146_`、无每 tick `Ticking entity`；自证行 `同步槽=写N/拒M/修K`。
2. **574/576**：血条不再重加；自证行 `血条闸=拒N/清M/重K/直拦L`；成绩单 `renderChain=`。
3. **575**：四键改后不回落；新 mixin 进 `[APPLIED]` 自检；tick 线程不再全量抓栈。
4. **577/578**：写入者台账＋`取证=…`；对局无回归（反射清单基线 324/46）。
5. **579**：`[车45DH渲染链封堵]`/`·补课`；`[车45DH 直包闸]`＋自证 `直包闸=数据N/装备M`。
6. **580**：对账⑥ `mod=0 / agent=7 类（日志文案）`；K 菜单页3/页5 可见新键。
7. **581**：`[车45DJ JVMTI自保]`（异常时）+ 自证 `JVMTI=…/保N`；成绩单 `ffmForm=`。
8. **582**：嫌疑板 `FCL/terminalbane-suspects.txt` 有行＋`suspects=嫌疑板=N`；「加入点名」⇒ 聊天回显＋`drillTargets` 10 秒内热重载；哨兵矩阵页一屏 25 行。
9. **583 ＋ 45DM**：输入画面/特效无回归；对账（7 步）差异 0、**⑦ PASS**（锚点=`87863115`/`eb5d5a57`；状态基线 ✅39/🟡23/🔴3）。
10. **584**：`[车45DE 写入者取证] 加入/伤害/改血/命令：…` 台账；自证行含 `加N/伤N/令N`。
11. **585**：`[车45DO AntiRecur] 复发：…`＋「建议点名」＋`反制链=复发N/建议M/红K`；重启场景 `[车45DO BootHeal]`＋`terminalbane-bootheal.log`。
12. **586**：`换类巡检=扫N/换M`（M=0 常态）；异常时 `类指针守护：Minecraft本体/Boss血条…`＋还原台账。
13. **587**：约 10 分钟后 `快照=采N/差M`；`terminalbane-selfcheck-snapshot.txt` 有 `[MOD]`/`[AGENT]` 段。
14. **45DR（推演车）**：`terminalbane_红队推演_P7.md` 双端镜像一致。
15. **45DS-DU（修588）**：`收包闸=审N/拒M/内K`；进程内伪造包 `[车45DU 收包闸]`；FFM 场景 `[车45DS FFM降级]`；JVMTI 场景 `[车45DT JVMTI自保·通道]`。
16. **45DV（修589）**：内容命中 `[车45DV 收包闸·内容]`＋`内K`。
17. **45DW（修590）**：`跨局档=存N/对M`＋第二局起 `[车45DW 跨局档]`；`出包闸=审N`（`[车45DW 出包闸]`）。
18. **45DX-DZ（修591）**：K 菜单「闸门」页可见；`反制链=…/红K`；「一键采纳全部建议」按钮；`scan_ops` 报告（95 条）在盘。
19. **45EA（修592）**：成绩单 `ffmDowngrade=类N/点M/重试K/升J`；场景（开 `ffmDowngrade`＋在案类被回改）⇒ `[车45EA FFM反抗升级]` 台账。
20. **45EB（推演车）**：`terminalbane_红队推演_v4.md` 双端镜像一致；底线：装模不崩、进世界正常。
21. **45EC（修593）**：K「全守」页长整型滑块（9）；K「全开」页「数值参数·补入口」（16）；新键中文标签（抽 4 条不再拆词）。
22. **45ED（修594）**：台账 `仍加载 X/Y`；自证行 `跨局档=存N/对M/载K`；`hudRescue` 富说明；两审查工具复跑 0 误报。
23. **45EE（修595）**：`mixin=0/45(最好0｜自证N)` 且刷屏降为一次性提示；`反射哨兵=失 0/0/0`；线程守卫含 `/终` 且无「60000ms」刷屏；无 `[修367-W33] watchdog=false`。
24. **45EF（修596）**：对抗五页横幅=循环/容器/IO面/存档/侦察（无「攻防I~V」）；「全守」页 ◆ 分组标题；「嫌疑」页按钮=刷新说明→采纳全部；`gui_layout_check`=「共 44 页 / 7 大类」全 OK。
25. **45EG（目标 jar）**：God 可杀化——重启后放 `god_spawn_egg`，剑砍应能杀死（HP10）；日志不再有长时间「已按掉客户端幽灵」拉锯。
26. **45EH（修598）**：带剑时 `/kill`／虚空／结构清场都杀不死你；K「防御」页第 5 页「神躯」4 开关默认开；格挡／碰剑者死仍工作。
27. **45EI（修599）**：对“打不动／假死免疫”类目标，剑能真正落伤并走完击杀链；自证行出现 `拆甲=开N/读M`；关闭「手段」页「拆甲窗口」→ 行为回旧样（对照）。
28. **45EJ（修600）**：自证行 `护体自证=采N/冻M/挂K`、`死界反制=拦N/复M`、`档案哨兵=查N/警M`；被秒/被打死时出现 `【神躯·死界反制】` 并原地复活；死亡界面被吞可被强关；档案基线文件生成、异常有台账。
29. **45EK（推演车）**：`terminalbane_红队推演_v5.md` 双端镜像一致；两车排期：45EL《除根与盲区》→ 45EM《资源战与底牌》。
30. **45EL（修601）**：自证行 `除根=执N/撤M/复活源S`、`相机=采N/警M/回K`、`存档写=采N/警M`；嫌疑页「除根：root」一键 7 链＋「撤单」可用；复活源被拦出现「建议点名·复活源」；台账 `FCL/terminalbane-exterminate.log`。
31. **45EM（修602）**：自证行 `QoS=降N/回M/跳K(常)顶Xms`、`底牌=击N/倒M`、`隐忍=关`；`强制伤=…/连J`；受击反制台账；闸门页「一键隐忍」；60s `[车45EM QoS]耗时TOP5`。
32. **修603（审查修复）**：自证行 `相机=…/拒0`（拒恒 0）；对抗验证：第三方调用新 API ⇒ `[修343-W12 借刀拦截]` 台账；死亡信息/底牌照常；传送/切维度无相机误报。
33. **红队推演 v6（推演车）**：`terminalbane_红队推演_v6.md` 双端镜像一致；三赛道：数据与扩展面／事件与引用面尾款／信任链；排期 45EN~45EP（可压两车）。
34. **修604（插单 · 蛋变剑修复）**：`SwordIdentity` 自家命名空间豁免＋`*_spawn_egg` 结构排除；验收：持自家刷怪蛋不被换剑、第三方冒牌剑仍换回。
35. **修605（插单 · 剑御傀儡轻神躯）**：`HolderWard` 覆盖 `SwordWarden`＋`puppetWard` 默认开（含宠物）；神躯页新增开关；验收：傀儡三层防御叠加、宠物同享。
36. **修606（插单 · 裁决播报收窄）**：`KillFeed` 只认「主手我方真剑」（不再「带剑(含背包)」口径）；验收：其他武器杀怪不再弹裁决词、本剑照旧。
37. **修607（车45EQ · 帧率止血）**：agent 补课限频（≤16/≥8s/批间 200ms）＋ `ServiceLedger` 缓存+150ms 预算；验收：补课分批、`服务表=…/耗Nms` 不再 735ms。
38. **修608（车45ER · 同伴防删＋后台化）**：傀儡全理由不可移除（`同伴闸=拦N`）＋ArmorBreak 开窗调用者验证；ServiceLedger 移出 tick 线程；agent 补课单次 8/间隔 6s；验收：神剑打不掉傀儡、服务表 QoS 恒 0ms。
39. **修609（车45ES · 傀儡哨兵重建）**：WardenKeeper 登记→失联→按原坐标自动重建（`傀儡哨兵=记N/失M/重K`）；验收：右键神剑清场后傀儡 1s 级重建。

## 五、日志/取证套路
- 日志：`/storage/emulated/0/FCL/log/latest_game.log`、`…/1.20.1-Forge580/logs/latest.log`、`/storage/emulated/0/FCL/terminalbane-agent.log`、成绩单（含 `ffmDowngrade=`）、对账报告、嫌疑板、写入者取证台账（8 点）、`FCL/terminalbane-bootheal.log`、`FCL/terminalbane-selfcheck-snapshot.txt`／`…-diff.txt`、`FCL/terminalbane-store-last.txt`、`FCL/terminalbane-scan-ops-report.txt`
- 线程转储：`/storage/emulated/0/FCL/tb-stall-threads.txt`（**累积**：只读**最后**一个快照）
- 「卡住」先找 `Ticking entity` 的 RepeatedException；停摆告警：`grep -E '修334-W2|修339-W7' latest.log`

## 六、纪律（累计要点）
干涉必须点名；热路径要轻；读转储认最后快照；装模期挂就绪门；同步数据按槽位声明类型写；干涉面按 API 收口；取证带「写入者类#方法:行」；加键三处齐＋`audit_all.sh`（7 步）；新 mixin 进 SelfCheck；**新手段必须进界面或配置**；对手新手段先入矩阵表；字面量杀线用对账⑥复扫；嫌疑板只记账不自动下刀（点名由人按）；**反制链只建议不自动下刀**；**矩阵维护制度见矩阵表「四」（对账⑦自动核对）**；快照对账「只提示不断言」；**红队推演先推演后开**。工具坑：terminal 多行命令只跑首行（一律单行分号串联）；拼接类文件小改用脚本整行重写；`ParseResults#getContext()` 返回 CommandContextBuilder（无 getInput）⇒ 命令文本取 performCommand 第二参数（兜底 getReader().getString()）；方法段统计头判定要「2 空格+字母」且 `{};` 初始化块须作独立段边界。