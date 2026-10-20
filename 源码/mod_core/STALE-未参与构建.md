# ⚠️ 本目录**不参与构建**（陈旧源码）

- 构建脚本 `构建/build-mod.sh` 只从 `源码/mod_src` + `源码/mod_res` + `源码/mod_tex` 取文件；
- `源码/mod_core` 是历史遗留的**手工编译目录**，改这里的代码**不会**进 jar（2026-10-19 的
  `tools/effective-switch-audit.py` 已把它标成“未参与构建的陈旧源码目录”）。

**要改剑/agent 相关逻辑，请改 `源码/mod_src/com/terminalbane/**`。**
真要保留这份历史，建议整体移到 `交接材料/废弃副本/`（那边已有一份 `mod_core-stale-20261017`）。
