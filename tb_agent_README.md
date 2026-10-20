# TerminalBane 硬拦截 Agent —— README（第28轮修17）

> 目标：把“反反制”从软拦截升级为 **JVM 级硬拦截** —— 对手 Mixin / 插件的任何反扑都动不了我们的修改。

## 一、它是什么

javaagent（JVMTI ClassFileLoadHook）。在**类被 JVM 真正定义之前**拿到最终字节码 ——
时机位于 ModLauncher / Mixin **所有 Java 层转换器之后**。所有改写发生在“最终版本”上，对手无法删除。

## 二、它做了什么

| 能力 | 说明 |
|---|---|
| **exit 吞灭** | 把对手类里的 `System.exit(I)V` / `Runtime.halt(I)V` / `Runtime.exit(I)V` 调用**原地替换**为 mod 域 `com.terminalbane.core.HookBridge` 的同名方法 —— 对手永远关不掉游戏 |
| **线程拦截** | 把对手类里的 `Thread.start()V` 调用替换为 `HookBridge.start(Thread)` —— 默认**阻止**对手创建的线程启动（可配置为“仅标记”） |
| **判定函数封印** | 把指定方法（isName/isDeath/isDead/isLifeLocked/isEntityFalling/haveDiexv/killEntity/killPlayer）的 Code **整体重写为“恒返回默认值”** —— 完全绕开对方逻辑 |
| **技术审计** | native 加载 / 进程执行 / Unsafe 反射 / 动态定义类 / 文件删除 / 系统属性写 / ClassLoader 设置等：转发 + 审计（严格模式可阻断） |

### 第28轮修5：`resolveGate` 闸门（重要）

被注入钩子 `HookBridge` 在 **mod jar** 里。对手类由 ModLauncher 的**不同层级**加载：

- **游戏层（GAME layer）类** → 能看到 mod jar → 正常做“调用点替换”；
- **服务层/引导层类**（如 pig2mod 自带 xform 服务 `kakiku.pig2mod.xform.*`，在游戏层建立**之前**加载）
  → **看不到** mod jar → 若强行替换调用点，运行到那一行必崩 `NoClassDefFoundError`
  （第28轮修3 实测踩中：11:08 游戏启动即闪退）。

**修5 = 改写前先用目标类自己的加载器探一次 `HookBridge` 能不能解析：**

- 能 → 照旧替换；
- 不能 → **只做方法封印、跳过全部“调用点替换”**，并写一条
  `调用点替换已跳过：<类> xN（该类加载器看不到 HookBridge —— 服务层/引导层类，跳掉防崩）` 日志。

> 配置项：`resolveGate=true`（默认开，不建议关）。


### 封印系统要点（第28轮修13~17，实战总结）

- 两种封印：`sealMethods`（**按方法名**，全前缀库生效）与 `sealTargets`（**`类#方法` 精确封印**，更安全）。
- ⚠️ **通用方法名（如 `createInstance` / `setAllReturn` / `render`）必须用 `sealTargets`**，否则会打到对手合法的同名工具/命令方法，把它的 mod 加载打崩。
- ⚠️ **不要“整类封印”会做流式构造的类**（构造函数里调自己的方法→返回 null→NPE）。
- ⚠️ **隐藏实例（hidden class）两条通道**：物品走 `HiddenClassLoader.createInstance`（**不能碰**）；工具类走 `HiddenInstanceFactory.create`（内部失败会 `fallback()` 成真类实例 → 可封 `tryNativeHidden/tryJavaHidden` 逼它退回真类）。
- 修复后务必跑全 jar 封印审计（`ScanAllYA.java`）+ 单测（`build.sh`），并看 `FCL/log/latest_game.log` 与 `crash-reports/`。

## 三、文件位置（设备端）

| 用途 | 路径 |
|---|---|
| agent jar | `/storage/emulated/0/FCL/terminalbane-agent.jar`（md5 `e7102dae0a9ed974f0e71350c5740bfe`） |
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

1. `===== TerminalBane 硬拦截 agent 启动（第28轮修5·HookBridge闸门） =====` + `resolveGate=true`；
2. 游戏层对手类：`已改写：…`、`方法封印：…`；
3. 服务层类（pig2mod xform 等）：`调用点替换已跳过：…`（正常，说明闸门生效）；
4. 运行时事件：`[HOOK] 已吞掉 System.exit…` / `线程拦截…`（也同步到游戏内【事件】页）；
5. 剑 `.disabled` 时：只有一行 `未检测到「终端断罪」mod … agent 静默`（修4）。

## 六、怎么关 / 回滚

- 软关：配置文件 `enabled=false`（重启生效）；
- 剑不在场：agent 自动静默（修4）；
- 硬关：删掉 FCL「JVM 参数」里的 `-javaagent:` 行；
- 所有行为只影响“对手前缀命中”的类；对正常 mod / MC 本体零改动。

## 七、源码与重建

- 源码：`/root/projects/tb_agent`（`build.sh` 一键构建+自测）
- 源码备份：`/sdcard/Download/tb_agent_src.zip`（本轮更新）
- 自测记录（修5）：单测 20 项全绿（含“可见/盲加载器”双场景）+ 真实对手 jar 184 类 0 异常
  + 盲加载器模拟 11 处跳过、0 残留 HookBridge 引用 + javap 0 失败
- 关键实现：`BytecodeEditor.java`（自研零依赖类文件修改器）、`BaneTransformer.java`（前缀命中才处理 + 修5 可解析闸门）、mod 侧 `com.terminalbane.core.HookBridge`

[EXIT=0]
