#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""导出 mod 侧全部 `@SubscribeEvent` 的优先级表（审查 P2：110 个监听器没有一张表）。

【为什么要这张表】
    Forge 事件总线的执行顺序**只由 priority 决定**，同 priority 内部顺序未定义。
    防线代码大量依赖"我先于原版/后于对手"的假设（例如血量闸必须在回血之后、伤害闸必须在
    结算之前）；一旦有人新增监听器用了默认 NORMAL，顺序就可能变，而现象是"偶发"的。

用法：
    python3 tools/gen-event-priority.py                 # 打印 markdown
    python3 tools/gen-event-priority.py -o docs/event-priority.md
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "mod_src", "com", "terminalbane")

EV = re.compile(
    r'@SubscribeEvent\s*(?:\(\s*([^)]*)\))?\s*'
    r'(?://[^\n]*\n\s*)*(?:public|private|protected)?\s*(?:static\s+)?'
    r'(?:final\s+)?(?:synchronized\s+)?'
    r'(?:void|boolean)\s+(\w+)\s*\(\s*(?:final\s+)?([\w.<>]+)\s+\w+\s*(?:,\s*[^)]*)?\)',
    re.S)


def main():
    rows = []
    for dirpath, _dn, files in os.walk(SRC):
        for fn in sorted(files):
            if not fn.endswith(".java"):
                continue
            p = os.path.join(dirpath, fn)
            s = open(p, encoding="utf-8", errors="ignore").read()
            lines = s.split("\n")
            for m in EV.finditer(s):
                args = (m.group(1) or "").replace("\n", " ").strip()
                method = m.group(2)
                etype = m.group(3)
                pri = "NORMAL"
                pm = re.search(r'priority\s*=\s*(?:EventPriority\.)?(\w+)', args)
                if pm:
                    pri = pm.group(1)
                canceled = "receiveCanceled" in args and "true" in args.split("receiveCanceled")[-1][:8]
                line = s[:m.start()].count("\n") + 1
                cls = os.path.relpath(p, SRC).replace(os.sep, ".")
                rows.append((etype, pri, cls, method, line, canceled))
    # 同 (事件, 优先级) 的监听器个数：>1 ⇒ 执行顺序未定义（标 ⚠）
    from collections import Counter
    cnt = Counter((r[0], r[1]) for r in rows)
    rows.sort(key=lambda r: (r[0], r[1], r[2]))
    out = []
    out.append("# TerminalBane 事件优先级表（生成物）")
    out.append("")
    out.append("> 生成：`python3 tools/gen-event-priority.py`；共 **%d** 个 `@SubscribeEvent`。" % len(rows))
    out.append("> 读法：同一事件内，优先级从高到低执行；同优先级顺序**未定义**。")
    out.append("> 「同组」列 >1 表示该事件下同优先级有多个监听器（⚠）：它们之间的先后**不可依赖**，")
    out.append("> 若业务上需要固定顺序（例如「闸门必须先于记账」），必须显式写 `priority = EventPriority.XXX`。")
    out.append("")
    out.append("| 事件 | 优先级 | 同组 | 接收已取消 | 类 | 方法 | 行 |")
    out.append("|---|---|---|---|---|---|---|")
    for etype, pri, cls, method, line, canceled in rows:
        n = cnt[(etype, pri)]
        out.append("| `%s` | %s | %s | %s | `%s` | `%s` | %d |"
                   % (etype, pri, ("⚠%d" % n) if n > 1 else "", "是" if canceled else "",
                      cls, method, line))
    text = "\n".join(out) + "\n"
    if "-o" in sys.argv:
        dst = sys.argv[sys.argv.index("-o") + 1]
        os.makedirs(os.path.dirname(os.path.abspath(dst)), exist_ok=True)
        open(dst, "w", encoding="utf-8").write(text)
        print("已写出 %s（%d 行）" % (dst, len(rows)))
    else:
        sys.stdout.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
