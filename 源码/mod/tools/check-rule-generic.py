#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""通用化门禁（C12）：运行时代码/默认配置中不得出现具体第三方 Mod 的身份。

用法:
    python3 tools/check-rule-generic.py [目录 ...]
不传参数时默认检查 ../mod_src、../mod_res 与 ../../agent/agent（存在则查）。

规则来源：SilverWolf-Lv-999/Minecraft-MS-Mod-Doc。
目的：防止后续把第三方包名/类名/方法名/字段名/线程名/物品命名空间等重新写回实现、
默认配置或内置名单。历史注释/审计文档不在扫描范围内；被注释掉的代码不参与运行，
但若注释里保留具体品牌，本项目要求“注释也通用化”，因此本门禁只忽略注释文本，不忽略字符串/代码。

退出码：0=通过；1=发现命中；2=用法/环境错误。
"""
import os
import re
import sys
from pathlib import Path

# (人类可读名称, 正则)；正则不区分大小写。
PATTERNS = [
    ("fakemoon", r"\bfakemoon\b"),
    ("FakeMoonCounter", r"\bfakemooncounter\b"),
    ("echoes", r"\bechoes\b"),
    ("faith", r"\bfaith\b"),
    ("SuperSteve", r"\bsupersteve\b"),
    ("ChaosWither", r"\bchaoswither\b"),
    ("forever_love_sword", r"forever_love_sword"),
    ("FantasyBoundary", r"\bfantasyboundary\b"),
    ("Yukari", r"\byukari\b"),
    ("Flashfur", r"\bflashfur\b"),
    ("omnimobs", r"\bomnimobs\b"),
    ("listmod", r"\blistmod\b"),
    ("Embeddium", r"\bembeddium\b"),
    ("embeddedt", r"\bembeddedt\b|org[/.]embeddedt"),
    ("Sodium", r"\bsodium\b"),
    ("jellysquid", r"jellysquid"),
    ("caffeinemc", r"caffeinemc"),
    ("irisshaders", r"irisshaders"),
    ("coderbot", r"coderbot"),
    ("oculus", r"\boculus\b"),
    ("glodium", r"\bglodium\b"),
    ("GeckoLib", r"\bgeckolib\b|software[/.]bernie"),
    ("Geo* renderer", r"\bgeorenderer\b|\bgeoentityrenderer\b|\bgeomodel\b|\bgeorenderlayer\b"),
    ("Pig2", r"\bpig2\b|\bpig2mod\b"),
    ("Metapotent", r"metapotent"),
    ("Silverlight", r"\bsilverlight\b"),
    ("RealTerminal", r"realterminal"),
    ("GuardianThreadManager", r"guardianthreadmanager"),
    ("plz.lizi", r"plz[/.]lizi"),
    ("kakiku", r"\bkakiku\b"),
    ("myRevive", r"\bmyrevive\b"),
    ("hasChaosPlayer", r"\bhaschaosplayer\b"),
    ("honeypotHealth", r"\bhoneypothealth\b|\bhoneypot\b"),
    ("jisatsu", r"\bjisatsu\b"),
    ("protected$getProtectedHealth", r"protected\$getprotectedhealth|\bprotectedhealth\b"),
    ("HealthCipher", r"\bhealthcipher\b"),
    ("FunctionalHealthCounter", r"\bfunctionalhealthcounter\b"),
    ("MirrorTruthAdapter", r"\bmirrortruthadapter\b|\bmirrortruth\b"),
    ("myHelper", r"\bmyhelper\b"),
    ("unregisterEventSubscriptionByOther*", r"unregistereventsubscriptionbyother"),
    ("replaceRendererOfOther*", r"replacerendererofother"),
    ("EclipseCore", r"\beclipsecore\b"),
    ("MoonCipher/MoonVeil", r"\bmooncipher\b|\bmoonveil\b"),
    ("Silent Love Sword", r"silent[\s_-]*love[\s_-]*sword"),
    ("LegitAllReturn", r"\blegitallreturn\b"),
    ("Artemis", r"\bartemis(?:guard|agent|excluder)?\b"),
    ("Seraphina", r"\bseraphina\b"),
    ("net.wzz / com.wzz", r"\bwzz\b|net[/.]wzz|com[/.]wzz"),
    ("blockforge", r"\bblockforge\b"),
    ("shenqi", r"\bshenqi\b"),
    ("kemomc", r"\bkemomc\b"),
]
COMPILED = [(name, re.compile(pat, re.I)) for name, pat in PATTERNS]

# 文件类型：运行时代码、资源与默认配置。
EXTS = {".java", ".js", ".json", ".cfg", ".toml", ".properties", ".mcmeta", ".xml"}


def strip_comments(text: str, ext: str) -> str:
    """去掉注释但保留字符串/代码；不改变行号（用空白/换行替换）。"""
    if ext == ".java" or ext == ".js":
        # 块注释
        def repl_block(m):
            return "\n" * m.group(0).count("\n")
        text = re.sub(r"/\*.*?\*/", repl_block, text, flags=re.S)
        # 行注释：逐行去掉未在字符串内的 //。
        out_lines = []
        for line in text.splitlines(keepends=True):
            # 粗略跳过字符串：把双引号/单引号片段整体保留，只去掉字符串外的 //。
            res = []
            i = 0
            in_str = None
            while i < len(line):
                ch = line[i]
                if in_str:
                    res.append(ch)
                    if ch == "\\" and i + 1 < len(line):
                        res.append(line[i + 1]); i += 2; continue
                    if ch == in_str:
                        in_str = None
                    i += 1
                    continue
                if ch in ('"', "'"):
                    in_str = ch; res.append(ch); i += 1; continue
                if ch == "/" and i + 1 < len(line) and line[i + 1] == "/":
                    break
                res.append(ch); i += 1
            out_lines.append("".join(res) + ("\n" if line.endswith("\n") else ""))
        return "".join(out_lines)
    if ext in (".properties", ".cfg"):
        # # 开头与行尾 # 注释（properties）；只去行首注释，保留值里的 # 以免误伤。
        return "\n".join(("" if ln.lstrip().startswith("#") else ln) for ln in text.splitlines())
    # json/toml/xml/mcmeta 不按注释处理（若有 // 注释则按代码扫描，宁可多查）。
    return text


def scan_file(path: Path):
    try:
        text = path.read_text(encoding="utf-8", errors="replace")
    except OSError as e:
        return [(1, "READ", str(e))]
    ext = path.suffix.lower()
    stripped = strip_comments(text, ext)
    hits = []
    offset = 0
    for lineno, line in enumerate(text.splitlines(), 1):
        pass
    # 用 strip 后文本逐行匹配；因为仅删注释，行号对齐。
    for lineno, line in enumerate(stripped.splitlines(), 1):
        for name, pat in COMPILED:
            if pat.search(line):
                hits.append((lineno, name, line.strip()[:180]))
    return hits


def main(argv):
    if len(argv) > 1:
        roots = [Path(a) for a in argv[1:]]
    else:
        base = Path(__file__).resolve().parent
        roots = [base.parent / "mod_src", base.parent / "mod_res", base.parent.parent / "agent" / "agent"]
    total = 0
    scanned = 0
    for root in roots:
        if not root.exists():
            continue
        files = [root] if root.is_file() else [
            p for p in root.rglob("*")
            if p.is_file() and p.suffix.lower() in EXTS
            and "/build/" not in str(p) and "/out/" not in str(p)
            and "/build-work/" not in str(p) and "/build-mod/" not in str(p)
        ]
        for p in sorted(files):
            scanned += 1
            hits = scan_file(p)
            if hits:
                for lineno, name, line in hits:
                    total += 1
                    print(f"FAIL [C12] {p}:{lineno}: {name}: {line}")
    print(f"C12 通用化门禁：扫描 {scanned} 个文件，命中 {total} 条（禁止具体第三方身份进入运行时代码/默认配置）")
    return 0 if total == 0 else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
