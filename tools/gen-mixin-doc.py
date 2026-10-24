#!/usr/bin/env python3
"""生成《Mixin 分类清单》并检查分类覆盖率（未分类=core=一律保留）。"""
import json, re, os, sys

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
mj = json.loads(re.sub(r'//.*', '', open(os.path.join(root, '源码/mod_res/terminalbane.mixins.json'), encoding='utf-8').read()))
mixins = list(mj.get('mixins', [])) + list(mj.get('client', []))
src = open(os.path.join(root, '源码/mod_src/com/terminalbane/core/MixinPolicy.java'), encoding='utf-8').read()

def grab(marker):
    i = src.find(marker)
    if i < 0:
        return []
    seg = src[i:i + 4000]
    return re.findall(r'"([A-Za-z0-9_]+)"', seg.split('}')[0] if '}' in seg else seg)

cats = {'attack': grab('CATEGORY.put(s, ATTACK)') or grab('for (String s : new String[]{\n                "EntityAddGuardMixin"'),
        'defense': grab('CATEGORY.put(s, DEFENSE)') or [],
        'observe': grab('CATEGORY.put(s, OBSERVE)') or []}
# 更稳的抓法：按三个 for 段落
segs = re.split(r'// ── ', src)
def names(seg):
    return re.findall(r'"([A-Za-z0-9_]+Mixin[A-Za-z0-9_]*)"', seg)
cat_map = {}
for seg in segs:
    if seg.startswith('攻'):
        for n in names(seg): cat_map[n] = 'attack'
    elif seg.startswith('防'):
        for n in names(seg): cat_map[n] = 'defense'
    elif seg.startswith('观测'):
        for n in names(seg): cat_map[n] = 'observe'
    elif seg.startswith('核心'):
        for n in names(seg): cat_map[n] = 'core（自身机制/护栏）'

rows, unclassified = [], []
for m in mixins:
    c = cat_map.get(m, 'core（未分类）')
    rows.append((m, c))
    if c == 'core（未分类）':
        unclassified.append(m)

out = ['# Mixin 分类清单（自动生成）', '',
       f'> 共 **{len(mixins)}** 个 mixin：已分类 **{len(mixins)-len(unclassified)}**，未分类（视为 core，' +
       '一律保留）**' + str(len(unclassified)) + '**。生成器 `tools/gen-mixin-doc.py`。', '',
       '## 类别含义与开关（**重启生效**）', '',
       '| 类别 | 开关 | 关掉会怎样 |', '|---|---|---|',
       '| attack（攻） | `mixinAttack` | 打不动对手：守卫/夺血/类型封禁/包闸/移除闸不再注入 |',
       '| defense（防） | `mixinDefense` | 你更容易被打死：金身/写血守卫/背包/命令/位置/防踢不再注入 |',
       '| observe（观测） | `mixinObserve` | 台账变少；行为不变 |',
       '| core（未分类） | 无（只有 `safeMode` 能整体跳过） | —— |', '',
       '## 清单', '', '| mixin | 类别 |', '|---|---|']
for m, c in sorted(rows, key=lambda x: (x[1], x[0])):
    out.append(f'| `{m}` | {c} |')
out += ['', '## 未分类的（建议逐步归类）', '']
for m in unclassified:
    out.append(f'- `{m}`')
# 【2026-10-24】补 --check：生成物与源码不一致 ⇒ 红。
#   教训：CR85q..CR85x3 之间新加了 4 个 mixin（ChunkLoadFreeze / LivingEntityHealthPin /
#   LivingEntityHealthTakeover / ItemInHandProbe），本脚本没人跑、也没有门禁 ⇒ docs/50 一直写着 56。
p = os.path.join(root, 'docs/50-Mixin 分类清单.md')
text = '\n'.join(out) + '\n'
if '--check' in sys.argv:
    cur = open(p, encoding='utf-8').read() if os.path.exists(p) else ''
    if cur != text:
        print(f"❌ docs/50-Mixin 分类清单.md 与源码不一致（源码 {len(mixins)} 个 mixin）"
              f" ⇒ 跑 python3 tools/gen-mixin-doc.py 重新生成（别手改）")
        sys.exit(1)
    print(f"OK: docs/50-Mixin 分类清单.md 与源码一致（{len(mixins)} 个 mixin）")
    sys.exit(0)
os.makedirs(os.path.dirname(p), exist_ok=True)
open(p, 'w', encoding='utf-8').write(text)
print(f"已生成 {p}：共 {len(mixins)} 个，已分类 {len(mixins)-len(unclassified)}，未分类 {len(unclassified)}")
