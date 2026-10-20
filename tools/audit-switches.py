#!/usr/bin/env python3
"""开关审计（可重复）：把"保护类配置键"的**实际值**与**代码默认值**对照，列出被悄悄关掉的保护。

用法：
  python3 tools/pull_device_text.py <设备上的 properties> 运行取证/x.properties
  python3 tools/audit-switches.py 运行取证/x.properties agent|mod

动机（2026-10-12 实测）：agent 侧有 **12 个**保护键被显式关掉（bridgePrecheck/defineGuard/guardUnsafe/
guardMixin/reflectGuard/nativeGuard…），mod 侧有 3 个（voidRescue/swordDropGuard/lifesteal）——
它们被关掉时**没有任何记录**，于是"防线在不在"只能靠人翻配置 ✗。本工具把这件事变成一条命令。

解析逻辑在 tools/switch_audit_lib.py（与 docs/20 的生成器 `tools/gen-dangerous.py` **共用同一份**，
避免两处各写一套 regex / 键表而漂移）。本文件只负责 CLI 与打印。
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from switch_audit_lib import parse_live, audit_protection  # noqa: E402

if len(sys.argv) < 3:
    print('usage: audit-switches.py <properties file> agent|mod')
    sys.exit(2)
if not os.path.isfile(sys.argv[1]):
    print('ERROR: not a readable file: ' + sys.argv[1])
    sys.exit(2)

live = parse_live(sys.argv[1])
checked, off, on_extra = audit_protection(sys.argv[2], live)
print(f'检查 {len(checked)} 个保护键（{sys.argv[2]} 侧）')
print(f'★ 被显式关掉的保护（默认开）：{off if off else "无 ✓"}')
print(f'⚠ 被显式打开的非默认项（可能是你故意开的激进项）：{on_extra if on_extra else "无"}')
