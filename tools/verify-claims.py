#!/usr/bin/env python3
"""把「CHANGELOG 里声称修好了」变成可机检的断言（CR85z）。

为什么需要它（本轮最大的方法论缺口）：
  CR85r 的提交信息写着「retransform TCCL 用目标类加载器（**消 28 条自伤 ERROR**）」，
  但实机从 10-23 10:32 起，**每一局仍是 14 条** Could not find parent / An error occurred building event handler。
  也就是说：我们有一套"声称"（CHANGELOG / 提交信息），却没有任何东西去核对"声称"与"实机日志"。
  文档里能生成的东西都补了 --check，唯独**最重要的那句"修好了"**没有。

做法：tools/claims.json 里一条声称一条记录（正则 + 期望 + 状态）。本脚本拿**最新一局取证**去数。
  · status=verified  ⇒ 必须满足 expect，否则红（回归）；
  · status=pending   ⇒ 只报告，不判红（还没实机验收）；
  · status=known-bad ⇒ 只报告，不判红（已知没修好，保留在表里防止被当成已修）。

用法：
  python3 tools/verify-claims.py                 # 用最新一局取证（默认）
  python3 tools/verify-claims.py 运行取证/rz-xxx  # 指定某一局
  python3 tools/verify-claims.py --selftest      # 解析口径自检（不读取证）
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CLAIMS = os.path.join(ROOT, 'tools', 'claims.json')
EVIDENCE_ROOT = os.path.join(ROOT, '运行取证')


def latest_session():
    """最新一局取证：目录名形如 rz-YYYYMMDD-HHMM，取字典序最大（同日按 HHMM）。"""
    if not os.path.isdir(EVIDENCE_ROOT):
        return None
    cands = []
    for name in os.listdir(EVIDENCE_ROOT):
        p = os.path.join(EVIDENCE_ROOT, name)
        if os.path.isdir(p) and name.startswith('rz-'):
            cands.append((name, p))
    if not cands:
        return None
    cands.sort()
    return cands[-1][1]


def count(pattern, path):
    """按行 findall 求和（同一行出现两次算两次）。"""
    rx = re.compile(pattern)
    n = 0
    with open(path, encoding='utf-8', errors='replace') as f:
        for line in f:
            n += len(rx.findall(line))
    return n


def check(claims, session):
    rows = []
    red = []
    for c in claims:
        cid = c.get('id', '?')
        ev = os.path.join(session, c.get('evidence', 'game.log'))
        if not os.path.isfile(ev):
            rows.append((cid, 'MISS', '-', c.get('status'), '取证缺文件 ' + c.get('evidence', '')))
            continue
        n = count(c['pattern'], ev)
        exp = c.get('expect') or {}
        ok = True
        if 'max' in exp and n > exp['max']:
            ok = False
        if 'min' in exp and n < exp['min']:
            ok = False
        status = c.get('status', 'pending')
        if status == 'verified' and not ok:
            red.append((cid, n, exp))
        rows.append((cid, 'OK' if ok else 'FAIL', n, status, c.get('claim', '')))
    return rows, red


def selftest():
    """解析口径自检：拿构造字符串验 count() 的行为（同一行多次出现要都算上）。"""
    import tempfile
    txt = "a\nCould not find parent X\nCould not find parent Y\nCould not find parent Z\n"
    with tempfile.NamedTemporaryFile("w", suffix=".log", delete=False, encoding="utf-8") as f:
        f.write(txt)
        name = f.name
    try:
        n = count("Could not find parent", name)
    finally:
        os.unlink(name)
    ok = (n == 3)
    print("selftest: count=%d（应 3）⇒ %s" % (n, "PASS" if ok else "FAIL"))
    return 0 if ok else 1


def main():
    if "--selftest" in sys.argv:
        return selftest()
    data = json.load(open(CLAIMS, encoding='utf-8'))
    claims = data.get('claims', [])
    session = None
    for a in sys.argv[1:]:
        if not a.startswith('--'):
            session = a if os.path.isabs(a) else os.path.join(ROOT, a)
    if session is None:
        session = latest_session()
    if session is None or not os.path.isdir(session):
        print("⚠️ 找不到取证目录（运行取证/rz-*）⇒ 跳过声称核查（不算失败）")
        return 0
    rows, red = check(claims, session)
    print('核对取证：' + os.path.relpath(session, ROOT) + '（%d 条声称）' % len(rows))
    for cid, verdict, n, status, claim in rows:
        print('  [%s] %-12s %-11s n=%-5s %s' % (verdict, cid, status, n, claim[:64]))
    if red:
        print('❌ 有 %d 条**已验收**的声称在最新一局不成立（回归）：' % len(red))
        for cid, n, exp in red:
            print('   ' + cid + '：实测 %d，期望 %s' % (n, exp))
        return 1
    print('OK：没有"已验收但实机不成立"的声称（pending/known-bad 只报告）')
    return 0


if __name__ == '__main__':
    sys.exit(main())
