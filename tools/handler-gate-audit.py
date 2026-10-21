#!/usr/bin/env python3
"""模式闸覆盖审计（【2026-10-21 · 评审 P0-1】）。

背景：safeMode/labMode 过去靠每个入口手写检查；实测 6 类事件入口完全没检查，
于是"安全模式=只记录不干预"在运行期不成立。现在要求：
  **会改世界/实体/背包/战斗的入口，必须在任何危险调用之前调用 ModeGate.skip(...)。**

本工具不查"源码里有没有 safeMode 字样"，而是检查**具体入口 + 具体 tag + 在危险调用之前**。
它是静态闸，不是行为测试；行为测试见 TestModeGate/后续 GameTest。

退出码：0=全部通过；1=有入口缺闸或闸在危险调用之后；2=脚本自身错误。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# (相对路径, 方法名, 期望的 ModeGate tag, [危险调用标记...])
CHECKS = [
    ("源码/mod_src/com/terminalbane/core/HitAnyEntityEvents.java", "onAttackEntity", "HitAnyEntity",
     ["discard(", "setCanceled(", "hitBolts("]),
    ("源码/mod_src/com/terminalbane/core/HitLightningEvents.java", "onLivingHurt", "HitLightning",
     ["hitBolts("]),
    ("源码/mod_src/com/terminalbane/core/EntityPurge.java", "onEntityJoinLevel", "EntityPurge.join",
     ["typeHuntMatch(", "protectOnJoin("]),
    ("源码/mod_src/com/terminalbane/core/EntityPurge.java", "onBlockBreak", "EntityPurge.blockGuard",
     ["setCanceled(", "snapshotStack("]),
    ("源码/mod_src/com/terminalbane/core/EntityPurge.java", "onBlockBreakDig", "EntityPurge.dig",
     ["rememberDig("]),
    ("源码/mod_src/com/terminalbane/core/EntityPurge.java", "onLivingJumpForGuard", "EntityPurge.jump",
     ["JUMP_GUARD.put("]),
    ("源码/mod_src/com/terminalbane/core/EntityPurge.java", "onJumpGuardAttack", "EntityPurge.jumpAttack",
     ["setCanceled("]),
    ("源码/mod_src/com/terminalbane/core/EntityPurge.java", "onJumpGuardHurt", "EntityPurge.jumpHurt",
     ["setCanceled("]),
    ("源码/mod_src/com/terminalbane/client/EntityPurgeClient.java", "onGhostRenderHide", "EntityPurge.ghostRender",
     ["setCanceled(", "ghostRenderHide("]),
    ("源码/mod_src/com/terminalbane/client/EntityPurgeClient.java", "onGhostNameTagHide", "EntityPurge.ghostName",
     ["setCanceled(", "ghostRenderHide("]),
    ("源码/mod_src/com/terminalbane/client/EntityPurgeClient.java", "onClientTick", "EntityPurge.client",
     ["purgeClientGhosts(", "ClientHalf.tickClient(", "janitorBossBarsTick(", "SwordAim.tickClient("]),
    ("源码/mod_src/com/terminalbane/core/InventoryGuard.java", "onPlayerTick", "InventoryGuard",
     ["HandSwordGuard.tick(", "tick(player", "restore("]),
    ("源码/mod_src/com/terminalbane/client/ClientEvents.java", "onClientTick", "ClientEvents",
     ["RenderObjectGuard.tick(", "InputFaceGuard.tick(", "ClientObjectGuard.tick(",
      "DeathRescue.tick(", "BoundaryClient.tick(", "PuppetRenderGuard.tick("]),
]


def read(path):
    with open(os.path.join(ROOT, path), encoding="utf-8", errors="replace") as f:
        return f.read()


def method_body(src, name):
    """粗粒度取方法体：从 name( 后的第一个 { 开始做花括号配对。"""
    pat = re.compile(r"(?m)^[ \t]*(?:public|private|protected|static|final|synchronized|@[^\n]*\s)*"
                     r"[\w<>\[\],\.\? ]+\s+" + re.escape(name) + r"\s*\([^;{]*\)\s*(?:throws [\w,\. ]+)?\{")
    m = pat.search(src)
    if not m:
        m = re.search(re.escape(name) + r"\s*\([^;{]*\)\s*(?:throws [\w,\. ]+)?\{", src)
    if not m:
        return None, -1
    start = m.end()
    depth = 1
    i = start
    while i < len(src) and depth > 0:
        c = src[i]
        if c == '{':
            depth += 1
        elif c == '}':
            depth -= 1
        i += 1
    if depth != 0:
        return None, -1
    return src[start:i], start


def main():
    ok = 0
    bad = []
    for path, method, tag, dangers in CHECKS:
        try:
            src = read(path)
        except Exception as e:
            bad.append((path, method, "读不到文件：" + str(e)))
            continue
        body, start = method_body(src, method)
        if body is None:
            bad.append((path, method, "找不到方法体"))
            continue
        gate = 'ModeGate.skip("' + tag + '")'
        gi = body.find(gate)
        if gi < 0:
            bad.append((path, method, "缺 " + gate))
            continue
        first_danger = None
        first_danger_name = None
        for d in dangers:
            di = body.find(d)
            if di >= 0 and (first_danger is None or di < first_danger):
                first_danger = di
                first_danger_name = d
        if first_danger is not None and first_danger < gi:
            bad.append((path, method, "闸在危险调用之后（" + first_danger_name + " 在 " + gate + " 之前）"))
            continue
        ok += 1
    if bad:
        print("FAIL: 模式闸覆盖不足（会改世界/实体/背包/战斗的入口必须先过 ModeGate.skip）：")
        for path, method, why in bad:
            print("   %s#%s：%s" % (path, method, why))
        print("   修法：在方法体第一行加 if (ModeGate.skip(\"<tag>\")) return;，并确保在 setCanceled/discard/restore 之前。")
        return 1
    print("OK：模式闸 %d/%d（具体入口 + 具体 tag + 在危险调用之前）" % (ok, len(CHECKS)))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except SystemExit:
        raise
    except Exception as e:
        print("ERROR: handler-gate-audit 自身异常：" + str(e))
        sys.exit(2)
