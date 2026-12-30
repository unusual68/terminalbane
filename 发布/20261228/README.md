# 2026-12-28 发布产物

本目录收录当前配套版本。mod 与 agent 是 2026-12-28 兼容修复组合（mod 保持 compat2，agent 为 compat3）；console APK 为当前 1.8.27 构建。

| 组件 | 文件 | 大小 | MD5 | SHA-256 |
|---|---|---|---|---|
| mod | `TB-mod-compat2-20261228.jar` | 4,580,925 B | `2a80570fd8569bb701f5e32ff7544f2e` | `ec80502ddd6faaf8c95b26c35b9af726dc9dbc9d8d5b2f886662b37da05a4a6b` |
| agent | `TB-agent-compat3-20261228.jar` | 1,293,408 B | `bcd692ee78b609372b9fb35190b73497` | `00274a9dc9afd9a9e81351df0df80294be8d86659211df14482f46db37866d47` |
| console | `terminalbane-console-1.8.27.apk` | 149,895 B | `a7721c76b5b62d60a61ef0c11928daa3` | `5f1122364ca8a657023594c31fec61382bc80bcc97edd057099059b2b6c8a745` |

校验：

```bash
sha256sum -c SHA256SUMS.txt
md5sum -c MD5SUMS.txt
```

## 装机位置与配对

- mod：`/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar`
- agent：`/storage/emulated/0/FCL/terminalbane-agent.jar`
- 替换前完全退出 FCL；替换前保留旧包备份。agent 与 mod 启动参数按 `源码/README.md` 与原项目说明配置。
- 这组版本只修改 agent、未改 mod；详细改动、崩溃点与复测步骤见 [复测说明](../../记录/20261228/复测说明.md)，补丁见 [兼容补丁](../../记录/20261228/compatibility.patch)。
- console APK 为独立的手机端控制台；其整包 MD5 会因签名时间戳变化，判断同源请参考 APK 源码包中的内容摘要与校验脚本。

## 产物来源

- mod 源码：`源码/mod/`；agent 源码：`源码/agent/`
- APK 源码：`源码/apk/`
- 以上源码是当前工作区 `TB-源码-20261213/` 的快照；构建缓存、依赖和设备日志未上传。
