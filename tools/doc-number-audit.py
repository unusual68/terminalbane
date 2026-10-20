#!/usr/bin/env python3
"""文档数字漂移审计：**"当前有效"文档里的关键数字，必须与代码一致**。

为什么需要它（P1-3，2026-10-15 接手轮审查结论）：
  本工程的文档体系很厚，但**数字是手写的**：`docs/00` 写"55 个 mixin / 108 个注入点"（实际 56 个类），
  `源码/README_mod.md` 写 `defaultRequire=0`（实际 `injectors.defaultRequire=1`），
  零散字段数也在漂。规则类文档一旦数字错，读它的人会**照着错的去推理** —— 和代码 bug 等价。

判据（只查"当前有效"文档，**不查历史记录**）：
  R1 `N 个 mixin`        ⇒ 必须等于 mixins.json 里 mixins+client 的条数
  R2 `N 个注入点`        ⇒ 必须落在**两个已声明口径**之一：
                            · 108 = `@Inject` 注解数（源码口径）
                            · 109 = `tools/mixin-audit.sh` 的"可审计目标的 method= 注解数"（审计口径）
                          （两个口径都被工程里不同文档用过，硬性统一反而会制造假红；这里只挡"两种都不是"）
  R3 `defaultRequire=N`  ⇒ 必须等于 mixins.json 的 `injectors.defaultRequire`

例外（**历史叙述合法**）：数字前面 8 个字符内出现 当时 / 曾 / 历史 / 那局 / 旧 / 原 时跳过 ——
  文档里记录"当时是多少"是对的，不该被当成漂移（例如 docs/10 的"当时 96 个注入点…已改 get 快路径"）。

不查的范围（**故意**）：`交接材料/**`（逐轮事故与快照，天然是历史）、
  `terminalbane_交接卡.md`（1.9MB 历史日志）、`docs/20|30|40`（由 gen-*.py 生成，有各自的 --check）。

用法：`python3 tools/doc-number-audit.py`（退出码 1 = 有漂移）。
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# 当前有效文档（手写、会被当"现状"读的那些）
TARGETS = [
    'docs/00-交接总览.md',
    'docs/10-运维手册.md',
    'docs/50-Mixin 分类清单.md',
    'docs/60-Mixin 目标与配对表.md',
    'docs/70-键的合并与隐藏清单.md',
    '源码/README.md',
    '源码/README_agent.md',
    '源码/README_mod.md',
]
HIST = ('当时', '曾', '历史', '那局', '旧', '原')


def facts():
    d = json.loads(re.sub(r'//.*', '', open(os.path.join(ROOT, '源码/mod_res/terminalbane.mixins.json'),
                                           encoding='utf-8').read()))
    mixin_classes = len(d.get('mixins', [])) + len(d.get('client', []))
    default_require = d.get('injectors', {}).get('defaultRequire')
    inject_src = 0
    for f in os.listdir(os.path.join(ROOT, '源码/mod_src/com/terminalbane/mixin')):
        if f.endswith('.java'):
            t = open(os.path.join(ROOT, '源码/mod_src/com/terminalbane/mixin', f), encoding='utf-8',
                     errors='replace').read()
            inject_src += len(re.findall(r'@Inject\b', t))
    return {'mixin': mixin_classes, 'inject': (inject_src,), 'defaultRequire': default_require,
            'inject_src_only': inject_src}


RULES = [
    ('R1', re.compile(r'(\d+)\s*个\s*mixin'), 'mixin'),
    ('R2', re.compile(r'(\d+)\s*(?:个)?\s*注入点'), 'inject'),
    ('R3', re.compile(r'defaultRequire\s*[=:]\s*(\d+)'), 'defaultRequire'),
]


def main():
    F = facts()
    expected = {
        'mixin': (F['mixin'],),
        'inject': (F['inject_src_only'], F['inject_src_only'] + 1),   # 源码口径 / 审计口径（+1）
        'defaultRequire': (F['defaultRequire'],),
    }
    print('事实值：mixin 类 %d ｜ @Inject %d（审计口径 %d）｜ injectors.defaultRequire=%s'
          % (F['mixin'], F['inject_src_only'], F['inject_src_only'] + 1, F['defaultRequire']))
    bad = 0
    checked = 0
    for rel in TARGETS:
        p = os.path.join(ROOT, rel)
        if not os.path.isfile(p):
            print('   - SKIP（不存在）：%s' % rel)
            continue
        text = open(p, encoding='utf-8', errors='replace').read()
        for tag, rx, key in RULES:
            for m in rx.finditer(text):
                line_no = text[:m.start()].count('\n') + 1
                ctx = text[max(0, m.start() - 8):m.start()]
                if any(h in ctx for h in HIST):
                    continue                      # 历史叙述，合法
                checked += 1
                val = int(m.group(1))
                if val in expected[key]:
                    continue
                bad += 1
                print('   ✗ %s:%d  %s：文档写 %d，实际应为 %s'
                      % (rel, line_no, tag, val,
                         expected[key][0] if len(expected[key]) == 1 else '%s 或 %s' % expected[key]))
    print()
    if bad:
        print('== 文档数字审计：失败（%d 处漂移 / 共查 %d 处）==' % (bad, checked))
        print('   修法：把文档里的数字改成实际值；若那句是在讲"当时"，请加上「当时/曾」等字样（历史叙述免检）。')
        return 1
    print('== 文档数字审计：通过（%d 处数字与代码一致）==' % checked)
    return 0


if __name__ == '__main__':
    sys.exit(main())
