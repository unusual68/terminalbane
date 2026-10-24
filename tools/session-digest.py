#!/usr/bin/env python3
"""读 FCL/terminalbane-digest.txt：**这一局 vs 上一局**的 Δ，以及跨局的趋势（CR86a）。

为什么需要它：
  本工程有 28 个自证类，每个都自带 line()，但**没有一个回答"这一局比上一局好还是坏"**。
  最刺眼的反例：运行取证/lag-ledger.txt 最后一条停在 2026-10-09（tick 均 50ms / 峰 262~544ms），
  半个月没人看 —— 没人盯着的数字等于没有。
  现在 mod 侧每 60 秒往 digest.txt 追加一行（SessionDigest，默认开），本工具负责读它。

用法：
  python3 tools/session-digest.py                 # 读设备上的 digest（adb-shell 可读时）
  python3 tools/session-digest.py --file <路径>    # 读指定文件（取证快照/离线样本）
  python3 tools/session-digest.py --selftest      # 解析口径自检（不读任何文件）
"""
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEVICE = "/storage/emulated/0/FCL/terminalbane-digest.txt"

# 一行长这样（见 SessionDigest.write）：
#   [1729800000000] 局=3 秒=600 静默=12 热点=EntityPurge 否决=2 卡顿=1 峰=88ms 裁=... 链=...
_NUM = re.compile(r"\[(\d+)\]")
FIELDS = [
    ("局", r"局=(\d+)"),
    ("秒", r"秒=(\d+)"),
    ("静默", r"静默=(\d+)"),
    ("否决", r"否决=(\d+)"),
    ("卡顿", r"卡顿=(\d+)"),
    ("峰ms", r"峰=(\d+)ms"),
    ("热点", r"热点=([^\s]+)"),
]


def parse_line(ln):
    if not _NUM.search(ln):
        return None
    row = {}
    for name, pat in FIELDS:
        m = re.search(pat, ln)
        if not m:
            return None
        v = m.group(1)
        row[name] = v if name == "热点" else int(v)
    row["_ts"] = int(_NUM.search(ln).group(1))
    return row


def parse(text):
    rows = [r for r in (parse_line(ln) for ln in text.splitlines()) if r]
    return rows


def sessions(rows):
    """按「局」分组，返回 [(局号, [行...])]，按局号升序。"""
    groups = {}
    for r in rows:
        groups.setdefault(r["局"], []).append(r)
    return sorted(groups.items())


def selftest():
    sample = (
        "[1729800000000] 局=1 秒=60 静默=3 热点=- 否决=0 卡顿=0 峰=41ms 裁=x 链=y\n"
        "[1729800060000] 局=1 秒=120 静默=5 热点=EntityPurge 否决=1 卡顿=2 峰=190ms 裁=x 链=y\n"
        "[1729800120000] 局=2 秒=60 静默=1 热点=- 否决=0 卡顿=0 峰=52ms 裁=x 链=y\n"
        "坏行：没有时间戳\n"
    )
    rows = parse(sample)
    ok = len(rows) == 3
    ss = sessions(rows)
    ok = ok and len(ss) == 2 and ss[1][0] == 2
    ok = ok and ss[0][1][-1]["峰ms"] == 190
    print("selftest: 行=%d 局=%d 末峰=%s ⇒ %s"
          % (len(rows), len(ss), ss[0][1][-1]["峰ms"] if len(ss) == 2 else "?",
             "PASS" if ok else "FAIL"))
    return 0 if ok else 1


def read_device():
    try:
        out = subprocess.run(["/root/dsh-bin/adb-shell", "cat " + DEVICE],
                             capture_output=True, text=True, timeout=20)
        txt = out.stdout or ""
        if "[1" in txt:
            return txt, DEVICE
    except Exception:
        pass
    # 回退：仓库里的取证快照
    for rel in ("运行取证/terminalbane-digest.txt", "运行取证/digest.txt"):
        p = os.path.join(ROOT, rel)
        if os.path.isfile(p):
            return open(p, encoding="utf-8", errors="replace").read(), rel
    return "", None


def main():
    if "--selftest" in sys.argv:
        return selftest()
    path = None
    for i, a in enumerate(sys.argv):
        if a == "--file" and i + 1 < len(sys.argv):
            path = sys.argv[i + 1]
    if path:
        txt = open(path, encoding="utf-8", errors="replace").read()
        src = path
    else:
        txt, src = read_device()
    if not txt:
        print("⚠️ 读不到 digest（设备 %s 不存在，也没有取证快照）" % DEVICE)
        print("   ⇒ 进一次世界并游玩 ≥1 分钟，然后重跑；文件由 SessionDigest 自动写。")
        return 0
    rows = parse(txt)
    if not rows:
        print("⚠️ %s 里没有可解析的行（%d 字节）" % (src, len(txt)))
        return 0
    ss = sessions(rows)
    cols = [c for c, _ in FIELDS if c not in ("局", "秒", "热点")]

    print("来源：%s ｜ 共 %d 行 / %d 局" % (src, len(rows), len(ss)))
    print("%-6s %-8s %s" % ("局", "秒", "  ".join("%6s" % c for c in cols)))
    for epoch, group in ss:
        last = group[-1]
        print("%-6s %-8s %s" % (epoch, last["秒"],
                                "  ".join("%6s" % last[c] for c in cols)))
    if len(ss) >= 2:
        prev, cur = ss[-2][1][-1], ss[-1][1][-1]
        print("")
        print("Δ（第 %d 局 → 第 %d 局）：" % (prev["局"], cur["局"]))
        worse = []
        for c in cols:
            d = cur[c] - prev[c]
            mark = ""
            if d > 0 and c in ("静默", "否决", "卡顿", "峰ms"):
                mark = "  ← 变差"
                worse.append(c)
            elif d < 0 and c in ("静默", "否决", "卡顿", "峰ms"):
                mark = "  ← 变好"
            print("  %-6s %6s → %6s  (%+d)%s" % (c, prev[c], cur[c], d, mark))
        if worse:
            print("⚠️ 有 %d 项比上一局差：%s" % (len(worse), "、".join(worse)))
    else:
        print("（只有 1 局：再进一次世界就能看到 Δ）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
