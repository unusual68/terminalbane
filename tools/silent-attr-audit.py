#!/usr/bin/env python3
"""【CR85e】静默异常「带因」门禁：catch 里的 SilentWatch.count 必须把异常传进去。

背景（roadmap 3.2）：{@code catch (Throwable ignored) { SilentWatch.count("EntityPurge"); }} 只能告诉
我们"某个桶抛了 439 次"，**不知道抛什么、哪一行** —— 实机排障就卡在这一步。
现在 SilentWatch.count(String, Throwable) 会在每个点位首次出现时记「异常类 + 栈顶 8 帧」。

本门禁钉住这条：**catch 块里出现 SilentWatch.count("tag") 无第二参数 ⇒ 失败**。
（不在 catch 块里的调用不受限：那里本来就没有异常对象。）
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "源码")
CATCH = re.compile(r'catch\s*\(\s*([\w.$<>\[\]]+)\s+(\w+)\s*\)\s*\{')
ONE_ARG = re.compile(r'SilentWatch\.count\(\s*"[^"]*"\s*\)')
TWO_ARG = re.compile(r'SilentWatch\.count\(\s*"[^"]*"\s*,')


def blocks(src):
    """逐个 catch 块：(起始偏移, 参数类型, 参数名, 块体)。"""
    i = 0
    while True:
        m = CATCH.search(src, i)
        if not m:
            return
        j = m.end() - 1
        depth = 0
        k = j
        while k < len(src):
            if src[k] == '{':
                depth += 1
            elif src[k] == '}':
                depth -= 1
                if depth == 0:
                    break
            k += 1
        yield m.start(), m.group(1), m.group(2), src[m.end():k]
        i = m.end()


def main():
    bad = []
    total = 0
    with_t = 0
    for dirpath, _d, files in os.walk(SRC):
        for fn in files:
            if not fn.endswith(".java"):
                continue
            p = os.path.join(dirpath, fn)
            src = open(p, encoding="utf-8").read()
            for off, _t, _name, body in blocks(src):
                with_t += len(TWO_ARG.findall(body))
                for m in ONE_ARG.finditer(body):
                    total += 1
                    line = src.count("\n", 0, off + m.start()) + 1
                    bad.append((p.replace(ROOT + "/", ""), line, m.group(0)))
    if bad:
        print("FAIL: catch 里的 SilentWatch.count 没带异常（只记桶、不记因）")
        for p, line, txt in bad[:40]:
            print("   %s:%d  %s" % (p, line, txt))
        print("   出路：改成 SilentWatch.count(\"点位\", 捕获变量)；点位名按方法细分（如 EntityPurge#onServerTick）。")
        return 1
    print("OK: catch 里的静默计数全部带因（%d 处两参数写法）" % with_t)
    return 0


if __name__ == "__main__":
    sys.exit(main())
