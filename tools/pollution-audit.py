#!/usr/bin/env python3
"""取证污染审计：容器里的自检/单测**有没有写进手机上的实机取证文件**。

背景（已定案的事故，见 交接材料/事故-证据污染-容器自检写进设备取证文件.md）：
  容器把 /storage/emulated/0 以 **rw** 挂进来，而 agent 侧的 AgentLog / ActionLedger
  默认就写 /storage/emulated/0/FCL/terminalbane-agent.log 与 terminalbane-actions.log
  ⇒ 容器里 `bash tools/selfcheck.sh` 跑单测，会把噪声行写进"手机上的实机取证"。
  更糟的是单测用的类名与真对手一字不差（TestWardSealHelper 读真的 LivingEntity.class、
  TestYukariRepro 读真的 YukariList）⇒ 污染行与实机行**内容上不可区分**，
  已经造成一条归档定因（事故-2218 §3）站在污染证据上。

用法：
  python3 tools/pollution-audit.py --snapshot    # 跑测试**前**拍快照（selfcheck 自动调）
  python3 tools/pollution-audit.py               # 跑测试**后**核对：新增内容里出现测试标记 ⇒ 退出码 1
  python3 tools/pollution-audit.py --inventory   # 历史盘点（只报告，不失败）

判定口径（刻意收窄，避免误报）：
  * 只在"快照之后**新增的那段字节**"里找测试标记 ⇒ 实机正在跑游戏导致的正常增长不会误报；
  * 文件被滚动/截断（变小）⇒ 记一次"已滚动"，跳过增量判定（不猜）；
  * 设备文件不存在（没装机 / 没跑过）⇒ 明确 SKIP，不算通过也不算失败。
"""
import json
import os
import re
import sys

# 设备取证文件（容器可直读：正是"rw bind 挂载"这个前提让污染得以发生）
# 可用 TB_POLLUTION_TARGETS 覆盖（冒号分隔）—— 自测闸门时用临时文件，避免"为了验证不污染而先污染一次"。
TARGETS = [p for p in os.environ.get("TB_POLLUTION_TARGETS", "").split(":") if p] or [
    "/storage/emulated/0/FCL/terminalbane-agent.log",
    "/storage/emulated/0/FCL/terminalbane-actions.log",
]
# 测试标记：只认**只有测试才会写**的字符串（不要放通用词，否则实机行会被误判）
MARKERS = [
    "[TEST]",
    "自伤测试噪声行",
    "(test)",
]
# 【CR88h · H4】测试类名标记：历史污染行长这样（无 [TEST] 前缀）：
#   [HOOK] 真实读字段：com.wzz...TestFieldReadGuard$Target#value ← ...TestFieldReadGuard$Writer#read
#   fieldRead|第三方读我方开关... ← com.wzz...TestFieldReadGuard$Writer
# 只认 `Test` + 大写字母开头的类名与 `tbtest.` 包名 —— 实机取证里不会出现（对手类名不会这么写）。
TEST_CLASS_RE = re.compile(r"(?:\bTest[A-Z][A-Za-z0-9_$]*|\btbtest\.)")
SNAP = os.environ.get("TB_POLLUTION_SNAP", "/tmp/tb-pollution-snapshot.json")


def read_bytes(path):
    try:
        with open(path, "rb") as f:
            return f.read()
    except OSError:
        return None


def find_markers(text):
    hits = []
    for i, line in enumerate(text.splitlines(), 1):
        for m in MARKERS:
            if m in line:
                hits.append((i, line.strip()))
                break
        else:
            if TEST_CLASS_RE.search(line):
                hits.append((i, line.strip()))
    return hits


def snapshot():
    data = {}
    for p in TARGETS:
        b = read_bytes(p)
        data[p] = {"size": len(b), "exists": b is not None, "mtime": os.path.getmtime(p) if b is not None else 0}
    os.makedirs(os.path.dirname(SNAP), exist_ok=True)
    with open(SNAP, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
    print("== 污染审计快照：已记录 %d 个取证文件的当前大小 ==" % len(TARGETS))
    for p, d in data.items():
        print("   %s  %s bytes" % ("存在" if d["exists"] else "缺失", d["size"]))
        print("      " + p)
    return 0


def compare():
    if not os.path.exists(SNAP):
        print("⚠️ 没有快照（%s）⇒ 本次只做历史盘点，不做增量判定" % SNAP)
        return inventory()
    with open(SNAP, encoding="utf-8") as f:
        old = json.load(f)
    bad = 0
    grew_clean = 0
    for p in TARGETS:
        b = read_bytes(p)
        if b is None:
            print("SKIP（读不到，没装机或没跑过）：" + p)
            continue
        o = old.get(p, {})
        osz = int(o.get("size", 0))
        if len(b) < osz:
            print("已滚动/截断（%d → %d）⇒ 跳过增量判定：%s" % (osz, len(b), p))
            continue
        if len(b) == osz:
            print("无新增 ✓：%s（%d bytes）" % (p, osz))
            continue
        delta = b[osz:].decode("utf-8", "replace")
        hits = find_markers(delta)
        if hits:
            bad += len(hits)
            print("❌ 本次运行往实机取证里写了 %d 行测试内容：%s" % (len(hits), p))
            for ln, text in hits[:10]:
                print("     +%s" % text[:160])
            if len(hits) > 10:
                print("     …（还有 %d 行）" % (len(hits) - 10))
        else:
            grew_clean += 1
            print("有增长但无测试标记（可能是实机正在跑，正常）✓：%s（+%d bytes）" % (p, len(b) - osz))
    if bad:
        print()
        print("== 污染审计：失败（%d 行测试内容写进了实机取证）==" % bad)
        print("   修法：给测试 JVM 加 -Dtb.test=1 -Dtb.logFile=/tmp/tb-test/agent.log -Dtb.ledgerDir=/tmp/tb-test")
        print("   （AgentLog/ActionLedger 已内置 TestMode 兜底：带 tb.test 就一定改道 /tmp）")
        return 1
    print("== 污染审计：通过（本次运行没有再往实机取证里写东西）==")
    return 0


def inventory():
    total = 0
    for p in TARGETS:
        b = read_bytes(p)
        if b is None:
            print("SKIP（读不到）：" + p)
            continue
        hits = find_markers(b.decode("utf-8", "replace"))
        total += len(hits)
        print("%s：历史测试标记 %d 行" % (p, len(hits)))
        if hits:
            print("   最早：%s" % hits[0][1][:140])
            print("   最晚：%s" % hits[-1][1][:140])
    print("== 历史盘点合计 %d 行（不失败：2026-10-15 之前的污染已归档，保留现场不删）==" % total)
    print("   定案文档：交接材料/事故-证据污染-容器自检写进设备取证文件.md")
    return 0


if __name__ == "__main__":
    arg = sys.argv[1] if len(sys.argv) > 1 else ""
    if arg == "--snapshot":
        sys.exit(snapshot())
    if arg == "--inventory":
        sys.exit(inventory())
    sys.exit(compare())
