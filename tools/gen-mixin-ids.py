
#!/usr/bin/env python3
"""生成 `源码/mod_src/com/terminalbane/core/MixinIds.java`：**所有可单项关闭的注入点 id**。

## 为什么要生成而不是手写
界面「单项关闭」页要列出**全部**可关项（= 每一处 `MixinGate.allow("…")` 的传参）。
手写这张清单迟早漏（本项目已经吃过"名单缺一项 ⇒ 那一项永远关不掉"的亏）。
从源码抽 ⇒ **谁新加一条 allow(...)，谁就自动出现在界面清单里**。

用法：
    python3 tools/gen-mixin-ids.py            # 写文件
    python3 tools/gen-mixin-ids.py --check    # 只校验是否漂移（自检用）
"""
import io
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, '源码/mod_src/com/terminalbane')
OUT = os.path.join(SRC, 'core/MixinIds.java')
# 【审查 P1-5】容空白/换行：`MixinGate.allow( "x" )` 也要抓到（旧正则只认紧贴写法 ⇒ UI 少一项且 --check 恒绿）
PAT = re.compile(r'MixinGate\s*\.\s*allow\s*\(\s*"([^"]+)"\s*\)')

HEADER = '''package com.terminalbane.core;

/**
 * 【生成物 · 勿手改】所有可"单项关闭"的注入点 id（= 每一处 {@code MixinGate.allow("…")} 的传参）。
 *
 * <p>由 {@code tools/gen-mixin-ids.py} 生成；漂移检查：{@code python3 tools/gen-mixin-ids.py --check}
 * （已接进自检；改了 mixin 却忘了重生成 ⇒ 自检红）。
 *
 * <p>为什么要有这个文件：界面「单项关闭」页必须列出**全部**可关项，手写清单迟早漏——
 * 本项目吃过"名单缺一项 ⇒ 那一项永远关不掉"的亏。从源码抽 ⇒ 谁新加一条 allow(...) 谁就自动进清单。
 */
public final class MixinIds {

    private MixinIds() {
    }

    /** 全部可单项关闭的注入点 id（%d 个）。 */
    public static final String[] IDS = {
%s    };
}
'''


ASSERT_MIN_IDS = 30   # 【审查 P1-5】低于此数视为"源码目录丢了"，拒绝写空清单


def collect():
    if not os.path.isdir(SRC):
        raise SystemExit('❌ 源码目录不存在: %s（拒绝生成空 MixinIds）' % SRC)
    ids = set()
    for dirpath, _d, files in os.walk(SRC):
        for f in files:
            if not f.endswith('.java'):
                continue
            path = os.path.join(dirpath, f)
            if os.path.abspath(path) == os.path.abspath(OUT):
                continue   # ★排除生成物自身★：它文档里的示例 allow("…") 会被误当成一个 id
                        #（实测：不排除 ⇒ 检查报 34 个、写出 33 个，自己跟自己漂移）
            t = io.open(path, encoding='utf-8').read()
            ids.update(PAT.findall(t))
    return sorted(ids)


def render(ids):
    body = ''.join('            "%s",\n' % i for i in ids)
    return HEADER % (len(ids), body)


def main():
    ids = collect()
    if len(ids) < ASSERT_MIN_IDS:
        print("❌ 只找到 %d 个 id（< %d）⇒ 源码被改动/目录不对，拒绝写清单" % (len(ids), ASSERT_MIN_IDS))
        return 1
    want = render(ids)
    if '--check' in sys.argv:
        if not os.path.isfile(OUT):
            print('❌ MixinIds.java 不存在 ⇒ 跑 python3 tools/gen-mixin-ids.py')
            return 1
        cur = io.open(OUT, encoding='utf-8').read()
        if cur != want:
            print('❌ MixinIds.java 与源码不一致（%d 个 id）⇒ 跑 python3 tools/gen-mixin-ids.py 重新生成（别手改）' % len(ids))
            return 1
        print('OK：MixinIds 与源码一致（%d 个可单项关闭的注入点）' % len(ids))
        return 0
    io.open(OUT, 'w', encoding='utf-8').write(want)
    print('已写出 %s（%d 个 id）' % (os.path.relpath(OUT, ROOT), len(ids)))
    return 0


if __name__ == '__main__':
    sys.exit(main())
