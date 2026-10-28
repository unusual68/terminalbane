#!/usr/bin/env python3
"""
【修633】「读不到就放行」审计 —— 盯**防护判据**在 catch 里的放行。

背景（2026-10-28 连续三个真缺陷的共性）：
  修630  transformer 名单读不到 ⇒ 判「未定」⇒ 这条防线盲飞两周
  修631  我方是动态代理 ⇒ 类名判不出 ⇒ 每局误报「被摘除」70 次
  修632  agent 侧判据用错 ⇒ 自我基线永远误判
  三次都是：**判据拿不到信息时，代码沉默地放行了**。

为什么不能用"catch 里 return true/false"当判据：
  全量有 318 处，其中绝大多数是正常防御 ——
    `isValid()` 里 return false = "无效"（安全方向）
    `canUse()`  里 return false = "不能用"（安全方向）
  真正危险的是**防护判据的"放行"方向**：
    `shouldBlock()` 里 return false = 不拦了（危险）
    `isTrusted()`   里 return true  = 当自己人（危险）
    `isSealed()`    里 return false = 没封住（危险）

所以本工具按**方法名 + 返回值的语义组合**判定，而不是只看返回值。

用法：
  python3 tools/silent-pass-audit.py            # 汇总 + 明细
  python3 tools/silent-pass-audit.py --json     # 机器可读
"""
import os
import re
import sys
import json

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "源码")

CATCH = re.compile(r"catch\s*\(\s*([\w.$<>\[\]]+)\s+(\w+)\s*\)\s*\{")
BOOL_RET = re.compile(r"return\s+(true|false)\s*;")
TRACE_RE = re.compile(r"(AgentLog\.(warn|info|error|throttled)|SilentWatch\.(count|note)|AgentLog\.count|ActionLedger\.record|event\()")
METHOD = re.compile(r"(?:public|private|protected|static|final|synchronized|\s)+[\w.<>\[\], ?]+\s+(\w+)\s*\([^)]*\)\s*\{")

# 防护判据：名字里带这些词 ⇒ 返回值有"放行/拦截"语义
GUARD_WORDS = re.compile(
    r"(block|deny|reject|forbid|guard|shield|seal|trust|allow|safe|protect|immune|exempt|"
    r"whitelist|blacklist|ban|forbid|veto|skip|bypass)",
    re.I)


def catch_blocks(src):
    i = 0
    while True:
        m = CATCH.search(src, i)
        if not m:
            return
        j = m.end() - 1
        depth = 0
        k = j
        while k < len(src):
            c = src[k]
            if c == "{":
                depth += 1
            elif c == "}":
                depth -= 1
                if depth == 0:
                    break
            k += 1
        body = src[m.end():k]
        line = src.count("\n", 0, m.start()) + 1
        yield line, m.group(1), body, m.start()
        i = k + 1


def method_name(src, offset):
    head = src[:offset]
    ms = list(METHOD.finditer(head))
    return ms[-1].group(1) if ms else "?"


def scan(path):
    try:
        src = open(path, encoding="utf-8", errors="replace").read()
    except Exception:
        return []
    out = []
    for line, typ, body, off in catch_blocks(src):
        m = BOOL_RET.search(body)
        if not m:
            continue
        mname = method_name(src, off)
        if not GUARD_WORDS.search(mname):
            continue
        val = m.group(1)
        # 放行方向：shouldBlock/deny/reject/ban → false 是放行；
        #           isTrusted/allowed/safe/exempt → true 是放行
        neg = re.search(r"(block|deny|reject|forbid|ban|veto)", mname, re.I)
        if neg:
            pass_dir = "false"
        else:
            pass_dir = "true"
        if val != pass_dir:
            continue   # 不是放行方向，跳过
        traced = bool(TRACE_RE.search(body))
        out.append({
            "file": os.path.relpath(path, ROOT),
            "line": line,
            "method": mname,
            "catch": typ,
            "returns": val,
            "level": "M" if traced else "H",
        })
    return out


def main():
    as_json = "--json" in sys.argv
    findings = []
    for dp, dn, fn in os.walk(SRC):
        for f in fn:
            if f.endswith(".java"):
                findings.extend(scan(os.path.join(dp, f)))
    h = [x for x in findings if x["level"] == "H"]
    m = [x for x in findings if x["level"] == "M"]
    if as_json:
        print(json.dumps({"H": h, "M": m}, ensure_ascii=False, indent=1))
        return 0
    # 【修633】基线门禁：H 级必须为 0（本次已清零），新增即失败。
    #   M 级允许存在（有 SilentWatch 记账，方向保守），但逐条列出供人工复核。
    if "--gate" in sys.argv:
        if h:
            print("❌ 「读不到就放行」新增了 %d 处 H 级（catch 里放行且无任何痕迹）" % len(h))
            for x in h:
                print("   %s:%d %s() → return %s" % (x["file"], x["line"], x["method"], x["returns"]))
            print("   修法：要么改成保守方向，要么加 SilentWatch.note(...) 留痕。")
            return 1
        print("OK: 「读不到就放行」H 级 = 0（防护判据在异常时都会留痕）")
        return 0
    print("== 「读不到就放行」审计（防护判据 · 放行方向）==")
    print("  H（catch 里放行、无任何痕迹）：%d 处" % len(h))
    print("  M（有计数但不上报）        ：%d 处" % len(m))
    for title, arr in (("H 级（出事无从查起）", h), ("M 级（有痕迹但不上报）", m)):
        if not arr:
            continue
        print("")
        print("  " + title + "：")
        for x in arr:
            print("    %-48s:%-5d %s() catch(%s) → return %s"
                  % (x["file"], x["line"], x["method"], x["catch"], x["returns"]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
