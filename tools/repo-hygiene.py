#!/usr/bin/env python3
"""仓库卫生体检（CR85z）：跟踪的大文件/二进制是否该走 LFS 或移出。

为什么需要它：
  只读评审时发现 tracked 内容 22.2MB，其中 7 个 jar（逆向/hmb/hmb-1.0.0.jar 8.5MB、cfr.jar 2.2MB、
  测试资产/*.jar）与 1.9MB 的 terminalbane_交接卡.md（15165 行历史日志）都在版本库里，pack 已 20.9MB。
  二进制入库的代价不是"仓库大一点"，而是：①每次 clone 都要付；②diff 看不见（评审时无法审）；
  ③一旦误提交就无法靠 revert 消掉。

判据（只报告 + 一个阈值，不自动改）：
  · 单个 tracked 文件 > 1MB ⇒ 报告；> 5MB ⇒ 判红（应当 LFS/移出）；
  · .jar/.zip/.png/.obj 这类二进制 ⇒ 报告（给出体积），不判红（贴图/模型是源码的一部分）。

用法：python3 tools/repo-hygiene.py [--strict]
"""
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WARN_BYTES = 1 << 20
RED_BYTES = 5 << 20
BIN_EXT = (".jar", ".zip", ".class", ".png", ".obj", ".dat")


def tracked():
    out = subprocess.run(['git', 'ls-files', '-z'], cwd=ROOT, capture_output=True)
    names = [n for n in out.stdout.decode('utf-8', 'replace').split('\0') if n]
    rows = []
    for n in names:
        p = os.path.join(ROOT, n)
        if os.path.isfile(p):
            rows.append((os.path.getsize(p), n))
    rows.sort(reverse=True)
    return rows


def main():
    rows = tracked()
    total = sum(s for s, _ in rows)
    print('tracked 文件 %d 个，合计 %.1f MB' % (len(rows), total / 1048576.0))
    big = [(s, n) for s, n in rows if s > WARN_BYTES]
    red = [(s, n) for s, n in big if s > RED_BYTES]
    bins = [(s, n) for s, n in rows if n.lower().endswith(BIN_EXT)]
    if big:
        print('· 超过 1MB 的文件 %d 个：' % len(big))
        for s, n in big[:12]:
            print('   %7.2f MB  %s' % (s / 1048576.0, n))
    if bins:
        print('· 二进制入库 %d 个，合计 %.1f MB（贴图/模型是源码的一部分，只提示）'
              % (len(bins), sum(s for s, _ in bins) / 1048576.0))
    if red:
        # 【CR85z】非 --strict 时用 ⚠️ 而不是 ❌：selfcheck 里这一步是"只提示不判红"，
        #   用红叉会让后来的人以为门禁红了（本轮已踩过一次）。
        mark = '❌' if '--strict' in sys.argv else '⚠️'
        print(mark + ' 有 %d 个文件 > 5MB 被直接入库 ⇒ 建议 git LFS 或移到已 gitignore 的目录' % len(red))
        for s, n in red:
            print('   %7.2f MB  %s' % (s / 1048576.0, n))
        if '--strict' in sys.argv:
            return 1
    print('OK: 没有超过 5MB 的入库文件' if not red else '（非 --strict：不判红）')
    return 0


if __name__ == '__main__':
    sys.exit(main())
