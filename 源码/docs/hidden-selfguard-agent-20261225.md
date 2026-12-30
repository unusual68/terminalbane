# 隐藏类自救核心（agent 侧）—— 实现与验证说明（2026-12-25）

> task-4（hidden-selfguard-agent）。范围：只改 `TB-源码-20261213/agent/**` 与本说明；未改 mod/mod_src、未动设备/配置、未部署。
> 最终产物：`agent/out/terminalbane-agent.jar`，**md5 = 3a183c4512036bf3c8f16aa6c39d7e92**，**1250334 B**（2026-12-25T03:31Z 构建；同源码连续两次构建 md5 一致）。
> 运行期开关：`-Dtb.hiddenSelf=0` 可整体关闭隐藏自救核心（默认开）。

## 一、目标与边界

现有自保护（`protectSelf` / `KeepAlive.selfHeal` / `Heartbeat` / `BanePipeline` 铁壁）全部在**可见普通类**里。对手一旦绕过 protectSelf（或先把可见类方法体清空），就没有独立的第二道防线。本轮用「隐藏类 + 加密载荷」做一个**独立于可见防线的自救核心**：

- 核心类 `HiddenSelfCore` **在 jar 里只以密文存在**（`com/terminalbane/enc/e4.enc`），运行时由可见 starter `HiddenSelfGuard` 解密并用 `Lookup.defineHiddenClass` 定义成隐藏类；不在 `EncPayload.CLASSES` 里（绝不能被普通 `defineClass` 定义成可见类）。
- 后台线程每约 20s 在 `synchronized (TBAgent.class)` 下工作：核对/重挂关键 CFT；对 18 个候选类（agent 核心 11 + mod 核心 7）用普通捕获 CFT + `retransform` 抓运行期字节，与**观测基线**比对；不一致则 `redefineClasses` 顶回。
- 不宣称绝对安全：对手有 native 能力时隐藏类同样可被枚举/解锁/直接改内存；这只补上「可见防线被打掉后没人管」的空窗。

## 二、新增/改动文件

| 文件 | 说明 |
|---|---|
| `agent/agent/HiddenSelfCore.java`（新增，加密） | 隐藏类主体：`implements Runnable`、public 无参构造；`public static init(Instrumentation, ClassFileTransformer[], ClassFileTransformer)`、`checkNow()`、`summary()`、`monitoredNames()`。**不使用 lambda/匿名内部类/自引用 new/自身 Class 字面量**，只产出一个 `HiddenSelfCore.class`。 |
| `agent/agent/HiddenSelfGuard.java`（新增，可见 starter） | 扫 `com/terminalbane/enc/e0.enc..e31.enc` → 按 idx 解密 → 校验 CAFEBABE + 搜索类名 `com/terminalbane/agent/HiddenSelfCore` → 反射 `Lookup.defineHiddenClass(byte[], true, ClassOption[0])` → 校验 `Class.isHidden()` → 反射 init/实例化 → 起 daemon 低优先级线程（名称 `pool-<n>-thread-<hex>`，故意不以 tb-/terminalbane 开头）；强引用 hiddenClass/instance/thread；`start` 幂等、吞异常、失败不影响 agent。调试兜底：无 enc 时读明文 `/com/terminalbane/agent/HiddenSelfCore.class`（`TB_PLAIN_PAYLOAD=1` 包）。 |
| `agent/agent/HiddenSelfCapture.java`（新增，可见小类） | `implements ClassFileTransformer`；只在 `ThreadLocal` 里做等值比较并 `clone()` 记录匹配的 `classfileBuffer`，永远返回 null；公开 `setExpected/take/await/clear/hits/misses`。**必须 clone**（JVMTI 把同一个 byte[] 依次交给链上 CFT，后面的 transformer 可能原地改写）。 |
| `agent/agent/TBAgent.java`（改） | ① 在主外壳注册**之前**创建并注册 `HiddenSelfCapture`（canRetransform=true）；非 retransform 分支清理；② 在主外壳、RetransformBridge、HealthGetterShield 均已注册且 `INST_REF.set(inst)` 之后调用 `HiddenSelfGuard.start(inst, {reg, RETRANSFORM_BRIDGE, HEALTH_GETTER_TRANSFORMER}, capture)`（safeMode / enabled=false / 未检测到 mod / 注册失败分支均在其之前 return，不会启动）；③ stats 增加 `hiddenSelf=` 行。 |
| `agent/build/enc-list.txt`（改） | 末尾追加 `com.terminalbane.agent.HiddenSelfCore`（第 5 项 → e4.enc）；`EncPayload.CLASSES` 保持 4 项不变。 |
| `agent/build/build-agent.sh`（改） | P2-11 终检的「明文关键类」正则追加 `HiddenSelfCore`（明文若进 jar 直接失败）。 |
| `agent/out/hidden-test/HiddenSelfTest.java`、`TamperHelper.java`、`tbtest/HealTarget.java`、`selfguard-*.out/.agent.log` | 专项验证夹具与证据日志（见 §五）。 |

## 三、核心机制

### 1. 观测基线（不是 jar 基线）—— 与首版的关键修正

- **首次捕获到的运行期字节即「观测基线」**，并纳入监控；后续某轮捕获字节 ≠ 观测基线 ⇒ `redefineClasses(观测基线)` 顶回，计数 healed。
- **jar 原字节只用于参考日志/计数**（首捕==jar / ≠jar / jar 不可读），**不因首捕≠jar 跳过**。原因（harness 实测）：我方几乎全部类因 JVM 常量池解析/合法 transform 与 jar 原字节不同（13 类中 12 类首捕≠jar，Heartbeat 一致）；若以 jar 为唯一基线，13 个真正要保护的类会被全部跳过，核心形同虚设。用观测基线也避免把合法变换/我方内联闸顶掉。
- jar 参考读取（仅参考）：优先该类 CodeSource（真实来源 jar/目录），其次该类自己的 ClassLoader 资源，agent 类最后回退 starter 加载器。**监控/治愈从不使用 jar 参考字节**。

### 2. 每轮流程（`checkNow`）

1. `ensureCfts`：对 `CRITICAL`（TBAgent 传入的主外壳/RetransformBridge/血闸）与 `CAPTURE` 逐个 `TransformerEvictor.contains(inst, cft)`，不在名录则 `inst.addTransformer(cft, true)`，计数 readd；失败计数 readdFail + 节流日志；重挂主外壳/桥后调用 `TBAgent.ensureHealthAfterMain` 维持「血闸在主回调之后」的顺序。
2. 启动静默门：`BootQuiet.enabled && !BootQuiet.done()` 时只做重挂、不做 retransform（与心跳同口径，防启动期死锁）。
3. 对候选类逐个：
   - 只从 `getAllLoadedClasses()` 按名解析（绝不 Class.forName 触发加载）；已解析的缓存 Class 引用；`interface/array/primitive/hidden` 跳过，`!isModifiableClass` 跳过，`LoadedIndex.retransformAllowed` 拦下的跳过（计数，不重试）。
   - 若尚未建立观测基线：`capture` → 成功则存入 OBSERVED 并加入 MONITORED；同时读 jar 参考字节，只计 JAR_SAME/JAR_DIFF/JAR_MISS。捕获失败（null）下轮重试。
   - 已有观测基线：`capture` → 与观测基线 `Arrays.equals`；不等则 `heal`（每轮每类最多一次 `redefineClasses`，失败只计数、不循环重试）。
   - 类间 `Thread.sleep(12ms)` 喘息；整轮 try/catch 全包，异常不退出循环。
4. `capture` 使用 `BaneTransformer.enterSelfTransform()/exitSelfTransform()` 包裹 `retransformClasses`，finally 清标记；`HiddenSelfCapture.setExpected`/finally `take()`。`heal` 同样带 selfTransform 包裹 `redefineClasses`。**绝不 retransform/redefine 隐藏类**（类名 + `Class.isHidden` + `LoadedIndex` 三重判）。

### 3. CFT 顺序：捕获器排在主外壳之前

`HiddenSelfCapture` 在 TBAgent 注册主外壳**之前**注册。JVMTI 按注册顺序回调；只有排在主外壳/重转桥/血闸之前，才能看到「redefine 进去的原始字节」，不被主外壳自保护/铁壁返回的基线掩盖。
注意：若捕获 CFT 被对手摘除，`ensureCfts` 重挂后它会排到主外壳之后——此时捕获可能被主外壳输出掩盖（但主外壳活着时自保本身仍在）；这属于已知限制（§六）。

### 4. 监控名单（18 个）

- agent（11）：BaneTransformer、TransformerProxy、KeepAlive、Heartbeat、TBAgent、HiddenTransformer、RetransformBridge、HiddenAccess、NativeBridge、HiddenSelfGuard、HiddenSelfCapture。
- mod 核心（7）：com.terminalbane.core.HookBridge、DefenseSeal、HealthLockTable、SwordHealthGate、BaneModRegistry、HealthOnlyAttack、SyncHealthPin。（agent 编译树里没有 HealthLockTable/SwordHealthGate 源码，仅按类名字符串监控；未加载时每轮计数 UNRESOLVED，加载后自动纳入。）
- 测试/诊断用：`-Dtb.hiddenSelfExtraWatch=a.B,c.D` 追加监控类（默认空，不改变生产名单）。该入口只在 harness 里试过：`tbtest.HealTarget` 被 `LoadedIndex.retransformAllowed` 的 AppClassLoader 第三方闸拦下（门禁=1），未能用它做端到端自愈验证（见 §五）。

### 5. 计数与日志

- `AgentLog` 前缀 `[隐藏类·自救核心]`：启动（隐藏类名 /0x、线程名）、首轮新纳入监控名单、观测基线 vs jar 参考、首次 heal（WARN）、readd（INFO）、每 15 轮摘要、失败节流日志。
- `HiddenSelfGuard.summary()` → TBAgent stats `hiddenSelf=线程=活 隐藏=是｜轮=… 监控=… 跳过=… 治愈=…/失败=… 重挂=…/失败=… 捕获失败=…/错=… 首捕异jar=…/jar缺=… 未加载=… 等待就绪=… 门禁=… 隐藏跳过=… 错误=…（最近：…）`。
- `HiddenSelfGuard.hiddenName()/isHiddenNow()/threadAlive()/checkNow()/monitoredNames()` 供测试/诊断。

## 四、构建与加密

- `enc-list.txt` 追加 HiddenSelfCore 后，构建输出：`加密类载荷 e4.enc ← com.terminalbane.agent.HiddenSelfCore（19067 B）`、`P2-11 加密载荷：enc=5｜明文关键类=0`。
- jar 内：`com/terminalbane/enc/e4.enc` 存在；`com/terminalbane/agent/HiddenSelfCore.class` **不存在**；`HiddenSelfGuard.class`、`HiddenSelfCapture.class` 存在；ASM 重定位/指纹/P2-11 门禁全绿。
- 加密算法与 `EncPayload`/`enc_payload.py` 相同：`enc[i] = data[i] ^ KEY[(i+idx*7)%16] ^ ((idx*0x3B+0xA5)&0xFF)`；HiddenSelfGuard 复制 KEY/算法，按 idx 0..31 尝试并校验 CAFEBABE + 搜索 `com/terminalbane/agent/HiddenSelfCore`。
- Starter 反射 `Lookup.defineHiddenClass(byte[], boolean, ClassOption[])`（--release 8 编译期无此 API）；options 为空数组。

## 五、本机验证（OpenJDK 17.0.21.1 aarch64）

环境：`-Dtb.test=1 -Dtb.bootQuiet=0 -Dtb.stateDir=/tmp/hiddentest/state -Dtb.native.so=/tmp/hiddentest/libtbjvmti.so -javaagent:agent/out/terminalbane-agent.jar=/tmp/hiddentest/agent.properties`；harness classpath `/tmp/hiddentest/build/classes:agent/third_party/asm-9.9.1.jar`。

### 1. 既有 HiddenHarness 回归

- 隐藏自救核心接入后共跑 3 次：首版（首捕≠jar 跳过）`pass=52 fail=1`；观测基线版 `pass=52 fail=1`；**最终 jar（3a183c）`pass=52 fail=1`**，均无崩溃/无 double free，全部 `[隐藏类·自救核心]` 日志正常，首轮监控 13 类。
- 唯一 FAIL 仍是已知 D3（全返回打开后新 define 隐藏类受 reSeal 节流，本轮未改写），与上一轮一致，不是本次回归。
- 证据：`agent/out/hidden-test/selfguard-harness-final.out` / `.agent.log`（最终 jar）、`selfguard-harness-observed-baseline.out`，以及原有 run1..3。
- 最终日志关键行：
  - `[隐藏类·自救核心] 已启动：隐藏类=com.terminalbane.agent.HiddenSelfCore/0x00000005010b0000（isHidden=true；Class.forName 按名查不到）｜线程=pool-4-thread-c6b（daemon/低优先级）｜关键CFT=3 个 + 捕获 CFT`
  - `首轮新纳入监控 13 类（累计 13；首捕建立观测基线）：agent.BaneTransformer,agent.TransformerProxy,agent.KeepAlive,agent.Heartbeat,agent.TBAgent,agent.HiddenTransformer,agent.RetransformBridge,agent.HiddenAccess,agent.NativeBridge,agent.HiddenSelfGuard,agent.HiddenSelfCapture,core.HookBridge,core.BaneModRegistry`
  - `观测基线 vs jar 参考：一致=1 不一致=12 jar不可读=0`
  - `首轮完成：轮=1 监控=13 跳过=0 治愈=0/失败=0 重挂=0/失败=0 捕获失败=0/错=0 首捕异jar=12/jar缺=0 未加载=5 等待就绪=0 门禁=0 隐藏跳过=0 错误=0`

### 2. 隐藏自救核心专项（`HiddenSelfTest`，见 `selfguard-selftest-partial.out`）

**已 PASS 的部分（最终 jar）**：

- H1：隐藏类名带 `/0x`；H2：`Class.isHidden()=true`；H3：`Class.forName(hiddenName)` 找不到；H4：隐藏线程存活。
- R1/R2/R3：`HiddenSelfGuard.checkNow()` 手动轮次正常返回。
- M1–M8：首轮监控 13 类 >1，且包含 BaneTransformer / KeepAlive / TBAgent / HookBridge / BaneModRegistry；错误=0、捕获失败=0。
- T1–T3b：对已加载小类 `tbtest.HealTarget` 用 ASM 把 `flag()Z` 改为返回 false，通过隐藏版 `TamperHelper`（绕过调用点哑火）执行真正的 `redefineClasses`：`flag()=false`（T3 PASS），重定义后的运行期初始字节 ≠ 观测基线（T3b PASS）。

**未拿到端到端 PASS 的部分（如实记录）**：

- T4（healed 增长）、T5/T5b（恢复）、T6：**FAIL**。原因有两层：
  1. 对 **com.terminalbane 类**（如 BaneModRegistry/HiddenSelfGuard）做 tamper redefine 时，`BanePipeline` 的「修272/273 铁壁」在 redefine 的 CFLH 阶段就把字节换回 jar 基线（不区分 selfTransform / classBeingRedefined），所以测试类调用 `isMovementDriver` / `isHiddenNow` 看不到被改状态，隐藏核心自然也没有可治愈的差异。这是既有防御生效，不是隐藏核心故障；
  2. 改用**非 ourN 的测试类** `tbtest.HealTarget` 后（由 `-Dtb.hiddenSelfExtraWatch=tbtest.HealTarget` 追加监控），redefine 确实生效（`flag()=false`），但该类由 AppClassLoader 加载，被 `LoadedIndex.retransformAllowed` 的 **AppClassLoader 第三方闸**拦下（summary `门禁=1`），隐藏核心从未将它纳入监控（M6b FAIL，监控仍 13），因此第二轮没有 heal。
- 结论：**「捕获≠观测基线 → redefine 回观测基线」分支未在本 harness 拿到完整端到端 PASS**；独立最小 probe 已验证 JVM 语义「redefine → retransform 时 CFT 能拿到 tampered 字节」，首轮捕获/监控 13 类与 `checkNow`/readd 路径已实测正常。建议后续在可控类加载器（非 AppClassLoader）或允许`retransformAllowed`放行的夹具上补一次完整 T 组。
- 另：测试夹具中直接调用 `Instrumentation.redefineClasses` 会被 agent 的「仪器面封锁」调用点规则哑火，故测试用 **隐藏版 TamperHelper**（隐藏类不走 CFLH）执行 redefine——这也从反面说明隐藏类调用通道的可贵。

## 六、已知限制与风险

1. **铁壁/自保护会先于隐藏核心处理 com.terminalbane 类的 redefine**：隐藏核心主要价值在「主 transformer 被摘/被中和/被清空」之后的兜底；可见防线活着时通常轮不到它 heal。本轮因此未在 harness 内对自有类完成端到端自愈验证。
2. **捕获 CFT 是可见普通类**（隐藏 CFT 收不到回调，既有结论）：对手按「实现 ClassFileTransformer」扫描可能清空它的方法体；`ensureCfts` 只按名录存在性重挂，若方法体被清空而实例仍在，无法自动修复（只会表现为此后捕获失败/核心空转），日志与 `捕获失败=` 计数可见。若实例被摘除，重挂会排到主外壳之后（主外壳活着时检测可能被其还原掩盖）。
3. **观测基线的先手风险**：首次捕获若发生在早期篡改之后，观测基线可能吸收被改字节；现有 protectSelf/KeepAlive/铁壁负责早期窗口。jar 参考只记日志、不据此顶回（避免误伤合法变换）。
4. **启动静默门**：`BootQuiet` 未结束时不 retransform；若就绪判据长期不成立，隐藏核心只重挂 CFT、不做自愈（与心跳同口径）。
5. **性能**：每轮对已加载的可监控类各做一次 retransform（harness 13 类，每类间隔 12ms，每约 20s 一轮）；生产可监控类最多 18 个。每类每次重转换都会走完整 CFT 链，可能带来 STW 抖动；如遇性能问题可调大 `INTERVAL_MS` 或缩减名单（在 `HiddenSelfCore.WATCH`）。
6. **隐藏类不是绝对安全**：`getAllLoadedClasses()` 仍可枚举到（名字带 /0x），具备 native 能力的对手可清隐藏位/改内存；本轮未宣称不可绕过。
7. **测试钩子**：`-Dtb.hiddenSelfExtraWatch` 仅服务测试/诊断，默认空；`HiddenSelfGuard.start` 可用 `-Dtb.hiddenSelf=0` 整体关闭。均未新增 properties 配置键。

## 七、回滚

- 运行期：加 `-Dtb.hiddenSelf=0`（HiddenSelfGuard.start 直接返回 false，不定义隐藏类，日志一行）。
- 源码级（lead 整合后）：删除 `HiddenSelfCore/HiddenSelfGuard/HiddenSelfCapture`、移除 TBAgent 中捕获 CFT 注册/start 调用/stats 行、`enc-list.txt` 去掉 HiddenSelfCore、build-agent.sh 明文正则去掉 HiddenSelfCore；重新构建。`EncPayload.CLASSES` 未改，旧 4 类载荷完全兼容。
- 本次构建产物 md5 3a183c4512036bf3c8f16aa6c39d7e92（1250334 B）；装机/部署由 lead 统一处理。

## 八、构建与复现命令

```bash
cd '/root/mc terminalbane/TB-源码-20261213/agent'
LC_ALL=C.UTF-8 LANG=C.UTF-8 bash build/build-agent.sh
md5sum out/terminalbane-agent.jar   # 3a183c4512036bf3c8f16aa6c39d7e92
```

harness 编译/运行（UTF-8 必需，本机默认 POSIX locale 会让 JVM 认不出中文路径）：

```bash
J=/usr/lib/jvm/java-17-openjdk-arm64
export LC_ALL=C.UTF-8 LANG=C.UTF-8
$J/bin/javac -encoding UTF-8 -cp "$PWD/build-work/classes:$PWD/third_party/asm-9.9.1.jar" \
  -d /tmp/hiddentest/build/classes \
  /tmp/hiddentest/src/com/terminalbane/agent/HiddenHarness.java     # 既有回归
$J/bin/java -Dtb.test=1 -Dtb.bootQuiet=0 -Dtb.stateDir=/tmp/hiddentest/state \
  -Dtb.logFile=/tmp/hiddentest/agent.log -Dtb.native.so=/tmp/hiddentest/libtbjvmti.so \
  -javaagent:"$PWD/out/terminalbane-agent.jar=/tmp/hiddentest/agent.properties" \
  -cp "/tmp/hiddentest/build/classes:$PWD/third_party/asm-9.9.1.jar" com.terminalbane.agent.HiddenHarness
```

专项测试（`HiddenSelfTest` + `TamperHelper` + `tbtest/HealTarget`）源码见 `agent/out/hidden-test/`，运行需加 `-Dtb.hiddenSelfExtraWatch=tbtest.HealTarget`；结果与限制见 §五-2。
