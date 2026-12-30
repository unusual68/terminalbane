# TerminalBane 我方 agent 源码包（2026-12-01）

来源：容器 `/root/dshamc/源码/agent`，由 AI 打包；对应已装机 agent `c3935703...`（见 `产物/指纹.txt`）。

这份是上面那个「模组源码包」缺的另一半：**javaagent（硬拦截 agent）的全部源码**，167 个 `.java`。
模组源码包（`terminalbane-mod-src-20261201.zip`）对应 mod `ba8f6fde...`，本包对应 agent `c3935703...`，
两者都在 `/sdcard/Download/DSH-Go/` 下。

## 目录
- `agent/**`：javaagent 源码 167 个 `.java`（包 `com.terminalbane.agent`），其中
  `TBAgent.java` 为 premain/agentmain 入口。
- `README_agent.md`：原工程 agent 说明（第28轮修18 版，能力总览；细节以源码为准）。
- `build/build-agent.sh`：**便携构建脚本**（路径已改成包内相对路径，可直接跑）。
- `build/build-agent.orig.sh`：原容器脚本（`ROOT=/root/dshamc`，留作对照）。
- `build/relocate-asm.py`：构建期 ASM 重定位（`org.objectweb.asm` → `com.terminalbane.shaded.asm`）。
- `build/check-quotes.py`：编译前引号词法预检（原工程门禁，先跑它再编译）。
- `build/mod_core-shadow/`：编译必需的 mod 侧 6 件 Java 8「影子」（缺了编不过；不是 agent 主体）。
- `third_party/asm-9.9.1.jar`：构建依赖 ASM 9.9.1（Maven Central 原包）。
- `产物/terminalbane-agent.jar`：打包时的已构建 jar（= 当前装机版，可直接对照/反编译）。
- `SHA256SUMS.txt` / `FILE-LIST.txt`：逐文件校验/清单。

## 怎么构建（可选；需要 JDK 17+、python3、unzip）
```bash
# 在包根（有 agent/ 和 build/ 的这一层）：
bash build/build-agent.sh
# 产物：out/terminalbane-agent.jar（中间目录 build-work/、out/ 可随时删）
```
脚本保留原工程断言：引号预检 → javac 两趟（`--release 8` + `--release 17`）→ ASM 重定位
→ 产物不得残留原名 ASM → `NeverTouch` 语义指纹必须还在 → 打印与装机版 md5 对照。

实测：2026-12-01 在这台手机上用本包构建，得到
`c3935703e530cae69c4299156b72ae80`（976,341 B），与装机 `/sdcard/FCL/terminalbane-agent.jar`
和本包 `产物/` 里的 jar 完全一致（同源码 ⇒ 同 md5）。

> 注：包内 `mod_src/` 是 mod 主源码的只读镜像（已与 mod 侧同步，仅用于 `build-agent.sh` 的
> 影子签名审计 shadow-sig-audit 比对）；编译输入是 `build/mod_core-shadow/` 的 6 件影子，
> 不编译 mod_src。

## 读码入口（建议顺序）
| 顺序 | 文件 | 看什么 |
|---|---|---|
| 1 | `agent/TBAgent.java` | 入口（premain/agentmain）与总装配 |
| 2 | `agent/BanePipeline.java` / `BaneTransformer.java` | 类加载期改写主流程 |
| 3 | `agent/AgentConfig.java` + `AgentConfigLoader.java` | 配置键、加载与回写 |
| 4 | `agent/BytecodeEditor.java` + `CallFix.java` | 字节码编辑 / 调用点修复 |
| 5 | `agent/NeverTouch.java` | 「世界里的 ASM 永不触碰」边界 |
| 6 | 其余按前缀：`Agent*` 配置/审计、`Boot*` 启动、`Seal*` 封印、`Inject*` 反注入、`Loop*` 防卡死… |

## 没有包含什么
- mod 源码、APK 源码（分别在 `terminalbane-mod-src-20261201.zip` 与原工程里）；
- 完整工程文档、自检工具（`tools/selfcheck.sh` 等）、实机日志、运行取证、设备配置与凭据。

原工程仍在容器 `/root/dshamc`；手机存储里另有 2026-11-23 的旧完整包
（`/sdcard/TerminalBane-src-new/`，较旧，不要当最新用）。

## 校验
```bash
sha256sum -c SHA256SUMS.txt    # 解包/目录内逐文件核对
md5sum -c terminalbane-agent-src-20261201.zip.md5   # 归档核对（在 zip 所在目录执行）
```
