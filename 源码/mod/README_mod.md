# TerminalBane · 终端断罪（规则通用化版）

> Minecraft Java Edition **1.20.1** + **Forge 47.x** + **Java 17**（FCL / Android 可运行）。
> 本模组提供通用的处决、改血、范围清理、防御与观测能力；不按具体第三方 Mod 的包名、类名、方法名、字段名、命名空间或线程名做运行时定位/分类。
>
> 当前版本：**2026-12-27 逆向吸收未殃 2.6.1 + 全返回热修 + 重复动作封印/服务端卡线程修复**（`terminalbane-1.0.0.jar`，4,435,691 B，MD5 `7b1e841b18384e4f63762d439b0bfeee`，SHA-256 `f534a939160ce20be39cb2552126734dd44738023a750817a7f98dc3416e6740`）；配套 agent `51410c423fe7e33336b1bc5ee5829d22`（1,270,641 B）。
> 自 2026-12-27 起新增通用附着生命状态探测（对象图 + alive/health/damage 行为）、嵌套对象图血量字段清零、通用 UUID 血统续命闸与 C12 通用化构建门禁（见 [通用化加强-20261227.md](<../../记录/20261228/通用化加强-20261227.md>)）；同日逆向吸收未殃 2.6.1 后新增自有注册项自愈+查询回退、背包直接移剑窄版拦截、处决点邻接豁免+EntityType、loadingInbox 清理与处决前停使用态（见 [吸收未殃-20261227.md](<../../记录/20261228/吸收未殃-20261227.md>)）。**热修**：全局全返回启动不再强制开启（默认关、按配置同步）；agent 对 Mixin/MixinExtras/配置插件等加载期基建加了通用自动护栏，详见 [本局修复-20261227-全返回误伤Mixin与渲染优化模组.md](<../../记录/20261228/本局修复-20261227-全返回误伤Mixin与渲染优化模组.md>)。**第二轮**：重复动作闸支持封非 void/多帧/外层优先，EchoLoopGuard 自动封非服务端同栈循环，PlayerArgGuard 跳过防御类/方法并按玩家缓存，健康钩子反射缓存去重，PauseScreen 不再误报/误打断，用户按键打开的第三方面板不再因重复弹出被封禁，详见 [本局修复2-20261227-封印重复动作与服务端卡线程.md](<../../记录/20261228/本局修复2-20261227-封印重复动作与服务端卡线程.md>)。

## 一、定位与边界

- 处决/改血：左键单体、右键范围、连锁、改血起钉、通用字段/同步层写入、通用附着状态对象（按对象图 + 生命行为识别）与嵌套血量字段清零、通用 UUID 血统续命闸、死亡态处理。
- 通用化回归：`tools/attached-selftest/run.sh`（8 项 PASS）、`tools/registry-selftest/run.sh`（32 项 PASS）、`tools/check-rule-generic.py`（C12 门禁，扫描运行时代码/资源不得重新出现具体第三方身份）。
- 防御：自身实体/玩家状态保护、事件与读取层兜底、物品与界面守卫、异常与卡顿留证；自有剑注册项内存自愈与查询回退（只守我方条目）、第三方直接移剑/清空窄版拦截、处决点邻接同族豁免与 EntityType 匹配、loadingInbox 清理。
- 观测：K 界面、自检、时序/帧耗时/状态台账。
- 通用策略：仅使用 Minecraft/Forge 事件与公开 API、公开实体类别/状态、标签/权限、自有 ERASED/PROTECTED 状态与用户显式配置；不修改或删除第三方 Mod 文件、资源、存档。
- 第三方兼容：运行时不点名具体第三方实现；历史上以“锁定目标 Mod”为目的的反射、编码复刻、锚点/真值对象适配、内置盟友/优化器/敌对方法名单均已移除或改为通用结构/行为策略。规则依据见工作区根目录的 [规则复核-20261226.md](<../../记录/20261228/规则复核-20261226.md>)、[Minecraft-MS-Mod-Doc-规则备忘.md](<../../记录/20261228/Minecraft-MS-Mod-Doc-规则备忘.md>)、[规则通用化整改-20261226.md](<../../记录/20261228/规则通用化整改-20261226.md>)。

## 二、目录

```
TB-源码-20261213/mod/
├── mod_src/com/terminalbane/   Java 源码（通用核心、客户端 UI、Mixin、GameTest）
├── mod_res/                    mixin 配置、资源、coremod JS、AccessTransformer
├── mod_tex/                    纹理资源
├── tools/                      check-consistency.py、check-quotes.py、自测脚本
├── docs/                       事件优先级表等实现文档
├── build-mod.sh                容器内 staging + Gradle 构建 + 产物校验
└── README_mod.md               本文件
```

## 三、构建（容器内）

```bash
cd '/root/mc terminalbane/TB-源码-20261213/mod'
GRADLE=/root/.gradle/wrapper/dists/gradle-8.7-bin/bhs2wmbdwecv87pi65oeuq5iu/gradle-8.7/bin/gradle \
  bash build-mod.sh
```

- 构建前运行引号词法预检、`tools/check-rule-generic.py`（C12）与 `tools/check-consistency.py`（C1–C11）。
- 产物优先取 `build-mod/build/reobfJar/output.jar`，同时复制到 `mod/out/terminalbane-1.0.0.jar`。
- 最新一次构建（第二轮）：mod `BUILD SUCCESSFUL in 2m 50s`；agent 构建成功（影子签名门禁通过，1 条既有 WARN）；门禁 **FAIL 0 / WARN 0**，C12（mod 915 / agent 962 文件）命中 0，最长方法 1025 行（上限 1030），编译警告 32 条；`registry-selftest` **PASS=32 / FAIL=0**，`attached-selftest` **PASS=8 / FAIL=0**，`/tmp/tbmodtest/run.sh` **PASS=15 / FAIL=0**，`gen-mixin-ids.py --check` 211 项一致（事件表 106 项）。
- 说明：Gradle 的 `test` 为 `NO-SOURCE`；GameTest 属于另行运行的动态验证，本轮未启动游戏执行。

## 四、安装 / 回滚（手机 FCL）

- 模组目录：`/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar`
- agent（可选）：`/storage/emulated/0/FCL/terminalbane-agent.jar`
- 2026-12-27 12:55 第二轮已安装：mod MD5 `7b1e841b18384e4f63762d439b0bfeee`（4,435,691 B）；agent MD5 `51410c423fe7e33336b1bc5ee5829d22`（1,270,641 B）；设备 `terminalbane.properties` 中 `allReturnEnabled=false`、`screenPurge=false`、`screenBanGuard=true`、`repeatActionBrake=true`；agent `echoLoopGuard=true`、`allReturnAuto=false`；本轮未改配置。
- 安装前备份：mod `*.bak-20261227-pre-round2`（上一版 c24baa…）、`*.bak-20261227-pre-mixinfix`（bff14…）、`*.bak-20261227-pre-absorb`（8439e329…）；agent `terminalbane-agent.jar.bak-20261227-pre-round2`（上一版 59e28f…）、`*.bak-20261227-round2a`（中间版 bc810/a51c…）、`*.bak-20261227-pre-mixinfix`（4447…）与更早 `*.bak-20261226-ruleclean`；配置备份在工作区 `逆向-未殃-20261227/pre-edit-fix1/`。
- 安装/替换前请完全退出 FCL；回滚时用对应备份覆盖并重启即可。**回滚到 `pre-round2` 会回到仍会卡 20 分钟/PlayerArgGuard 风暴的版本；仅在需要取证时使用。**
- 热修前若需可玩的旧基线，可用 `bak-20261226-ruleclean` 的 mod/agent 与配置，但会撤销上一轮通用化整改，慎用。

## 五、配置与开关

- 配置界面：K → 通用/攻击/防御/全局拦截/应急等页；所有高风险行为均有配置开关。
- 默认/模板配置中第三方名单为空；仅在用户显式填写时生效。
- **全局全返回（G/控制器/K 界面）自 2026-12-27 热修起默认关**：启动只按配置同步，不再强制开启；需要时请进游戏后显式开启。agent 已对 Mixin/MixinExtras/配置插件加通用自动护栏，但全局自动仍会压平其它第三方类，建议保持关闭或只用单目标。
- 通用“全返回/字节码拦截/全局拦截”能力仍属于强干预范围，建议只在明确授权、且理解对其它 Mod 影响的世界中使用；规则最严口径下的争议与残余风险见整改报告。

## 六、历史资料

- `docs/`、工作区根目录的协议/逆向/诊断/修复记录属于历史研究或审计材料，只作留档，不作为当前默认行为或新功能设计依据；不得把其中的第三方类名/方法名重新写回运行时代码或默认配置。
