# 事故：2026-10-12 22:18 启动即崩（装了未 reobf 的 dev jar）

## 一、现象
```
Description: Mod loading error has occurred
java.lang.Exception: Mod Loading has failed
Caused by: java.lang.NoSuchFieldError: CREATIVE_MODE_TAB
	at com.terminalbane.TerminalBaneMod.<clinit>(TerminalBaneMod.java:55)
Crash report: crash-reports/crash-2026-10-12_22.18.11-fml.txt
```
（日志里还有 `Cowardly refusing to send event … to a broken mod state` —— 那是我方 mod 的 `<clinit>` 先崩，
Forge 之后拒绝再给"损坏的 mod 状态"发事件，属连锁现象，不是第二因。）

## 二、根因（我的操作错误）
`TerminalBaneMod.java:55` 是 `DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MODID)`。
- **运行时**（Forge 1.20.1/SRG）该字段叫 `f_279569_`；
- 我装上去的那个 jar 里是 **mojmap 开发名** `CREATIVE_MODE_TAB` ⇒ 运行时找不到 ⇒ `NoSuchFieldError`。

逐字节对比两个产物：

| 文件 | `TerminalBaneMod.class` 里的字段名 | 大小 |
|---|---|---|
| `build-mod/build/libs/terminalbane-1.0.0.jar`（**我误装的**） | `Registries.CREATIVE_MODE_TAB`（dev） | 2,357,876 |
| `build-mod/build/reobfJar/output.jar`（**正确产物**） | `Registries.f_279569_`（运行时） | 2,362,155 |

**为什么会拿错**：2026-10-12 那一轮构建被我中断过（job 中断），`build/libs` 里留下的是**dev jar**，
而 `构建/build-mod.sh` 原本固定从 `build/libs` 取产物 ⇒ 我把 dev jar 一路 export→cp 装到了设备上。

## 三、修法
1. **立即**：改装 `build/reobfJar/output.jar`（现装机 `787447802d4f0893b83e872be4be8a61`，2,362,155 B）；
   回滚点 `mods/terminalbane-1.0.0.jar.pre626cs15`（= 那个坏的 dev jar，别再装回去）。
2. **永久**：`构建/build-mod.sh` 增加
   - 产物优先取 `build/reobfJar/output.jar`（比 `build/libs` 新时）；
   - **reobf 字节校验**：产物里必须出现 `f_279569_` 且**不得**出现 `CREATIVE_MODE_TAB`，
     否则打印 ❌ 并 `exit 1`（**拒绝发 dev jar**）。

## 四、教训（与项目里其它"静默错件"同族）
"构建产物路径"本身也需要**断言**，不能假设它就是可装机的那份。
自检/脚本里已经有很多"让事实可见"的闸门，这条补齐了**交付物本身**的那一道。

---

# 事故 2：2026-10-13 08:37 启动崩（关掉点名范围限制 ⇒ agent 改写原版宿主 ⇒ LinkageError）

## 现象
```
java.lang.LinkageError: loader 'TRANSFORMER' @32256e68 attempted duplicate abstract class definition
  for net.minecraft.world.entity.LivingEntity
  at net.minecraft.core.registries.BuiltInRegistries.forge
  at net.minecraft.core.registries.BuiltInRegistries.<clinit>(BuiltInRegistries.java:121)
  at net.minecraft.server.Bootstrap.m_135870_(Bootstrap.java:43)
  at net.minecraft.client.main.Main.lambda$main$0(Main.java:151)
```
会话文件记为 `CLEAN_EXIT` + `type=JAVA_SHUTDOWN`（是 Java 层崩了自退，不是被杀）。

## 根因（我的配置改动）
崩溃前 1 秒 agent 日志：
```
[修626-P 前缀封印] net.minecraft.world.entity.LivingEntity 封 2 个注入 handler ⇒ [前缀:yukari$* …]
```
我把 `onlyDrillScope` 从 true 改成 **false**（想"取消点名范围限制，让开关对所有对象生效"），
于是 `drillCovers()`/`drillCoversBytes()` **对一切类返回 true**（含原版宿主）
⇒ 前缀封印去重写 `LivingEntity` 字节 ⇒ 与 Mixin/Forge 的类定义撞车 ⇒ 启动崩。

## 修法（CS45：给"放宽"加安全轨）
- `drillCovers(String)`：`!onlyDrillScope` 时**只对第三方放行**；原版宿主（`net.minecraft.*`/`com.mojang.*`/`net.minecraftforge.*`）**仍必须显式点名**；
- `drillCoversBytes(byte[])`：字节判据**不放宽**（仍要求字节里出现点名的对手包名痕迹）；
- 理由与事故一并写进代码注释，防止后人再踩。

## 教训
"把关卡放宽"不等于"把开关变成可配"——**放宽的边界必须显式写出来**，
否则一个 boolean 就能让变换器去动原版类，代价是启动崩。

---

# 事故 3：2026-10-13 08:37 / 16:53 / 18:05 反复启动崩（同一根因：**原版宿主被封印**）

## 现象（两次都一样）
```
java.lang.LinkageError: loader 'TRANSFORMER' attempted duplicate abstract class definition
  for net.minecraft.world.entity.LivingEntity
  at net.minecraftforge.registries.GameData.init(GameData.java:107)
  at ... BuiltInRegistries.<clinit> → Bootstrap.m_135870_ → Main
```
崩前 1 秒 agent 日志：`[修626-P 前缀封印] net.minecraft.world.entity.LivingEntity 封 2 个注入 handler`。

## 根因链（完整）
1. `onlyDrillScope=false`（我上一轮为"让开关对所有对象生效"而关掉）⇒ `drillCovers` 放宽；
2. `InjectReverse.learn()` 里判据是 **`hostSlash.startsWith("net/minecraft/") || cfg.drillCovers(...)`**
   ——**原版宿主一律算 host**，与范围开关无关（我第一版安全轨只改了 `drillCovers`，所以没拦住）；
3. 学到 `yukari$*` 后 `cfg.sealMethods.add(rule)`；
4. `sealHost626p() = 存在以 * 结尾的规则 && VANILLA_WATCH.contains(className)` ⇒ `LivingEntity` 命中；
5. agent 去改写原版宿主字节 ⇒ 与 Mixin/Forge 的类定义撞车 ⇒ `LinkageError` ⇒ 启动崩。

## 修法（CS46：封原版宿主改为**必须显式开启**）
- 新增 `vanillaHostSeal`（**默认 false**）：`sealHost626p()` 必须先过它；
- `InjectReverse.learn()`：原版宿主默认**不学规则、只记账**；除非开 `vanillaHostSeal`
  或该类被**显式点名**（`sealClasses`/`sealTargets`，新增 `AgentConfig.isExplicitlyNamed()` 判据）；
- 设备配置已写入 `vanillaHostSeal=false`；旧版 CS45 的 `drillCovers` 安全轨保留（放宽只对第三方生效）。

## 教训
"原版宿主"这类**共享类**（Mixin/Forge/我们三方都在改）不能靠"学到就封"的启发式去碰——
必须**显式点名**。启发式只能用于第三方的、独立的类。
