#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""【20261222】TerminalBane 单局验收脚本（只读本地日志，不改任何东西）。

用法：
  python3 tools/verify-session.py --latest /tmp/latest.log --agent /tmp/agent.log
  python3 tools/verify-session.py --latest "/tmp/latest.log" --agent "/tmp/agent.log" --strict

拉日志（手机 -> 容器）：
  adb-shell "cat <实例>/logs/latest.log" > /tmp/latest.log
  adb-shell "tail -c 200000 /storage/emulated/0/FCL/terminalbane-agent.log" > /tmp/agent.log

检查项对应交接文档第 18/19 节：
  - 断源回执（字段写入者 / cwDefence / 方法体+调用点哑火 / 总线 post / 同包补课）
  - 混沌自愈链抑制（goneToWorld 压回、自愈类灭绝、事件总线被换次数、FAIL_CLIENT_RESURRECT）
  - 客户端包护栏噪音（修1287 / RunningOnDifferentThreadException）
  - [防] 聊天降频、HiddenVisual 命中盒、同步 v3
  - 性能（Can't keep up / 修626-CS29 最长帧 / 修809 最大 tick）
"""
import argparse, os, re, sys, time
from datetime import datetime

def read(path):
    try:
        with open(path, encoding='utf-8', errors='ignore') as f:
            return f.read()
    except Exception as e:
        return ''

def count(text, pat):
    return len(re.findall(pat, text))

def status(name, ok, detail, level='PASS'):
    return (level, name, detail)

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--latest', default='/tmp/latest.log')
    ap.add_argument('--agent', default='/tmp/agent.log')
    ap.add_argument('--strict', action='store_true')
    a = ap.parse_args()
    latest = read(a.latest)
    agent = read(a.agent)
    rows = []
    if not latest:
        rows.append(status('latest.log', False, '读不到：' + a.latest, 'FAIL'))
    if not agent:
        rows.append(status('agent.log', False, '读不到：' + a.agent, 'WARN'))
    # 会话时间
    ts = re.findall(r'^\[(\d{2}:\d{2}:\d{2})\]', latest, re.M)
    session = ('%s ~ %s' % (ts[0], ts[-1])) if ts else '(无时间戳)'
    rows.append(status('日志范围', True, 'latest=%s 行=%d｜时间=%s｜agent=%d 字符' % (
        os.path.basename(a.latest), latest.count('\n') + (1 if latest else 0), session, len(agent))))
    # 断源
    c_fw = count(latest, r'\[P0-1 字段写入者\]')
    c_fwa = count(agent, r'\[P0-1 字段写入者\]')
    c_cut = count(agent, r'方法级哑火（调用点\+方法体）')
    c_cw = count(agent, r'#cwDefence')
    c_post = count(agent + latest, r'断源 post|方法级哑火.*#post|【P0-1】自建总线自愈入口')
    c_pkg = count(agent, r'\[修1140 断链·同包\]')
    c_sib = count(agent, r'断源·同源')
    rows.append(status('字段写入者扫描', c_fw + c_fwa > 0, 'mod请求=%d agent命中=%d' % (c_fw, c_fwa), 'PASS' if c_fw + c_fwa > 0 else 'WARN'))
    rows.append(status('方法级哑火(调用点+方法体)', c_cut > 0, '回执=%d｜cwDefence=%d｜同源=%d' % (c_cut, c_cw, c_sib), 'PASS' if c_cut > 0 else 'WARN'))
    rows.append(status('同包/宿主补课', c_pkg > 0, '回执=%d' % c_pkg, 'PASS' if c_pkg > 0 else 'WARN'))
    rows.append(status('自建总线 post 断源', c_post > 0, '命中=%d' % c_post, 'PASS' if c_post > 0 else 'WARN'))
    c_pre = count(agent, r'受保护字段写拦截') + count(latest + agent, r'剑·攻击包接管|剑攻击包接管')
    rows.append(status('预剥字段写/攻击包接管', c_pre > 0, '命中=%d' % c_pre, 'PASS' if c_pre > 0 else 'WARN'))
    c_echo = count(latest + agent, r'\[回响')
    rows.append(status('回响物语对等开关', c_echo > 0, '命中=%d（仅开启回响页开关后会出现）' % c_echo, 'PASS' if c_echo > 0 else 'WARN'))
    # 自愈链
    c_flag = count(latest, r'自愈静态标志已压回')
    c_ext = count(latest, r'自愈类灭绝|自愈灭绝')
    c_bus = count(latest, r'修1037\] 事件总线被替换')
    c_bus2 = count(latest, r'事件总线被 .* 换走')
    c_fail = count(latest, r'FAIL_CLIENT_RESURRECT 后自动再中和')
    c_buscut = count(latest, r'【P0-1】自建总线自愈入口')
    rows.append(status('goneToWorld/标志压回', c_flag > 0, '次数=%d' % c_flag, 'PASS' if c_flag > 0 else 'WARN'))
    rows.append(status('自愈类灭绝', c_ext > 0, '次数=%d' % c_ext, 'PASS' if c_ext > 0 else 'WARN'))
    bus_ok = (c_bus + c_bus2) <= 20
    rows.append(status('总线被换次数', bus_ok, '修1037=%d 换走=%d 断源post=%d' % (c_bus, c_bus2, c_buscut), 'PASS' if bus_ok else 'FAIL'))
    rows.append(status('FAIL_CLIENT_RESURRECT 再中和', c_fail <= 5, '次数=%d' % c_fail, 'PASS' if c_fail <= 5 else 'FAIL'))
    # 线程异常噪音
    c_1287 = count(latest, r'\[修1287 客户端包异常护栏\]')
    c_rdt = count(latest, r'RunningOnDifferentThreadException')
    rows.append(status('修1287/跨线程异常噪音', c_1287 + c_rdt <= 10, '修1287=%d RunningOnDifferentThread=%d' % (c_1287, c_rdt), 'PASS' if c_1287 + c_rdt <= 10 else 'WARN'))
    # 防聊天降频
    chat = re.findall(r'\[(\d{2}:\d{2}:\d{2})\].*\[CHAT\].*?(?:\[收容\] 目标=|\[防\] 来源=不死类 类型=收容)', latest)
    gap = ''
    chat_ok = True
    if len(chat) >= 2:
        secs = [int(h) * 3600 + int(m) * 60 + int(s) for h, m, s in (x.split(':') for x in chat)]
        gaps = [b - a for a, b in zip(secs, secs[1:]) if b - a >= 0]
        if gaps:
            gaps_sorted = sorted(gaps)
            med = gaps_sorted[len(gaps_sorted) // 2]
            gap = '｜中位间隔=%ds' % med
            chat_ok = med >= 15
    rows.append(status('[收容] 聊天频率', len(chat) == 0 or chat_ok, '条数=%d%s' % (len(chat), gap), 'PASS' if chat_ok else 'WARN'))
    # 注入自证
    c_hv = count(latest, r'\[APPLIED\] HiddenVisualGuardMixin#terminalbane\$hideHiddenHitbox')
    c_hv_fail = count(latest, r'HiddenVisualGuardMixin.*Mixin apply failed|InvalidInjectionException')
    rows.append(status('HiddenVisual 命中盒注入', c_hv > 0, 'APPLIED=%d｜apply失败=%d' % (c_hv, c_hv_fail), 'PASS' if c_hv > 0 and c_hv_fail == 0 else 'WARN'))
    # 同步
    c_sync = count(latest, r'状态同步 ?v[23]') + count(latest, r'状态同步v3')
    rows.append(status('状态同步 v2/v3', c_sync > 0, '行数=%d' % c_sync, 'PASS' if c_sync > 0 else 'WARN'))
    # 性能
    keep = count(latest, r"Can't keep up")
    frames = [int(x) for x in re.findall(r'\[修626-CS29[^\]]*\][^\n]*?帧=(\d+)ms', latest)]
    ticks = [int(x) for x in re.findall(r'本 tick=(\d+)ms', latest)]
    fmax = max(frames) if frames else 0
    tmax = max(ticks) if ticks else 0
    rows.append(status('卡顿指标(参考)', keep <= 5 and fmax < 3000,
                       "Can't keep up=%d｜修626-CS29=%d(最长%dms)｜修809=%d(最长%dms)" % (keep, len(frames), fmax, len(ticks), tmax),
                       'PASS' if keep <= 5 and fmax < 3000 else 'WARN'))
    # 输出
    print('=' * 78)
    print('TerminalBane 单局验收  %s' % time.strftime('%Y-%m-%d %H:%M:%S'))
    print('latest=%s' % a.latest)
    print('agent =%s' % a.agent)
    print('=' * 78)
    bad = 0
    for lvl, name, detail in rows:
        print('%-4s %-26s %s' % (lvl, name, detail))
        if lvl == 'FAIL':
            bad += 1
    print('-' * 78)
    print('汇总：FAIL=%d  WARN=%d' % (bad, sum(1 for r in rows if r[0] == 'WARN')))
    print('提示：首局验证时若某条 WARN 是因为还没触发对应功能（如未打混沌凋零），属正常。')
    if a.strict and bad > 0:
        sys.exit(1)

if __name__ == '__main__':
    main()
