# TerminalBane（终端断罪）

Minecraft Java Edition **1.20.1 / Forge 47.x / Java 17** 的观测台与秒杀模组，配套 JVM 级硬拦截 javaagent 和 Android 控制台 APK。定位是单机 / 私服研究台。

## 最新上传：2026-12-28

| 内容 | 位置 | 说明 |
|---|---|---|
| 当前源码 | [源码/README.md](源码/README.md) | mod、agent、console APK 三件套源码与构建脚本 |
| 发布产物 | [发布/20261228/README.md](发布/20261228/README.md) | 最新 mod / agent JAR、console APK、校验和 |
| 过程记录 | [记录/20261228/README.md](记录/20261228/README.md) | 交接单、兼容修复复测说明、规则与审计记录 |

### 本次对应版本

| 组件 | 文件 | 大小 | MD5 |
|---|---|---|---|
| mod | `TB-mod-compat2-20261228.jar` | 4,580,925 B | `2a80570fd8569bb701f5e32ff7544f2e` |
| agent | `TB-agent-compat3-20261228.jar` | 1,293,408 B | `bcd692ee78b609372b9fb35190b73497` |
| console | `terminalbane-console-1.8.27.apk` | 149,895 B | `a7721c76b5b62d60a61ef0c11928daa3` |

- 这组 mod + agent 是 `2026-12-28` 的兼容修复组合；详见 [复测说明](记录/20261228/复测说明.md)。
- **2026-12-28 快照替换了 `源码/` 下的 2026-10 旧源码**；旧版本仍可在 Git 历史中查看。
- 本次新增内容不包含第三方模组/逆向样本、构建缓存、设备日志、含 token 的运行配置和 APK 签名 keystore。
- 仓库原有的历史文档、工具和逆向资料未在本次改动中删除。

## 常驻约定

协作与安全约定见 [AGENTS.md](AGENTS.md)；原有项目总览见 [docs/00-交接总览.md](docs/00-交接总览.md)。两处内容写于较早阶段，当前版本状态以本页和 [记录/20261228/HANDOFF.md](记录/20261228/HANDOFF.md) 为准。
