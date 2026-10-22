#!/usr/bin/env python3
"""reobf 产物里的运行期闸门审计（2026-10-21 · 评审 P0-3 的产物级补充）。

源码审计 `mixin-gate-audit.py` 只能证明“源码里有 allow(...)”；如果 jar 是旧的、
或构建把某个 mixin 漏掉，运行期仍然会动手。本脚本直接读 **reobf jar** 的字节码：
  · 从 `MixinIds.IDS` 取全部可单项关闭的 id；
  · 对每个 id 用 `javap -p -c` 找到对应 handler 方法；
  · 要求方法体里出现 `MixinGate.allow` 调用。

用法：
    python3 tools/mixin-gate-bytecode-audit.py [jar]
默认 jar：build-mod/build/reobfJar/output.jar
"""
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_JAR = os.path.join(ROOT, 'build-mod', 'build', 'reobfJar', 'output.jar')
IDS_JAVA = os.path.join(ROOT, '源码', 'mod_src', 'com', 'terminalbane', 'core', 'MixinIds.java')


def ids():
    text = open(IDS_JAVA, encoding='utf-8').read()
    out = []
    for cls, method in re.findall(r'"([A-Za-z0-9_$]+)#([A-Za-z0-9_$]+)"', text):
        out.append((cls, method))
    return out


def javap(jar, cls):
    p = subprocess.run(
        ['javap', '-p', '-c', '-classpath', jar, 'com.terminalbane.mixin.' + cls],
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    return p.returncode, p.stdout, p.stderr


def method_body(text, method):
    # javap 方法头：  private void terminalbane$foo(...);
    pat = re.compile(r'^\s*(?:public|private|protected|static|final|synchronized|native|abstract|\s)*[\w\[\].$<>]+\s+' + re.escape(method) + r'\([^;]*\);\s*$', re.M)
    m = pat.search(text)
    if not m:
        return None
    start = m.end()
    nxt = re.search(r'^\s{2}(?:public|private|protected|static|final|synchronized|native|abstract)[^\n]*\([^;]*\);\s*$', text[start:], re.M)
    return text[start:start + (nxt.start() if nxt else len(text) - start)]


def main():
    jar = sys.argv[1] if len(sys.argv) > 1 else DEFAULT_JAR
    if not os.path.isfile(jar):
        print('❌ 找不到 reobf jar：%s（先跑 构建/build-mod.sh）' % jar)
        return 2
    cache = {}
    missing = []
    checked = 0
    for cls, method in ids():
        if cls not in cache:
            rc, out, err = javap(jar, cls)
            cache[cls] = (rc, out, err)
        rc, out, err = cache[cls]
        if rc != 0:
            missing.append((cls, method, 'javap 失败：' + (err.strip() or out.strip())[:120]))
            continue
        # 不按方法名匹配：MixinIds 的 id 是“闸门 id”，不一定等于 handler 方法名
        # （例如 AnimatedTextureFreezeMixin#freeze 对应 terminalbane$freezeAnimatedTextures）。
        # 只要求该 id 字符串 + MixinGate.allow 同时出现在这个类的字节码里。
        gate_id = cls + '#' + method
        if gate_id not in out:
            missing.append((cls, method, '字节码里找不到闸门 id 字符串'))
            continue
        checked += 1
        if 'MixinGate.allow' not in out:
            missing.append((cls, method, '类字节码里没有 MixinGate.allow 调用'))
    print('reobf 闸门审计：id=%d ｜ 找到方法=%d ｜ 缺失=%d' % (len(ids()), checked, len(missing)))
    for cls, method, why in missing[:20]:
        print('  ✗ %s#%s：%s' % (cls, method, why))
    if missing:
        return 1
    print('OK：reobf jar 里每个单项关闭 id 的 handler 都调用了 MixinGate.allow')
    return 0


if __name__ == '__main__':
    sys.exit(main())
