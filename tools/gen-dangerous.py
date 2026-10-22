#!/usr/bin/env python3
"""生成《危险开关清单》—— 手写血泪表**原样保留** + 两张自动漂移表。

用法：
    python3 tools/gen-dangerous.py            # 重新生成 docs/20-危险开关清单.md
    python3 tools/gen-dangerous.py --check    # 只比对（供 tools/selfcheck.sh ①e 用）

本文件由两部分拼成（机制写在生成文档里，读者不会以为是手抄的）：

  ① **手写正文**（`## 附` 之前那张"每个开关对应一次真实事故"的表格）：
     每次生成时**从现有 docs/20-危险开关清单.md 就地读取**，整段原样搬到输出里。
     这样手写内容始终只有一份（在文档里），人改文档 → 下次生成照样保留，不会丢。
  ② **生成部分**（`## 附：自动审计（生成）` 及之后）：
     用 `tools/switch_audit_lib.py`（与 `tools/audit-switches.py` **共用同一份解析逻辑**）
     对照实机配置 vs 代码默认，算两张表：「代码默认开但被关掉」「代码默认关但被打开」。
"""
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from gen_common import emit, is_check  # noqa: E402
from switch_audit_lib import parse_bool_defaults, parse_live, protection_keys, src_path  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, 'docs/20-危险开关清单.md')

SIDES = [
    ('agent', '运行取证/cfg-live.properties'),
    ('mod', '运行取证/modcfg-live.properties'),
]

# 【2026-10-21 · 评审 P1-2】设备可读时**优先读实机配置**：
#   仓库快照是 10-12 的，设备早已是 10-20；只读快照会让“保护键被关”报告过期。
#   设备不可读（CI/别的机器）才回退到快照 —— 回退时标题会写明来源。
LIVE_DEVICE = {
    'agent': '/storage/emulated/0/FCL/terminalbane-agent.properties',
    'mod': '/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties',
}

# 生成部分的起始哨兵：既给读者看，也是"手写正文到哪为止"的分界（重新生成时按它截断）。
SENTINEL = '<!-- ▼ 以下由 tools/gen-dangerous.py 生成（勿手改）▼ -->'

# 手写正文的**完整性闸门**：缺了这些锚点说明血泪表已经丢了 ⇒ 宁可拒绝生成，也不写出一份"看起来正常"的文档。
HEAD_ANCHORS = ['| 开关 | 安全值 |', '每一项都对应一次**真实事故**']

# 人工判断，没法自动推导 —— 从旧文档的「附」里原样搬到脚本常量，避免丢失。
HISTORICAL_NOTE = [
    '### 历史处置建议（2026-10-12 人工记录，脚本内常量保真）',
    '',
    '> 这条是**人工判断**，推不出来，所以原样搬进脚本常量（每次生成都写出，不会丢）。',
    '',
    '- agent 侧那 12 个保护键（默认开、实际被关）是**早期某轮为止损关掉的，原因没有记录** ✗。',
    '  **一次只开一个、开完进一次游戏**；优先顺序建议：',
    '  `defineGuard` → `reflectGuard` → `guardMixin` → `guardModLauncher` → `guardUnsafe` → 其余。',
    '- mod 侧 `voidRescue`（虚空救援）与 `swordDropGuard`（剑掉落保护）是**纯防御**，**已于 2026-10-12 打开**；',
    '  `lifesteal`（吸血）属调优，保持关闭。',
    '',
]


def handwritten_head(text):
    """截出「## 附」之前的手写正文（含文件标题），尽量原样返回。

    分界：第一行 `## 附…` 或含生成哨兵的那一行。
    末尾的空白行/`---` 分隔线会被剥掉（它们是生成部分的分隔符，不属于手写正文）。
    """
    lines = text.splitlines()
    cut = len(lines)
    for i, ln in enumerate(lines):
        if SENTINEL in ln or re.match(r'^##\s*附', ln.strip()):
            cut = i
            break
    head = lines[:cut]
    while head and head[-1].strip() in ('', '---'):
        head.pop()
    return '\n'.join(head) + '\n'


def side_tables(side, rel_live):
    """该侧的两张表（markdown 行）。返回 (标题行列表, 是否检测到配置文件)。"""
    live_path = LIVE_DEVICE.get(side)
    live = parse_live(live_path) if live_path and os.path.isfile(live_path) else None
    source = live_path if live is not None else rel_live
    if live is None:
        live = parse_live(os.path.join(ROOT, rel_live))
    defs, where = parse_bool_defaults(side)
    title = f'### {side} 侧（`{source}`）'
    if live is None:
        return [title, '',
                f'> ⚠️ **未检测到 `{rel_live}`** —— 跳过该侧。先拉一份实机配置：',
                f'> `python3 tools/pull_device_text.py <设备上的 properties> {rel_live}`', ''], False

    prot = set(protection_keys(side))
    written = {k: v for k, v in live.items() if k in defs and v in ('true', 'false')}
    off = sorted(k for k, v in written.items() if v == 'false' and defs[k] == 'true')
    on = sorted(k for k, v in written.items() if v == 'true' and defs[k] == 'false')
    srcfile = os.path.basename(src_path(side))

    out = [title, '',
           f'实测：配置文件 {len(live)} 个键，其中 **{len(written)}** 个对得上代码里的 boolean 默认值'
           f'（代码共 {len(defs)} 个 boolean 字段）。', '',
           f'#### （1）代码默认**开** → 实机被关掉（{len(off)} 个）', '']
    if off:
        out += ['| 键 | 代码默认 | 实机值 | 保护键 | 默认出处 |', '|---|---|---|---|---|']
        for k in off:
            out.append(f'| `{k}` | {defs[k]} | false | {"★" if k in prot else ""} | {srcfile}:{where.get(k, "?")} |')
    else:
        out.append('（无 ✓）')
    out += ['', f'#### （2）代码默认**关** → 实机被打开（{len(on)} 个）', '']
    if on:
        out += ['| 键 | 代码默认 | 实机值 | 保护键 | 默认出处 |', '|---|---|---|---|---|']
        for k in on:
            out.append(f'| `{k}` | {defs[k]} | true | {"★" if k in prot else ""} | {srcfile}:{where.get(k, "?")} |')
    else:
        out.append('（无 ✓）')
    out += ['', f'> 其中**保护键**（★）：被关掉 {sum(1 for k in off if k in prot)} 个 / 被打开 '
            f'{sum(1 for k in on if k in prot)} 个。', '']
    return out, True


def build():
    with open(OUT, encoding='utf-8') as fh:
        current = fh.read()
    head = handwritten_head(current)

    out = [head, SENTINEL, '## 附：自动审计（生成）', '',
           '> ⚙️ **本文件的这一节（`## 附` 及之后）由 `tools/gen-dangerous.py` 生成，请勿手改。**',
           '> 上面「`## 附` 之前」的正文（含那张"每个开关对应一次真实事故"的表）是**原样搬运的手写内容**：',
           '> 每次生成时就地读取本文件、整段保留，不重写也不覆盖。',
           '>',
           '> 重新生成：`python3 tools/gen-dangerous.py` ｜ 自检：`python3 tools/gen-dangerous.py --check`',
           '',
           '### 数据来源与口径',
           '',
           '| 角色 | 文件 |',
           '|---|---|',
           '| agent 实机值 | `运行取证/cfg-live.properties` |',
           '| mod 实机值 | `运行取证/modcfg-live.properties` |',
           '| agent 代码默认 | `源码/agent/AgentConfig.java` |',
           '| mod 代码默认 | `源码/mod_src/com/terminalbane/core/BaneConfig.java` |',
           '',
           '- 解析逻辑与 `tools/audit-switches.py` **共用同一份**（`tools/switch_audit_lib.py`）：',
           '  抓 `public [static] boolean X = true|false;` 当代码默认值。本文件是它的**全量版**，',
           '  `audit-switches.py` 只看保护键、这里是所有 boolean 键。',
           '- 只比较在实机 properties 里**显式写出**的键；**没写 = 走代码默认**，不算漂移',
           '  ⇒ 这两张表只会少报，不会多报。',
           '- **★ = 保护键**（清单在 `switch_audit_lib.py` 的 `PROT_AGENT` / `PROT_MOD`，是人工维护的那一份）。',
           '- 两张表里的"外观/调优"类键（特效、界面、轨迹）与"保护"类键混在一起 —— 看 ★ 与手写表区分。',
           '- ⚠️ 本节的数字是**某次配置快照**的结果：重跑 `pull_device_text.py` 拉了新配置后，',
           '  要重跑本脚本；否则 `--check`（selfcheck ①e）会失败 —— 那是**该失败**。',
           '']

    found = []
    for side, rel_live in SIDES:
        rows, ok = side_tables(side, rel_live)
        out += rows
        if ok:
            found.append(side)
    if len(found) < len(SIDES):
        out += ['> ⚠️ 有侧没检测到配置文件 ⇒ 本节不完整（见上面各侧提示）。', '']
    out += HISTORICAL_NOTE
    out += ['---', '',
            '> 本文件由 `tools/gen-dangerous.py` 生成（手写正文原样保留）；'
            '`## 附` 之前的内容请直接手改，改完不用做别的 —— 下次生成会自动带上。', '']
    return '\n'.join(out)


def main():
    if not os.path.isfile(OUT):
        print(f'FAIL: 手写正文的载体 {os.path.relpath(OUT, os.getcwd())} 不存在，拒绝生成'
              f'（它保存着"绝不能丢"的手写记录；请先从备份恢复该文件）')
        sys.exit(2)
    missing = [a for a in HEAD_ANCHORS if a not in handwritten_head(open(OUT, encoding='utf-8').read())]
    if missing:
        print(f'FAIL: {os.path.relpath(OUT, os.getcwd())} 的「## 附」之前缺少血泪表锚点 {missing} ⇒ 拒绝生成')
        print('      手写正文可能已被覆盖/清空。先从备份恢复该文件，再重跑；不要用生成结果去"填"它。')
        sys.exit(2)
    sys.exit(emit(OUT, build(), 'gen-dangerous.py', check=is_check()))


if __name__ == '__main__':
    main()
