#!/usr/bin/env python3
"""「改了却无效」审计（【修626-CS42】）：把两个配置类的每个字段与代码引用对照。

背景（真实事故 2026-10-13）：`MixinPolicy.switches()` 里
    for (String k : new String[]{ "mixinObserve"}) { ... }
**只枚举了一个键** ⇒ `mixinAttack`/`mixinDefense` 从未被读取，设为 false 完全无效。
这类"开关写了没人读 / 只被写不被读 / 枚举不全"的问题，靠人工 review 很难扫全，故做成工具。

判据（保守，避免误报）：
  1. **只被写、不被读**：字段出现在 BaneConfig.java（定义/读写属性/写模板）里，
     但在**其它文件**里没有任何 `BaneConfig.<字段>` / `cfg.<字段>` 引用
     ⇒ 改这个键对游戏**没有任何影响**（除非通过反射/UI 字符串间接使用，见白名单）。
  2. 反向：代码里引用了 `BaneConfig.<字段>` 但配置类里**没有这个字段**（编译不过，通常已由构建拦住）。

用法：
    python3 tools/effective-switch-audit.py            # 报告
    python3 tools/effective-switch-audit.py --json     # 机器可读
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# 逐文件收集引用：任何 源码/ 下的 .java（除配置类本身）
def java_files(*subs):
    out = []
    for sub in subs:
        base = os.path.join(ROOT, sub)
        for dirpath, _dirs, files in os.walk(base):
            for f in files:
                if f.endswith(".java"):
                    out.append(os.path.join(dirpath, f))
    return out

MOD_CFG = os.path.join(ROOT, "源码", "mod_src", "com", "terminalbane", "core", "BaneConfig.java")
AGENT_CFG = os.path.join(ROOT, "源码", "agent", "AgentConfig.java")

# 说明：这些字段由 UI/工具链/反射/生成器使用，或被有意保留为"仅记录"，不报
WHITELIST = {
    # mod 侧
    "MODID", "defenseEnabled",            # defenseEnabled 由 HolderWard 等读，但保守放行
    # agent 侧
    "enabled",
}


def fields_of_mod(path):
    """BaneConfig：public static <type> name = ..."""
    if not os.path.isfile(path):
        return []
    txt = open(path, encoding="utf-8").read()
    names = re.findall(r"public\s+static\s+(?:final\s+)?(?:volatile\s+)?[A-Za-z0-9_<>\[\]., ]+\s+(\w+)\s*=", txt)
    return sorted(set(names))


def fields_of_agent(path):
    """AgentConfig：public <type> name = ...（实例字段）"""
    if not os.path.isfile(path):
        return []
    txt = open(path, encoding="utf-8").read()
    names = re.findall(r"^\s{4}public\s+(?:final\s+)?(?:volatile\s+)?[A-Za-z0-9_<>\[\]., ]+\s+(\w+)\s*=", txt, re.M)
    return sorted(set(names))


def build_index(files, exclude):
    """一次性把文件读进内存：{relpath: text}（排除配置类自身）。"""
    idx = {}
    for f in files:
        if os.path.abspath(f) == os.path.abspath(exclude):
            continue
        try:
            idx[os.path.relpath(f, ROOT)] = open(f, encoding="utf-8").read()
        except Exception:
            pass
    return idx


def collect_lines(all_java, exclude_cfg=True):
    """一次性收集所有行（含来源），供后续按字段扫描。"""
    lines = []
    for f in all_java:
        try:
            for ln in open(f, encoding="utf-8"):
                lines.append(ln.rstrip("\n"))
        except Exception:
            pass
    return lines


def unread_fields(fields, lines):
    """只被写、从不被读：
       读 = 出现该字段、且**不是** ①字符串形式（配置 I/O：getProperty/setProperty/println）
            ②赋值 ③声明。
       这样 UI 写值(v -> BaneConfig.x = v)、写模板、读属性都不会被误判为"被读"。"""
    out = []
    for fld in fields:
        if fld in WHITELIST:
            continue
        name = re.escape(fld)
        word = re.compile(r"\b" + name + r"\b")
        assign = re.compile(r"\b" + name + r"\s*=(?!=)")
        decl = re.compile(r"(final|static|public|private|protected)\s+[\w<>\[\], .]+\s+" + name + r"\b")
        read = 0
        for ln in lines:
            if word.search(ln) is None:
                continue
            if ('"' + fld + '"') in ln:
                continue          # 配置 I/O 的字符串形态
            if assign.search(ln):
                continue
            if decl.search(ln):
                continue
            read += 1
        if read == 0:
            out.append(fld)
    return out


def main():
    as_json = "--json" in sys.argv
    all_java = java_files("源码")
    mod_idx = build_index(all_java, MOD_CFG)
    agent_idx = build_index([f for f in all_java if "/agent/" in f.replace(os.sep, "/")], AGENT_CFG)

    mod_lines = collect_lines(all_java)
    agent_lines = collect_lines([f for f in all_java if "/agent/" in f.replace(os.sep, "/")])
    mod_fields = fields_of_mod(MOD_CFG)
    mod_unread = unread_fields(mod_fields, mod_lines)
    agent_fields = fields_of_agent(AGENT_CFG)
    agent_unread = unread_fields(agent_fields, agent_lines)

    # ---------- 模式扫描：键枚举不全（只列一个键的数组） ----------
    enum_bugs = []
    for f in all_java:
        t = open(f, encoding="utf-8").read()
        for m in re.finditer(r"new String\[\]\s*\{([^{}]*)\}", t):
            body = m.group(1)
            keys = re.findall(r'"([A-Za-z][A-Za-z0-9_]*)"', body)
            if len(keys) == 1 and re.search(r"startsWith\(", t[max(0, m.start() - 200):m.end() + 400]):
                line = t[:m.start()].count("\n") + 1
                enum_bugs.append((os.path.relpath(f, ROOT), line, keys[0]))

    # ---------- 陈旧重复源码（编译不进构建，改它等于没改） ----------
    # 【CR87a】源码/mod_core **不是**陈旧目录：构建/build-agent.sh 从这里拷 4 件影子源
    #   （BaneModRegistry / HookBridge / NativeProbe / HookBridge165）进 agent 工程编译；
    #   它由 tools/shadow-sync-audit.py 审计（H1/H2/H3）。把它列成"改了等于没改"会让告警指向一个真在用的目录。
    stale_dirs = []
    for d in ("源码/agent_old", "源码/mod_old"):
        if os.path.isdir(os.path.join(ROOT, d)):
            stale_dirs.append(d)

    result = {
        "stale_source_dirs": stale_dirs,
        "mod_fields": len(mod_fields),
        "agent_fields": len(agent_fields),
        "mod_unread": mod_unread,
        "agent_unread": agent_unread,
        "single_key_enums": enum_bugs,
    }
    # 载入白名单
    wl = set()
    wl_path = os.path.join(ROOT, "tools", "inert-switch-whitelist.txt")
    if os.path.isfile(wl_path):
        for ln in open(wl_path, encoding="utf-8"):
            t = ln.split("#")[0].strip()
            if t:
                wl.add(t)
    unknown = [x for x in (mod_unread + agent_unread) if x not in wl]

    if as_json:
        result["unknown_inert"] = unknown
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 1 if unknown else 0
    else:
        print(f"== 配置字段：mod {len(mod_fields)} 个 / agent {len(agent_fields)} 个")
        print(f"\n== 【只被写、不被读】mod 侧（改了对游戏无影响）：{len(mod_unread)} 个")
        for f in mod_unread:
            print("   -", f)
        print(f"\n== 【只被写、不被读】agent 侧：{len(agent_unread)} 个")
        for f in agent_unread:
            print("   -", f)
        print(f"\n== 【可疑：单键枚举】（类似 mixinAttack 那次 bug）：{len(enum_bugs)} 处")
        for f, ln, k in enum_bugs:
            print(f"   - {f}:{ln}  只列了 \"{k}\"")
    if stale_dirs:
        print("\n⚠️ 发现【未参与构建的陈旧源码目录】（在里面改代码等于没改）：")
        for d in stale_dirs:
            print("   -", d)

    if unknown:
        print("\n❌ 发现白名单外的「改了却无效」键（改了对游戏没有任何影响）：")
        for x in unknown:
            print("   -", x)
        print("   出路：① 把它接线（真正读它）；② 若确认不接线，在 tools/inert-switch-whitelist.txt 里写明理由。")
        return 1
    print("\nOK: 没有白名单外的「改了却无效」键")
    return 0


if __name__ == "__main__":
    sys.exit(main())
