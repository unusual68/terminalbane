# Changelog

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
