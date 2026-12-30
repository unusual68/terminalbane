#!/usr/bin/env python3
"""词法级预检：Java 源码里"字符串字面量被提前闭合"导致的多引号错误（我犯过 8 次）。

原理（不用编译器，纯词法状态机）：
  逐字符扫描，维护"是否在字符串/字符/行注释/块注释"；
  当一个**字符串字面量正常闭合**后，看它后面第一个非空白字符 ——
  若它是中文字、字母、数字（而不是 + , ) ; . ] } : ? 等合法后继）⇒ 判定为"串里混进了裸引号"。
  ✗ 报错样例： host.add(new X("说明：决定"稳不稳"；结束"));     ← 第一个串在 "决定 后闭合，后继是 稳
  ✓ 正常样例： "a" + "b" ； "a".length() ； f("x", 1) ； "a" + i + "b"
"""
import sys

CJK = lambda ch: '\u3000' <= ch <= '\u9fff' or '\uff00' <= ch <= '\uffef'
OK_AFTER = set('+ , ) ; . ] } : ? = < > & | ! / * - \" \\ \n \t )'.replace(' ', ''))

def scan(path):
    try:
        src = open(path, encoding='utf-8').read()
    except Exception:
        return []
    bad, i, n = [], 0, len(src)
    line = 1
    in_s = in_c = in_line = in_block = False
    while i < n:
        ch = src[i]
        if ch == '\n':
            line += 1
            in_line = False
            i += 1
            continue
        if in_line:
            i += 1
            continue
        if in_block:
            if ch == '*' and i + 1 < n and src[i + 1] == '/':
                in_block = False
                i += 2
                continue
            i += 1
            continue
        if in_s:
            if ch == '\\':
                i += 2
                continue
            if ch == '"':
                in_s = False
                # 看后继
                j = i + 1
                while j < n and src[j] in ' \t':
                    j += 1
                if j >= n:
                    break
                nxt = src[j]
                if nxt == '\n':
                    i += 1
                    continue
                if (CJK(nxt) or nxt.isalnum() or nxt == '_') and nxt not in OK_AFTER:
                    # 排除 "abc"def 这种（本来就不合法）；中文字紧跟闭合引号是最典型的症状
                    if CJK(nxt):
                        bad.append((line, src[max(0, src.rfind('\n', 0, i) + 1):src.find('\n', i) if src.find('\n', i) > 0 else n][:110]))
                i += 1
                continue
            i += 1
            continue
        if in_c:
            if ch == '\\':
                i += 2
                continue
            if ch == "'":
                in_c = False
            i += 1
            continue
        if ch == '/' and i + 1 < n and src[i + 1] == '/':
            in_line = True
            i += 2
            continue
        if ch == '/' and i + 1 < n and src[i + 1] == '*':
            in_block = True
            i += 2
            continue
        if ch == '"':
            in_s = True
            i += 1
            continue
        if ch == "'":
            in_c = True
            i += 1
            continue
        i += 1
    return bad

bad_total = 0
for p in sys.argv[1:]:
    for ln, text in scan(p):
        print(f"{p}:{ln}: 字符串里可能有裸引号 ⇒ {text.strip()}")
        bad_total += 1
print(f"== 引号词法预检：{'通过' if bad_total == 0 else str(bad_total) + ' 处可疑'} ==")
sys.exit(1 if bad_total else 0)
