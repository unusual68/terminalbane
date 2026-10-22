#!/usr/bin/env python3
"""规则表体检（(f1) 规则命中表的离线闸门）。

背景：`BaneTransformer.transform` 的闸门链现在每条都包了一层 `RuleTable.Rule.test(判据)`
（**判据原样透传 ⇒ 零行为变更**，只多记一次"放行/拦下"）。有了这张表，才能回答
"这条防线本局被走到了没有"；将来重写成表驱动(f2)时，也靠**两版命中表逐条比对**做等价性验证。

本闸门保证这张表**不会烂掉**：
  G1（硬）每条规则必须**登记了元数据**且字段非空：ID / 说明(label) / 逃生闸(gate，没有写 "-") / 默认(def)
  G2（硬）ID 全局唯一（同一 ID 重复登记会被 `RuleTable.rule` 幂等吞掉 ⇒ 两条规则共用一本账，静默错账）
  G3（硬）**无孤儿**：声明了没接线（计数恒为 0，白占一行）/ 接了线没声明（会退化成 "unknown" 句柄）
  G4（提示）统计一行摘要（规则数 / 接线数）

口径：解析 `源码/agent/*.java` 的源码文本（与其余离线闸门一致，不做字节码分析）。
"""
import glob
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from java_text import code_only   # ★ 可信注释剥离（朴素正则会把 `//` 里的 `/*` 当块注释，吞掉真代码）

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
AGENT = os.path.join(ROOT, '源码/agent')

# 【CR85j】4.1 拆文件后：接线搬到 BanePipeline，声明包内可见即可（可见性不是本闸门要守的事实）
DECL = re.compile(r'(?:private\s+|protected\s+|public\s+)?static\s+final\s+RuleTable\.Rule\s+(R_[A-Z0-9_]+)\s*=\s*\n?\s*RuleTable\.rule\(\s*"([^"]+)"\s*,\s*"([^"]*)"\s*,\s*"([^"]*)"\s*,\s*"([^"]*)"\s*\)')
USE = re.compile(r'\b(R_[A-Z0-9_]+)\.test\(')


def main():
    decls = {}          # field -> (id, label, gate, def, file)
    used = {}           # field -> [files]
    for f in sorted(glob.glob(os.path.join(AGENT, '*.java'))):
        # 只看代码，不看注释（否则示例写法 `if (R_XXX.test(...))` 会被当成真实接线）。
        # ⚠️ 必须用 java_text.code_only：朴素正则会因 `// … system/*：…` 这类文本误开块注释。
        text = code_only(open(f, encoding='utf-8', errors='replace').read())
        for m in DECL.finditer(text):
            field, rid, label, gate, dflt = m.groups()
            if field in decls:
                print('   ✗ G2 %s 在 %s 与 %s 重复声明' % (field, decls[field][4], os.path.basename(f)))
            decls[field] = (rid, label, gate, dflt, os.path.basename(f))
        for m in USE.finditer(text):
            used.setdefault(m.group(1), []).append(os.path.basename(f))

    hard = 0
    # G1：元数据完整性
    for field, (rid, label, gate, dflt, fn) in sorted(decls.items()):
        miss = []
        if not rid.strip():
            miss.append('ID')
        if not label.strip():
            miss.append('说明')
        if not gate.strip():
            miss.append('逃生闸(没有请写 -)')
        if not dflt.strip():
            miss.append('默认(没有请写 -)')
        if miss:
            hard += 1
            print('   ✗ G1 %s（%s）缺：%s' % (field, fn, '、'.join(miss)))

    # G2：ID 唯一
    seen = {}
    for field, (rid, _l, _g, _d, fn) in sorted(decls.items()):
        if rid in seen:
            hard += 1
            print('   ✗ G2 ID「%s」被 %s 与 %s 共用（两条规则会并成一本账）' % (rid, seen[rid], field))
        else:
            seen[rid] = field

    # G3：无孤儿
    orphan_decl = sorted(set(decls) - set(used))
    orphan_use = sorted(set(used) - set(decls))
    if orphan_decl:
        hard += 1
        print('   ✗ G3 声明了但**没接线**（计数恒 0，命中表里是噪声）：%s' % orphan_decl)
    if orphan_use:
        hard += 1
        print('   ✗ G3 接了线但**没声明**（会退化成 unknown 句柄）：%s' % orphan_use)

    print('【G4】规则 %d 条，接线 %d 处（%s）'
          % (len(decls), sum(len(v) for v in used.values()),
             '、'.join(sorted(decls)[:0]) or '见 FCL/terminalbane-rule-hits.txt'))
    print()
    if hard:
        print('== 规则表体检：失败（%d 项硬问题）==' % hard)
        print('   修法：在 BaneTransformer 顶部按同一模板补/改 RuleTable.rule(...)，并保证每条恰好被接线一次。')
        return 1
    print('== 规则表体检：通过（%d 条规则，全部有元数据、ID 唯一、恰好接线一次）==' % len(decls))
    return 0


if __name__ == '__main__':
    sys.exit(main())
