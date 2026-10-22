#!/usr/bin/env python3
"""行为型 mixin 的运行期闸门审计（【2026-10-21 · 评审 P0-3】）。

背景：safeMode 过去只在类加载期决定“注不注入”；进入世界后再打开 safeMode，
已经注入的 handler 不会撤销。全树 44 个会 cancel()/setReturnValue() 的 handler 里，
有 30 个文件内没有任何 safeMode/ModeGate/FreezeDeny 判据（实机 88 条链停/200 条 section
警告期间仍在动手）。本审计要求：**每个会改变行为的 @Inject handler 第一段必须有闸**。

判据（保守）：
  · 只看 @Inject + void handler（@Redirect/非 void 的返回值闸另算，不在本脚本范围）；
  · handler 体内出现 .cancel() 或 setReturnValue( ⇒ 行为型；
  · 体内出现 MixinGate.allow / FreezeDeny.deny / ModeGate.skip / BaneConfig.safeMode
    ⇒ 视为已有闸（FreezeDeny 自身也检查 safeMode/labMode）。

用法：
    python3 tools/mixin-gate-audit.py          # 报告；有缺失 exit 1
    python3 tools/mixin-gate-audit.py --json   # 机器可读
"""
import glob
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MIXIN_DIR = os.path.join(ROOT, '源码', 'mod_src', 'com', 'terminalbane', 'mixin')
GATE = re.compile(r'MixinGate\.allow|FreezeDeny\.deny|ModeGate\.skip|BaneConfig\.safeMode')


def handlers(path):
    """返回 [(method, body)]；只解析 @Inject 注解后的 void 方法。"""
    lines = open(path, encoding='utf-8').read().splitlines()
    out = []
    i = 0
    while i < len(lines):
        if not re.match(r'\s*@Inject\b', lines[i]):
            i += 1
            continue
        j = i + 1
        while j < len(lines) and j < i + 10 and not re.search(r'\bvoid\s+([\w$]+)\s*\(', lines[j]):
            j += 1
        if j >= len(lines):
            i += 1
            continue
        name = re.search(r'\bvoid\s+([\w$]+)\s*\(', lines[j]).group(1)
        k = j
        while k < len(lines) and '{' not in lines[k]:
            k += 1
        if k >= len(lines):
            i += 1
            continue
        depth = 0
        end = k
        for e in range(k, len(lines)):
            depth += lines[e].count('{') - lines[e].count('}')
            if depth == 0:
                end = e
                break
        out.append((name, '\n'.join(lines[k:end + 1])))
        i = end + 1
    return out


def main():
    missing = []
    total = 0
    for path in sorted(glob.glob(os.path.join(MIXIN_DIR, '*.java'))):
        for name, body in handlers(path):
            if '.cancel()' not in body and 'setReturnValue(' not in body:
                continue
            total += 1
            if not GATE.search(body):
                missing.append({
                    'file': os.path.basename(path),
                    'method': name,
                    'id': os.path.basename(path)[:-5] + '#' + name,
                })
    if '--json' in sys.argv:
        print(json.dumps({'total': total, 'missing': missing}, ensure_ascii=False, indent=2))
    else:
        print('行为型 @Inject handler：%d 个；缺运行期闸门：%d 个' % (total, len(missing)))
        for m in missing:
            print('  ✗ %s#%s' % (m['file'], m['method']))
        if not missing:
            print('OK：每个行为型 handler 都有 safeMode/labMode 闸（MixinGate/FreezeDeny/ModeGate 任一）')
    return 1 if missing else 0


if __name__ == '__main__':
    sys.exit(main())
