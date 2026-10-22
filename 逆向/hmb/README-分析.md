# HMB（Happy Moon Beach）1.0.0 反编译分析

> 样本：`hmb-1.0.0.jar`（2026-10-21 14:29 放入 mods）
> 大小：8,522,362 B ｜ MD5 `9be7d2d778e4e704f2125e0e84e720f1` ｜ SHA-256 `1ecfb455fe4b7fdaf996c30aa30a9641967d1ec53d140db7d7fda5d8e2461a8c`
> modid：`hmb` ｜ 显示名：Happy Moon Beach's mod. ｜ 版本：1.0.0. ｜ 作者：幸福月亮海滩
> 反编译：CFR 0.152（`java -jar cfr.jar hmb.jar --outputdir src --comments false`）
> 产物：`逆向/hmb/src`（58 个 .java）｜ 本报告

---

## 0. 一句话结论

**它不是“隐藏的病毒”，而是一把“只保护自己人”的公开 OP 剑**：拿剑的人被永久加白、每 tick 回满血、攻击力 2048、攻距 1024、飞行/无敌/无限食物；没拿剑的人被左键/右键/挥手直接清血、清背包、强删实体，并伪造伤害/死亡事件。原生方法（`killAgent`/`listAndKillJVMTI` 等）在本 jar 里**没有实现、没有调用点、没有 .so**，属于反编译恐吓；真正的威胁在 Java 层。

---

## 1. 样本结构

| 部分 | 内容 |
|---|---|
| 核心代码 | `MainMod`、`HMBItem`（15 KB）、`ObjectDestroy`（19 KB）、`ForgeHandler`（10 KB）、`ModSword`、`Text` |
| 注册 | `init/Items`（`hmb:happy_moon_beach`）、`init/Entities`（`hmb:rainbow_lightning`）、`init/Tabs`、`init/Renderers` |
| 声音 | 39 个 JOrbis/Vorbis 类 + `PlayThread`，启动时循环播放 `first_funk.ogg` |
| 资源 | `assets/hmb/textures/image/background.gif` 7.99 MB（占 jar 94%），用作 tooltip 动态背景 |
| 配置 | `config.ini`：`Mod.playSound=true`、`Mod.clearBlocks=false` |
| 原生 | **无 .so/.dll/.dylib，无 System.loadLibrary**；只有 native 声明 |

> 8.5 MB 的 jar 里，真正逻辑约 200 KB，其余是 GIF 和 OGG。

---

## 2. 启动流程

`MainMod` 构造器：

1. `MinecraftForge.EVENT_BUS.register(this)`（本类没有 @SubscribeEvent，空注册）；
2. 注册 `Entities/Items/Tabs`；
3. `MinecraftForge.EVENT_BUS.register(new ForgeHandler())`（**注意：ForgeHandler 类上还有 `@Mod.EventBusSubscriber`，可能双重注册**）；
4. 静态块读取 `config.ini`，如果 `Mod.playSound=true`，起一个 `Ogg-Loop` 守护线程循环播放。

`MainMod` 里还有一段 base64：

```text
SWYgeW91IGFyZSBnb2luZyB0byBkZWNvbXBpbGUgb3IgdGFyZ2V0IHRoaXMgbW9kLCB5b3Ugc2hvdWxkIHN0b3AsIGltbWVkaWF0ZWx5Lg
→ "If you are going to decompile or target this mod, you should stop, immediately."
```

这是反编译恐吓，不是逻辑。

---

## 3. 攻击链（核心）

### 3.1 入口：任何交互都触发

`HMBItem` 在以下方法里都调用 `ObjectDestroy.doInteract(player, target)`：

| 方法 | 触发 |
|---|---|
| `onLeftClickEntity` | 左键实体 |
| `m_7579_`（hurtEnemy） | 左键命中 |
| `m_6880_`（interactLivingEntity） | 右键实体 |
| `m_7203_`（use） | 右键空气/方块 |
| `m_5551_`（onUseTick） | 按住右键每 tick |
| `m_5922_`（finishUsingItem） | 松右键 |
| `onEntitySwing` | 每次挥手 |

### 3.2 `ObjectDestroy.doInteract`

- `entity2 != null`：杀这一个；
- `entity2 == null`：以玩家为中心 **7~20 格立方体**内所有实体，全部杀；
- 排除：`ItemFrame`、`RainbowLightningEntity`、`ItemEntity`、`ExperienceOrb`，以及 **HMB 白名单玩家**。

### 3.3 `interactWithNow`：能用的杀法全用一遍

对每个目标：

1. 生成 5~6 道 `RainbowLightningEntity`（伤害 0，纯特效/声音）；
2. 如果是 `LivingEntity`：
   - `deathTime=0`、`hurtTime=0`；
   - `setHealth(0)`；
   - `MAX_HEALTH.setBaseValue(0)`；
   - 清药水、设 Pose.DYING、强制移除；
3. 如果是 `Player`：
   - `getInventory().clear()`（**清空背包**）；
   - `setForcedPose(Pose.DYING)`；
   - 关掉 abilities；
   - 如果是 `ServerPlayer`：强制 `GameType.SURVIVAL`、`ClientboundSetHealthPacket(0,0,0)`、`ClientboundSetExperiencePacket(0,0,0)`，然后 `removePlayer(..., DISCARDED)`；
4. 非玩家：`die(damageSource)`；
5. 伪造并 post 一整套 Forge 事件：
   `LivingHurtEvent`、`LivingExperienceDropEvent`、`LivingHealEvent`、`LivingKnockBackEvent`、
   `LootingLevelEvent`、`LivingDamageEvent`、`LivingAttackEvent`、`LivingDeathEvent`；
6. `ServerLevel`：实体管理器移除、`discard()`、`remove(DISCARDED)`、`setRemoved(DISCARDED)`；
7. `ClientLevel`：客户端表移除；
8. 最后再补一串：`hurt(MAX_VALUE)`、`kill()`、`setPos(-999,-999,-999)`、`onRemovedFromWorld()`、`invalidateCaps()`；
9. 再 post `EntityEvent.EnteringSection`、`EntityTeleportEvent`、`EntityLeaveLevelEvent`（坐标 -999）。

**设计意图**：用多层冗余把“复活/免死/移除闸”全部打穿；伪造事件是为了让其他模组的死亡/掉落/补刀逻辑跟着跑。

### 3.4 死亡 NBT（死代码）

`killData(Entity)` 还会用反射把实体所有非 final 字段清零，并写一份“恶意 NBT”：
Health=0、Pos=-999、UUID=全 0、CustomName=""、Fire=MAX、Air=MIN、TicksFrozen=MAX、
Inventory 清空、Xp=0、Dimension=overworld 等。

**但 `killData` 在本 jar 里没有调用点**——是备用/未接线代码。

---

## 4. 防御/白名单：只保护“自己人”

### 4.1 `FunnyP` 永久白名单

`HMBItem`：

```java
private static final Set<String> FunnyP = new HashSet<>();
public static boolean isP(String name) { return FunnyP.contains(name); }
public static void add(String name) { ... FunnyP.add(name); }
```

`m_6883_`（`inventoryTick`，每 tick 跑）里：

```java
if (entity instanceof Player player) {
    HMBItem.add(player.getName().getString());   // 拿到剑的一瞬间永久加白
    player.setHealth(20.0f);
    ...
    ATTACK_DAMAGE.setBaseValue(2048.0);
    BLOCK_REACH.setBaseValue(1024.0);
    ENTITY_REACH.setBaseValue(1024.0);
    abilities.mayfly/instabuild/invulnerable = true;
    ...
}
```

**只要背包里有一把 HMB 剑，哪怕只存在 1 tick，你的名字就进 `FunnyP`，本局永久有效**。

### 4.2 `ForgeHandler.isShouldProtect`

```java
if (HMBItem.isP(name)) return true;
if (inventory.contains(new ItemStack(Items.HMB.get()))) { HMBItem.add(name); return true; }
```

一旦为 true：

- `LivingAttackEvent / LivingHurtEvent / LivingDamageEvent / LivingDeathEvent` 全部在 **HIGHEST** 优先级取消；
- 每 tick：`setHealth(20)`、复活、清火、清负面、飞行、无敌、攻击力 2048、攻距 1024、食物满；
- 如果背包里没有剑，**每 tick 直接给一把**（`ItemHandlerHelper.giveItemToPlayer`）。

所以：**拿剑 = 本局不可杀 + 自动续剑 + 2048 攻击 + 1024 攻距**。这不是“防御”，是单方面神模式。

### 4.3 谁能被杀

`ObjectDestroy.shouldNotAttack`：

```java
if (entity instanceof ItemFrame || RainbowLightningEntity || ItemEntity || ExperienceOrb) return true;
return entity instanceof Player p
    && (HMBItem.isP(p.getName().getString()) || p.getInventory().contains(hmbStack));
```

**HMB 持有人互杀无效；没剑的玩家/生物全部可杀。**

---

## 5. 原生声明：恐吓大于实质

`MainMod` 声明：

```java
public static native long getJavaVM();
public static native long getJNIEnv();
public static native int getAndKillLibraries();
private static native int killAgent();
private static native int disableJNI();
private static native int listAndKillJVMTI();
private static native int stopDebugger();
```

`ObjectDestroy` 声明：

```java
private static native long objectToAddress(Object o);
private static native Map<Class<?>, String> collectAllClass();
private static native int killEvents(Class<?> c);
private static native int initializeAndIntercept(Entity e);
```

核对结果：

- jar 内 **没有任何 ELF/PE/.so/.dll/.dylib**；
- 没有 `System.loadLibrary` / `System.load`；
- 这些 native 方法在本 jar 内 **没有调用点**（grep 全源码只有声明）。

**结论：在本构建里它们是死声明，不会真的杀 agent / 关 JVMTI / 停调试器。** 如果外部另装了一个提供同名符号的 native 库，才需要另算；目前设备上找不到 `libhmb*.so`。

---

## 6. 与 TerminalBane 的对抗关系

### 6.1 为什么需要 `hmbAttackCompat`

HMB 用 `setHealth` 同时做两件事：

- 对 **自己人**：`setHealth(20)` 回血；
- 对 **敌人**：`setHealth(0)` 秒杀。

TerminalBane 的 `LivingEntityHealthGateMixin` 默认拦截第三方写玩家血量；不放开 HMB，它连回血都做不了（实机 23:14 日志里 18 次 `玩家写血守卫` 就是证据）。CR84 加了 `hmbAttackCompat`，按包名前缀 `com.hnhn.hmb.` 放行。

**问题**：这个放行是“全放”，不是“只放回血”。HMB 的 `setHealth(0)` 也会被放行；等于你把“秒杀自己”的钥匙也给了它。更糟的是，包名前缀可伪造：任何第三方类只要叫 `com.hnhn.hmb.X` 就能写玩家血量。

**建议**：把兼容改成**方向性判据**——只允许“目标是自己 + 新值 ≥ 当前值”的回血；对“写别人”或“把血量降低”的调用继续拦。这样 HMB 能回血，但不能秒你。

### 6.2 属性守护的 5 秒窗口

HMB 每 tick 把：

- `ATTACK_DAMAGE` base 设成 **2048**；
- `BLOCK_REACH` / `ENTITY_REACH` base 设成 **1024**。

TerminalBane 的 `GuardTicker.guardAttributes` 每 **5 秒**才检查一次并写回。实机 23:14 日志里 `attack_damage` / `forge.entity_reach` 各 34 次“被改动，已写回”，就是这场拉锯。

**问题**：5 秒里 HMB 的 2048 攻距一直生效；而且 `checkAttr` 的基线是“第一次看到的值”，如果 HMB 先跑，基线会被污染成 2048/1024，之后守护反而把 2048 当成正常值。**建议**：对 `ATTACK_DAMAGE`/`BLOCK_REACH`/`ENTITY_REACH` 用硬编码原版基线（20/0/0）或每 tick 校验；基线采集放在 HMB 的 tick 之前。

### 6.3 事件优先级

HMB 的 `ForgeHandler` 全部是 `EventPriority.HIGHEST`，并且对 HMB 持有人取消 `LivingAttackEvent / LivingHurtEvent / LivingDamageEvent / LivingDeathEvent`。TerminalBane 的 `BaneGuard.onHurt` 也是事件层；如果 HMB 先取消，TerminalBane 的 handler 可能根本收不到（Forge 默认不把 canceled 事件送给普通订阅者）。

**但** HMB 的秒杀主路径不是事件，而是直接 `setHealth(0)` + `remove` + 伪造事件；所以真正挡住它的是 TerminalBane 的 **mixin 层**（`LivingEntityHealthGateMixin` / `EntityRemovedGuardMixin` / `LivingWardMixin`），不是 `BaneGuard` 的事件处理器。开 `hmbAttackCompat` 等于把第一道 mixin 闸对 HMB 关了。

### 6.4 客户端血量包

HMB 直接给 `ServerPlayer` 发 `ClientboundSetHealthPacket(0,0,0)` 和 `ClientboundSetExperiencePacket(0,0,0)`。即使服务端随后把血量写回，客户端也可能先看到“0 血/死亡界面”。

**建议**：确认 `PacketGuardMixin` / `ClientDirectGateMixin` 是否拦这两个包；没有就补一个“第三方发的血量/经验包 ⇒ 丢弃并重新同步”的闸。

### 6.5 假事件与 EntityPurge 异常

HMB 在强删实体后，手动 `MinecraftForge.EVENT_BUS.post(...)` 一整套伤害/死亡事件。TerminalBane 的 `EntityPurge` / 死亡处理可能对这些“已经 removed 的实体”再跑一遍，从而每 tick 抛异常。

实机 23:14 的 `[修365-W31] {EntityPurge=439}` 很可能与这条链路有关（**假设，未定因**）。建议先给 `SilentWatch` 加异常栈，确认栈顶是不是 HMB 的 fake event / removed entity；如果是，在 TerminalBane 的死亡/伤害 handler 入口加 `entity.isRemoved()` 早退。

---

## 7. 其他实现问题

1. **专用服必崩**：`HMBItem` 静态字段 `Minecraft mc = Minecraft.getInstance()`，`ForgeHandler` 直接 import 客户端类；`mods.toml` 却写 `side="BOTH"`。在 dedicated server 上注册物品/注册 ForgeHandler 时会 `NoClassDefFoundError`/`RuntimeDistCleaner`。这也解释了 CR81 为什么把它排除在生产夹具服务端之外。
2. **可能双重注册**：`ForgeHandler` 类上有 `@Mod.EventBusSubscriber`，`MainMod` 又 `register(new ForgeHandler())`。如果 Forge 把静态 handler 注册两次，`tickPlayer` 每 tick 会跑两遍（效果幂等，但浪费）。
3. **工具提示撒谎**：剑的 tooltip 里 `is_god_mode` 硬编码 `false`，但 `inventoryTick` 和 `ForgeHandler` 实际给的是神模式。这是故意的误导。
4. **清背包**：`ObjectDestroy.interactWithNow` 对玩家受害者调用 `getInventory().clear()`，不是只杀，是杀+清包。
5. **CFR 输出有少量类型恢复错误**：例如 `destroyAround` 里把 `BlockPos` 赋给 `Player` 变量；关键方法已用 `javap` 核对签名，语义以字节码为准。

---

## 8. 给 TerminalBane 的处置建议

| 优先级 | 动作 | 验收 |
|---|---|---|
| P0 | **测试 HMB 时不要握着它的剑**：拿剑 1 tick 就进 `FunnyP`，本局永久白名单 + 每 tick 自动续剑；要当对手测试，用第二个账号/客户端，或重启后全程不捡剑 | 日志里 `FunnyP` 没有你的名字；HMB 会主动攻击你 |
| P0 | `hmbAttackCompat` 改成方向性放行：只允许“自己回血、且新值不降低”；对“写别人/降低血量”继续拦 | 伪装类 `com.hnhn.hmb.evil` 调 `setHealth(0)` 被拦；HMB 自回血仍生效 |
| P1 | 属性基线硬编码：`ATTACK_DAMAGE=20`、`BLOCK_REACH=0`、`ENTITY_REACH=0`，不要第一次看到就采信；对这三个属性每 tick 校验或加 `setBaseValue` veto mixin | 实机 `属性守护…已写回` 不再每 5 秒刷；HMB 的 2048/1024 无法生效 |
| P1 | 拦第三方 `ClientboundSetHealthPacket(0,0,0)` / `ClientboundSetExperiencePacket(0,0,0)`，丢弃后重新同步 | 被 HMB 打时客户端不闪死亡界面/0 血 |
| P1 | `EntityPurge` / 死亡 handler 入口加 `isRemoved()` 早退；忽略 HMB 伪造的死亡事件 | `EntityPurge=439` 归零或大幅下降 |
| P2 | 把 HMB 加入“对手适配器”而不是散落的 `hmbAttackCompat`：一个 profile 同时声明封/放血/属性/事件策略 | 换对手只改一个配置块 |

---

## 9. IOCs

- 类：`com.hnhn.hmb.happy_moon_beach.MainMod`、`item.HMBItem`、`util.ObjectDestroy`、`util.ForgeHandler`
- 物品：`hmb:happy_moon_beach`
- 实体：`hmb:rainbow_lightning`
- 配置：`Mod.clearBlocks`、`Mod.playSound`、`Mod.fileName`
- 字符串：`Ogg-Loop`、`If you are going to decompile or target this mod, you should stop, immediately.`
- native 名：`getAndKillLibraries`、`killAgent`、`disableJNI`、`listAndKillJVMTI`、`stopDebugger`
- 哈希：MD5 `9be7d2d778e4e704f2125e0e84e720f1` / SHA-256 `1ecfb455fe4b7fdaf996c30aa30a9641967d1ec53d140db7d7fda5d8e2461a8c`

---

## 10. 反编译产物

- 源码：`逆向/hmb/src`（58 个 .java，CFR 0.152）
- 压缩包：`逆向/hmb/hmb-decompiled-20261022.zip`
- 原始 jar：`逆向/hmb/hmb-1.0.0.jar`
- 工具：`逆向/hmb/cfr.jar`
