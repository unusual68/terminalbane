#!/usr/bin/env python3
"""一键健康度报告（R2/R5）：从"已经拉取到本地的"设备日志里抓关键信号。

用法：先 tools/pull_device_text.py 拉 agent/game 日志到 运行取证/，然后跑本脚本。
检查项：
  ① 封印前校验否决数（修好 sealMethod 后**应为 0**；>0 说明又出现了非法字节码 ✗）
  ② Mixin apply failed（应为 0；>0 说明有注入点不存在 ✗ —— 与 mixin 审计 ⑥ 交叉验证）
  ③ 日志预算静默（>0 说明某处刷屏 ✗）
  ④ 决策/方法级裁决/提议/对练靶/永不触碰 计数（看防线是否在工作）
  ⑤ 崩溃报告份数 + 最近一次崩溃时间
  ⑥ 安全模式是否开着（开着 ⇒ 什么都没干 ✓ 但也意味着无攻防）
"""
import glob, os, re, sys, time

F = '运行取证'
agent = os.path.join(F, 'agent-now.log')
game = os.path.join(F, 'game-bp.log')
for cand in ('agent-br.log', 'agent-bq.log', 'agent-crash.log', 'agent-now.log'):
    p = os.path.join(F, cand)
    if os.path.isfile(p):
        agent = p if os.path.getmtime(p) > os.path.getmtime(agent) else agent
for cand in ('game-br.log', 'game-bq.log', 'game-bp.log', 'game-crash.log'):
    p = os.path.join(F, cand)
    if os.path.isfile(p):
        game = p if os.path.getmtime(p) > os.path.getmtime(game) else game

def read(p):
    try:
        return open(p, encoding='utf-8', errors='replace').read()
    except Exception:
        return ''

A_ALL, G = read(agent), read(game)

# 【修626-CL】只统计**最新一次会话**：agent 日志每行带 «会话id»，取最后一次出现的 id 过滤。
ids = re.findall(r'«([0-9a-f]{4})»', A_ALL)
cur = ids[-1] if ids else None
A = '\n'.join(ln for ln in A_ALL.split('\n') if (cur is None or ('«' + cur + '»') in ln)) if cur else A_ALL
print(f'会话过滤：最新会话 id = {cur}（总行 {len(A_ALL.splitlines())} → 本会话 {len(A.splitlines())}）')
print(f'agent 日志：{agent}（{len(A)} 字节）｜ game 日志：{game}（{len(G)} 字节）')
print()

def count(pat, s=A):
    return len(re.findall(pat, s))

veto = count(r'封印前校验\][^\n]*(?:过不了 JVM 校验|否决)')
print(f'① 封印前校验否决：{veto} 次' + ('  ✓（修好后应为 0）' if veto == 0 else '  ✗ 仍在否决 ⇒ 又出现非法字节码，需查'))
mf = count(r'Mixin apply failed', G) + count(r'Mixin apply failed', A)
print(f'② Mixin apply failed：{mf} 次' + ('  ✓' if mf == 0 else '  ✗ 有注入点不存在（见 tools/mixin-audit.sh）'))
budget = count(r'\[日志预算\]')
print(f'③ 日志预算触发：{budget} 次' + ('  ✓' if budget == 0 else '  ⚠ 有刷屏（看是哪个标签）'))
for label, pat in (('决策', r'决策=封(\d+)/只审计(\d+)/不碰(\d+)'),
                   ('方法级裁决', r'方法级裁决=不封(\d+)'),
                   ('提议制', r'提议制=[^｜]*'),
                   ('对练靶豁免', r'对练靶豁免=放过(\d+)/不再豁免(\d+)'),
                   ('永不触碰', r'永不触碰=跳过(\d+)'),
                   ('禁封放行', r'禁封放行=(\d+)'),
                   ('行为追封', r'行为追封=封(\d+)/证(\d+)')):
    m = re.findall(pat, A)
    print(f'④ {label}：{m[-1] if m else "无记录"}')
sess = re.findall(r'^\[(\d\d-\d\d \d\d:\d\d):', A, re.M)
print(f'⑤ agent 会话时间范围：{sess[0] if sess else "?"} → {sess[-1] if sess else "?"}')
crashes = glob.glob('/root/dshamc/运行取证/crash-*.txt') + glob.glob('运行取证/crash-*.txt')
print(f'   本地崩溃报告副本：{len(set(crashes))} 份')
sm = ('[修626-BQ 安全模式]' in A) or ('[修626-BJ 安全模式]' in A) or ('不安装 transformer' in A)
print(f'⑥ 安全模式：{"开着（== 什么都没干）" if sm else "关着（正常干预）"}')
