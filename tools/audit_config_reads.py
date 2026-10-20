#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""agent 配置「真读」审计：键名是否真的被读取路径读到（防假开关）。

判定规则（精确版）：键名字面量必须**紧跟在 read*() / getProperty() / parse*() / loadFrom()
的左括号之后**才算「真读」；否则算「写了不读」（写配置/名单/自证时出现但不被读）。

用法：python3 tools/audit_config_reads.py
产出：交接材料/配置真读审计.md
"""
import re
import glob
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
files = {}
for f in glob.glob(os.path.join(ROOT, '源码/agent/*.java')):
    files[os.path.basename(f)] = open(f, encoding='utf-8', errors='ignore').read()

live = {}
for line in open(os.path.join(ROOT, '运行取证/agent.properties.now'), encoding='utf-8'):
    m = re.match(r'^([a-zA-Z][a-zA-Z0-9]*)=(.*)$', line)
    if m:
        live[m.group(1)] = m.group(2)

# 读取器的调用形态：readBool(p, "key" / readList(p, "key" / getProperty("key" …
# 即「读取器名 + 左括号 + 至多 60 个不含括号/引号的字符（通常是第一个参数）+ 键字面量」
READER_CALL = r'\b(read[A-Za-z]*|getProperty|parse[A-Za-z]*|loadFrom)\s*\([^()"]{0,60}"%s"'


def audit(key):
    """返回 (读取证据, 其他出现证据)。"""
    lit = '"%s"' % re.escape(key)
    rx_read = re.compile(READER_CALL % re.escape(key))
    ev_read, ev_other = [], []
    for fname, s in files.items():
        for m in rx_read.finditer(s):
            ev_read.append('%s:%d %s(%s' % (fname, s[:m.start()].count('\n') + 1,
                                            m.group(1), lit.strip('"')))
        for m in re.finditer(lit, s):
            line_no = s[:m.start()].count('\n') + 1
            # 同一行已被判为读取点就跳过，避免重复记账
            if any(e.startswith('%s:%d ' % (fname, line_no)) for e in ev_read):
                continue
            before = s[max(0, m.start() - 60):m.start()]
            cm = re.search(r'([A-Za-z_][A-Za-z0-9_.]*)\s*\(\s*$', before)
            ev_other.append('%s:%d %s' % (fname, line_no, ('写在 ' + cm.group(1)) if cm else '其他上下文'))
    return ev_read, ev_other


rows = []
for k in sorted(live):
    r, w = audit(k)
    if r:
        verdict = '真读'
    elif w:
        verdict = '**写了不读（疑假开关）**'
    else:
        verdict = '源码查无'
    rows.append((k, live[k], r, w, verdict))

dead = [x for x in rows if x[4].startswith('**')]
n_read = len([x for x in rows if x[4] == '真读'])
n_none = len([x for x in rows if x[4] == '源码查无'])

out = []
out.append('# agent 配置：真读审计（2026-10-11 自动生成）')
out.append('')
out.append('判定规则（精确版）：键名字面量必须出现在 `read*()` / `getProperty()` / `parse*()` / '
           '`loadFrom()` 的调用里才算「真读」；否则算「写了不读」。')
out.append('')
out.append('已知误报：**手写解析**的键（例如 `drillTargets` 由 `DrillTargets` 用 `Files.readAllLines` '
           '+ `indexOf("=")` 自己解析，绕过 AgentConfig.load）本工具会误判成假开关 —— 结论需人工确认一处。')
out.append('')
out.append('背景：假开关已经踩过两次 —— `sealForeignNames`（写了但 AgentConfig 从不读它）、'
           '`threadIntercept`（mod 侧读，但默认关且没人注意，导致守护线程一条都没被扫过）。')
out.append('')
out.append('- live 键 **%d** ｜ 真读 **%d** ｜ 疑似假开关 **%d** ｜ 源码查无 **%d**'
           % (len(rows), n_read, len(dead), n_none))
out.append('')
out.append('## 一、疑似假开关（安全相关键优先人工核对）')
out.append('')
out.append('| 键 | live 值 | 出现处（前 3 条） |')
out.append('|---|---|---|')
for k, v, r, w, _ in dead:
    vv = (v[:36] + '…') if len(v) > 36 else v
    out.append('| `%s` | `%s` | %s |' % (k, vv, '<br>'.join(w[:3])))
out.append('')
out.append('## 二、真读键（附读取证据）')
out.append('')
out.append('| 键 | live 值 | 读取点（前 2 条） |')
out.append('|---|---|---|')
for k, v, r, w, _ in rows:
    if not r:
        continue
    vv = (v[:36] + '…') if len(v) > 36 else v
    out.append('| `%s` | `%s` | %s |' % (k, vv, '<br>'.join(r[:2])))

os.makedirs(os.path.join(ROOT, '交接材料'), exist_ok=True)
with open(os.path.join(ROOT, '交接材料/配置真读审计.md'), 'w', encoding='utf-8') as fh:
    fh.write('\n'.join(out) + '\n')

print('live %d ｜ 真读 %d ｜ 疑似假开关 %d ｜ 查无 %d' % (len(rows), n_read, len(dead), n_none))
print('假开关：', ', '.join(x[0] for x in dead))
for probe in ('sealForeignNames', 'threadBlock', 'autoScope'):
    hit = [x for x in rows if x[0] == probe]
    if hit:
        print('抽查 %s → %s ｜ 读点 %s' % (probe, hit[0][4], hit[0][2][:1]))
