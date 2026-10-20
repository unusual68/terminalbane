#!/usr/bin/env python3
"""生成《代码地图》—— 从**源码**推导，不手写。

用法：
    python3 tools/gen-codemap.py            # 重新生成 docs/40-代码地图.md
    python3 tools/gen-codemap.py --check    # 只比对（供 tools/selfcheck.sh ①d 用）

动机：旧的 docs/40-代码地图.md 是**手写**的，文件自己都注明"未经源码校验（历史教训：
手写的清单出现过 14 个不存在的条目）"。本脚本把客观事实（路径 / 行数 / 包 / 顶层类 / 顶层入口）
从源码扫出来，把原来靠人拍脑袋的「改动风险」和「职责」改成**脚本里的规则**，
规则连同命中数一起打印在文档里 —— 规则是谁定的、命中了什么，都不用猜。

抽取口径（只做词法扫描，不编译、不需要第三方包）：
  · 顶层类：第 0 列的 `[public] [final|abstract|sealed|static]* class|interface|enum|record 名`；
    本仓库 408 个文件恰好各 1 个顶层声明（已核对：无缩进的顶层声明、无"无声明"文件）；
  · 包名：`^package x.y.z;`；行数：`splitlines()`；
  · 顶层入口：类名 ∈ 脚本里的显式集合，或文件里出现 `public static void premain` / `@Mod(`。
"""
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from gen_common import emit, is_check  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, 'docs/40-代码地图.md')
AGENT_DIR = os.path.join(ROOT, '源码/agent')
MOD_ROOT = os.path.join(ROOT, '源码/mod_src/com/terminalbane')

# ─────────────────────────── 规则（改这里就是改口径）───────────────────────────
# 「改动风险」：按下面顺序命中即停。前两条是任务点名的关键类，其余按"纯数据/台账=低"。
RISK_EXTREME = ['BaneTransformer', 'InterventionPolicy']
RISK_HIGH = ['TBAgent', 'TerminalBaneMod', 'SafeModeMixinPlugin', 'NeverTouch', 'SealShield', 'BytecodeEditor']
RISK_LOW_EXTRA = ['JarPreflight']
RISK_LOW_SUFFIX = re.compile(r'(?:Ledger|Audit|Audits|Log|Stats|Report|Digest|Snapshot|StateDir|Trace|View|Index|File)$')

# 「顶层入口」：任务点名的四个 + 客观入口特征（premain / @Mod）。不靠猜。
TOP_ENTRY_NAMES = {'TBAgent', 'InterventionPolicy', 'BaneTransformer', 'TerminalBaneMod'}
ENTRY_EVIDENCE = [
    (re.compile(r'\bpublic static void premain\s*\('), '`public static void premain`'),
    (re.compile(r'^\s*@Mod\s*\(', re.M), '`@Mod(...)` 注解'),
]

# 「职责猜测」：目录给底色，类名关键词再细化。**只是猜测**，确证请读类头注释。
DIR_RULES = [
    ('源码/agent', 'agent'),
    ('/mixin/', 'mixin'),
    ('/client/renderer/', 'client 渲染'),
    ('/client/cosmic/', 'client 宇宙渲染'),
    ('/client/obj/', 'client OBJ 模型'),
    ('/client/ui/', 'client 界面组件'),
    ('/client/', 'client'),
    ('/entity/', 'entity'),
    ('/item/', 'item'),
    ('/core/', 'core'),
]
NAME_RULES = [
    (r'^BaneTransformer$', '类变换入口（字节码改写）'),
    (r'^InterventionPolicy$', '唯一裁决点（改这里影响全局）'),
    (r'^TBAgent$', 'premain 入口：装配子系统'),
    (r'^TerminalBaneMod$', 'mod 主类 / 注册入口'),
    (r'^SafeModeMixinPlugin$', '安全模式：跳过全部 mixin'),
    (r'^NeverTouch$', '永不触碰名单'),
    (r'^SealShield$', '禁封名单（实体 / 注册方法）'),
    (r'^RefSeal$', '引用返回封印的例外'),
    (r'^BytecodeEditor$', '实际改写（方法体 / 调用点）'),
    (r'^PreSealVerify$', '封印前 JVM 校验'),
    (r'^StateDir$', '私有目录探测（数据都在那）'),
    (r'^HookBridge|^AgentBridge', '宿主桥 / 注入钩子'),
    (r'Transformer', 'transformer 管理'),
    (r'Config', '配置读取与默认值'),
    (r'Mixin', 'mixin 层'),
    (r'Ledger', '台账 / 记录（数据）'),
    (r'Audit|Proof|Integrity|Distrust|Verify|Precheck|Preflight|Sentry|Contract|Report|Digest',
     '审计 / 自证 / 校验'),
    (r'Guard|Ward|Shield', '护栏 / 保命'),
    (r'Sweep|Purge|Quarantine|Strip|Evictor|Cleanup|Exterminate', '清理 / 摘除 / 剥离'),
    (r'Gate', '闸门'),
    (r'Watch|Heartbeat|KeepAlive|Alive|Patrol|Sentinel', '看门狗 / 保活'),
    (r'Rescue|Reviver|Heal|LastGasp|Stall|Relief', '救援 / 自愈'),
    (r'Probe|Trace|Diag|Anatomy|Scan', '探测 / 诊断 / 扫描'),
    (r'Fingerprint', '指纹'),
    (r'Render|Shader|Bolt', '渲染'),
    (r'Screen|Pages?$|Overlay|Hud|Button|Slider|Switch|Tab\b|Theme|ModernOptions|Focus|Text',
     '界面 / HUD / 文本'),
    (r'Presets?$', '档位预设'),
    (r'Registry|Register|Loader|Setup|Init', '注册 / 装载'),
    (r'Silence|Suppress|Mute|Quiet|NoiseFilter|Stealth', '静默 / 压制'),
    (r'Policy|Rules?$|RuleCatalog', '决策 / 规则'),
    (r'Tick|Loop|Thread|Churn|Idle|Clock|Qos', '节拍 / 线程 / 调度'),
    (r'Targets|Exempt|Whitelist|Suspects|Owner|TbMac|KeyNames', '名单 / 豁免'),
    (r'Inject|Tripwire|Mark', '注入 / 布防'),
    (r'Fix|Patch|Repair', '修补'),
    (r'Shape|Matrix|Graph', '形状 / 结构匹配'),
    (r'Freeze|Forever|Pin', '冻结 / 钉住'),
    (r'Origin|Attribution', '来源判定'),
    (r'Proposals?$|Propose|AllReturn|Anti', '提议 / 全返回 / 反制'),
    (r'Shed|Storm|Load', '降载 / 风暴'),
    (r'Neutraliz', '中和'),
    (r'^OursOnly$', '只处理自己'),
    (r'Strings', '常量文本'),
    (r'Key$|Keys$', '键常量'),
    (r'Reverse|Rollback|Restore', '反向 / 回滚'),
    (r'Ffm', 'FFM 降级'),
    (r'Lwjgl', 'LWJGL 修补'),
    (r'Drill', '对练靶'),
    (r'Seal', '封印'),
    (r'Log', '日志 / 输出'),
    (r'ClassLoader|Klass', '类加载'),
    (r'Memory', '记忆 / 台账记忆'),
    (r'Takeover', '接管'),
    (r'ClientEvents|ClientHalf|FakeConn', '客户端事件 / 连接'),
    (r'FakeHolder|ForceSpawn|CompanionAnchor', '假玩家 / 傀儡'),
    (r'Hooks', '钩子集合'),
    (r'Container|Storage|Slot|Inventory|Drop|Item', '物品 / 容器'),
    (r'Entity|Attr|Field|Data|Sync|Class', '实体 / 字段 / 数据'),
    (r'World|Chunk|Respawn|Death|CrossSession|ForceHurt', '世界 / 死亡 / 会话'),
    (r'Sword|Blade|Aim|Lock|Attack|Ability|Assault|Armor|Lethal|Kill|Hit|Force|Breaker', '攻防 / 剑'),
    (r'Command|Payload|Packet|Bus|Custom', '命令 / 包 / 总线'),
    (r'Camera|Input', '镜头 / 输入'),
    (r'Color|Gradient|Rainbow|Card|Cosmic|Bane', '颜色 / 外观'),
    (r'Vertex|Face|Object|PartGraph|Wavefront|Model|Texture|Format', '模型 / 顶点 / 贴图'),
    (r'Kit$|Utils?$|Helper', '工具类'),
    (r'Counter|Baseline|Stat|Level', '基线 / 计数'),
    (r'^Self', '自我检查'),
]

# ─────────────────────────── 源码扫描 ───────────────────────────
TOP_DECL = re.compile(
    r'^(public\s+)?(?:final\s+|abstract\s+|sealed\s+|non-sealed\s+|static\s+)*'
    r'(class|interface|enum|record)\s+(\w+)', re.M)
PKG_DECL = re.compile(r'^package\s+([\w.]+)\s*;', re.M)


def dir_label(rel_path):
    for frag, label in DIR_RULES:
        if frag in rel_path or rel_path.startswith(frag):
            return label
    return 'mod 顶层'


def name_label(name):
    for pat, label in NAME_RULES:
        if re.search(pat, name):
            return label
    return '未归类（只按目录）'


def risk_of(name):
    if name in RISK_EXTREME:
        return '极高'
    if name in RISK_HIGH:
        return '高'
    if name in RISK_LOW_EXTRA or RISK_LOW_SUFFIX.search(name):
        return '低'
    return '中'


def scan(path, rel):
    text = open(path, encoding='utf-8', errors='replace').read()
    decls = [(bool(pub), kind, name) for pub, kind, name in TOP_DECL.findall(text)]
    primary = decls[0][2] if decls else os.path.splitext(os.path.basename(path))[0]
    pub_names = [n for pub, _, n in decls if pub]
    if pub_names:
        shown = '、'.join(f'`{n}`' for n in pub_names)
    elif decls:
        shown = f'`{decls[0][2]}`（包级，非 public）'
    else:
        shown = '—'
    pkg = PKG_DECL.search(text)
    entry = primary in TOP_ENTRY_NAMES
    evidence = '（类名点名）' if entry else ''
    if not entry:
        for pat, why in ENTRY_EVIDENCE:
            if pat.search(text):
                entry, evidence = True, f'（{why}）'
                break
    return {
        'rel': rel,
        'lines': len(text.splitlines()),
        'pkg': pkg.group(1) if pkg else '—',
        'pub': shown,
        'entry': '是' + evidence if entry else '',
        'duty': f"{dir_label(rel)}：{name_label(primary)}",
        'risk': risk_of(primary),
    }


def collect():
    rows = []
    for dirpath, _, files in os.walk(AGENT_DIR):
        for f in sorted(files):
            if f.endswith('.java'):
                p = os.path.join(dirpath, f)
                rows.append(scan(p, os.path.relpath(p, ROOT)))
    agent_rows = sorted(rows, key=lambda r: r['rel'])

    groups = {}
    for dirpath, _, files in os.walk(MOD_ROOT):
        for f in sorted(files):
            if not f.endswith('.java'):
                continue
            p = os.path.join(dirpath, f)
            rel = os.path.relpath(p, ROOT)
            sub = os.path.relpath(dirpath, MOD_ROOT).replace(os.sep, '/')
            group = 'com/terminalbane（顶层）' if sub == '.' else f'com/terminalbane/{sub}'
            groups.setdefault(group, []).append(scan(p, rel))
    for g in groups:
        groups[g].sort(key=lambda r: r['rel'])
    return agent_rows, dict(sorted(groups.items()))


# ─────────────────────────── 文档拼装 ───────────────────────────
HEAD = [
    '# 代码地图（改代码前先定位）',
    '',
    '> ⚙️ **本文件由 `tools/gen-codemap.py` 生成，请勿手改。**',
    '>',
    '> 重新生成：`python3 tools/gen-codemap.py` ｜ 自检：`python3 tools/gen-codemap.py --check`',
    '>',
    '> 上一版是手写的，文件自己都注明「未经源码校验（历史教训：手写的清单出现过 14 个不存在的条目）」。',
    '> 现在**每一列都由脚本从源码推导**；与代码冲突时以代码为准，并重跑本脚本。',
    '',
    '## 生成口径',
    '',
    '### 一、改动风险（脚本内规则，按顺序命中即停）',
    '',
    '| 风险 | 规则 | 命中文件数 |',
    '|---|---|---|',
]


def risk_rule_table(all_rows):
    cnt = {'极高': 0, '高': 0, '低': 0, '中': 0}
    for r in all_rows:
        cnt[r['risk']] += 1
    return [
        f'| **极高** | 类名 ∈ {{`{"`、`".join(RISK_EXTREME)}`}}（类变换入口 / 唯一裁决点） | {cnt["极高"]} |',
        f'| 高 | 类名 ∈ {{`{"`、`".join(RISK_HIGH)}`}}（顶层入口 / 名单 / 字节码改写 / mixin 总闸） | {cnt["高"]} |',
        f'| 低 | 类名 ∈ {{`{"`、`".join(RISK_LOW_EXTRA)}`}}，或以 `Ledger/Audit/Log/Stats/Report/'
        f'Digest/Snapshot/StateDir/Trace/View/Index/File` 结尾（纯数据 / 台账 / 审计） | {cnt["低"]} |',
        f'| 中 | 其余（进不了上面任何一条） | {cnt["中"]} |',
        '',
        '> 「极高/高」= 改它可能直接决定"**游戏能不能开**"或"**防线还在不在**"；',
        '> 「低」= 数据 / 台账 / 审计类，改错通常只是报表不对，不会把游戏改崩。',
        '',
        '### 二、顶层入口（客观判定，不靠猜）',
        '',
        f'- 类名 ∈ {{`{"`、`".join(sorted(TOP_ENTRY_NAMES))}`}}；',
        '- 或文件里出现 `public static void premain(` / `@Mod(...)` 注解（"是"后面会标出证据）。',
        '',
        '### 三、职责猜测',
        '',
        '由**目录底色 + 类名关键词**规则推导，完整规则表见文末「附三」。',
        '**它只是猜测**：脚本不解析类体、不看调用关系；要下判断请打开文件读类头注释。',
        '',
        '### 四、局限（诚实说明）',
        '',
        '- 只做**词法扫描**：不解析类体、不追调用关系；"职责"是猜的、"风险"是规则给的，不是读代码得出的结论。',
        '- 行数含注释与空行，别拿它当"有效代码量"。',
        '- 顶层类列在**没有 public 类**时显示包级类名（agent 侧不少类是包级可见）。',
        '',
        '---',
        '',
    ]


def table(rows):
    out = ['| 文件 | 行数 | 包 | 顶层类 | 顶层入口 | 职责猜测 | 改动风险 |',
           '|---|---:|---|---|---|---|---|']
    for r in rows:
        out.append(
            f"| `{r['rel']}` | {r['lines']} | `{r['pkg']}` | {r['pub']} | {r['entry']} | "
            f"{r['duty']} | {r['risk']} |")
    return out


STATIC_APPENDIX = [
    '## 附一：离线复现环境（静态常量，非源码推导）',
    '',
    '> 这几条是**环境事实**，不是扫出来的；仓库里没变过，所以作为常量写在脚本里（同样参与 `--check`）。',
    '',
    '| 项 | 值 |',
    '|---|---|',
    '| SRG jar | `/root/.gradle/caches/forge_gradle/mcp_repo/net/minecraft/joined/1.20.1-20230612.114412/joined-…-srg.jar` |',
    '| 对手 jar 副本 | `/tmp/fsb.jar` |',
    '| 类路径 | `build/classes:/tmp/ltest/classes` |',
    '',
]


def first_line_of(path):
    """脚本/测试的一行用途：.py 取模块 docstring 首行，.sh/.java 取首条注释。"""
    try:
        with open(path, encoding='utf-8', errors='replace') as fh:
            text = fh.read()
    except OSError:
        return ''
    if path.endswith('.py'):
        try:
            import ast
            doc = ast.get_docstring(ast.parse(text))
            if doc:
                return doc.strip().splitlines()[0]
        except SyntaxError:
            pass
        m = re.search(r'"""(.*)', text)
        return m.group(1).strip() if m else ''
    if path.endswith('.java'):
        in_block = False
        for ln in text.splitlines():
            s = ln.strip()
            if not s:
                continue
            if in_block:
                if s.startswith('*'):
                    s = s[1:].strip()
                s = re.sub(r'\*/$', '', s).strip()
                if s:
                    return s
                if ln.strip().endswith('*/'):
                    in_block = False
                continue
            if s.startswith('/*'):
                body = re.sub(r'\*/$', '', re.sub(r'^/\*+\s*', '', s)).strip()
                if body:
                    return body
                if not s.endswith('*/'):
                    in_block = True
                continue
            if s.startswith('//'):
                body = s[2:].strip()
                if body:
                    return body
        return ''
    for ln in text.splitlines():
        if ln.startswith('#'):
            s = ln.lstrip('#').strip()
            if s and not s.startswith('!'):
                return s
    return ''


def tool_index():
    out = ['## 附二：测试与工具索引（自动扫描 `tools/`、`tests/`）', '',
           '> 一行用途取自各脚本自己的首行说明（.py 的模块 docstring / .sh 的首条注释），不是手抄的。', '',
           '| 文件 | 用途（脚本自述首行） |', '|---|---|']
    for d in ('tools', 'tests'):
        base = os.path.join(ROOT, d)
        if not os.path.isdir(base):
            continue
        for f in sorted(os.listdir(base)):
            p = os.path.join(base, f)
            if not os.path.isfile(p) or not f.endswith(('.py', '.sh', '.java')):
                continue
            out.append(f'| `{d}/{f}` | {first_line_of(p) or "（无自述）"} |')
    out.append('')
    return out


def duty_rule_table():
    out = ['## 附三：职责猜测的完整规则表（脚本内，按顺序命中即停）', '',
           '| # | 目录片段 → 底色 |', '|---:|---|']
    for i, (frag, label) in enumerate(DIR_RULES, 1):
        out.append(f'| {i} | `{frag}` → **{label}** |')
    out += ['', '| # | 类名关键词（正则） | 猜测 |', '|---:|---|---|']
    for i, (pat, label) in enumerate(NAME_RULES, 1):
        out.append(f'| {i} | `{pat}` | {label} |')
    out += ['', f'> 目录规则 {len(DIR_RULES)} 条、类名规则 {len(NAME_RULES)} 条；都没命中 → 「未归类（只按目录）」。', '']
    return out


def build():
    agent_rows, groups = collect()
    all_rows = list(agent_rows) + [r for v in groups.values() for r in v]
    agent_lines = sum(r['lines'] for r in agent_rows)
    total_lines = sum(r['lines'] for r in all_rows)
    mod_n = sum(len(v) for v in groups.values())
    out = list(HEAD)
    out += risk_rule_table(all_rows)
    out += [f"## agent 侧（`源码/agent/`，jar `terminalbane-agent.jar`）—— {len(agent_rows)} 个文件 / "
            f"{agent_lines} 行", '']
    out += table(agent_rows)
    out += ['', '## mod 侧（`源码/mod_src/com/terminalbane/**`，jar `terminalbane-1.0.0.jar`）—— '
            f'{mod_n} 个文件 / {total_lines - agent_lines} 行', '']
    for group, rows in groups.items():
        out += [f'### `{group}`（{len(rows)} 个文件）', '']
        out += table(rows)
        out += ['']
    out += ['---', '']
    out += STATIC_APPENDIX
    out += ['---', '']
    out += tool_index()
    out += ['---', '']
    out += duty_rule_table()
    out += ['---', '',
            f'> 合计 **{len(all_rows)} 个文件 / {total_lines} 行**（agent {len(agent_rows)} + mod {mod_n}），'
            f'由 `tools/gen-codemap.py` 每次运行重算。', '']
    return '\n'.join(out)


def main():
    sys.exit(emit(OUT, build(), 'gen-codemap.py', check=is_check()))


if __name__ == '__main__':
    main()
