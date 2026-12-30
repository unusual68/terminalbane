# TerminalBane 构建依赖补全 · 2026-12-13

> 结论：三份源码包原本都差"最后一块外部依赖 / 构建配置"，补齐后**从零一键构建全部通过**，
> 且 APK 与包里自带的 `terminalbane-console-1.8.27.apk` **内容摘要逐字节一致**
> （`4cdaaf35c7006d0f516bb70dfde0d55e`）——说明钉的依赖版本就是当初出货用的那一套。

---

## 一、诊断：到底缺什么

| 组件 | 缺的东西 | 原来会怎样 | 补法 |
|---|---|---|---|
| **mod**（Forge 1.20.1） | `gradlew` / `gradlew.bat` 不存在（README 却要求 `./gradlew build`）；`build.gradle` 没有源码编码设置；`core/SafeModeMixinPlugin` 用 ASM 但只"蹭"Forge 的传递依赖 | 只能自己找系统 gradle；非 UTF-8 locale 下 javac 报 `unclosed character literal`；Forge 换 ASM 大版本就可能编译失败 | 补 8.7 wrapper 全套；UTF-8 写进 `build.gradle`；显式 `compileOnly org.ow2.asm:asm(-tree):9.7` |
| **agent**（javaagent） | 不缺（`third_party/asm-9.9.1.jar` 已在包内）；只是版本没写死在脚本外 | 无 | 校验 sha256 并在 `fetch-deps.sh` 里钉版本 |
| **APK**（控制台） | `android.jar`（API 34）、`r8.jar`、`aapt2`、`baksmali.jar` **四个全不在包内**（脚本注释自己写了"不在本包内，约 43MB"） | `build-apk.sh` 第一段直接 `exit 1`；`verify-apk.py` 因缺 baksmali 整段 SKIP | 全部 vendored 进 `apk/third_party/`，并让两个脚本**默认优先用它** |

另外两处脚本级缺口（不补会"构建成功但流程断"）：

1. `build-mod.sh` staging 时只拷了 `build.gradle`，没拷 wrapper ⇒ README 的"方式 B（`./gradlew`）"跑不通；
2. `verify-apk.py` 的 `BAKSMALI` / `AAPT2` 默认值只认 `/usr/share/apktool` 和 PATH ⇒ 用 `third_party` 构建成功后校验仍报"缺 aapt2"。

---

## 二、依赖清单（版本 + sha256 全部钉死）

| 文件 | 版本 | 来源 | sha256（前 16 位） | 用于 |
|---|---|---|---|---|
| `apk/third_party/android-34/android.jar` | Android 14 / API 34（platform-34-ext12_r01） | `dl.google.com/android/repository/` | `cacbe3424c397500` | APK 的 javac `-bootclasspath`、D8 `--lib` |
| `apk/third_party/r8.jar` | **R8/D8 8.5.35** | Google Maven `com.android.tools:r8` | `4733945987ee0a84` | dex 编译（8.7/8.9/8.11 产出的 dex 与出货包不一致，只有 8.5.35 逐字节相同） |
| `apk/third_party/aapt2` | build-tools 34.0.0（linux-x86_64） | `dl.google.com/android/repository/build-tools_r34-linux.zip` | `760aa057e89e3940` | 资源编译/链接、`badging` 校验 |
| `apk/third_party/baksmali.jar` | smali 2.5.2（baksmali + dexlib2 + util + guava 27.1 + jcommander 合并成可执行 jar） | Maven Central，`fetch-deps.sh` 现拼 | `79dd50a15b7e691c` | 校验脚本反汇编 dex |
| `agent/third_party/asm-9.9.1.jar` | ASM 9.9.1 | Maven Central | `6f3828a215c92005` | agent 字节码改写（构建时重定位到 `com.terminalbane.shaded.asm`） |
| `mod/gradle/wrapper/gradle-wrapper.jar` + `gradlew` | Gradle **8.7**（bin） | services.gradle.org | wrapper jar `cb0da6751c2b7539` | ForgeGradle 6 只吃 Gradle 8.x（9.x 会直接失败） |

工具链：**JDK 17.0.21.1+2（Temurin）**——mod 的 ForgeGradle 6 必须 17；APK 的 `-source 8 -bootclasspath` 也需要 17。
JDK 不进包（约 190 MB），`build-all.sh` 会自己找 17；找不到时按提示下载。

Forge 侧依赖（ForgeGradle 6 插件 + MC 1.20.1 + Forge 47.4.20 + MCP 映射）由 Gradle 首次构建自动拉取，
约 1–2 GB，**不随包携带**，也不该塞进源码包。

---

## 三、实测结果（本机 Linux x86_64，全部真跑）

| 组件 | 命令 | 结果 | 产物 | md5 / 内容摘要 |
|---|---|---|---|---|
| mod | `bash build-mod.sh` | `BUILD SUCCESSFUL`（首次 4m42s 拉 Forge，二次 24s）；`check-quotes`/`check-consistency` 门禁通过；reobf SRG 校验通过 | `terminalbane-1.0.0.jar` 4,020,337 B | `c7c0fffeee266de0186f91f56f4cf61f`（2026-12-16 判据第二轮修复） |
| agent | `bash build/build-agent.sh` | 311 类重定位对账 311→311；`org/objectweb/asm` 条目 0、shaded 40；指纹完整性 1 | `terminalbane-agent.jar` 1,044,800 B | `008d49f90e9b3ffbb5388385fdcd4836`（2026-12-16 判据第二轮修复） |
| APK | `bash build/build-apk.sh` + `verify-apk.py` | 7/7 步全过；`APK_VERIFY_OK`（结构/版本/签名/dex 契约/协议串全 PASS） | `terminalbane-console-1.8.27.apk` ≈149.9 KB | 内容摘要 `4cdaaf35c7006d0f516bb70dfde0d55e`（整包 md5 每次构建都变，见下） |

两条可复现性证据：

- **mod**：同一份源码连续两次构建 md5 都是 `eb18dad4…`（`preserveFileTimestamps=false` + `reproducibleFileOrder=true` 生效）。
- **APK**：与包内原产物对比，**内容摘要（排除 META-INF 签名块）完全相同**：
  `4cdaaf35c7006d0f516bb70dfde0d55e`。全包 md5 不同只因为 `META-INF/*.RSA` 里的 `signingTime`（jarsigner 强制写入）。
  这也反证 r8 必须钉 **8.5.35**：8.7.18 / 8.9.35 / 8.11.18 的 dex 分别是 316,484 / 316,704 / 316,720 B，只有 8.5.35 是 316,492 B 且 md5 与出货包一致。

agent 的 jar 大小与说明文档里手写的 `36d5f9d5 / 1,026,222 B` 不同，属于文档手写值与源码漂移（包内没有原始产物可比对），
以构建自动生成的 `out/BUILD-INFO.txt` 为准。

---

## 四、怎么用

```bash
# 0) 环境：JDK 17（必须）+ 联网首次拉 Forge
# 1) 校验/补齐包内依赖（缺什么补什么；--check 只查不下载）
bash fetch-deps.sh --check
bash fetch-deps.sh

# 2) 一键构建三端（产物统一落到 out/，并打印 md5）
bash build-all.sh
bash build-all.sh mod agent     # 只构建指定组件

# 3) 单独构建（与原脚本完全兼容）
bash mod/build-mod.sh
bash agent/build/build-agent.sh
bash apk/build/build-apk.sh && python3 -B apk/build/verify-apk.py
```

`build-all.sh` 的环境探测：`JAVA_HOME` 不是 17 时会自动在 `/root/tools/jdk-17*`、`/usr/lib/jvm/java-17*`、
`~/.sdkman/.../17*` 里找；Gradle 只认 8.x（系统装的是 9.x 时自动退回 `mod/gradlew`）。

---

## 五、本次改动文件清单

| 文件 | 改动 |
|---|---|
| `mod/build.gradle` | + `compileOnly org.ow2.asm:asm:9.7` / `asm-tree:9.7`；+ `tasks.withType(JavaCompile){ options.encoding='UTF-8' }` |
| `mod/build-mod.sh` | staging 时一并拷贝 `gradlew`、`gradlew.bat`、`gradle/wrapper/` |
| `mod/gradlew` `mod/gradlew.bat` `mod/gradle/wrapper/*` | 新增 Gradle 8.7 wrapper 全套 |
| `apk/build/build-apk.sh` | `AAPT2` 解析顺序改为：环境变量 → `third_party/aapt2` → PATH |
| `apk/build/verify-apk.py` | `AAPT2` / `BAKSMALI` 默认值改为优先 `third_party/` |
| `apk/third_party/**` | 新增 android.jar、r8.jar、aapt2、baksmali.jar |
| `fetch-deps.sh` | 新增：钉版本 + sha256 校验的一键依赖补齐脚本 |
| `build-all.sh` | 新增：JDK17/Gradle8 探测 + 三端顺序构建 + 产物归集 |
| `out/**` | 本次构建产物 + 三份 BUILD-INFO |

源码一行未改（`mod_src/`、`agent/`、`apk/src/` 全部原样），只动构建链。
四处修改的逐行 diff 放在 `patches/`（01–04），新增文件就是 wrapper、`third_party/`、两个脚本与本文。

---

## 六、注意事项

- `apk/third_party/aapt2` 是 **linux-x86_64** 二进制；在 macOS/ARM 上构建时删掉它，改用 `AAPT2=` 指定本机 build-tools 的 aapt2（或直接 `apt install aapt2`）。
- APK 整包 md5 永远不可复现（签名时间戳），比对"是不是同一份代码"请用内容摘要（`verify-apk.py` / `BUILD-INFO.txt` 里的 `内容摘要`）。
- mod / agent 的字节级可复现依赖**同一个 JDK 17.0.21.1+2**；换 JDK 补丁号可能改变 class 文件（尤其 lambda/字符串拼接），md5 会变，但源码语义不变。
- `baksmali.jar` 是 5 个 jar 现拼的，重拼时条目时间不同 ⇒ sha256 可能变化，功能等价；`fetch-deps.sh` 会提示这一点。
- mod 的 GameTest（`gradle runGameTestServer`）需要额外跑服务端，未在本次构建中执行；本次只做编译 + reobf 校验。

---

## 七、ARM64（aarch64）容器补全与实测 · 2026-12-15

本次在 **Linux aarch64**（Ubuntu 24.04 / Android 内核，8 核 / 5 GB 内存）容器里从零重建三端时补的环境与脚本：

| 项 | 原状态 | 补法 |
|---|---|---|
| JDK 17 | 容器里没有任何 Java | `apt-get install openjdk-17-jdk-headless`（Ubuntu 17.0.21.1+2 / arm64，与包内 BUILD-INFO 的 javac 版本一致），`build-all.sh` 自动在 `/usr/lib/jvm/java-17-openjdk*` 发现；`fetch-deps.sh --jdk` 现在按 `uname -m` 自动选 `linux-x64` / `linux-aarch64` |
| aapt2 运行环境 | 包内 `aapt2` 是 **linux-x86_64**，aarch64 上无法直接执行 | 新增 `apk/build/aapt2-run.sh` 统一入口：x86_64 直跑，aarch64 自动改用 `qemu-x86_64`；`build-apk.sh` 与 `verify-apk.py` 默认走它。运行环境 = `apt-get install qemu-user` + `dpkg --add-architecture amd64` + `libc6:amd64 libstdc++6:amd64 zlib1g:amd64`（amd64 源需指向 `archive.ubuntu.com`，不能只留 `ports.ubuntu.com`） |
| aapt2 可执行位 | `unzip` 会还原 +x，但 python zipfile 解包不会 | `fetch-deps.sh` 校验后自动 `chmod +x`；`aapt2-run.sh` 内也兜底补一次 |
| 中文路径 + POSIX locale | JVM `sun.jnu.encoding=US-ASCII` 时读不了带中文的 jar 路径（`java.nio.file.NoSuchFileException`），wrapper 起不来，`build-all.sh` 在探测 Gradle 时静默退出 | `build-all.sh` 顶部强制 `LANG=C.UTF-8 LC_ALL=C.UTF-8`；Gradle 探测失败会给出明确提示而不再静默退出 |
| 带空格路径 | `build-apk.sh` 的 javac `@argfile` 与 D8 类文件列表按空白切分（报 `invalid flag: /root/mc`） | javac 列表逐行加双引号（JDK 9+ 支持）；D8 改用 `find -print0 | xargs -0`。实测本包在带空格目录下也能三端全过 |

本次改动文件（除上一节 2026-12-13 的改动之外）：

| 文件 | 改动 |
|---|---|
| `build-all.sh` | 强制 UTF-8 locale；Gradle 探测失败给提示 |
| `fetch-deps.sh` | `--jdk` 按架构选 Temurin 地址；aapt2 校验后补可执行位；aarch64 检查 qemu/amd64 运行库 |
| `apk/build/aapt2-run.sh` | **新增**：aapt2 统一入口（x86_64 / aarch64+qemu） |
| `apk/build/build-apk.sh` | 默认用 `aapt2-run.sh`；javac `@argfile` 加引号；D8 走 `find -print0 | xargs -0` |
| `apk/build/verify-apk.py` | aapt2 默认走 `aapt2-run.sh` |

### 实测结果（本机 aarch64，JDK 17.0.21.1 / Gradle 8.7）

命令：`bash build-all.sh`（首次 mod 拉 Forge/MC 依赖约 9 分钟、缓存约 700 MB；之后全量约 1 分半）。

| 组件 | 结果 | 产物 | 摘要 |
|---|---|---|---|
| mod | `BUILD SUCCESSFUL`；门禁 `FAIL 0 / WARN 0`；reobf SRG 校验通过 | 4,017,025 B | md5 `72edde905a8dd4f8c18e763eda4c5901`（2026-12-16 判据第二轮修复；与包内 `out/` 一致） |
| agent | 313 类重定位对账通过；ASM 0 残留 / shaded 40 | 1,043,865 B | md5 `0ced96157ad2108932e4c31f63c553e4`（2026-12-16 判据第二轮修复；与包内 `out/` 一致） |
| APK | 7/7 步 + `APK_VERIFY_OK` | 149,844 B（整包 md5 每次随签名时间戳变） | 内容摘要 `4cdaaf35c7006d0f516bb70dfde0d55e` —— 与包内 `out/` 一致 |

结论：三端工具链在 aarch64 上补齐后，**产物与包内 `out/` 逐字节同源**（APK 排除 META-INF 签名块后内容摘要相同），依赖、脚本、构建都可复现。
