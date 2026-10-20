#!/usr/bin/env python3
"""开局验收摘要：一条命令从**设备日志**生成一张表，代替逐条 grep。

用法：python3 tools/acceptance.py
读：FCL/terminalbane-agent.log、FCL/log/latest_game.log、FCL/crash-capture/*；
只读、不改任何东西。
"""
import io
import os
import re
import sys
import fnmatch

FCL = '/storage/emulated/0/FCL'


def read(path, limit=None):
    try:
        t = io.open(path, encoding='utf-8', errors='replace').read()
        return t[-limit:] if limit else t
    except OSError:
        return ''


def last(pattern, text, default='—', group=0):
    m = None
    for m in re.finditer(pattern, text):
        pass
    try:
        return m.group(group) if m else default
    except (IndexError, AttributeError):
        return default


def count(pattern, text):
    return len(re.findall(pattern, text))


def main():
    ag_raw = read(os.path.join(FCL, 'terminalbane-agent.log'))
    gm = read(os.path.join(FCL, 'log/latest_game.log'))
    # 【审查 P1-6】agent 日志是**跨启动 append**（1MB 才轮转）⇒ 只取**最后一个"配置="之后**的本局段落，
    #   否则上一局的行会让本局"没学到/没全返回"也显示 ✅（验收工具最不能犯的错就是假绿）。
    try:
        _i = ag_raw.rfind('配置=')
        if _i > 0:
            ag_raw = ag_raw[_i:]
    except (IndexError, ValueError):
        pass
    # ag 日志会被 logMaxLines 截断（启动行会丢），而游戏日志里有 agent 的 stdout 镜像 ⇒ 两处合起来找
    if not ag_raw.strip() and not gm.strip():
        print('无法验收：读不到 agent 日志与游戏日志（设备未挂载/尚未跑过？）')
        return 2
    ag = ag_raw + '\n' + gm
    rows = []

    # ① 配置被正确解析（键名写错会静默无效 —— 我们踩过）
    n = last(r'配置=[^|]*\| 前缀数=(\d+)', ag, '—')
    pfx = re.search(r'前缀数=(\d+)', n).group(1) if re.search(r'前缀数=(\d+)', n) else '—'
    # 【审查 P2-12】0 是**合法**值（没有额外对手前缀时正常）⇒ 中性提示，不再假装"键名没生效"
    rows.append(('① 前缀数（extraPrefixes 被读）', pfx,
                 '✅' if pfx not in ('—', '0') else ('— 合法为空（无额外前缀）' if pfx == '0' else '❌ 读不到配置行')))

    # ② 对手身份是否学到
    learned = re.findall(r'学到对手特征段「([^」]+)」', ag)
    rows.append(('② 学到的对手特征段', ','.join(sorted(set(learned))) or '—',
                 '✅' if learned else '❌ 没学到（来源三证没命中？）'))
    merged = count(r'已把 \d+ 个特征段并入 structuralTargets', ag)
    rows.append(('②b 并入 structuralTargets', str(merged), '✅' if merged else '❌'))

    # ③ 是否真的改写到他们身上（全返回）
    al = count(r'allReturn:', ag)
    al_fb = count(r'allReturn:.*[Ff]antasy', ag)
    rows.append(('③ 结构全返回条数（总/其对手）', '%d / %d' % (al, al_fb),
                 '✅' if al_fb else '⚠️ 他们身上还没触发'))

    # ④ 原版宿主里的 handler 封印（LivingEntity/Mob/Player 是关键）
    hosts = {}
    for m in re.finditer(r'前缀封印\] (net\.minecraft\.world\.entity\.[A-Za-z.$]+) 封 (\d+) 个', ag):
        h = m.group(1)
        hosts[h] = hosts.get(h, 0) + int(m.group(2))
    key = ','.join('%s:%d' % (k.split('.')[-1], v) for k, v in sorted(hosts.items()))
    rows.append(('④ 宿主 handler 封印', key or '—',
                 '✅' if any(k.endswith(('.Entity', '.LivingEntity', '.Mob', 'Player')) for k in hosts) else '⚠️ 只封到少数宿主'))

    # ⑤ 反境界（mod 侧）计数
    bd = last(r'【反境界】.*', gm, '—')
    rows.append(('⑤ 反境界（服务端破法）', bd.replace('【反境界】', '')[:110] if bd != '—' else '—',
                 '✅' if bd != '—' else '❌ 两条破法没跑'))

    # ⑥ 客户端除名
    cl = count(r'【反境界·客】', gm)
    rows.append(('⑥ 客户端除名播报', str(cl), '✅' if cl else '⚠️ 客户端没有可删的副本（或渲染来自对方自己的表）'))

    # ⑦ 总线状态（一级事件）
    bus = last(r'总线状态=([^ ]+)', gm, '—', 1)   # 【审查 P1-3】取 group(1)（原来拿整串，startswith 恒假）
    rows.append(('⑦ 事件总线状态', bus,
                 '✅' if bus.startswith('正常') else ('❌ 降级：对手在拔我们的总线' if bus != '—' else '—')))

    # ⑧ 对手补课
    foe = last(r'\[接手轮 对手补课\][^｜\n]{0,80}', ag, '—')
    rows.append(('⑧ 对手类优先补课', foe.replace('[接手轮 对手补课] ', '')[:90] if foe != '—' else '—',
                 '✅' if foe != '—' else '—'))

    # ⑧b 能否进世界（登录期异常/被踢）
    kick = len(re.findall(r'lost connection', gm))
    login = len(re.findall(r'Cannot invoke "net\.minecraft\.network\.syncher\.EntityDataAccessor', gm))
    rows.append(('⑧b 进世界（被踢 / accessor-NPE）', '%d / %d' % (kick, login),
                 '✅ 能进' if (kick == 0 and login == 0) else '❌ 进不去（见日志栈）'))

    # ⑨ 崩溃现场（最近 1 个）
    cs = '—'
    cs_bad = False
    try:
        d = os.path.join(FCL, 'crash-capture')
        files = [os.path.join(d, f) for f in os.listdir(d)]
        if files:
            cs = os.path.basename(max(files, key=os.path.getmtime))   # 【审查 P2-11】按 mtime 取最新
            cs_bad = ('cur-' in cs) or ('sudden-death' in cs) or ('crash' in cs)
    except (OSError, ValueError):
        cs = '—'
    rows.append(('⑨ 最新崩溃现场', cs, '⚠️ 有' if cs_bad else '✅ 无'))

    # 输出
    w = max(len(r[0]) for r in rows)
    print('════ 开局验收摘要 ════')
    for name, val, verdict in rows:
        print('  %-*s  %-72s  %s' % (w, name, str(val), verdict))
    print()
    # 结论
    bad = [r[0] for r in rows if r[2].startswith('❌')]
    if bad:
        print('结论：❌ 未达标 → ' + '；'.join(bad))
        return 1
    print('结论：✅ 关键链路都在（若对手仍不死，见 docs/15-对抗面清单.md 的"打不到"边界）')
    return 0


if __name__ == '__main__':
    sys.exit(main())
