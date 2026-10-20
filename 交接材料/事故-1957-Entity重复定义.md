# 事故记录：2026-10-12 19:56–19:57 启动即崩（Entity 重复定义）

## 一、现象（原文）

FCL 启动日志 `FCL/log/latest_game.log`：

```
OpenJDK exited with code : 1
Caused by: java.lang.RuntimeException: java.lang.LinkageError: loader 'TRANSFORMER' @43471a7e
  attempted duplicate abstract class definition for net.minecraft.world.entity.Entity.
  (net.minecraft.world.entity.Entity is in module minecraft@1.20.1 of loader 'TRANSFORMER' @43471a7e, parent loader 'bootstrap')
	at java.base/java.lang.ClassLoader.defineClass1(Native Method)
	at cpw.mods.securejarhandler/cpw.mods.cl.ModuleClassLoader.readerToClass(ModuleClassLoader.java:119)
	at … ModuleClassLoader.findClass/loadClass
	at TRANSFORMER/forge@47.4.20/net.minecraftforge.registries.GameData.init(GameData.java:107)
	at …/GameData.<clinit>(GameData.java:93)
	at …/BuiltInRegistries.forge → <clinit> → net.minecraft.server.Bootstrap.m_135870_ → Main.main
栈顶：mio.Wrapper.main(Wrapper.java:21) → ModLauncher → CommonLaunchHandler.runTarget
```

- 崩在 **Forge 引导早期**（`GameData.init` 第一次加载 `Entity`），**远早于任何 mod 逻辑**。
- `FCL/log/latest_game.log` 在本次之前**没有**出现过该错误（`latest_game.log.bak`（8-4）与 `log/latest.log` 均为 0 次）。
- 本局 agent 日志只有启动段（`19:56:37`–`19:56:46`），无异常行；`hb.txt` 尾部为
  `SHUTDOWN … type=JAVA_SHUTDOWN（JVM shutdown hook 已跑 ⇒ 自退/被要求退出，不是被杀）`，uptime≈24s。
- 同一时段有**两次** agent 启动（`19:56:03` «966c»、`19:56:37` «731e»）⇒ 用户重开过一次。

## 二、崩溃当时设备上的东西（已全部回滚）

| 件 | 崩溃时 | 说明 |
|---|---|---|
| agent jar | `476a48fe…`（708,329 B，修626-CS6＝加调用点命中计数） | 19:54 装机 |
| agent 配置 | `eaf5b0d3…`（修626-CS5：`mixinGuardOnlyDrill=false`） | 19:47 装机 |
| mod jar | `eb8f7f8a…`（与上一局 94f08d17 同源码，仅打包差异不可复现） | 19:54 随 agent 一起装 |

## 三、离线复现与结论（**CS5 不是已证实的元凶**）

`tests/TestMixinHostSeal.java`：给真实 `net/minecraft/world/entity/Entity.class` 注入一个
`yukari$preventSetPosRaw(...CallbackInfo)V` handler，然后用**设备当前配置**变换：

```
mixinGuardOnlyDrill=true  ⇒ 已改写 121838B｜封印前校验：查+1/否+0
mixinGuardOnlyDrill=false ⇒ 已改写 121838B｜封印前校验：查+1/否+0
```

⇒ **两种设置下 `Entity` 都会被改写、都会走 `PreSealVerify`（它会在隔离加载器里再定义一份该类）**，
所以"CS5 让原版宿主类从不动变成动"这个假设**不成立**（配置里 `sealMethods=yukari$*` 本来就会命中它）。

补充排除项：
- `defineGuard` 的三条 `defineClass` 规则是**拦**（`HookBridge.tbDefineClass` 直接 `return null`，不定义类）
  ⇒ 不可能造成"重复定义"。
- `BytecodeEditor` 每次 `process()` 都 `new`，字段全是实例级 `final` ⇒ 不是共享字节缓冲串类。
- 修626-CS6 只加计数器，无行为改动。

**仍存疑的三条**（下一步按顺序排除）：
1. `PreSealVerify` 在 ModLauncher 正在定义 `Entity` 的当口做"再定义"⇒ 重入竞态（本测试只能证明它被调用，不能证明竞态）；
2. 另外三个 javaagent（启动参数审计：`cacio-agent.jar` / `MioLibPatcher.jar`（栈顶就是 `mio.Wrapper`）/ `authlib-injector.jar`）；
3. 偶发竞态/flake（本局前无同型记录，样本只有 1 次）。

## 四、已做的处置（回滚到 19:30 那套"能进世界"的组合）

| 件 | 回滚到 | md5 |
|---|---|---|
| `FCL/terminalbane-agent.jar` | `.pre626cs6` | `e8c4a6c41a853b8259ce66771c4816cd`（19:23/19:30 两局都进到世界） |
| `FCL/terminalbane-agent.properties` | `.pre626cs5`（修626-CS4 状态，`mixinGuardOnlyDrill=true`） | `55c702e61fae60907368dab1694971a1` |
| mod jar | 未动（同源码） | `eb8f7f8a…` |

## 五、下一步（需要用户配合：各点一次启动）

1. **先按回滚态启动一次**：能进世界 ⇒ CS5/CS6 至少是触发条件之一，我会**一次只加一个**重开验证；
   仍旧崩 ⇒ 与 CS5/CS6 无关，走第 2 步。
2. **决定性 A/B（完全旁观）**：放一个标记文件让两侧全进安全模式
   （`touch /storage/emulated/0/FCL/terminalbane-safemode.txt`，agent 不装 transformer、mod 跳过全部 mixin）。
   - 安全模式能进 ⇒ 问题在"我们干预"这一侧，再用二分法定位到具体键/类；
   - 安全模式仍崩 ⇒ 问题在另外三个 javaagent 或整合包本身，与我们无关（那时把该日志给 FCL/对手侧排查）。
3. 无论哪种结果，**先不要再改配置**，免得多个变量混在一起。

证据文件已存档：`运行取证/crash-1957-launcher.log`、`运行取证/game-1957.log`。
