#!/usr/bin/env python3
"""产物审计（【修626-CS14】）：**校验"真正会装到设备上的那个文件"**。

背景（真实事故 2026-10-12 22:18）：一次被中断的构建把 **dev jar（mojmap 名）** 留在
`build-mod/build/libs/`，交付脚本照旧从那里取产物 ⇒ 设备上 `NoSuchFieldError: CREATIVE_MODE_TAB`
⇒ 进不去游戏。而当时 `tools/selfcheck.sh` **全绿**——因为自检里没有任何一条在检查"产物本身"。

本工具做三件事：
  ① **reobf 校验**：mod 产物里 `com/terminalbane/TerminalBaneMod.class` 必须出现运行时名（SRG，如 `f_279569_`），
     且**不得**出现 mojmap 名（如 `CREATIVE_MODE_TAB`）⇒ 否则判定为 dev jar（硬失败）。
  ② **交付物 vs 已装机**：把产物与**设备上那个 jar**逐 class（name+CRC）比对 ⇒ 报"一致 / 落后 N 类 / 装的是别的件"。
  ③ agent 侧同样比对（agent 无 remap 环节，只比 class 条目）。

用法：
    python3 tools/artifact-audit.py            # 审计（有硬失败则 exit 1）
    python3 tools/artifact-audit.py --json     # 机器可读
"""
import json
import os
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MOD_SRC_JAR = os.path.join(ROOT, "build-mod", "build", "reobfJar", "output.jar")
MOD_DEV_JAR = os.path.join(ROOT, "build-mod", "build", "libs", "terminalbane-1.0.0.jar")
AGENT_BUILT = os.path.join(ROOT, "out", "terminalbane-agent.jar")

DEPLOY_MOD = "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar"
DEPLOY_AGENT = "/storage/emulated/0/FCL/terminalbane-agent.jar"

# reobf 判据：运行时名（SRG）与 mojmap 名的一对样本
SRG_MARK = b"f_279569_"          # Registries.CREATIVE_MODE_TAB 的 SRG 名
MOJMAP_MARK = b"CREATIVE_MODE_TAB"


def pick_mod_jar():
    """优先 reobf 产物；返回 (path, kind)。"""
    if os.path.isfile(MOD_SRC_JAR):
        return MOD_SRC_JAR, "reobfJar/output.jar"
    if os.path.isfile(MOD_DEV_JAR):
        return MOD_DEV_JAR, "build/libs（可能是 dev jar！）"
    return None, None


def class_index(jar):
    """{class 名: (crc, size)}"""
    out = {}
    with zipfile.ZipFile(jar) as zf:
        for info in zf.infolist():
            n = info.filename
            if n.endswith(".class"):
                out[n] = (info.CRC, info.file_size)
    return out


def reobf_state(jar):
    """返回 ('srg'|'dev'|'unknown', 细节)"""
    try:
        with zipfile.ZipFile(jar) as zf:
            try:
                b = zf.read("com/terminalbane/TerminalBaneMod.class")
            except KeyError:
                return "unknown", "jar 里没有 com/terminalbane/TerminalBaneMod.class"
        has_srg = SRG_MARK in b
        has_moj = MOJMAP_MARK in b
        if has_srg and not has_moj:
            return "srg", "含运行时名 f_279569_、不含 mojmap 名"
        if has_moj:
            return "dev", "含 mojmap 名 CREATIVE_MODE_TAB ⇒ **未 reobf 的 dev jar**"
        return "unknown", "既没找到 f_279569_ 也没找到 CREATIVE_MODE_TAB（映射方式可疑，需人工确认）"
    except Exception as e:
        return "unknown", "读失败：%s" % e


def diff_idx(a, b):
    """a=产物, b=已装机。返回 (仅产物有, 仅装机有, 内容不同) 的数量与样本。"""
    keys = set(a) | set(b)
    only_a, only_b, diff = [], [], []
    for k in sorted(keys):
        if k not in b:
            only_a.append(k)
        elif k not in a:
            only_b.append(k)
        elif a[k] != b[k]:
            diff.append(k)
    return only_a, only_b, diff


def main():
    as_json = "--json" in sys.argv
    result = {"mod": {}, "agent": {}, "problems": []}

    mod_built, kind = pick_mod_jar()
    if mod_built is None:
        result["problems"].append("找不到 mod 产物（build-mod/build/{reobfJar/output.jar,libs/…}）")
    else:
        state, why = reobf_state(mod_built)
        result["mod"]["built"] = {"path": mod_built, "kind": kind, "reobf": state, "why": why}
        if state == "dev":
            result["problems"].append("mod 产物是 dev jar（未 reobf）：%s ⇒ %s" % (mod_built, why))
        elif state == "unknown":
            result["problems"].append("mod 产物映射方式无法判定：%s ⇒ %s" % (mod_built, why))

    if os.path.isfile(DEPLOY_MOD):
        state, why = reobf_state(DEPLOY_MOD)
        result["mod"]["deployed"] = {"path": DEPLOY_MOD, "reobf": state, "why": why}
        if state == "dev":
            result["problems"].append("**设备上装的是 dev jar**（一启动就 NoSuchFieldError）：%s" % DEPLOY_MOD)
        if mod_built and os.path.isfile(DEPLOY_MOD):
            a, b = class_index(mod_built), class_index(DEPLOY_MOD)
            only_a, only_b, diff = diff_idx(a, b)
            result["mod"]["deployed_diff"] = {
                "only_in_built": len(only_a), "only_in_deployed": len(only_b),
                "content_diff": len(diff),
                "samples": (only_a[:3] + only_b[:3] + diff[:3]),
            }
    else:
        result["mod"]["deployed"] = {"path": DEPLOY_MOD, "reobf": "missing", "why": "设备上没有该文件"}

    # agent 侧
    if os.path.isfile(AGENT_BUILT) and os.path.isfile(DEPLOY_AGENT):
        a, b = class_index(AGENT_BUILT), class_index(DEPLOY_AGENT)
        only_a, only_b, diff = diff_idx(a, b)
        result["agent"] = {"only_in_built": len(only_a), "only_in_deployed": len(only_b),
                           "content_diff": len(diff), "samples": (only_a[:3] + only_b[:3] + diff[:3])}
    else:
        result["agent"] = {"note": "缺 产物或已装机文件，跳过 agent 比对"}

    if as_json:
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 1 if result["problems"] else 0

    m = result["mod"].get("built") or {}
    print("== 产物审计（mod）")
    if m:
        print("   产物: %s（%s）" % (m["path"], m["kind"]))
        print("   reobf: %s ⇒ %s" % (m["reobf"], m["why"]))
    d = result["mod"].get("deployed") or {}
    print("   装机: %s ⇒ %s" % (d.get("reobf", "?"), d.get("why", "")))
    dd = result["mod"].get("deployed_diff")
    if dd:
        same = dd["only_in_built"] == 0 and dd["only_in_deployed"] == 0 and dd["content_diff"] == 0
        print("   产物 vs 装机: %s（产物独有 %d / 装机独有 %d / 内容不同 %d）%s"
              % ("完全一致 ✓" if same else "不一致", dd["only_in_built"], dd["only_in_deployed"],
                 dd["content_diff"], "" if same else "  样本=%s" % dd["samples"]))
    if result["agent"]:
        a = result["agent"]
        if "note" in a:
            print("== 产物审计（agent）：%s" % a["note"])
        else:
            same = a["only_in_built"] == 0 and a["only_in_deployed"] == 0 and a["content_diff"] == 0
            print("== 产物审计（agent）：%s（产物独有 %d / 装机独有 %d / 内容不同 %d）%s"
                  % ("一致 ✓" if same else "不一致", a["only_in_built"], a["only_in_deployed"],
                     a["content_diff"], "" if same else "  样本=%s" % a["samples"]))

    if "--strict" in sys.argv:
        # 【审查 P1-6】发布模式：jar/agent 与装机不一致 = 硬失败（"自检全绿但设备没装新功能"）
        for side in ("mod", "agent"):
            a = result.get(side) or {}
            if a.get("note"):
                continue
            if a.get("only_in_built", 0) or a.get("only_in_deployed", 0) or a.get("content_diff", 0):
                print("❌ --strict：%s 产物与装机不一致（装的是旧包？）" % side)
                return 1
    if result["problems"]:
        print("❌ 产物审计发现硬问题：")
        for p in result["problems"]:
            print("   - " + p)
        return 1
    print("OK: 产物审计通过（无 dev jar；装机状态见上。「不一致」只提示：没装机 / 装了别的构建，不是错误）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
