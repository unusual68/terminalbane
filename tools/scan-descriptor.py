#!/usr/bin/env python3
"""预检：JVM 描述符被当作完整字符串比较（本该用 startsWith）。

事故（2026-10-12）：三处写成 `"L".equals(ret)` / `"[".equals(ret)` ⇒ 恒 false ✗
  ⇒ ① 决策中心"引用返回不封"失效；② 原铁律失效；③ sealMethod 把引用返回写成 iconst_0/ireturn（非法字节码）
  ⇒ 打开创造背包时 NPE（Component 名字为 null）。
本脚本把这一整类钉死：描述符字面量（L [ V Z I J F D B C S）只允许在**精确类型判断**里用 equals
（如 "V".equals(ret)、"J".equals(ret)）；出现 "L".equals / "[".equals 一律判错。
"""
import glob, os, re, sys

DESC_ONE = set('VZIJFDBCS')          # 单字符描述符：equals 合法
BAD = {'L', '['}                      # 引用/数组：必须 startsWith

def strip_comment(line):
    """剥离行尾 // 注释（但要尊重字符串里的 //）。"""
    out = []
    in_s = False
    i = 0
    while i < len(line):
        ch = line[i]
        if in_s:
            if ch == '\\':
                out.append(ch); i += 1
                if i < len(line): out.append(line[i])
                i += 1; continue
            if ch == '"': in_s = False
            out.append(ch); i += 1; continue
        if ch == '"':
            in_s = True; out.append(ch); i += 1; continue
        if ch == '/' and i + 1 < len(line) and line[i+1] == '/':
            break
        out.append(ch); i += 1
    return ''.join(out)

bad = 0
warn = 0
for f in glob.glob('源码/**/*.java', recursive=True) + glob.glob('tests/**/*.java', recursive=True):
    try:
        s = open(f, encoding='utf-8').read()
    except Exception:
        continue
    for i, ln in enumerate(s.split('\n'), 1):
        t = ln.strip()
        if t.startswith('//') or t.startswith('*'):
            continue
        code = strip_comment(ln)
        for m in re.finditer(r'"(L|\[)"\.equals\(', code):
            print(f"{f}:{i}: 描述符被 equals 比较（应为 startsWith）：{t[:110]}")
            bad += 1
        for m in re.finditer(r'"(L|\[)"\.equalsIgnoreCase\(', code):
            print(f"{f}:{i}: 同上（equalsIgnoreCase）：{t[:110]}")
            bad += 1
        if re.search(r'!true\b|&&\s*true\b|\|\|\s*false\b', code):
            print(f"{f}:{i}: 内联常量留下的死写法（!true / && true / || false）：{t[:110]}")
            bad += 1
        if re.search(r'\bif \(false\s*&&', code) or re.search(r'&&\s*false\b', code):
            print(f"{f}:{i}: 恒假分支（死代码，容易掩盖失效的判断）：{t[:110]}")
            bad += 1
        # 【接手轮 · 2026-10-15】**恒真分支**：`if (true)` / `else if (true)` 本身不失败（可当块作用域用），
        #   但它会让**后面同级的 else / 后续语句变成不可达** —— 实锤：BaneConfig 的守卫降级路径
        #   就是 `if (true) { … return false; }` + 一段永远走不到的"拒绝降级"代码。
        #   这里只**警告**（列出即治理），不失败：真要有心留恒真分支，请把理由写在行尾注释里。
        if re.search(r'(^|[\s;{}])if \(true\)', code) or re.search(r'else\s+if \(true\)', code):
            if '允许恒真' not in ln and '恒真：' not in ln:
                warn += 1
                print(f"   ⚠ {f}:{i}: 恒真分支（后面的 else/语句不可达；若有意为之请在行尾写「恒真：理由」）：{t[:100]}")
if warn:
    print(f"   （恒真分支警告 {warn} 处：不失败，但请确认不是「以为有守卫、其实永远走另一条路」）")
print(f"== 描述符/死分支预检：{'通过' if bad == 0 else str(bad) + ' 处'}"
      + (f"（另有恒真分支警告 {warn} 处）" if warn else ""))
sys.exit(1 if bad else 0)
