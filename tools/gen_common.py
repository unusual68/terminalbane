#!/usr/bin/env python3
"""生成型脚本的公共部分：落盘 / `--check` 比对（不一致时打印差异摘要并非零退出）。

为什么要有这个文件：本项目既定纪律是「能生成就别手写」（历史教训：手写清单里出现过 14 个
不存在的条目）。既然清单交给脚本，就必须给脚本一条**自检**路径 —— 否则文档和源码照样会漂移，
只是漂移得没人发现。`--check` 就是那条路径。

CLI 约定（两个生成器一致）：
    python3 tools/<gen>.py            # 重新生成，落盘
    python3 tools/<gen>.py --check    # 只比对：一致 → 末行打印 OK 并 exit 0；不一致 → 差异摘要 + exit 1
"""
import difflib
import os
import sys


def is_check(argv=None):
    """当前是否 `--check` 模式。"""
    return '--check' in (sys.argv[1:] if argv is None else argv)


def emit(path, text, label, check=False, max_diff_lines=40):
    """落盘或比对。

    check=False：写文件，打印一行「已生成 …」；
    check=True ：**不写文件**。一致 → 末行 `OK: …`；不一致/缺文件 → 差异摘要 + 末行 `FAIL: …`。
    两种情况的**末行都是结论**，方便 selfcheck 里 `… | tail -1` 取。
    """
    rel = os.path.relpath(path, os.getcwd()) if path.startswith(os.getcwd()) else path
    if check:
        if not os.path.isfile(path):
            print(f'FAIL: 缺少 {rel} ⇒ 跑 python3 tools/{label} 重新生成')
            return 1
        with open(path, encoding='utf-8') as fh:
            old = fh.read()
        if old == text:
            print(f'OK: {rel} 与源码/配置一致（{len(text.splitlines())} 行）')
            return 0
        _print_diff(old, text, max_diff_lines)
        # 结论行放最后：selfcheck 里是 `… --check | tail -1`，末行必须是原因，不是 diff 尾巴。
        print(f'FAIL: {rel} 与源码/配置不一致 ⇒ 跑 python3 tools/{label} 重新生成')
        return 1
    os.makedirs(os.path.dirname(path) or '.', exist_ok=True)
    with open(path, 'w', encoding='utf-8') as fh:
        fh.write(text)
    print(f'已生成 {rel}（{len(text.splitlines())} 行）')
    return 0


def _print_diff(old, new, max_lines):
    """打印差异摘要：先给 +/− 行数，再列最多 max_lines 行 unified diff。"""
    diff = list(difflib.unified_diff(old.splitlines(), new.splitlines(),
                                     '磁盘上的', '重新生成的', lineterm='', n=1))
    added = sum(1 for l in diff if l.startswith('+') and not l.startswith('+++'))
    removed = sum(1 for l in diff if l.startswith('-') and not l.startswith('---'))
    print(f'  差异：+{added} 行 / -{removed} 行；下面最多列 {max_lines} 行（`-` 磁盘 / `+` 重新生成）')
    for l in diff[:max_lines]:
        print('  ' + l)
    if len(diff) > max_lines:
        print(f'  …还有 {len(diff) - max_lines} 行差异未显示')
