# TerminalBane 我方 APK 源码包（2026-12-07 修订 · 修1102-APK 配对码）

> 修订（2026-12-07，修1102-APK）：加「自定义桥密钥 + 配对码」，版本 1.8.14 → **1.8.15**
> （versionCode 68 → 69），详见文末「修1102-APK 改动」。未设自定义密钥时行为与 1.8.14 完全一致。
> 前一版修订（2026-12-02，修1053-APK）：1.8.12 → 1.8.13（versionCode 66 → 67）。

来源：容器沙箱 `terminalbane-apk-src`，由 AI 打包；对应已构建 APK `terminalbane-console-1.8.15.apk`
（md5 `e2bfcf59e9ab91fc613bbe043544b970`，124,689 B）。

这是 TerminalBane 三件套里最后一件：**手机端控制台 APK `com.terminalbane.console`** 的全部源码
（32 个 Java + 3 个资源 XML + `AndroidManifest.xml`，共 36 件）。
另两件在 `terminalbane-mod-src-20261201.zip`（mod）和 `terminalbane-agent-src-20261201.zip`（agent）。

技术栈：**无 Gradle / 无 AGP**，aapt2 + javac + D8（r8.jar）+ jarsigner 手工链路；
`minSdk 21 / targetSdk 28`（走 legacy 存储，能直写 `/storage/emulated/0/FCL`）；
与 mod 侧的桥是 `127.0.0.1:47653` HTTP + token / 请求+响应双向签名（见 `docs/137`）。

## 目录
- `apk/src/com/terminalbane/console/**`：33 个 Java 源码（新增 `CfgSig.java`：与 agent 同算法的配置签名）。
- `apk/res/**`：`values/strings.xml`、`drawable/ic_launcher.xml`、`xml/network_security_config.xml`。
- `apk/AndroidManifest.xml`：清单（版本号唯一来源：versionCode=69 / versionName=1.8.15）。
- `build/build-apk.sh`：**便携构建脚本**（路径已改成包内相对；版本号自动从清单读）。
- `build/build-apk.orig.sh`：原容器脚本（`ROOT=/root/dshamc`，留作对照）。
- `build/verify-apk.py`：原工程 APK 校验脚本（版本/组件暴露面/v1 签名/dex 类与协议串/API21 黑名单）。
- `build/keystore/tb-console.keystore`：签名用自签 keystore（alias/storepass/keypass 都是 `tbconsole`）；
  用同一把钥匙重签名，才能在已装旧版的手机上覆盖安装。
- `docs/137-修756-APK控制台与桥.md`：APK + 桥的设计与协议（背景材料，2026-11-23 版）。
- `产物/terminalbane-console-1.8.12.apk`：打包时已构建的 APK（可直接对照/反编译/装机）。
- `SHA256SUMS.txt` / `FILE-LIST.txt`：逐文件校验/清单。

## 怎么构建（可选）
需要：`aapt2`（系统 PATH；`AAPT2=` 可覆盖）、JDK 17+、python3，以及两个**未随包提供**的依赖（约 43MB）：
- `android.jar`（Android SDK `platforms/android-34/android.jar`，API 34 framework）
- `r8.jar`（D8，来自 Google Maven `com.android.tools:r8` 8.x）
两种给法：放到 `third_party/android-34/android.jar`、`third_party/r8.jar`；
或用环境变量 `TB_ANDROID_JAR=...`、`TB_R8=...`（本机原工程会自动回退到 `/root/dshamc/tools/android`）。

```bash
# 在包根（有 apk/ 的这一层）：
bash build/build-apk.sh
# 产物：out/terminalbane-console-1.8.12.apk
python3 -B build/verify-apk.py out/terminalbane-console-1.8.12.apk   # 完整校验，末尾应打印 APK_VERIFY_OK
```

实测：
- 2026-12-01 用本包在手机上重建成功（1.8.12，与产物逐字节一致）。
- 2026-12-02 沙箱重建（1.8.13，修1053-APK 后）：`verify-apk.py` 全绿（APK_VERIFY_OK）；
  另跑跨端签名交叉验证 16 项全过（`CfgSig` 签出的 `#tb-sig2=` 被**真实 agent jar** 的
  `ConfigSig.verify` 判 OK，不重签判 TAMPERED——见 `产物/指纹.txt` 与修复说明）。
> APK 的 md5 每次构建都会变（dex/签名条目的写入时间不同），所以**不要用 APK md5 判断同源**；
> 判断同源看：清单版本 + 上述三件内容哈希 + 校验脚本结果。

## 读码入口（建议顺序）
| 顺序 | 文件 | 看什么 |
|---|---|---|
| 1 | `apk/src/.../TbApp.java` → `MainActivity.java` | 应用入口、主界面（12.9 万字符大件） |
| 2 | `OverlayService.java` | 悬浮球/悬浮窗服务（9.9 万字符） |
| 3 | `BridgeClient.java` / `BridgeSign.java` / `BridgeTrust.java` / `BridgeReply.java` / `Proto.java` | 与 mod 的 127.0.0.1 桥：请求、双向签名、协议 |
| 4 | `AgentHub.java` / `AgentProps.java` / `FclInjector.java` | agent JAR 管理、properties、FCL 注入 |
| 5 | `Api.java` / `GuardKeys.java` / `Store.java` / `Sessions.java` / `Snapshots.java` | 命令面板、密钥、本地存储 |
| 6 | `LogReader.java` / `Diag.java` / `Trace.java` / `Timeline.java` / `Panic.java` | 日志、诊断、时间线 |
| 7 | `Ui.java` / `LayoutKit.java` / `Skin.java` / `ResizeGrip.java` / `Spark.java` / `Regression.java` / `VersionCheck.java` / 其余 | UI 工具与杂项 |

## 没有包含什么
- mod 源码、agent 源码（各在对应源码包里）；
- 完整工程文档/自检工具/实机日志/运行取证；
- 构建依赖 `android.jar` + `r8.jar`（约 43MB，按上面方式自备）。

原工程仍在容器 `/root/dshamc`；手机存储里另有 2026-11-23 的旧完整源码包
（`/sdcard/TerminalBane-src-new/`，较旧）。

## 校验
```bash
sha256sum -c SHA256SUMS.txt        # 解包/目录内逐文件核对
md5sum -c terminalbane-apk-src-20261201.zip.md5   # 归档核对（在 zip 所在目录执行）
```

## 修1053-APK 改动（2026-12-02）

| # | 文件 | 改动 | 为什么 |
|---|---|---|---|
| 1 | 新增 `CfgSig.java` + `AgentProps` 写后重签 | APK 改 agent 配置后自动重算 `#tb-sig2=`（与 agent 修1050/1052 同算法、同密钥派生），重签失败自动还原备份 | 旧版在 APK 里改任何键，agent 下次启动判"第三方篡改"：14/16 个界面开关（安全键）被回滚，且整份配置被重写成裸 k=v（千行注释全丢）——**APK 配置页实质失效** |
| 2 | `BridgeTrust.checkFingerprint` | 指纹变化**不再写回基线**（旧实现第二次轮询就变回"已固定一致"，告警活不过 3 秒）；新增 `accept()` | TOFU 形同虚设 |
| 3 | `MainActivity` 状态页 | 指纹变化时持续告警 + 显式「接受当前指纹」按钮（合法换 jar 由用户确认）；配置页文案更新（自动重签/antiPurge 写回提醒） | 配合 #2，并把签名行为说在前面 |
| 4 | `AgentProps`/`CfgSig` 原子写 | tmp → fsync → rename | 中途被杀不留下半截配置/错签名 |

对照物（旧版 1.8.12）md5：`6d30bc04cbcb1a991751b8392c19817a`；补丁：`terminalbane-apk-fixes-v1.patch`。

## 修1102-APK 改动（2026-12-07）

对应 mod v41 / agent v21 的「桥密钥可更换」：mod 侧新增
`config/terminalbane/bridge.secret`（或 `-Dtb.bridgeSecret`）两档密钥来源，APK 侧必须能跟。

| # | 文件 | 改动 | 为什么 |
|---|---|---|---|
| 1 | `BridgeSign.secret()`（新增）、`sign()` | 实际密钥 = `tb-console.conf` 的 `bridge.secret=`（8–64 位）优先，缺省回退内置 `tb-990-cp-7f3a9c1d5e`；所有写面/响应验签统一走 `secret()` | 旧 APK 只会用内置密钥；mod 一旦换钥，写面全部 403。换钥不改 App 的要求落空 |
| 2 | `BridgeSign.pairCode()`（新增） | `SHA-256(secret+"\|tb-pair\|v1")` 前 8 位十六进制 | 两端各算一遍对比即可确认同钥，摘要单向、不泄露密钥 |
| 3 | `MainActivity` 状态页 | 显示「配对码 xxxxxxxx ｜ 密钥=自定义/内置默认」，与 mod 自检行 `[修1101 桥] … 配对码=` 对照 | 换钥后一眼看出哪端没跟上 |
| 4 | `AndroidManifest.xml` | versionCode 68 → 69，versionName 1.8.14 → 1.8.15 | 与无配对码的 1.8.14 区分 |

**不换 APK 也能用**：两端都保持内置密钥时，1.8.13/1.8.14 与 mod v41 的签名规范串、密钥、
协议串全部未变（已对 dex/jar 做字节核对）。只有「想换掉内置密钥」才必须换 1.8.15。

换钥步骤：
1. 写 `/storage/emulated/0/FCL/tb-console.conf`：`bridge.secret=<8–64 位>`
2. mod 侧写 `config/terminalbane/bridge.secret`（同一行同值）
3. 重启游戏与 App，比对两端配对码一致；不一致则写面 403。
