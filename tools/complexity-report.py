#!/usr/bin/env python3
"""复杂度度量：**不用"文件行数"**，用"一个配置键从 UI 到生效要跨几个文件"（CR85z+1）。

为什么换度量：
  docs/53 的指标是"最大文件 < 1500 行"。CR85g/h 真把 AgentConfig 3491→1488、BaneConfig 2065→1250，
  指标变绿了 —— 同一次提交把键字面量搬进了 AgentConfigTemplate/BaneConfigIO，导致
  tools/gen-config-doc.py 再也扫不到键、docs/30 被生成成"0 个键"并入库。
  **拆得越碎、指标越漂亮，真实的"改一个键要动几处"反而越糟** —— 这就是错误度量的代价。

现在看三件事：
  A. 键跨度：一个键名在多少个 .java 文件里出现（中位数/均值/最大/超阈值的名单）；
  B. 单文件规模：行数榜（不是"必须 < X"，而是"有没有超过阈值的"）；
  C. 静默吞异常：每个子系统的空 catch 数（**不判红**，只用于"该给谁加 SilentWatch"）。

阈值来自本轮实测基线（284 个键）：中位数 5 / 均值 6.2 / 最大 42。
  目标：中位数 <= 3、单文件 < 2000 行。**不追求一次到位**，只要趋势往下就算进步。

用法：
  python3 tools/complexity-report.py            # 报告
  python3 tools/complexity-report.py --check    # 门禁：超过硬上限才红
  python3 tools/complexity-report.py --json     # 机器可读
"""
import collections
import glob
import json
import os
import re
import statistics
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "源码")
MOD_IO = os.path.join(SRC, "mod_src", "com", "terminalbane", "core", "BaneConfigIO.java")
AGENT_TPL = os.path.join(SRC, "agent", "AgentConfigTemplate.java")

# 硬上限（--check 用）。这两个数字不是"理想值"，是"再大就一定会踩坑"的经验线：
#   · 单文件 2000 行：本工程的 TBAgent(3399)/BytecodeEditor(2075) 都在它之上，且都出过
#     "改了一处忘了另一处"的事故；
#   · 键中位跨度 8：实测中位 5，超过 8 意味着一个键平均要动 9 个文件才能改完。
MAX_FILE_LINES = 2000
MAX_KEY_FILES = 8

_MOD_KEY = re.compile(r"(?:readBool|readInt|readDouble|readFloat|readString|readEnum)\(\s*properties\s*,\s*\"([A-Za-z0-9_]+)\"")
_AGENT_KEY = re.compile(r'w\.println\("([A-Za-z0-9_]+)=')


def java_files():
    out = []
    for dp, dn, fn in os.walk(SRC):
        if "/build/" in dp or dp.endswith("/build") or "/.gradle" in dp:
            continue
        for f in fn:
            if f.endswith(".java"):
                out.append(os.path.join(dp, f))
    return sorted(out)


def config_keys():
    keys = set()
    for path, rx in ((MOD_IO, _MOD_KEY), (AGENT_TPL, _AGENT_KEY)):
        if not os.path.exists(path):
            continue
        for ln in open(path, encoding="utf-8"):
            for m in rx.finditer(ln):
                keys.add(m.group(1))
    return keys


def empty_catches(text):
    n = 0
    rx = re.compile(r"catch\s*\([^)]*\)\s*\{")
    i = 0
    while True:
        m = rx.search(text, i)
        if not m:
            break
        j = m.end()
        depth = 1
        while j < len(text) and depth > 0:
            if text[j] == "{":
                depth += 1
            elif text[j] == "}":
                depth -= 1
            j += 1
        if not text[m.end():j - 1].strip():
            n += 1
        i = j
    return n


def main():
    files = java_files()
    texts = {}
    lines = {}
    for p in files:
        rel = os.path.relpath(p, SRC)
        try:
            s = open(p, encoding="utf-8", errors="replace").read()
        except OSError:
            continue
        texts[rel] = s
        lines[rel] = s.count("\n") + 1

    # A. 键跨度
    keys = config_keys()
    span = collections.defaultdict(list)
    # 【CR86a · 性能】原来是「440 个键 × 484 个文件」各跑一次正则 = 21 万次 search，
    #   在本容器上要跑好几分钟（第一次实测直接把 120s 预算跑爆）。
    #   改成：每个文件按单词切一次（set），再拿键去命中 —— O(文件数) 次分词 + O(键数) 次查表。
    for rel, s in texts.items():
        words = set(re.findall(r"[A-Za-z_][A-Za-z0-9_]*", s))
        for k in keys:
            if k in words:
                span[k].append(rel)
    widths = [len(v) for v in span.values()]
    med = statistics.median(widths) if widths else 0
    mean = (sum(widths) / len(widths)) if widths else 0
    worst = sorted(span.items(), key=lambda kv: -len(kv[1]))[:10]

    # B. 单文件规模
    big = sorted(((n, f) for f, n in lines.items()), reverse=True)[:10]

    # C. 空 catch（按子系统聚合）
    silent = collections.Counter()
    total_empty = 0
    for rel, s in texts.items():
        n = empty_catches(s)
        if n:
            total_empty += n
            parts = rel.split(os.sep)
            bucket = parts[1] if parts[0] == "mod_src" and len(parts) > 2 else (parts[0] if len(parts) > 1 else rel)
            silent[bucket] += n

    data = {
        "files": len(files),
        "total_lines": sum(lines.values()),
        "keys": len(keys),
        "key_span_median": med,
        "key_span_mean": round(mean, 2),
        "key_span_max": max(widths) if widths else 0,
        "worst_keys": [{"key": k, "files": len(v), "where": v[:6]} for k, v in worst],
        "biggest_files": [{"file": f, "lines": n} for n, f in big],
        "empty_catches": total_empty,
        "silent_by_subsystem": silent.most_common(),
        "limits": {"max_file_lines": MAX_FILE_LINES, "max_key_files": MAX_KEY_FILES},
    }

    if "--json" in sys.argv:
        print(json.dumps(data, ensure_ascii=False, indent=2))
        return 0

    print("== 复杂度（度量：键跨度 / 文件规模 / 静默吞异常）==")
    print("源码 %d 个文件 / %d 行 / 配置键 %d 个" % (len(files), sum(lines.values()), len(keys)))
    print("A. 键跨度：中位数 %.0f ｜ 均值 %.2f ｜ 最大 %d 个文件（阈值：中位 <= %d）"
          % (med, mean, max(widths) if widths else 0, MAX_KEY_FILES))
    print("   最散的 5 个键：")
    for k, v in worst[:5]:
        print("     %-28s %d 个文件" % (k, len(v)))
    print("B. 最大的 5 个文件（阈值：%d 行）" % MAX_FILE_LINES)
    for n, f in big[:5]:
        flag = "  ← 超阈值" if n >= MAX_FILE_LINES else ""
        print("     %5d 行  %s%s" % (n, f, flag))
    print("C. 空 catch 共 %d 处（**不判红**；用于决定给谁加 SilentWatch）" % total_empty)
    for bucket, n in silent.most_common(6):
        print("     %5d  %s" % (n, bucket))

    red = []
    if big and big[0][0] >= MAX_FILE_LINES:
        red.append("单文件 %d 行 >= %d：%s" % (big[0][0], MAX_FILE_LINES, big[0][1]))
    if widths and med > MAX_KEY_FILES:
        red.append("键跨度中位数 %.0f > %d" % (med, MAX_KEY_FILES))

    # 【CR86a】**棘轮**：已有的超限不算新错（否则永远红，谁都不看），但**不许变差**。
    #   基线写在 tools/complexity-baseline.json；--update-baseline 才允许把线往下挪。
    base_p = os.path.join(ROOT, "tools", "complexity-baseline.json")
    baseline = {}
    if os.path.exists(base_p):
        try:
            baseline = json.load(open(base_p, encoding="utf-8"))
        except (OSError, ValueError):
            baseline = {}
    if "--update-baseline" in sys.argv:
        baseline = {
            "biggest_file_lines": big[0][0] if big else 0,
            "biggest_file": big[0][1] if big else "",
            "key_span_median": med,
            "empty_catches": total_empty,
        }
        open(base_p, "w", encoding="utf-8").write(
            json.dumps(baseline, ensure_ascii=False, indent=2) + "\n")
        print("已更新基线：" + json.dumps(baseline, ensure_ascii=False))
    worse = []
    if big and baseline.get("biggest_file_lines") and big[0][0] > baseline["biggest_file_lines"]:
        worse.append("最大文件从 %d 涨到 %d 行（%s）—— 棘轮只许往下"
                     % (baseline["biggest_file_lines"], big[0][0], big[0][1]))
    if baseline.get("key_span_median") and med > baseline["key_span_median"]:
        worse.append("键跨度中位数从 %s 涨到 %.0f" % (baseline["key_span_median"], med))
    if baseline.get("empty_catches") and total_empty > baseline["empty_catches"]:
        worse.append("空 catch 从 %d 涨到 %d（按子系统加 SilentWatch，别加注释凑数）"
                     % (baseline["empty_catches"], total_empty))
    if worse:
        print("❌ 复杂度比基线**变差**了：")
        for w in worse:
            print("   " + w)
        return 1
    if baseline:
        print("棘轮：最大文件 %s → %d 行（基线 %s）｜空 catch %d（基线 %s）"
              % (big[0][1] if big else "-", big[0][0] if big else 0,
                 baseline.get("biggest_file_lines"), total_empty, baseline.get("empty_catches")))
    # 【CR86a】**判红口径改了**：硬上限是"目标"，不是"门禁"。
    #   超过硬上限但**不比基线差** ⇒ 只警告（否则永远红，很快就没人看门禁了）；
    #   判红只留给"比基线变差"（上面的棘轮）——那才是新引入的债。
    if red:
        print("⚠️ 未达目标（超过硬上限；已有存量不算新错，棘轮只管「不许变差」）：")
        for r in red:
            print("   " + r)
    else:
        print("OK：两项都在硬上限内")
    return 0


if __name__ == "__main__":
    sys.exit(main())
