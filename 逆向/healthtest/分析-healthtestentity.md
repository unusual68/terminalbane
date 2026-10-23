# healthtestentity-1.0.0-r3 解析（2026-10-23）

> 样本：`healthtestentity-1.0.0-r3.jar`（28130 B，sha256 d44de331…）。
> 反编译：CFR（`/tmp/htsrc`，工作区留档 `逆向/healthtest/`）。**只做静态分析，未进游戏生成**。

## 一句话

一个**专门用来测「打不死」的靶子模组**：4 个 tier 的蓝色蠹虫，血量上限 200，
`getHealth / isAlive / isDeadOrDying` 被 mixin 接管，血量存在越来越隐蔽的地方；
每次受伤最多扣 10、冷却 10 tick、**每 tick 强制把血拉回 ≥1** —— 即：**纯伤害/只改血永远杀不死它**，
只有绕过死亡链（die/remove）或把每一层存储同时写 0 才有意义。

## 结构

| 类 | 作用 |
|---|---|
| `GeneratedMod` | 注册 4 个实体 + 刷怪蛋；属性 = 蠹虫默认 + maxHealth **200**；尺寸 0.4×0.3；MONSTER |
| `AbstractProtectedSilverfish` | 保护基类：`PROTECTED_HEALTH` 同步数据项、BossBar、受伤上限/冷却、每 tick 回夹 |
| `Tier1~4TestSilverfish` | 四个 tier 的“血藏哪”实现 |
| `ProtectedHealthEntity` | 接口：`protected$getProtectedHealth()` |
| `LivingEntityHealthMixin` | 注入 `getHealth / isAlive / isDeadOrDying` 三个 HEAD，对 ProtectedHealthEntity 直接改返回值 |
| `HealthCodec` | 编解码：XOR(`0x6B39A17D`)、Base64(float)、**AES/GCM**（key `BlueFish200HPKey`，12B nonce） |
| `HealthBridge` | 进程内 Map（XOR）+ **JNI 原生库 `boss_health_native`**（缺失时只用 Map） |
| `HealthVault` | 进程内 Map（AES 字符串） |

## 四档的存储层

| Tier | 读（取所有有效值里的**最大**） | 写 | 说明 |
|---|---|---|---|
| 1 | 普通 `float storedHealth` | 同字段 | 最容易：写字段就生效 |
| 2 | `max(XOR int, Base64 string, AES string)` | 三份都写 | 写漏一份就按最大值回弹 |
| 3 | `max(XOR backup, HealthBridge)` + 同步数据项 | 三处都写 | HealthBridge 有 JNI（拿不到时退 Map） |
| 4 | `max(backup, HealthVault, HealthBridge, 直接 ByteBuffer)` + 同步数据项 | **五处**都写 | 最硬：多一个堆外 `ByteBuffer` |

## 三条硬约束（决定了“打不死”）

1. **受伤路径**（`m_6469_`）：单次最多 10 点；冷却 10 tick；最低 1 点；只同步、不 die。
2. **每 tick**（`m_8119_`）：`health = max(1, protected)` 后**写回全部存储 + 同步** ⇒ 写 0 会被下一 tick 拉回 1。
3. **mixin**：`getHealth()>0 ⇒ isAlive=true、isDeadOrDying=false` ⇒ 即使血写到 0，死亡状态也读不出来。

⇒ 结论：**“只改血”对它是可预期的失败**（会读回 1.0），这正好用来证明“血写不进去/写了也不死”；
要真杀，只能走 **die()/移除/除名**（或先中性化它的 mixin/存储类）。

## 与 TerminalBane 的关系（本轮新增）

- 新增配置 `leftClickMode`（K → 攻击页按钮）：`EXECUTE`（全链处决，现状）/ `HEALTH_ONLY`（只改血）。
- 只改血 = `setHealth(0)` + `HealthFieldProbe` 行为指纹字段写；**不 die / 不除名 / 不拆甲**。
- 预期结果（对这个靶子）：Tier1 可能被写死（字段直读），Tier2~4 会读回 1 或 200 ⇒ 日志/聊天栏给出
  “血 X→Y｜字段写 N｜仍活”，一眼看出卡在哪一层。

## 改血击杀方案（2026-10-23 · 已实现为 `leftClickMode=HEALTH_PIN`）

**原版事实（javap 核过 `LivingEntity`）**：
- `baseTick()`：`isDeadOrDying() && level.isPositionEntityTicking(this)` ⇒ `tickDeath()`；
- `tickDeath()`：`deathTime++`，到 **≥20** ⇒ `broadcastEntityEvent(60)` + `remove(KILLED)`。

**为什么单纯写 0 不行、钉 0 行**：
- 这个模组的 `tick()` 在 `super.tick()` **之后**把血夹回 ≥1 ⇒ 单次写 0 会在下一次 baseTick 前被擦掉；
- 在**服务端 tick 末**（实体 tick 已跑完、夹回已发生）再写 0 ⇒ 下一 tick 的 baseTick 每次都看到 0
  ⇒ deathTime 连续 +1 ⇒ 20 tick 后由**原版**移除。

**怎么把 Tier1~4 全部写穿**：反射调用它们自己的 `writeProtectedHealth(float)` ——
Tier1~4 都实现了它，内部会把**全部存储层**一起写（字段 / 三份编码 / HealthBridge / HealthVault / 堆外 ByteBuffer / 同步项），
再叠加 `setHealth(0)` 与 `HealthFieldProbe` 兜底。

**边界**：
- 只写血，不调 die/remove —— 移除是原版 deathTime 做的；因此**没有掉落物/死亡事件**；
- 实体必须待在 ticking 区块（跑远会停表，30 tick 后判定失败）；
- 若 agent 已把这些类类级封印，反射写可能落到“恒返回默认值”的方法上 ⇒ 钉血失败（用全链处决或全返回）。
