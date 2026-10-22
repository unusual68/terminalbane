#!/usr/bin/env python3
"""封印记录**不跨类泄漏**审计（结构性 / 顺序级，不是「字符串存在性」）。

治的病（独立复核 P1-2）
    `BytecodeEditor.process()` 把「本线程前缀封印了哪些方法」记进 ThreadLocal；transform 里有多条
    「调用 process 之后直接 return」的路径。漏掉任意一条，那批方法名就会残留到**下一个被处理的类**上，
    被它的 takeSealed626() 一起取走 ⇒ SealGate.markSealedOnce / Fingerprints / SealAudit 全记错类
    （「这个类封过」⇒ 之后越过自动豁免）。实测：初次实现连续漏了 **3 处**。

判据（**顺序级**）
    对源码里**每一个** `BytecodeEditor.process(` 调用点，在它**之前**必须已经出现过 `takeSealed626()`
    —— 也就是「进这个类之前先把上一类的残留清掉」。这条不变量一旦成立，无论哪条返回路径漏了 take，
    残留都活不过一个类。

    ⚠️ 为什么不用「返回点附近有没有 take」：那是弱启发式。变异测试实证过 —— 把新增的 take 换成空实现，
    那种写法照样判绿；顺序级判据则一改就红。

退出码 0 = 通过；1 = 有问题（构建/自检应当失败）。
"""
import io
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from java_text import code_only   # noqa: E402 —— 可信注释剥离（等长空白，保住偏移/行号）

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def main():
    # 【CR85j】4.1 拆文件后：transform 主体搬到了 BanePipeline ⇒ 两处都要扫，
    #   否则"每个 process 前必须先 take"的闸门会因为搬家而**看不见调用点**（假绿）。
    parts = []
    for rel in ('源码/agent/BanePipeline.java', '源码/agent/BaneTransformer.java'):
        p = os.path.join(ROOT, rel)
        if os.path.isfile(p):
            # ⚠️ 必须先剥注释与字面量：否则**注释里**提到的 `BytecodeEditor.process()` 会被当成调用点
            parts.append(code_only(io.open(p, encoding='utf-8').read(), keep_strings=False))
    text = "\n".join(parts)

    def all_idx(needle):
        out = []
        i = 0
        while True:
            j = text.find(needle, i)
            if j < 0:
                return out
            out.append(j)
            i = j + 1

    calls = all_idx('BytecodeEditor.process(')
    takes = all_idx('takeSealed626()')
    if not calls:
        print('❌ 找不到 BytecodeEditor.process( 调用点（源码结构变了？）')
        return 1
    bad = [c for c in calls if not any(t < c for t in takes)]
    if bad:
        lines = [text[:c].count(chr(10)) + 1 for c in bad]
        print('❌ 这些 process 调用点之前没有 takeSealed626() ⇒ 上一类的封印记录会串进来：行 %s'
              % ', '.join(str(x) for x in lines))
        return 1
    # ── 第二判据：PreSealVerify.ok 的调用必须被 classBeingRedefined != null 守卫 ──
    #   事故（2026-10-16 实机启动崩）：首次定义期间做隔离校验 ⇒ 向游戏加载器索要正在定义中的类
    #   ⇒ LinkageError: attempted duplicate abstract class definition（LivingEntity）⇒ 进不去游戏。
    ok_calls = all_idx('PreSealVerify.ok(')
    guarded = 0
    for c in ok_calls:
        head = text[max(0, c - 900):c]
        if 'classBeingRedefined != null' in head:
            guarded += 1
    if ok_calls and guarded != len(ok_calls):
        print('❌ PreSealVerify.ok 有 %d 处调用没有被 `classBeingRedefined != null` 守卫'
              '（首次定义期间校验 ⇒ duplicate class definition ⇒ 启动崩）' % (len(ok_calls) - guarded))
        return 1
    # ── 第三判据：两条"守卫结构不变量"（2026-10-16 复核修复的防回退）──
    tg = code_only(io.open(os.path.join(ROOT, '源码/agent/ThreadGuard.java'), encoding='utf-8').read())
    if 'getAllStackTraces()' in tg:
        if 'ROUND.incrementAndGet()' not in tg or tg.find('LAST_SCAN.set(') < 0:
            print('❌ ThreadGuard 降频后没有推进 LAST_SCAN ⇒ 饥饿判据会把"我们自己跳过"误记成扫描冻结')
            return 1
    # ★崩溃级不变量：BridgePrecheck 在 transform 回调里跑，它取类的路径**绝不能加载类**
    #   （同型事故两次：修319 的 Class.forName 预检、2026-10-16 的 PreSealVerify 隔离校验）
    tb = code_only(io.open(os.path.join(ROOT, '源码/agent/TBAgent.java'), encoding='utf-8').read())
    i_find = tb.find('private static Class<?> findInIndex')
    if i_find >= 0:
        seg = tb[i_find:i_find + 1800]
        if 'tryLoad(' in seg or 'Class.forName(' in seg:
            print('❌ TBAgent.findInIndex 里还有加载类的路径（tryLoad/Class.forName）'
                  ' ⇒ BridgePrecheck 在 transform 内会触发类加载 ⇒ LinkageError 启动崩')
            return 1
    sg = code_only(io.open(os.path.join(ROOT, '源码/agent/SealGate.java'), encoding='utf-8').read())
    if 'INJECTOR_MARKS' in sg and 'isStrongMark(' not in sg:
        print('❌ SealGate 缺少强/弱标记分级 ⇒ 弱标记（宿主也会有）会免掉整类封印')
        return 1
    print('OK：每个 process 调用点之前都已清空残留（process %d 处 / take %d 处）；'
          'PreSealVerify.ok %d 处调用均有首次定义守卫；ThreadGuard/SealGate 结构不变量通过'
          % (len(calls), len(takes), len(ok_calls)))
    return 0


if __name__ == '__main__':
    sys.exit(main())
