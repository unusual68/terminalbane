#!/usr/bin/env python3
"""裸空 catch 门禁（【修626-CS】治"静默失效"的源头）。

背景（实测）：源码里 **2506 个** `catch (...) { }` 空吞异常，占全部 catch 的 ~69%。
本项目的头号故障模式就是"防线没生效，但一声不响"（历史：`equals("L")` 恒 false、
`if(false&&)` 死分支、补丁没落地到该文件…）。空 catch 本身不是错，**无声**才是错。

本工具做两件事：
  1. **冻结存量**：`tools/catch-baseline.txt` 记录每个文件的裸空 catch 数；
     只要**任何文件超基线**（或总量超基线）就失败，并打出具体行号。
  2. **给出出路**：要故意吞异常，就在空体里写一句理由注释，例如
         } catch (Throwable ignored) { /* 允许：对手的类可能没加载 */ }
     带注释 = 非空 ⇒ 本工具不再计数（"要不要紧、为什么"由写代码的人当场说清）。

用法：
    python3 tools/catch-audit.py             # 只检查（超基线就 exit 1）
    python3 tools/catch-audit.py --update    # 把当前计数写成新基线（须在提交说明里解释为什么涨）
    python3 tools/catch-audit.py --tighten [N]
                                             # 收紧基线 + 设"递减预算"：目标 = 当前 - N（默认 50）
    python3 tools/catch-audit.py --list      # 列出当前每个文件的计数（降噪：只列 >0）

【接手轮 · 2026-10-15】两条新增纪律（(g) 空 catch 分级）：
  ① **热路径零容忍**：HOT 名单里的文件（transform / 字节码手术 / 封印闸门 / mixin 裁决）**不允许**
     裸空 catch —— 那里的"静默"会直接表现为"防线静默失效"。要么写理由注释，
     要么（推荐）改成 `AgentLog.count("silent:<类>")` / `SilentWatch.note("<类>", t)`
     —— 异常仍然被吞，但**不再无声**（agent 摘要行会打 `静默=TOP3`）。
  ② **递减预算**：基线里带 `TARGET` 行；每次检查都报"距目标还差多少 / 本轮净减多少"，
     并列出**最该动手的 TOP5 文件**。目标由 `--tighten` 收紧，禁止重新调高。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BASELINE = os.path.join(ROOT, "tools", "catch-baseline.txt")
SCAN_DIRS = ["源码"]
# 裸空 catch = catch(…){ 只有空白 }
#   · 注释不算空白 ⇒ 想静默吞异常就必须留一句理由（这是本门禁的"出路"）
BARE = re.compile(r"catch\s*\([^)]*\)\s*\{\s*\}")

# 热路径名单（这些文件里的裸空 catch = "防线静默失效"的第一现场）：
#   · agent：改字节的总闸门 / 字节码手术 / 封印闸门
#   · mod ：mixin 裁决与闸门（类加载期动手，出问题最难查）
HOT = [
    "源码/agent/BaneTransformer.java",
    "源码/agent/BytecodeEditor.java",
    "源码/agent/SealGate.java",
    "源码/agent/InterventionPolicy.java",
    "源码/mod_src/com/terminalbane/core/MixinPolicy.java",
    "源码/mod_src/com/terminalbane/core/MixinGate.java",
    "源码/mod_src/com/terminalbane/core/FreezeDeny.java",
]


def scan():
    counts = {}
    total = 0
    for d in SCAN_DIRS:
        base = os.path.join(ROOT, d)
        for dirpath, _dirnames, filenames in os.walk(base):
            for fn in filenames:
                if not fn.endswith(".java"):
                    continue
                p = os.path.join(dirpath, fn)
                rel = os.path.relpath(p, ROOT)
                try:
                    text = open(p, encoding="utf-8", errors="replace").read()
                except Exception:
                    continue
                # 【接手轮】`源码/mod_core/` 里**不参与编译**的副本不计入预算（改它们等于没改，
                #   会把"递减预算"的注意力引到错的地方）；但会被 build-agent.sh 拷走的 4 件例外。
                if rel.startswith("源码/mod_core/") and os.path.basename(rel) not in (
                        "BaneModRegistry.java", "HookBridge.java", "NativeProbe.java", "HookBridge165.java"):
                    continue
                n = len(BARE.findall(text))
                if n:
                    counts[rel] = n
                    total += n
    return counts, total


def read_baseline():
    data = {}
    if not os.path.isfile(BASELINE):
        return data
    for ln in open(BASELINE, encoding="utf-8"):
        s = ln.strip()
        if not s or s.startswith("#"):
            continue
        parts = s.rsplit("\t", 1)
        if len(parts) != 2:
            continue
        try:
            data[parts[0]] = int(parts[1])
        except ValueError:
            continue
    return data


def write_baseline(counts, total, target=None):
    with open(BASELINE, "w", encoding="utf-8") as w:
        w.write("# 裸空 catch 基线（【修626-CS】）。由 tools/catch-audit.py --update 生成。\n")
        w.write("# 纪律：**只许降不许升**。要新增静默吞异常，请在空体里写理由注释（带注释就不算裸空）。\n")
        w.write("# 格式：<相对路径>\\t<裸空 catch 数>\n")
        w.write("TOTAL\t%d\n" % total)
        if target is not None:
            w.write("TARGET\t%d\n" % target)
        for rel in sorted(counts):
            w.write("%s\t%d\n" % (rel, counts[rel]))


def main():
    argv = sys.argv[1:]
    counts, total = scan()
    if "--list" in argv:
        for rel in sorted(counts, key=lambda k: -counts[k]):
            print("%5d  %s" % (counts[rel], rel))
        print("== 合计 %d 个文件 / %d 处裸空 catch ==" % (len(counts), total))
        return 0
    if "--update" in argv:
        write_baseline(counts, total)
        print("已写入基线：%d 个文件 / %d 处（tools/catch-baseline.txt）" % (len(counts), total))
        return 0
    if "--tighten" in argv:
        i = argv.index("--tighten")
        step = 50
        if i + 1 < len(argv) and argv[i + 1].isdigit():
            step = int(argv[i + 1])
        new_target = max(0, total - step)
        write_baseline(counts, total, new_target)
        print("已收紧基线：当前 %d 处 ⇒ **递减目标 %d 处**（本轮要求再消灭 %d 处）"
              % (total, new_target, step))
        return 0

    # ① 热路径零容忍（先查，最痛）
    hot_bad = []
    for rel in HOT:
        if counts.get(rel, 0) > 0:
            hot_bad.append((rel, counts[rel]))
    if hot_bad:
        print("FAIL: **热路径出现裸空 catch**（这里的静默 = 防线静默失效）：")
        for rel, n in hot_bad:
            print("   %s：%d 处" % (rel, n))
            try:
                for i, ln in enumerate(open(os.path.join(ROOT, rel), encoding="utf-8", errors="replace"), 1):
                    if BARE.search(ln):
                        print("        %s:%d  %s" % (rel, i, ln.strip()[:110]))
            except Exception:
                pass
        print("   出路：改成 AgentLog.count(\"silent:<类>\") / SilentWatch.note(\"<类>\", t)（异常仍被吞，但不再无声），"
              "或写 `/* 允许：理由 */`。")
        return 1

    base = read_baseline()
    if not base:
        print("FAIL: 缺基线文件 tools/catch-baseline.txt ⇒ 先跑 python3 tools/catch-audit.py --update")
        return 2
    base_total = base.pop("TOTAL", None)
    target = base.pop("TARGET", None)
    grew = []
    for rel, n in sorted(counts.items()):
        b = base.get(rel, 0)
        if n > b:
            grew.append((rel, b, n))
    new_files = [r for r in grew if r[0] not in base]
    if grew or (base_total is not None and total > base_total):
        print("FAIL: 裸空 catch 超出基线（**新增了静默吞异常**）")
        for rel, b, n in grew:
            print("   %s：基线 %d ⇒ 现在 %d" % (rel, b, n))
            try:
                for i, ln in enumerate(open(os.path.join(ROOT, rel), encoding="utf-8", errors="replace"), 1):
                    if BARE.search(ln):
                        print("        %s:%d  %s" % (rel, i, ln.strip()[:110]))
            except Exception:
                pass
        if base_total is not None and total > base_total:
            print("   合计：基线 %d ⇒ 现在 %d（+%d）" % (base_total, total, total - base_total))
        print("   出路：把 catch 体里写一句理由注释（如 `/* 允许：对手类可能未加载 */`）即不再计数；"
              "确实要放宽基线请跑 --update 并在提交说明里解释。")
        return 1
    improved = [(r, base.get(r, 0), n) for r, n in counts.items() if n < base.get(r, 0)]
    print("OK: 裸空 catch 未超基线（当前 %d 处；基线 %s%s%s）；热路径 %d 个文件全部干净"
          % (total, base_total,
             "；本次减少 %d 个文件" % len(improved) if improved else "",
             "；新增文件 %d" % len(new_files) if new_files else "", len(HOT)))
    if improved:
        print("   （好消息：有文件在减少，可跑 --update / --tighten 把基线收紧）")
    # ② 递减预算：报进度 + 点名最该动手的文件（不失败——进度是"压力"，不是"闸门"）
    if target is not None:
        left = total - target
        if left > 0:
            print("   递减预算：目标 %d 处，当前 %d 处 ⇒ **还差 %d 处**。TOP5 待处理（按裸空数）："
                  % (target, total, left))
            for rel, n in sorted(counts.items(), key=lambda kv: -kv[1])[:5]:
                print("        %5d  %s" % (n, rel))
        else:
            print("   递减预算：**已达标**（目标 %d，当前 %d）⇒ 跑 --tighten 定下一档" % (target, total))
    return 0


if __name__ == "__main__":
    sys.exit(main())
