# 任务交接单（HANDOFF）· 2026-12-27 未殃对照缺口补齐（C-A～C-F）

## 0. 最新（2026-12-27 19:10 · 第一局反馈后的 gapfix2/gapfix3 热修，已装机）

用户第一局（14:49–15:25，跑的是 gapfix 5942a089…）反馈 3 件事，已修并装机（FCL 未运行；未实机复验）：

1. **看不见 diexv 和超级史蒂夫**：gapfix2 去掉 ClientPickGuard 的 ServerEntityRoster 误判、HiddenVisualGuardMixin 不再因拾取闸隐藏渲染；gapfix3 把 ghostRenderHide 的“幽灵名包含匹配”改成 UUID 精确判（同名新副本不再被当幽灵）、并让 ImmortalRenderGuardMixin/ghostRenderHide/purgeImmortalCopies 的中和会话隐藏真正受 immortalRenderHide 开关约束（设备上该开关为 false ⇒ 不再每秒摘客户端副本/隐藏渲染）。另修 CombatNamespaces.inCombatClass 同模组根包匹配 + RenderAudit 交战混合类按监听条目摘渲染回调（10s 一轮）。
2. **剑改不了 Faith 的血/移除不了渲染**：新增通用 RegistryLifeProbe（模块静态管理器按 UUID 持有的非实体生命态：ModuleIndex 钩子定位→UUID 匹配→清 hurtTime→有限 damage→setHealth(0)/kill→容器摘除+unregister/remove*(UUID)），接入 AttachedStateProbe.suppress、TruthResolver.resolve/ownerIdOf、BaneCore.confirmedGone；新增 ledger/RegistryLifeAdapter（priority 15，name=registry-life）接入 LedgerRegistry。日志关键字 [通用登记态] 压灭生命态=…。
3. **K 界面按钮自动改回**：AgentBridge.writeToFile 写 terminalbane-agent.properties 时删除旧 #tb-sig2= 签名行（原来保留旧签名 → agent 判“配置完整性 签名不符” → 安全键回滚；agent.log 15:00:13 回滚 13 键、15:14:07 回滚 1 键）。agent 无签名按 TOFU 接受并自动重签。

最新产物：TB-mod-gapfix3-20261227.jar / install/terminalbane-1.0.0.jar / mod/out/terminalbane-1.0.0.jar；4,565,636 B；MD5 19caefab3e0285df4b01da87b1a46bcf；设备 mods/terminalbane-1.0.0.jar 回读同 MD5。备份：.bak-20261227-pre-gapfix3（= gapfix2 8ef46547…）、.bak-20261227-pre-gapfix2（= gapfix 5942a089…）、.bak-20261227-pre-gapfix（= 初轮 7b1e841b…）。agent 未改（仍 51410c42…）。
构建/门禁：gapfix3 BUILD SUCCESSFUL in 2m 39s（31 warnings），FAIL 0/WARN 0，C12 930 文件 0 命中；自测 registrylife 14、replay-runtime 39、replay 83、registry 136、attached 8、command 83、killsite 95、spawnfield 146、swordlock 122、tbmodtest 15 全过。详见 [本局修复3](<本局修复3-20261227-未殃对照缺口补齐.md>) 第 7 节。

下一步：请用户**完全退出 FCL 再重开**进一局验证：① diexv/超级史蒂夫可见可选可打；② 剑砍 Faith 日志出现 [通用登记态] 压灭生命态= 且不再“改血超时仍在/续命闸反复”；③ K 界面 agent 侧按钮重启保持、agent.log 无“签名不符…安全键回滚”。若异常先回滚到 .bak-20261227-pre-gapfix3。


## 1. 当前目标与状态

- 规则仓库：SilverWolf-Lv-999/Minecraft-MS-Mod-Doc @ 15fc0dc；规则见 [规则复核-20261226.md](<规则复核-20261226.md>)、[Minecraft-MS-Mod-Doc-规则备忘.md](<Minecraft-MS-Mod-Doc-规则备忘.md>)。
- 2026-12-27 上一轮“逆向吸收未殃 2.6.1”：初轮落地见 [吸收未殃-20261227.md](<吸收未殃-20261227.md>)、[逆向报告](<逆向-未殃-20261227/README.md>)；03:16/03:20 崩溃热修见 [本局修复-20261227-全返回误伤Mixin与渲染优化模组.md](<本局修复-20261227-全返回误伤Mixin与渲染优化模组.md>)；第二轮见 [本局修复2-20261227-封印重复动作与服务端卡线程.md](<本局修复2-20261227-封印重复动作与服务端卡线程.md>)。
- **2026-12-27 14:30 已按用户要求“把 [03-TB对照与可落地缺口.md](<逆向-未殃-20261227/notes/03-TB对照与可落地缺口.md>) 的缺口都修了”完成全部剩余缺口并装机**：C-A 扩展到全部自有物品/实体+开关+回退计数；C-B 锁剑模式；C-C 非玩家外部命令护栏+Commands 兜底；C-D KillSiteSeal 统一记录+下一 tick 扫尾+AddGuard/Seal/Quarantine/Crusher 消费；C-E Fibonacci 移除重播；C-F 附近类型扫描预览+随身禁生场+UI。详见 [本局修复3-20261227-未殃对照缺口补齐.md](<本局修复3-20261227-未殃对照缺口补齐.md>)。**未启动 FCL、未进世界，等待用户重启验证。**

## 2. 本轮新增/改动（保留初轮与热修）

- C-A：`core/RegistrySelfHeal.java`（全部 terminalbane 自有物品/实体类型、ITEM/ENTITY_TYPE 三层快照、最小原地回写、registrySelfHeal/registryQueryFallback 独立开关、fallbackHits/integrityIssues）、`RegistryGuard.java`（全自有条目校验+摘要）、`OwnRegistryFallbackMixin/ForgeRegistryFallbackMixin`（开关控制，id 不变）。
- C-B：`core/SwordLockGate.java` + `mixin/SwordLockClickMixin.java`（Gate `SwordLockClickMixin#clickBoundary`）、`SwordLockSlotMixin.java`（`SwordLockSlotMixin#mayPlace`）、`PlayerSetItemSlotGuardMixin.java`（`PlayerSetItemSlotGuardMixin#setItemSlot`）；新键 `swordLock=false`；窄版第三方 setItemSlot 替换也受保护。
- C-C：`core/ExternalCommandGuard.java` + `CommandUnblock.java` + `mixin/ExternalCommandGuardMixin.java`（`ExternalCommandGuardMixin#guardPrefixed`，Commands.m_230957_ HEAD）；新键 `externalCommandGuard=true`、`externalCommandRoots=clear,give,kill`、`externalCommandGuardAllow=""`。
- C-D：`core/KillSiteSealTable.java` + `KillSiteSeal.java`；`KillFinish.java` 收尾统一登记（所有执行路径+KillQuarantine.add）；`Suppressor/KillQuarantine/RespawnCrusher` 合并/消费同一记录；`AddGuard.java` 预检（KillSiteSeal + SpawnField）；`GuardTicker.java` 每 tick 调 KillSiteSeal.tick/RemovalReplay.tick/SpawnField.tickServer；新键 `killSiteSeal=true/killSiteSealRadius=12.0/killSiteSealTtlMs=30000/killSiteSealSweepPerTick=4`。
- C-E：`core/RemovalReplayTable.java` + `RemovalReplay.java` + `RemovalPacket.java`（广播成功后登记，多部位 id、128 分片、+1/2/3/5/8/13/21/34/55 tick、ERASED/幽灵绑定、队列 256、每 tick 8 包、换服/停服/关开关清空）；新键 `removalReplay=true/removalReplayMaxTargets=256/removalReplayPacketsPerTick=8`。
- C-F：`core/SpawnField.java` + `NearbyTypeField.java` + `ExtinctionStore.markTypeKey/MANUAL_TYPES` + `SpawnGuardEvents/EntityAddGuardMixin/EntityTickGateMixin/LivingEntityTickGateMixin/AddGuard` 接入 + `client/SpawnFieldPage.java`（世界分类新增“禁生场”页）；新键 `spawnFieldGuard=true/nearbyTypeScanRange=128/spawnFieldRadius=128/nearbyTypeBanPersist=false`。
- 配置/UI/清单：BaneConfig/BaneConfigIO/KeyNames/BanePages/BaneConfigScreen、mixins.json、MixinPolicy、MixinIds（215）、GateNames（215 全有说明）、SelfCheck.DECLARED、GuardPulse 摘要、docs/event-priority.md（106 条，行号已刷新）。
- 新自测：tools/registry-selftest（扩到 136）、tools/command-selftest（83）、tools/killsite-selftest（95）、tools/replay-selftest（83+38）、tools/spawnfield-selftest（146）、tools/swordlock-selftest（122）。

## 3. 验证结果（最新）

- mod 构建：BUILD SUCCESSFUL in 3m 59s；门禁 FAIL 0 / WARN 0；C12（928 文件）0 命中；编译警告 31；最长方法 1025/1030；C11 无幽灵开关（247/247 有行为）；MixinIds/GateNames 215 一致。
- 离线自测：registry 136 / attached 8 / command 83 / killsite 95 / replay 83+38 / spawnfield 146 / swordlock 122 / tbmodtest 15 / tick、sword 既有自测全部 PASS，FAIL=0。
- jar 内容核对：新类与 4 个新 Mixin 均在 reobf 产物内；mixins.json 139 项。
- **未做**：未启动 FCL、未进世界、未运行 GameTest；所有动态效果待用户完全退出 FCL 重开验证。
- 证据：[修复3-验证记录.txt](<逆向-未殃-20261227/附件/修复3-20261227/验证记录.txt>)、[BUILD-INFO.txt](<TB-源码-20261213/mod/build-mod/build/reobfJar/BUILD-INFO.txt>)。

## 4. 最新产物与设备

- mod：[TB-mod-gapfix-20261227.jar](<TB-mod-gapfix-20261227.jar>)、[install/terminalbane-1.0.0.jar](<install/terminalbane-1.0.0.jar>)、[mod/out/terminalbane-1.0.0.jar](<TB-源码-20261213/mod/out/terminalbane-1.0.0.jar>)；4,542,681 B，MD5 `5942a089885d0244129f618ddb865f70`，SHA-256 `3c6b4ecd5f083ab50d8b64e575b6a0a0bff4c82d8a79c625f6fa7d29bdd83ba3`。
- agent：未改；设备 `/storage/emulated/0/FCL/terminalbane-agent.jar` = `51410c423fe7e33336b1bc5ee5829d22`（1,270,641 B）。
- 设备 mod 已安装并回读：`mods/terminalbane-1.0.0.jar` = `5942a089...`（安装时 FCL 未运行；设备配置未改，新键走默认值）。
- 本轮安装前备份：`mods/terminalbane-1.0.0.jar.bak-20261227-pre-gapfix`（`7b1e841b...`，上一版 4,435,691 B）。
- 源码备份：[备份-pre-缺口修复-20261227](<备份-pre-缺口修复-20261227/>)。

## 5. 下一步立刻执行（等待用户重启验证）

1. 请用户**完全退出 FCL 再重开**（安装时无 FCL/Minecraft 进程），先不要开启全局全返回（保持 allReturnEnabled=false）。
2. 启动后确认无崩溃、主界面文字正常；进世界后手拿 TB 剑。
3. 按需验证新功能：
   - C-A：日志 grep `修351-W18`、`RegistrySelfHeal`、`注册表=`；正常应无异常/无反复回写；
   - C-B：默认锁剑关；在 防踢 页可开“锁剑模式”，测试把剑放入箱子/熔炉/末影箱被拒，玩家背包/主副手/丢弃正常；
   - C-C：受保护玩家在线时，用命令方块/控制台执行 `/give @p ...`、`/clear @p`、`/kill @p` 应被取消并出现 `[外部命令护栏]`；玩家自己敲命令不受影响；
   - C-D：处决后同族旁观者不被误冻/误杀；新副本下一 tick 被 `[处决点扫尾]` 处理；拒绝加入出现 `[处决点封禁]`；
   - C-E：处决后日志有 `[C-E 移除重播]` 计数/`移除重播=` 自证；无异常包量；
   - C-F：世界 › 禁生场 页点「扫描附近活体类型」→ 预览勾选（非原版默认选中、原版需手动）→ 加入随身场/显式全局禁生；日志 `[C-F 随身禁生场]`。
4. 若启动异常/误伤：先看 latest.log、crash-reports；按第 6 节回滚到 `.bak-20261227-pre-gapfix`。

## 6. 回滚命令

~~~bash
# 回到本轮缺口修复前（上一版 v2 修复，可玩；先完全退出 FCL）
/root/dsh-bin/adb-shell "cp '/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar.bak-20261227-pre-gapfix' '/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar'"
# 更早回滚见 本局修复2 文档（.bak-20261227-pre-round2 等）；agent 本轮未改，无需回滚。
~~~

## 7. 残余风险

- 所有新增 Mixin/注册表回写/命令护栏/扫尾/重播/禁生场均未实机验证；首次启动若崩溃优先回滚。
- C-A 回退 HEAD 注入正常查询也会命中（返回同一快照），fallbackHits 会随日常增长；首次捕获前被删条目只能告警。
- C-B 锁剑默认关；开启后点击异常/其他 mixin 取消 clicked 可能使 ThreadLocal 边界滞留至下一次点击；自定义菜单覆写 clicked 不调 super 会绕过点击边界。
- C-C 默认会拦非玩家来源的合法 `/give`/`/clear`/`/kill`（受保护玩家在线时）；可用开关/根命令/放行源调整。
- C-D 处决点窗口内新生的同族会被扫尾/拒入/冻结（含正常刷新/召唤的同类型）；原版普通生物受 ok 门保护不生效。
- C-E 55 tick 内实体 id 复用可能收到针对复用 id 的移除包；单个目标超整 tick 预算时允许独占发送。
- C-F 仅单人存档 UI 可用；场跟随玩家、下线/换维清理；默认不落盘；活体冻结会计两次；类型/玩家上限 256/32。
- 未移植项（全 JVM 静态清扫、任意实体 retransform、类指针写回、ServerLevel/EntityTickList 类还原、客户端槽位/装备包闸）仍按笔记第 4/5 节不做；既有 H7 争议未消除。

## 8. 关键路径

- 本轮缺口补齐记录：[本局修复3-20261227-未殃对照缺口补齐.md](<本局修复3-20261227-未殃对照缺口补齐.md>)
- 对照笔记：[03-TB对照与可落地缺口.md](<逆向-未殃-20261227/notes/03-TB对照与可落地缺口.md>)、[吸收未殃-20261227.md](<吸收未殃-20261227.md>)、[逆向总览](<逆向-未殃-20261227/README.md>)
- 规则：[规则复核-20261226.md](<规则复核-20261226.md>)、[Minecraft-MS-Mod-Doc-规则备忘.md](<Minecraft-MS-Mod-Doc-规则备忘.md>)
- 构建命令：mod `cd '/root/mc terminalbane/TB-源码-20261213/mod' && GRADLE=/root/.gradle/wrapper/dists/gradle-8.7-bin/bhs2wmbdwecv87pi65oeuq5iu/gradle-8.7/bin/gradle bash build-mod.sh`；agent `cd '/root/mc terminalbane/TB-源码-20261213/agent' && LANG=C.UTF-8 LC_ALL=C.UTF-8 JAVA_TOOL_OPTIONS=-Dfile.encoding=UTF-8 bash build/build-agent.sh`
- 设备：FCL 版本目录 `/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580`；无 root；adb-shell 单条命令；导出用 `/app/export`，安装用 `adb-shell cp`。
