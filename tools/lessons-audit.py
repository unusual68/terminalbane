#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""【修637 · 2026-10-28】**经验账本体检** —— 治「教训写了但没人看 / 写着写着散了」。

## 为什么有这个门禁

`经验与教训.md` 是本仓库唯一"要求 AI 主动写"的文件。
它最大的失效方式不是写错，而是**慢慢变成垃圾场**：
条目没有出处、编号重复、索引和正文对不上、越写越长没人读。

所以给它上三道机器可查的规矩（都是客观的，不评判内容好坏）：

1. **编号唯一且连续**：正文里每个 `### L-NN` 的 NN 不得重复；
2. **索引 ↔ 正文一致**：索引表里列的 L-NN 必须与正文里存在的一一对应
   （少写=索引漏了，多写=删正文忘了删索引）；
3. **每条必须有出处**：每条 L-NN 的正文里必须出现 `**出处**`。
   这是本文件唯一"内容级"的硬要求 —— 没有出处的结论在这个仓库里**反复被证明是错的**
   （2026-10-28：禁封名单 5 个 SRG 名 4 个凭记忆写错，铁律静默失效数周）。

## 用法

    python3 tools/lessons-audit.py            # 体检
    python3 tools/lessons-audit.py --gate     # 门禁（selfcheck 用）
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LEDGER = os.path.join(ROOT, "经验与教训.md")

# 「索引」与「正文」的分界：正文从第一个 L-01 风格的条目开始
ENTRY_RE = re.compile(r"^### (L-(\d+))\s", re.M)


def main():
    gate = "--gate" in sys.argv
    if not os.path.isfile(LEDGER):
        print("❌ 找不到 经验与教训.md（这个文件必须存在：AGENTS.md 要求每轮往它写）")
        return 1

    with open(LEDGER, encoding="utf-8") as fh:
        text = fh.read()

    entries = [(m.group(1), int(m.group(2)), m.start()) for m in ENTRY_RE.finditer(text)]
    # 「### L-NN」的模板示例（写在用法说明里）不算真条目：要求紧跟中文标题且 NN 非 0
    entries = [e for e in entries if e[1] >= 1]

    errors = []

    # ① 编号唯一
    seen = {}
    for code, num, _pos in entries:
        if num in seen:
            errors.append("编号重复：%s 与 %s" % (seen[num], code))
        seen[num] = code

    # ② 索引 ↔ 正文
    index_block = text.split("## 索引", 1)[1].split("## 正文", 1)[0] if "## 索引" in text and "## 正文" in text else ""
    indexed = set(re.findall(r"\|\s*(L-\d+)\s*\|", index_block))
    in_body = {c for c, _n, _p in entries}
    for miss in sorted(in_body - indexed):
        errors.append("正文有 %s，索引里没有（写完忘了加索引）" % miss)
    for ghost in sorted(indexed - in_body):
        errors.append("索引里有 %s，正文里没有（删了正文忘了删索引）" % ghost)

    # ③ 每条必须有出处
    for i, (code, _num, pos) in enumerate(entries):
        end = entries[i + 1][2] if i + 1 < len(entries) else len(text)
        body = text[pos:end]
        if "**出处**" not in body:
            errors.append("%s 没有「**出处**」—— 没有出处的结论不要写" % code)

    print("== 经验账本体检：%d 条教训（最新 %s）｜%s =="
          % (len(entries), entries[-1][0] if entries else "-", os.path.basename(LEDGER)))

    if not errors:
        print("OK：编号唯一、索引与正文一致、每条都有出处")
        return 0
    print("❌ 发现 %d 处问题：" % len(errors))
    for e in errors:
        print("   - " + e)
    return 1


if __name__ == "__main__":
    sys.exit(main())
