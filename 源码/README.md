# TerminalBane 源码快照（2026-12-28）

本目录是工作区 `TB-源码-20261213/` 在 2026-12-28 的快照，包含当前 **mod / agent / console APK** 三件套的源码、构建脚本与源码侧文档。最新编译产物见 [发布/20261228](../发布/20261228/README.md)。

## 目录

```
源码/
├── build-all.sh / fetch-deps.sh   一键构建与依赖获取
├── mod/                            Forge 1.20.1 模组
│   ├── mod_src/                    Java 源码（通用核心、客户端 UI、Mixin、GameTest）
│   ├── mod_res/、mod_tex/          Mixin 配置、资源、纹理
│   ├── tools/                      门禁与离线自测
│   ├── docs/                       事件优先级等实现文档
│   ├── gradle/、build.gradle       构建配置
│   └── build-mod.sh
├── agent/                          javaagent（JVMTI ClassFileLoadHook）
│   ├── agent/                      Agent Java 源码
│   ├── mod_src/                    与 mod 同版本的只读影子源码（供签名审计）
│   ├── build/、third_party/        构建脚本、影子文件、ASM
│   └── native/                     JVMTI 原生源码与产物
├── apk/                            Android 控制台（aapt2 + javac + D8 手工构建）
│   ├── apk/                        AndroidManifest 与 Java/res 源码
│   ├── build/                      构建、校验脚本
│   └── docs/                       APK 与桥协议说明
├── docs/                           工作区根级设计/兼容性文档
├── tools/                          工作区根级工具
└── README-构建依赖补全.md、构建说明.md 等
```

## 本次未纳入的文件

- `mod/build-mod/`、`mod/.gradle/`、`mod/out/`、`mod/logs/`：Gradle 构建缓存与构建产物；
- `agent/out/`、`agent/build-work/`：Agent 构建产物与中间目录；
- `apk/out/`、`apk/third_party/`：APK 构建产物，以及约 51 MB 的 `android.jar` / `r8.jar` / `aapt2` 依赖（体积较大，可按下面步骤自行获取）；
- `apk/build/keystore/`：APK 签名密钥，**有意不进入仓库**；
- `__pycache__`、`*.pyc`、日志和临时文件。

最新编译好的 JAR / APK 直接放在 [发布/20261228](../发布/20261228/README.md)，无需重建即可取用。

## 构建

需要 JDK 17（ForgeGradle 6 不接受 18+）与 Gradle 8.7。仓库内保留了 Gradle wrapper 与 Agent 使用的 ASM。

```bash
# 在仓库根目录执行；首次构建可能需要联网拉取 Forge/Minecraft 依赖
cd 源码
bash build-all.sh mod agent
```

单独构建：

```bash
# mod：产物在 mod/out/ 与 mod/build-mod/build/reobfJar/
cd 源码/mod && bash build-mod.sh

# agent：产物在 agent/out/terminalbane-agent.jar
cd 源码/agent && bash build/build-agent.sh

# APK：需要先备好 build/keystore 与 third_party/android-34/android.jar、third_party/r8.jar
cd 源码/apk && bash build/build-apk.sh
```

`fetch-deps.sh` 的依赖清单与校验见 [README-构建依赖补全.md](README-构建依赖补全.md)、[构建说明.md](构建说明.md)。

## 版本说明

- 当前发布：mod `TB-mod-compat2-20261228.jar`（MD5 `2a80570fd8569bb701f5e32ff7544f2e`），agent `TB-agent-compat3-20261228.jar`（MD5 `bcd692ee78b609372b9fb35190b73497`）。
- 子目录中的 `mod/README_mod.md`、`agent/README_agent.md`、`apk/README-源码包.md` 是各组件较早阶段的说明；其中手写的旧 MD5 / 旧版本号不代表本次发布，当前产物以发布目录与 [2026-12-28 复测说明](../记录/20261228/复测说明.md) 为准。
- `agent/mod_src/` 是供 `shadow-sig-audit` 比对的只读镜像，实际 mod 编译输入是 `mod/mod_src/`；两者由同一版本源码复制而来。
- 为便于在仓库内浏览，上传版 `mod/README_mod.md` 中 7 处原本指向工作区根目录的文档链接已改指向 `记录/20261228/` 下的同名文件；其余内容未改。

## 安全边界

- 仅供单机 / 私服研究台使用；运行前阅读 `记录/20261228/` 中的规则与危险开关记录。
- 不要把真实密钥、token、签名密钥或设备日志提交回本仓库。
