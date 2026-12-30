#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 / 校验 mod 侧「可单项关闭」的注入点 id 清单（MixinIds.java）。

【为什么需要】
    `MixinIds.IDS` 是界面「逐项开关」与 `/tb/gates` 的唯一数据源。手写清单迟早漏，
    所以从源码抽：谁新加一条 `MixinGate.allow("…")`，谁就自动进清单。
    另外 `FreezeDeny#<KIND>` 是**动态拼接**（`"FreezeDeny#" + kind.name()`），
    静态抽取抽不到 —— 由本脚本从 `FreezeDeny.Kind` 枚举补齐（修1102 之前缺这 14 项）。

用法：
    python3 tools/gen-mixin-ids.py            # 重新生成 core/MixinIds.java
    python3 tools/gen-mixin-ids.py --check    # 只比对（不一致 ⇒ 退出码 1，供 CI/自检）
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "mod_src", "com", "terminalbane")
OUT = os.path.join(SRC, "core", "MixinIds.java")

# 只认单参字面量调用：`allow("x")`；`allow("FreezeDeny#" + kind.name())` 是拼接，跳过。
ALLOW_RE = re.compile(r'MixinGate\s*\.\s*allow\s*\(\s*"([^"]+)"\s*\)')
# 枚举常量缩进 8 空格；构造器 `Kind(String desc, …)` 缩进 4 空格，不能当成常量。
KIND_RE = re.compile(r'^\s{8}([A-Z][A-Z0-9_]{2,})\s*\(', re.M)
# 合法 id：字母开头，只含标识符/点/井号；排除文档里的省略号 "…" 之类。
ID_OK = re.compile(r'^[A-Za-z][\w.$#-]{2,}$')


def collect():
    ids = set()
    for dirpath, _dirnames, files in os.walk(SRC):
        for fn in files:
            if not fn.endswith(".java"):
                continue
            p = os.path.join(dirpath, fn)
            try:
                s = open(p, encoding="utf-8", errors="ignore").read()
            except OSError:
                continue
            for m in ALLOW_RE.finditer(s):
                v = m.group(1).strip()
                # 只收字面量；带空格/加号的是拼接，跳过
                if v and " " not in v and "+" not in v and ID_OK.match(v):
                    ids.add(v)
    # FreezeDeny 的 14 个 Kind（动态拼接，静态抽不到）
    fd = os.path.join(SRC, "core", "FreezeDeny.java")
    if os.path.isfile(fd):
        s = open(fd, encoding="utf-8", errors="ignore").read()
        m = re.search(r'enum\s+Kind\s*\{(.*?)\n\s*\}', s, re.S)
        if m:
            body = m.group(1)
            for km in KIND_RE.finditer(body):
                ids.add("FreezeDeny#" + km.group(1))
    return sorted(ids)


def render(ids):
    lines = []
    lines.append("package com.terminalbane.core;")
    lines.append("")
    lines.append("/**")
    lines.append(' * 【生成物 · 勿手改】所有可"单项关闭"的注入点 id（= 每一处 {@code MixinGate.allow("…")} 的传参）。')
    lines.append(" *")
    lines.append(" * <p>由 {@code tools/gen-mixin-ids.py} 生成；漂移检查：{@code python3 tools/gen-mixin-ids.py --check}")
    lines.append(" * （构建前/CI 跑；运行期自检只校验 GateNames 给每条起了名，见 SelfCheck「修1102 单项关闭」）。")
    lines.append(" *")
    lines.append(" * <p>为什么要有这个文件：界面「单项关闭」页必须列出**全部**可关项，手写清单迟早漏——")
    lines.append(' * 本项目吃过"名单缺一项 ⇒ 那一项永远关不掉"的亏。从源码抽 ⇒ 谁新加一条 allow(...) 谁就自动进清单。')
    lines.append(" *")
    lines.append(" * <p>【修1102】{@code FreezeDeny#*} 共 14 项是动态拼接（{@code \"FreezeDeny#\" + kind.name()}），")
    lines.append(" * 静态抽取看不到；由本脚本从 {@code FreezeDeny.Kind} 枚举补齐。")
    lines.append(" */")
    lines.append("public final class MixinIds {")
    lines.append("")
    lines.append("    private MixinIds() {")
    lines.append("    }")
    lines.append("")
    lines.append("    /** 全部可单项关闭的注入点 id（%d 个）。 */" % len(ids))
    lines.append("    public static final String[] IDS = {")
    for v in ids:
        lines.append('            "%s",' % v)
    lines.append("    };")
    lines.append("}")
    lines.append("")
    return "\n".join(lines)


def main():
    ids = collect()
    text = render(ids)
    check = "--check" in sys.argv
    if check:
        if not os.path.isfile(OUT):
            print("MixinIds.java 不存在")
            return 1
        cur = open(OUT, encoding="utf-8").read()
        cur_ids = sorted(re.findall(r'^\s*"([^"]+)",\s*$', cur, re.M))
        if cur_ids != ids:
            miss = [x for x in ids if x not in cur_ids]
            extra = [x for x in cur_ids if x not in ids]
            print("MixinIds 与源码漂移：缺 %d、多 %d" % (len(miss), len(extra)))
            for x in miss[:20]:
                print("  缺 " + x)
            for x in extra[:20]:
                print("  多 " + x)
            return 1
        print("MixinIds 一致（%d 项）" % len(ids))
        return 0
    open(OUT, "w", encoding="utf-8").write(text)
    print("已生成 %s（%d 项）" % (OUT, len(ids)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
