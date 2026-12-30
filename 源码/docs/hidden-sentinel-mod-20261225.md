# mod 侧隐藏哨兵（ASM 随机名隐藏 Runnable + 隐藏 nonce/证明 + 独立驱动 GuardTicker）实现说明（2026-12-25）

> 任务：task-5（hidden-sentinel-mod）。范围：只改 mod 侧 `mod/mod_src/com/terminalbane/core/HiddenSentinel.java`（新增）、
> `core/HiddenSentinelBridge.java`（新增）、`core/GuardPulse.java`、`TerminalBaneMod.java` 与本说明；
> 未改 agent/、AllReturn*、BaneSwordItem、ClientDeathFx、BaneConfig、mixin 配置、配置/设备文件；未部署、未跑完整 Gradle、未重启 FCL。
> Lead 统一构建/装机。

## 一、设计总览

本轮用户问「我方还能用隐藏类干什么、能不能用隐藏类保护 mod」，并要求「把能用的隐藏类都做了」。
本任务是 mod 侧第一层：**运行时 ASM 生成、随机类名、隐藏定义的 Runnable 回调/看门狗**，由隐藏类自己
（独立 daemon 线程）驱动我方可见的保护入口，并持有隐藏 nonce/证明。

分三层，职责不混：

1. **隐藏哨兵（本任务）**：`HiddenSentinel`（可见 starter）在启动时用 ASM 在内存生成一个隐藏
   `Runnable`（随机类名 `com/terminalbane/core/TbGs<8位hex>`），用 `MethodHandles.Lookup.defineHiddenClass`
   定义；隐藏线程每 ~1s 调 `HiddenSentinelBridge.beat(nonce)`。心跳/驱动/证明进 GuardPulse 6/6 自证行。
2. **可见保护逻辑（不动）**：GuardTicker 及其各项 guard 仍在可见类里；隐藏线程只在 GuardTicker
   心跳停摆（`lastTickMs` 超过 1500ms 未推进）时，反射调用 `GuardTicker.tickFromAgent()` 兜底驱动一次
   （它内部用 `server.execute` 把 tick 调度回服务端线程）。
3. **agent 侧隐藏自救核心（task-4，另一成员负责）**：HiddenSelfCore/HiddenSelfGuard 加密隐藏类负责
   检查/重挂被摘的 transformer（主外壳/RetransformBridge/血闸/capture）。本任务**不做** agent 重挂，
   也不调用 `AgentBridge.pulseAgent()`（线程安全与主线程约束不确定，留给 agent 隐藏自救核心）。

即：**隐藏类 = 不可按名扫描/不可走 CFLH/标准 JVMTI 不可重转换的独立心跳与驱动源 + nonce 证明**；
具体保护策略不塞进隐藏类，保持可维护性。

## 二、ASM 生成与隐藏定义

### 2.1 生成（`HiddenSentinel.generateClassBytes(internalName, nonce)`，包内可见 static）

- classfile：`V1_8`（major 52）；flags `ACC_PUBLIC | ACC_FINAL | ACC_SUPER`；
  `extends java/lang/Object implements java/lang/Runnable`；内部名 `com/terminalbane/core/TbGs<8位hex>`。
- 成员：
  - `public static final long NONCE`（ConstantValue 属性；只作隐藏 nonce 锚点）；
  - `<init>()V`：`aload_0; invokespecial Object.<init>; return`；
  - `public static long proof(long challenge)`：`((challenge ^ NONCE) * 0x9E3779B97F4A7C15L) ^ NONCE`
    （全部用 LDC 常量，**不读静态字段**，规避自引用风险）；
  - `public void run()`：

```
while (true) {
    try { Thread.sleep(1000L); HiddenSentinelBridge.beat(NONCE); }
    catch (InterruptedException e) { return; }
    catch (Throwable t) { /* 继续 */ }
}
```

    （nonce 用 LDC 常量传给 `beat(J)V`）。
- 栈图：`new ClassWriter(COMPUTE_FRAMES | COMPUTE_MAXS)`，匿名子类覆盖
  `getCommonSuperClass` 恒返回 `java/lang/Object`（生成期不加载类，不碰 MC/Forge）。
- `javap -v` 实测（见 `六）：Exception table 两条（InterruptedException 在前、Throwable 在后），
  StackMapTable 3 条（loop、catch InterruptedException、catch Throwable），字节码 576 B。

### 2.2 定义（`HiddenSentinel.startOnce()`，幂等；TerminalBaneMod 构造函数调用）

1. `nextNonce()`：`SecureRandom.nextLong()`，跳过 0（0 被桥保留为「未武装」）；
2. `nextInternalName()`：`TbGs + String.format(Locale.ROOT, "%08x", RNG.nextInt())`，同 JVM 内
   `USED_NAMES` 去重（32 次随机 + nanoTime 兜底）；
3. 反射 `MethodHandles.Lookup.class.getMethod("defineHiddenClass", byte[].class, boolean.class,
   Lookup$ClassOption[].class)`，用 `HiddenSentinel` 自己的 `MethodHandles.lookup()`（同包）；
   options 传**空数组**（默认弱隐藏；强引用由 starter 的 volatile 字段持有），initialize=true；
4. 反射 `Lookup.lookupClass()` 拿隐藏类；反射 `Class.isHidden()` 记录结果（校验并进自证行）；
5. `getDeclaredConstructor().newInstance()` 得实例（`setAccessible(true)` 失败也继续）；
6. 线程：`new Thread((Runnable) inst, "pool-" + (2..9) + "-thread-1")`，daemon、`Thread.MIN_PRIORITY`，
   contextClassLoader 设为 starter 的类加载器；**低调通用名**（与常见线程池同形，ThirdPartyThreadWatch
   的 KNOWN_THREAD_HINT 也含 `pool-`/`Thread-`，不会被它记成第三方线程；不伪装 Reference Handler /
   Finalizer 等关键线程）；
7. **先** `HiddenSentinelBridge.setNonce(n)` **再** `thread.start()`；starter 保存
   `hiddenClass / instance / thread / nonce / expectedProof / proofMethod` 强引用；
8. `proofOk()` 首次证明并缓存；INFO 打一行「隐藏哨兵已启动：隐藏类=… isHidden=true 线程=pool-x-thread-1 … proof=OK」。
9. 整个 `startOnce` 用 `AtomicBoolean STARTED` 幂等（CAS）；任何 Throwable 只 `SilentWatch.note("hiddenSentinel#start", t)`
   并置 `failed/failReason`（后续调用直接 return，不重试、不影响 mod 启动）。

> 客户端/服务端同一 JVM 只跑一次（构造函数双端执行 + CAS）。

## 三、nonce 与 proof

- 隐藏字节内嵌随机 64 位 nonce（`NONCE` 字段 + proof/run 的 LDC 常量）；starter 用同一 nonce 保存
  `expectedProof = mixProof(nonce, nonce)`。
- `HiddenSentinel.proofOk()`：反射调用隐藏类 `proof(nonce)`（缓存 `Method`），与 `expectedProof` 比对；
  失败返回 false 不抛。`line()` 里**最多每 30s** 复核一次（`PROOF_RECHECK_MS=30000`），其余只读缓存。
- `HiddenSentinelBridge.beat(long nonce)`：先校验 `expectedNonce`（0=未武装 ⇒ 拒绝）；不匹配 ⇒
  `MISMATCH++`，**不记心跳、不驱动**；匹配 ⇒ `BEATS++`、`lastBeatMs=TrustedClock.monoMillis()`、
  再 `maybeDrive(now)`。
- nonce/心跳/驱动/异常全部用 `AtomicLong`；桥失败全部 catch 并 `SilentWatch.count`，不外抛给隐藏线程。

## 四、GuardTicker 独立驱动（HiddenSentinelBridge.maybeDrive）

**为什么全反射**：桥会在 mod 构造期（第一次 beat 在 1s 后）被隐藏线程调用，彼时世界/服务端往往未建好；
若在字节码里直接引用 GuardTicker，类验证期就会加载 GuardTicker → 其字段/方法签名引用
`MinecraftServer/ServerPlayer/GameRules` 等，可能提前触发 MC 类加载。因此：

- 不 import 任何 `net.minecraft*`、不直接引用 GuardTicker；只按字符串 `Class.forName`：
  - `net.minecraftforge.server.ServerLifecycleHooks` → `getCurrentServer()`；
  - `com.terminalbane.core.GuardTicker` → `getField("lastTickMs")`、`getMethod("tickFromAgent")`；
- **只有 `ServerLifecycleHooks.getCurrentServer() != null` 之后**才解析 GuardTicker。

**驱动条件**（`TrustedClock.monoMillis()` 单调钟，与 GuardTicker.lastTickMs 同源）：

1. `server != null`（未进世界/纯远程客户端 ⇒ 不碰 GuardTicker）；
2. `GuardTicker.lastTickMs > 0`（GuardTicker 至少正常 tick 过一次）；
3. `now - lastTickMs > 1500ms`（停摆；正常每 tick 刷新时不会触发，不抢跑、不重复 tick）；
4. 内部节流：`now - lastDriveCheckMs >= 1000ms` 才检查（隐藏线程本身 ~1s 一次 beat ⇒ 每 ~1s 最多驱动一次）；
5. 满足则反射 `GuardTicker.tickFromAgent()`，`DRIVES++`、`lastDriveMs=now`。

**失败处理**：反射解析 `ClassNotFoundException`（夹具/裁剪环境）静默置 missing 不重试；
`NoSuchFieldException/NoSuchMethodException` 视为结构不符置 missing 并 `ERRORS++`；其它 Throwable
不永久禁用、60s 节流后重试；`tickFromAgent` 抛异常时 `ERRORS++`、无 `DRIVES`，心跳照记，不外抛。
`server.execute` 排队任务的实际执行（`AGENT_DRIVEN`）仍由服务端线程完成，与 agent TickWatchdog 同路。

**与既有 agent 双驱动的关系**：agent TickWatchdog 每 20s 轮询、连续 2 轮（≈40s）不变才驱动一次，且依赖
agent 存活；本隐藏哨兵是 mod 内独立第二条腿，1.5s 停摆阈值、~1s 节流，二者可并存（都不依赖 Forge 事件）。
驱动次数/实际执行可在 GuardPulse 交叉核对：本行 `驱动M`（DRIVES，已发起） vs 1/6 行「代理驱动=」
（GuardTicker.AGENT_DRIVEN，真正在服务端线程执行并进入 tick 的次数）。

**没有做的兜底**：不调用 `AgentBridge.isLoaded()/pulseAgent()`（线程归属与主线程约束未核实；由 agent 隐藏
自救核心负责 transformer 重挂）。不新增 BaneConfig 字段/UI 选项，不改任何配置文件。

## 五、GuardPulse 6/6 自证行

`GuardPulse.lines0()` 的 `out[5]`（6/6 对象）在 `ThirdPartyThreadWatch.summary()` 之后加入
`+ tail(HiddenSentinel.line())`（仅此一处；不新增 `@SubscribeEvent`、不加 BaneConfig 字段、不动其他拼接）。
实机输出形如：

```
【6/6 对象】…… ｜ 隐藏哨兵=运行/心跳12/龄0s/驱动0/证明OK/isHidden=true｜隐藏类=com.terminalbane.core.TbGs<8hex>/0x…
```

- `state`：未启 / 失败 / 停止（线程不在）/ 运行 / 停滞（线程活着但 `lastBeatMs` 超过 5s 未更新，疑桥被全返回/被改）；
- `心跳N`（BEATS，nonce 校验通过）、`龄Xs`（距上次心跳的秒数）、`驱动M`（DRIVES）、
  `错nonceN`/`桥异常N`（仅非 0 时出现，MISMATCH/ERRORS）；
- `证明OK|NO|待验`（proof 缓存，最多每 30s 复核一次）、`isHidden=true|false`；
- `隐藏类=` 隐藏类显示名（`getName()`，带 `/0x…` 后缀）。
- 该行只读计数 + 每 30s 一次 proof 反射，不在热路径做重活。心跳数每 30s 窗口会涨 ⇒ 6/6 行在 audit
  时会作为「变」的组被打印（与 1/6 行每窗口必变一致；属于任务要求的自证可见性）。

## 六、本地验证（2026-12-25，OpenJDK 17.0.21.1 aarch64）

### 6.1 独立测试 A：真实生产类 + 桩（/tmp/hs-test，不提交）

为了直接验证生产路径，测试把 SilentWatch/TrustedClock 换成同名桩，**其余直接编译生产源文件**：
HiddenSentinel.java、HiddenSentinelBridge.java（ASM 用 `agent/third_party/asm-9.9.1.jar`、slf4j-api 2.0.1）。

```bash
cd /tmp/hs-test
ROOT='/root/mc terminalbane/TB-源码-20261213'
ASM="$ROOT/agent/third_party/asm-9.9.1.jar"
SLF4J='/root/.gradle/caches/modules-2/files-2.1/org.slf4j/slf4j-api/2.0.1/f48d81adce2abf5ad3cfe463df517952749e03bc/slf4j-api-2.0.1.jar'
LC_ALL=C.UTF-8 javac -encoding UTF-8 -nowarn -cp "$ASM:$SLF4J" -d out \
  stubs/com/terminalbane/core/SilentWatch.java stubs/com/terminalbane/core/TrustedClock.java \
  test/com/terminalbane/core/HiddenSentinelTest.java \
  "$ROOT/mod/mod_src/com/terminalbane/core/HiddenSentinel.java" \
  "$ROOT/mod/mod_src/com/terminalbane/core/HiddenSentinelBridge.java"
LC_ALL=C.UTF-8 java -cp "out:$ASM:$SLF4J" com.terminalbane.core.HiddenSentinelTest
```

结果：**PASS 38 / FAIL 0**（/tmp/hs-test/run.out）。覆盖与摘要：

- `startOnce` 成功、`hiddenClass!=null`、`isHidden=true`、显示名 `com.terminalbane.core.TbGs3122b602/0x0000004001008000`；
- `Class.forName(基名)` 抛 `ClassNotFoundException`（不可按名查找）；类加载器与 starter 相同；`implements Runnable`；
- 隐藏字节内 `static final NONCE == starter nonce`；`proofOk()=true`；4 组挑战下隐藏类 `proof` 与 starter 公式逐值一致；
- 反射实例化成功；隐藏线程 `pool-2-thread-1`、daemon、优先级 MIN(1)、存活；
- 经生产 `run()` 调桥心跳 0→3（6.5s 内）；无 Forge 服务端时 `DRIVES=0`、`MISMATCH=0`；
- 错误 nonce（`nonce^1`、0）⇒ MISMATCH=2、心跳不增；
- 再次 `startOnce` 幂等（hiddenClass/thread 不变）；
- 256 次随机名无重复、格式全为 `com/terminalbane/core/TbGs[0-9a-f]{8}`；
- 16 次独立生成（各自随机名/nonce）：Class/显示名不重复、isHidden 全 true、按基名查找全失败、proof 全对、NONCE 字段全对、均可实例化；
- 打断生产隐藏线程 ⇒ 线程退出（`InterruptedException ⇒ return` 分支），之后 beat 不再涨；
- 第二组随机名隐藏类起线程 ⇒ 心跳 3→5（生成字节的 run() 也真实可跑），再打断退出；
- 末尾自证行：`隐藏哨兵=停止/心跳5/龄0s/驱动0/错nonce2/证明OK/isHidden=true｜隐藏类=com.terminalbane.core.TbGs3122b602/0x0000004001008000`。

### 6.2 独立测试 B：GuardTicker 驱动条件（/tmp/hs-drive，桩替代 Forge）

用同包桩 GuardTicker（`lastTickMs`/`tickFromAgent`）与桩 `net.minecraftforge.server.ServerLifecycleHooks`
（`getCurrentServer()`）驱动真实 HiddenSentinelBridge：

```bash
cd /tmp/hs-drive
ROOT='/root/mc terminalbane/TB-源码-20261213'
LC_ALL=C.UTF-8 javac -encoding UTF-8 -nowarn -d out $(find src -name '*.java') \
  "$ROOT/mod/mod_src/com/terminalbane/core/HiddenSentinelBridge.java"
LC_ALL=C.UTF-8 java -cp out com.terminalbane.core.DriveTest
```

结果：**PASS 10 / FAIL 0**（/tmp/hs-drive/run.out）：

- 服务端不存在（lastTickMs 再旧）⇒ 不驱动；服务端存在 + lastTickMs 新鲜(200ms) ⇒ 不驱动；
- 停摆 5s ⇒ 驱动一次（CALLS=1、DRIVES=1）；1000ms 内重复 beat 不再驱动；过 1s 窗口仍停摆 ⇒ 再驱动（CALLS=2）；
- lastTickMs=0（未进世界）⇒ 不驱动；tickFromAgent 抛异常 ⇒ beat 不外抛、心跳照记、ERRORS++、DRIVES 不增；
- 摘要：`心跳9/龄0s/驱动2/桥异常1`。

### 6.3 javac 自检（改动 4 文件，Lead 会另行完整 Gradle 构建）

用现有 `build-mod/build/classes/java/main` + Gradle 缓存（Forge/MC mapped + ASM 9.x）作 classpath：

```bash
cd 'TB-源码-20261213/mod'
CP=$(find ~/.gradle/caches/forge_gradle/minecraft_user_repo ~/.gradle/caches/forge_gradle/minecraft_repo \
       ~/.gradle/caches/modules-2/files-2.1 -name '*.jar' 2>/dev/null | tr '\n' ':')
CP="build-mod/build/classes/java/main:$CP"
LC_ALL=C.UTF-8 javac -encoding UTF-8 -nowarn -cp "$CP" -d /tmp/tbcheck/out \
  mod_src/com/terminalbane/core/HiddenSentinel.java mod_src/com/terminalbane/core/HiddenSentinelBridge.java \
  mod_src/com/terminalbane/core/GuardPulse.java mod_src/com/terminalbane/TerminalBaneMod.java
```

结果：**exit=0**（仅 TerminalBaneMod 既有的 deprecated API 提示；新文件 0 警告/0 错误）。

### 6.4 构建门禁

```bash
cd 'TB-源码-20261213/mod'
python3 tools/check-quotes.py $(find mod_src -name '*.java')   # 通过
python3 tools/check-consistency.py                             # 结果：FAIL 0 条 / WARN 0 条
```

- C5 事件表=104 条，与源码 104 个 `@SubscribeEvent` 同数（本任务未新增监听器）；
- C11 选项=324 / UI 接线字段=223 / 有行为=223 / 无行为=0（未新增 BaneConfig 字段/选项）；
- C10 硬编码路径=110（上限 111）；C6/C8 留痕覆盖率 36.1%（下限 30%，新代码 catch 均有留痕或计数）；
- 最长方法=1013 行（BaneCore.java，上限 1030；本任务未动）。

### 6.5 生成字节码检查（javap）

`/tmp/hs-test/Generated.class`（测试用 `TbGsdeadbeef`，nonce=0x1122334455667788）：
`major version: 52`、`ACC_PUBLIC, ACC_FINAL, ACC_SUPER`、`implements java.lang.Runnable`、
`NONCE` 字段 + ConstantValue、`proof(J)J`、`run()V`；`run()` 异常表
`0..12 → 15 InterruptedException` / `0..12 → 17 Throwable`，`StackMapTable: number_of_entries = 3`。

## 七、构建注意点

- **依赖**：只用 `org.objectweb.asm.ClassWriter/FieldVisitor/Label/MethodVisitor/Opcodes`（ASM core）。
  `build.gradle` 已有 `compileOnly 'org.ow2.asm:asm:9.7'`；运行期 Forge/ModLauncher 自带 ASM（mod 已有
  core 类 import ASM tree），**无需新增依赖、不改 build.gradle**。
- **JDK**：`Lookup.defineHiddenClass`/`Class.isHidden` 走反射，运行期 JDK17（Forge 1.20.1 要求）即可；
  编译期不直接调用（保持源码在低版本 javac 也能编过的风格）。
- **启动顺序**：TerminalBaneMod 构造函数在 `BaneConfig.load()`、`LogNoiseGuard.ensure()` 之后、
  `BaneBridge.startIfNeeded()` 之前调 `HiddenSentinel.startOnce()`；只定义隐藏类 + 起线程，不碰世界类。
- **勿动**：GuardTicker 逻辑、BaneConfig、mixin 配置、agent 侧；本任务只新增 2 个 core 类 + 两处接线 + 本说明。
- **日志**：启动一行 INFO（`隐藏哨兵已启动：…`）；失败走 SilentWatch（`hiddenSentinel#*` 点位）。
  自证行 grep：`隐藏哨兵=` / `【6/6 对象】`。
- **reobf**：新增类的成员名如 `proof`/`beat`/`lastTickMs`/`tickFromAgent` 均为我方可控名，非 MC/Forge
  成员，不受 SRG 映射影响；`getField("lastTickMs")` 在 dev/reobf 产物都成立。

## 八、已知限制与风险

1. **不是密码学保密**：隐藏类名/字段/方法仍可被已加载类枚举（`getAllLoadedClasses` 可见）和反射调用；
   `HiddenSentinel.hiddenClass` 字段可被对手反射读取（若其能访问我方类）。nonce/proof 的作用是
   证明「是这条隐藏字节在打点」/防误打与冒充，不是访问控制；对抗针对性反射/字节码改写靠 agent 隐藏自救
   核心（native 解锁、重转换）与各层计数器，不靠本类单独兜底。
2. **不 bootstrap 从未启动过的 GuardTicker**：按规格要求 `lastTickMs > 0` 才驱动；若对手从世界第一 tick
   起就剥掉事件链，GuardTicker 从未 tick（`lastTickMs=0`、`tbLastServer=null`，`tickFromAgent` 也无从
   调度），此时隐藏哨兵只能证明自身在跑（心跳/证明/驱动=0），无法拉起 GuardTicker。该初始启动缺口由
   agent 隐藏自救核心重挂事件链覆盖；如需更强，可评估「服务端有玩家后、lastTickMs==0 且持续 N 秒 ⇒ 先反射写
   `tbLastServer` 再驱动」的 bootstrap 方案（本轮未做，避免早期触发世界 tick 的风险）。
3. **单机暂停**：Esc 暂停时 `lastTickMs` 变老，隐藏线程会以 ~1.5–2s 节奏驱动（`server.execute` 任务在
   暂停时仍会被 `waitUntilNextTick→runAllTasks` 执行，GuardTicker 的暂停感知会续期 `lastTickMs`）。
   这是「保护不停」的取舍；未加 `ClientPause` 判据，避免给对手多一个可伪造的停用面（把 paused 判成 true
   即可压掉驱动）。如需严格暂停不驱动，后续可单独评估。
4. **驱动被全返回/被改**：若 `HiddenSentinelBridge.beat` 或 `GuardTicker.tickFromAgent` 被改为提前返回，
   隐藏线程仍会跑；自证行会表现为心跳龄增长（`停滞`）或 `驱动M` 涨而 1/6 的 `代理驱动` 不涨；
   `proof` 仍为 OK（证明的是隐藏字节未被替换，不是桥/守卫未被全返回）。深度对抗靠 agent 侧与 GuardPulse
   既有计数器。
5. **反射失败面**：若对手整体封禁 `MethodHandles.Lookup.defineHiddenClass`/`Class.forName`/`Field.getLong`/
   `Method.invoke` 等反射路径，`startOnce` 可能失败（`失败` + SilentWatch 留痕）或桥解析不到 GuardTicker
   （`驱动` 恒 0）；不会影响 mod 正常启动与其它防线。
6. **隐藏类强引用**：starter 持有 `hiddenClass/instance/thread` 强引用，隐藏类不会被卸载；仅 1 个，内存开销
   （字节 576 B + 1 线程 + 1s 一次调用）可忽略。
7. **外部强杀线程**：若第三方强杀该线程（非 interrupt），自证行显示 `停止`，不会自动重启（startOnce 幂等，
   不重试）；线程名/栈帧（`com.terminalbane.` 前缀、`pool-` 名字）与普通线程池同形。
8. **agent 全返回自动目标**：agent 侧 AllReturnAuto 用 effectivePd 回退来源；隐藏类 `getProtectionDomain()`
   为 null、父类为 Object，不会命中我方 /mods/ 来源判定；随机类名 `TbGs<hex>` 也应不会出现在显式目标列表，
   预期不会被 AllReturn 自动改写。若 agent 侧未来把隐藏类扫描扩大到随机名/无 PD 类，需与本哨兵协调
   （本文件可加入白名单判定：HiddenSentinel 内部名格式 `com/terminalbane/core/TbGs[0-9a-f]{8}`）。

## 九、回滚

- 删除 `mod/mod_src/com/terminalbane/core/HiddenSentinel.java` 与 `HiddenSentinelBridge.java`；
- 回退 `GuardPulse.java` 中 `+ tail(HiddenSentinel.line())` 两行（含注释）；
- 回退 `TerminalBaneMod.java` 构造函数中 `HiddenSentinel.startOnce()` 的 7 行 try 块；
- 本说明可保留作历史记录。无配置键、无数据格式、无持久化状态、无 mixin/事件注册，回滚即完全还原。

## 十、文件与接线清单

| 文件 | 变更 |
| --- | --- |
| `mod/mod_src/com/terminalbane/core/HiddenSentinel.java` | 新增：ASM 生成 + Lookup 隐藏定义 + nonce/proof + 线程 + `line()` |
| `mod/mod_src/com/terminalbane/core/HiddenSentinelBridge.java` | 新增：隐藏类可见桥（心跳/nonce 校验/反射独立驱动 GuardTicker/摘要） |
| `mod/mod_src/com/terminalbane/core/GuardPulse.java` | 6/6 行 `out[5]` 在 `ThirdPartyThreadWatch.summary()` 后加 `+ tail(HiddenSentinel.line())` |
| `mod/mod_src/com/terminalbane/TerminalBaneMod.java` | 构造函数在 `LogNoiseGuard.ensure()` 后调 `HiddenSentinel.startOnce()`（try/SilentWatch.count） |
| `docs/hidden-sentinel-mod-20261225.md` | 本说明 |

**未做/留给后续**：`AgentBridge.pulseAgent()` 重挂（属 agent 隐藏自救核心）；单机暂停专用判据；
GuardTicker 从未启动时的 bootstrap 方案；完整 Gradle 构建与装机由 Lead 执行。
