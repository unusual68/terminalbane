# 隐藏类可改（_access_flags 解锁）+ 全返回覆盖 + 剥覆写护栏 —— 实现说明（2026-12-25）

> 任务：task-1（hidden-native）。范围：只改 `TB-源码-20261213/agent/`（javaagent + native）与本说明文件；未改 mod/mod_src、未动配置/设备文件、未部署。
> 最终产物：`agent/out/terminalbane-agent.jar`，**md5 = cdf6410f87c548c0e5db6e7fcc222f11**（1226539 B，构建于 2026-12-24T21:49:06Z）。
> native 载荷：`agent/native/libtbjvmti.so` md5 3b652882a77dc1815f5ce5fc0923c8d0；`terminalbane-jvmti-aarch64.enc` md5 868f965f1c1cb7c3b81613a5b74759a6（与 jar 内条目一致）。

## 一、原理（本机 OpenJDK 17.0.21 aarch64 实测）

- JDK17 的 JVMTI 拒绝 retransform 隐藏类：`VM_RedefineClasses::is_modifiable_class` 检查 `InstanceKlass::is_hidden()`；且隐藏类**首载不走 CFLH**（`KlassFactory::create_from_stream` 里 `if (!cl_info.is_hidden())` 才调 check_class_file_load_hook）。
- 布局（本机验证）：JNI `jclass` 句柄 → `mirror = *(void**)jc` → `mirror+16` 为该 Class 的 `Klass*` → `Klass+164` 为 32 位 `_access_flags`；隐藏类该值形如 `0x24000021`（含 `JVM_ACC_IS_HIDDEN_CLASS = 0x04000000`）。
- 仅清该位：`Class.isHidden()` 立即 false、`Instrumentation.isModifiableClass` 变 true，随后标准 `retransformClasses` 成功；CFLH 回调 name 形如 `pkg/Cls+0x…`，`Class.getName()` 为 `pkg.Cls/0x…`（重转换后可能变 `pkg.Cls+0x…`；本次本机 Class.getName 仍为 `/0x…`，两种都归一化兼容）。
- 不采用 hook `KlassFactory::create_from_stream` 的机器码路线。

## 二、native 改动（`agent/native/tb_jvmti.c`）

新增两个 JNI 导出（无 libc、纯 volatile 读写、保留全部原有导出与行为）：

- `Java_com_terminalbane_agent_NativeBridge_nativeUnhideClass(JNIEnv*, jclass, jclass target)`：仅当 `_access_flags & 0x04000000` 为 1 时清零并返回 1；否则返回 0（不写任何内存）。null/无法取 mirror/Klass 时返回 0。
- `Java_com_terminalbane_agent_NativeBridge_nativeClassFlagsRead(JNIEnv*, jclass, jclass target)`：只读探针，返回 flags（失败 -1），用于自检/能力探测。

编译与加密（可复现）：

```bash
cd agent/native
J=/usr/lib/jvm/java-17-openjdk-arm64
gcc -O2 -fPIC -shared -nostdlib -fno-builtin -fno-stack-protector -ffreestanding -mno-outline-atomics -Wl,-z,now \
  -o libtbjvmti.so tb_jvmti.c -I$J/include -I$J/include/linux
python3 encrypt_so.py libtbjvmti.so terminalbane-jvmti-aarch64.enc
```

（`nm -D --undefined-only libtbjvmti.so` 为空；导出含 `nativeUnhideClass` / `nativeClassFlagsRead`。）

## 三、Java 侧改动

### 1. 新增 `HiddenAccess.java`（包内工具）

- 名字归一化：`isHiddenName` / `stripHiddenSuffix` / `toSlashBase` / `toDotBase`，兼容 `/0x`、`+0x`、`.0x`；`isGeneratedHidden` 识别 `$$Lambda` / `__X_` 生成类。
- 实际隐藏判定：`isHiddenNow(Class)` 用反射 `Class.isHidden()`（JDK15+），老 JDK 退回"名字+已解锁表"；与名字判据 `LoadedIndex.isHiddenClass` 区分（重转换后名字仍带后缀但已不隐藏）。
- `unhide(Class)`：幂等调用 native 清位并复核 `isHidden`；失败计数 + 节流日志；native 不可用安全返回 false。
- `unhideAndRetransform(Class, [Instrumentation], why)`：先解锁 → `isModifiableClass` → `LoadedIndex.retransformAllowed` → `enterSelfTransform` → `retransformClasses`；异常全部接住计数、不循环重试；与 TBAgent 共用 `synchronized (TBAgent.class)` 串行锁。
- `effectivePd(primary, c)`：PD CodeSource 为空时回退父类链（≤12 层）+ 接口链（≤4 层），让隐藏副本继承宿主模组来源（`ClassOrigin.fromMods` 才能判 `/mods/`）。
- 隐藏类重转换上下文 ThreadLocal（`enterHiddenTransform/exitHiddenTransform/inHiddenTransform`）：BaneTransformer 入口设置，供管线跳过对同名真类基线/封印台账/native 钉住的污染。
- **双通道去重** `hiddenDuplicate(origName, cbr, sig)`：同一 Class + 原隐藏名 + 配置签名（allReturnAuto/structuralTargets 摘要）在 500ms 内只处理一次（详见风险 §五-2）。
- `summaryLine()` 进入 stats 的 `hiddenAccess=` 行。

### 2. `NativeBridge.java`

- 新增 native 声明 `nativeUnhideClass(Class)` / `nativeClassFlagsRead(Class)` 与安全封装 `unhideClass(Class)`（native 未加载时尝试 ensureLoaded，失败/异常返回 0）、`classFlagsRead(Class)`（失败 -1）。复用现有解密释放/加载路径。

### 3. `BaneTransformer.java`

- `transform()` 入口：隐藏类名（`+0x…`/`/0x…`）先做双通道去重；再归一化为基类斜杠名，设置隐藏上下文；PD 用 `HiddenAccess.effectivePd` 回退；`finally` 退出上下文。
- 隐藏上下文内：`cacheBaselineBytes` 跳过（不写同名真类基线）；`finishAndPin` 跳过 native pin（不按基类名钉隐藏字节，避免误钉同名真类）；`recordHealthFinal/SealGate/SealVerify` 由各自入口的 hidden-ctx 检查跳过。
- 新增计数 `HIDDEN_DEDUP`。

### 4. `BanePipeline.java`

- 入口兜底归一化隐藏名 + PD 回退（防直接调用/新入口漏掉）。
- **显式结构目标放行补漏**：新增 `structuralHitHere`（`NameMatch.structuralHit(className, structuralTargets[i])`），并入 `hit` 与 `procCfg` 选择；旧管线 `allReturnAuto=false` 时只有 `allReturnAutoHere`/点名能让结构目标进入 BytecodeEditor，纯 `structuralTargets` 会 `hit=false` 提前 return null（本次 harness B 组已证修复：`applyStructuralNow` 真正压平隐藏类 `shield()`）。
- 隐藏上下文内跳过 `SealGate.sealedOnce` 的漂移重封日志（不改节流条件——见 §五-1）。
- `OverrideStripper` 调用改为 `wanted(...)` + `strip(className, bytes, classBeingRedefined, explicitTarget(...))`，区分显式/自动目标。
- 移除临时诊断日志（最终版无 `[隐藏类·管线诊断]`）。

### 5. `InterventionPolicy.java`

- 显式 `structuralTargets` 命中（含隐藏类基类名）⇒ `SEAL`（"显式结构目标"），放在防御档(1)门之前，保证用户/对局显式登记的结构目标在档位 1 也生效。

### 6. `LoadedIndex.java` / `RetrofitExec.java` / `NameMatch.java`

- `LoadedIndex.isHiddenClass` 增认 `+0x`。
- `retransformAllowed` 改为仅 `isHiddenClass(c) && HiddenAccess.isHiddenNow(c)` 时拒绝：目标隐藏类经 native 解锁后放行；`retransformAllowedForAgentTarget`（Neutralizer 反制第三方 transformer）保持原样拒绝隐藏类。AppClassLoader 第三方闸与父类可解析检查保持不动。
- `RetrofitExec.noteFailure` 仅对"现在仍隐藏"的类打隐藏类专用日志。
- `NameMatch.structuralHit` 先对类名与条目都剥隐藏后缀（`HiddenAccess.stripHiddenSuffix`）再匹配；兼容显式写成带 `/0x`/`+0x` 的目标条目。

### 7. `AllReturnAuto.java`

- `APPLIED` 键归一化：隐藏类写入基类斜杠名；新增 `isApplied(String)`（原样/归一化基类/剥后缀三种比较）。
- `noteApplied` 仍只记实际改写过的类；关闭时按归一化基类名找回隐藏类实例。

### 8. `TBAgent.java`

- `runAllReturnAuto`：扫描**不再跳过隐藏类**（按归一化基类名纳入）；跳过隐藏生成 lambda（`$$Lambda`/`__X_`）并计数；PD 用 `effectivePd` 回退；对目标隐藏类先 `HiddenAccess.unhide` 失败跳过；处理前登记 `HiddenClassWatch.noteProcessed` 避免周期扫描重复。关闭（enable=false）时按 `AllReturnAuto.isApplied(base)` 找回全部隐藏类（含重转换后 `+0x` 名）并恢复；完成日志增加 `隐藏类=…/解锁失败=…/隐藏lambda跳过=…`。
- `sealEmergencyRewrite`：命中扫描类名归一化匹配；命中隐藏类时先解锁（失败跳过），记录 `隐藏类解锁成功/失败`；随后仍走 `RetrofitExec.batch`（其 `RetrofitQueue.retransformable` 对已解锁类放行）。
- `retrofitClassesByNames0`：目标名与已加载类名双向归一化（点/斜杠、基类/原始隐藏名）；目标隐藏类先解锁并 `noteProcessed`；未命中目标名的隐藏类不再误计 hiddenSkipped；日志改为"目标隐藏类解锁失败"（不再声称 JVMTI 禁止）。
- `sealTargetsNow` / `redefineSealClasses` 的隐藏/lambda 过滤补认 `+0x`（仍拒绝把带后缀名写进永久封印表；基类名登记照常命中隐藏实例）。
- **串行化**：`runAllReturnAuto` / `sealEmergencyRewrite` / `retrofitClassesByNames0` 改为 `static synchronized`（TBAgent.class 锁）；`runAllReturnAuto` 设 `ALLRETURN_RUNNING` 标记（`allReturnAutoRunning()`），完成后在 finally 清；`HiddenAccess.unhideAndRetransform` 使用同一把锁。所有隐藏类重转换路径互斥，避免同一隐藏类并发重转换。
- 新能力探测：`public static boolean hiddenRetransformSupported()`（JDK 有 Class.isHidden + NativeBridge 已加载 + classFlagsRead 能读到合法 flags）；供 mod 侧反射探测，旧 agent 无此方法 ⇒ 不支持。
- 启动：`NativeBridge.ensureLoaded()` 后调用 `HiddenClassWatch.startOnce()`；`pulseAgentPresence` 额外调用 `HiddenClassWatch.tick()`；stats 增加 `hiddenAccess=` 与 `hiddenWatch=` 行。

### 9. 新增 `HiddenClassWatch.java`（周期兜底）

- 守护线程 `terminalbane-hidden-watch`：每 2s 醒，内部 3s 限频扫描；仅在 `cfg.enabled && READY_CONFIRMED && (allReturnAuto || structuralTargets 非空)` 时工作；关闭全返回/无目标即停。
- 扫 `getAllLoadedClasses`：隐藏名（`/0x`、`+0x`、`.0x`）按基类名匹配 `AllReturnAuto.eligible`（PD 回退）或显式目标（structuralTargets/sealClasses/sealTargets）；排除 `$$Lambda`/`__X_` 生成类；每轮最多 16 个；`WeakHashMap<Class,…>` 记已处理身份（含立即路径通过 `noteProcessed` 登记的），失败不重试；`ALLRETURN_RUNNING` 为真直接让路；处理前再核一次总闸与配置；逐类 `HiddenAccess.unhideAndRetransform(..., "hidden-watch")`（同一把 TBAgent.class 锁）。
- 已知限制见 §五-1。

### 10. `OverrideStripper.java`（2026-12-25 04:00 局 0 血护栏）

- 新增 `explicitTarget(cfg, slash)`：显式来源 = `stripOverrides` 列表 / `structuralTargets`（按归一化基类名 `structuralHit`）/ `sealClasses` / `sealTargets` / `DrillTargets` 显式前缀 / `OpponentLedger` 处决档案（剑命中目标）。纯自动 `AllReturnAuto.eligible` 不算显式。纯字符串查询、可在 transform 内安全调用。
- `wanted()`：
  - 隐藏类先归一化基类名；**移除 `healthCheat` 绕过**：旧 `!drillCovers && !disguised && !healthCheat` 让"来源 mods + 覆写读血"自动剥整条死亡链（omnimobs BossEntity 0 血根因）；现在隐式来源必须落在 `drillCovers`（onlyDrillScope=false 的宽模式或 drill 显式）或 disguised 或显式目标里。
  - 隐式来源且字节里没有非读血死亡链方法（只有四件读血）⇒ 直接 false，并打 `[自动-跳过读血覆写]` 节流日志。
- `strip(slash, bytes, loadedClass, allowHealth)`：`allowHealth=false`（自动/隐式）时**原样保留** `m_21223_(getHealth)`、`m_21153_(setHealth)`、`m_21224_(isDeadOrDying)`、`m_6084_(isAlive)` 四件（加入 skipped 列表，日志标注"自动-跳过读血覆写"），只剥其余 `hurt/actuallyHurt/die/remove/kill/isRemoved/setRemoved`；`allowHealth=true`（显式）照旧全剥。日志前缀区分 `[自动-跳过读血覆写]` 与 `[显式-剥覆写]`，ActionLedger 同步标注。
- 保留旧签名 `strip(slash, in)` / `strip(slash, in, loadedClass)`（默认 allowHealth=true）与 `wanted` 公共行为；新增 4 参重载。

### 11. `SealGate.java` / `SealVerify.java`

- `sameAsSealed` / `rememberSealed` / `markSealedOnce` / `SealVerify.record` 在隐藏上下文中跳过：隐藏类字节不写进同名真类的封印摘要/已封记忆/复核基线。

## 四、本机验证

环境：OpenJDK 17.0.21.1 aarch64（`/usr/lib/jvm/java-17-openjdk-arm64`），`-Dtb.test=1 -Dtb.bootQuiet=0 -Dtb.stateDir=/tmp/hiddentest/state -Dtb.logFile=/tmp/hiddentest/agent.log -Dtb.native.so=/tmp/hiddentest/libtbjvmti.so`，完整 `-javaagent:agent/out/terminalbane-agent.jar=/tmp/hiddentest/agent.properties`。

夹具：`/tmp/hiddentest/mods/hiddenmod.jar`（模拟 SuperSteve：`plz.lizi.supersteve.entity.SuperSteveEntity` 用 `Lookup.defineHiddenClass` 定义自身字节的隐藏副本，含 `shield()Z` 与 `getHealth()I`）；harness 源码/配置/3 次日志已复制到 `agent/out/hidden-test/`（HiddenHarness.java、agent.properties、run1..3.out、run1..3.agent.log）。

构建命令：

```bash
cd '/root/mc terminalbane/TB-源码-20261213/agent'
LC_ALL=C.UTF-8 LANG=C.UTF-8 bash build/build-agent.sh   # 本机 locale 为 POSIX，javac 需 UTF-8（中文路径）
```

（native 需先按 §二 重编 .so 并 encrypt_so.py；本次已完成，构建脚本自动把 .enc 打进 jar。）

测试命令（harness 编译见 agent/out/hidden-test/README 或下方）：

```bash
J=/usr/lib/jvm/java-17-openjdk-arm64
$J/bin/javac -encoding UTF-8 -cp 'agent/build-work/classes:agent/third_party/asm-9.9.1.jar' \
  -d /tmp/hiddentest/build/classes /tmp/hiddentest/src/com/terminalbane/agent/HiddenHarness.java
$J/bin/java -Dtb.test=1 -Dtb.bootQuiet=0 -Dtb.stateDir=/tmp/hiddentest/state \
  -Dtb.logFile=/tmp/hiddentest/agent.log -Dtb.native.so=/tmp/hiddentest/libtbjvmti.so \
  -javaagent:"$PWD/agent/out/terminalbane-agent.jar=/tmp/hiddentest/agent.properties" \
  -cp "/tmp/hiddentest/build/classes:agent/third_party/asm-9.9.1.jar" com.terminalbane.agent.HiddenHarness
```

**结果：连续 3 次全部 `pass=52 fail=1`，无崩溃/无 double free**（run1/2/3 一致；唯一 FAIL 是 D3，见 §五-1）。

关键 PASS（每次均通过）：

- A1–A9：隐藏类初始 hidden、flags `0x24000021` 含隐藏位；`nativeUnhideClass` 返回 1；flags `0x24000021 → 0x20000021`；`Class.isHidden()=false`；`isModifiableClass=true`；第二次调用返回 0 且 flags 不变（位为 0 不写内存）。
- B1–B8：`structuralTargets=plz/lizi/supersteve/entity/SuperSteveEntity`、`allReturnAuto=false` 下 `TBAgent.applyStructuralNow` 真让隐藏类 `shield()` 从 true 变 false（BanePipeline/BytecodeEditor 实际改写；另直接调 `BanePipeline.run(base)` 与 `BaneTransformer.transform(+0x…)` 均返回 1562 B 且 `shield` 字节为 `iconst_0/ireturn`）；隐藏类被解锁；重转换后名字仍能被 `structuralHit` 匹配；`getHealth()`（int，不在 V,Z）保持 100；先前解锁的 hcA 也被改写。
- C1–C10：`applyAllReturnAuto(true)` 扫描纳入已加载隐藏类（3–4 个），`APPLIED` 含归一化基类名，隐藏类 `shield()` 被压平为 false；`applyAllReturnAuto(false)` 后 `APPLIED` 清空，hcC/hcD 均恢复 `shield()=true`，隐藏类保持解锁（名字仍带后缀）。
- E1–E7：`toSlashBase/toDotBase` 与 `structuralHit` 对 `+0x`、`/0x` 类名、带 `/0x` 目标条目、精确基类名全部匹配。
- F0–F10：OverrideStripper 隐式/显式判定：隐式宽模式剥 hurt/die 但保留读血四件（F3/F4）；仅读血覆写的隐式类 `wanted=false`（F5）；`structuralTargets` 显式目标四件也剥（F6/F7/F8）；`onlyDrillScope=true` 下 healthCheat 不再绕过（F9）；`explicitTarget` 归一化隐藏名（F10）。
- 日志证据（run1 `agent.log`）：
  - `[隐藏类解锁] …/0x… ⇒ 已清隐藏位（nativeUnhideClass=1；isHidden 现为 false，可 retransform）`
  - `[隐藏类·可改] 重转换回调 name=plz/lizi/.../SuperSteveEntity+0x… ⇒ 归一化基类=plz/lizi/.../SuperSteveEntity`
  - `[全返回·打开即生效] 完成：enable=true｜命中=5（跳过=1916）｜成功=5｜隐藏类=4｜隐藏lambda跳过=77`
  - `[全返回·打开即生效] 完成：enable=false｜命中=6｜成功=6｜隐藏类=5`
  - `[修626-W D1 剥覆写][自动-跳过读血覆写] … 删掉死亡链覆写 2 个⇒[hurt, die]｜跳过=[getHealth, setHealth, isDeadOrDying, isAlive]`
  - `[修626-W D1 剥覆写][显式-剥覆写] … 删掉死亡链覆写 6 个⇒[getHealth, setHealth, isDeadOrDying, isAlive, hurt, die]`
  - `[隐藏类周期扫描] 发现 1 个新隐藏类目标（自动=1）⇒ 已 unhide+retransform 成功=1`

## 五、已知限制与风险

1. **D3（全返回打开后新 define 的隐藏类自动压平）未达预期**：`HiddenClassWatch` 会把它解锁并 retransform（`why=hidden-watch`），但若其基类名此前已被正常类/隐藏类处理并记入 `SealGate.sealedOnce`，`BanePipeline` 的 `R_RESEAL_THROTTLE`（`sealedOnce(base) && !allowReseal(base)`，默认同类 5s/全局 2 次每秒）会提前 return null ⇒ 该隐藏类本轮**未改写**（只解锁）。harness D3 即此场景（FAIL）。当前取舍：**不回退/不绕过该节流**，因为本机 harness 中"绕过节流 + 隐藏类重复进管线"曾稳定触发 JVM `double free or corruption (out)`；稳定性优先。缓解：关闭再打开全返回（`applyAllReturnAuto(true)` 立即扫描）或等节流窗口后再次触发登记/重转换即可压平；`sealEmergencyRewrite` 对命中隐藏类会先解锁再走 `RetrofitExec.batch`（同样受 `allowReseal` 影响）。后续若要补 D3，建议给隐藏类引入独立于真类的重封节流键（如 `base + "#hidden"`）并先通过多轮稳定性测试。
2. **重复处理与崩溃**：21:42 版曾在 `applyAllReturnAuto(true)` 处理隐藏类时崩溃（glibc `double free or corruption`，可复现）；已做三件事：①回退"隐藏类绕过重封节流"（稳定性优先）；②新增隐藏类双通道去重（`HiddenAccess.hiddenDuplicate`，500ms + 配置签名，`BaneTransformer` 入口跳过第二份回调，计数 `HIDDEN_DEDUP`）；③`runAllReturnAuto` / `sealEmergencyRewrite` / `retrofitClassesByNames0` / `HiddenAccess.unhideAndRetransform` 共用 `TBAgent.class` 锁串行，`HiddenClassWatch` 在批量全返回运行期间让路，已处理 Class 去重。最终 jar 连续 3 次完整 harness 无崩溃。**未再启用**节流绕过；若未来改动这些路径，必须重复 3 次以上 harness 稳定性回归。
3. **重转换改变隐藏类显示名**：重转换后 `Class.getName()` 可能由 `pkg.Cls/0x…` 变 `pkg.Cls+0x…`（本机观测仍为 `/0x…`，CFLH 名为 `+0x…`）；**重转换前已生成的 JDK 生成式反射访问器（GeneratedMethodAccessor）可能因按旧名解析而失效**（harness 因此改用重转换前缓存的 MethodHandle）。真机上 SuperSteve 走虚分派/MethodHandle 风险低；我方不能依赖重转换后对隐藏类做 `getDeclaredConstructor()` 等会触发名字解析的反射。重转换后隐藏位保持清零（不重新置回），名字后缀保留；如需恢复隐藏语义需另行实现（未做）。
4. **PD 语义**：隐藏类自己的 PD 在本机实测为 lookup 类 PD（`/mods/xxx.jar`）；若为空则按父类/接口链回退。若隐藏类与宿主模组类/接口链都拿不到 CodeSource（例如仅继承原版类），`AllReturnAuto.eligible` 可能为 false（不会被自动全返回纳入）；显式 `structuralTargets` 按基类名不受影响。
5. **AppClassLoader 第三方闸**：`LoadedIndex.retransformAllowed` 仍拒绝 AppClassLoader 下的第三方类（Forge 事件重建父类解析风险）；若隐藏类由 AppClassLoader 加载且非白名单，解锁后仍会被跳过（`HiddenAccess.unhideAndRetransform` 会记 `hiddenRtGate` 节流日志）。真实 FCL/Forge 的 mod 类通常由 ModLauncher/TransformingClassLoader 加载，不触发此闸。
6. **BootQuiet 门**：`BanePipeline` 的 469 就绪前静默门不豁免 `structuralTargets/allReturnAuto`（与既有行为一致）；启动早期（BootQuiet 未结束）不会改写未点名类。真机在进世界后开启全返回不受影响；离线 harness 使用 `-Dtb.bootQuiet=0` 模拟就绪后。
7. **隐藏 lambda 跳过**：自动全返回与周期扫描跳过 `$$Lambda`/`__X_` 隐藏生成类（避免压平 `Runnable.accept` 等回调）；显式 `structuralTargets` 若直接写这类基类名，BanePipeline 仍可处理（不在此豁免）。
8. **native 布局依赖**：偏移（mirror+16=Klass*、Klass+164=_access_flags）仅针对 JDK17 aarch64；其他 JVM 版本/架构可能读错（`hiddenRetransformSupported()` 通过 `classFlagsRead` 能否读到非负值做粗探，但不能严格校验布局）。FCL 的 OpenJDK 17.0.10 与容器 17.0.21 均为同一布局（lead 本机 /tmp/hprobe + 本次 harness 双验证）。native 不可用/失败时全部安全降级返回 0/false。
9. **测试环境副作用**：首次 harness 运行在配置加 `logFile=/tmp/...` 之前，曾按默认配置把带 `[TEST]` 标记的数行测试日志追加到设备路径 `/storage/emulated/0/FCL/terminalbane-agent.log`（未修改任何设备配置/属性/人机文件；后续运行均用 `-Dtb.stateDir` 与 `logFile=/tmp/hiddentest/agent.log` 隔离）。

## 六、回滚

- 设备侧回滚（lead 整合后）：换回装机旧 agent jar（构建日志显示旧装机 md5 `de4298c6bdd8e948e2b09dfb6f3f25ed`，1209643 B）；本次未部署、未改设备文件。
- 功能开关：`allReturnAuto=false` / 清空 `structuralTargets` / 关闭 `stripOverridesAuto` 即可停用对应行为；本次**没有新增任何配置键**，旧 properties 完全兼容。
- native 为增量导出（原有导出/行为未变）；回退只需还原 `tb_jvmti.c` 并重编 `.so`/`.enc` 重新打包；Java 侧 `HiddenAccess/NativeBridge` 在 native 缺失时安全降级（unhide 返回 false，不会抛）。
- 与 mod 侧接口：`TBAgent.hiddenRetransformSupported()`（public static boolean，旧 agent 无此方法 ⇒ 反射 NoSuchMethodException ⇒ 按不支持处理）；`applyAllReturnAuto(true/false)`、`applyStructuralNow(Async)` 语义保持，隐藏类通过基类名与显式目标登记（allreturn-controller 已对齐）。
