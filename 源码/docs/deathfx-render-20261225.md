# 改血死亡动画 · 纯渲染/仅客户端路径（task-3，20261225）

## 1. 目标与设计

用户要求：**让剑的改血、改渲染相关调用在“纯渲染”路径也能打出死亡动画**（约 1 秒闪红 + 倒地）。
旧实现只有一条链：服务端改血进入死亡态 → `DeathFxQueue` / `terminalbane:hp(deathFx=true)` → 客户端 **tick** 消费 → 按 entityId 找实体 → 写 `hurtTime/deathTime`，且每 tick 推进。
一旦出现以下情况动画就没了：客户端实体不再 tick、服务端很快发移除包、目标只有客户端渲染副本/在渲染阶段才出现、hp 包被拦/独立服客户端没收到。

现在改为 **UUID 名单 + 真实时间 + 渲染帧驱动**，tick 仅作兼容与兜底：

| 层 | 类/入口 | 作用 |
|---|---|---|
| 名单 | `client/ClientDeathFx` | `Map<UUID, Fx>`（`entityId` 作 `BY_ID` 快速索引）；`Fx` 记录开始时间(`System.nanoTime`)、来源（serverDeathState/swordClient/packet，多来源合并）、是否已播、原 deathTime/hurtTime/hurtDuration、弱引用。窗口 1000ms 推进到 20 + 200ms 保持 = 1200ms（24 tick），重复触发幂等，不重置开始时间。 |
| 渲染帧推进 | `ClientEvents.onRenderTick(START)` → `ClientDeathFx.frameTick()` | 在 `GameRenderer.render` / 关卡渲染**之前**按真实时间推进名单内全部目标；不依赖实体 tick。第三方纯渲染回调读取同一客户端实体对象字段时也能看到动画。 |
| 渲染事件 | `RenderLivingEvent.Pre`（ClientInit 手写 `MinecraftForge.EVENT_BUS.addListener(LOWEST, receiveCanceled=true)` → `ClientDeathRender`） | 任何 `LivingEntityRenderer`（含 `FakeHolderFallbackRender` 兜底自绘/自定义 Living 渲染器）在 setupRotations/overlay 读取前强制写字段，并计 `RENDER_HITS`。 |
| 分发器前 | `mixin/HiddenVisualGuardMixin`（已有类，未新增 mixin） | `EntityRenderDispatcher.render` HEAD 调 `ClientDeathFx.applyPreRender`：覆盖不经过 RenderLivingEvent 的自定义 `EntityRenderer`；动画窗口内豁免该 mixin 的“幽灵/已摘除/服务端无此实体”隐藏门。 |
| tick 兼容 | `ClientEvents.onClientTick(END)` → `ClientDeathFx.tick` | 消费队列、逐 tick 写字段、过期清理/恢复（旧路径兼容）。 |
| 登记（服务端） | `HealthOnlyAttack.changeHealth` deathState=true | 保留 `DeathFxQueue.enqueue(hl, "serverDeathState")` 与 `HealthHintNet.send(..., lockedHint, deathState)`；新增 `DeathFxClientBridge.begin(hl, "serverDeathState")`（内置服同 JVM 立即登记，不等 tick；专用服桥 no-op）。 |
| 登记（联机包） | `HealthHintPacket.handle` deathFx=true | `DeathFxQueue.enqueueRaw(id, uuid, "packet")` + `DeathFxClientBridge.beginRaw(id, uuid, "packet")` 立即登记。 |
| 登记（剑客户端） | `BaneSwordItem.beginClientDeathFx`（`onLeftClickEntity`/`hurtEnemy` 的 isClientSide 早退分支） | 改血模式 + 攻击总闸/左键处决开 + 非对照/观测/安全/研究 + 目标 LivingEntity/非自己/非我方/非真玩家/距离 ≤64 格 ⇒ `DeathFxClientBridge.begin(target, "swordClient")`，不等服务端包。服务端权威/血量/移除链一概不碰。 |
| 反射桥 | `core/DeathFxClientBridge` | 只引用 core 类；`FMLEnvironment.dist != CLIENT` 直接 return，不加载 client 类、不抛 ClassNotFound；`Method` 句柄缓存。 |

### 字段驱动（`ClientDeathFx.applyTo`）

- `deathTime = max(deathTime, 1 + elapsedMs/50)`，封顶 20（约 950ms 到 20；到 20 后保持到 1200ms）。
- `hurtDuration = 10`；前 500ms `hurtTime = max(hurtTime, 10 - elapsedMs/50)`（≥1，形成红闪）；≥500ms 清 0。
- 渲染读取时机（已对照 1.20.1 映射 jar 字节码）：`RenderLivingEvent.Pre` 在 `LivingEntityRenderer.render` 开头发出；`setupRotations` 读 `deathTime>0` 算 90° 倒地；`getOverlayCoords` 读 `hurtTime>0 || deathTime>0` 触发红 overlay。因此 Pre/帧起点写字段一定赶在读取之前。
- 过期：到 1200ms 出名单。若实体已 removed 或 `isDeadOrDying()`（真死）⇒ 保留倒地姿态交给原版移除/幽灵清理；若仍活着（误伤/纯视觉）⇒ 恢复原 `deathTime` 并清 `hurtTime`，避免永久躺地。
- 查找实体：`mc.level.getEntity(id)`（UUID 复核）→ 弱引用快路径（未 removed）→ 按 UUID 扫 `mc.level.entitiesForRendering()` → 弱引用兜底（已 removed 的纯渲染残留也能继续写字段）。登记弱引用只接受客户端侧实体（内置服服务端实体不会当客户端实体用）。

## 2. 渲染门兼容（只让位约 1.2 秒）

动画窗口（`ClientDeathFx.isActive(entity)`，按真实时间判定，过期立即 false）内：

- `EntityPurgeClient.ghostHidden` 返回 false ⇒ `HiddenVisualGuardMixin` / `ClientPickGuard` 不因幽灵/类型/状态隐藏；
- `EntityPurgeClient.onGhostRenderHide` 跳过幽灵/类型隐藏取消（**ModRenderFilter 模组生物屏蔽与 RenderHazard 卡死保护仍优先**）；
- `purgeClientGhosts` / `purgeBannedTypes` / `purgeImmortalCopies` 暂不摘该目标；窗口后下一轮照常清除；
- `ClientVisibilityGuard.forceVisible`（shouldRender=false 兜底）不因 removed/幽灵/类型压制/最近清除/疑似不持剑而拒绝（仍要求视锥、64 格、非我方、非玩家）；
- `HiddenVisualGuardMixin`（EntityRenderDispatcher.render）对窗口内目标直接放行并先写字段。

未改动：`HealthHints` 血量镜像、`HealthBarOverlay.usable` 的幽灵/最近清除过滤、`Suppressor` 幽灵名单、`KillQuarantine`、`HealthOnlyAttack` 死亡态、移除/清理链，因此不会造成“血条回满”或误摘真实玩家。

## 3. 纯渲染覆盖范围与诚实边界

覆盖：
1. 目标仍在客户端实体表，但实体 tick 被冻结/不推进 deathTime、或服务端很快发移除包：渲染帧/渲染事件仍按真实时间强制字段。
2. 目标已 `removed`/不在 `getEntity(id)` 表，但同一客户端实体对象仍被第三方渲染器、`RenderLevelStageEvent` 自绘、我方 `FakeHolderFallbackRender` 等通过 `LivingEntityRenderer` / `EntityRenderDispatcher` 绘制（事件/分发器前驱动）。
3. 第三方纯渲染回调直接读取**同一个客户端实体对象**的 `hurtTime/deathTime` 自绘：每渲染帧 `frameTick` 通过弱引用/查找持续写字段。
4. hp 包未到/被拦截/独立服延迟：剑客户端分支/内置服反射桥已先登记 UUID。
5. 服务端死亡态全入口（leftClick/hurtEnemy/partEntity/sweep/execute 都走 `HealthOnlyAttack.changeHealth` → deathState）与联机包路径。

盖不到（已知边界）：
- 对手在渲染回调里**完全自建且不持有客户端实体**的假模型（不在实体系统、不经过我们的渲染事件/分发器、不读实体字段）——没有可写对象，也无法调用它的渲染方法。
- `hideModMobRender`（模组生物渲染屏蔽，用户显式要求不画）与 `RenderHazard` 取消优先于死亡动画。
- 目标 `isInvisible()`（隐身）时 `isBodyVisible` 仍按原版逻辑不画主体；本次未强制隐身解除。
- 客户端 3 个渲染驱动（帧起点/事件/分发器前）都依赖渲染线程仍在跑；整进程卡死时无法绘制任何东西。

## 4. 验证点（下一局/联机）

预期行为：
- 左键改血命中后约 1 秒内目标闪红 + 向前倒地；1200ms 后由原版移除/幽灵清理摘掉；若目标实际没死，1.2s 后会恢复站立（不永久躺地）。
- 目标被服务端很快移除/客户端 tick 停摆时，只要渲染器还在画它，仍应看到倒地（而不是瞬间消失或原地站着）。
- 关闭/目标离开渲染后名单自动过期，不残留。

自证与日志（GuardPulse 经反射接入 `ClientDeathFx.line()`，缓存 1 秒，无热路径日志）：
- 首次渲染帧命中按 UUID 节流一条：
  `[改血·纯渲染死亡动画] 目标=…｜来源=swordClient+serverDeathState｜实体存在=是/否｜驱动=渲染帧/RenderLivingEvent｜UUID=…｜deathTime=..｜hurtTime=..｜纯渲染目标=N`
  `实体存在=否` 即纯渲染/残留路径命中（实体不在客户端 byId/渲染枚举，但渲染帧仍用弱引用/渲染事件驱动）。
- GuardPulse 6/6 对象行出现：`死亡动画=启动X/已播Y/幂等Z/帧A/渲染B/纯渲染C/取消D/失联E/恢复F/在动G`。
  - 启动=登记到名单；已播=首帧成功写字段；帧=写字段次数（tick+事件）；渲染=RenderLivingEvent 命中；纯渲染=首次渲染帧命中时实体不在实体表；取消=动画目标渲染事件被取消；失联=过期找不到实体；恢复=误伤恢复原状；在动=当前名单。
- 服务端仍应有 `[改血·死亡态] …` 行（死亡态触发未变）。

## 5. 构建注意点

- 未新增 mixin 类（C1/C2 不变）、未新增配置字段（C11 不变）、未新增 `@SubscribeEvent`（监听改在 `ClientInit` 手写 `addListener`）。
- `ClientEvents.java` 插入帧驱动后，已有 `@SubscribeEvent` 行号变化，已按门禁重生成 `mod/docs/event-priority.md`（仅 ClientEvents.onRegisterClientCommands 行号 639→646）。
- 已跑：`check-quotes.py`、`check-consistency.py`（FAIL 0 / WARN 0）；用映射 Forge jar + 旧编译产物做 `javac` 引用/语法自检（改动 12 文件 + ClientEvents，0 error）。**未跑完整 Gradle**（由 Lead 统一构建）。

## 6. 风险/未实机验证

- 纯渲染“完全自建假模型”盖不到（见 §3），需用户实测确认其具体渲染路径。
- 服/客户端时序：内置服反射桥在服务端线程登记（只写并发 map/原子计数）；若客户端刚好切换世界，tick 会清名单，最多丢一次动画。
- 动画窗口内暂时放行幽灵/类型隐藏/清理，若窗口内用户又点其它操作，最多 1.2s 内目标仍显示/仍可选中；窗口后恢复。
- 实体 `isDeadOrDying()` 被第三方覆写恒真时，过期后会保留倒地字段而不恢复（按真死处理）。
- 未在真机跑整局；建议下一局保留日志中 `[改血·纯渲染死亡动画]` 与 GuardPulse 的 `死亡动画=` 行做验收。
