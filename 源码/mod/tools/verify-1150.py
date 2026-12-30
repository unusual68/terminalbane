#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""修1150 静态验证（不需要 Minecraft 运行环境，只读源码 + 已反编译的 SRG 清单）。

为什么需要它：这一轮改的全是**反射摸表**的代码，错一个 SRG 名就是运行时静默失效
（本工程历史上最贵的一类 bug：看着装上了，其实一次都没命中）。所以把
"SRG 名存在性 / 接线是否真的接上 / 判据分支是否还在"做成机器校验。

用法：
    python3 tools/verify-1150.py [srg 清单文件]

srg 清单文件默认 /tmp/srgv/names.txt（由 javap 导出，见 README-源码包.md）。
清单不在时只跑源码侧断言（SRG 项标 SKIP，不判失败）。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE = os.path.join(ROOT, "mod_src", "com", "terminalbane", "core")

ok = 0
bad = []
skip = 0


def read(name):
    p = os.path.join(CORE, name)
    try:
        with open(p, encoding="utf-8") as f:
            return f.read()
    except Exception:
        return ""


def need(cond, msg):
    global ok
    if cond:
        ok += 1
    else:
        bad.append(msg)


def main():
    global skip
    purge = read("EntityTablePurge.java")
    ladder = read("RemovalLadder.java")
    oip = read("ObjectIdentityPurge.java")
    sp = read("StoragePurger.java")
    lst = read("LifeSourceTrace.java")
    kas = read("KeepAliveSever.java")
    etf = read("EntityTableFields.java")

    # ── 1 新类存在且关键方法齐全
    for m in ("public static int purge(", "public static boolean clean(",
              "public static boolean sectionPresent(", "public static String census(",
              "public static String report(", "private static int stripSections(",
              "private static boolean stripSection(", "private static int removeIdentity(",
              "private static boolean holdsIdentity("):
        need(m in purge, "EntityTablePurge 缺方法：" + m)

    # ── 2 段存储必须走到底（三层：sections → EntitySection → ClassInstanceMultiMap → List）
    need('"f_156852_"' in purge, "未按 f_156852_ 取段表")
    need('"f_156827_"' in purge, "未按 f_156827_ 取 ClassInstanceMultiMap")
    need('"f_13529_"' in purge, "未按 f_13529_ 取 allInstances")
    need('"m_188355_"' in purge, "未走原版 EntitySection#remove")

    # ── 3 按身份删（不看 getId/getUUID）
    need("en.getValue() == target" in purge, "removeIdentity 未按对象身份比较 Map 值")
    need("it.next() == target" in purge, "removeIdentity 未按对象身份比较集合元素")

    # ── 4 接线：strip / 底层清除 / 除链 都要调到
    need("EntityTablePurge.purge(" in oip, "ObjectIdentityPurge.strip 未接身份摘除")
    need("EntityTablePurge.purge(" in sp, "StoragePurger.purgeNow 未接身份摘除")
    need("EntityTablePurge.purge(" in ladder, "RemovalLadder L4 未接身份摘除")
    need("EntityTablePurge.report(" in sp, "底层清除未在'摘了还在'时打普查")
    need("EntityTablePurge.clean(" in ladder, "除链 gone() 未用三处核验")

    # ── 5 判据分叉：必须区分"摘不净"和"被造回来"
    need("WAS_CLEAN" in ladder, "缺'曾经干净过'的凭据 ⇒ 无法区分摘不净/被造回来")
    need("除链·摘不净" in ladder, "缺'摘不净'分支（旧版一律判被造回来）")
    need("REBUILD_WINDOW_MS" in ladder, "缺'造回来'的回溯窗口")

    # ── 6 断源：验伪不能被播报节流挡住；客户端副本不进名单
    i_rebuild = lst.find("KeepAliveSever.noteRebuild(carrier)")
    i_report = lst.find("boolean canReport =")
    need(i_rebuild > 0 and i_report > 0 and i_rebuild < i_report,
         "noteRebuild 仍在播报节流之后 ⇒ 假源判据永远触发不了")
    need("clientSide(e)" in lst, "缺客户端边判据（会把清场方法当重建源）")
    need("CLIENT_SKIPPED" in lst, "缺客户端挡掉的计数（无法自证）")
    need("ver=2" in lst, "缺名单版本号（旧档含客户端误判条目）")
    need("INEFFECTIVE_HIT = 2" in kas, "假源阈值未下调（单局内达不到）")

    # ── 7 字段清单修正（f_157497_ 是 chunkVisibility，不是 knownUuids）
    need('"f_157497_", "Long2ObjectMap"' in etf, "f_157497_ 期望类型仍未修正")
    need('"f_157499_", "LongSet"' in etf, "缺 f_157499_（knownUuids）")
    need('"f_157496_", "LevelEntityGetter"' in etf, "缺读路径适配器字段")

    # ── 8 SRG 名存在性（对着 javap 导出的清单查）
    srg_file = sys.argv[1] if len(sys.argv) > 1 else "/tmp/srgv/names.txt"
    if os.path.isfile(srg_file):
        names = set(open(srg_file, encoding="utf-8").read().split())
        # 本轮新增/改动到的 SRG 名 → 必须存在（错一个就是运行时静默失效）
        mine = set(re.findall(r'"(f_[0-9]+_|m_[0-9]+_)"', purge))
        for n in sorted(mine):
            need(n in names, "本轮 SRG 名不存在于 1.20.1：" + n)
        # 存量名 → 只报 WARN（历史遗留，不阻断本轮交付）
        legacy = set()
        for src in (oip, sp, ladder):
            legacy.update(re.findall(r'"(f_[0-9]+_|m_[0-9]+_)"', src))
        stale = sorted(n for n in (legacy - mine) if n not in names)
        if stale:
            print("WARN 存量 SRG 名在 1.20.1 里不存在（对应查找恒为 null，非本轮引入）：" + ", ".join(stale))
    else:
        skip += 1
        print("SKIP SRG 名校验：缺清单 %s" % srg_file)

    print("通过 %d 项 / 失败 %d 项 / 跳过 %d 组" % (ok, len(bad), skip))
    for b in bad:
        print("  FAIL " + b)
    return 0 if not bad else 1


if __name__ == "__main__":
    sys.exit(main())
