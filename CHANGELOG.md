# Changelog

## CR85b — 2026-10-22（剑外观 / 砧板右键）

- **星尘皮肤接进真实模型**：`starSwordSkin` 以前只影响未使用的 3D OBJ（`BaneBladeRender`），而实际物品走 `terminalbane:bane_cosmic`；现在 `BaneCosmicLoader` 新增 `star` 层，开时**替代**紫色 base，直接显示绿黑星尘。
- 新增 `bane_sword_star.png`（128×1024 / 8 帧动画，和原版剑同轮廓），配套 `.mcmeta`。
- **砧板之剑右键复刻**（反编译 `EndlessChaos.ManaitaSwordGod#m_7203_`）：右键清掉整个维度的非玩家实体 + 80 道视觉闪电 + 150 格吸物品；新增 `SwordPurge`，带 50ms 时间预算，跳过玩家/自家实体/掉落物/经验球。
- 新增 `swordManaitaRightClick` / `swordManaitaBolts` / `swordManaitaBudgetMs` / `swordManaitaAttractRange`，研究档自动关。
- **结论**：`bladeObjModel` 在当前模型下是死开关（TEISR 从未被调用）；3D OBJ 路径保留但不再是主渲染。

## CR85 — 2026-10-22（取长补短：HMB 四点）

- **剑契·本局绑定**（`swordPactSticky`）：拿过一次剑 ⇒ 本局一直算“自己人”，剑被清后仍保护并自动补剑（HMB `FunnyP` 的等价物；默认开，研究档自动关）。
- **右键实体入口**（`swordInteractKill`）：`interactLivingEntity` 也走处决链；新增 `SwordEntry` 同 tick 去重（左键/hurtEnemy/右键实体只打一条链）。顺手修 `hurtEnemy` 不读 `leftClickKill` 的旧 bug。
- **收尾硬移除**（`killFinishHard`）：补移除包 + `EntityLeaveLevelEvent` + 假玩家血量/经验包；可选 `killFinishEcho` 伪造 `LivingDeathEvent`（默认关，ECHO 闸防递归）。
- **防御事件先手**：`BaneGuard` 的 `onAttack/onHurt/onLivingDamage/onDeath` 提到 `EventPriority.HIGHEST`，先于普通订阅者判定。
- **GameTest 夹具修复**：`UnkillableZombie` 移出 `com.terminalbane` 包（否则被 `ClassOrigin.isSelfClass` 判成自家实体，`unkillableFixtureIsSuppressed` 永远红）；新增右键实体、粘性剑契两条用例。

## CR84 — 2026-10-21（挖掘 / 虚空 / 剑皮肤 / HMB）

- 挖掘诊断只跑生存模式，创造瞬破不再刷假日志；节流 5s。
- 虚空平台不再在平台上方玩家脚下每 20 tick 垫石板；只修已跌到平台面或以下的玩家。
- 设备配置 `bladeObjModel=true` / `fancySword=true`，3D 剑真正挂载并显示星空贴图。
- 新增 `hmbAttackCompat`：只放行 `com.hnhn.hmb.*` 写玩家血量，HMB 攻击不再被数据写守卫全拦。

## CR82 — 2026-10-21（硬预算 / 静默失败面板）

- `LoadShed.noteTickLag`：tick >1s 进 15s 降载，暂停高开销巡检；`SealGate` 既有重封节流保留。
- 防线体检页显示 `SilentWatch.summary()` 与最忙点位，吞异常不再只进日志。

## CR81 — 2026-10-21（配置拉满 / 星空皮肤 / 对手）

- 真机配置改为全防护：`clientHooks/containerSweep/containerStaticScan/dataWriteGuard=true`，`tableSilence=false`、`opponentJarAllReturn=false`（原文件 `.preCR81-config` 备份）。
- 新增 `starSwordSkin`（默认 true）与 `model/stredgeuniverse_star.png`：星空物品的绿黑星尘色板应用到 3D 剑体；视觉页可关。
- `Happy_Moon_Beach` 作为对手装到客户端 `mods/hmb-1.0.0.jar`；探测确认它 dedicated-server 不安全（`HMBItem.<clinit>` 的 `Minecraft` 触发 `RuntimeDistCleaner`），因此不进生产夹具服务端。

## CR80 — 2026-10-21（生产夹具）

- 新增 `integration-server` + `integration-fixture` + `tools/production-fixture.sh`：真 Forge 服务端 + reobf jar，验证 CallerGuard / safeMode / `EntityAddGuardMixin` 四条。
- 生产启动暴露并修复：10 个 client-only mixin 从 common 移到 `client` 段；`InventoryGuardMixin` 改用 `ClientReflect.player()`，不再符号引用 `Minecraft`。
- `docs/52-设计哲学-三层优先级.md` 对齐；agent 默认 `tableSilence=false` / `opponentJarAllReturn=false`。

## CR77 — 2026-10-21（评审修复）

- 客户端存活心跳（`ClientLiveness`）与 `clientHooks` 解耦；`ChainMatrix` 不再把「客户端功能关」误判成「链停摆」，专用服不监控客户端链。
- `ContainerObjectGuard` 基线按 UUID 分桶并在重生/换维度/登出重置；修 36 条/12 分钟的重生误报。
- 35 个行为型 `@Inject` handler 补 `MixinGate.allow` 运行期闸；`MixinGate`/`FreezeDeny` 同权支持 `labMode`；新增 `mixin-gate-audit` 门禁（81/81）。
- `PreSealVerify` 校验全部方法（不再只解析第一个）；新增多方法反例测试。
- `gen-dangerous` 优先读设备实机配置；`docs/20` 如实报告 3 个保护键被关。
- 配置读取改 UTF-8；行内注释从列表值剥离；修 `heldNsExtra` 乱码 token。
- `AgentPerf` 连续 3 次取不到 fps 后停止重试；启动文案不再写死 1008。

## CR76 — 2026-10-21

- 新增 `ClientReflect` 反射桥；`TypePurge` / `WardenKeeper` / `CommandUnblock` / `AgentSilenceWatch` /
  `LagLedger` 不再符号引用 client 类；`ChunkIdentityGuard` 客户端半边拆到 `client/ChunkIdentityClient`。
- GameTest 8/8，**全程零 RuntimeDistCleaner**。
- 装机 CR76（mod `bb0810f1…`）。

## CR74 — 2026-10-21

- 新增 `ClientPause`：单机暂停时 `TickSentry` / `ChainMatrix` 不再误报“服务端停摆/客户端链停摆”。
- 实机 threaddump 复核：12:55 告警是暂停误报，不是死锁。
- 装机 CR74（mod `92ac9a29…`）。

## CR73 — 2026-10-21

- 迁移提示进聊天栏（一次性 `consumeMigrationNote()`）。
- `WipeSentinel` 客户端计数改反射 + dist 门控；`BaneBytecodeGuard.quickClientInfo` 拆到 `client/ClientDiag`。
- 实机复核 CR72：`[配置迁移]` 执行、自检 75/75、无崩溃；残留 section 警告/链停摆。
- 装机 CR73（mod `fbb5e3c7…`）。

## CR72 — 2026-10-21

- 配置版本 `configVersion=2` + 旧上帝档自动迁移（护盾/20/16-64-64/护盾 80/档位 1/地板关），写盘留 `.bak`。
- GameTest 6→8：配置迁移、`ChunkLoadFreezeMixin` 声明检查。
- `EntityPurge.tickMoveDiag` 专用服 dist 门控。
- 装机 CR72（mod `a890f9ca…`）。

## CR71 — 2026-10-21

- 默认档收紧：护盾模式、剑伤害 20、范围 16/64/64、护盾 80、档位 1、地板默认关；实战/护盾预设同步。
- `ChunkLoadFreezeMixin` 补进 `terminalbane.mixins.json`（此前静默未挂）。
- `EntityPurge` 客户端半边拆到 `client/EntityPurgeClient`；服务端注册不再加载 client 类。
- `GuardPulse` 专用服不再反射 client 摘要。
- 补 `LICENSE`、`CHANGELOG`、Gradle wrapper；装机 CR71（mod `ea23c58f…`）。

## CR70 — 2026-10-21

- 新增 6 条 Forge GameTest：处决、持剑金身、护盾破盾、清包还原、安全模式、研究档基线。
- 新增 CI 入口：`tools/ci.sh`、`tools/gametest.sh`、`.github/workflows/ci.yml`（self-hosted）。
- 界面：去掉 `底层键①…⑦ / 设置①…⑫` 数字页签，新增「高级」8+8 语义页。
- 默认档收紧：护盾模式、剑伤害 20、范围 16/64/64、护盾 80、档位 1、地板默认关。
- 修复专用服 client 类加载：`BaneCore`（LocalPlayer 反射）、`KlassGuard`（拆出 client 半边）、
  `InventoryGuard`（Minecraft 反射）、`EntityPurge` 幽灵渲染改为客户端手写注册。
- 修复 `ChunkLoadFreezeMixin` 未注册（已加入 mixins.json）。
- 文档：`docs/40`、`docs/20`、`docs/48` 第 9 节。

## CR69 — 2026-10-20

- 统一 ModeGate；安全/研究档全链路让路；安全/研究档不再注册 tick 监听。
- 配置原子落盘 + 可复现 jar；handler-gate 审计。

## CR66 — 2026-10-20

- 独立评审与第一批修复（见 `docs/48-剑-独立评审-CR66-20261020.md`）。
