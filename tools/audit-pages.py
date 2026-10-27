#!/usr/bin/env python3
"""UI 页面审计（R1）：逐页统计选项数，并交叉核对引用的 BaneConfig 字段是否"存在 + 有读取 + 有写默认"。

找的病：
  ① 死页：页面构建方法里没有任何选项；
  ② 死选项：选项引用的字段不存在（编译期会拦 ✓）或**从不被 load() 读取**（界面拨了不生效 ✗）；
  ③ 字段存在但没进默认模板（无法持久化 ✗）。
"""
import re, os, sys

mod = '源码/mod_src/com/terminalbane'
pages = open(os.path.join(mod, 'client/BanePages.java'), encoding='utf-8').read()
# 【CR88n · 2026-10-27】★修复「记录说谎」★
#   CR85h 把字段声明（BaneConfig.java）与读写实现（BaneConfigIO.java）拆成两个文件后，
#   本脚本仍只扫 BaneConfig.java 找 getProperty("...") ⇒ 那里一处都没有（实测 0 次）
#   ⇒ ②死选项 把**全部**配置键判成「从不被读取」（实测误报 118 个），③同样全红。
#   smoke-mod.py 第 63 行早已按同样口径拼两个文件，本脚本没跟上 —— 两脚本互相矛盾。
#   现在：字段仍从 BaneConfig 取（声明在那边），读取/写默认从 BaneConfig + BaneConfigIO 合并取。
cfg = open(os.path.join(mod, 'core/BaneConfig.java'), encoding='utf-8').read()
cfg_io = open(os.path.join(mod, 'core/BaneConfigIO.java'), encoding='utf-8').read()
cfg_rw = cfg + cfg_io

# 【CR85e】允许 public static volatile <type> name：总闸字段改成 volatile 后仍要能被这里看见
fields = set(re.findall(r'public static (?:volatile\s+)?(?:boolean|int|long|float|double|String|[A-Z][A-Za-z0-9_]*)\s+([A-Za-z0-9_]+)\s*(?:=[^=]|;)', cfg))
reads = set(re.findall(r'getProperty\(\s*"([A-Za-z0-9_]+)"', cfg_rw))
reads |= set(re.findall(r'\bread[A-Za-z]*\(\s*[^,()]*,\s*"([A-Za-z0-9_]+)"', cfg_rw))
reads |= set(re.findall(r'\bread[A-Za-z]*\(\s*"([A-Za-z0-9_]+)"', cfg_rw))
writes = set(re.findall(r'setProperty\(\s*"([A-Za-z0-9_]+)"', cfg_rw))

# 切出每个 buildXxxPage 方法体
bodies = {}
for m in re.finditer(r'public static void (build[A-Za-z0-9_]+)\(BaneConfigScreen host\) \{', pages):
    name = m.group(1)
    i = pages.find('{', m.end() - 1)
    depth = 0; j = i
    while j < len(pages):
        if pages[j] == '{': depth += 1
        elif pages[j] == '}':
            depth -= 1
            if depth == 0: break
        j += 1
    bodies[name] = pages[i:j]

opt_re = re.compile(r'new (?:BooleanOption|NumberOption|LabelOption|ButtonOption|CategoryOption|StringOption|EnumOption)\s*\(')
dead_pages, dead_fields, no_write, page_stats = [], set(), set(), []
for name, body in sorted(bodies.items()):
    opts = len(opt_re.findall(body))
    refs = set(re.findall(r'BaneConfig\.([A-Za-z0-9_]+)', body))
    refs = {r for r in refs if r in fields}
    no_load = sorted(r for r in refs if r not in reads)
    not_saved = sorted(r for r in refs if r not in writes)
    dead_fields |= set(no_load)
    no_write |= set(not_saved)
    if opts == 0:
        dead_pages.append(name)
    page_stats.append((opts, name, len(refs)))

print(f'页面数 = {len(bodies)}｜选项总数 = {sum(s[0] for s in page_stats)}')
print(f'① 死页（0 个选项）：{dead_pages if dead_pages else "无 ✓"}')
print(f'② 死选项（引用了"从不被读取"的字段）：{sorted(dead_fields) if dead_fields else "无 ✓"}')
print(f'③ 引用了"未写默认模板"的字段：{sorted(no_write) if no_write else "无 ✓"}')
print('\n选项最多的 8 页：')
for opts, name, refs in sorted(page_stats, reverse=True)[:8]:
    print(f'   {opts:3d} 个选项 / {refs:3d} 个字段  {name}')
print('\n选项最少的 8 页：')
for opts, name, refs in sorted(page_stats)[:8]:
    print(f'   {opts:3d} 个选项 / {refs:3d} 个字段  {name}')
sys.exit(1 if (dead_pages or dead_fields) else 0)
