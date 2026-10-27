#!/usr/bin/env python3
"""配置真相报表：**文件里写的值，最后到底生效了没有**（(h) 的第一刀）。

为什么需要它（2026-10-15 审查结论 P2-2）：本工程有 410 个 public 可变配置字段，叠加四套
"让改动失效"的机制：

  1. **地板**（mod `CounterLevel.HARD_FLOOR`）：`counterLevel>=2` 且没开逃生闸 `counterFloorOff` 时，
     43 个关键防线键被**强制拉回 true**（只提高、不降低）⇒ 你在文件里把它们改成 false **完全没用**。
  2. **守卫令牌**（两侧）：关键键的降级需要 ±10 分钟内的令牌；mod 侧 修626-BO 起改为**一律采信**
     （`readGuardBool` 里那句 `if (true)`），agent 侧另有 `rejectUnsafeDowngrades`/`manualEditTrust` 口径。
  3. **配置守卫回写**（`ConfigGuard`/`AntiPurge`/`GuardDog`）：运行期改文件会被快照写回 —— 要改必须
     **关掉游戏**再改（这条本工具读文件，天然是"关机态"的真相）。
  4. **死键**（`tools/inert-switch-whitelist.txt`）：代码从不读它 ⇒ 拨了没用（自检第 ⑨ 阶段管这个）。

本工具把这些**叉在一张表里**：键 | 文件值 | 代码默认 | **实际生效** | 原因链。
另有两个高频坑一并查：
  · **文件里有、代码里没有的键**（拼错 / 已删键）⇒ 被静默忽略，你改了等于没改；
  · **文件里没写的键** ⇒ 用的是代码默认（想知道默认是啥，--all 列全表）。

用法：
    python3 tools/config-truth-report.py          # 只报"有问题的行"+ 摘要
    python3 tools/config-truth-report.py --all    # 全表（含正常生效的键）
退出码恒为 0（这是**报表**，不是闸门；闸门见自检第 ⑨/①c 阶段）。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
AGENT_CFG = '/storage/emulated/0/FCL/terminalbane-agent.properties'
MOD_CFG = '/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties'
AGENT_SRC = os.path.join(ROOT, '源码/agent/AgentConfig.java')
MOD_SRC = os.path.join(ROOT, '源码/mod_src/com/terminalbane/core/BaneConfig.java')
COUNTER_SRC = os.path.join(ROOT, '源码/mod_src/com/terminalbane/core/CounterLevel.java')
INERT = os.path.join(ROOT, 'tools/inert-switch-whitelist.txt')

BOOL_TRUE = ('true', '1', 'yes', 'on')


def read_props(path):
    """读 properties（值里带行尾注释也认；返回 {key: 原始值字符串}）。"""
    out = {}
    if not os.path.isfile(path):
        return out
    for ln in open(path, encoding='utf-8', errors='replace'):
        s = ln.strip()
        if not s or s.startswith('#') or s.startswith('!'):
            continue
        if '=' not in s:
            continue
        k, v = s.split('=', 1)
        out[k.strip()] = v.strip()
    return out


def src_defaults(path, static):
    """从源码抓"字段名 → (类型, 字面量)"。

    口径要**宽**（否则报表会把真字段误报成"文件里有、代码里没有"，狼来了）：
      · 类型任意（boolean/int/String/**枚举**/List<String>/String[]…）；
      · 允许 `final`、允许**没有初始值**、允许初始值**跨行**（如 `= {` 或 `= new …(`）；
      · 排除方法声明（后面跟 `(` 的不算字段）。

    ⚠️ 本函数曾被"只认同行 `= 字面量;` 的窄正则"坑过：枚举/数组/空串字段全被抓漏 ⇒ ② 段满屏误报。
    """
    pat = re.compile(r'^\s+public\s+' + (r'static\s+' if static else '') +
                     r'(?:final\s+)?([A-Za-z0-9_<>\[\], .]+?)\s+([A-Za-z0-9_]+)\s*([=;])', re.M)
    out = {}
    if not os.path.isfile(path):
        return out
    text = open(path, encoding='utf-8', errors='replace').read()
    for m in pat.finditer(text):
        typ, name, tail = m.group(1).strip(), m.group(2), m.group(3)
        if typ in ('return', 'new', 'else', 'case') or typ.endswith('('):
            continue
        if tail == ';':
            out[name] = (typ, '(无初始值)')
            continue
        rest = text[m.end():m.end() + 60].split('\n')[0]
        lit = rest.split(';')[0].strip()
        if not lit:
            lit = '(跨行初始化)'
        out[name] = (typ, lit[:28])
    return out


def code_text_of(d):
    """把一个源码目录的所有 .java 拼成一段文本（判"键名是否被提到"用，与 grep 同口径）。"""
    parts = []
    if not os.path.isdir(d):
        return ''
    for dirpath, _dn, fns in os.walk(d):
        for fn in fns:
            if fn.endswith('.java'):
                parts.append(open(os.path.join(dirpath, fn), encoding='utf-8', errors='replace').read())
    return '\n'.join(parts)


def known_literals(d):
    """整个源码目录里出现过的"标识符样式字符串字面量" = 代码认识的键。

    为什么不能只看 BaneConfig 的字段：有些键由别的类处理（实测 `allowDowngrade` 在 BaneConfig 里 0 次、
    在整棵树里 9 次）—— 只看字段会把它们误报成"代码里没有"（狼来了）。
    """
    out = set()
    if not os.path.isdir(d):
        return out
    for dirpath, _dn, fns in os.walk(d):
        for fn in fns:
            if not fn.endswith('.java'):
                continue
            t = open(os.path.join(dirpath, fn), encoding='utf-8', errors='replace').read()
            out |= set(re.findall(r'"([a-z][A-Za-z0-9_]{2,40})"', t))
    return out


def floor_keys():
    if not os.path.isfile(COUNTER_SRC):
        return []
    t = open(COUNTER_SRC, encoding='utf-8', errors='replace').read()
    m = re.search(r'HARD_FLOOR\s*=\s*\{(.*?)\};', t, re.S)
    if not m:
        return []
    return re.findall(r'"([A-Za-z0-9_]+)"', m.group(1))


def inert_keys():
    out = set()
    if os.path.isfile(INERT):
        for ln in open(INERT, encoding='utf-8', errors='replace'):
            s = ln.strip()
            if s and not s.startswith('#'):
                out.add(s.split()[0])
    return out


def norm_bool(typ, lit):
    if typ == 'boolean':
        return lit.strip().lower() in BOOL_TRUE
    return None


def report_side(title, cfg_path, src_path, static, floor_preview=None, inert=None, known_dir=None):
    print('=' * 96)
    print('%s｜文件：%s' % (title, cfg_path))
    if not os.path.isfile(cfg_path):
        print('   ❌ 读不到该文件（没装机 / 路径变了）⇒ 本节跳过')
        return
    live = read_props(cfg_path)
    defaults = src_defaults(src_path, static)
    inert = inert or set()
    print('   （文件里 %d 个键；活源码里 %d 个公开字段；mtime=%s）'
          % (len(live), len(defaults),
             __import__('time').strftime('%m-%d %H:%M',
                                         __import__('time').localtime(os.path.getmtime(cfg_path)))))

    # ① 文件里有、代码里没有 ⇒ 被静默忽略（拼错/已删键）
    # 判"代码认不认识这个键"：**在活源码里做子串匹配**（与 grep 同口径）。
    # 不能用"整串字面量"口径 —— 键可能出现在更长的字面量里（如 "allowDowngrade=true"）或注释里，
    # 那样会把真键误报成孤儿（狼来了）。实测教训：`selfCheckSnap` 在 mod_src 里存在却被误报。
    code_text = code_text_of(known_dir) if known_dir else ''
    unknown = sorted(k for k in live if k not in defaults and k not in code_text and not k.startswith('tb'))
    if unknown:
        _dups = dup_keys(cfg_path)   # 【CR88n】原来写成 path ⇒ NameError（本函数参数名是 cfg_path）
        if _dups:
            print('   ❌ 重复键（Java Properties 是**后写覆盖先写** ⇒ 前面那些行的值完全不生效）：')
            for _k, _lns in _dups.items():
                print('        %-28s 行 %s（生效的是最后一行）' % (_k, _lns))
        # 已知历史键单独归类：它们是已被合并/改名的，处置是删行，而不是补字段
        #   （补了就会造出两个语义重叠的开关）。与「拼错键」分开报，免得误读。
        hist = [k for k in unknown if k in HISTORICAL_KEYS]
        other = [k for k in unknown if k not in HISTORICAL_KEYS]
        if hist:
            print('   · 已知**历史键**（已被合并/改名 ⇒ 建议删掉这些行；见 docs/70 第六节）：')
            for k in hist:
                print('        %-28s = %s' % (k, live[k][:40]))
        if other:
            print('   ⚠ ① 文件里有、**活源码里完全没提到**的键（改它无效：旧版本遗留行 / 已被合并或隐藏）：')
            for k in other[:15]:
                print('        %-28s = %s' % (k, live[k][:40]))
            if len(other) > 15:
                print('        …另有 %d 个' % (len(other) - 15))
    else:
        print('   ✓ ① 没有"文件有、代码没有"的键')

    # ② 地板：文件写了 false，但会被强制拉回 true
    if floor_preview is not None:
        pulled = []
        for k in floor_preview['keys']:
            if k in live and defaults.get(k) and defaults[k][0] == 'boolean':
                fv = live[k].strip().lower() in BOOL_TRUE
                if not fv:
                    pulled.append(k)
        if floor_preview['active']:
            if pulled:
                print('   ⚠ ② 地板**正在生效**（counterLevel=%s，counterFloorOff=%s）⇒ 下列键文件写 false，实际生效 **true**：'
                      % (floor_preview['level'], floor_preview['floor_off']))
                for k in pulled:
                    print('        %-28s 文件=false ⇒ 生效=true' % k)
            else:
                print('   ✓ ② 地板在生效，但没有"文件 false 被拉起"的键')
        else:
            print('   ✓ ② 地板**当前不生效**（counterLevel=%s，counterFloorOff=%s）⇒ 文件值直接生效'
                  % (floor_preview['level'], floor_preview['floor_off']))
            if pulled:
                print('        （预览：若把 counterFloorOff 改回 false 且 counterLevel≥2，'
                      '下列 %d 个键会被强制拉成 true）' % len(pulled))
                for k in pulled[:12]:
                    print('           - %s（文件=false）' % k)

    # ③ 死键（代码从不读）
    dead = sorted(k for k in live if k in inert)
    if dead:
        print('   ⚠ ③ 白名单里的**死键**（代码从不读它）：%s' % dead)
    else:
        print('   ✓ ③ 没有白名单内的死键出现在文件里')

    # ④ 未写入文件的键（用代码默认）
    missing = sorted(k for k in defaults if k not in live)
    print('   · ④ 文件没写的键：%d 个（用代码默认；--all 看全表）' % len(missing))

    if '--all' in sys.argv:
        print('   ── 全表（键 | 文件值 | 代码默认）──')
        for k in sorted(defaults):
            fv = live.get(k, '（未写）')
            print('      %-32s %-14s %s' % (k, str(fv)[:14], defaults[k][1][:28]))


# 【接手轮 2026-10-16】已知"历史键"：已被合并/改名，**不该再出现在文件里**。
#   出现即单独提示"历史残留，建议删行"，而不是混在"① 文件有代码没有"里让人以为是拼错键。
HISTORICAL_KEYS = {'unblockCommands', 'wardSelfCheck'}


DUP_CHECK = True   # 【接手轮 2026-10-16】检查"同一个键出现多次"


def dup_keys(path):
    """返回重复键 → 出现行号列表。

    <p>为什么这是**必须**检查的一项：Java 的 `Properties.load` 对同名键是「后写覆盖先写」⇒
    文件里前面那行**完全不生效**。实测踩到：`interfereRules` 出现两次（true / false），
    我改完第一行、却被后面的 false 覆盖 ⇒ 看起来"改了却无效"。人眼看着文件完全看不出来。
    """
    import collections
    seen = collections.OrderedDict()
    try:
        for i, ln in enumerate(open(path, encoding='utf-8', errors='replace'), 1):
            st = ln.strip()
            if not st or st.startswith('#') or '=' not in st:
                continue
            k = st.split('=', 1)[0].strip()
            seen.setdefault(k, []).append(i)
    except OSError:
        return {}
    return {k: v for k, v in seen.items() if len(v) > 1}


def dup_only():
    """`--dup-only`：只查"实机配置里有没有重复键"，有则 exit 1（给自检当闸门）。

    为什么值得单独做闸门：重复键是**人眼看着正常、实际前面那行不生效**的静默陷阱——
    实测 `interfereRules` 就是这么被后一行 `false` 覆盖掉的。
    """
    import os as _os
    _paths = [p for p in (globals().get("CFG_AG"), globals().get("CFG_MOD")) if p]
    if _paths and not any(_os.path.exists(p) for p in _paths):
        print("❌ --dup-only：两份设备配置都不存在（设备未挂载？）")
        return 1
    bad = 0
    # 只查**设备现场**：运行取证/ 里的是历史快照，它当年有重复键是历史事实，不该让闸门红
    for name, path in (('agent(设备)', '/storage/emulated/0/FCL/terminalbane-agent.properties'),
                       ('mod(设备)', '/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580'
                                     '/config/terminalbane.properties')):
        d = dup_keys(path)
        if d:
            bad += len(d)
            print('❌ %s 有重复键：%s' % (name, d))
    if bad:
        print('❌ 实机配置存在重复键 ⇒ 前面那些行的值不生效（Java Properties 后写覆盖先写）')
        return 1
    print('OK：实机配置无重复键')
    return 0


def main():
    mod_live = read_props(MOD_CFG)
    level = mod_live.get('counterLevel', '?')
    floor_off = mod_live.get('counterFloorOff', '（未写）')
    floor_active = (str(floor_off).strip().lower() not in BOOL_TRUE) and (str(level).isdigit() and int(level) >= 2)
    print('配置真相报表（读的是**设备上的实际文件**；运行期改配置会被 ConfigGuard/AntiPurge 写回，'
          '所以"真相"以关机态文件为准）')
    print()
    report_side('【mod 侧】', MOD_CFG, MOD_SRC, static=True,
                floor_preview={'keys': floor_keys(), 'active': floor_active, 'level': level, 'floor_off': floor_off},
                known_dir=os.path.join(ROOT, '源码/mod_src'))
    report_side('【agent 侧】', AGENT_CFG, AGENT_SRC, static=False, inert=inert_keys(),
                known_dir=os.path.join(ROOT, '源码/agent'))
    print('=' * 96)
    print('读法：**② 是"改了却无效"的头号机制**（地板只提高、不降低）；① 是拼错键静默忽略；③ 是死键。')
    print('      守卫令牌/快照回写机制见 docs/21-保护键归因.md（本表只反映**文件态**的真实结果）。')
    return 0


if __name__ == '__main__':
    import sys as _sys
    if '--dup-only' in _sys.argv:
        _sys.exit(dup_only())
    sys.exit(main())
