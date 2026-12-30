# TerminalBane 我方模组源码包（2026-12-07 · v44）

由 AI 在容器内构建并打包；对应 mod `46c6abd4b70c2037b3d240d74f4b5b6b`（见 `产物/指纹.txt`）。

> v44 = 两端一致性（修1114）：新增 `ServerDeathMark` —— 网络来源的 `PlayerCombatKill`（服务端真死）
> 一律放行并打标，假死包仍按护体拒收；`closeDeathScreen`/钉血/吞帧/自动重生四处接入标记，
> 修掉「联机到别人的服时（phase=OFFLINE）真死被当假死、界面被关」。
> v43 = 死亡界面「判据投毒」收尾（修1113）：剩下三条旧判据统一到「护体优先」——
> `ScreenEvent.Opening` 闸、`ClientObjectGuard` 修196/198 不再看「当前手持 + 客户端血」；
> `DeathRescue` 假死时不再替对手发 `PERFORM_RESPAWN`；`PlayerPresenceGuard` 摘除拉回不再被血=0 绕过。
> v42 = 死亡界面真因（修1112）：`closeDeathScreen` 改 `warded \|\| clientAlive`、假死包闸改 `wardedNow`、
> 客户端钉血只对 `REAL_DEAD` 让路、超强制渲染护体时也吞帧。
> v41 = 注入器对账、冻结族单项关闭、收容先停 tick、桥密钥 + 配对码。

## 目录
- `mod_src/com/terminalbane/**`：mod Java 源码（674 个 `.java`；已剔除 `.pre*` 历史备份）。
- `mod_res/`：`META-INF`、`assets`、`data`、`pack.mcmeta`、`terminalbane.mixins.json`（已剔除 `.pre*` 备份）。
- `mod_tex/`：剑/物品纹理（构建时并入 resources）。
- `mod_core/`：辅助类（不参与 mod 构建，含 `README-勿改.md`）。
- `tools/`：源码生成/检查脚本（不参与构建）
  - `gen-mixin-ids.py`：从源码生成 `MixinIds.java`（含 `FreezeDeny#*` 14 项）；`--check` 只比对。
  - `gen-event-priority.py`：导出全部 `@SubscribeEvent` 的优先级表（同事件同优先级标 ⚠）。
- `docs/event-priority.md`：生成好的事件优先级表（91 个监听器，14 组同优先级冲突已标出）。
- `build.gradle` / `settings.gradle` / `gradle.properties` / `gradlew` / `gradle/wrapper`：ForgeGradle 6 构建链。
- `build-mod.sh`：容器里的构建脚本（换目录需改 `ROOT`）。
- `产物/terminalbane-1.0.0.jar`：打包时的已构建 jar（可直接对照/反编译）。
- `README_mod.md`：mod 说明（含历史笔记；最新配置以游戏内 K 界面/docs 为准）。

## 怎么构建（需要 JDK 17 + 联网拉 ForgeGradle/MC 依赖）
```bash
cd terminalbane-mod-src
# 方式 A：用仓库脚本（需改 build-mod.sh 里的 ROOT/SRC 路径）
# 方式 B：手动 staging（等价于 build-mod.sh 的核心步骤）
mkdir -p proj/src/main/java proj/src/main/resources
cp -r mod_src/com proj/src/main/java/com
cp -r mod_res/. proj/src/main/resources/
cp -r mod_tex/. proj/src/main/resources/
cp build.gradle settings.gradle gradle.properties gradlew gradlew.bat proj/
cp -r gradle proj/
cd proj && ./gradlew build --no-daemon --console=plain
# 产物：proj/build/libs/terminalbane-1.0.0.jar
```
- Gradle 也可用本机 `gradle`（8.7 验证过）；首次构建需下载 Forge/MC 依赖（约 GB 级）。
- 构建可复现：同一份源码连续两次构建 md5 一致（jar 条目时间/顺序已固定）。

## 版本
- mod 1.0.0（Minecraft 1.20.1 / Forge 47.x / Java 17）
- 对应 agent：`130c10233ca0737b25943819efe5543d`（agent 源码不在本包）
- 本包构建出的 mod：`46c6abd4b70c2037b3d240d74f4b5b6b`（3,723,917 B）

## 本轮改动（v44 · 修1114）

| 文件 | 改动 |
|---|---|
| `core/ServerDeathMark.java`（新增） | 服务端权威死亡标记：`fromNetwork()` 读栈判包来源（真包必经 `PacketUtils`），`mark/clear/active`，180s 硬上限；计数进自检行 |
| `mixin/ClientDirectGateMixin.java` | 假死包闸：网络来源的 `PlayerCombatKill` **一律放行 + 打标**（真死必须有界面）；非网络来源才按护体拒收；`Respawn` 包清标 |
| `core/PlayerWardPolicy.java` | `closeDeathScreen` 顶部加 `ServerDeathMark.active() ⇒ false`：服务端已判死时任何界面都不关（一处覆盖全部调用点） |
| `client/ClientHealthPin.java` | `realDead = phase==REAL_DEAD \|\| ServerDeathMark.active()`：联机无会话时不再把真死当假死钉血 |
| `client/SuperForceRender.java` | 吞帧条件加 `!ServerDeathMark.active()`：真死帧不吞 |
| `client/DeathRescue.java` | `realDead` 同上接入标记 |
| `client/ClientEvents.java` | 自检行追加 `[修1114 两端一致性] 本机会话相位／死标计数` |

## 上一轮改动（v43 · 修1113）

| 文件 | 改动 |
|---|---|
| `client/ClientEvents.java` | `ScreenEvent.Opening` 死亡屏闸：`holding \|\| 血>0` → `closeDeathScreen(wardedNow, …, protectedRecoveryPending, 血>0 && deathTime<=0)` |
| `client/ClientObjectGuard.java` | 修196（自定义死亡屏）/ 修198（原版 `DeathScreen`）两段旧判据统一走 `closeDeathScreen` + `wardedNow` |
| `client/DeathRescue.java` | 自动重生加「护体在场则不算 dying」：假死时不再发 `PERFORM_RESPAWN`（原 `autoRespawn` 的 `realDead` 形参未参与判断） |
| `core/PlayerPresenceGuard.java` | `checkGhostRemoval`：从「血=0 就放过」改为「护体在场必拉回」 |

## 更早改动（v42 · 修1112）

| 文件 | 改动 |
|---|---|
| `core/PlayerWardPolicy.java` | `closeDeathScreen`：`warded && clientAlive` → `warded \|\| clientAlive`（护体成立即关，不再被客户端血槽 0 卡住） |
| `mixin/ClientDirectGateMixin.java` | 假死包闸 `readActive` → `wardedNow` + `protectedRecoveryPending`；`hudRescue` 之外认 `healthAlwaysFull` |
| `client/ClientHealthPin.java` | `DeathScreen` 只在 `Phase.REAL_DEAD` 时让路；其余情况关屏 + 钉血（含原版 `DeathScreen`） |
| `client/SuperForceRender.java` | 吞帧条件 `deathScreen && alive` → `deathScreen && (alive \|\| warded)` |
| `client/ClientEvents.java` | 首次 tick 打 `[修1112 死亡界面防线]`：`hudRescue / healthAlwaysFull（含封条值）/ clientHooks / defenseEnabled / damageMode` |

## 历史改动（v41）
- 桥写面密钥新增第二来源：`config/terminalbane/bridge.secret`（一行，8–64 位；优先级低于 `-Dtb.bridgeSecret`）。
  自检行会打 `配对码=xxxxxxxx`，与 APK 状态页配对码一致即同密钥。
- 单项关闭新增 14 项：`FreezeDeny#LEVEL_TICK` … `FreezeDeny#TRANSIENT_ADD`（界面可见、可逐项关）。
- 封印规则日志带 `回滚：-Dtb.noSeal=<类名>`；agent 侧支持 `-Dtb.noSeal=a.b.C,com.x.*` 运行期强制豁免。
