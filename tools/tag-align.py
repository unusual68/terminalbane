#!/usr/bin/env python3
"""CHANGELOG 段落 与 git tag 对齐审计（CR85z）。

为什么需要它：
  本轮评审时 38 个 commit 只有 8 个 tag，最新 tag 停在 CR85c，而 CHANGELOG 已经写到 CR85x3。
  后果不是“不整洁”，而是**回滚话术失效**：说“回到 CR85q”在实操里无法执行（没有那个 tag）。

判据：
  · 每个 `## CRxxx` 段落，必须有同名 tag；
  · 历史遗留允许冻结：tools/tag-align-ignore.txt 里列出的 CR 号只报告、不判红。

用法：python3 tools/tag-align.py [--list]
"""
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
IGNORE = os.path.join(ROOT, 'tools', 'tag-align-ignore.txt')
# 【修641】原来的正则只认 `## CRxxx`。修640/修641 两段写成 `## 修NNN` ⇒ 它们**完全没被审计**，
#   而审计照旧打印"OK: 每个 CHANGELOG 段落都有对应 tag" —— 又一条"记录说谎"。
#   现在两种写法都认，统一归一成 CR 号（修640 ⇒ CR640）。
HEADING = re.compile(r'^## (CR[0-9A-Za-z.]+|修(\d+))', re.M)


def normalize(raw):
    m = re.fullmatch(r'修(\d+)', raw)
    return 'CR' + m.group(1) if m else raw


def sh(*args):
    return subprocess.run(args, cwd=ROOT, capture_output=True, text=True).stdout.strip()


def ignore_set():
    if not os.path.exists(IGNORE):
        return set()
    out = set()
    for ln in open(IGNORE, encoding='utf-8'):
        ln = ln.split('#', 1)[0].strip()
        if ln:
            out.add(ln)
    return out


def main():
    text = open(os.path.join(ROOT, 'CHANGELOG.md'), encoding='utf-8').read()
    ids = [normalize(h[0]) for h in HEADING.findall(text)]
    tags = set(sh('git', 'tag').splitlines())
    ignored = ignore_set()
    missing = [i for i in ids if i not in tags and i not in ignored]
    stray = [t for t in tags if t not in ids]
    print('CHANGELOG 段落 %d 个 | tag %d 个 | 冻结豁免 %d 个' % (len(ids), len(tags), len(ignored)))
    if missing:
        print('❌ 有 %d 段没有 tag（回滚话术无法执行）：' % len(missing))
        for m in missing[:20]:
            print('   ' + m)
        print('   ⇒ git tag <CR号> <该段落的提交>，或写进 tools/tag-align-ignore.txt（附理由）')
    if stray:
        print('· 有 %d 个 tag 在 CHANGELOG 里找不到对应段落（只提示）：%s' % (len(stray), ' '.join(sorted(stray)[:12])))
    if missing and '--list' not in sys.argv:
        return 1
    print('OK: 每个 CHANGELOG 段落都有对应 tag' if not missing else '（--list 模式：不判红）')
    return 0


if __name__ == '__main__':
    sys.exit(main())
