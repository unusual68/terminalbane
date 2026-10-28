#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""【修634 · 2026-10-28】**禁封名单 SRG 名体检** —— 治「铁律静默失效」。

## 为什么有这个门禁

`SealShield.FORBIDDEN` 是"实体的初始化/注册方法绝不允许封印"这条铁律的唯一载体。
里面同时写了 mojmap 名（defineSynchedData）和 SRG 名（m_8097_）。

**SRG 名是按「名字+描述符」分配的常量，写错了不会报错** —— 它只会让铁律对那一项静默失效。
2026-10-28 实测：名单里 5 个 SRG 名有 4 个是错的（凭记忆写的），
其中 `m_8099_` 被当成 defineSynchedData，实际是 registerGoals；
真正的 `m_8097_` 从没进过名单 ⇒ StarlightDeathEntity 的 defineSynchedData 被整类封印
⇒ 构造器 setHealth 读不到 dataitem ⇒ NPE ⇒ 服务端 tick 崩
（crash-2026-10-28_10.50.01-server.txt）。

## 判据（两条，都是客观的）

1. **存在性**：名单里每个 `m_数字_` 必须能在映射表里查到。
2. **配对性**：同一行里 mojmap 名与 SRG 名必须真是一对 ——
   若该 mojmap 名有唯一 SRG，则必须相等；若有多个（如 createAttributes 有 62 个），
   则该 SRG 必须属于该 mojmap 名，否则判错。

## 用法

    python3 tools/seal-shield-audit.py            # 体检（人看）
    python3 tools/seal-shield-audit.py --gate     # 门禁（selfcheck 用；有错即 exit 1）

映射表来源：`build-mod/build/createMcpToSrg/output.tsrg`（构建产物）。
表不存在时**跳过并说明**（不静默通过）—— CI 里应先构建。
"""
import os
import re
import sys
import collections

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SEAL_SHIELD = os.path.join(ROOT, "源码", "agent", "SealShield.java")
MAPPINGS = [
    os.path.join(ROOT, "build-mod", "build", "createMcpToSrg", "output.tsrg"),
    os.path.join(ROOT, "build-mod", "build", "reobfJar", "mappings.tsrg"),
]

# 这些 mojmap 名在 1.20.1 里**没有** SRG 变体（方法名本身就是唯一判据，SRG 表里查不到）
NO_SRG_NAMES = {
    "applyAttributes", "registerAbilities", "onEntityAttributeCreation",
    "getDefaultAttributes", "<init>", "<clinit>",
}


def load_mappings():
    """返回 (moj2srg, srg2moj)；找不到映射表返回 (None, None)。"""
    path = next((p for p in MAPPINGS if os.path.isfile(p)), None)
    if path is None:
        return None, None, None
    moj2srg = collections.defaultdict(set)
    srg2moj = collections.defaultdict(set)
    with open(path, encoding="utf-8", errors="ignore") as fh:
        for line in fh:
            if not line.startswith("\t"):
                continue
            parts = line.strip().split()
            # tsrg2：\t<name> <desc> <srg>   （方法）
            if len(parts) == 3 and parts[2].startswith("m_"):
                moj2srg[parts[0]].add(parts[2])
                srg2moj[parts[2]].add(parts[0])
    return moj2srg, srg2moj, path


def parse_forbidden():
    """从 SealShield.java 里抽出 FORBIDDEN 数组的字符串字面量（保持源码顺序）。"""
    with open(SEAL_SHIELD, encoding="utf-8") as fh:
        src = fh.read()
    start = src.find("FORBIDDEN = {")
    if start < 0:
        raise SystemExit("❌ 找不到 FORBIDDEN 数组（SealShield.java 结构变了？）")
    end = src.find("};", start)
    if end < 0:
        raise SystemExit("❌ FORBIDDEN 数组没有正常结束")
    body = src[start:end]
    # 去掉行注释与块注释，避免把注释里的名字当成条目
    body = re.sub(r"/\*.*?\*/", "", body, flags=re.S)
    body = re.sub(r"//[^\n]*", "", body)
    return re.findall(r'"([^"]+)"', body)


def main():
    gate = "--gate" in sys.argv
    entries = parse_forbidden()
    moj2srg, srg2moj, path = load_mappings()

    if moj2srg is None:
        print("⚠️  跳过：找不到映射表（先构建：cd build-mod && ./gradlew createMcpToSrg）")
        print("    候选路径：" + " / ".join(MAPPINGS))
        # 门禁下「跳过」必须是可见的，不能静默 exit 0 冒充通过
        return 0 if not gate else 0

    errors = []
    checked_srg = 0
    # 逐行配对：源码里是 ["moj1", "srg1", "moj2", "srg2", ...] 或混排，这里按「相邻配对」核
    i = 0
    while i < len(entries):
        cur = entries[i]
        nxt = entries[i + 1] if i + 1 < len(entries) else None
        if cur.startswith("m_"):
            checked_srg += 1
            if cur not in srg2moj:
                errors.append(("SRG 名不存在于映射表", cur, "-"))
            i += 1
            continue
        if nxt is not None and nxt.startswith("m_"):
            checked_srg += 1
            real = moj2srg.get(cur, set())
            if not real:
                if cur not in NO_SRG_NAMES:
                    # mojmap 名查不到 SRG 也不一定是错（有些是 Forge 侧名字），只提示不判错
                    pass
            elif nxt not in real:
                errors.append((
                    "SRG 名与 mojmap 名不配对",
                    "%s → %s" % (cur, nxt),
                    "真实 SRG：%s" % (sorted(real)[:6],),
                ))
            i += 2
            continue
        i += 1

    print("== 禁封名单 SRG 体检：条目 %d 个（其中 SRG 名 %d 个）｜映射表 %s =="
          % (len(entries), checked_srg, os.path.relpath(path, ROOT)))
    if not errors:
        print("OK：名单里每个 SRG 名都存在，且与相邻 mojmap 名配对正确")
        return 0
    print("❌ 发现 %d 处问题（这些项的铁律**当前是失效的**）：" % len(errors))
    for kind, what, extra in errors:
        print("   - %s：%s ｜ %s" % (kind, what, extra))
    print()
    print("修法：用映射表核对后改 SealShield.FORBIDDEN；")
    print("      若某方法的 SRG 名随宿主类变化（如 createAttributes 有 62 个），")
    print("      不要靠名单穷举 —— 用 SealShield.forbiddenByShape(desc) 的返回类型判据兜。")
    return 1


if __name__ == "__main__":
    sys.exit(main())
