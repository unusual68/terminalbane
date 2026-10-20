#!/usr/bin/env python3
"""全量界面按钮/标签审计：**哪些按钮不说人话**。

## 为什么要这个工具
K 菜单里有 40+ 个页签、几百个条目。其中一大半是 `AutoPages` **按配置字段自动生成**的：
标题取 `KeyNames.cn(键名)`，说明取 `KeyNames.desc(键名)`。而 `KeyNames` 里**没收录**的键：
  · 标题退化成"按键名逐段翻译"（例如 `attrBaselineFix` → 某种半中半英的拼接）；
  · 说明固定成「按键名逐段翻译（未收录详细说明）」——**等于没解释**。
手工写的那批（`BanePages` 等）里也混着大量**内部黑话**（修NNN / 车45XX / CSxx / 闸门 / 判据 /
口径 / 台账 / 兜底 / 收口 / 铁壁 / 哑火 / TCCL / SRG / mixin…）。

本工具做两件事（都不改代码，只出报告）：
  1. **精确统计**：所有会在界面上出现的键里，哪些**没有友好名/没有说明**；
  2. **黑话筛查**：把所有**手写标签**抓出来，按"不说人话"的规则打分并给出改写建议。

用法：
    python3 tools/ui-label-audit.py                 # 打印摘要
    python3 tools/ui-label-audit.py --write         # 另写 交接材料/界面按钮审计.md
"""
import io
import os
import re
import sys
import collections

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MOD = os.path.join(ROOT, '源码/mod_src/com/terminalbane')
AGENT = os.path.join(ROOT, '源码/agent')

# ── "不说人话"的黑话词表（命中即扣分；来自本项目真实用语）──
# 内部流水号/黑话（**这些是必须改的**：玩家看不懂，也没必要懂）
JARGON = [
    '修626', '车45', 'CS4', 'CS3', 'AQ.', '闸门', '判据', '口径', '台账', '兜底', '收口',
    '铁壁', '哑火', '放行', '拦下', '取长补短', '接手轮', '自证', '对账', '反侦察', '阶剃',
    'TCCL', 'SRG', 'mixin', 'Mixin', 'ASM', 'indy', 'JVM', 'NBT', 'UUID', 'Sponge', 'Forge',
    '字节码', '反射', '惰性', 'CAS', 'handler', '类加载器', '属性槽', '单例', '阶梯', '风控',
]
# 本模组的"题材词汇"（不算黑话，只是自成一派；单独统计，供你决定要不要统一换词）
THEME_WORDS = ['神躯', '金身', '傀儡', '哨兵', '封印', '点名', '压制', '语义', '档案', '档']
# 明显是"内部编号/流水号"的
ROUND_ID = re.compile(r'(修\d{2,}|车[0-9A-Z]{3,}|第\d+轮|CS\d{2}|W\d{1,2}\b)')


def src(path):
    return io.open(path, encoding='utf-8').read()


def keys_of(java_path, public_only=True, allow_instance=False):
    """抽界面上会被列为"键"的字段。

    两种风格：
      · mod 侧 `BaneConfig`：`public static boolean x = …`；
      · agent 侧 `AgentConfig`：**实例字段** `public boolean x = …`（配置对象自身的字段）。
    """
    t = src(java_path)
    prefix = r'public\s+(?:static\s+)?' if allow_instance else r'public\s+static\s+'
    pat = re.compile(prefix + r'(?:final\s+)?[A-Za-z0-9_$.<>\[\]]+\s+([A-Za-z0-9_]+)\s*(?:=|;)')
    out = []
    for m in pat.finditer(t):
        n = m.group(1)
        if n.isupper() and len(n) > 3:      # 常量（MAX_BYTES 之类）不是配置键
            continue
        if n in ('MODID', 'LOGGER'):
            continue
        out.append(n)
    return out


def keynames_maps():
    t = src(os.path.join(MOD, 'client/KeyNames.java'))
    exact = dict(re.findall(r'EXACT\.put\("([^"]+)",\s*"([^"]*)"\)', t))
    words = dict(re.findall(r'WORD\.put\("([^"]+)",\s*"([^"]*)"\)', t))
    return exact, words


def translate_words(key, words):
    """复刻 KeyNames.translate 的精神：按 camelCase 拆词、尽量翻译（这里只做近似，用于展示）。"""
    parts = re.findall(r'[A-Z]?[a-z0-9]+|[A-Z]+(?![a-z])', key)
    out = []
    for p in parts:
        w = words.get(p.lower()) or words.get(p)
        out.append(w if w else p)
    return ''.join(out)


def hand_written_labels():
    """抓所有手写标签：new XxxOption("...") / new XxxOption(\"名\", \"说明\"…)。"""
    out = []
    for dirpath, _d, files in os.walk(MOD):
        for f in files:
            if not f.endswith('.java'):
                continue
            p = os.path.join(dirpath, f)
            rel = os.path.relpath(p, MOD)
            if not (rel.startswith('client')):
                continue
            lines = src(p).splitlines()
            for i, ln in enumerate(lines, 1):
                for m in re.finditer(r'new\s+([A-Za-z0-9_]*(?:Option|Tab))\s*\(\s*"([^"]{1,120})"', ln):
                    out.append((rel, i, m.group(1), m.group(2)))
    return out


def score_label(label):
    """返回 (问题列表)。空 = 说人话。"""
    bad = []
    if ROUND_ID.search(label):
        bad.append('含内部编号（修NNN/车XX/第N轮）')
    hit = [j for j in JARGON if j in label]
    # "面/档/险"这类单字黑话只在短标签里算问题，避免误伤
    hit = [h for h in hit if len(h) > 1 or len(label) <= 12]
    if hit:
        bad.append('黑话：' + '/'.join(sorted(set(hit))[:4]))
    if re.match(r'^[A-Za-z][A-Za-z0-9_]*$', label) and ('_' in label or re.search(r'[a-z][A-Z]', label)):
        bad.append('看起来是原始键名（camelCase/snake_case）')
    if label.isascii() and re.search(r'[A-Za-z]{4,}', label) and not re.search(r'[\u4e00-\u9fff]', label):
        bad.append('纯英文、无中文')
    if len(label) > 26:
        bad.append('标题过长（%d 字）' % len(label))
    return bad


def main():
    exact, words = keynames_maps()
    mod_keys = keys_of(os.path.join(MOD, 'core/BaneConfig.java'))
    agent_keys = keys_of(os.path.join(AGENT, 'AgentConfig.java'), allow_instance=True)
    all_keys = [('mod', k) for k in mod_keys] + [('agent', k) for k in agent_keys]
    unmapped = [(side, k) for side, k in all_keys if k not in exact]

    labels = hand_written_labels()
    flagged = []
    for rel, line, kind, label in labels:
        if kind == 'LabelOption':       # 整句说明，不是按钮标题 ⇒ 不按标题审
            continue
        bad = score_label(label)
        if bad:
            flagged.append((rel, line, kind, label, bad))

    # 输出
    print('== 界面标签审计（全量） ==')
    print('配置键：mod %d + agent %d = %d 个（其中 %d 个**无友好名/无说明**）'
          % (len(mod_keys), len(agent_keys), len(all_keys), len(unmapped)))
    print('手写标签：%d 条（其中 %d 条命中"不说人话"规则）' % (len(labels), len(flagged)))
    print()
    print('— 无友好名/无说明的键（界面上会显示成"逐段翻译"、说明写"未收录详细说明"）—')
    for side, k in unmapped[:40]:
        print('   [%s] %-30s 自动翻译≈%s' % (side, k, translate_words(k, words) or k))
    if len(unmapped) > 40:
        print('   …另有 %d 个' % (len(unmapped) - 40))
    print()
    theme = [(rel, line, label) for rel, line, kind, label in labels
             if kind != 'LabelOption' and any(w in label for w in THEME_WORDS)]
    print('— 手写标签里的"题材词汇"（不算错，只是自成一派）：%d 条 —' % len(theme))
    print()
    print('— 手写标签里最该改的 25 条 —')
    for rel, line, kind, label, bad in flagged[:25]:
        print('   %s:%d  「%s」  ⇒ %s' % (rel, line, label[:38], '；'.join(bad)))

    if '--write' in sys.argv:
        out = os.path.join(ROOT, '交接材料/界面按钮审计.md')
        with io.open(out, 'w', encoding='utf-8') as w:
            w.write('# 界面按钮审计（全量）：哪些按钮不说人话\n\n')
            w.write('> 由 `tools/ui-label-audit.py --write` 生成。口径：① 配置键取 `public static` 字段（= 界面会列出）；'
                    '② "有友好名"= `KeyNames.EXACT` 收录；③ 手写标签取 `client/**` 里 `new *Option("…")` 的第一个字符串。\n\n')
            w.write('## 一、总账\n\n')
            w.write('| 项 | 数量 |\n|---|---|\n')
            w.write('| 配置键（mod side） | %d |\n' % len(mod_keys))
            w.write('| 配置键（agent side） | %d |\n' % len(agent_keys))
            w.write('| **无友好名/无说明** | **%d** |\n' % len(unmapped))
            w.write('| 手写标签 | %d |\n' % len(labels))
            w.write('| **命中"不说人话"** | **%d** |\n\n' % len(flagged))
            w.write('## 二、无友好名的键（界面上标题=逐段翻译、说明=「未收录详细说明」）\n\n')
            w.write('| 侧 | 键 | 界面近似标题 |\n|---|---|---|\n')
            for side, k in unmapped:
                w.write('| %s | `%s` | %s |\n' % (side, k, translate_words(k, words) or k))
            w.write('\n## 三、手写标签命中清单（按文件）\n\n')
            w.write('| 位置 | 类型 | 标签 | 问题 |\n|---|---|---|---|\n')
            for rel, line, kind, label, bad in flagged:
                w.write('| `%s:%d` | %s | %s | %s |\n' % (rel, line, kind, label.replace('|', '/'), '；'.join(bad)))
        print('\n已写出：%s' % os.path.relpath(out, ROOT))
    return 0


if __name__ == '__main__':
    sys.exit(main())
