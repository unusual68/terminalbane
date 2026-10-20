# TerminalBane 红队推演 v6（修603 后）—— 数据面与扩展面／事件与引用面尾款／信任链

> 口径：**先推演后开**；只列「攻击侧手法框架＋挂接 API」，不给攻击侧成品代码；每条 = 「攻击侧（推演）→ 我方现状 → 缺口 → 补法（结构性判据/挂接点）→ 三问（默认安全？有台账？有逃生闸？）」。
> 承接与去重：只挖**未覆盖**的面；v2 旧面的**尾款**单独标注；已封死的（存档读写侧/相机/除根编织/QoS/FFM/JVMTI/借刀面=修603/ThreadLocal=修218）**不重复挖**。
> 镜像：`/root/projects/terminalbane/REDTEAM_V6.md`。

---

## 〇、现状快照（v6 基线）
- mod `675bca5b`（修603 · 借刀面封口）；agent `55fa7af2`（修595）。v5 两车（45EL/45EM）＋修603 已装机、待重启验收。
- 本轮新挖的**实证**（grep 全树）：①`TagKey/TagsUpdatedEvent/AddReloadListener/ReloadListener` 引用 = **0**；②`AttachCapabilities/Capability/getCapability` 引用 = **0**；③引用面只有 `ReferenceSweeper`（ThreadLocal 两字段+限频），全文无 `ForkJoinPool` 队列扫描 / `Cleaner` 清理；④生存事件监听多为默认优先级，**无事件计数镜像**；⑤`SaveProbe` 只测 `level.dat` 高频写，**无保存成功/退出对账**；⑥`GuardEvents` = 事件环+日志双写、**无签名**（聊天文案散点直发）。

---

## 一、赛道A：数据与扩展面（建议车 45EN）——「它改我们看不见的数据」

### A1 标签/数据面哨兵（新面）
- **攻击侧（推演）**：①自带 datapack 以 `replace:true` 重贴 `minecraft:bypasses_armor / bypasses_invulnerability / bypasses_resistance / bypasses_cooldown`（或同名 tag），把 `terminalbane:tb_death_card` 清出去 ⇒ 底牌降级、冷却失效；②`/reload` 或注册自定义 `PackResources` 在运行期改标签；③同理可借 loot/recipe/advancement 等数据面当载体。
- **我方现状**：数据面**零守卫**（TagKey/ReloadListener 引用=0）；底牌的全 bypass 正依赖这四张 tag。
- **缺口**：无「标签完整性」校验；无 reload 事件挂钩；缺失时无台账（静默降级）。
- **补法**：①新 `DataSentinel`：启动 + `TagsUpdatedEvent`（Forge）+ 每 5min，校验四张 tag 是否含 `terminalbane:tb_death_card`（`registry.getTag(...)` 直读）；缺失 ⇒ 台账 + 嫌疑板「数据面·标签」+ 聊天告警；②`DeathCard` 降级路径显式化（缺失时跳过 tag 依赖、走手动清帧＋写血兜底，现已天然具备）；③可选：对 `bypasses_armor` 条目数做基线（突降 ⇒ 告警）。
- **三问**：默认安全＝只审计；台账＝`[车45EN 数据面]` 一行；逃生闸＝`dataSentinel`（默认 true，可关）。

### A2 Capability/扩展面审计（新面）
- **攻击侧（推演）**：对手用 Forge `AttachCapabilitiesEvent<Entity / ItemStack / BlockEntity>` 给**我玩家/我剑/关键对象**附加 provider——读/写/tick 全走它的代码（等价“保活源”走 Forge 通道，绕开我们「实体容器/静态表/ThreadLocal」三面清扫）。
- **我方现状**：**零审计**（相关引用=0）。
- **缺口**：无来源审计、无名单、无台账。
- **补法**：新监听 `AttachCapabilitiesEvent`（Entity/ItemStack 两级，LOWEST）→ 目标属于「我玩家/剑/在案对象」且 provider 来源非原版/非我方 ⇒ 台账 + 嫌疑板「扩展面·capability」（**默认只建议不拒**——拒 attach 易误伤内容 mod）。
- **三问**：默认安全＝只审计/只建议；台账＝`[车45EN 扩展面]`；逃生闸＝`capAudit`（默认 true）。

---

## 二、赛道B：事件与引用面尾款（建议车 45EO）

### B1 事件竞位/取消劫持（新面）
- **攻击侧（推演）**：监听竞位——对手在 `HIGHEST` 优先 cancel `LivingAttackEvent/HurtEvent/DeathEvent/EntityJoinLevelEvent`，使我方**事件层直接响应**（碰剑者死/反杀/免死链）never fire（默认优先级收不到被取消事件）；或 register/unregister 抖动（去注册已由 BusGuard 盯）。
- **我方现状**：生存事件监听多数默认优先级（EventPriority 全表仅 6 处：EntityPurge=HIGHEST、CommandUnblock=LOWEST+receiveCanceled、HudRescue=LOWEST、PlayerRendererRestore=HIGHEST/LOWEST）；**无事件计数镜像**。
- **缺口**：事件层被竞位后静默（tick 兜底仍在，但直接响应类特性哑火无告警）。
- **补法**：关键生存事件加**镜像监听**（仅计数不动作；LOWEST+receiveCanceled=true）+ 与「敌人在场/伤害发生」tick 心跳对账：连续 N 分钟「有敌无事件」⇒ 告警（只提示）。
- **三问**：默认安全＝镜像只计数；台账＝`[车45EO 事件面]`；逃生闸＝`eventMirror`。

### B2 引用面清尾（v2 第④条尾款，部分旧面）
- **攻击侧（推演）**：把目标引用藏进 `ForkJoinPool.commonPool()` 待执行任务 / `Cleaner`（PhantomReference）注册表 / `CompletableFuture.supplyAsync` 链（不走 Executors 构造与既有提交调用点形态）。
- **我方现状**：ThreadLocal/集合包装＝已做（`ReferenceSweeper` 修218）；`Executors.new*/ForkJoinPool 提交` 调用点哑火＝已做（池守）；**commonPool 队列扫描＝未做；Cleaner 注册表清尾＝未做；`supplyAsync` 调用点覆盖＝未核实**（全文无引用）。
- **补法**：①清场链（DeepCleanup）追加「commonPool 任务扫尾」：反射遍历 commonPool 工作队列，按“任务类引用目标”过滤（限频/预算同 ReferenceSweeper）；②`Cleaner` 注册表指向目标的节点清理（能拆则拆、不能则记账）；③核实 `supplyAsync` 等调用点是否在哑火名单，缺则补调用点规则。
- **诚实边界**：队列竞态可能漏；仅“清尾”不保证实时。
- **三问**：默认安全＝限频预算内；台账＝`[车45EO 引用尾款]`；逃生闸＝`refSweep` 总开关（沿用）。

---

## 三、赛道C：信任链加固（建议车 45EP）

### C1 保存/退出完整性哨兵（新面）
- **攻击侧（推演）**：让存档**静默坏掉/丢进度**——拦保存、写假成功、动 region/`playerdata`（绕开我们运行期一切校验，下一局“从存档开始”打击）。
- **我方现状**：`SaveProbe`＝只测 `level.dat` 1 秒内高频写；文件护卫＝按路径拦部分删改；**无「保存成功核验」与退出对账**。
- **补法**：①`SaveSentinel`：世界目录**少量基线**（region 文件数+总字节+最新 mtime），每次 autosave 后与退出时对账（突变/停滞 ⇒ 告警）；②`playerdata` mtime 核验（正常随局内保存更新）；③只提示不自动回滚（同修214纪律）。
- **三问**：默认安全＝只测只告警；台账＝`[车45EP 存档完整性]`；逃生闸＝`saveSentinel`。

### C2 文案/日志防伪（新面）
- **攻击侧（推演）**：向聊天/日志**伪造我方口吻**（假“【终端断罪】已拦截”诱导关工具；反向假“防线失效”制造恐慌）。同 JVM 对手可读我们的数据，本项只抬成本。
- **我方现状**：`GuardEvents`＝事件环+日志双写（**无签名**）；聊天文案散点直发；日志前缀 `[TerminalBane]` 可被任意 mod 复刻。
- **补法**：①**会话短码**：启动生成 4 位 `sessionCode`（内存），关键告警统一缀 `[TB·xxxx]`（环/日志/聊天同码）；K 菜单显示当前码；②「文案对照页」：最近告警环与聊天/日志并列展示，异常人工可辨。
- **诚实边界**：对同 JVM 内部对手＝提高成本（码可被读取后再伪造）；对外部伪造/事后取证＝有效。
- **三问**：默认安全＝纯展示层、零行为变化；台账＝照旧；逃生闸＝无（展示项）。

---

## 四、排期（按此开）
- **45EN《数据与扩展面》**：A1+A2（修610；修604~609＝插单已占用）。
- **45EO《事件与引用面》**：B1+B2（修611）。
- **45EP《信任链》**：C1+C2（修612）。
- 可压两车方案（如需）：45EN＝A+B / 45EP＝C。
- 施工沿用四步车规；三问逐条已在文中给出。

> 归档：本推演 = 后续车（45EN~45EP）的定向依据；证伪/证实的实证已标（grep 全树）。
