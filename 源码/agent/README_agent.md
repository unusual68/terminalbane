# TerminalBane 硬拦截 Agent —— README（第28轮修18）

> 目标：把“反反制”从软拦截升级为 **JVM 级硬拦截** —— 对手 Mixin / 插件的任何反扑都动不了我们的修改。

## 一、它是什么

javaagent（JVMTI ClassFileLoadHook）。在**类被 JVM 真正定义之前**拿到最终字节码 ——
时机位于 ModLauncher / Mixin **所有 Java 层转换器之后**。所有改写发生在“最终版本”上，对手无法删除。

## 二、它做了什么

| 能力 | 说明 |
|---|---|
| **exit 吞灭** | 把对手类里的 `System.exit(I)V` / `Runtime.halt(I)V` / `Runtime.exit(I)V` 调用**原地替换**为 mod 域 `com.terminalbane.core.HookBridge` 的同名方法 —— 对手永远关不掉游戏 |
| **线程拦截** | 把对手类里的 `Thread.start()V` 调用替换为 `HookBridge.start(Thread)` —— 默认**阻止**对手创建的线程启动（可配置为“仅标记”） |
| **判定函数封印** | 把指定方法（isName/isDeath/isDead/isLifeLocked/isEntityFalling/killEntity/killPlayer）的 Code **整体重写为“恒返回默认值”** —— 完全绕开对方逻辑 |
| **技术审计** | native 加载 / 进程执行 / Unsafe 反射 / 动态定义类 / 文件删除 / 系统属性写 / ClassLoader 设置等：转发 + 审计（严格模式可阻断） |

### 第28轮修5：`resolveGate` 闸门（重要）

被注入钩子 `HookBridge` 在 **mod jar** 里。对手类由 ModLauncher 的**不同层级**加载：

- **游戏层（GAME layer）类** → 能看到 mod jar → 正常做“调用点替换”；
- **服务层/引导层类**（例如某些模组自带的 xform 服务 `com.example.othermod.xform.*`，在游戏层建立**之前**加载）
  → **看不到** mod jar → 若强行替换调用点，运行到那一行必崩 `NoClassDefFoundError`
  （第28轮修3 实测踩中：11:08 游戏启动即闪退）。

**修5 = 改写前先用目标类自己的加载器探一次 `HookBridge` 能不能解析：**

- 能 → 照旧替换；
- 不能 → **只做方法封印、跳过全部“调用点替换”**，并写一条
  `调用点替换已跳过：<类> xN（该类加载器看不到 HookBridge —— 服务层/引导层类，跳掉防崩）` 日志。

> 配置项：`resolveGate=true`（默认开，不建议关）。


### 第28轮修18：调用点修复 `callFixes`（原版类也管）

有些招**不写在自己的类里，而是被注入进原版类** —— 修17 那种「按对手前缀封印」永远够不着。
19:08 的崩溃就是这么来的：外部模组把覆盖层的调用（`OverlayRenderer.init/loadImage/setOpacity/setPosition`）
送进了**原版 `net.minecraft.world.item.ItemStack#m_41666_`**，安卓上没有它的 native 库 →
`UnsatisfiedLinkError: OverlayRenderer.loadImage` 一进世界就闪退。

**修18 = agent 新增 `callFixes`（调用点修复）能力，可作用于任意类（含 `net/minecraft/…`）**：

```
# 语法：<类过滤>#<owner>|<方法>|<描述>=<动作>；多条用 ~ 分隔
#   类过滤：逗号分隔子串 或 * ；owner 子串匹配（大小写不敏感）；方法/描述 精确匹配或 *
#   动作：NEUTER（原地哑火） 或  新owner|新方法|新描述（等长替换）
callFixes=*#com/example/othermod/api/OverlayRenderer|*|*=NEUTER
```

> 以上仅演示语法；默认配置中 `callFixes`、`sealClasses`、`drillTargets`、`neverTouch`、`allyMods` 均为空。
> 不要按具体第三方 Mod 的包名/类名/方法名预置规则；只应使用通用结构规则或用户自行确认的通用示例。

- **NEUTER（推荐）**：把那条 invoke 指令**原地换成等长的“堆栈等价”字节码**，这次调用**根本不会发生**，
  但操作数栈效果与原来一致（所以 `StackMapTable` 不用重算、**也不需要 HookBridge**，用在原版类上绝对安全）：
  弹出全部实参（含 invokevirtual 的 receiver，必要时 `pop2` 合并两个 1 槽值）→ 有返回值就压一个同类型零值 → `nop` 补满 3 字节。
  - `(Ljava/lang/String;)Z` → `pop; iconst_0; nop`
  - `(F)V` → `pop; nop; nop` ；`(FFFF)V` → `pop2; pop2; nop` ；`()Z` → `iconst_0; nop; nop`
  - 实参槽位 > 4（3 字节塞不下）时放弃并写 `调用点哑火失败…` 日志（不会误改）
- **等长替换**：`owner|方法|描述=新owner|新方法|新描述`，例：把 `loadImage` 换成 `java/lang/Boolean.parseBoolean`
  （描述符必须一致）。
- **性能**：规则带 owner 字面量时，先用**类字节廉价字符串预筛**（ASCII、忽略大小写）——
  绝大多数类在这里就被排除，开销≈0。
- **日志**：命中时写 `调用点修复：<类> : <owner>.<方法>|哑火 xN`。
- **调试**：`dumpClasses=net/minecraft/world/item/ItemStack` + `dumpDir=…` 会把该类改写前/后的字节码落盘
  （`<类>.in.class` / `.out.class`），排查“到底哪来的坏调用”时非常有用；平时留空。
- **安全阀（很重要）**：**只有真正命中对手前缀的类**才会做封印 / exit-守卫 / 线程-守卫 / 技术审计替换；
  仅靠调用点规则命中的“非对手类”（例如原版 `ItemStack`）走**轻量视图**（`callFixOnlyView()`）——
  只做调用点修复，绝不封印它的任何方法、也不改它的其它调用。（单测有专项：非对手类里的 `isName()` 不会被封。）

### 封印系统要点（第28轮修13~18，实战总结）

- 两种封印：`sealMethods`（**按方法名**，全前缀库生效）与 `sealTargets`（**`类#方法` 精确封印**，更安全）。
- ⚠️ **通用方法名（如 `createInstance` / `setAllReturn` / `render`）必须用 `sealTargets`**，否则会打到对手合法的同名工具/命令方法，把它的 mod 加载打崩。
- ⚠️ **不要“整类封印”会做流式构造的类**（构造函数里调自己的方法→返回 null→NPE）。
- ⚠️ **隐藏实例（hidden class）两条通道**：物品走 `HiddenClassLoader.createInstance`（**不能碰**）；工具类走 `HiddenInstanceFactory.create`（内部失败会 `fallback()` 成真类实例 → 可封 `tryNativeHidden/tryJavaHidden` 逼它退回真类）。
- 修复后务必跑全 jar 封印审计（`ScanAllYA.java`）+ 单测（`build.sh`），并看 `FCL/log/latest_game.log` 与 `crash-reports/`。

## 三、文件位置（设备端）

| 用途 | 路径 |
|---|---|
| agent jar | `/storage/emulated/0/FCL/terminalbane-agent.jar`（md5 `9f15a30635910ab8546f9e36ea039f77`，第28轮修18） |
| 配置 | `/storage/emulated/0/FCL/terminalbane-agent.properties`（改完重启生效） |
| 日志 | `/storage/emulated/0/FCL/terminalbane-agent.log` |
| 启动参数 | FCL「JVM 参数」里的 `-javaagent:/storage/emulated/0/FCL/terminalbane-agent.jar`（版本 json 通道不生效、已弃用） |

## 四、怎么启用的

FCL → 版本设置 →「JVM 参数」框内加入：

```
-javaagent:/storage/emulated/0/FCL/terminalbane-agent.jar
```

（版本 json 的 `arguments.jvm[0]` 里留着无害，但 FCL 不读它。）

## 五、怎么验证

启动游戏后看 `/storage/emulated/0/FCL/terminalbane-agent.log`：

1. `===== TerminalBane 硬拦截 agent 启动（第28轮修18·调用点修复） =====` + `resolveGate=true` + `调用点修复规则[0/1]：…`;
2. 游戏层对手类：`已改写：…`、`方法封印：…`；
3. **原版类命中调用点修复**：`调用点修复：net.minecraft.world.item.ItemStack : com/example/othermod/api/OverlayRenderer.loadImage|哑火 xN`
   （这证明调用点规则命中了示例目标；可用 `dumpClasses` 落盘进一步核对）；
4. 服务层类（例如 `com.example.othermod.xform.*`）：`调用点替换已跳过：…`（正常，说明闸门生效）；
5. 运行时事件：`[HOOK] 已吞掉 System.exit…` / `线程拦截…`（也同步到游戏内【事件】页）；
6. 剑 `.disabled` 时：只有一行 `未检测到「终端断罪」mod … agent 静默`（修4）。

## 六、怎么关 / 回滚

- 软关：配置文件 `enabled=false`（重启生效）；
- 剑不在场：agent 自动静默（修4）；
- 硬关：删掉 FCL「JVM 参数」里的 `-javaagent:` 行；
- 所有行为只影响“对手前缀命中”的类；对正常 mod / MC 本体零改动。

## 七、源码与重建

- 源码：`/root/projects/tb_agent`（`build.sh` 一键构建+自测）
- 源码备份：`/sdcard/Download/tb_agent_src.zip`（md5 `1758a240ec91793fc420d7ed2bf1f26d`，34 文件，第28轮修18）
- 自测记录（修18）：单测全绿（含 6 项 `neuterBytes` 字节级断言 + “任意类/原版类”调用点哑火的**运行时**验证：
  boom() 返回0、loadImage/setOpacity 实际调用次数 0、4 float 实参栈平衡、无关调用原样、
  **安全阀：非对手类不被封印**）+ 外部模组全量审计 3105 类、调用点修复命中 6 类
  （ItemDx2dDead / ItemDx3dDead / VanillaEvent / EnvironmentDetector / dx2d·dx3d OverlayRenderer 自身）、
  被改写 107 类、0 异常（工具：`java -cp build/classes ScanCallFixes`）
- 关键实现：`BytecodeEditor.java`（自研零依赖类文件修改器）、`CallFix.java`（第28轮修18 调用点修复规则）、
  `BaneTransformer.java`（前缀命中 + 修18 调用点规则命中 + 修5 可解析闸门）、mod 侧 `com.terminalbane.core.HookBridge`
