# TerminalBane · 终端断罪

> 一把专门用来**处决"锁血不死"实体**的剑。首个目标：`[真卍终☨端の最☥后△的•守护]realTerminalV2`
> 目标版本：**Minecraft 1.20.1 + Forge 47.x**（FCL / 手机端可跑）
>
> ⚠️ **2026-10-21 现状**：以下“首个目标 / 用法 / 目录”是早期历史说明（当时针对 realTerminalV2）。
> 当前 **CR77/CR78-fixture** 的定位是 **观测台 + 秒杀**：10 条 Forge GameTest + reobf 闸门审计 +
> 拦截档位（0 观测 / 1 防御 / 2 标准）；默认档为护盾/伤害 20/范围 16-64，不再默认 999/金身；
> 旧上帝档会在下次启动自动迁移；单机暂停不再误报 tick 停摆；专用服 GameTest 已做到零 RuntimeDistCleaner。
> 安装、边界、配置以
> `docs/00` 与 `docs/48-剑-独立评审-CR66-20261020.md`（第 10–14 节）为准；本文里的
> “右键 14 格 / 潜行连玩家 / 2000 真伤”等数值也已过时，不要照它调参。

---

## 一、目标 BOSS 为什么"打不死"

反编译 `realTerminalV2.jar`（mod id: `terminal`，包 `mods.mmr.terminal`）后确认，它把
`RealTerminalEntity`（`mods.mmr.terminal.entity.RealTerminalEntity`）改造成了一个"规则外生物"：

| 行为 | 实现 |
|---|---|
| 免疫一切伤害 | `hurt(DamageSource, float)` 直接 `return false` |
| 不会死亡 | `die(DamageSource)` 空方法 |
| 无法被移除 | `remove(RemovalReason)` 空方法（连 `discard()` 都无效） |
| 永远"存在" | `isRemoved()` 恒 `false`（还用 AccessTransformer 去掉了 vanilla 的 `final`） |
| 永远"活着" | `isAlive()` 恒 `true` |
| 被移除就复活 | `onRemovedFromWorld()` → `Helper.safeEntity()` 自我重注册 |
| 永不被剔出 tick 表 | 往世界里塞自定义 `BadEntityTickList`，它的 `remove()` 对终端实体直接空转 |
| 血量上限无限 | `MAX_HEALTH = Infinity`，`getMaxHealth()` 直接 `return Infinity` |
| 每 tick 清空玩家背包 | `baseTick()` 里遍历玩家并 `Inventory` 清空，且把全局 `isGodWorld` 拉成 `true` |
| 客户端每 tick 再保一次 | `MinecraftMixin` 在 `Minecraft.tick/runTick/updateTitle` 里调 `Helper.safeLevel()` |

> 注意：它的 `getUUID()` 与 `getId()` 都被改写成**每次调用返回随机值**，所以按 UUID / 实体 ID 追踪它是不可能的。

## 二、TerminalBane 怎么赢

它的整套设计只认"自己覆盖的方法"，而**vanilla 的 `Entity#setRemoved(RemovalReason)` 是 `final`**，它改不了。
我们直接从这个洞切进去：

1. **绕过 `remove()`**：武器直接调 `setRemoved(KILLED)`（final，无法被拦）。
2. **接管 `isRemoved()`**：封印后恒返回 `true` → `ServerLevel` 会拒绝再把它加回世界
   （`"Tried to add entity {} but it was marked as removed already"`），并跳过它的 tick
   （`tickNonPassenger` 第一行就 `if (entity.isRemoved()) return;`）。它的清背包 / 复活逻辑全部自动停摆。
3. **掐断复活通道**：mixin 拦掉 `Helper.safeEntity`、`safeAddEntity`、`safeAddEntityWithoutEvent`、`safeLevel`。
4. **关掉命门开关**：反射把 `RealTerminalEntity.isGodWorld = false`，并把缓存的 `Instance` 清空。
5. **压回血量**：把 `MAX_HEALTH` 的 `Infinity` 改成 200，再直接写血为 0。
6. **隐形收尾**：`setInvisible(true)`（它的实体表被它自己锁死了，我们让它彻底从视野里消失）。

## 三、用法

| 操作 | 效果 |
|---|---|
| **左键** 命中生物 | 单体处决（命中即封，普通生物直接 2000 真伤） |
| **右键** | 「终焉封印」：处决周围 14 格内所有非玩家生物，并狙击 64 格内所有"不死类"实体（终端系 / 无尽混沌系） |
| **潜行 + 右键** | 连 14 格内的其他玩家一起处决（PVP 用） |
| 冷却 | 2 秒（40 tick） |

获得方式：
- 创造模式 → 物品栏 **「终端断罪」** 页
- 生存合成：

```
      下界之星
 下界之星  下界合金剑
      下界之星
```

## 四、注意

- **封印状态只存在内存里**：它最终会拦掉整个 `RealTerminalEntity` 类。想重新体验"打一次"就重启游戏。
- 不装目标模组时，本模组完全静默（mixin 配置 `required=false`、`injectors.defaultRequire=1`），只当一把高伤剑用。
- 与 `ChaosGuard` 可以共存：ChaosGuard 管「无尽混沌/湮灭」的物品清场，TerminalBane 管实体不死。

## 五、目录

```
terminalbane/
├── build.gradle / settings.gradle / gradle.properties   ForgeGradle 6（MC 1.20.1 / Forge 47.2.0 / JDK 17）
└── src/main/
    ├── java/com/terminalbane/
    │   ├── TerminalBaneMod.java          物品 + 创造页注册
    │   ├── item/BaneSwordItem.java       处决之刃（左键单体 / 右键范围）
    │   ├── core/BaneCore.java            处决核心（真伤 + setRemoved + 复活封锁）
    │   ├── core/SealVault.java           封印状态 + 关掉对方 isGodWorld
    │   ├── core/SealHit.java             处决时刻标记（ThreadLocal 深度计数）
    │   └── mixin/                        针对 RealTerminal 的注入（remap=false，SRG 名）
    └── resources/                        mods.toml / pack.mcmeta / mixins.json / assets / recipes
```

## 六、成品（每次重编后请同步本段）
```
发布：/sdcard/Download/terminalbane-1.0.0.jar
安装：/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar
源码：/root/projects/terminalbane
```
- 已安装/发布 jar：34,602 字节，md5 `66eee340a7dc19b83eff41d2c286303c`（2026-09-17 第8轮）
- 构建产物 `build/libs/terminalbane-1.0.0.jar` 与 `build/reobfJar/output.jar`：与已安装 jar **class 内容逐文件一致**（jar 级 md5 会因 zip 时间戳不同而不同，比对请用 class diff）
- 构建：`cd /root/projects/terminalbane && /root/gradle-8.7/bin/gradle build --no-daemon --console=plain`（约 40s）
- class 内已是 SRG 名（`m_20145_` / `m_7755_` / `m_213877_` …），可直接进 `mods/`

## 七、第8轮实测结论（2026-09-17 19:47）
封印下达后，`StoragePurger` 从服务端 2 个容器 / 客户端 4 个容器摘除成败记录：
`Int2ObjectLinkedOpenHashMap#remove(key=...)` + `HashMap#remove(key=<UUID>)`（EntityLookup 的 byId / byUUID 两张表）。
此后诊断稳定 `实体总数=1`（只剩 ServerPlayer），存档 region grep `real_terminal` 零命中。
诊断行已改为「目标实体 N 个，已摘除 M 个，其中 K 个仍卡在实体表里」（M 为事后重扫验证结果，不再是 purge 返回值）。

## 八、第9轮：反制「幻想境界」（fantasy_boundary）· 八云紫

| 它的防御 | 我们的破法（`core/BoundaryPurge`） |
|---|---|
| 代理集合 ProxyInt2ObjectMap / ProxyHashMap / ProxyClassInstanceMultiMap / ProxyListForAllInstances / ProxySet（对 Yukari 的 remove/clear/retainAll 全部空转） | **不调 remove，直接把容器整体换掉**：反射下钻 byId / byUUID / knownUuids / 区块实体表 / tick 表 / ChunkMap 跟踪表，换成裸容器并剔除目标 |
| priority = 0x7FFFFFFF 的 Mixin 接管 setRemoved / remove / isRemoved / hurt / setHealth … | 绕过方法调用，**直接写 removalReason 字段** |
| 守护线程（每 50ms 用备份重建它，威胁 ≥10 次后清光非原版实体 + 把 MinecraftForge.EVENT_BUS 换成假总线） | **先关开关再动表**：`GuardianThreadManager.activated / clientActivated` 置 false + interrupt 线程 + 清 `YukariList.YUKARI_BACKUP`；假总线用 Unsafe 换回真 EventBus |
| 心跳包让客户端强行重造实体 | 服务端不再 tick → 无心跳；客户端侧同步除名（每 50ms + 每 10 tick 兜底） |
| 伤害 1024、免疫一切伤害 | 持剑时免疫它的攻击（`core/BoundaryGuard`）；左键走 Forge `AttackEntityEvent`，右键按类狙击 64 格内目标 |

用法不变：**左键**劈它 = 撕开境界；**右键** = 范围封印（顺带狙击八云紫）。封印状态只在内存里，重启后要再封一次。

## 九、第10轮：反制「Omni-Mobs」（omnimobs）· 全能生物

| 它的机制 | 我们的破法（`core/OmniPurge`） |
|---|---|
| BOSS 的「血量」不在实体上：`getHealth/isAlive/isDeadOrDying` 被 Java Agent 改写成读 `HealthManager` 里的 `ProtectedWeakHashMap<BossEntity,Float>` | **`entrySet()` 没被它覆写**，`WeakHashMap$Entry#setValue` 只是写字段 → 直接把血条写成 0，它的 `isAlive()` 立刻失效、自己的 `tickDeath` 会收尸 |
| `hurt()` 先除 `getResistance()`（Flashfur=20）再按 2% 上限截断，80% 格挡+80% 闪避，每秒回血 | 不吃伤害：直接归零血条 + 除名 |
| `remove/setRemoved/isRemoved/discard` 全空/恒假；`despawn_immunity` 满优先级 Mixin 封 `EntityLookup/EntitySection/ChunkMap` 的删除 | 复用 `BoundaryPurge` 的「整容器替换」手术，绕开所有删除入口 |
| Flashfur 是 `IRespawningEntity`，被移除后由 `Respawning.tick()` 在旧坐标复活 | 把实体的 `oldPos` 字段置空 + 把 `Respawning.RESPAWNING_ENTITIES` 静态 final 集合整个换成空 ArrayList |
| Metapotent Flashfur **不在世界里**：是 `MetapotentFlashfurLevel.metapotentFlashfurList` 里的一条数据，世界里的只是代理（hurt 恒 false）；读档时会从 `metapotent_flashfurs/*.omnimob` 重建；还会把 `MinecraftForge.EVENT_BUS` 换成 `MetapotentFlashfurEventBus` | 换掉那个静态列表 + 清除代理实体 + **删掉 `.omnimob` 存档** + 把假事件总线换回真总线 |
| `AccessChecker`：调用栈必须在 omnimobs/net.minecraft/forge/java.util + ThreadLocal 令牌，否则 `Protected*` 集合的写操作无效 | 能不调它就不调：直接换容器 / 走它没覆写的 `entrySet()` / 用 Unsafe 写静态 final |
| 秒玩家：`forceSetHealth(player, NEGATIVE_INFINITY)`（绕开一切伤害事件）；普通攻击 1024 | 持剑时取消来自它的伤害（含 ≥1000 的离谱伤害）、`LivingDeathEvent` 可取消、每 tick 把 NaN/±Inf/≤0 的血量拉回满血（先清 `omnimobs_counter_data` 计数器，否则它的 Mixin 会 cancel 回血） |

用法：**左键砍它** = 处决；**右键** = 范围处决（顺带抹掉 Metapotent 数据）。它的 Java Agent 在手机上挂不上时（日志会写 `Agent wasn't attached`），它只有“半血战力”，更好打。

### 九·补：把屏幕上方那条幽灵血条也杀掉

实体被我们**直接从实体表除名**时，vanilla 的 `stopSeenByPlayer` 回调不会触发，`ServerBossEvent` 还挂在玩家身上 → 屏幕上方留下一条“幽灵血条”。现在三层清场：

1. 服务端：扫实体（以及 Metapotent 数据体，它的血条挂在数据对象身上）的 `ServerBossEvent` 字段 → `setVisible(false) + removeAllPlayers()`；
2. 客户端硬清：反射拿到 `Gui.getBossOverlay()` 的 `BossHealthOverlay`，移除血条（刚处决完时清全部，平时只清名字带 `Omni/Flashfur/Silverlight/Alarm` 的，不碰原版 Boss 条）；
3. 右键顺手擦：终焉封印每次释放都会清一次 Omni-Mobs 的残留血条。
