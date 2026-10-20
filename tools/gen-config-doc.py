#!/usr/bin/env python3
"""从源码生成《配置键总表》—— agent 侧键 + mod 侧键，附默认值与出处行号。"""
import re, sys, os

def scan_agent(path):
    keys = {}
    for i, ln in enumerate(open(path, encoding='utf-8'), 1):
        m = re.search(r'w\.println\("([A-Za-z0-9_]+)=', ln)
        if m:
            keys.setdefault(m.group(1), i)
    return keys

def scan_mod(path):
    keys = {}
    for i, ln in enumerate(open(path, encoding='utf-8'), 1):
        for m in re.finditer(r'(?:setProperty|getProperty|readBool|readInt|readDouble|readFloat|readString)\(\s*"([A-Za-z0-9_]+)"', ln):
            keys.setdefault(m.group(1), i)
    return keys

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
a = scan_agent(os.path.join(root, '源码/agent/AgentConfig.java'))
m = scan_mod(os.path.join(root, '源码/mod_src/com/terminalbane/core/BaneConfig.java'))
out = ['# 配置键总表（自动生成，勿手改）', '',
       '> 由 `tools/gen-config-doc.py` 从源码扫描生成。改键名后重跑本脚本即可。', '',
       f'## agent 侧（{len(a)} 个键）—— 文件 `FCL/terminalbane-agent.properties`，**重启生效**', '',
       '| 键 | 定义位置 |', '|---|---|']
for k in sorted(a):
    out.append(f'| `{k}` | AgentConfig.java:{a[k]} |')
out += ['', f'## mod 侧（{len(m)} 个键）—— 文件 `FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties`，**即时生效**', '',
        '| 键 | 定义位置 |', '|---|---|']
for k in sorted(m):
    out.append(f'| `{k}` | BaneConfig.java:{m[k]} |')
out += ['', '## 相关数据文件（都在应用私有目录 `/data/user/0/com.tungsten.fcl/files/terminalbane/`）', '',
        '| 文件 | 谁写 | 含义 |', '|---|---|---|',
        '| `terminalbane-proposals.txt` | agent | 自动判据"想封但先问你"的提议（提议制入口） |',
        '| `terminalbane-approved.txt` | 界面/你 | 批准名单（agent 10 秒内纳入封印） |',
        '| `terminalbane-denied.txt` | 界面/你 | 别再提名单 |',
        '| `terminalbane-agent-keys.txt` | agent | 本 agent 认识的键清单（供写入校验） |',
        '| `terminalbane-seal-recent.txt` / `terminalbane-noseal.txt` | agent | 崩溃自愈：最近动过手的类 / 不再封印名单 |',
        '']
p = os.path.join(root, 'docs/30-配置键总表.md')
os.makedirs(os.path.dirname(p), exist_ok=True)
open(p, 'w', encoding='utf-8').write('\n'.join(out))
print(f"已生成 {p}：agent {len(a)} 键 / mod {len(m)} 键")
