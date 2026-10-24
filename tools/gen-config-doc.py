#!/usr/bin/env python3
"""从源码生成《配置键总表》—— agent 侧键 + mod 侧键，附默认值与出处行号。

【2026-10-24 定因修复】CR85g/CR85h 把 AgentConfig / BaneConfig 拆文件之后，
键的**字面量**分别搬到了 AgentConfigTemplate.java（w.println("key=...")）与
BaneConfigIO.java（readBool(properties, "key", ...)），本脚本却仍只扫原文件
⇒ 两边都扫出 0 个键，生成了一份"0 键"的《配置键总表》并提交入库。
更糟的是 selfcheck 没有对应门禁（只有 docs/40 与 docs/20 有），所以它静默错了
整整一个月：任何按这张表查键的人都会得到"这个键不存在"的错误结论。

现在：① 扫**当前**持有字面量的文件；② 支持 readBool(properties, "k") 这种带形参的写法；
③ 加 --check（selfcheck ①n 用），不一致就红。
"""
import re, sys, os

def scan_agent(path):
    keys = {}
    if not os.path.exists(path):
        return keys
    for i, ln in enumerate(open(path, encoding='utf-8'), 1):
        m = re.search(r'w\.println\("([A-Za-z0-9_]+)=', ln)
        if m:
            keys.setdefault(m.group(1), i)
    return keys

_READ = r'(?:setProperty|getProperty|readBool|readInt|readDouble|readFloat|readString|readEnum)'
_KEY = re.compile(_READ + r'\(\s*(?:properties\s*,\s*)?"([A-Za-z0-9_]+)"')

def scan_mod(path):
    keys = {}
    if not os.path.exists(path):
        return keys
    for i, ln in enumerate(open(path, encoding='utf-8'), 1):
        for m in _KEY.finditer(ln):
            keys.setdefault(m.group(1), i)
    return keys

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
AGENT_SRC = '源码/agent/AgentConfigTemplate.java'
MOD_SRC = '源码/mod_src/com/terminalbane/core/BaneConfigIO.java'
a = scan_agent(os.path.join(root, AGENT_SRC))
m = scan_mod(os.path.join(root, MOD_SRC))
out = ['# 配置键总表（自动生成，勿手改）', '',
       '> 由 `tools/gen-config-doc.py` 从源码扫描生成。改键名后重跑本脚本即可。', '',
       '> 扫描源：agent = `' + AGENT_SRC + '`（默认模板里的 `key=值` 行，**这是"用户能写的键"的口径**）；',
       '> mod = `' + MOD_SRC + '`（`readXxx(properties, "key", …)` 的读取点）。',
       '> 拆文件之后字面量不再在 `AgentConfig.java` / `BaneConfig.java` 里，改扫描源时请同步本行。', '',
       f'## agent 侧（{len(a)} 个键）—— 文件 `FCL/terminalbane-agent.properties`，**重启生效**', '',
       '| 键 | 定义位置 |', '|---|---|']
for k in sorted(a):
    out.append(f'| `{k}` | AgentConfigTemplate.java:{a[k]} |')
out += ['', f'## mod 侧（{len(m)} 个键）—— 文件 `FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties`，**即时生效**', '',
        '| 键 | 定义位置 |', '|---|---|']
for k in sorted(m):
    out.append(f'| `{k}` | BaneConfigIO.java:{m[k]} |')
out += ['', '## 相关数据文件（都在应用私有目录 `/data/user/0/com.tungsten.fcl/files/terminalbane/`）', '',
        '| 文件 | 谁写 | 含义 |', '|---|---|---|',
        '| `terminalbane-proposals.txt` | agent | 自动判据"想封但先问你"的提议（提议制入口） |',
        '| `terminalbane-approved.txt` | 界面/你 | 批准名单（agent 10 秒内纳入封印） |',
        '| `terminalbane-denied.txt` | 界面/你 | 别再提名单 |',
        '| `terminalbane-agent-keys.txt` | agent | 本 agent 认识的键清单（供写入校验） |',
        '| `terminalbane-seal-recent.txt` / `terminalbane-noseal.txt` | agent | 崩溃自愈：最近动过手的类 / 不再封印名单 |',
        '']
text = '\n'.join(out)
p = os.path.join(root, 'docs/30-配置键总表.md')

if '--check' in sys.argv:
    cur = open(p, encoding='utf-8').read() if os.path.exists(p) else ''
    if cur != text:
        print(f"❌ docs/30-配置键总表.md 与源码不一致（源码 agent {len(a)} 键 / mod {len(m)} 键）"
              f" ⇒ 跑 python3 tools/gen-config-doc.py 重新生成（别手改）")
        sys.exit(1)
    print(f"OK: docs/30-配置键总表.md 与源码一致（agent {len(a)} 键 / mod {len(m)} 键）")
    sys.exit(0)

os.makedirs(os.path.dirname(p), exist_ok=True)
open(p, 'w', encoding='utf-8').write(text)
print(f"已生成 {p}：agent {len(a)} 键 / mod {len(m)} 键")
