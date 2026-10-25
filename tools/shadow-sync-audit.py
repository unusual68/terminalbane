#!/usr/bin/env python3
"""影子副本同步审计：**agent 会写进第三方字节码的桥方法，在装机 jar 里必须真的存在且可调用**。

背景（为什么需要它）：
  `构建/build-agent.sh` 从 `源码/mod_core/` 拷 **4 个文件**进 agent 工程编译（BaneModRegistry /
  HookBridge / NativeProbe / HookBridge165），而 `源码/mod_core/README-勿改.md` 写的是
  "本目录不参与编译，改这里等于没改" —— **这句话对那 4 个文件不成立**。
  实测（2026-10-15）：其中 `HookBridge.java`（影子 1562 行）与 `BaneModRegistry.java`（影子 286 行）
  已经与 mod 真件（1840 / 318 行）**漂移**。

  agent 不直接调用 HookBridge —— 它把 `owner|方法|描述符` 当**字符串规则**，写进对手类的调用点。
  所以真正的风险不是"编译不过"，而是：**某条规则指向的桥方法在 mod 侧不存在/签名不同** ⇒
  一旦该规则命中，就在**第三方类的字节码里**留下一个解析不到的调用 ⇒ 那个时刻
  `NoSuchMethodError` / `IllegalAccessError`。这正是本工程最怕的"静默失效"形态，而且极难定位。

  运行期其实有一道 `BridgePrecheck`（`BytecodeEditor.java:940`）兜底，但它是 **fail-open**：
  loader==null / 参数缺失 / 自身抛异常 ⇒ 返回 true（照旧替换）；且只在设备上、命中那一刻才生效。
  本闸门把同一件事**前移到构建期**，并把 fail-open 的三种情形一并覆盖。

判据：
  H1（硬）配置里/代码里出现的每条 `com/terminalbane/core/<桥>|<方法>|<描述符>`，都必须在
          **会装机的那个 mod jar** 的同名 class 里，以 **public static** 形态精确存在
          （描述符逐字符比对；`invokestatic` 要求 public+static，否则运行期 IllegalAccessError）。
  H2（硬）build-agent.sh 要拷的 4 个文件必须在 mod_core 里真实存在。
  H3（提示）影子副本 vs mod 真件的 public static 签名差异清单 —— 漂移**允许**（影子是"编译用子集"），
          但必须每次可见；其中"同名不同形参个数"会误导读者，单独标 ⚠。

退出码：0 = 通过（H3 差异不失败）；1 = H1/H2 失败。
"""
import glob
import json
import os
import re
import struct
import sys
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from java_text import code_only   # ★ 可信注释剥离

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
AGENT = os.path.join(ROOT, '源码/agent')
MOD_SRC = os.path.join(ROOT, '源码/mod_src/com/terminalbane')
MOD_CORE = os.path.join(ROOT, '源码/mod_core')
BUILD_AGENT = os.path.join(ROOT, '构建/build-agent.sh')

JARS = [
    os.path.join(ROOT, 'build-mod/build/reobfJar/output.jar'),
    os.path.join(ROOT, 'build-mod/build/libs/terminalbane-1.0.0.jar'),
    os.path.join(ROOT, 'out/terminalbane-1.0.0.jar'),
]

ACC_PUBLIC, ACC_STATIC = 0x0001, 0x0008


# --------------------------------------------------------------------------- class 文件极简解析
def class_methods(data):
    """返回 [(access_flags, name, descriptor)]。只解析常量池 + 方法表。"""
    if data[:4] != b'\xca\xfe\xba\xbe':
        raise ValueError('不是 class 文件')
    off = 8
    cp_count = struct.unpack_from('>H', data, off)[0]
    off += 2
    cp = {}
    i = 1
    while i < cp_count:
        tag = data[off]
        off += 1
        if tag == 1:
            ln = struct.unpack_from('>H', data, off)[0]
            off += 2
            cp[i] = data[off:off + ln].decode('utf-8', 'replace')
            off += ln
        elif tag in (7, 8, 16, 19, 20):
            off += 2
        elif tag == 15:
            off += 3
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            off += 4
        elif tag in (5, 6):
            off += 8
            i += 1
        else:
            raise ValueError('未知常量池 tag=%d' % tag)
        i += 1
    off += 6                                                        # access / this / super
    ifc = struct.unpack_from('>H', data, off)[0]
    off += 2 + 2 * ifc
    nfields = struct.unpack_from('>H', data, off)[0]
    off += 2

    def member(o):
        acc, ni, di, na = struct.unpack_from('>HHHH', data, o)
        o += 8
        for _ in range(na):
            _an, al = struct.unpack_from('>HI', data, o)
            o += 6 + al
        return o, acc, cp.get(ni), cp.get(di)

    for _ in range(nfields):
        off, *_ = member(off)
    nm = struct.unpack_from('>H', data, off)[0]
    off += 2
    out = []
    for _ in range(nm):
        off, acc, name, desc = member(off)
        out.append((acc, name, desc))
    return out


# --------------------------------------------------------------------------- 输入
def pick_jar():
    for p in JARS:
        if os.path.isfile(p):
            return p
    return None


def copy_list():
    """从 build-agent.sh 里解析它真正会拷的那几个 mod_core 文件名。"""
    try:
        t = open(BUILD_AGENT, encoding='utf-8').read()
    except OSError:
        return []
    m = re.search(r'for f in ([^;]+); do\s*\n\s*cp "\$SRC/mod_core/\$f\.java"', t)
    if not m:
        return []
    return m.group(1).split()


def java_static_sigs(path):
    """从 Java 源码粗提 public static 方法的 (名字, 形参个数)。"""
    try:
        t = open(path, encoding='utf-8', errors='replace').read()
    except OSError:
        return set()
    t = code_only(t)          # ★ 可信剥离（同 rule-table-audit 的教训）
    out = set()
    for m in re.finditer(r'public\s+static\s+(?:final\s+)?[\w<>\[\].,?\s]+?\s+(\w+)\s*\(([^)]*)\)', t):
        name, params = m.group(1), m.group(2).strip()
        arity = 0 if params == '' else len([p for p in params.split(',')])
        out.add((name, arity))
    return out


# --------------------------------------------------------------------------- 主流程
def main():
    jar = pick_jar()
    if jar is None:
        print('❌ 找不到 mod 产物（先跑 bash 构建/build-mod.sh）；本闸门必须对着**会装机的那个 jar** 判。')
        return 1
    print('审计对象（装机 jar）：%s' % os.path.relpath(jar, ROOT))

    copied = copy_list()
    if not copied:
        print('❌ 解析不出 build-agent.sh 的拷贝清单（脚本结构变了？）⇒ 本闸门失效，必须修它')
        return 1

    hard = 0

    # ---- H2：影子文件必须存在
    missing_shadow = [f for f in copied if not os.path.isfile(os.path.join(MOD_CORE, f + '.java'))]
    print('【H2】build-agent.sh 从 mod_core 拷贝的 %d 件：%s' % (len(copied), ', '.join(copied)))
    if missing_shadow:
        hard += 1
        print('   ❌ 缺失：%s ⇒ agent 会编译不过（或悄悄编了旧版）' % missing_shadow)
    else:
        print('   ✓ 全部存在')

    # ---- H1：规则引用 ⊆ 装机 jar 的 public static 方法
    rule_refs = set()
    for f in glob.glob(os.path.join(AGENT, '*.java')):
        t = open(f, encoding='utf-8', errors='replace').read()
        for cls in copied:
            if cls not in ('HookBridge', 'HookBridge165'):
                continue
            for m in re.finditer(r'com/terminalbane/core/' + cls + r'\|([A-Za-z0-9_$]+)(?:\|([^"|]*))?', t):
                rule_refs.add((cls, m.group(1), (m.group(2) or '').strip()))

    # 【CR88f · A-6】BytecodeEditor 里的桥字符串也要审计：新加的 fwFieldSet*/fwRealGet/Set
    # 不在 AgentConfig 的 `|` 规则里；不扫这里，mod jar 缺方法时构建期不会红。
    try:
        be = open(os.path.join(AGENT, 'BytecodeEditor.java'), encoding='utf-8', errors='replace').read()
        for m in re.finditer(r'replace\(b,\s*i,\s*"([A-Za-z0-9_$]+)"\s*,\s*"([^"]+)"', be):
            rule_refs.add(('HookBridge', m.group(1), m.group(2).strip()))
        for m in re.finditer(r'new String\[\]\{"([A-Za-z0-9_$]+)"\s*,\s*"([^"]+)"\}', be):
            rule_refs.add(('HookBridge', m.group(1), m.group(2).strip()))
    except OSError:
        pass

    print('【H1】agent 规则里的桥调用点：%d 条（去重，含 BytecodeEditor 字符串）' % len(rule_refs))
    by_cls = {}
    for cls, name, desc in sorted(rule_refs):
        by_cls.setdefault(cls, []).append((name, desc))
    def check_jar(jar_path, label):
        """在指定 jar 里核对全部规则引用；返回硬问题数。"""
        bad = 0
        with zipfile.ZipFile(jar_path) as z:
            names = z.namelist()
            for cls, refs in by_cls.items():
                path = 'com/terminalbane/core/%s.class' % cls
                if path not in names:
                    bad += 1
                    print('   ❌ %s 里没有 %s ⇒ 该桥的全部 %d 条规则都会写进解析不到的调用'
                          % (label, path, len(refs)))
                    continue
                methods = class_methods(z.read(path))
                pub_static = {(n, d) for a, n, d in methods if (a & ACC_PUBLIC) and (a & ACC_STATIC)}
                allm = {(n, d) for a, n, d in methods}
                byname = {}
                for _a, n, d in methods:
                    byname.setdefault(n, set()).add(d)
                ok = 0
                for name, desc in refs:
                    if not desc.startswith('('):
                        if name in byname:
                            ok += 1
                        else:
                            bad += 1
                            print('   ❌ %s.%s（无描述符引用）：%s 里没有这个@方法名' % (cls, name, label))
                        continue
                    if (name, desc) in pub_static:
                        ok += 1
                    elif (name, desc) in allm:
                        bad += 1
                        print('   ❌ %s.%s%s 不是 public static ⇒ invokestatic 会 IllegalAccessError' % (cls, name, desc))
                    elif name in byname:
                        bad += 1
                        print('   ❌ %s.%s%s 描述符不符（实际：%s）⇒ NoSuchMethodError'
                              % (cls, name, desc, sorted(byname[name])))
                    else:
                        bad += 1
                        print('   ❌ %s.%s%s 在 %s 里根本没有 ⇒ NoSuchMethodError' % (cls, name, desc, label))
                print('   %s：%d/%d 条精确命中 public static' % (cls, ok, len(refs)))
        return bad

    # H1a：装机 mod jar（运行期真正被调用的那份）
    hard += check_jar(jar, '装机 jar')
    # H1b：【CR88h】agent jar 里的影子副本也必须能解析 —— -javaagent 会把 agent jar
    # 追加到 system classpath；若被改写的第三方类解析到影子那份而方法缺失，
    # 第一次命中就是 NoSuchMethodError（写进对手字节码，极难定位）。
    agent_jar = os.path.join(ROOT, 'out/terminalbane-agent.jar')
    if not os.path.isfile(agent_jar):
        hard += 1
        print('   ❌ 找不到 agent 产物 out/terminalbane-agent.jar ⇒ 无法校验影子副本（先跑 构建/build-agent.sh）')
    else:
        print('【H1b】影子副本（agent jar）：')
        hard += check_jar(agent_jar, 'agent jar')

    # ---- H3：影子 vs 真件的签名漂移（提示，不失败）
    print('【H3】影子副本 vs mod 真件（漂移允许，但必须看得见）')
    for f in copied:
        s_path = os.path.join(MOD_CORE, f + '.java')
        m_path = os.path.join(MOD_SRC, 'core', f + '.java')
        if not os.path.isfile(m_path):
            print('   - %-18s 真件不存在（只在 mod_core）' % f)
            continue
        s_sig, m_sig = java_static_sigs(s_path), java_static_sigs(m_path)
        # 内容是否分叉（签名一致 ≠ 实现一致）：哈希不同就明说，避免"签名对上了=没问题"的错觉
        import hashlib
        _h = lambda q: hashlib.md5(open(q, 'rb').read()).hexdigest()[:8]
        same_bytes = _h(s_path) == _h(m_path)
        only_m = sorted(m_sig - s_sig)
        risk = sorted({n for n, a in only_m if any(n == n2 and a != a2 for n2, a2 in s_sig)})
        if not only_m:
            print('   %s %-18s 签名一致（%d 个）｜内容%s'
                  % ('✓' if same_bytes else '⚠', f, len(s_sig),
                     '一致' if same_bytes else '**已分叉**（影子 md5 %s ≠ 真件 %s）' % (_h(s_path), _h(m_path))))
        else:
            print('   ⚠ %-18s 影子比真件少 %d 个签名（真件 %d / 影子 %d）；影子是"编译用子集"，'
                  '以 H1 为准' % (f, len(only_m), len(m_sig), len(s_sig)))
            if risk:
                print('      ⚠ 同名不同形参个数（会误导读者）：%s' % risk[:8])

    print()
    if hard:
        print('== 影子同步审计：失败（%d 项硬问题）==' % hard)
        print('   修法：① 把缺的方法补进 源码/mod_core/<桥>.java（只补签名+壳，注意 --release 8 兼容）；')
        print('         或 ② 删掉源码里那条指向不存在方法的规则。**不要**只改注释。')
        return 1
    print('== 影子同步审计：通过（%d 条桥规则全部可在装机 jar 里解析为 public static）==' % len(rule_refs))
    return 0


if __name__ == '__main__':
    sys.exit(main())
