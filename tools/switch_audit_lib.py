#!/usr/bin/env python3
"""开关审计共享库 —— 从 audit-switches.py 里抽出来的**纯解析逻辑**，供两个脚本共用：

  · `tools/audit-switches.py`  —— 只报"保护键"里被显式关掉的那些（原有 CLI，输出口径不变）；
  · `tools/gen-dangerous.py`   —— 生成 docs/20-危险开关清单.md 的两张漂移表。

为什么抽出来：清单（PROT_AGENT / PROT_MOD）和解析规则只能有**一份**。
若各处各写一份 regex/键表，迟早会漂移 —— 那正是本文件要治的毛病。

本模块**不打印、不 sys.exit、不读 sys.argv**：只提供纯函数，CLI 归各脚本自己写。

解析口径（与原 audit-switches.py 完全一致）：
  · 实机 properties：跳过空行/`#` 开头，按第一个 `=` 切分，值再按第一个 `#` 截断后 strip；
  · 代码默认值：在 AgentConfig.java / BaneConfig.java 里抓
    `public [static] boolean NAME = true|false;`（本仓库 111 / 213 个 boolean 字段
    **全部**是这种字面量写法，已核对：无复合初值，所以 greedy 抓取不会漏）。
"""
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# 代码默认值的出处（唯一来源）
CONFIG_SRC = {
    'agent': os.path.join(ROOT, '源码/agent/AgentConfig.java'),
    'mod': os.path.join(ROOT, '源码/mod_src/com/terminalbane/core/BaneConfig.java'),
}

# —— 保护类键清单（人写，唯一来源：audit-switches.py 原文搬运）——
PROT_AGENT = ['bridgeGuards', 'bridgePrecheck', 'autoWrapGuard', 'defineGuard', 'guardAsm', 'guardJavassist',
    'guardJna', 'guardNative', 'guardUnsafe', 'guardClassLoader', 'guardMixin', 'guardModLauncher', 'protectSelf',
    'reflectGuard', 'resolveGate', 'exitGuard', 'threadBlock', 'nativeGuard', 'poolGuard', 'instrGuard', 'fileGuard',
    'attachGuard', 'autoScope', 'counterIntel', 'antiProbe', 'hiddenAudit', 'jvmtiSelfGuard', 'patcherSilence',
    'preReadyDefense', 'noRetreatCritical', 'behaviorSeal', 'preSealVerify', 'originTriple', 'crashAutoExclude',
    'neverTouchDefault', 'proposeOnly']
PROT_MOD = ['defenseEnabled', 'holderWard', 'holderWardRead', 'holderWardNoRemove', 'holderWardInvuln',
    'lethalCommandBlock', 'itemQuarantine', 'deathItemSweep', 'containerSweep', 'containerStaticScan',
    'inventorySpillGate', 'playerTpGate', 'customPayloadGate', 'commandGuard', 'wardDeathGuard', 'voidRescue',
    'kickGuard', 'positionGuard', 'teleportGuard', 'packetGuard', 'entityListGuard', 'fieldRollback',
    'fieldIsolation', 'klassGuard', 'dataWriteGuard', 'worldReadGuard', 'worldGenGuard', 'attrGuard',
    'syncTypeGuard', 'respawnLock', 'swordGuard', 'swordDropGuard', 'mixinAttack', 'mixinDefense', 'mixinObserve']

# 【CR85z · 2026-10-24】★修饰符不能写死成 "(?:static )?"★：
#   本轮给 5 个服务端热路径会读的键加了 volatile（leftClickKill/leftClickMode/healthTakeover/
#   mixinAttack/mixinDefense/mixinObserve/mixinGateOff），结果它们的默认值从这里**凭空消失**，
#   docs/20 的"代码共 238 个 boolean 字段"立刻变成 233 —— 审计工具把"加了 volatile"误报成"键没了"。
#   现在允许任意顺序的 public/static/volatile/final 修饰符。
_BOOL_DEF = re.compile(
    r'^[ \t]*public\s+(?:(?:static|volatile|final)\s+)*boolean\s+(\w+)\s*=\s*(true|false);', re.M)


def protection_keys(side):
    """该侧的保护类键清单（顺序即 CLI 输出顺序，别改）。"""
    return PROT_AGENT if side == 'agent' else PROT_MOD


def src_path(side):
    """该侧代码默认值所在的源码文件。"""
    return CONFIG_SRC['agent'] if side == 'agent' else CONFIG_SRC['mod']


def parse_live(path):
    """读实机 properties → {键: 值}。文件不存在时返回 None（调用方决定怎么报）。"""
    if not os.path.isfile(path):
        return None
    live = {}
    for ln in open(path, encoding='utf-8', errors='replace'):
        t = ln.strip()
        if t.startswith('#') or '=' not in t:
            continue
        k, v = t.split('=', 1)
        live[k.strip()] = v.split('#')[0].strip()
    return live


def parse_bool_defaults(side):
    """从源码抽 boolean 字段默认值 → (默认值表, 出处行号表)。"""
    path = src_path(side)
    lines = open(path, encoding='utf-8').read().split('\n')
    defs, where = {}, {}
    for i, ln in enumerate(lines, 1):
        m = _BOOL_DEF.match(ln)
        if m:
            defs[m.group(1)] = m.group(2)
            where.setdefault(m.group(1), i)
    return defs, where


def audit_protection(side, live):
    """原 audit-switches.py 的语义与顺序：只在**保护键**里找漂移。

    返回 (检查到的键, 默认开但被关掉, 默认关但被打开)。
    """
    defs, _ = parse_bool_defaults(side)
    keys = protection_keys(side)
    off, on_extra = [], []
    for k in keys:
        if k not in defs:
            continue
        v = live.get(k, '（未写=默认）')
        d = defs[k]
        if v == 'false' and d == 'true':
            off.append(k)
        elif v == 'true' and d == 'false':
            on_extra.append(k)
    checked = [k for k in keys if k in defs]
    return checked, off, on_extra


def drift(side, live):
    """全量漂移：**所有** boolean 字段 vs 实机显式写出的值。

    · 未写进 properties 的键 = 走默认，**不算漂移**；
    · 值不是 true/false（例如占位）的键跳过。

    返回 dict：defs / where / prot / off / on / live_written / live_total。
    """
    defs, where = parse_bool_defaults(side)
    prot = set(protection_keys(side))
    off, on = [], []
    for k, d in defs.items():
        v = live.get(k)
        if v is None or v not in ('true', 'false'):
            continue
        if v == 'false' and d == 'true':
            off.append(k)
        elif v == 'true' and d == 'false':
            on.append(k)
    return {
        'defs': defs,
        'where': where,
        'prot': prot,
        'off': sorted(off),
        'on': sorted(on),
        'live_written': sum(1 for k in defs if live.get(k) in ('true', 'false')),
        'live_total': len(live),
    }
