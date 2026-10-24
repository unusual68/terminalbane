#!/usr/bin/env python3
"""生成《Mixin 目标与配对表》：按"目标原版类"聚合，显示同一目标上有哪些攻/防/观测 mixin
   —— 这是**从源码推导**的（不手写），用来发现"我们的攻击和我们的护栏打在同一个类上"这种自交互。"""
import json, re, os, sys

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
mj = json.loads(re.sub(r'//.*', '', open(os.path.join(root, '源码/mod_res/terminalbane.mixins.json'), encoding='utf-8').read()))
mixins = list(mj.get('mixins', [])) + list(mj.get('client', []))
src = open(os.path.join(root, '源码/mod_src/com/terminalbane/core/MixinPolicy.java'), encoding='utf-8').read()

cat = {}
for seg in re.split(r'// ── ', src):
    key = None
    if seg.startswith('攻'): key = 'attack'
    elif seg.startswith('防'): key = 'defense'
    elif seg.startswith('观测'): key = 'observe'
    elif seg.startswith('核心'): key = 'core'
    if key:
        for n in re.findall(r'"([A-Za-z0-9_]+)"', seg):
            cat.setdefault(n, key)

rows = {}
for m in mixins:
    f = None
    for d in ('源码/mod_src/com/terminalbane/mixin', '源码/mod_src/com/terminalbane/client'):
        cand = os.path.join(root, d, m + '.java')
        if os.path.isfile(cand):
            f = cand
            break
    if not f:
        continue
    s = open(f, encoding='utf-8').read()
    t = re.search(r'@Mixin\((.*?)\)', s, re.S)
    tgt = '?'
    if t:
        tm = re.search(r'(?:value\s*=\s*|targets\s*=\s*)"?([A-Za-z0-9_.$]+)', t.group(1))
        if tm:
            tgt = tm.group(1).replace('.class', '').split('.')[-1]
    inj = len(re.findall(r'@(?:Inject|Redirect|ModifyVariable|ModifyArg|ModifyArgs|Overwrite)\(', s))
    rows.setdefault(tgt, []).append((m, cat.get(m, 'core（未分类）'), inj))

conflicts = {k: v for k, v in rows.items() if len({c for _, c, _ in v}) > 1}
out = ['# Mixin 目标与配对表（自动生成）', '',
       '> 由 `tools/gen-mixin-targets.py` **从源码推导**：按"目标原版类"聚合我方 mixin。',
       '> 用途：发现"**我们的攻击和我们的护栏打在同一个原版类上**"（表格里类别混杂的目标行）。',
       '> 注意：护栏可能在不同类上，本表只能显示**同目标共处**，不能证明"已配对"。', '',
       f'共 {len(rows)} 个目标类；其中 **{len(conflicts)} 个目标上有多类 mixin 共存**（可能自交互）。', '',
       '## 多类共存的目标（重点看这些）', '', '| 目标类 | mixin（类别 · 注入点数） |', '|---|---|']
for t, v in sorted(conflicts.items()):
    cell = '；'.join(f'`{m}`（{c}·{n}）' for m, c, n in sorted(v, key=lambda x: x[1]))
    out.append(f'| `{t}` | {cell} |')
out += ['', '## 全部目标', '', '| 目标类 | 类别 | mixin 数 | 注入点合计 |', '|---|---|---|---|']
for t, v in sorted(rows.items()):
    cats = '/'.join(sorted({c for _, c, _ in v}))
    out.append(f'| `{t}` | {cats} | {len(v)} | {sum(n for _, _, n in v)} |')
# 【2026-10-24】补 --check（同 gen-mixin-doc.py 的理由：没有门禁的生成物必然漂移）
p = os.path.join(root, 'docs/60-Mixin 目标与配对表.md')
text = '\n'.join(out) + '\n'
if '--check' in sys.argv:
    cur = open(p, encoding='utf-8').read() if os.path.exists(p) else ''
    if cur != text:
        print(f"❌ docs/60-Mixin 目标与配对表.md 与源码不一致（源码 {len(rows)} 个目标）"
              f" ⇒ 跑 python3 tools/gen-mixin-targets.py 重新生成（别手改）")
        sys.exit(1)
    print(f"OK: docs/60-Mixin 目标与配对表.md 与源码一致（目标 {len(rows)} 个，多类共存 {len(conflicts)} 个）")
    sys.exit(0)
open(p, 'w', encoding='utf-8').write(text)
print(f"已生成 {p}：目标 {len(rows)} 个，多类共存 {len(conflicts)} 个")
