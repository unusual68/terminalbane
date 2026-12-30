# ⚠️ 本目录只有 4 个"影子"文件会进 agent jar

**结论（2026-10-17 完整审查修正）**：

| 文件 | 会不会被编译？ | 进哪个产物 |
|---|---|---|
| `BaneModRegistry.java`、`HookBridge.java`、`NativeProbe.java`、`HookBridge165.java`、`HiddenByteDump.java`、`NativeLoadPathPolicy.java` | **会** —— `build/build-agent.sh` 显式从本目录拷这些影子文件 | **agent jar** |
| 其它（已无） | — | — |

> 2026-10-17：其余"看着像正式源码"的**陈旧副本**（`BaneConfig`/`Suppressor`/`EntityPurge`/`ClientSentry`）
> 已归档到 `交接材料/废弃副本/mod_core-stale-20261017/` —— 它们**从未参与任何构建**，却与现行版本漂移
> （分别少 319/170/103/15 行），留在源码树里只会让"改了却没生效"成为可能。

## 4 个影子文件为什么必须小心

agent **从不直接调用** `HookBridge` 的方法 —— 它把 `owner|方法|描述符` 当**字符串规则**写进对手类。
因此：

- **编进 agent 的这份（本目录）**只服务于"agent 侧编译通过"；
- **真正在游戏里被调用的是 mod 那份**（`源码/mod_src/.../core/HookBridge.java`，随 mod jar 发布）；
- 两份**已经漂移**（实测 2026-10-15：影子 1562 行 / 真件 1840 行）⇒ 改本目录**只影响 agent 编译**，
  不会改变游戏内行为；要改真实逻辑请改 `mod_src` 那份。
