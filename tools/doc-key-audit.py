#!/usr/bin/env python3
"""文档里点名的**配置键**必须真的存在于源码（CR85z）。

为什么需要它：
  docs/21（保护键归因，2026-10-12）、docs/45（剑能力矩阵，CR52）、docs/70（键的合并与隐藏）
  都是"手写的、会被当现状读"的文档，却**没有任何门禁**。docs/30 被生成成"0 个键"那次已证明：
  文档一旦点名一个**不存在的键**，读者会去改一个不生效的行，然后得出"这开关没用"的错误结论。

判据（保守，只抓"最像配置键"的）：
  · 反引号里、以小写字母开头、含大写、长度 >= 5 的标识符（形如 leftClickKill / drillTargets）；
  · 所在行必须含"键 / 开关 / 配置 / properties"这类语境词（避免把普通行文里的名字抓进来）；
  · 标识符必须以**完整字面量**出现在 源码/**.java 里（任何字符串字面量都算，不只看读取器）；
  · 其余（方法论名字、字典序后缀如 preCT、说明性代词）走 tools/doc-key-allowlist.txt，一行一个并写理由。

用法：python3 tools/doc-key-audit.py ｜ 退出码 1 = 有"文档点名但源码里查无此名"的键。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TARGETS = [
    'docs/21-保护键归因.md',
    'docs/45-剑-能力矩阵.md',
    'docs/70-键的合并与隐藏清单.md',
]
ALLOW = os.path.join(ROOT, 'tools', 'doc-key-allowlist.txt')
CTX = ("键", "开关", "配置", "properties")
_TOKEN = re.compile(chr(96) + r'([a-z][A-Za-z0-9_]{4,})' + chr(96))
_LIT = re.compile(r'"([A-Za-z][A-Za-z0-9_]{3,})"')


def source_literals():
    lits = set()
    for dp, dn, fn in os.walk(os.path.join(ROOT, '源码')):
        if '/build/' in dp or dp.endswith('/build'):
            continue
        for f in fn:
            if not f.endswith('.java'):
                continue
            s = open(os.path.join(dp, f), encoding='utf-8', errors='replace').read()
            for m in _LIT.finditer(s):
                lits.add(m.group(1))
    return lits


def allowlist():
    if not os.path.exists(ALLOW):
        return set()
    out = set()
    for ln in open(ALLOW, encoding='utf-8'):
        ln = ln.split('#', 1)[0].strip()
        if ln:
            out.add(ln)
    return out


def main():
    lits = source_literals()
    allow = allowlist()
    bad = []
    checked = 0
    for rel in TARGETS:
        path = os.path.join(ROOT, rel)
        if not os.path.exists(path):
            continue
        for i, ln in enumerate(open(path, encoding='utf-8'), 1):
            if not any(c in ln for c in CTX):
                continue
            for tok in _TOKEN.findall(ln):
                if not any(ch.isupper() for ch in tok):
                    continue    # 全小写 ⇒ 不像配置键（类名/方法名/普通词）
                checked += 1
                if tok in lits or tok in allow:
                    continue
                bad.append((rel, i, tok))
    if bad:
        print('❌ 文档点名了 %d 个源码里查无此名的键：' % len(bad))
        for rel, ln, tok in bad[:40]:
            print('   %s:%d  %s' % (rel, ln, tok))
        print('   ⇒ 要么改掉（文档过期），要么在 tools/doc-key-allowlist.txt 里写明它为什么不是配置键。')
        return 1
    print('OK: 三份手写文档点名的键都能在源码里查到（检查 %d 个候选，0 个失配）' % checked)
    return 0


if __name__ == '__main__':
    sys.exit(main())
