#!/usr/bin/env python3
"""隔离校验副本过滤覆盖审计（CR85z）。

为什么需要它（实机定因）：
  PreSealVerify.ok() 为了“改完字节先验证”会 new 一个隔离 ClassLoader 并 defineClass 一份**副本**。
  这些副本**永久留在** Instrumentation.getAllLoadedClasses() 里，名字与真类**完全一样**。
  于是每一个“在已加载类里按名字挑类”的地方，都可能先撞上副本：
    · hits.get(0).getClassLoader() 拿到副本加载器（parent=AppClassLoader）⇒ 设成 TCCL
      ⇒ Forge 的 EventSubclassTransformer 解析事件父类走 AppClassLoader
      ⇒ 每局 14 条「Could not find parent … / An error occurred building event handler」（实机实证）；
    · 拿副本去 retransform 是**语义无效**的（没人用那个副本）；
    · 副本没有真实 code source ⇒ “内容 mod 按来源 jar 豁免”判据会漏判 ⇒ 误补封。
  （CR85r 曾声称“消 28 条”，其实一条没消：日志自证 TCCL=com.terminalbane.agent.PreSealVerify$1。）

判据：**每个 getAllLoadedClasses() 调用点，要么在附近调了 IsolationCopies.isCopy(，要么
显式写 // ISOLATION-COPY-OK: <理由>**（说明“这里即便拿到副本也无害”）。
这样新加的消费者不会悄悄绕过过滤。

用法：python3 tools/isolation-copy-audit.py（退出码 1 = 有未处理的消费者）。
"""
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, '源码', 'agent')
# 扫描窗口：调用点之后这么多行内出现 isCopy( 就算已过滤（循环体通常紧跟其后）
WINDOW = 30
# 往回看多少行找 ISOLATION-COPY-OK 标记（理由通常写在调用点正上方）
BACKWARD = 6
# 这些文件的 getAllLoadedClasses 只出现在注释/规则字符串里，或本身就是登记表
SKIP_FILES = {
    'IsolationCopies.java', 'AgentConfig.java', 'BaneTransformer.java',
    'BytecodeEditor.java', 'ReflectGuard.java', 'Heartbeat.java', 'JvmtiProbe.java',
    # 对“拿到副本”天然免疫：只按**加载器**判定/只读能力位/只数实现类
    'BridgePrecheck.java', 'HiddenClassAudit.java', 'LwjglFrameFixer.java',
    'AntiPurge.java', 'TickWatchdog.java', 'ServiceWatch.java', 'CoremodRegistry.java',
}


def main():
    findings = []
    checked = 0
    for name in sorted(os.listdir(SRC)):
        if not name.endswith('.java') or name in SKIP_FILES:
            continue
        path = os.path.join(SRC, name)
        lines = open(path, encoding='utf-8').read().splitlines()
        for i, ln in enumerate(lines):
            if 'getAllLoadedClasses()' not in ln:
                continue
            if ln.strip().startswith('*') or ln.strip().startswith('//'):
                continue    # 注释
            checked += 1
            # 标记既可以写在调用点之上（说明这条调用整体豁免），也可以写在循环体内（逐类过滤）
            head = '\n'.join(lines[max(0, i - BACKWARD):i + 1])
            tail = '\n'.join(lines[i:i + WINDOW])
            if 'IsolationCopies.isCopy(' in tail:
                continue
            if 'ISOLATION-COPY-OK' in head or 'ISOLATION-COPY-OK' in tail:
                continue
            findings.append('%s:%d: %s' % (name, i + 1, ln.strip()[:110]))
    if findings:
        print('❌ 隔离副本过滤缺口 %d 处（共查 %d 个消费者）：' % (len(findings), checked))
        for f in findings:
            print('   ' + f)
        print('   ⇒ 要么在挑类循环里加 if (IsolationCopies.isCopy(c)) continue;')
        print('     要么在附近写 // ISOLATION-COPY-OK: <为什么拿到副本也无害>')
        return 1
    print('OK: 隔离副本过滤覆盖 %d/%d 个 getAllLoadedClasses 消费者' % (checked, checked))
    return 0


if __name__ == '__main__':
    sys.exit(main())
