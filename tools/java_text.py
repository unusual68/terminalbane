#!/usr/bin/env python3
"""Java 源码的**可信文本处理**（给审计工具共用）。

为什么需要单独一个模块：审计工具常要"只看代码、不看注释"，
而**朴素的 `re.sub(r'/\\*.*?\\*/', '', text)` 是错的** —— 它会把 `//` 行注释里的
`/*`（例如 `// 对 org/lwjgl/system/*：就地重算栈图`）当成块注释开头，
一路吞到很久以后的 `*/`，把**几十上百行真代码当成注释删掉**。

实测（2026-10-15，接手轮）：`源码/agent/BaneTransformer.java` 第 952 行
`// … org/lwjgl/system/*：就地 COMPUTE_FRAMES 重算栈图并回写` 里的 `/*`
让朴素剥离吞掉 952→1049 共 97 行，其中 **69 行是真代码**（修477 帧救援等），
于是"规则表体检"误报 `R_SELF_JUMP 声明了但没接线`。
Java 编译器不受影响（`//` 注释到行尾即止）——**错的是审计工具**。

本模块用一个小扫描器正确处理四种状态：普通代码 / 行注释 / 块注释 / 字符串与字符字面量。

用法：
    from java_text import code_only          # 去掉注释（字符串内容保留）
    code_only(text)                          # 去注释
    code_only(text, keep_strings=False)      # 连字符串内容也抹成 ""（只关心结构时用）
"""
import re

__all__ = ["code_only"]


def code_only(text, keep_strings=True):
    """返回"只有代码"的文本：注释被替换为等长空白（保住行号），字面量按需保留。"""
    if not text:
        return text
    out = []
    i = 0
    n = len(text)
    state = 0          # 0=代码 1=行注释 2=块注释 3=字符串 4=字符
    while i < n:
        c = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if state == 0:
            if c == "/" and nxt == "/":
                state = 1
                out.append("  ")
                i += 2
                continue
            if c == "/" and nxt == "*":
                state = 2
                out.append("  ")
                i += 2
                continue
            if c == '"':
                state = 3
                out.append(c if keep_strings else '"')
                i += 1
                continue
            if c == "'":
                state = 4
                out.append(c if keep_strings else "'")
                i += 1
                continue
            out.append(c)
            i += 1
            continue
        if state == 1:                       # 行注释：到行尾（换行保留，护住行号）
            if c == "\n":
                state = 0
                out.append("\n")
            else:
                out.append(" ")
            i += 1
            continue
        if state == 2:                       # 块注释：到 */
            if c == "*" and nxt == "/":
                state = 0
                out.append("  ")
                i += 2
                continue
            out.append("\n" if c == "\n" else " ")
            i += 1
            continue
        if state == 3:                       # 字符串
            if c == "\\":
                out.append(c)
                if i + 1 < n:
                    out.append(text[i + 1])
                i += 2
                continue
            if c == '"':
                state = 0
            out.append(c if keep_strings else " ")
            i += 1
            continue
        # state == 4 字符字面量
        if c == "\\":
            out.append(c)
            if i + 1 < n:
                out.append(text[i + 1])
            i += 2
            continue
        if c == "'":
            state = 0
        out.append(c if keep_strings else " ")
        i += 1
    return "".join(out)


def _selftest():
    """自测：本题就是被这个坑咬过，所以留一组断言。"""
    cases = [
        # `//` 里的 `/*` 不得开启块注释
        ('// 见 org/lwjgl/system/*：说明\nint a = 1;\n', 'int a = 1;', True),
        # 真块注释要能被去掉，且保住行号
        ('/* c\nc */\nint b = 2;\n', 'int b = 2;', True),
        # 字符串里的 // 不得当注释
        ('String u = "http://x/y";\nint c = 3;\n', 'int c = 3;', True),
        # 字符串里的 /* 同理
        ('String s = "a/*b";\nint d = 4;\n', 'int d = 4;', True),
        # 注释跨行不影响后面的代码可见
        ('int e = 5; // tail\nint f = 6;\n', 'int e = 5;', True),
    ]
    bad = 0
    for src, needle, want in cases:
        got = needle in code_only(src)
        if got != want:
            bad += 1
            print("  ✗ 自测失败：期望 %r in code_only(%r) == %s" % (needle, src[:28], want))
    print("== java_text 自测：%d 通过 / %d 失败 ==" % (len(cases) - bad, bad))
    return 1 if bad else 0


if __name__ == "__main__":
    import sys
    sys.exit(_selftest())
